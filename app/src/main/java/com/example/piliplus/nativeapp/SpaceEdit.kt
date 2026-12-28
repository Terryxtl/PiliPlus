package com.example.piliplus.nativeapp

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Route page "editProfile": the signed-in account's 账号资料, as upstream member_profile. The signature is
 * edited here (behind a confirmation); nickname, sex, birthday, avatar, 挂件 and 认证 open the official pages.
 */
@Composable
fun EditProfilePage(open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val active = signedIn()
    Column(Modifier.fillMaxSize()) {
        var refresh by remember { mutableIntStateOf(0) }
        var draft by remember(active) { mutableStateOf<SpaceField?>(null) }
        val fieldToEdit = draft
        val leave: () -> Unit = { if (fieldToEdit != null) draft = null else back() }
        BackHandler(fieldToEdit != null, leave)
        Heading(fieldToEdit?.let { "修改${it.title}" } ?: "账号资料", leave) {
            if (active != null && fieldToEdit == null) TextButton({ refresh++ }) { Text("刷新资料") }
        }
        if (active == null) Text("请先登录", Modifier.padding(20.dp))
        else Load(active to refresh, { app.accounts.scoped(active) { myAccount(it) } }) { loaded ->
            var account by remember(loaded) { mutableStateOf(loaded) }
            var editing by remember { mutableStateOf(false) }
            if (fieldToEdit != null) {
                ContentWidth { SpaceProfileDraft(fieldToEdit, account, open, leave) }
                return@Load
            }
            ContentWidth { Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                ProfileRow("头像", "在网页修改") { open("https://account.bilibili.com/account/face/upload") }
                HorizontalDivider()
                SpaceField.entries.forEach { field ->
                    ProfileRow(field.title, field.value(account).ifEmpty { "未设置" }, "预览修改") { draft = field }
                }
                ProfileRow("个性签名", account.sign.ifEmpty { "这个人很神秘，什么都没有写" }, "修改") { editing = true }
                HorizontalDivider()
                ProfileRow("头像挂件", "前往") { open("https://www.bilibili.com/h5/mall/pendant/home") }
                HorizontalDivider()
                ProfileRow("UID", account.mid.toString(), "复制") {
                    app.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText("UID", account.mid.toString()))
                    app.note("已复制 UID")
                }
                HorizontalDivider()
                ProfileRow("哔哩哔哩认证", "前往") { open("https://account.bilibili.com/official/mobile/home") }
                Text("昵称、性别、出生年月和头像只能在官方客户端或网页中修改。", Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } }
            if (editing) SignEditor(active, account.sign, { editing = false }) { sign ->
                account = account.copy(sign = sign)
                editing = false
                app.note("修改成功")
            }
        }
    }
}

@Composable
private fun ProfileRow(label: String, value: String, action: String? = null, tap: () -> Unit) {
    ListItem({ Text(label) }, Modifier.clickable(onClick = tap),
        supportingContent = if (action == null) null else { { Text(value) } },
        trailingContent = { Text(action ?: value, color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.labelLarge) })
}

/** The signature dialog: typed text survives a failed write; nothing is sent before 保存 is confirmed. */
@Composable
private fun SignEditor(active: Active, current: String, dismiss: () -> Unit, saved: (String) -> Unit) {
    val accounts = LocalApp.current.accounts
    var text by rememberSaveable { mutableStateOf(current) }
    var confirm by remember { mutableStateOf(false) }
    val length = text.trim().let { it.codePointCount(0, it.length) }
    val changed = text.trim() != current.trim()
    if (!confirm) AlertDialog(dismiss, title = { Text("修改个性签名") },
        text = {
            OutlinedTextField(text, { value -> text = value }, Modifier.fillMaxWidth(), minLines = 3, maxLines = 4,
                label = { Text("个性签名") }, isError = length > SIGN_LIMIT,
                supportingText = { Text(if (!changed) "与原签名相同 · $length/$SIGN_LIMIT" else "$length/$SIGN_LIMIT") })
        },
        dismissButton = { TextButton(dismiss) { Text("取消") } },
        confirmButton = { TextButton({ confirm = true }, enabled = changed && length <= SIGN_LIMIT) { Text("保存") } })
    else ConfirmWrite("保存个性签名？", text.trim().ifEmpty { "清空个性签名" }, "保存", { confirm = false },
        { accounts.scoped(active) { updateSign(it, text) } }) { saved(text.trim()) }
}
