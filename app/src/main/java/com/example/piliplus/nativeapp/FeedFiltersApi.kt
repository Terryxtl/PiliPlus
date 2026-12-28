package com.example.piliplus.nativeapp

import android.content.SharedPreferences
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

// Recommend and dynamic feed filters, the search default word and the home unread options.
// Upstream: lib/utils/recommend_filter.dart, lib/http/video.dart (rcmdVideoList),
// lib/models/dynamics/result.dart (DynamicsDataModel.fromJson filters), lib/pages/home/controller.dart
// (querySearchDefault), lib/pages/main/controller.dart (queryUnreadMsg) and the matching settings models.
// Every rule here is local: nothing is sent to the server.

// ---- 推荐过滤 ----

/** One recommend card with the fields the filter needs. */
internal data class RcmdVideo(
    val entry: Entry,
    val aid: Long,
    /** Seconds; 0 when unknown. */
    val duration: Long,
    /** -1 when the response has no count. */
    val view: Long,
    val like: Long,
    val followed: Boolean,
    val zone: String = "",
    val reasons: List<FeedReason> = emptyList(),
)

/**
 * Web recommend feed (upstream VideoHttp.rcmdVideoList). Upstream keeps only `goto == "av"`
 * cards with an owner; cards without a `goto` field are kept so older payloads still parse.
 */
internal fun parseRecommend(data: JSONObject): List<RcmdVideo> = data.list("item").mapNotNull { item ->
    val goto = item.str("goto")
    if (goto.isNotEmpty() && goto != "av") return@mapNotNull null
    val id = videoId(item.str("bvid")) ?: return@mapNotNull null
    val owner = item.obj("owner")
    val stat = item.obj("stat")
    val count = stat.str("view").ifBlank { item.str("play") }
    val entry = Entry(id, item.str("title").clean().ifBlank { id }, item.str("pic").https(),
        owner.str("name").ifBlank { item.str("author") }, owner.str("mid").ifBlank { item.str("mid") },
        if (count.isBlank()) "" else "$count 播放")
    RcmdVideo(entry, item.optLong("id", item.optLong("aid")), item.optLong("duration").coerceAtLeast(0),
        if (stat.has("view")) stat.optLong("view", -1) else -1,
        if (stat.has("like")) stat.optLong("like", -1) else -1,
        item.optInt("is_followed") == 1)
}.distinctBy { it.entry.id }

/** Upstream setting values offered for each threshold. */
internal val RCMD_LIKE_RATIOS = listOf(0, 1, 2, 3, 4)
internal val RCMD_DURATIONS = listOf(0, 30, 60, 90, 120)
internal val RCMD_PLAYS = listOf(0, 50, 100, 500, 1000)

internal const val PREF_RCMD_LIKE_RATIO = "rcmdMinLikeRatio"
internal const val PREF_RCMD_BAN_WORDS = "rcmdBanWords"
internal const val PREF_ZONE_WORDS = "banWordForZone"
internal const val PREF_RCMD_DURATION = "rcmdMinDuration"
internal const val PREF_RCMD_PLAY = "rcmdMinPlay"
internal const val PREF_RCMD_EXEMPT_FOLLOWED = "rcmdExemptFollowed"
internal const val PREF_RCMD_BLOCKED_UPS = "rcmdBlockedUps"
internal const val PREF_RCMD_DISLIKED = "rcmdDisliked"
private const val DISLIKED_LIMIT = 500

/** A locally blocked uploader; stored as "mid\tname". */
internal data class BlockedUp(val mid: Long, val name: String) {
    fun encode() = "$mid\t${name.replace('\t', ' ')}"
    companion object {
        fun decode(value: String): BlockedUp? {
            val mid = value.substringBefore('\t').toLongOrNull()?.takeIf { it > 0 } ?: return null
            return BlockedUp(mid, value.substringAfter('\t', ""))
        }
    }
}

/** Keywords as upstream: "|" separated, matched as one case-insensitive pattern. Invalid patterns match nothing. */
internal fun banPattern(words: String): Regex? = words.trim().takeIf { it.isNotEmpty() }
    ?.let { runCatching { Regex(it, RegexOption.IGNORE_CASE) }.getOrNull() }

internal data class RcmdRules(
    val minLikeRatio: Int = 0,
    val banWords: String = "",
    val minDuration: Int = 0,
    val minPlay: Int = 0,
    val exemptFollowed: Boolean = true,
    val blockedUps: Set<Long> = emptySet(),
    val disliked: Set<String> = emptySet(),
    val zoneWords: String = "",
) {
    private val pattern = banPattern(banWords)

    private val zonePattern = banPattern(zoneWords)

    fun blocksZone(name: String) = name.isNotEmpty() && zonePattern?.containsMatchIn(name) == true

    // VideoHttp._filterHotAndRank excludes duration and followed exemptions.
    fun blocksRank(mid: Long, title: String, zone: String, like: Long, view: Long) =
        mid in blockedUps || pattern?.containsMatchIn(title) == true ||
            filterLikeRatio(like, view) || blocksZone(zone)

    /** Upstream RecommendFilter.filter, plus the local uploader block list and 不感兴趣 marks. */
    fun blocks(video: RcmdVideo): Boolean {
        if (video.entry.id in disliked || blocksZone(video.zone)) return true
        if (video.entry.mid.toLongOrNull()?.let { it in blockedUps } == true) return true
        if (video.followed && exemptFollowed) return false
        return (video.duration > 0 && video.duration < minDuration) ||
            filterLikeRatio(video.like, video.view) ||
            pattern?.containsMatchIn(video.entry.title) == true
    }

    private fun filterLikeRatio(like: Long, view: Long): Boolean {
        if (view < 0) return false
        return view < minPlay || (like > -1 && like.toDouble() * 100 < minLikeRatio * view.toDouble())
    }

    companion object {
        fun read(prefs: SharedPreferences, local: SharedPreferences = prefs) = RcmdRules(
            prefs.getInt(PREF_RCMD_LIKE_RATIO, 0),
            prefs.getString(PREF_RCMD_BAN_WORDS, "").orEmpty(),
            prefs.getInt(PREF_RCMD_DURATION, 0),
            prefs.getInt(PREF_RCMD_PLAY, 0),
            prefs.getBoolean(PREF_RCMD_EXEMPT_FOLLOWED, true),
            blockedUps(local).map { it.mid }.toSet(),
            local.getStringSet(PREF_RCMD_DISLIKED, emptySet()).orEmpty().toSet(),
            prefs.getString(PREF_ZONE_WORDS, "").orEmpty(),
        )

        fun blockedUps(prefs: SharedPreferences): List<BlockedUp> =
            prefs.getStringSet(PREF_RCMD_BLOCKED_UPS, emptySet()).orEmpty().mapNotNull(BlockedUp::decode)
                .distinctBy { it.mid }.sortedBy { it.name }

        fun blockUp(prefs: SharedPreferences, up: BlockedUp) {
            val kept = blockedUps(prefs).filter { it.mid != up.mid } + up
            prefs.edit().putStringSet(PREF_RCMD_BLOCKED_UPS, kept.map { it.encode() }.toSet()).apply()
        }

        fun unblockUp(prefs: SharedPreferences, mid: Long) {
            val kept = blockedUps(prefs).filter { it.mid != mid }
            prefs.edit().putStringSet(PREF_RCMD_BLOCKED_UPS, kept.map { it.encode() }.toSet()).apply()
        }

        /** 不感兴趣: hide this video from later recommend pages. Keeps at most [DISLIKED_LIMIT] marks. */
        fun dislike(prefs: SharedPreferences, id: String) {
            if (videoId(id) == null && !Regex("""(?:ep|ss):[1-9][0-9]{0,18}""").matches(id)) return
            val current = prefs.getStringSet(PREF_RCMD_DISLIKED, emptySet()).orEmpty().toMutableList()
            current.remove(id)
            current += id
            prefs.edit().putStringSet(PREF_RCMD_DISLIKED, current.takeLast(DISLIKED_LIMIT).toSet()).apply()
        }

        fun clearDisliked(prefs: SharedPreferences) {
            prefs.edit().remove(PREF_RCMD_DISLIKED).apply()
        }
    }
}

// ---- 动态过滤 ----

internal const val PREF_DYN_BAN_WORDS = "dynBanWords"
internal const val PREF_DYN_ANTI_GOODS = "dynAntiGoods"

/** 临时屏蔽 (upstream DynamicsController.tempBannedList): authors hidden until the app restarts. */
internal object DynamicTempBan {
    private val mids = ConcurrentHashMap.newKeySet<Long>()
    fun add(mid: Long) { if (mid > 0) mids += mid }
    fun clear() = mids.clear()
    fun snapshot(): Set<Long> = mids.toSet()
}

/**
 * Upstream DynamicsDataModel.fromJson filters for one item of /x/polymer/web-dynamic/v1/feed/all:
 * goods cards (屏蔽带货动态), the keyword pattern over the item and its original, and temporarily
 * blocked authors. Upstream skips the temporary list on a single uploader's tab; pass
 * [useTempBan] = false there.
 */
internal class DynamicFilterRules(
    val banWords: String = "",
    val antiGoods: Boolean = false,
    val tempBanned: Set<Long> = emptySet(),
) {
    private val pattern = banPattern(banWords)

    val active get() = pattern != null || antiGoods || tempBanned.isNotEmpty()

    fun blocks(item: JSONObject, useTempBan: Boolean = true): Boolean {
        val orig = item.optJSONObject("orig")
        if (antiGoods && (item.goods() || orig?.goods() == true)) return true
        if (pattern != null) {
            if (orig != null && pattern.containsMatchIn(orig.matchText())) return true
            if (pattern.containsMatchIn(item.matchText())) return true
        }
        if (useTempBan && tempBanned.isNotEmpty()) {
            val mid = item.obj("modules").obj("module_author").optLong("mid")
            if (mid > 0 && mid in tempBanned) return true
        }
        return false
    }

    private fun JSONObject.goods() =
        obj("modules").obj("module_dynamic").obj("additional").str("type") == "ADDITIONAL_TYPE_GOODS"

    private fun JSONObject.matchText(): String {
        val dynamic = obj("modules").obj("module_dynamic")
        val major = dynamic.obj("major")
        val opus = major.obj("opus")
        val title = when (major.str("type")) {
            "MAJOR_TYPE_ARCHIVE" -> major.obj("archive").str("title")
            "MAJOR_TYPE_UGC_SEASON" -> major.obj("ugc_season").str("title")
            "MAJOR_TYPE_PGC" -> major.obj("pgc").str("title")
            "MAJOR_TYPE_COURSES" -> major.obj("courses").str("title")
            else -> ""
        }
        return opus.str("title") + opus.obj("summary").str("text") + dynamic.obj("desc").str("text") + title
    }

    companion object {
        fun read(prefs: SharedPreferences) = DynamicFilterRules(
            prefs.getString(PREF_DYN_BAN_WORDS, "").orEmpty(),
            prefs.getBoolean(PREF_DYN_ANTI_GOODS, false),
            DynamicTempBan.snapshot(),
        )
    }
}

// ---- 搜索默认词 ----

internal const val PREF_SEARCH_DEFAULT_WORD = "searchDefaultWord"

/** Upstream HomeController.querySearchDefault (Api.searchDefault, WBI signed through the /wbi/ path). */
internal fun Bili.searchDefaultWord(): String =
    api("/x/web-interface/wbi/search/default", "web_location" to "333.1365").obj("data").str("name").trim()

// ---- 消息未读 ----

internal const val PREF_MSG_BADGE_MODE = "msgBadgeMode"
internal const val PREF_MSG_UNREAD_TYPES = "msgUnreadTypes"

/** Upstream DynamicBadgeMode, used for the message badge. */
internal enum class BadgeMode(val label: String) { HIDDEN("隐藏"), POINT("红点"), NUMBER("数字") }

/** Upstream MsgUnReadType, mapped to the message centre's boxes. */
internal enum class MsgUnreadType(val label: String, val inbox: Inbox) {
    PM("私信", Inbox.PRIVATE),
    REPLY("回复我的", Inbox.REPLIES),
    AT("@我", Inbox.MENTIONS),
    LIKE("收到的赞", Inbox.LIKES),
    SYS_MSG("系统通知", Inbox.SYSTEM),
}

internal fun badgeMode(prefs: SharedPreferences): BadgeMode =
    BadgeMode.entries.getOrNull(prefs.getInt(PREF_MSG_BADGE_MODE, BadgeMode.NUMBER.ordinal)) ?: BadgeMode.NUMBER

internal fun unreadTypes(prefs: SharedPreferences): Set<MsgUnreadType> {
    val stored = prefs.getStringSet(PREF_MSG_UNREAD_TYPES, null) ?: return MsgUnreadType.entries.toSet()
    return MsgUnreadType.entries.filter { it.name in stored }.toSet()
}

/** Badge text for the chosen types: null hides the badge, "" is a dot. */
internal fun unreadBadge(counts: Map<Inbox, Int>, types: Set<MsgUnreadType>, mode: BadgeMode): String? {
    if (mode == BadgeMode.HIDDEN) return null
    val total = types.sumOf { (counts[it.inbox] ?: 0).coerceAtLeast(0).toLong() }
    if (total <= 0) return null
    return if (mode == BadgeMode.POINT) "" else if (total > 99) "99+" else total.toString()
}
