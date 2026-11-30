package com.connor.notes.sendtoagent

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.connor.notes.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/** Longest single recording; at the cap the clip auto-stops and sends
 *  (same cap as the the assistant proxy app recorder). */
const val MAX_RECORD_MS = 600_000

/** Recording button background (the Muse voice apps' red). */
val SendRecordingRed = Color(0xFF8E1F1F)

private enum class SendMode { IDLE, RECORDING, TEXT }

/**
 * The Send to Agent snowflake, overlaid bottom-right on a note view.
 *
 * Gestures: tap starts a voice recording (tap again stops and sends;
 * the button turns red with a white expanding ring while recording).
 * A long press while recording cancels instead: the clip is
 * discarded (see [recordingReleaseAction]) and nothing is queued.
 * Haptics: one tick when recording starts and one when a tap
 * sends; crossing the 600ms hold threshold while recording
 * fires a double tick at that moment (see [CancelArmTracker]),
 * so the finger knows releasing now will cancel.
 * Holding the button grows a white hold-light at the fingertip (the
 * movie player's hold glow: radial gradient swelling 30dp to 54dp,
 * alpha 0.12 to 0.67, centre dot alpha 0.25 to 0.85 at 2.5dp); a hold
 * past [HOLD_TO_TEXT_MS] opens the text split instead: a plain
 * divider over a pane with the text field and its own Send button.
 *
 * [captureContext] runs at gesture start, so the context is the note
 * as it was when Connor started the message. [faded] is the editor's
 * mode: the button renders at opacity 0.6 so the text under it (the
 * cursor's line sits at the bottom of the editor) stays readable.
 * [bottomOffset] lifts the button by that much on top of its usual
 * 16dp bottom margin: the editor passes the measured distance
 * from the bottom of its box to the editor toolbar's top edge,
 * so in edit mode the button sits ABOVE the editor toolbar
 * and never covers a toolbar button. Views without a toolbar (the
 * rendered and narrow views) pass 0 and keep the original
 * bottom-right position.
 * No embedded chat and no reply view: sends queue and leave silently.
 */
@Composable
fun SendToAgentOverlay(
    captureContext: () -> NoteSendContext,
    faded: Boolean = false,
    bottomOffset: Dp = 0.dp,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current

    fun tick() = haptics.performHapticFeedback(HapticFeedbackType.LongPress)

    fun doubleTick() {
        scope.launch { tick(); delay(70); tick() }
    }
    var mode by remember { mutableStateOf(SendMode.IDLE) }
    var captured by remember { mutableStateOf<NoteSendContext?>(null) }
    var holdProgress by remember { mutableFloatStateOf(0f) }
    var draft by remember { mutableStateOf("") }
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var recordFile by remember { mutableStateOf<File?>(null) }
    var pendingRecord by remember { mutableStateOf(false) }

    fun stopRecording(send: Boolean) {
        val rec = recorder ?: return
        recorder = null
        runCatching { rec.stop() }
        runCatching { rec.release() }
        val file = recordFile
        recordFile = null
        mode = SendMode.IDLE
        val ctx = captured
        if (send && file != null && file.length() > 0 && ctx != null) {
            SendStore.enqueueAudio(context, ctx, file)
        } else {
            file?.delete()
        }
    }
    val stopRef = rememberUpdatedState { send: Boolean -> stopRecording(send) }

    fun startRecording() {
        captured = captureContext()
        val file = File(context.cacheDir, "agent_send_rec_${System.currentTimeMillis()}.ogg")
        val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
        try {
            rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            rec.setOutputFormat(MediaRecorder.OutputFormat.OGG)
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
            rec.setOutputFile(file.absolutePath)
            rec.setMaxDuration(MAX_RECORD_MS)
            rec.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) {
                    stopRef.value(true)
                }
            }
            rec.prepare()
            rec.start()
        } catch (e: Exception) {
            runCatching { rec.release() }
            Toast.makeText(context, "Could not start recording: ${e.message}", Toast.LENGTH_LONG).show()
            return
        }
        recorder = rec
        recordFile = file
        mode = SendMode.RECORDING
        // One tick at the moment recording actually starts.
        if (idleReleaseHaptic(IdleReleaseAction.START_RECORDING) == SendHapticSignal.START) tick()
    }
    val startRef = rememberUpdatedState { startRecording() }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted && pendingRecord) startRef.value()
        pendingRecord = false
    }

    fun tapIdle() {
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) startRecording() else {
            pendingRecord = true
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            recorder?.let { runCatching { it.stop() }; runCatching { it.release() } }
        }
    }

    Box(modifier.fillMaxSize()) {
        if (mode == SendMode.TEXT) {
            Surface(
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .testTag("send_to_agent_text_pane"),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 3.dp,
            ) {
                Column {
                    HorizontalDivider()
                    Column(Modifier.padding(16.dp)) {
                        OutlinedTextField(
                            value = draft,
                            onValueChange = { draft = it },
                            label = { Text("Message to Agent") },
                            modifier = Modifier.fillMaxWidth().testTag("send_to_agent_text_field"),
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.align(Alignment.End)) {
                            TextButton(onClick = { mode = SendMode.IDLE; draft = "" }) {
                                Text("Cancel")
                            }
                            Spacer(Modifier.width(8.dp))
                            Button(
                                enabled = draft.isNotBlank(),
                                onClick = {
                                    val ctx = captured ?: captureContext()
                                    SendStore.enqueueText(context, ctx, draft.trim())
                                    draft = ""
                                    mode = SendMode.IDLE
                                },
                            ) { Text("Send") }
                        }
                    }
                }
            }
            return@Box
        }

        // Hold glow (idle, while the hold charges) and the recording
        // ring share the same centred canvas behind the button.
        val ringTransition = rememberInfiniteTransition(label = "sendRing")
        val ringProgress by ringTransition.animateFloat(
            initialValue = 0f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1200), RepeatMode.Restart),
            label = "sendRingProgress",
        )
        Box(
            modifier = Modifier.align(Alignment.BottomEnd)
                .padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 16.dp + bottomOffset)
                .size(72.dp),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val centre = Offset(size.width / 2, size.height / 2)
                if (mode == SendMode.RECORDING) {
                    val r = (30.dp + 24.dp * ringProgress).toPx()
                    drawCircle(
                        brush = Brush.radialGradient(
                            colorStops = arrayOf(
                                0f to Color.White.copy(alpha = 0.55f * (1f - ringProgress)),
                                1f to Color.White.copy(alpha = 0f),
                            ),
                            center = centre, radius = r,
                        ),
                        center = centre, radius = r,
                    )
                } else if (holdProgress > 0f) {
                    val p = holdProgress
                    val r = (30.dp + 24.dp * p).toPx()
                    drawCircle(
                        brush = Brush.radialGradient(
                            colorStops = arrayOf(
                                0f to Color.White.copy(alpha = 0.12f + 0.55f * p),
                                1f to Color.White.copy(alpha = 0f),
                            ),
                            center = centre, radius = r,
                        ),
                        center = centre, radius = r,
                    )
                    drawCircle(
                        color = Color.White.copy(alpha = 0.25f + 0.6f * p),
                        center = centre, radius = 2.5.dp.toPx(),
                    )
                }
            }
            val recording = mode == SendMode.RECORDING
            Surface(
                shape = CircleShape,
                color = if (recording) SendRecordingRed else MaterialTheme.colorScheme.primaryContainer,
                tonalElevation = 6.dp,
                modifier = Modifier.size(56.dp)
                    .graphicsLayer { alpha = if (faded && !recording) 0.6f else 1f }
                    .semantics {
                        contentDescription = if (recording) {
                            "Recording, tap to stop and send to Agent"
                        } else {
                            "Send to Agent"
                        }
                    }
                    .testTag("send_to_agent_button")
                    .pointerInput(mode) {
                        detectTapGestures(
                            onPress = {
                                if (mode == SendMode.RECORDING) {
                                    val recT0 = System.currentTimeMillis()
                                    // Poll the arm tracker while held: the
                                    // double tick fires at the 600ms
                                    // threshold, before release, once.
                                    val armTracker = CancelArmTracker()
                                    val armJob = scope.launch {
                                        while (true) {
                                            if (armTracker.poll(System.currentTimeMillis() - recT0) == SendHapticSignal.CANCEL_ARMED) doubleTick()
                                            delay(16)
                                        }
                                    }
                                    val released = tryAwaitRelease()
                                    armJob.cancel()
                                    if (!released) return@detectTapGestures
                                    // One gesture, one outcome: a long press
                                    // cancels (discard, no queue entry), a tap
                                    // stops and sends. Decided once, here.
                                    val action = recordingReleaseAction(System.currentTimeMillis() - recT0)
                                    stopRecording(send = action.send)
                                    if (recordingReleaseHaptic(action) == SendHapticSignal.SEND) tick()
                                    return@detectTapGestures
                                }
                                val t0 = System.currentTimeMillis()
                                val job = scope.launch {
                                    while (true) {
                                        holdProgress = ((System.currentTimeMillis() - t0).toFloat() / HOLD_TO_TEXT_MS).coerceAtMost(1f)
                                        delay(16)
                                    }
                                }
                                val released = tryAwaitRelease()
                                job.cancel()
                                val held = System.currentTimeMillis() - t0
                                holdProgress = 0f
                                if (!released) return@detectTapGestures
                                if (idleReleaseAction(held) == IdleReleaseAction.OPEN_TEXT) {
                                    captured = captureContext()
                                    draft = ""
                                    mode = SendMode.TEXT
                                } else {
                                    tapIdle()
                                }
                            },
                        )
                    },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        painter = painterResource(R.drawable.ic_snowflake),
                        contentDescription = null,
                        tint = if (recording) Color.White else MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(34.dp),
                    )
                }
            }
        }
    }
}
