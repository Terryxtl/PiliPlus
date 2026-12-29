package com.example.piliplus.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class SettingsBackupIntegrationTest {
    @Test fun deviceProxyStaysLocalAcrossCollectionLegacyEncodingAndRestore() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as TestApp
        val store = SettingsStore(app.prefs)
        assertTrue(store.saveProxy("first.example:3128"))
        assertTrue(store.save(InterfacePreferences.cache, 220))
        val snapshot = app.collectBackup(1)
        assertFalse(snapshot.prefs.getValue("settings").containsKey(GUEST_PROXY))
        val injected = snapshot.copy(prefs = mapOf("settings" to mapOf(GUEST_PROXY to "legacy.example:3128")))
        assertFalse(encodeBackup(injected).contains("legacy.example"))
        val data = exportBackup(snapshot, BackupFormat.NATIVE)
        assertFalse(String(data).contains("first.example"))
        assertTrue(store.saveProxy("second.example:8080"))
        assertTrue(store.save(InterfacePreferences.cache, 100))
        app.applyBackup(readMigration(data).data)
        assertEquals(220, InterfacePreferences.cache.read(app.prefs))
        assertEquals("second.example:8080", app.prefs.getString(GUEST_PROXY, null))
    }

    @Test fun restoreSharedSettingsKeepsPlaybackModesSeparateAndSkipsSecrets() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as TestApp
        val prefs = app.prefs
        val store = SettingsStore(prefs)
        assertEquals(AppSettings.fields.size, AppSettings.byKey.size)
        assertTrue(store.save(AppSettings.refreshDistance, 115))
        assertTrue(store.save(AppSettings.goodsReplies, true))
        assertTrue(store.save(AppSettings.dmVip, false))
        assertTrue(store.save(AppSettings.videoOrder, VideoOrder.RELATED.name))
        assertTrue(store.save(AppSettings.localOrder, VideoOrder.CYCLE.name))
        assertTrue(prefs.edit().putString("refresh_token", "synthetic-token").commit())
        val bytes = exportBackup(app.collectBackup(1), BackupFormat.NATIVE)
        assertFalse(String(bytes).contains("synthetic-token"))
        assertTrue(store.reset())
        assertTrue(prefs.edit().putString("refresh_token", "new-token").commit())
        app.applyBackup(readMigration(bytes).data)
        assertEquals(115, prefs.getInt("pullIndicatorDp", -1))
        assertTrue(AppSettings.goodsReplies.read(prefs))
        assertFalse(AppSettings.dmVip.read(prefs))
        assertEquals(VideoOrder.RELATED.name, AppSettings.videoOrder.read(prefs))
        assertTrue(prefs.getBoolean("autoNext", false))
        assertEquals(VideoOrder.CYCLE.name, AppSettings.localOrder.read(prefs))
        assertEquals("new-token", prefs.getString("refresh_token", null))
    }
}
