package com.connor.notes.ui.theme

import android.content.ContentResolver
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * Detects the system grayscale display mode.
 *
 * Android's grayscale lives in Settings → Accessibility → Color and motion →
 * Color correction → Grayscale (and Digital Wellbeing bedtime mode drives the
 * same mechanism). There is no public SDK API for it: the state is two
 * Settings.Secure keys, the color-correction enable flag and the daltonizer
 * mode, where mode 0 is monochromacy. We read them directly and observe both
 * keys so the theme flips the moment the toggle flips.
 */
object GrayscaleMode {
    const val DALTONIZER_ENABLED = "accessibility_display_daltonizer_enabled"
    const val DALTONIZER = "accessibility_display_daltonizer"

    /** Daltonizer mode value for monochromacy (grayscale). */
    const val MODE_MONOCHROMACY = 0

    /** Pure predicate, kept free of android.* so it is plain-JVM testable. */
    fun active(enabledFlag: Int, daltonizerMode: Int): Boolean =
        enabledFlag == 1 && daltonizerMode == MODE_MONOCHROMACY

    fun isGrayscale(resolver: ContentResolver): Boolean {
        // getInt(key, default) can still throw on some ROMs; never crash over theming.
        val enabled = runCatching {
            Settings.Secure.getInt(resolver, DALTONIZER_ENABLED, 0)
        }.getOrDefault(0)
        val mode = runCatching {
            Settings.Secure.getInt(resolver, DALTONIZER, -1)
        }.getOrDefault(-1)
        return active(enabled, mode)
    }
}

/**
 * Reactive grayscale state: true while the phone's grayscale accessibility
 * option is on, updating live via a ContentObserver on the secure settings.
 */
@Composable
fun rememberIsGrayscale(): State<Boolean> {
    val resolver = LocalContext.current.contentResolver
    val state = remember { mutableStateOf(GrayscaleMode.isGrayscale(resolver)) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                state.value = GrayscaleMode.isGrayscale(resolver)
            }
        }
        resolver.registerContentObserver(
            Settings.Secure.getUriFor(GrayscaleMode.DALTONIZER_ENABLED), false, observer)
        resolver.registerContentObserver(
            Settings.Secure.getUriFor(GrayscaleMode.DALTONIZER), false, observer)
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return state
}
