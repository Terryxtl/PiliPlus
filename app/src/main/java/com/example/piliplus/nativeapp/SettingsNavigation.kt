package com.example.piliplus.nativeapp

import android.view.HapticFeedbackConstants
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import kotlin.math.abs
import kotlin.math.roundToInt

internal fun playerDestination(route: String?) = route != null &&
    (route.startsWith("BV") || route.startsWith("ss:") || route.startsWith("ep:") || route.isCourseRoute() ||
        route.startsWith("cache:") || route.startsWith("content:"))

internal data class RefreshMode(val id: Int, val width: Int, val height: Int, val hz: Float)
internal fun requestedDisplayMode(request: Int, current: RefreshMode, modes: List<RefreshMode>): Int {
    if (request == 0) return 0
    return modes.filter { it.width == current.width && it.height == current.height &&
        (request == 1 || abs(it.hz - request) < .6f) }.maxByOrNull { it.hz }?.id ?: 0
}

@Composable
internal fun DisplayModeEffect(request: Int) {
    val window = LocalActivity.current?.window ?: return
    val config = LocalConfiguration.current
    DisposableEffect(window, request, config) {
        val display = window.decorView.display
        val previous = window.attributes.preferredDisplayModeId
        fun android.view.Display.Mode.spec() = RefreshMode(modeId, physicalWidth, physicalHeight, refreshRate)
        val target = if (display == null || request == 0) 0
            else requestedDisplayMode(request, display.mode.spec(), display.supportedModes.map { it.spec() })
        if (target != 0) window.attributes = window.attributes.apply { preferredDisplayModeId = target }
        onDispose {
            if (target != 0 && window.attributes.preferredDisplayModeId == target)
                window.attributes = window.attributes.apply { preferredDisplayModeId = previous }
        }
    }
}

@Composable
internal fun rememberFeedback(): () -> Unit {
    val view = LocalView.current
    val app = LocalApp.current
    return {
        if (AppSettings.feedback.read(app.prefs)) view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }
}

// Animate only the incoming surface. Never compose the previous destination twice
// (that could repeat a load, retain a player or re-open an account-scoped page).
@Composable
internal fun Modifier.screenMotion(key: String, depth: Int, index: Int, values: Map<String, *>): Modifier {
    var previous by remember { mutableStateOf(Triple(key, depth, index)) }
    val progress = remember { Animatable(1f) }
    var motion by remember { mutableIntStateOf(0) }
    var direction by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(key) {
        val (_, wasDepth, wasIndex) = previous
        if (previous.first != key) {
            val rootSwitch = wasDepth == 0 && depth == 0
            motion = if (rootSwitch) {
                if (AppSettings.homeMotion.read(values)) 2 else 0
            } else AppSettings.pageMotion.read(values)
            direction = if (depth < wasDepth || (rootSwitch && index < wasIndex)) -1f else 1f
            previous = Triple(key, depth, index)
            progress.snapTo(if (motion == 0) 1f else 0f)
            if (motion != 0) progress.animateTo(1f, tween(210))
        }
    }
    return graphicsLayer {
        alpha = progress.value
        translationX = if (motion == 2) direction * (1f - progress.value) * size.width * .22f else 0f
        translationY = if (motion == 3) (1f - progress.value) * size.height * .15f else 0f
    }
}

internal class HomeBars(private val distance: Float, private val immediate: Boolean) : NestedScrollConnection {
    var hidden by mutableFloatStateOf(0f)
        private set

    fun reveal() { hidden = 0f }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (consumed.y == 0f && available.y > 0) reveal()
        else if (consumed.y != 0f && abs(consumed.y) > abs(consumed.x)) {
            hidden = if (immediate) {
                if (consumed.y < 0) 1f else 0f
            } else (hidden - consumed.y / distance).coerceIn(0f, 1f)
        }
        return Offset.Zero
    }
}

internal val LocalHomeBars = staticCompositionLocalOf<HomeBars?> { null }

internal fun Modifier.collapse(bars: HomeBars?, top: Boolean) = if (bars == null) this else
    clipToBounds().layout { measurable, constraints ->
        val placeable = measurable.measure(constraints.copy(minHeight = 0))
        val visible = (placeable.height * (1 - bars.hidden)).roundToInt().coerceAtLeast(constraints.minHeight)
        layout(placeable.width, visible) {
            placeable.placeRelative(0, if (top) visible - placeable.height else 0)
        }
    }

internal fun tabSpring(values: Map<String, *>) = AppSettings.springDuration.read(values).let { duration ->
    if (InterfacePreferences.physical.read(values)) {
        val mass = InterfacePreferences.mass.read(values)
        val k = InterfacePreferences.stiffness.read(values)
        val damping = InterfacePreferences.damping.read(values)
        return spring<Float>(dampingRatio = damping / (2f * kotlin.math.sqrt(k * mass)), stiffness = k / mass)
    }
    val frequency = 2000.0 * Math.PI / duration
    spring<Float>(dampingRatio = 1f - AppSettings.springBounce.read(values) / 100f,
        stiffness = (frequency * frequency).toFloat())
}

@Composable
internal fun HomePagerThreshold(content: @Composable (ViewConfiguration) -> Unit) {
    val system = LocalViewConfiguration.current
    val dp = AppSettings.horizontalSlop.read(LocalAppearance.current)
    val pixels = with(LocalDensity.current) { dp.dp.toPx() }
    val config = remember(system, pixels) {
        if (pixels == 0f) system else object : ViewConfiguration by system {
            override val touchSlop = pixels
        }
    }
    CompositionLocalProvider(LocalViewConfiguration provides config) { content(system) }
}

@Composable
internal fun BottomDestinations(
    values: Map<String, *>, order: List<Int>, tabs: List<Pair<String, ImageVector>>, root: Int,
    bars: HomeBars?, select: (Int) -> Unit,
) {
    val floating = AppSettings.floating.read(values)
    val material = AppSettings.materialBar.read(values)
    val modifier = Modifier.fillMaxWidth().collapse(bars, false)
    Box(modifier.navigationBarsPadding().then(if (floating) Modifier.padding(horizontal = 18.dp, vertical = 8.dp) else Modifier)) {
        Surface(shape = RoundedCornerShape(if (floating) 28.dp else 0.dp),
            shadowElevation = if (floating) 6.dp else 0.dp, color = MaterialTheme.colorScheme.surfaceContainer) {
            val entries: @Composable RowScope.() -> Unit = {
                order.forEach { i ->
                    val (name, icon) = tabs[i]
                    NavigationBarItem(selected = root == i, onClick = { select(i) },
                        icon = { Icon(icon, null) }, label = { Text(name) })
                }
            }
            if (material) NavigationBar(windowInsets = WindowInsets(0), content = entries)
            else Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically, content = entries)
        }
    }
}

@Composable
internal fun RailDestinations(
    open: Open, order: List<Int>, tabs: List<Pair<String, ImageVector>>, root: Int,
    hideLabel: Boolean, expanded: Boolean, select: (Int) -> Unit,
) {
    // Keep every destination reachable even on short landscape windows at large font scales.
    val width: Dp = if (expanded) 134.dp else 80.dp
    Column(Modifier.width(width).fillMaxHeight().verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        RailHeader(open)
        Spacer(Modifier.height(14.dp))
        order.forEach { i ->
            val (name, icon) = tabs[i]
            if (expanded) NavigationDrawerItem(label = { Text(name) }, selected = root == i, onClick = { select(i) },
                icon = { Icon(icon, null) }, modifier = Modifier.padding(horizontal = 4.dp))
            else NavigationRailItem(selected = root == i, onClick = { select(i) },
                icon = { Icon(icon, name.takeIf { hideLabel }) }, label = if (hideLabel) null else ({ Text(name) }))
        }
    }
}
