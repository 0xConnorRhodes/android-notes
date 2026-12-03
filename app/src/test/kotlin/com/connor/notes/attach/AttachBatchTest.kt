package com.connor.notes.attach

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [attachEachInOrder]: the multi-pick attach loop behind the editor's
 *  photo picker. Items attach strictly in pick order, one failure never
 *  loses the rest of the batch, and an empty pick does nothing. */
class AttachBatchTest {

    @Test
    fun attachesEveryItemInOrder() = runBlocking {
        val done = mutableListOf<String>()
        val result = attachEachInOrder(listOf("a", "b", "c")) { done += it }
        assertEquals(listOf("a", "b", "c"), done)
        assertEquals(listOf("a", "b", "c"), result.attached)
        assertTrue(result.failures.isEmpty())
    }

    @Test
    fun aFailureDoesNotStopTheRest() = runBlocking {
        val done = mutableListOf<String>()
        val boom = RuntimeException("boom")
        val result = attachEachInOrder(listOf("a", "bad", "c")) {
            if (it == "bad") throw boom
            done += it
        }
        assertEquals(listOf("a", "c"), done)
        assertEquals(listOf("a", "c"), result.attached)
        assertEquals(1, result.failures.size)
        assertEquals("bad", result.failures[0].first)
        assertEquals(boom, result.failures[0].second)
    }

    @Test
    fun emptySelectionIsANoOp() = runBlocking {
        var calls = 0
        val result = attachEachInOrder(emptyList<String>()) { calls++ }
        assertEquals(0, calls)
        assertTrue(result.attached.isEmpty())
        assertTrue(result.failures.isEmpty())
    }

    @Test
    fun singleItemMatchesASingleAttach() = runBlocking {
        val done = mutableListOf<String>()
        val ok = attachEachInOrder(listOf("only")) { done += it }
        assertEquals(listOf("only"), done)
        assertEquals(listOf("only"), ok.attached)
        assertTrue(ok.failures.isEmpty())

        val fail = attachEachInOrder(listOf("only")) { throw RuntimeException("nope") }
        assertTrue(fail.attached.isEmpty())
        assertEquals(1, fail.failures.size)
    }
}
