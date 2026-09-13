package com.connor.notes.ui.editor

/** Case-rotation carousel for shift-tap recapitalization of selected text.
 *
 *  The keyboard recapitalizes selections itself in normal editors, but
 *  Compose text fields hide their selection from the InputConnection, so the
 *  keyboard sends the editor a "recapitalize selection" request key instead
 *  (see its InputLogic.performRecapitalization). OrgEditor rotates the
 *  selection with the functions here, mirroring the keyboard's
 *  RecapitalizeStatus carousel so repeated shift taps cycle through the same
 *  states as everywhere else: all lower → capitalize each word → all upper
 *  → (original mixed case only when the selection started mixed-case).
 *
 *  Pure JVM (no Android/Compose deps) so it compiles standalone for tests —
 *  see $home_repo/apps/android/learnings/jvm-parser-test-without-gradle.md. */

internal const val RECAP_ORIGINAL = -1
internal const val RECAP_ALL_LOWER = 0
internal const val RECAP_FIRST_WORD_UPPER = 1
internal const val RECAP_ALL_UPPER = 2

/** An in-progress rotation: the selection's original text, its range, and the
 *  carousel mode currently applied (see OrgEditor.recapitalizeSelection). */
internal class RecapState(val original: String, val start: Int, val end: Int, val mode: Int)

/** Word separators for the capitalize-each-word mode: symbols other than
 *  apostrophes start a new word (the keyboard excludes apostrophes from its
 *  word separators, so "don't" capitalizes as "Don't", not "Don'T").
 *  Approximation of the keyboard's separator set for typical note text. */
private fun isWordSeparator(c: Char): Boolean =
    c != '\'' && c != '’' && !c.isLetterOrDigit()

/** Mode that best describes [text] — the keyboard's `RecapitalizeMode.of`. */
internal fun detectRecapMode(text: String): Int = when {
    // identical after upcase → already ALL_UPPER (letters only compared,
    // digits/punctuation ignored) — same as StringUtils.isIdenticalAfterUpcase
    text.all { !it.isLetter() || it.isUpperCase() } -> RECAP_ALL_UPPER
    text.all { !it.isLetter() || it.isLowerCase() } -> RECAP_ALL_LOWER
    text == applyRecapMode(text, RECAP_FIRST_WORD_UPPER) -> RECAP_FIRST_WORD_UPPER
    else -> RECAP_ORIGINAL
}

/** Next mode in the carousel after [mode]. [skipOriginal] is true unless the
 *  selection started as original mixed case (keyboard's
 *  `RecapitalizeMode.rotate`): past ALL_UPPER the carousel wraps to ORIGINAL
 *  for mixed-case starts, otherwise to ALL_LOWER. */
internal fun nextRecapMode(mode: Int, skipOriginal: Boolean): Int = when {
    mode != RECAP_ALL_UPPER -> mode + 1
    skipOriginal -> RECAP_ALL_LOWER
    else -> RECAP_ORIGINAL
}

/** Apply [mode] to [text] (keyboard's `RecapitalizeMode.apply`). */
internal fun applyRecapMode(text: String, mode: Int): String = when (mode) {
    RECAP_ALL_LOWER -> text.lowercase()
    RECAP_FIRST_WORD_UPPER -> capitalizeEachWord(text)
    RECAP_ALL_UPPER -> text.uppercase()
    else -> text
}

/** Keyboard's `StringUtils.capitalizeEachWord`: first char of each word
 *  uppercased, remaining letters lowercased. [isWordSeparator] starts a new
 *  word. */
internal fun capitalizeEachWord(text: String): String {
    val builder = StringBuilder(text.length)
    var needsCaps = true
    for (c in text) {
        builder.append(if (needsCaps) c.uppercaseChar() else c.lowercaseChar())
        needsCaps = isWordSeparator(c)
    }
    return builder.toString()
}

/** Advance a recapitalization in progress: rotate [original]'s mode starting
 *  from [fromMode] (the mode whose output is currently on screen), skipping
 *  modes that leave the current text unchanged (keyboard's
 *  `RecapitalizeStatus.rotate`). Returns the new mode and replacement text,
 *  or null when no mode changes it (e.g. a digits-only selection). */
internal fun advanceRecapitalization(original: String, fromMode: Int): Pair<Int, String>? {
    val skipOriginal = detectRecapMode(original) != RECAP_ORIGINAL
    val current = applyRecapMode(original, fromMode)
    var mode = fromMode
    var replacement = current
    var i = 0
    do {
        mode = nextRecapMode(mode, skipOriginal)
        replacement = applyRecapMode(original, mode)
        i++
    } while (replacement == current && i <= 4)
    return if (replacement == current) null else mode to replacement
}

/** Fresh recapitalization of a newly selected [text]. */
internal fun rotateRecapitalization(text: String): Pair<Int, String>? =
    advanceRecapitalization(text, detectRecapMode(text))
