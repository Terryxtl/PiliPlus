package com.example.piliplus.nativeapp

import android.os.SystemClock
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Home extras and the local filter settings page ("feedSettings").
// Upstream: lib/pages/setting/models/recommend_settings.dart (推荐过滤), extra_settings.dart
// (搜索默认词, 动态关键词过滤, 屏蔽带货动态), style_settings.dart (消息未读标记, 消息未读类型),
// lib/pages/home/view.dart (searchBar, msgBadge) and lib/pages/main/view.dart (userAndSearchVertical).

/** 搜索默认词 shared by the home search pill and the search page placeholder. */
internal object SearchDefaultWord {
    var value by mutableStateOf("")
        private set
    private var source by mutableStateOf<Any?>(null)
    fun forReader(reader: PurposeReader) = if (reader.cacheKey === source) value else ""

    private var checkedAt: Long? = null
    private const val PERIOD = 5 * 60_000L

    /** Upstream checks again when Home is shown and five minutes have passed. */
    suspend fun refresh(reader: PurposeReader, force: Boolean = false) {
        if (reader.cacheKey !== source) clear()
        source = reader.cacheKey
        val now = SystemClock.elapsedRealtime()
        val last = checkedAt
        if (!force && last != null && now - last < PERIOD) return
        checkedAt = now
        try {
            val word = reader.read { searchDefaultWord() }
            if (source === reader.cacheKey) value = word
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Upstream ignores failures and keeps the previous word.
        }
    }

    fun clear() {
        value = ""
        source = null
        checkedAt = null
    }
}

/** Loads the default word while [enabled]; clears it otherwise. Call from Home. */
@Composable
internal fun SearchDefaultWordEffect() {
    val app = LocalApp.current
    val enabled = !AppSettings.incognito.read(app.prefs) && app.prefs.getBoolean(PREF_SEARCH_DEFAULT_WORD, false)
    val reader = purposeReader()
    LaunchedEffect(enabled, reader) {
        if (enabled) SearchDefaultWord.refresh(reader) else SearchDefaultWord.clear()
    }
}

/**
 * Home's message button with the chosen unread types and badge style (upstream msgBadge).
 * Counts refresh each time Home is shown, at most once a minute (Unread's own limit); nothing runs
 * in the background. Opening the message centre hides the badge until the counts change.
 */
@Composable
internal fun HomeMailButton(open: Open) {
    val app = LocalApp.current
    val owner = signedIn()
    LaunchedEffect(owner) { owner?.unread?.refresh(app.accounts, owner) }
    val allCounts = owner?.unread?.counts ?: emptyMap()
    val counts = if (AppSettings.hideLikes.read(LocalAppearance.current)) allCounts - Inbox.LIKES else allCounts
    var seen by remember(owner) { mutableStateOf<Map<Inbox, Int>?>(null) }
    val badge = if (seen == counts) null else unreadBadge(counts, unreadTypes(app.prefs), badgeMode(app.prefs))
    IconButton({
        seen = counts
        open("messages")
    }) {
        BadgedBox(badge = {
            when {
                badge == null -> Unit
                badge.isEmpty() -> Badge()
                else -> Badge { Text(badge) }
            }
        }) { Icon(Icons.Default.Email, "消息中心") }
    }
}

/**
 * Top of the navigation rail on wide windows (upstream userAndSearchVertical): 个人中心, 消息中心, 搜索.
 * Meant for `NavigationRail(header = { RailHeader(open) })` together with `Home(..., topBar = false)`.
 */
@Composable
internal fun RailHeader(open: Open) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        IconButton({ open("profile") }) { Icon(Icons.Default.AccountCircle, "个人中心") }
        HomeMailButton(open)
        IconButton({ open("search") }) { Icon(Icons.Default.Search, "搜索") }
    }
}

/**
 * 更多 menu for a dynamic's author with upstream's 临时屏蔽 (hidden until the app restarts).
 * [hidden] lets the feed drop that author's loaded items at once.
 */
@Composable
internal fun DynamicAuthorMenu(mid: String, name: String, hidden: () -> Unit) {
    val app = LocalApp.current
    val id = mid.toLongOrNull()?.takeIf { it > 0 } ?: return
    var menu by remember { mutableStateOf(false) }
    Box {
        IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, "动态操作") }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text("临时屏蔽：$name") }, {
                menu = false
                DynamicTempBan.add(id)
                hidden()
                app.note("已临时屏蔽$name($id)，重启恢复")
            })
        }
    }
}

internal fun PiliApp.feedbackPrefs(owner: Active?) = feedbackPrefs(owner?.profile?.mid ?: 0L)

internal fun feedbackFile(owner: Long) = if (owner == 0L) "settings" else "feedback_$owner"

internal fun PiliApp.feedbackPrefs(owner: Long) =
    getSharedPreferences(feedbackFile(owner), android.content.Context.MODE_PRIVATE)

internal fun blockUploaderAction(app: PiliApp, owner: Active?) =
    CoverAction({ entry ->
        if (entry.mid.toLongOrNull()?.let { it > 0 } == true && entry.by.isNotBlank()) "屏蔽：${entry.by}" else null
    }) { entry ->
        val mid = entry.mid.toLongOrNull() ?: 0L
        if (mid > 0) {
            RcmdRules.blockUp(app.feedbackPrefs(owner), BlockedUp(mid, entry.by))
            app.note("已屏蔽 ${entry.by}，可在推荐与动态过滤中解除")
        }
        val hidden: (Entry) -> Boolean = { mid > 0 && it.mid == entry.mid }
        hidden
    }

/**
 * Recommend page with the local filters applied. A page that is filtered empty is fetched again
 * (the service returns a fresh batch each time), at most three times, as upstream keeps loading.
 */
internal suspend fun filteredRecommend(app: PiliApp, page: Int, source: RecommendSource,
                                       reasons: MutableMap<String, List<FeedReason>>, owner: Active?,
                                       personalized: Boolean): List<Entry> {
    repeat(3) {
        val batch = if (owner != null && personalized) app.accounts.personalFeed(owner, page, source)
            else app.api.guest { recommendVideos(page, source) }
        if (batch.isEmpty()) return emptyList()
        // Apply hides made during pagination to the incoming page too.
        val rules = withContext(Dispatchers.IO) { RcmdRules.read(app.prefs, app.feedbackPrefs(owner)) }
        val kept = batch.filterNot(rules::blocks)
        if (kept.isNotEmpty()) return kept.map { card ->
            if (page == 1) reasons[card.entry.id] = card.reasons
            else if (card.reasons.isNotEmpty()) reasons.putIfAbsent(card.entry.id, card.reasons)
            card.entry
        }
    }
    return emptyList()
}

// ---- 设置页 ----

@Composable
internal fun FeedSettingsPage(open: Open, back: () -> Unit, focus: String? = null) {
    val app = LocalApp.current
    val prefs = app.prefs
    val local = app.feedbackPrefs(LocalApp.current.accounts.state.collectAsState().value.forUse(Purpose.RECOMMEND))
    var revision by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        Heading("推荐与动态过滤", back)
        ContentWidth(Modifier.weight(1f)) {
            key(revision) {
                val ups = RcmdRules.blockedUps(local)
                val initial = focus?.let { feedSettingIndex(it, ups.size) } ?: 0
                val state = androidx.compose.foundation.lazy.rememberLazyListState(initialFirstVisibleItemIndex = initial)
                LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(bottom = 24.dp)) {
                    item { Section("搜索") }
                    item {
                        PrefSwitch("搜索默认词", "是否展示搜索框默认词", PREF_SEARCH_DEFAULT_WORD, false) {
                            if (!it) SearchDefaultWord.clear()
                        }
                    }
                    item { Section("首页推荐") }
                    item { SourceSetting() }
                    item { PrefChoice("点赞率", "%", PREF_RCMD_LIKE_RATIO, RCMD_LIKE_RATIOS) }
                    item { BanWords("标题关键词过滤", PREF_RCMD_BAN_WORDS) }
                    item { BanWords("分区关键词过滤", PREF_ZONE_WORDS) }
                    item { PrefChoice("视频时长", "s", PREF_RCMD_DURATION, RCMD_DURATIONS) }
                    item { PrefChoice("播放量", "", PREF_RCMD_PLAY, RCMD_PLAYS) }
                    item {
                        PrefSwitch("已关注UP豁免推荐过滤", "推荐中已关注用户发布的内容不会被过滤",
                            PREF_RCMD_EXEMPT_FOLLOWED, true)
                    }
                    item {
                        ListItem({ Text("屏蔽的UP主") }, supportingContent = {
                            Text(if (ups.isEmpty()) "在推荐视频的“更多操作”里选择“屏蔽”添加" else "共 ${ups.size} 位，用于推荐、热门和分区投稿榜")
                        })
                    }
                    items(ups.size) { i ->
                        val up = ups[i]
                        ListItem({ Text(up.name.ifBlank { "UID ${up.mid}" }) },
                            Modifier.clickable { open("user:${up.mid}") },
                            supportingContent = { Text("UID ${up.mid}") },
                            trailingContent = {
                                TextButton({
                                    RcmdRules.unblockUp(local, up.mid)
                                    revision++
                                }) { Text("解除") }
                            })
                    }
                    val disliked = local.getStringSet(PREF_RCMD_DISLIKED, emptySet()).orEmpty().size
                    item {
                        ListItem({ Text("不感兴趣的视频") }, supportingContent = { Text("已隐藏 $disliked 个") },
                            trailingContent = {
                                if (disliked > 0) TextButton({
                                    RcmdRules.clearDisliked(local)
                                    revision++
                                }) { Text("清空") }
                            })
                    }
                    item { PrefSwitch("保留首页推荐刷新", "下拉刷新时保留上次内容", KEEP_RECOMMENDATIONS, true) }
                    item { PrefSwitch("显示上次看到位置提示", "保留上次推荐时，在上次刷新位置显示提示", MARK_RECOMMENDATIONS, true) }
                    item { Section("动态") }
                    item { BanWords("动态关键词过滤", PREF_DYN_BAN_WORDS) }
                    item { PrefSwitch("屏蔽带货动态", "隐藏带商品卡片的动态", PREF_DYN_ANTI_GOODS, false) }
                    item { Section("消息") }
                    item {
                        var mode by remember { mutableStateOf(badgeMode(prefs)) }
                        Text("消息未读标记", Modifier.padding(start = 16.dp, top = 8.dp, bottom = 6.dp))
                        Choices(BadgeMode.entries.map { it.label }, mode.ordinal) {
                            mode = BadgeMode.entries[it]
                            prefs.edit().putInt(PREF_MSG_BADGE_MODE, it).apply()
                        }
                    }
                    item {
                        var types by remember { mutableStateOf(unreadTypes(prefs)) }
                        Text("消息未读类型", Modifier.padding(start = 16.dp, top = 12.dp))
                        MsgUnreadType.entries.forEach { type ->
                            ListItem({ Text(type.label) }, Modifier.clickable {
                                types = if (type in types) types - type else types + type
                                prefs.edit().putStringSet(PREF_MSG_UNREAD_TYPES, types.map { it.name }.toSet()).apply()
                            }, trailingContent = { Checkbox(type in types, null) })
                        }
                    }
                    item {
                        Text("以上规则只保存在本机，修改后下拉刷新或重新打开对应页面生效。",
                            Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(title, Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun PrefSwitch(title: String, subtitle: String, key: String, default: Boolean, changed: (Boolean) -> Unit = {}) {
    val prefs = LocalApp.current.prefs
    var checked by remember(key) { mutableStateOf(prefs.getBoolean(key, default)) }
    ListItem({ Text(title) }, Modifier.clickable {
        checked = !checked
        prefs.edit().putBoolean(key, checked).apply()
        changed(checked)
    }, supportingContent = { Text(subtitle) }, trailingContent = { Switch(checked, null) })
}

@Composable
private fun PrefChoice(title: String, suffix: String, key: String, values: List<Int>) {
    val prefs = LocalApp.current.prefs
    var value by remember(key) { mutableIntStateOf(prefs.getInt(key, 0)) }
    Text("$title（低于此值的推荐视频不显示）", Modifier.padding(start = 16.dp, top = 8.dp, bottom = 6.dp))
    Choices(values.map { "$it$suffix" }, values.indexOf(value).coerceAtLeast(0)) {
        value = values[it]
        prefs.edit().putInt(key, value).apply()
    }
}

/** Upstream getBanWordModel: "|" separated words saved as one case-insensitive pattern. */
@Composable
private fun BanWords(title: String, key: String) {
    val app = LocalApp.current
    val prefs = app.prefs
    var saved by remember(key) { mutableStateOf(prefs.getString(key, "").orEmpty()) }
    var editing by remember { mutableStateOf<String?>(null) }
    ListItem({ Text(title) }, Modifier.clickable { editing = saved },
        supportingContent = { Text(saved.ifEmpty { "点击添加" }) })
    val draft = editing
    if (draft != null) {
        val invalid = draft.isNotBlank() && banPattern(draft) == null
        AlertDialog(onDismissRequest = { editing = null }, title = { Text(title) }, text = {
            Column {
                Text("使用|隔开，如：尝试|测试")
                OutlinedTextField(draft, { editing = it.take(2000) }, Modifier.fillMaxWidth().padding(top = 8.dp),
                    minLines = 1, maxLines = 4, isError = invalid,
                    supportingText = { if (invalid) Text("格式无效，保存后不会生效") })
            }
        }, confirmButton = {
            TextButton({
                saved = draft.trim()
                prefs.edit().putString(key, saved).apply()
                editing = null
                app.note("已保存")
            }) { Text("保存") }
        }, dismissButton = { TextButton({ editing = null }) { Text("取消") } })
    }
}
