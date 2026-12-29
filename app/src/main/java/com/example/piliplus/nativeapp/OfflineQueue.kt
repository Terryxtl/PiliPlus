package com.example.piliplus.nativeapp

import android.net.Network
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
    val size: Long = 0, val position: Long = 0,
    val options: OfflineOptions = OfflineOptions(), val audioSize: Long = 0, val captionSize: Long = 0,
    val downloaded: Long = 0, val expected: Long = 0,
    val episode: OfflineEpisode? = null, val segments: List<OfflineSegment> = emptyList(),
    val dmSize: Long = 0, val retries: Int = 0, val retryAt: Long = 0,
    val metadata: OfflineMetadata = OfflineMetadata()
) {
    init {
        require((videoId(bvid) == bvid || episode != null && bvid.isEmpty()) && cid > 0 && quality in offlineLevels)
        require(segments.isEmpty() || segments.size in 2..256 && options.format == OfflineFormat.MP4 &&
            segments.sumOf { it.size } == size - captionSize - dmSize - audioSize)
    }

    val videoSize get() = size - audioSize - captionSize - dmSize
    val page get() = part.substringBefore(' ').removePrefix("P").toIntOrNull()?.coerceAtLeast(1) ?: 1
    val link get() = episode?.url ?: "${REFERER}video/$bvid/?p=$page&cid=$cid"
    val group get() = episode?.group ?: bvid
    val key get() = if (episode == null) "$bvid-$cid" else "$group-${episode.id}-$cid"
    fun online(seek: Long = 0) = when (episode?.kind) {
        OfflineKind.COURSE -> episode.url
        OfflineKind.SEASON -> "ep:${episode.id}?seek=$seek"
        null -> "$bvid?cid=$cid&seek=$seek"
    }
    fun json() = JSONObject().put("bvid", bvid).put("cid", cid).put("title", title)
        .put("part", part).put("quality", quality).put("state", state.name)
        .put("format", options.format.name).put("audioId", options.audioId).put("subtitles", options.subtitles)
        .put("codec", options.codec.name).put("danmaku", options.danmaku).put("dmSize", dmSize)
        .put("metadata", metadata.json()).put("chapters", options.chapters)
        .put("episode", episode?.json()).put("segments", JSONArray(segments.map { it.json() }))
        .put("retries", retries).put("retryAt", retryAt)
        .put("audioSize", audioSize).put("captionSize", captionSize)
        .put("error", error).put("size", size).put("position", position)

    constructor(data: JSONObject) : this(data.getString("bvid"), data.getLong("cid"),
        data.getString("title"), data.getString("part"), data.getInt("quality"),
        OfflineState.valueOf(data.getString("state")), data.getString("error"),
        data.getLong("size"), data.getLong("position"),
        OfflineOptions(OfflineFormat.valueOf(data.optString("format", "MP4")), data.optInt("audioId"),
            data.optBoolean("subtitles"), VideoCodec.valueOf(data.optString("codec", "AVC")),
            data.optBoolean("danmaku"), data.optBoolean("chapters")), data.optLong("audioSize"), data.optLong("captionSize"),
        episode = data.optJSONObject("episode")?.let(::OfflineEpisode),
        segments = data.list("segments").map { OfflineSegment(it.getLong("size"), it.getLong("duration")) },
        dmSize = data.optLong("dmSize"), retries = data.optInt("retries"), retryAt = data.optLong("retryAt"),
        metadata = OfflineMetadata(data.obj("metadata")))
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
    private val free: () -> Long = { root.usableSpace },
    private val account: () -> Active? = { null },
    private val retryDelay: Long = 5_000,
    private val selectedOwner: () -> Boolean = { true }
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val events = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val index = AtomicFile(root.resolve("queue.json"))
    private val mutable = MutableStateFlow(OfflineSnapshot())
    val snapshot = mutable.asStateFlow()
    private val current get() = mutable.value
    @Volatile private var closing = false
    @Volatile private var transfer: OfflineTransfer? = null
    private var worker: Job? = null
    private var bound: Network? = null
    private var boundAccount: Active? = null
    private var boundSession: Session? = null
    private var wake: Job? = null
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
                    else item.withProgress()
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

    suspend fun ready() = initialized.await()

    suspend fun flush() {
        val saved = CompletableDeferred<Unit>()
        if (events.trySend { saved.complete(Unit) }.isSuccess) saved.await()
    }

    private fun post(action: suspend () -> Unit) { events.trySend(action) }
    private fun editQueue(action: suspend () -> Unit) = post { if (selectedOwner()) action() }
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

    fun enqueue(detail: Detail, parts: Set<Long>, quality: Int, options: OfflineOptions = OfflineOptions(),
                catalog: CacheCatalog? = null) = editQueue {
        if (!detail.offlineAllowed) {
            mutable.value = current.copy(warning = "服务未授权离线缓存")
            return@editQueue
        }
        val additions = detail.parts.mapIndexedNotNull { i, part ->
            if (part.cid !in parts) return@mapIndexedNotNull null
            val episode = catalog?.episodes?.singleOrNull { it.cid == part.cid }
            if (catalog != null && episode == null) return@mapIndexedNotNull null
            OfflineItem(episode?.bvid ?: detail.video.id, part.cid, detail.video.title,
                "P${episode?.number ?: (i + 1)} ${part.name}", quality, options = options, episode = episode?.target)
        }
        save((current.items + additions).distinctBy { it.key })
    }

    fun wifi(only: Boolean) = editQueue { save(current.items, only) }

    private fun update(key: String, change: (OfflineItem) -> OfflineItem) {
        save(current.items.map { if (it.key == key) change(it) else it })
    }

    fun pause(key: String) = pause(setOf(key))
    fun pause(keys: Set<String>) = editQueue {
        if (current.active in keys) stop()
        save(current.items.map {
            if (it.key in keys && it.state == OfflineState.QUEUED) it.copy(state = OfflineState.PAUSED).withProgress()
            else it
        })
    }

    fun resume(key: String) = resume(setOf(key))
    fun resume(keys: Set<String>) = editQueue {
        save(current.items.map {
            if (it.key in keys && it.state != OfflineState.READY) it.copy(state = OfflineState.QUEUED, retries = 0, retryAt = 0, error = "")
            else it
        })
    }

    // Move ahead of pending jobs without interrupting a transfer in progress.
    fun prioritize(key: String) = editQueue {
        val item = current.items.firstOrNull { it.key == key && it.state == OfflineState.QUEUED }
            ?: return@editQueue
        if (key == current.active) return@editQueue
        val rest = current.items - item
        val first = rest.indexOfFirst { it.state == OfflineState.QUEUED && it.key != current.active }
        if (first >= 0) save(rest.toMutableList().apply { add(first, item) })
    }

    fun restart(keys: Set<String>) = editQueue {
        if (current.active in keys) stop()
        save(current.items.map {
            when {
                it.key !in keys || it.state == OfflineState.READY -> it
                !root.resolve(it.key).deleteRecursively() ->
                    it.copy(state = OfflineState.FAILED, error = "无法清理断点，请检查存储")
                else -> it.copy(state = OfflineState.QUEUED, retries = 0, retryAt = 0, error = "", downloaded = 0, expected = 0)
            }
        })
    }

    fun remove(key: String) = remove(setOf(key))
    fun remove(keys: Set<String>) = editQueue {
        if (current.active in keys) stop()
        save(current.items.mapNotNull {
            when {
                it.key !in keys -> it
                root.resolve(it.key).deleteRecursively() -> null
                else -> it.copy(state = OfflineState.FAILED, error = "删除失败，请检查存储并再次删除")
            }
        })
    }

    private fun OfflineItem.withProgress(): OfflineItem {
        if (state == OfflineState.READY) return this
        val dir = root.resolve(key)
        val total = runCatching { dir.resolve("total").readText().toLong() }.getOrDefault(0)
        return copy(downloaded = dir.listFiles().orEmpty().filter { it.name.endsWith(".mp4") || it.name == "audio.m4a" }
            .sumOf { it.length() },
            expected = total)
    }

    private fun intact(item: OfflineItem): Boolean {
        val dir = root.resolve(item.key)
        val videos = item.segments.map { it.size }.ifEmpty { listOf(item.videoSize) }
        return item.size > 0 &&
            (item.options.format == OfflineFormat.AUDIO || videos.indices.all {
                videos[it] > 0 && dir.resolve(mediaName(it)).length() == videos[it]
            }) &&
            (item.dmSize == 0L || dir.resolve("danmaku.json").length() == item.dmSize) &&
            (item.options.format == OfflineFormat.MP4 || item.audioSize > 0 && dir.resolve("audio.m4a").length() == item.audioSize) &&
            (item.captionSize == 0L || dir.resolve("captions.json").length() == item.captionSize)
    }

    suspend fun playback(key: String): Pair<String, Long> = media(key).let { it.stream.urls.first() to it.position }

    suspend fun media(key: String): OfflinePlayback {
        initialized.await()
        // Read behind pending position writes when playback is reopened immediately.
        val pending = CompletableDeferred<OfflineItem?>()
        if (events.trySend { pending.complete(current.items.firstOrNull {
                it.key == key && it.state == OfflineState.READY
            }) }.isFailure) throw IOException("服务不可用，无法读取缓存队列")
        val item = pending.await()
        if (!selectedOwner()) throw OfflineError("服务不可用，缓存账号已切换")
        if (item == null || !intact(item)) {
            if (item != null) post {
                update(key) { it.copy(state = OfflineState.FAILED, error = "缓存文件缺失或大小异常") }
            }
            throw IOException("服务不可用或缓存已失效，请返回缓存列表重试")
        }
        val dir = root.resolve(item.key)
        fun local(name: String) = Uri.fromFile(dir.resolve(name)).toString()
        val audio = if (item.audioSize > 0) local("audio.m4a") else null
        val videos = when {
            item.segments.isNotEmpty() -> item.segments.indices.map { local(mediaName(it)) }
            item.videoSize > 0 -> listOf(local("media.mp4"))
            else -> emptyList()
        }
        val subtitles = if (item.captionSize > 0) dir.resolve("captions.json").cachedCaptions() else emptyList()
        val dm = if (item.dmSize > 0) dir.resolve("danmaku.json").cachedDanmaku() else emptyList()
        if (!selectedOwner()) throw OfflineError("服务不可用，缓存账号已切换")
        return OfflinePlayback(Stream(videos.ifEmpty { listOf(checkNotNull(audio)) }, audio.takeIf { videos.isNotEmpty() },
            item.quality, emptyList(), lengths = item.segments.map { it.duration }), item.position, subtitles, dm)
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
        boundAccount = null
        boundSession = null
        mutable.value = current.copy(active = null, bytes = 0, total = 0, free = free(),
            items = current.items.map { if (it.key == current.active) it.withProgress() else it })
    }

    private suspend fun pump() {
        if (closing) return
        val active = account()
        val session = active?.session
        val available = if (selectedOwner()) network(current.wifiOnly) else null
        if (transfer != null && (available != bound || active !== boundAccount || session !== boundSession)) stop()
        if (transfer != null || available == null) return
        wake?.cancel()
        val now = System.currentTimeMillis()
        val pending = current.items.filter { it.state == OfflineState.QUEUED }
        val item = pending.firstOrNull { it.retryAt <= now || it.retryAt > now + 60_000 }
        if (item == null) {
            val earliest = pending.minOfOrNull { it.retryAt } ?: return
            wake = scope.launch { delay(earliest - now); changed() }
            return
        }
        boundAccount = active
        boundSession = session
        fun valid() = selectedOwner() && account() === active && active?.session === session &&
            network(current.wifiOnly) == available
        val attempt = OfflineTransfer(client(available), free, session) {
            valid()
        }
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
                if (closing || transfer !== attempt) return@post
                clearActive()
                val error = result.exceptionOrNull()
                if (!valid()) return@post
                update(item.key) {
                    if (error == null) {
                        val files = result.getOrThrow()
                        it.copy(state = OfflineState.READY, size = files.total, audioSize = files.audio,
                            captionSize = files.captions, downloaded = 0, expected = 0, segments = files.segments,
                            dmSize = files.dm, metadata = files.metadata, retries = 0, retryAt = 0, error = "")
                    } else if (error.transientDownload() && it.retries < 3) {
                        it.copy(retries = it.retries + 1,
                            retryAt = System.currentTimeMillis() + retryDelay * (1L shl it.retries))
                    }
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

    private fun Throwable.transientDownload() = this is java.net.SocketTimeoutException ||
        this is java.net.ConnectException || this is java.net.UnknownHostException ||
        this is OfflineError && listOf(500, 502, 503, 504).any { message?.startsWith("服务返回 HTTP $it") == true }

    internal suspend fun shutdown() {
        // A blocked read may return immediately after stop(). Its cancellation must
        // never persist FAILED and skip the interrupted item on the next launch.
        closing = true
        transfer?.stop()
        scope.coroutineContext.job.cancelAndJoin()
    }
}
