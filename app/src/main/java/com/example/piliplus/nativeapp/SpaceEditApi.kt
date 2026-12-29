package com.example.piliplus.nativeapp

import org.json.JSONObject

import okhttp3.FormBody
import okhttp3.MultipartBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

/** The signed-in account's own profile. [sex] is the web text ("男" / "女" / "保密"), [birthday] "yyyy-MM-dd". */
data class MyAccount(
    val mid: Long, val name: String, val sign: String = "", val birthday: String = "", val sex: String = "",
    val userId: String = "", val nickFree: Boolean = false, val coins: Double? = null, val face: String = "",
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
        data.str("userid").trim(), data.optBoolean("nick_free") || data.optInt("nick_free") == 1,
        data.str("coins").toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 },
        data.str("face").whisperCdn().orEmpty())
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

internal fun MyAccount.coinIssue(field: SpaceField) =
    if (field == SpaceField.NAME && !nickFree && coins != null && coins < 6) "硬币不足" else null

internal fun MyAccount.updated(field: SpaceField, raw: String) = when (field) {
    SpaceField.NAME -> copy(name = raw.trim(), nickFree = false, coins = if (nickFree) coins else coins?.minus(6))
    SpaceField.SEX -> copy(sex = raw.trim())
    SpaceField.BIRTHDAY -> copy(birthday = raw.trim())
}

internal fun AccountApi.updateProfileField(session: Session, account: MyAccount, field: SpaceField, raw: String) {
    require(account.mid == session.mid)
    if (!session.canUseApp()) throw AccountFailure("需要有效的客户端登录")
    val value = raw.trim()
    (field.issue(value, field.value(account)) ?: account.coinIssue(field))?.let { throw AccountFailure(it) }
    if (field == SpaceField.NAME) {
        // Recheck before a potentially billable operation. A changed quote needs fresh consent.
        val latest = myAccount(session)
        if (latest.name != account.name || latest.nickFree != account.nickFree)
            throw AccountFailure("昵称或免费改名资格已变更，请重新打开资料")
        latest.coinIssue(field)?.let { throw AccountFailure(it) }
    }
    val (key, datum) = when (field) {
        SpaceField.NAME -> "uname" to value
        SpaceField.BIRTHDAY -> "birthday" to value
        SpaceField.SEX -> "sex" to listOf("保密", "男", "女").indexOf(value).toString()
    }
    val fields = memberSignedFields(mapOf("access_key" to session.accessKey, "build" to "2001100",
        "c_locale" to "zh_CN", "channel" to "master", "mobi_app" to "android_hd", "platform" to "android",
        "s_locale" to "zh_CN", "statistics" to """{"appId":5,"platform":3,"version":"2.0.1","abtest":""}""",
        key to datum), System.currentTimeMillis() / 1000, true)
    memberWrite(session, key, FormBody.Builder().apply {
        fields.forEach { (name, text) -> add(name, text.toString()) }
    }.build())
}

internal fun AccountApi.updateAvatar(session: Session, jpeg: ByteArray) {
    require(jpeg.size in 1..2_097_152)
    memberWrite(session, "face", MultipartBody.Builder().setType(MultipartBody.FORM)
        .addFormDataPart("dopost", "save").addFormDataPart("DisplayRank", "10000")
        .addFormDataPart("face", "avatar.jpg", jpeg.toRequestBody("image/jpeg".toMediaType())).build())
}
