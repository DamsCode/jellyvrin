@file:OptIn(UnstableApi::class)

package com.quest.jellyvrin.streaming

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
 * The bass of the sound over the last few seconds, by when it will be heard. The player hands the sound to the
 * speakers well ahead of playing it (a buffer of a few hundred milliseconds), and the meter sees it at that moment: the
 * level it reads then is the bass of something still to come. Each reading is kept with how far into the stream it
 * lies, and [levelAt] gives back the one that goes with the moment being heard.
 */
class BassTimeline(private val capacity: Int = CAPACITY) {
    private val ends = LongArray(capacity)
    private val levels = FloatArray(capacity)
    private val pans = FloatArray(capacity)
    private var head = 0
    private var count = 0

    /**
     * Keep [level], the bass of the stretch that ends [endMs] after the start of the stream, and [pan]: where the sound
     * of that stretch is, from -1 (all on the left) to 1 (all on the right).
     */
    @Synchronized
    fun add(endMs: Long, level: Float, pan: Float = 0f) {
        if (count > 0 && endMs < ends[(head - 1 + capacity) % capacity]) clear()
        ends[head] = endMs
        levels[head] = level
        pans[head] = pan
        head = (head + 1) % capacity
        if (count < capacity) count++
    }

    @Synchronized
    fun clear() {
        head = 0
        count = 0
    }

    /** The place in the ring of the reading that goes with [ms], or -1 when there is none. */
    private fun slotAt(ms: Long): Int {
        if (count == 0 || ms < 0) return -1
        val oldest = (head - count + capacity) % capacity
        val newest = (head - 1 + capacity) % capacity
        if (ms > ends[newest]) return newest
        // Binary search for the first reading that ends at or after ms
        var lo = 0
        var hi = count - 1
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (ends[(oldest + mid) % capacity] >= ms) hi = mid else lo = mid + 1
        }
        return (oldest + lo) % capacity
    }

    /**
     * The bass of the stretch that contains [ms] after the start of the stream. Before the oldest reading kept it is
     * silence (nothing is known); past the newest it is the newest.
     */
    @Synchronized
    fun levelAt(ms: Long): Float = slotAt(ms).let { if (it < 0) 0f else levels[it] }

    /** Where the sound of the stretch that contains [ms] is, from -1 (left) to 1 (right); 0 when nothing is known. */
    @Synchronized
    fun panAt(ms: Long): Float = slotAt(ms).let { if (it < 0) 0f else pans[it] }

    /** How far the newest reading is past [ms]: how much sound is queued ahead of that moment (0 when none). */
    @Synchronized
    fun aheadOf(ms: Long): Long {
        if (count == 0) return 0L
        return (ends[(head - 1 + capacity) % capacity] - ms).coerceAtLeast(0L)
    }

    companion object {
        const val CAPACITY = 2048
    }
}

/** Which side of the room each channel of the film's sound comes from. */
object ChannelSides {
    enum class Side { LEFT, RIGHT, BOTH, NONE }

    /**
     * The side of channel [index] when the sound has [count] channels, in the order Android gives them: stereo is left and
     * right; 5.1 is front left, front right, centre, bass, back left, back right; 7.1 adds side left and side right. The
     * centre and the bass are in front and so on both sides; a single channel has no side.
     */
    fun side(index: Int, count: Int): Side = when {
        count < 2 -> Side.NONE
        index == 0 -> Side.LEFT
        index == 1 -> Side.RIGHT
        count == 4 -> if (index == 2) Side.LEFT else Side.RIGHT                 // quad: back left, back right
        count == 5 -> when (index) { 2 -> Side.BOTH; 3 -> Side.LEFT; else -> Side.RIGHT }   // 5.0
        index == 2 || index == 3 -> Side.BOTH                                  // 3.0 / 5.1 / 7.1: centre and bass
        else -> if (index % 2 == 0) Side.LEFT else Side.RIGHT                  // back and side pairs: left first
    }

    /** From -1 (all left) to 1 (all right): how far the sound is to the right, from the energy of each side. */
    fun balance(left: Float, right: Float, floor: Float = 0.01f): Float = (right - left) / (right + left + floor)
}

/**
 * Listens to the film's sound as it goes to the speakers, changing nothing in it, and measures how strong the bass is.
 * Only plain 16-bit and floating-point PCM is measured; other formats go through untouched.
 *
 * The sound passes here a few hundred milliseconds before it is heard, so the lights must not read the latest measure:
 * [levelAt] gives the bass of what the viewer hears at the player's position.
 */
class BassMeter : BaseAudioProcessor() {

    /** The bass of the latest sound to pass, 0 (none) to 1 (very strong): what is about to be heard, not what is. */
    @Volatile
    var level = 0f
        private set

    private val timeline = BassTimeline()
    private var filter: BassFilter? = null
    private var leftFilter: BassFilter? = null
    private var rightFilter: BassFilter? = null
    private var sides: Array<ChannelSides.Side> = emptyArray()
    private var channelCount = 0
    private var encoding = C.ENCODING_INVALID
    private var sampleRate = 0

    // Audio thread: how much sound has passed since the stream was last flushed (start, seek, change of track)
    private var framesSinceFlush = 0L
    @Volatile private var flushCount = 0

    // Reading thread: which flush the base below belongs to, and the position in the film where that stream began
    private var baseFlush = -1
    private var baseMs = 0L

    /** Where the sound being heard is, as of the last [levelAt]: from -1 (all on the left) to 1 (all on the right). */
    @Volatile var pan = 0f
        private set

    @Volatile var lastAheadMs = 0L
        private set

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) {
            return AudioProcessor.AudioFormat.NOT_SET   // not measured: this processor stays out of the way
        }
        filter = BassFilter(inputAudioFormat.sampleRate)
        leftFilter = BassFilter(inputAudioFormat.sampleRate, PAN_CUTOFF_HZ)
        rightFilter = BassFilter(inputAudioFormat.sampleRate, PAN_CUTOFF_HZ)
        sampleRate = inputAudioFormat.sampleRate
        channelCount = inputAudioFormat.channelCount.coerceAtLeast(1)
        sides = Array(channelCount) { ChannelSides.side(it, channelCount) }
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

    /** A new stream begins (start, seek, other track): what was measured no longer lines up with the player's position. */
    override fun onFlush() {
        framesSinceFlush = 0
        timeline.clear()
        flushCount++
    }

    override fun onReset() {
        level = 0f
        filter = null
        leftFilter = null
        rightFilter = null
        framesSinceFlush = 0
        timeline.clear()
        flushCount++
    }

    /**
     * The bass of what is being heard when the player is at [positionMs] (read from the main thread, once a frame).
     * The first reading after a flush tells where in the film the stream began: it begins where the player is, which
     * has not moved yet while it fills its buffer.
     */
    fun levelAt(positionMs: Long): Float {
        val flush = flushCount
        if (flush != baseFlush) {
            baseFlush = flush
            baseMs = positionMs
        }
        val streamMs = positionMs - baseMs
        lastAheadMs = timeline.aheadOf(streamMs)
        pan = timeline.panAt(streamMs)
        return timeline.levelAt(streamMs)
    }

    private fun measure(buffer: ByteBuffer) {
        val f = filter ?: return
        val fl = leftFilter ?: return
        val fr = rightFilter ?: return
        val bytes = if (encoding == C.ENCODING_PCM_FLOAT) 4 else 2
        val frames = buffer.remaining() / (bytes * channelCount)
        if (frames == 0) return
        var sum = 0.0
        var sumLeft = 0.0
        var sumRight = 0.0
        repeat(frames) {
            var mixed = 0f
            var left = 0f
            var right = 0f
            for (c in 0 until channelCount) {
                val v = if (encoding == C.ENCODING_PCM_FLOAT) buffer.getFloat() else buffer.getShort() / 32768f
                mixed += v
                when (sides[c]) {
                    ChannelSides.Side.LEFT -> left += v
                    ChannelSides.Side.RIGHT -> right += v
                    else -> {}
                }
            }
            val low = f.filter(mixed / channelCount)
            sum += low * low
            // Where the sound is: the energy of the low and middle tones of each side
            val l = fl.filter(left)
            val r = fr.filter(right)
            sumLeft += l * l
            sumRight += r * r
        }
        val rms = sqrt(sum / frames).toFloat()
        // Bass is quiet next to the whole signal: scale it up, and let it rise fast and fall slowly
        val target = (rms * LEVEL_GAIN).coerceIn(0f, 1f)
        level = if (target > level) target else level + (target - level) * FALL
        val pan = ChannelSides.balance(sqrt(sumLeft / frames).toFloat(), sqrt(sumRight / frames).toFloat())
        framesSinceFlush += frames
        if (sampleRate > 0) timeline.add(framesSinceFlush * 1000L / sampleRate, level, pan)
    }

    private companion object {
        const val LEVEL_GAIN = 4f
        const val FALL = 0.25f
        const val PAN_CUTOFF_HZ = 400f
    }
}
