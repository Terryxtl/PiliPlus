package com.example.piliplus.nativeapp

import android.app.Activity
import android.graphics.Bitmap
import android.view.WindowManager
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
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
    var confirm by remember { mutableStateOf(false) }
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
            guest != null -> guest.reason.ifEmpty { "记录和收藏仅保存在本机" }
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
        TextButton({ confirm = true }) { Text("忘记本机登录") }
    }
    if (confirm) AlertDialog({ confirm = false },
        title = { Text("退出这个账号？") },
        text = { Text("移除本机登录信息，保留本机收藏和观看记录。") },
        confirmButton = { TextButton({
            confirm = false
            app.writes.launch {
                if (!app.accounts.logout()) app.note("本机已退出，服务端退出未确认")
            }
        }) { Text("确认退出") } },
        dismissButton = { TextButton({ confirm = false }) { Text("取消") } })
}

internal fun qrBitmap(url: String): Bitmap {
    val side = 640
    val matrix = QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, side, side)
    val pixels = IntArray(side * side) { if (matrix[it % side, it / side]) 0xff000000.toInt() else -1 }
    return Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
}

@Composable
fun Login(back: () -> Unit) {
    val app = LocalApp.current
    val window = (LocalContext.current as Activity).window
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by app.accounts.state.collectAsState()
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var status by remember { mutableStateOf("正在生成二维码") }
    var attempt by remember { mutableIntStateOf(0) }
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
    if (state is Identity.Signed) {
        LaunchedEffect(Unit) { back() }
        return
    }
    if (active && state is Identity.Guest) {
        val token = remember(attempt) { app.accounts.ticket() }
        DisposableEffect(token) { onDispose { app.accounts.cancel(token) } }
        LaunchedEffect(token) {
            bitmap = null
            status = "正在生成二维码"
            try {
                val challenge = withContext(Dispatchers.IO) { app.accounts.api.challenge() }
                bitmap = withContext(Dispatchers.Default) { qrBitmap(challenge.url) }
                status = "等待扫码"
                repeat(60) {
                    delay(2000)
                    when (val scan = withContext(Dispatchers.IO) { app.accounts.api.poll(challenge) }) {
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
                            withContext(Dispatchers.IO) { app.accounts.verify(token, scan.session) }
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
        Heading("扫码登录", back)
        Text("请用哔哩哔哩客户端扫一扫", style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(vertical = 18.dp))
        if (active) bitmap?.let { Image(it.asImageBitmap(), "登录二维码", Modifier.size(248.dp)) }
        Text(status, Modifier.padding(16.dp))
        OutlinedButton({ attempt++ }) { Text("刷新二维码") }
        Text("仅确认本人发起的登录。二维码请勿转发。登录会话将加密保存在此设备，退出时清除。",
            Modifier.padding(24.dp), style = MaterialTheme.typography.bodySmall)
    }
}
