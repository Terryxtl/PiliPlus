package com.example.piliplus.nativeapp

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import okhttp3.*
import okio.ByteString
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

internal interface LiveSocketProvider {
    val liveSockets: WebSocket.Factory
}

private val defaultSockets by lazy {
    OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).cookieJar(CookieJar.NO_COOKIES).build()
}

private class LiveDenied : IOException()
private class LiveDisconnected : IOException()

internal fun Throwable.liveTransportLoss(): Boolean = when (this) {
    is java.net.SocketException, is java.net.SocketTimeoutException,
    is java.net.UnknownHostException, is java.io.EOFException -> true
    else -> false
}

/** Only retry transport loss. A refused ticket or policy close is terminal until the user refreshes. */
internal suspend fun streamLive(
    room: Long, ticket: suspend () -> LiveTicket, sockets: WebSocket.Factory = defaultSockets,
    status: suspend (String) -> Unit, receive: suspend (List<LiveEvent>) -> Unit
) {
    var attempt = 0
    var server = 0
    while (currentCoroutineContext().isActive) {
        try {
            val info = try {
                ticket()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e.liveTransportLoss()) throw LiveDisconnected()
                status(e.readable())
                return
            }
            openLive(room, info, server, sockets) { events ->
                if (events.any { it is LiveEvent.Auth }) status("实时弹幕已连接")
                if (events.any { it is LiveEvent.Heartbeat }) attempt = 0
                receive(events)
            }
            return
        } catch (e: CancellationException) {
            throw e
        } catch (e: LiveDisconnected) {
            if (attempt >= 5) break
            status("弹幕连接中断，正在重连（${attempt + 1}/5）")
            server++
            delay(1000L shl attempt++)
        } catch (e: LiveDenied) {
            status("服务拒绝了弹幕连接")
            return
        } catch (e: Exception) {
            break
        }
    }
    status("实时弹幕连接失败")
}

private suspend fun openLive(
    room: Long, info: LiveTicket, attempt: Int, factory: WebSocket.Factory, emit: suspend (List<LiveEvent>) -> Unit
) = coroutineScope {
    val frames = Channel<ByteString>(16)
    val request = Request.Builder().url(info.servers[attempt % info.servers.size])
        .header("Origin", "https://live.bilibili.com").header("User-Agent", AGENT).build()
    val socket = factory.newWebSocket(request, object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (!info.valid()) { frames.close(LiveDenied()); return }
            if (!webSocket.send(info.auth(room))) frames.close(LiveDisconnected())
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (bytes.size > MAX_LIVE_FRAME) frames.close(IOException())
            else if (frames.trySend(bytes).isFailure) frames.close(LiveDisconnected())
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            frames.close(if (code == 1008 || code >= 4000) LiveDenied() else LiveDisconnected())
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            onClosing(webSocket, code, reason)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            frames.close(if ((response != null && response.code < 500) || t is javax.net.ssl.SSLException)
                LiveDenied() else LiveDisconnected())
        }
    })
    try {
        val first = withTimeoutOrNull(12_000) { frames.receive() } ?: throw LiveDisconnected()
        val greeting = decodeLive(first.toByteArray(), room)
        if ((greeting.firstOrNull() as? LiveEvent.Auth)?.accepted != true ||
            greeting.any { it is LiveEvent.Auth && !it.accepted }) throw LiveDenied()
        emit(greeting)
        if (LiveEvent.Ended in greeting) return@coroutineScope
        val answered = AtomicBoolean(true)
        val heartbeat = launch {
            var seq = 1
            while (isActive) {
                delay(30_000)
                if (!info.valid()) { frames.close(LiveDenied()); break }
                if (!answered.getAndSet(false) || !socket.send(livePacket(2, seq = seq++))) {
                    frames.close(LiveDisconnected())
                    break
                }
            }
        }
        try {
            while (isActive) {
                val events = decodeLive(frames.receive().toByteArray(), room)
                if (events.any { it is LiveEvent.Auth && !it.accepted }) throw LiveDenied()
                if (events.any { it is LiveEvent.Heartbeat }) answered.set(true)
                if (events.isNotEmpty()) emit(events)
                if (LiveEvent.Ended in events) break
            }
        } finally {
            heartbeat.cancel()
        }
    } finally {
        frames.cancel()
        socket.cancel()
    }
}
