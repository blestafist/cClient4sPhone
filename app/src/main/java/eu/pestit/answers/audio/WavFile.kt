package eu.pestit.answers.audio

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class WavPcmData(
    val sampleRate: Int,
    val numChannels: Int,
    val samples: ShortArray
)

object WavFile {

    fun read(file: File): WavPcmData {
        val bytes = file.readBytes()
        return parse(bytes)
    }

    fun parse(bytes: ByteArray): WavPcmData {
        if (bytes.size < 44) {
            throw IOException("WAV file too small (${bytes.size} bytes)")
        }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        val riff = readFourCc(buf)
        if (riff != "RIFF") throw IOException("Not a RIFF file: $riff")
        buf.int // chunk size
        val wave = readFourCc(buf)
        if (wave != "WAVE") throw IOException("Not a WAVE file: $wave")

        var audioFormat = -1
        var numChannels = 0
        var sampleRate = 0
        var bitsPerSample = 0
        var pcmBytes: ByteArray? = null

        while (buf.remaining() >= 8) {
            val chunkId = readFourCc(buf)
            val chunkSize = buf.int
            if (chunkSize < 0 || chunkSize > buf.remaining()) {
                break
            }
            when (chunkId) {
                "fmt " -> {
                    if (chunkSize < 16) throw IOException("Invalid fmt chunk size: $chunkSize")
                    audioFormat = buf.short.toInt() and 0xFFFF
                    numChannels = buf.short.toInt() and 0xFFFF
                    sampleRate = buf.int
                    buf.int // byteRate
                    buf.short // blockAlign
                    bitsPerSample = buf.short.toInt() and 0xFFFF
                    val remainingFmt = chunkSize - 16
                    if (remainingFmt > 0) {
                        buf.position(buf.position() + remainingFmt)
                    }
                }
                "data" -> {
                    val data = ByteArray(chunkSize)
                    buf.get(data)
                    pcmBytes = data
                }
                else -> {
                    buf.position(buf.position() + chunkSize)
                }
            }
            // RIFF chunks are word-aligned (pad byte if odd size)
            if (chunkSize % 2 == 1 && buf.hasRemaining()) {
                buf.get()
            }
        }

        if (audioFormat != 1 || bitsPerSample != 16 || numChannels <= 0 || sampleRate <= 0) {
            throw IOException(
                "Unsupported WAV format: format=$audioFormat, bits=$bitsPerSample, ch=$numChannels, sr=$sampleRate"
            )
        }
        val data = pcmBytes ?: throw IOException("Missing data chunk in WAV file")
        val shortCount = data.size / 2
        val samples = ShortArray(shortCount)
        ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
        return WavPcmData(
            sampleRate = sampleRate,
            numChannels = numChannels,
            samples = samples
        )
    }

    private fun readFourCc(buf: ByteBuffer): String {
        val chars = ByteArray(4)
        buf.get(chars)
        return String(chars, Charsets.US_ASCII)
    }
}
