package com.example.piliplus.nativeapp

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable
internal fun PurposeSettings(accounts: Accounts, identity: Identity, roster: Roster, enabled: Boolean) {
    val main = (identity as? Identity.Signed)?.account
    val scope = rememberCoroutineScope()
    var token by remember { mutableLongStateOf(0L) }
    var busy by remember { mutableStateOf(false) }
    var editing by remember(identity) { mutableStateOf<Purpose?>(null) }
    var status by remember(identity) { mutableStateOf("") }
    DisposableEffect(accounts) { onDispose { accounts.cancel(token) } }
    fun launchSetting(action: suspend () -> String) {
        if (busy || !enabled) return
        busy = true
        status = ""
        scope.launch {
            try { status = action() }
            catch (cancel: CancellationException) { throw cancel }
            catch (e: Exception) { status = e.readable() }
            finally { busy = false }
        }
    }
    var quick by remember(identity) { mutableStateOf(false) }
    fun switch(mid: Long, all: Boolean) {
        quick = false
        launchSetting {
            val attempt = accounts.ticket()
            token = attempt
            if (cancellableCalls { accounts.switchMode(attempt, mid, all, it) }) "" else "切换已取消"
        }
    }
    Text(if (main == null) "账号模式 · 主账号为游客" else "账号模式 · 主账号 UID ${main.profile.mid}", Modifier.padding(horizontal = 16.dp),
        style = MaterialTheme.typography.titleMedium)
    Text("按主账号分别保存。更改后需重新开启同步与个性化。明确选择记录观看账号也会用于直播间读取和点赞。",
        Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.bodySmall)
    Row {
        if (main != null) TextButton({ switch(0, false) }, enabled = enabled && !busy) { Text("切到游客主账号") }
        TextButton({ quick = true }, enabled = enabled && !busy) { Text("快速切换全部") }
    }
    if (quick) AlertDialog({ quick = false }, title = { Text("快速切换全部账号") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("选择后主账号、记录观看、推荐和视频取流将一起切换，覆盖目标主账号下的用途设置。")
            for (mid in listOf(0L) + roster.ids) {
                ListItem({ Text(if (mid == 0L) "全部使用游客" else "全部使用 UID $mid") },
                    Modifier.clickable { switch(mid, true) })
            }
        }
    }, confirmButton = { TextButton({ quick = false }) { Text("取消") } })
    for (purpose in Purpose.entries) {
        val selected = identity.forUse(purpose)
        ListItem({ Text(purpose.label) }, Modifier.clickable(enabled && !busy) { editing = purpose },
            supportingContent = { Text(selected?.let { "UID ${it.profile.mid} · ${it.profile.name}" } ?: identity.pendingUses()[purpose]?.let {
                "UID $it 未验证，暂用游客 · 点此重选"
            } ?: "游客") },
            trailingContent = { Text("更改") })
        if (purpose == Purpose.HISTORY && main != null && !main.explicit(purpose)) {
            Text("尚未明确选择，直播间信息和取流使用游客。", Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.bodySmall)
        }
    }
    if (main != null && main.session.refresh.isNotEmpty()) {
        TextButton({
            launchSetting {
                cancellableCalls { accounts.ensureGrant(main, null, it, force = true) }
                "App 授权已刷新"
            }
        }, enabled = enabled && !busy) { Text("刷新主账号 App 授权") }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (status.isNotEmpty()) Text(status, Modifier.padding(16.dp))
    editing?.let { purpose ->
        AlertDialog({ editing = null }, title = { Text("选择${purpose.label}账号") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (mid in listOf(0L) + roster.ids) {
                    val label = when (mid) {
                        0L -> "游客"
                        main?.profile?.mid -> "主账号 UID $mid"
                        else -> "UID $mid"
                    }
                    ListItem({ Text(label) }, Modifier.clickable {
                        editing = null
                        launchSetting {
                            val attempt = accounts.ticket()
                            token = attempt
                            val changed = cancellableCalls { accounts.assign(attempt, identity, purpose, mid, it) }
                            if (changed) "" else "切换已取消"
                        }
                    }, leadingContent = {
                        RadioButton((identity.forUse(purpose)?.profile?.mid ?: 0L) == mid, null)
                    })
                }
            }
        }, confirmButton = { TextButton({ editing = null }) { Text("取消") } })
    }
}
