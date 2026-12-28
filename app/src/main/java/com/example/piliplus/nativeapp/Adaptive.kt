package com.example.piliplus.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Window width buckets that follow the Material 3 window size classes
 * (compact < 600dp, medium < 840dp, expanded >= 840dp).
 *
 * Computed from the current configuration, so it updates on rotation, fold
 * changes and multi-window resizes without an extra dependency.
 */
enum class WidthClass { COMPACT, MEDIUM, EXPANDED }

data class WindowLayout(val width: WidthClass, val widthDp: Int, val heightDp: Int,
                        val railMode: Int = 0, val panels: Boolean = true, val cardWidth: Int = 0) {
    val landscape get() = widthDp > heightDp
    /** Show a navigation rail instead of the bottom bar. */
    val rail get() = railMode == 1 || (railMode == 0 && width != WidthClass.COMPACT)
    /**
     * Put secondary content (video info, comments, chat) next to the primary
     * pane. Medium phones in landscape qualify too, because stacking a 16:9
     * player above a list leaves almost no room for the list.
     */
    val twoPane get() = panels && (width == WidthClass.EXPANDED || (width == WidthClass.MEDIUM && landscape))
}

fun windowLayout(widthDp: Int, heightDp: Int) = WindowLayout(
    when {
        widthDp >= 840 -> WidthClass.EXPANDED
        widthDp >= 600 -> WidthClass.MEDIUM
        else -> WidthClass.COMPACT
    }, widthDp, heightDp)

@Composable
fun rememberWindowLayout(): WindowLayout {
    val config = LocalConfiguration.current
    val prefs = LocalAppearance.current
    val scale = AppSettings.scale.read(prefs)
    val rail = AppSettings.rail.read(prefs)
    val panels = AppSettings.panels.read(prefs)
    val cell = AppSettings.width.read(prefs)
    return remember(config.screenWidthDp, config.screenHeightDp, scale, rail, panels, cell) {
        windowLayout((config.screenWidthDp / scale).toInt(), (config.screenHeightDp / scale).toInt())
            .copy(railMode = rail, panels = panels, cardWidth = cell)
    }
}

/** Upper bound for reading-width content such as text lists, forms and settings. */
val ReadingWidth = 720.dp

/**
 * Centers [content] and caps its width so single-column screens do not stretch
 * edge to edge on tablets. On compact windows it is a plain full-width box.
 */
@Composable
fun ContentWidth(modifier: Modifier = Modifier, maxWidth: Dp = ReadingWidth, content: @Composable BoxScope.() -> Unit) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Box(Modifier.widthIn(max = maxWidth).fillMaxWidth(), content = content)
    }
}

/**
 * Side-by-side panes for wide windows, stacked for compact ones.
 * [primaryWeight] is the share of the width the primary pane takes when side by side.
 * [secondary] receives a modifier sized for whichever layout is active.
 */
@Composable
fun TwoPane(
    layout: WindowLayout,
    modifier: Modifier = Modifier,
    primaryWeight: Float = .62f,
    primary: @Composable (Modifier) -> Unit,
    secondary: @Composable (Modifier) -> Unit,
) {
    if (layout.twoPane) {
        Row(modifier.fillMaxSize()) {
            primary(Modifier.weight(primaryWeight).fillMaxHeight())
            VerticalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
            secondary(Modifier.weight(1f - primaryWeight).fillMaxHeight())
        }
    } else {
        Column(modifier.fillMaxSize()) {
            primary(Modifier.fillMaxWidth())
            secondary(Modifier.fillMaxWidth().weight(1f))
        }
    }
}
