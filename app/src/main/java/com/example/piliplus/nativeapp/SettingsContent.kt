package com.example.piliplus.nativeapp

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import java.net.URI
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

@Composable
internal fun AccountModeInfo(values: Map<String, *>, modifier: Modifier) {
    val identity by LocalApp.current.accounts.state.collectAsState()
    val active = (identity as? Identity.Signed)?.account
    val recorder = identity.forUse(Purpose.HISTORY)
    val enabled = recorder?.reportHistory?.collectAsState()?.value == true
    val private = AppSettings.incognito.read(values)
    var show by rememberSaveable { mutableStateOf(false) }
    ListItem({ Text("了解账号模式") }, modifier.clickable { show = true }, supportingContent = {
        Text((if (active == null) "当前为游客" else "当前已登录") + if (private) " · 无痕已开启" else "")
    })
    if (show) AlertDialog({ show = false }, title = { Text("账号模式详情") }, text = {
        SelectionContainer {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                for (purpose in Purpose.entries) {
                    val selected = identity.forUse(purpose)
                    Text(purpose.label + " · " + (selected?.let { "UID ${it.profile.mid}" } ?: "游客"))
                }
                Text("搜索、热搜与直播列表只在开启个性化时使用推荐账号。明确选择记录观看账号后，直播间信息和取流也使用该账号。视频取流用于投稿、剧集和投屏。")
                Text("登录请求示例（当前账号）\n消息、在线收藏与关注管理需要账号授权。切换账号后，本机记录也随账号切换。")
                Text("无痕模式不会退出账号，也不会清除已有记录。主动搜索、点赞、评论等操作仍会访问相应服务。")
                Text(when {
                    private -> "播放进度同步已由无痕模式暂停"
                    recorder == null -> "记录观看已设为游客"
                    !enabled -> "当前账号未开启播放进度同步"
                    else -> "当前账号已开启播放进度同步"
                })
                var expanded by remember { mutableStateOf(false) }
                TextButton({ expanded = !expanded }) { Text(if (expanded) "收起接口列表" else "查看各用途接口") }
                if (expanded) for (purpose in Purpose.entries) {
                    Text(purpose.label, style = MaterialTheme.typography.titleMedium)
                    Text(purpose.requestPaths().joinToString("\n"), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }, confirmButton = { TextButton({ show = false }) { Text("确认") } })
}

internal data class SuggestedSearch(val keyword: String, val label: String)

internal fun Bili.discoveryWords(): List<SuggestedSearch> =
    api("https://app.bilibili.com/x/v2/search/recommend", "build" to 8430300, "channel" to "master",
        "version" to "8.43.0", "c_locale" to "zh_CN", "mobi_app" to "android", "platform" to "android",
        "s_locale" to "zh_CN", "from" to 2).obj("data").list("list").mapNotNull {
        val word = (it.opt("keyword") as? String)?.trim()?.takeIf { text -> text.length in 1..200 }
            ?: return@mapNotNull null
        val label = (it.opt("show_name") as? String)?.trim()?.takeIf { text -> text.length in 1..200 }
        SuggestedSearch(word, label ?: word)
    }.distinctBy { it.keyword }.take(24)

@Composable
internal fun DiscoveryWords(submit: (String) -> Unit) {
    var revision by remember { mutableIntStateOf(0) }
    val reader = purposeReader()
    val words by produceState<List<SuggestedSearch>?>(null, revision, reader) {
        value = null
        try {
            value = reader.read { discoveryWords() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            value = emptyList()
        }
    }
    Heading("搜索发现") {
        TextButton({ revision++ }, enabled = words != null) { Text("换一批") }
    }
    when {
        words == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        words.isNullOrEmpty() -> Text("暂无推荐词", style = MaterialTheme.typography.bodySmall)
        else -> key(revision) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                words.orEmpty().forEach { item -> SuggestionChip({ submit(item.keyword) }, { Text(item.label) }) }
            }
        }
    }
}

// Cover only the image CDN's plain static paths. Preserve existing transforms, signatures,
// non-CDN origins and animated images verbatim.
internal fun qualityUrl(raw: String, quality: Int): String {
    if (quality !in 1..99) return raw
    val uri = runCatching { URI(raw) }.getOrNull() ?: return raw
    if (uri.scheme != "https" || uri.rawUserInfo != null || uri.rawQuery != null ||
        uri.rawFragment != null || uri.port != -1 || uri.host?.endsWith(".hdslb.com") != true) return raw
    if ('@' in uri.rawPath || uri.rawPath.substringAfterLast('.').lowercase() !in listOf("jpg", "jpeg", "png", "webp")) return raw
    return "$raw@${quality}q.webp"
}

@Composable
internal fun ContentImage(model: String, contentDescription: String?, modifier: Modifier,
                          contentScale: ContentScale = ContentScale.Fit, preview: Boolean = false) {
    val values = LocalAppearance.current
    val quality = (if (preview) AppSettings.previewQuality else AppSettings.imageQuality).read(values)
    val shade = if (preview || MaterialTheme.colorScheme.surface.luminance() > .5f) 0 else AppSettings.dimImages.read(values)
    val color = when (shade) {
        1 -> Color(0xffd9d9d9)
        2 -> Color(0xffb3b3b3)
        3 -> Color(0xff8c8c8c)
        4 -> Color(0xffffe1bf)
        else -> null
    }
    AsyncImage(remember(model, quality) { qualityUrl(model, quality) }, contentDescription, modifier,
        contentScale = contentScale, colorFilter = color?.let { ColorFilter.lighting(it, Color.Black) })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Refreshable(refreshing: Boolean, refresh: () -> Unit, modifier: Modifier,
                         content: @Composable BoxScope.() -> Unit) {
    val state = rememberPullToRefreshState()
    val threshold = AppSettings.refreshDistance.read(LocalAppearance.current).dp
    Box(modifier.pullToRefresh(refreshing, state, threshold = threshold, onRefresh = refresh)) {
        content()
        PullToRefreshDefaults.Indicator(state, refreshing, Modifier.align(Alignment.TopCenter), threshold = threshold)
    }
}

internal fun Bili.relatedFor(id: String, rules: RcmdRules?): List<Entry> {
    if (rules == null) return related(id)
    val rows = api("/x/web-interface/archive/related", "bvid" to id).list("data")
    val zones = rows.associate { it.str("bvid") to it.str("tname") }
    return parseRecommend(JSONObject().put("item", JSONArray(rows))).filterNot {
        rules.blocks(it.copy(zone = zones[it.entry.id].orEmpty()))
    }.map { it.entry }
}

internal fun PiliApp.relatedRules(account: Active?): RcmdRules? =
    if (AppSettings.filterRelated.read(prefs)) RcmdRules.read(prefs, feedbackPrefs(accounts.playbackOwner(account, Purpose.RECOMMEND))).copy(exemptFollowed = false) else null

@Composable
internal fun VideoIntroduction(description: String) {
    val values = LocalAppearance.current
    val wide = rememberWindowLayout().landscape
    val initiallyExpanded = AppSettings.expandIntro.read(values) || (wide && AppSettings.expandWide.read(values))
    var expanded by remember(description, initiallyExpanded) { mutableStateOf(initiallyExpanded) }
    var canExpand by remember(description) { mutableStateOf(false) }
    Text(description, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium,
        maxLines = if (expanded) Int.MAX_VALUE else 3, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        onTextLayout = { canExpand = it.hasVisualOverflow || it.lineCount > 3 })
    if (canExpand) TextButton({ expanded = !expanded }) { Text(if (expanded) "收起简介" else "展开简介") }
}
