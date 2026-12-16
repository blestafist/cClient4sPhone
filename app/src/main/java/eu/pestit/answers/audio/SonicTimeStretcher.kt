package eu.pestit.answers.audio

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin pitch-preserving speech time-stretcher (Sonic / PSOLA-style overlap-add).
 * Slows down (e.g., 0.6x) or speeds up (up to 1.5x) 16-bit PCM speech without altering pitch
 * and without requiring native FFmpeg binaries.
 */
object SonicTimeStretcher {

    private const val MIN_PITCH_HZ = 65
    private const val MAX_PITCH_HZ = 400
    private const val AMDF_FREQ = 4000
    private const val SILENCE_THRESHOLD = 40

    fun timeStretch(
        inputSamples: ShortArray,
        sampleRate: Int,
        numChannels: Int,
        speed: Float
    ): ShortArray {
        if (inputSamples.isEmpty() || numChannels <= 0 || sampleRate <= 0) {
            return inputSamples
        }
        if (speed in 0.99f..1.01f) {
            return inputSamples.copyOf()
        }

        val clampedSpeed = speed.coerceIn(0.35f, 2.0f)
        val totalFrames = inputSamples.size / numChannels
        val maxPeriod = max(1, sampleRate / MIN_PITCH_HZ)
        val minPeriod = max(1, sampleRate / MAX_PITCH_HZ)

        if (totalFrames < maxPeriod * 2) {
            return inputSamples.copyOf()
        }

        val downsampled = ShortArray(maxPeriod * 2)
        var out = ShortArray(((totalFrames / clampedSpeed) * numChannels).toInt() + maxPeriod * 4 * numChannels)
        var outFrames = 0
        var posFrames = 0
        var fractionalCopyRemainder = 0.0

        while (posFrames + maxPeriod * 2 <= totalFrames) {
            val period = findPitchPeriod(
                samples = inputSamples,
                frameOffset = posFrames,
                numChannels = numChannels,
                sampleRate = sampleRate,
                minPeriod = minPeriod,
                maxPeriod = maxPeriod,
                downsampled = downsampled
            )

            if (clampedSpeed < 1.0f) {
                val repeats = if (clampedSpeed < 0.5f) 2 else 1
                val exactCopyFrames = (period * ((repeats + 1) * clampedSpeed - 1.0)) / (1.0 - clampedSpeed) +
                    fractionalCopyRemainder
                val newSamples = max(0, exactCopyFrames.toInt())
                fractionalCopyRemainder = exactCopyFrames - newSamples

                val requiredTail = posFrames + period * 2 + newSamples
                if (requiredTail > totalFrames) {
                    break
                }

                // 1. Copy base pitch period first so output starts and continues seamlessly
                val neededFrames = outFrames + (repeats + 1) * period + newSamples
                out = ensureCapacity(out, neededFrames * numChannels)
                System.arraycopy(
                    inputSamples,
                    posFrames * numChannels,
                    out,
                    outFrames * numChannels,
                    period * numChannels
                )
                outFrames += period

                // 2. Overlap-add inserted pitch period(s): rampDown = [pos+period], rampUp = [pos]
                repeat(repeats) {
                    overlapAdd(
                        numFrames = period,
                        numChannels = numChannels,
                        out = out,
                        outFrame = outFrames,
                        rampDown = inputSamples,
                        rampDownFrame = posFrames + period,
                        rampUp = inputSamples,
                        rampUpFrame = posFrames
                    )
                    outFrames += period
                }

                // 3. Copy untouched tail frames from posFrames + period
                if (newSamples > 0) {
                    System.arraycopy(
                        inputSamples,
                        (posFrames + period) * numChannels,
                        out,
                        outFrames * numChannels,
                        newSamples * numChannels
                    )
                    outFrames += newSamples
                }
                posFrames += period + newSamples
            } else {
                val exactCopyFrames = (period * (2.0 - clampedSpeed)) / (clampedSpeed - 1.0) +
                    fractionalCopyRemainder
                val newSamples = max(0, exactCopyFrames.toInt())
                fractionalCopyRemainder = exactCopyFrames - newSamples

                val requiredTail = posFrames + period * 2 + newSamples
                if (requiredTail > totalFrames) {
                    break
                }

                val neededFrames = outFrames + period + newSamples
                out = ensureCapacity(out, neededFrames * numChannels)

                overlapAdd(
                    numFrames = period,
                    numChannels = numChannels,
                    out = out,
                    outFrame = outFrames,
                    rampDown = inputSamples,
                    rampDownFrame = posFrames,
                    rampUp = inputSamples,
                    rampUpFrame = posFrames + period
                )
                outFrames += period

                if (newSamples > 0) {
                    System.arraycopy(
                        inputSamples,
                        (posFrames + period * 2) * numChannels,
                        out,
                        outFrames * numChannels,
                        newSamples * numChannels
                    )
                    outFrames += newSamples
                }
                posFrames += period * 2 + newSamples
            }
        }

        val remainingFrames = totalFrames - posFrames
        if (remainingFrames > 0) {
            out = ensureCapacity(out, (outFrames + remainingFrames) * numChannels)
            System.arraycopy(
                inputSamples,
                posFrames * numChannels,
                out,
                outFrames * numChannels,
                remainingFrames * numChannels
            )
            outFrames += remainingFrames
        }

        return out.copyOf(outFrames * numChannels)
    }

    private fun ensureCapacity(buffer: ShortArray, requiredShorts: Int): ShortArray {
        if (requiredShorts <= buffer.size) return buffer
        var newSize = buffer.size.coerceAtLeast(1024)
        while (newSize < requiredShorts) {
            newSize *= 2
        }
        return buffer.copyOf(newSize)
    }

    private fun findPitchPeriod(
        samples: ShortArray,
        frameOffset: Int,
        numChannels: Int,
        sampleRate: Int,
        minPeriod: Int,
        maxPeriod: Int,
        downsampled: ShortArray
    ): Int {
        // Fast check for silence in this window so silent pauses don't buzz at minPeriod
        val span = maxPeriod * 2
        var peak = 0
        val step = max(1, numChannels)
        var idx = frameOffset * numChannels
        val endIdx = (frameOffset + span) * numChannels
        while (idx < endIdx) {
            val s = abs(samples[idx].toInt())
            if (s > peak) peak = s
            idx += step
        }
        if (peak < SILENCE_THRESHOLD) {
            return (minPeriod + maxPeriod) / 2
        }

        val skip = if (sampleRate > AMDF_FREQ) sampleRate / AMDF_FREQ else 1

        if (numChannels == 1 && skip == 1) {
            return findPitchPeriodInRange(samples, frameOffset, minPeriod, maxPeriod)
        }

        val downLen = span / skip
        for (i in 0 until downLen) {
            var sum = 0
            val base = (frameOffset + i * skip) * numChannels
            for (j in 0 until skip) {
                for (ch in 0 until numChannels) {
                    sum += samples[base + j * numChannels + ch].toInt()
                }
            }
            downsampled[i] = (sum / (skip * numChannels)).toShort()
        }

        val bestDown = findPitchPeriodInRange(
            samples = downsampled,
            frameOffset = 0,
            minPeriod = max(1, minPeriod / skip),
            maxPeriod = max(2, maxPeriod / skip)
        )

        if (skip == 1) return bestDown

        val approx = bestDown * skip
        val refineMin = max(minPeriod, approx - skip * 4)
        val refineMax = min(maxPeriod, approx + skip * 4)

        for (i in 0 until span) {
            var sum = 0
            val base = (frameOffset + i) * numChannels
            for (ch in 0 until numChannels) {
                sum += samples[base + ch].toInt()
            }
            downsampled[i] = (sum / numChannels).toShort()
        }
        return findPitchPeriodInRange(downsampled, 0, refineMin, refineMax)
    }

    private fun findPitchPeriodInRange(
        samples: ShortArray,
        frameOffset: Int,
        minPeriod: Int,
        maxPeriod: Int
    ): Int {
        var bestPeriod = minPeriod
        var worstPeriod = minPeriod
        var minDiff = Int.MAX_VALUE
        var maxDiff = 0

        for (period in minPeriod..maxPeriod) {
            var diff = 0
            for (i in 0 until period) {
                val s1 = samples[frameOffset + i].toInt()
                val s2 = samples[frameOffset + period + i].toInt()
                diff += abs(s1 - s2)
            }
            if (diff.toLong() * bestPeriod < minDiff.toLong() * period) {
                minDiff = diff
                bestPeriod = period
            }
            if (diff.toLong() * worstPeriod > maxDiff.toLong() * period) {
                maxDiff = diff
                worstPeriod = period
            }
        }

        // Unvoiced/noise check: if the best period isn't noticeably more periodic than the worst,
        // avoid metallic minPeriod buzzing by using a mid-range unvoiced window.
        val bestNorm = minDiff.toLong() * worstPeriod
        val worstNorm = maxDiff.toLong() * bestPeriod
        if (maxDiff == 0 || bestNorm * 3 > worstNorm * 2) {
            return (minPeriod + maxPeriod) / 2
        }

        return bestPeriod.coerceIn(minPeriod, maxPeriod)
    }

    private fun overlapAdd(
        numFrames: Int,
        numChannels: Int,
        out: ShortArray,
        outFrame: Int,
        rampDown: ShortArray,
        rampDownFrame: Int,
        rampUp: ShortArray,
        rampUpFrame: Int
    ) {
        if (numFrames <= 0) return
        for (ch in 0 until numChannels) {
            var o = outFrame * numChannels + ch
            var u = rampUpFrame * numChannels + ch
            var d = rampDownFrame * numChannels + ch
            for (t in 0 until numFrames) {
                val sample = (rampDown[d] * (numFrames - t) + rampUp[u] * t) / numFrames
                out[o] = sample.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                o += numChannels
                u += numChannels
                d += numChannels
            }
        }
    }
}
