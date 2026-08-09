package com.connor.notes.ui

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.connor.notes.MainActivity
import com.connor.notes.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Launcher quick actions, mirroring the original's `quick_actions.dart`.
 *
 *  Five shortcuts (Android's typical per-activity max): Capture, Quick Note
 *  (`q/<yymmdd>-<hhmmss>.org`, empty — Emacs `me/new-quick-note`), New Task
 *  (`t/<yymmdd>-<hhmmss>.org` seeded with `* TODO` + `- ` — Emacs
 *  `me/new-task`), Daily Note, and New note (named-create dialog). The former
 *  "top recent" slot was dropped so quick-note + task fit in the budget.
 *  Shortcuts launch MainActivity with an extra [EXTRA_QUICK_ACTION] that
 *  MainActivity routes. Refresh on foreground via [publish] once notes are
 *  loaded. */
object QuickActions {
    const val EXTRA_QUICK_ACTION = "notes.quick_action"
    const val ACTION_DAILY = "daily"
    const val ACTION_NEW = "new"
    const val ACTION_QUICK = "quick"
    const val ACTION_TASK = "task"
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

            // Quick note — Emacs SPC m m: empty q/<stamp>.org, open editor.
            shortcuts += ShortcutInfoCompat.Builder(context, ACTION_QUICK)
                .setShortLabel("Quick Note")
                .setRank(1)
                .setIcon(IconCompat.createWithResource(context, R.drawable.ic_quick_note))
                .setIntent(
                    Intent(context, MainActivity::class.java)
                        .setAction(Intent.ACTION_VIEW)
                        .putExtra(EXTRA_QUICK_ACTION, ACTION_QUICK)
                )
                .build()

            // New task — Emacs SPC m a: seeded t/<stamp>.org, open editor.
            shortcuts += ShortcutInfoCompat.Builder(context, ACTION_TASK)
                .setShortLabel("New Task")
                .setRank(2)
                .setIcon(IconCompat.createWithResource(context, R.drawable.ic_task))
                .setIntent(
                    Intent(context, MainActivity::class.java)
                        .setAction(Intent.ACTION_VIEW)
                        .putExtra(EXTRA_QUICK_ACTION, ACTION_TASK)
                )
                .build()

            // Today's daily note (dn/<yymmdd>.org). Path is resolved at tap
            // time in MainActivity, so this static label/icon never needs a
            // daily refresh — the shortcut always opens "today".
            shortcuts += ShortcutInfoCompat.Builder(context, ACTION_DAILY)
                .setShortLabel("Daily Note")
                .setRank(3)
                .setIcon(IconCompat.createWithResource(context, R.drawable.ic_daily_note))
                .setIntent(
                    Intent(context, MainActivity::class.java)
                        .setAction(Intent.ACTION_VIEW)
                        .putExtra(EXTRA_QUICK_ACTION, ACTION_DAILY)
                )
                .build()

            shortcuts += ShortcutInfoCompat.Builder(context, ACTION_NEW)
                .setShortLabel("New note")
                .setRank(4)
                .setIcon(IconCompat.createWithResource(context, android.R.drawable.ic_menu_add))
                .setIntent(
                    Intent(context, MainActivity::class.java)
                        .setAction(Intent.ACTION_VIEW)
                        .putExtra(EXTRA_QUICK_ACTION, ACTION_NEW)
                )
                .build()

            runCatching {
                ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts)
            }
            // Drop any leftover "top" shortcut id from older builds so it
            // doesn't linger beside the new set.
            runCatching {
                ShortcutManagerCompat.removeDynamicShortcuts(context, listOf("top"))
            }
        }
    }
}
