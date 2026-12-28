package com.example.piliplus.nativeapp

import android.content.SharedPreferences
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class AppSettingsDataTest {
    private val prefs get() = (RuntimeEnvironment.getApplication() as TestApp).prefs

    @Test fun registeredDefaultsAreValidAndEveryEditorHasOneSearchDestination() {
        assertEquals(AppSettings.fields.size, AppSettings.byKey.size)
        assertEquals(SettingsGroup.entries.toSet(), AppSettings.fields.map { it.group }.toSet())
        for (field in AppSettings.fields) {
            assertTrue(field.key, field.valid(field.default))
            assertEquals(field.key, field.default, field.read(emptyMap<String, Any>()))
            assertEquals(field.key, field.default, field.read(mapOf(field.key to listOf(0))))
            val hits = searchSettings(field.title).filter { it.target == "settings:" + field.key }
            assertEquals(field.title, 1, hits.size)
        }
    }

    @Test fun invalidInputsNeverReplaceValidValuesAndScopedResetPreservesOtherFilesAndKeys() = runBlocking {
        val store = SettingsStore(prefs)
        prefs.edit().putString(HOME_TABS, "HOT").putBoolean("otherFlag", true).commit()
        assertTrue(store.save(AppSettings.byKey.getValue("preferredVideoCodec"), "HEVC"))
        assertTrue(store.save(AppSettings.byKey.getValue("episodeSkip"), "OFF"))
        assertFalse(store.save(AppSettings.byKey.getValue("preferredVideoCodec"), "unsupported"))
        assertEquals("HEVC", prefs.getString("preferredVideoCodec", null))
        assertEquals("OFF", prefs.getString("episodeSkip", null))
        assertTrue(store.save(AppSettings.scale, .9f))
        assertTrue(store.save(AppSettings.incognito, true))
        assertTrue(store.save(NavigationOrder, "201"))
        assertFalse(store.save(NavigationOrder, "111"))
        assertFalse(store.save(NavigationOrder, "1"))
        assertFalse(store.save(NavigationOrder, ""))
        assertTrue(NavigationOrder.valid("12"))
        assertTrue(NavigationOrder.valid("0"))
        assertFalse(store.save(AppSettings.scale, Float.NaN))
        assertFalse(store.save(AppSettings.scale, 1))
        assertFalse(store.save(AppSettings.width, 70))
        assertFalse(store.save(AppSettings.initial, 3))
        assertFalse(store.save(AppSettings.words, "a".repeat(4097)))
        assertEquals(.9f, AppSettings.scale.read(prefs), 0f)
        assertTrue(store.reset(SettingsGroup.STYLE))
        assertEquals(1f, AppSettings.scale.read(prefs), 0f)
        assertTrue(AppSettings.incognito.read(prefs))
        assertEquals(listOf(2, 0, 1), NavigationOrder.indices(prefs.all))
        assertTrue(store.reset())
        assertEquals(listOf(0, 1, 2), NavigationOrder.indices(prefs.all))
        assertFalse(AppSettings.incognito.read(prefs))
        assertEquals(listOf(HomeTab.HOT), readHomeTabs(prefs))
        assertTrue(prefs.getBoolean("otherFlag", false))
    }

    @Test fun failedCommitRestoresInMemoryPreferenceAndReturnsFailure() = runBlocking {
        prefs.edit().putInt("theme", 1).commit()
        val delegate = prefs
        val failing = object : SharedPreferences by delegate {
            override fun edit(): SharedPreferences.Editor {
                val editor = delegate.edit()
                return object : SharedPreferences.Editor by editor {
                    override fun commit(): Boolean {
                        editor.commit()
                        return false
                    }
                }
            }
        }
        assertFalse(SettingsStore(failing).save(AppSettings.theme, 2))
        assertEquals(1, AppSettings.theme.read(delegate))
    }

    @Test fun literalFiltersIncludeNestedPreviewsAndNeverHideOrdinaryText() {
        val filters = CommentPreferences(mapOf("banWordForReply" to "SpAm\n[a]", "blockReplyAtCount" to 3,
            "blockAtOnlyReply" to true))
        assertTrue(filters.hidden("  @甲 @乙 "))
        assertTrue(filters.hidden("试试@甲 @乙 @丙"))
        assertTrue(filters.hidden("含有[a]"))
        assertFalse(filters.hidden("@用户 留言 a"))
        val parent = JSONObject("""{"rpid":1,"content":{"message":"正常"},"replies":[
            {"rpid":2,"content":{"message":"spam!"}},{"rpid":3,"content":{"message":"留下"}}]}""").reply()
        assertEquals(2, parent.preview.size)
        assertEquals("留下", filters.filter(listOf(parent)).single().preview.single().message)
    }
}
