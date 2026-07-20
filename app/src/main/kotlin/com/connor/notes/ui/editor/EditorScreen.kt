package com.connor.notes.ui.editor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatIndentDecrease
import androidx.compose.material.icons.automirrored.filled.FormatIndentIncrease
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.FormatBold
import androidx.compose.material.icons.filled.FormatItalic
import androidx.compose.material.icons.filled.FormatListNumbered
import androidx.compose.material.icons.filled.FormatStrikethrough
import androidx.compose.material.icons.filled.FormatUnderlined
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.connor.notes.NotesApp
import com.connor.notes.ui.resolveSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A plain-text org editor with a formatting toolbar. Mirrors the original's
 *  `editor/editor.dart`:
 *  - the text area is a borderless, fill-the-screen multi-line field that
 *    selects and scrolls natively (the original app uses a no-border `TextField` with
 *    `maxLines: null` in a `SingleChildScrollView`);
 *  - the formatting toolbar floats at the bottom and rises above the software
 *    keyboard (`.imePadding()`), so it stays visible while typing;
 *  - on save it returns the new text via [onSave] (which the document route
 *    feeds back into the open document) — it does not write directly. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    app: NotesApp,
    sourceType: String,
    sourceArg: String,
    onSave: (String) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val source = remember(sourceType, sourceArg) { resolveSource(context, app, sourceType, sourceArg) }
    var fieldValue by remember { mutableStateOf(TextFieldValue("")) }
    var original by remember { mutableStateOf("") }
    var loaded by remember { mutableStateOf(false) }
    var showDiscard by remember { mutableStateOf(false) }

    LaunchedEffect(source) {
        if (source != null) {
            val text = withContext(Dispatchers.IO) { source.content() }
            original = text
            fieldValue = TextFieldValue(text)
            loaded = true
        }
    }

    val dirty = loaded && fieldValue.text != original

    // Back press: confirm discard if there are unsaved edits.
    BackHandler(enabled = dirty) { showDiscard = true }

    fun save() { onSave(fieldValue.text.withTrailingLineBreak()) }

    Scaffold(
        modifier = Modifier.onPreviewKeyEvent { e ->
            // Ctrl-S → save, Ctrl-W → close (matches the original's editor shortcuts).
            if (e.type == KeyEventType.KeyUp && e.isCtrlPressed) {
                when (e.key) {
                    Key.S -> { save(); true }
                    Key.W -> { onClose(); true }
                    else -> false
                }
            } else false
        },
        topBar = {
            TopAppBar(
                title = { Text(source?.name ?: "Edit") },
                navigationIcon = {
                    IconButton(onClick = { if (dirty) showDiscard = true else onClose() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close")
                    }
                },
                actions = {
                    IconButton(enabled = loaded, onClick = { save() }) {
                        Icon(Icons.Filled.Save, contentDescription = "Save")
                    }
                },
            )
        },
    ) { padding ->
        // imePadding on the whole column lifts the toolbar above the software
        // keyboard; the text field takes the remaining space (weight 1f) and
        // scrolls internally, so the toolbar never overlaps the caret.
        Column(modifier = Modifier.fillMaxSize().padding(padding).imePadding()) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (loaded) {
                    TextField(
                        value = fieldValue,
                        onValueChange = { fieldValue = it },
                        modifier = Modifier.fillMaxSize(),
                        textStyle = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 16.sp,
                            lineHeight = 22.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        // maxLines = MAX → multi-line; the field scrolls internally
                        // when text overflows its viewport (matches the original's
                        // `maxLines: null` TextField in a SingleChildScrollView).
                        maxLines = Int.MAX_VALUE,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            disabledContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            disabledIndicatorColor = Color.Transparent,
                            focusedTextColor = MaterialTheme.colorScheme.onSurface,
                            unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                        ),
                    )
                }
            }
            if (loaded) {
                EditorToolbar(fieldValue, onChange = { fieldValue = it })
            }
        }
    }

    if (showDiscard) {
        AlertDialog(
            onDismissRequest = { showDiscard = false },
            title = { Text("Discard changes?") },
            text = { Text("You have unsaved edits.") },
            confirmButton = { TextButton(onClick = { showDiscard = false; onClose() }) { Text("Discard") } },
            dismissButton = { TextButton(onClick = { showDiscard = false }) { Text("Keep editing") } },
        )
    }
}

/** the original's editor toolbar: a rounded, floating, horizontally-scrollable bar of
 *  formatting actions. */
@Composable
private fun EditorToolbar(tv: TextFieldValue, onChange: (TextFieldValue) -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        tonalElevation = 3.dp,
        shadowElevation = 6.dp,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            ToolbarBtn(Icons.Filled.FormatBold, "Bold") { onChange(wrap(tv, "*")) }
            ToolbarBtn(Icons.Filled.FormatItalic, "Italic") { onChange(wrap(tv, "/")) }
            ToolbarBtn(Icons.Filled.FormatUnderlined, "Underline") { onChange(wrap(tv, "_")) }
            ToolbarBtn(Icons.Filled.FormatStrikethrough, "Strikethrough") { onChange(wrap(tv, "+")) }
            ToolbarBtn(Icons.Filled.Code, "Code") { onChange(wrap(tv, "=")) }
            ToolbarBtn(Icons.Filled.Link, "Link") { onChange(insertLink(tv)) }
            ToolbarBtn(Icons.Filled.CalendarToday, "Insert date") { onChange(insertDate(tv)) }
            ToolbarBtn(Icons.AutoMirrored.Filled.FormatListBulleted, "Unordered list") { onChange(toggleLinePrefix(tv, "- ")) }
            ToolbarBtn(Icons.Filled.FormatListNumbered, "Ordered list") { onChange(toggleLinePrefix(tv, "1. ")) }
            ToolbarBtn(Icons.AutoMirrored.Filled.FormatIndentDecrease, "Outdent") { onChange(changeIndent(tv, +1)) }
            ToolbarBtn(Icons.AutoMirrored.Filled.FormatIndentIncrease, "Indent") { onChange(changeIndent(tv, -1)) }
        }
    }
}

@Composable
private fun ToolbarBtn(icon: androidx.compose.ui.graphics.vector.ImageVector, desc: String, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(icon, contentDescription = desc) }
}

// --- Selection-aware text transforms ----------------------------------

/** Wrap the selection (or caret) in a [marker], unwrapping if already wrapped. */
private fun wrap(tv: TextFieldValue, marker: String): TextFieldValue {
    val text = tv.text
    val sel = tv.selection
    if (sel.collapsed) {
        val insert = marker + marker
        val newText = text.substring(0, sel.start) + insert + text.substring(sel.start)
        return TextFieldValue(newText, TextRange(sel.start + marker.length, sel.start + marker.length))
    }
    val (s, e) = minOf(sel.start, sel.end) to maxOf(sel.start, sel.end)
    val already = s >= marker.length && e + marker.length <= text.length &&
        text.substring(s - marker.length, s) == marker &&
        text.substring(e, e + marker.length) == marker
    val newText = if (already) {
        text.removeRange(e, e + marker.length).removeRange(s - marker.length, s)
    } else {
        text.substring(0, s) + marker + text.substring(s, e) + marker + text.substring(e)
    }
    return TextFieldValue(newText, if (already) TextRange(s - marker.length, e - marker.length) else TextRange(s, e + 2 * marker.length))
}

/** Insert a `[[cursor]]` link template. */
private fun insertLink(tv: TextFieldValue): TextFieldValue {
    val s = tv.selection.start
    val insert = "[[]]"
    val newText = tv.text.substring(0, s) + insert + tv.text.substring(s)
    return TextFieldValue(newText, TextRange(s + 2, s + 2))
}

/** Insert an inactive timestamp at the caret. */
private fun insertDate(tv: TextFieldValue): TextFieldValue {
    val stamp = "[" + SimpleDateFormat("yyyy-MM-dd EEE", Locale.getDefault()).format(Date()) + "]"
    val s = tv.selection.start
    val newText = tv.text.substring(0, s) + stamp + tv.text.substring(s)
    return TextFieldValue(newText, TextRange(s + stamp.length, s + stamp.length))
}

/** Toggle a per-line [prefix] (e.g. "- ") on every selected line. */
private fun toggleLinePrefix(tv: TextFieldValue, prefix: String): TextFieldValue {
    val text = tv.text
    val (s, e) = lineRangeFor(text, tv.selection.start, tv.selection.end)
    val block = text.substring(s, e)
    val lines = block.split("\n")
    val allHave = lines.isNotEmpty() && lines.all { it.startsWith(prefix) }
    val newLines = lines.map { if (allHave) it.removePrefix(prefix) else prefix + it }
    val newBlock = newLines.joinToString("\n")
    val newText = text.substring(0, s) + newBlock + text.substring(e)
    return TextFieldValue(newText, TextRange(s, s + newBlock.length))
}

/** Indent (+1 step) or outdent (-1 step) selected lines by two spaces. */
private fun changeIndent(tv: TextFieldValue, direction: Int): TextFieldValue {
    val text = tv.text
    val (s, e) = lineRangeFor(text, tv.selection.start, tv.selection.end)
    val block = text.substring(s, e)
    val newBlock = block.split("\n").joinToString("\n") { line ->
        if (direction > 0) "  $line"
        else line.removePrefix("  ")
    }
    val newText = text.substring(0, s) + newBlock + text.substring(e)
    return TextFieldValue(newText, TextRange(s, s + newBlock.length))
}

private fun lineRangeFor(text: String, a: Int, b: Int): Pair<Int, Int> {
    val start = minOf(a, b)
    val end = maxOf(a, b)
    val lineStart = text.lastIndexOf('\n', start).let { if (it < 0) 0 else it + 1 }
    val lineEnd = text.indexOf('\n', end).let { if (it < 0) text.length else it }
    return lineStart to lineEnd
}

private fun String.withTrailingLineBreak(): String =
    if (isEmpty() || endsWith('\n')) this else this + '\n'
