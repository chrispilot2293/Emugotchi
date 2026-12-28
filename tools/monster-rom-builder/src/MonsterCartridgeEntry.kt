package com.emugotchi.monster.rom

import com.brickemupy.android.cores.monster.MonsterRomCartridge
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.Calendar
import kotlin.math.pow

/**
 * Standalone external ROM implementation of Tamagotchi Monster (Devilgotchi Color).
 *
 * Compiled OUTSIDE the Android application into `TamagotchiMonster.bin` (MSTR container)
 * and dynamically loaded at runtime via `MonsterRomCore`.
 *
 * Emugotchi v3.5.3 Display & UX Overrides:
 *  - Skips language/sound splash and title screen, booting straight into live gameplay.
 *  - Renders ONLY the 128x128 color game screen and top/bottom status icons (strips all J2ME phone chrome/overlays).
 *  - Maps Devil shell 3-button layout directly to Monster controls (A=Navigate/Cycle, B=Confirm/Clock, C=Cancel/Back).
 */
class MonsterCartridgeEntry : MonsterRomCartridge {

    companion object {
        private const val MONSTER_VALUES = 49
        private const val MONSTER_GAME_VALUES = 11
        private const val MONSTER_TIMERS = 33
        private const val MONSTER_ACTORS = 4
        private const val MONSTER_STACK_DEPTH = 4
        private const val ACTOR_ANCHOR = 18 // LEFT | BOTTOM

        private const val PANEL_W = 128
        private const val PANEL_H = 128
        private const val ROOM_X = 0
        private const val ROOM_Y = 32
        private const val ROOM_W = 128
        private const val ROOM_H = 64

        private const val AUDIO_RATE = 44100
        private const val SAMPLES_PER_FRAME = AUDIO_RATE / 60 // 735
        private const val STATE_MAGIC = 0x4D535453 // "MSTS"
        private const val STATE_VER = 1
        private const val SAVE_MAGIC = 0x4D535631 // "MSV1"

        private val VALUE_BOUNDS = arrayOf(
            intArrayOf(0, 0, 1), intArrayOf(0, 0, 1), intArrayOf(1, 0, 1), intArrayOf(1, 0, 1),
            intArrayOf(0, 0, 1), intArrayOf(0, 0, 1), intArrayOf(0, 0, 5), intArrayOf(0, 0, 4),
            intArrayOf(0, 0, Int.MAX_VALUE), intArrayOf(0, Int.MIN_VALUE, Int.MAX_VALUE),
            intArrayOf(0, Int.MIN_VALUE, Int.MAX_VALUE), intArrayOf(0, 0, 12), intArrayOf(0, 0, 99),
            intArrayOf(0, 0, 4), intArrayOf(8, 0, 8), intArrayOf(0, 0, 8), intArrayOf(0, 0, 20),
            intArrayOf(0, 0, 20), intArrayOf(0, 0, 20), intArrayOf(1, 0, 1), intArrayOf(0, 0, 8),
            intArrayOf(0, 0, 10), intArrayOf(0, -5, 5), intArrayOf(0, 0, 10), intArrayOf(0, 0, 10),
            intArrayOf(0, 0, 1), intArrayOf(0, 0, 23), intArrayOf(0, 0, 23),
            intArrayOf(0, 0, Int.MAX_VALUE), intArrayOf(0, 0, Int.MAX_VALUE), intArrayOf(0, 0, Int.MAX_VALUE),
            intArrayOf(0, 0, Int.MAX_VALUE), intArrayOf(0, 0, Int.MAX_VALUE), intArrayOf(0, 0, Int.MAX_VALUE),
            intArrayOf(0, 0, 1), intArrayOf(0, 0, 2), intArrayOf(0, 0, 1), intArrayOf(0, 0, 1),
            intArrayOf(0, 0, 2), intArrayOf(0, -1, 1), intArrayOf(0, 0, Int.MAX_VALUE), intArrayOf(0, 0, 1),
            intArrayOf(0, 0, 4), intArrayOf(0, 0, 4), intArrayOf(0, 0, Int.MAX_VALUE), intArrayOf(0, 0, 4),
            intArrayOf(0, 0, 8), intArrayOf(0, 0, 23), intArrayOf(0, 0, 1)
        )

        // ae.r species profiles
        private val PROFILES = arrayOf(
            intArrayOf(8, 21, 3000, 1500, 4, 2400, 8, 6600, 7200, 2),
            intArrayOf(9, 21, 2400, 1800, 4, 2100, 12, 5400, 6000, 2),
            intArrayOf(9, 21, 3600, 1500, 6, 2700, 10, 5400, 6000, 3),
            intArrayOf(10, 23, 2400, 1200, 2, 1800, 14, 7200, 6000, 3),
            intArrayOf(9, 22, 4200, 1800, 4, 2700, 9, 5700, 8400, 3),
            intArrayOf(9, 21, 4200, 2100, 6, 3000, 7, 4800, 8400, 4),
            intArrayOf(11, 23, 3600, 1200, 1, 1800, 15, 7800, 6000, 4),
            intArrayOf(10, 22, 4200, 1500, 2, 2100, 9, 6000, 8400, 4),
            intArrayOf(8, 22, 4800, 2100, 6, 2700, 11, 4500, 8400, 4),
            intArrayOf(8, 20, 3600, 3000, 7, 3000, 3, 9000, 8400, 3),
            intArrayOf(10, 23, 4800, 1800, 1, 2400, 16, 9000, 6000, 4),
            intArrayOf(10, 21, 2400, 1800, 7, 2700, 14, 6300, 6000, 3)
        )

        // ae.w species pose lookup table (12 x 43)
        private val POSES = arrayOf(
            intArrayOf(0,1,2,2,3,4,0,2,0,7,7,6,2,6,2,2,8,2,8,5,261,9,10,13,14,8,15,11,12,11,9,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1),
            intArrayOf(0,1,2,3,4,5,0,3,0,10,266,8,9,8,9,12,11,12,11,6,7,13,14,18,19,20,16,17,16,4,15,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1),
            intArrayOf(0,1,2,3,4,5,1,6,0,7,263,1,6,1,262,9,8,9,8,4,260,10,267,15,16,13,11,14,5,12,13,17,18,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1),
            intArrayOf(1,0,2,3,4,5,0,3,1,7,263,0,6,0,6,8,9,8,9,4,260,10,11,16,17,8,9,14,15,12,13,-1,-1,-1,-1,-1,-1,-1,-1,18,19,21,20),
            intArrayOf(0,1,2,3,0,4,0,3,0,7,263,6,262,6,262,8,5,8,5,5,261,9,10,12,13,5,3,11,5,11,5,-1,-1,14,15,-1,-1,14,15,-1,-1,-1,-1),
            intArrayOf(0,1,-1,2,1,3,0,1,0,6,262,0,5,0,5,8,7,8,7,4,260,9,10,12,13,7,8,4,7,1,11,-1,-1,14,15,-1,-1,14,15,-1,-1,-1,-1),
            intArrayOf(0,1,-1,2,3,4,0,5,0,9,265,3,8,3,264,10,6,266,6,6,7,11,12,17,18,15,10,15,16,13,14,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1),
            intArrayOf(0,1,-1,2,3,4,3,5,0,7,8,0,2,0,2,10,9,10,9,6,262,11,12,16,17,18,0,14,15,0,13,-1,-1,19,20,-1,-1,-1,-1,-1,-1,21,22),
            intArrayOf(0,1,-1,2,3,4,5,3,0,8,264,3,7,3,7,9,6,9,6,6,262,10,11,13,14,15,9,6,5,3,12,9,3,-1,-1,16,17,-1,-1,-1,-1,-1,-1),
            intArrayOf(0,1,6,2,0,3,0,1,0,7,263,5,6,5,6,8,4,8,4,4,260,9,10,14,15,4,8,5,13,11,12,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1),
            intArrayOf(0,1,7,2,3,4,5,6,0,10,11,8,9,8,9,12,13,12,13,7,263,7,14,19,20,12,13,17,18,15,16,-1,-1,-1,-1,-1,-1,-1,-1,21,22,24,23),
            intArrayOf(0,1,-1,2,3,4,5,258,0,7,263,9,265,9,265,5,8,5,8,6,262,3,9,12,13,3,5,6,11,9,10,-1,-1,-1,-1,-1,-1,-1,-1,2,3,-1,-1)
        )
    }

    private class IndexedImage(
        val width: Int,
        val height: Int,
        val bits: Int,
        val stride: Int,
        val palette: ShortArray,
        val opaque: ByteArray,
        val indices: ByteArray
    )

    private class MonsterTimer {
        var startMs = 0L
        var durationMs = 0L
        var pausedMs = 0L
        var active = false
        var paused = false

        fun clear() {
            startMs = 0L; durationMs = 0L; pausedMs = 0L; active = false; paused = false
        }

        fun start(now: Long, duration: Long) {
            clear(); startMs = now; durationMs = duration; active = true
        }

        fun pause(now: Long) {
            if (active && !paused) { pausedMs = now; paused = true }
        }

        fun resume(now: Long) {
            if (active && paused) {
                startMs += (now - pausedMs)
                pausedMs = 0L; paused = false
            }
        }

        fun shiftStart(delta: Long) { startMs += delta; if (startMs < 0L) startMs = 0L }
        fun shiftPause(delta: Long) { pausedMs += delta; if (pausedMs < 0L) pausedMs = 0L }
        fun deadline(): Long = startMs + durationMs
        fun due(now: Long): Boolean {
            if (!active) return false
            val t = if (paused) pausedMs else now
            return durationMs <= (t - startMs)
        }

        fun copyFrom(o: MonsterTimer) {
            startMs = o.startMs; durationMs = o.durationMs; pausedMs = o.pausedMs
            active = o.active; paused = o.paused
        }

        fun restoreSaved(sStart: Long, sDur: Long, sPause: Long) {
            clear()
            if (sStart > 0L) {
                start(sStart, sDur)
                if (sPause > 0L) pause(sPause)
            }
        }
    }

    private class AnimState {
        var animation = -1
        var frame = 0
        var progress = 0
        var remaining = 0
        var loops = 0
        var flags = 0
        var active = false

        fun init() {
            animation = -1; frame = 0; progress = 0; remaining = 0; loops = 0; flags = 0; active = false
        }

        fun stop() { animation = -1; active = false }

        fun copyFrom(o: AnimState) {
            animation = o.animation; frame = o.frame; progress = o.progress
            remaining = o.remaining; loops = o.loops; flags = o.flags; active = o.active
        }
    }

    // ---- Resource data loaded from external .bin ----
    private var scripts: Array<ByteArray> = emptyArray()
    private var animBank: ByteArray = ByteArray(0)
    private var animCount = 0
    private val images = arrayOfNulls<IndexedImage>(378)
    private var midiTracks: Array<ByteArray> = emptyArray()

    // ---- Live Game State ----
    private val values = IntArray(MONSTER_VALUES)
    private val timers = Array(MONSTER_TIMERS) { MonsterTimer() }
    private val cpValues = IntArray(MONSTER_VALUES)
    private val cpTimers = Array(MONSTER_TIMERS) { MonsterTimer() }

    private var rngState = 0L

    // VM stack
    private val stackScript = IntArray(MONSTER_STACK_DEPTH)
    private val stackPc = IntArray(MONSTER_STACK_DEPTH)
    private var vmDepth = 0
    private var vmFault = false

    // Actors & Presentation
    private val actorX = IntArray(MONSTER_ACTORS)
    private val actorY = IntArray(MONSTER_ACTORS)
    private val actorOriginX = IntArray(MONSTER_ACTORS)
    private val actorOriginY = IntArray(MONSTER_ACTORS)
    private val actors = Array(MONSTER_ACTORS) { AnimState() }
    private val actorSlots = Array(MONSTER_ACTORS) { IntArray(10) }

    // Loop & Foreground
    private var loopMode = 4
    private var loopReturnMode = 0
    private var loopSelection = -1
    private var loopPrevSelection = -1
    private var clockX = ROOM_X + ROOM_W
    private var clockStep = ROOM_W / 8
    private var clockPhase = 0
    private var fgFlags = 0
    private var fgCountdown = 0
    private var fgPage = 0

    // Clock & Timing (10 Hz game ticks -> every 6 video frames at 60 Hz)
    private var curNowMs = 0L
    private var curHour = 12
    private var curMinute = 0
    private var curSecond = 0
    private var prevNowMs = 0L
    private var subFrameAcc = 0
    private var prevBtnMask = 0
    private val keyQueue = IntArray(16)
    private var keyHead = 0
    private var keyTail = 0
    private var curInput = -1
    private var curHeld = 0
    private var inputCleared = false

    // Rendering buffer (128x128 RGB565)
    private val surface = ShortArray(PANEL_W * PANEL_H)
    private var clipX = 0
    private var clipY = 0
    private var clipW = PANEL_W
    private var clipH = PANEL_H

    // Lightweight SMF MIDI PCM synthesizer
    private var queuedSound = -1
    private var loopingSound = -1
    private val midiPlayer = SimpleMidiSynth()
    private val pcmOut = ShortArray(SAMPLES_PER_FRAME)

    override val panelWidth: Int = PANEL_W
    override val panelHeight: Int = PANEL_H
    override val sampleRate: Int = AUDIO_RATE

    override fun init(
        resourceBlob: ByteArray,
        savBytes: ByteArray?,
        nowMs: Long,
        hour: Int,
        minute: Int,
        second: Int
    ) {
        parseResources(resourceBlob)
        initStateDefaults()
        if (savBytes != null && savBytes.isNotEmpty()) {
            loadSaveBlob(savBytes)
        }
        // Always skip language/title screens and keep English + sound active
        stateSet(5, 1)
        stateSet(6, 0)
        stateSet(4, 0)
        rngSeed(nowMs xor 0x5A3C9E17L)
        launchSession(nowMs, hour, minute, second)
    }

    override fun reset(nowMs: Long, hour: Int, minute: Int, second: Int) {
        initStateDefaults()
        stateSet(5, 1)
        stateSet(6, 0)
        stateSet(4, 0)
        rngSeed(nowMs xor 0x13579BDFL)
        midiPlayer.stop()
        queuedSound = -1
        loopingSound = -1
        launchSession(nowMs, hour, minute, second)
    }

    private fun parseResources(blob: ByteArray) {
        val inp = DataInputStream(ByteArrayInputStream(blob))
        val scriptCount = inp.readUnsignedShort()
        scripts = Array(scriptCount) {
            val len = inp.readInt()
            ByteArray(len).also { inp.readFully(it) }
        }
        val animLen = inp.readInt()
        animBank = ByteArray(animLen).also { inp.readFully(it) }
        animCount = if (animBank.size >= 2) {
            ((animBank[0].toInt() and 0xFF) or ((animBank[1].toInt() and 0xFF) shl 8)) / 2
        } else 0

        images.fill(null)
        val imgCount = inp.readUnsignedShort()
        for (k in 0 until imgCount) {
            val slot = inp.readUnsignedShort()
            val w = inp.readUnsignedShort()
            val h = inp.readUnsignedShort()
            val bits = inp.readUnsignedByte()
            val stride = inp.readUnsignedShort()
            val colors = inp.readUnsignedShort()
            val pal = ShortArray(colors) { inp.readShort() }
            val opqLen = inp.readUnsignedShort()
            val opq = ByteArray(opqLen).also { inp.readFully(it) }
            val idxLen = inp.readInt()
            val idx = ByteArray(idxLen).also { inp.readFully(it) }
            if (slot in images.indices) {
                images[slot] = IndexedImage(w, h, bits, stride, pal, opq, idx)
            }
        }
        val midiCount = inp.readUnsignedShort()
        midiTracks = Array(midiCount) {
            val len = inp.readInt()
            ByteArray(len).also { inp.readFully(it) }
        }
    }

    // ---- State & RNG helpers ----
    private fun initStateDefaults() {
        for (i in 0 until MONSTER_VALUES) values[i] = VALUE_BOUNDS[i][0]
        for (t in timers) t.clear()
    }

    private fun stateSet(i: Int, raw: Int) {
        if (i !in 0 until MONSTER_VALUES) return
        val b = VALUE_BOUNDS[i]
        values[i] = raw.coerceIn(b[1], b[2])
    }

    private fun stateAdd(i: Int, delta: Int) {
        if (i !in 0 until MONSTER_VALUES) return
        stateSet(i, values[i] + delta)
    }

    private fun stateReset(i: Int) {
        if (i in 0 until MONSTER_VALUES) stateSet(i, VALUE_BOUNDS[i][0])
    }

    private fun captureCheckpoint() {
        System.arraycopy(values, 0, cpValues, 0, MONSTER_VALUES)
        for (i in 0 until MONSTER_TIMERS) cpTimers[i].copyFrom(timers[i])
    }

    private fun lastTime(): Long =
        ((values[9].toLong() and 0xFFFFFFFFL) shl 32) or (values[10].toLong() and 0xFFFFFFFFL)

    private fun setLastTime(now: Long) {
        values[9] = (now ushr 32).toInt()
        values[10] = now.toInt()
    }

    private fun rngSeed(seed: Long) {
        rngState = (seed xor 0x5DEECE66DL) and 0xFFFFFFFFFFFFL
    }

    private fun rngMod(bound: Int): Int {
        val b = if (bound > 0) bound else 1
        rngState = (rngState * 0x5DEECE66DL + 11L) and 0xFFFFFFFFFFFFL
        val next = (rngState ushr 17).toInt() and 0x7FFFFFFF
        return next % b
    }

    private fun clockUntilMs(h: Int, m: Int, s: Int): Long {
        var delta = (h - curHour) * 3600 + (m - curMinute) * 60 + (s - curSecond)
        if (delta <= 0) delta += 86400
        return delta.toLong() * 1000L
    }

    private fun scheduleTimer(id: Int, arg: Long) {
        if (id !in 0 until MONSTER_TIMERS) return
        val duration = if (arg >= 0L) {
            arg * 1000L
        } else {
            when (id) {
                14 -> arg + (values[23] + values[21] + 10 - values[16]).toLong() * 300L
                11 -> arg + (values[13] - 2 + values[14] / 2 - 2).toLong() * 300L
                16 -> arg + (values[14] / 2 - 2 + values[22]).toLong() * 300L
                6 -> clockUntilMs(values[26], 0, 0)
                7 -> clockUntilMs(values[27], 0, 0)
                8 -> 259_200_000L
                18 -> {
                    var h = curHour
                    if ((h and 1) != 0) h = (h + 1) % 24 else if (curMinute >= 30) h = (h + 2) % 24
                    clockUntilMs(h, 30, 0)
                }
                30 -> {
                    var h = (curHour + 1) % 24
                    if ((h and 1) != 0) h = (h + 1) % 24
                    clockUntilMs(h, 0, 0)
                }
                31 -> clockUntilMs((curHour + 1) % 24, 0, 0)
                2, 3, 4, 5 -> 43_200_000L
                else -> arg
            }
        }
        timers[id].start(curNowMs, duration)
    }

    private fun dueTimer(now: Long): Int {
        var selected = -1
        var mostOverdue = 0L
        for (id in 32 downTo 2) {
            val t = timers[id]
            if (!t.active || t.paused || !t.due(now)) continue
            val late = now - t.deadline()
            if (late < mostOverdue) continue
            mostOverdue = late
            selected = id
        }
        return selected
    }

    private fun eventGap(now: Long, ceiling: Long): Long {
        var best = ceiling
        for (id in 2 until MONSTER_TIMERS) {
            val t = timers[id]
            if (!t.active || t.paused) continue
            val delta = t.deadline() - now
            if (delta < best) best = delta
        }
        return best
    }

    private fun configureCharacter(): Boolean {
        val sp = values[11]
        if (sp !in PROFILES.indices) return false
        val p = PROFILES[sp]
        stateSet(26, p[0]); stateSet(27, p[1])
        stateSet(28, p[2]); stateSet(29, p[3])
        stateSet(31, p[5]); stateSet(32, p[7])
        stateSet(30, p[8]); stateSet(33, p[9] * 86400)
        stateSet(15, p[4]); stateSet(17, p[6])
        if (values[14] >= values[15]) stateSet(14, values[15])
        if (values[16] < values[17]) stateSet(16, values[17])
        return true
    }

    // ---- Animation Bank ----
    private fun animRecordOffset(animation: Int, frame: Int): Int {
        if (animation < 0 || animation >= animCount) return -1
        val table = animCount * 2
        if (table > animBank.size) return -1
        var p = (animBank[animation * 2].toInt() and 0xFF) or
            ((animBank[animation * 2 + 1].toInt() and 0xFF) shl 8)
        var i = 0
        while (true) {
            if (p < table || p + 3 > animBank.size) return -1
            if (i >= frame) {
                if (animBank[p].toInt() > 0) {
                    val cnt = animBank[p + 1].toInt() and 0xFF
                    if (cnt > 127 || p + 3 + cnt * 8 > animBank.size) return -1
                }
                return p
            }
            val cnt = animBank[p + 1].toInt() and 0xFF
            if (cnt > 127 || p + 3 + cnt * 8 > animBank.size) return -1
            p += 3 + cnt * 8
            i++
        }
    }

    private fun animSelect(a: AnimState, animation: Int): Boolean {
        val off = animRecordOffset(animation, 0)
        if (off < 0) return false
        a.animation = animation
        a.frame = 0; a.progress = 0; a.loops = 0; a.flags = 0
        val s = animBank[off + 2].toInt()
        a.remaining = animBank[off].toInt()
        if (s in 0..25) queueSound(if (s == 0) 0 else 4096 + s)
        return true
    }

    private fun animTick(a: AnimState) {
        if (!a.active || (a.flags and 3) != 0) return
        if (a.remaining > 0) a.remaining--
        if (a.remaining == 0) {
            a.frame++
            a.progress++
            val off = animRecordOffset(a.animation, a.frame)
            if (off < 0) { a.stop(); return }
            val code = animBank[off].toInt()
            when {
                code > 0 -> {
                    a.remaining = code
                    val s = animBank[off + 2].toInt()
                    if (s in 0..25) queueSound(if (s == 0) 0 else 4096 + s)
                }
                code == -2 -> {
                    a.frame--; a.progress--; a.flags = a.flags or 1
                }
                code == -3 -> {
                    a.loops++
                    if (a.loops == animBank[off + 2].toInt()) {
                        a.frame--; a.progress--; a.flags = a.flags or 1
                    } else {
                        a.frame = animBank[off + 1].toInt()
                        val o2 = animRecordOffset(a.animation, a.frame)
                        if (o2 >= 0) {
                            a.remaining = animBank[o2].toInt()
                            val s = animBank[o2 + 2].toInt()
                            if (s in 0..25) queueSound(if (s == 0) 0 else 4096 + s)
                        }
                    }
                }
                else -> a.stop()
            }
        }
    }

    // ---- Audio Queue ----
    private fun queueSound(n: Int) {
        if (n == -2) {
            midiPlayer.stop()
            queuedSound = -1
            loopingSound = -1
        } else if (n >= 0 && (queuedSound < 0 || ((n ushr 8) and 15) <= ((queuedSound ushr 8) and 15))) {
            queuedSound = n
        }
    }

    private fun flushSound() {
        if (values[2] != 0 && queuedSound >= 0) {
            val n = queuedSound
            midiPlayer.stop()
            val idx = n and 255
            val loop = (n and 4096) == 0
            if (idx in midiTracks.indices) {
                midiPlayer.play(midiTracks[idx], loop)
                loopingSound = if (loop) n else -1
            }
        }
        queuedSound = -1
    }

    // ---- Session Launch & Bounded Offline Recovery ----
    private fun launchSession(nowMs: Long, hour: Int, minute: Int, second: Int) {
        curNowMs = nowMs; curHour = hour; curMinute = minute; curSecond = second
        prevNowMs = nowMs
        if (values[0] == 0) {
            stateSet(0, 1)
            stateSet(1, 1)
            setLastTime(nowMs)
        }
        // Prepare actors & room
        vmDepth = 0; vmFault = false
        loopReturnMode = 0; loopMode = 4
        loopSelection = -1; loopPrevSelection = -1
        fgFlags = 0; fgCountdown = 0; fgPage = 0
        for (i in 0 until MONSTER_ACTORS) {
            val ax = ROOM_X + ROOM_W / 2
            val ay = ROOM_Y + ROOM_H
            actorX[i] = ax; actorY[i] = ay; actorOriginX[i] = ax; actorOriginY[i] = ay
            actors[i].init()
            animSelect(actors[i], 57)
            actors[i].active = true
            actorSlots[i].fill(0)
        }
        val existingPet = (values[1] == 0)
        if (existingPet) {
            runOfflineRecovery(nowMs)
        }
        curNowMs = nowMs; curHour = hour; curMinute = minute; curSecond = second
        captureCheckpoint()
        vmBegin(if (existingPet) 10 else 7)
        timers[0].start(curNowMs, 20_000L)
        keyHead = 0; keyTail = 0; curInput = -1; curHeld = 0
        renderRoom()
    }

    private fun runOfflineRecovery(targetMs: Long) {
        var cursor = lastTime()
        if (cursor > targetMs) {
            val delta = targetMs - cursor
            for (t in timers) { t.shiftStart(delta); t.shiftPause(delta) }
            setLastTime(lastTime() + delta)
            cursor = targetMs
            runOfflineScript(29, cursor)
        }
        var guard = 0
        while (cursor < targetMs && values[35] == 0 && guard < 256) {
            guard++
            val t = dueTimer(cursor)
            if (t >= 0) {
                runOfflineScript(28 + t, cursor)
            }
            val gap = eventGap(cursor, targetMs)
            if (gap <= 0L) break
            cursor += gap
        }
        setLastTime(targetMs)
    }

    private fun runOfflineScript(scriptId: Int, atMs: Long) {
        val cal = Calendar.getInstance().apply { timeInMillis = atMs }
        curNowMs = atMs
        curHour = cal.get(Calendar.HOUR_OF_DAY)
        curMinute = cal.get(Calendar.MINUTE)
        curSecond = cal.get(Calendar.SECOND)
        fgFlags = 0; fgCountdown = 0
        if (!vmBegin(scriptId)) return
        var budget = 10_000
        while (vmDepth > 0 && budget-- > 0 && !vmFault) {
            val rc = stepVm(offline = true)
            if (rc != 1 && rc != 2) break
        }
        vmDepth = 0
    }

    // ---- VM Engine ----
    private fun vmBegin(entry: Int): Boolean {
        vmDepth = 0; vmFault = false
        if (entry !in scripts.indices) { vmFault = true; return false }
        stackScript[0] = entry
        stackPc[0] = 0
        vmDepth = 1
        return true
    }

    private fun u16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun s16(b: ByteArray, off: Int): Int = u16(b, off).toShort().toInt()

    // Returns: 0=DONE, 1=PROGRESS, 2=ENTER, 3=WAIT, 4=YIELD, -1=FAULT
    private fun stepVm(offline: Boolean): Int {
        if (vmFault) return -1
        if (vmDepth <= 0) return 0
        val depthIdx = vmDepth - 1
        val scId = stackScript[depthIdx]
        val pc = stackPc[depthIdx]
        val code = scripts[scId]
        if (pc < 0 || pc + 2 > code.size) { vmFault = true; return -1 }
        val op = u16(code, pc)
        val argc = op % 100
        if (argc > 4 || pc + 2 * (1 + argc) > code.size) { vmFault = true; return -1 }
        val a0 = if (argc > 0) s16(code, pc + 2) else 0
        val a1 = if (argc > 1) s16(code, pc + 4) else 0
        val a2 = if (argc > 2) s16(code, pc + 6) else 0
        val a3 = if (argc > 3) s16(code, pc + 8) else 0
        var next = pc + 2 * (1 + argc)

        when (op) {
            3402 -> stateSet(a0, rngMod(if (a1 > 0) a1 else 1))
            4601 -> {
                val lhs = 10 + (values[16] + values[21]) / 3
                if (lhs > rngMod(100)) next = a0
            }
            5000 -> if (!configureCharacter()) { vmFault = true; return -1 }
            2002 -> scheduleTimer(a0, a1.toLong())
            2202 -> scheduleTimer(a0, if (a1 in 0 until MONSTER_VALUES) values[a1].toLong() else 0L)
            2104 -> scheduleTimer(a0, clockUntilMs(a1, a2, a3) / 1000L)
            3002 -> stateSet(a0, a1)
            3102 -> if (a1 in 0 until MONSTER_VALUES) stateSet(a0, values[a1])
            3202 -> stateAdd(a0, a1)
            3302 -> if (a1 in 0 until MONSTER_VALUES) stateAdd(a0, values[a1])
            2601 -> stateSet(a0, curHour)
            3501 -> if (a0 < 0) {
                for (i in MONSTER_GAME_VALUES until MONSTER_VALUES) stateReset(i)
            } else stateReset(a0)
            2301 -> if (a0 in 0 until MONSTER_TIMERS) timers[a0].resume(curNowMs)
            2401 -> if (a0 in 0 until MONSTER_TIMERS) timers[a0].pause(curNowMs)
            2501 -> if (a0 < 0) {
                for (i in 2 until MONSTER_TIMERS) timers[i].clear()
            } else if (a0 in 0 until MONSTER_TIMERS) timers[a0].clear()
            4004, 4104, 4204 -> {
                val lhs = if (op == 4204) (if (timers[a0].active) 1 else 0) else values[a0]
                val rhs = if (op == 4104) values[a2] else a2
                val ok = when (a1) {
                    0 -> lhs == rhs
                    1 -> lhs != rhs
                    2 -> lhs > rhs
                    3 -> lhs < rhs
                    else -> false
                }
                if (ok) next = a3
            }
            9801 -> next = a0
            9601 -> {
                if (a0 !in scripts.indices || vmDepth >= MONSTER_STACK_DEPTH) { vmFault = true; return -1 }
                stackPc[depthIdx] = next
                stackScript[vmDepth] = a0
                stackPc[vmDepth] = 0
                vmDepth++
                return 2
            }
            9900 -> {
                vmDepth--
                return if (vmDepth > 0) 2 else 0
            }
            8002 -> Unit // UI softkey hint ignored in screen-only mode
            1203 -> {
                actorX[a0] = (a1 * 512) / 256
                actorY[a0] = (a2 * 512) / 256
            }
            1303 -> {
                actorX[a0] += (a1 * 512) / 256
                actorY[a0] += (a2 * 512) / 256
            }
            1401 -> {
                actorX[a0] = actorOriginX[a0]
                actorY[a0] = actorOriginY[a0]
            }
            1002 -> if (!offline) {
                val sp = values[11]
                val animId = if (a1 == 0) sp else a1
                if (!animSelect(actors[a0], animId)) { vmFault = true; return -1 }
                actorSlots[a0][0] = 78 + sp * 25
                if (values[41] >= 0) actorSlots[a0][1] = 19 + values[41] * 4
                if (animId == 15 || animId == 17) {
                    for (i in 0 until 8) actorSlots[a0][2 + i] = if (values[20] <= i) 10 else 27
                }
            }
            1104 -> if (!offline) {
                val act = actors[a0]
                val finished = (act.flags and 1) != 0 || (a1 >= 0 && a1 <= act.progress)
                if (!finished) {
                    if (curInput == 3 && a3 != 0) {
                        if (a2 >= 0) next = a2
                        queueSound(4102)
                        clearInput()
                    } else {
                        return 3
                    }
                }
            }
            4302 -> {
                if ((fgFlags and 1) == 0) {
                    clearInput(); stateSet(40, a0); stateSet(39, a1)
                    timers[0].start(curNowMs, 20_000L); fgFlags = fgFlags or 1
                }
                var done = false
                if (curInput == 1 || curInput == 17 || curInput == 19) {
                    queueSound(4102); clearInput(); stateSet(39, values[39] xor 1)
                }
                if (curInput == 2 || curInput == 20) { queueSound(4102); done = true }
                if (curInput == 3 || curInput == 21 || timers[0].due(curNowMs)) {
                    if (curInput == 3 || curInput == 21) queueSound(4102)
                    stateSet(39, -1); done = true
                }
                if (!done) return 3
                clearInput(); fgFlags = fgFlags and 1.inv()
            }
            4400 -> {
                if ((fgFlags and 8) == 0) { timers[0].start(curNowMs, 20_000L); fgFlags = fgFlags or 8 }
                var done = false
                if (curInput == 1 || curInput == 16) { queueSound(4102); stateSet(39, 0); done = true }
                if (curInput == 2 || curInput == 18) { queueSound(4102); stateSet(39, 1); done = true }
                if (curInput == 3 || curInput == 21 || timers[0].due(curNowMs)) {
                    if (curInput == 3 || curInput == 21) queueSound(4102)
                    stateSet(39, -1); done = true
                }
                if (!done) return 3
                clearInput(); fgFlags = fgFlags and 8.inv()
            }
            4500 -> {
                var done = false
                if (actors[1].frame in 6..9) {
                    val n = actors[2].frame
                    if ((n in 6..10 && values[39] != 0) ||
                        ((n in 0..2 || n in 14..15) && values[39] == 0)
                    ) {
                        queueSound(4102); stateAdd(42, 1); done = true
                    }
                } else if ((actors[1].flags and 1) != 0) done = true
                if (!done) return 3
                stackPc[depthIdx] = next
                return 4
            }
            5102 -> {
                if ((fgFlags and 4) == 0) {
                    fgCountdown = a0
                    queueSound(if (a1 != 0) 4107 else 4108)
                    fgFlags = fgFlags or 4
                }
                fgCountdown--
                if (fgCountdown >= 0) return 3
                fgFlags = fgFlags and 4.inv(); fgCountdown = 0
            }
            5200 -> {
                if ((fgFlags and 2) == 0) { timers[0].start(curNowMs, 20_000L); fgFlags = fgFlags or 2 }
                if (!stepHealthPage()) return 3
                fgFlags = fgFlags and 2.inv()
                stackPc[depthIdx] = next
                return 4
            }
            8101 -> Unit // vibrate
            8202 -> if (!offline) {
                queueSound(if (a0 < 0) -2 else if (a0 == 0) 0 else 4096 + a0)
                if (a1 != 0) { stackPc[depthIdx] = next; return 4 }
            }
            9702 -> if (!offline) {
                if ((fgFlags and 16) == 0) { fgCountdown = a0; fgFlags = fgFlags or 16 }
                fgCountdown--
                if (fgCountdown >= 0 && !(curInput == 3 && a1 != 0)) return 3
                fgFlags = fgFlags and 16.inv(); fgCountdown = 0
            }
            else -> { vmFault = true; return -1 }
        }
        stackPc[depthIdx] = next
        return 1
    }

    private fun stepHealthPage(): Boolean {
        val inp = curInput
        if (values[35] == 2) {
            if (inp == 18 || inp == 3 || inp == 2) {
                queueSound(4102)
                do { fgPage++ } while (fgPage == 1 || fgPage == 2)
            }
            if (inp == 16 || inp == 1) {
                queueSound(4102)
                do { fgPage-- } while (fgPage == 1 || fgPage == 2)
            }
            return fgPage < 0 || fgPage >= 4
        } else {
            if (inp == 2 || inp == 18 || inp == 19 || inp == 20) {
                queueSound(4102); fgPage = (fgPage + 1) % 4
            }
            if (inp == 1 || inp == 16 || inp == 17) {
                queueSound(4102); fgPage = (fgPage + 3) % 4
            }
        }
        if (inp == 3 || inp == 21) { clearInput(); queueSound(4102); return true }
        return timers[0].due(curNowMs)
    }

    private fun clearInput() {
        curInput = -1; curHeld = 0; inputCleared = true
        keyHead = 0; keyTail = 0
    }

    private fun startScript(id: Int): Boolean {
        fgCountdown = 0; fgFlags = 0
        captureCheckpoint()
        return vmBegin(id)
    }

    private fun runVmSlice(): Boolean {
        var budget = 10_000
        while (budget-- > 0) {
            val rc = stepVm(offline = false)
            if (rc == 0 || rc == 3 || rc == 4) return vmDepth == 0
            if (rc < 0) return false
        }
        return vmDepth == 0
    }

    private fun tickGame() {
        val interactiveNow = when {
            values[34] == 0 && values[35] == 0 -> false
            loopMode == 4 && (fgFlags and 0x0B) == 0 -> false
            else -> true
        }
        val key = if (keyHead != keyTail) {
            val k = keyQueue[keyHead]
            keyHead = (keyHead + 1) % keyQueue.size
            if (interactiveNow) k else -1
        } else -1
        curInput = key
        inputCleared = false

        if (curInput != -1) timers[0].start(curNowMs, 20_000L)

        if (loopMode != 4) {
            val t = dueTimer(curNowMs)
            if (t >= 0) {
                startScript(28 + t)
                loopReturnMode = loopMode
                loopMode = 4
            }
        }

        when (loopMode) {
            0 -> {
                if (values[35] == 0 && values[34] != 0) {
                    if (curInput == 1) {
                        loopSelection = 0
                        queueSound(4102)
                        loopMode = 1
                    } else if (curInput == 2) {
                        stateSet(48, 1); clearInput(); queueSound(4102)
                        clockStep = ROOM_W / 8; clockX = ROOM_X + ROOM_W
                        clockPhase = 0; loopMode = 2
                    }
                }
                if (values[35] == 1 && (curInput == 1 || curInput == 2)) {
                    clearInput(); queueSound(4102)
                    startScript(9)
                    loopReturnMode = loopMode; loopMode = 4
                }
                if (values[35] == 2) {
                    val page = if (curInput == 1) 3 else if (curInput == 3 || curInput == 2) 0 else -1
                    if (page >= 0) {
                        queuedSound = -1; clearInput()
                        startScript(0)
                        fgPage = page; loopReturnMode = loopMode; loopMode = 4
                    }
                }
            }
            1 -> {
                if (curInput == 2) {
                    queuedSound = -1; fgPage = 0
                    startScript(loopSelection)
                    loopReturnMode = loopMode; loopMode = 4
                } else {
                    loopPrevSelection = loopSelection
                    if (curInput == 1) loopSelection++
                    if (loopSelection != loopPrevSelection) {
                        if (loopSelection < 0 || loopSelection > 6) loopMode = 0
                        queueSound(4102)
                    } else if (curInput == 3 || timers[0].due(curNowMs)) {
                        if (curInput == 3) queueSound(4102)
                        loopMode = 0
                    }
                    if (loopMode != 1) {
                        clearInput(); timers[0].start(curNowMs, 20_000L)
                        loopSelection = -1; loopPrevSelection = -1
                    }
                }
            }
            2 -> {
                val old = clockX
                when (clockPhase) {
                    0 -> {
                        clockX -= clockStep
                        if (clockX <= ROOM_X) { clockX = ROOM_X; clockPhase = 1 }
                    }
                    1 -> {
                        if (curInput == 2 || curInput == 3) {
                            clearInput(); queueSound(4102); clockPhase = 2
                        }
                    }
                    2 -> {
                        clockX += clockStep
                        if (clockX >= ROOM_X + ROOM_W) { clockX = ROOM_X + ROOM_W; clockPhase = 3 }
                    }
                }
                val dx = clockX - old
                for (i in 0 until MONSTER_ACTORS) actorX[i] += dx
                if (clockPhase == 3) {
                    stateSet(48, 0)
                    startScript(10)
                    loopReturnMode = 0; loopMode = 4
                }
            }
            4 -> {
                val done = runVmSlice()
                if (done) {
                    clearInput(); timers[0].start(curNowMs, 20_000L); setLastTime(curNowMs)
                    captureCheckpoint()
                    if (values[35] > 0) {
                        stateSet(48, 0); loopSelection = -1; loopPrevSelection = -1; loopReturnMode = 0
                    }
                    if (loopReturnMode == 0 || loopReturnMode == 2) {
                        loopSelection = -1; loopPrevSelection = -1
                    }
                    loopMode = loopReturnMode; loopReturnMode = -1
                }
            }
        }

        for (i in 0 until MONSTER_ACTORS) animTick(actors[i])
        flushSound()
        prevNowMs = curNowMs
    }

    // ---- 128x128 Screen-and-Icons-Only Renderer ----
    private fun anchorPos(p: Int, size: Int, flags: Int, endBit: Int, midBit: Int): Int {
        var r = p
        if ((flags and endBit) != 0) r -= size
        if ((flags and midBit) != 0) r -= size / 2
        return r
    }

    private fun resetClip() { clipX = 0; clipY = 0; clipW = PANEL_W; clipH = PANEL_H }

    private fun blit(im: IndexedImage, x: Int, y: Int, flip: Int) {
        val rightEdge = clipX + clipW
        val bottomEdge = clipY + clipH
        if (x >= rightEdge || y >= bottomEdge || x <= -im.width || y <= -im.height) return
        val left = if (x > clipX) x else clipX
        val top = if (y > clipY) y else clipY
        val right = minOf(x + im.width, rightEdge)
        val bottom = minOf(y + im.height, bottomEdge)
        val bits = im.bits
        val mask = (1 shl bits) - 1
        val pal = im.palette
        val opq = im.opaque
        val idxData = im.indices
        val stride = im.stride
        for (dy in top until bottom) {
            val sy = if ((flip and 1) != 0) (im.height - 1 - (dy - y)) else (dy - y)
            val rowOff = sy * stride
            val dstOff = dy * PANEL_W
            for (dx in left until right) {
                val sx = if ((flip and 2) != 0) (im.width - 1 - (dx - x)) else (dx - x)
                val bitPos = sx * bits
                val b = idxData[rowOff + (bitPos ushr 3)].toInt() and 0xFF
                val cIdx = (b ushr (8 - bits - (bitPos and 7))) and mask
                if (cIdx < pal.size && ((opq[cIdx ushr 3].toInt() and (128 ushr (cIdx and 7))) != 0)) {
                    surface[dstOff + dx] = pal[cIdx]
                }
            }
        }
    }

    private fun drawImage(im: IndexedImage?, x: Int, y: Int, flags: Int) {
        if (im == null) return
        blit(im, anchorPos(x, im.width, flags, 32, 64), anchorPos(y, im.height, flags, 2, 4), 0)
    }

    private fun drawCrop(im: IndexedImage?, sxIn: Int, syIn: Int, wIn: Int, hIn: Int, xIn: Int, yIn: Int, flags: Int) {
        if (im == null) return
        val sx = sxIn.coerceAtLeast(0)
        val sy = syIn.coerceAtLeast(0)
        val w = minOf(wIn, im.width - sx)
        val h = minOf(hIn, im.height - sy)
        if (w <= 0 || h <= 0) return
        val x = anchorPos(xIn, w, flags, 32, 64)
        val y = anchorPos(yIn, h, flags, 2, 4)
        val r = x + w; val b = y + h
        if (x >= PANEL_W || y >= PANEL_H || r <= 0 || b <= 0) return
        val oldX = clipX; val oldY = clipY; val oldW = clipW; val oldH = clipH
        clipX = x.coerceAtLeast(0)
        clipY = y.coerceAtLeast(0)
        clipW = minOf(r, PANEL_W) - clipX
        clipH = minOf(b, PANEL_H) - clipY
        blit(im, x - sx, y - sy, 0)
        clipX = oldX; clipY = oldY; clipW = oldW; clipH = oldH
    }

    private fun drawActor(idx: Int) {
        val a = actors[idx]
        if (!a.active || (a.flags and 2) != 0 || ((a.flags and 32) != 0 && (a.remaining and 1) != 0)) return
        val recOff = animRecordOffset(a.animation, a.frame)
        if (recOff < 0) return
        val b0 = animBank[recOff].toInt() and 0xFF
        if (b0 == 0 || b0 >= 128) return
        val sprites = animBank[recOff + 1].toInt() and 0xFF
        var p = recOff + 3
        val slots = actorSlots[idx]
        for (i in 0 until sprites) {
            var imgId = s16(animBank, p)
            val r6 = animBank[p + 6].toInt() and 0xFF
            val r7 = animBank[p + 7].toInt() and 0xFF
            var flip = (if ((r6 and 2) != 0) 1 else 0) or (if ((r6 and 1) != 0) 2 else 0)
            if (flip == 2 && (animBank[p].toInt() and 0xFF) == 46) return
            if (r7 <= 9) {
                val base = slots[r7]
                if (base in 78 until 378) {
                    val sp = (base - 78) / 25
                    if (sp in POSES.indices && imgId in 0 until 43) {
                        val pose = POSES[sp][imgId]
                        if (pose < 0) { p += 8; continue }
                        imgId = pose and 255
                        if ((pose ushr 8) != 0) flip = flip xor 2
                    }
                }
                imgId = ((imgId + base) and 0xFFFF).toShort().toInt()
            }
            if (imgId in images.indices && imgId != 10 && imgId != 11) {
                val im = images[imgId]
                if (im != null) {
                    val sx = (s16(animBank, p + 2) * 512) / 256 + actorX[idx]
                    val sy = (s16(animBank, p + 4) * 512) / 256 + actorY[idx]
                    val cx = anchorPos(sx, im.width, ACTOR_ANCHOR, 32, 64)
                    val cy = anchorPos(sy, im.height, ACTOR_ANCHOR, 2, 4)
                    if (cx + im.width >= 0 && cx <= PANEL_W && cy + im.height >= 0 && cy <= PANEL_H) {
                        blit(im, cx, cy, flip)
                    }
                }
            }
            p += 8
        }
    }

    private fun drawDigits(im: IndexedImage?, value: Int, count: Int, xIn: Int, yIn: Int, gap: Int, right: Boolean, zero: Boolean) {
        if (im == null) return
        val w = im.width / 5; val h = im.height / 2
        var power = if (count == 3) 100 else 10
        var visible = zero
        val y = yIn - h
        val x = if (right) xIn - (w + gap) * count else xIn
        for (i in 0 until count) {
            val digit = (value / power) % 10
            if (digit != 0 || i == count - 1) visible = true
            if (visible) drawCrop(im, w * (digit % 5), h * (digit / 5), w, h, x + (w + gap) * i, y, 17)
            power /= 10
        }
    }

    private fun drawForegroundOverlay() {
        if ((fgFlags and 7) == 0) return
        val two = 4; val neg = -4; val six = 12; val five = 10; val forty8 = 96
        if ((fgFlags and 1) != 0) {
            val promptImg = values[40]
            val cursor = images[34]
            if (cursor != null && promptImg in images.indices) {
                drawImage(images[promptImg], ROOM_X + cursor.width, ROOM_Y, 17)
                drawImage(cursor, ROOM_X, ROOM_Y + (ROOM_H / 2) * values[39], 17)
            }
        }
        if ((fgFlags and 2) != 0) {
            val header = images[29]
            if (header != null && fgPage in 0..3) {
                val h = header.height / 4
                drawCrop(header, 0, fgPage * h, header.width, h, ROOM_X, ROOM_Y, 17)
                if (fgPage == 0 || fgPage == 3) {
                    val unit = images[33]
                    if (unit != null) {
                        val uh = unit.height / 2
                        drawCrop(unit, 0, if (fgPage == 0) 0 else uh, unit.width, uh, ROOM_X + ROOM_W, ROOM_Y + ROOM_H, 34)
                    }
                    drawDigits(images[41], if (fgPage == 0) values[12] else values[16] * 5, if (fgPage == 0) 2 else 3, ROOM_X + six, ROOM_Y + ROOM_H, five, false, false)
                } else {
                    val id = if (fgPage == 1) 37 else 38
                    val filled = if (fgPage == 1) values[13] else (values[14] + 1) / 2
                    val bar = images[id]
                    if (bar != null) {
                        val bw = bar.width / 2
                        for (i in 0 until 4) drawCrop(bar, if (filled > i) bw else 0, 0, bw, bar.height, ROOM_X + bw * i, ROOM_Y + ROOM_H, 18)
                    }
                }
            }
        }
        if ((fgFlags and 4) != 0) {
            val win = values[42]; val loss = (values[43] - win).coerceAtLeast(0)
            images[38]?.let { drawCrop(it, 0, 0, it.width / 2, it.height, ROOM_X + two, ROOM_Y + neg, 17) }
            drawImage(images[36], ROOM_X + ROOM_W + neg, ROOM_Y, 33)
            images[40]?.let {
                val nw = it.width / 5; val nh = it.height / 2
                drawCrop(it, nw * (win % 5), nh * (win / 5), nw, nh, ROOM_X + six, ROOM_Y + ROOM_H, 18)
                drawImage(images[35], ROOM_X + ROOM_W / 2, ROOM_Y + ROOM_H, 66)
                drawCrop(it, nw * (loss % 5), nh * (loss / 5), nw, nh, ROOM_X + forty8, ROOM_Y + ROOM_H, 18)
            }
        }
    }

    private fun drawClockOverlay() {
        val im41 = images[41] ?: return
        val im40 = images[40] ?: return
        val im42 = images[42] ?: return
        val small = im41.width / 5
        val large = im40.width / 5
        var x = clockX + ROOM_W
        val y = ROOM_Y + ROOM_H / 2
        drawDigits(im41, curSecond, 2, x, y, 0, true, true)
        x -= small * 2
        drawDigits(im40, curMinute, 2, x, y, 0, true, true)
        x -= large * 2
        drawImage(im42, x, y, 34)
        x -= im42.width
        drawDigits(im40, curHour % 12, 2, x, y, 0, true, false)
        images[32]?.let {
            val w = it.width / 2
            drawCrop(it, w * (curHour / 12), 0, w, it.height, clockX, ROOM_Y + ROOM_H, 18)
        }
        images[39]?.let {
            val w = it.width / 2
            for (i in 0 until 5) {
                val sx = if (4 - (curSecond % 5) == i) w else 0
                drawCrop(it, sx, 0, w, it.height, clockX + ROOM_W - i * w, ROOM_Y + ROOM_H, 34)
            }
        }
    }

    private fun renderRoom() {
        val sheet = images[8] ?: return
        val menu = images[6] ?: return
        resetClip()
        surface.fill(0)
        val q = sheet.height / 4
        val mw = menu.width / 4
        val mh = menu.height / 2

        // 1. Playfield background
        drawCrop(sheet, 0, q, sheet.width, sheet.height / 2, ROOM_X, ROOM_Y, 17)
        // 2. Actors
        for (i in 0 until MONSTER_ACTORS) drawActor(i)
        // 3. Foreground & Clock overlays
        drawForegroundOverlay()
        if (loopMode == 2) drawClockOverlay()
        // 4. Top & bottom status icon strips (masking actor overflow cleanly)
        drawCrop(sheet, 0, 0, sheet.width, q, ROOM_X, ROOM_Y, 18)
        drawCrop(sheet, 0, q * 3, sheet.width, q, ROOM_X, ROOM_Y + ROOM_H, 17)
        // 5. Active highlighted status icon
        if ((loopMode == 1 || loopMode == 4) && loopSelection >= 0) {
            val col = loopSelection % 4; val row = loopSelection / 4
            drawCrop(menu, mw * col, mh * row, mw, mh, ROOM_X + mw * col, ROOM_Y + (ROOM_H + mh) * row, 18)
        }
        // 6. Attention/Alert icon
        val alert = timers[13].active || timers[15].active || timers[21].active ||
            timers[17].active || (timers[19].active && values[25] != 0)
        if (alert) {
            drawCrop(menu, mw * 3, mh, mw, mh, ROOM_X + mw * 3, ROOM_Y + ROOM_H + mh, 18)
        }
    }

    // ---- Main 60 Hz Video/Audio Frame Entry Point ----
    override fun stepFrame(
        btnMask: Int,
        rtcMult: Int,
        nowMs: Long,
        hour: Int,
        minute: Int,
        second: Int,
        outPixels: IntArray
    ): ShortArray {
        curNowMs = nowMs; curHour = hour; curMinute = minute; curSecond = second
        // Edge-detect Devil shell A/B/C buttons -> Monster keys 1/2/3
        val newlyPressed = btnMask and prevBtnMask.inv()
        prevBtnMask = btnMask
        if ((newlyPressed and 1) != 0) enqueueKey(1)
        if ((newlyPressed and 2) != 0) enqueueKey(2)
        if ((newlyPressed and 4) != 0) enqueueKey(3)
        curHeld = btnMask and 7

        subFrameAcc += rtcMult.coerceIn(1, 6)
        var ticked = false
        while (subFrameAcc >= 6) {
            subFrameAcc -= 6
            tickGame()
            ticked = true
        }
        if (ticked) renderRoom()

        // Convert 128x128 RGB565 -> ARGB8888
        for (i in 0 until PANEL_W * PANEL_H) {
            val c = surface[i].toInt() and 0xFFFF
            val r5 = (c ushr 11) and 0x1F
            val g6 = (c ushr 5) and 0x3F
            val b5 = c and 0x1F
            val r8 = (r5 shl 3) or (r5 ushr 2)
            val g8 = (g6 shl 2) or (g6 ushr 4)
            val b8 = (b5 shl 3) or (b5 ushr 2)
            outPixels[i] = (0xFF shl 24) or (r8 shl 16) or (g8 shl 8) or b8
        }

        midiPlayer.render(pcmOut, AUDIO_RATE)
        return pcmOut
    }

    private fun enqueueKey(k: Int) {
        val next = (keyTail + 1) % keyQueue.size
        if (next != keyHead) {
            keyQueue[keyTail] = k
            keyTail = next
        }
    }

    // ---- Save & State Serialization ----
    override fun exportSaveBytes(): ByteArray {
        val baos = ByteArrayOutputStream(1024)
        val out = DataOutputStream(baos)
        out.writeInt(SAVE_MAGIC)
        for (v in cpValues) out.writeInt(v)
        for (t in cpTimers) {
            out.writeLong(t.startMs); out.writeLong(t.durationMs); out.writeLong(t.pausedMs)
        }
        out.flush()
        return baos.toByteArray()
    }

    private fun loadSaveBlob(bytes: ByteArray): Boolean {
        return try {
            val inp = DataInputStream(ByteArrayInputStream(bytes))
            if (inp.readInt() != SAVE_MAGIC) return false
            for (i in 0 until MONSTER_VALUES) stateSet(i, inp.readInt())
            for (i in 0 until MONSTER_TIMERS) {
                timers[i].restoreSaved(inp.readLong(), inp.readLong(), inp.readLong())
            }
            captureCheckpoint()
            true
        } catch (_: Exception) {
            false
        }
    }

    override fun exportStateBytes(): ByteArray {
        val baos = ByteArrayOutputStream(4096)
        val out = DataOutputStream(baos)
        out.writeInt(STATE_MAGIC); out.writeInt(STATE_VER)
        out.writeLong(rngState)
        for (v in values) out.writeInt(v)
        for (t in timers) {
            out.writeLong(t.startMs); out.writeLong(t.durationMs); out.writeLong(t.pausedMs)
            out.writeBoolean(t.active); out.writeBoolean(t.paused)
        }
        for (v in cpValues) out.writeInt(v)
        for (t in cpTimers) {
            out.writeLong(t.startMs); out.writeLong(t.durationMs); out.writeLong(t.pausedMs)
            out.writeBoolean(t.active); out.writeBoolean(t.paused)
        }
        out.writeInt(vmDepth); out.writeBoolean(vmFault)
        for (i in 0 until MONSTER_STACK_DEPTH) { out.writeInt(stackScript[i]); out.writeInt(stackPc[i]) }
        for (i in 0 until MONSTER_ACTORS) {
            out.writeInt(actorX[i]); out.writeInt(actorY[i])
            out.writeInt(actorOriginX[i]); out.writeInt(actorOriginY[i])
            val a = actors[i]
            out.writeInt(a.animation); out.writeInt(a.frame); out.writeInt(a.progress)
            out.writeInt(a.remaining); out.writeInt(a.loops); out.writeInt(a.flags); out.writeBoolean(a.active)
            for (s in actorSlots[i]) out.writeInt(s)
        }
        out.writeInt(loopMode); out.writeInt(loopReturnMode)
        out.writeInt(loopSelection); out.writeInt(loopPrevSelection)
        out.writeInt(clockX); out.writeInt(clockStep); out.writeInt(clockPhase)
        out.writeInt(fgFlags); out.writeInt(fgCountdown); out.writeInt(fgPage)
        out.flush()
        return baos.toByteArray()
    }

    override fun importStateBytes(stateBytes: ByteArray): Boolean {
        return try {
            val inp = DataInputStream(ByteArrayInputStream(stateBytes))
            if (inp.readInt() != STATE_MAGIC || inp.readInt() != STATE_VER) return false
            rngState = inp.readLong()
            for (i in 0 until MONSTER_VALUES) values[i] = inp.readInt()
            for (i in 0 until MONSTER_TIMERS) {
                timers[i].startMs = inp.readLong(); timers[i].durationMs = inp.readLong()
                timers[i].pausedMs = inp.readLong(); timers[i].active = inp.readBoolean(); timers[i].paused = inp.readBoolean()
            }
            for (i in 0 until MONSTER_VALUES) cpValues[i] = inp.readInt()
            for (i in 0 until MONSTER_TIMERS) {
                cpTimers[i].startMs = inp.readLong(); cpTimers[i].durationMs = inp.readLong()
                cpTimers[i].pausedMs = inp.readLong(); cpTimers[i].active = inp.readBoolean(); cpTimers[i].paused = inp.readBoolean()
            }
            vmDepth = inp.readInt().coerceIn(0, MONSTER_STACK_DEPTH)
            vmFault = inp.readBoolean()
            for (i in 0 until MONSTER_STACK_DEPTH) { stackScript[i] = inp.readInt(); stackPc[i] = inp.readInt() }
            for (i in 0 until MONSTER_ACTORS) {
                actorX[i] = inp.readInt(); actorY[i] = inp.readInt()
                actorOriginX[i] = inp.readInt(); actorOriginY[i] = inp.readInt()
                val a = actors[i]
                a.animation = inp.readInt(); a.frame = inp.readInt(); a.progress = inp.readInt()
                a.remaining = inp.readInt(); a.loops = inp.readInt(); a.flags = inp.readInt(); a.active = inp.readBoolean()
                for (j in 0 until 10) actorSlots[i][j] = inp.readInt()
            }
            loopMode = inp.readInt(); loopReturnMode = inp.readInt()
            loopSelection = inp.readInt(); loopPrevSelection = inp.readInt()
            clockX = inp.readInt(); clockStep = inp.readInt(); clockPhase = inp.readInt()
            fgFlags = inp.readInt(); fgCountdown = inp.readInt(); fgPage = inp.readInt()
            renderRoom()
            true
        } catch (_: Exception) {
            false
        }
    }

    // ---- Lightweight Polyphonic SMF MIDI Synthesizer (for Monster's 26 .mid tracks) ----
    private class SimpleMidiSynth {
        private data class MidiEvent(val timeSec: Double, val on: Boolean, val note: Int, val vel: Int)
        private var events: List<MidiEvent> = emptyList()
        private var totalSec = 0.0
        private var loop = false
        private var playing = false
        private var curTime = 0.0
        private var evIdx = 0

        private val voiceNote = IntArray(8) { -1 }
        private val voicePhase = DoubleArray(8)
        private val voiceFreq = DoubleArray(8)
        private val voiceAmp = DoubleArray(8)

        fun stop() {
            playing = false
            events = emptyList()
            voiceNote.fill(-1)
        }

        fun play(smf: ByteArray, shouldLoop: Boolean) {
            stop()
            val parsed = parseSmf(smf)
            if (parsed.isEmpty()) return
            events = parsed
            totalSec = parsed.last().timeSec + 0.05
            loop = shouldLoop
            curTime = 0.0
            evIdx = 0
            playing = true
        }

        fun render(out: ShortArray, sampleRate: Int) {
            if (!playing) {
                out.fill(0)
                return
            }
            val dt = 1.0 / sampleRate.toDouble()
            for (i in out.indices) {
                curTime += dt
                while (evIdx < events.size && events[evIdx].timeSec <= curTime) {
                    val e = events[evIdx++]
                    if (e.on) noteOn(e.note, e.vel) else noteOff(e.note)
                }
                if (evIdx >= events.size && curTime >= totalSec) {
                    if (loop) {
                        curTime = 0.0; evIdx = 0; voiceNote.fill(-1)
                    } else {
                        playing = false; out.fill(0, i, out.size); return
                    }
                }
                var mix = 0.0
                for (v in 0 until 8) {
                    if (voiceNote[v] >= 0) {
                        val ph = voicePhase[v] + voiceFreq[v] * dt
                        voicePhase[v] = if (ph >= 1.0) ph - 1.0 else ph
                        mix += (if (voicePhase[v] < 0.5) voiceAmp[v] else -voiceAmp[v])
                    }
                }
                val s = (mix * 3200.0).toInt().coerceIn(-30000, 30000)
                out[i] = s.toShort()
            }
        }

        private fun noteOn(note: Int, vel: Int) {
            var slot = voiceNote.indexOfFirst { it == note || it < 0 }
            if (slot < 0) slot = 0
            voiceNote[slot] = note
            voiceFreq[slot] = 440.0 * 2.0.pow((note - 69) / 12.0)
            voiceAmp[slot] = (vel.coerceIn(1, 127) / 127.0) * 0.45
            voicePhase[slot] = 0.0
        }

        private fun noteOff(note: Int) {
            for (v in 0 until 8) if (voiceNote[v] == note) voiceNote[v] = -1
        }

        private fun parseSmf(b: ByteArray): List<MidiEvent> {
            if (b.size < 14 || b[0].toInt() != 'M'.code || b[1].toInt() != 'T'.code) return emptyList()
            val numTracks = ((b[10].toInt() and 0xFF) shl 8) or (b[11].toInt() and 0xFF)
            val division = ((b[12].toInt() and 0xFF) shl 8) or (b[13].toInt() and 0xFF)
            if (division <= 0) return emptyList()
            var pos = 14
            data class RawEv(val tick: Long, val type: Int, val d1: Int, val d2: Int)
            val raw = ArrayList<RawEv>()
            for (tr in 0 until numTracks) {
                if (pos + 8 > b.size) break
                val trLen = ((b[pos + 4].toInt() and 0xFF) shl 24) or ((b[pos + 5].toInt() and 0xFF) shl 16) or
                    ((b[pos + 6].toInt() and 0xFF) shl 8) or (b[pos + 7].toInt() and 0xFF)
                pos += 8
                val end = minOf(pos + trLen, b.size)
                var tick = 0L
                var running = 0
                while (pos < end) {
                    var vlq = 0L
                    while (pos < end) {
                        val x = b[pos++].toInt() and 0xFF
                        vlq = (vlq shl 7) or (x and 0x7F).toLong()
                        if ((x and 0x80) == 0) break
                    }
                    tick += vlq
                    if (pos >= end) break
                    var status = b[pos].toInt() and 0xFF
                    if (status >= 0x80) {
                        pos++
                        if (status < 0xF0) running = status
                    } else {
                        status = running
                    }
                    when {
                        status == 0xFF -> {
                            if (pos >= end) break
                            val mtype = b[pos++].toInt() and 0xFF
                            var mlen = 0
                            while (pos < end) {
                                val x = b[pos++].toInt() and 0xFF
                                mlen = (mlen shl 7) or (x and 0x7F)
                                if ((x and 0x80) == 0) break
                            }
                            if (mtype == 0x51 && mlen == 3 && pos + 3 <= end) {
                                val tempo = ((b[pos].toInt() and 0xFF) shl 16) or
                                    ((b[pos + 1].toInt() and 0xFF) shl 8) or (b[pos + 2].toInt() and 0xFF)
                                raw.add(RawEv(tick, 0x51, tempo, 0))
                            }
                            pos += mlen
                        }
                        status == 0xF0 || status == 0xF7 -> {
                            var slen = 0
                            while (pos < end) {
                                val x = b[pos++].toInt() and 0xFF
                                slen = (slen shl 7) or (x and 0x7F)
                                if ((x and 0x80) == 0) break
                            }
                            pos += slen
                        }
                        (status and 0xF0) in listOf(0x80, 0x90, 0xA0, 0xB0, 0xE0) -> {
                            if (pos + 2 > end) break
                            val d1 = b[pos++].toInt() and 0x7F
                            val d2 = b[pos++].toInt() and 0x7F
                            val kind = status and 0xF0
                            if ((status and 0x0F) != 9 && (kind == 0x80 || kind == 0x90)) {
                                raw.add(RawEv(tick, kind, d1, d2))
                            }
                        }
                        (status and 0xF0) == 0xC0 || (status and 0xF0) == 0xD0 -> pos++
                    }
                }
                pos = end
            }
            raw.sortBy { it.tick }
            val out = ArrayList<MidiEvent>()
            var lastTick = 0L
            var curSec = 0.0
            var usPerQuarter = 500_000.0
            for (ev in raw) {
                val dtTicks = ev.tick - lastTick
                if (dtTicks > 0L) {
                    curSec += (dtTicks.toDouble() * usPerQuarter) / (division.toDouble() * 1_000_000.0)
                    lastTick = ev.tick
                }
                when (ev.type) {
                    0x51 -> if (ev.d1 > 0) usPerQuarter = ev.d1.toDouble()
                    0x90 -> out.add(MidiEvent(curSec, ev.d2 > 0, ev.d1, ev.d2))
                    0x80 -> out.add(MidiEvent(curSec, false, ev.d1, 0))
                }
            }
            return out
        }
    }
}
