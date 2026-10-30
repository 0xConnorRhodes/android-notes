package com.connor.notes.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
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
 *  (`t/<yymmdd>-<hhmmss>.org` seeded with `* TODO ` — Emacs
 *  `me/new-task`), Daily Note, and New note (named-create dialog). The former
 *  "top recent" slot was dropped so quick-note + task fit in the budget.
 *  Shortcuts launch MainActivity with an extra [EXTRA_QUICK_ACTION] that
 *  MainActivity routes. Refresh on foreground via [publish] once notes are
 *  loaded.
 *
 *  Identity + flags matter. Every shortcut used to be `ACTION_VIEW` with no
 *  data, extras only. `Intent.filterEquals` ignores extras, and MainActivity
 *  is `singleTask`, so a second tap of Daily Note (or any shortcut after the
 *  task was started by a shortcut) just brought the existing task forward
 *  without `onNewIntent` — the last viewed note stayed on screen. Each
 *  shortcut now has a unique `the original app://quick/<action>` data URI so they don't
 *  collide with each other or MAIN, plus `CLEAR_TOP|SINGLE_TOP|NEW_TASK` so
 *  the *same* shortcut tapped again still delivers the new intent. */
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

    const val SCHEME = "the original app"
    const val HOST = "quick"

    /** `NEW_TASK` is required by ShortcutManager; `CLEAR_TOP|SINGLE_TOP` is
     *  what actually delivers `onNewIntent` when the task already exists. */
    private const val SHORTCUT_FLAGS =
        Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_CLEAR_TOP or
            Intent.FLAG_ACTIVITY_SINGLE_TOP

    private val scope = CoroutineScope(Dispatchers.IO)

    /** Build the launcher-shortcut intent for [action]. */
    fun shortcutIntent(context: Context, action: String): Intent =
        Intent(context, MainActivity::class.java).apply {
            this.action = Intent.ACTION_VIEW
            data = uriFor(action)
            putExtra(EXTRA_QUICK_ACTION, action)
            addFlags(SHORTCUT_FLAGS)
        }

    fun uriFor(action: String): Uri = Uri.parse("$SCHEME://$HOST/$action")

    /** Extra first; `the original app://quick/<action>` as a fallback if extras were
     *  stripped (filterEquals restore of a task whose root was a shortcut). */
    fun parseAction(extra: String?, dataString: String?): String? {
        if (!extra.isNullOrEmpty()) return extra
        val prefix = "$SCHEME://$HOST/"
        if (dataString.isNullOrEmpty() || !dataString.startsWith(prefix)) return null
        return dataString.removePrefix(prefix).substringBefore('?').substringBefore('#')
            .takeIf { it.isNotEmpty() }
    }

    fun navRequestFor(action: String?): NavRequest? = when (action) {
        ACTION_DAILY -> NavRequest.OpenDaily
        ACTION_CAPTURE -> NavRequest.Capture
        ACTION_NEW -> NavRequest.NewNote
        ACTION_QUICK -> NavRequest.QuickNote
        ACTION_TASK -> NavRequest.NewTask
        else -> null
    }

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
                .setIntent(shortcutIntent(context, ACTION_CAPTURE))
                .build()

            // Quick note — Emacs SPC m y: empty q/<stamp>.org, open editor.
            shortcuts += ShortcutInfoCompat.Builder(context, ACTION_QUICK)
                .setShortLabel("Quick Note")
                .setRank(1)
                .setIcon(IconCompat.createWithResource(context, R.drawable.ic_quick_note))
                .setIntent(shortcutIntent(context, ACTION_QUICK))
                .build()

            // New task — Emacs SPC m e: seeded t/<stamp>.org, open editor.
            shortcuts += ShortcutInfoCompat.Builder(context, ACTION_TASK)
                .setShortLabel("New Task")
                .setRank(2)
                .setIcon(IconCompat.createWithResource(context, R.drawable.ic_task))
                .setIntent(shortcutIntent(context, ACTION_TASK))
                .build()

            // Today's daily note (dn/<yymmdd>.org). Path is resolved at tap
            // time in MainActivity, so this static label/icon never needs a
            // daily refresh — the shortcut always opens "today".
            shortcuts += ShortcutInfoCompat.Builder(context, ACTION_DAILY)
                .setShortLabel("Daily Note")
                .setRank(3)
                .setIcon(IconCompat.createWithResource(context, R.drawable.ic_daily_note))
                .setIntent(shortcutIntent(context, ACTION_DAILY))
                .build()

            shortcuts += ShortcutInfoCompat.Builder(context, ACTION_NEW)
                .setShortLabel("New note")
                .setRank(4)
                .setIcon(IconCompat.createWithResource(context, android.R.drawable.ic_menu_add))
                .setIntent(shortcutIntent(context, ACTION_NEW))
                .build()

            // updateShortcuts refreshes *pinned* copies by id (a home-screen
            // Daily Note tile keeps its original Intent otherwise, which is
            // the extras-only VIEW that AMS would still swallow). Then
            // replace the dynamic set.
            runCatching {
                ShortcutManagerCompat.updateShortcuts(context, shortcuts)
            }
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
