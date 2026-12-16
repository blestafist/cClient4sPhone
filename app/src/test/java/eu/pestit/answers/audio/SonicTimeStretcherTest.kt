package eu.pestit.answers.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

class SonicTimeStretcherTest {

    @Test
    fun `stretches speech PCM at 0_6x speed to roughly 1_67x duration`() {
        val sampleRate = 22050
        val durationSec = 1.0
        val numSamples = (sampleRate * durationSec).toInt()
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
    fun `stretches PCM at 0_4x and 1_25x cleanly`() {
        val sampleRate = 16000
        val input = ShortArray(sampleRate) { i ->
            (sin(2.0 * PI * 150.0 * i / sampleRate) * 12000.0).toInt().toShort()
        }

        val slow = SonicTimeStretcher.timeStretch(input, sampleRate, 1, 0.4f)
        val fast = SonicTimeStretcher.timeStretch(input, sampleRate, 1, 1.25f)

        assertTrue(slow.size > input.size * 2)
        assertTrue(fast.size < input.size)
    }

    @Test
    fun `parses standard 16-bit PCM WAV bytes`() {
        val sampleRate = 22050
        val samples = ShortArray(200) { (it * 50).toShort() }
        val wavBytes = encodeWav(sampleRate, 1, samples)

        val parsed = WavFile.parse(wavBytes)
        assertEquals(sampleRate, parsed.sampleRate)
        assertEquals(1, parsed.numChannels)
        assertEquals(samples.size, parsed.samples.size)
        assertEquals(samples[42], parsed.samples[42])
    }

    private fun encodeWav(sampleRate: Int, channels: Int, samples: ShortArray): ByteArray {
        val dataSize = samples.size * 2
        val out = ByteArrayOutputStream()
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + dataSize)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1) // PCM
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
