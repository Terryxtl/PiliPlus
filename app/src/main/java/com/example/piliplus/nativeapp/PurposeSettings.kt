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
internal fun PurposeSettings(accounts: Accounts, main: Active, roster: Roster, enabled: Boolean) {
    val scope = rememberCoroutineScope()
    var token by remember { mutableLongStateOf(0L) }
    var busy by remember { mutableStateOf(false) }
    var editing by remember(main) { mutableStateOf<Purpose?>(null) }
    var status by remember(main) { mutableStateOf("") }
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
    Text("账号模式 · 主账号 UID ${main.profile.mid}", Modifier.padding(horizontal = 16.dp),
        style = MaterialTheme.typography.titleMedium)
    Text("按主账号分别保存。更改后需重新开启同步与个性化。游客取流不携带登录信息。",
        Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.bodySmall)
    for (purpose in Purpose.entries) {
        val selected = main.forUse(purpose)
        ListItem({ Text(purpose.label) }, Modifier.clickable(enabled && !busy) { editing = purpose },
            supportingContent = { Text(selected?.let { "UID ${it.profile.mid} · ${it.profile.name}" } ?: "游客") },
            trailingContent = { Text("更改") })
    }
    if (main.session.refresh.isNotEmpty()) {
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
                        main.profile.mid -> "主账号 UID $mid"
                        else -> "UID $mid"
                    }
                    ListItem({ Text(label) }, Modifier.clickable {
                        editing = null
                        launchSetting {
                            val attempt = accounts.ticket()
                            token = attempt
                            val changed = cancellableCalls { accounts.assign(attempt, main, purpose, mid, it) }
                            if (changed) "" else "切换已取消"
                        }
                    }, leadingContent = {
                        RadioButton((main.forUse(purpose)?.profile?.mid ?: 0L) == mid, null)
                    })
                }
            }
        }, confirmButton = { TextButton({ editing = null }) { Text("取消") } })
    }
}
