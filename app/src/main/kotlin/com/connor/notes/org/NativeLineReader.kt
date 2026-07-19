package com.connor.notes.org

/** Line splitting utilities that preserve content fidelity. */
object NativeLineReader {
    /** Split text into lines, normalizing CRLF. A trailing newline does not
     *  produce a trailing empty element. */
    fun lines(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val normalized = text.replace("\r\n", "\n").replace("\r", "\n")
        val parts = normalized.split('\n')
        // A trailing '\n' yields a trailing "" — drop it so round-trips are stable.
        return if (parts.isNotEmpty() && parts.last().isEmpty() && normalized.endsWith('\n')) {
            parts.subList(0, parts.size - 1)
        } else parts
    }
}
