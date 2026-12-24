# Pipeline

Builds the app's content pack from open data. Python 3.12, standard library only.

```bash
python3 -m fetchers.fetch_all    # snapshots into data/snapshots/
python3 -m pipeline.build        # data/build/hanzi.db
python3 -m pipeline.qa           # full QA report
python3 -m pipeline.package      # data/build/{core,ids}.db, hsk-levels.json, hanzi-dataset.jsonl
python3 -m unittest discover -s tests
```

The stages, the schema and the design decisions are in [docs/PIPELINE.md](../docs/PIPELINE.md),
and the source licenses in [docs/ATTRIBUTIONS.md](../docs/ATTRIBUTIONS.md). Each module's
docstring says what it owns.

- `fetchers/`: one module per source, on the shared helpers in `common.py`. Fetches are
  skipped when the snapshot exists; `fetch_all --force` repeats them.
- `pipeline/`: parsers, entity resolution, merging, the phonetic detector, look-alikes, the
  build, QA and packaging.
- `pipeline/score_sentences.py` rates example sentences on a local Ollama model. It is
  optional and takes hours; see [docs/sentence-quality-filter.md](../docs/sentence-quality-filter.md).

The look-alike pairs are cached in `data/derived/lookalikes.tsv` and derived once per Unihan
snapshot, because computing them inline pushes the build past the memory of a small machine.
