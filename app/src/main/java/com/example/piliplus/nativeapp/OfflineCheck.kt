package com.example.piliplus.nativeapp

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.extractor.*
import androidx.media3.extractor.mp4.*
import java.io.File
import java.io.RandomAccessFile

// Parse the local container and samples before publishing it to LocalPlayer.
// This is not a hardware decoder test.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun verifyOfflineMedia(file: File, audio: Boolean, mime: String? = null, cancelled: () -> Boolean) {
    var sample = false
    val required = if (audio) C.TRACK_TYPE_AUDIO else C.TRACK_TYPE_VIDEO
    val parser = androidx.media3.extractor.text.DefaultSubtitleParserFactory()
    val flat = Mp4Extractor(parser)
    var extractor: Extractor = flat
    try {
        val output = object : ExtractorOutput {
            override fun track(id: Int, type: Int) = object : TrackOutput by DiscardingTrackOutput() {
                override fun format(format: Format) {
                    if (type == required && mime != null)
                        check(format.sampleMimeType == mime || mime == "audio/eac3" && format.sampleMimeType == "audio/eac3-joc")
                    check(format.drmInitData == null && format.cryptoType == C.CRYPTO_TYPE_NONE)
                }
                override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int,
                                            cryptoData: TrackOutput.CryptoData?) {
                    check(cryptoData == null && flags and C.BUFFER_FLAG_ENCRYPTED == 0)
                    if (type == required && size > 0) sample = true
                }
            }
            override fun endTracks() = Unit
            override fun seekMap(seekMap: SeekMap) = Unit
        }
        RandomAccessFile(file, "r").use { data ->
            fun input() = DefaultExtractorInput(data::read, data.filePointer, data.length())
            var stream = input()
            if (!flat.sniff(stream)) {
                flat.release()
                extractor = FragmentedMp4Extractor(parser)
                stream.resetPeekPosition()
                check(extractor.sniff(stream))
            }
            extractor.init(output)
            stream.resetPeekPosition()
            val seek = PositionHolder()
            while (!cancelled()) {
                when (extractor.read(stream, seek)) {
                    Extractor.RESULT_END_OF_INPUT -> break
                    Extractor.RESULT_SEEK -> {
                        check(seek.position in 0..data.length())
                        data.seek(seek.position)
                        stream = input()
                    }
                }
            }
            check(sample && (extractor !== flat || flat.durationUs > 0) && !cancelled())
        }
    } catch (_: Exception) {
        throw OfflineError("媒体受保护、损坏或不是支持的 MP4")
    } finally {
        extractor.release()
    }
}
