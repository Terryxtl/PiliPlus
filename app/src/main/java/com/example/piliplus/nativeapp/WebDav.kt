package com.example.piliplus.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

internal const val BACKUP_SCOPE_TEXT = "备份内容：本机设置（通用与播放设置、弹幕屏蔽、空降助手）和本机资料库" +
    "（观看记录、收藏、稍后再看、关注、追番追剧、搜索历史）。不包含登录账号与 Cookie、离线缓存文件、WebDAV 配置和空降助手用户 ID。"

/** Never includes the password: OkHttp and our own messages don't carry headers. */
internal fun webDavMessage(e: Throwable): String = when {
    e is IOException && e.message?.startsWith("服务") == true -> e.message!!
    e is UnknownHostException -> "找不到服务器，请检查地址和网络"
    e is SSLException -> "安全连接失败，请检查地址或证书"
    e is IOException -> "网络连接失败，请检查地址和网络"
    else -> "数据格式异常，无法处理"
}

private sealed interface WebDavPending {
    data class Upload(val client: WebDavClient, val name: String, val text: String) : WebDavPending
    data class Restore(val backup: Backup, val text: String) : WebDavPending
}

/** WebDAV 设置 and backup/restore (upstream WebDavSettingPage). */
@Composable
fun WebDavPage(back: () -> Unit) = WebDavScreen(back)

@Composable
internal fun WebDavScreen(back: () -> Unit, connect: (WebDavConfig) -> WebDavClient = { WebDavClient(it) }) {
    val app = LocalApp.current
    val store = remember(app) { app.webDavStore }
    val saved = remember(store) { store.load() }
    var uri by remember { mutableStateOf(saved.uri) }
    var user by remember { mutableStateOf(saved.user) }
    var password by remember { mutableStateOf(saved.password) }
    var directory by remember { mutableStateOf(saved.directory) }
    var reveal by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<WebDavPending?>(null) }
    val scope = rememberCoroutineScope()
    val name = remember(app) { backupFileName(app.isTablet()) }

    fun config() = WebDavConfig(uri.trim(), user, password, directory.trim().ifEmpty { "/" })

    // Saves the fields, then runs a read-only step on IO. A String result is shown in place,
    // a WebDavPending opens its confirmation.
    fun remote(step: (WebDavClient) -> Any) {
        if (busy) return
        val config = config()
        store.save(config)
        busy = true
        status = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { step(connect(config)) } }
            busy = false
            when (val value = result.getOrNull()) {
                is WebDavPending -> pending = value
                is String -> status = value
                else -> status = webDavMessage(result.exceptionOrNull() ?: IllegalStateException())
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Heading("WebDAV 备份与还原", back)
        ContentWidth { Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            Text(BACKUP_SCOPE_TEXT, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(16.dp))
            OutlinedTextField(uri, { uri = it.take(500); status = null }, Modifier.fillMaxWidth(),
                label = { Text("地址") }, placeholder = { Text("https://dav.example.com/dav/") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                supportingText = { Text("仅支持 https 地址") })
            OutlinedTextField(user, { user = it.take(200); status = null }, Modifier.fillMaxWidth(),
                label = { Text("用户") }, singleLine = true)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(password, { password = it.take(200); status = null }, Modifier.fillMaxWidth(),
                label = { Text("密码") }, singleLine = true,
                visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = { TextButton({ reveal = !reveal }) { Text(if (reveal) "隐藏" else "显示") } },
                supportingText = { Text("只保存在本机应用私有存储中") })
            OutlinedTextField(directory, { directory = it.take(300); status = null }, Modifier.fillMaxWidth(),
                label = { Text("路径") }, singleLine = true,
                supportingText = { Text("备份保存在该路径下的 $WEBDAV_APP_FOLDER 文件夹，文件名 $name") })
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilledTonalButton({
                    remote { client ->
                        val existing = client.stat(name)
                        if (existing == null) "配置已保存，连接正常，云端暂无备份"
                        else "配置已保存，连接正常，云端已有备份" + (existing.modified?.let { "（修改于 ${davTime(it)}）" } ?: "")
                    }
                }, Modifier.weight(1f), enabled = !busy && uri.isNotBlank()) { Text("保存并测试") }
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilledTonalButton({
                    remote { client ->
                        val existing = client.stat(name)
                        val text = "将上传本机设置和资料库到：\n${client.describe(name)}" + if (existing == null) "" else
                            "\n\n云端已有备份" + (existing.modified?.let { "（修改于 ${davTime(it)}）" } ?: "") + "，将被覆盖。"
                        WebDavPending.Upload(client, name, text)
                    }
                }, Modifier.weight(1f), enabled = !busy && uri.isNotBlank()) { Text("备份设置") }
                FilledTonalButton({
                    remote { client ->
                        val backup = decodeBackup(String(client.download(name), Charsets.UTF_8))
                        WebDavPending.Restore(backup, backupSummary(backup))
                    }
                }, Modifier.weight(1f), enabled = !busy && uri.isNotBlank()) { Text("恢复设置") }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp))
            status?.let { Text(it, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodyMedium) }
            Spacer(Modifier.height(24.dp))
        } }
    }

    when (val action = pending) {
        is WebDavPending.Upload -> ConfirmWrite("备份到 WebDAV？", action.text, "备份", { pending = null }, {
            action.client.prepare()
            action.client.upload(action.name, encodeBackup(app.collectBackup()).toByteArray(Charsets.UTF_8))
        }, {
            pending = null
            status = "备份成功"
        })
        is WebDavPending.Restore -> ConfirmWrite("从 WebDAV 恢复？", action.text, "恢复", { pending = null }, {
            app.applyBackup(action.backup)
        }, {
            pending = null
            status = "恢复成功。主题、弹幕屏蔽等部分设置在重新打开应用后生效。"
        })
        null -> Unit
    }
}

private fun davTime(millis: Long): String =
    java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(millis))
