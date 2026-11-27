package com.connor.notes.ui.document

import android.app.Activity
import android.os.SystemClock
import android.widget.OverScroller
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.core.view.WindowCompat
import coil.compose.AsyncImagePainter
import coil.compose.rememberAsyncImagePainter
import coil.request.ImageRequest
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext
import kotlin.math.hypot

/** A tappable + selectable annotated text. Compose's [SelectionContainer] gives
 *  copy/select within a single rendered text (the closest analogue to Flutter's
 *  `SelectionArea` over a sliver list), while a single [pointerInput] maps taps
 *  and long-presses to the annotation at the touched offset so
 *  links/timestamps/citations still fire and headlines can be long-pressed to
 *  narrow. Using one `detectTapGestures` (onTap + onLongPress together) avoids
 *  the gesture-competition that previously swallowed long-presses. */
@Composable
fun SelectableAnnotatedText(
    text: AnnotatedString,
    style: TextStyle,
    modifier: Modifier = Modifier,
    onClick: ((Int) -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    /** Double tap, with the layout-resolved caret offset in [text] for the
     *  SECOND tap's position, plus the tapped line's top (px, in this
     *  text's local coordinates) so the caller can anchor the line on
     *  screen. When this is set, `detectTapGestures` holds the
     *  single-tap callback until it knows the tap is not a double tap,
     *  so a double tap never fires the single-tap action (link, timestamp,
     *  citation) on its way through; single taps keep their behavior, just
     *  after the double-tap timeout. */
    onDoubleTap: ((Int, Float) -> Unit)? = null,
) {
    var layoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
    val tapModifier = if (onClick != null || onLongClick != null || onDoubleTap != null) {
        Modifier.pointerInput(text, onClick, onLongClick, onDoubleTap) {
            detectTapGestures(
                onTap = { offset ->
                    val cb = onClick ?: return@detectTapGestures
                    val lr = layoutResult ?: return@detectTapGestures
                    val pos = lr.getOffsetForPosition(offset)
                    cb(pos)
                },
                onDoubleTap = if (onDoubleTap == null) null else { offset ->
                    val lr = layoutResult
                    if (lr != null) {
                        val off = lr.getOffsetForPosition(offset)
                        onDoubleTap(off, lr.getLineTop(lr.getLineForOffset(off)))
                    }
                },
                onLongPress = { onLongClick?.invoke() },
            )
        }
    } else Modifier
    androidx.compose.foundation.text.selection.SelectionContainer {
        androidx.compose.material3.Text(
            text = text,
            style = style,
            onTextLayout = { layoutResult = it },
            modifier = modifier.then(tapModifier),
        )
    }
}

/** Max pinch / double-tap zoom for the image viewer. */
private const val VIEWER_MAX_ZOOM = 8f
/** Default double-tap zoom level (gallery feel: ~2.5x). */
private const val VIEWER_DOUBLE_TAP_ZOOM = 2.5f
/** Min release velocity (px/s) for an inertial pan fling. */
private const val VIEWER_MIN_FLING_SPEED = 50f
/** How long the close-button chrome stays up before auto-hiding. */
private const val VIEWER_CHROME_AUTOHIDE_MS = 2500L

/** Zoom/pan state for the image viewer. Zoom/pan are snapshot-backed (the
 *  graphicsLayer reads them per-frame); the intrinsic bitmap size is kept in
 *  plain vars so the long-running pointerInput coroutine always sees the
 *  latest value (see movie-player zoom-pan learning about stale reads). */
private class ZoomPanState {
    var zoom by mutableFloatStateOf(1f)
    var panX by mutableFloatStateOf(0f)
    var panY by mutableFloatStateOf(0f)
    /** Double-tap zoom target; refreshed whenever a pinch ends above 1x. */
    var savedZoom = VIEWER_DOUBLE_TAP_ZOOM
    var intrinsicW = 0f
    var intrinsicH = 0f
}

/** Max |pan| on X so the scaled image edge never detaches from the viewport.
 *  Uses the bitmap's intrinsic (fitted) size when known so a letterboxed
 *  image can't pan into blank space; falls back to whole-viewport bounds. */
private fun maxPanX(zoom: Float, w: Float, h: Float, iw: Float, ih: Float): Float {
    if (iw > 0f && ih > 0f) {
        val fit = minOf(w / iw, h / ih)
        val scaledW = iw * fit * zoom
        return if (scaledW <= w) 0f else (scaledW - w) / 2f
    }
    return (zoom - 1f) * w / 2f
}

private fun maxPanY(zoom: Float, w: Float, h: Float, iw: Float, ih: Float): Float {
    if (iw > 0f && ih > 0f) {
        val fit = minOf(w / iw, h / ih)
        val scaledH = ih * fit * zoom
        return if (scaledH <= h) 0f else (scaledH - h) / 2f
    }
    return (zoom - 1f) * h / 2f
}

/** Drives [OverScroller] (Android's native fling physics) to completion,
 *  emitting pan updates per display frame. Cancels cleanly when a new touch
 *  lands mid-fling. */
private suspend fun runViewerFling(
    scroller: OverScroller,
    startX: Float, startY: Float,
    velX: Float, velY: Float,
    maxX: Float, maxY: Float,
    onUpdate: (Float, Float) -> Unit,
) {
    scroller.abortAnimation()
    scroller.fling(
        startX.toInt(), startY.toInt(), velX.toInt(), velY.toInt(),
        -maxX.toInt(), maxX.toInt(), -maxY.toInt(), maxY.toInt(),
    )
    while (coroutineContext[Job]?.isActive == true) {
        val more = scroller.computeScrollOffset()
        onUpdate(scroller.currX.toFloat(), scroller.currY.toFloat())
        if (!more) break
        withFrameNanos { }
    }
}

/** Full-screen gallery-style image viewer. Tap an inline image to open it:
 *  pinch-zoom around the fingers, pan (clamped to image edges, with fling
 *  inertia), double-tap to zoom in/out centered on the tap, single tap to
 *  toggle the close-button chrome. Gesture/button back closes the overlay —
 *  an inner BackHandler wins over the screen's own back handling.
 *
 *  Gesture math is the movie-player-proven implementation (see
 *  $home_repo/apps/android/learnings/movie-player-zoom-pan-jump-and-fling.md): re-anchor
 *  on 2→1 finger transitions so nothing jumps after a pinch, focal-point zoom
 *  so what you pinch stays under your fingers, OverScroller flings. */
@Composable
fun ImageViewerOverlay(target: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = remember(target) { ZoomPanState() }
    val flingScroller = remember(target) { OverScroller(context) }
    var chromeVisible by remember(target) { mutableStateOf(true) }
    var lastTapTime by remember(target) { mutableStateOf(0L) }
    var lastTapPos by remember(target) { mutableStateOf(Offset.Zero) }
    // Entry fade (dismiss is instant — back gesture should feel snappy).
    val scrim = remember(target) { Animatable(0f) }
    LaunchedEffect(target) { scrim.animateTo(1f, tween(160)) }
    LaunchedEffect(target, chromeVisible) {
        if (chromeVisible) { delay(VIEWER_CHROME_AUTOHIDE_MS); chromeVisible = false }
    }

    // White status-bar icons over the black scrim; restored on close.
    val view = LocalView.current
    DisposableEffect(target, view) {
        val window = (view.context as? Activity)?.window ?: return@DisposableEffect onDispose {}
        val controller = WindowCompat.getInsetsController(window, view)
        val wasLight = controller.isAppearanceLightStatusBars
        controller.isAppearanceLightStatusBars = false
        onDispose { controller.isAppearanceLightStatusBars = wasLight }
    }

    // Inner BackHandler: registered after the screen's own, so it wins while
    // the overlay is up — gesture back closes the image, not the note.
    BackHandler(onBack = onDismiss)

    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = scrim.value }
            .background(Color.Black)
            .pointerInput(target) {
                var flingJob: Job? = null
                var animateJob: Job? = null
                var singleTapJob: Job? = null
                awaitEachGesture {
                    val first = awaitFirstDown()
                    // A new touch interrupts any in-flight fling / zoom anim /
                    // pending single-tap.
                    flingJob?.cancel(); flingJob = null
                    animateJob?.cancel(); animateJob = null
                    singleTapJob?.cancel(); singleTapJob = null

                    val w = size.width.toFloat()
                    val h = size.height.toFloat()
                    val center = Offset(w / 2f, h / 2f)
                    var maxPointers = 1
                    var significantMove = false
                    var singleFingerPanned = false
                    var prevCount = 1
                    var prevDist = 0f
                    var prevFocal = first.position
                    var singlePrev = first.position
                    // Two-finger slop is measured from where the second finger
                    // landed, not per-frame — per-frame deltas on a 120Hz display
                    // are often only a few pixels, well under touchSlop.
                    var twoFingerOriginFocal = Offset.Zero
                    var twoFingerOriginDist = 0f
                    val velocity = VelocityTracker()
                    velocity.addPosition(SystemClock.uptimeMillis(), first.position)

                    do {
                        val event = awaitPointerEvent()
                        val active = event.changes.filter { it.pressed }
                        val count = active.size
                        maxPointers = maxOf(maxPointers, count)
                        val now = SystemClock.uptimeMillis()
                        val transitioned = count != prevCount

                        if (count >= 2) {
                            // Two-finger transform: pinch to zoom, drag to pan.
                            val a = active[0]
                            val b = active[1]
                            val dist = (a.position - b.position).getDistance()
                            val focal = (a.position + b.position) / 2f
                            if (transitioned) {
                                // Anchor frame for the new pointer count.
                                twoFingerOriginFocal = focal
                                twoFingerOriginDist = dist
                            } else if (prevDist > 1f) {
                                val traveled = (focal - twoFingerOriginFocal).getDistance() +
                                    kotlin.math.abs(dist - twoFingerOriginDist)
                                if (traveled > viewConfiguration.touchSlop) significantMove = true
                                val scaleFactor = (dist / prevDist).coerceIn(0.5f, 2.5f)
                                val newZoom = (state.zoom * scaleFactor).coerceIn(1f, VIEWER_MAX_ZOOM)
                                if (newZoom <= 1f) {
                                    state.zoom = 1f; state.panX = 0f; state.panY = 0f
                                } else {
                                    // Focal-point zoom: keep the content under the
                                    // pinch midpoint fixed while the zoom changes and
                                    // follow the midpoint as it moves:
                                    //   T' = focal - C - (Z'/Z)*(prevFocal - C - T)
                                    val ratio = newZoom / state.zoom
                                    val rawPanX = focal.x - center.x - ratio * (prevFocal.x - center.x - state.panX)
                                    val rawPanY = focal.y - center.y - ratio * (prevFocal.y - center.y - state.panY)
                                    val mx = maxPanX(newZoom, w, h, state.intrinsicW, state.intrinsicH)
                                    val my = maxPanY(newZoom, w, h, state.intrinsicW, state.intrinsicH)
                                    state.zoom = newZoom
                                    state.panX = rawPanX.coerceIn(-mx, mx)
                                    state.panY = rawPanY.coerceIn(-my, my)
                                }
                            }
                            prevDist = dist
                            prevFocal = focal
                            active.forEach { it.consume() }
                        } else if (count == 1) {
                            val p = active[0]
                            if (transitioned && prevCount >= 2) {
                                // Dropped from two fingers to one: re-anchor so the
                                // next move is zero-delta (no post-pinch jump).
                                singlePrev = p.position
                                velocity.addPosition(now, p.position)
                            } else {
                                val dx = p.position.x - singlePrev.x
                                val dy = p.position.y - singlePrev.y
                                if ((p.position - singlePrev).getDistance() > viewConfiguration.touchSlop) {
                                    significantMove = true
                                }
                                if (state.zoom > 1f) {
                                    singleFingerPanned = true
                                    val mx = maxPanX(state.zoom, w, h, state.intrinsicW, state.intrinsicH)
                                    val my = maxPanY(state.zoom, w, h, state.intrinsicW, state.intrinsicH)
                                    state.panX = (state.panX + dx).coerceIn(-mx, mx)
                                    state.panY = (state.panY + dy).coerceIn(-my, my)
                                }
                                velocity.addPosition(now, p.position)
                            }
                            singlePrev = p.position
                        }
                        prevCount = count
                    } while (event.changes.any { it.pressed })

                    // ---- all fingers up ----
                    if (significantMove) {
                        // A completed pinch above 1x becomes the double-tap target.
                        if (maxPointers >= 2 && state.zoom > 1f) state.savedZoom = state.zoom
                        if (singleFingerPanned) {
                            val v = velocity.calculateVelocity()
                            if (hypot(v.x, v.y) > VIEWER_MIN_FLING_SPEED) {
                                val mx = maxPanX(state.zoom, w, h, state.intrinsicW, state.intrinsicH)
                                val my = maxPanY(state.zoom, w, h, state.intrinsicW, state.intrinsicH)
                                flingJob = scope.launch {
                                    runViewerFling(flingScroller, state.panX, state.panY, v.x, v.y, mx, my) { x, y ->
                                        state.panX = x; state.panY = y
                                    }
                                }
                            }
                        }
                        return@awaitEachGesture
                    }
                    if (maxPointers >= 2) return@awaitEachGesture // two-finger tap

                    // Single-finger tap: double-tap zooms, single toggles chrome
                    // (delayed so a double-tap doesn't also toggle).
                    val tapNow = SystemClock.uptimeMillis()
                    val isDouble = lastTapTime != 0L &&
                        tapNow - lastTapTime <= viewConfiguration.doubleTapTimeoutMillis &&
                        (first.position - lastTapPos).getDistance() < viewConfiguration.touchSlop * 8
                    if (isDouble) {
                        lastTapTime = 0L
                        val tap = first.position
                        animateJob = scope.launch {
                            val z0 = state.zoom; val px0 = state.panX; val py0 = state.panY
                            val z1: Float; val px1: Float; val py1: Float
                            if (z0 > 1f) {
                                z1 = 1f; px1 = 0f; py1 = 0f
                            } else {
                                z1 = state.savedZoom.coerceIn(1.01f, VIEWER_MAX_ZOOM)
                                // Zoom centered on the tap (focal form from Z=1,T=0):
                                //   T = (tap - C) * (1 - Z')
                                val mx = maxPanX(z1, w, h, state.intrinsicW, state.intrinsicH)
                                val my = maxPanY(z1, w, h, state.intrinsicW, state.intrinsicH)
                                px1 = ((tap.x - center.x) * (1f - z1)).coerceIn(-mx, mx)
                                py1 = ((tap.y - center.y) * (1f - z1)).coerceIn(-my, my)
                            }
                            val prog = Animatable(0f)
                            prog.animateTo(1f, tween(220, easing = FastOutSlowInEasing)) {
                                state.zoom = lerp(z0, z1, value)
                                state.panX = lerp(px0, px1, value)
                                state.panY = lerp(py0, py1, value)
                            }
                        }
                    } else {
                        lastTapTime = tapNow
                        lastTapPos = first.position
                        singleTapJob = scope.launch {
                            delay(viewConfiguration.doubleTapTimeoutMillis)
                            chromeVisible = !chromeVisible
                        }
                    }
                }
            },
    ) {
        val painter = rememberAsyncImagePainter(
            ImageRequest.Builder(context).data(target).crossfade(true).build(),
        )
        val imgState = painter.state
        // Capture the bitmap's intrinsic size once decoded so pan clamps match
        // the letterboxed image, not the full viewport.
        LaunchedEffect(imgState) {
            if (imgState is AsyncImagePainter.State.Success) {
                val sz = painter.intrinsicSize
                if (sz.width > 0f && !sz.width.isNaN() && sz.height > 0f && !sz.height.isNaN()) {
                    state.intrinsicW = sz.width
                    state.intrinsicH = sz.height
                }
            }
        }
        Image(
            painter = painter,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = state.zoom
                    scaleY = state.zoom
                    translationX = state.panX
                    translationY = state.panY
                },
        )
        when (imgState) {
            is AsyncImagePainter.State.Loading -> CircularProgressIndicator(
                color = Color.White.copy(alpha = 0.7f),
                modifier = Modifier.align(Alignment.Center),
            )
            is AsyncImagePainter.State.Error -> Text(
                "Couldn't load image",
                color = Color.White,
                modifier = Modifier.align(Alignment.Center),
            )
            else -> {}
        }
        AnimatedVisibility(
            visible = chromeVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopEnd),
        ) {
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.padding(12.dp),
            ) {
                Icon(Icons.Filled.Close, "Close", tint = Color.White)
            }
        }
    }
}

/** A one-line in-document banner with two actions. Mirrors the original's
 *  `components/banners.dart` (remote-image / local-link / save-permission). */
@Composable
fun InlineBanner(
    message: String,
    actionLabel: String,
    dismissLabel: String? = "Dismiss",
    onAction: () -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(message, Modifier.weight(1f), color = MaterialTheme.colorScheme.onTertiaryContainer)
            TextButton(onClick = onAction) { Text(actionLabel) }
            if (dismissLabel != null) TextButton(onClick = onDismiss) { Text(dismissLabel) }
        }
    }
}
