package com.example.piliplus.nativeapp

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import android.content.Intent
import android.content.ComponentName
import android.net.Uri
import androidx.compose.ui.unit.dp

internal data class RoomMedals(val shown: RoomBadge?, val wearing: RoomBadge?, val room: RoomBadge?)

internal fun AccountApi.roomMedals(session: Session, anchor: Long): RoomMedals {
    require(anchor > 0)
    val data = signed("/xlive/app-ucenter/v1/fansMedal/user_medal_info", session,
        mapOf("uid" to session.mid, "up_uid" to anchor), host = LIVE_CHAT_HOST)
    return RoomMedals(data.obj("curr_show").badge(), data.obj("curr_weared_v2").badge(),
        data.obj("lookup_v2").badge()?.takeIf { it.anchor == anchor && it.id > 0 })
}

internal fun officialRoomLink(room: Long, anchor: Long, fans: Boolean): String {
    require(room > 0)
    if (!fans) return "https://live.bilibili.com/$room"
    require(anchor > 0)
    return "https://live.bilibili.com/p/html/live-app-fanspanel/index.html?" +
        "roomId=$room&anchorId=$anchor&room_id=$room&anchor_id=$anchor"
}

@Composable
internal fun RoomInteractions(room: Room, feed: LiveFeed, open: Open) {
    val app = LocalApp.current
    val active = signedIn()
    var panel by remember(room.id, active) { mutableStateOf(false) }
    var launchFans by remember(room.id, active) { mutableStateOf<Boolean?>(null) }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        if (room.uid > 0) TextButton({ panel = true }) { Text("粉丝勋章") }
        TextButton({ launchFans = false }) { Text("送礼与醒目留言") }
        liveViewer()?.let { if (room.uid > 0) RoomLike(it, room) }
    }
    val fans = launchFans
    if (fans != null) {
        AlertDialog({ launchFans = null }, title = { Text(if (fans) "打开官方粉丝团？" else "前往官方直播间？") },
            text = { Text("将打开 live.bilibili.com 的房间 #${room.id}。请在官方页面登录并核对主播和金额。此操作不会送礼、充值或付款。") },
            confirmButton = {
                TextButton({
                    launchFans = null
                    runCatching {
                        val target = Intent(Intent.ACTION_VIEW, Uri.parse(officialRoomLink(room.id, room.uid, fans)))
                        app.startActivity(Intent.createChooser(target, "选择浏览器或官方应用")
                            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(app, MainActivity::class.java)))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                        .onFailure { app.note("无法打开官方页面，请检查浏览器") }
                }) { Text("打开官方页面") }
            }, dismissButton = { TextButton({ launchFans = null }) { Text("取消") } })
    } else if (panel) {
        AlertDialog({ panel = false }, title = { Text("直播勋章") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (active == null) TextButton({ panel = false; open("login") }) { Text("登录后查看勋章") }
                else {
                    RoomMedalActions(room.uid, active, feed)
                    TextButton({ panel = false; open("fansMedals") }) { Text("管理全部勋章") }
                }
                TextButton({ panel = false; launchFans = true }) { Text("官方粉丝团") }
            }
        }, confirmButton = { TextButton({ panel = false }) { Text("关闭") } })
    }
}

@Composable
private fun RoomMedalActions(anchor: Long, active: Active, feed: LiveFeed) {
    val app = LocalApp.current
    val sameViewer = liveViewer() === active
    var revision by remember { mutableIntStateOf(0) }
    Load(Triple(active, anchor, revision), { app.accounts.scoped(active) { roomMedals(it, anchor) } }) { medals ->
        fun latest(value: RoomBadge?): RoomBadge? = value?.let { old ->
            feed.medalUpdate?.takeIf { sameViewer && it.anchor == old.anchor && it.id == old.id } ?: old
        }
        val current = latest(medals.wearing)
        val shown = latest(medals.shown) ?: current
        val local = latest(medals.room)
        var wear by remember { mutableStateOf<Boolean?>(null) }
        if (shown != null) {
            Text("当前展示")
            RoomBadgeLabel(shown)
        } else Text("未佩戴勋章")
        if (current != null) TextButton({ wear = false }) { Text("摘下勋章") }
        if (local != null && current?.id != local.id) {
            Text("本房间勋章")
            RoomBadgeLabel(local)
            TextButton({ wear = true }) { Text("佩戴本房勋章") }
        } else if (local == null) Text("暂无可佩戴的本房勋章")
        TextButton({ revision++ }) { Text("刷新勋章") }
        wear?.let { puttingOn ->
            val target = if (puttingOn) local else current
            if (target != null) {
                val verb = if (puttingOn) "佩戴" else "摘下"
                ConfirmWrite("${verb}勋章？", "${target.name} · 等级 ${target.level}", "确认$verb",
                    { wear = null }, {
                        app.accounts.scoped(active) { if (puttingOn) wearMedal(it, target.id) else takeOffMedal(it) }
                    }) { wear = null; feed.medalUpdate = null; revision++ }
            }
        }
    }
}

internal fun AccountApi.reportSuper(session: Session, room: Long, card: LiveSuper, reason: Int) {
    require(room > 0 && card.id > 0 && card.uid > 0 && card.ts > 0 && card.token.isNotBlank())
    val label = liveReasons.getValue(reason)
    signed("/av/v1/SuperChat/report", session, host = LIVE_CHAT_HOST, form = mapOf(
        "id" to card.id, "roomid" to room, "uid" to card.uid, "msg" to card.message, "reason" to label,
        "ts" to card.ts, "sign" to "", "reason_id" to label, "token" to card.token, "id_str" to card.id.toString(),
        "csrf_token" to session.csrf, "visit_id" to ""))
}

@Composable
internal fun SuperReport(room: Long, card: LiveSuper) {
    val app = LocalApp.current
    val active = signedIn() ?: return
    if (liveViewer() !== active || card.ts <= 0 || card.token.isBlank()) return
    var reason by remember(active, card) { mutableIntStateOf(-2) }
    TextButton({ reason = -1 }) { Text("举报醒目留言") }
    if (reason == -1) AlertDialog({ reason = -2 }, title = { Text("举报原因") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            liveReasons.forEach { (id, name) -> TextButton({ reason = id }) { Text(name) } }
        }
    }, confirmButton = { TextButton({ reason = -2 }) { Text("取消") } })
    if (reason >= 0) {
        val chosen = reason
        ConfirmWrite("举报醒目留言？", "${liveReasons[chosen]} · ${card.message}", "确认举报", { reason = -1 }, {
            app.accounts.scoped(active) { reportSuper(it, room, card, chosen) }
        }) { reason = -2; app.note("举报已提交") }
    }
}

internal fun AccountApi.likeLiveRoom(session: Session, room: Room, key: String, count: Int) {
    require(room.id > 0 && room.uid > 0 && count in 1..99)
    if (key.length < 59) throw AccountFailure("缺少直播点赞授权参数，请刷新账号")
    val params = mapOf("click_time" to count, "room_id" to room.id, "uid" to session.mid,
        "anchor_id" to room.uid, "web_location" to "444.8", "csrf" to session.csrf)
    val form = signedQuery(params, key, System.currentTimeMillis() / 1000).split('&').associate {
        it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8")
    } - "csrf"
    signedRoot("/xlive/app-ucenter/v1/like_info_v3/like/likeReportV3", session, host = LIVE_CHAT_HOST, form = form)
}

@Composable
private fun RoomLike(active: Active, room: Room) {
    val app = LocalApp.current
    var count by remember(active, room.id) { mutableIntStateOf(0) }
    var confirm by remember(active, room.id) { mutableStateOf(false) }
    TextButton({ count++ }, enabled = count < 99) {
        Text(if (count == 0) "直播点赞" else "点赞 ×$count")
    }
    if (count > 0) {
        TextButton({ confirm = true }) { Text("提交点赞") }
        TextButton({ count = 0 }) { Text("清空点赞") }
    }
    if (confirm) {
        val total = count
        ConfirmWrite("向主播点赞？", "${room.title} · $total 次 · UID ${active.profile.mid}", "确认点赞", { confirm = false }, {
            app.accounts.scopedFor(active, Purpose.HISTORY) { likeLiveRoom(it, room, active.profile.webKey, total) }
        }) { confirm = false; count = 0; app.note("点赞成功") }
    }
}
