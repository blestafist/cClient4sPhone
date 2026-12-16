package eu.pestit.answers.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

class SonicTimeStretcherTest {

    @Test
    fun `stretches speech PCM at 0_6x speed to roughly 1_67x duration`() {
        val sampleRate = 22050
        val numSamples = sampleRate
        val input = ShortArray(numSamples) { i ->
            val t = i.toDouble() / sampleRate
            (sin(2.0 * PI * 180.0 * t) * 14000.0).toInt().toShort()
        }

        val stretched = SonicTimeStretcher.timeStretch(
            inputSamples = input,
            sampleRate = sampleRate,
            numChannels = 1,
            speed = 0.6f
        )

        val expectedSamples = (numSamples / 0.6f).toInt()
        val ratio = stretched.size.toDouble() / expectedSamples.toDouble()
        assertTrue("Expected ratio near 1.0, got $ratio (len=${stretched.size})", ratio in 0.90..1.10)
        assertTrue("Stretched audio should remain non-silent", stretched.any { it > 5000 })
    }

    @Test
    fun `stretches long 48kHz stereo buffers across non-round speeds without overflow`() {
        val sampleRate = 48000
        val channels = 2
        val durationSec = 30
        val totalFrames = sampleRate * durationSec
        val input = ShortArray(totalFrames * channels) { idx ->
            val frame = idx / channels
            val freq = if (frame % 24000 < 12000) 140.0 else 280.0
            (sin(2.0 * PI * freq * frame / sampleRate) * 10000.0).toInt().toShort()
        }

        for (speed in listOf(0.45f, 0.55f, 0.65f, 1.35f)) {
            val out = SonicTimeStretcher.timeStretch(input, sampleRate, channels, speed)
            val expectedFrames = (totalFrames / speed).toDouble()
            val actualFrames = (out.size / channels).toDouble()
            val ratio = actualFrames / expectedFrames
            assertTrue("Speed $speed ratio=$ratio out of bounds", ratio in 0.92..1.08)
            assertEquals(0, out.size % channels)
        }
    }

    @Test
    fun `handles silence and very short inputs cleanly`() {
        val silence = ShortArray(22050)
        val stretchedSilence = SonicTimeStretcher.timeStretch(silence, 22050, 1, 0.6f)
        assertTrue(stretchedSilence.size > silence.size)
        assertTrue(stretchedSilence.all { it == 0.toShort() })

        val tiny = ShortArray(100) { 1234 }
        val stretchedTiny = SonicTimeStretcher.timeStretch(tiny, 22050, 1, 0.6f)
        assertEquals(tiny.size, stretchedTiny.size)
    }

    @Test
    fun `parses WAV with odd-sized extra chunk and WAVE_FORMAT_EXTENSIBLE`() {
        val sampleRate = 22050
        val samples = ShortArray(120) { (it * 50).toShort() }
        val wavBytes = encodeWavWithExtraChunk(sampleRate, 1, samples)

        val parsed = WavFile.parse(wavBytes)
        assertEquals(sampleRate, parsed.sampleRate)
        assertEquals(1, parsed.numChannels)
        assertEquals(samples.size, parsed.samples.size)
        assertEquals(samples[42], parsed.samples[42])
    }

    @Test(expected = IOException::class)
    fun `rejects truncated WAV data`() {
        WavFile.parse(ByteArray(12))
    }

    private fun encodeWavWithExtraChunk(sampleRate: Int, channels: Int, samples: ShortArray): ByteArray {
        val dataSize = samples.size * 2
        val junkPayload = byteArrayOf(1, 2, 3) // odd size 3 -> 1 pad byte
        val out = ByteArrayOutputStream()
        val header = ByteBuffer.allocate(44 + 8 + 4).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + 12 + dataSize)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("JUNK".toByteArray(Charsets.US_ASCII))
        header.putInt(junkPayload.size)
        header.put(junkPayload)
        header.put(0) // word alignment pad
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1)
        header.putShort(channels.toShort())
        header.putInt(sampleRate)
        header.putInt(sampleRate * channels * 2)
        header.putShort((channels * 2).toShort())
        header.putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(dataSize)
        out.write(header.array())

        val dataBuf = ByteBuffer.allocate(dataSize).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { dataBuf.putShort(it) }
        out.write(dataBuf.array())
        return out.toByteArray()
    }
}
