package com.example.piliplus.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

// MEMBER_SPACE 音频 is itemType 3 with the au id as both oid and subId. Never send
// actions against the associated MV or infer the viewer's likes from public counts.
private fun AudioSong.playItem(): ByteArray {
    require(id > 0)
    return ImProto().number(1, 3).number(3, id).packed(4, id).bytes()
}

internal data class AudioReaction(val liked: Boolean, val coins: Int, val favorite: Boolean, val maximum: Int,
                                  val meta: ListenerMetadata? = null)

internal data class ListenerMetadata(val title: String, val author: String, val intro: String, val category: String,
                                     val likes: Long, val coins: Long, val favorites: Long, val shares: Long)
internal enum class AudioIntent(val title: String) {
    LIKE("点赞"), UNLIKE("取消点赞"), COIN("投币"), TRIPLE("一键三连")
}

internal fun AccountApi.audioReaction(session: Session, song: AudioSong): AudioReaction {
    require(song.uid > 0)
    val payload = ImProto().number(1, 1).number(2, song.uid).data(3, song.playItem()).bytes()
    val response = inboxAudio(session, InboxAudioRpc.PLAYLIST, payload)
    for (raw in response.all(4)) {
        val detail = ImFields(raw)
        val item = detail.all(1).singleOrNull()?.let(::ImFields) ?: continue
        if (item.number(1) != 3L || item.number(3) != song.id) continue
        val stat = detail.all(5).singleOrNull()?.let(::ImFields) ?: continue
        val arc = detail.all(2).singleOrNull()?.let(::ImFields)
        val author = detail.all(4).singleOrNull()?.let(::ImFields)
        if (arc != null && arc.number(1) !in listOf(0L, song.id)) continue
        if (author != null && author.number(1) !in listOf(0L, song.uid)) continue
        val maximum = if (arc?.number(10) == 2L) 1 else 2
        val meta = arc?.let { ListenerMetadata(it.string(2), author?.string(2).orEmpty(), it.string(4),
            it.string(7), stat.number(1), stat.number(2), stat.number(3), stat.number(5)) }
        return AudioReaction(stat.number(7) == 1L, if (stat.number(8) == 1L) maximum else 0,
            stat.number(9) == 1L, maximum, meta)
    }
    throw AccountFailure("未读取到当前音频的互动状态")
}

internal fun AccountApi.reactToAudio(session: Session, song: AudioSong, before: AudioReaction,
                                     action: AudioIntent, amount: Int = 1, withLike: Boolean = false): AudioReaction {
    val payload = ImProto().data(1, song.playItem())
    return when (action) {
        AudioIntent.LIKE, AudioIntent.UNLIKE -> {
            val like = action == AudioIntent.LIKE
            require(like != before.liked)
            inboxAudio(session, InboxAudioRpc.THUMB, payload.number(2, if (like) 0 else 1).bytes())
            before.copy(liked = like)
        }
        AudioIntent.COIN -> {
            require(amount in 1..2 && before.coins + amount <= before.maximum)
            inboxAudio(session, InboxAudioRpc.COIN,
                payload.number(2, amount.toLong()).number(3, if (withLike) 1 else 0).bytes())
            before.copy(liked = before.liked || withLike, coins = before.coins + amount)
        }
        AudioIntent.TRIPLE -> {
            val reply = inboxAudio(session, InboxAudioRpc.TRIPLE, payload.bytes())
            before.copy(liked = before.liked || reply.number(2) == 1L,
                coins = if (reply.number(3) == 1L) before.maximum else before.coins,
                favorite = before.favorite || reply.number(4) == 1L)
        }
    }
}

@Composable
internal fun AudioReactions(song: AudioSong, open: Open) {
    val app = LocalApp.current
    val active = signedIn()
    key(active, song.id) {
        val authorized = active?.session?.canUseApp() == true
        var state by remember { mutableStateOf<AudioReaction?>(null) }
        var attempt by remember { mutableIntStateOf(0) }
        var error by remember { mutableStateOf<String?>(null) }
        var dialog by remember { mutableStateOf<AudioIntent?>(null) }
        LaunchedEffect(attempt, authorized) {
            if (active != null && authorized) {
                error = null
                try {
                    state = withContext(Dispatchers.IO) { app.accounts.inboxRequest(active) { audioReaction(it, song) } }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = e.readable()
                }
            }
        }
        val current = state
        val ready = !authorized || current != null
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically) {
            val thumb = if (current?.liked == true) AudioIntent.UNLIKE else AudioIntent.LIKE
            val full = current != null && current.coins >= current.maximum
            TextButton({ dialog = thumb }, enabled = ready) { Text(thumb.title) }
            TextButton({ dialog = AudioIntent.COIN }, enabled = ready && !full) {
                Text(if (full) "已投币" else "投币")
            }
            TextButton({ dialog = AudioIntent.TRIPLE }, enabled = ready && !full) { Text("一键三连") }
            AudioFavButton(song, open, current?.favorite == true)
        }
        current?.meta?.let { info ->
            var details by remember { mutableStateOf(false) }
            TextButton({ details = true }) { Text("在线详情 · ${info.category.ifBlank { "音频" }}") }
            if (details) AlertDialog({ details = false }, title = { Text(info.title.ifBlank { song.title }) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text(info.author.ifBlank { song.author })
                        Text("${info.likes} 赞 · ${info.coins} 硬币 · ${info.favorites} 收藏 · ${info.shares} 分享")
                        Text(info.intro.ifBlank { song.intro })
                    }
                }, confirmButton = { TextButton({ details = false }) { Text("关闭") } })
        }
        error?.let { reason ->
            TextButton({ attempt++ }) { Text("$reason · 重试") }
        }
        dialog?.let { action ->
            if (active == null) LoginNeeded(action.title, { dialog = null }, open)
            else if (!authorized) AlertDialog({ dialog = null }, title = { Text(action.title) },
                text = { Text("此操作需要有效的客户端登录") },
                dismissButton = { TextButton({ dialog = null }) { Text("取消") } },
                confirmButton = { TextButton({ dialog = null; open("login") }) { Text("前往登录") } })
            else if (current != null) AudioConfirmation(active, song, current, action, { dialog = null }) {
                state = it
                dialog = null
                val partial = action == AudioIntent.TRIPLE && (!it.liked || !it.favorite || it.coins == 0)
                app.note(if (partial) "三连未全部完成，请核对互动状态" else "${action.title}成功")
            }
        }
    }
}

@Composable
private fun AudioConfirmation(active: Active, song: AudioSong, state: AudioReaction, action: AudioIntent,
                              dismiss: () -> Unit, done: (AudioReaction) -> Unit) {
    val accounts = LocalApp.current.accounts
    val scope = rememberCoroutineScope()
    var amount by remember { mutableIntStateOf(1) }
    var like by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    AlertDialog({ if (!busy) dismiss() }, title = { Text(action.title) },
        text = {
            Column {
                Text(song.title, maxLines = 2)
                if (action == AudioIntent.COIN) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        for (n in 1..(state.maximum - state.coins)) {
                            FilterChip(amount == n, { amount = n }, { Text("$n 枚硬币") }, enabled = !busy)
                        }
                    }
                    if (!state.liked) Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(like, { like = it }, enabled = !busy)
                        Text("同时点赞")
                    }
                }
                if (action == AudioIntent.TRIPLE) Text("将点赞、收藏并投币，最多消耗 2 枚硬币")
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        dismissButton = { TextButton(dismiss, enabled = !busy) { Text("取消") } },
        confirmButton = {
            TextButton({
                if (!busy) {
                    busy = true
                    scope.launch {
                        try {
                            val result = withContext(Dispatchers.IO) {
                                accounts.inboxRequest(active) { reactToAudio(it, song, state, action, amount, like) }
                            }
                            done(result)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = e.readable() + "，请刷新确认结果"
                        } finally {
                            busy = false
                        }
                    }
                }
            }, enabled = !busy && error == null) { Text("确定") }
        })
}
