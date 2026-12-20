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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/** Longest single recording; at the cap the clip auto-stops and sends
 *  (same cap as the the assistant proxy app recorder). */
const val MAX_RECORD_MS = 600_000

/** Recording button background (the Muse voice apps' red). */
val SendRecordingRed = Color(0xFF8E1F1F)

/** Width of the integrated toolbar voice button: 100.8dp, 70% of the former 144dp (3x a 48dp ToolbarBtn). */
val SendToAgentToolbarButtonWidth = 100.8.dp
val SendToAgentToolbarButtonHeight = 48.dp

enum class SendMode { IDLE, RECORDING, TEXT }

/**
 * Shared state and gesture/recording logic for Send to Agent.
 * Hoisted so the same instance can drive the floating circular button
 * (rendered/narrow views, and the editor when its toolbar is hidden)
 * and the integrated toolbar pill (editor with a visible toolbar),
 * plus the text pane, which is rendered at the host's root level.
 * [captureContext] runs at gesture start, so the context is the note
 * as it was when Connor started the message.
 */
class SendToAgentController internal constructor() {
    var mode by mutableStateOf(SendMode.IDLE)
    var captured by mutableStateOf<NoteSendContext?>(null)
    var holdProgress by mutableFloatStateOf(0f)
    var draft by mutableStateOf("")
    internal var recorder: MediaRecorder? = null
    internal var recordFile: File? = null
    internal var recordFormat = RecordFormat.OGG_OPUS
    internal var pendingRecord = false
    internal lateinit var appContext: Context
    internal lateinit var scope: CoroutineScope
    internal lateinit var haptics: HapticFeedback
    internal lateinit var capture: () -> NoteSendContext
    internal var requestPermission: () -> Unit = {}

    fun tick() = haptics.performHapticFeedback(HapticFeedbackType.LongPress)

    fun doubleTick() {
        scope.launch { tick(); delay(70); tick() }
    }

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
            SendStore.enqueueAudio(appContext, ctx, file)
        } else {
            file?.delete()
        }
    }

    fun startRecording() {
        captured = capture()
        // Attempt the formats this device can actually record, best
        // first ([RecordFormat.preferenceOrder]): OGG/Opus on API 29+,
        // AAC below (and as an immediate fallback), AMR last. A failed
        // attempt releases its recorder and deletes its partial file;
        // only when every attempt failed does the toast show, with the
        // raw framework message of the last attempt, unsanitized.
        val formats = RecordFormat.preferenceOrder(
            Build.VERSION.SDK_INT,
            opusEncoder = hasEncoder("audio/opus"),
            aacEncoder = hasEncoder("audio/mp4a-latm"),
        )
        var lastError: Exception? = null
        for ((index, format) in formats.withIndex()) {
            val file = File(appContext.cacheDir, "agent_send_rec_${System.currentTimeMillis()}_${index}.${format.fileExtension}")
            val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(appContext) else @Suppress("DEPRECATION") MediaRecorder()
            try {
                rec.setAudioSource(MediaRecorder.AudioSource.MIC)
                rec.setOutputFormat(format.outputFormat)
                rec.setAudioEncoder(format.audioEncoder)
                rec.setOutputFile(file.absolutePath)
                rec.setMaxDuration(MAX_RECORD_MS)
                rec.setOnInfoListener { _, what, _ ->
                    if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) {
                        stopRecording(true)
                    }
                }
                rec.prepare()
                rec.start()
                recorder = rec
                recordFile = file
                recordFormat = format
                mode = SendMode.RECORDING
                if (idleReleaseHaptic(IdleReleaseAction.START_RECORDING) == SendHapticSignal.START) tick()
                return
            } catch (e: Exception) {
                lastError = e
                runCatching { rec.release() }
                file.delete()
            }
        }
        Toast.makeText(appContext, "Could not start recording: ${lastError?.message}", Toast.LENGTH_LONG).show()
    }

    fun tapIdle() {
        val granted = ContextCompat.checkSelfPermission(
            appContext, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) startRecording() else {
            pendingRecord = true
            requestPermission()
        }
    }

    fun openText() {
        captured = capture()
        draft = ""
        mode = SendMode.TEXT
    }

    fun disposeRecorder() {
        recorder?.let { runCatching { it.stop() }; runCatching { it.release() } }
        recorder = null
    }
}

@Composable
fun rememberSendToAgentController(
    captureContext: () -> NoteSendContext,
): SendToAgentController {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val captureRef = rememberUpdatedState(captureContext)
    val controller = remember { SendToAgentController() }
    controller.appContext = context
    controller.scope = scope
    controller.haptics = haptics
    controller.capture = { captureRef.value() }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted && controller.pendingRecord) controller.startRecording()
        controller.pendingRecord = false
    }
    controller.requestPermission = { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) }
    DisposableEffect(Unit) {
        onDispose { controller.disposeRecorder() }
    }
    return controller
}

/** The press gestures, identical for the floating and toolbar buttons:
 *  tap starts recording, tap while recording stops and sends, a long
 *  press while recording cancels/discards, and a hold in idle opens
 *  the text pane. */
private fun Modifier.sendToAgentGestures(controller: SendToAgentController): Modifier =
    pointerInput(controller.mode) {
        detectTapGestures(
            onPress = {
                if (controller.mode == SendMode.RECORDING) {
                    val recT0 = System.currentTimeMillis()
                    val armTracker = CancelArmTracker()
                    val armJob = controller.scope.launch {
                        while (true) {
                            if (armTracker.poll(System.currentTimeMillis() - recT0) == SendHapticSignal.CANCEL_ARMED) controller.doubleTick()
                            delay(16)
                        }
                    }
                    val released = tryAwaitRelease()
                    armJob.cancel()
                    if (!released) return@detectTapGestures
                    val action = recordingReleaseAction(System.currentTimeMillis() - recT0)
                    controller.stopRecording(send = action.send)
                    if (recordingReleaseHaptic(action) == SendHapticSignal.SEND) controller.tick()
                    return@detectTapGestures
                }
                val t0 = System.currentTimeMillis()
                val job = controller.scope.launch {
                    while (true) {
                        controller.holdProgress = ((System.currentTimeMillis() - t0).toFloat() / HOLD_TO_TEXT_MS).coerceAtMost(1f)
                        delay(16)
                    }
                }
                val released = tryAwaitRelease()
                job.cancel()
                val held = System.currentTimeMillis() - t0
                controller.holdProgress = 0f
                if (!released) return@detectTapGestures
                if (idleReleaseAction(held) == IdleReleaseAction.OPEN_TEXT) {
                    controller.openText()
                } else {
                    controller.tapIdle()
                }
            },
        )
    }

private fun Modifier.sendButtonSemantics(recording: Boolean): Modifier = semantics {
    contentDescription = if (recording) {
        "Recording, tap to stop and send to Agent"
    } else {
        "Send to Agent"
    }
}

/**
 * The integrated editor-toolbar voice button: a pinned pill at the
 * right end of the toolbar, 100.8dp wide (2.1x a normal 48dp toolbar
 * button) and 48dp tall, primaryContainer fill, white snowflake only.
 * It is not part of ToolbarConfig: not reorderable or hideable.
 * Recording turns it SendRecordingRed with a pulse inside the pill.
 * Full opacity: it no longer covers note text.
 */
@Composable
fun SendToAgentToolbarButton(
    controller: SendToAgentController,
    modifier: Modifier = Modifier,
) {
    val recording = controller.mode == SendMode.RECORDING
    val ringTransition = rememberInfiniteTransition(label = "sendToolbarRing")
    val ringProgress by ringTransition.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1200), RepeatMode.Restart),
        label = "sendToolbarRingProgress",
    )
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = if (recording) SendRecordingRed else MaterialTheme.colorScheme.primaryContainer,
        modifier = modifier
            .width(SendToAgentToolbarButtonWidth)
            .height(SendToAgentToolbarButtonHeight)
            .sendButtonSemantics(recording)
            .testTag("send_to_agent_button")
            .sendToAgentGestures(controller),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.clip(RoundedCornerShape(24.dp)),
        ) {
            if (recording) {
                Canvas(Modifier.fillMaxSize()) {
                    val centre = Offset(size.width / 2, size.height / 2)
                    val r = (10.dp + 12.dp * ringProgress).toPx()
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
                }
            } else if (controller.holdProgress > 0f) {
                val p = controller.holdProgress
                Canvas(Modifier.fillMaxSize()) {
                    val centre = Offset(size.width / 2, size.height / 2)
                    val r = (10.dp + 12.dp * p).toPx()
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
            Icon(
                painter = painterResource(R.drawable.ic_snowflake),
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(34.dp),
            )
        }
    }
}

@Composable
private fun SendToAgentTextPane(controller: SendToAgentController) {
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("send_to_agent_text_pane"),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 3.dp,
    ) {
        Column {
            HorizontalDivider()
            Column(Modifier.padding(16.dp)) {
                OutlinedTextField(
                    value = controller.draft,
                    onValueChange = { controller.draft = it },
                    label = { Text("Message to Agent") },
                    modifier = Modifier.fillMaxWidth().testTag("send_to_agent_text_field"),
                )
                Spacer(Modifier.height(8.dp))
                Row(Modifier.align(Alignment.End)) {
                    TextButton(onClick = { controller.mode = SendMode.IDLE; controller.draft = "" }) {
                        Text("Cancel")
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        enabled = controller.draft.isNotBlank(),
                        onClick = {
                            val ctx = controller.captured ?: controller.capture()
                            SendStore.enqueueText(controller.appContext, ctx, controller.draft.trim())
                            controller.draft = ""
                            controller.mode = SendMode.IDLE
                        },
                    ) { Text("Send") }
                }
            }
        }
    }
}

/**
 * Floating-button host for a controller: renders the text pane when
 * open, otherwise (when [showFloatingButton]) the circular floating
 * button bottom-right. The editor passes showFloatingButton = false
 * when its toolbar is visible, because the toolbar pill is the button
 * then; it passes true when the toolbar is hidden so Send to Agent
 * stays reachable in edit mode.
 */
@Composable
fun SendToAgentOverlay(
    controller: SendToAgentController,
    faded: Boolean = false,
    bottomOffset: Dp = 0.dp,
    showFloatingButton: Boolean = true,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize()) {
        if (controller.mode == SendMode.TEXT) {
            Box(Modifier.align(Alignment.BottomCenter)) {
                SendToAgentTextPane(controller)
            }
            return@Box
        }
        if (!showFloatingButton) return@Box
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
                if (controller.mode == SendMode.RECORDING) {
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
                } else if (controller.holdProgress > 0f) {
                    val p = controller.holdProgress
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
            val recording = controller.mode == SendMode.RECORDING
            Surface(
                shape = CircleShape,
                color = if (recording) SendRecordingRed else MaterialTheme.colorScheme.primaryContainer,
                tonalElevation = 6.dp,
                modifier = Modifier.size(56.dp)
                    .graphicsLayer { alpha = if (faded && !recording) 0.6f else 1f }
                    .sendButtonSemantics(recording)
                    .testTag("send_to_agent_button")
                    .sendToAgentGestures(controller),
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

/**
 * The Send to Agent snowflake, overlaid bottom-right on a note view.
 * Self-contained form used by the rendered and narrow views, which
 * keep the floating circular button unchanged. The editor uses
 * [rememberSendToAgentController] plus [SendToAgentToolbarButton]
 * and the controller form of this overlay instead.
 */
@Composable
fun SendToAgentOverlay(
    captureContext: () -> NoteSendContext,
    faded: Boolean = false,
    bottomOffset: Dp = 0.dp,
    modifier: Modifier = Modifier,
) {
    val controller = rememberSendToAgentController(captureContext)
    SendToAgentOverlay(
        controller = controller,
        faded = faded,
        bottomOffset = bottomOffset,
        showFloatingButton = true,
        modifier = modifier,
    )
}
