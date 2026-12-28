package com.example.piliplus.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.WeakHashMap

private const val CLOUD_DM = "/x/dm/filter/user"
internal data class CloudRule(val id: Long, val rule: BlockRule)
internal data class CloudRules(val list: List<CloudRule>, val enabled: Boolean = true) {
    val filter by lazy { BlockState(enabled, list.map { it.rule }).filter }
}

// Only the current login can see or use its downloaded rules. Never copy into the device-wide list.
private val cloudBySession = WeakHashMap<Active, MutableStateFlow<CloudRules?>>()
internal val Active.cloudRules get() = synchronized(cloudBySession) {
    cloudBySession.getOrPut(this) { MutableStateFlow<CloudRules?>(null) }
}

internal fun AccountApi.readCloudRules(session: Session): List<CloudRule> {
    val data = signed(CLOUD_DM, session)
    require(data.optJSONArray("rule") != null)
    return data.list("rule").take(1000).mapNotNull { item ->
        val id = item.optLong("id").takeIf { it > 0 } ?: return@mapNotNull null
        val kind = BlockKind.entries.getOrNull(item.optInt("type", -1)) ?: return@mapNotNull null
        val value = checkBlockRule(kind, item.str("filter")).getOrNull() ?: return@mapNotNull null
        CloudRule(id, BlockRule(kind, value))
    }.distinctBy { it.id }
}

internal fun AccountApi.changeCloudRule(session: Session, rule: BlockRule, removeId: Long?) {
    if (removeId != null) {
        require(removeId > 0)
        signed("$CLOUD_DM/del", session, form = mapOf("ids" to removeId))
    } else {
        val value = checkBlockRule(rule.kind, rule.value).getOrThrow()
        require(rule.kind != BlockKind.USER || value.length <= 8)
        signed("$CLOUD_DM/add", session, form = mapOf("type" to rule.kind.ordinal, "filter" to value))
    }
}

@Composable
internal fun ColumnScope.CloudBlockPage(active: Active) {
    val accounts = LocalApp.current.accounts
    val flow = active.cloudRules
    val current by flow.collectAsState()
    var refresh by remember { mutableIntStateOf(0) }
    var tab by remember { mutableIntStateOf(0) }
    val kind = BlockKind.entries[tab]
    var input by remember(kind) { mutableStateOf("") }
    var error by remember(kind) { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<CloudRule?>(null) }
    Load(refresh, { accounts.scoped(active) { readCloudRules(it) } }) { rules ->
        LaunchedEffect(rules) { flow.value = CloudRules(rules, current?.enabled ?: true) }
        ListItem({ Text("本次登录应用云端规则") }, supportingContent = { Text("独立于本机规则，增删会修改当前账号") },
            trailingContent = { Switch(current?.enabled ?: true, { flow.value = CloudRules(rules, it) }) })
        Choices(BlockKind.entries.map { k -> "${k.label}(${rules.count { it.rule.kind == k }})" }, tab) { tab = it }
        Row(Modifier.padding(horizontal = 12.dp)) {
            OutlinedTextField(input, { input = it.take(BLOCK_RULE_MAX + 1); error = null }, Modifier.weight(1f),
                singleLine = true, label = { Text(if (kind == BlockKind.USER) "发送者哈希" else "云端${kind.label}") },
                isError = error != null, supportingText = { error?.let { Text(it) } })
            TextButton({
                val checked = checkBlockRule(kind, input)
                val value = checked.getOrNull()
                if (value == null) error = checked.exceptionOrNull()?.message
                else if (kind == BlockKind.USER && value.length > 8) error = "请输入发送者哈希"
                else pending = CloudRule(0, BlockRule(kind, value))
            }, enabled = input.isNotBlank()) { Text("添加到云端") }
        }
        val showing = rules.filter { it.rule.kind == kind }
        if (showing.isEmpty()) Text("暂无云端${kind.label}规则", Modifier.padding(12.dp))
        LazyColumn(Modifier.weight(1f)) {
            items(showing, key = { it.id }) { entry ->
                ListItem({ Text(entry.rule.value) }, trailingContent = {
                    TextButton({ pending = entry }) { Text("从云端删除") }
                })
            }
        }
        pending?.let { entry ->
            val add = entry.id == 0L
            ConfirmWrite(if (add) "添加云端规则？" else "删除云端规则？", entry.rule.value,
                if (add) "确认添加" else "确认删除", { pending = null }, {
                    accounts.scoped(active) { changeCloudRule(it, entry.rule, entry.id.takeUnless { add }) }
                }) {
                    pending = null
                    if (add) input = ""
                    refresh++
                }
        }
    }
}
