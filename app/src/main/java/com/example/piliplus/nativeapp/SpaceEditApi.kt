package com.example.piliplus.nativeapp

import org.json.JSONObject

// 账号资料 (upstream member_profile). Upstream reads /x/v2/account/myinfo and writes through the app-only
// /x/member/app/{uname|sign|birthday|sex}/update, both of which need an access_key this app never holds.
// The web account centre reads /x/member/web/account and writes the signature with
// /x/member/web/sign/update (form user_sign, csrf); nickname, sex, birthday and avatar have no web
// endpoint verified here, so those rows link to the official pages instead.

/** The signed-in account's own profile. [sex] is the web text ("男" / "女" / "保密"), [birthday] "yyyy-MM-dd". */
data class MyAccount(
    val mid: Long, val name: String, val sign: String = "", val birthday: String = "", val sex: String = "",
    val userId: String = "", val nickFree: Boolean = false,
)

/** Upstream caps the signature at 70 characters. */
const val SIGN_LIMIT = 70

internal fun parseMyAccount(data: JSONObject): MyAccount {
    val mid = data.optLong("mid")
    require(mid > 0) { "账号资料不完整" }
    val sex = when (val raw = data.str("sex").trim()) {
        "男", "女", "保密" -> raw
        "1" -> "男"
        "2" -> "女"
        else -> if (raw.isEmpty()) "" else "保密"
    }
    return MyAccount(mid, data.str("uname").trim().ifEmpty { "UID $mid" }, data.str("sign").trim(),
        data.str("birthday").trim().takeIf { Regex("""\d{4}-\d{2}-\d{2}""").matches(it) }.orEmpty(), sex,
        data.str("userid").trim(), data.optBoolean("nick_free"))
}

internal fun AccountApi.myAccount(session: Session): MyAccount =
    parseMyAccount(signed("/x/member/web/account", session)).also {
        if (it.mid != session.mid) throw AccountFailure("账号资料与登录用户不符，请重新验证")
    }

/** Writes the account's own signature (at most [SIGN_LIMIT] characters; empty clears it). */
internal fun AccountApi.updateSign(session: Session, sign: String) {
    val text = sign.trim()
    require(text.codePointCount(0, text.length) <= SIGN_LIMIT) { "签名最多 $SIGN_LIMIT 字" }
    signedRoot("/x/member/web/sign/update", session, form = mapOf("user_sign" to text))
}
