package com.example.piliplus.nativeapp

import java.net.URI
import java.net.URLDecoder
import java.math.BigDecimal

// The legacy #part@milliseconds suffix is a history record, subject to resume/privacy settings.
// Explicit seeks from a link (including zero) are independent of those settings.
internal const val MAX_POSITION = 604800000L

private val positiveDigits = Regex("[1-9][0-9]{0,18}")
internal fun String.positiveId() = takeIf(positiveDigits::matches)?.toLongOrNull()

internal fun URI.parameter(name: String): String? = rawQuery.orEmpty().split('&').firstNotNullOfOrNull {
    val pair = it.split('=', limit = 2)
    if (pair[0] == name && pair.size == 2) runCatching { URLDecoder.decode(pair[1], "UTF-8") }.getOrNull() else null
}

private fun URI.progress(): Long? {
    val start = parameter("start_progress")
    val dm = parameter("dm_progress")
    val t = parameter("t")
    return when {
        start != null -> start.toLongOrNull()
        dm != null -> dm.toLongOrNull()?.takeIf { it >= 0 }?.let { (it - 3000).coerceAtLeast(0) }
        t != null && t.matches(Regex("[0-9]{1,6}(?:\\.[0-9]{1,12})?")) -> BigDecimal(t).movePointRight(3).toLong()
        else -> null
    }?.takeIf { it in 0..MAX_POSITION }
}

internal fun String.withLinkOptions(uri: URI): String {
    val options = buildList {
        if (startsWith("BV") || startsWith("ep:") || startsWith("ss:") || isCourseRoute()) {
            uri.progress()?.let { add("seek=$it") }
            if (startsWith("BV")) uri.parameter("cid")?.positiveId()?.let { add("cid=$it") }
        }
        if (startsWith("BV") || startsWith("article:") || startsWith("dynamic:")) {
            uri.parameter("comment_root_id")?.positiveId()?.let { root ->
                add("root=$root")
                uri.parameter("comment_secondary_id")?.positiveId()?.let { add("reply=$it") }
            }
        }
    }
    return if (options.isEmpty()) this else this + "?" + options.joinToString("&")
}

internal fun String.option(key: String): Long? = substringAfter('?', "").split('&')
    .firstOrNull { it.startsWith("$key=") }?.substringAfter('=')?.toLongOrNull()

private val webVideo = Regex("""/(?:h5/|mobile/|v/)?video/([^/]+)/?""")
private val appVideo = Regex("""/([^/]+)/?""")
private val av = Regex("""(?i)av([1-9][0-9]{0,15})""")

internal fun externalVideoId(token: String): String? {
    val aid = av.matchEntire(token)?.groupValues?.get(1)?.toLongOrNull()
    if (aid != null) return dynamicAvToBv(aid)
    return token.takeIf { bvToAv(it)?.let(::dynamicAvToBv) == it }
}

fun videoRoute(input: String): String? {
    if (input.length > 4096) return null
    if (!input.contains("://")) return externalVideoId(input)
    val uri = runCatching { URI(input) }.getOrNull() ?: return null
    if (uri.rawUserInfo != null || uri.port != -1) return null
    val scheme = uri.scheme?.lowercase()
    val host = uri.host?.lowercase()
    val app = scheme == "bilibili" && host == "video"
    val pattern = when {
        app -> appVideo
        scheme in setOf("https", "http") && host in setOf("www.bilibili.com","m.bilibili.com","bilibili.com") -> webVideo
        else -> return null
    }
    val token = pattern.matchEntire(uri.rawPath.orEmpty())?.groupValues?.get(1) ?: return null
    val id = externalVideoId(if (app && token.positiveId() != null) "av$token" else token) ?: return null
    val index = uri.parameter("p")?.toIntOrNull()?.takeIf { it > 0 }?.minus(1)
        ?: if (app) uri.parameter("page")?.toIntOrNull()?.takeIf { it > 0 } else null
    return (if (index == null) id else "$id#$index").withLinkOptions(uri)
}
