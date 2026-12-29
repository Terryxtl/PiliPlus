package com.example.piliplus.nativeapp

import androidx.activity.compose.LocalActivity
import android.graphics.Bitmap
import android.view.WindowManager
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.AsyncImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.*

@Composable
fun AccountCard(open: Open) {
    val app = LocalApp.current
    val state by app.accounts.state.collectAsState()
    val roster by app.accounts.roster.collectAsState()
    var confirm by remember(state) { mutableStateOf(false) }
    val guest = state as? Identity.Guest
    val active = (state as? Identity.Signed)?.account
    ListItem({
        Text(when {
            active != null -> active.profile.name
            guest != null -> "游客"
            else -> "正在验证账号"
        })
    }, supportingContent = {
        Text(when {
            active != null -> "UID ${active.profile.mid}"
            guest != null -> guest.reason.ifEmpty {
                if (guest.roles.values.any { it != null }) "已启用独立用途账号 · 点账号管理查看"
                else "资料仅存本机 · 也可用密码、短信或 Cookie 登录"
            }
            else -> "验证通过前不会读取在线记录"
        })
    }, leadingContent = {
        if (active != null && active.profile.face.isNotEmpty())
            AsyncImage(active.profile.face, null, Modifier.size(52.dp).clip(CircleShape))
        else Icon(Icons.Default.AccountCircle, null, Modifier.size(52.dp))
    }, trailingContent = {
        if (active != null) TextButton({ confirm = true }) { Text("退出登录") }
        if (guest != null && !guest.retry) TextButton({ open("login") }) { Text("扫码登录") }
    })
    if (guest?.retry == true) Row {
        TextButton({ app.writes.launch { app.accounts.restore() } }) { Text("重新验证") }
        TextButton({ confirm = true }) { Text(if (roster.selected == null) "清除本机全部登录" else "忘记本机登录") }
    }
    if (confirm) {
        val expected = state
        val reset = guest?.retry == true && roster.selected == null
        AlertDialog({ confirm = false },
            title = { Text(if (reset) "清除本机全部账号？" else "退出这个账号？") },
            text = { Text("移除本机登录信息，保留本机收藏和观看记录。") },
            confirmButton = { TextButton({
                confirm = false
                app.writes.launch {
                    if (!app.accounts.logout(expected)) app.note("退出未完全确认，请检查登录状态")
                }
            }) { Text("确认退出") } },
            dismissButton = { TextButton({ confirm = false }) { Text("取消") } })
    }
}

@Composable
fun ManageAccounts(open: Open, back: () -> Unit) {
    val accounts = LocalApp.current.accounts
    val identity by accounts.state.collectAsState()
    if (identity is Identity.Checking) {
        Column {
            Heading("账号管理", back)
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        return
    }
    val roster by accounts.roster.collectAsState()
    val current = (identity as? Identity.Signed)?.account?.profile
    var removing by remember(roster, identity) { mutableStateOf<Long?>(null) }
    var switchToken by remember { mutableLongStateOf(0L) }
    DisposableEffect(accounts) { onDispose { accounts.cancel(switchToken) } }
    var switching by remember { mutableStateOf<Long?>(null) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Heading("账号管理", back)
        ContentWidth { Column(Modifier.fillMaxWidth()) {
            Text("切换前会验证登录状态。切换成功后需重新开启进度同步和个性化推荐。", Modifier.padding(16.dp))
            for (mid in roster.ids) {
                ListItem({ Text("UID $mid") }, supportingContent = {
                    if (current?.mid == mid) Text("当前账号 · ${current.name}")
                    else if (switching == mid) Text("正在验证")
                }, trailingContent = {
                    if (current?.mid != mid) Row {
                        TextButton({
                            if (switching != null) return@TextButton
                            switching = mid
                            error = ""
                            val token = accounts.ticket()
                            scope.launch {
                                try {
                                    cancellableCalls { accounts.switchTo(token, mid, it) }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    error = e.readable()
                                } finally {
                                    switching = null
                                }
                            }
                            switchToken = token
                        }, enabled = switching == null) { Text("切换") }
                        TextButton({ removing = mid }, enabled = switching == null) { Text("移除") }
                    }
                })
            }
            if (error.isNotEmpty()) Text(error, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
            OutlinedButton({ open("login") }, Modifier.padding(16.dp), enabled = switching == null) {
                Text("扫码添加账号")
            }
            if ((identity as? Identity.Guest)?.retry != true)
                TextButton({ open("loginOnly") }, enabled = switching == null) { Text("仅添加，不切换主账号") }
            if ((identity as? Identity.Guest)?.retry != true && roster.ids.isNotEmpty())
                PurposeSettings(accounts, identity, roster, switching == null)
            identity.forUse(Purpose.RECOMMEND)?.let { owner ->
                val enabled by owner.recommendations
                ListItem({ Text("个性化推荐") },
                    Modifier.toggleable(enabled, role = Role.Switch, onValueChange = owner::personalize),
                    supportingContent = {
                    Text("本次登录使用 UID ${owner.profile.mid} 获取推荐、搜索和直播列表。仅主动选择平台反馈才提交。")
                }, trailingContent = { Switch(enabled, null) })
                if (!owner.session.canUseApp() && owner.session.refresh.isEmpty()) Text("当前会话仅支持 Web 和桌面端个性化推荐。App 端和平台反馈需要有效的 App 授权。",
                    Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
            }
        } }
    }
    removing?.let { mid ->
        val expected = roster
        AlertDialog({ removing = null }, title = { Text("移除 UID $mid？") },
            text = { Text("仅移除此账号在本机保存的登录信息。") },
            confirmButton = { TextButton({
                removing = null
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { accounts.removeSaved(mid, expected) } }
                        .onFailure { error = it.readable() }
                }
            }) { Text("确认移除") } },
            dismissButton = { TextButton({ removing = null }) { Text("取消") } })
    }
}

internal fun qrBitmap(url: String): Bitmap {
    val side = 640
    val matrix = QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, side, side)
    val pixels = IntArray(side * side) { if (matrix[it % side, it / side]) 0xff000000.toInt() else -1 }
    return Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
}

@Composable
fun Login(back: () -> Unit, addOnly: Boolean = false) {
    val app = LocalApp.current
    val window = requireNotNull(LocalActivity.current).window
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by app.accounts.state.collectAsState()
    var method by remember { mutableStateOf(LoginMethod.QR) }
    var attempt by remember { mutableIntStateOf(0) }
    var hd by remember { mutableStateOf(false) }
    var remaining by remember { mutableIntStateOf(180) }
    var bitmap by remember(hd, method, attempt) { mutableStateOf<Bitmap?>(null) }
    var status by remember { mutableStateOf("正在生成二维码") }
    var active by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(window, lifecycle) {
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        val alreadySecure = window.attributes.flags and flag != 0
        window.addFlags(flag)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) active = false
            if (event == Lifecycle.Event.ON_RESUME) active = true
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (!alreadySecure) window.clearFlags(flag)
        }
    }
    val original = remember { state }
    if (state !== original && (state is Identity.Signed || addOnly)) {
        LaunchedEffect(Unit) { back() }
        return
    }
    val available = active && state !is Identity.Checking
    if (available && method == LoginMethod.QR) {
        val token = remember(attempt, hd) { app.accounts.ticket() }
        DisposableEffect(token) { onDispose { app.accounts.cancel(token) } }
        LaunchedEffect(token) {
            bitmap = null
            status = "正在生成二维码"
            try {
                val challenge = cancellableCalls {
                    val gateway = app.accounts.api.observing(it)
                    if (hd) gateway.hdChallenge() else gateway.challenge()
                }
                bitmap = withContext(Dispatchers.Default) { qrBitmap(challenge.url) }
                status = "等待扫码"
                val lifetime = if (hd) 180 else 120
                remaining = lifetime
                val deadline = android.os.SystemClock.elapsedRealtime() + lifetime * 1000L
                while (remaining > 0) {
                    delay(if (hd) 1000 else 2000)
                    remaining = ((deadline - android.os.SystemClock.elapsedRealtime()) / 1000).toInt().coerceAtLeast(0)
                    if (remaining == 0) break
                    val scan = cancellableCalls {
                        val gateway = app.accounts.api.observing(it)
                        if (hd) gateway.hdPoll(challenge) else gateway.poll(challenge)
                    }
                    if (android.os.SystemClock.elapsedRealtime() >= deadline) break
                    when (scan) {
                        Scan.Waiting -> Unit
                        Scan.Confirm -> status = "已扫码，请在官方客户端确认"
                        Scan.Timeout -> {
                            status = "二维码已失效"
                            bitmap = null
                            return@LaunchedEffect
                        }
                        is Scan.Approved -> {
                            bitmap = null
                            status = "正在核对账号"
                            cancellableCalls { app.accounts.login(token, scan.session, addOnly, it) }
                            return@LaunchedEffect
                        }
                    }
                }
                bitmap = null
                status = "二维码已过期"
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                bitmap = null
                status = e.readable()
            }
        }
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
        Heading(if (addOnly) "仅添加账号" else "登录", back)
        ContentWidth {
            TabRow(method.ordinal) {
                LoginMethod.entries.forEach { option ->
                    Tab(method == option, onClick = { method = option }, text = { Text(option.title) })
                }
            }
        }
        if (!available) return@Column
        if (method != LoginMethod.QR) {
            ContentWidth { key(method) { PassportForm(method, addOnly) } }
            return@Column
        }
        // The QR code keeps a fixed size; the rest is capped so the notes stay readable on tablets.
        ContentWidth { Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row {
                FilterChip(!hd, { hd = false }, { Text("网页扫码") })
                Spacer(Modifier.width(12.dp))
                FilterChip(hd, { hd = true }, { Text("HD 扫码") })
            }
            Text("请用哔哩哔哩客户端扫一扫", style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(vertical = 18.dp))
            if (active) bitmap?.let { Image(it.asImageBitmap(), "登录二维码", Modifier.size(248.dp)) }
            Text(status, Modifier.padding(16.dp))
            if (hd && bitmap != null) Text("剩余 $remaining 秒 · 确认后授予 App 登录权限")
            OutlinedButton({ attempt++ }) { Text("刷新二维码") }
            Text("仅确认本人发起的登录。二维码请勿转发。登录会话将加密保存在此设备，退出时清除。",
                Modifier.padding(24.dp), style = MaterialTheme.typography.bodySmall)
        } }
    }
}
