@file:OptIn(UnstableApi::class)

package com.quest.jellyquest.streaming

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * A one-pole low-pass filter and the energy that gets through it: how much bass a stretch of
 * sound has. Kept apart from the player so that it can be tried on plain numbers.
 */
class BassFilter(private val sampleRate: Int, cutoffHz: Float = CUTOFF_HZ) {
    private val alpha = 1f - exp(-2f * PI.toFloat() * cutoffHz / sampleRate)
    private var state = 0f

    /** Feed one sample (all channels mixed to one); returns what is left of it below the cutoff. */
    fun filter(sample: Float): Float {
        state += (sample - state) * alpha
        return state
    }

    companion object {
        const val CUTOFF_HZ = 140f

        /** Root-mean-square of the bass in [samples] (-1..1), run through a fresh filter. */
        fun bassRms(samples: FloatArray, sampleRate: Int): Float {
            if (samples.isEmpty()) return 0f
            val f = BassFilter(sampleRate)
            var sum = 0.0
            for (s in samples) {
                val low = f.filter(s)
                sum += low * low
            }
            return sqrt(sum / samples.size).toFloat()
        }
    }
}

/**
 * Listens to the film's sound as it goes to the speakers, changing nothing in it, and keeps
 * how strong the bass is right now in [level] (0..1, smoothed). Only plain 16-bit and
 * floating-point PCM is measured; other formats go through untouched.
 */
class BassMeter : BaseAudioProcessor() {

    /** The bass of the last moments, 0 (none) to 1 (very strong). */
    @Volatile
    var level = 0f
        private set

    private var filter: BassFilter? = null
    private var channelCount = 0
    private var encoding = C.ENCODING_INVALID

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) {
            return AudioProcessor.AudioFormat.NOT_SET   // not measured: this processor stays out of the way
        }
        filter = BassFilter(inputAudioFormat.sampleRate)
        channelCount = inputAudioFormat.channelCount.coerceAtLeast(1)
        encoding = inputAudioFormat.encoding
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        measure(inputBuffer.duplicate().order(ByteOrder.nativeOrder()))
        val out = replaceOutputBuffer(size)
        out.put(inputBuffer)
        out.flip()
    }

    override fun onReset() {
        level = 0f
        filter = null
    }

    private fun measure(buffer: ByteBuffer) {
        val f = filter ?: return
        val bytes = if (encoding == C.ENCODING_PCM_FLOAT) 4 else 2
        val frames = buffer.remaining() / (bytes * channelCount)
        if (frames == 0) return
        var sum = 0.0
        repeat(frames) {
            var mixed = 0f
            repeat(channelCount) {
                mixed += if (encoding == C.ENCODING_PCM_FLOAT) buffer.getFloat() else buffer.getShort() / 32768f
            }
            val low = f.filter(mixed / channelCount)
            sum += low * low
        }
        val rms = sqrt(sum / frames).toFloat()
        // Bass is quiet next to the whole signal: scale it up, and let it rise fast and fall slowly
        val target = (rms * LEVEL_GAIN).coerceIn(0f, 1f)
        level = if (target > level) target else level + (target - level) * FALL
    }

    private companion object {
        const val LEVEL_GAIN = 4f
        const val FALL = 0.25f
    }
}
