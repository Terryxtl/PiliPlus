package com.example.piliplus.nativeapp

import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun AccountApi.seasonFollowed(session: Session, id: Long): Boolean {
    require(id > 0)
    val result = signedRoot("/pgc/view/web/season/user/status", session, mapOf("season_id" to id)).obj("result")
    return when (result.optInt("follow", -1)) {
        1 -> true
        0 -> false
        else -> throw AccountFailure("服务未返回追番状态")
    }
}

internal fun AccountApi.setSeasonFollow(session: Session, id: Long, follow: Boolean) {
    require(id > 0)
    val path = if (follow) "/pgc/web/follow/add" else "/pgc/web/follow/del"
    signedRoot(path, session, form = mapOf("season_id" to id))
}

@Composable
internal fun SeasonFollow(account: Active, id: Long) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    Load(id to account, { app.accounts.scoped(account) { seasonFollowed(it, id) } }) { initial ->
        var following by remember { mutableStateOf(initial) }
        var busy by remember { mutableStateOf(false) }
        var confirm by remember { mutableStateOf(false) }
        fun change(target: Boolean) {
            if (busy) return
            busy = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { app.accounts.scoped(account) { setSeasonFollow(it, id, target) } }
                    following = target
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    app.note(e.readable())
                } finally { busy = false }
            }
        }
        TextButton({ if (following) confirm = true else change(true) }, enabled = !busy) {
            Text(if (busy) "处理中…" else if (following) "已追番 · 取消" else "账号追番")
        }
        if (confirm) AlertDialog({ confirm = false }, title = { Text("取消账号追番？") },
            confirmButton = { TextButton({ confirm = false; change(false) }) { Text("确定取消") } },
            dismissButton = { TextButton({ confirm = false }) { Text("保留") } })
    }
}
