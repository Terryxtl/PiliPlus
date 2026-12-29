package com.example.piliplus.nativeapp

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun Settings(open: Open, back: () -> Unit, focus: String?) {
    val app = LocalApp.current
    if (focus?.startsWith("feed/") == true) {
        FeedSettingsPage(open, back, focus.substringAfter('/'))
        return
    }
    val values = rememberSettings(app.prefs)
    val feedback = rememberFeedback()
    val store = remember(app) { SettingsStore(app.prefs) }
    val wide = rememberWindowLayout().twoPane
    val target = when (focus) {
        "accountMode" -> SettingsGroup.PRIVACY
        GUEST_PROXY -> SettingsGroup.OTHER
        else -> focus?.let { AppSettings.byKey[it]?.group }
    }
    var selected by rememberSaveable(focus) { mutableStateOf(target) }
    val group = selected ?: if (wide) SettingsGroup.PRIVACY else null
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var resetGroup by rememberSaveable { mutableStateOf<SettingsGroup?>(null) }
    var reset by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    // The theme chip responds to the tap immediately. A failed commit restores the previous value.
    var pendingTheme by remember { mutableStateOf<Int?>(null) }
    fun persist(block: suspend () -> Boolean) {
        if (busy) return
        busy = true
        error = false
        // Let a confirmed save finish even when the user immediately leaves the screen.
        app.writes.launch {
            val ok = block()
            withContext(Dispatchers.Main) {
                pendingTheme = null
                busy = false
                error = !ok
                if (ok) {
                    feedback()
                    if (editing == InterfacePreferences.opacity.key) app.note("设置成功")
                    editing = null
                    reset = false
                } else app.note("保存失败，请重试")
            }
        }
    }
    fun save(field: SettingField<*>, value: Any) = persist { store.save(field, value) }
    val close: () -> Unit = {
        if (target == null && selected != null && !wide) selected = null else back()
    }
    BackHandler(!wide && selected != null && target == null, close)

    @Composable fun index(modifier: Modifier) {
        Column(modifier.verticalScroll(rememberScrollState())) {
            Text("主题模式", Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            Choices(AppSettings.theme.choices.values.toList(), pendingTheme ?: AppSettings.theme.read(values)) {
                if (!busy) {
                    pendingTheme = it
                    save(AppSettings.theme, it)
                }
            }
            SettingsLink("首页标签页", "隐藏或调换首页标签页") { open("homeTabs") }
            SettingsLink("推荐与动态过滤", "推荐流设置、动态设置、搜索默认词与消息未读标记") { open("feedSettings") }
            HorizontalDivider()
            SettingsGroup.entries.forEach { item ->
                SettingsLink(item.title, item.summary, wide && item == group) { selected = item }
            }
            HorizontalDivider()
            SettingsLink("弹幕屏蔽", "本机过滤与登录后的云端规则") { open("danmakuBlock") }
            SettingsLink("空降助手", "跳过赞助、片头片尾等片段") { open("sponsorBlock") }
            SettingsLink("WebDAV 备份", "本地文件、上游迁移与 WebDAV 恢复") { open("webdav") }
            SettingsLink("切换账号", "管理登录的账号") { open("accounts") }
            ListItem({ Text("PiliPlus · 原生 Android 0.5.0") }, Modifier.settingFocus("about", focus), supportingContent = {
                Text("GPLv3 · bggRGjQaUbCoE/PiliPlus\n基于 guozhigq/pilipala、orz12/PiliPalaX。仅用于学习与测试。")
            })
            SettingsLink("恢复默认设置", "重置本页的偏好设置") { resetGroup = null; reset = true; editing = null }
        }
    }
    @Composable fun detail(section: SettingsGroup, modifier: Modifier) {
        key(section) {
            Column(modifier.verticalScroll(rememberScrollState())) {
                if (wide) Text(section.title, Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium)
                if (section == SettingsGroup.PRIVACY) {
                    AccountModeInfo(values, Modifier.settingFocus("accountMode", focus))
                    SettingsLink("账号管理", "查看与切换账号") { open("accounts") }
                    SettingsLink("黑名单管理", "已拉黑用户，需登录") { open("blacklist") }
                    SettingsLink("空间设置", "管理公开信息，需登录") { open("spaceSettings") }
                }
                if (section == SettingsGroup.SUBTITLE || section == SettingsGroup.DANMAKU) {
                    DisplaySample(section, values)
                }
                if (section == SettingsGroup.PLAYER) {
                    Text("倍速、手势与播放顺序在下次打开播放页时生效。播放中可通过播放模式菜单调整顺序。音轨取决于视频和账号授权，画中画需系统支持。",
                        Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
                }
                AppSettings.fields.filter { it.group == section }.forEach { field ->
                    if (field == AppSettings.theme && wide) return@forEach
                    SettingRow(field, values, Modifier.settingFocus(field.key, focus), !busy, { editing = field.key }) {
                        save(field, it)
                    }
                    if (field === quickFavorite && quickFavorite.read(values)) DefaultFolderRow()
                }
                if (section == SettingsGroup.DANMAKU) SettingsLink("弹幕屏蔽", "关键词、正则与用户") { open("danmakuBlock") }
                if (section == SettingsGroup.PLAYER) SettingsLink("空降助手", "管理跳过规则") { open("sponsorBlock") }
                if (section == SettingsGroup.NAVIGATION) SettingsLink("首页标签页", "隐藏或排序") { open("homeTabs") }
                if (section == SettingsGroup.OTHER) SettingRow(GuestProxyField, values,
                    Modifier.settingFocus(GUEST_PROXY, focus), !busy, { editing = GUEST_PROXY }, {})
                if (section == SettingsGroup.OTHER) SettingsLink("搜索默认词", "在推荐与动态过滤中设置") { open("feedSettings") }
                HorizontalDivider()
                TextButton({ resetGroup = section; reset = true }, Modifier.padding(8.dp), enabled = !busy) { Text("重置本组") }
            }
        }
    }
    val listState = rememberSaveableStateHolder()
    val field = if (editing == GUEST_PROXY) GuestProxyField else editing?.let { AppSettings.byKey[it] }
    if (field != null) {
        key(field.key) {
            EditSetting(field, field.read(values), busy, error, { editing = null }) { value ->
                if (field === GuestProxyField) persist { store.saveProxy(value as String) }
                else save(field, value)
            }
        }
        return
    }
    listState.SaveableStateProvider("settings-list") {
        Column(Modifier.fillMaxSize().testTag(if (busy) "settings-pending" else "settings-ready")) {
            Heading(if (wide || group == null) "设置" else group.title, close) {
                IconButton({ open("settingsSearch") }) { Icon(Icons.Default.Search, "搜索设置") }
            }
            if (error) Text("保存失败，请重试", Modifier.padding(12.dp), color = MaterialTheme.colorScheme.error)
            if (wide) {
                Row(Modifier.fillMaxSize()) {
                    index(Modifier.weight(.4f))
                    VerticalDivider()
                    detail(group!!, Modifier.weight(.6f))
                }
            } else ContentWidth {
                if (group == null) index(Modifier.fillMaxWidth()) else detail(group, Modifier.fillMaxWidth())
            }
        }
    }
    if (reset) {
        val dismiss = { reset = false; resetGroup = null }
        AlertDialog(onDismissRequest = dismiss,
            title = { Text(resetGroup?.let { "重置${it.title}？" } ?: "恢复默认设置？") },
            text = { Text("本次将恢复${resetGroup?.title ?: "全部分类偏好"}的默认值。账号、本机记录、屏蔽规则、推荐过滤、首页标签页和 WebDAV 配置将保留。") },
            confirmButton = {
                TextButton({
                    val requested = resetGroup
                    persist { store.reset(requested) }
                }, enabled = !busy) { Text("确认重置") }
            },
            dismissButton = { TextButton(dismiss, enabled = !busy) { Text("取消") } })
    }
}

@Composable
private fun SettingsLink(title: String, description: String, active: Boolean = false, choose: () -> Unit) {
    ListItem({ Text(title) }, Modifier.clickable(onClick = choose), supportingContent = { Text(description) },
        colors = ListItemDefaults.colors(containerColor = if (active) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent),
        trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) })
}

@Composable
private fun SettingRow(field: SettingField<*>, values: Map<String, *>, modifier: Modifier, enabled: Boolean,
                       edit: () -> Unit, change: (Boolean) -> Unit) {
    val value = field.read(values)
    val label = when (field) {
        GuestProxyField -> value.toString().ifEmpty { "跟随系统" }
        is Flag -> ""
        is Choice<*> -> field.choices.entries.firstOrNull { it.key == value }?.value.orEmpty()
        is NumberField -> "$value ${field.unit}"
        is ScaleField -> value.toString()
        is WordsField -> if (value == "") "未启用" else "${value.toString().lines().size} 个关键词"
        is OrderedItems -> field.indices(values).joinToString(" · ") { field.names[it] }.ifEmpty { "全部隐藏" }
    }
    val summary = listOf(label, field.description, if (field.key in values && !field.valid(values[field.key]))
        "已忽略无效值，请重新设置" else "").filter(String::isNotEmpty).joinToString("\n")
    val action = if (value is Boolean) modifier.toggleable(value, enabled, Role.Switch, change)
        else modifier.clickable(enabled = enabled, onClick = edit)
    ListItem({ Text(field.title) }, action.testTag("pref-" + field.key),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        supportingContent = if (summary.isEmpty()) null else ({ Text(summary) }),
        trailingContent = {
            if (value is Boolean) Switch(value, null, enabled = enabled)
            else Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
        })
}

@Composable
private fun EditSetting(field: SettingField<*>, value: Any, busy: Boolean, error: Boolean,
                        dismiss: () -> Unit, save: (Any) -> Unit) {
    BackHandler { if (!busy) dismiss() }
    var draft by rememberSaveable { mutableStateOf(value.toString()) }
    val parsed = when (field) {
        GuestProxyField -> draft.trim()
        is Option, is NumberField -> draft.toIntOrNull()
        is ScaleField -> draft.toFloatOrNull()
        is WordsField -> draft.lines().map(String::trim).filter(String::isNotEmpty).distinct().joinToString("\n")
        else -> draft
    }
    val valid = field.valid(parsed)
    val hint = when (field) {
        GuestProxyField -> "主机:端口，域名或 IPv4，不接受密码和 URL"
        is NumberField -> "${field.range.first}–${field.range.last} ${field.unit}"
        is ScaleField -> "${field.range.start}–${field.range.endInclusive}"
        is WordsField -> "最多 100 行、4096 字"
        else -> ""
    }
    ContentWidth {
        Column(Modifier.fillMaxSize()) {
            Heading(field.title, { if (!busy) dismiss() })
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp)) {
                if (field.description.isNotEmpty()) Text(field.description, style = MaterialTheme.typography.bodySmall)
                when (field) {
                    is Choice<*> -> field.choices.forEach { (id, label) ->
                        Row(Modifier.fillMaxWidth().selectable(parsed == id, role = Role.RadioButton) { draft = id.toString() }
                            .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(parsed == id, null)
                            Text(label, Modifier.padding(start = 12.dp))
                        }
                    }
                    is OrderedItems -> {
                        OrderEditor(field, draft) { draft = it }
                        if (!valid) Text("请至少保留首页或我的", color = MaterialTheme.colorScheme.error)
                    }
                    else -> OutlinedTextField(draft, { draft = it }, Modifier.fillMaxWidth(), singleLine = field !is WordsField,
                        maxLines = if (field is WordsField) 6 else 1, isError = !valid,
                        keyboardOptions = KeyboardOptions(keyboardType = when (field) {
                            is NumberField -> KeyboardType.Number
                            is ScaleField -> KeyboardType.Decimal
                            else -> KeyboardType.Text
                        }), supportingText = { Text(if (valid) hint else "输入无效，$hint") })
                }
                TextButton({ draft = field.default.toString() }) { Text("恢复默认值") }
            }
            if (error) Text("保存失败，请重试", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End)) {
                TextButton(dismiss, enabled = !busy) { Text("取消") }
                Button({ if (valid && parsed != null) save(parsed) }, enabled = valid && !busy) { Text("保存") }
            }
        }
    }
}

@Composable
private fun OrderEditor(field: OrderedItems, order: String, change: (String) -> Unit) {
    fun move(from: Any, to: Any) {
        reorderByKey(order.toList(), from, to) { it.toString() }?.let { change(it.joinToString("")) }
    }
    val state = rememberReorderState({ _, _ -> true }, ::move)
    LazyColumn(Modifier.heightIn(max = 240.dp), state = state.list) {
        itemsIndexed((order + field.default.filterNot { it in order }).toList(), key = { _, id -> id.toString() }) { i, id ->
            val label = field.names[id.digitToInt()]
            Row(Modifier.fillMaxWidth().reorderRow(state, id.toString()), verticalAlignment = Alignment.CenterVertically) {
                val enabled = id in order
                Checkbox(enabled, {
                    // A hidden row moves to the end. Keep the viewport here instead of
                    // following the first visible row's stable key to its new position.
                    state.list.requestScrollToItem(state.list.firstVisibleItemIndex, state.list.firstVisibleItemScrollOffset)
                    change(if (enabled) order.replace(id.toString(), "") else order + id)
                }, modifier = Modifier.testTag("nav-visible-" + id))
                Text(label, Modifier.weight(1f))
                MoveButtons(label, enabled && i > 0, i < order.lastIndex,
                    { move(id.toString(), order[i - 1].toString()) }, { move(id.toString(), order[i + 1].toString()) })
                if (enabled) DragHandle(state, id.toString(), "拖动排序 $label")
                else Spacer(Modifier.width(40.dp))
            }
        }
    }
}

@Composable
private fun DisplaySample(group: SettingsGroup, values: Map<String, *>) {
    fun scale(key: String) = AppSettings.byKey.getValue(key).read(values) as Float
    fun padding(key: String) = (AppSettings.byKey.getValue(key).read(values) as Int).dp
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).background(Color(0xff364556))
        .padding(vertical = 8.dp), contentAlignment = Alignment.BottomCenter) {
        if (group == SettingsGroup.SUBTITLE) {
            var full by rememberSaveable { mutableStateOf(false) }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                TextButton({ full = !full }) { Text(if (full) "切换为普通预览" else "切换为全屏预览", color = Color.White) }
                Text("字幕预览", Modifier.padding(horizontal = padding("subtitlePaddingH")).padding(bottom = padding("subtitlePaddingB"))
                    .background(Color.Black.copy(alpha = scale("subtitleBgOpacity"))), color = Color.White,
                    fontSize = (16 * scale(if (full) "subtitleFontScaleFS" else "subtitleFontScale")).sp)
            }
        } else {
            val size = 16 * scale("danmakuFontScale")
            Text("弹幕预览\n第二行弹幕", fontSize = size.sp, lineHeight = (size * scale("danmakuLineHeight")).sp,
                color = Color.White.copy(alpha = scale("danmakuOpacity")))
        }
    }
}
