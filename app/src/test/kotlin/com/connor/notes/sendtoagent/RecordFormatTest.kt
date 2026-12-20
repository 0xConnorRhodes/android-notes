package com.connor.notes.sendtoagent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Format selection for voice sends: OGG/Opus is an API 29 pairing;
 * the API 24 MediaPad (and every level below 29) must get AAC in
 * MPEG-4, with AMR-NB as the unconditional last resort.
 */
class RecordFormatTest {

    @Test
    fun `api 29 with an opus encoder keeps ogg first`() {
        val order = RecordFormat.preferenceOrder(29, opusEncoder = true, aacEncoder = true)
        assertEquals(
            listOf(RecordFormat.OGG_OPUS, RecordFormat.MPEG4_AAC, RecordFormat.THREE_GP_AMR),
            order,
        )
    }

    @Test
    fun `api 35 same as 29`() {
        val order = RecordFormat.preferenceOrder(35, opusEncoder = true, aacEncoder = true)
        assertEquals(
            listOf(RecordFormat.OGG_OPUS, RecordFormat.MPEG4_AAC, RecordFormat.THREE_GP_AMR),
            order,
        )
    }

    @Test
    fun `api 28 never offers ogg`() {
        val order = RecordFormat.preferenceOrder(28, opusEncoder = true, aacEncoder = true)
        assertTrue(RecordFormat.OGG_OPUS !in order)
        assertEquals(
            listOf(RecordFormat.MPEG4_AAC, RecordFormat.THREE_GP_AMR),
            order,
        )
    }

    @Test
    fun `api 24 the mediapad level gets aac first`() {
        val order = RecordFormat.preferenceOrder(24, opusEncoder = false, aacEncoder = true)
        assertEquals(
            listOf(RecordFormat.MPEG4_AAC, RecordFormat.THREE_GP_AMR),
            order,
        )
    }

    @Test
    fun `api 29 without an opus encoder falls straight to aac`() {
        val order = RecordFormat.preferenceOrder(29, opusEncoder = false, aacEncoder = true)
        assertEquals(
            listOf(RecordFormat.MPEG4_AAC, RecordFormat.THREE_GP_AMR),
            order,
        )
    }

    @Test
    fun `without an aac encoder only amr remains`() {
        val order = RecordFormat.preferenceOrder(24, opusEncoder = false, aacEncoder = false)
        assertEquals(listOf(RecordFormat.THREE_GP_AMR), order)
    }

    @Test
    fun `amr is always last`() {
        for (api in intArrayOf(24, 26, 28, 29, 35)) {
            for (opus in booleanArrayOf(false, true)) {
                for (aac in booleanArrayOf(false, true)) {
                    val order = RecordFormat.preferenceOrder(api, opus, aac)
                    assertEquals(RecordFormat.THREE_GP_AMR, order.last())
                }
            }
        }
    }

    @Test
    fun `upload part names and mimes match the recorded format`() {
        assertEquals("note.ogg", RecordFormat.OGG_OPUS.uploadFilename)
        assertEquals("audio/ogg", RecordFormat.OGG_OPUS.mimeType)
        assertEquals("note.m4a", RecordFormat.MPEG4_AAC.uploadFilename)
        assertEquals("audio/mp4", RecordFormat.MPEG4_AAC.mimeType)
        assertEquals("note.3gp", RecordFormat.THREE_GP_AMR.uploadFilename)
        assertEquals("audio/3gpp", RecordFormat.THREE_GP_AMR.mimeType)
    }

    @Test
    fun `extension lookup round trips and rejects foreign extensions`() {
        for (format in RecordFormat.entries) {
            assertEquals(format, RecordFormat.byExtension(format.fileExtension))
            assertEquals(format, RecordFormat.byExtension(format.fileExtension.uppercase()))
        }
        assertNull(RecordFormat.byExtension("wav"))
        assertNull(RecordFormat.byExtension(""))
    }

    @Test
    fun `container and encoder constants pair the right api levels`() {
        // OGG output + OPUS encoding are the API 29 additions this fix
        // gates; MPEG-4/AAC and 3GP/AMR-NB exist at minSdk 24. Pinned
        // so an enum-argument swap cannot slip through silently.
        assertEquals(11, RecordFormat.OGG_OPUS.outputFormat) // OutputFormat.OGG
        assertEquals(7, RecordFormat.OGG_OPUS.audioEncoder) // AudioEncoder.OPUS
        assertEquals(2, RecordFormat.MPEG4_AAC.outputFormat) // OutputFormat.MPEG_4
        assertEquals(3, RecordFormat.MPEG4_AAC.audioEncoder) // AudioEncoder.AAC
        assertEquals(1, RecordFormat.THREE_GP_AMR.outputFormat) // OutputFormat.THREE_GPP
        assertEquals(1, RecordFormat.THREE_GP_AMR.audioEncoder) // AudioEncoder.AMR_NB
    }
}
