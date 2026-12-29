# CLAUDE.md — Hanzi Dictionary

Offline-first Android Chinese-character dictionary + an open data pipeline that builds its
content pack. Personal, single-user project (apply the small-project review lens: simple
code wins; scale/availability/multi-user concerns don't apply). Remote is
`ethanez713/hanzi-dictionary` on GitHub. The code, schema and docs are published; built
content packs never are — TED2020 (CC BY-NC-ND) and Dong Chinese data are personal-build-only.
This file is published too: personal or machine-specific notes go in the gitignored
`CLAUDE.local.md`, which Claude Code loads right after it.

Authoritative spec: `docs/hanzi-dictionary-spec-v1.md`. Data provenance/licensing:
`docs/ATTRIBUTIONS.md` + `LICENSES/`.

## Placement

- `pipeline/` is Python and **stdlib-only**.
- `:core` is pure Kotlin with no Android deps. **Put logic there, not in the UI or a provider**,
  so it can be tested without a device.

## Build / test / run

Always `source ~/android-tooling/env.sh` first (JDK 17 + Gradle + SDK on PATH). This box has
no Android Studio; builds are CLI.

```bash
# From anywhere; -p points gradle at app/
source ~/android-tooling/env.sh
app/gradlew -p app :core:test                       # fast, pure-JVM unit tests — run these
app/gradlew -p app :core:test :androidApp:assembleDebug   # full build + tests
```

- `:androidApp:assembleSample` builds the app under its own id with invented data; `SampleActivity`
  lists the states it can be put in. Anything that grades, archives, deletes or scans is tried
  there, and README screenshots come from it.
- Add a `:core` test for any new transition; they run on real fixtures with no device. Don't boot
  the emulator for logic checks.

## The data pack (core.db / ids.db)

The app ships a **prebuilt, read-only** content pack as an asset and copies it into the
databases dir on first run (`PackManager`). It is **never migrated** on-device — a new pack
fully replaces the old one.

- Rebuild: source snapshots live in `pipeline/data/snapshots/` (gitignored). Then, with the
  venv active from `pipeline/`: `python -m pipeline.build && python -m pipeline.package`, and
  copy the output over the bundled assets:
  `cp data/build/{core,ids}.db ../app/androidApp/src/main/assets/`.
- **Stop the Gradle/Kotlin daemons before rebuilding the pack** (`app/gradlew -p app --stop`;
  `pkill -f KotlinCompileDaemon`). The build peaks around 2.5 GB and this box has 6.6 GB —
  with the daemons resident it gets OOM-killed, and the kill is *silent* under a pipe, so
  `package` will happily reship the previous `hanzi.db`. If a rebuild seems to change
  nothing, that's what happened: check the build actually printed its row counts.
- **`app/androidApp/src/main/assets/*.db` are GITIGNORED** (rebuild them, don't commit them).
- After changing pack *content or schema*, **bump `BUNDLED_PACK_VERSION` in `PackManager.kt`**
  so installed apps re-copy it.
- **Word ids are content hashes** (`stable_word_id` in `build.py`: "w" + 12 hex of
  simp|trad|pinyin), because user.db stores them and positional ids re-pointed every list and
  schedule whenever a rebuild's input changed. The pack's `word_id_alias` maps replaced ids
  to current ones, and `migrateWordIds` rewrites user.db on pack open. It holds the positional ids
  (right only for `POSITIONAL_ID_CEDICT`) and, because a corrected pinyin changes the hash, whatever
  `word_ids.py` carries over from the previous `data/build/core.db`. **Keep that file between
  builds**: without it a CC-CEDICT refresh orphans saved words, and heed the build's `word ids:`
  warnings. Never hard-code a word id in a test.
- The FTS tables use `tokenize="unicode61 remove_diacritics 2"`: the default folding leaves the
  toned ü (ǖǘǚǜ) alone, and "nv"/"lv" then find nothing. `SearchTest` mirrors the definition.
- Adding a **table/column to the pack** means editing **both** `pipeline/schema.sql` **and**
  the app's `Hanzi.sq` (keep them in sync), and adding the table to `core_tables` in
  `package.py`. `SCHEMA_USER_VERSION` stays **1** — the read-only pack has no migrations, so
  the SQLDelight schema version doesn't move when you add `CREATE TABLE` statements.
- `HanziRepository` opens `core.db` and `ids.db` as **two separate SQLDelight drivers, never
  ATTACHed** (ATTACH doesn't survive Android/JDBC connection pools; also keeps the GPL `ids`
  layer physically separate per spec §15). FTS5 needs the **requery** SQLite driver
  (framework SQLite lacks fts5 on many devices) — that's why `PackManager` passes
  `RequerySQLiteOpenHelperFactory`.

## The user DB (user.db) — this one DOES migrate

Writable user state (archive, lookup history, photo finds, study lists, FSRS card state).
Opened with `UserRepository.Schema`; **SQLDelight runs the `.sqm` migrations on open**, so an
installed app upgrades in place. Schema version = number of `.sqm` files + 1.

- **Migrations must be additive and never lose user data** (archive/lists built by hand are
  irreplaceable). Add a numbered `N.sqm` (e.g. `2.sqm`: `ALTER TABLE … ADD COLUMN …`) and
  update the `CREATE TABLE` in `User.sq` for fresh installs. `StudyRepositoryTest`'s
  migration test upgrades a hand-built v1 DB through to the current version — keep it green.

## Design: ink on scroll paper

- **One palette, in `ui/Theme.kt`** (`Ink.colors`, light and dark), copied by hand into
  `res/values{,-night}/nudge.xml` for the widget and the reminder and into `themes.xml` for the
  launch window: change them together. No `Color(0x…)` in a screen. Everything is warm: no blue,
  links included.
- **Red means the part that gives the meaning, plain ink the part that gives the sound, brown is
  pinyin.** Red also carries the one primary action, "Again" and a high miss rate, never decoration.
  Every state is said in words or a mark as well as colour; text keeps 4.5:1.
- **Piazzolla SemiBold** for titles, headings and pinyin; **Instrument Sans** for everything else;
  Chinese through `Hanzi`/`withCjk`, never a bare `Text`. A large single character is drawn from
  its brush strokes (`BrushGlyph`), falling back to the font when the pack has no outline.
- **Build from `ui/Parts.kt`** (`InkScreen`, `ScreenHeader`, `Panel`, `StateRow`, `InkButton`,
  `InkMenu`, `InkDialog`, `Segmented`…). Corners are 4dp for panels, 6dp for controls. Rows are
  36–48dp with 12dp side padding, every tap target at least 40dp. Icons are Lucide drawables.
- **Dense and plain.** Labels are nouns and figures, buttons are verbs; no headline sentences,
  slogans or illustrations. Study and lookup pages show no scheduling figures: the Study header's
  "N left" is the only status there, and nothing on a card ever says new, due or ahead. Streak,
  goal, heatmap and mastery belong to the Library.
- **The background is one solid colour.** No grain, mottling, gradient or vignette, however faint:
  texture behind text distracts the reader. The paper is in the colours alone.

## Conventions & patterns (match these)

- **Gesture grammar, app-wide:** right = affirm (knew it / add / archive), left = negative
  (didn't know / remove), up = skip. Swipes are hand-rolled in `ui/Swipe.kt`
  (`SwipeRow`/`SwipeCard`) on `detectDragGestures` because Material3 here is **1.2.1** (no
  `SwipeToDismissBox`) — **do not "fix" this by bumping the compose BOM**. `SwipeCard` is a
  2D drag (horizontal = graded verbs, vertical-up = skip); every swipe also exposes a
  TalkBack `CustomAccessibilityAction`.
- **The list-detail screen (`ListDetailScreen`) has no swipes at all** — it was too easy to
  fire one by accident while scrolling. Changes go through an explicit edit mode (three-dots →
  Edit): a checkbox per row and a bottom bar with bulk Archive / Remove, each with an Undo
  snackbar. Don't bring `SwipeRow` back there.
- **Two grades and a skip, by swipe or button.** Again, Skip and Knew sit under the practice card
  and do exactly what left, up and right do; the card's menu and Settings hide them, and the
  swipes work either way. **No Hard/Easy anywhere** (`Fsrs.kt` implements all four ratings; the UI
  only ever emits `AGAIN` and `GOOD`). The widget and the reminder offer the same two grades. A
  grade can be undone from the Study header until the card is graded elsewhere (`undoGrade`).
- **Three tabs, and a lookup is a layer over one of them — never a destination.** `AppRoot`
  holds `Tab.STUDY/DICTIONARY/LIBRARY`, a `LookupStack` per tab, and one `AppOverlay`
  (Settings / Archive / ListEdit) above them all; there is no nav graph and no back stack.
  Tapping a component tile, word row, search result or photo tile pushes a level onto that
  tab's lookup sheet, which covers the tab and carries its own trail and a way back to the suspended card.
  System back pops a trail level, then dismisses the sheet — it never leaves the tab. A
  surface that needs the whole screen is an `AppOverlay`, not a fourth tab.
- **The practice card uses structure, not headings.** Its front is the character alone on
  a plain panel, with no ornamental border. The card turns over like a physical one
  (`FlipLeaf`): the back has the character small in the top corner beside the answer, then bands split
  by hairlines: components, senses, words, sentences. Don't add
  section labels. The back scrolls and is meant to fill: `CARD_WORDS`/`CARD_SENTENCE_LIMIT` cap
  what a dense character can pour out rather than setting a target, and dead space under a
  truncated card is a bug.
- **Which flashcard is on screen is a *pin*, not composable state** (`CardPin` +
  `deckOpenedAt` in `:core`, held on `HanziApp` for the life of the process). Decks get rebuilt
  constantly — a photo find filed, a list switched, the screen disposed when you open a
  character page — and re-dealing the top card each time made looking a card up lose it. Any
  surface that resumes on a particular card does it by setting the pin; don't add deep-link
  args for it. While a card is suspended, the way back to it is the lookup sheet's return
  chip.
- **An arriving intent wins, and a stale return resets.** A widget tap sets the pin *and*
  bumps `studyResumeToken`, which is what `PracticeScreen` keys its deck reload on — without
  the token an already-active list leaves the old card sitting under the correctly-opened
  sheet. `isStaleSession` in `:core` (30 min, checked in `MainActivity.onStart`) clears the
  pin, the query, both lookup stacks and the overlay, and lands on Study. Intent handlers are
  declared *after* that reset effect in `AppRoot` so an arriving intent has the last word.
- **A component card opens the family of the job its part does in that character** — the sound
  part of 请 opens 青's sound series, the meaning part opens 讠's meaning family
  (`familyRoleOf` in `:core`; `LookupEntry.role`/`fromGlyphId` carry it). The component's own
  character is the "Open character page" link at the head of that page; a part with no sound or
  meaning role opens its character directly. Don't route the card back to the character page.
- **The family page (`ComponentFamily.kt`) is a reading surface and ignores study state** — no
  known-first ordering, no archive or deck markers, no counts. Its Study button deals the side
  shown. Members are HSK characters ordered by the
  corpus rank of their commonest word, nothing else. Sound groups are toneless syllables;
  meaning groups are makemeahanzi's per-character hints, which ship as `role_hint` claims
  (`radicals.role_hint_rows`) because the Dong override replaces the claim that used to carry
  them. A part with one meaning is one plain list — don't invent sub-uses. `HINT_SYNONYMS` is
  for outright synonyms only (person/people), not real differences (tree/wood, heart/mind).
- **The Dictionary tab's inbox feed keeps its scroll position in its own anchor**, not in `LazyListState`'s
  saved state: returning re-runs the photo scan, so the list is empty when the state restores
  and the index clamps to 0. `SearchScreen` re-applies a saved index/offset once `photoFinds`
  is non-null, and only records the position after that — don't "simplify" it back.
- **After any user-state mutation that changes what's due, poke the widget**
  (`PracticeWidgetUpdater.refresh(context)`) — otherwise a placed widget goes stale.
- **An Undo must undo exactly what the tap did.** Archive through `StudyRepository.archive` /
  `archiveAll` and undo with `undoArchive(s)` (they keep the schedule `setKnown` discards); add
  with `addToListIfAbsent` and offer no Undo when it added nothing. `setKnown(false)` is the
  deliberate Unarchive, which starts the item fresh.
- **Study re-reads its deck** (bumps `studyResumeToken`; `PracticeState.refreshed` keeps the card
  on screen and the session's order) on return to
  the foreground, when its lookup sheet closes, on the stale reset, and when any overlay closes
  — every overlay closes through `closeOverlay()` in `AppRoot`, which also refreshes Library.
- **Widget and reminder grade taps carry the item they were drawn beside** (in the PendingIntent's
  data URI, so `FLAG_UPDATE_CURRENT` can't rewrite it) and are dropped if the card has moved on;
  neither grades an item archived since it was dealt.

- **The study-reminder notification is the widget, enlarged — same verbs, same hand-off.** Again and
  Knew grade in place through `NudgeReceiver` (`origin = 'notification'`); Reveal, or tapping the
  card, opens it through the *widget's*
  intent extras (`EXTRA_PRACTICE_ITEM`/`_KIND`), plus `EXTRA_PRACTICE_SHEET = false` so it lands on
  the revealed flashcard alone rather than the widget's lookup sheet over it. The channel is
  `IMPORTANCE_LOW` with vibration/sound off (channel settings are frozen once created — change
  the id to change them). It must be a direct activity PendingIntent — Android 12+ blocks trampolines. A reminder
  is *open* until nothing is owed (deck minus ahead): `shouldNudge` opens it, `shouldReshow` brings an
  open one back after a swipe-away (interval, default 4 h, both modes) and `MainActivity` hides it
  only while the app is foregrounded; the hourly `NudgeWorker` only gathers inputs. A
  notification layout is `RemoteViews`, so the widget's whitelist-of-view-classes rule applies.
  **Widget and reminder wear the app's design:** colours from `nudge.xml`, and every text run and
  character drawn by `CardArt` as a tinted alpha-mask bitmap, since RemoteViews TextViews only get
  system fonts. Keep those bitmaps small: they ride the ~1 MB binder parcel of every notify().
- **Engagement mechanics are display-only.** The streak, daily goal, heatmap, milestones and
  the evening streak reminder read `review_log` through `Streak.kt` (a study day is ≥1 review with
  `origin <> 'triage'`) and never feed scheduling or gate a card. The reminder stays on the silent
  `IMPORTANCE_LOW` channel. Constants are anchored in `docs/research/engagement.md`; change them
  there, with a reason.
- **Never treat one correct answer as "learned".** Readiness to archive lives in `Mastery.kt` and
  is built from the graded history (streak on *distinct days*, gap before the latest success, FSRS
  stability, lapses); its constants are documented judgement calls anchored to
  `docs/research/flashcard-retirement.md` — change them there, with a reason. The app only
  *suggests* (tags, a filter, an evidence line); archiving stays the user's swipe. Rows with
  `origin = 'triage'` are self-reports, not retrievals: mastery and the recent-accuracy gate both
  exclude them.
- **Retirement goes through the final check, and the test is the long-gap proof.** `FinalCheck.kt`
  gates a candidate until a pass would itself be evidence — never a same-day retest — and a
  sitting also spot-checks the archive, weighted by predicted forgetting. Archiving deletes
  `card_state`, so an archived word's memory is rebuilt from its newest `review_log` row; keep
  that row's post-review stability trustworthy. Origins `final` and `audit` are real retrievals
  and count toward mastery. Constants are anchored in `docs/research/flashcard-retirement.md` §F.
- **The thin-deck rule decides when the app prompts for new words** (`newWordGap` in
  `DeckHealth.kt`). The prompt appears on Study, and the card's menu
  always has "Add new words", which opens the same triage
  sized by the user's batch setting (`AppSettings`). Triage right is "know, don't add to deck":
  it archives the word ungraded, and the archive spot-check tests the claim. This is the reverse
  of the photo feed, where right adds.

### Home-screen widget — platform constraints that bite

- **`RemoteViews` gets taps only — no gestures/drag.** The app's swipe verbs become tap
  zones (✗ for Again, ✓ for Good, and the card, which flips then opens).
- **`RemoteViews` inflates only a whitelist of view classes.** A bare `<View>` throws
  `Class not allowed to be inflated` → launcher shows "Couldn't add widget." Use
  `TextView`/`ImageView`/`LinearLayout`/etc. only.
- **You cannot trigger the widget from the shell** (`APPWIDGET_UPDATE` is a protected
  broadcast → `SecurityException`). Verify by having the user place it, then read
  `shared_prefs/practice_widget.xml` and `review_log.origin='widget'` via `run-as`.
  The one exception is its **middle-tap hand-off to the app**, which is an ordinary activity
  intent and can be fired directly: `adb -s <dev> shell am start -a android.intent.action.VIEW
  -n com.hanzidictionary.app/.MainActivity --es practice_item U+597D --es practice_kind
  character`. Confirm with `dumpsys activity activities | grep ResumedActivity`.
- All widget card/reveal logic is the pure `WidgetState` state machine in `:core`
  (unit-tested); `PracticeWidgetProvider` only does prefs + RemoteViews + the FSRS write.

### Kotlin gotcha

Cross-module smart-cast: a nullable property on a `:core` data class won't smart-cast in
`:androidApp` after a null check — copy it to a local `val` first
(`val c = prev.card; if (c != null) c.item …`).

## Deck / scheduling model (spec §17)

Scheduling is **FSRS-6** in `core/Fsrs.kt`, hand-ported from published formulas (pinned by a
golden test). **Do not vendor `open-spaced-repetition/FSRS-Kotlin` — it has no LICENSE.**
Deck order (`StudyRepository.buildDeck`): **new cards first** (they need a first look to gain
any signal; capped at `NEW_PER_DAY=15`, which is the safety valve against review debt), then
**due** by ascending predicted recall, then **ahead** (practice-ahead top-up). New-card
*presentation* order is shuffled per session; due/ahead stay recall-sorted (the proven part —
don't shuffle them; tests assert the order). The home-screen widget mirrors this via
`selectWidgetCard`.

## Local model (sentence scoring)

The pipeline scores sentences on the local Ollama model (`pipeline/pipeline/score_sentences.py`);
the model name lives in that file. The pick is the largest Qwen-line model that fits the
RTX 3050's 6 GB. The open-weight frontier moves faster than this file, so before a long or
quality-sensitive scoring run, `ollama list` prints each model's age: if the one in use is
more than ~6 months old, compare it against <https://ollama.com/library> for a newer
generation that fits in 6 GB, then `ollama rm` whatever it supersedes. Cached scores are
comparable only within one model: record which model produced them and re-score after a
swap rather than mixing two models' judgements.
