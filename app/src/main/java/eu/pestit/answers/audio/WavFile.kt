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

    private const val WAVE_FORMAT_PCM = 1
    private const val WAVE_FORMAT_EXTENSIBLE = 0xFFFE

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
        buf.int // RIFF chunk size
        val wave = readFourCc(buf)
        if (wave != "WAVE") throw IOException("Not a WAVE file: $wave")

        var audioFormat = -1
        var numChannels = 0
        var sampleRate = 0
        var bitsPerSample = 0
        var samples: ShortArray? = null

        while (buf.remaining() >= 8) {
            val chunkId = readFourCc(buf)
            val rawChunkSize = buf.int.toLong() and 0xFFFF_FFFFL
            if (rawChunkSize > buf.remaining()) {
                throw IOException("Truncated WAV chunk '$chunkId' (size=$rawChunkSize, remaining=${buf.remaining()})")
            }
            val chunkSize = rawChunkSize.toInt()
            when (chunkId) {
                "fmt " -> {
                    if (chunkSize < 16) throw IOException("Invalid fmt chunk size: $chunkSize")
                    audioFormat = buf.short.toInt() and 0xFFFF
                    numChannels = buf.short.toInt() and 0xFFFF
                    sampleRate = buf.int
                    buf.int // byteRate
                    buf.short // blockAlign
                    bitsPerSample = buf.short.toInt() and 0xFFFF
                    val extraBytes = chunkSize - 16
                    if (audioFormat == WAVE_FORMAT_EXTENSIBLE && extraBytes >= 24) {
                        buf.short // cbSize
                        buf.short // validBitsPerSample
                        buf.int // channelMask
                        val subFormatCode = buf.short.toInt() and 0xFFFF
                        audioFormat = subFormatCode
                        buf.position(buf.position() + (extraBytes - 10))
                    } else if (extraBytes > 0) {
                        buf.position(buf.position() + extraBytes)
                    }
                }
                "data" -> {
                    val shortCount = chunkSize / 2
                    val slice = buf.slice().order(ByteOrder.LITTLE_ENDIAN)
                    slice.limit(shortCount * 2)
                    val decoded = ShortArray(shortCount)
                    slice.asShortBuffer().get(decoded)
                    samples = decoded
                    buf.position(buf.position() + chunkSize)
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

        if (audioFormat != WAVE_FORMAT_PCM || bitsPerSample != 16 || numChannels !in 1..2 || sampleRate <= 0) {
            throw IOException(
                "Unsupported WAV format: format=$audioFormat, bits=$bitsPerSample, ch=$numChannels, sr=$sampleRate"
            )
        }
        val decodedSamples = samples ?: throw IOException("Missing data chunk in WAV file")
        return WavPcmData(
            sampleRate = sampleRate,
            numChannels = numChannels,
            samples = decodedSamples
        )
    }

    private fun readFourCc(buf: ByteBuffer): String {
        val chars = ByteArray(4)
        buf.get(chars)
        return String(chars, Charsets.US_ASCII)
    }
}
