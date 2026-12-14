package com.example.piliplus.nativeapp

import org.json.JSONObject

// Account tools (H3): login devices, account logs, subscriptions, fans medals, space privacy.
// Endpoints follow upstream lib/http/login.dart, user.dart, fav.dart and live.dart.

private const val TOOLS_PASSPORT = "https://passport.bilibili.com"
private const val TOOLS_LIVE = "https://api.live.bilibili.com"

internal data class LoginDevice(val name: String, val time: String, val source: String, val current: Boolean)

/** One of the three account logs. [weights] are the column widths of the table, as upstream. */
internal enum class AccountLog(val label: String, val title: String, val path: String,
                               val header: List<String>, val weights: List<Float>) {
    LOGIN("登录", "登录记录", "/x/member/web/login/log", listOf("时间", "IP", "地理位置"), listOf(3f, 2f, 3f)),
    EXP("经验", "经验记录", "/x/member/web/exp/log", listOf("时间", "变化", "原因"), listOf(2f, 1f, 2f)),
    COIN("硬币", "硬币记录", "/x/member/web/coin/log", listOf("时间", "变化", "原因"), listOf(3f, 1f, 4f))
}

/** A subscribed favorite folder (type 11) or season/collection (type 21). */
internal data class SubFolder(
    val id: Long, val type: Int, val title: String, val cover: String, val upper: String,
    val upperMid: Long, val count: Int, val invalid: Boolean, val views: Long
) {
    val typeLabel get() = when (type) { 11 -> "收藏夹"; 21 -> "合集"; else -> "其它($type)" }
    val route get() = "subscription:$type:$id"
}

internal data class SubBatch(val items: List<SubFolder>, val more: Boolean)
internal data class SubContents(val info: SubFolder?, val videos: List<Entry>, val more: Boolean)

internal data class FansMedal(
    val id: Long, val name: String, val level: Int, val anchor: String, val anchorMid: Long,
    val intimacy: Long, val nextIntimacy: Long, val todayFeed: Long, val dayLimit: Long, val wearing: Boolean
)
internal data class MedalBatch(val medals: List<FansMedal>, val total: Int?, val more: Boolean)

/** A space privacy switch. Reverse keys store 0 for "shown" (for example disable_show_fans). */
internal data class PrivacySwitch(val key: String, val name: String, val value: Int?, val reverse: Boolean = false) {
    val on get() = if (reverse) value == 0 else value == 1
    fun turned(on: Boolean) = copy(value = if (on != reverse) 1 else 0)
}

private val PRIVACY_GROUPS = listOf(
    listOf("fav_video" to "公开我的收藏", "bangumi" to "公开我的追番追剧", "comic" to "公开我的追漫",
        "coins_video" to "公开最近投币的视频", "likes_video" to "公开最近点赞的视频", "played_game" to "公开最近玩过的游戏",
        "dress_up" to "公开拥有的粉丝装扮", "!disable_following" to "公开我的关注列表", "!disable_show_fans" to "公开我的粉丝列表"),
    listOf("!close_space_medal" to "公开佩戴的粉丝勋章", "!only_show_wearing" to "勋章墙公开显示所有粉丝勋章",
        "!disable_show_school" to "公开学校信息"),
    listOf("live_playback" to "投稿视频列表中展现直播回放", "charge_video" to "投稿视频列表中展现包月充电专属视频",
        "lesson_video" to "投稿视频列表中展现课堂视频")
)

internal fun parsePrivacy(privacy: JSONObject): List<List<PrivacySwitch>> = PRIVACY_GROUPS.map { group ->
    group.map { (raw, name) ->
        val key = raw.removePrefix("!")
        val value = if (privacy.has(key) && !privacy.isNull(key)) privacy.optInt(key, -1).takeIf { it >= 0 } else null
        PrivacySwitch(key, name, value, raw.startsWith("!"))
    }
}

/** Form for /x/space/privacy/batch/modify: every switch with a known value, as upstream sends them all. */
internal fun privacyForm(groups: List<List<PrivacySwitch>>): Map<String, Any> =
    groups.flatten().mapNotNull { s -> s.value?.let { s.key to it } }.toMap()

private fun JSONObject.plainText(key: String): String = when (val value = opt(key)) {
    null, JSONObject.NULL -> ""
    is Number -> {
        val d = value.toDouble()
        if (d == Math.floor(d) && !d.isInfinite()) d.toLong().toString() else d.toString()
    }
    else -> value.toString()
}

internal fun parseLogRows(log: AccountLog, data: JSONObject): List<List<String>> = data.list("list").mapNotNull {
    val row = when (log) {
        AccountLog.LOGIN -> listOf(it.str("time_at"), it.str("ip"), it.str("geo"))
        else -> listOf(it.str("time"), it.plainText("delta"), it.str("reason"))
    }
    row.takeIf { r -> r[0].isNotBlank() }
}

internal fun parseLoginDevices(data: JSONObject): List<LoginDevice> = data.list("devices").mapNotNull {
    val name = it.str("device_name").trim()
    if (name.isEmpty()) return@mapNotNull null
    LoginDevice(name, it.str("latest_login_at"), it.str("source"), it.optBoolean("is_current_device"))
}

internal fun JSONObject.subFolder(): SubFolder? {
    val id = optLong("id")
    if (id <= 0) return null
    val upper = obj("upper")
    return SubFolder(id, optInt("type"), str("title").ifBlank { "未命名" }, str("cover").https(), upper.str("name"),
        upper.optLong("mid"), optInt("media_count"), optInt("state") == 1,
        optLong("view_count").takeIf { it > 0 } ?: obj("cnt_info").optLong("play"))
}

internal fun parseSeasonContents(data: JSONObject): SubContents {
    val info = data.optJSONObject("info")?.subFolder()
    val videos = data.list("medias").mapNotNull {
        val bv = videoId(it.str("bvid")) ?: return@mapNotNull null
        val duration = it.optLong("duration")
        val plays = it.obj("cnt_info").optLong("play", -1)
        val line = listOfNotNull(if (duration > 0) clock(duration) else null,
            if (plays >= 0) "${spaceCount(plays)} 播放" else null).joinToString(" · ")
        Entry(bv, it.str("title"), it.str("cover").https(), it.obj("upper").str("name"), info = line)
    }
    return SubContents(info, videos, videos.isNotEmpty())
}

internal fun parseFansMedals(data: JSONObject): MedalBatch {
    val rows = data.list("special_list") + data.list("list")
    val medals = rows.mapNotNull {
        val badge = it.obj("uinfo_medal")
        val id = badge.optLong("id")
        if (id <= 0) return@mapNotNull null
        val medal = it.obj("medal")
        FansMedal(id, badge.str("name").ifBlank { "勋章" }, badge.optInt("level"), it.obj("anchor_info").str("nick_name"),
            badge.optLong("ruid"), medal.optLong("intimacy"), medal.optLong("next_intimacy"),
            medal.optLong("today_feed"), medal.optLong("day_limit"), medal.optInt("wearing_status") == 1)
    }.distinctBy { it.id }
    val total = if (data.has("total_number")) data.optInt("total_number") else null
    return MedalBatch(medals, total, data.obj("page_info").optBoolean("has_more", rows.isNotEmpty()))
}

// ---- Signed-in calls ----

/**
 * Upstream signs this with an app access key; the web session cookie is all the native app holds.
 * A "not signed in" answer here means the endpoint refused the web cookie, not that the session
 * expired, so it must not sign the account out.
 */
internal fun AccountApi.loginDevices(session: Session): List<LoginDevice> = try {
    parseLoginDevices(signed("/x/safecenter/user_login_devices", session, host = TOOLS_PASSPORT))
} catch (_: Expired) {
    throw AccountFailure("服务未接受网页登录凭据，暂时无法读取登录设备")
}

internal fun AccountApi.accountLog(session: Session, log: AccountLog): List<List<String>> =
    parseLogRows(log, signed(log.path, session, mapOf("jsonp" to "jsonp", "web_location" to "333.33")))

internal fun AccountApi.subscriptions(session: Session, page: Int): SubBatch {
    val data = signed("/x/v3/fav/folder/collected/list", session,
        mapOf("up_mid" to session.mid, "ps" to 20, "pn" to page, "platform" to "web"))
    val items = data.list("list").mapNotNull { it.subFolder() }
    return SubBatch(items, data.optBoolean("has_more", false))
}

internal fun AccountApi.seasonContents(session: Session, id: Long, page: Int): SubContents {
    require(id > 0)
    return parseSeasonContents(signed("/x/space/fav/season/list", session,
        mapOf("season_id" to id, "ps" to 20, "pn" to page)))
}

internal fun AccountApi.cancelSubscription(session: Session, folder: SubFolder) {
    require(folder.id > 0)
    if (folder.type == 11) signed("/x/v3/fav/folder/unfav", session, form = mapOf("media_id" to folder.id))
    else signed("/x/v3/fav/season/unfav", session, form = mapOf("platform" to "web", "season_id" to folder.id))
}

internal fun AccountApi.fansMedals(session: Session, page: Int): MedalBatch =
    parseFansMedals(signed("/xlive/app-ucenter/v1/fansMedal/panel", session,
        mapOf("page" to page, "page_size" to 20), host = TOOLS_LIVE))

internal fun AccountApi.wearMedal(session: Session, medalId: Long) {
    require(medalId > 0)
    signedRoot("/xlive/app-ucenter/v1/fansMedal/wear", session, form = mapOf("medal_id" to medalId,
        "target_id" to 0, "room_id" to 0, "csrf_token" to session.csrf), host = TOOLS_LIVE)
}

internal fun AccountApi.takeOffMedal(session: Session) {
    signedRoot("/xlive/app-ucenter/v1/fansMedal/take_off", session, form = mapOf(
        "target_id" to 0, "room_id" to 0, "csrf_token" to session.csrf), host = TOOLS_LIVE)
}

internal fun AccountApi.spacePrivacy(session: Session): List<List<PrivacySwitch>> {
    val data = signed("/x/space/setting/app", session, mapOf("mid" to session.mid))
    val privacy = data.optJSONObject("privacy") ?: throw AccountFailure("服务未返回空间设置")
    return parsePrivacy(privacy)
}

internal fun AccountApi.saveSpacePrivacy(session: Session, groups: List<List<PrivacySwitch>>) {
    val form = privacyForm(groups)
    require(form.isNotEmpty())
    signedRoot("/x/space/privacy/batch/modify", session, form = form)
}
