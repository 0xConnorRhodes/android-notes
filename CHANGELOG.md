# Changelog

## 2026-10-06 — notes: attach images to notes via S2 uploads

The editor toolbar gained an "Attach image" button (image icon, next to
Link). It opens the Android photo picker, uploads the picked file to S2
storage (`POST the configured upload endpoint` with the agent API
key, multipart field `file` — the same convention as the s2-storage
skill), and splices the returned content-addressed URL into the note as a
`[[https://files.example.com/agent/<sha256>.<ext>]]` org link on its own
line, so the existing Coil renderer shows it inline. Uploads run on a
caller-supplied scope that outlives the editor (app scope for the document
editor, viewModelScope for narrow), so closing the editor mid-upload still
lands the link through the app-scoped persist path; failures surface in
the banner line plus `image_attach_fail` telemetry. New `attach/AttachmentUploader.kt`
owns the upload (filename/extension resolution so S2 keeps a real image
extension, quoted-JSON response parsing). Unit tests:
`ui/editor/ImageInsertTest.kt`.


## 2026-09-19 — notes: autocorrect-on-Enter no longer breaks list continuation

Gboard delivers Enter-with-autocorrect as one edit that rewrites the last
word ("ipad" → "iPad") and appends the newline, with the composing span
already cleared. `parseEnterInsertion` rejected any pre-newline text that
differed from the deleted text, so the bullet/checkbox prefix was never
spliced onto the new line (telemetry `list_cont_miss`: `pad`→`Pad\n`,
`viuld`→`could\n`). The pre-newline-equality check is gone (Enter evidence
is now a single newline with only horizontal ws after it) and
`detectNewlineInsert` gained a diff-hunk fallback guarded to newline-count
+1, so normal typing never diffs. Multi-line pastes are still rejected.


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
