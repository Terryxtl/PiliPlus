package com.example.piliplus.nativeapp

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

internal val LocalAppearance = compositionLocalOf<Map<String, *>> { emptyMap<String, Any>() }

@Composable
internal fun SettingsTheme(values: Map<String, *>, player: Boolean = false, content: @Composable () -> Unit) {
    val dark = (player && AppSettings.darkPlayer.read(values)) || when (AppSettings.theme.read(values)) {
        1 -> false
        2 -> true
        else -> isSystemInDarkTheme()
    }
    val accent = AppSettings.accent.read(values)
    val base = if (dark) darkColorScheme(primary = Color(0xff80d89e), secondaryContainer = Color(0xff225039),
        surface = Color(0xff101512), background = Color(0xff101512), surfaceContainer = Color(0xff1c261f))
    else lightColorScheme(primary = Color(0xff006d40), secondaryContainer = Color(0xffceead6),
        surface = Color(0xfff8fbf6), background = Color(0xfff8fbf6), surfaceContainer = Color(0xffe7f1e9),
        surfaceVariant = Color(0xffe5eee6), onSurfaceVariant = Color(0xff526057))
    val palette = when {
        accent == 4 && Build.VERSION.SDK_INT >= 31 -> {
            val context = LocalContext.current
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        accent in 1..3 -> {
            val primary = when (accent) {
                1 -> if (dark) Color(0xffffb1ca) else Color(0xff984164)
                2 -> if (dark) Color(0xffa5c8ff) else Color(0xff195b9e)
                else -> if (dark) Color(0xffd4bbff) else Color(0xff69469c)
            }
            val container = primary.copy(alpha = .18f).compositeOver(base.surface)
            base.copy(primary = primary, secondary = primary, primaryContainer = container,
                secondaryContainer = container, onPrimaryContainer = base.onSurface, onSecondaryContainer = base.onSurface,
                surfaceTint = primary)
        }
        else -> base
    }
    val colors = if (dark && AppSettings.black.read(values)) palette.copy(
        surface = Color.Black, background = Color.Black, surfaceContainer = Color.Black, surfaceContainerLow = Color.Black
    ) else palette
    val density = LocalDensity.current
    val scale = AppSettings.scale.read(values)
    val font = AppSettings.font.read(values)
    val scaled = remember(density, scale, font) {
        if (scale == 1f && font == 1f) density else Density(density.density * scale, density.fontScale * font)
    }
    CompositionLocalProvider(LocalDensity provides scaled, LocalAppearance provides values) {
        val face = (LocalContext.current.applicationContext as? PiliApp)?.backupTypeface?.value
        MaterialTheme(colorScheme = colors, typography = remember(face) { backupTypography(face) }, content = content)
    }
}
