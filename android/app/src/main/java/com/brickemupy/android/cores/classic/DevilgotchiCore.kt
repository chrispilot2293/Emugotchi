package com.brickemupy.android.cores.classic

import com.brickemupy.android.cores.KotlinAudioBatchBuilder
import com.brickemupy.android.cores.KotlinClassicCore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.math.pow

/**
 * Pure Kotlin (ART) port of TamaNest's Devilgotchi (`tnx9` / `TNX9S48` v3) emulation core.
 *
 * Ported faithfully from `WavieGotchi/TamaNest/main/classic/devil/`:
 *  - `tnx9_reader.hpp` (TNX9S48 v3 header/CRC32 validation, 32K code words, dual 512 KiB nibble streams)
 *  - `tnx_paging.hpp` (extended 7-bit PSET paging & prefix deferral)
 *  - `tnx_tone.hpp` (MIDI pitch peripheral at 0xD06..0xD08)
 *  - `tnx_r38_runtime.hpp` (1.048576 MHz Epson S48 subset CPU, 32 Hz IRQ, HALT LCD publish)
 *  - `tnx_r39_visual.hpp` (32x16 dot-matrix + 8 status icons projected into E0C6200 160-byte VRAM)
 *
 * Compatible with all Devilgotch SVG shells (`Tamagotchi_Devilgotch_*.svg`) via standard
 * 160-byte E0C6200 VRAM and `btnLeft`/`btnCenter`/`btnRight` button bindings.
 */
class DevilgotchiCore(
    private val romBytes: ByteArray
) : KotlinClassicCore {

    companion object {
        const val CPU_HZ: Long = 1_048_576L
        private const val IRQ_PERIOD: Long = 32_768L
        private const val STATE_MAGIC = 0x4445564C // "DEVL"
        private const val STATE_VERSION = 1

        private val TNX9_MAGIC = byteArrayOf(
            'T'.code.toByte(), 'N'.code.toByte(), 'X'.code.toByte(), '9'.code.toByte(),
            'S'.code.toByte(), '4'.code.toByte(), '8'.code.toByte(), 0
        )

        /** Checks whether [bytes] begins with the TNX9S48\0 container magic. */
        fun isTnx9Container(bytes: ByteArray): Boolean {
            if (bytes.size < 32) return false
            for (i in 0 until 8) {
                if (bytes[i] != TNX9_MAGIC[i]) return false
            }
            return true
        }

        private val PUBLISH_SEG = intArrayOf(
            0, 1, 2, 3, 4, 5, 6, 7, 32, 8, 9, 10, 11, 12, 13, 14, 15,
            33, 34, 35, 31, 30, 29, 28, 27, 26, 25, 24, 36, 23, 22, 21,
            20, 19, 18, 17, 16, 37, 38, 39, 40, 41, 42, 43, 44, 45, 46,
            47, 48, 49, 50
        )

        /**
         * Left-to-right column -> E0C6200 VRAM byte offset for top 8 rows (y=0..3 at +0, y=4..7 at +1)
         * and bottom 8 rows (y=8..11 at +80, y=12..15 at +81) matching `Tamagotchi_Devilgotch_*.svg`.
         */
        private val COL_TO_VRAM_SEG = intArrayOf(
            0, 2, 4, 6, 8, 10, 12, 14, 18, 20, 22, 24, 26, 28, 30, 32,
            72, 70, 68, 66, 64, 62, 60, 58, 54, 52, 50, 48, 46, 44, 42, 40
        )

        private fun be32(b: ByteArray, off: Int): Long {
            return ((b[off].toLong() and 0xFFL) shl 24) or
                ((b[off + 1].toLong() and 0xFFL) shl 16) or
                ((b[off + 2].toLong() and 0xFFL) shl 8) or
                (b[off + 3].toLong() and 0xFFL)
        }

        private fun crc32(b: ByteArray, off: Int, len: Int): Long {
            var c = 0xFFFFFFFFL
            for (i in off until (off + len)) {
                c = c xor (b[i].toLong() and 0xFFL)
                for (bit in 0 until 8) {
                    c = if ((c and 1L) != 0L) (c ushr 1) xor 0xEDB88320L else (c ushr 1)
                }
            }
            return c.inv() and 0xFFFFFFFFL
        }

        private fun midiToHz(pitch: Int): Double {
            return 440.0 * 2.0.pow((pitch - 69) / 12.0)
        }
    }

    override val clockHz: Long = CPU_HZ
    override val isClockSyncSupported: Boolean = true

    // ---- Reader state (tnx9_reader.hpp) ----
    private var codeOffset = 0
    private var codeSize = 0
    private var codeWords = 0
    private var dataOffset = 0
    private var dataSize = 0
    private var readerVersion = 0
    private var readerActive = false
    private var readerPtr = 0
    private var readerUpperPtr = 0
    private var readerFault = false

    // ---- Paging state (tnx_paging.hpp, extended=true) ----
    private var pagingPage = 1
    private var pagingPrefix = -1
    private var pagingDeferred = false

    // ---- Tone state (tnx_tone.hpp) ----
    private var tonePitch = 0
    private var toneActivePitch = 0
    private var toneGate = false
    private var lastEmittedPitch = 0

    // ---- Runtime state (tnx_r38_runtime.hpp) ----
    private val ram = ByteArray(4096)
    private var pc = 0x100
    private var x = 0
    private var y = 0
    private var a = 0
    private var b = 0
    private var sp = 0
    private var keys = 15 // active-low: bit2=A(Left), bit1=B(Center), bit0=C(Right)
    private var pressedMask = 0
    private var factor = 0
    private var flagZ = false
    private var flagC = false
    private var flagI = false
    private var pending = false
    private var halted = false
    private var defer = false
    private var fault = false

    private var cycles = 0L
    private var nextIrq = IRQ_PERIOD
    private var irqs = 0L
    private var sleepCycles = 0L
    private var merged = 0L
    private var secEvents = 0L
    private var maxActive = 0L
    private var lastWake = 0L
    private var audioAnchor = 0L
    private var minSp = 256
    private var faultPc = 0
    private var faultOpcode = 0

    private val lcd = ByteArray(512)
    private val publishBuf = ByteArray(512)
    private val vram = ByteArray(160)
    private var frameGeneration = 0L

    private val audioBatch = KotlinAudioBatchBuilder(64)
    private var lastAudioWallSec = 0.0
    private var lastAudioCycle = 0L

    init {
        reset()
    }

    private fun loadReader(): Boolean {
        codeOffset = 0; codeSize = 0; codeWords = 0
        dataOffset = 0; dataSize = 0; readerVersion = 0
        readerActive = false; readerPtr = 0; readerUpperPtr = 0; readerFault = false

        val n = romBytes.size
        if (!isTnx9Container(romBytes) || be32(romBytes, 12) != 32L) return false
        val version = be32(romBytes, 8).toInt()
        val cs = be32(romBytes, 16).toInt()
        val ds = be32(romBytes, 20).toInt()
        val validHeader = (version == 1 && cs == 16384) ||
            (version == 2 && (cs == 32768 || cs == 65536)) ||
            (version == 3 && cs == 65536)
        if (!validHeader) return false
        val maxDs = if (version == 3) 1_048_576 else 524_288
        if (n < 32 + cs || ds <= 0 || ds > maxDs || (version == 3 && ds <= 524_288) || ds != n - 32 - cs) {
            return false
        }
        val cOff = 32
        val dOff = 32 + cs
        if (crc32(romBytes, cOff, cs) != be32(romBytes, 24) ||
            crc32(romBytes, dOff, ds) != be32(romBytes, 28)
        ) {
            return false
        }
        var i = 0
        while (i < cs) {
            if ((romBytes[cOff + i].toInt() and 0xF0) != 0) return false
            i += 2
        }
        codeOffset = cOff
        codeSize = cs
        codeWords = cs / 2
        dataOffset = dOff
        dataSize = ds
        readerVersion = version
        readerActive = true
        return true
    }

    override fun reset() {
        ram.fill(0)
        lcd.fill(0)
        vram.fill(0)
        pc = 0x100
        x = 0
        y = 0
        a = 0
        b = 0
        sp = 0
        pressedMask = 0
        keys = 15
        factor = 0
        flagZ = false
        flagC = false
        flagI = false
        pending = false
        halted = false
        defer = false
        fault = false
        cycles = 0L
        nextIrq = IRQ_PERIOD
        irqs = 0L
        sleepCycles = 0L
        merged = 0L
        secEvents = 0L
        maxActive = 0L
        lastWake = 0L
        audioAnchor = 0L
        minSp = 256
        faultPc = 0
        faultOpcode = 0
        frameGeneration = 0L

        pagingPage = 1
        pagingPrefix = -1
        pagingDeferred = false

        tonePitch = 0
        toneActivePitch = 0
        toneGate = false
        lastEmittedPitch = 0
        audioBatch.clear()
        lastAudioCycle = 0L

        if (!loadReader() || readerVersion != 3 || codeWords != 32768) {
            readerActive = false
            fault = true
        }
    }

    // ---- Paging helpers (extended=true) ----
    private fun pagingComplete(nextPc: Int) {
        pagingPage = (nextPc ushr 8) and 0x7F
        pagingPrefix = -1
        pagingDeferred = false
    }

    private fun pagingPset(curPc: Int, opcode: Int) {
        val low = opcode and 31
        if (pagingPrefix >= 0) {
            pagingPage = ((pagingPrefix shl 5) or low) and 0x7F
            pagingPrefix = -1
        } else {
            pagingPage = (((curPc ushr 13) shl 5) or low) and 0x7F
            pagingPrefix = if (low >= 28) (low and 3) else -1
        }
        pagingDeferred = true
    }

    private fun pagingJump(low: Int): Int = ((pagingPage shl 8) or (low and 0xFF)) and 0xFFFF
    private fun pagingCall(curPc: Int, low: Int): Int =
        ((curPc and 0x7000) or ((pagingPage and 15) shl 8) or (low and 0xFF)) and 0xFFFF
    private fun pagingRet(curPc: Int, stackLow12: Int): Int =
        ((curPc and 0x7000) or (stackLow12 and 0xFFF)) and 0xFFFF

    // ---- Reader I/O ----
    private fun readerFetch(addr: Int): Int {
        if (!readerActive || addr < 0 || addr >= codeWords) return -1
        val off = codeOffset + (addr shl 1)
        return ((romBytes[off].toInt() and 0xFF) shl 8) or (romBytes[off + 1].toInt() and 0xFF)
    }

    private fun readerRead(addr: Int): Int {
        if (!readerActive) return -1
        if (readerVersion == 3 && addr in 0xD0A..0xD0F) {
            if (addr < 0xD0F) {
                return (readerUpperPtr ushr (4 * (addr - 0xD0A))) and 15
            }
            val i = 524_288 + (readerUpperPtr ushr 1)
            if (i >= dataSize) {
                readerFault = true
                return 15
            }
            val out = ((romBytes[dataOffset + i].toInt() and 0xFF) ushr (4 * (readerUpperPtr and 1))) and 15
            readerUpperPtr = (readerUpperPtr + 1) and 0xFFFFF
            return out
        }
        if (addr !in 0xD00..0xD05) return -1
        if (addr < 0xD05) {
            return (readerPtr ushr (4 * (addr - 0xD00))) and 15
        }
        val byteIdx = readerPtr ushr 1
        if (byteIdx >= dataSize || byteIdx >= 524_288) {
            readerFault = true
            return 15
        }
        val out = ((romBytes[dataOffset + byteIdx].toInt() and 0xFF) ushr (4 * (readerPtr and 1))) and 15
        readerPtr = (readerPtr + 1) and 0xFFFFF
        return out
    }

    private fun readerWrite(addr: Int, v: Int): Boolean {
        if (!readerActive) return false
        if (readerVersion == 3 && addr in 0xD0A..0xD0F) {
            if (addr == 0xD0F) {
                readerFault = true
                return true
            }
            val sh = 4 * (addr - 0xD0A)
            readerUpperPtr = (readerUpperPtr and (15 shl sh).inv()) or ((v and 15) shl sh)
            return true
        }
        if (addr !in 0xD00..0xD05) return false
        if (addr == 0xD05) {
            readerFault = true
            return true
        }
        val sh = 4 * (addr - 0xD00)
        readerPtr = (readerPtr and (15 shl sh).inv()) or ((v and 15) shl sh)
        return true
    }

    // ---- Tone peripheral ----
    private fun toneWrite(addr: Int, value: Int) {
        val v = value and 15
        when (addr) {
            0xD06 -> tonePitch = (tonePitch and 0xF0) or v
            0xD07 -> tonePitch = (tonePitch and 0x0F) or (v shl 4)
            0xD08 -> {
                toneGate = (v == 1 && tonePitch in 1..127)
                toneActivePitch = if (toneGate) tonePitch else 0
                emitToneTransitionIfNeeded()
            }
        }
    }

    private fun emitToneTransitionIfNeeded() {
        val active = if (toneGate) toneActivePitch else 0
        if (active == lastEmittedPitch) return
        val dtSec = (cycles - lastAudioCycle).coerceAtLeast(0L).toDouble() / CPU_HZ.toDouble()
        val goalSec = lastAudioWallSec + dtSec
        if (active > 0) {
            audioBatch.emitTone(
                channel = 0,
                freq = midiToHz(active),
                amplitude = 0.65,
                goalTimeSec = goalSec,
                durationSec = 0.0,
                noise = false,
                square = true
            )
        } else {
            audioBatch.emitStop(channel = 0, goalTimeSec = goalSec)
        }
        lastEmittedPitch = active
    }

    // ---- Memory R/W ----
    private fun readMem(addr: Int): Int {
        val n = addr and 0xFFF
        if (n == 0xD09) {
            val t = minOf(15L, (cycles / IRQ_PERIOD) - audioAnchor)
            audioAnchor += t
            return t.toInt() and 15
        }
        val rv = readerRead(n)
        if (rv >= 0) {
            if (readerFault) fault = true
            return rv
        }
        if (n == 0xF40) return keys
        if (n == 0xF00) {
            val v = factor
            factor = 0
            return v
        }
        return ram[n].toInt() and 15
    }

    private fun writeMem(addr: Int, value: Int) {
        val n = addr and 0xFFF
        val v = value and 15
        if (n == 0xD09) {
            if (v != 0) fault = true else audioAnchor = cycles / IRQ_PERIOD
            return
        }
        if (readerWrite(n, v)) {
            if (readerFault) fault = true
            return
        }
        toneWrite(n, v)
        ram[n] = v.toByte()
    }

    private fun push(p: Int) {
        for (s in 8 downTo 0 step 4) {
            sp = (sp - 1) and 0xFF
            ram[sp] = ((p ushr s) and 15).toByte()
            if (sp < minSp) minSp = sp
        }
    }

    private fun pop(): Int {
        var p = 0
        for (i in 0 until 3) {
            p = p or ((ram[(sp + i) and 0xFF].toInt() and 15) shl (4 * i))
        }
        sp = (sp + 3) and 0xFF
        return pagingRet(pc, p)
    }

    private fun timers() {
        while (cycles >= nextIrq) {
            factor = factor or 1
            if (nextIrq % CPU_HZ == 0L) {
                factor = factor or 8
                secEvents++
            }
            if ((ram[0xF10].toInt() and 1) != 0) {
                if (pending) merged++
                pending = true
            }
            nextIrq += IRQ_PERIOD
        }
    }

    private fun publish() {
        publishBuf.fill(0)
        for (h in 0 until 2) {
            for (j in PUBLISH_SEG.indices) {
                val segCol = PUBLISH_SEG[j]
                if (segCol < 32) {
                    val p = 0xE00 + 128 * h + 2 * j
                    val v = (ram[p].toInt() and 15) or ((ram[p + 1].toInt() and 15) shl 4)
                    for (r in 0 until 8) {
                        publishBuf[(8 * h + r) * 32 + segCol] = ((v ushr r) and 1).toByte()
                    }
                }
            }
        }
        var changed = false
        for (i in 0 until 512) {
            if (publishBuf[i] != lcd[i]) {
                lcd[i] = publishBuf[i]
                changed = true
            }
        }
        if (changed) frameGeneration++
        projectToVram()
    }

    /** Projects the 32x16 matrix and 8 Devilgotch status icons into E0C6200 160-byte VRAM. */
    private fun projectToVram() {
        vram.fill(0)
        for (col in 0 until 32) {
            val baseSeg = COL_TO_VRAM_SEG[col]
            var n0 = 0
            var n1 = 0
            var n2 = 0
            var n3 = 0
            for (r in 0 until 4) {
                if (lcd[r * 32 + col].toInt() != 0) n0 = n0 or (1 shl r)
                if (lcd[(r + 4) * 32 + col].toInt() != 0) n1 = n1 or (1 shl r)
                if (lcd[(r + 8) * 32 + col].toInt() != 0) n2 = n2 or (1 shl r)
                if (lcd[(r + 12) * 32 + col].toInt() != 0) n3 = n3 or (1 shl r)
            }
            vram[baseSeg] = n0.toByte()
            vram[baseSeg + 1] = n1.toByte()
            vram[baseSeg + 80] = n2.toByte()
            vram[baseSeg + 81] = n3.toByte()
        }
        // R39 visual icons: 0..3 top row -> 16_0..16_3; 4..7 bottom row -> 137_0..137_3
        val iconBits = (ram[0x133].toInt() and 0xF) or ((ram[0x134].toInt() and 0xF) shl 4)
        vram[16] = (iconBits and 0xF).toByte()
        vram[137] = ((iconBits ushr 4) and 0xF).toByte()
    }

    private fun stepOne(deadline: Long): Boolean {
        if (fault || !readerActive) return false
        timers()
        if (halted && !pending) {
            val t = minOf(nextIrq, deadline)
            if (t <= cycles) return false
            sleepCycles += (t - cycles)
            cycles = t
            timers()
            if (!pending) return false
        }
        if (pending && flagI && (halted || !defer)) {
            push(pc)
            pc = pagingRet(pc, 0x102)
            pagingComplete(pc)
            pending = false
            flagI = false
            halted = false
            irqs++
            cycles += 12L
            lastWake = cycles
        }
        if (halted) {
            fault = true
            faultPc = pc
            return false
        }
        val o = readerFetch(pc)
        if (o < 0) {
            fault = true
            faultPc = pc
            return false
        }
        var n = pc + 1
        var k = 5L
        val lo = o and 15
        val hi8 = o ushr 8

        when {
            o == 0xF50 -> { flagZ = false; flagC = false; flagI = false; k = 7L }
            o == 0xF48 -> { flagI = true; k = 7L }
            o == 0xFF8 -> {
                halted = true
                val act = cycles - lastWake
                if (act > maxActive) maxActive = act
                publish()
            }
            o == 0xFDF -> { n = pop(); k = 7L }
            o == 0xFE0 -> sp = (sp and 15) or (a shl 4)
            o == 0xFF0 -> sp = (sp and 240) or a
            (o and 0xFF0) == 0xE00 -> a = lo
            (o and 0xFF0) == 0xE10 -> b = lo
            (o and 0xFF0) == 0xE20 -> writeMem(x, lo)
            o == 0xE80 -> x = (x and 255) or (a shl 8)
            hi8 == 0xB -> x = (x and 0xF00) or (o and 255)
            hi8 == 9 -> {
                writeMem(x, lo)
                writeMem((x and 0xF00) or ((x + 1) and 255), (o ushr 4) and 15)
                x = (x and 0xF00) or ((x + 2) and 255)
            }
            (o and 0xFF0) == 0xE60 -> {
                writeMem(x, lo)
                x = (x and 0xF00) or ((x + 1) and 255)
            }
            o == 0xE90 -> y = (y and 255) or (a shl 8)
            hi8 == 8 -> y = (y and 0xF00) or (o and 255)
            o == 0xAD3 -> { a = a or readMem(y); flagZ = (a == 0); k = 7L }
            (o and 0xFF0) == 0xC10 -> {
                val v = b + lo; b = v and 15; flagZ = (b == 0); flagC = (v > 15); k = 7L
            }
            o == 0xEC3 -> a = readMem(y)
            o == 0xEC2 -> a = readMem(x)
            o == 0xEC4 -> b = a
            o == 0xEC1 -> a = b
            o == 0xEC9 -> writeMem(x, b)
            o == 0xEC8 -> writeMem(x, a)
            o == 0xEA8 -> a = x and 15
            o == 0xE88 -> x = (x and 0xFF0) or a
            o == 0xE89 -> x = (x and 0xFF0) or b
            o == 0xF5E -> { flagC = false; k = 7L }
            o == 0xE8C -> {
                val cc = (a and 1) != 0
                a = (a ushr 1) or (if (flagC) 8 else 0)
                flagC = cc
            }
            (o and 0xFF0) == 0xD00 -> { a = a xor lo; flagZ = (a == 0); k = 7L }
            o == 0xEEB -> {
                writeMem(x, readMem(y))
                x = (x and 0xF00) or ((x + 1) and 255)
            }
            o == 0xEE8 -> {
                writeMem(x, a)
                x = (x and 0xF00) or ((x + 1) and 255)
            }
            o == 0xEE0 -> x = (x and 0xF00) or ((x + 1) and 255)
            (o and 0xFF0) == 0xFA0 -> a = readMem(lo)
            (o and 0xFF0) == 0xFB0 -> b = readMem(lo)
            (o and 0xFF0) == 0xF80 -> writeMem(lo, a)
            (o and 0xFE0) == 0xDC0 -> {
                val v = if (o < 0xDD0) a else b
                flagZ = (v == lo); flagC = (v < lo); k = 7L
            }
            o == 0xF01 -> { flagZ = (a == b); flagC = (a < b); k = 7L }
            (o and 0xFF0) == 0xC00 || o == 0xA81 || (o and 0xFF0) == 0xC40 -> {
                val v = a + (if (o == 0xA81) b else lo) + (if ((o and 0xFF0) == 0xC40 && flagC) 1 else 0)
                a = v and 15; flagC = (v > 15); flagZ = (a == 0); k = 7L
            }
            o == 0xA91 -> {
                val v = a + b + (if (flagC) 1 else 0)
                a = v and 15; flagC = (v > 15); flagZ = (a == 0); k = 7L
            }
            (o and 0xFF0) == 0xC80 -> { a = a and lo; flagZ = (a == 0); k = 7L }
            (o and 0xFE0) == 0xE40 -> pagingPset(pc, o)
            hi8 == 4 -> {
                push(n)
                n = pagingCall(pc, o and 255)
                k = 7L
            }
            hi8 == 0 || hi8 == 2 || hi8 == 3 || hi8 == 6 || hi8 == 7 -> {
                val take = (hi8 == 0) || (hi8 == 2 && flagC) || (hi8 == 3 && !flagC) ||
                    (hi8 == 6 && flagZ) || (hi8 == 7 && !flagZ)
                if (take) n = pagingJump(o and 255)
            }
            o == 0xFFB || o == 0xFFF -> k = if (o == 0xFFB) 5L else 7L
            else -> {
                fault = true
                faultPc = pc
                faultOpcode = o
                return false
            }
        }
        if (n >= 32768) {
            fault = true
            faultPc = pc
            faultOpcode = o
            return false
        }
        pc = n
        cycles += k
        defer = ((o and 0xFE0) == 0xE40) || (o == 0xF48)
        if ((o and 0xFE0) != 0xE40) pagingComplete(pc)
        return !fault
    }

    override fun stepCycles(cyclesToRun: Long) {
        if (cyclesToRun <= 0L || fault || !readerActive) return
        val target = cycles + cyclesToRun
        var guard = 0
        val maxInstr = (cyclesToRun / 2L).coerceIn(25_000L, 400_000L).toInt()
        while (cycles < target && guard < maxInstr && !fault) {
            if (!stepOne(target)) break
            guard++
        }
    }

    override fun getVram(): ByteArray = vram

    override fun setButton(buttonName: String, pressed: Boolean) {
        val bit = when (buttonName.lowercase()) {
            "btnleft", "left", "a", "select" -> 4
            "btncenter", "center", "middle", "b", "execute", "ok" -> 2
            "btnright", "right", "c", "cancel" -> 1
            else -> return
        }
        pressedMask = if (pressed) (pressedMask or bit) else (pressedMask and bit.inv())
        keys = (15 xor (pressedMask and 7)) and 15
    }

    override fun drainAudioEvents(wallTimeSec: Double): ByteArray {
        lastAudioWallSec = wallTimeSec
        lastAudioCycle = cycles
        return audioBatch.drain()
    }

    override fun syncClockNow(
        month: Int,
        day: Int,
        hour24: Int,
        minute: Int,
        second: Int,
        force: Boolean
    ): Pair<Boolean, String> {
        if (ram.size <= 0x81) return Pair(false, "Devilgotchi RAM unavailable")
        // Exact TamaNest main/classic_game.c:1117-1121 & 1161-1168 Devilgotchi (TNX) 4-bit BCD nibble addresses:
        // $80 = hour tens, $81 = hour ones, $39 = min tens, $37 = min ones, $38 = sec tens, $35 = sec ones
        if (!force) {
            if (cycles < 40_000L) return Pair(false, "Waiting for Devilgotchi boot")
            val curH10 = ram[0x80].toInt() and 0x0F
            val curH1 = ram[0x81].toInt() and 0x0F
            val curM10 = ram[0x39].toInt() and 0x0F
            val curM1 = ram[0x37].toInt() and 0x0F
            if (curH10 > 2 || curH1 > 9 || curM10 > 5 || curM1 > 9) {
                return Pair(false, "Waiting for Devilgotchi clock initialization")
            }
        }
        val hr = ((hour24 % 24) + 24) % 24
        val mn = ((minute % 60) + 60) % 60
        val sc = ((second % 60) + 60) % 60
        ram[0x80] = (hr / 10).toByte()
        ram[0x81] = (hr % 10).toByte()
        ram[0x39] = (mn / 10).toByte()
        ram[0x37] = (mn % 10).toByte()
        ram[0x38] = (sc / 10).toByte()
        ram[0x35] = (sc % 10).toByte()
        val h12 = if (hr % 12 == 0) 12 else hr % 12
        val ampm = if (hr >= 12) "PM" else "AM"
        return Pair(true, "Synced Devilgotchi clock to $h12:${"%02d".format(mn)} $ampm")
    }

    override fun exportStateBytes(): ByteArray {
        val baos = ByteArrayOutputStream(5120)
        val out = DataOutputStream(baos)
        out.writeInt(STATE_MAGIC)
        out.writeInt(STATE_VERSION)
        out.writeInt(readerPtr)
        out.writeInt(readerUpperPtr)
        out.writeBoolean(readerFault)
        out.writeInt(pagingPage)
        out.writeInt(pagingPrefix)
        out.writeBoolean(pagingDeferred)
        out.writeInt(tonePitch)
        out.writeInt(toneActivePitch)
        out.writeBoolean(toneGate)
        out.writeInt(pc)
        out.writeInt(x)
        out.writeInt(y)
        out.writeInt(a)
        out.writeInt(b)
        out.writeInt(sp)
        out.writeInt(factor)
        out.writeBoolean(flagZ)
        out.writeBoolean(flagC)
        out.writeBoolean(flagI)
        out.writeBoolean(pending)
        out.writeBoolean(halted)
        out.writeBoolean(defer)
        out.writeBoolean(fault)
        out.writeLong(cycles)
        out.writeLong(nextIrq)
        out.writeLong(irqs)
        out.writeLong(sleepCycles)
        out.writeLong(merged)
        out.writeLong(secEvents)
        out.writeLong(maxActive)
        out.writeLong(lastWake)
        out.writeLong(audioAnchor)
        out.write(ram)
        out.write(lcd)
        out.flush()
        return baos.toByteArray()
    }

    override fun importStateBytes(stateBytes: ByteArray): Boolean {
        if (stateBytes.size < 4096) return false
        return try {
            val inp = DataInputStream(ByteArrayInputStream(stateBytes))
            val magic = inp.readInt()
            val ver = inp.readInt()
            if (magic != STATE_MAGIC || ver != STATE_VERSION) return false
            readerPtr = inp.readInt() and 0xFFFFF
            readerUpperPtr = inp.readInt() and 0xFFFFF
            readerFault = inp.readBoolean()
            pagingPage = inp.readInt() and 0x7F
            pagingPrefix = inp.readInt().coerceIn(-1, 3)
            pagingDeferred = inp.readBoolean()
            tonePitch = inp.readInt() and 0xFF
            toneActivePitch = inp.readInt() and 0xFF
            toneGate = inp.readBoolean()
            pc = inp.readInt() and 0x7FFF
            x = inp.readInt() and 0xFFF
            y = inp.readInt() and 0xFFF
            a = inp.readInt() and 15
            b = inp.readInt() and 15
            sp = inp.readInt() and 0xFF
            factor = inp.readInt() and 15
            flagZ = inp.readBoolean()
            flagC = inp.readBoolean()
            flagI = inp.readBoolean()
            pending = inp.readBoolean()
            halted = inp.readBoolean()
            defer = inp.readBoolean()
            fault = inp.readBoolean()
            cycles = inp.readLong()
            nextIrq = inp.readLong()
            irqs = inp.readLong()
            sleepCycles = inp.readLong()
            merged = inp.readLong()
            secEvents = inp.readLong()
            maxActive = inp.readLong()
            lastWake = inp.readLong()
            audioAnchor = inp.readLong()
            inp.readFully(ram)
            inp.readFully(lcd)
            pressedMask = 0
            keys = 15
            lastEmittedPitch = 0
            audioBatch.clear()
            projectToVram()
            true
        } catch (_: Exception) {
            false
        }
    }
}
