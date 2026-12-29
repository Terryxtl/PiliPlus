package com.example.piliplus.nativeapp

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONObject

internal data class CardAction(val text: String, val route: String)
internal data class MatchSide(val name: String, val image: String)
internal data class MatchTeams(val left: MatchSide, val right: MatchSide, val score: String, val status: String)
internal data class DynamicAttachment(
    val title: String, val subtitle: String, val route: String, val image: String = "",
    val action: CardAction? = null, val detail: CardAction? = null, val teams: MatchTeams? = null,
    val goods: Boolean = false,
)

// Only accept official links. Never interpret raw card data as a local route or intent.
internal fun cardRoute(raw: String): String {
    val url = raw.trim().https()
    val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return ""
    val host = uri.host?.lowercase() ?: return ""
    if (uri.rawUserInfo != null || uri.port !in setOf(-1, 443) || !host.endsWith(".bilibili.com")) return ""
    return dynamicLink(url)
}

internal fun dynamicAttachments(additional: JSONObject): List<DynamicAttachment> {
    val type = additional.str("type").removePrefix("ADDITIONAL_TYPE_").lowercase().ifEmpty {
        listOf("goods", "match", "upower_lottery", "common").firstOrNull { additional.has(it) } ?: return emptyList()
    }
    val card = additional.optJSONObject(type) ?: return emptyList()
    fun JSONObject.image(key: String = "cover") = articleImage(str(key)).orEmpty()
    fun JSONObject.label(key: String) = str(key).decodeEntities().trim()
    fun JSONObject.destination() = cardRoute(str("jump_url"))
    if (type == "goods") return card.list("items").mapNotNull { item ->
        val title = item.label("name").ifBlank { return@mapNotNull null }
        val route = item.destination()
        val price = item.label("price").let { if (it.isBlank()) "" else "$it 起" }
        val action = item.label("jump_desc").takeIf(String::isNotBlank)?.let { CardAction(it, route) }
        DynamicAttachment(title, price, route, item.image(), action, goods = true)
    }
    val button = card.obj("button")
    val caption = button.obj("jump_style").label("text").ifBlank { button.obj("check").label("text") }
    val action = caption.takeIf(String::isNotBlank)?.let { CardAction(it, button.destination()) }
    val route = card.destination()
    val result = when (type) {
        "common" -> {
            if (card.str("sub_type") == "game") return emptyList()
            DynamicAttachment(card.label("title"), listOf(card.label("desc1"), card.label("desc2"))
                .filter(String::isNotBlank).joinToString("\n"), route, card.image(), action)
        }
        "upower_lottery" -> {
            val desc = card.obj("desc")
            DynamicAttachment(card.label("title"), card.obj("hint").label("text"), route, action = action,
                detail = desc.label("text").takeIf(String::isNotBlank)?.let { CardAction(it, desc.destination()) })
        }
        "match" -> {
            val info = card.obj("match_info")
            fun side(key: String) = info.obj(key).let { MatchSide(it.label("name"), it.image("pic")) }
            val score = info.optJSONArray("center_top")?.let { array ->
                (0 until array.length()).joinToString(" ") { array.optString(it) }
            }.orEmpty()
            DynamicAttachment(info.label("title"), info.label("sub_title"), route, action = action,
                teams = MatchTeams(side("left_team"), side("right_team"), score, info.label("center_bottom")))
        }
        else -> return emptyList()
    }
    return listOf(result).filter { it.title.isNotEmpty() || it.subtitle.isNotEmpty() || it.detail != null || it.teams != null }
}

@Composable
internal fun AttachmentCard(card: DynamicAttachment, open: Open) {
    val colors = MaterialTheme.colorScheme
    var pending by remember(card) { mutableStateOf(false) }
    fun visit(route: String) {
        if (route.isEmpty()) return
        if (card.goods) pending = true else open(route)
    }
    Surface(shape = MaterialTheme.shapes.medium, color = colors.surfaceContainer) {
        Row(Modifier.fillMaxWidth().clickable(enabled = card.route.isNotEmpty()) { visit(card.route) }
            .padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (card.image.isNotEmpty()) ContentImage(card.image, null, Modifier.size(46.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (card.title.isNotEmpty()) Text(card.title, style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (card.subtitle.isNotEmpty()) Text(card.subtitle, style = MaterialTheme.typography.bodySmall,
                    color = if (card.goods) colors.primary else colors.onSurfaceVariant)
                card.detail?.let {
                    Text(it.text, Modifier.clickable(enabled = it.route.isNotEmpty()) { visit(it.route) }
                        .padding(vertical = 6.dp), color = colors.primary)
                }
                card.teams?.let { match ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        MatchTeam(match.left)
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(match.score, style = MaterialTheme.typography.titleMedium)
                            Text(match.status, style = MaterialTheme.typography.bodySmall)
                        }
                        MatchTeam(match.right)
                    }
                }
            }
            card.action?.let { button ->
                FilledTonalButton({ visit(button.route) }, Modifier.widthIn(max = 108.dp),
                    enabled = button.route.isNotEmpty(), contentPadding = PaddingValues(horizontal = 10.dp)) {
                    Text(button.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
    if (pending) AlertDialog({ pending = false }, title = { Text("打开商品详情？") },
        text = { Text(card.title + "\n仅打开链接，不会下单或支付。") },
        confirmButton = { TextButton({ pending = false; open(card.route) }) { Text("查看详情") } },
        dismissButton = { TextButton({ pending = false }) { Text("取消") } })
}

@Composable
private fun RowScope.MatchTeam(side: MatchSide) {
    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
        if (side.image.isNotEmpty()) ContentImage(side.image, null, Modifier.size(30.dp))
        Text(side.name, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
