package com.connor.notes.ui.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatIndentDecrease
import androidx.compose.material.icons.automirrored.filled.FormatIndentIncrease
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.KeyboardReturn
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FormatBold
import androidx.compose.material.icons.filled.FormatItalic
import androidx.compose.material.icons.filled.FormatListNumbered
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.FormatStrikethrough
import androidx.compose.material.icons.filled.FormatUnderlined
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Tag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.connor.notes.data.ToolbarButton
import java.io.File

// --- Bounds-safe line geometry ----------------------------------------------

/** Start offset of the line containing [offset] (bounds-safe). */
internal fun lineStartOf(text: String, offset: Int): Int {
    val o = offset.coerceIn(0, text.length)
    if (o == 0) return 0
    return text.lastIndexOf('\n', o - 1).let { if (it < 0) 0 else it + 1 }
}

/** End of the line containing [offset], exclusive of its newline (bounds-safe). */
internal fun lineEndOf(text: String, offset: Int): Int {
    val o = offset.coerceIn(0, text.length)
    return text.indexOf('\n', o).let { if (it < 0) text.length else it }
}

/** Full [ls, le) range of every line touched by [selection]. All offsets are
 *  coerced first — a stale out-of-range selection must degrade to a clamp,
 *  never a StringIndexOutOfBoundsException (the August 2026 crash class). */
internal fun touchedLineRange(text: String, selection: TextRange): Pair<Int, Int> {
    val selMin = minOf(selection.start, selection.end).coerceIn(0, text.length)
    val selMax = maxOf(selection.start, selection.end).coerceIn(0, text.length)
    return lineStartOf(text, selMin) to lineEndOf(text, selMax)
}

/** Char offset of the start of the 0-based [line] (clamped to the document). */
internal fun offsetOfLine(text: String, line: Int): Int {
    if (line <= 0) return 0
    var offset = 0
    var n = 0
    for (l in text.split('\n')) {
        if (n == line) return offset.coerceAtMost(text.length)
        offset += l.length + 1
        n++
    }
    return text.length
}

// --- New-button transforms ----------------------------------------------------
// All transforms are pure TextFieldValue -> TextFieldValue functions and
// bounds-safe by construction: every substring index is coerced into
// [0, text.length] before use.

/** Matches a bullet/marker head: indentation + `-`/`+`/`N.`/`N)` + space.
 *  Group 1 = head, group 2 = content after it. */
private val BulletHead = Regex("""^(\s*(?:[-+]|\d+[.)]) +)(.*)$""")

/** Cycle the org checkbox state of one line: `[ ]`→`[X]`, `[X]`/`[x]`/`[-]`→
 *  `[ ]`, a bullet without a checkbox gains `[ ] `, a plain line becomes
 *  `- [ ] line`. */
internal fun cycleCheckboxLine(line: String): String {
    val m = BulletHead.find(line)
    if (m == null) {
        return if (line.isBlank()) "- [ ] " else "- [ ] $line"
    }
    val head = m.groupValues[1]
    val rest = m.groupValues[2]
    return when {
        rest.startsWith("[ ]") -> head + "[X]" + rest.substring(3)
        rest.startsWith("[X]") || rest.startsWith("[x]") || rest.startsWith("[-]") ->
            head + "[ ]" + rest.substring(3)
        else -> head + "[ ] " + rest
    }
}

/** Cycle the checkbox state of every line touched by the selection (the
 *  current line when the caret has no selection). Collapses to a CARET on
 *  the first touched line — the pre-fix selection-of-the-whole-line made
 *  the next typed character replace the line the button had just marked
 *  (2026-12 no-select fix). The caret keeps its position within the line,
 *  shifted by that line's marker delta (plain→`- [ ] ` grows the line by
 *  6; `[ ]`↔`[X]` is length-neutral), so typing inserts where the user
 *  was, never over the line. */
internal fun cycleCheckbox(tv: TextFieldValue): TextFieldValue {
    val text = tv.text
    val (ls, le) = touchedLineRange(text, tv.selection)
    val oldBlock = text.substring(ls, le)
    val newBlock = oldBlock.split('\n').joinToString("\n") { cycleCheckboxLine(it) }
    val newText = text.substring(0, ls) + newBlock + text.substring(le)
    val selMin = minOf(tv.selection.start, tv.selection.end)
    val within = (selMin - ls).coerceIn(0, oldBlock.substringBefore('\n').length)
    val caret = (ls + within + (newBlock.substringBefore('\n').length - oldBlock.substringBefore('\n').length))
        .coerceIn(ls, ls + newBlock.substringBefore('\n').length)
    return TextFieldValue(newText, TextRange(caret, caret))
}

/** Duplicate every line touched by the selection directly below it; the
 *  selection moves onto the copy. */
internal fun duplicateLines(tv: TextFieldValue): TextFieldValue {
    val text = tv.text
    val (ls, le) = touchedLineRange(text, tv.selection)
    val block = text.substring(ls, le)
    val newText = text.substring(0, le) + "\n" + block + text.substring(le)
    val copyStart = (ls + block.length + 1).coerceIn(0, newText.length)
    val copyEnd = (copyStart + block.length).coerceIn(0, newText.length)
    return TextFieldValue(newText, TextRange(copyStart, copyEnd))
}

/** Delete every line touched by the selection, including each block's
 *  trailing newline. The caret lands where the block was. */
internal fun deleteLines(tv: TextFieldValue): TextFieldValue {
    val text = tv.text
    val (ls, le) = touchedLineRange(text, tv.selection)
    // Include the newline after the block; if the block ends the document
    // there is nothing extra to swallow.
    val delEnd = (le + 1).coerceAtMost(text.length)
    val newText = text.substring(0, ls) + text.substring(delEnd)
    val caret = ls.coerceIn(0, newText.length)
    return TextFieldValue(newText, TextRange(caret, caret))
}

/** Matches a parser-consistent org headline: `OrgParser.headlineRe`, split.
 *  Stars at column 0, whitespace separator, then the (possibly empty) title.
 *  Group 1 = the stars, group 2 = the separator whitespace, group 3 = the
 *  heading's text content. */
internal val HeadlineLineRe = Regex("""^(\*+)(\s+)(.*)$""")

/** The Insert-headline button's level cycle (2026-11-21 in-place rework).
 *  [currentLevel] is the caret line's own heading level, null when the line
 *  is not a heading; [levelAbove] is the level of the nearest heading
 *  strictly above the caret line, 1 when there is none (A).
 *
 *  A plain line becomes a heading at A; then the level cycles: at A → A+1,
 *  past A (≥ A+1) → 1, below A → +1 (folds back into the cycle). Verified
 *  against Connor's animated mockup: under an H2 → H2,H3,H1,…; under an
 *  H4 → H4,H5,H1,H2,H3,…; no heading above → H1,H2,H1,…. */
internal fun nextHeadlineLevel(currentLevel: Int?, levelAbove: Int): Int = when {
    currentLevel == null -> levelAbove
    currentLevel == levelAbove -> currentLevel + 1
    currentLevel > levelAbove -> 1
    else -> currentLevel + 1 // below A: step up into the cycle
}

/** Level of the nearest heading strictly above [lineStart] (the scan never
 *  looks at the caret's own line), 1 when there is none. Lines above are
 *  matched with the parser's own headline shape, so a line of bare stars
 *  (not a real heading to the parser) does not set A. */
internal fun headlineLevelAbove(text: String, lineStart: Int): Int {
    if (lineStart <= 0) return 1
    val lines = text.substring(0, lineStart).split('\n')
    // The final split element is the empty fragment after the last '\n'.
    for (i in lines.size - 2 downTo 0) {
        val m = HeadlineLineRe.matchEntire(lines[i]) ?: continue
        return m.groupValues[1].length
    }
    return 1
}

/** The Insert-headline button: cycle the caret line's heading level IN
 *  PLACE — the button never inserts a line. The caret line's existing text
 *  becomes the heading text; on a heading line the stars are replaced, on a
 *  plain line stars + a space are prepended (the parser needs `\*+ \s` to
 *  see a heading, so a stars line keeps its whitespace run verbatim and a
 *  plain line gains exactly one separator space). Line count never changes.
 *
 *  The caret is preserved relative to the line's CONTENT: content is the
 *  text after the heading prefix (stars + separator whitespace) on a
 *  heading line, the whole line on a plain line. A caret sitting inside the
 *  prefix counts as content offset 0; both selection ends map through the
 *  same offset, so repeated presses keep cycling the line with the caret
 *  sitting on the same character of the heading name. */
internal fun cycleHeadline(tv: TextFieldValue): TextFieldValue {
    val text = tv.text
    val s = lineStartOf(text, tv.selection.start)
    val e = lineEndOf(text, tv.selection.start)
    val line = text.substring(s, e)
    val m = HeadlineLineRe.matchEntire(line)
    val level = nextHeadlineLevel(m?.groupValues?.get(1)?.length, headlineLevelAbove(text, s))
    val stars = "*".repeat(level)
    // The transform preserves the content (and, on heading lines, the
    // existing separator) verbatim, so a content offset always lands on the
    // same character after the press, whatever the prefix did.
    val oldPrefixLen: Int
    val newPrefixLen: Int
    val newLine: String
    if (m != null) {
        val sep = m.groupValues[2]
        oldPrefixLen = m.groupValues[1].length + sep.length
        newLine = stars + sep + m.groupValues[3]
        newPrefixLen = level + sep.length
    } else {
        oldPrefixLen = 0
        newLine = "$stars $line"
        newPrefixLen = level + 1
    }
    val contentLen = line.length - oldPrefixLen
    val newText = text.substring(0, s) + newLine + text.substring(e)
    fun mapped(offset: Int): Int {
        val contentOffset = (offset - s - oldPrefixLen).coerceIn(0, contentLen)
        return s + newPrefixLen + contentOffset
    }
    return TextFieldValue(newText, TextRange(mapped(tv.selection.start), mapped(tv.selection.end)))
}

/** Insert a newline after the current line ([above] = false — the caret ends
 *  on the new empty line below) or before it ([above] = true — the caret ends
 *  on the new empty line above). Deliberately bypasses list continuation:
 *  this is a structural insert, not Enter. */
internal fun startNewLine(tv: TextFieldValue, above: Boolean): TextFieldValue {
    val text = tv.text
    val caretEnd = maxOf(tv.selection.start, tv.selection.end).coerceIn(0, text.length)
    val at = if (above) lineStartOf(text, caretEnd) else lineEndOf(text, caretEnd)
    val newText = text.substring(0, at) + "\n" + text.substring(at)
    val caret = (at + 1).coerceIn(0, newText.length)
    return TextFieldValue(newText, TextRange(caret, caret))
}

private const val QUOTE_BEGIN = "#+begin_quote"
private const val QUOTE_END = "#+end_quote"

/** Wrap the lines touched by the selection in `#+begin_quote` / `#+end_quote`.
 *  If the lines sit inside (or exactly span) a quote block, the wrapping is
 *  removed instead — consistent with the toolbar's other toggles. */
internal fun toggleQuote(tv: TextFieldValue): TextFieldValue {
    val text = tv.text
    val selMin = minOf(tv.selection.start, tv.selection.end).coerceIn(0, text.length)
    val selMax = maxOf(tv.selection.start, tv.selection.end).coerceIn(0, text.length)
    val ls = lineStartOf(text, selMin)
    val le = lineEndOf(text, selMax)

    // Nearest "#+begin_quote" scanning up from the first touched line (an
    // unrelated "#+end_quote" above stops the search — the block above is
    // not ours). If the caret sits ON an "#+end_quote" line, keep scanning
    // past it: its begin is above and the caret line is that block's end.
    var beginLine = -1
    var p = ls
    while (true) {
        val s = lineStartOf(text, p)
        val line = text.substring(s, lineEndOf(text, s))
        if (line.startsWith(QUOTE_BEGIN)) { beginLine = s; break }
        if (line.startsWith(QUOTE_END) && s != ls) break
        if (s == 0) break
        p = s - 1
    }
    // Nearest "#+end_quote" scanning down from the last touched line. If the
    // caret sits ON the begin line, skip past it — its own end is below.
    var endLine = -1
    var q = le
    while (true) {
        val s = lineStartOf(text, q)
        val line = text.substring(s, lineEndOf(text, s))
        val lineStop = lineEndOf(text, s)
        if (line.startsWith(QUOTE_END)) { endLine = s; break }
        if (line.startsWith(QUOTE_BEGIN)) {
            if (s == beginLine) {
                if (lineStop >= text.length) break
                q = lineStop + 1
                continue
            }
            break
        }
        if (lineStop >= text.length) break
        q = lineStop + 1
    }
    if (beginLine >= 0 && endLine >= 0) {
        // Unwrap: drop the begin line + its newline, then the end line + its
        // newline (a missing trailing newline just drops the line text).
        val beginStop = (lineEndOf(text, beginLine) + 1).coerceAtMost(text.length)
        val endStop = (lineEndOf(text, endLine) + 1).coerceAtMost(text.length)
        val newText = text.substring(0, beginLine) +
            text.substring(beginStop, endLine) +
            text.substring(endStop)
        val caret = beginLine.coerceIn(0, newText.length)
        return TextFieldValue(newText, TextRange(caret, caret))
    }
    // Wrap. The original selection shifts by the inserted begin line.
    val begin = "$QUOTE_BEGIN\n"
    val newText = text.substring(0, ls) + begin +
        text.substring(ls, le) + "\n" + QUOTE_END + text.substring(le)
    val newMin = (selMin + begin.length).coerceIn(0, newText.length)
    val newMax = (selMax + begin.length).coerceIn(0, newText.length)
    return TextFieldValue(newText, TextRange(newMin, newMax))
}

/** Insert [content] at the caret (bounds-safe; no-op on empty content). */
internal fun insertSnippetAt(tv: TextFieldValue, content: String): TextFieldValue {
    if (content.isEmpty()) return tv
    val text = tv.text
    val s = tv.selection.start.coerceIn(0, text.length)
    val newText = text.substring(0, s) + content + text.substring(s)
    val caret = (s + content.length).coerceIn(0, newText.length)
    return TextFieldValue(newText, TextRange(caret, caret))
}

/** Org hyperlink for [url]/[description]: `[[url][description]]`, or
 *  `[[url]]` when the description is blank. */
internal fun hyperlinkText(url: String, description: String): String {
    val u = url.trim()
    val d = description.trim()
    return if (d.isEmpty()) "[[$u]]" else "[[$u][$d]]"
}

/** Replace the selection (or insert at the caret) with a hyperlink to
 *  [url]; caret lands right after the inserted link. Blank URL is a no-op. */
internal fun insertHyperlink(tv: TextFieldValue, url: String, description: String): TextFieldValue {
    if (url.isBlank()) return tv
    val text = tv.text
    val s = minOf(tv.selection.start, tv.selection.end).coerceIn(0, text.length)
    val e = maxOf(tv.selection.start, tv.selection.end).coerceIn(0, text.length)
    val replacement = hyperlinkText(url, description)
    val newText = text.substring(0, s) + replacement + text.substring(e)
    val caret = (s + replacement.length).coerceIn(0, newText.length)
    return TextFieldValue(newText, TextRange(caret, caret))
}

/** The trimmed [text] if it looks like a single web URL, else empty.
 *  Used for the clipboard prefill: one token, a scheme or www. head,
 *  and a dot in the host part. */
internal fun hyperlinkPrefillUrl(text: String?): String {
    val t = text?.trim().orEmpty()
    if (t.isEmpty() || t.any { it.isWhitespace() }) return ""
    val rest = when {
        t.startsWith("https://", ignoreCase = true) -> t.substring(8)
        t.startsWith("http://", ignoreCase = true) -> t.substring(7)
        t.startsWith("www.", ignoreCase = true) -> t.substring(4)
        else -> return ""
    }
    return if (rest.contains('.') && rest.none { it == '[' || it == ']' }) t else ""
}

/** Selected text of [tv] (bounds-safe), for the description prefill. */
internal fun selectedText(tv: TextFieldValue): String {
    val s = minOf(tv.selection.start, tv.selection.end).coerceIn(0, tv.text.length)
    val e = maxOf(tv.selection.start, tv.selection.end).coerceIn(0, tv.text.length)
    return tv.text.substring(s, e)
}

/** Small non-scrollable overlay for the hyperlink button: URL field
 *  (prefilled from a URL-looking clipboard) and description field
 *  (prefilled from the editor selection). Confirm inserts; cancel and
 *  dismiss change nothing. Sized to fit its content at once. */
@Composable
internal fun HyperlinkDialog(
    initialUrl: String,
    initialDescription: String,
    onInsert: (url: String, description: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var url by remember { mutableStateOf(initialUrl) }
    var description by remember { mutableStateOf(initialDescription) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Insert hyperlink") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("URL") },
                    singleLine = true,
                    modifier = Modifier.semantics { contentDescription = "Hyperlink URL" },
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Description") },
                    singleLine = true,
                    modifier = Modifier.semantics { contentDescription = "Hyperlink description" },
                )
            }
        },
        confirmButton = {
            TextButton(enabled = url.isNotBlank(), onClick = { onInsert(url, description) }) { Text("Insert") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Insert [before]/[after] around the selection/caret, caret before [after]
 *  when nothing is selected (bounds-safe variant of wrapSelection). */
internal fun insertSurround(tv: TextFieldValue, before: String, after: String): TextFieldValue {
    val text = tv.text
    val s = minOf(tv.selection.start, tv.selection.end).coerceIn(0, text.length)
    val e = maxOf(tv.selection.start, tv.selection.end).coerceIn(0, text.length)
    val selected = text.substring(s, e)
    val replacement = before + selected + after
    val newText = text.substring(0, s) + replacement + text.substring(e)
    val caret = (s + replacement.length - after.length).coerceIn(0, newText.length)
    return TextFieldValue(newText, TextRange(caret, caret))
}

// --- Check list long-press support -------------------------------------------

internal data class ChecklistItem(val offset: Int, val text: String)

private val CheckboxLine = Regex("""^\s*(?:[-+]|\d+[.)]) \[[ Xx-]\]""")

/** Every checkbox line in the document, with the char offset of its start
 *  (what the dialog jumps the caret to). */
internal fun checklistItems(text: String): List<ChecklistItem> {
    val items = mutableListOf<ChecklistItem>()
    var offset = 0
    for (line in text.split('\n')) {
        if (CheckboxLine.containsMatchIn(line)) items.add(ChecklistItem(offset, line))
        offset += line.length + 1
    }
    return items
}

// --- Special Key --------------------------------------------------------------

/** The Special Key menu entries (modeled on Markor's dialog, minus the
 *  entries that have no meaning in this editor: no preview to "jump to
 *  cursor" from, no printer page breaks). Every entry must be handled. */
internal enum class SpecialKeyEntry(val label: String) {
    PageUp("Page up"),
    PageDown("Page down"),
    LineStart("Line start (Home)"),
    LineEnd("Line end (End)"),
    DocumentStart("Document start"),
    DocumentEnd("Document end"),
    GoToLine("Go to line"),
    SelectCurrentLine("Select current line"),
    SelectLines("Select lines (range)"),
    SelectAll("Select all"),
    DuplicateLine("Duplicate line"),
    InsertTab("Insert Tab"),
    EmSpace("Em space"),
    ZeroWidthSpace("Zero-width space"),
    PunctuationMarks("»«"),
    Shrug("¯\\_(ツ)_/¯"),
}

@Composable
internal fun SpecialKeyDialog(
    onEntry: (SpecialKeyEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Special key") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SpecialKeyEntry.entries.forEach { entry ->
                    TextButton(
                        onClick = { onEntry(entry) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(entry.label, modifier = Modifier.fillMaxWidth()) }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun GoToLineDialog(
    lineCount: Int,
    onGo: (line1based: Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var value by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Go to line") },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { v -> value = v.filter { it.isDigit() } },
                label = { Text("Line (1–$lineCount)") },
                singleLine = true,
            )
        },
        confirmButton = {
            TextButton(
                enabled = value.toIntOrNull()?.let { it in 1..lineCount } == true,
                onClick = { value.toIntOrNull()?.let(onGo) },
            ) { Text("Go") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun SelectLinesDialog(
    lineCount: Int,
    onSelect: (from1based: Int, to1based: Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var from by remember { mutableStateOf("") }
    var to by remember { mutableStateOf("") }
    val f = from.toIntOrNull()
    val t = to.toIntOrNull()
    val valid = f != null && t != null && f in 1..lineCount && t in 1..lineCount
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Select lines") },
        text = {
            Column {
                OutlinedTextField(
                    value = from,
                    onValueChange = { v -> from = v.filter { it.isDigit() } },
                    label = { Text("From line (1–$lineCount)") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = to,
                    onValueChange = { v -> to = v.filter { it.isDigit() } },
                    label = { Text("To line (1–$lineCount)") },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = { if (f != null && t != null) onSelect(f, t) }) {
                Text("Select")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun ChecklistDialog(
    items: List<ChecklistItem>,
    onPick: (offset: Int) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Check list") },
        text = {
            if (items.isEmpty()) {
                Text("No checkbox lines in this note.")
            } else {
                Column(Modifier.verticalScroll(rememberScrollState()).heightIn(max = 360.dp)) {
                    items.forEach { item ->
                        TextButton(
                            onClick = { onPick(item.offset) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                item.text,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// --- Snippets -----------------------------------------------------------------

/** One user-defined insert snippet: a plain text file in the app's private
 *  `filesDir/snippets/` (Markor also stores snippets as files). The most
 *  recently used snippet name is remembered in the hidden `.last_used` file
 *  so a toolbar long-press can re-insert it without the picker. */
internal class SnippetStore(root: File) {
    private val dir: File = root.apply { mkdirs() }

    /** Snippet names (sorted, `.txt` stripped, internal dot-files excluded). */
    fun list(): List<String> =
        dir.listFiles { f -> f.isFile && !f.name.startsWith(".") }
            ?.mapNotNull {
                it.name.removeSuffix(".txt").ifEmpty { null }
            }
            ?.distinct()
            ?.sortedBy { it.lowercase() }
            ?: emptyList()

    fun exists(name: String): Boolean = file(name).isFile

    fun read(name: String): String =
        runCatching { file(name).readText() }.getOrDefault("")

    fun write(name: String, content: String) {
        runCatching { file(name).writeText(content) }
    }

    fun delete(name: String) {
        runCatching { file(name).delete() }
    }

    fun lastUsed(): String? {
        val f = File(dir, LAST_USED)
        val name = runCatching { f.readText().trim() }.getOrNull()
        return name?.ifEmpty { null }?.takeIf { exists(it) }
    }

    fun setLastUsed(name: String) {
        runCatching { File(dir, LAST_USED).writeText(name) }
    }

    private fun file(name: String): File =
        File(dir, name.replace('/', '_') + ".txt")
}

private const val LAST_USED = ".last_used"

private data class SnippetDraft(
    val original: String?, // null = new snippet
    val name: String,
    val content: String,
)

/** The snippet picker: insert on tap, edit/delete per row, create new.
 *  Fully self-contained file IO through [store]. */
@Composable
internal fun SnippetPickerDialog(
    store: SnippetStore,
    onInsert: (name: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var names by remember { mutableStateOf(store.list()) }
    var editing by remember { mutableStateOf<SnippetDraft?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Insert snippet") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).heightIn(max = 420.dp)) {
                if (names.isEmpty()) {
                    Text(
                        "No snippets yet. Create one to reuse text you type often.",
                        Modifier.padding(vertical = 8.dp),
                    )
                }
                names.forEach { name ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(0.dp),
                    ) {
                        TextButton(
                            onClick = { onInsert(name) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                name,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        IconButton(onClick = { editing = SnippetDraft(name, name, store.read(name)) }) {
                            Icon(Icons.Filled.Edit, "Edit snippet $name")
                        }
                        IconButton(onClick = {
                            store.delete(name)
                            names = store.list()
                        }) {
                            Icon(Icons.Filled.Delete, "Delete snippet $name")
                        }
                    }
                }
                TextButton(onClick = { editing = SnippetDraft(null, "", "") }) {
                    Icon(Icons.Filled.Add, null)
                    Text("New snippet")
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
    editing?.let { draft ->
        SnippetEditDialog(
            initialName = draft.name,
            initialContent = draft.content,
            isNew = draft.original == null,
            onSave = { name, content ->
                if (draft.original != null && draft.original != name) store.delete(draft.original)
                store.write(name, content)
                editing = null
                names = store.list()
            },
            onDismiss = { editing = null },
        )
    }
}

@Composable
private fun SnippetEditDialog(
    initialName: String,
    initialContent: String,
    isNew: Boolean,
    onSave: (name: String, content: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(initialName) }
    var content by remember { mutableStateOf(initialContent) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew) "New snippet" else "Edit snippet") },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text("Text to insert") },
                    minLines = 4,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank(),
                onClick = { onSave(name.trim(), content) },
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// --- Icons ---------------------------------------------------------------------

/** The bar icon for each button (also used by the toolbar settings screen —
 *  the settings rows show the same icon the bar renders). */
internal fun ToolbarButton.icon(): ImageVector = when (this) {
    ToolbarButton.Undo -> Icons.AutoMirrored.Filled.Undo
    ToolbarButton.Redo -> Icons.AutoMirrored.Filled.Redo
    ToolbarButton.Headline -> Icons.Filled.Add
    ToolbarButton.UnorderedList -> Icons.AutoMirrored.Filled.FormatListBulleted
    ToolbarButton.OrderedList -> Icons.Filled.FormatListNumbered
    ToolbarButton.Outdent -> Icons.AutoMirrored.Filled.FormatIndentDecrease
    ToolbarButton.Indent -> Icons.AutoMirrored.Filled.FormatIndentIncrease
    ToolbarButton.Bold -> Icons.Filled.FormatBold
    ToolbarButton.Italic -> Icons.Filled.FormatItalic
    ToolbarButton.Underline -> Icons.Filled.FormatUnderlined
    ToolbarButton.Strikethrough -> Icons.Filled.FormatStrikethrough
    ToolbarButton.Code -> Icons.Filled.Code
    ToolbarButton.Link -> Icons.Filled.Link
    ToolbarButton.Hyperlink -> Icons.Filled.Public
    ToolbarButton.AttachImage -> Icons.Filled.Image
    ToolbarButton.InsertDate -> Icons.Filled.CalendarToday
    ToolbarButton.SpecialKey -> Icons.Filled.Keyboard
    ToolbarButton.CheckList -> Icons.Filled.Checklist
    ToolbarButton.DuplicateLines -> Icons.Filled.ContentCopy
    ToolbarButton.DeleteLines -> Icons.Filled.Delete
    ToolbarButton.InsertSnippet -> Icons.Filled.Description
    ToolbarButton.StartNewLine -> Icons.AutoMirrored.Filled.KeyboardReturn
    ToolbarButton.Quote -> Icons.Filled.FormatQuote
    ToolbarButton.Tags -> Icons.Filled.Tag
}
