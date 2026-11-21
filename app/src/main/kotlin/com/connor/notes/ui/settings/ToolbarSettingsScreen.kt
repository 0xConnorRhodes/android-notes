package com.connor.notes.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.connor.notes.NotesApp
import com.connor.notes.data.PreferencesData
import com.connor.notes.data.ToolbarButton
import com.connor.notes.ui.editor.icon
import kotlinx.coroutines.launch

/** Editor-toolbar customization (modeled on Markor's "Action order" screen,
 *  with its verified flaws fixed): one row per button with the bar's real
 *  icon, a show/hide switch per row, three reorder methods (long-press a row
 *  anywhere and drag it, the drag handle, and the up/down buttons), a
 *  whole-bar switch, and a true factory reset. Every change persists
 *  immediately and applies to already-open editors (the editor bar renders
 *  from the prefs flow).
 *
 *  Fixed vs Markor: the reset here restores the SHIPPED defaults (not the
 *  state at screen open) and confirms first; changes apply live (no reopen
 *  needed); up/down buttons exist alongside the drag handle; and there is
 *  explanatory text at the top. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolbarSettingsScreen(app: NotesApp, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val prefs by app.preferences.flow.collectAsState(initial = PreferencesData())
    var confirmReset by remember { mutableStateOf(false) }
    // Local order snapshot so drags and repeated up/down taps stay instant;
    // every move persists the FULL list, so the last write always wins and
    // the flow round-trip can't interleave moves.
    var localOrder by remember(prefs.toolbar.order) { mutableStateOf(prefs.toolbar.order) }

    /** Move [button] [delta] rows; the index is resolved per call so rapid
     *  up/down taps and a drag's repeated threshold crossings (both arrive
     *  between recompositions, holding a stale captured index) always move
     *  the right row. */
    fun moveButton(button: ToolbarButton, delta: Int): Boolean {
        val from = localOrder.indexOf(button)
        val to = from + delta
        if (from < 0 || to < 0 || from >= localOrder.size || to >= localOrder.size) return false
        val updated = localOrder.toMutableList()
        val item = updated.removeAt(from)
        updated.add(to, item)
        localOrder = updated
        scope.launch { app.preferences.setToolbarOrder(updated) }
        return true
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Edit toolbar") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
            )
        },
    ) { padding ->
        LazyColumn(modifier = Modifier.fillMaxSize().padding(padding)) {
            item {
                Text(
                    "Reorder the buttons on the editor toolbar, hide the ones you don't use, or hide the whole toolbar. Long-press a row and drag to move it, or use the handle or the arrows. Changes apply to open editors immediately.",
                    Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                ListItem(
                    headlineContent = { Text("Show toolbar") },
                    supportingContent = { Text("Show the button bar while editing") },
                    trailingContent = {
                        Switch(
                            checked = prefs.toolbar.visible,
                            onCheckedChange = { v -> scope.launch { app.preferences.setToolbarVisible(v) } },
                            modifier = Modifier.semantics { contentDescription = "Show toolbar switch" },
                        )
                    },
                )
            }
            item { HorizontalDivider() }
            items(localOrder, key = { it.id }) { button ->
                val index = localOrder.indexOf(button)
                val hidden = button in prefs.toolbar.hidden
                ToolbarSettingsRow(
                    button = button,
                    hidden = hidden,
                    canMoveUp = index > 0,
                    canMoveDown = index < localOrder.size - 1,
                    onToggleHidden = { hide ->
                        scope.launch {
                            val updated = if (hide) prefs.toolbar.hidden + button else prefs.toolbar.hidden - button
                            app.preferences.setToolbarHidden(updated)
                        }
                    },
                    onMove = { delta -> moveButton(button, delta) },
                )
            }
            item { HorizontalDivider() }
            item {
                ListItem(
                    headlineContent = { Text("Reset toolbar to defaults") },
                    supportingContent = { Text("Shipped button order, every button visible") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { confirmReset = true },
                )
            }
        }
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Reset toolbar to defaults?") },
            text = { Text("Restores the shipped button order, shows every button, and turns the toolbar back on.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmReset = false
                    scope.launch { app.preferences.resetToolbar() }
                }) { Text("Reset") }
            },
            dismissButton = {
                TextButton(onClick = { confirmReset = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun ToolbarSettingsRow(
    button: ToolbarButton,
    hidden: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onToggleHidden: (hide: Boolean) -> Unit,
    onMove: (delta: Int) -> Boolean,
) {
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val rowHeightPx = with(density) { 56.dp.toPx() }
    var dragOffsetY by remember { mutableStateOf(0f) }
    ListItem(
        modifier = Modifier
            .fillMaxWidth()
            .zIndex(if (dragOffsetY != 0f) 1f else 0f)
            .graphicsLayer { translationY = dragOffsetY }
            .pointerInput(Unit) {
                // Long-press ANYWHERE on the row lifts it; dragging then moves
                // it (2026-11-21 — third reorder method, same as the mockup).
                // The drag-handle icon stays as the visual affordance but the
                // gesture deliberately lives on the whole row: one handler, so
                // a long-press on/near the handle behaves identically. Quick
                // taps on the switch and up/down buttons consume their events
                // and cancel the pending long-press, so the three reorder
                // methods can never fight.
                detectDragGesturesAfterLongPress(
                    onDragStart = {
                        dragOffsetY = 0f
                        // One tick the moment the long press registers and
                        // the row lifts, so the user feels it become
                        // draggable before moving it. Activation only: the
                        // drag itself stays silent, and the up/down buttons
                        // never vibrate.
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    },
                    onDrag = { change, drag ->
                        change.consume()
                        dragOffsetY += drag.y
                        // Swap one row per half-row of travel; the swap is
                        // applied (and persisted) the moment the threshold is
                        // crossed, so the dragged row tracks the finger.
                        while (dragOffsetY <= -rowHeightPx / 2) {
                            if (!onMove(-1)) { dragOffsetY = 0f; break }
                            dragOffsetY += rowHeightPx
                        }
                        while (dragOffsetY >= rowHeightPx / 2) {
                            if (!onMove(1)) { dragOffsetY = 0f; break }
                            dragOffsetY -= rowHeightPx
                        }
                    },
                    onDragEnd = { dragOffsetY = 0f },
                    onDragCancel = { dragOffsetY = 0f },
                )
            },
        leadingContent = { Icon(button.icon(), button.label) },
        headlineContent = { Text(button.label) },
        trailingContent = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(0.dp),
            ) {
                IconButton(
                    enabled = canMoveUp,
                    onClick = { onMove(-1) },
                    modifier = Modifier.size(36.dp),
                ) { Icon(Icons.Filled.KeyboardArrowUp, "Move ${button.label} up") }
                IconButton(
                    enabled = canMoveDown,
                    onClick = { onMove(1) },
                    modifier = Modifier.size(36.dp),
                ) { Icon(Icons.Filled.KeyboardArrowDown, "Move ${button.label} down") }
                Switch(
                    checked = !hidden,
                    // Compose passes the NEW checked state (true = show); the
                    // row's callback wants "hide".
                    onCheckedChange = { show -> onToggleHidden(!show) },
                    modifier = Modifier.semantics { contentDescription = "Show ${button.label} switch" },
                )
                Icon(
                    Icons.Filled.DragHandle,
                    "Drag to reorder ${button.label}",
                    modifier = Modifier.size(32.dp),
                )
            }
        },
    )
}
