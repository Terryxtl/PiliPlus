package com.example.piliplus.nativeapp

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

// IMSettingType 6 opens the fans-group page. Never echo the entire page or other keys
// such as CLOSE_FANS_GROUP. These settings are scoped to the account.
internal data class GroupChoice(val type: Long, val text: String, val selected: Boolean)
internal data class GroupSetting(val id: Long, val title: String, val subtitle: String,
                                val switch: Boolean? = null, val choices: List<GroupChoice> = emptyList(),
                                val window: String? = null, val page: Long? = null) {
    fun request(value: Long): ByteArray {
        require(id in 7L..9L && page == null)
        val setting = ImProto()
        if (switch != null) {
            require(value == if (switch) 0L else 1L)
            setting.data(1, ImProto().number(1, value).string(2, title).string(3, subtitle).bytes())
        } else {
            val chosen = choices.single { it.type == value && !it.selected }
            val selector = ImProto()
            if (window != null) selector.string(1, window)
            choices.forEach {
                selector.data(if (window == null) 1 else 2, ImProto().number(1, it.type).string(2, it.text)
                    .number(3, if (it == chosen) 1 else 0).bytes())
            }
            if (window == null) setting.data(2, selector.bytes())
            else setting.data(3, ImProto().string(3, title).string(4, subtitle).string(5, chosen.text)
                .data(7, selector.bytes()).bytes())
        }
        return ImProto().data(1, ImProto().number(1, id).data(2, setting.bytes()).bytes()).bytes()
    }
}

internal fun ImFields.child(field: Int) = all(field).singleOrNull()?.let(::ImFields)

internal fun ImFields.groupSettings(): List<GroupSetting> {
    val labels = mapOf(7L to "接收群消息", 8L to "折叠群消息", 9L to "入群提示")
    return all(2).mapNotNull { raw ->
        val entry = ImFields(raw)
        val id = entry.number(1)
        val fallback = labels[id] ?: return@mapNotNull null
        val item = entry.child(2) ?: return@mapNotNull null
        if ((1..4).sumOf { item.all(it).size } != 1) return@mapNotNull null
        item.child(1)?.let {
            if (it.number(1) !in 0L..1L) return@mapNotNull null
            return@mapNotNull GroupSetting(id, it.string(2).ifBlank { fallback }, it.string(3), it.number(1) == 1L)
        }
        val redirect = item.child(3)
        val title = redirect?.string(3).orEmpty().ifBlank { fallback }
        val subtitle = redirect?.string(4).orEmpty()
        val page = redirect?.child(1)?.number(4)
        if (page != null && page in labels) return@mapNotNull GroupSetting(id, title, subtitle, page = page)
        val window = redirect?.child(7)
        val list = window?.all(2) ?: item.child(2)?.all(1) ?: return@mapNotNull null
        if (list.size !in 2..32) return@mapNotNull null
        val choices = list.map {
            val value = ImFields(it)
            GroupChoice(value.number(1), value.string(2), value.number(3) == 1L)
        }
        if (choices.any { it.text.isBlank() || it.type !in 0L..Int.MAX_VALUE.toLong() } ||
            choices.distinctBy { it.type }.size != choices.size || choices.count { it.selected } > 1) return@mapNotNull null
        GroupSetting(id, title, subtitle, choices = choices, window = window?.string(1))
    }.sortedBy { it.id }.also { require(it.distinctBy { row -> row.id }.size == it.size) }
}

@Composable
internal fun GroupSettings(active: Active, leave: () -> Unit) {
    val app = LocalApp.current
    var page by remember { mutableLongStateOf(6L) }
    var revision by remember { mutableIntStateOf(0) }
    val back: () -> Unit = { if (page == 6L) leave() else page = 6L }
    BackHandler(onBack = back)
    Column {
        Heading("群消息设置", back) { TextButton({ revision++ }) { Text("刷新") } }
        val requested = page
        Load(requested to revision, {
            app.accounts.inboxRequest(active) {
                inboxAudio(it, InboxAudioRpc.IM_SETTINGS, ImProto().number(1, requested).bytes()).groupSettings()
            }
        }) { settings ->
            val rows = settings.filter { it.page == null || requested == 6L }
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("适用于当前账号下的应援团", Modifier.padding(16.dp))
                if (rows.isEmpty()) Text("服务未提供可用的群消息设置", Modifier.padding(16.dp))
                for (row in rows) key(row.id) {
                    var ask by remember { mutableStateOf<Pair<Long, String>?>(null) }
                    val toggle = row.switch
                    val tap = when {
                        row.page != null -> Modifier.clickable { page = row.page }
                        toggle != null -> Modifier.clickable { ask = if (toggle) 0L to "关闭" else 1L to "开启" }
                        else -> Modifier
                    }
                    ListItem({ Text(row.title) }, tap, supportingContent = {
                        if (row.subtitle.isNotBlank()) Text(row.subtitle)
                    }, trailingContent = {
                        if (toggle != null) Switch(toggle, null)
                        if (row.page != null) Text("选择")
                    })
                    row.choices.forEach {
                        ListItem({ Text(it.text) }, Modifier.clickable(enabled = !it.selected) { ask = it.type to it.text },
                            leadingContent = { RadioButton(it.selected, null) })
                    }
                    HorizontalDivider()
                    ask?.let { (value, label) ->
                        ConfirmWrite("修改群消息设置？", "UID ${active.profile.mid} · ${row.title} · $label", "确定",
                            { ask = null }, {
                                app.accounts.scoped(active) { inboxAudio(it, InboxAudioRpc.IM_SET, row.request(value)) }
                            }) { ask = null; revision++ }
                    }
                }
            }
        }
    }
}
