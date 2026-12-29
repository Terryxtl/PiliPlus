package com.example.piliplus.nativeapp

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class BackupSettingsWireTest {
    private val app get() = RuntimeEnvironment.getApplication() as TestApp

    @Test fun originalHiveNamesTypesAndEnumsReachTheirNativeReaders() {
        val bytes = """{"setting":{"alwaysExapndIntroPanel":true,"exapndIntroPanelH":true,"sliderOffset":50,
            "hideSearchBar":false,"hideTabBar":false,"smallCardWidth":245.0,"touchSlopH":11.0,"useSideBar":false,
            "strokeWidth":2.0,"replySortType":0,"subtitlePreferenceV2":3,"danmakuWeight":4,
            "enableShowLiveDanmaku":false,"continuePlayInBackground":true,"defaultAudioQa":30232,
            "preferCodecs":["DVH1","HEVC","AVC"],"webdavUsername":"excluded"},"video":{}}""".toByteArray()
        val liveStore = app.danmakuBlock
        val input = readMigration(bytes)
        val old = app.restorePreview(0, input.data)
        app.applyBackup(input.plan(old, BackupSelection(), RestoreMode.MERGE), old)
        assertTrue(AppSettings.expandIntro.read(app.prefs))
        assertTrue(AppSettings.expandWide.read(app.prefs))
        assertFalse(AppSettings.collapseBottom.read(app.prefs))
        assertFalse(AppSettings.collapseTop.read(app.prefs))
        assertTrue(app.prefs.getBoolean("backgroundPlayback", false))
        assertEquals(30232, app.prefs.getInt("preferredAudioQuality", 0))
        assertEquals("HEVC", app.prefs.getString("preferredVideoCodec", null))
        assertFalse(AppSettings.liveOverlay.read(app.prefs))
        assertEquals(2, AppSettings.rail.read(app.prefs))
        assertEquals(1, AppSettings.sort.read(app.prefs))
        assertEquals(3, AppSettings.subtitles.read(app.prefs))
        assertEquals(50, AppSettings.seekSeconds.read(app.prefs))
        assertEquals(245, AppSettings.width.read(app.prefs))
        assertEquals(11, AppSettings.horizontalSlop.read(app.prefs))
        assertEquals(2f, AppSettings.dmStroke.read(app.prefs))
        assertEquals(4, app.getSharedPreferences("danmaku_block", 0).getInt("minimum", -1))
        val exported = exportBackup(app.collectBackup(), BackupFormat.SETTINGS)
        val box = JSONObject(String(exported)).getJSONObject("setting")
        assertTrue(box.get("smallCardWidth") is Double)
        assertTrue(box.get("strokeWidth") is Double)
        assertEquals(0, box.get("replySortType"))
        assertEquals(false, box.get("useSideBar"))
        assertFalse(String(exported).contains("excluded"))
        assertEquals(input.data, readMigration(exported).data)
        assertEquals(4, liveStore.state.value.options.minimum)
        val plan = input.plan(old, BackupSelection(), RestoreMode.MERGE)
        app.applyBackup(old.scopeOf(plan), plan)
        assertEquals(0, liveStore.state.value.options.minimum)
    }

    @Test fun playerChoicesRoundTripAndUnknownModesPreserveLocalValues() {
        val settings = JSONObject("""{"enableSlideFS":false,"fullScreenGestureReverse":true,"useRelativeSlide":true,
            "enableLongShowControl":true,"pipNoDanmaku":true,"fullScreenMode":5,"btmProgressBehavior":3,
            "enableDragSubtitle":true,"tempPlayerConf":true,"enableVerticalExpand":true,"keyboardControl":false,
            "showFsScreenshotBtn":false,"showBatteryLevel":false,"defaultAudioQa":30255}""")
        fun incoming() = migrateUpstream(JSONObject().put("setting", settings).put("video", JSONObject()))
        val first = incoming()
        val before = app.restorePreview(0, first.data)
        app.applyBackup(first.plan(before, BackupSelection(), RestoreMode.MERGE), before)
        val box = JSONObject(String(exportBackup(app.collectBackup(), BackupFormat.SETTINGS))).getJSONObject("setting")
        for (key in settings.keys()) assertEquals(key, settings.get(key), box.get(key))
        assertEquals(5, AppSettings.orientation.read(app.prefs))
        assertEquals(3, AppSettings.bottomProgress.read(app.prefs))
        assertTrue(AppSettings.temporaryPlayer.read(app.prefs))
        assertFalse(AppSettings.screenshot.read(app.prefs))
        settings.put("fullScreenMode", 6).put("btmProgressBehavior", 4).put("keyboardControl", true)
        val updated = incoming()
        val current = app.restorePreview(0, updated.data)
        app.applyBackup(updated.plan(current, BackupSelection(), RestoreMode.REPLACE), current)
        assertEquals(5, AppSettings.orientation.read(app.prefs))
        assertEquals(3, AppSettings.bottomProgress.read(app.prefs))
        assertTrue(AppSettings.playbackKeys.read(app.prefs))
    }

    @Test fun nestedCommentOrderKeepsItsOwnWireMeaning() {
        val incoming = readMigration("""{"setting":{"replySortType":1,"reply2SortType":1,
            "foldDepth":3,"filterIntro":true},"video":{}}""".toByteArray())
        val old = app.restorePreview(0, incoming.data)
        app.applyBackup(incoming.plan(old, BackupSelection(), RestoreMode.MERGE), old)
        assertEquals(0, AppSettings.sort.read(app.prefs))
        assertEquals(1, AppSettings.threadSort.read(app.prefs))
        val comments = CommentPreferences(app.prefs.all, "合成简介")
        assertEquals(ReplySort.HOT, comments.threadOrder)
        assertEquals(3, comments.foldDepth)
        assertTrue(AppSettings.filterIntro.read(app.prefs))
        val output = JSONObject(String(exportBackup(app.collectBackup(), BackupFormat.SETTINGS))).getJSONObject("setting")
        assertEquals(1, output.getInt("replySortType"))
        assertEquals(1, output.getInt("reply2SortType"))
        assertEquals(3, output.getInt("foldDepth"))
        assertTrue(output.getBoolean("filterIntro"))
    }

    @Test fun transferOnlyKnownSponsorPreferencesEvenWhenNamesContainAccess() {
        app.sponsorBlock.setAction(SegmentCategory.EXCLUSIVE_ACCESS, SkipAction.PROMPT)
        app.getSharedPreferences("sponsor_block", 0).edit().putString("action.unknown", "excluded").commit()
        val bytes = exportBackup(app.collectBackup(), BackupFormat.NATIVE)
        assertFalse(String(bytes).contains("excluded"))
        assertEquals("PROMPT", readMigration(bytes).data.prefs["sponsor_block"]?.get("action.exclusive_access"))
    }

    @Test fun legacyFlagsCannotBeShadowedByNewerLocalKeysOnMerge() {
        app.prefs.edit().putInt(SOURCE_PREF, 2).putString("videoPlayOrder", "SINGLE")
            .putString("cachePlayOrder", "PAUSE").commit()
        val data = """{"format":"piliplus-native-backup","version":1,"prefs":{"settings":{
            "appRcmd":{"t":"b","v":true},"videoListCycle":{"t":"b","v":true}}},"library":{}}"""
        val migration = readMigration(data.toByteArray())
        val before = app.restorePreview(0, migration.data)
        val merged = migration.plan(before, BackupSelection(), RestoreMode.MERGE)
        app.applyBackup(merged, before)
        assertEquals(RecommendSource.APP, RecommendSource.read(app.prefs))
        assertEquals("CYCLE", AppSettings.videoOrder.read(app.prefs))
        assertEquals("PAUSE", AppSettings.localOrder.read(app.prefs))
        app.applyBackup(before.scopeOf(merged), merged)
        assertEquals(RecommendSource.DESKTOP, RecommendSource.read(app.prefs))
        assertEquals("SINGLE", AppSettings.videoOrder.read(app.prefs))
    }

    @Test fun incompatibleOptionsCannotEraseLocalValuesDuringReplace() {
        app.prefs.edit().putInt("replySortType", 1).putInt("smallCardWidth", 260).putInt("retryCount", 3).commit()
        val input = readMigration("""{"setting":{"replySortType":2,"smallCardWidth":240.5,"retryCount":30,
            "enableSearchRcmd":false},"video":{}}""".toByteArray())
        val old = app.restorePreview(0, input.data)
        assertTrue(input.notices.any { "保留原值" in it })
        app.applyBackup(input.plan(old, BackupSelection(), RestoreMode.REPLACE), old)
        assertEquals(1, AppSettings.sort.read(app.prefs))
        assertEquals(260, AppSettings.width.read(app.prefs))
        assertEquals(3, AppSettings.retry.read(app.prefs))
        assertFalse(AppSettings.discovery.read(app.prefs))
    }
}
