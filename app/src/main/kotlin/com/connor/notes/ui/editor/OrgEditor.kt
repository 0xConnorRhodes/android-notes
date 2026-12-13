package com.connor.notes.ui.editor

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.net.Uri
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.connor.notes.BuildConfig
import com.connor.notes.NotesApp
import com.connor.notes.attach.AttachmentUploader
import com.connor.notes.attach.attachEachInOrder
import com.connor.notes.data.ToolbarButton
import com.connor.notes.data.ToolbarConfig
import com.connor.notes.org.EditorFoldProjection
import com.connor.notes.org.EditorFoldState
import com.connor.notes.org.FoldHeading
import com.connor.notes.org.guardFoldEdit
import com.connor.notes.org.revealFoldState
import com.connor.notes.org.unfoldForRange
import com.connor.notes.org.HeadingTags
import com.connor.notes.org.buildEditorFoldProjection
import com.connor.notes.org.charOffsetOfSourceLine
import com.connor.notes.sendtoagent.NoteSendContext
import com.connor.notes.sendtoagent.SendToAgentOverlay
import com.connor.notes.sendtoagent.SendToAgentToolbarButton
import com.connor.notes.sendtoagent.rememberSendToAgentController
import com.connor.notes.org.sourceLineAtChar
import com.connor.notes.telemetry.Telemetry
import com.connor.notes.ui.NoteSearchOverlay
import com.connor.notes.ui.PullSearchPill
import com.connor.notes.ui.document.OrgColors
import com.connor.notes.ui.document.orgColors
import com.connor.notes.ui.pullToSearch
import com.connor.notes.ui.rememberPullToSearchState
import com.connor.notes.ui.titlePullToSearch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Calendar

/** A reusable, full-screen org plain-text editor with a Flutter-parity
 *  formatting toolbar and live org syntax highlighting (colored overlay behind
 *  a transparent [BasicTextField] — the field owns the caret/selection, the
 *  overlay owns the color). Used by both the document editor and the
 *  narrow-section editor.
 *
 *  Autosave-only: every text change streams to [onChange] (the parent owns
 *  debounced persistence); closing the editor just calls [onClose]. There is
 *  no Save button and no discard guard — same UX as the original's editor.
 *
 *  [autoFocus] requests focus + shows the IME once on open — reserved for
 *  notes just created in-app. [initialCaret] places the caret (e.g. after a
 *  task seed's `- `); `-1` leaves the default (start of buffer).
 *  [initialScrollLine] is the 0-based source line to pin to the top of the
 *  viewport on open (`-1` stays at the top). Closing reports that same kind
 *  of line — the source line currently at the top — so view mode can show
 *  the same text. [textScale] applies the settings' text-size multiplier to
 *  the editor text
 *  (same as the viewer), keeping the transparent field and colored overlay
 *  metrically identical. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OrgEditor(
    initialText: String,
    title: String,
    onClose: (scrollLine: Int) -> Unit,
    onChange: (String) -> Unit,
    autoFocus: Boolean = false,
    initialCaret: Int = -1,
    /** 0-based source line to align to the top on open. -1 keeps the default
     *  (top of the buffer, caret-follow enabled immediately). */
    initialScrollLine: Int = -1,
    /** Screen Y (px, window coordinates) at which the [initialScrollLine]'s
     *  top sat in view mode, for the double-tap entry: when >= 0 the
     *  initial scroll keeps that line at that exact screen Y instead of
     *  pinning it to the top of the viewport. -1 pins to the top (the
     *  Edit button's behavior). */
    initialAnchorY: Int = -1,
    /** Heading fold state to open with (carried from view mode; a heading
     *  folded there starts folded here). Toggles are reported through
     *  [onFoldStateChange] so the host can carry them back to view mode. */
    initialFoldState: EditorFoldState = EditorFoldState.NONE,
    /** Called with the current fold state on open and after every fold
     *  toggle. Null for hosts that do not track folds (capture editor). */
    onFoldStateChange: ((EditorFoldState) -> Unit)? = null,
    /** Whether the buffer's first heading may show a fold chevron. The
     *  narrow (section) editor passes false: its root heading is the
     *  narrowed section itself, which always stays expanded there, and
     *  the host's fold write-back skips the root, so a root chevron
     *  would toggle a fold that silently vanishes on close. */
    foldRootHeading: Boolean = true,
    textScale: Float = 1f,
    /** Persistent warning line above the text (e.g. save-refused notice).
     *  Null hides it. */
    banner: String? = null,
    /** Scope that outlives this screen for image-attachment uploads, so an
     *  upload in flight when the editor closes still lands its `[[url]]` in
     *  the note via [onChange] (the caller's persist path is app-scoped).
     *  Null falls back to a composition scope. */
    attachScope: CoroutineScope? = null,
    /** Note-switcher search: pull down at the top of the text (or on the
     *  title bar) opens the same overlay as the viewer; picking a note calls
     *  this with the note's path (the caller navigates — the editor flushes
     *  its autosave first). Null (section/capture editors) disables the
     *  gesture entirely. */
    onOpenNote: ((String) -> Unit)? = null,
    /** Create-from-search in that overlay: same shared create flow as
     *  the files screen; picking create calls this with the new note's
     *  path (the caller navigates to document + editor). Null with
     *  [onOpenNote] null disables it. */
    onCreateNote: ((String) -> Unit)? = null,
    /** Link picker (Option A): directory of all notes and the current
     *  note's root-relative path, for computing relative file links.
     *  Null directory disables the picker; the Link button then keeps
     *  its old URL/description behavior (narrow/capture editors). */
    linkNotesDir: File? = null,
    linkCurrentPath: String = "",
    /** Toolbar customization snapshot (order, hidden buttons, whole bar).
     *  Hosts pass the live prefs value so a settings change recomposes an
     *  already-open editor's bar immediately. */
    toolbar: ToolbarConfig = ToolbarConfig(),
    /** Send to Agent (document editor only): builds the note context
     *  from the live buffer text + selection at gesture start. Null
     *  (narrow/capture editors) hides the snowflake button. */
    sendContext: ((text: String, selectionStart: Int, selectionEnd: Int) -> NoteSendContext)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = orgColors()
    // Pull-to-search, same state machine + affordance as the note views
    // (ui/PullToSearch.kt): at-top overscroll of the text area and a drag
    // on the title bar both fill it.
    var noteSearchOpen by remember { mutableStateOf(false) }
    val pullSearch = rememberPullToSearchState { noteSearchOpen = true }
    val startCaret = remember(initialText, initialCaret) {
        if (initialCaret < 0) 0 else initialCaret.coerceIn(0, initialText.length)
    }
    var fieldValue by remember {
        mutableStateOf(TextFieldValue(initialText, TextRange(startCaret, startCaret)))
    }
    // Fold state (concept A): the field keeps the full source text; a
    // VisualTransformation below projects it to the visible lines only.
    // An initial caret inside a folded section unfolds that section —
    // the caret must never start somewhere it cannot be shown.
    var foldState by remember {
        mutableStateOf(run {
            var s = initialFoldState
            if (startCaret > 0) {
                val p = buildEditorFoldProjection(initialText, s)
                // Reveal loop: a caret inside a folded child of a folded
                // parent needs every hider unfolded, not just the outer.
                s = revealFoldState(s, p, p.sourceLineOf(startCaret))
            }
            s
        })
    }
    val projection = remember(fieldValue.text, foldState) {
        buildEditorFoldProjection(fieldValue.text, foldState)
    }
    LaunchedEffect(foldState) { onFoldStateChange?.invoke(foldState) }

    /** The selection invariant: no part of [this] value's selection may
     *  sit inside a fold's hidden span. Values restored wholesale (undo /
     *  redo history) or about to feed a source-coordinate consumer (a
     *  toolbar transform, a snippet insert) can carry a selection that
     *  was legal when it was stored but points into now-hidden text;
     *  rather than editing hidden text invisibly, unfold the sections
     *  hiding the selection and keep it. Returns the value to use
     *  (unchanged when the selection is fully visible). */
    fun TextFieldValue.withVisibleSelection(): TextFieldValue {
        val p = buildEditorFoldProjection(text, foldState)
        if (!p.rangeTouchesHidden(selection.start, selection.end)) return this
        foldState = unfoldForRange(foldState, p, selection.start, selection.end)
        return this
    }
    // Declared before onType so the debug trace below can capture it.
    val scrollState = rememberScrollState()
    // Screen Y of the text viewport's top edge (window coordinates),
    // measured on the text area's outer Box; the double-tap anchor math
    // needs it to place a line at an absolute screen Y.
    var viewportWindowTop by remember { mutableStateOf(-1) }
    // Extra bottom padding grown on demand for an anchored open: a short
    // note's scroll range is only ~22px (the text area is min-height
    // filler), far less than the scroll an anchor can need, so the range
    // is extended by exactly the deficit. Invisible in practice: it only
    // lengthens the blank area below the text, which already fills the
    // viewport.
    var anchorExtraBottomPx by remember { mutableStateOf(0) }
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    // Raise the soft keyboard only for freshly created notes (caller sets
    // autoFocus). Existing notes keep the previous tap-to-edit behaviour.
    LaunchedEffect(autoFocus) {
        if (autoFocus) {
            runCatching { focusRequester.requestFocus() }
            keyboard?.show()
        }
    }

    // Undo / redo with simple time-based coalescing of contiguous typing.
    val undoStack = remember { mutableListOf<TextFieldValue>() }
    val redoStack = remember { mutableListOf<TextFieldValue>() }
    var lastPushMs by remember { mutableStateOf(0L) }
    val canUndo = undoStack.isNotEmpty()
    val canRedo = redoStack.isNotEmpty()

    // --- IME echo-revert guard -------------------------------------------------
    // Accessibility-style whole-buffer commits (ACTION_SET_TEXT from dictation
    // apps such as the dictation driver) travel through the IME session as
    // DeleteAll+CommitText. The keyboard's own mirror of the field is stale
    // after that, and it re-commits the pre-edit buffer a few milliseconds
    // later, reverting the insertion (the "dictated text lands at the wrong
    // position" bug). Such an echo arrives as an onValueChange whose text is
    // byte-identical to the buffer BEFORE the change the field just applied.
    //
    // The v106 fight (2026-11-26, "weekly groceries.org"): the old guard armed
    // on EVERY accepted keystroke and stayed armed while it kept rejecting, so
    // a stale Gboard mirror re-committed the same pre-keystroke buffer every
    // ~170 ms and every attempt was rejected (and telemetered) for the whole
    // 1 s window, then re-armed by the next keystroke. The user's keystrokes
    // never landed; that churn was the visible lag. Two changes break it:
    // (1) [EchoRevertGuard] is armed only for accessibility-shaped commits
    // (see [shouldArmEchoGuard]), never for a single-character keystroke or a
    // continueList rewrite; (2) the first rejection latches the echo text for
    // the rest of the window, and repeats are handled as selection-only
    // updates (keep the text, take the caret) with no further telemetry, so a
    // repeating echo can neither revert the edit nor spin the reject path.
    val echoGuard = remember { EchoRevertGuard() }

    fun noteAppliedChange(beforeText: String) {
        echoGuard.arm(beforeText, System.currentTimeMillis())
    }


    fun pushHistory() {
        undoStack.add(fieldValue)
        if (undoStack.size > 300) undoStack.removeAt(0)
        redoStack.clear()
    }

    // Caret-follow stays off until the user actually moves the caret when we
    // opened already scrolled: otherwise the caret (still at offset 0) would
    // yank the viewport back to the top the moment layout arrives.
    var followCaret by remember { mutableStateOf(initialScrollLine < 0) }

    fun onType(tv: TextFieldValue) {
        if (BuildConfig.E2E) {
            Log.d(
                SCROLL_TRACE_TAG,
                "onType in ${fieldValue.selection.start}-${fieldValue.selection.end} -> " +
                    "${tv.selection.start}-${tv.selection.end} len=${tv.text.length} " +
                    "scroll=${scrollState.value}",
            )
        }
        followCaret = true
        if (tv.text != fieldValue.text) {
            val now = System.currentTimeMillis()
            // A keyboard-side echo of a just-applied accessibility edit (see
            // the guard notes above). The first echo is rejected and
            // telemetered once; repeats inside the window are latched and
            // handled as selection-only updates, so a keyboard that keeps
            // re-committing its stale mirror cannot spin a reject fight.
            when (echoGuard.onIncoming(tv.text, now)) {
                EchoRevertGuard.Decision.REJECT -> {
                    Telemetry.event(
                        "ime_echo_revert_rejected",
                        mapOf("ms_after" to echoGuard.lastRejectMsAfter(now), "len" to tv.text.length),
                    )
                    fieldValue = echoSelectionOnly(fieldValue, tv)
                    return
                }
                EchoRevertGuard.Decision.SUPPRESS -> {
                    fieldValue = echoSelectionOnly(fieldValue, tv)
                    return
                }
                EchoRevertGuard.Decision.PROCEED -> Unit
            }
            // Fold guard: an edit whose removed range touches a fold's
            // hidden span (backspace / delete at a fold seam, typing over
            // a selection that crosses a fold) would delete hidden text
            // the user cannot see. Never apply it as-is: drop the edit,
            // unfold the intersected sections, and put the caret at the
            // boundary the user was editing at, so a repeated keystroke
            // acts on now-visible text. No text changed, so no history
            // entry and no autosave.
            guardFoldEdit(fieldValue.text, tv.text, fieldValue.selection.start, foldState)
                ?.let { guard ->
                    foldState = guard.unfoldedState
                    fieldValue = TextFieldValue(fieldValue.text, TextRange(guard.caret, guard.caret))
                    echoGuard.disarm()
                    return
                }
            // Enter on a folded heading's display line acts on the whole
            // subtree: the new empty line lands after the subtree, caret
            // on it. Without the redirect the IME's newline maps through
            // the fold's offset mapping into the heading's source line,
            // and the rebuilt projection re-hides the blank line it
            // creates (it becomes the section's last line), so the
            // keystroke visibly does nothing. A folded heading line is
            // never a list line, so the two continuations never compete.
            val continued = foldedHeadingEnter(fieldValue, tv, projection)
                ?: continueList(fieldValue, tv)
            if (continued == null) {
                listContinuationMissPayload(fieldValue, tv)?.let {
                    Telemetry.event("list_cont_miss", it)
                }
            }
            // IME/a11y whole-buffer transports (dictation via ACTION_SET_TEXT
            // is DeleteAll + CommitText(wholeBuffer) inside the IME session)
            // report the caret at END of the new buffer even when the real
            // edit spliced text at the old caret. Trusting that caret makes
            // caret-follow chase the bottom of the note and back when the
            // inserter's follow-up selection action lands (the dictate-scroll
            // viewport jump). Re-anchor the caret at the splice point.
            val effective = continued ?: spliceCaretFix(
                old = fieldValue.text,
                selStart = fieldValue.selection.start,
                selEnd = fieldValue.selection.end,
                new = tv.text,
                reported = tv.selection,
            )?.let { fixed -> TextFieldValue(tv.text, fixed) } ?: tv
            if (now - lastPushMs > 400) pushHistory()
            lastPushMs = now
            onChange(effective.text.withTrailingLineBreak())
            // Arm only for accessibility-shaped commits. An ordinary
            // keystroke or a continueList rewrite disarms any stale arm, so
            // hand typing can never be rejected as an echo.
            if (shouldArmEchoGuard(fieldValue, tv, effective)) {
                noteAppliedChange(fieldValue.text)
            } else {
                echoGuard.disarm()
            }
            if (BuildConfig.E2E) {
                Log.d(
                    SCROLL_TRACE_TAG,
                    "applied sel=${effective.selection.start}-${effective.selection.end} " +
                        "len=${effective.text.length} spliceFixed=${tv.selection != effective.selection}",
                )
            }
            fieldValue = effective
        } else {
            fieldValue = tv
        }
    }

    /** Apply a discrete (toolbar) transform: always a fresh undo entry. */
    fun transform(fn: (TextFieldValue) -> TextFieldValue) {
        followCaret = true
        pushHistory()
        noteAppliedChange(fieldValue.text)
        // The transform consumes the selection in source coordinates; if
        // any of it sits inside a fold, reveal those sections first so
        // the transform never edits hidden text invisibly.
        fieldValue = fn(fieldValue.withVisibleSelection())
        lastPushMs = 0L
        onChange(fieldValue.text.withTrailingLineBreak())
    }

    fun undo() {
        followCaret = true
        if (undoStack.isEmpty()) return
        redoStack.add(fieldValue)
        noteAppliedChange(fieldValue.text)
        // History restores values wholesale; a stored selection can point
        // into a section folded since it was stored. Restore the
        // selection invariant (unfold what hides it) before applying.
        fieldValue = undoStack.removeAt(undoStack.lastIndex).withVisibleSelection()
        lastPushMs = 0L
        // Stream the undone buffer to autosave like any other edit —
        // otherwise an undo as the last action before closing is silently
        // lost (the host screens persist only what came through onChange).
        onChange(fieldValue.text.withTrailingLineBreak())
    }
    fun redo() {
        followCaret = true
        if (redoStack.isEmpty()) return
        undoStack.add(fieldValue)
        noteAppliedChange(fieldValue.text)
        fieldValue = redoStack.removeAt(redoStack.lastIndex).withVisibleSelection()
        lastPushMs = 0L
        onChange(fieldValue.text.withTrailingLineBreak())
    }

    // --- Date insertion (date + optional time pickers) -------------------
    val context = LocalContext.current
    // active=null → idle; true → insert active `<…>`; false → inactive `[…]`
    var dateActive by remember { mutableStateOf<Boolean?>(null) }
    var pickedCal by remember { mutableStateOf<Calendar?>(null) }
    var askTime by remember { mutableStateOf(false) }

    fun finalizeDate(cal: Calendar, hour: Int?, minute: Int?) {
        val active = dateActive ?: false
        transform { tv -> insertTimestamp(tv, active, cal, hour, minute) }
        dateActive = null
        pickedCal = null
        askTime = false
    }
    LaunchedEffectForDate(
        dateActive = dateActive,
        pickedCal = pickedCal,
        askTime = askTime,
        context = context,
        onPickDate = { y, m, d ->
            pickedCal = Calendar.getInstance().apply { set(y, m, d) }
            askTime = true
        },
        onCancelDate = { dateActive = null },
        onPickTime = { h, mi -> pickedCal?.let { finalizeDate(it, h, mi) } },
        onCancelTime = { pickedCal?.let { finalizeDate(it, null, null) } },
    )

    // --- Image attachments (upload through the user-configured endpoint,
    // insert [[url]]) -------------------------------------------------------
    // Photo picker (multi-select) -> multipart POST to the Settings URL ->
    // insert each returned URL as an org image link, in pick order, exactly
    // as if the images had been attached one at a time. Hidden while no
    // upload endpoint is configured (the feature is off until then). Runs
    // on [attachScope] when given so closing the editor mid-upload can't
    // drop the links: the late onChange still flows through the caller's
    // app-scoped persist path.
    val app = remember { NotesApp.get(context) }
    val prefsState by app.preferences.flow.collectAsState(initial = null)
    val uploadConfigured = prefsState?.let { AttachmentUploader.configured(it) } == true
    val uploadScope = attachScope ?: rememberCoroutineScope()
    var uploading by remember { mutableStateOf(false) }
    var uploadError by remember { mutableStateOf<String?>(null) }
    val pickImage = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(),
    ) { uris: List<Uri> ->
        val p = prefsState
        if (uris.isNotEmpty() && p != null && AttachmentUploader.configured(p)) {
            uploading = true
            uploadError = null
            uploadScope.launch {
                val result = attachEachInOrder(uris) { uri ->
                    val url = AttachmentUploader.upload(context, p, uri)
                    // appScope is IO-dispatched; mutate editor state on main
                    // so the transform never races concurrent typing.
                    withContext(Dispatchers.Main) {
                        transform { tv -> insertImageLink(tv, url) }
                        Telemetry.event("image_attach_ok", mapOf("url" to url))
                    }
                }
                withContext(Dispatchers.Main) {
                    uploading = false
                    // A failed image is surfaced exactly like a single
                    // failed attach (the status line keeps the last one);
                    // the rest of the batch stays attached.
                    result.failures.forEach { (_, e) ->
                        uploadError = "Image upload failed: ${e.message ?: e.javaClass.simpleName}"
                        Telemetry.event(
                            "image_attach_fail",
                            mapOf("error" to (e.message ?: e.javaClass.simpleName).take(200)),
                        )
                    }
                }
            }
        }
    }

    // Status line: caller banner takes precedence, then upload state.
    val statusLine = banner ?: uploadError ?: if (uploading) "Uploading image…" else null

    // Send to Agent is hidden until the user has configured its endpoint
    // and token in Settings (feature off until then).
    val agentConfigured = prefsState?.let { it.agentUrl.isNotBlank() && it.agentToken.isNotBlank() } == true

    // Send to Agent controller, shared by the integrated toolbar pill
    // (toolbar visible), the floating fallback button (toolbar hidden),
    // and the text pane at this editor's root. Unused when sendContext
    // is null (narrow/capture editors have no Send to Agent).
    val sendController = rememberSendToAgentController {
        val cap = sendContext
        if (cap != null) {
            cap(fieldValue.text, fieldValue.selection.start, fieldValue.selection.end)
        } else {
            NoteSendContext("", "", "", scope = "editor")
        }
    }

    // --- Toolbar dialogs (Special Key / Check list / Snippets) ---------------
    // Dialog open/close state lives up here (the toolbar composable and the
    // dialogs below both read it); the ACTION handlers that need the field's
    // scroll/layout state live further down, after those are declared.
    val snippetStore = remember { SnippetStore(File(context.filesDir, "snippets")) }
    var specialKeyOpen by remember { mutableStateOf(false) }
    // Which Special Key entry needs its own input dialog (go-to-line, select
    // lines range); null = none.
    var specialKeySub by remember { mutableStateOf<SpecialKeyEntry?>(null) }
    var checklistOpen by remember { mutableStateOf(false) }
    var linkPickerOpen by remember { mutableStateOf(false) }
    var tagPickerOpen by remember { mutableStateOf(false) }
    var snippetPickerOpen by remember { mutableStateOf(false) }
    // Hyperlink overlay prefills, captured when the globe button is tapped:
    // (clipboard URL or "", editor selection). Null = overlay closed.
    var hyperlinkPrefill by remember { mutableStateOf<Pair<String, String>?>(null) }
    val clipboardManager = LocalClipboardManager.current

    /** A jump (Go to line, checklist pick, page move) whose target sits
     *  inside a folded section unfolds the sections hiding it, so the
     *  target becomes visible instead of the caret vanishing into a fold.
     *  Reveal loops: a target inside a folded child of a folded parent
     *  has more than one hider, and unfolding only the outermost would
     *  leave the caret inside still-hidden text. */
    fun ensureVisibleAt(offset: Int) {
        foldState = revealFoldState(foldState, projection, projection.sourceLineOf(offset))
    }

    /** Caret-only move (no text change): no undo entry, no autosave. */
    fun moveCaretTo(offset: Int) {
        ensureVisibleAt(offset)
        val text = fieldValue.text
        val o = offset.coerceIn(0, text.length)
        fieldValue = TextFieldValue(text, TextRange(o, o))
    }

    fun selectRange(a: Int, b: Int) {
        ensureVisibleAt(a)
        ensureVisibleAt(b)
        val text = fieldValue.text
        fieldValue = TextFieldValue(text, TextRange(a.coerceIn(0, text.length), b.coerceIn(0, text.length)))
    }

    /** Chevron tap: fold or unfold [heading]'s subtree. The tap never
     *  places the cursor or changes the selection — except when the
     *  selection touches the section being folded (fully inside it or
     *  only overlapping it), where it collapses to the heading line's
     *  end rather than disappearing into the fold. */
    fun toggleFold(heading: FoldHeading) {
        val folding = !heading.folded && !heading.bodyFolded
        if (folding && heading.hideEndLine > heading.sourceLine) {
            val sel = fieldValue.selection
            // The span this fold will hide, in the post-fold projection:
            // the heading's full section through its last non-blank line
            // (a chevron fold is always a subtree fold, regardless of any
            // previous body-only grade).
            val spanStart = projection.sourceLineEnd(heading.sourceLine)
            val spanEnd = if (heading.hideEndLine + 1 < projection.lineCount) {
                projection.sourceLineStart(heading.hideEndLine + 1)
            } else {
                fieldValue.text.length
            }
            if (spanStart < spanEnd &&
                projection.spanTouches(spanStart until spanEnd, sel.start, sel.end)
            ) {
                val end = projection.sourceLineEnd(heading.sourceLine)
                fieldValue = TextFieldValue(fieldValue.text, TextRange(end, end))
            }
        }
        foldState = foldState.toggle(heading.id)
    }

    fun insertSnippet(name: String) {
        snippetPickerOpen = false
        val content = snippetStore.read(name)
        if (content.isNotEmpty()) {
            transform { tv -> insertSnippetAt(tv, content) }
            snippetStore.setLastUsed(name)
        }
    }

    /** Long-press on Insert snippet: re-insert the most recently used snippet
     *  with no picker (falls back to the picker when none exists). */
    fun repeatLastSnippet() {
        val last = snippetStore.lastUsed()
        if (last != null) insertSnippet(last) else snippetPickerOpen = true
    }

    val baseStyle = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = (16 * textScale).sp,
        lineHeight = (22 * textScale).sp,
        color = MaterialTheme.colorScheme.onSurface,
    )
    val highlighted = remember(projection.displayText, colors) {
        highlightOrg(projection.displayText, colors)
    }
    // The field edits source text; the transformation shows it the
    // projection (visible lines + fold ellipses) and translates the
    // caret/selection both ways, so neither can land in a hidden line.
    val foldTransformation = remember(projection) {
        object : VisualTransformation {
            override fun filter(text: AnnotatedString): TransformedText =
                TransformedText(
                    AnnotatedString(projection.displayText),
                    object : OffsetMapping {
                        override fun originalToTransformed(offset: Int): Int =
                            projection.displayOffset(offset)

                        override fun transformedToOriginal(offset: Int): Int =
                            projection.sourceOffset(offset)
                    },
                )
        }
    }
    var layoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }

    // Debug builds only: trace every scroll change so e2e scenarios can assert
    // exact viewport offsets around insertions (scripts/android-e2e/notes/
    // dictate-scroll.sh). No ticking — fires only when the value changes.
    if (BuildConfig.E2E) {
        LaunchedEffect(Unit) {
            snapshotFlow { scrollState.value }.collect { v ->
                Log.d(SCROLL_TRACE_TAG, "scroll=$v max=${scrollState.maxValue}")
            }
        }
        // The caret the editor opened with (double-tap-to-edit e2e asserts
        // it: scripts/android-e2e/notes/double-tap-edit.sh).
        LaunchedEffect(Unit) {
            Log.d(SCROLL_TRACE_TAG, "open caret=$startCaret scrollLine=$initialScrollLine anchor=$initialAnchorY")
        }
    }
    var didInitialScroll by remember { mutableStateOf(initialScrollLine < 0) }

    // Keep the scrollable text area pinned to the caret so the line being typed
    // stays in view — mirrors how every other editor scrolls with the cursor
    // instead of letting it run under the IME. The transparent BasicTextField
    // is laid out identically to the colored overlay below it, so its layout
    // result gives us exact caret line coordinates in the shared scroll space.
    val padTopPx = with(LocalDensity.current) { 8.dp.toPx() }
    val scrollMarginPx = with(LocalDensity.current) { 48.dp.toPx() }

    /** 0-based source line currently at the top of the editor viewport. */
    fun viewportSourceLine(): Int {
        val layout = layoutResult
        if (layout == null) return initialScrollLine.coerceAtLeast(0)
        val yInText = (scrollState.value - padTopPx).coerceAtLeast(0f)
        val maxY = (layout.size.height - 1).coerceAtLeast(0).toFloat()
        val off = layout.getOffsetForPosition(Offset(0f, yInText.coerceAtMost(maxY)))
        return sourceLineAtChar(fieldValue.text, projection.sourceOffset(off))
    }
    fun close() = onClose(viewportSourceLine())

    // Open already scrolled to the line view mode was showing. Runs once,
    // after the text has a layout and the scrollable has a real range, and
    // parks the viewport there without moving the caret. Caret-follow stays
    // off, so a caret still sitting at offset 0 cannot pull the view back
    // to the top. A tap or keystroke arms follow.
    LaunchedEffect(layoutResult, scrollState.maxValue, viewportWindowTop) {
        if (didInitialScroll || followCaret) {
            didInitialScroll = true
            return@LaunchedEffect
        }
        val layout = layoutResult ?: return@LaunchedEffect
        if (scrollState.viewportSize == 0) return@LaunchedEffect
        // The anchor math needs the viewport's screen position; wait for
        // the first global-position measurement.
        if (initialAnchorY >= 0 && viewportWindowTop < 0) return@LaunchedEffect
        val offset = charOffsetOfSourceLine(fieldValue.text, initialScrollLine)
            .coerceIn(0, fieldValue.text.length)
        val visual = layout.getLineForOffset(projection.displayOffset(offset))
        val lineTopPx = padTopPx + layout.getLineTop(visual)
        // No anchor: pin the line to the top (Edit button). Anchored
        // (double tap): scroll only enough that the line's top lands at
        // the same screen Y it had in view mode — no shift at all when
        // the two layouts agree, and never a jump to the top.
        val y = if (initialAnchorY >= 0) {
            (lineTopPx - (initialAnchorY - viewportWindowTop)).toInt()
        } else {
            lineTopPx.toInt()
        }
        // maxValue lags the text layout by a frame. Don't lock in a scroll
        // clamped to a not-yet-real range — wait until the scrollable is at
        // least as tall as the text.
        val measured = scrollState.maxValue + scrollState.viewportSize
        val contentBottom = (padTopPx + layout.size.height).toInt()
        if (measured + 2 < contentBottom) return@LaunchedEffect
        // Anchored open on a short note: the scroll range (~22px of
        // filler) can be far smaller than the scroll the anchor needs.
        // Grow the bottom padding by the deficit once; the maxValue
        // change re-runs this effect, which then scrolls for real.
        if (initialAnchorY >= 0 && y > scrollState.maxValue && anchorExtraBottomPx == 0) {
            anchorExtraBottomPx = y - scrollState.maxValue
            return@LaunchedEffect
        }
        scrollState.scrollTo(y.coerceIn(0, scrollState.maxValue))
        if (BuildConfig.E2E && initialAnchorY >= 0) {
            Log.d(
                SCROLL_TRACE_TAG,
                "anchor lineScreenY=${viewportWindowTop + (lineTopPx - scrollState.value).toInt()} " +
                    "topLine=${viewportSourceLine()} scroll=${scrollState.value}",
            )
        }
        didInitialScroll = true
    }

    LaunchedEffect(fieldValue.selection, layoutResult) {
        if (!followCaret) return@LaunchedEffect
        val layout = layoutResult ?: return@LaunchedEffect
        val offset = fieldValue.selection.end.coerceIn(0, fieldValue.text.length)
        val line = layout.getLineForOffset(projection.displayOffset(offset))
        val cursorTop = padTopPx + layout.getLineTop(line)
        val cursorBottom = padTopPx + layout.getLineBottom(line)
        val viewTop = scrollState.value
        val viewBottom = scrollState.value + scrollState.viewportSize
        if (BuildConfig.E2E &&
            (cursorBottom > viewBottom - scrollMarginPx || cursorTop < viewTop + scrollMarginPx)
        ) {
            Log.d(
                SCROLL_TRACE_TAG,
                "follow sel=$offset scroll=$viewTop " +
                    "cursor=$cursorTop..$cursorBottom view=$viewTop..$viewBottom",
            )
        }
        when {
            cursorBottom > viewBottom - scrollMarginPx ->
                scrollState.animateScrollTo(
                    (cursorBottom - scrollState.viewportSize + scrollMarginPx)
                        .toInt().coerceIn(0, scrollState.maxValue),
                )
            cursorTop < viewTop + scrollMarginPx ->
                scrollState.animateScrollTo(
                    (cursorTop - scrollMarginPx).toInt().coerceIn(0, scrollState.maxValue),
                )
        }
    }

    // --- Special Key actions (need the field's scroll/layout state) ----------

    /** Page up/down: move the caret one viewport height up/down (caret-follow
     *  scrolling brings the view along). Needs the field's text layout. */
    fun pageCaret(up: Boolean) {
        val layout = layoutResult ?: return
        val viewport = scrollState.viewportSize
        if (viewport <= 0) return
        val text = fieldValue.text
        val caret = fieldValue.selection.end.coerceIn(0, text.length)
        val y = layout.getLineTop(layout.getLineForOffset(projection.displayOffset(caret))).toFloat()
        val targetY = (if (up) y - viewport else y + viewport).coerceAtLeast(0f)
        moveCaretTo(projection.sourceOffset(layout.getOffsetForPosition(Offset(0f, targetY))))
    }

    fun specialKey(entry: SpecialKeyEntry) {
        val text = fieldValue.text
        val caretEnd = maxOf(fieldValue.selection.start, fieldValue.selection.end).coerceIn(0, text.length)
        when (entry) {
            SpecialKeyEntry.PageUp -> pageCaret(up = true)
            SpecialKeyEntry.PageDown -> pageCaret(up = false)
            SpecialKeyEntry.LineStart -> moveCaretTo(lineStartOf(text, caretEnd))
            SpecialKeyEntry.LineEnd -> moveCaretTo(lineEndOf(text, caretEnd))
            SpecialKeyEntry.DocumentStart -> moveCaretTo(0)
            SpecialKeyEntry.DocumentEnd -> moveCaretTo(text.length)
            SpecialKeyEntry.SelectCurrentLine ->
                selectRange(lineStartOf(text, caretEnd), lineEndOf(text, caretEnd))
            SpecialKeyEntry.SelectAll -> selectRange(0, text.length)
            SpecialKeyEntry.DuplicateLine -> transform { duplicateLines(it) }
            SpecialKeyEntry.InsertTab -> transform { insertSnippetAt(it, "\t") }
            SpecialKeyEntry.EmSpace -> transform { insertSnippetAt(it, "\u2003") }
            SpecialKeyEntry.ZeroWidthSpace -> transform { insertSnippetAt(it, "\u200B") }
            SpecialKeyEntry.PunctuationMarks -> transform { tv ->
                val s = tv.selection.start.coerceIn(0, tv.text.length)
                val t = tv.text.substring(0, s) + "»«" + tv.text.substring(s)
                TextFieldValue(t, TextRange(s + 1, s + 1))
            }
            SpecialKeyEntry.Shrug -> transform { insertSnippetAt(it, "¯\\_(ツ)_/¯") }
            // Sub-dialog entries: close the menu, open their input dialog.
            SpecialKeyEntry.GoToLine, SpecialKeyEntry.SelectLines -> {
                specialKeyOpen = false
                specialKeySub = entry
                return
            }
        }
        specialKeyOpen = false
    }

    Box(modifier.fillMaxSize()) {
    Scaffold(
        modifier = Modifier.onPreviewKeyEvent { e ->
            if (e.type == KeyEventType.KeyUp && e.isCtrlPressed) {
                when (e.key) {
                    Key.W -> { close(); true }
                    Key.Z -> { undo(); true }
                    Key.Y -> { redo(); true }
                    else -> false
                }
            } else false
        },
        topBar = {
            TopAppBar(
                // Pull down on the title bar → note-switcher search (viewer
                // parity). Drag-only detector: close/taps untouched.
                modifier = if (onOpenNote != null) Modifier.titlePullToSearch(pullSearch) else Modifier,
                title = { Text(title, maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = { close() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close")
                    }
                },
            )
        },
    ) { padding ->
        // imePadding lifts the toolbar above the keyboard; weight(1f) keeps the
        // text area and toolbar from ever overlapping.
        Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
            statusLine?.let {
                Text(
                    it,
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            // BoxWithConstraints so an empty buffer still fills the viewport —
            // otherwise the BasicTextField only spans one line of text and taps
            // below the first line do nothing. Outer Box carries the
            // pull-to-search nestedScroll connection (ancestor of the
            // verticalScroll) and the pill; the text area follows the pull
            // with the same 64dp offset as the viewer.
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .onGloballyPositioned { viewportWindowTop = it.positionInWindow().y.toInt() }
                    .then(if (onOpenNote != null) Modifier.pullToSearch(pullSearch) else Modifier),
            ) {
                BoxWithConstraints(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer { translationY = pullSearch.fraction * 64.dp.toPx() },
                ) {
                val minEditorHeight = maxHeight
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = minEditorHeight)
                        .verticalScroll(scrollState)
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .padding(bottom = 72.dp + with(LocalDensity.current) { anchorExtraBottomPx.toDp() }),
                ) {
                    val fieldMin = minEditorHeight - 8.dp - 72.dp
                    // Colored overlay (below): owns the syntax colors.
                    Text(
                        text = highlighted,
                        style = baseStyle,
                        modifier = Modifier.fillMaxWidth().heightIn(min = fieldMin),
                    )
                    // Transparent editor (on top): owns caret + selection; its text is
                    // invisible so only the overlay's colors show. Identical textStyle
                    // guarantees the caret lines up with the colored glyphs. heightIn
                    // makes the whole blank area a hit target for focus/IME.
                    BasicTextField(
                        value = fieldValue,
                        onValueChange = ::onType,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = fieldMin)
                            .focusRequester(focusRequester),
                        textStyle = baseStyle.copy(color = Color.Transparent),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        visualTransformation = foldTransformation,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                        onTextLayout = { layoutResult = it },
                        decorationBox = { it() },
                    )
                    // Fold chevrons (concept A, approved 2026-12-06): one
                    // small control floating over the RIGHT edge of each
                    // heading's first visual line, reserving zero layout
                    // width — text keeps the full width and wrapped lines
                    // run full width underneath it. Only these 32dp boxes
                    // intercept touches; every other tap reaches the text
                    // field exactly as before.
                    val foldLayout = layoutResult
                    if (foldLayout != null) {
                        // The narrow editor's root heading gets no chevron
                        // (foldRootHeading = false): it always stays
                        // expanded there.
                        val rootHeading = if (foldRootHeading) {
                            null
                        } else {
                            projection.headings.minByOrNull { it.sourceLine }
                        }
                        projection.headings
                            .filter { it.displayLine >= 0 && it.hasContent && it !== rootHeading }
                            .forEach { heading ->
                                val visualLine = foldLayout.getLineForOffset(
                                    projection.displayOffset(
                                        projection.sourceLineStart(heading.sourceLine),
                                    ),
                                )
                                val chevronTopPx = padTopPx + foldLayout.getLineTop(visualLine)
                                Box(
                                    Modifier
                                        .align(Alignment.TopEnd)
                                        .offset(y = with(LocalDensity.current) { chevronTopPx.toDp() })
                                        .size(32.dp)
                                        .clickable { toggleFold(heading) }
                                        .semantics {
                                            contentDescription =
                                                if (heading.folded || heading.bodyFolded) {
                                                    "Unfold heading"
                                                } else {
                                                    "Fold heading"
                                                }
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = if (heading.folded || heading.bodyFolded) {
                                            Icons.Filled.KeyboardArrowRight
                                        } else {
                                            Icons.Filled.KeyboardArrowDown
                                        },
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                    }
                }
                }
                if (onOpenNote != null) {
                    PullSearchPill(pullSearch, Modifier.align(Alignment.TopCenter))
                }
            }
            // The whole-bar switch: settings can hide the bar entirely.
            // When it is visible and this editor has Send to Agent, the
            // voice button is the toolbar's pinned pill.
            if (toolbar.visible) EditorToolbar(
                config = toolbar,
                voiceButton = if (sendContext != null && agentConfigured) {
                    { SendToAgentToolbarButton(sendController) }
                } else {
                    null
                },
                canUndo = canUndo,
                canRedo = canRedo,
                onUndo = ::undo,
                onRedo = ::redo,
                onTransform = ::transform,
                onInsertDate = { active -> dateActive = active },
                onAttachImage = if (uploadConfigured) {
                    {
                        pickImage.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    }
                } else null,
                attachBusy = uploading,
                onSpecialKey = { specialKeyOpen = true },
                onChecklistDialog = { checklistOpen = true },
                onSnippetPicker = { snippetPickerOpen = true },
                onSnippetRepeat = ::repeatLastSnippet,
                onLinkPicker = if (linkNotesDir != null) ({ linkPickerOpen = true }) else null,
                onTagPicker = { tagPickerOpen = true },
                onHyperlink = {
                    hyperlinkPrefill = hyperlinkPrefillUrl(clipboardManager.getText()?.text) to selectedText(fieldValue)
                },
                onStartNewLine = { above -> transform { startNewLine(it, above) } },
            )
        }
    }
    // Send to Agent root host: the text pane, plus the floating
    // circular button only when the toolbar is hidden (with a visible
    // toolbar the button is the pinned pill inside the toolbar, at
    // full opacity, and no floating button is rendered).
    sendContext?.let {
        if (agentConfigured) {
            SendToAgentOverlay(
                controller = sendController,
                faded = true,
                showFloatingButton = !toolbar.visible,
            )
        }
    }
    }

    // Gesture/system back leaves the editor the same way the toolbar arrow
    // does (flush + report the viewport line). While the note-search overlay
    // is up, its own BackHandler (composed below) wins and only dismisses
    // the overlay.
    if (!(onOpenNote != null && noteSearchOpen)) {
        BackHandler { close() }
    }

    // Composed after the Scaffold so its BackHandler wins while up: gesture
    // back closes the search overlay first (the editor keeps its state).
    if (onOpenNote != null && noteSearchOpen) {
        NoteSearchOverlay(
            app = com.connor.notes.NotesApp.get(context),
            onOpenNote = { path ->
                noteSearchOpen = false
                onOpenNote?.invoke(path)
            },
            onCreateNote = { path ->
                noteSearchOpen = false
                onCreateNote?.invoke(path)
            },
            onDismiss = { noteSearchOpen = false },
        )
    }

    // Toolbar dialogs. Composed at the editor level (not inside the toolbar
    // composable) so they can reach fieldValue, layout/scroll state, and the
    // transform pipeline directly.
    if (specialKeyOpen) {
        SpecialKeyDialog(onEntry = ::specialKey, onDismiss = { specialKeyOpen = false })
    }
    specialKeySub?.let { entry ->
        val lineCount = fieldValue.text.count { it == '\n' } + 1
        when (entry) {
            SpecialKeyEntry.GoToLine -> GoToLineDialog(
                lineCount = lineCount,
                onGo = { n ->
                    specialKeySub = null
                    moveCaretTo(offsetOfLine(fieldValue.text, n - 1))
                },
                onDismiss = { specialKeySub = null },
            )
            SpecialKeyEntry.SelectLines -> SelectLinesDialog(
                lineCount = lineCount,
                onSelect = { from, to ->
                    specialKeySub = null
                    val text = fieldValue.text
                    val start = offsetOfLine(text, from - 1)
                    selectRange(start, lineEndOf(text, offsetOfLine(text, to - 1)))
                },
                onDismiss = { specialKeySub = null },
            )
            else -> {}
        }
    }
    if (checklistOpen) {
        ChecklistDialog(
            items = checklistItems(fieldValue.text),
            onPick = { offset ->
                checklistOpen = false
                moveCaretTo(offset)
            },
            onDismiss = { checklistOpen = false },
        )
    }
    if (tagPickerOpen) {
        TagPickerSheet(
            content = fieldValue.text,
            cursor = fieldValue.selection.start,
            onInsert = { tags ->
                tagPickerOpen = false
                transform { tv ->
                    HeadingTags.applyTags(tv.text, tv.selection.start, tags)?.let { applied ->
                        TextFieldValue(applied.text, TextRange(applied.cursor))
                    } ?: tv
                }
            },
            onDismiss = { tagPickerOpen = false },
        )
    }
    if (linkPickerOpen && linkNotesDir != null) {
        LinkPickerSheet(
            notesDir = linkNotesDir,
            currentPath = linkCurrentPath,
            onInsert = { link ->
                linkPickerOpen = false
                transform { tv -> insertSnippetAt(tv, link) }
            },
            onDismiss = { linkPickerOpen = false },
        )
    }
    hyperlinkPrefill?.let { (prefillUrl, prefillDesc) ->
        HyperlinkDialog(
            initialUrl = prefillUrl,
            initialDescription = prefillDesc,
            onInsert = { url, description ->
                hyperlinkPrefill = null
                transform { tv -> insertHyperlink(tv, url, description) }
            },
            onDismiss = { hyperlinkPrefill = null },
        )
    }
    if (snippetPickerOpen) {
        SnippetPickerDialog(
            store = snippetStore,
            onInsert = ::insertSnippet,
            onDismiss = { snippetPickerOpen = false },
        )
    }
}

/** Drives the two-stage date/time Android pickers from the [OrgEditor]'s
 *  request state. Kept separate so the editor composable reads cleanly. */
@Composable
private fun LaunchedEffectForDate(
    dateActive: Boolean?,
    pickedCal: Calendar?,
    askTime: Boolean,
    context: android.content.Context,
    onPickDate: (Int, Int, Int) -> Unit,
    onCancelDate: () -> Unit,
    onPickTime: (Int, Int) -> Unit,
    onCancelTime: () -> Unit,
) {
    androidx.compose.runtime.LaunchedEffect(dateActive) {
        if (dateActive != null && pickedCal == null && !askTime) {
            val now = Calendar.getInstance()
            DatePickerDialog(
                context,
                { _, y, m, d -> onPickDate(y, m, d) },
                now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH),
            ).apply {
                setOnCancelListener { onCancelDate() }
                show()
            }
        }
    }
    androidx.compose.runtime.LaunchedEffect(askTime, pickedCal) {
        if (askTime && pickedCal != null) {
            val now = Calendar.getInstance()
            TimePickerDialog(
                context,
                { _, h, mi -> onPickTime(h, mi) },
                now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE), true,
            ).apply {
                setOnCancelListener { onCancelTime() }
                show()
            }
        }
    }
}

/** The editor toolbar, rendered from the user's customization
 *  ([config]: order + per-button visibility + whole-bar visibility). The
 *  buttons: Undo/Redo, headline cycle, unordered/ordered lists, outdent/
 *  indent, bold/italic/underline/strikethrough/code(`~`), link, attach image,
 *  date (long-press → active timestamp), Special Key menu, Check list
 *  (long-press → document checklist dialog), duplicate/delete lines,
 *  Insert snippet (long-press → last-used snippet), Start new line
 *  (long-press → line above), and quote-block toggle. */
@Composable
private fun EditorToolbar(
    config: ToolbarConfig,
    canUndo: Boolean,
    canRedo: Boolean,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onTransform: ((TextFieldValue) -> TextFieldValue) -> Unit,
    onInsertDate: (Boolean) -> Unit,
    onSpecialKey: () -> Unit,
    onChecklistDialog: () -> Unit,
    onSnippetPicker: () -> Unit,
    onSnippetRepeat: () -> Unit,
    onStartNewLine: (Boolean) -> Unit,
    onLinkPicker: (() -> Unit)? = null,
    onTagPicker: (() -> Unit)? = null,
    onHyperlink: (() -> Unit)? = null,
    onAttachImage: (() -> Unit)? = null,
    attachBusy: Boolean = false,
    modifier: Modifier = Modifier,
    voiceButton: (@Composable () -> Unit)? = null,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        tonalElevation = 3.dp,
        shadowElevation = 6.dp,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp).testTag("editor_toolbar"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            config.shown.forEach { button ->
                when (button) {
                    ToolbarButton.Undo -> ToolbarBtn(button.icon(), button.label, enabled = canUndo, onClick = onUndo)
                    ToolbarButton.Redo -> ToolbarBtn(button.icon(), button.label, enabled = canRedo, onClick = onRedo)
                    ToolbarButton.Headline -> ToolbarBtn(button.icon(), button.label) { onTransform { cycleHeadline(it) } }
                    ToolbarButton.UnorderedList -> ToolbarBtn(button.icon(), button.label) { onTransform { toggleLinePrefix(it, "- ") } }
                    ToolbarButton.OrderedList -> ToolbarBtn(button.icon(), button.label) { onTransform { toggleLinePrefix(it, "1. ") } }
                    // Outdent = decrease indent; Indent = increase indent (was reversed).
                    ToolbarButton.Outdent -> ToolbarBtn(button.icon(), button.label) { onTransform { changeIndent(it, increase = false) } }
                    ToolbarButton.Indent -> ToolbarBtn(button.icon(), button.label) { onTransform { changeIndent(it, increase = true) } }
                    ToolbarButton.Bold -> ToolbarBtn(button.icon(), button.label) { onTransform { insertSurround(it, "*", "*") } }
                    ToolbarButton.Italic -> ToolbarBtn(button.icon(), button.label) { onTransform { insertSurround(it, "/", "/") } }
                    ToolbarButton.Underline -> ToolbarBtn(button.icon(), button.label) { onTransform { insertSurround(it, "_", "_") } }
                    ToolbarButton.Strikethrough -> ToolbarBtn(button.icon(), button.label) { onTransform { insertSurround(it, "+", "+") } }
                    ToolbarButton.Code -> ToolbarBtn(button.icon(), button.label) { onTransform { insertSurround(it, "~", "~") } }
                    ToolbarButton.Link -> ToolbarBtn(button.icon(), button.label) {
                        if (onLinkPicker != null) onLinkPicker() else onTransform { insertLink(it) }
                    }
                    ToolbarButton.Hyperlink -> ToolbarBtn(button.icon(), button.label) {
                        if (onHyperlink != null) onHyperlink() else onTransform { insertLink(it) }
                    }
                    ToolbarButton.AttachImage -> if (onAttachImage != null) {
                        ToolbarBtn(button.icon(), button.label, enabled = !attachBusy) { onAttachImage() }
                    }
                    ToolbarButton.InsertDate -> ToolbarBtn(
                        button.icon(), button.label,
                        onLongClick = { onInsertDate(true) },
                    ) { onInsertDate(false) }
                    ToolbarButton.SpecialKey -> ToolbarBtn(button.icon(), button.label) { onSpecialKey() }
                    ToolbarButton.CheckList -> ToolbarBtn(
                        button.icon(), button.label,
                        onLongClick = onChecklistDialog,
                    ) { onTransform { cycleCheckbox(it) } }
                    ToolbarButton.DuplicateLines -> ToolbarBtn(button.icon(), button.label) { onTransform { duplicateLines(it) } }
                    ToolbarButton.DeleteLines -> ToolbarBtn(button.icon(), button.label) { onTransform { deleteLines(it) } }
                    ToolbarButton.InsertSnippet -> ToolbarBtn(
                        button.icon(), button.label,
                        onLongClick = onSnippetRepeat,
                    ) { onSnippetPicker() }
                    ToolbarButton.StartNewLine -> ToolbarBtn(
                        button.icon(), button.label,
                        onLongClick = { onStartNewLine(true) },
                    ) { onStartNewLine(false) }
                    ToolbarButton.Quote -> ToolbarBtn(button.icon(), button.label) { onTransform { toggleQuote(it) } }
                    ToolbarButton.Tags -> ToolbarBtnText("#", button.label) { onTagPicker?.invoke() }
                }
            }
        }
        // Pinned at the right end, outside the scrolling row: the
        // scrolling buttons occupy only the space to its left and no
        // button ever passes underneath or behind it.
        if (voiceButton != null) {
            Box(Modifier.padding(end = 4.dp)) { voiceButton() }
        }
        }
    }
}

/** A toolbar button whose glyph is a text character, not an icon: the
 *  tag button's `#`. Same 48dp footprint as [ToolbarBtn]; the label is
 *  the content description, so it is findable like every other button. */
@Composable
private fun ToolbarBtnText(glyph: String, desc: String, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Text(
            glyph,
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { contentDescription = desc },
        )
    }
}

@Composable
private fun ToolbarBtn(
    icon: ImageVector,
    desc: String,
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    if (onLongClick != null) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(48.dp)
                .combinedClickableSafe(enabled, onClick, onLongClick),
        ) { Icon(icon, desc, tint = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant) }
    } else {
        IconButton(onClick = onClick, enabled = enabled) { Icon(icon, desc) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.combinedClickableSafe(enabled: Boolean, onClick: () -> Unit, onLongClick: () -> Unit): Modifier =
    this.combinedClickable(
        enabled = enabled,
        onClick = onClick,
        onLongClick = onLongClick,
    )

// --- Selection-aware text transforms (faithful to the original's edits.dart) ----
// (Wrap transforms now live in ToolbarActions.kt as insertSurround — the
// bounds-safe variant of the original's _wrapSelection.)

/** the original's `insertLink`: if the selection is a URL, use it as the target;
 *  otherwise the selection becomes the description. */
private fun insertLink(tv: TextFieldValue): TextFieldValue {
    val sel = tv.selection
    val (s, e) = minOf(sel.start, sel.end) to maxOf(sel.start, sel.end)
    val selected = tv.text.substring(s, e)
    val (url, desc) = if (looksLikeUrl(selected)) selected to "description" else "URL" to if (selected.isEmpty()) "description" else selected
    val replacement = "[[${url}][${desc}]]"
    val newText = tv.text.substring(0, s) + replacement + tv.text.substring(e)
    val caret = s + replacement.length - 2
    return TextFieldValue(newText, TextRange(caret, caret))
}

private fun looksLikeUrl(s: String): Boolean {
    val i = s.indexOf(':')
    return i in 1..s.length - 3 && s.substring(0, i).all { it.isLetterOrDigit() || it == '-' || it == '+' || it == '.' }
}

/** How long after an applied edit an IME echo-revert of that same edit is
 *  still recognized and rejected (see OrgEditor's echo-revert guard). */
internal const val ECHO_REVERT_WINDOW_MS = 1000L

/** State machine for the IME echo-revert guard. Pure and clock-injected so
 *  the typing and dictation paths are unit-testable without a keyboard.
 *
 *  [arm] records the buffer from immediately before an applied edit.
 *  [onIncoming] classifies the next text-changing value:
 *  - PROCEED: not an echo of the armed edit (or the window has expired).
 *  - REJECT: first echo inside the window. The caller keeps its text,
 *    telemeters once, and latches the echo text.
 *  - SUPPRESS: the same echo text again inside the window. The caller
 *    keeps its text and applies only the caret, with no telemetry. A
 *    keyboard re-committing a stale mirror every ~170 ms (the v106 fight)
 *    therefore gets exactly one rejection per armed edit and can never
 *    revert the text inside the window, and after the window the same
 *    text is a legitimate edit again. */
internal class EchoRevertGuard(private val windowMs: Long = ECHO_REVERT_WINDOW_MS) {
    enum class Decision { PROCEED, REJECT, SUPPRESS }

    private var armedBefore: String? = null
    private var armedAtMs: Long = 0L
    private var latchedEcho: String? = null
    private var latchUntilMs: Long = 0L

    fun arm(beforeText: String, nowMs: Long) {
        armedBefore = beforeText
        armedAtMs = nowMs
        latchedEcho = null
        latchUntilMs = 0L
    }

    fun disarm() {
        armedBefore = null
        latchedEcho = null
        latchUntilMs = 0L
    }

    /** Milliseconds between the armed edit and the rejection just returned. */
    fun lastRejectMsAfter(nowMs: Long): Long = nowMs - armedAtMs

    fun onIncoming(incomingText: String, nowMs: Long): Decision {
        val latched = latchedEcho
        if (latched != null) {
            if (nowMs <= latchUntilMs && incomingText == latched) return Decision.SUPPRESS
            if (nowMs > latchUntilMs) {
                latchedEcho = null
                latchUntilMs = 0L
            }
        }
        val before = armedBefore ?: return Decision.PROCEED
        if (nowMs - armedAtMs > windowMs) {
            armedBefore = null
            return Decision.PROCEED
        }
        if (incomingText != before) return Decision.PROCEED
        latchedEcho = incomingText
        latchUntilMs = armedAtMs + windowMs
        armedBefore = null
        return Decision.REJECT
    }
}

/** Keep the editor's text, take only the echo's caret (coerced into the
 *  kept text). The a11y echo that motivated the guard is a caret move
 *  (ACTION_SET_SELECTION) applied against the pre-edit buffer, so its
 *  selection is the part worth honoring; its text is the stale mirror. */
internal fun echoSelectionOnly(
    current: TextFieldValue,
    echo: TextFieldValue,
): TextFieldValue {
    val s = echo.selection.start.coerceIn(0, current.text.length)
    val e = echo.selection.end.coerceIn(0, current.text.length)
    return TextFieldValue(current.text, TextRange(minOf(s, e), maxOf(s, e)))
}

/** Whether accepting [incoming] (rewritten to [effective]) should arm the
 *  echo guard with the pre-edit buffer [old].
 *
 *  Arm only for accessibility-shaped commits, the shape that produces a
 *  stale-mirror echo: a whole-buffer transport whose caret had to be
 *  re-anchored by [spliceCaretFix], or a single event that changed at
 *  least two characters at once (a dictation commit, a paste, a swipe or
 *  composing commit). A single-character insertion or deletion is an
 *  ordinary keystroke and never arms. A programmatic rewrite
 *  ([effective] differs from [incoming], e.g. continueList) never arms:
 *  feeding a different value back is already the resync, and arming on it
 *  is what desynced hand typing in v106. */
internal fun shouldArmEchoGuard(
    old: TextFieldValue,
    incoming: TextFieldValue,
    effective: TextFieldValue,
): Boolean {
    if (effective.text != incoming.text) return false
    if (effective.selection != incoming.selection) return true
    val diff = firstDiffRange(old.text, incoming.text)
    val changed = (diff.prevEnd - diff.start) + (diff.nextEnd - diff.start)
    return changed >= 2
}

/** Logcat tag for the debug-build scroll trace (see the snapshotFlow logger in
 *  OrgEditor; consumed by scripts/android-e2e/notes/dictate-scroll.sh). */
const val SCROLL_TRACE_TAG = "NotesEditorScroll"

/** Correct the caret for an accepted text edit whose reported caret is at
 *  END of the new buffer.
 *
 *  Accessibility-style whole-buffer transports (the dictation driver's
 *  ACTION_SET_TEXT, which Compose routes through the IME session as
 *  DeleteAll + CommitText(wholeBuffer, cursor=1)) report the caret at end of
 *  the new buffer even when the real edit spliced text at the old caret.
 *  Trusting that caret throws the viewport to the bottom of the note and
 *  back when the inserter's delayed caret-restore lands (the dictate-scroll
 *  viewport jump).
 *
 *  Given the pre-edit buffer/selection and the new text, if the net change is
 *  a splice anchored at the old selection (prefix/suffix preserved around it)
 *  that grew the buffer, the true caret is the end of the inserted span — not
 *  the reported end-of-buffer. Returns null (keep the reported caret) when
 *  the shape doesn't match: any edit that isn't an end-of-buffer-caret
 *  insertion (typing, paste, completion — their reported caret is already
 *  correct), an edit at the true buffer tail, or a non-splice rewrite.
 *  Pure function over strings; see SpliceCaretFixTest. */
internal fun spliceCaretFix(
    old: String,
    selStart: Int,
    selEnd: Int,
    new: String,
    reported: TextRange,
): TextRange? {
    if (reported.end != new.length) return null
    val delta = new.length - old.length
    if (delta <= 0) return null
    val lo = minOf(selStart, selEnd).coerceIn(0, old.length)
    val hi = maxOf(selStart, selEnd).coerceIn(0, old.length)
    // Edit at the true tail: the end-of-buffer caret is real.
    if (hi >= old.length) return null
    // The transport's net shape: everything before the selection start and
    // everything after the selection end preserved, a longer span spliced in
    // between (the dictation driver's DictationText.insert — caret splice or
    // selection replacement). Anchoring on the preserved tail keeps the
    // re-anchored caret exact even when the transcript repeats surrounding
    // text (naive common-prefix/suffix splitting would mis-split there).
    val head = old.substring(0, lo)
    val tail = old.substring(hi)
    if (new.startsWith(head) && new.endsWith(tail)) {
        return TextRange(new.length - tail.length)
    }
    return null
}

/** Insert an org image link (`[[url]]`) for an attached/uploaded image.
 *  The link goes on its own line (newline padding unless the caret is at a
 *  line boundary) so view mode renders it as a standalone inline image,
 *  with the caret left right after the link. */
internal fun insertImageLink(tv: TextFieldValue, url: String): TextFieldValue {
    val text = tv.text
    val s = tv.selection.start.coerceIn(0, text.length)
    val e = tv.selection.end.coerceIn(0, text.length)
    val lead = if (s == 0 || text[s - 1] == '\n') "" else "\n"
    val tail = if (e == text.length || text[e] == '\n') "" else "\n"
    val insertion = "$lead[[$url]]"
    val newText = text.substring(0, s) + insertion + tail + text.substring(e)
    val caret = s + insertion.length
    return TextFieldValue(newText, TextRange(caret, caret))
}

/** Insert an org timestamp from a chosen [cal] (+optional [hour]/[minute]). */
private fun insertTimestamp(tv: TextFieldValue, active: Boolean, cal: Calendar, hour: Int?, minute: Int?): TextFieldValue {
    val open = if (active) "<" else "["
    val close = if (active) ">" else "]"
    val dayName = arrayOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")[cal.get(Calendar.DAY_OF_WEEK) - 1]
    val date = "%04d-%02d-%02d %s".format(cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH), dayName)
    val time = if (hour != null && minute != null) " %02d:%02d".format(hour, minute) else ""
    val stamp = "$open$date$time$close"
    val s = tv.selection.start.coerceIn(0, tv.text.length)
    val newText = tv.text.substring(0, s) + stamp + tv.text.substring(s)
    return TextFieldValue(newText, TextRange(s + stamp.length, s + stamp.length))
}

/** The Insert headline button is the in-place level cycle
 *  (`cycleHeadline` in ToolbarActions.kt); the old insert-a-new-heading
 *  behavior was removed in the 2026-11-21 rework. */

/** Toggle a per-line [prefix] on every selected line (the original's list toggle).
 *  Collapses to a CARET on the first touched line — the pre-fix whole-line
 *  selection made the next typed character replace the just-marked line
 *  (2026-12 no-select fix). The caret keeps its within-line position,
 *  shifted by the prefix delta, so it lands right where the marker change
 *  put the user's text.
 *
 *  Line bounds come from [touchedLineRange]: the old local helper treated
 *  both newline searches inclusively, so a collapsed caret sitting exactly
 *  on a `\n` (end of a line) returned an inverted range and crashed
 *  (Nov 2026 indent crash — same class as the August 2026
 *  uncoerced-selection one). */
internal fun toggleLinePrefix(tv: TextFieldValue, prefix: String): TextFieldValue {
    val text = tv.text
    val (s, e) = touchedLineRange(text, tv.selection)
    val block = text.substring(s, e)
    val lines = block.split("\n")
    val allHave = lines.isNotEmpty() && lines.all { it.startsWith(prefix) }
    val newBlock = lines.joinToString("\n") { if (allHave) it.removePrefix(prefix) else prefix + it }
    val newText = text.substring(0, s) + newBlock + text.substring(e)
    val selMin = minOf(tv.selection.start, tv.selection.end)
    val within = (selMin - s).coerceIn(0, lines.first().length)
    val caret = (s + within + (newBlock.substringBefore('\n').length - lines.first().length))
        .coerceIn(s, s + newBlock.substringBefore('\n').length)
    return TextFieldValue(newText, TextRange(caret, caret))
}

/** Indent (add a 2-space step) or outdent (remove it) on every selected line.
 *  Direction now matches the icons: Increase=indent(+), Decrease=outdent(−).
 *  Safe on blank/empty lines and on a caret parked on a line's own `\n`
 *  (the collapsed-caret end-of-line case that crashed via lineRangeFor,
 *  Nov 2026). Uses [touchedLineRange] — bounds-safe by construction. */
internal fun changeIndent(tv: TextFieldValue, increase: Boolean): TextFieldValue {
    val text = tv.text
    val (s, e) = touchedLineRange(text, tv.selection)
    val block = text.substring(s, e)
    val step = "  "
    val newBlock = block.split("\n").joinToString("\n") { line ->
        if (increase) "$step$line"
        else if (line.startsWith(step)) line.removePrefix(step)
        else line.trimStart().ifEmpty { line } // can't outdent further; leave as-is
    }
    val newText = text.substring(0, s) + newBlock + text.substring(e)
    // Keep the caret's within-line position, shifted by the FIRST touched
    // line's leading-whitespace delta, clamped inside that line's new
    // bounds (same scheme as toggleLinePrefix — an outdent at column 0
    // must not throw the caret onto the previous line).
    val firstOld = block.substringBefore('\n')
    val firstNew = newBlock.substringBefore('\n')
    val selMin = minOf(tv.selection.start, tv.selection.end)
    val within = (selMin - s).coerceIn(0, firstOld.length)
    val caret = (s + within + (firstNew.length - firstOld.length))
        .coerceIn(s, s + firstNew.length)
    return TextFieldValue(newText, TextRange(caret, caret))
}

// (The Encrypt-section button and its encryptSection transform were removed
// in the 2026-11 toolbar rework; decrypt policy + Settings still handle
// encrypted sections.)

// --- List continuation on Enter -------------------------------------------

/** Matches a plain org list-item line. Group 1 = indentation, group 2 =
 *  marker (`-`, `+`, or `N.`/`N)`), group 3 = content after the separating
 *  space. Note `*` (headline) and `:` (fixed-width) are intentionally NOT
 *  markers. */
internal val ListLineRegex = Regex("""^(\s*)([-+]|\d+[.)]) +(.*)$""")

/** Org checkbox immediately after a list marker: `[ ]`, `[x]`, `[X]`, `[-]`. */
internal val CheckboxPrefixRegex = Regex("""^\[([ Xx-])]""")

/** Outcome of inspecting a just-terminated line. */
internal sealed interface ListContinuation {
    /** Insert [prefix] (indent + marker + space, plus `[ ] ` for checkbox
     *  items) at the start of the new line. */
    data class Continue(val prefix: String) : ListContinuation
    /** The line was an empty bullet or checkbox — drop its marker (keep
     *  [keepIndent]) and stay on the same line so the user can leave the list. */
    data class Exit(val keepIndent: String) : ListContinuation
}

/** Decide whether [completedLine] (the text before the caret when Enter was
 *  pressed) should trigger list continuation. Pure logic, no Compose deps —
 *  unit-tested directly. */
internal fun listContinuationFor(completedLine: String): ListContinuation? {
    val m = ListLineRegex.matchEntire(completedLine) ?: return null
    val indent = m.groupValues[1]
    val marker = m.groupValues[2]
    val content = m.groupValues[3]
    val checkboxMatch = CheckboxPrefixRegex.find(content)
    val rest = if (checkboxMatch != null) content.substring(checkboxMatch.range.last + 1) else content
    // Empty bullet (`- `) or checkbox-only (`- [ ]`, possibly with trailing
    // whitespace) exits the list — the same "two Enters" unwind as a bare dash.
    if (rest.isBlank()) return ListContinuation.Exit(indent)
    val checkbox = if (checkboxMatch != null) "[ ] " else ""
    return ListContinuation.Continue(indent + nextMarker(marker) + " " + checkbox)
}

/** Next bullet marker: same glyph for unordered lists, the incremented
 *  number for ordered lists. */
internal fun nextMarker(marker: String): String {
    if (marker == "-" || marker == "+") return marker
    val punct = if (marker.endsWith('.')) "." else ")"
    val n = marker.dropLast(1).toIntOrNull() ?: return marker
    return "${n + 1}$punct"
}

/** Horizontal padding IMEs leave after a word (auto-space, NBSP / ZWSP from
 *  voice dictation). Newlines are excluded — those are Enter, not padding. */
internal fun isHorizontalWs(c: Char): Boolean = when (c) {
    '\n', '\r', '\u2028', '\u2029' -> false
    else -> c.isWhitespace() || c == '\u200B' || c == '\u200C' || c == '\u200D' || c == '\uFEFF'
}

/** Where a single Enter landed in [next], relative to [prev]. */
internal data class NewlineInsert(
    /** Index of the newline character in [next]. */
    val newlineAt: Int,
    /** First index in [next] after the newline and any IME-inserted
     *  horizontal ws on the new line. The list prefix is spliced here. */
    val spliceAt: Int,
    /** Exclusive end of the replaced region in [prev] (caret / composition
     *  end). The completed line is `prev[lineStart, replacedEnd)`; Exit
     *  rebuilds from [prev] using this so the newline is dropped. */
    val replacedEnd: Int,
)

/** True for `\n`, Unicode line/paragraph separators, or `\r\n`'s `\n`. */
internal fun isNewlineChar(c: Char): Boolean =
    c == '\n' || c == '\u2028' || c == '\u2029'

/**
 * Detect Enter around the caret even when the IME didn't report it as a
 * pure +1 `\n` insertion:
 *
 *  - Gboard auto-space / voice dictation often *replaces* trailing
 *    horizontal whitespace with a newline (length unchanged).
 *  - `commitText` may leave the caret on the newline instead of after it.
 *  - Voice typing may replace the composing span (`"milk "` → `"milk\n"`).
 *  - Some IMEs insert `\r\n`, `\n` plus a following space, or auto-space
 *    *then* newline (`" \n"` — Gboard voice typing on Enter).
 *
 * The replace range is taken from [prev]'s caret (plus trailing horizontal
 * ws on that line) and, if that doesn't parse as Enter, the composing span.
 * We never first-diff the two strings: a note saved with a trailing newline
 * means an inserted `\n` can land right before an existing `\n`, and a naive
 * first-diff can't tell them apart.
 */
internal fun detectNewlineInsert(prev: TextFieldValue, next: TextFieldValue): NewlineInsert? {
    val t = prev.text
    val selMin = minOf(prev.selection.start, prev.selection.end).coerceIn(0, t.length)
    val selMax = maxOf(prev.selection.start, prev.selection.end).coerceIn(0, t.length)
    val lineStart = if (selMax == 0) 0
        else t.lastIndexOf('\n', selMax - 1).let { if (it < 0) 0 else it + 1 }
    var wsStart = selMax
    while (wsStart > lineStart && isHorizontalWs(t[wsStart - 1])) wsStart--

    val ranges = ArrayList<Pair<Int, Int>>(4)
    ranges.add(wsStart to selMax)
    if (selMin != selMax) ranges.add(selMin to selMax)
    prev.composition?.let { comp ->
        val a = minOf(comp.start, comp.end).coerceIn(0, t.length)
        val b = maxOf(comp.start, comp.end).coerceIn(0, t.length)
        ranges.add(a to b)
        ranges.add(a to maxOf(b, selMax))
    }
    val seen = HashSet<Pair<Int, Int>>()
    for (range in ranges) {
        if (!seen.add(range)) continue
        interpretReplaceAsEnter(t, next.text, range.first, range.second)?.let { return it }
    }
    // Autocorrect-on-Enter: the IME recommits the last word fixed AND adds
    // the newline in one edit, composing span already cleared (telemetry
    // list_cont_miss: "ipad" → "iPad\n", "viuld" → "could\n"). No range
    // above can match — the word before the caret changed — so diff the
    // strings and validate that hunk as Enter. Guarded to newline-count +1
    // so ordinary typing never diffs.
    if (next.text.count { isNewlineChar(it) } == t.count { isNewlineChar(it) } + 1) {
        val h = firstDiffRange(t, next.text)
        if (h.start < h.prevEnd) {
            interpretReplaceAsEnter(t, next.text, h.start, h.prevEnd)?.let { return it }
        }
    }
    return null
}

/** [start, end) in [prev] was replaced by some [inserted] in [next]. Parse
 *  that as a single newline (optionally eating/adding trailing horizontal
 *  ws, with the pre-newline text rewritten by autocorrect). */
internal fun interpretReplaceAsEnter(
    prev: String,
    next: String,
    start: Int,
    end: Int,
): NewlineInsert? {
    if (start < 0 || end > prev.length || start > end) return null
    val prefix = prev.substring(0, start)
    val suffix = prev.substring(end)
    if (next.length < prefix.length + suffix.length) return null
    if (!next.startsWith(prefix)) return null
    val suffixAt = next.length - suffix.length
    if (suffixAt < prefix.length) return null
    if (next.substring(suffixAt) != suffix) return null
    val inserted = next.substring(prefix.length, suffixAt)
    val parsed = parseEnterInsertion(inserted) ?: return null
    return NewlineInsert(
        newlineAt = prefix.length + parsed.nlIndex,
        spliceAt = prefix.length + parsed.spliceIndex,
        replacedEnd = end,
    )
}

internal data class ParsedEnter(
    val nlIndex: Int,
    val spliceIndex: Int,
)

/** [inserted] is a single newline (optionally `\r\n` / U+2028 / U+2029).
 *  Horizontal ws may be added or dropped on either side of that newline —
 *  Gboard voice typing commits auto-space *and* Enter together as `" \n"`
 *  (telemetry `inserted_cp=[32,10]`). The text before the newline may also
 *  be an autocorrect rewrite of what was deleted ("ipad" → "iPad\n") —
 *  the Enter evidence is the single newline with only horizontal ws
 *  after it. */
internal fun parseEnterInsertion(inserted: String): ParsedEnter? {
    val nl = inserted.indexOfFirst { isNewlineChar(it) }
    if (nl < 0) return null
    if (inserted.indexOfFirst(nl + 1) { isNewlineChar(it) } >= 0) return null
    val after = inserted.substring(nl + 1)
    if (after.any { !isHorizontalWs(it) }) return null
    return ParsedEnter(
        nlIndex = nl,
        spliceIndex = inserted.length,
    )
}

private fun String.indexOfFirst(from: Int, predicate: (Char) -> Boolean): Int {
    for (i in from until length) if (predicate(this[i])) return i
    return -1
}

/** When the user inserts a single newline, if the just-completed line was a
 *  list item, carry its indentation + marker (and `[ ] ` for checkbox items)
 *  onto the new line (so nested lists keep their indentation). An empty
 *  bullet or checkbox-only line is unwound instead.
 *
 *  Enter is detected by [detectNewlineInsert], not by requiring a pure +1
 *  `\n` at the caret — see that function for the IME shapes this covers. */
internal fun continueList(prev: TextFieldValue, next: TextFieldValue): TextFieldValue? {
    val insert = detectNewlineInsert(prev, next) ?: return null
    val p = insert.replacedEnd
    val lineStart = if (p == 0) 0
        else prev.text.lastIndexOf('\n', p - 1).let { if (it < 0) 0 else it + 1 }
    val completed = prev.text.substring(lineStart, p)
    return when (val c = listContinuationFor(completed)) {
        null -> null
        is ListContinuation.Exit -> {
            // Remove the marker (keep indent) and drop the newline.
            val cleaned = prev.text.substring(0, lineStart) + c.keepIndent +
                prev.text.substring(insert.replacedEnd)
            val caret = lineStart + c.keepIndent.length
            TextFieldValue(cleaned, TextRange(caret, caret))
        }
        is ListContinuation.Continue -> {
            val out = next.text.substring(0, insert.newlineAt + 1) + c.prefix +
                next.text.substring(insert.spliceAt)
            val caret = insert.newlineAt + 1 + c.prefix.length
            TextFieldValue(out, TextRange(caret, caret))
        }
    }
}

/** Enter pressed with the caret anywhere on a folded heading's display
 *  line: the folded heading stands for its whole subtree, so the result is
 *  a new empty line AFTER the subtree, caret on it, fold untouched. The
 *  heading's own text is never split (a caret mid-title would otherwise
 *  rewrite the hidden title into a fold); a selection confined to the
 *  heading's line is replaced, as Enter replaces a selection anywhere.
 *
 *  Returns null when the edit is not an Enter on a folded heading's line
 *  (list continuation and the plain insertion path take it from there) or
 *  when the edit's removed range reaches outside the heading's own line —
 *  anything touching hidden text is the fold guard's business.
 *
 *  Pure function over the pre-edit [projection]; unit-tested against the
 *  IME shapes [detectNewlineInsert] reports. */
internal fun foldedHeadingEnter(
    prev: TextFieldValue,
    next: TextFieldValue,
    projection: EditorFoldProjection,
): TextFieldValue? {
    if (projection.headings.none { it.folded || it.bodyFolded }) return null
    val insert = detectNewlineInsert(prev, next) ?: return null
    // The caret's source line must be a folded heading's line: a caret
    // anywhere on the heading's display line (start, mid-title, or after
    // the ellipsis) maps into the heading's own source line.
    val caretLine = projection.sourceLineOf(
        maxOf(prev.selection.start, prev.selection.end).coerceIn(0, prev.text.length),
    )
    val heading = projection.headings.firstOrNull {
        (it.folded || it.bodyFolded) && it.sourceLine == caretLine
    } ?: return null
    // The newline must have landed within the heading's own source line
    // (at/inside its text). One mapping shape puts it at the start of the
    // next visible line instead; there the plain insertion already lands
    // visibly after the subtree, so no redirect is needed. And edits whose
    // removed range reaches outside the line touch hidden text — the fold
    // guard's business, never this redirect's.
    val lineStart = projection.sourceLineStart(heading.sourceLine)
    val lineEnd = projection.sourceLineEnd(heading.sourceLine)
    if (insert.newlineAt < lineStart || insert.newlineAt > lineEnd) return null
    if (insert.replacedEnd > lineEnd) return null
    // Rebuild canonically from prev: drop the selection (if any) within
    // the heading's line, then insert one newline after the fold's hidden
    // span. The caret lands after the newline, on the new empty line.
    val selMin = minOf(prev.selection.start, prev.selection.end).coerceIn(0, prev.text.length)
    val selMax = maxOf(prev.selection.start, prev.selection.end).coerceIn(0, prev.text.length)
    val dropped = if (selMax > selMin && selMin >= lineStart && selMax <= lineEnd) selMax - selMin else 0
    val base = if (dropped > 0) prev.text.removeRange(selMin, selMax) else prev.text
    val afterFold = if (heading.hideEndLine + 1 < projection.lineCount) {
        projection.sourceLineStart(heading.hideEndLine + 1)
    } else {
        prev.text.length
    }
    val insertAt = afterFold - dropped
    val out = base.substring(0, insertAt) + "\n" + base.substring(insertAt)
    // The caret sits ON the new empty line: the inserted `\n` terminates
    // it, so the line's only position is insertAt itself (one past would
    // be the start of the next line, and typing there would prefix that
    // line's text).
    val caret = insertAt
    return TextFieldValue(out, TextRange(caret, caret))
}

/**
 * If a newline was added on a list item but [continueList] did not rewrite
 * it, return a privacy-preserving payload for `list_cont_miss` telemetry.
 * Hunks are codepoints of the *diff*, not the note body — enough to see
 * NBSP vs space vs composing-span recommit, not enough to reconstruct the
 * line. Returns null when this isn't a missed list-Enter.
 */
internal fun listContinuationMissPayload(
    prev: TextFieldValue,
    next: TextFieldValue,
): Map<String, Any?>? {
    if (continueList(prev, next) != null) return null
    val prevNl = prev.text.count { isNewlineChar(it) }
    val nextNl = next.text.count { isNewlineChar(it) }
    if (nextNl != prevNl + 1) return null
    val selMax = maxOf(prev.selection.start, prev.selection.end).coerceIn(0, prev.text.length)
    val lineStart = if (selMax == 0) 0
        else prev.text.lastIndexOf('\n', selMax - 1).let { if (it < 0) 0 else it + 1 }
    val rawLine = prev.text.substring(lineStart, selMax)
    val trimmed = rawLine.trimEnd { isHorizontalWs(it) }
    val kind = listContinuationFor(trimmed) ?: listContinuationFor(rawLine) ?: return null
    val (deleted, inserted) = diffHunks(prev.text, next.text)
    val kindStr = when (kind) {
        is ListContinuation.Continue ->
            if (kind.prefix.contains('[')) "checkbox" else "list"
        is ListContinuation.Exit -> "exit"
    }
    return mapOf(
        "kind" to kindStr,
        "delta" to (next.text.length - prev.text.length),
        "prev_sel" to "${prev.selection.start}:${prev.selection.end}",
        "next_sel" to "${next.selection.start}:${next.selection.end}",
        "prev_comp" to prev.composition?.let { "${it.start}:${it.end}" },
        "next_comp" to next.composition?.let { "${it.start}:${it.end}" },
        "trailing_hs" to (rawLine.length - trimmed.length),
        "inserted_cp" to inserted.map { it.code }.take(24),
        "deleted_cp" to deleted.map { it.code }.take(24),
        "reason" to "detect_null",
    )
}

/** Range of the first differing interior hunk: [start, prevEnd) in prev,
 *  [start, nextEnd) in next. Overlapping identical `\n`s can pin the split
 *  on the *pre-existing* newline. */
internal data class DiffRange(val start: Int, val prevEnd: Int, val nextEnd: Int)

internal fun firstDiffRange(prev: String, next: String): DiffRange {
    var i = 0
    val minLen = minOf(prev.length, next.length)
    while (i < minLen && prev[i] == next[i]) i++
    var pe = prev.length
    var ne = next.length
    while (pe > i && ne > i && prev[pe - 1] == next[ne - 1]) {
        pe--
        ne--
    }
    return DiffRange(i, pe, ne)
}

/** First differing interior hunk. Overlapping identical `\n`s can pin the
 *  split on the *pre-existing* newline; that's fine for telemetry (the
 *  hunks still show what the IME changed). */
internal fun diffHunks(prev: String, next: String): Pair<String, String> {
    val h = firstDiffRange(prev, next)
    return prev.substring(h.start, h.prevEnd) to next.substring(h.start, h.nextEnd)
}

private fun String.withTrailingLineBreak(): String =
    if (isEmpty() || endsWith('\n')) this else this + '\n'

// --- Syntax highlighting ----------------------------------------------------

/** Color raw org markup to mirror the view mode. Colors only (no font-weight
 *  / style changes) so the transparent [BasicTextField] overlay stays
 *  metrically identical and the caret lines up exactly. */
private fun highlightOrg(text: String, colors: OrgColors): AnnotatedString = buildAnnotatedString {
    val lines = text.split("\n")
    for ((idx, line) in lines.withIndex()) {
        val start = length
        append(line)
        when {
            line.startsWith("*") -> {
                val starsLen = (HEADLINE_STARS.find(line)?.value?.length ?: 1)
                val level = starsLen
                val lc = colors.levelColor(level)
                addStyle(SpanStyle(color = lc), start, start + line.length)
                // TODO/DONE keyword coloring.
                val after = line.substring(starsLen).trimStart()
                if (after.isNotEmpty()) {
                    val kw = after.substringBefore(' ')
                    if (kw.isNotEmpty() && kw.all { it.isUpperCase() || it == '-' }) {
                        val kwOffsetInLine = line.indexOf(kw, starsLen)
                        if (kwOffsetInLine >= 0) {
                            val kc = if (isDoneKeyword(kw)) colors.doneColor else colors.todoColor
                            addStyle(SpanStyle(color = kc), start + kwOffsetInLine, start + kwOffsetInLine + kw.length)
                        }
                    }
                }
            }
            line.startsWith("#+") -> addStyle(SpanStyle(color = colors.metaColor), start, start + line.length)
            line.startsWith("# ") || line == "#" -> addStyle(SpanStyle(color = colors.metaColor), start, start + line.length)
            line.startsWith(": ") || line == ":" -> addStyle(SpanStyle(color = colors.codeColor), start, start + line.length)
            else -> highlightInline(line, start, colors)
        }
        if (idx < lines.size - 1) append('\n')
    }
}

private fun AnnotatedString.Builder.highlightInline(line: String, start: Int, colors: OrgColors) {
    for (m in ORG_LINK.findAll(line)) {
        addStyle(SpanStyle(color = colors.linkColor), start + m.range.first, start + m.range.last + 1)
    }
    for (m in ORG_DATE.findAll(line)) {
        addStyle(SpanStyle(color = colors.dateColor), start + m.range.first, start + m.range.last + 1)
    }
    // verbatim =…= and code ~…~
    for (m in ORG_VERBATIM.findAll(line)) {
        addStyle(SpanStyle(color = colors.codeColor), start + m.range.first, start + m.range.last + 1)
    }
    for (m in ORG_CODE.findAll(line)) {
        addStyle(SpanStyle(color = colors.codeColor), start + m.range.first, start + m.range.last + 1)
    }
}

private fun isDoneKeyword(kw: String): Boolean =
    kw.equals("DONE", true) || kw.contains("DONE", true) ||
        kw.contains("COMPLETE", true) || kw.contains("CANCEL", true) ||
        kw.contains("ARCHIVE", true)

private val HEADLINE_STARS = Regex("^\\*+")
private val ORG_LINK = Regex("\\[\\[[^\\]]*\\]\\]")
private val ORG_DATE = Regex("[<\\[]\\d{4}-\\d{2}-\\d{2}[^>\\]]*[>\\]]")
private val ORG_VERBATIM = Regex("=[^=\\s][^=]*[^=\\s]=")
private val ORG_CODE = Regex("~[^~\\s][^~]*[^~\\s]~")
