package com.example.piliplus.nativeapp

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal enum class SpaceField(val title: String) {
    NAME("昵称"), SEX("性别"), BIRTHDAY("出生年月");

    fun value(account: MyAccount) = when (this) {
        NAME -> account.name
        SEX -> account.sex
        BIRTHDAY -> account.birthday
    }

    fun issue(raw: String, current: String, today: Date = Date()): String? {
        val text = raw.trim()
        if (text == current) return "与原${title}相同"
        return when (this) {
            NAME -> when {
                text.isEmpty() -> "昵称不能为空"
                text.any { it.isISOControl() } -> "昵称不能包含控制字符"
                text.codePointCount(0, text.length) > 16 -> "昵称最多 16 字"
                else -> null
            }
            SEX -> if (text in listOf("男", "女", "保密")) null else "请选择性别"
            BIRTHDAY -> {
                val date = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply { isLenient = false }
                val parsed = date.parse(text, ParsePosition(0))
                when {
                    parsed == null || date.format(parsed) != text -> "请输入有效日期，如 2000-01-01"
                    parsed.after(today) -> "出生年月不能晚于今天"
                    else -> null
                }
            }
        }
    }
}

/** These fields need the official client grant. Never include the draft in an outgoing URL. */
@Composable
internal fun SpaceProfileDraft(field: SpaceField, account: MyAccount, open: Open, close: () -> Unit) {
    val app = LocalApp.current
    val current = field.value(account)
    var draft by rememberSaveable(account.mid, field, current) { mutableStateOf(current) }
    val issue = field.issue(draft, current)
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (field == SpaceField.SEX) {
            val choices = listOf("男", "女", "保密")
            Choices(choices, choices.indexOf(draft)) { draft = choices[it] }
        } else {
            OutlinedTextField(draft, { draft = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(if (field == SpaceField.BIRTHDAY) "出生年月（yyyy-MM-dd）" else field.title) },
                isError = issue != null && draft != current)
        }
        if (issue != null) Text(issue, style = MaterialTheme.typography.bodySmall)
        if (field == SpaceField.NAME && !account.nickFree)
            Text("修改昵称可能需要 6 枚硬币，费用以官方页面为准。")
        Text("这里只预览修改。请在官方页面填写并保存，返回后刷新资料。")
        if (field != SpaceField.SEX) TextButton({
            app.getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText(field.title, draft.trim()))
            app.note("已复制${field.title}")
        }, enabled = issue == null) { Text("复制${field.title}") }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(close) { Text("取消") }
            Button({
                close()
                open("https://account.bilibili.com/account/home")
            }) { Text("前往官方页面") }
        }
    }
}
