package com.connor.notes.sendtoagent

/**
 * The note context captured at the moment Connor starts a Send to
 * Agent message (tap to record, or hold for text). Captured once, at
 * gesture start, and stored with the queued send, so later edits to
 * the note never change what a queued message refers to.
 *
 * [scope] values match the server contract in
 * apps/api-example-com/modules/agent_send.py: full, narrow,
 * selection, editor.
 */
data class NoteSendContext(
    val notePath: String,
    val noteTitle: String,
    val noteContent: String,
    val scope: String,
    val contextText: String = "",
    val contextHeading: String = "",
    /** 1-based source line of the editor cursor, editor scope only. */
    val cursorLine: Int? = null,
) {
    companion object {
        /** Rendered view: the whole note is the context. */
        fun forDocument(notePath: String, noteTitle: String, sourceText: String) =
            NoteSendContext(notePath, noteTitle, sourceText, scope = "full")

        /** Narrow view: the narrowed section is the focus, the full
         *  note still rides along as noteContent. */
        fun forNarrow(
            notePath: String,
            noteTitle: String,
            fullText: String,
            sectionText: String,
            sectionHeading: String,
        ) = NoteSendContext(
            notePath, noteTitle, fullText,
            scope = "narrow", contextText = sectionText, contextHeading = sectionHeading,
        )

        /** Editor: a non-empty selection is the focus (selection
         *  scope). With no selection the focus is the cursor: its
         *  1-based line plus the surrounding lines as contextText. */
        fun forEditor(
            notePath: String,
            noteTitle: String,
            text: String,
            selectionStart: Int,
            selectionEnd: Int,
        ): NoteSendContext {
            val start = selectionStart.coerceIn(0, text.length)
            val end = selectionEnd.coerceIn(start, text.length)
            if (end > start) {
                return NoteSendContext(
                    notePath, noteTitle, text,
                    scope = "selection", contextText = text.substring(start, end),
                    cursorLine = lineNumberForOffset(text, start),
                )
            }
            val line = lineNumberForOffset(text, start)
            return NoteSendContext(
                notePath, noteTitle, text,
                scope = "editor", contextText = surroundingLines(text, line),
                cursorLine = line,
            )
        }
    }
}

/** 1-based line number containing [offset] (clamped into the text). */
fun lineNumberForOffset(text: String, offset: Int): Int {
    val o = offset.coerceIn(0, text.length)
    var line = 1
    for (i in 0 until o) if (text[i] == '\n') line++
    return line
}

/** The [line] (1-based) plus [radius] lines on each side, as text. */
fun surroundingLines(text: String, line: Int, radius: Int = 5): String {
    val lines = text.split('\n')
    if (lines.isEmpty()) return ""
    val idx = (line - 1).coerceIn(0, lines.lastIndex)
    val from = (idx - radius).coerceAtLeast(0)
    val to = (idx + radius).coerceAtMost(lines.lastIndex)
    return lines.subList(from, to + 1).joinToString("\n")
}

/** What the upload worker does with one attempt's outcome. Mirrors
 *  the the assistant proxy app UploadWorker policy: 2xx is done (delete
 *  the queued send, silent), 4xx is permanent (fail, one failure
 *  notification), 5xx and network errors retry with backoff up to
 *  [MAX_ATTEMPTS] total attempts, then fail with the notification. */
enum class UploadOutcome { SUCCESS, RETRY, PERMANENT_FAILURE }

object SendQueuePolicy {
    const val MAX_ATTEMPTS = 6
    const val BACKOFF_SECONDS = 30L

    /**
     * @param httpCode the response code, or null for a network error
     *  (no response at all).
     * @param attemptCount attempts already made, 1-based (the attempt
     *  that just finished counts).
     */
    fun decide(httpCode: Int?, attemptCount: Int): UploadOutcome = when {
        httpCode != null && httpCode in 200..299 -> UploadOutcome.SUCCESS
        httpCode != null && httpCode in 400..499 -> UploadOutcome.PERMANENT_FAILURE
        attemptCount >= MAX_ATTEMPTS -> UploadOutcome.PERMANENT_FAILURE
        else -> UploadOutcome.RETRY
    }
}
