package com.example.piliplus.nativeapp

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.util.AtomicFile
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

internal enum class OfflineState { QUEUED, PAUSED, FAILED, READY }

internal data class OfflineItem(
    val bvid: String, val cid: Long, val title: String, val part: String, val quality: Int,
    val state: OfflineState = OfflineState.QUEUED, val error: String = "",
    val size: Long = 0, val position: Long = 0
) {
    init {
        require(videoId(bvid) == bvid && cid > 0 && quality in listOf(16, 32, 64, 80))
    }

    val key get() = "$bvid-$cid"
    fun json() = JSONObject().put("bvid", bvid).put("cid", cid).put("title", title)
        .put("part", part).put("quality", quality).put("state", state.name)
        .put("error", error).put("size", size).put("position", position)

    constructor(data: JSONObject) : this(data.getString("bvid"), data.getLong("cid"),
        data.getString("title"), data.getString("part"), data.getInt("quality"),
        OfflineState.valueOf(data.getString("state")), data.getString("error"),
        data.getLong("size"), data.getLong("position"))
}

internal data class OfflineSnapshot(
    val items: List<OfflineItem> = emptyList(), val wifiOnly: Boolean = true,
    val active: String? = null, val bytes: Long = 0, val total: Long = 0,
    val free: Long = 0, val warning: String = ""
)

// One owner for queue transitions. The worker only writes its own media and validator.
// A running task remains QUEUED on disk until the complete file passes verification.
internal class OfflineQueue(
    private val root: File,
    private val network: (Boolean) -> Network?,
    private val client: (Network) -> OkHttpClient = ::offlineClient,
    private val free: () -> Long = { root.usableSpace }
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val events = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val index = AtomicFile(root.resolve("queue.json"))
    private val mutable = MutableStateFlow(OfflineSnapshot())
    val snapshot = mutable.asStateFlow()
    private val current get() = mutable.value
    private var transfer: OfflineTransfer? = null
    private var worker: Job? = null
    private var bound: Network? = null
    private val initialized = CompletableDeferred<Unit>()

    init {
        scope.launch {
            try {
                check(root.isDirectory || root.mkdirs())
                val saved = try { JSONObject(String(index.readFully())) }
                    catch (_: java.io.FileNotFoundException) { JSONObject() }
                val items = saved.list("items").map { data ->
                    val item = OfflineItem(data)
                    if (item.state == OfflineState.READY && !intact(item))
                        item.copy(state = OfflineState.FAILED, error = "缓存文件缺失或大小异常")
                    else item
                }
                mutable.value = OfflineSnapshot(items, saved.optBoolean("wifi", true), free = free())
                initialized.complete(Unit)
            } catch (_: Exception) {
                mutable.value = current.copy(warning = "无法读取缓存队列，检查存储后重启应用")
                initialized.complete(Unit)
                events.close()
                return@launch
            }
            events.send { }
            for (action in events) {
                try {
                    action()
                    pump()
                } catch (_: Exception) {
                    mutable.value = current.copy(warning = "缓存操作失败，请检查存储空间后重试")
                }
            }
        }
    }

    fun watch(manager: ConnectivityManager) {
        manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = changed()
            override fun onLost(network: Network) = changed()
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = changed()
        })
    }

    private fun post(action: suspend () -> Unit) { events.trySend(action) }
    fun changed() = post { mutable.value = current.copy(free = free()) }

    private fun save(items: List<OfflineItem>, wifi: Boolean = current.wifiOnly) {
        val json = JSONObject().put("wifi", wifi).put("items", JSONArray(items.map { it.json() }))
        val out = index.startWrite()
        try {
            out.write(json.toString().toByteArray())
            index.finishWrite(out)
        } catch (e: Exception) {
            index.failWrite(out)
            throw e
        }
        mutable.value = current.copy(items = items, wifiOnly = wifi, free = free(), warning = "")
    }

    fun enqueue(detail: Detail, parts: Set<Long>, quality: Int) = post {
        if (!detail.offlineAllowed) {
            mutable.value = current.copy(warning = "服务未授权离线缓存")
            return@post
        }
        val additions = detail.parts.mapIndexedNotNull { i, part ->
            if (part.cid !in parts) null else OfflineItem(detail.video.id, part.cid, detail.video.title,
                "P${i + 1} ${part.name}", quality)
        }
        save((current.items + additions).distinctBy { it.key })
    }

    fun wifi(only: Boolean) = post { save(current.items, only) }

    private fun update(key: String, change: (OfflineItem) -> OfflineItem) {
        save(current.items.map { if (it.key == key) change(it) else it })
    }

    fun pause(key: String) = post {
        update(key) { if (it.state == OfflineState.QUEUED) it.copy(state = OfflineState.PAUSED) else it }
        if (current.active == key) stop()
    }

    fun resume(key: String) = post {
        update(key) {
            if (it.state == OfflineState.READY) it else it.copy(state = OfflineState.QUEUED, error = "")
        }
    }

    fun remove(key: String) = post {
        val item = current.items.find { it.key == key } ?: return@post
        if (current.active == key) stop()
        if (!root.resolve(item.key).deleteRecursively()) {
            update(key) { it.copy(state = OfflineState.FAILED, error = "删除失败，请检查存储并再次删除") }
        } else save(current.items - item)
    }

    private fun file(item: OfflineItem) = root.resolve(item.key).resolve("media.mp4")
    private fun intact(item: OfflineItem) = item.size > 0 && file(item).length() == item.size

    suspend fun playback(key: String): Pair<String, Long> {
        initialized.await()
        // Read behind pending position writes when playback is reopened immediately.
        val pending = CompletableDeferred<OfflineItem?>()
        if (events.trySend { pending.complete(current.items.firstOrNull {
                it.key == key && it.state == OfflineState.READY
            }) }.isFailure) throw IOException("服务不可用，无法读取缓存队列")
        val item = pending.await()
        if (item == null || !intact(item)) {
            if (item != null) post {
                update(key) { it.copy(state = OfflineState.FAILED, error = "缓存文件缺失或大小异常") }
            }
            throw IOException("服务不可用或缓存已失效，请返回缓存列表重试")
        }
        return Uri.fromFile(file(item)).toString() to item.position
    }

    fun position(key: String, offset: Long) = post {
        update(key) { if (it.state == OfflineState.READY) it.copy(position = offset) else it }
    }

    private suspend fun stop() {
        transfer?.stop()
        worker?.cancelAndJoin()
        clearActive()
    }

    private fun clearActive() {
        transfer = null
        worker = null
        bound = null
        mutable.value = current.copy(active = null, bytes = 0, total = 0, free = free())
    }

    private suspend fun pump() {
        val available = network(current.wifiOnly)
        if (transfer != null && available != bound) stop()
        if (transfer != null || available == null) return
        val item = current.items.firstOrNull { it.state == OfflineState.QUEUED } ?: return
        val attempt = OfflineTransfer(client(available), free) { network(current.wifiOnly) == available }
        transfer = attempt
        bound = available
        mutable.value = current.copy(active = item.key)
        worker = scope.launch {
            val result = runCatching {
                val dir = root.resolve(item.key)
                if (!dir.isDirectory && !dir.mkdirs()) throw OfflineError("无法创建缓存目录")
                attempt.download(item, dir) { bytes, total ->
                    post {
                        if (transfer === attempt)
                            mutable.value = current.copy(bytes = bytes, total = total, free = free())
                    }
                }
            }
            post {
                if (transfer !== attempt) return@post
                clearActive()
                val error = result.exceptionOrNull()
                if (error != null && available != network(current.wifiOnly)) return@post
                update(item.key) {
                    if (error == null) it.copy(state = OfflineState.READY, size = result.getOrThrow())
                    else it.copy(state = OfflineState.FAILED, error = when (error) {
                        is OfflineError -> error.message!!
                        is IOException -> when {
                            error.message?.startsWith("接口") == true ->
                                error.message!!.substringBefore(" · ") + "，请检查权限或稍后重试"
                            else -> error.readable()
                        }
                        else -> "缓存失败，媒体信息异常"
                    })
                }
            }
        }
    }

    internal suspend fun shutdown() {
        transfer?.stop()
        scope.coroutineContext.job.cancelAndJoin()
    }
}
