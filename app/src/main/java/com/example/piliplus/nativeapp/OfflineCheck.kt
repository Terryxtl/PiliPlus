package com.example.piliplus.nativeapp

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.extractor.*
import androidx.media3.extractor.mp4.Mp4Extractor
import java.io.File
import java.io.RandomAccessFile

// Parse the local container and samples before publishing it to LocalPlayer.
// This is not a hardware decoder test.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun verifyOfflineVideo(file: File, cancelled: () -> Boolean) {
    var videoSample = false
    val extractor = Mp4Extractor(androidx.media3.extractor.text.DefaultSubtitleParserFactory())
    try {
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int) = object : TrackOutput by DiscardingTrackOutput() {
                override fun format(format: Format) {
                    check(format.drmInitData == null && format.cryptoType == C.CRYPTO_TYPE_NONE)
                }
                override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int,
                                            cryptoData: TrackOutput.CryptoData?) {
                    check(cryptoData == null && flags and C.BUFFER_FLAG_ENCRYPTED == 0)
                    if (type == C.TRACK_TYPE_VIDEO && size > 0) videoSample = true
                }
            }
            override fun endTracks() = Unit
            override fun seekMap(seekMap: SeekMap) = Unit
        })
        RandomAccessFile(file, "r").use { data ->
            fun input() = DefaultExtractorInput(data::read, data.filePointer, data.length())
            var stream = input()
            check(extractor.sniff(stream))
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
            check(videoSample && extractor.durationUs > 0 && !cancelled())
        }
    } catch (_: Exception) {
        throw OfflineError("媒体受保护、损坏或不是支持的 MP4")
    } finally {
        extractor.release()
    }
}
