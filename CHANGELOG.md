# Changelog

## 2026-09-13 — case cycling for selections: toolbar "Aa" button

Selecting text in the notes editor and tapping the keyboard's shift key did
nothing (in other apps it cycles all lower → Capitalized Words → UPPER).
Root cause: the keyboard recapitalizes selections through four
InputConnection edits, and Compose's legacy text field (the editor is a
transparent `BasicTextField` under a colored overlay) can hide its selection
from the IC and drop mid-sequence edits — every failure mode is silent.
Full write-up: `$home_repo/apps/android/learnings/shift-recapitalization-request-key.md`.

### What changed

- **Toolbar "Aa" button** in the editor: cycles the selection's case
  (lower → Capitalized Words → UPPER) with any keyboard, Gboard included.
  This is the Gboard-compatible affordance — Gboard does shift-tap
  recapitalization itself over the IME protocol, which Compose's field breaks
  silently, and an editor that receives nothing cannot react to the shift
  tap.
- Keyboard (`my_keyboard_l`, fork users only): on every recapitalization
  attempt the IME also sends a synthetic `KEYCODE_PICTSYMBOLS` tap as a
  "recapitalize selection" request before its IC edits. Editors that ignore
  it are unaffected; `OrgEditor` consumes it so shift-tap works there too.
- `ui/editor/Recapitalize.kt` mirrors the keyboard's RecapitalizeStatus
  carousel; covered by `RecapitalizeTest.kt` (pure JVM, no gradle needed).

## 2026-09-13 — narrow editor can never silently drop typed text

Session: `recover-conscience-note` (devsession mh8but). Root incident: the
penance notes typed after ***REMOVED***
a 2026-09-12 evening (the assigned prayers + a scratch note) were typed into the narrow editor on
`* next` and lost — 21 consecutive `note_narrow_save_refused` telemetry
events, zero user-visible signal, buffer discarded on editor close.
Full write-up: `$home_repo/apps/android/learnings/silent-narrow-refusal-data-loss.md`.

### What changed

**1. Refusal made visible (first patch, superseded by 2)**

- `OrgEditor` gained an optional `banner: String?` param — an error-colored
  line rendered above the editor text.
- `NarrowScreen` passes `state.error` as that banner while editing (the
  underlying view isn't composed while the editor is up).

**2. Slot splice — refusals eliminated (the real fix)**

- `spliceSectionEdit` rewritten in `org/OrgTreeUtils.kt` as a span
  replacement: the buffer replaces a path-addressed slot in the parent doc
  (Emacs narrow-to-region semantics). New pieces:
  - `OrgDocument.pathTo(node)` — identity path of a node (child indices).
  - `OrgDocument.replaceSlot(parent, index, nodes)` — rebuild ancestors,
    replace one child with a node list; other paths stay valid.
  - `NarrowSlot(parent, index, level)` — the editor's splice anchor,
    captured once on first autosave, cleared on remote reload.
- Buffer shapes that used to be refused now all save:
  - extra top-level headlines → splice in as siblings at the section's depth;
  - deleted headline → section degrades to slot text (belongs to the
    section above); view reports "saved without a headline";
  - blank buffer → section deleted.
- Whole subtrees re-level together (delta shift), fixing the old bug where
  only the top headline was re-leveled and a child could become a sibling.
- Why path-addressed, not node identity: identity anchors die on every
  rebuild, and re-resolved identities drift once the buffer isn't exactly
  one section — merged prologue text duplicated on every resave
  (regression test `headlinelessResaveDoesNotDuplicate`).
- Remaining null return (stale slot after external restructuring) keeps the
  buffer in the editor with an error banner +
  `note_narrow_save_stale_slot` telemetry. `note_narrow_save_refused` is
  gone. Save exceptions now set `state.error` too.

### Behavior contract

The editor is never the only copy of typed text, except within the 500 ms
autosave debounce. Whatever the buffer holds is what the section's span in
the file becomes — nothing is refused for shape.

### Verification

- JVM harness (no gradle; recipe in
  `$home_repo/apps/android/learnings/jvm-parser-test-without-gradle.md`): 9 assertions over
  `org/*.kt` — all pass.
- `SpliceSectionEditTest` rewritten for the new contract
  (`./gradlew :app:test` on a builds-enabled machine).
- No APK built this session (devsession builds off).
