package com.example.piliplus.nativeapp

import android.os.SystemClock
import android.util.Base64
import kotlinx.coroutines.*
import okhttp3.Call
import org.json.JSONObject
import java.security.KeyFactory
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Cipher

internal enum class PassportRoute(val path: String) {
    KEY("/x/passport-login/web/key"),
    PASSWORD("/x/passport-login/oauth2/login"),
    SEND("/x/passport-login/sms/send"),
    SMS("/x/passport-login/login/sms")
}

internal class MissingRegistration : AccountFailure("需要重新获取安全验证信息")

// No server messages, challenge URLs or response bodies in UI errors.
internal fun checkPassportResponse(root: JSONObject) {
    val code = root.getInt("code")
    val data = root.obj("data")
    verificationRequired(code, data)?.let { throw it }
    if (code == -105 && data.str("url").isBlank() && data.str("recaptcha_url").isBlank())
        throw MissingRegistration()
    if (code in setOf(-105, -352, -403, -412, 86206, 86090) ||
        (data.has("status") && data.optInt("status", -1) != 0) || data.str("recaptcha_url").isNotBlank() || data.str("url").isNotBlank())
        throw AccountFailure("需要安全验证。请本人在哔哩哔哩官方客户端完成验证后重试，或改用扫码登录。")
    if (code != 0) throw AccountFailure("登录请求未完成（$code），请检查输入或改用扫码登录")
}

private fun sessionFrom(fields: List<Pair<String, String>>, access: String = "", expires: Long = 0, refresh: String = ""): Session {
    val accepted = setOf("DedeUserID", "DedeUserID__ckMd5", "SESSDATA", "bili_jct")
    val kept = fields.filter { it.first in accepted }
    val map = kept.toMap()
    if (map.size == kept.size) {
        val mid = map["DedeUserID"]?.positiveId()
        if (mid != null) try {
            return Session(mid, map["SESSDATA"].orEmpty(), map["bili_jct"].orEmpty(),
                map["DedeUserID__ckMd5"].orEmpty(), access, expires, refresh)
        } catch (_: IllegalArgumentException) { /* reject malformed values without echoing them */ }
    }
    throw AccountFailure("会话无效，请检查 SESSDATA、bili_jct 和 DedeUserID 是否完整且唯一")
}

internal fun importedSession(input: String): Session {
    if (input.length !in 1..16384 || input.any { it.code !in 32..126 })
        throw AccountFailure("请粘贴单行 Cookie")
    return sessionFrom(input.trim().removeSuffix(";").split(';').map { field ->
        val item = field.trim()
        if (item.indexOf('=') < 1) throw AccountFailure("Cookie 格式错误")
        item.substringBefore('=') to item.substringAfter('=')
    })
}

internal fun passportSession(data: JSONObject): Session {
    val token = data.optJSONObject("token_info") ?: data
    val ttl = token.optLong("expires_in").coerceIn(0L, 365L * 86400)
    val session = sessionFrom(data.obj("cookie_info").list("cookies").map { it.str("name") to it.str("value") },
        token.str("access_token"), System.currentTimeMillis() / 1000 + ttl, token.str("refresh_token"))
    if (session.mid != token.optLong("mid") || !session.canUseApp())
        throw AccountFailure("登录授权不完整或账号不匹配")
    return session
}

private fun AccountApi.authorize(route: PassportRoute, fields: Map<String, Any>): JSONObject {
    val params = mapOf("platform" to "android", "mobi_app" to "android_hd", "build" to "2001100",
        "c_locale" to "zh_CN", "s_locale" to "zh_CN", "channel" to "master", "disable_rcmd" to "0")
    return passport(route, shopSignedQuery(params + fields, System.currentTimeMillis() / 1000))
}

// Use the server's one-time salt and public key. No plaintext fallback or invented device identifiers.
private fun AccountApi.login(route: PassportRoute, fields: Map<String, Any>, password: String? = null): Session {
    val data = passport(PassportRoute.KEY)
    val pem = data.getString("key").replace("-----BEGIN PUBLIC KEY-----", "")
        .replace("-----END PUBLIC KEY-----", "")
    val key = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.decode(pem, Base64.DEFAULT)))
    fun encrypted(bytes: ByteArray): String = try {
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        Base64.encodeToString(cipher.doFinal(bytes), Base64.NO_WRAP)
    } finally { bytes.fill(0) }
    val form = fields.toMutableMap()
    form["dt"] = encrypted(ByteArray(16).also { SecureRandom().nextBytes(it) })
    if (password != null) {
        val salt = data.getString("hash")
        if (salt.isBlank()) throw AccountFailure("未取得登录参数")
        form["password"] = encrypted((salt + password).toByteArray())
    }
    return passportSession(authorize(route, form))
}

internal fun AccountApi.passwordLogin(name: String, password: String, proof: CaptchaProof? = null): Session {
    if (name.isBlank() || name.length > 128 || password.isBlank() || password.length > 128)
        throw AccountFailure("请输入账号和密码")
    return login(PassportRoute.PASSWORD, mapOf("username" to name.trim(), "permission" to "ALL") + proof.fields(), password)
}

internal class SmsTicket(val prefix: String, val phone: String, val key: String, val sent: Long) {
    fun remaining(now: Long) = ((60000L - (now - sent) + 999) / 1000).coerceIn(0, 60).toInt()
}

internal fun AccountApi.requestSms(prefix: String, phone: String, proof: CaptchaProof? = null): SmsTicket {
    if (!prefix.matches(Regex("[1-9][0-9]{0,3}")) || !phone.matches(Regex("[0-9]{5,14}")) ||
        prefix.length + phone.length > 15 || (prefix == "86" && !phone.matches(Regex("1[0-9]{10}"))))
        throw AccountFailure("请检查区号和手机号")
    val data = authorize(PassportRoute.SEND, mapOf("cid" to prefix, "tel" to phone) + proof.fields())
    val key = data.str("captcha_key")
    if (key.isBlank()) throw AccountFailure("验证码未发送，请稍后重试")
    return SmsTicket(prefix, phone, key, SystemClock.elapsedRealtime())
}

internal fun AccountApi.smsLogin(ticket: SmsTicket?, prefix: String, phone: String, code: String,
                                now: Long = SystemClock.elapsedRealtime()): Session {
    if (ticket == null || ticket.prefix != prefix || ticket.phone != phone)
        throw AccountFailure("请先为此手机号获取验证码")
    if (now - ticket.sent !in 0L until 300000L) throw AccountFailure("验证码已过期，请重新获取")
    if (!code.matches(Regex("[0-9]{4,8}"))) throw AccountFailure("请检查短信验证码")
    return login(PassportRoute.SMS, mapOf("captcha_key" to ticket.key, "code" to code,
        "cid" to prefix, "tel" to phone))
}

// Track every call in a multi-step request, including the final nav check.
internal suspend fun <T> cancellableCalls(block: ((Call) -> Unit) -> T): T = withContext(Dispatchers.IO) {
    suspendCancellableCoroutine { continuation ->
        val pending = AtomicReference<Call>()
        continuation.invokeOnCancellation { pending.get()?.cancel() }
        continuation.resumeWith(runCatching {
            block { call ->
                pending.set(call)
                if (!continuation.isActive) call.cancel()
            }
        })
    }
}
