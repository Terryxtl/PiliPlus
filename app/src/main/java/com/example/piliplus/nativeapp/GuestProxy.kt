package com.example.piliplus.nativeapp

import java.net.InetSocketAddress
import java.net.Proxy

// Local only, deliberately absent from the backup field registry.
internal const val GUEST_PROXY = "publicGetProxy"

internal fun guestProxy(input: String): Proxy? {
    if (input.length !in 3..259 || input.count { it == ':' } != 1) return null
    val host = input.substringBefore(':')
    val rawPort = input.substringAfter(':')
    if (host.length !in 1..253 || rawPort.length !in 1..5 || rawPort.any { it !in '0'..'9' }) return null
    val port = rawPort.toInt().takeIf { it in 1..65535 } ?: return null
    if (host.split('.').any { !it.matches(Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?")) }) return null
    if (host.all { it == '.' || it.isDigit() }) {
        val parts = host.split('.')
        if (parts.size != 4 || parts.any { it.toIntOrNull() !in 0..255 || it.length > 1 && it.startsWith('0') }) return null
    }
    return Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(host, port))
}

internal object GuestProxyField : SettingField<String>(
    SettingsGroup.OTHER, GUEST_PROXY, "设置代理", "",
    "仅对公开读取使用 HTTP 代理。代理可以看到目标主机。登录、账号操作与媒体请求不使用此配置。留空恢复系统代理。"
) {
    override fun valid(value: Any?) = value is String && (value.isEmpty() || guestProxy(value) != null)
}
