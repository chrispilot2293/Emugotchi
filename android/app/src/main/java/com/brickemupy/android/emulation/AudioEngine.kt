package com.brickemupy.android.emulation

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.random.Random

/**
 * Low-latency native Kotlin port of BrickEmuPy's audio_engine.py using Android AudioTrack.
 * Synthesizes multi-channel piezo sine tones, DC toggle / PWM DAC streams (SPLB32, SPL81408,
 * PinTogglingSound, SPL0X), and LFSR-style noise at 44.1 kHz.
 */
class AudioEngine {
    companion object {
        const val SAMPLE_RATE = 44100
        const val EVENT_RECORD_BYTES = 40
        private const val CHUNK_SAMPLES = 512
        // 6144-sample (~139 ms) lead buffer absorbs high-clock SPLB32 (4 MHz) frame jitter
        // cleanly without ever underrunning or cutting off beeps.
        internal const val QUEUE_LEAD_SAMPLES = 6144L
        internal const val BASE_SOUND_LEVEL = 32767.0 * 0.25
        private const val MAX_QUEUE_EVENTS = 24576
    }

    internal data class ToneSpec(
        val freq: Double,
        val noise: Boolean,
        val amplitude: Double,
        val square: Boolean = false
    )

    internal data class ToneEvent(
        val startSample: Long,
        val tone: ToneSpec?
    )

    internal class Channel(private val sampleRate: Int = SAMPLE_RATE) {
        private val lock = Any()
        private val queue = ArrayDeque<ToneEvent>()
        private var currentSample: Long = 0L
        private var phase: Double = 0.0
        private var prevNoiseSample: Double = 1.0
        private var noiseSign: Double = 1.0

        fun start(
            freq: Double,
            noise: Boolean,
            amplitude: Double,
            goalTimeSec: Double,
            durationSec: Double,
            square: Boolean = false
        ) {
            synchronized(lock) {
                val rawSample = (sampleRate * goalTimeSec).roundToLong()
                val goalSample = QUEUE_LEAD_SAMPLES + rawSample

                if (queue.isEmpty()) {
                    currentSample = rawSample
                } else {
                    val drift = goalSample - currentSample
                    if (drift < -sampleRate || drift > sampleRate * 2L) {
                        // Only hard-reset on extreme (>1s) OS suspend/pause skew
                        queue.clear()
                        currentSample = rawSample
                    } else if (drift < 512L) {
                        // Mild CPU jitter on 4 MHz SPLB32: gently pull playback cursor back to keep
                        // all buffered beep transitions intact instead of wiping/cutting off the beep!
                        currentSample = (goalSample - (QUEUE_LEAD_SAMPLES / 2L)).coerceAtMost(currentSample)
                    }
                }

                // Coalesce identical-sample overwrites so duplicate transitions don't bloat the queue
                val last = queue.peekLast()
                if (last != null && last.startSample == goalSample && last.tone != null) {
                    queue.removeLast()
                }
                queue.addLast(ToneEvent(goalSample, ToneSpec(freq, noise, amplitude, square)))

                if (durationSec > 0.0) {
                    val stopSample = QUEUE_LEAD_SAMPLES + (sampleRate * (goalTimeSec + durationSec)).roundToLong()
                    queue.addLast(ToneEvent(stopSample, null))
                }

                while (queue.size > MAX_QUEUE_EVENTS) {
                    queue.removeFirst()
                }
            }
        }

        fun stop(goalTimeSec: Double) {
            synchronized(lock) {
                if (queue.isNotEmpty() && queue.peekLast()?.tone != null) {
                    val goalSample = QUEUE_LEAD_SAMPLES + (sampleRate * goalTimeSec).roundToLong()
                    queue.addLast(ToneEvent(goalSample, null))
                }
            }
        }

        fun reset() {
            synchronized(lock) {
                queue.clear()
                currentSample = 0L
                phase = 0.0
            }
        }

        fun mixInto(buffer: DoubleArray, size: Int) {
            synchronized(lock) {
                var offset = 0
                var remaining = size
                var cur = currentSample

                while (remaining > 0) {
                    val first = queue.peekFirst() ?: break
                    if (cur < first.startSample) {
                        phase = 0.0
                        val chunk = min(remaining.toLong(), first.startSample - cur).toInt()
                        cur += chunk
                        offset += chunk
                        remaining -= chunk
                    } else if (queue.size == 1) {
                        val tone = first.tone
                        if (tone != null) {
                            renderWave(buffer, offset, remaining, tone)
                        } else {
                            queue.removeFirst()
                        }
                        cur += remaining
                        offset += remaining
                        remaining = 0
                    } else {
                        val iter = queue.iterator()
                        iter.next()
                        val second = iter.next()
                        if (cur < second.startSample) {
                            val chunk = min(remaining.toLong(), second.startSample - cur).toInt()
                            val tone = first.tone
                            if (tone != null) {
                                renderWave(buffer, offset, chunk, tone)
                            }
                            cur += chunk
                            offset += chunk
                            remaining -= chunk
                        } else {
                            queue.removeFirst()
                            while (queue.isNotEmpty() && queue.peekFirst()?.tone == null) {
                                queue.removeFirst()
                            }
                        }
                    }
                }
                currentSample = cur
            }
        }

        private fun renderWave(buffer: DoubleArray, offset: Int, count: Int, tone: ToneSpec) {
            val amp = tone.amplitude * BASE_SOUND_LEVEL
            if (tone.freq == 0.0) {
                for (i in 0 until count) {
                    buffer[offset + i] += amp
                }
                return
            }

            var p = phase
            val mul = (2.0 * PI * tone.freq) / sampleRate
            if (tone.square) {
                val twoPi = 2.0 * PI
                for (i in 0 until count) {
                    val norm = p % twoPi
                    buffer[offset + i] += if (norm < PI) amp else -amp
                    p += mul
                }
            } else if (!tone.noise) {
                for (i in 0 until count) {
                    buffer[offset + i] += sin(p) * amp
                    p += mul
                }
            } else {
                var prev = prevNoiseSample
                var sign = noiseSign
                for (i in 0 until count) {
                    val sample = sin(p) * amp
                    p += mul
                    if (sample * prev < 0.0) {
                        sign = if (Random.nextBoolean()) 1.0 else -1.0
                        prev = sample
                    }
                    buffer[offset + i] += sample * sign
                }
                prevNoiseSample = prev
                noiseSign = sign
            }
            phase = p % (2.0 * PI)
        }
    }

    private val channels = ConcurrentHashMap<Int, Channel>()
    private val running = AtomicBoolean(false)
    @Volatile
    private var muted: Boolean = false
    @Volatile
    private var volume: Float = 0.85f
    private var audioThread: Thread? = null
    private var audioTrack: AudioTrack? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return

        val minBuf = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(CHUNK_SAMPLES * 8)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()

        audioTrack = track
        track.play()

        audioThread = Thread({
            val classicBuf = DoubleArray(CHUNK_SAMPLES)
            val pcmInBuf = DoubleArray(CHUNK_SAMPLES)
            val pcmBuf = ShortArray(CHUNK_SAMPLES)
            while (running.get()) {
                renderMixedChunk(classicBuf, pcmInBuf, pcmBuf, CHUNK_SAMPLES)
                val written = runCatching {
                    track.write(pcmBuf, 0, CHUNK_SAMPLES, AudioTrack.WRITE_BLOCKING)
                }.getOrDefault(-1)
                if (written < 0) break
            }
        }, "BrickEmuPy-Audio").apply {
            priority = Thread.MAX_PRIORITY
            isDaemon = true
            start()
        }
    }

    /**
     * Mixes classic oscillator channels (hard-clipped at BASE_SOUND_LEVEL to match desktop
     * piezo square-wave loudness) separately from raw 16-bit color PCM streams (clean full-scale
     * headroom with smooth soft-knee limiting only near full scale, eliminating clipping across
     * all color models from Plus Color through Paradise/Smart/Tama-Go).
     */
    internal fun renderMixedChunk(
        classicBuf: DoubleArray,
        pcmInBuf: DoubleArray,
        outPcm: ShortArray,
        size: Int = outPcm.size
    ) {
        classicBuf.fill(0.0, 0, size)
        pcmInBuf.fill(0.0, 0, size)
        if (channels.isNotEmpty()) {
            // Always advance channels even when muted so queues never go stale
            for (ch in channels.values) {
                ch.mixInto(classicBuf, size)
            }
        }
        mixPcmInto(pcmInBuf, size)
        if (!muted && volume > 0.001f) {
            val vol = volume.toDouble()
            for (i in 0 until size) {
                // Classic channels preserve exact desktop BASE_SOUND_LEVEL piezo clipping;
                // Color PCM streams keep full dynamic range with soft-knee limiting above +-24576.
                val classic = classicBuf[i].coerceIn(-BASE_SOUND_LEVEL, BASE_SOUND_LEVEL)
                val combined = (classic + pcmInBuf[i]) * vol
                outPcm[i] = softLimitSample(combined)
            }
        } else {
            outPcm.fill(0, 0, size)
        }
    }

    private fun softLimitSample(sample: Double): Short {
        val knee = 24576.0
        val maxVal = 32767.0
        val out = when {
            sample > knee -> {
                val excess = (sample - knee) / (maxVal - knee)
                knee + (maxVal - knee) * (excess / (1.0 + excess))
            }
            sample < -knee -> {
                val excess = (-sample - knee) / (maxVal - knee)
                -(knee + (maxVal - knee) * (excess / (1.0 + excess)))
            }
            else -> sample
        }
        return out.coerceIn(-32767.0, 32767.0).toInt().toShort()
    }

    private val pcmLock = Any()
    private val pcmRing = ShortArray(32768)
    private var pcmReadPos = 0
    private var pcmWritePos = 0
    private var pcmCount = 0
    private var lastPcmOut = 0.0

    /**
     * Submits raw 16-bit mono PCM samples (resampling linearly to 44.1 kHz if needed)
     * for Kotlin color cores (S1C33 TamaEmu, ON/Meets Nijiiro, T7, Smart, and Paradise).
     */
    fun submitPcmSamples(samples: ShortArray, srcSampleRate: Int = SAMPLE_RATE) {
        if (samples.isEmpty() || srcSampleRate <= 0) return
        synchronized(pcmLock) {
            val mask = pcmRing.size - 1
            // Allow ~270 ms burst absorption without dropouts; trim smoothly if backlog grows
            val maxQueued = 12288
            if (srcSampleRate == SAMPLE_RATE) {
                for (s in samples) {
                    if (pcmCount >= maxQueued) {
                        pcmReadPos = (pcmReadPos + 1) and mask
                        pcmCount--
                    }
                    pcmRing[pcmWritePos] = s
                    pcmWritePos = (pcmWritePos + 1) and mask
                    pcmCount++
                }
            } else {
                val outLen = ((samples.size.toLong() * SAMPLE_RATE) / srcSampleRate).toInt().coerceAtLeast(1)
                val step = (samples.size - 1).coerceAtLeast(0).toDouble() / outLen.toDouble()
                for (i in 0 until outLen) {
                    val pos = i * step
                    val idx = pos.toInt().coerceIn(0, samples.size - 1)
                    val next = (idx + 1).coerceAtMost(samples.size - 1)
                    val frac = pos - idx
                    val v = (samples[idx] * (1.0 - frac) + samples[next] * frac).toInt().coerceIn(-32768, 32767).toShort()
                    if (pcmCount >= maxQueued) {
                        pcmReadPos = (pcmReadPos + 1) and mask
                        pcmCount--
                    }
                    pcmRing[pcmWritePos] = v
                    pcmWritePos = (pcmWritePos + 1) and mask
                    pcmCount++
                }
            }
        }
    }

    private fun mixPcmInto(buffer: DoubleArray, size: Int) {
        synchronized(pcmLock) {
            val mask = pcmRing.size - 1
            val n = min(size, pcmCount)
            var last = lastPcmOut
            for (i in 0 until n) {
                val s = pcmRing[pcmReadPos].toDouble() * 0.85
                buffer[i] = s
                last = s
                pcmReadPos = (pcmReadPos + 1) and mask
            }
            pcmCount -= n
            // Smooth exponential decay on underrun tail instead of hard jump to 0 (prevents clicks/pops)
            if (n < size && (last > 1.0 || last < -1.0)) {
                for (i in n until size) {
                    last *= 0.90
                    buffer[i] = last
                }
            } else if (n < size) {
                last = 0.0
            }
            lastPcmOut = last
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        runCatching { audioTrack?.pause() }
        runCatching { audioTrack?.flush() }
        runCatching { audioTrack?.stop() }
        runCatching { audioThread?.join(500) }
        runCatching { audioTrack?.release() }
        audioTrack = null
        audioThread = null
        channels.clear()
    }

    /**
     * Decodes a packed little-endian binary batch emitted by android_emulator.py in one JNI hop.
     */
    fun submitBatch(packedEvents: ByteArray) {
        if (packedEvents.size < EVENT_RECORD_BYTES) return
        val buf = ByteBuffer.wrap(packedEvents).order(ByteOrder.LITTLE_ENDIAN)
        val count = packedEvents.size / EVENT_RECORD_BYTES
        for (i in 0 until count) {
            val channel = buf.int
            val flags = buf.int
            val freq = buf.double
            val amplitude = buf.double
            val goalTimeSec = buf.double
            val durationSec = buf.double
            val isStop = (flags and 1) != 0
            val isNoise = (flags and 2) != 0
            val isSquare = (flags and 4) != 0
            if (isStop) {
                stopChannel(channel, goalTimeSec)
            } else {
                play(channel, freq, isNoise, amplitude, goalTimeSec, durationSec, isSquare)
            }
        }
    }

    fun play(
        channel: Int,
        freq: Double,
        noise: Boolean,
        amplitude: Double,
        goalTimeSec: Double,
        durationSec: Double,
        square: Boolean = false
    ) {
        val ch = channels.getOrPut(channel) { Channel(SAMPLE_RATE) }
        ch.start(freq, noise, amplitude, goalTimeSec, durationSec, square)
    }

    fun stopChannel(channel: Int, goalTimeSec: Double) {
        channels[channel]?.stop(goalTimeSec)
    }

    fun reset() {
        channels.values.forEach { it.reset() }
        channels.clear()
        synchronized(pcmLock) {
            pcmReadPos = 0
            pcmWritePos = 0
            pcmCount = 0
        }
    }

    fun setMuted(isMuted: Boolean) {
        muted = isMuted
    }

    fun setVolume(vol: Float) {
        volume = vol.coerceIn(0f, 1f)
    }

    object WireCodec {
        private const val TAG_RAW: Byte = 0
        private const val TAG_DEFLATE: Byte = 1
        private const val TAG_PCM8: Byte = 3
        private const val TAG_PCM16: Byte = 4
        private const val FLAG_SQUARE = 4
        private const val COMPRESS_THRESHOLD_BYTES = 240

        /**
         * Downsamples 16-bit mono PCM (Paradise / ON / Meets / Pix / Smart / Tama-Go / Friends / Digimon Color)
         * to compact signed 8-bit PCM at [dstRate] Hz (silence-gated to 0 bytes when idle).
         */
        fun encodePcm(samples: ShortArray, srcRate: Int, dstRate: Int = 11_025): ByteArray {
            if (samples.isEmpty() || srcRate <= 0 || dstRate <= 0) return ByteArray(0)
            var peak = 0
            for (s in samples) {
                val a = kotlin.math.abs(s.toInt())
                if (a > peak) peak = a
            }
            if (peak < 96) return ByteArray(0)
            val targetRate = dstRate.coerceIn(4_000, srcRate)
            val outLen = ((samples.size.toLong() * targetRate) / srcRate).toInt().coerceAtLeast(1)
            val out = ByteArray(3 + outLen)
            out[0] = TAG_PCM8
            out[1] = (targetRate and 0xFF).toByte()
            out[2] = ((targetRate ushr 8) and 0xFF).toByte()
            val step = samples.size.toDouble() / outLen.toDouble()
            for (i in 0 until outLen) {
                val start = (i * step).toInt().coerceIn(0, samples.size - 1)
                val end = (((i + 1) * step).toInt()).coerceIn(start + 1, samples.size)
                var sum = 0
                for (j in start until end) sum += samples[j].toInt()
                val avg = sum / (end - start)
                out[3 + i] = ((avg shr 8).coerceIn(-128, 127)).toByte()
            }
            return out
        }

        /**
         * Encodes high-bitrate 16-bit little-endian mono PCM at [dstRate] Hz (default 22.05 kHz)
         * for crisp, studio-clean Wear OS color device audio mirroring over Bluetooth & Wi-Fi.
         */
        fun encodePcm16(samples: ShortArray, srcRate: Int, dstRate: Int = 22_050): ByteArray {
            if (samples.isEmpty() || srcRate <= 0 || dstRate <= 0) return ByteArray(0)
            var peak = 0
            for (s in samples) {
                val a = kotlin.math.abs(s.toInt())
                if (a > peak) peak = a
            }
            if (peak < 48) return ByteArray(0)
            val targetRate = dstRate.coerceIn(8_000, srcRate)
            val outLen = ((samples.size.toLong() * targetRate) / srcRate).toInt().coerceAtLeast(1)
            val out = ByteArray(3 + outLen * 2)
            out[0] = TAG_PCM16
            out[1] = (targetRate and 0xFF).toByte()
            out[2] = ((targetRate ushr 8) and 0xFF).toByte()
            val step = samples.size.toDouble() / outLen.toDouble()
            for (i in 0 until outLen) {
                val start = (i * step).toInt().coerceIn(0, samples.size - 1)
                val end = (((i + 1) * step).toInt()).coerceIn(start + 1, samples.size)
                var sum = 0
                for (j in start until end) sum += samples[j].toInt()
                val avg = (sum / (end - start)).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                val pos = 3 + i * 2
                out[pos] = (avg and 0xFF).toByte()
                out[pos + 1] = ((avg ushr 8) and 0xFF).toByte()
            }
            return out
        }

        /**
         * Decodes a [TAG_PCM8] or high-bitrate [TAG_PCM16] payload into 16-bit mono PCM + sample rate,
         * or returns null when [wirePayload] is an event-based audio packet ([TAG_RAW] / [TAG_DEFLATE]).
         */
        fun decodePcm(wirePayload: ByteArray): Pair<ShortArray, Int>? {
            if (wirePayload.size <= 3) return null
            val tag = wirePayload[0]
            if (tag != TAG_PCM8 && tag != TAG_PCM16) return null
            val sr = (wirePayload[1].toInt() and 0xFF) or ((wirePayload[2].toInt() and 0xFF) shl 8)
            if (sr < 1_000 || sr > 48_000) return null
            return if (tag == TAG_PCM16) {
                val count = (wirePayload.size - 3) / 2
                if (count <= 0) return null
                val pcm = ShortArray(count)
                for (i in 0 until count) {
                    val pos = 3 + i * 2
                    val lo = wirePayload[pos].toInt() and 0xFF
                    val hi = wirePayload[pos + 1].toInt() shl 8
                    pcm[i] = (hi or lo).toShort()
                }
                pcm to sr
            } else {
                val count = wirePayload.size - 3
                val pcm = ShortArray(count)
                for (i in 0 until count) {
                    pcm[i] = (wirePayload[3 + i].toInt() shl 8).toShort()
                }
                pcm to sr
            }
        }

        /**
         * Collapses high-rate SPLB32 / pin-toggling piezo square-wave runs (up to 4,096 events/sec!)
         * into exact single-record FLAG_SQUARE tone events (often 100x–400x smaller!) so Bluetooth
         * Wearable MessageClient links never saturate or lag during Uratama / V3 mirroring.
         * Irregular PWM/speech streams pass through losslessly untouched.
         */
        fun compactToggleStreams(packedEvents: ByteArray): ByteArray {
            val count = packedEvents.size / EVENT_RECORD_BYTES
            if (count < 4) return packedEvents

            val chArr = IntArray(count)
            val flArr = IntArray(count)
            val frArr = DoubleArray(count)
            val amArr = DoubleArray(count)
            val tmArr = DoubleArray(count)
            val duArr = DoubleArray(count)

            val inBuf = ByteBuffer.wrap(packedEvents).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until count) {
                chArr[i] = inBuf.int
                flArr[i] = inBuf.int
                frArr[i] = inBuf.double
                amArr[i] = inBuf.double
                tmArr[i] = inBuf.double
                duArr[i] = inBuf.double
            }

            val outBuf = ByteBuffer.allocate(count * EVENT_RECORD_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            fun emitRaw(idx: Int) {
                outBuf.putInt(chArr[idx])
                outBuf.putInt(flArr[idx])
                outBuf.putDouble(frArr[idx])
                outBuf.putDouble(amArr[idx])
                outBuf.putDouble(tmArr[idx])
                outBuf.putDouble(duArr[idx])
            }

            var i = 0
            var compactedAny = false
            while (i < count) {
                // Check if index i starts a periodic alternating-polarity DC toggle run on one channel
                if (flArr[i] == 0 && frArr[i] == 0.0 && duArr[i] == 0.0 && kotlin.math.abs(amArr[i]) > 0.01) {
                    val ch = chArr[i]
                    var j = i + 1
                    var dtSum = 0.0
                    var dtCount = 0
                    var absAmpSum = kotlin.math.abs(amArr[i])
                    var prevAmp = amArr[i]
                    var prevT = tmArr[i]

                    while (j < count) {
                        if (chArr[j] != ch || flArr[j] != 0 || frArr[j] != 0.0 || duArr[j] != 0.0) break
                        val curAmp = amArr[j]
                        if (curAmp * prevAmp >= 0.0) break // must alternate sign (+ / -)
                        val curAbs = kotlin.math.abs(curAmp)
                        val avgAbs = absAmpSum / (j - i)
                        if (kotlin.math.abs(curAbs - avgAbs) > avgAbs * 0.18 + 0.02) break
                        val dt = tmArr[j] - prevT
                        if (dt < 0.00004 || dt > 0.0065) break // 77 Hz .. 12.5 kHz square wave
                        if (dtCount > 0) {
                            val meanDt = dtSum / dtCount
                            if (kotlin.math.abs(dt - meanDt) > meanDt * 0.22) break
                        }
                        dtSum += dt
                        dtCount++
                        absAmpSum += curAbs
                        prevAmp = curAmp
                        prevT = tmArr[j]
                        j++
                    }

                    val runLen = j - i
                    if (runLen >= 4 && dtCount >= 3) {
                        val avgDt = dtSum / dtCount
                        val freqHz = 1.0 / (2.0 * avgDt)
                        val avgAbsAmp = absAmpSum / runLen
                        val startT = tmArr[i]
                        val durSec = (tmArr[j - 1] - startT) + avgDt
                        outBuf.putInt(ch)
                        outBuf.putInt(FLAG_SQUARE)
                        outBuf.putDouble(freqHz)
                        outBuf.putDouble(avgAbsAmp)
                        outBuf.putDouble(startT)
                        outBuf.putDouble(durSec)
                        compactedAny = true
                        i = j
                        continue
                    }
                }
                emitRaw(i)
                i++
            }

            if (!compactedAny) return packedEvents
            val outBytes = ByteArray(outBuf.position())
            System.arraycopy(outBuf.array(), 0, outBytes, 0, outBytes.size)
            return outBytes
        }

        fun encode(packedEvents: ByteArray): ByteArray {
            val compact = compactToggleStreams(packedEvents)
            if (compact.size <= COMPRESS_THRESHOLD_BYTES) {
                val out = ByteArray(compact.size + 1)
                out[0] = TAG_RAW
                System.arraycopy(compact, 0, out, 1, compact.size)
                return out
            }
            val deflater = java.util.zip.Deflater(java.util.zip.Deflater.BEST_SPEED)
            try {
                deflater.setInput(compact)
                deflater.finish()
                val baos = java.io.ByteArrayOutputStream(compact.size / 3 + 16)
                baos.write(TAG_DEFLATE.toInt())
                val buf = ByteArray(1024)
                while (!deflater.finished()) {
                    val n = deflater.deflate(buf)
                    if (n > 0) baos.write(buf, 0, n) else break
                }
                val compressed = baos.toByteArray()
                if (compressed.size < compact.size + 1) {
                    return compressed
                }
            } finally {
                deflater.end()
            }
            val raw = ByteArray(compact.size + 1)
            raw[0] = TAG_RAW
            System.arraycopy(compact, 0, raw, 1, compact.size)
            return raw
        }

        fun decode(wirePayload: ByteArray): ByteArray {
            if (wirePayload.size <= 1) return ByteArray(0)
            return when (wirePayload[0]) {
                TAG_RAW -> wirePayload.copyOfRange(1, wirePayload.size)
                TAG_DEFLATE -> {
                    val inflater = java.util.zip.Inflater()
                    try {
                        inflater.setInput(wirePayload, 1, wirePayload.size - 1)
                        val baos = java.io.ByteArrayOutputStream(wirePayload.size * 4)
                        val buf = ByteArray(2048)
                        while (!inflater.finished()) {
                            val n = inflater.inflate(buf)
                            if (n > 0) baos.write(buf, 0, n) else if (inflater.needsInput() || inflater.needsDictionary()) break
                        }
                        baos.toByteArray()
                    } catch (_: Throwable) {
                        ByteArray(0)
                    } finally {
                        inflater.end()
                    }
                }
                else -> ByteArray(0)
            }
        }
    }
}
