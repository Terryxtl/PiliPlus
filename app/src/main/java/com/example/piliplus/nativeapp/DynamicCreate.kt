package com.example.piliplus.nativeapp

import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

/**
 * 发布动态 ("dynamicCreate", "dynamicCreate:topic:<id>[:<name>]") and 转发动态 ("dynamicRepost:<id>").
 * Ported from upstream lib/pages/dynamics_create, dynamics_repost, dynamics_mention, dynamics_select_topic,
 * dynamics_create_vote and dynamics_create_reserve. Up to nine pictures come from the system photo picker and
 * are uploaded only after 发布 is confirmed; @, 话题, 投票 and 直播预约 open as sub-pages (a side pane on wide
 * windows). Nothing is sent until the page's own button and a confirmation.
 *
 * [emotePanel] is the hook for the shared emote panel: when given, a 表情 button shows it under the
 * toolbar and every emote it reports (for example "[doge]") is inserted at the cursor and sent as an emote.
 */
@Composable
internal fun DynamicCreatePage(
    route: String, open: Open, back: () -> Unit,
    emotePanel: (@Composable (insert: (String) -> Unit) -> Unit)? = null,
) {
    val parsed = dynCreateRoute(route)
    val repost = parsed is DynCreateRoute.Repost
    val active = signedIn()
    if (parsed == null || active == null) {
        Column(Modifier.fillMaxSize()) {
            Heading(if (repost) "转发动态" else "发布动态", back)
            if (parsed == null) Text("无效的地址", Modifier.padding(16.dp))
            else {
                Text("请先登录", Modifier.padding(16.dp))
                TextButton({ open("login") }, Modifier.padding(horizontal = 8.dp)) { Text("扫码登录") }
            }
        }
        return
    }
    key(active, route) {
        when (parsed) {
            is DynCreateRoute.Edit -> {
                val app = LocalApp.current
                Load(parsed.id, { app.socialRead(active) { dynamicDetail(it, parsed.id) } }) { post ->
                    if (!post.ownedBy(active.profile.mid) || post.id != parsed.id || !post.editable) {
                        Column { Heading("编辑动态", back); Text("此动态无法编辑", Modifier.padding(16.dp)) }
                    } else DynCreateEditor(active, DynCreateRoute.Create(), open, back, emotePanel, post)
                }
            }
            is DynCreateRoute.Create -> DynCreateEditor(active, parsed, open, back, emotePanel)
            is DynCreateRoute.Repost -> DynRepostEditor(active, parsed.id, open, back, emotePanel)
        }
    }
}

private enum class DynPicker { MENTION, TOPIC, VOTE, RESERVE }

/** Text, cursor and tokens of the editor; kept outside the editor so sub-pages can replace it on phones. */
internal data class DynMark(val start: Int, val token: DynToken) {
    val end get() = start + token.shown.length
}

// Tokens are ranges, not search terms: plain text that happens to match a poll title or handle
// must never become another attachment. Editing through a token removes only that token.
@Stable
internal class DynEditorState {
    private var marks by mutableStateOf(emptyList<DynMark>())
    private var fieldValue by mutableStateOf(TextFieldValue(""))
    val voteMark get() = marks.firstOrNull { it.token.type == DYN_PART_VOTE }

    var value: TextFieldValue
        get() = fieldValue
        set(next) {
            val before = fieldValue.text
            val after = next.text
            if (after != before && marks.isNotEmpty()) {
                val left = before.commonPrefixWith(after).length.coerceAtMost(next.selection.max)
                val right = before.drop(left).commonSuffixWith(after.drop(left)).length
                shift(left, before.length - right, after.length - before.length)
            }
            fieldValue = next
        }

    private fun shift(start: Int, end: Int, delta: Int) {
        marks = marks.mapNotNull {
            when {
                it.end <= start -> it
                it.start >= end -> it.copy(start = it.start + delta)
                else -> null
            }
        }
    }

    fun restore(parts: List<DynPart>, fallback: String) {
        val text = parts.joinToString("") { it.raw }.ifBlank { fallback }
        var cursor = 0
        marks = parts.mapNotNull {
            val start = cursor
            cursor += it.raw.length
            if (it.type == DYN_PART_TEXT || it.raw.isBlank()) null else DynMark(start, DynToken(it.raw, it.type, it.biz))
        }
        fieldValue = TextFieldValue(text, TextRange(text.length))
    }

    private fun insert(piece: String, token: DynToken, offset: Int = 0) {
        val start = value.selection.min
        val end = value.selection.max
        shift(start, end, piece.length - (end - start))
        fieldValue = TextFieldValue(value.text.replaceRange(start, end, piece), TextRange(start + piece.length))
        marks = (marks + DynMark(start + offset, token)).sortedBy { it.start }
    }

    fun mention(users: List<DynMentionUser>) = users.forEach { insert("@${it.name} ", dynMentionToken(it.name, it.uid)) }
    fun emote(text: String) { if (text.isNotBlank()) insert(text, dynEmoteToken(text)) }

    fun vote(title: String, id: Long, old: DynMark?) {
        val token = dynVoteToken(title, id)
        if (old != null && old in marks) {
            fieldValue = value.copy(selection = TextRange(old.start, old.end))
            insert(title, token)
        } else {
            val prefix = "我发起了一个投票 "
            insert(prefix + title + " ", token, prefix.length)
        }
    }

    fun contents(): List<DynPart> = buildList {
        var cursor = 0
        for (mark in marks) {
            if (mark.start > cursor) add(DynPart(value.text.substring(cursor, mark.start), DYN_PART_TEXT))
            with(mark.token) { add(DynPart(raw, type, biz)) }
            cursor = mark.end
        }
        if (cursor < value.text.length) add(DynPart(value.text.substring(cursor), DYN_PART_TEXT))
    }
}

/** Editor beside a picker on two-pane windows; on others the picker takes the page while it is open. */
@Composable
private fun DynPickerLayout(picker: DynPicker?, close: () -> Unit, editor: @Composable (Modifier) -> Unit,
                            pane: @Composable (DynPicker, Modifier) -> Unit) {
    val layout = rememberWindowLayout()
    BackHandler(picker != null, close)
    when {
        picker == null -> editor(Modifier.fillMaxSize())
        layout.twoPane -> TwoPane(layout, primaryWeight = .55f, primary = editor, secondary = { pane(picker, it) })
        else -> pane(picker, Modifier.fillMaxSize())
    }
}

@Composable
private fun DynCreateEditor(active: Active, route: DynCreateRoute.Create, open: Open, back: () -> Unit,
                            emotePanel: (@Composable (insert: (String) -> Unit) -> Unit)?, edit: DynamicPost? = null) {
    val app = LocalApp.current
    val editor = remember {
        DynEditorState().apply {
            if (edit != null) restore(edit.editParts, edit.text)
        }
    }
    var retained by remember { mutableStateOf(edit?.pictures.orEmpty()) }
    // Some web details only expose the vote as an additional card, outside rich_text_nodes.
    var attachedVote by remember {
        mutableStateOf(edit?.voteId?.takeIf { edit.editParts.none { part -> part.type == DYN_PART_VOTE } }?.let {
            DynPart(edit.extra?.title.orEmpty().ifBlank { "投票" }, DYN_PART_VOTE, it.toString())
        })
    }
    var title by remember { mutableStateOf(edit?.title.orEmpty()) }
    var topic by remember { mutableStateOf(edit?.topic ?: route.topicId?.let { DynamicTopic(it, route.topicName ?: "话题 $it") }) }
    var reply by remember { mutableIntStateOf(edit?.replyMode ?: 0) }
    var onlyMe by remember { mutableStateOf(edit?.onlyMe ?: false) }
    var publishAt by remember { mutableStateOf<Long?>(null) }
    var originalReserve by remember { mutableStateOf(edit?.reserveId) }
    var reserve by remember { mutableStateOf<DynReserveDraft?>(null) }
    var vote by remember { mutableStateOf<DynVoteDraft?>(null) }
    var picker by remember { mutableStateOf<DynPicker?>(null) }
    var timer by remember { mutableStateOf(false) }
    var emotes by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<DynPublish?>(null) }
    var published by remember { mutableStateOf<String?>(null) }
    val created = remember { AtomicReference("") }
    var images by remember { mutableStateOf(listOf<Uri>()) }
    val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(DYN_PIC_LIMIT)) { uris ->
        images = (images + uris).distinct().take(DYN_PIC_LIMIT - retained.size)
    }
    LaunchedEffect(route.topicId) {
        val id = route.topicId ?: return@LaunchedEffect
        if (route.topicName != null) return@LaunchedEffect
        // Only the name is missing; a failure keeps "话题 <id>".
        val name = try { app.api.guest { topicHeader(id) }.name }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
        if (name != null && topic?.id == id) topic = DynamicTopic(id, name)
    }
    val finished = published
    if (finished != null) {
        val scheduled = publishAt
        if (edit != null) DynDone("编辑动态", "修改成功", edit.id, open, back)
        else if (scheduled != null) DynDone("已定时发布", "将在 ${dynTimeText(scheduled)} 发布", null, open, back)
        else DynDone("发布动态", "发布成功", finished, open, back)
        return
    }
    val voteToken = editor.voteMark
    val voteId = (attachedVote?.biz ?: voteToken?.token?.biz)?.toLongOrNull()
    val reserveId = originalReserve
    DynPickerLayout(picker, { picker = null }, editor = { modifier ->
        Column(modifier) {
            Heading(if (edit == null) "发布动态" else "编辑动态", back) {
                FilledTonalButton({
                    pending = DynPublish(editor.contents() + listOfNotNull(attachedVote), title.trim(), topic, onlyMe, reply, publishAt?.let { it / 1000 },
                        reserve?.id ?: originalReserve, edit?.original?.id,
                        retained.map { DynPicture(it.url, it.width, it.height, 0.0) })
                }, Modifier.padding(end = 8.dp), enabled = (editor.value.text.isNotBlank() || images.isNotEmpty() ||
                    retained.isNotEmpty()) && pending == null && title.length <= DYN_TITLE_LIMIT) {
                    Text(if (edit != null) "保存修改" else if (publishAt == null) "发布" else "定时发布")
                }
            }
            ContentWidth(Modifier.weight(1f)) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val chosen = topic
                        AssistChip({ picker = DynPicker.TOPIC }, {
                            Text(chosen?.let { "# ${it.name}" } ?: "# 选择话题", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        })
                        if (chosen != null) IconButton({ topic = null }) { Icon(Icons.Default.Close, "移除话题") }
                    }
                    OutlinedTextField(title, { title = it.take(DYN_TITLE_LIMIT) }, Modifier.fillMaxWidth()
                        .semantics { contentDescription = "动态标题" }, singleLine = true,
                        placeholder = { Text("标题，选填20字") },
                        supportingText = { Text("${title.length}/$DYN_TITLE_LIMIT") })
                    OutlinedTextField(editor.value, { editor.value = it }, Modifier.fillMaxWidth()
                        .semantics { contentDescription = "动态正文" }, minLines = 4,
                        placeholder = { Text("说点什么吧") },
                        supportingText = { Text("${editor.value.text.length} 字") })
                    DynToolbar(onMention = { picker = DynPicker.MENTION }, emotePanel != null, { emotes = !emotes }) {
                        TextButton({ picker = DynPicker.VOTE }) { Text(if (voteId != null) "编辑投票" else "投票") }
                        TextButton({ picker = DynPicker.RESERVE }) { Text(if (reserveId != null || reserve != null) "编辑预约" else "直播预约") }
                    }
                    attachedVote?.let { part ->
                        InputChip(true, { attachedVote = null; vote = null }, { Text("附加投票：${part.raw}") },
                            trailingIcon = { Icon(Icons.Default.Close, "移除附加投票") })
                    }
                    // EMOTE HOOK: the shared emote panel goes here; it reports emote text such as "[doge]".
                    if (emotes && emotePanel != null) emotePanel { editor.emote(it) }
                    if (reserveId != null) InputChip(true, { originalReserve = null },
                        { Text("预约：" + edit?.extra?.title.orEmpty().ifBlank { reserveId.toString() }) },
                        trailingIcon = { Icon(Icons.Default.Close, "移除原预约") })
                    reserve?.let { card ->
                        Surface(onClick = { picker = DynPicker.RESERVE }, modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                            Row(Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("直播预约：${card.title}")
                                    Text("${dynTimeText(card.startAt * 1000)} 直播", style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                IconButton({ reserve = null }) { Icon(Icons.Default.Close, "移除直播预约") }
                            }
                        }
                    }
                    if (edit == null) {
                        Text("发布时间", style = MaterialTheme.typography.labelLarge)
                        val at = publishAt
                        if (at == null) OutlinedButton({ timer = true }, enabled = !onlyMe) { Text("定时发布") }
                        else AssistChip({ publishAt = null }, { Text(dynTimeText(at)) },
                            trailingIcon = { Icon(Icons.Default.Close, "取消定时") })
                    }
                    Text("评论设置", style = MaterialTheme.typography.labelLarge)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("允许评论", "关闭评论", "精选评论").forEachIndexed { index, label ->
                            FilterChip(reply == index, { reply = index }, { Text(label) })
                        }
                    }
                    Text("可见范围", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(!onlyMe, { onlyMe = false }, { Text("所有人可见") })
                        FilterChip(onlyMe, { onlyMe = true }, { Text("仅自己可见") }, enabled = publishAt == null)
                    }
                    if (edit?.original == null) {
                        Text("图片 ${retained.size + images.size}/$DYN_PIC_LIMIT", style = MaterialTheme.typography.labelLarge)
                        if (retained.isNotEmpty()) DynImageStrip(retained.map { Uri.parse(it.url) },
                            { index -> retained = retained.filterIndexed { i, _ -> i != index } }) {}
                        DynImageStrip(images, { index -> images = images.filterIndexed { i, _ -> i != index } }) {
                            if (images.size + retained.size < DYN_PIC_LIMIT) OutlinedButton({
                                pickImages.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            }) { Text("添加图片") }
                        }
                        if (images.isNotEmpty()) Text("图片会在确认发布后上传", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }) { which, modifier ->
        when (which) {
            DynPicker.MENTION -> DynMentionPicker(active, { picker = null }, modifier) { editor.mention(it); picker = null }
            DynPicker.TOPIC -> DynTopicPicker(active, { picker = null }, modifier) { topic = it; picker = null }
            DynPicker.VOTE -> CardEditor(active, voteId, vote?.takeIf { it.id == voteId }, modifier,
                { session, id -> attachedVote(session, id) }) { draft ->
                DynVoteEditor(active, draft, { picker = null }, modifier) { saved ->
                    vote = saved
                    if (attachedVote != null) attachedVote = DynPart(saved.title.trim(), DYN_PART_VOTE, saved.id.toString())
                    else editor.vote(saved.title.trim(), requireNotNull(saved.id), voteToken)
                    picker = null
                }
            }
            DynPicker.RESERVE -> CardEditor(active, reserveId, reserve, modifier,
                { session, id -> attachedReserve(session, id) }) { draft ->
                DynReserveEditor(active, draft, { picker = null }, modifier) {
                    originalReserve = null
                    reserve = it
                    picker = null
                }
            }
        }
    }
    if (timer) {
        val now = System.currentTimeMillis()
        DynTimeDialog("定时发布", publishAt ?: (now + 10 * 60_000L), dynDayStart(now), dynAddDays(dynDayStart(now), 7),
            { dynTimerProblem(it, System.currentTimeMillis()) }, { timer = false }) { publishAt = it; timer = false }
    }
    pending?.let { request ->
        val summary = buildString {
            val text = editor.value.text.trim()
            append(if (text.length > 80) text.take(80) + "…" else text)
            if (request.title.isNotEmpty()) append("\n标题：").append(request.title)
            request.topic?.let { append("\n话题：#").append(it.name) }
            attachedVote?.let { append("\n投票：").append(it.raw) }
            originalReserve?.let { append("\n保留预约：").append(it) }
            if (edit?.reserveId != null && request.reserveId == null) append("\n移除预约卡片")
            if (edit?.voteId != null && request.contents.none { it.type == DYN_PART_VOTE }) append("\n移除投票卡片")
            reserve?.let { append("\n直播预约：").append(it.title) }
            append("\n").append(if (request.privatePub) "仅自己可见" else "所有人可见")
            append("，").append(listOf("允许评论", "关闭评论", "精选评论")[request.reply ?: 0])
            request.publishAt?.let { append("\n定时：").append(dynTimeText(it * 1000)) }
            if (edit != null) append("\n保留原图：${request.pics.size} 张")
            if (images.isNotEmpty()) append("\n图片：").append(images.size).append(" 张（确认后上传）")
        }
        val picked = images
        ConfirmWrite(if (edit != null) "保存动态修改？" else if (request.publishAt != null) "定时发布这条动态？" else "发布这条动态？",
            summary, if (edit == null) "确认发布" else "确认修改",
            { pending = null }, {
                // Runs on IO after the confirmation: upload every picture, then publish once.
                val pics = picked.map { uri ->
                    val (bytes, mime) = readPickedImage(app, uri)
                    app.accounts.scoped(active) { uploadDynamicPicture(app.mediaClient, it, bytes, mime, "new_dyn") }
                }
                val complete = request.copy(pics = request.pics + pics)
                created.set(app.accounts.scoped(active) {
                    if (edit == null) publishDynamic(it, complete)
                    else {
                        editPost(it, edit, complete, active.profile.webKey)
                        edit.id
                    }
                })
            }, {
                pending = null
                published = created.get()
            })
    }
}

/** Picked pictures as thumbnails with a remove button each; [trailing] follows them (the add button). */
@Composable
internal fun DynImageStrip(images: List<*>, remove: (Int) -> Unit, trailing: @Composable () -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        images.forEachIndexed { index, uri ->
            Box(Modifier.size(80.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
                AsyncImage(uri, "图片${index + 1}", Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                IconButton({ remove(index) }, Modifier.align(Alignment.TopEnd).size(28.dp)) {
                    Icon(Icons.Default.Close, "移除图片${index + 1}", tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.background(MaterialTheme.colorScheme.scrim.copy(alpha = .5f), CircleShape))
                }
            }
        }
        trailing()
    }
}

/** Reads a picked picture (blocking; IO only), refusing one over the upload limit. */
internal fun readPickedImage(context: Context, uri: Uri): Pair<ByteArray, String> {
    val resolver = context.contentResolver
    val bytes = resolver.openInputStream(uri)?.use { input ->
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (out.size() <= DYN_PIC_MAX_BYTES) {
            val read = input.read(buffer)
            if (read < 0) break
            out.write(buffer, 0, read)
        }
        out.toByteArray()
    } ?: throw AccountFailure("无法读取图片")
    if (bytes.isEmpty()) throw AccountFailure("无法读取图片")
    if (bytes.size > DYN_PIC_MAX_BYTES) throw AccountFailure("图片超过 20MB")
    return bytes to (resolver.getType(uri) ?: "image/jpeg")
}

@Composable
private fun DynRepostEditor(active: Active, id: String, open: Open, back: () -> Unit,
                            emotePanel: (@Composable (insert: (String) -> Unit) -> Unit)?) {
    val app = LocalApp.current
    val editor = remember { DynEditorState() }
    var source by remember { mutableStateOf<DynRepostSource?>(null) }
    var picker by remember { mutableStateOf<DynPicker?>(null) }
    var emotes by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<DynPublish?>(null) }
    var done by remember { mutableStateOf<String?>(null) }
    val created = remember { AtomicReference("") }
    val finished = done
    if (finished != null) {
        DynDone("转发动态", "转发成功", finished, open, back)
        return
    }
    DynPickerLayout(picker, { picker = null }, editor = { modifier ->
        Column(modifier) {
            Heading("转发动态", back) {
                FilledTonalButton({
                    val chain: List<DynPart> = source?.chain ?: emptyList()
                    pending = DynPublish(editor.contents() + chain, repostId = id)
                }, Modifier.padding(end = 8.dp), enabled = source != null && pending == null) { Text("转发") }
            }
            ContentWidth(Modifier.weight(1f)) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(editor.value, { editor.value = it }, Modifier.fillMaxWidth()
                        .semantics { contentDescription = "转发附言" }, minLines = 4,
                        placeholder = { Text("说点什么吧") })
                    DynToolbar(onMention = { picker = DynPicker.MENTION }, emotePanel != null, { emotes = !emotes }) {}
                    // EMOTE HOOK: the shared emote panel goes here; it reports emote text such as "[doge]".
                    if (emotes && emotePanel != null) emotePanel { editor.emote(it) }
                    Load(id, { app.api.guest { repostSource(id) } }) { loaded ->
                        LaunchedEffect(loaded) { source = loaded }
                        DynRepostPreview(loaded, open)
                    }
                }
            }
        }
    }) { _, modifier ->
        DynMentionPicker(active, { picker = null }, modifier) { editor.mention(it); picker = null }
    }
    pending?.let { request ->
        val text = editor.value.text.trim()
        val author = source?.post?.author?.name.orEmpty()
        ConfirmWrite("转发这条动态？", buildString {
            if (author.isNotBlank()) append("转发 @").append(author).append(" 的动态")
            if (text.isNotEmpty()) append("\n附言：").append(if (text.length > 80) text.take(80) + "…" else text)
        }.trim().ifEmpty { "转发这条动态" }, "确认转发", { pending = null }, {
            created.set(app.accounts.scoped(active) { publishDynamic(it, request) })
        }, {
            pending = null
            done = created.get()
        })
    }
}

@Composable
private fun DynToolbar(onMention: () -> Unit, hasEmotes: Boolean, toggleEmotes: () -> Unit, more: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onMention) { Text("@用户") }
        if (hasEmotes) TextButton(toggleEmotes) { Text("表情") }
        more()
    }
}

@Composable
private fun DynRepostPreview(source: DynRepostSource, open: Open) {
    val colors = MaterialTheme.colorScheme
    val post = source.post
    Surface(onClick = { open("dynamic:${post.id}") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp),
        color = colors.surfaceContainer) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            val image = source.previewImage
            if (image.isNotEmpty()) AsyncImage(image, null, Modifier.padding(end = 10.dp).size(40.dp)
                .clip(RoundedCornerShape(6.dp)).background(colors.surfaceVariant), contentScale = ContentScale.Crop)
            Column(Modifier.weight(1f)) {
                if (post.author.name.isNotBlank()) Text("@${post.author.name}", color = colors.primary,
                    style = MaterialTheme.typography.bodySmall)
                Text(source.previewText.ifBlank { "动态" }, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun DynDone(title: String, message: String, id: String?, open: Open, back: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Heading(title, back)
        ContentWidth {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(message, style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!id.isNullOrEmpty()) Button({ open("dynamic:$id") }) { Text("查看动态") }
                    OutlinedButton(back) { Text("返回") }
                }
            }
        }
    }
}

// ---- @ 用户 ----

@Composable
internal fun DynMentionPicker(active: Active, close: () -> Unit, modifier: Modifier, pick: (List<DynMentionUser>) -> Unit) {
    val app = LocalApp.current
    var checked by remember { mutableStateOf(listOf<DynMentionUser>()) }
    var input by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    LaunchedEffect(input) {
        delay(300)
        query = input.trim()
    }
    Column(modifier) {
        Heading("选择要@的人", close) {
            if (checked.isNotEmpty()) TextButton({ pick(checked) }) { Text("确定(${checked.size})") }
        }
        OutlinedTextField(input, { input = it.take(30) }, Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            singleLine = true, placeholder = { Text("输入你想@的人") })
        Box(Modifier.weight(1f).fillMaxWidth()) {
            Load(query, { app.socialRead(active) { mentionSearch(it, query) } }) { groups ->
                LazyColumn(Modifier.fillMaxSize()) {
                    if (groups.isEmpty()) item(key = "empty") { Text("没有找到用户", Modifier.padding(16.dp)) }
                    groups.forEachIndexed { index, group ->
                        item(key = "group:$index") {
                            Text(group.name, Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        }
                        items(group.users, key = { "$index:${it.uid}" }) { user ->
                            val on = checked.any { it.uid == user.uid }
                            ListItem({ Text(user.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                Modifier.clickable { pick(listOf(user)) },
                                supportingContent = { Text("${countText(user.fans)}粉丝") },
                                leadingContent = { DynFace(user.face) },
                                trailingContent = {
                                    Checkbox(on, { now ->
                                        checked = if (now) checked + user else checked.filter { it.uid != user.uid }
                                    }, Modifier.semantics { contentDescription = "多选 ${user.name}" })
                                })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DynFace(face: String) {
    val shape = Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant)
    if (face.isNotEmpty()) AsyncImage(face, null, shape, contentScale = ContentScale.Crop) else Box(shape)
}

// ---- 话题 ----

@Composable
private fun DynTopicPicker(active: Active, close: () -> Unit, modifier: Modifier, pick: (DynamicTopic) -> Unit) {
    val app = LocalApp.current
    var input by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    LaunchedEffect(input) {
        delay(300)
        query = input.trim()
    }
    Column(modifier) {
        Heading("选择话题", close)
        OutlinedTextField(input, { input = it.take(30) }, Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            singleLine = true, placeholder = { Text("搜索话题") })
        key(query) {
            var topics by remember { mutableStateOf(listOf<DynamicTopic>()) }
            var page by remember { mutableIntStateOf(1) }
            var more by remember { mutableStateOf(true) }
            var loading by remember { mutableStateOf(true) }
            var error by remember { mutableStateOf<String?>(null) }
            var count by remember { mutableIntStateOf(0) }
            LaunchedEffect(count) {
                if (!more) return@LaunchedEffect
                val result = withContext(Dispatchers.IO) {
                    runCatching { app.socialRead(active) { topicSearch(it, query, page) } }
                }
                result.onSuccess {
                    topics = (topics + it.topics).distinctBy { topic -> topic.id }
                    more = it.more
                    page++
                }.onFailure { error = it.readable() }
                loading = false
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                items(topics, key = { it.id }) { topic ->
                    val numbers = "${countText(topic.views)}浏览 · ${countText(topic.discussions)}讨论"
                    ListItem({ Text("# ${topic.name}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        Modifier.clickable { pick(topic) }, supportingContent = { Text(numbers) })
                }
                item(key = "footer") {
                    when {
                        loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        error != null -> Failure(error!!) { error = null; loading = true; count++ }
                        more -> TextButton({ loading = true; count++ }, Modifier.fillMaxWidth()) { Text("加载更多") }
                        topics.isEmpty() -> Text("没有找到话题", Modifier.padding(16.dp))
                    }
                }
            }
        }
    }
}

// ---- 投票 ----

/** A vote option's picture: an uploaded https [url] (editing a saved vote) or a picked [local] file. */
private data class DynVoteImage(val url: String = "", val local: Uri? = null)

@Composable
private fun DynVoteEditor(active: Active, initial: DynVoteDraft?, close: () -> Unit, modifier: Modifier,
                          saved: (DynVoteDraft) -> Unit) {
    val app = LocalApp.current
    val start = remember { System.currentTimeMillis() }
    var title by remember { mutableStateOf(initial?.title.orEmpty()) }
    var desc by remember { mutableStateOf(initial?.desc.orEmpty()) }
    var options by remember { mutableStateOf(initial?.options ?: listOf("", "")) }
    var imageVote by remember { mutableStateOf(initial?.imageVote == true) }
    var images by remember {
        mutableStateOf(options.indices.map { index -> initial?.images?.getOrNull(index)?.let { DynVoteImage(url = it) } })
    }
    var choices by remember { mutableIntStateOf(initial?.choices ?: 1) }
    var endAt by remember {
        mutableLongStateOf(initial?.endAt ?: dynAt(dynAddDays(start, 1), dynHour(start), dynMinute(start)))
    }
    var picking by remember { mutableStateOf(false) }
    var pickingFor by remember { mutableIntStateOf(-1) }
    var confirm by remember { mutableStateOf<DynVoteDraft?>(null) }
    val result = remember { AtomicReference<DynVoteDraft?>(null) }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        val index = pickingFor
        pickingFor = -1
        if (uri != null && index in images.indices) images = images.toMutableList().also { it[index] = DynVoteImage(local = uri) }
    }
    val update = initial?.id != null
    val draft = DynVoteDraft(title, desc, options, choices.coerceIn(1, options.size), endAt, initial?.id, onlyFansLevel = initial?.onlyFansLevel ?: 0)
    val ready = draft.valid && (!imageVote || (images.size == options.size && images.all { it != null }))
    Column(modifier) {
        Heading(if (update) "编辑投票" else "投票", close)
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Choices(listOf("文字投票", "图片投票"), if (imageVote) 1 else 0) { imageVote = it == 1 }
            if (imageVote) Text("每个选项都需要一张图片，确认发起后上传", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(title, { title = it.take(DYN_VOTE_TITLE_LIMIT) }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("投票标题") }, placeholder = { Text("请填写标题") },
                supportingText = { Text("${title.length}/$DYN_VOTE_TITLE_LIMIT") })
            OutlinedTextField(desc, { desc = it.take(DYN_VOTE_DESC_LIMIT) }, Modifier.fillMaxWidth(),
                label = { Text("投票说明") }, supportingText = { Text("${desc.length}/$DYN_VOTE_DESC_LIMIT") })
            options.forEachIndexed { index, option ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (imageVote) {
                        val image = images.getOrNull(index)
                        Box(Modifier.padding(end = 8.dp).size(56.dp).clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable {
                                pickingFor = index
                                pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            }
                            .semantics { contentDescription = "选项${index + 1}图片" }, contentAlignment = Alignment.Center) {
                            val shown: Any? = image?.local ?: image?.url?.takeIf { it.isNotEmpty() }
                            if (shown != null) AsyncImage(shown, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                            else Text("添加", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    OutlinedTextField(option, { text ->
                        options = options.toMutableList().also { it[index] = text.take(DYN_VOTE_OPTION_LIMIT) }
                    }, Modifier.weight(1f), singleLine = true, label = { Text("选项${index + 1}") },
                        placeholder = { Text("选项内容，最多20字") })
                    if (options.size > 2) IconButton({
                        options = options.filterIndexed { i, _ -> i != index }
                        images = images.filterIndexed { i, _ -> i != index }
                        choices = choices.coerceAtMost(options.size)
                    }) { Icon(Icons.Default.Close, "删除选项${index + 1}") }
                }
            }
            if (options.size < DYN_VOTE_MAX_OPTIONS) TextButton({ options = options + ""; images = images + null }) { Text("添加选项") }
            Text("单选/多选", style = MaterialTheme.typography.labelLarge)
            Choices((1..options.size).map { if (it == 1) "单选" else "最多选${it}项" }, choices.coerceIn(1, options.size) - 1) {
                choices = it + 1
            }
            Text("投票截止时间", style = MaterialTheme.typography.labelLarge)
            OutlinedButton({ picking = true }) { Text(dynTimeText(endAt)) }
            Spacer(Modifier.height(8.dp))
        }
        Button({ confirm = draft }, Modifier.fillMaxWidth().padding(16.dp), enabled = ready && endAt > start && confirm == null) {
            Text(if (update) "保存投票" else "发起投票")
        }
    }
    if (picking) {
        val now = System.currentTimeMillis()
        DynTimeDialog("投票截止时间", endAt, dynDayStart(now), dynAddDays(dynDayStart(now), 90),
            { dynDeadlineProblem(it, System.currentTimeMillis()) }, { picking = false }) { endAt = it; picking = false }
    }
    confirm?.let { vote ->
        val pictures = if (imageVote) images.toList() else emptyList()
        val uploads = pictures.count { it?.local != null }
        ConfirmWrite(if (update) "保存投票？" else "发起投票？",
            "${vote.title.trim()}\n${vote.options.size} 个${if (pictures.isEmpty()) "文字" else "图片"}选项，" +
                "${if (vote.choices == 1) "单选" else "最多选${vote.choices}项"}\n截止：${dynTimeText(vote.endAt)}" +
                (if (uploads > 0) "\n将上传 $uploads 张图片" else ""),
            "确认", { confirm = null }, {
                // Runs on IO after the confirmation: upload the option pictures, then create or update once.
                val urls = pictures.map { image ->
                    val local = image?.local
                    if (local == null) image?.url.orEmpty()
                    else {
                        val (bytes, mime) = readPickedImage(app, local)
                        app.accounts.scoped(active) { uploadDynamicPicture(app.mediaClient, it, bytes, mime, "vote") }.src
                    }
                }
                val complete = vote.copy(images = urls)
                result.set(complete.copy(id = app.accounts.scoped(active) { saveVote(it, complete) }))
            }, {
                confirm = null
                result.get()?.let(saved)
            })
    }
}

// ---- 直播预约 ----

@Composable
private fun DynReserveEditor(active: Active, initial: DynReserveDraft?, close: () -> Unit, modifier: Modifier,
                             saved: (DynReserveDraft) -> Unit) {
    val app = LocalApp.current
    val start = remember { System.currentTimeMillis() }
    var guard by remember { mutableStateOf(initial?.guard ?: false) }
    var title by remember { mutableStateOf(initial?.title.orEmpty()) }
    var at by remember { mutableLongStateOf(initial?.startAt?.times(1000) ?: dynAt(dynAddDays(start, 1), 20, 0)) }
    var picking by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<DynReserveDraft?>(null) }
    val result = remember { AtomicReference(0L) }
    val update = initial?.id != null
    Column(modifier) {
        Heading("添加直播预约", close)
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("类型", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!guard, { guard = false }, { Text("公开直播") })
                FilterChip(guard, { guard = true }, { Text("大航海直播") })
            }
            Text("时间", style = MaterialTheme.typography.labelLarge)
            OutlinedButton({ picking = true }) { Text(dynTimeText(at)) }
            OutlinedTextField(title, { title = it.take(DYN_RESERVE_TITLE_LIMIT) }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("标题") }, placeholder = { Text("请填写标题，最多14字") },
                supportingText = { Text("${title.length}/$DYN_RESERVE_TITLE_LIMIT") })
        }
        Button({ confirm = DynReserveDraft(title.trim(), at / 1000, guard, initial?.id) },
            Modifier.fillMaxWidth().padding(16.dp), enabled = title.isNotBlank() && title.length <= DYN_RESERVE_TITLE_LIMIT && at > start && confirm == null) {
            Text(if (update) "保存预约" else "添加预约")
        }
    }
    if (picking) {
        val now = System.currentTimeMillis()
        DynTimeDialog("直播时间", at, dynDayStart(now), dynAddDays(dynDayStart(now), 90),
            { dynDeadlineProblem(it, System.currentTimeMillis()) }, { picking = false }) { at = it; picking = false }
    }
    confirm?.let { draft ->
        ConfirmWrite(if (update) "保存直播预约？" else "添加直播预约？",
            "${draft.title}\n${if (draft.guard) "大航海直播" else "公开直播"}，${dynTimeText(draft.startAt * 1000)}",
            "确认", { confirm = null }, {
                result.set(app.accounts.scoped(active) { saveReserve(it, draft) })
            }, {
                confirm = null
                saved(draft.copy(id = result.get()))
            })
    }
}

// ---- 日期与时间 ----

/** Day steps between [firstDay] and [lastDay] (day starts) plus typed hour and minute; [problem] vetoes a time. */
@Composable
private fun DynTimeDialog(title: String, initial: Long, firstDay: Long, lastDay: Long, problem: (Long) -> String?,
                          dismiss: () -> Unit, pick: (Long) -> Unit) {
    var day by remember { mutableLongStateOf(dynDayStart(initial).coerceIn(firstDay, lastDay)) }
    var hour by remember { mutableStateOf(dynHour(initial).toString().padStart(2, '0')) }
    var minute by remember { mutableStateOf(dynMinute(initial).toString().padStart(2, '0')) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(dismiss, title = { Text(title) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton({ day = dynAddDays(day, -1); error = null }, enabled = day > firstDay) { Text("前一天") }
                Text(dynDayText(day), Modifier.weight(1f), textAlign = TextAlign.Center)
                TextButton({ day = dynAddDays(day, 1); error = null }, enabled = day < lastDay) { Text("后一天") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(hour, { hour = it.filter(Char::isDigit).take(2); error = null }, Modifier.weight(1f),
                    singleLine = true, label = { Text("时") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                Text(":", Modifier.padding(horizontal = 8.dp))
                OutlinedTextField(minute, { minute = it.filter(Char::isDigit).take(2); error = null }, Modifier.weight(1f),
                    singleLine = true, label = { Text("分") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = {
        TextButton({
            val h = hour.toIntOrNull()
            val m = minute.toIntOrNull()
            if (h == null || h !in 0..23 || m == null || m !in 0..59) error = "请输入有效的时间"
            else {
                val at = dynAt(day, h, m)
                val reason = problem(at)
                if (reason != null) error = reason else pick(at)
            }
        }) { Text("确定") }
    }, dismissButton = { TextButton(dismiss) { Text("取消") } })
}

@Composable
private fun <T : Any> CardEditor(active: Active, id: Long?, draft: T?, modifier: Modifier,
                                 fetch: AccountApi.(Session, Long) -> T, content: @Composable (T?) -> Unit) {
    val app = LocalApp.current
    if (draft != null || id == null) content(draft)
    else Box(modifier) {
        // A failed read must never turn an update into a create.
        Load(id, { app.socialRead(active) { fetch(it, id) } }) { content(it) }
    }
}
