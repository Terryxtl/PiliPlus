package com.example.piliplus.nativeapp

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w1000dp-h720dp-land")
class AppSettingsThemeTest {
    @get:Rule val rule = createComposeRule()

    @Test fun actualColorSchemeDensityAndWindowLayoutFollowPreferencesAndReset() {
        var prefs by mutableStateOf<Map<String, *>>(mapOf("theme" to 1))
        var primary = Color.Unspecified
        var background = Color.Unspecified
        var density = 0f
        var font = 0f
        lateinit var layout: WindowLayout
        rule.setContent {
            SettingsTheme(prefs) {
                val scheme = MaterialTheme.colorScheme
                val metrics = LocalDensity.current
                val window = rememberWindowLayout()
                SideEffect {
                    primary = scheme.primary
                    background = scheme.background
                    density = metrics.density
                    font = metrics.fontScale
                    layout = window
                }
            }
        }
        rule.waitForIdle()
        val original = primary
        val systemDensity = density
        val systemFont = font
        assertTrue(layout.twoPane && layout.rail)
        assertEquals(180.dp, feedCell(layout))
        rule.runOnIdle {
            prefs = mapOf("theme" to 2, "isPureBlackTheme" to true, "themeColor" to 2,
                "defaultTextScale" to 1.2f, "uiScale" to .9f, "smallCardWidth" to 260,
                "horizontalScreen" to false, "useSideBar" to 2)
        }
        rule.runOnIdle {
            assertEquals(Color.Black, background)
            assertNotEquals(original, primary)
            assertEquals(systemDensity * .9f, density, .001f)
            assertEquals(systemFont * 1.2f, font, .001f)
            assertFalse(layout.twoPane)
            assertFalse(layout.rail)
            assertEquals(260.dp, feedCell(layout))
            prefs = mapOf("theme" to 1)
        }
        rule.runOnIdle {
            assertEquals(original, primary)
            assertEquals(systemDensity, density, .001f)
            assertEquals(systemFont, font, .001f)
            assertTrue(layout.twoPane && layout.rail)
        }
    }
}
