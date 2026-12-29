package com.example.piliplus.nativeapp

import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@Composable
internal fun LiveGestures(controls: LiveControls) {
    val window = LocalActivity.current?.window
    val values = rememberSettings(LocalApp.current.prefs)
    val allow = AppSettings.volumeSwipe.read(values)
    val center = AppSettings.slideFullscreen.read(values)
    val reverse = AppSettings.reverseFullscreen.read(values)
    var hint by remember { mutableStateOf("") }
    DisposableEffect(window) {
        val original = window?.attributes?.screenBrightness
        onDispose {
            if (window != null && original != null && window.attributes.screenBrightness != original)
                window.attributes = window.attributes.apply { screenBrightness = original }
        }
    }
    LaunchedEffect(hint) {
        if (hint.isNotEmpty()) {
            delay(850)
            hint = ""
        }
    }
    // A live stream has no double-tap seeking. Outside fullscreen keep the sides scrollable.
    Box(Modifier.fillMaxSize().testTag("liveGestures").pointerInput(controls) {
        detectTapGestures(onTap = { controls.visible = !controls.visible })
    }, contentAlignment = Alignment.Center) {
        if (center) Box(Modifier.fillMaxHeight().fillMaxWidth(1f / 3f)
            .pointerInput(controls, reverse) {
                var distance = 0f
                detectVerticalDragGestures(onDragStart = { distance = 0f }, onDragEnd = {
                    if (kotlin.math.abs(distance) > 2.5.dp.toPx()) {
                        controls.full = (distance < 0f) xor reverse
                        controls.visible = true
                    }
                }) { change, delta ->
                    change.consume()
                    distance += delta
                }
            })
        if (allow && controls.full) for (left in listOf(true, false)) Box(Modifier
            .align(if (left) Alignment.CenterStart else Alignment.CenterEnd)
            .fillMaxHeight().fillMaxWidth(1f / 3f).pointerInput(controls, window, left) {
            var value = 0f
            detectVerticalDragGestures(onDragStart = {
                value = if (left) window?.attributes?.screenBrightness?.takeIf { b -> b >= 0f }
                    ?: (window?.let { w ->
                        Settings.System.getInt(w.context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
                    } ?: 128) / 255f
                else if (controls.muted) 0f else controls.volume
            }) { change, delta ->
                change.consume()
                value = (value - delta / size.height.coerceAtLeast(1)).coerceIn(if (left) .02f else 0f, 1f)
                if (left && window != null) {
                    window.attributes = window.attributes.apply { screenBrightness = value }
                } else if (!left) {
                    controls.muted = value == 0f
                    if (value > 0f) controls.volume = value
                }
                hint = (if (left) "亮度 " else "音量 ") + (100 * value).roundToInt() + "%"
            }
        })
        if (hint.isNotEmpty() || controls.audioOnly)
            Text(hint.ifEmpty { "仅播放音频" }, Modifier.background(Color.Black.copy(alpha = .7f)).padding(12.dp), color = Color.White)
    }
}
