package com.example.piliplus.nativeapp

import android.net.Uri
import android.util.JsonReader
import android.util.JsonToken
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import java.io.ByteArrayInputStream
import java.io.InputStream
import kotlinx.coroutines.*
import org.json.JSONArray

// The upstream "search" file is only a JSON array, newest first. No settings or owner ID.
internal fun readSearchWords(stream: InputStream): List<String> {
    val bytes = stream.readNBytesCompat(65537)
    require(bytes.size <= 65536)
    val words = linkedSetOf<String>()
    JsonReader(ByteArrayInputStream(bytes).reader(Charsets.UTF_8)).use { json ->
        json.beginArray()
        while (json.hasNext()) {
            require(json.peek() == JsonToken.STRING)
            val word = json.nextString().trim()
            require(word.length in 1..200 && word.none(Char::isISOControl))
            words += word
        }
        json.endArray()
        require(json.peek() == JsonToken.END_DOCUMENT && words.isNotEmpty())
    }
    return words.toList()
}

internal fun Library.replaceSearchWords(owner: Long, words: List<String>) {
    require(words.isNotEmpty())
    backupTransaction {
        remove(Shelf.QUERY, owner = owner)
        words.take(30).asReversed().forEach { put(Shelf.QUERY, Entry(it, it), owner = owner) }
    }
}

@Composable
internal fun SearchHistoryFiles(owner: Long, reload: () -> Unit) {
    val app = LocalApp.current
    val identity by app.accounts.state.collectAsState()
    if (identity is Identity.Checking) return
    key(identity, owner) {
        val expected = identity
        var menu by remember { mutableStateOf(false) }
        var pending by remember { mutableStateOf<List<String>?>(null) }
        var picking by remember { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        fun checkOwner() {
            check(app.accounts.state.value === expected && !AppSettings.incognito.read(app.prefs))
            check(((expected as? Identity.Signed)?.account?.profile?.mid ?: 0L) == owner)
        }
        fun <T> run(block: () -> T, ok: (T) -> Unit) {
            busy = true
            scope.launch {
                try {
                    val value = withContext(Dispatchers.IO) { checkOwner(); block() }
                    checkOwner()
                    ok(value)
                } catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { app.note("搜索记录读写失败，请检查文件格式、存储授权或账号状态") }
                finally { busy = false }
            }
        }
        fun accepted(uri: Uri?): Boolean {
            val valid = picking && uri?.scheme == "content"
            picking = false
            return valid
        }
        val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (accepted(uri) && uri != null) run({
                checkNotNull(app.contentResolver.openInputStream(uri)).use(::readSearchWords)
            }) { pending = it }
        }
        val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (accepted(uri) && uri != null) run({
                val bytes = JSONArray(app.library.list(Shelf.QUERY, owner).map { it.title }).toString().toByteArray()
                checkOwner()
                checkNotNull(app.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            }) { app.note("已导出本机搜索历史") }
        }
        fun pick(action: () -> Unit) {
            menu = false
            picking = true
            try { action() } catch (_: Exception) { picking = false; app.note("无法打开系统文件选择器") }
        }
        IconButton({ menu = true }, enabled = !busy && !picking) {
            Icon(Icons.Default.MoreVert, "导入/导出历史记录")
        }
        if (menu) AlertDialog({ menu = false }, title = { Text("本机搜索历史") }, text = {
            Column {
                Text("仅处理当前账号。导出文件为明文 JSON，请妥善保管。")
                TextButton({ pick { open.launch(arrayOf("application/json", "text/plain")) } }) { Text("导入历史记录") }
                TextButton({ pick { save.launch("search.json") } }) { Text("导出历史记录") }
            }
        }, confirmButton = { TextButton({ menu = false }) { Text("取消") } })
        pending?.let { words ->
            AlertDialog({ pending = null }, title = { Text("替换本机搜索历史？") },
                text = { Text("读到 ${words.size} 条，按文件顺序保留前 ${minOf(30, words.size)} 条，将替换当前账号已有记录。") },
                confirmButton = { TextButton({
                    pending = null
                    run({ app.library.replaceSearchWords(owner, words) }) { reload(); app.note("已导入搜索历史") }
                }) { Text("确认替换") } },
                dismissButton = { TextButton({ pending = null }) { Text("取消") } })
        }
    }
}
