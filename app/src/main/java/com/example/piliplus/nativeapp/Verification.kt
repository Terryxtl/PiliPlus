package com.example.piliplus.nativeapp

import android.os.SystemClock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

internal enum class VerificationStep(val path: String) {
    INFO("/x/safecenter/user/info"),
    PRE("/x/safecenter/captcha/pre"),
    SEND("/x/safecenter/common/sms/send"),
    VERIFY("/x/safecenter/login/tel/verify"),
    EXCHANGE("/x/passport-login/oauth2/access_token")
}

private val safeValue = Regex("[A-Za-z0-9_.=+/-]{1,512}")
private val captchaValue = Regex("[A-Za-z0-9_-]{1,256}")
private fun invalid(): Nothing = throw AccountFailure("验证信息不完整，请重新登录")

// Only the challenge pair goes to the widget. The registration token stays in native memory.
internal class Registration(val gt: String, val challenge: String, val token: String) :
    AccountFailure("请完成安全验证") {
    init {
        if (!gt.matches(captchaValue) || !challenge.matches(captchaValue) || !token.matches(safeValue)) invalid()
    }

    fun proof(result: JSONObject): CaptchaProof {
        val response = result.str("geetest_challenge")
        val validate = result.str("geetest_validate")
        val sec = result.str("geetest_seccode")
        if (!response.matches(captchaValue) || !validate.matches(safeValue) ||
            !sec.matches(Regex("[a-zA-Z0-9_.=+/|-]{1,512}"))) invalid()
        return CaptchaProof(mapOf("gee_challenge" to response, "gee_validate" to validate,
            "gee_seccode" to sec, "recaptcha_token" to token))
    }
}

internal class CaptchaProof(val params: Map<String, String>)
internal fun CaptchaProof?.fields() = this?.params.orEmpty()

internal class PhoneCheck(val tmp: String, val request: String, val source: String, val referer: String) :
    AccountFailure("请完成绑定手机号验证")

internal fun verificationRequired(code: Int, data: JSONObject): AccountFailure? {
    if (code != 0 && code != -105) return null
    val value = data.str("recaptcha_url").ifBlank { data.str("url") }
    if (value.isBlank() || value.length > 4096) return null
    val url = value.toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.host != "passport.bilibili.com" || url.fragment != null) return null
    fun one(key: String) = url.queryParameterValues(key).singleOrNull()?.takeIf { it.matches(safeValue) } ?: invalid()
    if (code == 0 && data.optInt("status") == 2 && url.encodedPath == "/h5-app/passport/risk/verify") {
        val source = one("source")
        if (source != "risk") invalid()
        return PhoneCheck(one("tmp_token"), one("request_id"), source, url.toString())
    }
    // Never open the returned URL or use it as a callback.
    if (code == -105 || data.str("recaptcha_url").isNotBlank())
        return Registration(one("gee_gt"), one("gee_challenge"), one("recaptcha_token"))
    return null
}

internal class BoundPhone(val check: PhoneCheck, val mid: Long, val masked: String)
internal class BoundSms(val phone: BoundPhone, val key: String, val sent: Long)

internal fun AccountApi.boundPhone(check: PhoneCheck): BoundPhone {
    val info = passportStep(VerificationStep.INFO, mapOf("tmp_code" to check.tmp)).obj("account_info")
    val mid = info.optLong("mid")
    if (mid <= 0 || !info.optBoolean("bind_tel") || !info.optBoolean("tel_verify"))
        throw AccountFailure("未找到已验证的手机号，请在官方客户端处理")
    val masked = info.str("hide_tel").takeIf { '*' in it && it.matches(Regex("[0-9* +_-]{3,32}")) }
    return BoundPhone(check, mid, masked ?: "已绑定的手机")
}

internal fun AccountApi.registration(): Registration {
    val data = passportStep(VerificationStep.PRE, emptyMap())
    return Registration(data.str("gee_gt"), data.str("gee_challenge"), data.str("recaptcha_token"))
}

private fun signedForm(fields: Map<String, Any>) = shopSignedQuery(fields, System.currentTimeMillis() / 1000)

internal fun AccountApi.sendBoundSms(phone: BoundPhone, proof: CaptchaProof): BoundSms {
    val form = mapOf("disable_rcmd" to "0", "sms_type" to "loginTelCheck",
        "tmp_code" to phone.check.tmp) + proof.params
    val key = passportStep(VerificationStep.SEND, signedForm(form), phone.check.referer).str("captcha_key")
    if (!key.matches(safeValue)) invalid()
    return BoundSms(phone, key, SystemClock.elapsedRealtime())
}

internal fun AccountApi.confirmBoundSms(ticket: BoundSms, code: String): Session {
    if (SystemClock.elapsedRealtime() - ticket.sent !in 0L until 300000L)
        throw AccountFailure("验证码已过期，请重新获取")
    if (!code.matches(Regex("[0-9]{4,8}"))) throw AccountFailure("请检查短信验证码")
    val check = ticket.phone.check
    val form = mapOf("type" to "loginTelCheck", "code" to code, "tmp_code" to check.tmp,
        "request_id" to check.request, "source" to check.source, "captcha_key" to ticket.key)
    val grant = passportStep(VerificationStep.VERIFY, signedForm(form), check.referer).str("code")
    if (!grant.matches(safeValue)) invalid()
    val exchange = mapOf("code" to grant, "grant_type" to "authorization_code", "disable_rcmd" to "0",
        "build" to 2001100, "platform" to "android", "mobi_app" to "android_hd", "local_id" to "0")
    val session = passportSession(passportStep(VerificationStep.EXCHANGE, signedForm(exchange)))
    if (session.mid != ticket.phone.mid) invalid()
    return session
}
