package com.example.piliplus.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.Player

// Port of lib/pages/video/send_danmaku: input with a 100 character limit, font size, position
// (滚动/顶部/底部) and colour, sent at the current playback time after the user confirms.

/**
 * Danmaku sent from this player, drawn at once on top of the loaded list. Keep one per player
 * (`remember(player) { SentBullets() }`) and pass it to both [DanmakuSendButton] and the overlay.
 */
class SentBullets {
    internal val items = mutableStateListOf<Bullet>()
    fun add(bullet: Bullet) { items.add(bullet) }
}

/** Loaded and sent bullets in time order. The sort is stable, so a loaded bullet stays before a sent one at the same time. */
internal fun mergeSent(loaded: List<Bullet>, sent: List<Bullet>): List<Bullet> =
    if (sent.isEmpty()) loaded else (loaded + sent).sortedBy(Bullet::ms)

/** The overlay's list with this player's sent bullets merged in; recomputed only when either changes. */
@Composable
fun withSent(loaded: List<Bullet>, sent: SentBullets?): List<Bullet> {
    val own = sent?.items
    val count = own?.size ?: 0
    return remember(loaded, count) { if (own == null || count == 0) loaded else mergeSent(loaded, own.toList()) }
}

/** Draft text and style, kept while the player lives, like the original's savedDanmaku and dmConfig. */
class DanmakuSendState {
    var text by mutableStateOf("")
    var mode by mutableIntStateOf(1)
    var size by mutableIntStateOf(25)
    var color by mutableIntStateOf(0xFFFFFF)
}

internal fun danmakuTime(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return "${seconds / 60}:" + (seconds % 60).toString().padStart(2, '0')
}

/** The 发弹幕 button for the player controls. Pauses while the sheet is open and resumes afterwards. */
@Composable
fun DanmakuSendButton(cid: Long, bvid: String, player: Player, sent: SentBullets) {
    DanmakuSendEntry(cid, bvid,
        position = { player.currentPosition.coerceAtLeast(0) },
        pause = { player.isPlaying.also { if (it) player.pause() } },
        resume = { player.play() },
        sent = sent::add)
}

@Composable
internal fun DanmakuSendEntry(cid: Long, bvid: String, position: () -> Long, pause: () -> Boolean,
                              resume: () -> Unit, sent: (Bullet) -> Unit) {
    val active = signedIn()
    val state = remember(cid) { DanmakuSendState() }
    var open by remember { mutableStateOf(false) }
    var resumeAfter by remember { mutableStateOf(false) }
    var explain by remember { mutableStateOf(false) }
    val close = {
        open = false
        if (resumeAfter) resume()
        resumeAfter = false
    }
    TextButton({
        if (active == null) explain = true
        else {
            resumeAfter = pause()
            open = true
        }
    }) { Text("发弹幕") }
    if (explain) AlertDialog({ explain = false }, title = { Text("发送弹幕") }, text = { Text("请先登录") },
        confirmButton = { TextButton({ explain = false }) { Text("知道了") } })
    // Signing out while the sheet is open closes it.
    LaunchedEffect(active) { if (active == null && open) close() }
    if (open && active != null) key(active) {
        DanmakuSendSheet(active, cid, bvid, state, position, close, sent)
    }
}

/**
 * The send panel. Nothing is sent until the user presses 发送 and then 确认发送. On failure the
 * server's reason shows and the typed text stays. On success [sent] gets the bullet to draw locally.
 */
@Composable
fun DanmakuSendSheet(active: Active, cid: Long, bvid: String, state: DanmakuSendState, position: () -> Long,
                     dismiss: () -> Unit, sent: (Bullet) -> Unit) {
    val app = LocalApp.current
    var pending by remember { mutableStateOf<DanmakuDraft?>(null) }
    var custom by remember { mutableStateOf(state.color !in DANMAKU_COLORS) }
    var customText by remember { mutableStateOf(danmakuColorLabel(state.color)) }
    val at = remember { position() }
    fun request() {
        val draft = DanmakuDraft(state.text.trim(), state.mode, state.size, state.color, position().coerceAtLeast(0))
        if (draft.valid()) pending = draft
    }
    Dialog({ if (pending == null) dismiss() }, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = ReadingWidth).fillMaxWidth().padding(16.dp),
            shape = MaterialTheme.shapes.large, tonalElevation = 6.dp) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("发送弹幕", style = MaterialTheme.typography.titleMedium)
                Text("将在 ${danmakuTime(at)} 处出现", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(state.text, { state.text = cleanDanmakuInput(it) }, Modifier.fillMaxWidth(),
                    singleLine = true, placeholder = { Text("输入弹幕内容") },
                    supportingText = { Text("${danmakuLength(state.text)}/$DANMAKU_LIMIT") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { request() }))
                // Preview on a dark strip, the way it shows over the video.
                Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Color(0xFF202020))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                    contentAlignment = if (state.mode == 1) Alignment.CenterStart else Alignment.Center) {
                    Text(state.text.ifBlank { "弹幕预览" }, color = Color(state.color or (0xff shl 24)),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = if (state.size == 18) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyLarge)
                }
                Text("弹幕字号")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((size, label) in DANMAKU_SIZES) FilterChip(state.size == size, { state.size = size }, { Text(label) })
                }
                Text("弹幕样式")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((mode, label) in DANMAKU_MODES) FilterChip(state.mode == mode, { state.mode = mode }, { Text(label) })
                }
                Text("弹幕颜色")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    for (color in DANMAKU_COLORS) {
                        val chosen = !custom && state.color == color
                        val label = danmakuColorLabel(color)
                        Box(Modifier.size(32.dp)
                            .border(2.dp, if (chosen) MaterialTheme.colorScheme.primary else Color.Transparent, RoundedCornerShape(8.dp))
                            .padding(3.dp).clip(RoundedCornerShape(6.dp)).background(Color(color or (0xff shl 24)))
                            .clickable {
                                custom = false
                                state.color = color
                                customText = label
                            }
                            .semantics {
                                contentDescription = "颜色 $label"
                                selected = chosen
                            })
                    }
                    FilterChip(custom, { custom = true }, { Text("自定义") })
                }
                if (custom) {
                    val parsed = parseDanmakuColor(customText)
                    OutlinedTextField(customText, {
                        customText = it.take(7)
                        parseDanmakuColor(customText)?.let { color -> state.color = color }
                    }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("自定义颜色（#RRGGBB）") },
                        isError = parsed == null,
                        supportingText = { if (parsed == null) Text("请输入六位十六进制颜色") })
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(dismiss) { Text("关闭") }
                    Button({ request() }, enabled = state.text.isNotBlank()) { Text("发送") }
                }
            }
        }
    }
    pending?.let { draft ->
        val mode = DANMAKU_MODES.firstOrNull { it.first == draft.mode }?.second.orEmpty()
        val size = DANMAKU_SIZES.firstOrNull { it.first == draft.fontSize }?.second.orEmpty()
        ConfirmWrite("发送这条弹幕？",
            "「${draft.message}」\n${danmakuTime(draft.progressMs)} · $mode · $size · ${danmakuColorLabel(draft.color)}",
            "确认发送", { pending = null }, {
                try {
                    app.accounts.scoped(active) { sendDanmaku(it, cid, bvid, draft) }
                } catch (e: AccountFailure) {
                    throw AccountFailure(danmakuSendError(e))
                }
            }, {
                pending = null
                sent(Bullet(draft.progressMs, draft.mode, draft.color or (0xff shl 24), draft.message))
                state.text = ""
                app.note("发送成功")
                dismiss()
            })
    }
}
