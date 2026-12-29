package com.example.piliplus.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable
fun signedIn(): Active? {
    val identity by LocalApp.current.accounts.state.collectAsState()
    return (identity as? Identity.Signed)?.account
}

@Composable
fun OnlineLibrary(open: Open, active: Active) {
    Text("哔哩哔哩账号", Modifier.padding(start = 16.dp, top = 8.dp), color = MaterialTheme.colorScheme.primary)
    Action("在线关注", Icons.Default.Person) { open("following") }
    Action("关注分组", Icons.Default.Person) { open("followGroups") }
    Action("我的粉丝", Icons.Default.Favorite) { open("fans") }
    Action("黑名单管理", Icons.Default.Lock) { open("blacklist") }
    Action("在线收藏", Icons.Default.Star) { open("account:FAVORITE") }
    Action("在线历史", Icons.Default.DateRange) { open("account:HISTORY") }
    Action("在线稍后再看", Icons.Default.CheckCircle) { open("account:LATER") }
    Action("我的订阅", Icons.Default.Favorite) { open("subscriptions") }
    Action("粉丝勋章", Icons.Default.Star) { open("fansMedals") }
    Action("账号记录", Icons.Default.DateRange) { open("accountLogs") }
    Action("登录设备", Icons.Default.Lock) { open("loginDevices") }
    Action("空间隐私", Icons.Default.Settings) { open("spaceSettings") }
    PlaybackConsent(active.forUse(Purpose.HISTORY), active)
    HorizontalDivider(Modifier.padding(12.dp))
    Text("本机资料", Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.primary)
}

@Composable
internal fun PlaybackConsent(recorder: Active?, active: Active?) {
    val enabled = recorder?.reportHistory?.collectAsState()?.value == true
    val private = LocalApp.current.prefs.getBoolean("private", false)
    ListItem({ Text("同步播放进度") }, supportingContent = {
        Text(when {
            private -> "无痕模式下不上传"
            recorder == null -> "记录观看已设为游客"
            recorder !== active -> "仅本次登录上传新进度至 UID ${recorder.profile.mid}"
            else -> "仅本次登录有效，只上传开始播放后产生的新进度"
        })
    }, trailingContent = { Switch(enabled && !private, { recorder?.setReporting(it) }, Modifier.testTag("reportHistory"), enabled = !private && recorder != null) })
}

@Composable
fun OnlineShelf(shelf: Shelf, open: Open, back: () -> Unit) {
    val active = signedIn()
    if (active == null) {
        Column {
            Heading("在线资料", back)
            Text("请先验证登录状态", Modifier.padding(16.dp))
            TextButton({ open("login") }) { Text("扫码登录") }
        }
        return
    }
    // Batch 6: each shelf has its own page (FavManage.kt, LaterManage.kt, HistoryManage.kt).
    key(active, shelf) {
        when (shelf) {
            Shelf.FAVORITE -> FavHome(active, open, back)
            Shelf.HISTORY -> HistoryHome(active, open, back)
            else -> LaterHome(active, open, back)
        }
    }
}

@Composable
internal fun ConfirmWrite(title: String, text: String, ok: String, dismiss: () -> Unit,
                         submit: () -> Unit, done: () -> Unit) {
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AlertDialog({ if (!busy) dismiss() }, title = { Text(title) },
        text = { Text(error ?: text) },
        dismissButton = { TextButton(dismiss, enabled = !busy) { Text("取消") } },
        confirmButton = { TextButton({
            busy = true
            scope.launch(Dispatchers.Main.immediate) {
                val result = withContext(Dispatchers.IO) { runCatching(submit) }
                busy = false
                result.onSuccess { done() }.onFailure { error = it.readable() + "，请刷新确认结果" }
            }
        }, enabled = !busy && error == null) { Text(ok) } })
}

@Composable
fun RemoteActions(active: Active, detail: Detail) {
    val accounts = LocalApp.current.accounts
    var chooser by remember { mutableStateOf(false) }
    var later by remember { mutableStateOf(false) }
    var added by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(false) }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (quickFavorite.read(LocalAppearance.current))
            QuickFavoriteChip(active, detail.aid, FavType.VIDEO, "在线收藏", selected, { chooser = true }) { selected = it }
        else FilterChip(selected, { chooser = true }, { Text("在线收藏") })
        FilterChip(added, { later = true }, { Text("在线稍后再看") })
    }
    if (later) ConfirmWrite(if (added) "从在线稍后再看移除？" else "加入在线稍后再看？",
        detail.video.title, "确定", { later = false }, {
            accounts.scoped(active) { setLater(it, detail.aid, !added) }
        }, { later = false; added = !added })
    if (chooser) FavFolderPanel(active, detail.aid, FavType.VIDEO, { chooser = false }) { selected = it }
}
