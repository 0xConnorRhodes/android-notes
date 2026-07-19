package com.connor.notes.ui.document

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest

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
) {
    var layoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
    val tapModifier = if (onClick != null || onLongClick != null) {
        Modifier.pointerInput(text, onClick, onLongClick) {
            detectTapGestures(
                onTap = { offset ->
                    val cb = onClick ?: return@detectTapGestures
                    val lr = layoutResult ?: return@detectTapGestures
                    val pos = lr.getOffsetForPosition(offset)
                    cb(pos)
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

/** Full-screen, pinch-to-zoom image viewer — mirrors the original's interactive
 *  viewer (`components/image.dart`). Shown when the user taps an inline image. */
@Composable
fun ImageViewerDialog(target: String, onDismiss: () -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var ox by remember { mutableFloatStateOf(0f) }
    var oy by remember { mutableFloatStateOf(0f) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.92f))
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        scale = (scale * zoom).coerceIn(1f, 6f)
                        if (scale > 1f) { ox += pan.x; oy += pan.y } else { ox = 0f; oy = 0f }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current).data(target).crossfade(true).build(),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(scaleX = scale, scaleY = scale, translationX = ox, translationY = oy),
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.TopEnd).padding(12.dp),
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
