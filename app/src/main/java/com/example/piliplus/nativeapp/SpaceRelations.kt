package com.example.piliplus.nativeapp

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

private enum class Change(val title: String) {
    FOLLOW("关注这个用户"), UNFOLLOW("取消关注"), BLOCK("加入黑名单"), UNBLOCK("移除黑名单"), REMOVE_FAN("移除粉丝")
}

@Composable
internal fun SpaceRelationActions(active: Active, uid: Long, name: String, chat: () -> Unit) {
    if (uid <= 0 || active.profile.mid == uid) return
    val accounts = LocalApp.current.accounts
    var revision by remember { mutableIntStateOf(0) }
    Load(Triple(active, uid, revision), {
        accounts.scoped(active) {
            val data = signed("/x/relation", it, mapOf("fid" to uid))
            if (data.optInt("attribute", -1) !in listOf(0, 1, 2, 6, 128) || data.str("mid").toLongOrNull() != uid)
                throw AccountFailure("当前关系不支持在此修改")
            Triple(parseRelationState(data), data.optLong("mtime"), data.optInt("is_followed") == 1)
        }
    }) { (state, since, followsMe) ->
        val blocked = state.attribute == 128
        var ask by remember { mutableStateOf<Change?>(null) }
        var history by remember { mutableStateOf(false) }
        var groups by remember { mutableStateOf(false) }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!blocked) {
                FilterChip(state.following, { ask = if (state.following) Change.UNFOLLOW else Change.FOLLOW },
                    { Text(when {
                        state.special -> "特别关注"
                        state.attribute == 6 -> "互相关注"
                        state.attribute == 1 -> "悄悄关注"
                        state.following -> "已关注 · 在线"
                        else -> "在线关注"
                    }) })
                if (state.following) TextButton({ groups = true }) { Text("设置分组") }
                TextButton(chat) { Text("发私信") }
            }
            val action = if (blocked) Change.UNBLOCK else Change.BLOCK
            TextButton({ ask = action }) { Text(action.title) }
            if (state.following && since in 1..253402300799L)
                TextButton({ history = true }) { Text("关注时间") }
            if (!blocked && (state.attribute == 6 || followsMe))
                TextButton({ ask = Change.REMOVE_FAN }) { Text("移除粉丝") }
        }
        if (history) AlertDialog({ history = false }, title = { Text(name) }, text = {
            Text("关注时间 · " + java.text.DateFormat.getDateTimeInstance().format(java.util.Date(since * 1000)))
        }, confirmButton = { TextButton({ history = false }) { Text("关闭") } })
        if (groups) FollowGroupPanel(active, RelationUser(uid, name), { groups = false }) {
            groups = false
            revision++
        }
        ask?.let { action ->
            ConfirmWrite("${action.title}？", "$name · UID $uid", "确认", { ask = null }, {
                accounts.scoped(active) {
                    when (action) {
                        Change.FOLLOW, Change.UNFOLLOW -> follow(it, uid, action == Change.FOLLOW)
                        Change.BLOCK -> whisperApply(it, active.profile.webKey, uid, WhisperLinkChange.Block(true))
                        Change.UNBLOCK -> unblock(it, uid)
                        Change.REMOVE_FAN -> removeFan(it, uid)
                    }
                }
            }, { ask = null; revision++ })
        }
    }
}
