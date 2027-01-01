package ru.kwantix.home

import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.CryptoConfig
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.DecoderOutputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DecoderAudioRenderer

/**
 * Программный аудио-рендерер для MPEG-1/2 Audio Layer II (MP2).
 *
 * Многие IPTV-потоки (например, Flussonic) содержат звук в формате MP2,
 * который есть не во всех прошивках Android TV. Рендерер декодирует такой
 * звук собственным декодером [Mp2FrameDecoder] и отдаёт PCM в общий AudioSink.
 */
@UnstableApi
class Mp2AudioRenderer(
    eventHandler: Handler?,
    eventListener: AudioRendererEventListener?,
    audioSink: AudioSink
) : DecoderAudioRenderer<Mp2AudioRenderer.Mp2Decoder>(eventHandler, eventListener, audioSink) {

    override fun supportsFormatInternal(format: Format): Int {
        if (format.sampleMimeType != MimeTypes.AUDIO_MPEG_L2) {
            return C.FORMAT_UNSUPPORTED_TYPE
        }
        val pcm = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setChannelCount(2)
            .setSampleRate(if (format.sampleRate > 0) format.sampleRate else 48_000)
            .build()
        return if (sinkSupportsFormat(pcm)) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_SUBTYPE
    }

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?): Mp2Decoder {
        val rate = if (format.sampleRate > 0) format.sampleRate else 48_000
        return Mp2Decoder(rate)
    }

    override fun getOutputFormat(decoder: Mp2Decoder): Format = decoder.outputFormat

    override fun getName(): String = "Mp2AudioRenderer"

    @UnstableApi
    class Mp2Decoder(inputSampleRate: Int) : SimpleDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, DecoderException>(
        inputBuffers(),
        outputBuffers()
    ), DecoderOutputBuffer.Owner<SimpleDecoderOutputBuffer> {
        companion object {
            private const val PCM_BYTES = Mp2FrameDecoder.PCM_SHORTS_PER_FRAME * 2

            @Suppress("UNCHECKED_CAST")
            private fun inputBuffers(): Array<DecoderInputBuffer> =
                arrayOfNulls<DecoderInputBuffer>(4) as Array<DecoderInputBuffer>

            @Suppress("UNCHECKED_CAST")
            private fun outputBuffers(): Array<SimpleDecoderOutputBuffer> =
                arrayOfNulls<SimpleDecoderOutputBuffer>(4) as Array<SimpleDecoderOutputBuffer>
        }

        val outputFormat: Format = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setChannelCount(2)
            .setSampleRate(inputSampleRate)
            .build()

        private val frameDecoder = Mp2FrameDecoder()
        private val pcm = ShortArray(Mp2FrameDecoder.PCM_SHORTS_PER_FRAME)
        private var frameBytes = ByteArray(4096)

        override fun getName(): String = "Mp2Decoder"

        override fun createInputBuffer(): DecoderInputBuffer =
            DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)

        override fun createOutputBuffer(): SimpleDecoderOutputBuffer = SimpleDecoderOutputBuffer(this)

        override fun releaseOutputBuffer(outputBuffer: SimpleDecoderOutputBuffer) {
            super.releaseOutputBuffer(outputBuffer)
        }

        override fun createUnexpectedDecodeException(error: Throwable): DecoderException =
            DecoderException("Ошибка декодера MP2", error)

        override fun decode(
            inputBuffer: DecoderInputBuffer,
            outputBuffer: SimpleDecoderOutputBuffer,
            reset: Boolean
        ): DecoderException? {
            if (reset) frameDecoder.reset()
            val data = inputBuffer.data ?: return DecoderException("Пустой буфер MP2")
            val size = data.remaining()
            if (size > frameBytes.size) frameBytes = ByteArray(size)
            if (size > 0) data.get(frameBytes, 0, size)

            var valid = false
            if (size >= 4) {
                valid = frameDecoder.decodeFrame(frameBytes, 0, size, pcm) > 0
            }
            if (!valid) pcm.fill(0)

            val out = outputBuffer.init(inputBuffer.timeUs, PCM_BYTES)
            out.asShortBuffer().put(pcm, 0, Mp2FrameDecoder.PCM_SHORTS_PER_FRAME)
            return null
        }
    }
}
