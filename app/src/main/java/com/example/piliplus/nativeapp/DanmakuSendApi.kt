package com.example.piliplus.nativeapp

import org.json.JSONObject

// Sending a video danmaku, ported from lib/http/danmaku.dart (shootDanmaku, POST /x/v2/dm/post).

/** Longest message the original input accepts (LengthLimitingTextInputFormatter(100)). */
internal const val DANMAKU_LIMIT = 100

/** Positions offered by the original panel: mode 1 scrolls, 5 is pinned to the top, 4 to the bottom. */
internal val DANMAKU_MODES = listOf(1 to "滚动", 5 to "顶部", 4 to "底部")

/** Font sizes offered by the original panel. */
internal val DANMAKU_SIZES = listOf(18 to "小", 25 to "标准")

/** The original palette, as 0xRRGGBB. White first, it is the default. */
internal val DANMAKU_COLORS = listOf(
    0xFFFFFF, 0xFE0302, 0xFF7204, 0xFFAA02, 0xFFD302, 0xFFFF00, 0xA0EE00,
    0x00CD00, 0x019899, 0x4266BE, 0x89D5FF, 0xCC0273, 0x222222, 0x9B9B9B,
)

/** What the user typed and chose. [color] is 0xRRGGBB; [progressMs] is the playback position to show it at. */
data class DanmakuDraft(val message: String, val mode: Int, val fontSize: Int, val color: Int, val progressMs: Long)

/** The server's answer. [dmid] is 0 when the response carried none. */
data class DanmakuPosted(val dmid: Long, val visible: Boolean, val action: String)

/** Characters as the user sees them, so an emoji counts once. */
internal fun danmakuLength(text: String) = text.codePointCount(0, text.length)

/** Drops line breaks (danmaku are one line) and cuts at [DANMAKU_LIMIT] characters. */
internal fun cleanDanmakuInput(text: String): String {
    val line = text.replace("\r", "").replace('\n', ' ')
    if (danmakuLength(line) <= DANMAKU_LIMIT) return line
    return line.substring(0, line.offsetByCodePoints(0, DANMAKU_LIMIT))
}

/** Parses "#RRGGBB" or "RRGGBB" into 0xRRGGBB, null when it is not six hex digits. */
internal fun parseDanmakuColor(text: String): Int? {
    val hex = text.trim().removePrefix("#")
    if (hex.length != 6 || hex.any { Character.digit(it, 16) < 0 }) return null
    return hex.toInt(16)
}

internal fun danmakuColorLabel(color: Int) = "#" + (color and 0xFFFFFF).toString(16).uppercase().padStart(6, '0')

internal fun DanmakuDraft.valid(): Boolean = message.isNotBlank() && danmakuLength(message) <= DANMAKU_LIMIT &&
    '\n' !in message && DANMAKU_MODES.any { it.first == mode } && DANMAKU_SIZES.any { it.first == fontSize } &&
    color in 0..0xFFFFFF && progressMs >= 0

/** The form the original sends; the shared gateway adds csrf. [rnd] lowers the server's cooldown as in the original. */
internal fun danmakuForm(cid: Long, bvid: String, draft: DanmakuDraft, rnd: Long): Map<String, Any> = linkedMapOf<String, Any>(
    "type" to 1,
    "oid" to cid,
    "msg" to draft.message,
    "mode" to draft.mode,
    "bvid" to bvid,
    "progress" to draft.progressMs,
    "color" to draft.color,
    "fontsize" to draft.fontSize,
    "rnd" to rnd,
)

internal fun parseDanmakuPost(data: JSONObject): DanmakuPosted {
    val id = data.optLong("dmid").takeIf { it > 0 } ?: data.str("dmid_str").toLongOrNull()?.takeIf { it > 0 } ?: 0L
    return DanmakuPosted(id, data.optBoolean("visible", true), data.str("action"))
}

/** Posts one danmaku. Invalid input is rejected before any request. Never retried. */
internal fun AccountApi.sendDanmaku(
    session: Session, cid: Long, bvid: String, draft: DanmakuDraft,
    rnd: Long = System.currentTimeMillis() * 1000
): DanmakuPosted {
    require(cid > 0 && videoId(bvid) == bvid && draft.valid())
    return parseDanmakuPost(signed("/x/v2/dm/post", session, form = danmakuForm(cid, bvid, draft, rnd)))
}

// The shared gateway reports a rejected write only by its code. These are the documented dm/post codes.
private val DANMAKU_ERRORS = mapOf(
    36700 to "系统升级中，暂时无法发送弹幕",
    36701 to "弹幕包含被禁止的内容",
    36702 to "弹幕长度超过限制",
    36703 to "发送频率过快，请稍后再试",
    36704 to "视频未通过审核，暂时不能发送弹幕",
    36705 to "账号等级不足，不能发送弹幕",
    36706 to "账号等级不足，不能发送顶部弹幕",
    36707 to "账号等级不足，不能发送底部弹幕",
    36708 to "账号等级不足，不能发送彩色弹幕",
    36709 to "账号等级不足，不能发送高级弹幕",
    36710 to "账号权限不足，不能发送这种样式的弹幕",
    36711 to "该视频已关闭弹幕",
    36712 to "1 级用户发送弹幕最多 20 字",
    36713 to "稿件未付费，不能发送弹幕",
    36714 to "弹幕发送时间不合法",
    36715 to "今日发送数量已达上限",
    36718 to "目前不是大会员，无法使用会员弹幕",
)

private val failureCode = Regex("""请求未完成（(-?\d+)）""")

/** A readable reason for a failed send: the known danmaku code's meaning, otherwise [readable]. */
internal fun danmakuSendError(error: Throwable): String {
    if (error is AccountFailure) {
        val code = error.message?.let { failureCode.find(it) }?.groupValues?.get(1)?.toIntOrNull()
        code?.let { DANMAKU_ERRORS[it] }?.let { return "$it（$code）" }
    }
    return error.readable()
}
