package com.connor.notes.note

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class TaskNoteTest {
    @Test fun pathForLandsInTheTasksFolder() {
        val now = LocalDateTime.of(2026, 12, 7, 9, 30, 15)
        assertEquals("tasks/261207-093015.org", TaskNote.pathFor(now))
    }

    @Test fun pathForNeverUsesTheOldTFolder() {
        val path = TaskNote.pathFor(LocalDateTime.of(2026, 1, 2, 3, 4, 5))
        assertTrue(path.startsWith("tasks/"))
        assertEquals("tasks/260102-030405.org", path)
    }
}
