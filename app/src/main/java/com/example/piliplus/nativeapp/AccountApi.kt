package com.example.piliplus.nativeapp

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

private const val PASSPORT = "https://passport.bilibili.com"
private const val API = "https://api.bilibili.com"
private const val LOGIN = "/x/passport-login/web/qrcode/"

class Challenge(val url: String, internal val key: String)
sealed interface Scan {
    data object Waiting : Scan
    data object Confirm : Scan
    data object Timeout : Scan
    class Approved(val session: Session) : Scan
}

data class Folder(val id: Long, val title: String, val count: Int, val selected: Boolean)
data class RemoteVideo(val entry: Entry, val aid: Long, val historyKey: String? = null)
data class Cursor(val max: Long = 0, val viewAt: Long = 0)
data class Videos(val videos: List<RemoteVideo>, val next: Cursor? = null)

class AccountApi private constructor(private val client: OkHttpClient, private val validate: () -> Unit,
                                             private val onCall: (okhttp3.Call) -> Unit = {}) {
    // Separate from public API, image and media clients. No redirects or implicit mutation retries.
    constructor(transport: OkHttpClient = OkHttpClient()) : this(transport.newBuilder().cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(16, TimeUnit.SECONDS).build(), {})

    internal fun guarded(validate: () -> Unit) = AccountApi(client, validate, onCall)
    internal fun observing(started: (okhttp3.Call) -> Unit) = AccountApi(client, validate) { call ->
        onCall(call)
        started(call)
    }

    internal fun inboxAudio(session: Session, rpc: InboxAudioRpc, payload: ByteArray): ImFields {
        validate()
        val call = client.newCall(rpc.request(session, payload))
        onCall(call)
        validate()
        return call.imReply().also { validate() }
    }

    internal fun mobileSegment(session: Session, cid: Long, index: Long): ByteArray {
        require(cid > 0 && index > 0)
        validate()
        val payload = ImProto().number(2, cid).number(3, 1).number(4, index).bytes()
        val call = client.newCall(InboxAudioRpc.DM_SEGMENT.request(session, payload))
        onCall(call)
        validate()
        return call.dmSegmentReply().also { validate() }
    }

    private fun send(
        path: String,
        session: Session? = null,
        query: Map<String, Any> = emptyMap(),
        form: Map<String, Any>? = null,
        onCookies: ((List<Cookie>) -> Unit)? = null
    ): JSONObject = exchange(path, session, query, form, onCookies).obj("data")

    internal fun mail(path: MailPath, session: Session, query: Map<String, Any>, key: String? = null): JSONObject {
        val params = mapOf<String, Any>("build" to 0, "mobi_app" to "web") + query
        val suffix = if (key == null) "" else "?" + signedQuery(params, key, System.currentTimeMillis() / 1000)
        return exchange(path.route + suffix, session, if (key == null) params else emptyMap(), null, null)
    }

    /**
     * Shared signed-in gateway for feature modules that add `internal fun AccountApi.xxx(session, ...)`
     * extensions in their own files. Returns the response's `data` object. A non-null [form] makes it a
     * POST with the session's csrf added. [host] overrides the default host, for example
     * "https://api.vc.bilibili.com" or "https://api.live.bilibili.com".
     */
    internal fun signed(
        path: String, session: Session, query: Map<String, Any> = emptyMap(),
        form: Map<String, Any>? = null, host: String? = null
    ): JSONObject = exchange(path, session, query, form, null, host).obj("data")

    /** Like [signed] but returns the whole response root, for endpoints whose payload is not under `data`. */
    internal fun signedRoot(
        path: String, session: Session, query: Map<String, Any> = emptyMap(),
        form: Map<String, Any>? = null, host: String? = null
    ): JSONObject = exchange(path, session, query, form, null, host)

    // Signed-in POST with a JSON body; csrf goes in the query, as the web client sends it. Returns `data`.
    internal fun signedJson(
        path: String, session: Session, body: JSONObject, query: Map<String, Any> = emptyMap(), host: String? = null
    ): JSONObject = exchange(path, session, query + ("csrf" to session.csrf), null, null, host, body).obj("data")

    internal fun passport(route: PassportRoute, fields: Map<String, Any>? = null): JSONObject {
        require((fields == null) == (route == PassportRoute.KEY))
        return exchange(route.path, null, emptyMap(), fields, null, PASSPORT, login = true).getJSONObject("data")
    }

    internal fun passportStep(step: VerificationStep, params: Map<String, Any>, referer: String = REFERER): JSONObject {
        val isGet = step == VerificationStep.INFO
        return exchange(step.path, null, if (isGet) params else emptyMap(), if (isGet) null else params,
            null, PASSPORT, login = true, referer = referer).getJSONObject("data")
    }

    internal fun hdRequest(code: String? = null): JSONObject {
        val path = "/x/passport-tv-login/qrcode/" + if (code == null) "auth_code" else "poll"
        val params = if (code == null) mapOf("local_id" to "0", "platform" to "android", "mobi_app" to "android_hd")
            else mapOf("local_id" to "0", "auth_code" to code)
        val query = shopSignedQuery(params, System.currentTimeMillis() / 1000)
        return exchange(path, null, query, emptyMap(), null, PASSPORT, passportResult = true)
    }

    internal fun refreshGrant(session: Session): Session {
        val form = shopSignedQuery(mapOf("access_key" to session.accessKey, "access_token" to session.accessKey,
            "refresh_token" to session.refresh, "platform" to "android", "mobi_app" to "android_hd",
            "build" to 2001100), System.currentTimeMillis() / 1000)
        val root = exchange("/x/passport-login/oauth2/refresh_token", null, emptyMap(), form, null,
            PASSPORT, passportResult = true)
        when (val code = root.getInt("code")) {
            0 -> Unit
            -101, -111, -904, -905, -906 -> throw GrantRejected()
            else -> throw AccountFailure("暂时无法刷新授权（$code）")
        }
        checkPassportResponse(root)
        val updated = passportSession(root.getJSONObject("data"))
        if (updated.mid != session.mid || updated.refresh.isEmpty()) throw AccountFailure("刷新授权不完整或账号不匹配")
        return updated
    }

    internal fun appFeed(route: AppFeedRoute, session: Session, params: Map<String, Any>): JSONObject {
        if (!session.canUseApp()) throw AccountFailure("App 授权无效，请重新登录")
        val query = shopSignedQuery(params + ("access_key" to session.accessKey), System.currentTimeMillis() / 1000)
        return exchange(route.path, null, query, null, null, "https://app.bilibili.com")
    }

    // The app signs its complete form. The web avatar endpoint expects CSRF in the URL.
    internal fun memberWrite(session: Session, field: String, body: okhttp3.RequestBody) {
        val face = field == "face"
        if (face) require(body is okhttp3.MultipartBody)
        else {
            require(field in setOf("uname", "sex", "birthday") && body is FormBody)
            if (!session.canUseApp()) throw AccountFailure("App 授权无效，请重新登录")
        }
        val path = if (face) "/x/member/web/face/update" else "/x/member/app/$field/update"
        exchange(path, if (face) session else null, if (face) mapOf("csrf" to session.csrf) else emptyMap(),
            null, null, memberBody = body)
    }

    private fun exchange(
        path: String, session: Session?, query: Map<String, Any>, form: Map<String, Any>?,
        onCookies: ((List<Cookie>) -> Unit)?, hostOverride: String? = null, json: JSONObject? = null, login: Boolean = false,
        passportResult: Boolean = false, referer: String = REFERER, memberBody: okhttp3.RequestBody? = null
    ): JSONObject {
        val host = hostOverride ?: when {
            path.startsWith("/session_svr/") || path.startsWith("/svr_sync/") -> "https://api.vc.bilibili.com"
            path == MailPath.SYSTEM.route -> "https://message.bilibili.com"
            path.startsWith(LOGIN) || path == "/login/exit/v2" -> PASSPORT
            else -> API
        }
        val url = (host + path).toHttpUrl().newBuilder().apply {
            query.forEach { (name, value) -> addQueryParameter(name, value.toString()) }
        }.build()
        // Keep credentials on known HTTPS origins even if a future feature passes a bad host or path.
        require(url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
            url.host in setOf("passport.bilibili.com", "api.bilibili.com", "app.bilibili.com",
                "api.vc.bilibili.com", "message.bilibili.com", "api.live.bilibili.com", "mall.bilibili.com"))
        val builder = Request.Builder().url(url).header("Referer", referer)
            .header("User-Agent", AGENT).header("Cache-Control", "no-store")
        if (session != null) builder.header("Cookie", session.cookie())
        if (form != null) {
            check(session != null || login || passportResult)
            builder.post(FormBody.Builder().apply {
                form.forEach { (name, value) -> add(name, value.toString()) }
                if (session != null) add(if (host == PASSPORT) "biliCSRF" else "csrf", session.csrf)
            }.build())
        }
        if (memberBody != null) builder.post(memberBody)
        if (json != null) {
            requireNotNull(session)
            builder.post(json.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        }
        validate()
        client.newCall(builder.build()).also(onCall).execute().use { response ->
            if (!response.isSuccessful) throw AccountFailure("服务返回 HTTP ${response.code}")
            val root = JSONObject(response.body?.string() ?: throw AccountFailure("服务响应为空"))
            if (passportResult) {
                check(host == PASSPORT && session == null)
                return root
            }
            if (login) checkPassportResponse(root)
            when (val code = root.getInt("code")) {
                0 -> Unit
                -101, -111 -> when {
                    memberBody is FormBody -> throw GrantRejected()
                    session == null && host == "https://app.bilibili.com" -> throw GrantRejected()
                    path == "/x/tv/playurl" && "access_key" in query -> throw GrantRejected()
                    host == "https://app.bilibili.com" -> throw AccountFailure("请重新验证客户端授权")
                    else -> throw Expired()
                }
                -352, -412, -403 -> throw AccountFailure("服务要求额外验证，请在官方客户端处理后重试")
                else -> throw AccountFailure("请求未完成（$code）")
            }
            onCookies?.invoke(Cookie.parseAll(url, response.headers))
            return root
        }
    }

    fun challenge(): Challenge {
        val data = send(LOGIN + "generate")
        val key = data.getString("qrcode_key")
        val url = data.getString("url").toHttpUrl()
        if (key.isBlank() || !url.isHttps || url.host != "passport.bilibili.com" || url.port != 443 ||
            url.username.isNotEmpty() || url.password.isNotEmpty() ||
            url.encodedPath != "/h5-app/passport/login/scan" || url.queryParameterValues("qrcode_key") != listOf(key))
            throw AccountFailure("登录二维码来源不匹配")
        return Challenge(url.toString(), key)
    }

    fun poll(challenge: Challenge): Scan {
        var cookies = emptyMap<String, String>()
        val data = send(LOGIN + "poll", query = mapOf("qrcode_key" to challenge.key)) { headers ->
            cookies = headers.filter { it.expiresAt > System.currentTimeMillis() }.associate { it.name to it.value }
        }
        return when (data.getInt("code")) {
            86101 -> Scan.Waiting
            86090 -> Scan.Confirm
            86038 -> Scan.Timeout
            0 -> {
                val mid = cookies["DedeUserID"]?.toLongOrNull() ?: throw AccountFailure("登录未返回完整会话")
                Scan.Approved(Session(mid, cookies["SESSDATA"].orEmpty(), cookies["bili_jct"].orEmpty(),
                    cookies["DedeUserID__ckMd5"].orEmpty()))
            }
            else -> throw AccountFailure("登录未完成，请在官方客户端检查验证状态")
        }
    }

    fun profile(session: Session): Profile {
        val data = send("/x/web-interface/nav", session)
        if (!data.getBoolean("isLogin")) throw Expired()
        val img = data.obj("wbi_img")
        val key = listOf("img_url", "sub_url").joinToString("") {
            img.str(it).substringAfterLast('/').substringBefore('.')
        }
        return Profile(data.getLong("mid"), data.getString("uname"), data.str("face").https(), key)
    }

    fun logout(session: Session) {
        send("/login/exit/v2", session, form = emptyMap())
    }

    fun folders(session: Session, aid: Long? = null): List<Folder> {
        val params = mutableMapOf<String, Any>("up_mid" to session.mid)
        if (aid != null) {
            params["type"] = 2
            params["rid"] = aid
        }
        return send("/x/v3/fav/folder/created/list-all", session, params).list("list").map {
            Folder(it.getLong("id"), it.str("title"), it.optInt("media_count"), it.optInt("fav_state") == 1)
        }
    }

    fun createFolder(session: Session, title: String, intro: String, public: Boolean) {
        require(title.isNotBlank() && title.length <= 20 && intro.length <= 100)
        send("/x/v3/fav/folder/add", session, form = mapOf("title" to title, "intro" to intro,
            "privacy" to if (public) 0 else 1, "cover" to ""))
    }

    fun changeFolders(session: Session, aid: Long, add: Set<Long>, remove: Set<Long>) {
        require(aid > 0 && add.intersect(remove).isEmpty() && (add + remove).isNotEmpty())
        send("/x/v3/fav/resource/batch-deal", session, form = mapOf("resources" to "$aid:2",
            "add_media_ids" to add.joinToString(","), "del_media_ids" to remove.joinToString(",")))
    }

    fun favorites(session: Session, folder: Long, page: Int, keyword: String, sort: String): Videos {
        val data = send("/x/v3/fav/resource/list", session, mapOf("media_id" to folder,
            "pn" to page, "ps" to 20, "keyword" to keyword, "order" to sort,
            "type" to 0, "tid" to 0, "platform" to "web"))
        val raw = data.list("medias")
        val videos = raw.mapNotNull {
            val bv = videoId(it.str("bvid").ifEmpty { it.str("bv_id") }) ?: return@mapNotNull null
            if (it.optInt("type", 2) != 2) return@mapNotNull null
            RemoteVideo(Entry(bv, it.str("title"), it.str("cover").https(), it.obj("upper").str("name")), it.getLong("id"))
        }
        return Videos(videos, if (data.optBoolean("has_more", raw.size == 20)) Cursor(page + 1L) else null)
    }

    fun history(session: Session, cursor: Cursor, keyword: String = ""): Videos {
        val page = cursor.max.coerceAtLeast(1)
        val data = if (keyword.isBlank()) send("/x/web-interface/history/cursor", session, mapOf("type" to "archive",
            "ps" to 20, "max" to cursor.max, "view_at" to cursor.viewAt))
        else send("/x/web-interface/history/search", session,
            mapOf("pn" to page, "keyword" to keyword, "business" to "all"))
        val raw = data.list("list")
        val videos = raw.mapNotNull {
            val h = it.obj("history")
            if (h.str("business") != "archive") return@mapNotNull null
            val bv = videoId(h.str("bvid")) ?: return@mapNotNull null
            val seconds = it.optLong("progress")
            val part = (h.optInt("page", 1) - 1).coerceAtLeast(0)
            val route = "$bv#$part@${seconds.coerceIn(0, 604800) * 1000}"
            val label = if (seconds < 0) "已看完" else "已看 ${seconds / 60}分${seconds % 60}秒"
            val aid = h.getLong("oid")
            RemoteVideo(Entry(route, it.str("title"), it.str("cover").https(), it.str("author_name"),
                info = label), aid, "archive_${it.optLong("kid", aid)}")
        }
        if (keyword.isNotBlank()) return Videos(videos, if (raw.isEmpty()) null else Cursor(page + 1))
        val last = raw.lastOrNull()
        val next = last?.let {
            val c = data.obj("cursor")
            Cursor(c.optLong("max", it.obj("history").optLong("oid")), c.optLong("view_at", it.optLong("view_at")))
        }?.takeIf { it != cursor && it.viewAt > 0 && it.max > 0 }
        return Videos(videos, next)
    }

    fun deleteHistory(session: Session, kid: String) {
        require(kid.matches(Regex("archive_[0-9]+")))
        send("/x/v2/history/delete", session, form = mapOf("kid" to kid, "jsonp" to "jsonp"))
    }

    fun heartbeat(session: Session, bv: String, cid: Long, seconds: Long) {
        require(videoId(bv) == bv && cid > 0 && seconds >= -1)
        send("/x/click-interface/web/heartbeat", session, form = mapOf(
            "bvid" to bv, "cid" to cid, "type" to 3, "played_time" to seconds))
    }

    fun later(session: Session, page: Int, keyword: String): Videos {
        val data = send("/x/v2/history/toview/web", session, mapOf("pn" to page, "ps" to 20,
            "key" to keyword, "viewed" to 0, "asc" to false, "need_split" to true))
        val raw = data.list("list")
        val videos = raw.mapNotNull {
            val bv = videoId(it.str("bvid")) ?: return@mapNotNull null
            RemoteVideo(Entry(bv, it.str("title"), it.str("pic").https(), it.obj("owner").str("name")), it.getLong("aid"))
        }
        return Videos(videos, if (raw.isNotEmpty() && data.optInt("count") > page * 20) Cursor(page + 1L) else null)
    }

    fun setLater(session: Session, aid: Long, add: Boolean) {
        require(aid > 0)
        if (add) send("/x/v2/history/toview/add", session, form = mapOf("aid" to aid))
        else send("/x/v2/history/toview/v2/dels", session, form = mapOf("resources" to aid))
    }

    fun follows(session: Session, page: Int, frequent: Boolean): People {
        val data = send("/x/relation/followings", session, mapOf("vmid" to session.mid, "pn" to page,
            "ps" to 20, "order" to "desc", "order_type" to if (frequent) "attention" else ""))
        val people = data.list("list").map {
            val mid = it.getLong("mid").toString()
            Entry("user:$mid", it.str("uname"), it.str("face").https(), it.str("sign").take(72), mid)
        }
        return People(people, data.optInt("total"))
    }

    fun following(session: Session, mid: Long): Boolean {
        val attribute = send("/x/relation", session, mapOf("fid" to mid)).getInt("attribute")
        if (attribute !in listOf(0, 1, 2, 6)) throw AccountFailure("当前关系不支持在此修改")
        return attribute > 0
    }

    fun follow(session: Session, mid: Long, add: Boolean) {
        require(mid > 0 && mid != session.mid)
        send("/x/relation/modify", session, form = mapOf(
            "fid" to mid, "act" to if (add) 1 else 2, "re_src" to 11))
    }

    fun timeline(session: Session, type: String, offset: String): Timeline {
        val data = send("/x/polymer/web-dynamic/v1/feed/all", session, mapOf(
            "type" to type, "offset" to offset, "features" to "itemOpusStyle"))
        val posts = data.list("items").mapNotNull { item ->
            val modules = item.obj("modules")
            val owner = modules.obj("module_author")
            val dynamic = modules.obj("module_dynamic")
            val major = dynamic.obj("major")
            val archive = major.obj("archive")
            val opus = major.obj("opus")
            val pgc = major.obj("pgc")
            val article = major.obj("article")
            val id = item.str("id_str")
            if (id.isEmpty()) return@mapNotNull null
            val text = listOf(dynamic.obj("desc").str("text"), archive.str("title"),
                opus.str("title"), opus.obj("summary").str("text"), pgc.str("title"), article.str("title"))
                .filter(String::isNotBlank).distinct().joinToString("\n")
            val cover = listOf(archive.str("cover"), pgc.str("cover"),
                opus.list("pics").firstOrNull()?.str("url").orEmpty(),
                major.obj("draw").list("items").firstOrNull()?.str("src").orEmpty())
                .firstOrNull(String::isNotEmpty).orEmpty().https()
            Post(id, Entry(videoId(archive.str("bvid"))
                ?: article.optLong("id").takeIf { it > 0 }?.let { "article:$it" } ?: (if (validDynamicId(id)) "dynamic:$id" else "https://t.bilibili.com/$id"),
                text.ifBlank { "查看动态" }, cover, owner.str("name"), owner.str("mid"), owner.str("pub_time")))
        }
        return Timeline(posts, data.str("offset").takeIf {
            data.optBoolean("has_more") && it.isNotEmpty() && it != offset
        })
    }
}

data class People(val users: List<Entry>, val total: Int)
data class Post(val id: String, val entry: Entry)
data class Timeline(val posts: List<Post>, val next: String?)
