@file:Suppress("DEPRECATION")
package com.example.piliplus.nativeapp

import android.graphics.*
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import coil.ImageLoader
import coil.decode.DecodeResult
import coil.decode.Decoder
import coil.fetch.SourceResult
import coil.request.ImageRequest
import coil.request.Options
import okio.ByteString.Companion.encodeUtf8
import java.nio.ByteBuffer

// Keep the app's image transport, cache and cancellation. Sniff bytes instead of trusting extensions.
internal object WhisperMotion : Decoder.Factory {
    override fun create(result: SourceResult, options: Options, imageLoader: ImageLoader): Decoder? {
        val src = result.source.source()
        val gif = src.rangeEquals(0, "GIF89a".encodeUtf8()) || src.rangeEquals(0, "GIF87a".encodeUtf8())
        val webp = Build.VERSION.SDK_INT >= 28 && src.rangeEquals(0, "RIFF".encodeUtf8()) &&
            src.rangeEquals(8, "WEBPVP8X".encodeUtf8()) && src.request(21) && src.buffer[20].toInt() and 2 != 0
        if (!gif && !webp) return null
        return object : Decoder {
            override suspend fun decode(): DecodeResult {
                val bytes = src.inputStream().readNBytesCompat(WHISPER_IMAGE_LIMIT + 1)
                require(bytes.size <= WHISPER_IMAGE_LIMIT)
                val drawable = if (Build.VERSION.SDK_INT >= 28) modern(bytes)
                else {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    require(bounds.outWidth in 1..2048 && bounds.outHeight in 1..2048)
                    LegacyGif(requireNotNull(Movie.decodeByteArray(bytes, 0, bytes.size)))
                }
                return DecodeResult(drawable, false)
            }
        }
    }

    @RequiresApi(28)
    private fun modern(bytes: ByteArray): Drawable =
        ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            val edge = maxOf(info.size.width, info.size.height)
            require(edge <= 16384)
            if (edge > 1600) decoder.setTargetSampleSize((edge + 1599) / 1600)
        }
}

// DrawablePainter starts/stops Animatable with composition. API 24–27 Movie needs a software surface.
private class LegacyGif(private val movie: Movie) : Drawable(), Animatable {
    private val frame = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888)
    private val surface = Canvas(frame)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val tick = Runnable { invalidateSelf() }
    private var started = 0L
    private var playing = false
    override fun getIntrinsicHeight() = movie.height()
    override fun getIntrinsicWidth() = movie.width()
    @Deprecated("Drawable opacity is deprecated on API 29")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
    override fun start() { started = SystemClock.uptimeMillis(); playing = true; invalidateSelf() }
    override fun isRunning() = playing
    override fun stop() { playing = false; unscheduleSelf(tick) }
    override fun draw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val duration = movie.duration()
        if (duration > 0) movie.setTime(((now - started) % duration).toInt())
        frame.eraseColor(Color.TRANSPARENT)
        movie.draw(surface, 0f, 0f)
        canvas.drawBitmap(frame, null, bounds, paint)
        if (playing && duration > 0) scheduleSelf(tick, now + 33)
    }
}

@Composable
internal fun whisperMedia(url: String): ImageRequest {
    val app = LocalApp.current
    return remember(app, url) { ImageRequest.Builder(app).data(url.whisperCdn()).decoderFactory(WhisperMotion).build() }
}
