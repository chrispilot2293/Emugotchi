package com.brickemupy.android.cores.pix

import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * Pure Kotlin port of `maragotchi/tamacube/firmware/pix/pc_core/pix_audio.c`:
 * Timer 6 PWM channel 1 square-wave audio synthesizer for Tamagotchi Pix.
 */
class PixAudio(
    private val sampleRate: Int = 44_100
) {
    companion object {
        private const val AMP = 16000L
        private const val T6 = 0x4000_6000
        private const val CH = 1
        private const val SND_EVENTS = 512
        private const val FPS = 75
    }

    private val evT = LongArray(SND_EVENTS)
    private val evOn = BooleanArray(SND_EVENTS)
    private val evP = LongArray(SND_EVENTS)
    private val evS = LongArray(SND_EVENTS)
    private val evZ = LongArray(SND_EVENTS)
    private var head = 0
    private var count = 0

    private var on = false
    private var curOn = false
    private var P = 0L
    private var S = 0L
    private var Z = 0L
    private var cP = 0L
    private var cS = 0L
    private var cZ = 0L
    private var pos = 0L
    private var silence = 0L
    private var silAcc = 0

    fun reset() {
        on = false; curOn = false
        P = 0L; S = 0L; Z = 0L
        cP = 0L; cS = 0L; cZ = 0L
        pos = 0L; head = 0; count = 0
    }

    fun onTimer6Write(
        off: Int,
        v: Int,
        wasRunning: Boolean,
        nowCycles: Long,
        cpuHz: Long,
        ioGet: (Int) -> Int
    ) {
        if (off != 0 && off != 8 && off != 0x14 && off != 0x18 + 4 * CH && off != 0x24 && off != 0x34) return
        var zero = if (on) Z else nowCycles
        if (off == 0 && ((v and 2) != 0 || ((v and 1) != 0 && !wasRunning))) zero = nowCycles
        val k = (ioGet(T6 + 8).toLong() and 0xFFFF_FFFFL) + 1L
        val period = (ioGet(T6 + 0x24).toLong() and 0xFFFF_FFFFL) * k
        var sw = (ioGet(T6 + 0x18 + 4 * CH).toLong() and 0xFFFF_FFFFL) * k
        val active = ((ioGet(T6) and 1) != 0) && ((ioGet(T6 + 0x34) and (1 shl CH)) != 0) && period > 0L
        if (sw > period) sw = period
        if (active == on && (!active || (period == P && sw == S && zero == Z))) return
        on = active
        P = if (active) period else 0L
        S = if (active) sw else 0L
        Z = if (active) zero else 0L
        push(nowCycles, active, P, S, Z, nowCycles, cpuHz)
    }

    private fun applyHead() {
        curOn = evOn[head]
        cP = evP[head]
        cS = evS[head]
        cZ = evZ[head]
        head = (head + 1) % SND_EVENTS
        count--
    }

    private fun highCycles(p: Long, s: Long, z: Long, x: Long): Long {
        if (p <= 0L) return 0L
        val d = x - z
        val n = d / p
        val r = d - n * p
        return n * (p - s) + if (r > s) r - s else 0L
    }

    private fun sampleAt(b0: Long, b1: Long, cps: Long): Short {
        if (!curOn && (count == 0 || evT[head] >= b1)) return 0
        var acc = 0.0
        var s0 = b0
        while (true) {
            val last = count == 0 || evT[head] >= b1
            val s1 = if (last) b1 else evT[head]
            if (curOn && s1 > s0 && cP > 0L && cP < (1L shl 31)) {
                val dc = s1 - s0
                val h0 = highCycles(cP, cS, cZ, s0)
                val h1 = highCycles(cP, cS, cZ, s1)
                val dh = h1 - h0
                val mean = dc.toDouble() * (cP - cS).toDouble() / cP.toDouble()
                acc += AMP.toDouble() * (dh.toDouble() - mean) / cps.toDouble()
            }
            if (last) break
            applyHead()
            s0 = s1
        }
        return acc.toInt().coerceIn(-32767, 32767).toShort()
    }

    private fun synth(out: ShortArray?, outOffset: Int, maxN: Int, nowCycles: Long, cpuHz: Long): Int {
        val rRate = sampleRate.toLong()
        val now = nowCycles * rRate
        if (now <= pos || cpuHz <= 0L) return 0
        val avail = ((now - pos) / cpuHz).toInt()
        val n = minOf(maxN, avail)
        if (n <= 0) return 0
        if (out != null && !curOn && count == 0) {
            out.fill(0, outOffset, outOffset + n)
            pos += n.toLong() * cpuHz
            return n
        }
        val hq = cpuHz / rRate
        val hr = cpuHz % rRate
        var q = pos / rRate
        var rem = pos % rRate
        for (i in 0 until n) {
            val b0 = q
            var r1 = rem + hr
            val carry = if (r1 >= rRate) 1L else 0L
            if (r1 >= rRate) r1 -= rRate
            val b1 = q + hq + carry
            if (out != null) {
                val span = (b1 - b0).coerceAtLeast(1L)
                out[outOffset + i] = sampleAt(b0, b1, span)
            } else {
                while (count > 0 && evT[head] < b1) applyHead()
            }
            pos += cpuHz
            q = b1
            rem = r1
        }
        return n
    }

    private fun push(t: Long, isOn: Boolean, p: Long, s: Long, z: Long, nowCycles: Long, cpuHz: Long) {
        while (count == SND_EVENTS) {
            val rRate = sampleRate.toLong()
            val want = (evT[head] + 1L) * rRate
            val k = if (want > pos && cpuHz > 0L) ((want - pos + cpuHz - 1L) / cpuHz).toInt().coerceAtLeast(1) else 1
            synth(null, 0, k, nowCycles, cpuHz)
            if (count == SND_EVENTS) applyHead()
        }
        val idx = (head + count) % SND_EVENTS
        evT[idx] = t; evOn[idx] = isOn; evP[idx] = p; evS[idx] = s; evZ[idx] = z
        count++
    }

    fun frameOff() {
        silAcc += sampleRate
        silence += (silAcc / FPS).toLong()
        silAcc %= FPS
        if (silence > sampleRate.toLong()) silence = sampleRate.toLong()
    }

    fun trim(nowCycles: Long, cpuHz: Long) {
        val rRate = sampleRate.toLong()
        val now = nowCycles * rRate
        if (cpuHz <= 0L || now <= pos || (now - pos) / cpuHz <= rRate) return
        val drop = (((now - pos) / cpuHz) - rRate / 2L).toInt().coerceAtLeast(0)
        if (drop > 0) synth(null, 0, drop, nowCycles, cpuHz)
    }

    fun take(out: ShortArray, powerOn: Boolean, nowCycles: Long, cpuHz: Long): Int {
        var k = 0
        val max = out.size
        if (powerOn) {
            while (silence > 0L && k < max) { out[k++] = 0; silence-- }
            k += synth(out, k, max - k, nowCycles, cpuHz)
        } else {
            k += synth(out, k, max - k, nowCycles, cpuHz)
            while (silence > 0L && k < max) { out[k++] = 0; silence-- }
        }
        return k
    }

    fun writeState(out: DataOutputStream) {
        out.writeBoolean(on); out.writeBoolean(curOn)
        out.writeLong(P); out.writeLong(S); out.writeLong(Z)
        out.writeLong(cP); out.writeLong(cS); out.writeLong(cZ)
        out.writeLong(pos); out.writeLong(silence); out.writeInt(silAcc)
        out.writeInt(count)
        for (i in 0 until count) {
            val idx = (head + i) % SND_EVENTS
            out.writeLong(evT[idx]); out.writeBoolean(evOn[idx])
            out.writeLong(evP[idx]); out.writeLong(evS[idx]); out.writeLong(evZ[idx])
        }
    }

    fun readState(inp: DataInputStream) {
        on = inp.readBoolean(); curOn = inp.readBoolean()
        P = inp.readLong(); S = inp.readLong(); Z = inp.readLong()
        cP = inp.readLong(); cS = inp.readLong(); cZ = inp.readLong()
        pos = inp.readLong(); silence = inp.readLong(); silAcc = inp.readInt()
        val cnt = inp.readInt().coerceIn(0, SND_EVENTS)
        head = 0; count = cnt
        for (i in 0 until cnt) {
            evT[i] = inp.readLong(); evOn[i] = inp.readBoolean()
            evP[i] = inp.readLong(); evS[i] = inp.readLong(); evZ[i] = inp.readLong()
        }
    }
}
