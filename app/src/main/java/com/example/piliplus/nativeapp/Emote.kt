package com.example.piliplus.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage

// Upstream: lib/pages/emote (EmotePanel + EmotePanelController), data from ReplyHttp.getEmoteList.

/** Default height of [EmotePanel] when the caller does not give one. */
val EmotePanelHeight = 240.dp

/**
 * 表情面板, reusable by any text input (comments, dynamics, whispers).
 *
 * Shows the emote groups for the signed-in account (its own packages included), or the default
 * groups when signed out: one grid per group, the group switcher along the bottom. Tapping an emote
 * calls [onPick] with the text to insert at the cursor, such as "[doge]" (a kaomoji for 颜文字).
 * Nothing is sent. The panel takes the height given by [modifier], [EmotePanelHeight] otherwise,
 * and must not be placed inside a vertically scrolling list.
 *
 * Signature is stable: `EmotePanel(onPick: (String) -> Unit, modifier: Modifier = Modifier)`.
 */
@Composable
fun EmotePanel(onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    val app = LocalApp.current
    val active = signedIn()
    Box(modifier.fillMaxWidth().height(EmotePanelHeight)) {
        Load(active?.profile?.mid ?: 0L, {
            if (active != null) app.accounts.scoped(active) { emotePackages(it) }
            else app.api.guest { emotePackages() }
        }) { packages ->
            if (packages.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("没有数据") }
            else EmoteGroups(packages, onPick)
        }
    }
}

@Composable
private fun EmoteGroups(packages: List<EmotePackage>, onPick: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    var selected by remember(packages) { mutableIntStateOf(0) }
    val index = selected.coerceIn(0, packages.lastIndex)
    val pack = packages[index]
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            key(index, pack.id) { EmoteGrid(pack, onPick) }
        }
        HorizontalDivider(color = colors.surfaceVariant)
        LazyRow(Modifier.fillMaxWidth().height(44.dp), contentPadding = PaddingValues(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            itemsIndexed(packages, key = { i, p -> "$i:${p.id}" }) { i, group ->
                val name = group.name.ifBlank { "表情包 ${i + 1}" }
                Box(Modifier.size(width = if (group.icon.isEmpty()) 64.dp else 40.dp, height = 36.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (i == index) colors.secondaryContainer else colors.surface)
                    .clickable(onClickLabel = name) { selected = i },
                    contentAlignment = Alignment.Center) {
                    if (group.icon.isNotEmpty()) AsyncImage(group.icon, name, Modifier.size(24.dp), contentScale = ContentScale.Fit)
                    else Text(name, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun EmoteGrid(pack: EmotePackage, onPick: (String) -> Unit) {
    val small = pack.emotes.first().small
    val cell = when {
        pack.textOnly -> 96.dp
        small -> 44.dp
        else -> 64.dp
    }
    LazyVerticalGrid(GridCells.Adaptive(cell), Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(pack.emotes, key = { it.text }) { emote ->
            Box(Modifier.fillMaxWidth().height(if (pack.textOnly) 40.dp else cell)
                .clip(RoundedCornerShape(6.dp)).clickable { onPick(emote.text) },
                contentAlignment = Alignment.Center) {
                if (pack.textOnly || emote.url.isEmpty()) Text(emote.text, maxLines = 1, overflow = TextOverflow.Clip,
                    style = MaterialTheme.typography.bodySmall)
                else AsyncImage(emote.url, emote.alias, Modifier.fillMaxSize().padding(6.dp), contentScale = ContentScale.Fit)
            }
        }
    }
}
