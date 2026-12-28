package com.example.piliplus.nativeapp

import android.util.Base64
import androidx.sqlite.driver.AndroidSQLiteDriver
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

// Original synthetic TTF with a single triangle glyph for A.
internal fun triangleFont() = Base64.decode("AAEAAAAKAIAAAwAgT1MvMkE4Qd0AAAEoAAAAYGNtYXAADACUAAABkAAAADRnbHlmGS77UQAAAcwAAAAYaGVhZDAdBSoAAACsAAAANmhoZWEFegH2AAAA5AAAACRobXR4ArwAAAAAAYgAAAAGbG9jYQAMAAAAAAHEAAAABm1heHAABAAFAAABCAAAACBuYW1lmkVBegAAAeQAAACQcG9zdAAoAAAAAAJ0AAAAJgABAAAAAQAASxGPwV8PPPUAAwPoAAAAAOdXYLMAAAAA51dgswBkAAAB9ALkAAAAAwACAAAAAAAAAAEAAAMg/zgAAAJYAGQAZAH0AAEAAAAAAAAAAAAAAAAAAAABAAEAAAACAAMAAQAAAAAAAgAAAAAAAAAAAAAAAAAAAAAAAwJYAZAABQAEAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAPz8/PwAAAEEAQQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAgAAACWAAAAGQAAAAAAAIAAAADAAAAFAADAAEAAAAUAAQAIAAAAAQABAABAAAAQf//AAAAQf///8AAAQAAAAAAAAAAAAwAAAABAGQAAAH0AuQAAgAAMxMTZMjIAuT9HAAAAAQANgABAAAAAAABABcAAAABAAAAAAACAAcAFwADAAEECQABAC4AHgADAAEECQACAA4ATFN5bnRoZXRpYyBUZXN0IFRyaWFuZ2xlUmVndWxhcgBTAHkAbgB0AGgAZQB0AGkAYwAgAFQAZQBzAHQAIABUAHIAaQBhAG4AZwBsAGUAUgBlAGcAdQBsAGEAcgACAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAIAAAAkAAA=", Base64.DEFAULT)

internal fun archiveFixture(
    blocks: String = "[12,12,9007199254740993]",
    replies: String = """[{"id":"9007199254740993","oid":"170001","type":"1","root":"101","ctime":"17",
        "content":{"message":"合成评论"},"member":{"name":"omit-member"},"trackInfo":"omit-track"}]""",
    font: ByteArray? = null
): ByteArray {
    val stream = ByteArrayOutputStream()
    ZipOutputStream(stream).use { zip ->
        fun entry(key: String, data: ByteArray) {
            zip.putNextEntry(ZipEntry(key))
            zip.write(data)
            zip.closeEntry()
        }
        entry("meta.json", """{"type":"data_archive","formatVersion":65536,"appName":"PiliPlus"}""".toByteArray())
        entry("account.json", "omit-account".toByteArray())
        entry("blacklist.json", blocks.toByteArray())
        entry("reply.json", replies.toByteArray())
        if (font != null) {
            entry("setting.json", """{"setting":{"appFont":"123/triangle"},"video":{}}""".toByteArray())
            entry(FONT_ENTRY, font)
        }
    }
    return stream.toByteArray()
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class BackupArchiveTest {
    private val app get() = RuntimeEnvironment.getApplication() as TestApp
    private val kinds = Extra.entries.toSet()

    @Test fun upstreamStorageKeysAndAllFiveOrdersRetainDartTypes() {
        for ((mode, order) in listOf("PAUSE", "ORDER", "SINGLE", "CYCLE", "RELATED").withIndex()) {
            val raw = """{"setting":{"textScale":1.0,"subtitleBgOpaticy":0.45,"banWordForReply":"词",
                "blockAtOnlyReply":true,"recordSearchHistory":false},"video":{"playSpeedDefault":2.0,"playRepeat":$mode}}"""
            val migrated = readMigration(raw.toByteArray()).data
            val values = migrated.prefs.getValue("settings")
            assertEquals(order, values["videoPlayOrder"])
            assertEquals(1f, values["defaultTextScale"])
            assertEquals(.45f, values["subtitleBgOpacity"])
            assertEquals("词", values["banWordForReply"])
            assertEquals(true, values["blockAtOnlyReply"])
            assertEquals(false, values["recordSearchHistory"])
            val encoded = exportBackup(migrated, BackupFormat.SETTINGS)
            val json = JSONObject(String(encoded))
            assertTrue(json.getJSONObject("setting").get("textScale") is Double)
            assertTrue(json.getJSONObject("video").get("playSpeedDefault") is Double)
            assertEquals(mode, json.getJSONObject("video").get("playRepeat"))
            assertEquals(migrated, readMigration(encoded).data)
        }
    }

    @Test fun selectiveRoundTripHonorsOwnerAndNeverCopiesUnmodeledFields() {
        val migration = readMigration(archiveFixture())
        val incoming = migration.data
        assertEquals(listOf(12L, 9007199254740993L), incoming.extras.blocks!!.map { it.mid })
        assertEquals("BV17x411w7KC?root=101&reply=9007199254740993", incoming.extras.replies!!.single().location)
        RcmdRules.blockUp(app.feedbackPrefs(17), BlockedUp(3, "原有"))
        RcmdRules.blockUp(app.prefs, BlockedUp(44, "游客"))
        MyReplies.record(app, SavedReply(1, 2, 1, "旧记录", 16))
        val before = app.collectTransfer(17, kinds)
        val selected = BackupSelection(extras = kinds)
        val planned = migration.plan(before, selected, RestoreMode.MERGE)
        app.applyBackup(planned, before, 17)
        assertEquals(setOf(3L, 12L, 9007199254740993L), RcmdRules.read(app.prefs, app.feedbackPrefs(17)).blockedUps)
        assertEquals(setOf(44L), RcmdRules.read(app.prefs).blockedUps)
        assertEquals(listOf("合成评论", "旧记录"), MyReplies.list(app).map { it.message })
        val snapshot = app.collectTransfer(17, kinds)
        val default = String(exportBackup(BackupSelection().filter(snapshot), BackupFormat.NATIVE))
        assertFalse("合成评论" in default || "9007199254740993" in default)
        for (format in listOf(BackupFormat.NATIVE, BackupFormat.ARCHIVE)) {
            val bytes = exportBackup(incoming, format)
            val result = readMigration(bytes)
            assertEquals(incoming.extras, result.data.extras)
            assertFalse(result.toString().contains("omit-"))
            if (format == BackupFormat.ARCHIVE) ZipInputStream(bytes.inputStream()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    assertNotEquals("account.json", entry.name)
                    val text = String(zip.readBytes())
                    assertFalse("omit-" in text)
                    if (entry.name == "reply.json") assertEquals("9007199254740993",
                        JSONArray(text).getJSONObject(0).get("id"))
                }
            }
        }
        app.applyBackup(before.scopeOf(planned), planned, 17)
        assertEquals(listOf("旧记录"), MyReplies.list(app).map { it.message })
        assertEquals(listOf(BlockedUp(3, "原有")), RcmdRules.blockedUps(app.feedbackPrefs(17)))
    }

    @Test fun malformedExtrasRejectedAndAbsentCategoriesUntouched() {
        for (bad in listOf(archiveFixture("[-1]"), archiveFixture("[3.5]"),
            archiveFixture(replies = """[{"id":"9e4","oid":1}]"""),
            archiveFixture(replies = """[{"id":"1","oid":"2"},{"id":1,"oid":3}]"""),
            archiveFixture(font = byteArrayOf(0, 1, 0, 0)), archiveFixture(font = triangleFont().copyOf(180)))) {
            assertThrows(BackupError::class.java) { readMigration(bad) }
        }
        RcmdRules.blockUp(app.prefs, BlockedUp(27, "保留"))
        MyReplies.record(app, SavedReply(1, 1, 1, "清除", 7))
        val old = app.collectTransfer(0, kinds)
        val plan = readMigration(archiveFixture("[]", "[]")).plan(old,
            BackupSelection(extras = setOf(Extra.REPLIES)), RestoreMode.REPLACE)
        app.applyBackup(plan, old)
        assertTrue(MyReplies.list(app).isEmpty())
        assertEquals(setOf(27L), RcmdRules.read(app.prefs).blockedUps)
        assertThrows(BackupError::class.java) { app.applyBackup(plan, old) }
    }

    @Test fun fontCanBeLoadedExportedRolledBackAndRemoved() {
        val bytes = triangleFont()
        val migration = readMigration(archiveFixture(font = bytes))
        val old = app.collectTransfer(0, kinds)
        val plan = migration.plan(old, BackupSelection(extras = setOf(Extra.FONT)), RestoreMode.REPLACE)
        assertThrows(BackupError::class.java) { app.applyBackup(plan, old) { error("interrupted") } }
        assertNull(app.library.readSlot(BackupSlot.FONT))
        assertNull(app.backupTypeface.value)
        app.applyBackup(plan, old)
        assertNotNull(app.backupTypeface.value)
        val actual = app.collectTransfer(0, setOf(Extra.FONT))
        assertArrayEquals(bytes, actual.extras.font!!.bytes)
        for (format in listOf(BackupFormat.NATIVE, BackupFormat.ARCHIVE)) {
            val encoded = exportBackup(actual, format)
            assertArrayEquals(bytes, readMigration(encoded).data.extras.font!!.bytes)
            if (format == BackupFormat.ARCHIVE) ZipInputStream(encoded.inputStream()).use { zip ->
                assertEquals("setting.json", zip.nextEntry.name)
                assertEquals("native/customFont", JSONObject(String(zip.readBytes())).getJSONObject("setting").get("appFont"))
            }
        }
        app.applyBackup(old.scopeOf(plan), plan)
        assertNull(app.library.readSlot(BackupSlot.FONT))
        assertNull(app.backupTypeface.value)
    }
}

open class DiskRecoveryApp : TestApp() {
    private val path get() = filesDir.resolve("library.db").path
    private var connection: androidx.sqlite.SQLiteConnection? = null
    private var current: Library? = null
    override val library: Library get() = current ?: reopen()

    fun reopen(): Library {
        connection?.close()
        connection = AndroidSQLiteDriver().open(path)
        return Library(requireNotNull(connection)).also { current = it }
    }

    override fun onTerminate() {
        connection?.close()
        super.onTerminate()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = DiskRecoveryApp::class)
class BackupRecoveryTest {
    private val app get() = RuntimeEnvironment.getApplication() as DiskRecoveryApp

    @Test fun diskJournalSurvivesInterruptedPreferenceWritesAndRepeatedRecovery() {
        app.prefs.edit().putInt("theme", 1).putString("refresh_token", "excluded").commit()
        app.library.put(Shelf.FAVORITE, Entry("before", "原有"))
        val patch: PreferencePatch = linkedMapOf(
            "settings" to mapOf("theme" to 2, "auto" to false),
            "danmaku_block" to mapOf("enabled" to true),
            "feedback_18" to mapOf(PREF_RCMD_BLOCKED_UPS to setOf("12\tnew"))
        )
        for (cut in 0..patch.size) {
            assertFalse(app.recoverRestore())
            app.prepareRestore(patch)
            assertFalse(String(app.library.readSlot(BackupSlot.UNDO)!!).contains("excluded"))
            app.writePreferences(patch.entries.take(cut).associate { it.toPair() })
            app.reopen()
            assertTrue(app.recoverRestore())
            app.reopen()
            assertFalse(app.recoverRestore())
            assertEquals(1, app.prefs.getInt("theme", -1))
            assertFalse(app.prefs.contains("auto"))
            assertFalse(app.getSharedPreferences("danmaku_block", 0).contains("enabled"))
            assertTrue(RcmdRules.blockedUps(app.feedbackPrefs(18)).isEmpty())
            assertEquals("excluded", app.prefs.getString("refresh_token", null))
            assertEquals("before", app.library.list(Shelf.FAVORITE).single().id)
        }
    }

    @Test fun failedSqlCommitKeepsUndoEvenWhenRemovalHadAlreadyRun() {
        app.library.put(Shelf.FAVORITE, Entry("kept", "收藏"))
        app.prefs.edit().putBoolean("dm", false).commit()
        assertFalse(app.recoverRestore())
        val patch = mapOf("settings" to mapOf("dm" to true))
        app.prepareRestore(patch)
        assertThrows(IllegalStateException::class.java) {
            app.library.backupTransaction {
                app.library.remove(Shelf.FAVORITE)
                app.writePreferences(patch)
                app.library.writeSlot(BackupSlot.UNDO, null)
                error("power lost just before commit")
            }
        }
        app.reopen()
        assertTrue(app.prefs.getBoolean("dm", false))
        assertEquals("kept", app.library.list(Shelf.FAVORITE).single().id)
        // Interruption during compensation, after writing the old value but before clearing UNDO.
        app.writePreferences(mapOf("settings" to mapOf("dm" to false)))
        app.reopen()
        assertTrue(app.recoverRestore())
        assertFalse(app.prefs.getBoolean("dm", true))
        assertFalse(app.recoverRestore())
    }

    @Test fun committedRowsAndPreferencesSurviveReopenWithoutStaleUndo() {
        val target = Backup(1, "phone", mapOf("settings" to mapOf("theme" to 2)),
            mapOf(Shelf.HISTORY to listOf(BackupItem(Entry("after", "完成"), 8800))))
        app.applyBackup(target)
        app.reopen()
        assertFalse(app.recoverRestore())
        assertEquals(2, app.prefs.getInt("theme", 0))
        assertEquals(8800L, app.library.progress(Shelf.HISTORY, "after"))
    }
}
