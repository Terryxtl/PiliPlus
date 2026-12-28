package com.example.piliplus.nativeapp

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun AccountApi.hdChallenge(): Challenge {
    val root = hdRequest()
    if (root.getInt("code") != 0) throw AccountFailure("无法申请 HD 二维码，请重试")
    val data = root.getJSONObject("data")
    val key = data.str("auth_code")
    val url = data.str("url").toHttpUrlOrNull()
    if (!key.matches(Regex("[A-Za-z0-9_-]{16,128}")) || url == null || !url.isHttps || url.port != 443 ||
        url.host != "passport.bilibili.com" || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.encodedPath != "/x/passport-tv-login/h5/qrcode/auth" || url.fragment != null ||
        url.querySize != 1 || url.queryParameterValues("auth_code") != listOf(key))
        throw AccountFailure("HD 登录二维码来源不匹配")
    return Challenge(url.toString(), key)
}

internal fun AccountApi.hdPoll(challenge: Challenge): Scan {
    val root = hdRequest(challenge.key)
    return when (root.getInt("code")) {
        86039, 86101 -> Scan.Waiting
        86090 -> Scan.Confirm
        86038 -> Scan.Timeout
        0 -> Scan.Approved(passportSession(root.getJSONObject("data")))
        else -> throw AccountFailure("HD 登录未获确认，请刷新二维码")
    }
}
