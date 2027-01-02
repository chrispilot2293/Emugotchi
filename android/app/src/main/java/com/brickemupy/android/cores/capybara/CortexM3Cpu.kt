package com.brickemupy.android.cores.capybara

import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * ARM Cortex-M3 register file (R0-R12, MSP/PSP, LR, PC, xPSR, PRIMASK, BASEPRI, FAULTMASK,
 * CONTROL, ITSTATE, Thread/Handler mode) matching `capybara/src/emulator/cpu/registers.rs`.
 */
class Registers {
    val r = IntArray(13)
    var msp: Int = 0x2001_0000
    var psp: Int = 0x2001_0000
    var lr: Int = -1
    var pc: Int = 0
    var xpsr: Int = 0x0100_0000 // Thumb bit set by default
    var primask: Int = 0
    var basepri: Int = 0
    var faultmask: Int = 0
    var control: Int = 0
    /** ITSTATE: [7:4] current condition, [3:0] IT block mask. */
    var itstate: Int = 0
    var isHandlerMode: Boolean = false

    // Allocation-free scratch fields for ALU carry/overflow results.
    var tmpCarry: Boolean = false
    var tmpOverflow: Boolean = false

    fun reset() {
        r.fill(0)
        msp = 0x2001_0000
        psp = 0x2001_0000
        lr = -1
        pc = 0
        xpsr = 0x0100_0000
        primask = 0
        basepri = 0
        faultmask = 0
        control = 0
        itstate = 0
        isHandlerMode = false
        tmpCarry = false
        tmpOverflow = false
    }

    fun usePsp(): Boolean = !isHandlerMode && (control and 0x02) != 0

    fun getSp(): Int = if (usePsp()) psp else msp

    fun setSp(value: Int) {
        if (usePsp()) psp = value else msp = value
    }

    fun getReg(reg: Int): Int {
        return when {
            reg in 0..12 -> r[reg]
            reg == 13 -> getSp()
            reg == 14 -> lr
            reg == 15 -> pc
            else -> 0
        }
    }

    fun setReg(reg: Int, value: Int) {
        when {
            reg in 0..12 -> r[reg] = value
            reg == 13 -> setSp(value)
            reg == 14 -> lr = value
            reg == 15 -> pc = value and -2
        }
    }

    fun flagN(): Boolean = (xpsr and 0x8000_0000.toInt()) != 0
    fun flagZ(): Boolean = (xpsr and 0x4000_0000) != 0
    fun flagC(): Boolean = (xpsr and 0x2000_0000) != 0
    fun flagV(): Boolean = (xpsr and 0x1000_0000) != 0

    fun setFlagN(v: Boolean) {
        xpsr = if (v) (xpsr or 0x8000_0000.toInt()) else (xpsr and 0x7FFF_FFFF)
    }

    fun setFlagZ(v: Boolean) {
        xpsr = if (v) (xpsr or 0x4000_0000) else (xpsr and 0x4000_0000.inv())
    }

    fun setFlagC(v: Boolean) {
        xpsr = if (v) (xpsr or 0x2000_0000) else (xpsr and 0x2000_0000.inv())
    }

    fun setFlagV(v: Boolean) {
        xpsr = if (v) (xpsr or 0x1000_0000) else (xpsr and 0x1000_0000.inv())
    }

    fun setNz(value: Int) {
        var x = xpsr and 0x3FFF_FFFF
        if (value < 0) x = x or 0x8000_0000.toInt()
        if (value == 0) x = x or 0x4000_0000
        xpsr = x
    }

    fun writeState(out: DataOutputStream) {
        for (i in 0 until 13) out.writeInt(r[i])
        out.writeInt(msp)
        out.writeInt(psp)
        out.writeInt(lr)
        out.writeInt(pc)
        out.writeInt(xpsr)
        out.writeInt(primask)
        out.writeInt(basepri)
        out.writeInt(faultmask)
        out.writeInt(control)
        out.writeByte(itstate)
        out.writeBoolean(isHandlerMode)
    }

    fun readState(inp: DataInputStream) {
        for (i in 0 until 13) r[i] = inp.readInt()
        msp = inp.readInt()
        psp = inp.readInt()
        lr = inp.readInt()
        pc = inp.readInt()
        xpsr = inp.readInt()
        primask = inp.readInt()
        basepri = inp.readInt()
        faultmask = inp.readInt()
        control = inp.readInt()
        itstate = inp.readUnsignedByte()
        isHandlerMode = inp.readBoolean()
    }
}

/**
 * ARM Cortex-M3 CPU core matching `capybara/src/emulator/cpu/mod.rs`.
 */
class CortexM3Cpu {
    val regs = Registers()
    val nvic = Nvic()
    var cycles: Long = 0L
    var isHalted: Boolean = false
    private var cyclesEnAttente: Int = 0
    var entretienFait: Boolean = false

    /** Snapdragon Wear OS standalone fast-path: 4x coarser peripheral grain & 2x cycle-per-instruction scaling. */
    @Volatile
    var watchFastMode: Boolean = false

    /** MyLab speed boost (leaves main Paradise timing untouched): coarser peripheral grain & fast trap range check. */
    @Volatile
    var myLabFastMode: Boolean = false

    private inline fun activeGrain(): Int = when {
        watchFastMode -> WATCH_GRAIN_PERIPHERIQUES
        myLabFastMode -> MYLAB_GRAIN_PERIPHERIQUES
        else -> GRAIN_PERIPHERIQUES
    }

    // Direct-mapped 16K instruction fetch cache with packed Long entry (cuts ART array loads/bounds checks in half)
    private val cachePc = IntArray(CACHE_SIZE) { -1 }
    private val cacheInst = LongArray(CACHE_SIZE)
    private var cachePramVer: Long = -1L
    private var cacheFlashRev: Long = -1L
    private var cacheXipBase: Int = -1

    fun invalidateCache() {
        cachePc.fill(-1)
        cachePramVer = -1L
        cacheFlashRev = -1L
        cacheXipBase = -1
    }

    fun reset(bus: MemoryBus, periph: Peripherals) {
        regs.reset()
        nvic.reset()
        periph.snsys.clearPowerDown()
        cycles = 0L
        isHalted = false
        cyclesEnAttente = 0
        entretienFait = false
        invalidateCache()

        val sp = bus.readU32(nvic.vtor, periph, nvic)
        val pc = bus.readU32(nvic.vtor + 4, periph, nvic)
        regs.msp = sp
        regs.pc = pc and -2
    }

    /**
     * Executes up to [budget] cached instructions in a tight ARM64-optimized batch loop (ported from
     * `capybara/src/emulator/cpu/mod.rs:executer_d_affilee`), keeping cycle counters in local CPU
     * registers and yielding on watchpoint PCs, exceptions, peripheral/code writes, or periodic ticks.
     */
    fun executerDAffilee(
        bus: MemoryBus,
        periph: Peripherals,
        budget: Int,
        watch0: Int,
        watch1: Int,
        watch2: Int,
        myLabTraps: Boolean = false
    ): Int {
        var executed = 0
        bus.accesPeripherique = false
        entretienFait = false

        val pv = bus.pram.version
        val fr = bus.flash.revision
        val xb = periph.xip.base
        if (pv != cachePramVer || fr != cacheFlashRev || xb != cacheXipBase) {
            cachePc.fill(-1)
            cachePramVer = pv
            cacheFlashRev = fr
            cacheXipBase = xb
        }

        val r = regs
        val nv = nvic
        val dma = periph.dma
        val cPc = cachePc
        val cInst = cacheInst
        val watchScale = watchFastMode
        val myLabFast = myLabFastMode && !watchScale
        val grain = activeGrain()
        val wfiCap = if (watchScale || myLabFast) 65_536 else 32_768
        val hasWatch = watch0 != -1 || watch1 != -1 || watch2 != -1

        var localCycles = cycles
        var localPending = cyclesEnAttente

        while (executed < budget) {
            val pc = r.pc
            if (pc == 0 || (pc and 0xFFFF_FFF0.toInt()) == 0xFFFF_FFF0.toInt()) {
                break
            }
            if (hasWatch && (pc == watch0 || pc == watch1 || pc == watch2)) {
                break
            }
            if (myLabTraps) {
                val pHi = pc and 0xFFFF_FF00.toInt()
                if ((pHi == 0x1000_9100 && (
                        pc == 0x1000_9110 || pc == 0x1000_914C || pc == 0x1000_9150 ||
                            pc == 0x1000_9178 || pc == 0x1000_9194
                        )) ||
                    (pHi == 0x1000_F300 && (pc == 0x1000_F348 || pc == 0x1000_F388 || pc == 0x1000_F3B0))
                ) {
                    break
                }
            }
            if (nv.svcPending || (nv.enAttente && !r.isHandlerMode && r.primask == 0)) {
                break
            }

            val slot = (pc ushr 1) and CACHE_MASK
            val w1: Int
            val w2: Int
            val is32: Boolean
            if (cPc[slot] == pc) {
                val packed = cInst[slot]
                w1 = (packed and 0xFFFFL).toInt()
                w2 = ((packed ushr 16) and 0xFFFFL).toInt()
                is32 = (packed and (1L shl 32)) != 0L
            } else {
                val packed = bus.fetchPairPacked(pc, periph)
                if (packed >= 0L) {
                    w1 = (packed and 0xFFFFL).toInt()
                    is32 = isThumb32(w1)
                    w2 = if (is32) ((packed ushr 16) and 0xFFFFL).toInt() else 0
                    cPc[slot] = pc
                    cInst[slot] = (w1.toLong() and 0xFFFFL) or
                        ((w2.toLong() and 0xFFFFL) shl 16) or
                        (if (is32) (1L shl 32) else 0L)
                } else {
                    w1 = bus.readU16(pc, periph, nv)
                    is32 = isThumb32(w1)
                    w2 = if (is32) bus.readU16(pc + 2, periph, nv) else 0
                }
            }

            r.pc = if (is32) pc + 4 else pc + 2

            val itState = r.itstate
            val inItBlock = (itState and 0x0F) != 0
            if (inItBlock) {
                val cond = (itState ushr 4) and 0xF
                val taken = Thumb16.evalCondition(cond, r)
                advanceItstate()
                if (!taken) {
                    val skipCyc = if (watchScale) 2 else 1
                    localCycles += skipCyc.toLong()
                    localPending += skipCyc
                    executed++
                    if (localPending >= grain) {
                        cycles = localCycles
                        val elapsed = localPending
                        localPending = 0
                        cyclesEnAttente = 0
                        entretenirPeripheriques(elapsed, periph)
                        entretienFait = true
                        break
                    }
                    continue
                }
            }

            // Fast-forward normal WFI (0xBF30) idle wait directly to next IRQ/timer
            if (!is32 && w1 == 0xBF30 && !inItBlock && r.primask == 0 && !r.isHandlerMode && !nv.enAttente &&
                !periph.snsys.powerDownRequested && !periph.pmu.deepSleepActive
            ) {
                cycles = localCycles
                cyclesEnAttente = localPending
                val skipped = laisserPasserWfi(periph, wfiCap)
                localCycles = cycles
                localPending = cyclesEnAttente
                executed += if (skipped > 0) 16 else 1
                break
            }

            val savedFlags = if (inItBlock) (r.xpsr and 0xF000_0000.toInt()) else 0
            val res = if (is32) {
                Thumb32.execute(w1, w2, r, bus, periph, nv)
            } else {
                Thumb16.execute(w1, r, bus, periph, nv)
            }

            if (inItBlock && !is32) {
                val implicitFlags = w1 < 0x2000 ||
                    (w1 in 0x2000 until 0x4000 && (w1 and 0xF800) != 0x2800) ||
                    ((w1 and 0xFC00) == 0x4000 && run {
                        val op = (w1 ushr 6) and 15
                        op != 8 && op != 10 && op != 11
                    })
                if (implicitFlags) {
                    r.xpsr = (r.xpsr and 0x0FFF_FFFF) or savedFlags
                }
            }

            if (res >= 0) {
                // SNC73410 executes XIP code (0x1xxx_xxxx) over quad-SPI Flash with ~1 wait-state average;
                // modeling XIP wait-states accurately prevents ART from over-executing ~2x too many instructions/frame!
                val isXip = (pc ushr 28) == 1
                val effCycles = when {
                    watchScale -> if (isXip) (res + 2) else (res shl 1)
                    myLabFast -> if (isXip) (res + 2) else (res shl 1)
                    else -> if (isXip) (res + 1) else res
                }
                localCycles += effCycles.toLong()
                localPending += effCycles
                executed++
                if (dma.irqALever) {
                    dma.irqALever = false
                    nv.requestIrq(DmaController.IRQ)
                }
                if (localPending >= grain) {
                    cycles = localCycles
                    val elapsed = localPending
                    localPending = 0
                    cyclesEnAttente = 0
                    entretenirPeripheriques(elapsed, periph)
                    entretienFait = true
                    break
                }
            } else {
                cycles = localCycles
                cyclesEnAttente = localPending
                if (res == StepCode.HALT) isHalted = true
                return res
            }

            if (bus.accesPeripherique) {
                break
            }
        }
        cycles = localCycles
        cyclesEnAttente = localPending
        return executed
    }

    fun step(bus: MemoryBus, periph: Peripherals): Int {
        if (nvic.resetRequested) {
            val savedCycles = cycles
            nvic.reset()
            reset(bus, periph)
            cycles = savedCycles + 1L
            periph.uart.reinitialiser()
            periph.timers.buzzerRegs.fill(0)
            return 1
        }
        if (isHalted) {
            return StepCode.HALT
        }

        val pc = regs.pc

        // Exception return: PC in 0xFFFF_FFF0..0xFFFF_FFFF
        if ((pc and 0xFFFF_FFF0.toInt()) == 0xFFFF_FFF0.toInt()) {
            if (regs.isHandlerMode) {
                exceptionReturn(bus, periph)
                return 1
            }
            isHalted = true
            return StepCode.HALT
        }
        if (pc == 0) {
            isHalted = true
            return StepCode.HALT
        }

        // SVC is synchronous: taken right after the instruction.
        if (nvic.svcPending) {
            nvic.svcPending = false
            enterException(Nvic.SVCALL_EXCEPTION, bus, periph)
            return 1
        }
        // Pending exceptions (Thread mode, PRIMASK == 0, honoring BASEPRI priorities)
        if (nvic.enAttente && !regs.isHandlerMode && regs.primask == 0) {
            val bp = regs.basepri
            if (nvic.systickPending && !nvic.masked(Nvic.SYSTICK_EXCEPTION, bp)) {
                nvic.systickPending = false
                enterException(Nvic.SYSTICK_EXCEPTION, bus, periph)
                return 1
            }
            val irq = nvic.bestPendingIrq(bp)
            if (irq >= 0) {
                enterException(irq + 16, bus, periph)
                return 1
            }
            if (nvic.pendsvPending && !nvic.masked(Nvic.PENDSV_EXCEPTION, bp)) {
                nvic.pendsvPending = false
                enterException(Nvic.PENDSV_EXCEPTION, bus, periph)
                return 1
            }
            if (!nvic.anythingPending()) {
                nvic.enAttente = false
            }
        }

        val packed = bus.fetchPairPacked(pc, periph)
        val w1: Int
        val w2Read: Int
        if (packed >= 0L) {
            w1 = (packed and 0xFFFFL).toInt()
            w2Read = ((packed ushr 16) and 0xFFFFL).toInt()
        } else {
            w1 = bus.readU16(pc, periph, nvic)
            w2Read = if (isThumb32(w1)) bus.readU16(pc + 2, periph, nvic) else 0
        }

        val is32 = isThumb32(w1)
        val w2 = if (is32) {
            regs.pc = pc + 4
            w2Read
        } else {
            regs.pc = pc + 2
            0
        }

        // IT block handling
        val inItBlock = (regs.itstate and 0x0F) != 0
        if (inItBlock) {
            val cond = (regs.itstate ushr 4) and 0xF
            val taken = Thumb16.evalCondition(cond, regs)
            advanceItstate()
            if (!taken) {
                finishExecution(1, periph)
                return 1
            }
        }

        // Fast-forward normal WFI (0xBF30) idle wait directly to the next IRQ/timer instead of spinning 1 cycle at a time
        if (!is32 && w1 == 0xBF30 && !inItBlock && regs.primask == 0 && !regs.isHandlerMode && !nvic.enAttente &&
            !periph.snsys.powerDownRequested && !periph.pmu.deepSleepActive
        ) {
            val skipped = laisserPasserWfi(periph, 16_384)
            return if (skipped > 0) skipped else 1
        }

        val savedFlags = regs.xpsr and 0xF000_0000.toInt()
        val result = if (is32) {
            Thumb32.execute(w1, w2, regs, bus, periph, nvic)
        } else {
            Thumb16.execute(w1, regs, bus, periph, nvic)
        }

        // Narrow arithmetic/logical instructions have implicit SetFlags = !InITBlock().
        // CMP, CMN, and TST still update flags explicitly.
        if (inItBlock && !is32) {
            val implicitFlags = w1 < 0x2000 ||
                (w1 in 0x2000 until 0x4000 && (w1 and 0xF800) != 0x2800) ||
                ((w1 and 0xFC00) == 0x4000 && run {
                    val op = (w1 ushr 6) and 15
                    op != 8 && op != 10 && op != 11
                })
            if (implicitFlags) {
                regs.xpsr = (regs.xpsr and 0x0FFF_FFFF) or savedFlags
            }
        }

        return when {
            result >= 0 -> {
                finishExecution(result, periph)
                result
            }
            result == StepCode.HALT -> {
                isHalted = true
                StepCode.HALT
            }
            else -> result
        }
    }

    /**
     * Execute complete iterations of the PRAM `SUBS r0, r0, #1; NOP; BPL -4`
     * (`40 1E 00 BF FC D5`) delay loop in O(1) time (ported from capybara `step_countdown`).
     * Falls back to regular stepping across peripheral tick boundaries.
     */
    fun stepCountdown(bus: MemoryBus, periph: Peripherals, budget: Int): Int {
        val pc = regs.pc
        if (budget < 3 || pc <= 0 || pc + 6 > MemoryMap.PRAM_SIZE) return 0
        val d = bus.pram.data
        if (d[pc] != 0x40.toByte() ||
            d[pc + 1] != 0x1E.toByte() ||
            d[pc + 2] != 0x00.toByte() ||
            d[pc + 3] != 0xBF.toByte() ||
            d[pc + 4] != 0xFC.toByte() ||
            d[pc + 5] != 0xD5.toByte()
        ) {
            return 0
        }

        var steps = 0
        while (budget - steps >= 3 && regs.pc == pc) {
            if (isHalted ||
                nvic.resetRequested ||
                regs.itstate != 0 ||
                periph.snsys.reveilDemande ||
                periph.dma.irqALever ||
                (nvic.enAttente && !regs.isHandlerMode && regs.primask == 0)
            ) {
                break
            }
            val counter = regs.r[0]
            if (counter <= 0) break // 0 or negative (unsigned > Int.MAX_VALUE) -> let interpreter exit loop
            val beforeTick = (activeGrain() - 1 - cyclesEnAttente) / 4
            val maxByBudget = (budget - steps) / 3
            val rounds = minOf(counter, minOf(beforeTick, maxByBudget))
            if (rounds > 0) {
                val remaining = counter - rounds
                regs.r[0] = remaining
                regs.setNz(remaining)
                regs.setFlagC(true)
                regs.setFlagV(false)
                val cycDelta = rounds * 4
                cycles += cycDelta.toLong()
                cyclesEnAttente += cycDelta
                steps += rounds * 3
            } else {
                for (inst in 0 until 3) {
                    if (regs.pc != pc + inst * 2 ||
                        periph.snsys.reveilDemande ||
                        (nvic.enAttente && !regs.isHandlerMode && regs.primask == 0)
                    ) {
                        return steps
                    }
                    if (!StepCode.isOk(step(bus, periph))) {
                        return steps
                    }
                    steps++
                }
            }
        }
        return steps
    }

    fun finishExecution(cyc: Int, periph: Peripherals) {
        cycles += cyc.toLong()
        if (periph.dma.irqALever) {
            periph.dma.irqALever = false
            nvic.requestIrq(DmaController.IRQ)
        }
        cyclesEnAttente += cyc
        if (cyclesEnAttente >= activeGrain()) {
            val elapsed = cyclesEnAttente
            cyclesEnAttente = 0
            entretenirPeripheriques(elapsed, periph)
            entretienFait = true
        }
    }

    /** Zero-allocation fast-forward during normal WFI idle until an interrupt becomes pending. */
    fun laisserPasserWfi(periph: Peripherals, plafond: Int): Int {
        val grain = activeGrain()
        var ecoules = 0
        while (ecoules < plafond) {
            if (isHalted ||
                nvic.resetRequested ||
                periph.snsys.reveilDemande ||
                periph.dma.irqALever ||
                nvic.enAttente
            ) {
                break
            }
            val rem = plafond - ecoules
            val toGrain = (grain - cyclesEnAttente).coerceAtLeast(1)
            val pas = if (toGrain < rem) toGrain else rem
            finishExecution(pas, periph)
            ecoules += pas
        }
        return ecoules
    }

    /** Zero-allocation fast-forward during deep sleep WFI wait. */
    fun laisserPasserVeille(periph: Peripherals, plafond: Int): Int {
        val grain = activeGrain()
        var ecoules = 0
        while (ecoules < plafond) {
            if (isHalted ||
                nvic.resetRequested ||
                regs.itstate != 0 ||
                periph.snsys.reveilDemande ||
                periph.dma.irqALever ||
                (nvic.enAttente && !regs.isHandlerMode && regs.primask == 0)
            ) {
                break
            }
            val rem = plafond - ecoules
            val toGrain = (grain - cyclesEnAttente).coerceAtLeast(1)
            val pas = if (toGrain < rem) toGrain else rem
            finishExecution(pas, periph)
            ecoules += pas
        }
        return ecoules
    }

    /** Zero-allocation fast-forward during LCD TE pin busy-wait loops. */
    fun laisserPasserTe(periph: Peripherals, plafond: Int, mask: Int, tantQueHaut: Boolean): Int {
        val grain = activeGrain()
        var ecoules = 0
        while (ecoules < plafond) {
            if (isHalted ||
                nvic.resetRequested ||
                regs.itstate != 0 ||
                periph.snsys.reveilDemande ||
                periph.dma.irqALever ||
                (nvic.enAttente && !regs.isHandlerMode && regs.primask == 0) ||
                (((periph.port1.readReg(GpioPort.DATA) and mask) != 0) != tantQueHaut)
            ) {
                break
            }
            val rem = plafond - ecoules
            val toGrain = (grain - cyclesEnAttente).coerceAtLeast(1)
            val pas = if (toGrain < rem) toGrain else rem
            finishExecution(pas, periph)
            ecoules += pas
        }
        return ecoules
    }

    private fun entretenirPeripheriques(ecoules: Int, periph: Peripherals) {
        nvic.tickSystick(ecoules)
        if (periph.port1.tick(ecoules)) {
            nvic.requestIrq(GpioPort.PORT1_IRQ)
        }
        val ticIrq = periph.tic.tick(ecoules)
        if (ticIrq >= 0) {
            nvic.requestIrq(ticIrq)
        }
        val adcTick = periph.adcPile.tick(ecoules)
        if (periph.adcPile.irqALever || adcTick) {
            periph.adcPile.irqALever = false
            nvic.requestIrq(AdcPile.IRQ)
        }
        if (periph.timers.tick(ecoules)) {
            nvic.requestIrq(16)
        }
        periph.uart.tick(ecoules, SnSysRegisters.CYCLES_PAR_SECONDE.toInt())
        if (periph.uart.irqPending) {
            nvic.requestIrq(37)
        }
        periph.snsys.tick(ecoules)
    }

    private fun advanceItstate() {
        if ((regs.itstate and 0x07) == 0) {
            regs.itstate = 0
        } else {
            val low = (regs.itstate and 0x1F) shl 1
            regs.itstate = (regs.itstate and 0xE0) or (low and 0x1F)
        }
    }

    private fun enterException(exceptionNum: Int, bus: MemoryBus, periph: Peripherals) {
        val fromPsp = regs.usePsp()
        var sp = regs.getSp()
        val it = regs.itstate
        val stackedXpsr = (regs.xpsr and 0x0600_FC00.inv()) or
            ((it and 0x3) shl 25) or
            (((it ushr 2) and 0x3F) shl 10)

        // Stack frame (pushed in reverse: xPSR, PC, LR, R12, R3, R2, R1, R0)
        sp -= 4; bus.writeU32(sp, stackedXpsr, periph, nvic)
        sp -= 4; bus.writeU32(sp, regs.pc, periph, nvic)
        sp -= 4; bus.writeU32(sp, regs.lr, periph, nvic)
        sp -= 4; bus.writeU32(sp, regs.r[12], periph, nvic)
        sp -= 4; bus.writeU32(sp, regs.r[3], periph, nvic)
        sp -= 4; bus.writeU32(sp, regs.r[2], periph, nvic)
        sp -= 4; bus.writeU32(sp, regs.r[1], periph, nvic)
        sp -= 4; bus.writeU32(sp, regs.r[0], periph, nvic)
        regs.setSp(sp)

        regs.lr = if (fromPsp) 0xFFFF_FFFD.toInt() else 0xFFFF_FFF9.toInt()
        regs.isHandlerMode = true
        regs.itstate = 0

        val handlerAddr = bus.readU32(nvic.vtor + (exceptionNum shl 2), periph, nvic)
        regs.pc = handlerAddr and -2
        if (exceptionNum >= 16) {
            nvic.acknowledgeIrq(exceptionNum - 16)
        }
    }

    private fun exceptionReturn(bus: MemoryBus, periph: Peripherals) {
        val excReturn = regs.pc or 1
        val usePsp = (excReturn and 0xF) == 0xD
        if (usePsp) {
            regs.control = regs.control or 2
        } else {
            regs.control = regs.control and 2.inv()
        }
        var sp = if (usePsp) regs.psp else regs.msp
        val r0 = bus.readU32(sp, periph, nvic); sp += 4
        val r1 = bus.readU32(sp, periph, nvic); sp += 4
        val r2 = bus.readU32(sp, periph, nvic); sp += 4
        val r3 = bus.readU32(sp, periph, nvic); sp += 4
        val r12 = bus.readU32(sp, periph, nvic); sp += 4
        val lr = bus.readU32(sp, periph, nvic); sp += 4
        val ret = bus.readU32(sp, periph, nvic); sp += 4
        val xpsr = bus.readU32(sp, periph, nvic); sp += 4

        regs.r[0] = r0
        regs.r[1] = r1
        regs.r[2] = r2
        regs.r[3] = r3
        regs.r[12] = r12
        regs.lr = lr
        regs.xpsr = xpsr
        regs.itstate = (((xpsr ushr 25) and 0x3) or (((xpsr ushr 10) and 0x3F) shl 2)) and 0xFF
        regs.isHandlerMode = (excReturn and 0xF) == 0x1
        if (usePsp) regs.psp = sp else regs.msp = sp
        regs.pc = ret and -2
    }

    fun writeState(out: DataOutputStream) {
        regs.writeState(out)
        nvic.writeState(out)
        out.writeLong(cycles)
        out.writeBoolean(isHalted)
        out.writeInt(cyclesEnAttente)
    }

    fun readState(inp: DataInputStream, includeExtendedNvic: Boolean = true) {
        regs.readState(inp)
        nvic.readState(inp, includeExtendedNvic)
        cycles = inp.readLong()
        isHalted = inp.readBoolean()
        cyclesEnAttente = inp.readInt()
        entretienFait = false
        invalidateCache()
    }

    companion object {
        const val GRAIN_PERIPHERIQUES: Int = 512
        const val MYLAB_GRAIN_PERIPHERIQUES: Int = 2048
        const val WATCH_GRAIN_PERIPHERIQUES: Int = 2048
        const val CACHE_SIZE: Int = 1 shl 14
        const val CACHE_MASK: Int = CACHE_SIZE - 1

        fun isThumb32(w: Int): Boolean {
            val top = w and 0xF800
            return top == 0xE800 || top == 0xF000 || top == 0xF800
        }
    }
}
