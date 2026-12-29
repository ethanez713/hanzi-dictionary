# The data pipeline

How the content pack is built: the stages, the schema, and the decisions behind them. What the app
does is in the [README](../README.md); per-source terms are in [ATTRIBUTIONS.md](ATTRIBUTIONS.md).

## Stages

```mermaid
flowchart TD
    fetch["fetchers: one module per source"]
    snap["data/snapshots/source/version/manifest.json: url, version, license, sha256"]
    norm["normalize.build_entities: one GlyphEntity per codepoint"]
    merge["merge.py: structural fields by source priority; interpretations kept as claim rows"]
    hanzi["build.py loads data/build/hanzi.db"]
    qa["qa.py: dangling references and blocked licenses fail the run"]
    pack["package.py: core.db, GPL ids.db, glyph_fts and word_fts, hanzi-dataset.jsonl"]
    app["Android app reads the pack offline"]
    fetch --> snap --> norm --> merge --> hanzi --> qa --> pack --> app
```

`build()` keeps a codepoint when it has a decomposition and a pinyin reading (`select_t1_t2`), resolves each decomposition with `merge.resolve_decomposition`, and also loads words, example sentences, and confusable pairs into `hanzi.db`. `qa.py` prints the IDS parse rate and the diff against the previous `build_stats.json`; those two reports do not fail the run. `package.py` then splits the database.

## Schema

The pack schema is [`pipeline/pipeline/schema.sql`](../pipeline/pipeline/schema.sql). `load.py` fills the tables below. `script_form` and `audio` are declared in the same file and have no loader. `claim.subject_id` is not a foreign key; the schema comment says it is usually a glyph id. `component_use.component_id` and `phonetic_series.component_id` hold the component's bare character, or an `ids:` pseudo-id for a part that has no codepoint. `sentence.simp` matches `word.simp` and is not a foreign key.

```mermaid
erDiagram
    source ||--o{ reading : source_id
    glyph ||--o{ reading : glyph_id
    source ||--o{ decomposition : source_id
    glyph ||--o{ decomposition : glyph_id
    glyph ||--o{ component_use : glyph_id
    glyph ||--o| glyph_outline : glyph_id
    source ||--o{ claim : source_id
    glyph ||--o{ variant_edge : from_glyph
    glyph ||--o{ variant_edge : to_glyph
    source ||--o{ variant_edge : source_id
    word ||--o{ word_char : word_id
    glyph ||--o{ word_char : glyph_id
    glyph ||--o{ confusable : glyph_a
    glyph ||--o{ confusable : glyph_b

    source {
        TEXT id PK
        TEXT name
        TEXT license
        TEXT url
        TEXT version
        TEXT ingest_date
    }
    glyph {
        TEXT id PK
        TEXT char
        TEXT scripts
        INTEGER stroke_count
        INTEGER freq_rank
        INTEGER hsk
        TEXT definition
        TEXT cedict_defs
    }
    reading {
        TEXT glyph_id FK
        TEXT system
        TEXT value
        TEXT sense_hint
        INTEGER freq
        TEXT source_id FK
    }
    decomposition {
        TEXT glyph_id FK
        TEXT ids
        TEXT region
        TEXT source_id FK
    }
    glyph_outline {
        text glyph_id PK
        blob strokes "deflated coordinate deltas, see outlines.py"
        int meaning_strokes "bit per stroke of a meaning part"
    }
    component_use {
        TEXT glyph_id FK
        TEXT component_id
        INTEGER position
        TEXT function
        TEXT match_class
        REAL confidence
        TEXT resolution
    }
    claim {
        TEXT subject_id
        TEXT predicate
        TEXT value
        TEXT source_id FK
        TEXT source_ref
        REAL confidence
        TEXT retrieved_at
    }
    variant_edge {
        TEXT from_glyph FK
        TEXT to_glyph FK
        TEXT relation
        TEXT mapping_type
        TEXT sense_condition
        TEXT source_id FK
    }
    phonetic_series {
        TEXT component_id PK
        INTEGER member_count
        REAL reliability
        TEXT best_stratum
    }
    word {
        TEXT id PK
        TEXT simp
        TEXT trad
        TEXT pinyin
        TEXT defs
        INTEGER freq_rank
        INTEGER hsk
    }
    word_char {
        TEXT word_id FK
        TEXT glyph_id FK
        INTEGER position
    }
    word_id_alias {
        TEXT old_id PK
        TEXT new_id
    }
    sentence {
        TEXT simp
        TEXT zh
        TEXT en
        INTEGER tatoeba_id
        INTEGER quality
        INTEGER shown
    }
    component_gloss {
        TEXT component_id PK
        TEXT gloss
        TEXT source_id
        INTEGER support
        REAL agreement
    }
    confusable {
        TEXT glyph_a FK
        TEXT glyph_b FK
        TEXT kind
        TEXT diff
    }
```

## Design decisions

### Two databases, two drivers

`package.build_ids_db` copies cjkvi-ids decomposition rows into `ids.db`. `build_core_db` copies the other content tables into `core.db` and leaves those rows out of `decomposition` there. The GPL-2.0 rows stay in their own file. The breakdowns in `core.db` are still computed from them for most characters, which [ATTRIBUTIONS.md](ATTRIBUTIONS.md) covers. `HanziRepository` and `PackManager` open one driver per file. An `ATTACH` would stick to a single pooled connection, so anything that needs both files is merged in Kotlin. SQL cannot join across the two files.

### Structural fields merge; interpretations stay claims

`merge.resolve_decomposition` walks a fixed order: cjkvi-ids ahead of makemeahanzi, and within cjkvi-ids a script-matching region tag ahead of an untagged row. A decomposition whose parts are all encoded characters wins over a higher-priority row that bottoms out in an unencoded shape (`is_navigable`), because the character page has to be able to open the part. Simplified/traditional edges are the union of Unihan and OpenCC, classified as `merger`, `systematic`, or `irregular (unclassified)`. Component function and etymology text are `claim` rows with a `source_id`. So is `role_hint`: makemeahanzi's one-word note on what the meaning part lends each character (`{"component": "月", "hint": "flesh"}`), re-keyed after the Dong override to the component id the shipped `component_use` row carries (`radicals.role_hint_rows`). The app's meaning-family page groups a component's characters by it. `merge.py` does not vote them into one value. The pack is wider, and a disagreement stays visible on `component_use.resolution`. Word ids are a hash of the CC-CEDICT entry (`build.stable_word_id`), so they survive a rebuild from a newer snapshot; `word_id_alias` maps ids that did change (positional ones, and entries CC-CEDICT corrected, compared with the previous `core.db`) for the app to rewrite in user.db (`word_ids.py`).

### Outlines are coloured by role, not by dictionary radical

`outlines.py` marks the strokes that belong to a character's meaning part, taking the role from `component_use` and the strokes from makemeahanzi's `matches`. The dictionary radical would be the easier source and is the wrong part for 静, 靖 and 靓. When a meaning part cannot be located, or its strokes overlap a sound part, nothing is marked and the app draws the character in plain ink.

### Snapshots are immutable and self-describing

Each fetcher writes `data/snapshots/<source>/<version>/manifest.json` with url, version, license, `retrieved_at`, and a sha256 per file (`fetchers/common.py`). A version that already has a manifest is skipped unless `--force`. A rebuild does not re-download, and the license stored on the `source` row is the one recorded at fetch time. The cost is disk, and a build is only as new as the snapshots on disk. `fetch_all` leaves out TED2020 and the Dong lexicon, which are personal-build only; `build()` reads them when their snapshot directories exist.

### The content pack is replaced; user state is migrated

`package.py` sets `PRAGMA user_version = 1` and ships no migrations for the pack. `PackManager` copies `core.db` and `ids.db` out of assets and re-copies them when `BUNDLED_PACK_VERSION` changes. Learner state is a separate database; its upgrades are the numbered `.sqm` files next to `User.sq`. A pack update cannot carry a row-level delta. An archive built on the device survives a content swap.

### The pipeline stays on the standard library

Fetch, parse, merge, QA, and packaging import only the Python 3.12 standard library. GitHub-hosted sources are shallow-cloned by shelling out to `git` (`git_shallow_clone`). Nothing is installed before `python -m pipeline.build` or the pipeline tests. Each source's text format has a hand-written parser.

### QA fails closed on integrity and license

`qa.py` exits non-zero when a table is empty, a referenced row is missing, or a source license contains `NC`, `PRIVATE`, or `UNCONFIRMED` (`BLOCKED_LICENSE_MARKERS`). `package.py` applies the same checks itself: it stops on a broken build, and on a restricted license it writes the app's packs but not the open JSONL dump. The IDS parse rate and the diff against `build_stats.json` are printed and do not fail the run, so a shift in coverage of rare characters is left for a person to read. A green QA run is not a full review of the glosses.
