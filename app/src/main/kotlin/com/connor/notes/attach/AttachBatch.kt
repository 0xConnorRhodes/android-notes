package com.connor.notes.attach

import kotlinx.coroutines.CancellationException

/** Outcome of attaching a batch of picked items: the items that
 *  attached, in the order they were attached, and the failures as
 *  (item, error) pairs in the order they happened. */
class AttachBatchResult<T> internal constructor(
    val attached: List<T>,
    val failures: List<Pair<T, Throwable>>,
)

/**
 * Attach [items] one at a time, in list order, through [attach]: the
 * multi-pick equivalent of attaching each picked image on its own, so a
 * batch lands in the note exactly as the same picks would have one by
 * one. A failure does not stop the batch: it is recorded in the result
 * and the next item is tried, so one bad file cannot lose the rest of
 * the pick. An empty list is a no-op. Cancellation of the calling scope
 * still propagates.
 */
suspend fun <T> attachEachInOrder(
    items: List<T>,
    attach: suspend (T) -> Unit,
): AttachBatchResult<T> {
    val attached = mutableListOf<T>()
    val failures = mutableListOf<Pair<T, Throwable>>()
    for (item in items) {
        try {
            attach(item)
            attached += item
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failures += item to e
        }
    }
    return AttachBatchResult(attached, failures)
}
