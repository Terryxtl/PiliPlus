package com.example.piliplus.nativeapp

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject

internal const val FONT_ENTRY = "customFont.otf"

internal enum class Extra(val label: String) {
    BLOCKS("本地黑名单"), REPLIES("我的评论"), FONT("自定义字体")
}

// Null means the category was absent. Empty collections are valid explicit replacements.
// Resetting typography is a local action and never encoded as a file.
internal data class ArchiveExtras(
    val blocks: List<BlockedUp>? = null,
    val replies: List<SavedReply>? = null,
    val font: BackupFont? = null
) {
    fun kinds() = buildSet {
        if (blocks != null) add(Extra.BLOCKS)
        if (replies != null) add(Extra.REPLIES)
        if (font != null) add(Extra.FONT)
    }

    fun only(kinds: Set<Extra>) = ArchiveExtras(
        blocks.takeIf { Extra.BLOCKS in kinds },
        replies.takeIf { Extra.REPLIES in kinds },
        font.takeIf { Extra.FONT in kinds }
    )

    fun mergedWith(old: ArchiveExtras) = copy(
        blocks = blocks?.let { (old.blocks.orEmpty() + it).distinctBy { up -> up.mid }.sortedBy { up -> up.mid } },
        replies = replies?.let {
            (it + old.replies.orEmpty()).distinctBy { reply -> reply.rpid }
                .sortedByDescending { reply -> reply.time }.take(MyReplies.LIMIT)
        }
    )

    fun summary(kind: Extra): String = when (kind) {
        Extra.BLOCKS -> "${blocks.orEmpty().size} 条"
        Extra.REPLIES -> "${replies.orEmpty().size} 条"
        Extra.FONT -> font?.bytes?.let { "${(it.size + 1023) / 1024} KiB" } ?: "系统字体"
    }

    fun addNativeFields(root: JSONObject) {
        blocks?.let { root.put("blacklist", JSONArray(it.map { up -> up.mid })) }
        replies?.let { root.put("replies", replyArray(it)) }
        font?.bytes?.let {
            requireBackup(it.size <= 11 * 1024 * 1024, "字体过大，请改用上游 ZIP 或取消选择字体")
            root.put("font", Base64.encodeToString(it, Base64.NO_WRAP))
        }
    }
}

internal fun PiliApp.collectTransfer(owner: Long, kinds: Set<Extra>): Backup = synchronized(library) {
    collectBackup(owner = owner).copy(extras = ArchiveExtras(
        if (Extra.BLOCKS in kinds) RcmdRules.blockedUps(feedbackPrefs(owner)).sortedBy { it.mid } else null,
        if (Extra.REPLIES in kinds) MyReplies.list(this) else null,
        if (Extra.FONT in kinds) BackupFont(library.readSlot(BackupSlot.FONT)) else null
    ))
}

internal fun replyArray(replies: List<SavedReply>) = JSONArray(replies.map {
    // ReplyInfo.toProto3Json uses decimal strings for Int64. Never copy member, trackInfo or URLs.
    JSONObject().put("id", it.rpid.toString()).put("oid", it.oid.toString()).put("type", it.type.toString())
        .put("ctime", it.time.toString()).put("root", it.root.toString())
        .put("content", JSONObject().put("message", it.message))
})

private fun integer(value: Any?): Long = when (value) {
    is Int -> value.toLong()
    is Long -> value
    is String -> value.takeIf { it.length in 1..19 && it.all { c -> c in '0'..'9' } }?.toLongOrNull()
    else -> null
} ?: throw BackupError("编号或时间格式错误")

internal fun readExtras(blocks: JSONArray?, replies: JSONArray?, font: ByteArray?, notices: MutableList<String>): ArchiveExtras {
    val blocked = blocks?.let {
        List(it.length()) { i ->
            val mid = integer(it.get(i))
            requireBackup(mid > 0, "黑名单编号无效")
            BlockedUp(mid, "UID $mid")
        }.distinctBy { up -> up.mid }.sortedBy { up -> up.mid }
    }
    val saved = replies?.let { rows ->
        notices += "只迁移本机评论文字、编号、时间和定位信息，不会发布评论。评论记录由本机所有账号共用。"
        val ids = hashSetOf<Long>()
        val entries = List(rows.length()) { i ->
            val row = rows.getJSONObject(i)
            val id = integer(row.get("id"))
            val oid = integer(row.get("oid"))
            val type = integer(row.opt("type") ?: 0)
            val time = integer(row.opt("ctime") ?: 0)
            val root = integer(row.opt("root") ?: 0)
            val content = if (row.has("content")) row.getJSONObject("content") else null
            val text = (content?.opt("message") ?: "") as? String ?: throw BackupError("评论文字格式错误")
            requireBackup(id > 0 && ids.add(id) && oid > 0 && type in 0..Int.MAX_VALUE.toLong() &&
                time in 0..Long.MAX_VALUE / 1000 && root >= 0, "评论编号重复或数据无效")
            SavedReply(id, oid, type.toInt(), text, time, root)
        }
        if (entries.size > MyReplies.LIMIT) notices += "评论仅保留最新 ${MyReplies.LIMIT} 条"
        entries.sortedByDescending { it.time }.take(MyReplies.LIMIT)
    }
    if (font != null) {
        validateFont(font)
        notices += "字体会替换本机应用字体。请仅导入可信且有使用授权的字体。"
    }
    return ArchiveExtras(blocked, saved, font?.let(::BackupFont))
}
