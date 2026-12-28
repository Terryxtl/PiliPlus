package com.example.piliplus.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp

private fun dmContext(id: Long) = mapOf<String, Any>(
    "dmid" to id, "polaris_app_id" to 100, "polaris_platform" to 5,
    "spmid" to "333.788.0.0", "from_spmid" to "333.788.0.0",
    "statistics" to """{"appId":100,"platform":5,"abtest":"","version":""}"""
)

internal fun AccountApi.likeBullet(session: Session, cid: Long, id: Long, like: Boolean) {
    require(cid > 0 && id > 0)
    signed("/x/v2/dm/thumbup/add", session, form = dmContext(id) +
        mapOf("oid" to cid, "platform" to "web_player", "op" to if (like) 1 else 2))
}

private val reasons = mapOf(1 to "违法违禁", 2 to "色情低俗", 3 to "赌博诈骗", 4 to "人身攻击",
    5 to "侵犯隐私", 6 to "垃圾广告", 7 to "引战", 8 to "剧透", 9 to "恶意刷屏",
    10 to "视频无关", 12 to "青少年不良信息", 13 to "违法信息外链", 11 to "其它")

internal fun AccountApi.reportBullet(session: Session, cid: Long, id: Long, reason: Int, content: String) {
    require(cid > 0 && id > 0 && reason in reasons && content.length <= 200)
    val form = dmContext(id).toMutableMap()
    form.putAll(mapOf("cid" to cid, "originCid" to cid, "reason" to reason, "block" to false))
    if (reason == 11) {
        require(content.isNotBlank())
        form["content"] = content.trim()
    }
    val data = signed("/x/dm/report/add", session, form = form)
    if (data.optInt("block") < 0) throw AccountFailure("服务未受理该举报")
}

@Composable
internal fun BulletActions(cid: Long, bullet: Bullet, active: Active?, liked: Boolean,
                           onLiked: (Boolean) -> Unit, close: () -> Unit) {
    val app = LocalApp.current
    val clipboard = LocalClipboardManager.current
    var like by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf(false) }
    var reason by remember { mutableIntStateOf(0) }
    var details by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    val signed = active != null && bullet.id > 0
    val likeLabel = if (liked) "取消点赞" else "点赞"
    val validHash = bullet.user.matches(Regex("[0-9a-fA-F]{1,8}"))
    if (active != null && like) {
        ConfirmWrite("${likeLabel}？", bullet.message, "确认$likeLabel", { like = false }, {
            app.accounts.scoped(active) { likeBullet(it, cid, bullet.id, !liked) }
        }) {
            onLiked(!liked)
            like = false
            app.note("${likeLabel}成功")
        }
    } else if (active != null && confirm) {
        ConfirmWrite("确认举报弹幕？", "${reasons[reason]} · ${bullet.message}", "确认举报", { confirm = false }, {
            app.accounts.scoped(active) { reportBullet(it, cid, bullet.id, reason, details) }
        }) { app.note("举报已提交"); close() }
    } else if (report) {
        AlertDialog({ report = false }, title = { Text("举报原因") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                reasons.forEach { (id, label) ->
                    FilterChip(reason == id, { reason = id }, { Text(label) })
                }
                if (reason == 11) OutlinedTextField(details, { details = it.take(200) }, label = { Text("请说明原因") })
            }
        }, confirmButton = {
            TextButton({ confirm = true }, enabled = reason > 0 && (reason != 11 || details.isNotBlank())) { Text("下一步") }
        }, dismissButton = { TextButton({ report = false }) { Text("取消") } })
    } else AlertDialog(close, title = { Text("弹幕 · ${danmakuTime(bullet.ms)}") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(bullet.message)
            Row {
                TextButton({ like = true }, enabled = signed) { Text("$likeLabel ${bullet.likes + if (liked) 1 else 0}") }
                TextButton({ report = true }, enabled = signed) { Text("举报弹幕") }
                TextButton({ clipboard.setText(AnnotatedString(bullet.message)); close() }) { Text("复制") }
            }
            if (active == null) Text("登录后可点赞和举报")
            else if (bullet.id <= 0) Text("该弹幕暂无编号")
            TextButton({
                val message = app.danmakuBlock.add(BlockKind.USER, bullet.user)
                app.note(message ?: if (app.danmakuBlock.state.value.enabled) "已在本机屏蔽" else "已添加，请启用屏蔽")
                close()
            }, enabled = validHash) { Text("本机屏蔽发送者") }
        }
    }, confirmButton = { TextButton(close) { Text("关闭") } })
}
