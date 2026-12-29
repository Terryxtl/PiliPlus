package com.example.piliplus.nativeapp

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Port of upstream lib/pages/settings_search: search every native setting row and open it.

/**
 * One searchable setting. [route] is the page that holds it ("settings" for rows on the main
 * settings page, null when it can only be reached from inside another page). [key] names the row
 * on the main settings page; for boolean prefs [toggle] is the default value, and the search
 * result shows the switch itself, like upstream renders the setting widget in its results.
 */
internal data class SettingEntry(
    val title: String,
    val group: String,
    val route: String?,
    val key: String? = null,
    val keywords: List<String> = emptyList(),
    val summary: String = "",
    val toggle: Boolean? = null,
    val signed: Boolean = false,
) {
    /** Route opened for this result; rows on the main settings page carry their key for highlighting. */
    val target: String?
        get() = if (route == "settings" && key != null) "settings:$key" else route

    internal val haystack: String by lazy {
        (listOf(title, group, summary) + keywords).joinToString("\n").lowercase()
    }
}

private const val SET_GENERAL = "通用设置"
private const val SET_PLAYBACK = "播放设置"
private const val SET_ACCOUNT = "账号"
private const val SET_MESSAGE = "消息"
private const val SET_LIVE = "直播"

// FeedSettingsPage has a variable number of blocked uploaders after row 10.
private val feedSettingRows = mapOf(
    "搜索默认词" to 1, "点赞率" to 4, "标题关键词过滤" to 5, "分区关键词过滤" to 6,
    "视频时长" to 7, "播放量" to 8, "已关注UP豁免推荐过滤" to 9,
    "保留首页推荐刷新" to 12, "显示上次看到位置提示" to 13, "动态关键词过滤" to 15,
    "屏蔽带货动态" to 16, "消息未读标记" to 18, "消息未读类型" to 19,
)

internal fun feedSettingIndex(title: String, uploaders: Int): Int {
    val row = feedSettingRows[title] ?: return 0
    return if (row > 10) row + uploaders else row
}

/** Existing shortcuts and account destinations, extended by the category fields below. */
internal val SETTING_ENTRIES: List<SettingEntry> = listOf(
    SettingEntry("设置代理", "其它设置", "settings:$GUEST_PROXY", keywords = listOf("HTTP", "代理", "网络")),
    SettingEntry("首页标签页", SET_GENERAL, "homeTabs", keywords = listOf("标签", "排序", "分区", "隐藏")),
    SettingEntry("首页推荐来源", SET_GENERAL, "feedSettings", keywords = listOf("推荐与动态过滤", "关键词", "Web", "App", "桌面端")),
    SettingEntry("主题模式", SET_GENERAL, "settings", "theme", listOf("跟随系统", "亮色", "暗色", "深色", "夜间", "外观", "主题")),
    SettingEntry("自动播放", SET_GENERAL, "settings", "auto", listOf("播放", "打开视频"), toggle = true),
    SettingEntry("显示弹幕", SET_GENERAL, "settings", "dm", listOf("弹幕", "开关"), toggle = true),
    SettingEntry("记忆播放", SET_GENERAL, "settings", "resume", listOf("进度", "续播", "断点", "上次播放"), toggle = true),
    SettingEntry("续播上次分P", SET_GENERAL, "settings", "continuePlayingPart", listOf("记忆播放", "选集"),
        "登录后记忆播放开启时生效", toggle = true),
    SettingEntry("无痕模式", SET_GENERAL, "settings", "private", listOf("隐私", "历史", "观看记录", "搜索记录", "搜索历史"),
        "不新增观看和搜索记录", toggle = false),
    SettingEntry("弹幕屏蔽", SET_GENERAL, "danmakuBlock", null,
        listOf("关键词", "正则", "用户", "UID", "过滤", "弹幕", "屏蔽词"), "按关键词、正则或用户过滤，登录后可管理云端规则"),
    SettingEntry("WebDAV 备份", SET_GENERAL, "webdav", null, listOf("备份", "恢复", "还原", "WebDAV", "同步", "导出", "导入"),
        "通过本地文件或 WebDAV 备份与恢复，支持上游设置迁移"),
    SettingEntry("空降助手", SET_GENERAL, "sponsorBlock", null,
        listOf("SponsorBlock", "跳过", "赞助", "恰饭", "推广", "三连", "片头", "片尾", "开场", "片段", "精彩时刻", "填充", "离题", "非音乐"),
        "跳过赞助、片头片尾等片段（第三方服务，默认关闭）"),
    SettingEntry("请求分离音视频轨道（DASH）", SET_PLAYBACK, "settings", "separateTracks",
        listOf("DASH", "音轨", "画质", "分离", "音频"), "下次打开视频时生效", toggle = false),
    SettingEntry("默认清晰度", SET_PLAYBACK, "settings", "quality",
        listOf("画质", "分辨率", "清晰度", "360P", "480P", "720P", "1080P")),
    SettingEntry("关于", SET_PLAYBACK, "settings", "about", listOf("版本", "PiliPlus", "许可", "GPL", "开源", "署名", "声明")),
    SettingEntry("了解账号模式", SET_ACCOUNT, "settings:accountMode", keywords = listOf("API", "游客", "无痕模式")),
    SettingEntry("账号管理", SET_ACCOUNT, "accounts", null, listOf("切换账号", "多账号", "退出登录", "登出", "移除账号")),
    SettingEntry("扫码登录", SET_ACCOUNT, "login", null, listOf("登录", "二维码", "添加账号", "密码登录", "短信登录", "Cookie 导入")),
    SettingEntry("同步播放进度", SET_ACCOUNT, "profile", null, listOf("历史", "上传", "进度", "心跳", "观看记录"),
        "在“我的”页选择记录观看账号后开启"),
    SettingEntry("关注分组", SET_ACCOUNT, "followGroups", null, listOf("分组", "关注", "标签", "新建分组"), signed = true),
    SettingEntry("分组排序", SET_ACCOUNT, "followTagSort", null, listOf("分组", "排序", "关注"), signed = true),
    SettingEntry("黑名单管理", SET_ACCOUNT, "blacklist", null, listOf("黑名单", "拉黑", "屏蔽用户"), signed = true),
    SettingEntry("我的订阅", SET_ACCOUNT, "subscriptions", null, listOf("订阅", "合集", "追更"), signed = true),
    SettingEntry("粉丝勋章", SET_ACCOUNT, "fansMedals", null, listOf("勋章", "佩戴", "粉丝牌"), signed = true),
    SettingEntry("登录记录", SET_ACCOUNT, "accountLogs:0", null, listOf("账号记录", "登录", "IP", "地理位置"), signed = true),
    SettingEntry("经验记录", SET_ACCOUNT, "accountLogs:1", null, listOf("账号记录", "经验", "等级"), signed = true),
    SettingEntry("硬币记录", SET_ACCOUNT, "accountLogs:2", null, listOf("账号记录", "硬币", "投币"), signed = true),
    SettingEntry("登录设备", SET_ACCOUNT, "loginDevices", null, listOf("设备", "下线", "安全"), signed = true),
    SettingEntry("空间设置", SET_ACCOUNT, "spaceSettings", null,
        listOf("空间隐私", "隐私", "公开", "收藏", "追番", "追剧", "追漫", "投币", "点赞", "游戏", "装扮",
            "关注列表", "粉丝列表", "粉丝勋章", "学校", "直播回放", "充电", "课堂"), signed = true),
    SettingEntry("收藏夹排序", SET_ACCOUNT, "favFolderSort", null, listOf("收藏夹", "排序", "收藏"), signed = true),
    SettingEntry("消息设置", SET_MESSAGE, "whisperSettings", null,
        listOf("私信", "未关注人消息", "消息屏蔽词", "提醒", "回复", "点赞", "@"), signed = true),
    SettingEntry("未关注人消息", SET_MESSAGE, "whisperFolded:unfollowed", null, listOf("私信", "折叠", "陌生人"), signed = true),
    SettingEntry("应援团消息", SET_MESSAGE, "whisperFolded:group", null, listOf("私信", "折叠", "应援团"), signed = true),
    SettingEntry("直播弹幕屏蔽", SET_LIVE, null, null, listOf("直播", "弹幕", "屏蔽", "关键词", "用户", "等级", "全局屏蔽"),
        "在直播间的弹幕区点“屏蔽”打开，规则保存在账号", signed = true),
) + feedSettingRows.keys.map { title ->
    SettingEntry(title, "推荐与动态过滤", "settings:feed/$title")
} + AppSettings.fields.filterNot { it.key in setOf("theme", "auto", "dm", "resume", "continuePlayingPart", "private", "separateTracks", "quality") }
    .map { field ->
        SettingEntry(field.title, field.group.title, "settings:" + field.key,
            keywords = (field as? Choice<*>)?.choices?.values?.toList().orEmpty(), summary = field.description)
    }

/** Case-insensitive match of every whitespace-separated word; titles that match rank first. */
internal fun searchSettings(query: String, entries: List<SettingEntry> = SETTING_ENTRIES): List<SettingEntry> {
    val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return emptyList()
    val whole = words.joinToString(" ")
    return entries.filter { entry -> words.all { it in entry.haystack } }
        .sortedBy { entry ->
            val title = entry.title.lowercase()
            when {
                title.startsWith(whole) -> 0
                whole in title -> 1
                words.all { it in title } -> 2
                else -> 3
            }
        }
}

/** The key part of `settings:<key>`, or null for plain `settings`. */
internal fun settingsFocus(screen: String): String? =
    screen.substringAfter("settings:", "").takeIf { it.isNotEmpty() }

/**
 * Highlights and scrolls to the settings row named [key] when the page was opened as
 * `settings:<key>` from the settings search. Meant for the rows in Personal.kt `Settings`.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.settingFocus(key: String, focus: String?): Modifier {
    if (key != focus) return this
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(requester) {
        delay(150)
        runCatching { requester.bringIntoView() }
    }
    return this.bringIntoViewRequester(requester).background(MaterialTheme.colorScheme.secondaryContainer)
}

/** Route `settingsSearch`. */
@Composable
internal fun SettingsSearchPage(open: Open, back: () -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    var query by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(focus) { runCatching { focus.requestFocus() } }
    val results = remember(query) { searchSettings(query) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
            OutlinedTextField(query, { query = it.take(40) }, Modifier.weight(1f).focusRequester(focus),
                placeholder = { Text("搜索设置项") }, singleLine = true, shape = RoundedCornerShape(28.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Default.Clear, "清空输入") }
                })
            Spacer(Modifier.width(12.dp))
        }
        ContentWidth(Modifier.weight(1f)) {
            when {
                query.isBlank() -> Text("输入关键词查找设置，例如“弹幕”“隐私”“清晰度”", Modifier.padding(20.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                results.isEmpty() -> Text("没有找到相关设置", Modifier.padding(20.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(results, key = { it.title }) { SettingResult(it, open) }
                }
            }
        }
    }
}

@Composable
private fun SettingResult(entry: SettingEntry, open: Open) {
    val app = LocalApp.current
    val details = listOf(entry.group, entry.summary, if (entry.signed) "需登录" else "")
        .filter { it.isNotEmpty() }.joinToString(" · ")
    val prefKey = entry.key
    val field = AppSettings.fields.find { it.key == prefKey || entry.target == "settings:" + it.key }
    if (field is Flag) {
        val checked = field.read(rememberSettings(app.prefs))
        val store = remember(app) { SettingsStore(app.prefs) }
        val feedback = rememberFeedback()
        val change = { on: Boolean ->
            app.writes.launch {
                if (!store.save(field, on)) app.note("保存失败，请重试")
                else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { feedback() }
            }
            Unit
        }
        // The previous commit may already be visible before its preference listener recomposes.
        ListItem({ Text(entry.title) }, Modifier.clickable { change(!field.read(app.prefs)) },
            supportingContent = { Text(details) },
            trailingContent = { Switch(checked, change) })
        return
    }
    ListItem({ Text(entry.title) }, Modifier.clickable {
        val target = entry.target
        if (target == null) app.note(entry.summary.ifEmpty { "请在对应页面中打开" }) else open(target)
    }, supportingContent = { Text(details) },
        trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) })
}
