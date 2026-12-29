package com.example.piliplus.nativeapp

import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
    "（观看记录、收藏、稍后再看、关注、追番追剧、搜索历史）。可另选本地黑名单、评论和字体。不包含登录账号与 Cookie、离线缓存文件、WebDAV 配置和空降助手用户 ID。"

/** Never includes the password: OkHttp and our own messages don't carry headers. */
internal fun webDavMessage(e: Throwable): String = when {
    e is BackupError -> e.message.orEmpty()
    e is IOException && e.message?.startsWith("服务") == true -> e.message!!
    e is UnknownHostException -> "找不到服务器，请检查地址和网络"
    e is SSLException -> "安全连接失败，请检查地址或证书"
    e is IOException -> "网络连接失败，请检查地址和网络"
    else -> "数据格式异常，无法处理"
}

private sealed interface WebDavPending {
    data class Upload(val client: WebDavClient, val name: String, val text: String, val bytes: ByteArray, val existing: DavFile?) : WebDavPending
    data class Restore(val migration: Migration, val before: Backup, val title: String) : WebDavPending
}

/** WebDAV 设置 and backup/restore (upstream WebDavSettingPage). */
@Composable
fun WebDavPage(back: () -> Unit) = WebDavScreen(back)

@Composable
internal fun WebDavScreen(back: () -> Unit, connect: (WebDavConfig) -> WebDavClient = { WebDavClient(it) }) {
    val active = signedIn()
    // Drop prepared uploads, picker callbacks and previews when the session changes.
    key(active) { BackupScreen(back, connect, active?.profile?.mid ?: 0L) }
}

@Composable
private fun BackupScreen(back: () -> Unit, connect: (WebDavConfig) -> WebDavClient, owner: Long) {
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
    var undo by remember { mutableStateOf<Pair<Backup, Backup>?>(null) }
    var showUndo by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<WebDavPending?>(null) }
    val scope = rememberCoroutineScope()
    val tablet = remember(app) { app.isTablet() }
    val platform = if (tablet) "pad" else "phone"
    var upstream by remember { mutableStateOf(false) }
    val name = if (upstream) "piliplus_settings_$platform.json" else backupFileName(tablet)
    var selection by remember { mutableStateOf(BackupSelection()) }
    var options by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf(false) }
    var export by remember { mutableStateOf<ByteArray?>(null) }
    var exportMenu by remember { mutableStateOf(false) }

    fun <T> runIO(block: () -> T, remote: Boolean = false, done: (T) -> Unit) {
        if (busy) return
        busy = true
        status = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching(block) }
            busy = false
            result.onSuccess(done).onFailure {
                pending = null
                status = when (it) {
                    is BackupError -> it.message
                    is SecurityException -> "文件授权失败，请重新选择"
                    is IOException -> if (remote) webDavMessage(it) else "文件读写失败，请检查文件授权和存储空间"
                    else -> "无法读写备份，请检查文件权限和存储空间后重试"
                }
            }
        }
    }

    fun restore(migration: Migration, title: String) =
        WebDavPending.Restore(migration, app.restorePreview(owner, migration.data), title)

    fun selected() = selection.filter(app.collectTransfer(owner, selection.extras)).portableSettings()

    fun preview(read: () -> Migration) {
        runIO({ restore(read(), "从本地恢复？") }) { pending = it }
    }

    fun writeDocument(uri: Uri?) {
        val bytes = export
        export = null
        when {
            uri == null -> status = "已取消导出"
            bytes == null -> status = "导出已中断，请重新选择"
            else -> runIO({ app.contentResolver.writeBackup(uri, bytes) }) { result ->
                status = when (result) {
                    DocumentResult.VERIFIED -> "导出成功，已回读校验"
                    DocumentResult.UNVERIFIED -> "文件已写入，无法回读确认导出成功。请先导入预览并保留原备份"
                }
            }
        }
    }

    val saveJson = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json"), ::writeDocument)
    val saveZip = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip"), ::writeDocument)
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) status = "已取消导入" else preview { app.contentResolver.readBackup(uri) }
    }

    fun pick(action: () -> Unit) {
        try {
            action()
        } catch (_: Exception) {
            export = null
            status = "系统文件选择器不可用，请检查文件应用和授权"
        }
    }

    fun save(format: BackupFormat) {
        exportMenu = false
        runIO({ exportBackup(selected(), format) }) { bytes ->
            export = bytes
            pick {
                when (format) {
                    BackupFormat.NATIVE -> saveJson.launch(backupFileName(tablet))
                    BackupFormat.SETTINGS -> saveJson.launch("setting_$platform.json")
                    BackupFormat.ARCHIVE -> saveZip.launch("PiliPlus_$platform.zip")
                }
            }
        }
    }

    fun config() = WebDavConfig(uri.trim(), user, password, directory.trim().ifEmpty { "/" })

    // A password rotation must not hide an unresolved transfer to the same destination.
    val target = remember(uri, directory, user, owner, name) {
        runCatching { WebDavClient(config().copy(password = "")).target(owner, name) }.getOrNull()
    }
    var receipt by remember(target) { mutableStateOf<UploadReceipt?>(null) }
    var forget by remember(target) { mutableStateOf(false) }
    LaunchedEffect(target, busy) {
        if (!busy && target != null) {
            val result = withContext(Dispatchers.IO) { runCatching { app.library.pendingUpload(target) } }
            result.onSuccess { receipt = it }.onFailure { status = "无法读取上传记录，请检查本机存储" }
        }
    }

    // Saves the fields, then runs a read-only step on IO. A String result is shown in place,
    // a WebDavPending opens its confirmation.
    fun remote(step: (WebDavClient) -> Any) {
        if (busy) return
        val config = config()
        val client = try {
            connect(config)
        } catch (failure: Exception) {
            status = webDavMessage(failure)
            return
        }
        store.save(config)
        busy = true
        status = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { step(client) } }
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
        status?.let { Text(it, Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            style = MaterialTheme.typography.bodyMedium) }
        ContentWidth { Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            Text(if (owner == 0L) "当前资料库为游客。"
                else "本次操作使用 UID $owner 的本机资料库。多账号请分别指定备份路径。")
            Text(BACKUP_SCOPE_TEXT, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton({ options = true }, enabled = !busy) { Text("选择备份内容") }
            if (undo != null) {
                TextButton({ showUndo = true }, enabled = !busy) { Text("撤销上次恢复") }
                Text("仅当前页面保留撤销记录。离开、切换账号或再次恢复后失效。")
            }
            if (app.backupTypeface.value != null) {
                TextButton({
                    preview { Migration(Backup(0, "", emptyMap(), emptyMap(), ArchiveExtras(font = BackupFont(null))),
                        "移除自定义字体，恢复系统字体") }
                }, enabled = !busy) { Text("恢复系统字体") }
            }
            Text("本地备份与迁移", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton({ exportMenu = true }, enabled = !busy) { Text("导出文件") }
                FilledTonalButton({ pick { open.launch(arrayOf("*/*")) } }, enabled = !busy) { Text("导入文件") }
                TextButton({ input = true }, enabled = !busy) { Text("输入") }
            }
            Text("可导入原生 JSON、上游设置 JSON 和数据 ZIP。只使用所选文件的临时授权。")
            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            Text("WebDAV", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!upstream, { upstream = false; status = null }, enabled = !busy, label = { Text("原生备份") })
                FilterChip(upstream, { upstream = true; status = null }, enabled = !busy, label = { Text("上游设置") })
            }
            if (upstream) Text(if (selection.settings) "只传输兼容设置。写入会替换上游同名文件，建议先下载保存。"
                else "需要先在备份内容中勾选本机设置才能上传。")
            OutlinedTextField(uri, { uri = it.take(500); status = null }, Modifier.fillMaxWidth(),
                label = { Text("地址") }, placeholder = { Text("https://dav.example.com/dav/") }, singleLine = true, enabled = !busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                supportingText = { Text("仅支持 https 地址") })
            OutlinedTextField(user, { user = it.take(200); status = null }, Modifier.fillMaxWidth(),
                label = { Text("用户") }, singleLine = true, enabled = !busy)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(password, { password = it.take(200); status = null }, Modifier.fillMaxWidth(),
                label = { Text("密码") }, singleLine = true, enabled = !busy,
                visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = { TextButton({ reveal = !reveal }) { Text(if (reveal) "隐藏" else "显示") } },
                supportingText = { Text("只保存在本机应用私有存储中") })
            OutlinedTextField(directory, { directory = it.take(300); status = null }, Modifier.fillMaxWidth(),
                label = { Text("路径") }, singleLine = true, enabled = !busy,
                supportingText = { Text("备份保存在该路径下的 $WEBDAV_APP_FOLDER 文件夹，文件名 $name") })
            receipt?.let { outstanding ->
                Text("上次上传未确认。核对只会读取当前云端文件，忽略记录也不会删除云端文件。")
                Row {
                    TextButton({
                        val selectedConfig = config()
                        runIO({
                            app.library.verifyUpload(connect(selectedConfig), name, owner, outstanding)
                        }, remote = true) {
                            receipt = null
                            status = "已核对，云端内容与上次上传一致"
                        }
                    }, enabled = !busy) { Text("核对上次上传") }
                    TextButton({ forget = true }, enabled = !busy) { Text("忽略记录") }
                }
            }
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
                        val weak = existing != null && !strongTag(existing.etag)
                        requireBackup(!weak || existing?.modified != null,
                            "服务未提供强 ETag 或修改时间，无法安全覆盖，请换用新路径")
                        val format = if (upstream) BackupFormat.SETTINGS else BackupFormat.NATIVE
                        val chosen = selected()
                        val bytes = exportBackup(chosen, format)
                        val summary = if (upstream) "仅上传兼容设置，上游恢复时会清除其他设置" else
                            "上传所选设置和资料库（${chosen.settingCount} 项设置、${chosen.library.values.sumOf { it.size }} 条记录）" +
                                chosen.extras.kinds().joinToString("") { "、${it.label} ${chosen.extras.summary(it)}" }
                        val text = "$summary 到：\n${client.describe(name)}" + if (existing == null) "" else
                            "\n\n云端已有备份" + (existing.modified?.let { "（修改于 ${davTime(it)}）" } ?: "") + "，将被覆盖。"
                        val warning = if (weak) "\n服务仅支持按修改时间检查，同秒修改可能被覆盖。建议使用新路径。" else ""
                        WebDavPending.Upload(client, name, text + warning, bytes, existing)
                    }
                }, Modifier.weight(1f), enabled = !busy && uri.isNotBlank() && receipt == null && (!upstream || selection.settings)) { Text("备份设置") }
                FilledTonalButton({
                    remote { client ->
                        val migration = readMigration(client.download(name))
                        restore(migration, "从 WebDAV 恢复？")
                    }
                }, Modifier.weight(1f), enabled = !busy && uri.isNotBlank()) { Text("恢复设置") }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp))

            Spacer(Modifier.height(24.dp))
        } }
    }

    if (options) ExportOptions(selection, { options = false }) { selection = it; options = false }
    if (input) ImportText({ input = false }) { bytes -> input = false; preview { readMigration(bytes) } }
    if (exportMenu) AlertDialog({ exportMenu = false }, title = { Text("导出文件至本地") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("文件未加密，请妥善保管。上游兼容格式只含可转换的数据，在上游恢复会重置其他设置。")
            TextButton({ save(BackupFormat.NATIVE) }) { Text("原生 JSON（所选内容）") }
            TextButton({ save(BackupFormat.SETTINGS) }, enabled = selection.settings) { Text("上游设置 JSON") }
            TextButton({
                exportMenu = false
                runIO({
                    val bytes = exportBackup(selected(), BackupFormat.SETTINGS)
                    requireBackup(bytes.size < 256 * 1024, "设置过大，请改用文件导出")
                    bytes.toString(Charsets.UTF_8)
                }) { text ->
                    status = try {
                        val clipboard = app.getSystemService(ClipboardManager::class.java)
                        clipboard!!.setPrimaryClip(ClipData.newPlainText("PiliPlus 设置", text))
                        "已复制兼容设置，请留意剪贴板隐私"
                    } catch (_: Exception) {
                        "无法访问剪贴板，请使用文件导出"
                    }
                }
            }, enabled = selection.settings) { Text("复制上游设置到剪贴板") }
            TextButton({ save(BackupFormat.ARCHIVE) }, enabled = selection.settings || Shelf.QUERY in selection.shelves || selection.extras.isNotEmpty()) {
                Text("上游 ZIP（设置、搜索历史和另选数据）")
            }
        }
    }, confirmButton = { TextButton({ exportMenu = false }) { Text("取消") } })

    if (showUndo) undo?.let { (original, restored) ->
        AlertDialog({ if (!busy) showUndo = false }, title = { Text("撤销上次恢复？") },
            text = { Text("将还原上次所选分类。若这些数据已更改，将取消撤销以保留新内容。") },
            dismissButton = { TextButton({ showUndo = false }, enabled = !busy) { Text("取消") } },
            confirmButton = { TextButton({
                showUndo = false
                runIO({ app.applyBackup(original, restored, owner) }) {
                    undo = null
                    status = "已撤销上次恢复"
                }
            }, enabled = !busy) { Text("确认撤销") } })
    }

    if (forget) receipt?.let { outstanding ->
        AlertDialog({ forget = false }, title = { Text("忽略本机上传记录？") },
            text = { Text("将无法再核对这次上传。请先下载检查，云端文件不会改变。") },
            dismissButton = { TextButton({ forget = false }) { Text("取消") } },
            confirmButton = { TextButton({
                forget = false
                runIO({ app.library.dismissUpload(outstanding) }) {
                    receipt = null
                    status = "已忽略记录，未改动云端文件"
                }
            }) { Text("确认忽略") } })
    }

    when (val action = pending) {
        is WebDavPending.Upload -> AlertDialog({ pending = null }, title = { Text("备份到 WebDAV？") },
            text = { Text(action.text, Modifier.verticalScroll(rememberScrollState())) },
            dismissButton = { TextButton({ pending = null }) { Text("取消") } },
            confirmButton = { TextButton({
                pending = null
                runIO({
                    app.library.uploadBackup(action.client, action.name, owner, action.bytes, action.existing)
                }, remote = true) { status = "备份成功，已回读校验" }
            }) { Text("备份") } })
        is WebDavPending.Restore -> RestorePreview(action.migration, action.before, action.title, busy, { pending = null }) { planned ->
            runIO({ app.applyBackup(planned, action.before, owner = owner) }) {
                undo = action.before.scopeOf(planned) to planned
                pending = null
                status = "恢复成功。主题等部分设置在重新打开应用后生效。"
            }
        }
        null -> Unit
    }
}

private fun davTime(millis: Long): String =
    java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(millis))
