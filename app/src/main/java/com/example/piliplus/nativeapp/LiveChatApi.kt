package com.example.piliplus.nativeapp

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.WeakHashMap

// Live chat writes: sending danmaku and emotes, and the account's live danmaku block rules.
// Upstream: lib/http/live.dart (sendLiveMsg, getLiveEmoticons, getLiveInfoByUser,
// liveSetSilent, addShieldKeyword, delShieldKeyword, liveShieldUser).

internal const val LIVE_CHAT_HOST = "https://api.live.bilibili.com"
private const val LIVE_SEND = "/msg/send"
private const val LIVE_EMOTES = "/xlive/web-ucenter/v2/emoticon/GetEmoticons"
private const val LIVE_USER_INFO = "/xlive/web-room/v1/index/getInfoByUser"
private const val LIVE_SILENT = "/liveact/user_silent"
private const val LIVE_ADD_KEYWORD = "/xlive/web-ucenter/v1/banned/AddShieldKeyword"
private const val LIVE_DEL_KEYWORD = "/xlive/web-ucenter/v1/banned/DelShieldKeyword"
private const val LIVE_SHIELD_USER = "/liveact/shield_user"

/** Longest danmaku the input accepts. Upstream sets no limit; the server rejects what is too long. */
internal const val LIVE_DANMAKU_MAX = 100
/** Longest keyword rule the input accepts. */
internal const val LIVE_KEYWORD_MAX = 40
/** Upper bound of the 用户等级 slider, as upstream. */
internal const val LIVE_LEVEL_MAX = 60

// ---- 表情 ----

internal data class LiveEmote(val name: String, val url: String, val unique: String, val width: Int, val height: Int) {
    /** Upstream shows "[dog]" as "dog" in the tooltip. */
    val label get() = if (name.startsWith("[") && name.endsWith("]") && name.length > 2) name.substring(1, name.length - 1) else name
}

/**
 * One emote package. Upstream inserts the emoji text of package type 3 into the input; every other
 * package is a sticker sent on its own as dm_type 1 with its emoticon_unique.
 */
internal data class LiveEmotePack(val name: String, val cover: String, val type: Int, val emotes: List<LiveEmote>) {
    val inline get() = type == 3
}

internal fun parseLiveEmotes(data: JSONObject): List<LiveEmotePack> = data.list("data").mapIndexedNotNull { index, pack ->
    val type = pack.optInt("pkg_type")
    val emotes = pack.list("emoticons").mapNotNull {
        val url = it.str("url").https()
        val name = it.str("emoji").trim()
        val unique = it.str("emoticon_unique").trim()
        when {
            url.isEmpty() -> null
            type == 3 && name.isEmpty() -> null
            type != 3 && unique.isEmpty() -> null
            else -> LiveEmote(name, url, unique, it.optInt("width"), it.optInt("height"))
        }
    }.distinctBy { if (type == 3) it.name else it.unique }
    if (emotes.isEmpty()) null
    else LiveEmotePack(pack.str("pkg_name").trim().ifBlank { "表情 ${index + 1}" },
        pack.str("current_cover").https(), type, emotes)
}

internal fun AccountApi.liveEmotes(session: Session, roomId: Long): List<LiveEmotePack> {
    require(roomId > 0)
    return parseLiveEmotes(signed(LIVE_EMOTES, session, mapOf("platform" to "pc", "room_id" to roomId), host = LIVE_CHAT_HOST))
}

// ---- 发送弹幕 ----

/**
 * Upstream signs the query with WBI. With a usable key the path carries the signed query (as
 * AccountApi.mail does); without one the same parameters go unsigned.
 */
private fun liveWbi(path: String, params: Map<String, Any>, key: String): Pair<String, Map<String, Any>> =
    if (key.length >= 59) (path + "?" + signedQuery(params, key, System.currentTimeMillis() / 1000)) to emptyMap()
    else path to params

/**
 * Sends one danmaku to [roomId]. [sticker] sends [message] as an emote's emoticon_unique (dm_type 1).
 * Code 0 with message "f" or "k" means the text was dropped by a shield rule; that is reported as a
 * failure so the typed text stays in the input.
 */
internal fun AccountApi.sendLiveMessage(
    session: Session, roomId: Long, message: String, webKey: String = "", sticker: Boolean = false,
    replyMid: Long = 0, replyDmid: String = ""
) {
    val text = message.trim()
    require(roomId > 0 && text.isNotEmpty() && text.length <= LIVE_DANMAKU_MAX)
    val form = linkedMapOf<String, Any>("bubble" to 0, "msg" to text, "color" to 16777215, "mode" to 1)
    if (sticker) {
        form["dm_type"] = 1
        form["emoticonOptions"] = "[object Object]"
    } else {
        form["room_type"] = 0
        form["jumpfrom"] = 0
        form["reply_mid"] = replyMid.coerceAtLeast(0)
        form["reply_attr"] = 0
        form["replay_dmid"] = replyDmid
        form["statistics"] = """{"appId":100,"platform":5}"""
        form["reply_type"] = 0
        form["reply_uname"] = ""
    }
    form["fontsize"] = 25
    form["rnd"] = System.currentTimeMillis() / 1000
    form["roomid"] = roomId
    // AccountApi adds "csrf"; upstream also sends csrf_token.
    form["csrf_token"] = session.csrf
    val (path, query) = liveWbi(LIVE_SEND, mapOf("web_location" to "444.8"), webKey)
    val root = signedRoot(path, session, query, form, LIVE_CHAT_HOST)
    checkLiveSent(root)
}

internal fun checkLiveSent(root: JSONObject) {
    when (root.str("message").ifBlank { root.str("msg") }) {
        "f" -> throw AccountFailure("服务未发出这条弹幕，内容可能含有屏蔽词")
        "k" -> throw AccountFailure("服务未发出这条弹幕，内容含有主播设置的屏蔽词")
    }
}

// ---- 屏蔽规则 ----

internal data class LiveShieldUser(val uid: Long, val name: String) {
    val label get() = name.ifBlank { "UID $uid" }
}

internal enum class LiveSilent(val type: String) { LEVEL("level"), RANK("rank"), VERIFY("verify") }

internal data class LiveShieldInfo(
    val level: Int = 0, val rank: Int = 0, val verify: Int = 0,
    val keywords: List<String> = emptyList(), val users: List<LiveShieldUser> = emptyList()
) {
    /** Upstream: 屏蔽已开启 when any of the three global rules is set. */
    val enabled get() = level != 0 || rank != 0 || verify != 0
    fun value(type: LiveSilent) = when (type) {
        LiveSilent.LEVEL -> level
        LiveSilent.RANK -> rank
        LiveSilent.VERIFY -> verify
    }
    fun with(type: LiveSilent, value: Int) = when (type) {
        LiveSilent.LEVEL -> copy(level = value)
        LiveSilent.RANK -> copy(rank = value)
        LiveSilent.VERIFY -> copy(verify = value)
    }
    fun rules() = LiveDmRules(keywords, users.map { it.uid }.toSet(), users.map { it.name }.filter(String::isNotBlank).toSet())
}

internal fun parseShieldUser(item: JSONObject): LiveShieldUser? {
    val uid = item.optLong("uid")
    return if (uid > 0) LiveShieldUser(uid, item.str("uname").trim()) else null
}

/** [data] is the getInfoByUser `data`; the rules sit under shield_info. */
internal fun parseShieldInfo(data: JSONObject): LiveShieldInfo {
    val info = data.obj("shield_info")
    val rules = info.obj("shield_rules")
    val keywords = info.optJSONArray("keyword_list")?.let { array ->
        (0 until array.length()).mapNotNull { i -> (array.opt(i) as? String)?.trim()?.takeIf(String::isNotEmpty) }
    }.orEmpty().distinct()
    return LiveShieldInfo(rules.optInt("level").coerceIn(0, LIVE_LEVEL_MAX), rules.optInt("rank"), rules.optInt("verify"),
        keywords, info.list("shield_user_list").mapNotNull(::parseShieldUser).distinctBy { it.uid })
}

internal fun AccountApi.liveShieldInfo(session: Session, roomId: Long, webKey: String = ""): LiveShieldInfo {
    require(roomId > 0)
    val (path, query) = liveWbi(LIVE_USER_INFO, mapOf("room_id" to roomId, "from" to 0,
        "not_mock_enter_effect" to 1, "web_location" to "444.8"), webKey)
    return parseShieldInfo(signed(path, session, query, host = LIVE_CHAT_HOST))
}

internal fun AccountApi.setLiveSilent(session: Session, type: LiveSilent, level: Int) {
    require(level in 0..LIVE_LEVEL_MAX && (type == LiveSilent.LEVEL || level in 0..1))
    signed(LIVE_SILENT, session, form = mapOf("type" to type.type, "level" to level, "csrf_token" to session.csrf),
        host = LIVE_CHAT_HOST)
}

internal fun checkLiveKeyword(input: String): String? {
    val text = input.trim()
    return text.takeIf { it.isNotEmpty() && it.length <= LIVE_KEYWORD_MAX }
}

internal fun AccountApi.addLiveShieldKeyword(session: Session, keyword: String) {
    val value = requireNotNull(checkLiveKeyword(keyword))
    signed(LIVE_ADD_KEYWORD, session, form = mapOf("keyword" to value, "csrf_token" to session.csrf), host = LIVE_CHAT_HOST)
}

internal fun AccountApi.removeLiveShieldKeyword(session: Session, keyword: String) {
    require(keyword.isNotBlank())
    signed(LIVE_DEL_KEYWORD, session, form = mapOf("keyword" to keyword, "csrf_token" to session.csrf), host = LIVE_CHAT_HOST)
}

/** Adds ([add]) or removes a user rule. Returns the user the server reports, or one built from [uid]. */
internal fun AccountApi.shieldLiveUser(session: Session, uid: Long, roomId: Long, add: Boolean): LiveShieldUser {
    require(uid > 0 && roomId > 0)
    val data = signed(LIVE_SHIELD_USER, session, form = mapOf("uid" to uid, "roomid" to roomId,
        "type" to if (add) 1 else 0, "csrf_token" to session.csrf), host = LIVE_CHAT_HOST)
    return parseShieldUser(data)?.takeIf { it.uid == uid } ?: LiveShieldUser(uid, "")
}

// ---- 本机过滤 ----

/**
 * The account's keyword and user rules as the room page uses them to hide messages. Names are a
 * fallback for messages that carry no UID.
 */
internal data class LiveDmRules(
    val keywords: List<String> = emptyList(), val uids: Set<Long> = emptySet(), val names: Set<String> = emptySet()
) {
    val isEmpty get() = keywords.isEmpty() && uids.isEmpty() && names.isEmpty()
}

/** False when a live danmaku from [uid] (0 when unknown) with [text] matches one of [rules]. */
internal fun liveDanmakuAllowed(text: String, uid: Long, rules: LiveDmRules, name: String = ""): Boolean {
    if (rules.isEmpty) return true
    if (uid > 0 && uid in rules.uids) return false
    if (uid <= 0 && name.isNotBlank() && name.trim() in rules.names) return false
    return rules.keywords.none { it.isNotBlank() && text.contains(it, ignoreCase = true) }
}

/**
 * Last rules read from each account, kept on this device so the room can filter before (or without)
 * a fresh read. The account stays the source of truth: every successful read or change replaces the copy.
 */
internal class LiveDmRuleStore(private val prefs: SharedPreferences) {
    private val current = MutableStateFlow<Map<Long, LiveDmRules>>(emptyMap())
    val state: StateFlow<Map<Long, LiveDmRules>> = current

    @Synchronized
    fun rules(mid: Long): LiveDmRules {
        current.value[mid]?.let { return it }
        val loaded = runCatching { decode(JSONObject(prefs.getString(key(mid), null) ?: return LiveDmRules())) }
            .getOrDefault(LiveDmRules())
        current.value = current.value + (mid to loaded)
        return loaded
    }

    @Synchronized
    fun save(mid: Long, rules: LiveDmRules) {
        if (mid <= 0) return
        prefs.edit().putString(key(mid), encode(rules).toString()).apply()
        current.value = current.value + (mid to rules)
    }

    private fun key(mid: Long) = "rules:$mid"

    private fun encode(rules: LiveDmRules) = JSONObject()
        .put("keywords", JSONArray(rules.keywords.take(RULE_LIMIT)))
        .put("uids", JSONArray(rules.uids.take(RULE_LIMIT)))
        .put("names", JSONArray(rules.names.take(RULE_LIMIT)))

    private fun decode(json: JSONObject): LiveDmRules {
        fun strings(name: String) = json.optJSONArray(name)?.let { a ->
            (0 until minOf(a.length(), RULE_LIMIT)).mapNotNull { (a.opt(it) as? String)?.takeIf(String::isNotBlank) }
        }.orEmpty()
        val uids = json.optJSONArray("uids")?.let { a ->
            (0 until minOf(a.length(), RULE_LIMIT)).map { a.optLong(it) }.filter { it > 0 }
        }.orEmpty()
        return LiveDmRules(strings("keywords").distinct(), uids.toSet(), strings("names").toSet())
    }

    private companion object { const val RULE_LIMIT = 2000 }
}

private val liveRuleStores = WeakHashMap<Context, LiveDmRuleStore>()

internal val PiliApp.liveDmRules: LiveDmRuleStore
    get() = synchronized(liveRuleStores) {
        liveRuleStores.getOrPut(this) { LiveDmRuleStore(getSharedPreferences("live_dm_block", Context.MODE_PRIVATE)) }
    }
