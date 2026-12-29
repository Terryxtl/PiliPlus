package com.example.piliplus.nativeapp

import android.content.Context
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import coil.ImageLoader
import coil.disk.DiskCache
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.abs

internal object InterfacePreferences {
    val opacity = ScaleField(SettingsGroup.STYLE, "defaultToastOp", "气泡提示不透明度", 1f, 0f..1f,
        "调整应用内提示的背景，1 使用系统提示")
    val swipe = Flag(SettingsGroup.NAVIGATION, "slideDismissReplyPage", "侧滑关闭二级页面", false,
        "从屏幕左侧或右侧边缘向内滑动返回。系统返回手势仍优先")
    val cache = NumberField(SettingsGroup.OTHER, "imageDiskMiB", "最大缓存大小", 1024, 0..8192, "MB",
        "图片磁盘缓存，0 表示停用。重启应用后生效，不影响离线视频")
    val physical = Flag(SettingsGroup.NAVIGATION, "tabPhysical", "使用物理弹簧参数", false,
        "首页标签动画改用质量、刚度和阻尼，忽略周期与回弹")
    val mass = ScaleField(SettingsGroup.NAVIGATION, "tabMass", "弹簧质量", 1f, .1f..10f)
    val stiffness = ScaleField(SettingsGroup.NAVIGATION, "tabStiffness", "弹簧刚度", 400f, 10f..5000f)
    val damping = ScaleField(SettingsGroup.NAVIGATION, "tabDamping", "弹簧阻尼", 40f, 1f..250f)
    val fields = listOf(opacity, swipe, cache, physical, mass, stiffness, damping,
        photoMenu, silentSave, motionPhoto, quickFavorite, checkNativeUpdates)
}

internal fun Context.pictureLoader(values: Map<String, *>): ImageLoader {
    val limit = InterfacePreferences.cache.read(values) * 1024L * 1024
    // Coil's application singleton owns the disk journal for the life of this process.
    val builder = ImageLoader.Builder(this)
    if (limit == 0L) builder.diskCache(null)
    else builder.diskCache { DiskCache.Builder().directory(cacheDir.resolve("image_cache")).maxSizeBytes(limit).build() }
    return builder.build()
}

@Composable
internal fun NoticeHost(app: PiliApp, values: Map<String, *>) {
    var message by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(app) {
        app.notices.collectLatest {
            message = it
            delay(2500)
            message = null
        }
    }
    val text = message ?: return
    Box(Modifier.zIndex(1f).fillMaxSize().safeDrawingPadding().imePadding().padding(24.dp, 88.dp), Alignment.BottomCenter) {
        Surface(shape = RoundedCornerShape(18.dp), modifier = Modifier.semantics {
            liveRegion = LiveRegionMode.Polite
        }, color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = InterfacePreferences.opacity.read(values)),
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
            Text(text, Modifier.padding(16.dp, 10.dp), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

// A child pager, vertical scroll, second pointer or cancellation takes precedence.
// Send an ordinary back event so unsaved editors and dialogs keep their own guards.
@Composable
internal fun Modifier.edgeReturn(screen: String?, enabled: Boolean): Modifier {
    if (screen == null || !enabled) return this
    val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher ?: return this
    var offset by remember(screen) { mutableFloatStateOf(0f) }
    return graphicsLayer { translationX = offset }.pointerInput(screen, dispatcher) {
        val edge = 30.dp.toPx()
        val distance = 100.dp.toPx()
        awaitEachGesture {
            val start = awaitFirstDown(requireUnconsumed = false)
            val side = when {
                start.position.x <= edge -> 1
                start.position.x >= size.width - edge -> -1
                else -> return@awaitEachGesture
            }
            try {
                while (true) {
                    val change = awaitPointerEvent().changes.singleOrNull() ?: break
                    if (change.id != start.id || change.isConsumed) break
                    val delta = change.position - start.position
                    if (!change.pressed) {
                        if (offset * side >= distance) {
                            change.consume()
                            dispatcher.onBackPressed()
                        }
                        break
                    }
                    if (offset == 0f) {
                        if (abs(delta.y) > viewConfiguration.touchSlop && abs(delta.y) >= abs(delta.x)) break
                        if (delta.x * side < viewConfiguration.touchSlop) continue
                    }
                    change.consume()
                    offset = side * (delta.x * side).coerceIn(0f, size.width.toFloat())
                }
            } finally { offset = 0f }
        }
    }
}
