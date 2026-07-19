package com.connor.notes.ui

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.connor.notes.MainActivity
import com.connor.notes.R
import com.connor.notes.data.Preferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Launcher quick actions, mirroring the original's `quick_actions.dart`.
 *
 *  Two shortcuts: "New note" (open the start page and trigger create) and the
 *  top-pinned/top-recent note (open it directly). Shortcuts launch MainActivity
 *  with an extra [EXTRA_QUICK_ACTION] that MainActivity routes. Refresh on
 *  foreground via [publish] once preferences are loaded. */
object QuickActions {
    const val EXTRA_QUICK_ACTION = "notes.quick_action"
    const val ACTION_NEW = "new"
    const val ACTION_TOP = "top"
    const val EXTRA_TARGET_TYPE = "notes.target_type"
    const val EXTRA_TARGET_ARG = "notes.target_arg"

    private val scope = CoroutineScope(Dispatchers.IO)

    fun publish(context: Context) {
        scope.launch {
            val prefs = Preferences(context).load()
            val recents = prefs.recentFiles
            val top = recents.firstOrNull { it.isPinned } ?: recents.firstOrNull()
            val shortcuts = mutableListOf<ShortcutInfoCompat>()

            shortcuts += ShortcutInfoCompat.Builder(context, ACTION_NEW)
                .setShortLabel("New note")
                .setIcon(IconCompat.createWithResource(context, android.R.drawable.ic_menu_add))
                .setIntent(
                    Intent(context, MainActivity::class.java)
                        .setAction(Intent.ACTION_VIEW)
                        .putExtra(EXTRA_QUICK_ACTION, ACTION_NEW)
                )
                .build()

            if (top != null) {
                val (type, arg) = openArgsFor(top)
                shortcuts += ShortcutInfoCompat.Builder(context, ACTION_TOP)
                    .setShortLabel(top.name)
                    .setIcon(IconCompat.createWithResource(context, android.R.drawable.ic_menu_edit))
                    .setIntent(
                        Intent(context, MainActivity::class.java)
                            .setAction(Intent.ACTION_VIEW)
                            .putExtra(EXTRA_QUICK_ACTION, ACTION_TOP)
                            .putExtra(EXTRA_TARGET_TYPE, type)
                            .putExtra(EXTRA_TARGET_ARG, arg)
                    )
                    .build()
            }
            runCatching {
                ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts)
            }
        }
    }

    /** Map a remembered file to (sourceType, arg) for navigation. */
    fun openArgsFor(file: com.connor.notes.data.RememberedFile): Pair<String, String> = when (file.type) {
        "couch-synced" -> "couch" to file.uri.removePrefix("couch-synced:")
        "asset" -> "asset" to (file.id.removePrefix("asset:"))
        "web" -> "web" to file.uri
        else -> "native" to file.uri
    }
}
