package com.example.piliplus.nativeapp

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Module H3 · 账号工具. Ports upstream login_devices, log_table (login, exp and coin logs), my_reply,
// subscription, subscription_detail, fans_medal and space_setting.

@Composable
private fun SignedOut(open: Open) {
    Text("请先登录", Modifier.padding(16.dp))
    TextButton({ open("login") }, Modifier.padding(start = 6.dp)) { Text("扫码登录") }
}

// ---- 登录设备 ----

@Composable
fun LoginDevicesPage(open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val active = signedIn()
    var refresh by remember { mutableIntStateOf(0) }
    Column {
        Heading("登录设备", back) {
            if (active != null) IconButton({ refresh++ }) { Icon(Icons.Default.Refresh, "刷新登录设备") }
        }
        if (active == null) {
            SignedOut(open)
            return@Column
        }
        ContentWidth { Column(Modifier.fillMaxWidth()) {
            Load(active to refresh, { app.accounts.scoped(active) { loginDevices(it) } }) { devices ->
                LazyColumn {
                    if (devices.isEmpty()) item { Text("暂无登录设备", Modifier.padding(18.dp)) }
                    items(devices) { device ->
                        ListItem({ Text(device.name) },
                            supportingContent = {
                                Text(listOf(device.time, device.source).filter { it.isNotBlank() }.joinToString(" "))
                            },
                            trailingContent = { if (device.current) Text("(本机)") })
                        HorizontalDivider()
                    }
                }
            }
        } }
    }
}

// ---- 登录、经验、硬币记录 ----

/** Route `accountLogs` or `accountLogs:<0..2>` (登录、经验、硬币). */
@Composable
fun AccountLogsPage(route: String, open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val active = signedIn()
    val logs = AccountLog.entries
    var tab by remember { mutableIntStateOf(route.substringAfter(':', "0").toIntOrNull()?.coerceIn(logs.indices) ?: 0) }
    val log = logs[tab]
    Column {
        Heading(log.title, back)
        if (active == null) {
            SignedOut(open)
            return@Column
        }
        ContentWidth(maxWidth = 680.dp) { Column(Modifier.fillMaxWidth()) {
            Choices(logs.map { it.label }, tab) { tab = it }
            Load(active to log, { app.accounts.scoped(active) { accountLog(it, log) } }) { rows ->
                LazyColumn(Modifier.padding(horizontal = 10.dp)) {
                    if (rows.isEmpty()) item { Text("暂无记录", Modifier.padding(18.dp)) }
                    else {
                        item { LogLine(log.header, log.weights, header = true) }
                        items(rows) { LogLine(it, log.weights) }
                    }
                }
            }
        } }
    }
}

@Composable
private fun LogLine(cells: List<String>, weights: List<Float>, header: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().background(if (header) colors.surfaceVariant else Color.Transparent),
        verticalAlignment = Alignment.CenterVertically) {
        cells.forEachIndexed { i, cell ->
            Text(cell, Modifier.weight(weights.getOrElse(i) { 1f }).padding(horizontal = 4.dp, vertical = if (header) 6.dp else 8.dp),
                textAlign = TextAlign.Center, fontSize = 13.sp, fontWeight = if (header) FontWeight.Bold else null)
        }
    }
    HorizontalDivider(color = colors.surfaceVariant)
}

// ---- 我的评论（本机记录） ----

/** A reply this app sent, kept on this device like upstream's reply box (setting "saveReply"). */
internal data class SavedReply(val rpid: Long, val oid: Long, val type: Int, val message: String, val time: Long,
                               val root: Long = 0) {
    val location: String? get() = route?.let {
        val thread = root.takeIf { id -> id > 0 } ?: rpid
        "$it?root=$thread&reply=$rpid"
    }
    /** Where the original content opens: video (1), article (12), dynamic (17). Others are not supported here. */
    val route: String? get() = when {
        oid <= 0 -> null
        type == 1 -> runCatching { aidToBvid(oid) }.getOrNull()
        type == 12 -> "article:$oid"
        type == 17 && validDynamicId(oid.toString()) -> "dynamic:$oid"
        else -> null
    }
    val kind: String get() = when (type) { 1 -> "视频"; 12 -> "专栏"; 11, 17 -> "动态"; else -> "其它" }
}

/** Reads the `reply` object a successful /x/v2/reply/add returns. */
internal fun savedReplyFrom(reply: JSONObject): SavedReply? {
    val rpid = reply.socialId("rpid")
    val oid = reply.socialId("oid")
    if (rpid <= 0 || oid <= 0) return null
    return SavedReply(rpid, oid, reply.optInt("type"), reply.obj("content").str("message"), reply.optLong("ctime"),
        reply.socialId("root"))
}

/**
 * Local record of sent replies. Older entries have no root, so start at their own rpid.
 */
internal object MyReplies {
    internal const val FILE = "my_replies"
    internal const val KEY = "list"
    internal const val LIMIT = 500

    private fun prefs(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun enabled(app: PiliApp) = app.prefs.getBoolean("saveReply", true)

    @Synchronized
    fun list(context: Context): List<SavedReply> {
        val raw = prefs(context).getString(KEY, null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return array.objects().mapNotNull {
            val rpid = it.socialId("rpid")
            val oid = it.socialId("oid")
            if (rpid <= 0 || oid <= 0) null
            else SavedReply(rpid, oid, it.optInt("type"), it.str("message"), it.optLong("time"), it.socialId("root"))
        }.distinctBy { it.rpid }.sortedByDescending { it.time }
    }

    internal fun encode(replies: List<SavedReply>): String {
        val array = JSONArray()
        replies.take(LIMIT).forEach {
            array.put(JSONObject().put("rpid", it.rpid).put("oid", it.oid).put("type", it.type)
                .put("message", it.message).put("time", it.time).put("root", it.root))
        }
        return array.toString()
    }

    private fun write(context: Context, replies: List<SavedReply>) {
        prefs(context).edit().putString(KEY, encode(replies)).apply()
    }

    @Synchronized
    fun record(app: PiliApp, reply: SavedReply) {
        if (!enabled(app)) return
        write(app, (listOf(reply) + list(app).filter { it.rpid != reply.rpid }).sortedByDescending { it.time })
    }

    @Synchronized
    fun remove(context: Context, rpid: Long) = write(context, list(context).filter { it.rpid != rpid })
}

@Composable
fun MyRepliesPage(open: Open, back: () -> Unit) {
    val app = LocalApp.current
    var revision by remember { mutableIntStateOf(0) }
    var forget by remember { mutableStateOf<SavedReply?>(null) }
    Column {
        Heading("我的评论", back)
        ContentWidth { Column(Modifier.fillMaxWidth()) {
            Load(revision, { MyReplies.list(app) }) { replies ->
                val format = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA) }
                LazyColumn {
                    if (replies.isEmpty()) item {
                        Text("暂无评论记录。这里只保存在本机发出的评论。", Modifier.padding(18.dp))
                    }
                    items(replies, key = { it.rpid }) { reply ->
                        val target = reply.location
                        ListItem({ Text(reply.message.ifBlank { "（无文字）" }, maxLines = 4, overflow = TextOverflow.Ellipsis) },
                            if (target != null) Modifier.clickable { open(target) } else Modifier,
                            supportingContent = {
                                val time = if (reply.time > 0) format.format(Date(reply.time * 1000)) else ""
                                Text(listOf(time, reply.kind + if (target == null) "（暂不支持打开）" else "")
                                    .filter { it.isNotBlank() }.joinToString(" · "))
                            },
                            trailingContent = { IconButton({ forget = reply }) { Icon(Icons.Default.Delete, "移出记录") } })
                        HorizontalDivider()
                    }
                }
            }
        } }
    }
    forget?.let { target ->
        AlertDialog({ forget = null }, title = { Text("从本机记录中移除？") },
            text = { Text("只删除本机记录，不会删除站内评论。") },
            confirmButton = { TextButton({
                MyReplies.remove(app, target.rpid)
                forget = null
                revision++
            }) { Text("移除") } },
            dismissButton = { TextButton({ forget = null }) { Text("取消") } })
    }
}

// ---- 我的订阅 ----

@Composable
fun SubscriptionsPage(open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val active = signedIn()
    val layout = rememberWindowLayout()
    var refresh by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<SubFolder?>(null) }
    Column {
        Heading("我的订阅", back) {
            if (active != null) IconButton({ refresh++ }) { Icon(Icons.Default.Refresh, "刷新订阅") }
        }
        if (active == null) {
            SignedOut(open)
            return@Column
        }
        val pick: (SubFolder) -> Unit = { folder ->
            when {
                folder.invalid -> app.note("该${folder.typeLabel}已失效")
                layout.twoPane -> { selected = folder }
                else -> open(folder.route)
            }
        }
        val removed: (SubFolder) -> Unit = { if (selected?.id == it.id) { selected = null } }
        key(active, refresh) {
            if (layout.twoPane) {
                val current = selected
                TwoPane(layout, primaryWeight = .4f, primary = { pane ->
                    Box(pane) { SubscriptionList(active, current?.id, pick, removed) }
                }, secondary = { pane ->
                    if (current == null) Box(pane, contentAlignment = Alignment.Center) {
                        Text("选择订阅查看内容", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else Column(pane) {
                        key(current.type, current.id) { SubscriptionContents(active, current.type, current.id, open) }
                    }
                })
            } else ContentWidth { Column(Modifier.fillMaxWidth()) { SubscriptionList(active, null, pick, removed) } }
        }
    }
}

@Composable
private fun SubscriptionList(active: Active, current: Long?, pick: (SubFolder) -> Unit, removed: (SubFolder) -> Unit) {
    val app = LocalApp.current
    var folders by remember { mutableStateOf<List<SubFolder>>(emptyList()) }
    var page by remember { mutableIntStateOf(1) }
    var more by remember { mutableStateOf(true) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var cancel by remember { mutableStateOf<SubFolder?>(null) }
    LaunchedEffect(revision) {
        if (!more) return@LaunchedEffect
        val wanted = page
        val result = withContext(Dispatchers.IO) {
            runCatching { app.accounts.scoped(active) { subscriptions(it, wanted) } }
        }
        result.onSuccess { batch ->
            folders = (folders + batch.items).distinctBy { it.type to it.id }
            more = batch.more && batch.items.isNotEmpty()
            page = wanted + 1
        }.onFailure { error = it.readable() }
        loading = false
    }
    val snapshot = folders
    LazyColumn {
        items(snapshot, key = { "${it.type}:${it.id}" }) { folder ->
            ListItem({ Text(folder.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                Modifier.clickable { pick(folder) },
                overlineContent = { Text(folder.typeLabel + if (folder.invalid) " · 已失效" else "") },
                supportingContent = {
                    Text(listOf(if (folder.upper.isNotBlank()) "UP主: ${folder.upper}" else "", "${folder.count}个视频")
                        .filter { it.isNotBlank() }.joinToString(" · "))
                },
                leadingContent = {
                    if (folder.cover.isNotEmpty()) AsyncImage(folder.cover, null,
                        Modifier.size(96.dp, 60.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
                },
                trailingContent = { IconButton({ cancel = folder }) { Icon(Icons.Default.Delete, "取消订阅") } },
                colors = if (folder.id == current) ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
                else ListItemDefaults.colors())
        }
        item {
            when {
                loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                error != null -> Failure(error!!) { error = null; loading = true; revision++ }
                more -> TextButton({ loading = true; revision++ }, Modifier.fillMaxWidth()) { Text("加载更多") }
                snapshot.isEmpty() -> Text("暂无订阅", Modifier.padding(18.dp))
            }
        }
    }
    cancel?.let { target ->
        ConfirmWrite("确定取消订阅吗？", "${target.typeLabel} · ${target.title}", "取消订阅", { cancel = null }, {
            app.accounts.scoped(active) { cancelSubscription(it, target) }
        }, {
            cancel = null
            folders = folders.filterNot { it.type == target.type && it.id == target.id }
            removed(target)
            app.note("取消订阅成功")
        })
    }
}

/** Route `subscription:<type>:<id>`; type 11 is a subscribed favorite folder, other types a collection. */
@Composable
fun SubscriptionDetailPage(route: String, open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val active = signedIn()
    val parts = route.split(':')
    val type = parts.getOrNull(1)?.toIntOrNull() ?: 21
    val id = parts.getOrNull(2)?.toLongOrNull() ?: 0L
    var title by remember { mutableStateOf("") }
    var cancel by remember { mutableStateOf(false) }
    Column {
        Heading(title.ifBlank { if (type == 11) "订阅的收藏夹" else "订阅的合集" }, back) {
            if (active != null && id > 0) TextButton({ cancel = true }) { Text("取消订阅") }
        }
        if (active == null) {
            SignedOut(open)
            return@Column
        }
        if (id <= 0) {
            Text("无效的订阅", Modifier.padding(16.dp))
            return@Column
        }
        ContentWidth { Column(Modifier.fillMaxWidth()) {
            key(active, type, id) { SubscriptionContents(active, type, id, open) { title = it.title } }
        } }
        if (cancel) {
            val target = SubFolder(id, type, title, "", "", 0, 0, false, 0)
            ConfirmWrite("确定取消订阅吗？", title.ifBlank { "${target.typeLabel} $id" }, "取消订阅", { cancel = false }, {
                app.accounts.scoped(active) { cancelSubscription(it, target) }
            }, {
                cancel = false
                app.note("取消订阅成功")
                back()
            })
        }
    }
}

@Composable
private fun SubscriptionContents(active: Active, type: Int, id: Long, open: Open, onInfo: (SubFolder) -> Unit = {}) {
    val app = LocalApp.current
    var videos by remember { mutableStateOf<List<Entry>>(emptyList()) }
    var info by remember { mutableStateOf<SubFolder?>(null) }
    var page by remember { mutableIntStateOf(1) }
    var more by remember { mutableStateOf(true) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    LaunchedEffect(revision) {
        if (!more) return@LaunchedEffect
        val wanted = page
        val result = withContext(Dispatchers.IO) {
            runCatching {
                app.accounts.scoped(active) { session ->
                    if (type == 11) {
                        val batch = favorites(session, id, wanted, "", "mtime")
                        SubContents(null, batch.videos.map { it.entry }, batch.next != null)
                    } else seasonContents(session, id, wanted)
                }
            }
        }
        result.onSuccess { batch ->
            batch.info?.let { info = it; onInfo(it) }
            val merged = (videos + batch.videos).distinctBy { it.id }
            val total = (batch.info ?: info)?.count ?: 0
            more = batch.more && merged.size > videos.size && (total <= 0 || merged.size < total)
            videos = merged
            page = wanted + 1
        }.onFailure { error = it.readable() }
        loading = false
    }
    val snapshot = videos
    LazyColumn {
        info?.let { folder ->
            item {
                Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (folder.cover.isNotEmpty()) AsyncImage(folder.cover, null,
                        Modifier.size(150.dp, 94.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
                    Column(Modifier.weight(1f)) {
                        Text(folder.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                        if (folder.upper.isNotBlank()) Text(folder.upper,
                            Modifier.clickable(folder.upperMid > 0) { open("user:${folder.upperMid}") }.padding(vertical = 4.dp),
                            color = MaterialTheme.colorScheme.primary)
                        Text("共${folder.count}条视频", style = MaterialTheme.typography.bodySmall)
                        if (folder.views > 0) Text("${spaceCount(folder.views)}次播放", style = MaterialTheme.typography.bodySmall)
                    }
                }
                HorizontalDivider()
            }
        }
        items(snapshot, key = { it.id }) { EntryLine(it, open) }
        item {
            when {
                loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                error != null -> Failure(error!!) { error = null; loading = true; revision++ }
                more -> TextButton({ loading = true; revision++ }, Modifier.fillMaxWidth()) { Text("加载更多") }
                snapshot.isEmpty() -> Text("暂无视频", Modifier.padding(18.dp))
            }
        }
    }
}

// ---- 粉丝勋章 ----

@Composable
fun FansMedalsPage(open: Open, back: () -> Unit) {
    val active = signedIn()
    var refresh by remember { mutableIntStateOf(0) }
    var total by remember { mutableStateOf<Int?>(null) }
    Column {
        Heading("粉丝勋章" + (total?.let { "($it)" } ?: ""), back) {
            if (active != null) IconButton({ refresh++ }) { Icon(Icons.Default.Refresh, "刷新粉丝勋章") }
        }
        if (active == null) {
            SignedOut(open)
            return@Column
        }
        ContentWidth { Column(Modifier.fillMaxWidth()) {
            key(active, refresh) { MedalList(active, open) { total = it } }
        } }
    }
}

private val MEDAL_WEIGHTS = listOf(5f, 6f, 3f, 3f, 5f)

@Composable
private fun MedalList(active: Active, open: Open, counted: (Int?) -> Unit) {
    val app = LocalApp.current
    val colors = MaterialTheme.colorScheme
    var medals by remember { mutableStateOf<List<FansMedal>>(emptyList()) }
    var page by remember { mutableIntStateOf(1) }
    var more by remember { mutableStateOf(true) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var change by remember { mutableStateOf<FansMedal?>(null) }
    LaunchedEffect(revision) {
        if (!more) return@LaunchedEffect
        val wanted = page
        val result = withContext(Dispatchers.IO) { runCatching { app.accounts.scoped(active) { fansMedals(it, wanted) } } }
        result.onSuccess { batch ->
            val merged = (medals + batch.medals).distinctBy { it.id }
            val total = batch.total
            counted(total)
            more = batch.more && merged.size > medals.size && (total == null || merged.size < total)
            medals = merged
            page = wanted + 1
        }.onFailure { error = it.readable() }
        loading = false
    }
    val snapshot = medals
    LazyColumn {
        if (snapshot.isNotEmpty()) item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                listOf("勋章", "主播昵称", "累计", "获得", "操作").forEachIndexed { i, label ->
                    Text(label, Modifier.weight(MEDAL_WEIGHTS[i]), fontSize = 13.sp, color = colors.onSurfaceVariant)
                }
            }
        }
        itemsIndexed(snapshot, key = { _, m -> m.id }) { index, medal ->
            Row(Modifier.fillMaxWidth().background(if (index % 2 == 0) colors.surfaceContainer else Color.Transparent)
                .padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(MEDAL_WEIGHTS[0])) {
                    Text("${medal.name} ${medal.level}", Modifier.clip(RoundedCornerShape(4.dp))
                        .background(colors.secondaryContainer).padding(horizontal = 6.dp, vertical = 3.dp),
                        fontSize = 12.sp, maxLines = 1, color = colors.onSecondaryContainer)
                }
                Text(medal.anchor.ifBlank { "UID ${medal.anchorMid}" },
                    Modifier.weight(MEDAL_WEIGHTS[1]).clickable(medal.anchorMid > 0) { open("user:${medal.anchorMid}") },
                    fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${medal.intimacy}/${spaceCount(medal.nextIntimacy)}", Modifier.weight(MEDAL_WEIGHTS[2]),
                    fontSize = 13.sp, color = colors.outline)
                Text("${medal.todayFeed}/${spaceCount(medal.dayLimit)}", Modifier.weight(MEDAL_WEIGHTS[3]),
                    fontSize = 13.sp, color = colors.outline)
                Box(Modifier.weight(MEDAL_WEIGHTS[4])) {
                    Text(if (medal.wearing) "取消佩戴" else "佩戴", Modifier.clip(RoundedCornerShape(4.dp))
                        .border(1.dp, colors.primary.copy(alpha = .6f), RoundedCornerShape(4.dp))
                        .clickable { change = medal }.padding(horizontal = 4.dp, vertical = 2.dp),
                        fontSize = 12.sp, color = colors.primary, maxLines = 1)
                }
            }
        }
        item {
            when {
                loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                error != null -> Failure(error!!) { error = null; loading = true; revision++ }
                more -> TextButton({ loading = true; revision++ }, Modifier.fillMaxWidth()) { Text("加载更多") }
                snapshot.isEmpty() -> Text("暂无粉丝勋章", Modifier.padding(18.dp))
            }
        }
    }
    change?.let { target ->
        val wearing = target.wearing
        ConfirmWrite(if (wearing) "取消佩戴这个粉丝勋章？" else "佩戴这个粉丝勋章？",
            "${target.name} ${target.level} · ${target.anchor}", if (wearing) "取消佩戴" else "佩戴", { change = null }, {
                app.accounts.scoped(active) { if (wearing) takeOffMedal(it) else wearMedal(it, target.id) }
            }, {
                change = null
                medals = medals.map {
                    when {
                        it.id == target.id -> it.copy(wearing = !wearing)
                        !wearing && it.wearing -> it.copy(wearing = false)
                        else -> it
                    }
                }
            })
    }
}

// ---- 空间设置 ----

@Composable
fun SpaceSettingsPage(open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val active = signedIn()
    var revision by remember { mutableIntStateOf(0) }
    var saved by remember { mutableStateOf<List<List<PrivacySwitch>>?>(null) }
    var edited by remember { mutableStateOf<List<List<PrivacySwitch>>?>(null) }
    var save by remember { mutableStateOf(false) }
    var leave by remember { mutableStateOf(false) }
    val dirty = edited != null && edited != saved
    BackHandler(dirty) { leave = true }
    Column {
        Heading("空间设置", { if (dirty) { leave = true } else back() }) {
            if (active != null) TextButton({ save = true }, enabled = dirty) { Text("保存") }
        }
        if (active == null) {
            SignedOut(open)
            return@Column
        }
        ContentWidth(Modifier.verticalScroll(rememberScrollState())) { Column(Modifier.fillMaxWidth()) {
            Load(active to revision, { app.accounts.scoped(active) { spacePrivacy(it) } }) { loaded ->
                LaunchedEffect(loaded) { saved = loaded; edited = loaded }
                val groups = edited ?: loaded
                groups.forEachIndexed { g, group ->
                    HorizontalDivider(thickness = 12.dp, color = MaterialTheme.colorScheme.surfaceVariant)
                    group.forEachIndexed { i, item ->
                        val toggle = { on: Boolean ->
                            edited = groups.mapIndexed { gi, list ->
                                if (gi != g) list else list.mapIndexed { ii, s -> if (ii == i) s.turned(on) else s }
                            }
                        }
                        ListItem({ Text(item.name) }, Modifier.clickable { toggle(!item.on) },
                            trailingContent = { Switch(item.on, { toggle(it) }) })
                        if (i < group.lastIndex) HorizontalDivider(Modifier.padding(start = 16.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant)
                    }
                }
                HorizontalDivider(thickness = 12.dp, color = MaterialTheme.colorScheme.surfaceVariant)
            }
        } }
    }
    val current = edited
    if (save && active != null && current != null) {
        val before = saved.orEmpty().flatten().associateBy { it.key }
        val changes = current.flatten().filter { before[it.key]?.on != it.on }
            .joinToString("\n") { (if (it.on) "开启：" else "关闭：") + it.name }
        ConfirmWrite("保存空间设置？", changes.ifBlank { "没有修改" }, "保存", { save = false }, {
            app.accounts.scoped(active) { saveSpacePrivacy(it, current) }
        }, {
            save = false
            saved = current
            app.note("空间设置已保存")
        })
    }
    if (leave) AlertDialog({ leave = false }, title = { Text("放弃未保存的修改？") },
        text = { Text("空间设置的修改还没有保存到账号。") },
        confirmButton = { TextButton({ leave = false; back() }) { Text("放弃") } },
        dismissButton = { TextButton({ leave = false }) { Text("继续编辑") } })
}
