package com.example.piliplus.nativeapp

import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request

internal data class GuestNetwork(val http2: Boolean = true, val retries: Int = 0, val delayMs: Int = 500,
                                 val proxy: java.net.Proxy? = null) {
    companion object {
        fun from(values: Map<String, *>) = GuestNetwork(
            AppSettings.http2.read(values), AppSettings.retry.read(values), AppSettings.interval.read(values),
            (values[GUEST_PROXY] as? String)?.let(::guestProxy))
    }
}

// This policy is limited to the public read-only transport. Never retry an HTTP status,
// API rejection, certificate failure, login, signed-in operation, write, or media download.
internal fun <T> GuestNetwork.read(
    cancelled: () -> Boolean,
    pause: (Long) -> Unit = Thread::sleep,
    fetch: () -> T,
): T {
    var attempt = 0
    while (true) {
        if (cancelled()) throw InterruptedIOException("请求已取消")
        try {
            return fetch()
        } catch (e: IOException) {
            if (attempt >= retries || cancelled() ||
                (e !is ConnectException && e !is UnknownHostException && e !is SocketTimeoutException)) throw e
            var remaining = delayMs.toLong() * ++attempt
            while (remaining > 0 && !cancelled()) {
                val part = minOf(remaining, 50L)
                try {
                    pause(part)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException("请求已取消")
                }
                remaining -= part
            }
        }
    }
}

private val standardGuestClient by lazy {
    OkHttpClient.Builder().followRedirects(false).callTimeout(18, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false).build()
}
private val http1GuestClient by lazy {
    standardGuestClient.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).build()
}

internal class PublicGet(private val settings: () -> GuestNetwork = { GuestNetwork() }) : (String) -> ByteArray {
    override fun invoke(url: String) = request(url)
    fun request(url: String, started: (Call) -> Unit = {}): ByteArray {
        val policy = settings()
        val base = if (policy.http2) standardGuestClient else http1GuestClient
        val client = policy.proxy?.let { base.newBuilder().proxy(it).build() } ?: base
        val request = Request.Builder().url(url).header("Referer", REFERER).header("User-Agent", AGENT).build()
        var current: Call? = null
        return policy.read(cancelled = { current?.isCanceled() == true || Thread.currentThread().isInterrupted }) {
            val call = client.newCall(request)
            current = call
            started(call)
            call.execute().use {
                if (!it.isSuccessful) throw IOException("服务返回 HTTP ${it.code}")
                it.body?.bytes() ?: throw IOException("响应为空")
            }
        }
    }
}
