package com.connor.notes.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.connor.notes.BuildConfig
import com.connor.notes.NotesApp
import com.connor.notes.data.Policy
import com.connor.notes.data.PreferencesData
import com.connor.notes.data.ThemeMode
import com.connor.notes.notifications.AgendaNotifier
import kotlinx.coroutines.launch

/** Mirrors the original's `settings.dart` — theme, view defaults, and the policy
 *  toggles (save changes, remote images, local links, decrypt). */
@OptIn(ExperimentalMaterial3Api::class, coil.annotation.ExperimentalCoilApi::class)
@Composable
fun SettingsScreen(app: NotesApp, onBack: () -> Unit, onOpenToolbarSettings: () -> Unit = {}) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val prefs by app.preferences.flow.collectAsState(initial = PreferencesData())
    val p = prefs

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        LazyColumn(modifier = Modifier.fillMaxSize().padding(padding)) {
            item {
                ThemeSelector(
                    current = p.themeMode,
                    onSelect = { scope.launch { app.preferences.setThemeMode(it) } },
                )
            }
            item { HorizontalDivider() }
            item {
                ToggleRow(
                    title = "Reader mode (default)",
                    checked = p.readerMode,
                    onCheck = { scope.launch { app.preferences.setReaderMode(it) } },
                )
            }
            item {
                ToggleRow(
                    title = "Full width on large screens",
                    checked = p.fullWidth,
                    onCheck = { scope.launch { app.preferences.setFullWidth(it) } },
                )
            }
            item {
                ToggleRow(
                    title = "Keep screen awake (wakelock)",
                    checked = p.wakelock,
                    onCheck = { scope.launch { app.preferences.setWakelock(it) } },
                )
            }
            item { HorizontalDivider() }
            item { ListHeader("Text") }
            item {
                FontFamilyRow(current = p.fontFamily) { scope.launch { app.preferences.setFontFamily(it) } }
            }
            item {
                TextScaleRow(current = p.textScale) { scope.launch { app.preferences.setTextScale(it.toDouble()) } }
            }
            item {
                LineSpacingRow(current = p.lineSpacing) { scope.launch { app.preferences.setLineSpacing(it.toDouble()) } }
            }
            item { HorizontalDivider() }
            item { ListHeader("Editor") }
            item {
                ListItem(
                    headlineContent = { Text("Edit toolbar") },
                    supportingContent = { Text("Reorder, hide, or reset the editor button bar") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenToolbarSettings() },
                )
            }
            item { HorizontalDivider() }
            item { ListHeader("Capture") }
            item {
                CaptureTargetRow(current = p.captureTarget) { scope.launch { app.preferences.setCaptureTarget(it) } }
            }
            item { HorizontalDivider() }
            item { ListHeader("Notifications") }
            item {
                LeadTimeRow(current = p.agendaLeadMinutes) { scope.launch { app.preferences.setAgendaLeadMinutes(it) } }
            }
            item {
                ListItem(
                    headlineContent = { Text("Send test notification") },
                    trailingContent = {
                        TextButton(onClick = {
                            AgendaNotifier.postTest(context, "Test reminder", "This is how agenda reminders will look.")
                        }) { Text("Test") }
                    },
                )
            }
            item { HorizontalDivider() }
            item { ListHeader("Data management") }
            item {
                ListItem(
                    headlineContent = { Text("Clear caches") },
                    trailingContent = {
                        TextButton(onClick = {
                            runCatching { coil.Coil.imageLoader(context).memoryCache?.clear() }
                            runCatching { coil.Coil.imageLoader(context).diskCache?.clear() }
                            runCatching { java.io.File(context.cacheDir, "attachments").deleteRecursively() }
                        }) { Text("Clear") }
                    },
                )
            }
            item {
                ListItem(
                    headlineContent = { Text("Revoke file permissions") },
                    supportingContent = { Text("Drops persisted file-picker access") },
                    trailingContent = {
                        TextButton(onClick = {
                            val resolver = context.contentResolver
                            resolver.persistedUriPermissions.forEach {
                                runCatching { resolver.releasePersistableUriPermission(it.uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                            }
                        }) { Text("Revoke") }
                    },
                )
            }
            item { HorizontalDivider() }
            item {
                PolicyRow(
                    title = "Save changes",
                    policy = p.saveChangesPolicy,
                    onSet = { scope.launch { app.preferences.setSaveChangesPolicy(it) } },
                )
            }
            item {
                PolicyRow(
                    title = "Load remote images",
                    policy = p.remoteImagesPolicy,
                    onSet = { scope.launch { app.preferences.setRemoteImagesPolicy(it) } },
                )
            }
            item {
                PolicyRow(
                    title = "Open local links",
                    policy = p.localLinksPolicy,
                    onSet = { scope.launch { app.preferences.setLocalLinksPolicy(it) } },
                )
            }
            item {
                PolicyRow(
                    title = "Decrypt encrypted content",
                    policy = p.decryptPolicy,
                    onSet = { scope.launch { app.preferences.setDecryptPolicy(it) } },
                )
            }
            item { HorizontalDivider() }
            item { ListHeader("About") }
            item {
                val hash = BuildConfig.SOURCE_HASH.removePrefix("SRCHASH:")
                val shortHash = if (hash == "dev") "dev" else hash.take(12)
                ListItem(
                    headlineContent = { Text("Version ${BuildConfig.VERSION_NAME}") },
                    supportingContent = {
                        Text("Build $shortHash · code ${BuildConfig.VERSION_CODE}")
                    },
                )
            }
            item { HorizontalDivider() }
            item {
                ListItem(
                    headlineContent = { Text("Reset preferences") },
                    modifier = Modifier.fillMaxWidth(),
                    trailingContent = {
                        TextButton(onClick = { scope.launch { app.preferences.reset() } }) { Text("Reset") }
                    },
                )
            }
        }
    }
}

@Composable
private fun ThemeSelector(current: ThemeMode, onSelect: (ThemeMode) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text("Theme") },
        supportingContent = { Text(current.name) },
        modifier = Modifier.fillMaxWidth(),
        trailingContent = {
            TextButton(onClick = { open = true }) { Text("Change") }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                ThemeMode.values().forEach { mode ->
                    DropdownMenuItem(text = { Text(mode.name) }, onClick = { open = false; onSelect(mode) })
                }
            }
        },
    )
}

@Composable
private fun ToggleRow(title: String, checked: Boolean, onCheck: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        trailingContent = { Switch(checked = checked, onCheckedChange = onCheck) },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun PolicyRow(title: String, policy: Policy, onSet: (Policy) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(policy.name) },
        trailingContent = {
            TextButton(onClick = { open = true }) { Text("Change") }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                Policy.values().forEach { pol ->
                    DropdownMenuItem(text = { Text(pol.name) }, onClick = { open = false; onSet(pol) })
                }
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun ListHeader(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
    )
}

@Composable
private fun FontFamilyRow(current: String, onSelect: (String) -> Unit) {
    val options = listOf("monospace" to "Monospace", "serif" to "Serif", "sans" to "Sans serif", "default" to "Default")
    var open by remember { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text("Font family") },
        supportingContent = { Text(options.firstOrNull { it.first == current }?.second ?: current) },
        trailingContent = {
            TextButton(onClick = { open = true }) { Text("Change") }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                options.forEach { (value, label) ->
                    DropdownMenuItem(text = { Text(label) }, onClick = { open = false; onSelect(value) })
                }
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun TextScaleRow(current: Double, onSet: (Float) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("Text size (${"%.1f".format(current)}×)")
        Slider(
            value = current.toFloat(),
            onValueChange = { onSet(it) },
            valueRange = 0.8f..2.0f,
            steps = 11,
        )
    }
}

@Composable
private fun LineSpacingRow(current: Double, onSet: (Float) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("Line spacing (${"%.1f".format(current)}×)")
        Slider(
            value = current.toFloat(),
            onValueChange = { onSet(it) },
            valueRange = 0.8f..2.5f,
            steps = 16,
        )
    }
}

@Composable
private fun CaptureTargetRow(current: String, onSet: (String) -> Unit) {
    var value by remember(current) { mutableStateOf(current) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("Capture target")
        OutlinedTextField(
            value = value,
            onValueChange = { value = it },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            trailingIcon = { TextButton(onClick = { if (value.isNotBlank()) onSet(value) }) { Text("Save") } },
        )
    }
}

@Composable
private fun LeadTimeRow(current: Int, onSet: (Int) -> Unit) {
    val options = listOf(0 to "At due time", 15 to "15 min", 30 to "30 min", 60 to "1 hour", 1440 to "1 day")
    var open by remember { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text("Reminder lead time") },
        supportingContent = { Text(options.firstOrNull { it.first == current }?.second ?: "$current min") },
        trailingContent = {
            TextButton(onClick = { open = true }) { Text("Change") }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                options.forEach { (value, label) ->
                    DropdownMenuItem(text = { Text(label) }, onClick = { open = false; onSet(value) })
                }
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
}
