package com.brickemupy.android.cores.pix

import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * Pure Kotlin (ART) port of `maragotchi/tamacube/firmware/pix/pc_core/arm_core.c`
 * (ARMv7-M / Cortex-M3 Thumb & Thumb-2 interpreter for Sonix SNC7320A Tamagotchi Pix).
 *
 * Includes:
 * - Full Thumb-16 and Thumb-2 32-bit ISA (IT blocks, bitfields, SSAT/USAT, SDIV/UDIV, UMULL/SMULL/UMLAL/SMLAL, TBB/TBH, LDRD/STRD, MRS/MSR)
 * - NVIC (96 external IRQs + 16 system exceptions), SysTick, SCB (VTOR/ICSR/AIRCR/SCR/CCR/SHPR/SHCSR), STIR
 * - Peripheral bit-band alias (`0x42000000..0x43FFFFFF`)
 * - FreeRTOS idle-task skip (`idlePc` + `idleUnless`) and guarded wait-loop fast-forward (`idleTab`)
 * - Exact NOR flash write semantics (`&= byte` + dirty sector marking)
 */
class PixArmCpu(
    private val mem: PixMemory,
    private val mmioRd: (addr: Int, size: Int) -> Int,
    private val mmioWr: (addr: Int, size: Int, value: Int) -> Unit
) {
    companion object {
        const val NEXC = 112
        const val IDLE_N = 4
        const val IDLE_WORDS = 18
        const val NEVER = Long.MAX_VALUE

        const val STOP_NONE = 0
        const val STOP_HOST = 1
        const val STOP_BUS = 2
        const val STOP_UNDEF = 3
        const val STOP_STATE = 4
        const val STOP_BKPT = 5
        const val STOP_RESETREQ = 6
    }

    val r = IntArray(16)
    var n: Int = 0       // N flag is bit 31
    var z: Int = 0       // Z flag is (z == 0)
    var c: Int = 0       // 0 or 1
    var v: Int = 0       // 0 or 1
    var q: Int = 0       // 0 or 1
    var itstate: Int = 0
    var ipsr: Int = 0
    var primask: Int = 0
    var faultmask: Int = 0
    var basepri: Int = 0
    var control: Int = 0
    var mspBank: Int = 0
    var pspBank: Int = 0
    var cycles: Long = 0L
    var idleCycles: Long = 0L

    var stopWhy: Int = STOP_NONE
    var sleeping: Boolean = false
    var irqCheck: Boolean = false
    var nactive: Int = 0
    var faultAddr: Int = 0
    var faultPc: Int = 0

    val pending = ByteArray(NEXC)
    val active = ByteArray(NEXC)
    val enabled = ByteArray(NEXC)
    val prio = ByteArray(NEXC)
    val line = ByteArray(NEXC)
    var nlines: Int = 0

    var vtor: Int = 0
    var ccr: Int = 0x200
    var aircr: Int = 0
    var scr: Int = 0
    var shcsr: Int = 0
    var stCsr: Int = 0
    var stRvr: Int = 0
    var stFrozen: Int = 0
    var stZeroAt: Long = NEVER

    // Idle loop & guarded wait-loop fast-forwarding
    var idlePc: Int = -1
    var idleUnless: Int = 0
    private val idleTab = IntArray(IDLE_N)
    private var nidle: Int = 0
    private var epoch: Int = 0
    private val idleSeen = IntArray(IDLE_N)
    private val idleSnap = Array(IDLE_N) { IntArray(IDLE_WORDS) }

    private var cur: Int = 0
    private var inRun: Boolean = false
    private var evAt: Long = 0L
    private var left: Int = 0
    private var attn: Boolean = false

    fun currentCycles(): Long = if (inRun) evAt - left.toLong() else cycles

    fun init() {
        r.fill(0)
        n = 0; z = 0; c = 0; v = 0; q = 0
        itstate = 0; ipsr = 0
        primask = 0; faultmask = 0; basepri = 0; control = 0
        mspBank = 0; pspBank = 0
        cycles = 0L; idleCycles = 0L
        stopWhy = STOP_NONE; sleeping = false; irqCheck = false; nactive = 0
        faultAddr = 0; faultPc = 0
        pending.fill(0); active.fill(0); enabled.fill(0); prio.fill(0); line.fill(0)
        nlines = 0
        vtor = 0; ccr = 0x200; aircr = 0; scr = 0; shcsr = 0
        stCsr = 0; stRvr = 0; stFrozen = 0; stZeroAt = NEVER
        idlePc = -1; idleUnless = 0; nidle = 0
        epoch = 0; idleSeen.fill(0)
        inRun = false; attn = false
    }

    fun reset(vtorAddr: Int) {
        val savedIdlePc = idlePc
        val savedIdleUnless = idleUnless
        val savedNidle = nidle
        val savedIdleTab = idleTab.copyOf()
        init()
        idlePc = savedIdlePc
        idleUnless = savedIdleUnless
        nidle = savedNidle
        savedIdleTab.copyInto(idleTab)
        vtor = vtorAddr
        ccr = 0x200
        r[13] = rd32(vtorAddr) and 3.inv()
        r[15] = rd32(vtorAddr + 4) and 1.inv()
        r[14] = -1
    }

    fun clearIdlePoints() {
        nidle = 0
        idleSeen.fill(0)
    }

    fun addIdlePoint(addr: Int) {
        if (nidle < IDLE_N) {
            idleTab[nidle++] = addr and 1.inv()
        }
    }

    fun stop(why: Int = STOP_HOST, addr: Int = 0) {
        if (stopWhy == STOP_NONE) {
            stopWhy = why
            faultAddr = addr
            faultPc = cur
        }
        attn = true
    }

    fun setIrq(nExt: Int, level: Boolean) {
        val idx = 16 + nExt
        if (nExt < 0 || idx >= NEXC) return
        pending[idx] = if (level) 1 else 0
        irqCheck = true
        attn = true
    }

    fun setLine(nExt: Int, level: Boolean) {
        val idx = 16 + nExt
        if (nExt < 0 || idx >= NEXC) return
        val lv: Byte = if (level) 1 else 0
        if (line[idx] != lv) {
            nlines += if (level) 1 else -1
            line[idx] = lv
        }
        irqCheck = true
        attn = true
    }

    // ---- Memory Access ----

    private fun slowRead(a: Int, size: Int): Int {
        epoch++
        if (inRun) cycles = evAt - left.toLong()
        if ((a ushr 12) == 0xE000E) {
            val w = scsRead(a and 3.inv()) ushr (8 * (a and 3))
            return if (size == 4) w else w and ((1 shl (8 * size)) - 1)
        }
        if ((a ushr 25) == 0x21) { // peripheral bit-band alias 0x42000000..0x43FFFFFF
            val off = a - 0x4200_0000
            val wordAddr = 0x4000_0000 + ((off ushr 5) and 3.inv())
            val bit = (off ushr 2) and 31
            return (rd32(wordAddr) ushr bit) and 1
        }
        val u = a.toLong() and 0xFFFF_FFFFL
        if (u >= 0x4000_0000L && u < 0x6000_0000L) return mmioRd(a, size)
        stop(STOP_BUS, a)
        return 0
    }

    private fun slowWrite(a: Int, size: Int, v: Int) {
        epoch++
        if (inRun) cycles = evAt - left.toLong()
        attn = true
        val masked = if (size == 4) v else v and ((1 shl (8 * size)) - 1)
        if ((a ushr 12) == 0xE000E) {
            scsWrite(a, size, masked)
            return
        }
        if ((a ushr 25) == 0x21) {
            val off = a - 0x4200_0000
            val wordAddr = 0x4000_0000 + ((off ushr 5) and 3.inv())
            val bitMask = 1 shl ((off ushr 2) and 31)
            val x = rd32(wordAddr)
            wr32(wordAddr, if ((masked and 1) != 0) x or bitMask else x and bitMask.inv())
            return
        }
        val u = a.toLong() and 0xFFFF_FFFFL
        if (u >= 0x4000_0000L && u < 0x6000_0000L) {
            mmioWr(a, size, masked)
            return
        }
        stop(STOP_BUS, a)
    }

    fun rd8(a: Int): Int {
        val v = mem.tryRead8(a)
        return if (v >= 0) v else slowRead(a, 1)
    }

    fun rd16(a: Int): Int {
        val v = mem.tryRead16(a)
        return if (v >= 0) v else slowRead(a, 2)
    }

    fun rd32(a: Int): Int {
        val fast = mem.tryRead32Fast(a)
        if (fast != PixMemory.MISS_LONG) return fast.toInt()
        return slowRead(a, 4)
    }

    fun wr8(a: Int, v: Int) {
        if (!mem.tryWrite8(a, v)) slowWrite(a, 1, v)
    }

    fun wr16(a: Int, v: Int) {
        if (!mem.tryWrite16(a, v)) slowWrite(a, 2, v)
    }

    fun wr32(a: Int, v: Int) {
        if (!mem.tryWrite32(a, v)) slowWrite(a, 4, v)
    }

    // ---- Status & Stacks ----

    private fun fn(): Int = n ushr 31
    private fun fz(): Int = if (z == 0) 1 else 0

    private fun getXpsr(): Int =
        (fn() shl 31) or (fz() shl 30) or (c shl 29) or (v shl 28) or (q shl 27) or
            ((itstate and 3) shl 25) or (1 shl 24) or ((itstate ushr 2) shl 10) or ipsr

    private fun setFlags(x: Int) {
        n = x and Int.MIN_VALUE
        z = if (((x ushr 30) and 1) != 0) 0 else 1
        c = (x ushr 29) and 1
        v = (x ushr 28) and 1
        q = (x ushr 27) and 1
    }

    private fun pspActive(): Boolean = ipsr == 0 && (control and 2) != 0
    private fun getMsp(): Int = if (pspActive()) mspBank else r[13]
    private fun getPsp(): Int = if (pspActive()) r[13] else pspBank
    private fun setMsp(valIn: Int) { if (pspActive()) mspBank = valIn else r[13] = valIn }
    private fun setPsp(valIn: Int) { if (pspActive()) r[13] = valIn else pspBank = valIn }

    // ---- Exceptions & NVIC ----

    private fun prioOf(exc: Int): Int = when (exc) {
        1 -> -3
        2 -> -2
        3 -> -1
        else -> prio[exc].toInt() and 0xFF
    }

    private fun execPrio(): Int {
        var p = 256
        if (nactive > 0) {
            for (exc in 1 until NEXC) {
                if (active[exc].toInt() != 0) {
                    val pr = prioOf(exc)
                    if (pr < p) p = pr
                }
            }
        }
        if (basepri != 0 && basepri < p) p = basepri
        if (primask != 0 && p > 0) p = 0
        if (faultmask != 0 && p > -1) p = -1
        return p
    }

    private fun irqAny(): Boolean {
        if (nlines > 0) return true
        for (i in 0 until NEXC) if (pending[i].toInt() != 0) return true
        return false
    }

    private fun exceptionEntry(exc: Int, retAddr: Int) {
        epoch++
        val sp = r[13]
        var xpsr = getXpsr() and 0x200.inv()
        val frame = if ((ccr and 0x200) != 0 && (sp and 4) != 0) {
            xpsr = xpsr or 0x200
            (sp - 0x20) and 4.inv()
        } else {
            sp - 0x20
        }
        wr32(frame, r[0]); wr32(frame + 4, r[1]); wr32(frame + 8, r[2]); wr32(frame + 12, r[3])
        wr32(frame + 16, r[12]); wr32(frame + 20, r[14]); wr32(frame + 24, retAddr); wr32(frame + 28, xpsr)
        val lr = when {
            ipsr != 0 -> 0xFFFF_FFF1.toInt()
            (control and 2) != 0 -> 0xFFFF_FFFD.toInt()
            else -> 0xFFFF_FFF9.toInt()
        }
        r[13] = frame
        if (pspActive()) {
            pspBank = r[13]
            r[13] = mspBank
        }
        ipsr = exc
        control = control and 2.inv()
        r[14] = lr
        itstate = 0
        if (active[exc].toInt() == 0) nactive++
        active[exc] = 1
        pending[exc] = 0
        r[15] = rd32(vtor + 4 * exc) and 1.inv()
        irqCheck = true
        attn = true
    }

    private fun excReturn(vIn: Int) {
        epoch++
        val exc = ipsr
        val mode = vIn and 0xF
        if (exc == 0 || (mode != 1 && mode != 9 && mode != 0xD)) {
            stop(STOP_STATE, vIn)
            return
        }
        if (active[exc].toInt() != 0) {
            active[exc] = 0
            nactive--
        }
        if (mode == 0xD) {
            mspBank = r[13]
            r[13] = pspBank
            control = control or 2
        } else if (mode == 9) {
            control = control and 2.inv()
        }
        val f = r[13]
        r[0] = rd32(f); r[1] = rd32(f + 4); r[2] = rd32(f + 8); r[3] = rd32(f + 12)
        r[12] = rd32(f + 16); r[14] = rd32(f + 20)
        val pc = rd32(f + 24)
        val xpsr = rd32(f + 28)
        r[13] = f + 0x20 + if ((xpsr and 0x200) != 0) 4 else 0
        setFlags(xpsr)
        itstate = ((xpsr ushr 25) and 3) or (((xpsr ushr 10) and 0x3F) shl 2)
        ipsr = xpsr and 0x1FF
        r[15] = pc and 1.inv()
        irqCheck = true
        attn = true
    }

    private fun checkIrqs() {
        irqCheck = false
        var best = 0
        var bp = 256
        if (nlines > 0) {
            for (exc in 16 until NEXC) {
                if (line[exc].toInt() != 0) pending[exc] = 1
            }
        }
        for (exc in 2 until NEXC) {
            if (pending[exc].toInt() != 0 && (exc < 16 || enabled[exc].toInt() != 0)) {
                val pr = prioOf(exc)
                if (pr < bp) {
                    bp = pr
                    best = exc
                }
            }
        }
        if (best == 0) return
        sleeping = false
        if (bp < execPrio()) exceptionEntry(best, r[15])
    }

    private fun branchX(target: Int) {
        if ((target and 0xF000_0000.toInt()) == 0xF000_0000.toInt() && ipsr != 0) {
            excReturn(target)
            return
        }
        if ((target and 1) == 0) {
            stop(STOP_STATE, target)
            return
        }
        r[15] = target and 1.inv()
    }

    // ---- System Control Space (SysTick, NVIC, SCB) ----

    private fun systickFire() {
        epoch++
        stCsr = stCsr or 0x10000
        if ((stCsr and 2) != 0) {
            pending[15] = 1
            irqCheck = true
            attn = true
        }
        stZeroAt = if (stRvr != 0) stZeroAt + stRvr.toLong() + 1L else NEVER
    }

    private fun bitsOf(arr: ByteArray, first: Int): Int {
        var w = 0
        for (i in 0 until 32) {
            if (first + i < NEXC && arr[first + i].toInt() != 0) w = w or (1 shl i)
        }
        return w
    }

    private fun scsRead(a: Int): Int {
        val u = a.toLong() and 0xFFFF_FFFFL
        if (u in 0xE000_E100L until 0xE000_E400L) {
            val first = 16 + 32 * ((a and 0x7F) ushr 2)
            return when {
                u < 0xE000_E200L -> bitsOf(enabled, first)
                u < 0xE000_E300L -> bitsOf(pending, first)
                else -> bitsOf(active, first)
            }
        }
        if (u >= 0xE000_E400L && u < 0xE000_E400L + NEXC - 16) {
            val base = 16 + (u - 0xE000_E400L).toInt()
            return (prio[base].toInt() and 0xFF) or
                ((prio[base + 1].toInt() and 0xFF) shl 8) or
                ((prio[base + 2].toInt() and 0xFF) shl 16) or
                ((prio[base + 3].toInt() and 0xFF) shl 24)
        }
        if (u in 0xE000_ED18L until 0xE000_ED24L) {
            val base = 4 + (u - 0xE000_ED18L).toInt()
            return (prio[base].toInt() and 0xFF) or
                ((prio[base + 1].toInt() and 0xFF) shl 8) or
                ((prio[base + 2].toInt() and 0xFF) shl 16) or
                ((prio[base + 3].toInt() and 0xFF) shl 24)
        }
        return when (a) {
            0xE000_E004.toInt() -> 2
            0xE000_E010.toInt() -> {
                val res = stCsr
                stCsr = stCsr and 0x10000.inv()
                res
            }
            0xE000_E014.toInt() -> stRvr
            0xE000_E018.toInt() -> if ((stCsr and 1) != 0) ((stZeroAt - cycles).toInt() and 0xFFFFFF) else stFrozen
            0xE000_ED00.toInt() -> 0x412F_C231
            0xE000_ED04.toInt() -> {
                var res = ipsr
                var best = 0
                var bp = 256
                var ext = false
                for (exc in 2 until NEXC) {
                    if (pending[exc].toInt() == 0) continue
                    if (exc >= 16) ext = true
                    if (exc < 16 || enabled[exc].toInt() != 0) {
                        val pr = prioOf(exc)
                        if (pr < bp) { bp = pr; best = exc }
                    }
                }
                res = res or (best shl 12)
                if (ext) res = res or (1 shl 22)
                if (pending[15].toInt() != 0) res = res or (1 shl 26)
                if (pending[14].toInt() != 0) res = res or (1 shl 28)
                if (nactive <= 1) res = res or (1 shl 11)
                res
            }
            0xE000_ED08.toInt() -> vtor
            0xE000_ED0C.toInt() -> 0xFA05_0000.toInt() or (aircr and 0x700)
            0xE000_ED10.toInt() -> scr
            0xE000_ED14.toInt() -> ccr
            0xE000_ED24.toInt() -> shcsr
            else -> 0
        }
    }

    private fun scsWrite32(a: Int, vIn: Int) {
        val u = a.toLong() and 0xFFFF_FFFFL
        if (u in 0xE000_E100L until 0xE000_E300L) {
            val first = 16 + 32 * ((a and 0x7F) ushr 2)
            val arr = if (u < 0xE000_E200L) enabled else pending
            val to: Byte = if ((a and 0x80) == 0) 1 else 0
            for (i in 0 until 32) {
                if (((vIn ushr i) and 1) != 0 && first + i < NEXC) arr[first + i] = to
            }
            irqCheck = true
            attn = true
            return
        }
        when (a) {
            0xE000_E010.toInt() -> {
                if ((vIn and 1) != 0 && (stCsr and 1) == 0) {
                    stZeroAt = cycles + (if (stFrozen != 0) stFrozen.toLong() else stRvr.toLong() + 1L)
                }
                if ((vIn and 1) == 0 && (stCsr and 1) != 0) {
                    stFrozen = (stZeroAt - cycles).toInt() and 0xFFFFFF
                    stZeroAt = NEVER
                }
                stCsr = (stCsr and 0x10000) or (vIn and 7)
            }
            0xE000_E014.toInt() -> stRvr = vIn and 0xFFFFFF
            0xE000_E018.toInt() -> {
                stFrozen = 0
                stCsr = stCsr and 0x10000.inv()
                if ((stCsr and 1) != 0) stZeroAt = cycles + stRvr.toLong() + 1L
            }
            0xE000_ED04.toInt() -> {
                if ((vIn and (1 shl 28)) != 0) pending[14] = 1
                if ((vIn and (1 shl 27)) != 0) pending[14] = 0
                if ((vIn and (1 shl 26)) != 0) pending[15] = 1
                if ((vIn and (1 shl 25)) != 0) pending[15] = 0
                if ((vIn and Int.MIN_VALUE) != 0) pending[2] = 1
                irqCheck = true
                attn = true
            }
            0xE000_ED08.toInt() -> vtor = vIn and 0x7F.inv()
            0xE000_ED0C.toInt() -> {
                if ((vIn ushr 16) == 0x05FA) {
                    aircr = vIn and 0x700
                    if ((vIn and 4) != 0) stop(STOP_RESETREQ, a)
                }
            }
            0xE000_ED10.toInt() -> scr = vIn
            0xE000_ED14.toInt() -> ccr = vIn
            0xE000_ED24.toInt() -> shcsr = vIn
            0xE000_EF00.toInt() -> {
                val ext = vIn and 0x1FF
                if (ext < NEXC - 16) {
                    pending[16 + ext] = 1
                    irqCheck = true
                    attn = true
                }
            }
        }
    }

    private fun scsWrite(a: Int, size: Int, vIn: Int) {
        var allPrio = true
        for (i in 0 until size) {
            val bu = (a + i).toLong() and 0xFFFF_FFFFL
            if (bu >= 0xE000_E400L && bu < 0xE000_E400L + NEXC - 16) {
                prio[16 + (bu - 0xE000_E400L).toInt()] = ((vIn ushr (8 * i)) and 0xFF).toByte()
            } else if (bu in 0xE000_ED18L until 0xE000_ED24L) {
                prio[4 + (bu - 0xE000_ED18L).toInt()] = ((vIn ushr (8 * i)) and 0xFF).toByte()
            } else {
                allPrio = false
                break
            }
        }
        if (allPrio) {
            irqCheck = true
            attn = true
            return
        }
        if (size == 4) {
            scsWrite32(a, vIn)
            return
        }
        val w = a and 3.inv()
        val wu = w.toLong() and 0xFFFF_FFFFL
        val sh = 8 * (a and 3)
        val mask = ((1 shl (8 * size)) - 1) shl sh
        if (wu in 0xE000_E100L until 0xE000_E300L || w == 0xE000_ED04.toInt()) {
            scsWrite32(w, vIn shl sh)
        } else {
            scsWrite32(w, (scsRead(w) and mask.inv()) or ((vIn shl sh) and mask))
        }
    }

    // ---- Arithmetic & Shifts ----

    private fun reg(i: Int): Int = if (i == 15) cur + 4 else r[i]

    private fun nz(x: Int) { n = x; z = x }

    private fun addC(a: Int, b: Int, cin: Int, setf: Boolean): Int {
        val res = a + b + cin
        if (setf) {
            val ua = a.toLong() and 0xFFFF_FFFFL
            val ur = res.toLong() and 0xFFFF_FFFFL
            c = if (cin != 0) { if (ur <= ua) 1 else 0 } else { if (ur < ua) 1 else 0 }
            v = (((a xor b).inv() and (a xor res)) ushr 31) and 1
            n = res
            z = res
        }
        return res
    }

    private var shiftCarryOut: Int = 0

    private fun shiftC(vIn: Int, type: Int, amt: Int, carryIn: Int): Int {
        shiftCarryOut = carryIn
        if (type == 4) {
            val res = (vIn ushr 1) or (carryIn shl 31)
            shiftCarryOut = vIn and 1
            return res
        }
        if (amt == 0) return vIn
        return when (type) {
            0 -> { // LSL
                if (amt < 32) {
                    shiftCarryOut = (vIn ushr (32 - amt)) and 1
                    vIn shl amt
                } else {
                    shiftCarryOut = if (amt == 32) vIn and 1 else 0
                    0
                }
            }
            1 -> { // LSR
                if (amt < 32) {
                    shiftCarryOut = (vIn ushr (amt - 1)) and 1
                    vIn ushr amt
                } else {
                    shiftCarryOut = if (amt == 32) vIn ushr 31 else 0
                    0
                }
            }
            2 -> { // ASR
                if (amt < 32) {
                    shiftCarryOut = (vIn ushr (amt - 1)) and 1
                    vIn shr amt
                } else {
                    shiftCarryOut = vIn ushr 31
                    if ((vIn ushr 31) != 0) -1 else 0
                }
            }
            else -> { // ROR
                val s = amt and 31
                val res = if (s != 0) (vIn ushr s) or (vIn shl (32 - s)) else vIn
                shiftCarryOut = res ushr 31
                res
            }
        }
    }

    private fun shiftImm(vIn: Int, type: Int, imm5: Int, carryIn: Int): Int {
        if (type == 0) return shiftC(vIn, 0, imm5, carryIn)
        if (type == 3) return if (imm5 != 0) shiftC(vIn, 3, imm5, carryIn) else shiftC(vIn, 4, 1, carryIn)
        return shiftC(vIn, type, if (imm5 != 0) imm5 else 32, carryIn)
    }

    private fun expandImmC(imm12: Int, carryIn: Int): Int {
        shiftCarryOut = carryIn
        val b = imm12 and 0xFF
        if ((imm12 and 0xC00) == 0) {
            return when ((imm12 ushr 8) and 3) {
                0 -> b
                1 -> (b shl 16) or b
                2 -> (b shl 24) or (b shl 8)
                else -> (b shl 24) or (b shl 16) or (b shl 8) or b
            }
        }
        val rot = imm12 ushr 7
        val u = 0x80 or (imm12 and 0x7F)
        val res = (u ushr rot) or (u shl (32 - rot))
        shiftCarryOut = res ushr 31
        return res
    }

    private fun condOk(cond: Int): Boolean {
        val res = when (cond ushr 1) {
            0 -> z == 0
            1 -> c != 0
            2 -> (n ushr 31) != 0
            3 -> v != 0
            4 -> c != 0 && z != 0
            5 -> (n ushr 31) == v
            6 -> (n ushr 31) == v && z != 0
            else -> return true
        }
        return if ((cond and 1) != 0) !res else res
    }

    private fun msrRead(sysm: Int): Int = when (sysm) {
        0, 1, 2, 3 -> (getXpsr() and 0xF800_0000.toInt()) or (if ((sysm and 1) != 0) ipsr else 0)
        5 -> ipsr
        6, 7 -> if ((sysm and 1) != 0) ipsr else 0
        8 -> getMsp()
        9 -> getPsp()
        16 -> primask
        17, 18 -> basepri
        19 -> faultmask
        20 -> control
        else -> 0
    }

    private fun msrWrite(sysm: Int, mask: Int, vIn: Int) {
        when (sysm) {
            0, 1, 2, 3 -> if ((mask and 2) != 0) setFlags(vIn)
            8 -> setMsp(vIn and 3.inv())
            9 -> setPsp(vIn and 3.inv())
            16 -> primask = vIn and 1
            17 -> basepri = vIn and 0xFF
            18 -> {
                val b = vIn and 0xFF
                if (b != 0 && (b < basepri || basepri == 0)) basepri = b
            }
            19 -> faultmask = vIn and 1
            20 -> {
                val was = pspActive()
                control = if (ipsr != 0) (control and 2) or (vIn and 1) else vIn and 3
                val now = pspActive()
                if (was && !now) { pspBank = r[13]; r[13] = mspBank }
                if (!was && now) { mspBank = r[13]; r[13] = pspBank }
            }
        }
        if (irqAny()) {
            irqCheck = true
            attn = true
        }
    }

    // ---- 16-bit Thumb Execution ----

    private fun exec16(op: Int, setf: Boolean) {
        val cur4 = cur + 4
        when (op ushr 11) {
            0, 1, 2 -> {
                val rd = op and 7
                val a = r[(op ushr 3) and 7]
                val res = shiftImm(a, op ushr 11, (op ushr 6) and 31, c)
                r[rd] = res
                if (setf) { nz(res); c = shiftCarryOut }
            }
            3 -> {
                val a = r[(op ushr 3) and 7]
                val bIdx = (op ushr 6) and 7
                val b = if ((op and 0x400) == 0) r[bIdx] else bIdx
                r[op and 7] = if ((op and 0x200) != 0) addC(a, b.inv(), 1, setf) else addC(a, b, 0, setf)
            }
            4 -> { val rd = (op ushr 8) and 7; r[rd] = op and 0xFF; if (setf) nz(r[rd]) }
            5 -> addC(r[(op ushr 8) and 7], (op and 0xFF).inv(), 1, true)
            6 -> { val rd = (op ushr 8) and 7; r[rd] = addC(r[rd], op and 0xFF, 0, setf) }
            7 -> { val rd = (op ushr 8) and 7; r[rd] = addC(r[rd], (op and 0xFF).inv(), 1, setf) }
            8 -> {
                if ((op and 0x400) == 0) {
                    val rd = op and 7
                    val a = r[rd]
                    val b = r[(op ushr 3) and 7]
                    var co = c
                    val res = when ((op ushr 6) and 15) {
                        0 -> a and b
                        1 -> a xor b
                        2 -> { val x = shiftC(a, 0, b and 0xFF, c); co = shiftCarryOut; x }
                        3 -> { val x = shiftC(a, 1, b and 0xFF, c); co = shiftCarryOut; x }
                        4 -> { val x = shiftC(a, 2, b and 0xFF, c); co = shiftCarryOut; x }
                        5 -> { r[rd] = addC(a, b, c, setf); return }
                        6 -> { r[rd] = addC(a, b.inv(), c, setf); return }
                        7 -> { val x = shiftC(a, 3, b and 0xFF, c); co = shiftCarryOut; x }
                        8 -> { nz(a and b); return }
                        9 -> { r[rd] = addC(b.inv(), 0, 1, setf); return }
                        10 -> { addC(a, b.inv(), 1, true); return }
                        11 -> { addC(a, b, 0, true); return }
                        12 -> a or b
                        13 -> a * b
                        14 -> a and b.inv()
                        else -> b.inv()
                    }
                    r[rd] = res
                    if (setf) { nz(res); c = co }
                } else {
                    val rd = (op and 7) or ((op ushr 4) and 8)
                    val rm = (op ushr 3) and 15
                    when ((op ushr 8) and 3) {
                        0 -> { val res = reg(rd) + reg(rm); if (rd == 15) r[15] = res and 1.inv() else r[rd] = res }
                        1 -> addC(reg(rd), reg(rm).inv(), 1, true)
                        2 -> { val res = reg(rm); if (rd == 15) r[15] = res and 1.inv() else r[rd] = res }
                        else -> {
                            val a = reg(rm)
                            if ((op and 0x80) != 0) r[14] = (cur + 2) or 1
                            branchX(a)
                        }
                    }
                }
            }
            9 -> r[(op ushr 8) and 7] = rd32((cur4 and 3.inv()) + ((op and 0xFF) shl 2))
            10, 11 -> {
                val addr = r[(op ushr 3) and 7] + r[(op ushr 6) and 7]
                val rd = op and 7
                when ((op ushr 9) and 7) {
                    0 -> wr32(addr, r[rd])
                    1 -> wr16(addr, r[rd])
                    2 -> wr8(addr, r[rd])
                    3 -> r[rd] = rd8(addr).toByte().toInt()
                    4 -> r[rd] = rd32(addr)
                    5 -> r[rd] = rd16(addr)
                    6 -> r[rd] = rd8(addr)
                    else -> r[rd] = rd16(addr).toShort().toInt()
                }
            }
            12 -> wr32(r[(op ushr 3) and 7] + ((op ushr 6) and 31) * 4, r[op and 7])
            13 -> r[op and 7] = rd32(r[(op ushr 3) and 7] + ((op ushr 6) and 31) * 4)
            14 -> wr8(r[(op ushr 3) and 7] + ((op ushr 6) and 31), r[op and 7])
            15 -> r[op and 7] = rd8(r[(op ushr 3) and 7] + ((op ushr 6) and 31))
            16 -> wr16(r[(op ushr 3) and 7] + ((op ushr 6) and 31) * 2, r[op and 7])
            17 -> r[op and 7] = rd16(r[(op ushr 3) and 7] + ((op ushr 6) and 31) * 2)
            18 -> wr32(r[13] + (op and 0xFF) * 4, r[(op ushr 8) and 7])
            19 -> r[(op ushr 8) and 7] = rd32(r[13] + (op and 0xFF) * 4)
            20 -> r[(op ushr 8) and 7] = (cur4 and 3.inv()) + (op and 0xFF) * 4
            21 -> r[(op ushr 8) and 7] = r[13] + (op and 0xFF) * 4
            22, 23 -> {
                when ((op ushr 8) and 15) {
                    0 -> if ((op and 0x80) != 0) r[13] -= (op and 0x7F) * 4 else r[13] += (op and 0x7F) * 4
                    1, 3, 9, 11 -> { // CBZ, CBNZ
                        val isZero = r[op and 7] == 0
                        val wantNonZero = ((op ushr 11) and 1) != 0
                        if (isZero != wantNonZero) {
                            r[15] = cur4 + ((((op ushr 3) and 0x1F) shl 1) or (((op ushr 9) and 1) shl 6))
                        }
                    }
                    2 -> {
                        val a = r[(op ushr 3) and 7]
                        r[op and 7] = when ((op ushr 6) and 3) {
                            0 -> a.toShort().toInt()
                            1 -> a.toByte().toInt()
                            2 -> a and 0xFFFF
                            else -> a and 0xFF
                        }
                    }
                    4, 5 -> { // PUSH
                        val list = (op and 0xFF) or ((op and 0x100) shl 6)
                        val count = Integer.bitCount(list)
                        var addr = r[13] - 4 * count
                        r[13] = addr
                        for (i in 0 until 15) if (((list ushr i) and 1) != 0) { wr32(addr, r[i]); addr += 4 }
                    }
                    6 -> { // CPS
                        if ((op and 0xFFE0) != 0xB660) { stop(STOP_UNDEF, cur); return }
                        if ((op and 2) != 0) primask = (op ushr 4) and 1
                        if ((op and 1) != 0) faultmask = (op ushr 4) and 1
                        if (irqAny()) { irqCheck = true; attn = true }
                    }
                    10 -> {
                        val a = r[(op ushr 3) and 7]
                        when ((op ushr 6) and 3) {
                            0 -> r[op and 7] = Integer.reverseBytes(a)
                            1 -> r[op and 7] = ((a ushr 8) and 0x00FF00FF) or ((a shl 8) and 0xFF00FF00.toInt())
                            3 -> r[op and 7] = (((a ushr 8) and 0xFF) or ((a shl 8) and 0xFF00)).toShort().toInt()
                            else -> stop(STOP_UNDEF, cur)
                        }
                    }
                    12, 13 -> { // POP
                        var pcv = 0
                        var addr = r[13]
                        for (i in 0 until 8) if (((op ushr i) and 1) != 0) { r[i] = rd32(addr); addr += 4 }
                        if ((op and 0x100) != 0) { pcv = rd32(addr); addr += 4 }
                        r[13] = addr
                        if ((op and 0x100) != 0) branchX(pcv)
                    }
                    14 -> stop(STOP_BKPT, op and 0xFF)
                    15 -> {
                        if ((op and 15) != 0) itstate = op and 0xFF
                        else if ((op and 0xF0) == 0x30) { sleeping = true; irqCheck = true; attn = true } // WFI
                    }
                    else -> stop(STOP_UNDEF, cur)
                }
            }
            24 -> { // STMIA
                val rd = (op ushr 8) and 7
                var addr = r[rd]
                for (i in 0 until 8) if (((op ushr i) and 1) != 0) { wr32(addr, r[i]); addr += 4 }
                r[rd] = addr
            }
            25 -> { // LDMIA
                val rd = (op ushr 8) and 7
                var addr = r[rd]
                for (i in 0 until 8) if (((op ushr i) and 1) != 0) { r[i] = rd32(addr); addr += 4 }
                if (((op ushr rd) and 1) == 0) r[rd] = addr
            }
            26, 27 -> {
                val cond = (op ushr 8) and 15
                when (cond) {
                    15 -> { pending[11] = 1; irqCheck = true; attn = true } // SVC
                    14 -> stop(STOP_UNDEF, cur)
                    else -> if (condOk(cond)) r[15] = cur4 + op.toByte().toInt() * 2
                }
            }
            28 -> r[15] = cur4 + ((op shl 21) shr 20)
            else -> stop(STOP_UNDEF, cur)
        }
    }

    // ---- 32-bit Thumb-2 Execution ----

    private fun dp32(op: Int, s: Boolean, rd: Int, rn: Int, b: Int, carry: Int) {
        val a = reg(rn)
        val res = when (op) {
            0 -> {
                val x = a and b
                if (rd == 15) { if (!s) stop(STOP_UNDEF, cur) else { nz(x); c = carry }; return }
                x
            }
            1 -> a and b.inv()
            2 -> if (rn == 15) b else (a or b)
            3 -> if (rn == 15) b.inv() else (a or b.inv())
            4 -> {
                val x = a xor b
                if (rd == 15) { if (!s) stop(STOP_UNDEF, cur) else { nz(x); c = carry }; return }
                x
            }
            8 -> {
                if (rd == 15) { if (s) addC(a, b, 0, true) else stop(STOP_UNDEF, cur); return }
                r[rd] = addC(a, b, 0, s); return
            }
            10 -> { r[rd] = addC(a, b, c, s); return }
            11 -> { r[rd] = addC(a, b.inv(), c, s); return }
            13 -> {
                if (rd == 15) { if (s) addC(a, b.inv(), 1, true) else stop(STOP_UNDEF, cur); return }
                r[rd] = addC(a, b.inv(), 1, s); return
            }
            14 -> { r[rd] = addC(a.inv(), b, 1, s); return }
            else -> { stop(STOP_UNDEF, cur); return }
        }
        r[rd] = res
        if (s) { nz(res); c = carry }
    }

    private fun exec32(h1: Int, h2: Int) {
        val cur4 = cur + 4
        val rn = h1 and 15
        val rd = (h2 ushr 8) and 15
        val rt = h2 ushr 12
        val rm = h2 and 15

        if ((h1 and 0x1800) == 0x0800) {
            if ((h1 and 0x0400) != 0) { stop(STOP_UNDEF, cur); return }
            if ((h1 and 0x0200) != 0) {
                val b = shiftImm(reg(rm), (h2 ushr 4) and 3, (((h2 ushr 12) and 7) shl 2) or ((h2 ushr 6) and 3), c)
                dp32((h1 ushr 5) and 15, (h1 and 0x10) != 0, rd, rn, b, shiftCarryOut)
                return
            }
            if ((h1 and 0x0040) == 0) { // LDM/STM/PUSH/POP
                val mode = (h1 ushr 7) and 3
                if (mode != 1 && mode != 2) { stop(STOP_UNDEF, cur); return }
                val count = Integer.bitCount(h2 and 0xFFFF)
                val base = r[rn]
                var addr = if (mode == 2) base - 4 * count else base
                val wb = if (mode == 2) base - 4 * count else base + 4 * count
                if ((h1 and 0x10) != 0) {
                    var pcv = 0
                    for (i in 0 until 15) if (((h2 ushr i) and 1) != 0) { r[i] = rd32(addr); addr += 4 }
                    if ((h2 and 0x8000) != 0) pcv = rd32(addr)
                    if ((h1 and 0x20) != 0 && ((h2 ushr rn) and 1) == 0) r[rn] = wb
                    if ((h2 and 0x8000) != 0) branchX(pcv)
                } else {
                    for (i in 0 until 15) if (((h2 ushr i) and 1) != 0) { wr32(addr, r[i]); addr += 4 }
                    if ((h1 and 0x20) != 0) r[rn] = wb
                }
                return
            }
            if ((h1 and 0x0100) == 0 && (h1 and 0x0020) == 0) { // exclusive & TBB/TBH
                if ((h1 and 0x0080) == 0) {
                    val addr = r[rn] + (h2 and 0xFF) * 4
                    if ((h1 and 0x10) != 0) r[rt] = rd32(addr) else { wr32(addr, r[rt]); r[rd] = 0 }
                    return
                }
                when (((h1 and 0x10) shl 4) or ((h2 ushr 4) and 15)) {
                    0x100 -> { r[15] = cur4 + 2 * rd8(reg(rn) + r[rm]); return }
                    0x101 -> { r[15] = cur4 + 2 * rd16(reg(rn) + 2 * r[rm]); return }
                    0x104 -> { r[rt] = rd8(r[rn]); return }
                    0x105 -> { r[rt] = rd16(r[rn]); return }
                    0x004 -> { wr8(r[rn], r[rt]); r[rm] = 0; return }
                    0x005 -> { wr16(r[rn], r[rt]); r[rm] = 0; return }
                }
                stop(STOP_UNDEF, cur)
                return
            }
            // LDRD / STRD
            val base = if (rn == 15) cur4 and 3.inv() else r[rn]
            val imm = (h2 and 0xFF) shl 2
            val off = if ((h1 and 0x80) != 0) base + imm else base - imm
            val addr = if ((h1 and 0x100) != 0) off else base
            if ((h1 and 0x10) != 0) {
                val a = rd32(addr); val b = rd32(addr + 4)
                if ((h1 and 0x20) != 0) r[rn] = off
                r[rt] = a; r[rd] = b
            } else {
                wr32(addr, r[rt]); wr32(addr + 4, r[rd])
                if ((h1 and 0x20) != 0) r[rn] = off
            }
            return
        }

        if ((h1 and 0x1800) == 0x1000) {
            if ((h2 and 0x8000) != 0) {
                val S = (h1 ushr 10) and 1
                val J1 = (h2 ushr 13) and 1
                val J2 = (h2 ushr 11) and 1
                if ((h2 and 0x1000) != 0) { // B.W, BL
                    val i1 = if ((J1 xor S) == 0) 1 else 0
                    val i2 = if ((J2 xor S) == 0) 1 else 0
                    val imm = (S shl 24) or (i1 shl 23) or (i2 shl 22) or ((h1 and 0x3FF) shl 12) or ((h2 and 0x7FF) shl 1)
                    if ((h2 and 0x4000) != 0) r[14] = cur4 or 1
                    r[15] = cur4 + ((imm shl 7) shr 7)
                    return
                }
                if ((h2 and 0x4000) != 0) { stop(STOP_UNDEF, cur); return }
                if ((h1 and 0x0380) != 0x0380) { // conditional B.W
                    val imm = (S shl 20) or (J2 shl 19) or (J1 shl 18) or ((h1 and 0x3F) shl 12) or ((h2 and 0x7FF) shl 1)
                    if (condOk((h1 ushr 6) and 15)) r[15] = cur4 + ((imm shl 11) shr 11)
                    return
                }
                when ((h1 ushr 4) and 0x7F) {
                    0x38, 0x39 -> { msrWrite(h2 and 0xFF, (h2 ushr 10) and 3, r[rn]); return }
                    0x3A -> { if ((h2 and 0xFF) == 3) { sleeping = true; irqCheck = true; attn = true }; return }
                    0x3B -> return // CLREX, DSB, DMB, ISB
                    0x3E, 0x3F -> { r[rd] = msrRead(h2 and 0xFF); return }
                }
                stop(STOP_UNDEF, cur)
                return
            }
            val imm = (((h1 ushr 10) and 1) shl 11) or (((h2 ushr 12) and 7) shl 8) or (h2 and 0xFF)
            if ((h1 and 0x0200) == 0) {
                val b = expandImmC(imm, c)
                dp32((h1 ushr 5) and 15, (h1 and 0x10) != 0, rd, rn, b, shiftCarryOut)
                return
            }
            val lsb = (((h2 ushr 12) and 7) shl 2) or ((h2 ushr 6) and 3)
            val w = h2 and 31
            when ((h1 ushr 4) and 0x1F) {
                0x00 -> { r[rd] = (if (rn == 15) cur4 and 3.inv() else r[rn]) + imm; return }
                0x04 -> { r[rd] = (rn shl 12) or imm; return }
                0x0A -> { r[rd] = (if (rn == 15) cur4 and 3.inv() else r[rn]) - imm; return }
                0x0C -> { r[rd] = (r[rd] and 0xFFFF) or (((rn shl 12) or imm) shl 16); return }
                0x10, 0x12 -> { // SSAT
                    if ((h1 and 0x20) != 0 && lsb == 0) { stop(STOP_UNDEF, cur); return }
                    var x = if ((h1 and 0x20) != 0) r[rn] shr lsb else r[rn] shl lsb
                    val hi = (1 shl w) - 1
                    val lo = -hi - 1
                    if (x > hi) { x = hi; q = 1 } else if (x < lo) { x = lo; q = 1 }
                    r[rd] = x
                    return
                }
                0x18, 0x1A -> { // USAT
                    if ((h1 and 0x20) != 0 && lsb == 0) { stop(STOP_UNDEF, cur); return }
                    var x = if ((h1 and 0x20) != 0) r[rn] shr lsb else r[rn] shl lsb
                    val hi = (1L shl w) - 1L
                    if (x < 0) { x = 0; q = 1 } else if (x.toLong() > hi) { x = hi.toInt(); q = 1 }
                    r[rd] = x
                    return
                }
                0x14 -> { r[rd] = (r[rn] shl (31 - lsb - w)) shr (31 - w); return } // SBFX
                0x1C -> { r[rd] = (r[rn] shl (31 - lsb - w)) ushr (31 - w); return } // UBFX
                0x16 -> { // BFI / BFC
                    val cnt = w - lsb + 1
                    val mask = (if (cnt >= 32) -1 else (1 shl cnt) - 1) shl lsb
                    r[rd] = (r[rd] and mask.inv()) or ((if (rn == 15) 0 else r[rn] shl lsb) and mask)
                    return
                }
            }
            stop(STOP_UNDEF, cur)
            return
        }

        if ((h1 and 0x0400) != 0) { stop(STOP_UNDEF, cur); return }
        if ((h1 and 0x0200) == 0) { // single load/store
            val size = (h1 ushr 5) and 3
            val load = (h1 and 0x10) != 0
            if (size == 3 || (!load && (h1 and 0x100) != 0)) { stop(STOP_UNDEF, cur); return }
            var wbreg = 16
            var wbval = 0
            val addr = when {
                rn == 15 -> {
                    if (!load) { stop(STOP_UNDEF, cur); return }
                    if ((h1 and 0x80) != 0) (cur4 and 3.inv()) + (h2 and 0xFFF) else (cur4 and 3.inv()) - (h2 and 0xFFF)
                }
                (h1 and 0x80) != 0 -> r[rn] + (h2 and 0xFFF)
                (h2 and 0x800) != 0 -> {
                    val off = if ((h2 and 0x200) != 0) r[rn] + (h2 and 0xFF) else r[rn] - (h2 and 0xFF)
                    if ((h2 and 0x100) != 0) { wbreg = rn; wbval = off }
                    if ((h2 and 0x400) != 0) off else r[rn]
                }
                (h2 and 0x7C0) == 0 -> r[rn] + (r[rm] shl ((h2 ushr 4) and 3))
                else -> { stop(STOP_UNDEF, cur); return }
            }
            if (!load) {
                val a = reg(rt)
                when (size) {
                    0 -> wr8(addr, a)
                    1 -> wr16(addr, a)
                    else -> wr32(addr, a)
                }
                if (wbreg < 16) r[wbreg] = wbval
                return
            }
            if (rt == 15 && size != 2) return // PLD / PLI
            val res = when (size) {
                0 -> if ((h1 and 0x100) != 0) rd8(addr).toByte().toInt() else rd8(addr)
                1 -> if ((h1 and 0x100) != 0) rd16(addr).toShort().toInt() else rd16(addr)
                else -> rd32(addr)
            }
            if (wbreg < 16) r[wbreg] = wbval
            if (rt == 15) branchX(res) else r[rt] = res
            return
        }
        if ((h1 and 0x0100) == 0) { // data processing, register
            if ((h2 and 0xF000) != 0xF000) { stop(STOP_UNDEF, cur); return }
            if ((h1 and 0x80) == 0) {
                if ((h2 and 0xF0) == 0) {
                    val res = shiftC(r[rn], (h1 ushr 5) and 3, r[rm] and 0xFF, c)
                    r[rd] = res
                    if ((h1 and 0x10) != 0) { nz(res); c = shiftCarryOut }
                    return
                }
                if ((h2 and 0x80) == 0) { stop(STOP_UNDEF, cur); return }
                val rot = 8 * ((h2 ushr 4) and 3)
                val a = if (rot != 0) (r[rm] ushr rot) or (r[rm] shl (32 - rot)) else r[rm]
                val res = when ((h1 ushr 4) and 7) {
                    0 -> a.toShort().toInt()
                    1 -> a and 0xFFFF
                    4 -> a.toByte().toInt()
                    5 -> a and 0xFF
                    else -> { stop(STOP_UNDEF, cur); return }
                }
                r[rd] = if (rn == 15) res else res + r[rn]
                return
            }
            if ((h2 and 0xC0) != 0x80) { stop(STOP_UNDEF, cur); return }
            val a = r[rm]
            when ((((h1 ushr 4) and 3) shl 4) or ((h2 ushr 4) and 3)) {
                0x10 -> { r[rd] = Integer.reverseBytes(a); return }
                0x11 -> { r[rd] = ((a ushr 8) and 0x00FF00FF) or ((a shl 8) and 0xFF00FF00.toInt()); return }
                0x12 -> { r[rd] = Integer.reverse(a); return }
                0x13 -> { r[rd] = (((a ushr 8) and 0xFF) or ((a shl 8) and 0xFF00)).toShort().toInt(); return }
                0x30 -> { r[rd] = Integer.numberOfLeadingZeros(a); return }
            }
            stop(STOP_UNDEF, cur)
            return
        }
        if ((h1 and 0x80) == 0) { // MUL/MLA/MLS
            if ((h1 and 0x70) != 0 || (h2 and 0xC0) != 0) { stop(STOP_UNDEF, cur); return }
            val res = r[rn] * r[rm]
            r[rd] = if ((h2 and 0x10) != 0) r[rt] - res else if (rt == 15) res else res + r[rt]
            return
        }
        // Long multiply / divide
        val op2 = (h2 ushr 4) and 15
        val acc = ((r[rd].toLong() and 0xFFFF_FFFFL) shl 32) or (r[rt].toLong() and 0xFFFF_FFFFL)
        val p: Long = when ((h1 ushr 4) and 7) {
            0 -> { if (op2 != 0) { stop(STOP_UNDEF, cur); return }; r[rn].toLong() * r[rm].toLong() }
            2 -> { if (op2 != 0) { stop(STOP_UNDEF, cur); return }; (r[rn].toLong() and 0xFFFF_FFFFL) * (r[rm].toLong() and 0xFFFF_FFFFL) }
            4 -> { if (op2 != 0) { stop(STOP_UNDEF, cur); return }; acc + r[rn].toLong() * r[rm].toLong() }
            6 -> { if (op2 != 0) { stop(STOP_UNDEF, cur); return }; acc + (r[rn].toLong() and 0xFFFF_FFFFL) * (r[rm].toLong() and 0xFFFF_FFFFL) }
            1 -> {
                if (op2 != 15) { stop(STOP_UNDEF, cur); return }
                r[rd] = when {
                    r[rm] == 0 -> 0
                    r[rn] == Int.MIN_VALUE && r[rm] == -1 -> Int.MIN_VALUE
                    else -> r[rn] / r[rm]
                }
                return
            }
            3 -> {
                if (op2 != 15) { stop(STOP_UNDEF, cur); return }
                r[rd] = if (r[rm] == 0) 0 else ((r[rn].toLong() and 0xFFFF_FFFFL) / (r[rm].toLong() and 0xFFFF_FFFFL)).toInt()
                return
            }
            else -> { stop(STOP_UNDEF, cur); return }
        }
        r[rt] = p.toInt()
        r[rd] = (p ushr 32).toInt()
    }

    // ---- Idle Loop & Guarded Wait-Loop Helpers ----

    private fun idleBusy(): Boolean {
        if (idleUnless == 0) return false
        val w = mem.tryRead32Fast(idleUnless)
        return w != PixMemory.MISS_LONG && w.toInt() != 0
    }

    private fun idleGuard(idx: Int): Boolean {
        val snap = idleSnap[idx]
        val w15 = (fn() shl 31) or (fz() shl 30) or (c shl 29) or (v shl 28) or (q shl 27) or (itstate shl 8) or ipsr
        val w16 = primask or (faultmask shl 1) or (control shl 2) or (basepri shl 8)
        val w17 = if (ipsr != 0 || (control and 2) == 0) pspBank else mspBank
        if (idleSeen[idx] == epoch + 1) {
            var same = true
            for (k in 0 until 15) if (snap[k] != r[k]) { same = false; break }
            if (same && snap[15] == w15 && snap[16] == w16 && snap[17] == w17) return true
        }
        for (k in 0 until 15) snap[k] = r[k]
        snap[15] = w15; snap[16] = w16; snap[17] = w17
        idleSeen[idx] = epoch + 1
        return false
    }

    // ---- Main Run Loop ----

    fun run(budgetCycles: Long): Int {
        val end = cycles + budgetCycles
        stopWhy = STOP_NONE
        epoch++
        var nRem = 0
        inRun = true
        evAt = cycles
        left = 0
        attn = true

        while (true) {
            if (attn || nRem <= 0) {
                cycles = evAt - nRem.toLong()
                attn = false
                if (stopWhy != STOP_NONE || cycles >= end) break
                if (cycles >= stZeroAt) systickFire()
                if (irqCheck) checkIrqs()
                if (stopWhy != STOP_NONE) break
                if (sleeping) {
                    val to = minOf(stZeroAt, end)
                    idleCycles += to - cycles
                    cycles = to
                    evAt = to
                    nRem = 0
                    continue
                }
                val nextEv = minOf(stZeroAt, end)
                evAt = if (nextEv - cycles > 0x4000_0000L) cycles + 0x4000_0000L else nextEv
                nRem = (evAt - cycles).toInt()
            }

            val pc = r[15]
            if (pc == idlePc && !idleBusy()) {
                val now = evAt - nRem.toLong()
                val to = minOf(stZeroAt, end)
                idleCycles += to - now
                cycles = to
                evAt = to
                nRem = 0
                if (to == end) break
                continue
            }
            if (nidle > 0) {
                var skipped = false
                for (i in 0 until nidle) {
                    if (pc == idleTab[i]) {
                        if (idleGuard(i)) {
                            val now = evAt - nRem.toLong()
                            val to = minOf(stZeroAt, end)
                            idleCycles += to - now
                            cycles = to
                            evAt = to
                            nRem = 0
                            skipped = true
                        }
                        break
                    }
                }
                if (skipped) {
                    if (cycles == end) break
                    continue
                }
            }

            cur = pc
            val op = mem.fetch16(pc)
            if (op < 0) {
                stop(STOP_BUS, pc)
                break
            }
            val wide = (op ushr 11) >= 0x1D
            val op2 = if (wide) {
                val h2 = mem.fetch16(pc + 2)
                if (h2 < 0) {
                    stop(STOP_BUS, pc + 2)
                    break
                }
                h2
            } else 0

            left = --nRem
            val it = itstate
            var pass = true
            if (it != 0) {
                pass = condOk(it ushr 4)
                itstate = if ((it and 7) != 0) (it and 0xE0) or ((it shl 1) and 0x1F) else 0
            }
            if (wide) {
                r[15] = pc + 4
                if (pass) exec32(op, op2)
            } else {
                r[15] = pc + 2
                if (pass) exec16(op, it == 0)
            }
        }

        cycles = evAt - nRem.toLong()
        left = nRem
        inRun = false
        return stopWhy
    }

    // ---- Serialization ----

    fun writeState(out: DataOutputStream) {
        for (i in 0 until 16) out.writeInt(r[i])
        out.writeInt(n); out.writeInt(z); out.writeInt(c); out.writeInt(v); out.writeInt(q)
        out.writeInt(itstate); out.writeInt(ipsr)
        out.writeInt(primask); out.writeInt(faultmask); out.writeInt(basepri); out.writeInt(control)
        out.writeInt(mspBank); out.writeInt(pspBank)
        out.writeLong(cycles); out.writeLong(idleCycles)
        out.writeBoolean(sleeping); out.writeBoolean(irqCheck); out.writeInt(nactive); out.writeInt(nlines)
        out.write(pending); out.write(active); out.write(enabled); out.write(prio); out.write(line)
        out.writeInt(vtor); out.writeInt(ccr); out.writeInt(aircr); out.writeInt(scr); out.writeInt(shcsr)
        out.writeInt(stCsr); out.writeInt(stRvr); out.writeInt(stFrozen); out.writeLong(stZeroAt)
    }

    fun readState(inp: DataInputStream) {
        for (i in 0 until 16) r[i] = inp.readInt()
        n = inp.readInt(); z = inp.readInt(); c = inp.readInt(); v = inp.readInt(); q = inp.readInt()
        itstate = inp.readInt(); ipsr = inp.readInt()
        primask = inp.readInt(); faultmask = inp.readInt(); basepri = inp.readInt(); control = inp.readInt()
        mspBank = inp.readInt(); pspBank = inp.readInt()
        cycles = inp.readLong(); idleCycles = inp.readLong()
        sleeping = inp.readBoolean(); irqCheck = inp.readBoolean(); nactive = inp.readInt(); nlines = inp.readInt()
        inp.readFully(pending); inp.readFully(active); inp.readFully(enabled); inp.readFully(prio); inp.readFully(line)
        vtor = inp.readInt(); ccr = inp.readInt(); aircr = inp.readInt(); scr = inp.readInt(); shcsr = inp.readInt()
        stCsr = inp.readInt(); stRvr = inp.readInt(); stFrozen = inp.readInt(); stZeroAt = inp.readLong()
        stopWhy = STOP_NONE
        epoch++; idleSeen.fill(0)
        inRun = false; attn = true
    }
}
