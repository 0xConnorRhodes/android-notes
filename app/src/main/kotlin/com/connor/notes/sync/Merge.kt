package com.connor.notes.sync

/**
 * Line-based 3-way merge for org-mode notes, mirroring the original's `merge.dart`.
 *
 * Org files are line-oriented, so a diff3-style merge over lines is the right
 * granularity: edits to disjoint regions auto-merge; only overlapping edits
 * produce conflicts (the same model `git merge-file` uses). The base is the
 * last-synced content the sync engine retains per document.
 *
 * Dependency-free: a compact LCS DP over lines, O(n*m) in time/space — fine
 * for note-sized documents.
 */

enum class MergePolicy {
    /** Insert `<<<<<<< / ======= / >>>>>>>` markers for user resolution. */
    markers,
    /** Take ours; caller preserves theirs as a `.conflict.<ts>.org` snapshot. */
    ours,
}

data class MergeResult(val content: String, val hadConflict: Boolean)

/** Merge [ours] and [theirs] against common ancestor [base].
 *
 *  Overlapping hunks whose two sides differ only in blank lines or trailing
 *  whitespace are not conflicts: [MergePolicy.markers] keeps [theirs] (the
 *  later-arriving stored copy); [MergePolicy.ours] still takes [ours].
 *  Leading whitespace is significant (org list indent).
 *
 *  A hunk whose sides differ only in that one side's lines strictly contain
 *  the other's (e.g. streaming dictation truncated mid-word: `...forma` vs
 *  `...formation `) is also not a conflict: the superset line wins silently,
 *  under both policies — the chosen line holds both sides' full text, so
 *  nothing is lost. */
fun merge3(base: String, ours: String, theirs: String, policy: MergePolicy = MergePolicy.markers): MergeResult {
    val b = splitLines(base)
    val o = splitLines(ours)
    val t = splitLines(theirs)

    val bToO = matchIndex(b, o) // baseIdx -> oursIdx
    val bToT = matchIndex(b, t) // baseIdx -> theirsIdx

    // Anchor points: base lines matched in BOTH ours and theirs.
    val anchors = (0 until b.size).filter { it in bToO && it in bToT }

    val out = mutableListOf<String>()
    var hadConflict = false
    var pb = 0; var po = 0; var pt = 0

    fun emitSegment(bSeg: List<String>, oSeg: List<String>, tSeg: List<String>) {
        val oChanged = !eq(oSeg, bSeg)
        val tChanged = !eq(tSeg, bSeg)
        when {
            !oChanged && !tChanged -> out += bSeg
            oChanged && !tChanged -> out += oSeg
            !oChanged && tChanged -> out += tSeg
            eq(oSeg, tSeg) -> out += oSeg // identical edit — not a conflict
            whitespaceOnlyDiff(oSeg, tSeg) -> {
                // Same non-blank lines, different blank/trailing whitespace.
                // Under markers: keep theirs (later-arriving stored copy —
                // disk after a pull, or the server rev that caused the 409)
                // instead of emitting `<<<<<<<`. Under ours: still local-wins.
                out += when (policy) {
                    MergePolicy.markers -> tSeg
                    MergePolicy.ours -> oSeg
                }
            }
            supersetDiff(oSeg, tSeg) -> {
                // Each differing line pair is equal-or-contained on one side
                // (one side truncated/shortened, the other extended it). Take
                // the superset per line: it contains both sides' full text,
                // so no policy choice is needed and nothing is lost.
                out += supersetResolution(oSeg, tSeg, policy)
            }
            else -> {
                hadConflict = true
                when (policy) {
                    MergePolicy.markers -> {
                        out += "<<<<<<< (ours)"; out += oSeg
                        out += "======="; out += tSeg
                        out += ">>>>>>> (theirs)"
                    }
                    MergePolicy.ours -> out += oSeg
                }
            }
        }
    }

    for (bIdx in anchors) {
        val oIdx = bToO.getValue(bIdx)
        val tIdx = bToT.getValue(bIdx)
        emitSegment(b.subList(pb, bIdx), o.subList(po, oIdx), t.subList(pt, tIdx))
        out += b[bIdx]
        pb = bIdx + 1; po = oIdx + 1; pt = tIdx + 1
    }
    emitSegment(b.subList(pb, b.size), o.subList(po, o.size), t.subList(pt, t.size))

    var merged = out.joinToString("\n")
    if (base.endsWith('\n') || ours.endsWith('\n') || theirs.endsWith('\n')) merged += '\n'
    return MergeResult(merged, hadConflict)
}

private fun splitLines(text: String): List<String> {
    if (text.isEmpty()) return emptyList()
    var lines = text.split('\n')
    if (lines.isNotEmpty() && lines.last().isEmpty() && text.endsWith('\n')) {
        lines = lines.subList(0, lines.size - 1)
    }
    return lines
}

private fun eq(a: List<String>, b: List<String>): Boolean {
    if (a === b) return true
    if (a.size != b.size) return false
    for (i in a.indices) if (a[i] != b[i]) return false
    return true
}

/** True when [a] and [b] have the same significant lines: trailing
 *  whitespace stripped, blank lines dropped. Leading whitespace is kept
 *  because org list nesting is indent-sensitive (`- item` vs `  - item`). */
private fun whitespaceOnlyDiff(a: List<String>, b: List<String>): Boolean =
    eq(significantLines(a), significantLines(b))

private fun significantLines(lines: List<String>): List<String> =
    lines.map { it.trimEnd() }.filter { it.isNotEmpty() }

/** True when [a] and [b] line up (same count) and every line pair is either
 *  identical or a leading-trim containment: one side's trimmed text strictly
 *  contains the other's — at least one pair differing. Covers
 *  streaming-dictation truncation (`...forma` vs `...formation `): the
 *  longer line is a superset, not a divergent edit. Leading whitespace is
 *  stripped only for the comparison — an indent-only pair (`- item` vs
 *  `  - item`) trims equal, fails the rule, and still conflicts, because org
 *  list indent is semantic. Checked after [whitespaceOnlyDiff] so
 *  trailing-whitespace-only pairs keep that path's policy behavior. */
private fun supersetDiff(a: List<String>, b: List<String>): Boolean {
    if (a.size != b.size || eq(a, b)) return false
    return a.indices.all { i ->
        if (a[i] == b[i]) true
        else a[i].trimStart().let { at ->
            val bt = b[i].trimStart()
            at != bt && (at.contains(bt) || bt.contains(at))
        }
    }
}

/** For a pair guaranteed by [supersetDiff], the superset line (keeps the
 *  superset side's leading whitespace), or the shared line. Under [markers]
 *  the superset side is kept verbatim (the truncated-insertion tests pin
 *  this: theirs is stored on disk as it arrived). Under [ours] the chosen
 *  line's trailing whitespace is stripped (supersetWinsUnderOursPolicyToo
 *  pins this): a silent rewrite of ours must not add a trailing character
 *  neither base nor ours carried — trailing whitespace is insignificant by
 *  this file's rules, and the dictation superset usually ends with it. */
private fun supersetResolution(
    a: List<String>,
    b: List<String>,
    policy: MergePolicy,
): List<String> =
    List(a.size) { i ->
        val at = a[i].trimStart()
        val bt = b[i].trimStart()
        val chosen = when {
            a[i] == b[i] || at.contains(bt) -> a[i]
            else -> b[i]
        }
        when (policy) {
            MergePolicy.markers -> chosen
            MergePolicy.ours -> chosen.trimEnd()
        }
    }

/** LCS DP backtrack: map from `a` index to `b` index for matched lines. */
private fun matchIndex(a: List<String>, b: List<String>): Map<Int, Int> {
    val n = a.size; val m = b.size
    if (n == 0 || m == 0) return emptyMap()
    val dp = Array(n + 1) { IntArray(m + 1) }
    for (i in n - 1 downTo 0) {
        val cur = dp[i]; val nxt = dp[i + 1]; val ai = a[i]
        for (j in m - 1 downTo 0) {
            cur[j] = if (ai == b[j]) nxt[j + 1] + 1
            else if (nxt[j] >= cur[j + 1]) nxt[j] else cur[j + 1]
        }
    }
    val result = mutableMapOf<Int, Int>()
    var i = 0; var j = 0
    while (i < n && j < m) {
        when {
            a[i] == b[j] -> { result[i] = j; i++; j++ }
            dp[i + 1][j] >= dp[i][j + 1] -> i++
            else -> j++
        }
    }
    return result
}
