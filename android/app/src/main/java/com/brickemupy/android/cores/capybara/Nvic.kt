package com.brickemupy.android.cores.capybara

import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * ARM Cortex-M3 NVIC, SysTick, and SCB register subset matching `capybara/src/emulator/cpu/nvic.rs`.
 */
class Nvic {
    val iser = IntArray(8)
    val icer = IntArray(8)
    val ispr = IntArray(8)
    val icpr = IntArray(8)

    var systCsr: Int = 0
    var systRvr: Int = 0
    var systCvr: Int = 0
    var vtor: Int = 0
    var aircrPrigroup: Int = 0
    var resetRequested: Boolean = false
    var systickPending: Boolean = false
    var enAttente: Boolean = true
    var pendsvPending: Boolean = false
    var svcPending: Boolean = false
    val ipr = ByteArray(240)
    val shpr = ByteArray(12)

    fun reset() {
        iser.fill(0)
        icer.fill(0)
        ispr.fill(0)
        icpr.fill(0)
        systCsr = 0
        systRvr = 0
        systCvr = 0
        vtor = 0
        aircrPrigroup = 0
        resetRequested = false
        systickPending = false
        enAttente = true
        pendsvPending = false
        svcPending = false
        ipr.fill(0)
        shpr.fill(0)
    }

    fun readReg(addr: Int): Int {
        return when (addr) {
            0xE000_E010.toInt() -> systCsr
            0xE000_E014.toInt() -> systRvr
            0xE000_E018.toInt() -> systCvr
            0xE000_ED04.toInt() -> {
                (if (pendsvPending) (1 shl 28) else 0) or (if (systickPending) (1 shl 26) else 0)
            }
            in 0xE000_E400.toInt()..0xE000_E4EF.toInt() -> {
                val i = addr - 0xE000_E400.toInt()
                (ipr[i].toInt() and 0xFF) or
                    ((ipr[i + 1].toInt() and 0xFF) shl 8) or
                    ((ipr[i + 2].toInt() and 0xFF) shl 16) or
                    ((ipr[i + 3].toInt() and 0xFF) shl 24)
            }
            in 0xE000_ED18.toInt()..0xE000_ED23.toInt() -> {
                val i = addr - 0xE000_ED18.toInt()
                (shpr[i].toInt() and 0xFF) or
                    ((shpr[i + 1].toInt() and 0xFF) shl 8) or
                    ((shpr[i + 2].toInt() and 0xFF) shl 16) or
                    ((shpr[i + 3].toInt() and 0xFF) shl 24)
            }
            0xE000_ED08.toInt() -> vtor
            0xE000_ED0C.toInt() -> 0xFA05_0000.toInt() or aircrPrigroup
            in 0xE000_E100.toInt()..0xE000_E11C.toInt() -> {
                val idx = (addr - 0xE000_E100.toInt()) ushr 2
                iser[idx]
            }
            in 0xE000_E200.toInt()..0xE000_E21C.toInt() -> {
                val idx = (addr - 0xE000_E200.toInt()) ushr 2
                ispr[idx]
            }
            else -> 0
        }
    }

    fun writeReg(addr: Int, value: Int) {
        enAttente = true
        when (addr) {
            0xE000_E010.toInt() -> systCsr = value and 0x7
            0xE000_E014.toInt() -> systRvr = value and 0x00FF_FFFF
            0xE000_E018.toInt() -> systCvr = 0
            in 0xE000_E400.toInt()..0xE000_E4EF.toInt() -> {
                val i = addr - 0xE000_E400.toInt()
                ipr[i] = (value and 0xFF).toByte()
                ipr[i + 1] = ((value ushr 8) and 0xFF).toByte()
                ipr[i + 2] = ((value ushr 16) and 0xFF).toByte()
                ipr[i + 3] = ((value ushr 24) and 0xFF).toByte()
            }
            in 0xE000_ED18.toInt()..0xE000_ED23.toInt() -> {
                val i = addr - 0xE000_ED18.toInt()
                shpr[i] = (value and 0xFF).toByte()
                shpr[i + 1] = ((value ushr 8) and 0xFF).toByte()
                shpr[i + 2] = ((value ushr 16) and 0xFF).toByte()
                shpr[i + 3] = ((value ushr 24) and 0xFF).toByte()
            }
            0xE000_ED04.toInt() -> {
                if ((value and (1 shl 28)) != 0) pendsvPending = true
                if ((value and (1 shl 27)) != 0) pendsvPending = false
                if ((value and (1 shl 26)) != 0) systickPending = true
                if ((value and (1 shl 25)) != 0) systickPending = false
            }
            0xE000_ED08.toInt() -> vtor = value and 0xFFFF_FF80.toInt()
            0xE000_ED0C.toInt() -> {
                if ((value ushr 16) == 0x05FA) {
                    aircrPrigroup = value and 0x700
                    if ((value and 4) != 0) {
                        resetRequested = true
                    }
                }
            }
            in 0xE000_E100.toInt()..0xE000_E11C.toInt() -> {
                val idx = (addr - 0xE000_E100.toInt()) ushr 2
                iser[idx] = iser[idx] or value
            }
            in 0xE000_E180.toInt()..0xE000_E19C.toInt() -> {
                val idx = (addr - 0xE000_E180.toInt()) ushr 2
                iser[idx] = iser[idx] and value.inv()
            }
            in 0xE000_E200.toInt()..0xE000_E21C.toInt() -> {
                val idx = (addr - 0xE000_E200.toInt()) ushr 2
                ispr[idx] = ispr[idx] or value
            }
            in 0xE000_E280.toInt()..0xE000_E29C.toInt() -> {
                val idx = (addr - 0xE000_E280.toInt()) ushr 2
                ispr[idx] = ispr[idx] and value.inv()
            }
        }
    }

    fun priority(exception: Int): Int {
        return when {
            exception >= 16 -> {
                val idx = exception - 16
                if (idx < ipr.size) ipr[idx].toInt() and 0xFF else 0
            }
            exception >= 4 -> shpr[exception - 4].toInt() and 0xFF
            else -> 0
        }
    }

    fun masked(exception: Int, basepri: Int): Boolean {
        return basepri != 0 && priority(exception) >= (basepri and 0xFF)
    }

    /** Highest-priority pending, enabled IRQ not masked by BASEPRI, or -1 if none. */
    fun bestPendingIrq(basepri: Int): Int {
        var bestIrq = -1
        var bestPrio = Int.MAX_VALUE
        for (idx in 0 until 8) {
            var active = iser[idx] and ispr[idx]
            while (active != 0) {
                val bit = Integer.numberOfTrailingZeros(active)
                active = active and (active - 1)
                val irq = (idx shl 5) + bit
                val exc = irq + 16
                if (masked(exc, basepri)) continue
                val p = priority(exc)
                if (p < bestPrio) {
                    bestPrio = p
                    bestIrq = irq
                }
            }
        }
        return bestIrq
    }

    fun anythingPending(): Boolean {
        if (systickPending || pendsvPending) return true
        for (i in 0 until 8) {
            if ((iser[i] and ispr[i]) != 0) return true
        }
        return false
    }

    fun tickSystick(cycles: Int): Boolean {
        if ((systCsr and 1) == 0 || cycles <= 0) {
            return false
        }
        val cvrL = systCvr.toLong() and 0xFFFF_FFFFL
        val rvrL = systRvr.toLong() and 0xFFFF_FFFFL
        if (cvrL == 0L && rvrL == 0L) {
            return false
        }
        val cyclesL = cycles.toLong() and 0xFFFF_FFFFL
        val untilZero = if (cvrL == 0L) rvrL + 1L else cvrL
        if (untilZero > cyclesL) {
            systCvr = (untilZero - cyclesL).toInt()
            return false
        }
        val period = rvrL + 1L
        val after = (cyclesL - untilZero) % period
        systCvr = if (after == 0L) 0 else (period - after).toInt()
        systCsr = systCsr or (1 shl 16) // COUNTFLAG
        if ((systCsr and 2) != 0) { // TICKINT
            systickPending = true
            enAttente = true
            return true
        }
        return false
    }

    fun requestIrq(irq: Int) {
        enAttente = true
        if (irq in 0 until 240) {
            val idx = irq ushr 5
            val bit = irq and 31
            ispr[idx] = ispr[idx] or (1 shl bit)
        }
    }

    /** Returns lowest-numbered enabled & pending IRQ, or -1 if none. */
    fun getHighestPendingIrq(): Int {
        for (idx in 0 until 8) {
            val active = iser[idx] and ispr[idx]
            if (active != 0) {
                val bit = Integer.numberOfTrailingZeros(active)
                return (idx shl 5) + bit
            }
        }
        return -1
    }

    fun acknowledgeIrq(irq: Int) {
        if (irq in 0 until 240) {
            val idx = irq ushr 5
            val bit = irq and 31
            ispr[idx] = ispr[idx] and (1 shl bit).inv()
        }
    }

    fun writeState(out: DataOutputStream) {
        for (i in 0 until 8) out.writeInt(iser[i])
        for (i in 0 until 8) out.writeInt(icer[i])
        for (i in 0 until 8) out.writeInt(ispr[i])
        for (i in 0 until 8) out.writeInt(icpr[i])
        out.writeInt(systCsr)
        out.writeInt(systRvr)
        out.writeInt(systCvr)
        out.writeInt(vtor)
        out.writeInt(aircrPrigroup)
        out.writeBoolean(resetRequested)
        out.writeBoolean(systickPending)
        out.writeBoolean(enAttente)
        out.writeBoolean(pendsvPending)
        out.writeBoolean(svcPending)
        out.write(ipr)
        out.write(shpr)
    }

    fun readState(inp: DataInputStream, includeExtended: Boolean = true) {
        for (i in 0 until 8) iser[i] = inp.readInt()
        for (i in 0 until 8) icer[i] = inp.readInt()
        for (i in 0 until 8) ispr[i] = inp.readInt()
        for (i in 0 until 8) icpr[i] = inp.readInt()
        systCsr = inp.readInt()
        systRvr = inp.readInt()
        systCvr = inp.readInt()
        vtor = inp.readInt()
        aircrPrigroup = inp.readInt()
        resetRequested = inp.readBoolean()
        systickPending = inp.readBoolean()
        enAttente = inp.readBoolean()
        if (includeExtended) {
            pendsvPending = inp.readBoolean()
            svcPending = inp.readBoolean()
            inp.readFully(ipr)
            inp.readFully(shpr)
        } else {
            pendsvPending = false
            svcPending = false
            ipr.fill(0)
            shpr.fill(0)
        }
    }

    companion object {
        const val SVCALL_EXCEPTION: Int = 11
        const val PENDSV_EXCEPTION: Int = 14
        const val SYSTICK_EXCEPTION: Int = 15
    }
}
