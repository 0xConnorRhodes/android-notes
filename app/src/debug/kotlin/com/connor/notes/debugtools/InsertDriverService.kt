package com.connor.notes.debugtools

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityWindowInfo
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Debug-build-only e2e driver: performs the dictation driver's insertion ladder
 * (reflective IME commitText, then ACTION_SET_TEXT, then a delayed
 * ACTION_SET_SELECTION) against the focused editable field of this app's own
 * window, triggered by an adb broadcast. This is the exact transport a real
 * dictation app uses to insert text into Notes — see
 * apps/android/float_dictate/$home_repo/apps/android/learnings/dictation-wrong-position-set-selection-race.md —
 * packaged here so scripts/android-e2e/notes/dictate-scroll.sh can reproduce
 * it without the float_dictate app, audio fixtures, or a transcription round
 * trip.
 *
 * Usage:
 * ```
 * adb shell am broadcast -a com.connor.notes.debugtools.INSERT \
 *   --es text "the transcript" --es mode fd
 * ```
 * `mode`: `fd` (the full ladder — try commitText, fall through to SET_TEXT +
 * delayed SET_SELECTION, exactly like the dictation driver), `settext` (skip the
 * commitText attempt), `commit` (commitText only, no fallback), `nosel`
 * (SET_TEXT without the follow-up SET_SELECTION — isolates the caret
 * transport from the caret-restore step).
 */
class InsertDriverService : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION_INSERT) return
            val text = intent.getStringExtra(EXTRA_TEXT) ?: return
            val mode = intent.getStringExtra(EXTRA_MODE) ?: "fd"
            Log.i(TAG, "broadcast received: mode=$mode len=${text.length}")
            job?.cancel()
            job = scope.launch { insert(text, mode) }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        val filter = IntentFilter(ACTION_INSERT)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(receiver, filter)
        }
        Log.i(TAG, "connected; listening for $ACTION_INSERT")
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: android.view.accessibility.AccessibilityEvent?) {}

    override fun onDestroy() {
        runCatching { unregisterReceiver(receiver) }
        scope.cancel()
        super.onDestroy()
    }

    /** the dictation driver's ladder, in order, with the same 250ms settle before the
     *  caret move. Each step logs its result under [TAG]. */
    private suspend fun insert(transcript: String, mode: String) {
        val node = findFocusedEditable() ?: run {
            Log.w(TAG, "no focused editable target")
            return
        }
        try {
            val ok = when (mode) {
                "commit" -> tryCommitText(node, transcript)
                "settext" -> trySetText(node, transcript)
                "nosel" -> trySetText(node, transcript, restoreSelection = false)
                else -> tryCommitText(node, transcript) || trySetText(node, transcript)
            }
            Log.i(TAG, "insert mode=$mode ok=$ok")
        } finally {
            node.recycle()
        }
    }

    /** The focused editable in any application window (this app's own editor).
     *  rootInActiveWindow can transiently return null (window churn after an
     *  insertion); retry over ~1.5s, and fall back to scanning every window
     *  like the dictation driver's findTarget does. */
    private suspend fun findFocusedEditable(): AccessibilityNodeInfo? {
        for (attempt in 1..8) {
            findFocusedEditableOnce()?.let { return it }
            delay(200)
        }
        return null
    }

    private fun findFocusedEditableOnce(): AccessibilityNodeInfo? {
        val roots = buildList {
            rootInActiveWindow?.let { add(it) }
            for (w in windows.orEmpty()) {
                if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                w.root?.let { root -> if (this.none { it === root }) add(root) }
            }
        }
        for (root in roots) {
            if (root.isFocused && acceptsText(root)) return root
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            while (queue.isNotEmpty()) {
                val n = queue.removeFirst()
                if (n.isFocused && acceptsText(n)) return n
                for (i in 0 until n.childCount) {
                    n.getChild(i)?.let { queue.add(it) }
                }
            }
        }
        // No focused node (field not focused): any editable will do.
        for (root in roots) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            while (queue.isNotEmpty()) {
                val n = queue.removeFirst()
                if (acceptsText(n)) return n
                for (i in 0 until n.childCount) {
                    n.getChild(i)?.let { queue.add(it) }
                }
            }
        }
        return null
    }

    private fun acceptsText(node: AccessibilityNodeInfo): Boolean {
        return node.isEditable || hasAction(node, AccessibilityNodeInfo.ACTION_SET_TEXT)
    }

    private fun hasAction(node: AccessibilityNodeInfo, id: Int): Boolean {
        return node.actionList.any { it.id == id }
    }

    /**
     * commitText through the focused field's IME connection — the channel
     * every keyboard uses. The accessor is hidden and reflection is
     * blocklisted on recent APIs, so this usually logs and falls through; it
     * is kept so the ladder matches the dictation driver's on any API level where
     * the connection is reachable.
     */
    private fun tryCommitText(node: AccessibilityNodeInfo, transcript: String): Boolean {
        val text = transcript.trim()
        if (text.isEmpty()) return false
        val conn = try {
            AccessibilityNodeInfo::class.java.getMethod("getConnection").invoke(node)
        } catch (e: Exception) {
            Log.i(TAG, "commit text: no connection accessor (${e.javaClass.simpleName})")
            null
        } ?: return false
        return try {
            val committed = conn.javaClass
                .getMethod("commitText", CharSequence::class.java, Int::class.javaPrimitiveType)
                .invoke(conn, text, 1) as? Boolean ?: false
            node.refresh()
            Log.i(TAG, "commit text committed=$committed len=${node.text?.length ?: -1}")
            committed
        } catch (e: Exception) {
            Log.w(TAG, "commit text unavailable: ${e.javaClass.simpleName}")
            false
        }
    }

    /**
     * ACTION_SET_TEXT with the whole spliced buffer, then — after the same
     * 250ms settle the dictation driver uses — ACTION_SET_SELECTION to put the caret
     * at the end of the inserted span. Splice math mirrors
     * float_dictate's DictationText.insert (caret splice / selection
     * replacement + auto-space).
     */
    private suspend fun trySetText(
        node: AccessibilityNodeInfo,
        transcript: String,
        restoreSelection: Boolean = true,
    ): Boolean {
        if (!hasAction(node, AccessibilityNodeInfo.ACTION_SET_TEXT)) {
            Log.i(TAG, "set text: no ACTION_SET_TEXT on target")
            return false
        }
        node.refresh()
        val existing = node.text?.toString().orEmpty()
        val start = if (node.textSelectionStart < 0) existing.length else node.textSelectionStart
        val end = if (node.textSelectionEnd < 0) existing.length else node.textSelectionEnd
        val lo = minOf(start, end).coerceIn(0, existing.length)
        val hi = maxOf(start, end).coerceIn(0, existing.length)
        val trimmed = transcript.trim()
        val spaced = if (lo > 0 && !existing[lo - 1].isWhitespace() &&
            trimmed.isNotEmpty() && trimmed.first().isLetterOrDigit()
        ) " $trimmed" else trimmed
        val merged = existing.substring(0, lo) + spaced + existing.substring(hi)
        val caret = lo + spaced.length
        Log.i(
            TAG,
            "set text: oldLen=${existing.length} sel=$start-$end spliceAt=$lo " +
                "newLen=${merged.length} targetCaret=$caret",
        )
        val args = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                merged,
            )
        }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            Log.w(TAG, "set text: performAction returned false")
            return false
        }
        node.refresh()
        Log.i(TAG, "set text applied: reportedLen=${node.text?.length ?: -1} " +
            "reportedSel=${node.textSelectionStart}-${node.textSelectionEnd}")
        if (restoreSelection) {
            delay(SET_SELECTION_DELAY_MS)
            val sel = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, caret)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, caret)
            }
            val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel)
            node.refresh()
            Log.i(
                TAG,
                "set selection ok=$ok caret=$caret " +
                    "reportedSel=${node.textSelectionStart}-${node.textSelectionEnd}",
            )
        }
        return true
    }

    companion object {
        const val TAG = "InsertDriver"
        const val ACTION_INSERT = "com.connor.notes.debugtools.INSERT"
        const val EXTRA_TEXT = "text"
        const val EXTRA_MODE = "mode"
        const val SET_SELECTION_DELAY_MS = 250L
    }
}
