package com.example.piliplus.nativeapp

import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.test.StandardTestDispatcher
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

private fun Request.payload(): ImFields {
    val buffer = Buffer().also { body!!.writeTo(it) }
    check(buffer.readByte().toInt() == 0 && buffer.readInt().toLong() == buffer.size)
    return ImFields(buffer.readByteArray())
}

private fun sampleTrack(id: Long, video: Boolean = false): ByteArray {
    val item = ImProto().number(1, if (video) 1 else 3).number(3, id)
    val row = ImProto().data(1, item.bytes()).number(8, 1)
        .data(2, ImProto().number(1, id).string(2, "条目$id").number(5, 60).bytes())
        .data(4, ImProto().number(1, 55).string(2, "合成作者").bytes()).data(5, byteArrayOf())
    if (video) for (part in 1L..2L) row.data(3, ImProto().number(1, id).number(2, 18 + part)
        .string(3, "分段$part").number(4, 30).number(5, part).bytes())
    return row.bytes()
}

private fun sampleStream(target: ListenTo, broken: Boolean = false): ByteArray {
    val segments = ImProto()
    for (n in listOf(2L, 1L)) {
        val host = if (broken && n == 2L) "invalid.example" else "fixture.bilivideo.com"
        segments.data(1, ImProto().number(1, n).number(2, 3000)
            .string(6, "https://$host/" + if (n == 1L) "30216.m4a" else "30280.m4a").bytes())
    }
    val info = ImProto().data(4, segments.bytes())
    return ImProto().data(1, target.item()).number(2, 1)
        .data(4, ImProto().number(1, target.part).data(2, info.bytes()).bytes()).bytes()
}

private class ListenerVault : MemoryVault(), PurposeVault {
    // UID 42 has been explicitly selected for video in both profiles.
    override fun assignments(main: Long) = mapOf(Purpose.VIDEO to 42L)
    override fun selectMode(main: Long, quick: Boolean) {
        check(main == 0L && !quick)
        stored = null
    }
    override fun assign(main: Long, purpose: Purpose, target: Long) = error("Unexpected reassignment")
    override fun replace(session: Session) = error("Unexpected rotation")
}

class WaveMessagesApp : TestApp() {
    val calls = CopyOnWriteArrayList<Request>()
    val streams = CopyOnWriteArrayList<Pair<Stream, Entry?>>()
    @Volatile var folded = false
    @Volatile var activePlayer: ExoPlayer? = null
    fun all(name: String) = calls.filter { it.url.encodedPath.endsWith("/$name") }
    private val vault = ListenerVault().apply {
        stored = Session(42, "fixture", "mock-csrf", accessKey = "mock-listener-key", expires = Long.MAX_VALUE)
    }
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        calls.add(request)
        val name = request.url.encodedPath.substringAfterLast('/')
        val response = Response.Builder().request(request).message("mock").code(200).protocol(Protocol.HTTP_2)
        if (request.url.host == "app.bilibili.com") {
            val req = request.payload()
            val answer = when (name) {
                "MyGroupUnread" -> ImProto().number(1, 3).bytes()
                "GroupAssisMsg" -> {
                    val first = req.number(1) == 0L
                    val msg = ImProto().number(2, 2).number(3, 78).number(5, if (first) 207 else 212)
                        .number(7, if (first) 90 else 88)
                    ImProto().data(1, msg.bytes()).number(2, if (first) 1 else 0).number(3, 90).bytes()
                }
                "GetImSettings" -> {
                    val toggle = ImProto().number(1, if (folded) 1 else 0).string(2, "合成折叠")
                    val setting = ImProto().data(1, toggle.bytes())
                    ImProto().data(2, ImProto().number(1, 8).data(2, setting.bytes()).bytes()).bytes()
                }
                "SetImSettings" -> {
                    folded = req.child(1)?.child(2)?.child(1)?.number(1) == 1L
                    byteArrayOf()
                }
                "Playlist" -> {
                    val page = ImProto()
                    when (req.child(8)?.string(2)) {
                        "before" -> page.data(4, sampleTrack(6)).number(2, 1)
                        "after" -> page.data(4, sampleTrack(8)).number(3, 1)
                        else -> {
                            val video = req.child(3)?.number(1) == 1L
                            page.data(4, sampleTrack(req.child(3)!!.number(3), video))
                            if (!video) page.data(7, ImProto().string(1, "after").string(2, "before").bytes())
                        }
                    }
                    page.bytes()
                }
                "PlayURL" -> {
                    val item = req.child(1)!!
                    val id = item.number(3)
                    val cid = item.all(4).single().single().toLong()
                    sampleStream(ListenTo(if (item.number(1) == 1L) 5 else 3, id, id, cid))
                }
                else -> error("Unexpected RPC $name")
            }
            response.header("grpc-status", "0").body(Buffer().writeByte(0).writeInt(answer.size).write(answer)
                .readByteArray().toResponseBody())
        } else {
            val json = when (name) {
                "nav" -> J2_NAV
                "playurl" -> """{"code":0,"data":${STREAM.replace("example.org","fixture.bilivideo.com")}}"""
                "unread" -> """{"code":0,"data":{"reply":0,"at":0,"like":0,"sys_msg":2}}"""
                "single_unread" -> """{"code":0,"data":{"follow_unread":1}}"""
                "get_sessions" -> """{"code":0,"data":{"session_list":[{"session_type":2,"talker_id":77,"group_name":"模拟应援团","is_dnd":1}]}}"""
                "my_groups" -> """{"code":0,"data":{"list":[{"group_id":78,"owner_uid":42,"group_notice":"另一个群"},
                    {"group_id":77,"owner_uid":55,"group_notice":"群公告正文","room_id":666}]}}"""
                "user_infos" -> """{"code":0,"data":[{"mid":55,"name":"发言甲"},{"mid":66,"name":"发言乙"}]}"""
                "fetch_session_msgs" -> if (request.url.queryParameter("end_seqno") == null)
                    """{"code":0,"data":{"has_more":1,"messages":[{"receiver_type":2,"sender_uid":55,"receiver_id":77,
                        "msg_type":16,"msg_seqno":21,"content":{"main_title":"消息合集","sub_cards":[
                        {"jump_url":"bilibili://audio/au7","field1":"试听合成音频"}]}}]}}"""
                    else """{"code":0,"data":{"messages":[{"receiver_type":2,"sender_uid":66,"receiver_id":77,
                        "msg_type":1,"msg_seqno":19,"content":{"content":"旧记录"}}]}}"""
                else -> """{"code":0,"data":{}}"""
            }
            response.body(json.toResponseBody())
        }
        response.build()
    }.build()
    override val accounts = Accounts(AccountApi(client), vault)
    override val api = Bili { url ->
        when {
            "/nav" in url -> J2_NAV
            "/view?" in url -> """{"code":0,"data":${VIDEO.replace("BV17x411w7KC", dynamicAvToBv(17)!!)}}"""
            "/song/info?" in url -> """{"code":0,"data":{"id":7,"uid":55,"title":"合成音频","duration":60}}"""
            "/web/url?" in url -> """{"code":0,"data":{"sid":7,"cdns":["https://fixture.bilivideo.com/30216.m4a"]}}"""
            "/song/upper?" in url -> """{"code":0,"data":{"data":[]}}"""
            else -> """{"code":-352}"""
        }.toByteArray()
    }
    override fun onCreate() {
        super.onCreate()
        prefs.edit().putBoolean("auto", false).putBoolean("dm", false).apply()
    }
    override fun createPlayer() = TestExoPlayerBuilder(this).setClock(androidx.media3.common.util.Clock.DEFAULT)
        .build().also { activePlayer = it }
    override fun sourceFor(stream: Stream, item: Entry?) = mapMedia(stream).source(this, item).also {
        streams.add(stream to item)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = WaveMessagesApp::class, qualifiers = "w411dp-h940dp")
class WaveThreeMessagesTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule val rule = createAndroidComposeRule<MainActivity>(effectContext = StandardTestDispatcher())
    private val app get() = rule.activity.application as WaveMessagesApp
    private fun see(title: String): SemanticsNodeInteraction {
        try { rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: ComposeTimeoutException) { throw AssertionError("Missing $title " + rule.onRoot().printToString(), e) }
        return rule.onAllNodesWithText(title).onFirst()
    }
    private fun tap(label: String) {
        val row = see(label)
        if (!row.isDisplayed() && hasAnyAncestor(hasScrollAction()).matches(row.fetchSemanticsNode())) row.performScrollTo()
        row.assertIsDisplayed().performClick()
    }
    private fun inbox() {
        see("3")
        rule.onNodeWithContentDescription("消息中心").performClick()
        see("系统通知 · 2")
        rule.onNodeWithContentDescription("消息设置").performClick()
    }
    private fun ready(route: String) {
        rule.waitUntil(UI_WAIT) {
            shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
            rule.waitForIdle()
            app.activePlayer?.playerError?.let { throw it }
            app.streams.lastOrNull()?.second?.id == route && app.activePlayer?.playbackState == Player.STATE_READY
        }
    }

    @Test fun settingsFromInboxRequireConfirmationAndReadBack() {
        inbox()
        tap("群消息设置")
        tap("合成折叠")
        tap("取消")
        assertTrue(app.all("SetImSettings").isEmpty())
        tap("合成折叠")
        tap("确定")
        rule.waitUntil(UI_WAIT) { rule.waitForIdle(); app.all("GetImSettings").size == 2 }
        see("合成折叠")
        assertTrue(app.folded)
        val write = app.all("SetImSettings").single()
        assertNull(write.header("Cookie"))
        assertEquals(6L, app.all("GetImSettings").first().payload().number(1))
        assertEquals(8L, write.payload().child(1)!!.number(1))
        assertEquals("identify_v1 mock-listener-key", write.header("Authorization"))
    }

    @Test fun groupDirectoryOlderMessagesAndCardLeadToListenerAndBothCursors() {
        inbox()
        tap("应援团消息")
        tap("模拟应援团")
        see("消息合集")
        rule.onNodeWithContentDescription("查看群聊发言人").performClick()
        see("群公告正文")
        see("发言甲")
        rule.onAllNodesWithText("另一个群").assertCountEquals(0)
        tap("从更早的记录查找")
        see("发言乙")
        tap("关闭")
        assertEquals("21", app.all("fetch_session_msgs").last().url.queryParameter("end_seqno"))
        assertEquals(1, app.all("update_ack").size)
        tap("试听合成音频")
        see("合成音频")
        tap("在线列表")
        ready("audio:listener:3:7:7:7")
        assertEquals(listOf(3000L, 3000L), app.streams.last().first.lengths)
        tap("加载上一页")
        see("条目6")
        tap("加载更多")
        see("条目8")
        assertEquals(listOf("before","after"), app.all("Playlist").mapNotNull {
            it.payload().child(8)?.string(2)?.takeIf(String::isNotEmpty)
        })
        assertEquals(1, app.all("PlayURL").size)
        val route = "audio:listener:3:7:7:7"
        rule.runOnIdle {
            app.activePlayer!!.seekTo(350L)
            rule.activity.onBackPressedDispatcher.onBackPressed()
        }
        see("合成音频")
        rule.waitUntil(UI_WAIT) { app.library.progress(Shelf.HISTORY, route, 42) == 350L }
        assertNull(app.library.progress(Shelf.HISTORY, route, 84))
        tap("在线列表")
        ready(route)
        rule.runOnIdle { assertEquals(350L, app.activePlayer!!.currentPosition) }
        assertTrue(app.all("send_msg").isEmpty())
    }

    @Test fun videoHandoffKeepsPartAndUsesNextCid() {
        see("3")
        rule.runOnIdle {
            InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(rule.activity,
                Intent(Intent.ACTION_VIEW, Uri.parse("https://www.bilibili.com/video/" + dynamicAvToBv(17)!!)))
        }
        tap("听视频列表")
        ready("audio:listener:5:17:17:19")
        see("条目17 · P1 分段1")
        tap("下一首")
        see("条目17 · P2 分段2")
        rule.waitUntil(UI_WAIT) { rule.waitForIdle(); app.all("PlayURL").size == 2 }
        assertEquals(listOf(19, 20), app.all("PlayURL").map { it.payload().child(1)!!.all(4).single().single().toInt() })
        assertTrue(app.all("PlayURL").all { it.header("Cookie") == null })
    }

    @Test fun guestMainUsesOnlyItsExplicitVideoGrantForListener() {
        see("3")
        val accounts = app.accounts
        assertTrue(accounts.switchMode(accounts.ticket(), 0L, false))
        val guest = accounts.state.value as Identity.Guest
        assertNull(guest.forUse(Purpose.HISTORY))
        assertEquals(42L, guest.forUse(Purpose.VIDEO)?.profile?.mid)
        rule.runOnIdle {
            InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(rule.activity,
                Intent(Intent.ACTION_VIEW, Uri.parse("https://www.bilibili.com/video/" + dynamicAvToBv(17)!!)))
        }
        tap("听视频列表")
        ready("audio:listener:5:17:17:19")
        for (name in listOf("Playlist", "PlayURL")) {
            val rpc = app.all(name).single()
            assertEquals("identify_v1 mock-listener-key", rpc.header("Authorization"))
            assertNull(rpc.header("Cookie"))
        }
        assertSame(guest, accounts.state.value)
        rule.onNodeWithText("在线列表").assertDoesNotExist()
    }

    @Test fun assistantUsesSeparateFeedAndShowsOnlyOwnedGroups() {
        inbox()
        tap("应援团助手")
        see("群消息未读 · 3")
        see("已任命群管理员")
        tap("加载更多")
        see("收到入群申请")
        assertEquals(listOf(0L,90L), app.all("GroupAssisMsg").map { it.payload().number(1) })
        tap("我是群主")
        see("另一个群")
        rule.onAllNodesWithText("群公告正文").assertCountEquals(0)
        assertTrue(app.all("update_ack").isEmpty())
    }

    @Test fun roleEventsCannotGrantPermissionsOrBeRecalled() {
        val result = parseWhisperChat(JSONObject("""{"messages":[
            {"msg_seqno":5,"receiver_type":2,"receiver_id":77,"sender_uid":42,"msg_key":"888","msg_type":207},
            {"msg_seqno":4,"receiver_type":2,"receiver_id":78,"sender_uid":42,"msg_type":204},
            {"msg_seqno":3,"receiver_type":2,"receiver_id":77,"msg_type":107}]}"""),42,77,true)
        assertEquals(listOf("已任命群管理员","群成员角色已变更"), result.rows.map { it.text })
        assertTrue(result.rows.all { it.notice && !it.canRecall })
    }

    @Test fun staleRenameAndMismatchedRelationNeverWrite() {
        val portal = FakePortal()
        val session = Session(42, "mock", "csrf", accessKey = "app-synthetic", expires = Long.MAX_VALUE)
        portal.onCall = { """{"code":0,"data":{"mid":42,"uname":"原昵称","coins":8,"nick_free":0,"attribute":2}}""" }
        assertThrows(AccountFailure::class.java) {
            portal.accounts.api.updateProfileField(session, MyAccount(42,"原昵称", nickFree = true), SpaceField.NAME,"新昵称")
        }
        assertThrows(AccountFailure::class.java) { portal.accounts.api.relationState(session, 7) }
        assertTrue(portal.calls.none { it.method == "POST" })
    }

    @Test fun wrongPartUnsafeMediaAndInvalidLinksFailClosed() {
        val target = ListenTo(5, 17, 17, 19)
        assertThrows(IOException::class.java) { target.parseStream(ImFields(sampleStream(target, true)), 0) }
        assertThrows(IOException::class.java) { target.copy(part = 20).parseStream(ImFields(sampleStream(target)), 0) }
        assertThrows(IllegalArgumentException::class.java) { GroupSetting(16, "x", "", switch = false).request(1) }
        assertNull(whisperRoute("javascript:alert(1)"))
        assertNull(whisperRoute("https://name@www.bilibili.com/"))
        assertEquals("short:https://b23.tv/abc", whisperRoute("b23.tv/abc"))
        val gallery = JSONObject("""{"rid":7,"image_urls":["//i0.hdslb.com/a","https://invalid.example/a","//i1.hdslb.com/b"]}""").whisperCard(12)!!
        assertEquals(2, gallery.gallery.size)
    }
}
