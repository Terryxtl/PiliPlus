package com.example.piliplus.nativeapp

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.ExoPlayer
import org.json.JSONObject
import kotlin.math.roundToInt
import kotlin.random.Random

// lib/http/dynamics.dart: an audio resource uses scene 5 with revs_id, not a dynamic ID.
internal fun AccountApi.repostAudio(session: Session, song: AudioSong, message: String) {
    require(song.id > 0 && message.length <= 500)
    val body = dynPublishBody(DynPublish(listOf(DynPart(message, DYN_PART_TEXT))), 0,
        System.currentTimeMillis() / 1000, Random.nextInt(1000, 10000))
    body.getJSONObject("dyn_req").put("scene", 5)
    body.put("web_repost_src", JSONObject().put("revs_id", JSONObject().put("dyn_type", 256).put("rid", song.id)))
    signedJson("/x/dynamic/feed/create/dyn", session, body, mapOf("platform" to "web",
        "x-bili-device-req-json" to """{"platform": "web", "device": "pc"}""",
        "x-bili-web-req-json" to """{"spm_id": "333.999"}"""))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AudioShare(song: AudioSong, open: Open) {
    val app = LocalApp.current
    val active = signedIn()
    key(active, song.id) {
        var menu by remember { mutableStateOf(false) }
        var repost by remember { mutableStateOf(false) }
        var comment by remember { mutableStateOf("") }
        var confirm by remember { mutableStateOf(false) }
        Box {
            IconButton({ menu = true }) { Icon(Icons.Default.Share, "分享音频") }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("复制链接") }, {
                    menu = false
                    app.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText(song.title, song.shareUrl))
                    app.note("链接已复制")
                })
                DropdownMenuItem({ Text("其它应用打开") }, { menu = false; app.external(song.shareUrl) })
                DropdownMenuItem({ Text("系统分享") }, {
                    menu = false
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, "${song.title} UP主: ${song.author} - ${song.shareUrl}")
                    }
                    app.startActivity(Intent.createChooser(send, "分享音频").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                })
                DropdownMenuItem({ Text("分享至动态") }, { menu = false; repost = true })
            }
        }
        if (repost) {
            if (active == null) LoginNeeded("分享至动态", { repost = false }, open)
            else if (!confirm) ModalBottomSheet(onDismissRequest = { repost = false },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
                Column(Modifier.fillMaxWidth().padding(16.dp).imePadding().verticalScroll(rememberScrollState())) {
                    Text("分享至动态", style = MaterialTheme.typography.titleMedium)
                    Text("${song.title} · au${song.id}", maxLines = 2)
                    OutlinedTextField(comment, { comment = it }, Modifier.fillMaxWidth(), maxLines = 5,
                        placeholder = { Text("转发附言") }, isError = comment.length > 500)
                    Text("${comment.length}/500", style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton({ repost = false }) { Text("取消") }
                        TextButton({ confirm = true }, enabled = comment.length <= 500) { Text("转发") }
                    }
                }
            }
            else ConfirmWrite("公开分享音频到动态？", "${song.title} · au${song.id}\n$comment", "确认转发",
                { confirm = false }, { app.accounts.scoped(active) { repostAudio(it, song, comment) } }) {
                comment = ""
                confirm = false
                repost = false
                app.note("转发成功")
            }
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun AudioPlayerInfo(player: ExoPlayer, position: Long, total: Long, song: AudioSong) {
    var show by remember { mutableStateOf(false) }
    IconButton({ show = true }) { Icon(Icons.Default.Info, "播放信息") }
    if (!show) return
    var volume by remember { mutableFloatStateOf(player.volume) }
    AlertDialog({ show = false }, title = { Text("播放信息") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${song.title} · " + (if (song.listener?.video == true) "av" else "au") + song.id)
            Text("${audioClock(position / 1000)} / ${audioClock(total / 1000)}")
            val format = player.audioFormat
            if (format != null) {
                listOfNotNull(format.sampleMimeType, format.codecs,
                    format.bitrate.takeIf { it > 0 }?.let { "${it / 1000} kbps" },
                    format.sampleRate.takeIf { it > 0 }?.let { "$it Hz" },
                    format.channelCount.takeIf { it > 0 }?.let { "$it 声道" }
                ).forEach { Text(it) }
            } else Text("尚未获取音轨信息")
            Text("播放器音量 ${(volume * 100).roundToInt()}%")
            Slider(volume, { volume = it; player.volume = it })
        }
    }, confirmButton = { TextButton({ show = false }) { Text("关闭") } })
}
