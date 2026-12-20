package com.connor.notes.sendtoagent

import android.media.MediaCodecList
import android.media.MediaRecorder

/**
 * Recorder container + encoder choices for voice sends, in preference
 * order. OGG output and the Opus encoder are an API 29 pairing (both
 * added in Q); below that the platform MediaRecorder rejects them
 * outright — setOutputFormat(OGG) throws "Invalid output format" on
 * the API 24 MediaPad. MPEG-4/AAC is the universally available voice
 * recording path below 29 (the platform audio codec set ships an AAC
 * encoder at every level back to 21, vendor stacks included).
 * 3GP/AMR-NB is the last-resort container for a device without any
 * AAC encoder. The agent endpoint hands uploads to Groq for
 * transcription and Groq accepts m4a, so the fallback transcribes on
 * the receiving side unchanged.
 */
enum class RecordFormat(
    val outputFormat: Int,
    val audioEncoder: Int,
    val fileExtension: String,
    val mimeType: String,
) {
    OGG_OPUS(MediaRecorder.OutputFormat.OGG, MediaRecorder.AudioEncoder.OPUS, "ogg", "audio/ogg"),
    MPEG4_AAC(MediaRecorder.OutputFormat.MPEG_4, MediaRecorder.AudioEncoder.AAC, "m4a", "audio/mp4"),
    THREE_GP_AMR(MediaRecorder.OutputFormat.THREE_GPP, MediaRecorder.AudioEncoder.AMR_NB, "3gp", "audio/3gpp");

    /** Part filename sent to the agent endpoint; the transcription
     *  side detects the format from this extension. */
    val uploadFilename: String get() = "note.$fileExtension"

    companion object {
        /**
         * Formats to attempt on this device, best first. OGG/Opus only
         * where the platform can record it (API 29+) and an Opus
         * encoder is advertised; AAC wherever an AAC encoder exists;
         * AMR-NB always last, unconditionally, so even a codec-starved
         * device gets an attempt. [opusEncoder]/[aacEncoder] are
         * injected probe results so the selection is unit-testable.
         */
        fun preferenceOrder(
            apiLevel: Int,
            opusEncoder: Boolean = true,
            aacEncoder: Boolean = true,
        ): List<RecordFormat> = buildList {
            if (apiLevel >= 29 && opusEncoder) add(OGG_OPUS)
            if (aacEncoder) add(MPEG4_AAC)
            add(THREE_GP_AMR)
        }

        /** The format that wrote a queued send's stored audio file, by
         *  its extension; null for anything this app never wrote. */
        fun byExtension(ext: String): RecordFormat? =
            entries.firstOrNull { it.fileExtension.equals(ext, ignoreCase = true) }
    }
}

/** True when the device advertises an encoder for any of [mimes]. */
fun hasEncoder(vararg mimes: String): Boolean {
    val types = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        .filter { it.isEncoder }
        .flatMap { it.supportedTypes.toList() }
    return mimes.any { it in types }
}
