package com.example.piliplus.nativeapp

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** The renderer being controlled. Lives outside the dialog so closing it keeps the session. */
internal class DlnaCastState {
    var device by mutableStateOf<DlnaDevice?>(null)
    var transport by mutableStateOf("")
    var position by mutableLongStateOf(0L)
    var duration by mutableLongStateOf(0L)
    var message by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
}

internal fun castMessage(e: Throwable): String = when {
    e is IOException && e.message?.startsWith("服务") == true -> e.message!!.removePrefix("服务返回错误：")
    e is IOException -> "设备没有响应，请确认设备与手机在同一局域网"
    else -> "设备返回的数据无法识别"
}

private fun transportLabel(state: String) = when (state) {
    "PLAYING" -> "播放中"
    "PAUSED_PLAYBACK" -> "已暂停"
    "STOPPED" -> "已停止"
    "TRANSITIONING" -> "缓冲中"
    "NO_MEDIA_PRESENT" -> "设备上没有媒体"
    else -> "状态未知"
}

private fun castClock(ms: Long): String {
    val total = ms.coerceAtLeast(0) / 1000
    return if (total >= 3600) "%d:%02d:%02d".format(total / 3600, total / 60 % 60, total % 60)
    else "%02d:%02d".format(total / 60, total % 60)
}

/** Route `dlna:<ugc|pgc>:<id>:<cid>:<title>` (upstream /dlna). */
@Composable
fun DlnaPage(route: String, back: () -> Unit) {
    val target = remember(route) { CastTarget.parse(route) }
    Column(Modifier.fillMaxSize()) {
        Heading("投屏", back)
        if (target == null) Text("投屏参数无效", Modifier.padding(20.dp))
        else ContentWidth(Modifier.weight(1f)) { Column(Modifier.fillMaxWidth()) { DlnaPanel(target) } }
    }
}

/** 投屏 button for the player controls row. Pauses the local [player] once the TV starts. */
@Composable
fun DlnaButton(target: CastTarget, player: androidx.media3.common.Player? = null) {
    var show by rememberSaveable { mutableStateOf(false) }
    val state = remember(target) { DlnaCastState() }
    TextButton({ show = true }) { Text(if (state.device != null) "投屏中" else "投屏") }
    if (show) Dialog({ if (!state.busy) show = false }, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth(.94f).fillMaxHeight(.86f), shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.fillMaxSize()) {
                Heading("投屏", { if (!state.busy) show = false })
                DlnaPanel(target, state, onCast = { player?.pause() }, localPosition = { player?.currentPosition ?: 0L })
            }
        }
    }
}

@Composable
internal fun DlnaPanel(target: CastTarget, state: DlnaCastState = remember { DlnaCastState() }, onCast: () -> Unit = {},
                       channel: (() -> SsdpChannel)? = null, http: LanHttp = SocketHttp, localPosition: () -> Long = { 0L }) {
    val app = LocalApp.current
    val open: () -> SsdpChannel = channel ?: { UdpSsdpChannel(app) }
    val quality = remember { app.prefs.getInt("quality", 32) }
    val identity = app.accounts.state.collectAsState().value
    if (identity === Identity.Checking) return
    val main = (identity as? Identity.Signed)?.account
    Load(target to identity, { app.authorizedCast(main, target, quality, identity) }) { stream ->
        CastDevices(target, stream, state, onCast, open, http, localPosition)
    }
}

@Composable
private fun CastDevices(target: CastTarget, stream: CastStream, state: DlnaCastState, onCast: () -> Unit,
                        open: () -> SsdpChannel, http: LanHttp, localPosition: () -> Long) {
    val scope = rememberCoroutineScope()
    val devices = remember { mutableStateListOf<DlnaDevice>() }
    var searching by remember { mutableStateOf(true) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var round by remember { mutableIntStateOf(0) }
    LaunchedEffect(round) {
        searching = true
        searchError = null
        devices.clear()
        try {
            rendererFlow(open, http).collect { found ->
                if (devices.none { it.id == found.id || it.location == found.location }) devices += found
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            searchError = "无法搜索局域网设备，请确认已连接 Wi-Fi"
        }
        searching = false
    }

    DisposableEffect(state) { onDispose { state.busy = false } }
    fun cast(device: DlnaDevice) {
        if (state.busy || device.id == state.device?.id) return
        val previous = state.device
        val resume = (if (previous != null) state.position else localPosition()).takeIf { it in 1000..MAX_POSITION }
        state.busy = true
        state.message = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    // As upstream: pause the previous renderer, then load and play on the new one.
                    if (previous != null) runCatching { DlnaControl(previous, http).pause() }
                    val control = DlnaControl(device, http)
                    control.load(stream.url, target.title)
                    control.play()
                    resume != null && runCatching { control.seek(resume) }.isSuccess
                }
            }
            state.busy = false
            result.onSuccess {
                state.device = device
                state.transport = "PLAYING"
                state.position = if (it) resume ?: 0L else 0L
                if (resume != null && !it) state.message = "已连接，设备未接受续播位置，可手动调整进度"
                state.duration = 0
                onCast()
            }.onFailure { state.message = device.name + "：" + castMessage(it) }
        }
    }

    fun control(step: DlnaControl.() -> Unit, after: () -> Unit) {
        val device = state.device ?: return
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { DlnaControl(device, http).step() } }
            result.onSuccess { after() }.onFailure { state.message = castMessage(it) }
        }
    }

    val current = state.device
    if (current != null) LaunchedEffect(current) {
        val control = DlnaControl(current, http)
        var failures = 0
        while (true) {
            val result = withContext(Dispatchers.IO) { runCatching { control.position() to control.state() } }
            result.onSuccess { (position, transport) ->
                failures = 0
                state.position = position.position
                state.duration = position.duration
                if (transport.isNotEmpty()) state.transport = transport
            }.onFailure {
                failures++
                if (failures == 3) state.message = "设备暂时没有响应"
            }
            delay(1000)
        }
    }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        Text(if (stream.mayNeedReferer)
            "电视端接口不可用，已改用网页播放地址。该地址通常要求来源请求头（Referer），电视不会发送，投屏可能失败。"
        else "投屏地址来自电视端接口，一般无需来源请求头；若电视提示无法播放，可能是该地址要求 Referer 而电视不会发送。",
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)

        if (current != null) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text("正在投屏到 ${current.name}", style = MaterialTheme.typography.titleMedium)
                Text(transportLabel(state.transport), style = MaterialTheme.typography.bodySmall)
                val duration = state.duration
                var drag by remember(current) { mutableStateOf<Float?>(null) }
                if (duration > 0) {
                    Slider(drag ?: (state.position.toFloat() / duration).coerceIn(0f, 1f), { drag = it },
                        onValueChangeFinished = {
                            val to = ((drag ?: 0f) * duration).toLong()
                            control({ seek(to) }) { state.position = to }
                            drag = null
                        })
                    Text("${castClock(drag?.let { (it * duration).toLong() } ?: state.position)} / ${castClock(duration)}",
                        style = MaterialTheme.typography.bodySmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 8.dp)) {
                    val playing = state.transport == "PLAYING" || state.transport == "TRANSITIONING"
                    FilledTonalButton({
                        if (playing) control({ pause() }) { state.transport = "PAUSED_PLAYBACK" }
                        else control({ play() }) { state.transport = "PLAYING" }
                    }) { Text(if (playing) "暂停" else "播放") }
                    OutlinedButton({
                        val device = current
                        state.device = null
                        state.transport = ""
                        state.message = "已断开 ${device.name}"
                        scope.launch(Dispatchers.IO) { runCatching { DlnaControl(device, http).stop() } }
                    }) { Text("断开") }
                }
            }
            HorizontalDivider()
        }

        state.message?.let {
            Text(it, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.error)
        }

        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (searching) "正在搜索局域网设备…" else "设备需与手机连接同一 Wi-Fi",
                Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            TextButton({ round++ }, enabled = !searching) { Text("重新搜索") }
        }
        if (searching || state.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        searchError?.let { Text(it, Modifier.padding(16.dp)) }
        if (!searching && devices.isEmpty() && searchError == null) Text("没有设备", Modifier.padding(16.dp))
        devices.forEach { device ->
            val selected = device.id == state.device?.id
            ListItem({
                Text(device.name, color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            }, Modifier.clickable(enabled = !state.busy) { cast(device) },
                supportingContent = { Text(listOf(device.host, device.model).filter { it.isNotEmpty() }.joinToString(" · ")) },
                trailingContent = { if (selected) Text("投屏中", color = MaterialTheme.colorScheme.primary) })
        }
    }
}
