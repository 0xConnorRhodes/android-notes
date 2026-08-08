package com.connor.notes.ui

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.connor.notes.MainActivity
import com.connor.notes.NotesApp
import com.connor.notes.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Launcher quick actions, mirroring the original's `quick_actions.dart`.
 *
 *  Three shortcuts: "Daily Note" (open today's `dn/<yymmdd>.org`, creating a
 *  templated placeholder if it has not synced yet), "New note" (open the
 *  synced-notes home and trigger create), and the most-recently-modified synced
 *  note (open it directly). Shortcuts launch MainActivity with an extra
 *  [EXTRA_QUICK_ACTION] that MainActivity routes. The app is oriented around
 *  synced notes, so the "top" shortcut is derived from the sync engine's
 *  on-disk note list rather than a recents store. Refresh on foreground via
 *  [publish] once notes are loaded. */
object QuickActions {
    const val EXTRA_QUICK_ACTION = "notes.quick_action"
    const val ACTION_DAILY = "daily"
    const val ACTION_NEW = "new"
    const val ACTION_TOP = "top"
    /** Launcher long-press shortcut: open the org-capture flow (pick a
     *  `mobile-capture`-tagged note, type a headline, exit to append it). */
    const val ACTION_CAPTURE = "capture"
    const val EXTRA_TARGET_TYPE = "notes.target_type"
    const val EXTRA_TARGET_ARG = "notes.target_arg"

    private val scope = CoroutineScope(Dispatchers.IO)

    fun publish(context: Context) {
        scope.launch {
            val shortcuts = mutableListOf<ShortcutInfoCompat>()

            // Capture is the headline action: long-press the icon → pick a
            // mobile-capture note → type → exit to append. Lowest rank = most
            // prominent in the long-press menu.
            shortcuts += ShortcutInfoCompat.Builder(context, ACTION_CAPTURE)
                .setShortLabel("Capture")
                .setRank(0)
                .setIcon(IconCompat.createWithResource(context, R.drawable.ic_capture))
                .setIntent(
                    Intent(context, MainActivity::class.java)
                        .setAction(Intent.ACTION_VIEW)
                        .putExtra(EXTRA_QUICK_ACTION, ACTION_CAPTURE)
                )
                .build()

            // Today's daily note (dn/<yymmdd>.org). Path is resolved at tap
            // time in MainActivity, so this static label/icon never needs a
            // daily refresh — the shortcut always opens "today".
            shortcuts += ShortcutInfoCompat.Builder(context, ACTION_DAILY)
                .setShortLabel("Daily Note")
                .setRank(1)
                .setIcon(IconCompat.createWithResource(context, R.drawable.ic_daily_note))
                .setIntent(
                    Intent(context, MainActivity::class.java)
                        .setAction(Intent.ACTION_VIEW)
                        .putExtra(EXTRA_QUICK_ACTION, ACTION_DAILY)
                )
                .build()

            shortcuts += ShortcutInfoCompat.Builder(context, ACTION_NEW)
                .setShortLabel("New note")
                .setRank(2)
                .setIcon(IconCompat.createWithResource(context, android.R.drawable.ic_menu_add))
                .setIntent(
                    Intent(context, MainActivity::class.java)
                        .setAction(Intent.ACTION_VIEW)
                        .putExtra(EXTRA_QUICK_ACTION, ACTION_NEW)
                )
                .build()

            // Top shortcut = most-recently-modified synced note.
            val top = NotesApp.get(context).sync?.listNotes()?.firstOrNull()
            if (top != null) {
                shortcuts += ShortcutInfoCompat.Builder(context, ACTION_TOP)
                    .setShortLabel(top.displayName)
                    .setRank(3)
                    .setIcon(IconCompat.createWithResource(context, android.R.drawable.ic_menu_edit))
                    .setIntent(
                        Intent(context, MainActivity::class.java)
                            .setAction(Intent.ACTION_VIEW)
                            .putExtra(EXTRA_QUICK_ACTION, ACTION_TOP)
                            .putExtra(EXTRA_TARGET_TYPE, "couch")
                            .putExtra(EXTRA_TARGET_ARG, top.path)
                    )
                    .build()
            }
            runCatching {
                ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts)
            }
        }
    }
}
