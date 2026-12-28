package com.example.piliplus.nativeapp

import android.net.Uri
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class BackupMigrationTest {
    private val app get() = RuntimeEnvironment.getApplication() as TestApp

    private val settings = """{"setting":{"themeMode":1,"enableShowDanmaku":false,"defaultVideoQa":127,
        "webdavPassword":"synthetic-secret","blockUserID":"synthetic-id","enableSponsorBlock":true,
        "banWordForRecommend":"合成","minDurationForRcmd":7},"video":{"playRepeat":1}}"""

    private fun archive(version: Int = 65536, name: String = "account.json"): ByteArray {
        val stream = ByteArrayOutputStream()
        ZipOutputStream(stream).use { zip ->
            mapOf("meta.json" to """{"type":"data_archive","formatVersion":$version,"appName":"PiliPlus"}""",
                name to "synthetic non-JSON account data",
                "setting.json" to settings, "search.json" to """["甲","乙","甲"]""").forEach { (key, text) ->
                zip.putNextEntry(ZipEntry(key))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
        return stream.toByteArray()
    }

    @Test fun upstreamBoxesTranslateThemeAndModesAndIgnoreSecrets() {
        val decoded = readMigration(settings.toByteArray())
        val values = decoded.data.prefs.getValue("settings")
        assertEquals(2, values["theme"])
        assertEquals(false, values["dm"])
        assertEquals(80, values["quality"])
        assertEquals(true, values["autoNext"])
        assertEquals(7, values["rcmdMinDuration"])
        assertEquals("合成", values["rcmdBanWords"])
        assertEquals(true, decoded.data.prefs.getValue("sponsor_block")["enabled"])
        assertFalse(decoded.toString().contains("synthetic"))
        assertTrue(decoded.notices.any { it.contains("2 项") })
        val exported = exportBackup(decoded.data, BackupFormat.SETTINGS)
        assertEquals(1, JSONObject(String(exported)).getJSONObject("setting").getInt("themeMode"))
        assertEquals(decoded.data, readMigration(exported).data)
    }

    @Test fun archiveOnlyRestoresSupportedEntriesAndRejectsDamagedOrUnknownMajor() {
        val parsed = readMigration(archive(65537))
        assertTrue(parsed.notices.any { it.contains("次版本") })
        assertEquals(listOf("甲", "乙"), parsed.data.library[Shelf.QUERY]!!.map { it.entry.id })
        assertFalse(parsed.toString().contains("synthetic"))
        val safe = exportBackup(parsed.data, BackupFormat.ARCHIVE)
        assertFalse(String(safe).contains("account.json"))
        assertEquals(parsed.data, readMigration(safe).data)
        for (bytes in listOf(archive(131072), archive(name = "../setting.json"), safe.copyOf(safe.size - 1))) {
            assertThrows(BackupError::class.java) { readMigration(bytes) }
        }
    }

    @Test fun v1FixtureAndV2ChecksumKeepHistoryAndFavorites() {
        val legacy = """{"format":"piliplus-native-backup","version":1,"created":10,"device":"phone",
            "prefs":{"settings":{"theme":{"t":"i","v":1},"bili_jct":{"t":"s","v":"never"}}},
            "library":{"HISTORY":[{"id":"BV1","title":"旧记录","progress":5139}],
            "FAVORITE":[{"id":"BV2","title":"收藏"}]}}"""
        val migration = readMigration(legacy.toByteArray())
        assertFalse(migration.toString().contains("never"))
        val bytes = exportBackup(migration.data, BackupFormat.NATIVE)
        assertEquals(migration.data, readMigration(bytes).data)
        val broken = String(bytes).replace("旧记录", "损坏")
        assertThrows(BackupError::class.java) { readMigration(broken.toByteArray()) }
        app.applyBackup(migration.data)
        assertEquals(5139L, app.library.progress(Shelf.HISTORY, "BV1"))
        assertEquals("收藏", app.library.list(Shelf.FAVORITE).single().title)
    }

    @Test fun restoreRollsBackAndReplacesOnlyThePreviewedPartition() {
        val owner = 11L
        for (id in listOf(0L, owner, 22L)) {
            app.library.put(Shelf.HISTORY, Entry("video", "owner-$id"), 1000 + id, id)
        }
        app.prefs.edit().putStringSet(PREF_RCMD_DISLIKED, setOf("hidden"))
            .putStringSet(PREF_RCMD_BLOCKED_UPS, setOf("blocked")).commit()
        val before = app.collectBackup(1, owner)
        val text = String(exportBackup(before, BackupFormat.NATIVE))
        assertTrue(text.contains("owner-11"))
        for (excluded in listOf("owner-0", "owner-22", "hidden", "blocked")) assertFalse(text.contains(excluded))
        val target = Backup(2, "phone", emptyMap(),
            mapOf(Shelf.HISTORY to listOf(BackupItem(Entry("video", "restored"), 5000))))
        assertThrows(BackupError::class.java) {
            app.applyBackup(target, before, owner) { throw IOException("interrupted") }
        }
        assertEquals(before, app.collectBackup(1, owner))
        app.applyBackup(target, before, owner)
        assertEquals(5000L, app.library.progress(Shelf.HISTORY, "video", owner))
        assertEquals(1000L, app.library.progress(Shelf.HISTORY, "video"))
        assertEquals(1022L, app.library.progress(Shelf.HISTORY, "video", 22L))
        assertThrows(BackupError::class.java) { app.applyBackup(target, before, owner) }
    }

    @Test fun nativeBackupIncludesLocalDanmakuOptionsAndValidatesWeight() {
        val options = mapOf("hideColor" to true, "hidePinned" to false, "merge" to true, "minimum" to 7)
        val backup = Backup(1, "phone", mapOf("danmaku_block" to options), emptyMap())
        assertEquals(backup, readMigration(exportBackup(backup, BackupFormat.NATIVE)).data)
        val invalid = backup.copy(prefs = mapOf("danmaku_block" to (options + ("minimum" to 11))))
        assertThrows(BackupError::class.java) { readMigration(exportBackup(invalid, BackupFormat.NATIVE)) }
    }

    @Test fun registeredSettingsRoundTripWithoutIncludingAccountFeedback() {
        val values = AppSettings.fields.associate { it.key to it.default } +
            mapOf("uiScale" to .95f, "navBarSort" to "20", "preferredVideoCodec" to "HEVC",
                "episodeSkip" to "OFF", "recordSearchHistory" to false, "danmakuOpacity" to .65f)
        val backup = Backup(1, "phone", mapOf("settings" to values), emptyMap())
        val raw = backup.copy(prefs = mapOf("settings" to (values +
            mapOf(PREF_RCMD_DISLIKED to setOf("hidden"), "account_token" to "exclude"))))
        val decoded = readMigration(exportBackup(raw, BackupFormat.NATIVE)).data
        assertEquals(backup, decoded)
        app.applyBackup(decoded)
        for (field in AppSettings.fields) assertEquals(field.key, values[field.key], app.prefs.all[field.key])
    }

    @Test fun nativeImportRejectsInvalidRangesChoicesAndNavigation() {
        for ((key, bad) in listOf("videoPlayOrder" to "unknown", "cachePlayOrder" to "RELATED",
            "uiScale" to 1.6f, "navBarSort" to "1", "preferredVideoCodec" to "invalid",
            "episodeSkip" to "invalid", "smallCardWidth" to 50, "danmakuOpacity" to false)) {
            val input = Backup(1, "phone", mapOf("settings" to mapOf(key to bad)), emptyMap())
            assertThrows(BackupError::class.java) { readMigration(encodeBackup(input).toByteArray()) }
        }
    }

    @Test fun malformedImportsNeverClearExistingValues() {
        app.prefs.edit().putInt("theme", 2).commit()
        val v1 = """{"format":"$BACKUP_FORMAT","version":1,"prefs":{"settings":{"theme":{"t":"i","v":1}}},"library":{}}"""
        for (text in listOf(v1.replace("\"i\"", "\"s\""), v1.replace("\"v\":1", "\"v\":999999999999"),
            v1.replace("\"library\":{}", "\"library\":{\"HISTORY\":[{}]}"), v1 + "x",
            settings.replace("\"video\"", "\"setting\""), settings.replace("false", "\"false\""),
            settings.replace("\"video\"", "\"missing\""), """{"setting":{},"video":{}}""")) {
            assertThrows(BackupError::class.java) { readMigration(text.toByteArray()) }
        }
        assertThrows(BackupError::class.java) { readMigration(byteArrayOf(0xff.toByte())) }
        assertThrows(BackupError::class.java) { "12345".byteInputStream().backupBytes(4) }
        assertEquals(2, app.prefs.getInt("theme", 0))
    }

    @Test fun rollbackIncludesCommittedPrefsAndDeletedRowsThenAllowsRetry() {
        app.library.put(Shelf.HISTORY, Entry("old", "原记录"), 9000)
        app.library.put(Shelf.LOCAL, Entry("content://local", "本地"), 500)
        app.prefs.edit().putInt("theme", 2).putString("refresh_token", "never")
            .putString("unknown", "sensitive-unknown").commit()
        val before = app.collectBackup(1)
        val encoded = String(exportBackup(before, BackupFormat.NATIVE))
        assertFalse(encoded.contains("never"))
        assertFalse(encoded.contains("sensitive-unknown"))
        assertFalse(encoded.contains("content://local"))
        val target = Backup(1, "phone", mapOf("settings" to mapOf("theme" to 0)),
            mapOf(Shelf.HISTORY to listOf(BackupItem(Entry("new", "新记录"), 7000))))
        val error = assertThrows(BackupError::class.java) {
            app.applyBackup(target, before) {
                assertEquals(0, app.prefs.getInt("theme", -1))
                assertEquals("new", app.library.list(Shelf.HISTORY).single().id)
                throw IOException("simulated failure")
            }
        }
        assertTrue(error.message!!.contains("已回滚"))
        assertEquals(before, app.collectBackup(1))
        app.applyBackup(target, before)
        assertEquals("new", app.library.list(Shelf.HISTORY).single().id)
        assertEquals("never", app.prefs.getString("refresh_token", null))
        assertEquals(500L, app.library.progress(Shelf.LOCAL, "content://local"))
        assertThrows(BackupError::class.java) { app.applyBackup(target, before) }
    }

    @Test fun previewAndSelectionRespectUnrelatedPreferencesAndQueryLimit() {
        app.prefs.edit().putBoolean("private", true).putBoolean("auto", true).commit()
        repeat(30) { app.library.put(Shelf.QUERY, Entry("q$it", "q$it")) }
        val before = app.collectBackup()
        val migration = readMigration(archive())
        val merged = migration.plan(before, BackupSelection(), RestoreMode.MERGE)
        assertEquals(true, merged.prefs["settings"]!!["auto"])
        assertEquals(30, merged.library[Shelf.QUERY]!!.size)
        assertEquals("q2", merged.library[Shelf.QUERY]!!.last().entry.id)
        val replaced = migration.plan(before, BackupSelection().toggle(Shelf.QUERY), RestoreMode.REPLACE)
        assertFalse(replaced.prefs["settings"]!!.containsKey("auto"))
        assertTrue(replaced.library.isEmpty())
        assertEquals(true, replaced.prefs["settings"]!!["private"])
        assertEquals(before.library, app.collectBackup().library)
    }

    @Test fun pickerAcceptsOnlyGrantedContentUris() {
        val uri = Uri.parse("file:///synthetic.json")
        assertThrows(BackupError::class.java) { app.contentResolver.readBackup(uri) }
        assertThrows(BackupError::class.java) { app.contentResolver.writeBackup(uri, byteArrayOf()) }
    }

    @Test fun staleRemoteEtagNeverOverwritesNewerSnapshot() {
        var calls = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            val request = chain.request()
            assertEquals("PUT", request.method)
            assertEquals("\"old\"", request.header("If-Match"))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(412)
                .message("Precondition Failed").body("".toResponseBody()).build()
        }.build()
        val client = WebDavClient(WebDavConfig("https://example.invalid/"), http)
        val error = assertThrows(IOException::class.java) {
            client.uploadChecked("sample.json", settings.toByteArray(), DavFile("file", null, null, "\"old\""))
        }
        assertTrue(error.message!!.contains("已变化"))
        assertEquals(1, calls)
    }
}
