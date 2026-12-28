package com.brickemupy.android.cores.dmc

import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * Pure Kotlin port of TamaNest's GeneralPlus GPCE4 SoC (`components/dmc/gpce4.h`, `gpce4.cpp`),
 * including the SPI1 flash device (`Gpce4SpiFlash` + 16 KiB writable NV save area at 0x7FC000..0x7FFFFF),
 * SPI2 ST7735 LCD bridge, 96 MHz cycle-driven timer wheel, interrupt controller, ports A/B/C,
 * and TimerB/PWM0 buzzer pitch extractor.
 */
class DmcGpce4(
    private val biosRom: ByteArray,
    private val flashRom: ByteArray
) {
    companion object {
        const val CPU_CLOCK = 96_000_000L
        const val FLASH_TOTAL = 8 * 1024 * 1024 // 8 MiB
        const val NV_FIRST = 0x7FC000           // last 16 KiB of 8 MiB flash is writable NV save
        const val NV_SIZE = FLASH_TOTAL - NV_FIRST

        private const val TICKS_1KHZ = CPU_CLOCK / 1000L
        private const val TICKS_20KHZ = CPU_CLOCK / 20000L
        private const val TICKS_2HZ = CPU_CLOCK / 2L
        private const val TICKS_64HZ = CPU_CLOCK / 64L
        private const val TICKS_2KHZ = CPU_CLOCK / 2000L
        private const val TICKS_300KHZ = CPU_CLOCK / 300000L

        private const val SRC_TIMER_2HZ = 0
        private const val SRC_TIMER_64HZ = 2
        private const val SRC_TIMER_2KHZ = 9
        private const val SRC_SPI2 = 24
        private const val SRC_TIMER_C = 29
        private const val SRC_TIMER_A = 31

        private const val ADDR_MASK = 0x7FFFFF

        // SPI flash states
        private const val SPI_READY = 0
        private const val SPI_01_WRSR = 1
        private const val SPI_02_PP = 2
        private const val SPI_03_READ = 3
        private const val SPI_05_RDSR = 4
        private const val SPI_0B_FAST_READ = 5
        private const val SPI_11_UNK = 6
        private const val SPI_15_RDCR = 7
        private const val SPI_20_SE = 8
        private const val SPI_31_UNK = 9
        private const val SPI_35_RDSR2 = 10
        private const val SPI_90_REMS = 11
        private const val SPI_9F_RDID = 12
        private const val SPI_EB_4READ = 13
        private const val SPI_EC_UNK = 14
    }

    val lcd = DmcSt7735()
    val ram = ShortArray(4096)
    /** Writable 16 KiB NV save overlay (0x7FC000..0x7FFFFF). */
    val nvSave = ByteArray(NV_SIZE)
    var nvDirty = false

    var cpu: DmcUnspCpu? = null
    var maskIrq0Timer = true
    var timer300kEnable = false
    var spi2StatusRegs = true

    // Ports A/B/C
    val portIn = IntArray(3)
    var ioaBuffer = 0
    var iobBuffer = 0
    var ioaDirection = 0
    var iobDirection = 0
    var iocDirection = 0
    var ioaAttribute = 0
    var iobAttribute = 0
    var iocAttribute = 0
    var ioCtrl = 0
    var iobOut = 0

    // Timers & PWM buzzer
    var timerCtrl = 0
    var cacheCtrl = 0
    var waitCtrl = 0
    var pwm0Ctrl = 0
    var timerbRaw = 0
    var wakeMaskA = 0xFFFF
    var wakeMaskB = 0xFFFF
    var wakeMaskC = 0xFFFF
    var sleepWrites = 0
    var asleep = false

    // SPI1 (flash) & SPI2 (LCD)
    var spiAutoCtrl = 0
    var spiBank = 0
    var spiCtrl = 0
    var spi2Ctrl = 0
    var spi2TxStatus = 0
    var spi2TxFill = 0

    private var spiAddr = 0
    private var spiState = SPI_READY
    private var spiStep = 0
    private var spiLatch = 0
    private var spiStatusReg = 0
    private var spiConfigReg = 0
    private val spiRxFifo = ByteArray(8)
    private var rxFifoEntries = 0

    // Interrupt controller
    var interruptStatus = 0
    var interruptCtrl = 0
    var interrupt2Ctrl = 0
    var fiqSel = 0
    var fiq2Sel = 0
    val irqLine = BooleanArray(9)

    // Cycle-driven timers (6 sources)
    val timerPeriod = longArrayOf(TICKS_1KHZ, TICKS_20KHZ, TICKS_2HZ, TICKS_64HZ, TICKS_2KHZ, TICKS_300KHZ)
    val timerNext = LongArray(6)
    private val timerIrq = intArrayOf(SRC_TIMER_C, SRC_TIMER_A, SRC_TIMER_2HZ, SRC_TIMER_64HZ, SRC_TIMER_2KHZ, SRC_SPI2)
    var now = 0L

    init {
        initNvFromFlash()
        reset()
    }

    fun initNvFromFlash() {
        if (flashRom.size >= FLASH_TOTAL) {
            System.arraycopy(flashRom, NV_FIRST, nvSave, 0, NV_SIZE)
        } else {
            nvSave.fill(0xFF.toByte())
        }
        nvDirty = false
    }

    fun reset() {
        ram.fill(0)
        lcd.reset()
        portIn[0] = 0xFFFF
        portIn[1] = 0xFFEF
        portIn[2] = 0xFFFF
        ioaBuffer = 0; iobBuffer = 0
        ioaDirection = 0; iobDirection = 0; iocDirection = 0
        ioaAttribute = 0; iobAttribute = 0; iocAttribute = 0
        ioCtrl = 0; iobOut = 0
        timerCtrl = 0; cacheCtrl = 0; waitCtrl = 0
        pwm0Ctrl = 0; timerbRaw = 0
        wakeMaskA = 0xFFFF; wakeMaskB = 0xFFFF; wakeMaskC = 0xFFFF
        sleepWrites = 0; asleep = false
        spiAutoCtrl = 0; spiBank = 0; spiCtrl = 0
        spi2Ctrl = 0; spi2TxStatus = 0; spi2TxFill = 0

        spiAddr = 0; spiState = SPI_READY; spiStep = 0; spiLatch = 0
        spiRxFifo.fill(0); rxFifoEntries = 0

        interruptStatus = 0; interruptCtrl = 0; interrupt2Ctrl = 0
        fiqSel = 0; fiq2Sel = 0
        irqLine.fill(false)

        now = 0L
        for (i in 0 until 6) timerNext[i] = timerPeriod[i]
    }

    fun setPort(port: Int, bits: Int) {
        if (port in 0..2) portIn[port] = bits and 0xFFFF
    }

    fun flashRead8(byteAddr: Int): Int {
        val sz = flashRom.size
        if (sz == 0) return 0xFF
        val a = if ((sz and (sz - 1)) == 0) (byteAddr and (sz - 1)) else ((byteAddr.toLong() and 0xFFFFFFFFL) % sz).toInt()
        if (a >= NV_FIRST && a < FLASH_TOTAL) {
            return nvSave[a - NV_FIRST].toInt() and 0xFF
        }
        return flashRom[a].toInt() and 0xFF
    }

    fun flashRead16(byteAddr: Int): Int {
        val lo = flashRead8(byteAddr)
        val hi = flashRead8(byteAddr + 1)
        return lo or (hi shl 8)
    }

    private fun flashProgramByte(byteAddr: Int, value: Int) {
        if (byteAddr in NV_FIRST until FLASH_TOTAL) {
            val idx = byteAddr - NV_FIRST
            nvSave[idx] = (nvSave[idx].toInt() and (value and 0xFF)).toByte()
            nvDirty = true
        }
    }

    private fun flashEraseSector(byteAddr: Int) {
        val base = byteAddr and 0xFFFFF000.toInt()
        if (base >= NV_FIRST && base + 4096 <= FLASH_TOTAL) {
            nvSave.fill(0xFF.toByte(), base - NV_FIRST, base - NV_FIRST + 4096)
            nvDirty = true
        }
    }

    private fun internalRomR(wordOfs: Int): Int {
        val ofs = wordOfs shl 1
        if (ofs < 0 || ofs + 1 >= biosRom.size) return 0xFFFF
        return (biosRom[ofs].toInt() and 0xFF) or ((biosRom[ofs + 1].toInt() and 0xFF) shl 8)
    }

    fun read16(rawAddr: Int): Int {
        val addr = rawAddr and ADDR_MASK
        if (addr < 0x1000) return ram[addr].toInt() and 0xFFFF

        // Xros Wars sequencer extends the 221017A pitch table at 0x5530/0x5531
        val c = cpu
        if ((addr == 0x5530 || addr == 0x5531) && c != null && c.callset == 3 && c.lpc() == 0x54B0) {
            return (if (addr == 0x5530) -2867 else -2706) and 0xFFFF
        }

        if (addr in 0x4000..0xBFFF) return internalRomR(addr - 0x4000)
        if (addr in 0xC000..0xFFFF) return internalRomR(addr - 0xC000)
        if (addr in 0x3000..0x30EF) return ioR(addr)
        if (addr in 0x200000..0x3FFFFF) {
            val base = ((addr - 0x200000) shl 1) + (spiBank * 0x400000)
            if (base < 0 || base + 1 >= flashRom.size) return 0xFFFF
            return flashRead16(base)
        }
        return 0xFFFF
    }

    fun write16(rawAddr: Int, rawData: Int) {
        val addr = rawAddr and ADDR_MASK
        val data = rawData and 0xFFFF
        if (addr < 0x1000) {
            ram[addr] = data.toShort()
            return
        }
        if (addr in 0x3000..0x30EF) {
            ioW(addr, data)
        }
    }

    fun lcdFillPixels(value: Int, count: Int): Boolean {
        if (lcd.command != 0x2C) return false
        lcd.fillRun(value, count)
        return true
    }

    fun lcdPushPixels(src: ShortArray, srcOff: Int, count: Int): Boolean {
        if (lcd.command != 0x2C) return false
        lcd.writeRun(src, srcOff, count)
        spi2TxStatus = spi2TxStatus or 0x8000
        return true
    }

    private fun ioR(ofs: Int): Int = when (ofs) {
        0x3000 -> portIn[0]
        0x3001 -> portIn[0]
        0x3002 -> ioaDirection
        0x3003 -> ioaAttribute
        0x3004 -> portIn[1]
        0x3005 -> iobBuffer
        0x3006 -> iobDirection
        0x3007 -> iobAttribute
        0x3008 -> portIn[2]
        0x3009 -> portIn[2]
        0x300A -> iocDirection
        0x300B -> iocAttribute
        0x300F -> ioCtrl
        0x3016 -> timerCtrl
        0x3020 -> pwm0Ctrl
        0x3021, 0x3022, 0x3023 -> 0
        0x3039 -> cacheCtrl and 0xFFFD
        0x3050 -> interruptCtrl
        0x3051 -> (interruptStatus ushr 16) and 0xFFFF
        0x3052 -> fiqSel
        0x3053 -> interrupt2Ctrl
        0x3054 -> interruptStatus and 0xFFFF
        0x3055 -> fiq2Sel
        0x3070, 0x3072 -> 0
        0x3071 -> 0xFFFF
        0x3090 -> spi2Ctrl
        0x3091 -> if (!spi2StatusRegs) 0 else ((spi2TxStatus and 0xC0F0) or (spi2TxFill and 0x0F))
        0x3093, 0x3094 -> 0
        0x3095 -> if (!spi2StatusRegs) 0 else if (spi2TxFill != 0) 0x0001 else 0x0003
        0x30E0 -> spiCtrl and 0xF7FF
        0x30E3 -> 0x8000
        0x30E4 -> spiRxPop()
        0x30E5 -> 0x0004
        0x30E6 -> 0x0000
        0x30E7 -> spiAutoCtrl
        0x30E9 -> spiBank
        else -> 0xFFFF
    }

    private fun ioW(ofs: Int, data: Int) {
        when (ofs) {
            0x3001 -> ioaBuffer = data
            0x3002 -> ioaDirection = data
            0x3003 -> ioaAttribute = data
            0x3004 -> iobOut = data
            0x3005 -> { iobBuffer = data; iobOut = data }
            0x3006 -> iobDirection = data
            0x3007 -> iobAttribute = data
            0x300A -> iocDirection = data
            0x300B -> iocAttribute = data
            0x300C -> wakeMaskA = data
            0x300D -> wakeMaskB = data
            0x300E -> wakeMaskC = data
            0x300F -> ioCtrl = data
            0x3012 -> timerbRaw = data
            0x3016 -> timerCtrl = data
            0x3020 -> pwm0Ctrl = data
            0x3035 -> waitCtrl = data
            0x3036 -> { sleepWrites++; asleep = true }
            0x3039 -> cacheCtrl = data
            0x3050 -> { interruptCtrl = data; updateInterrupts() }
            0x3051 -> {
                for (i in 0 until 16) if ((data and (1 shl i)) != 0) clearInterrupt(i + 16)
            }
            0x3052 -> fiqSel = data
            0x3053 -> { interrupt2Ctrl = data; updateInterrupts() }
            0x3054 -> {
                for (i in 0 until 16) if ((data and (1 shl i)) != 0) clearInterrupt(i)
            }
            0x3055 -> fiq2Sel = data
            0x3090 -> {
                spi2Ctrl = data
                if ((data and 0x0800) != 0) {
                    spi2TxFill = 0
                    spi2TxStatus = spi2TxStatus and 0xC0F0
                }
            }
            0x3091 -> {
                var v = data and 0xC0F0
                if ((data and 0x8000) != 0) v = v and 0x7FFF
                spi2TxStatus = v
            }
            0x3092 -> {
                val b = data and 0xFF
                if ((iobOut and 0x0400) == 0) lcd.commandW(b) else lcd.dataW(b)
                spi2TxStatus = spi2TxStatus or 0x8000
            }
            0x30E0 -> {
                spiCtrl = data
                if ((data and 0x0800) != 0) {
                    spiRxFifo.fill(0)
                    rxFifoEntries = 0
                    spiAddr = 0; spiState = SPI_READY; spiStep = 0; spiLatch = 0
                }
            }
            0x30E2 -> {
                spiFlashWrite(data and 0xFF)
                if (rxFifoEntries < 8) spiRxFifo[rxFifoEntries++] = spiLatch.toByte()
            }
            0x30E7 -> spiAutoCtrl = data
            0x30E9 -> spiBank = data
        }
    }

    private fun spiRxPop(): Int {
        if (rxFifoEntries == 0) return 0
        val ret = spiRxFifo[0].toInt() and 0xFF
        for (i in 1 until 8) spiRxFifo[i - 1] = spiRxFifo[i]
        spiRxFifo[7] = 0
        rxFifoEntries--
        return ret
    }

    private fun spiFlashWrite(data: Int) {
        when (spiState) {
            SPI_READY -> {
                spiStep = 0
                when (data) {
                    0x01 -> spiState = SPI_01_WRSR
                    0x02 -> spiState = SPI_02_PP
                    0x03 -> spiState = SPI_03_READ
                    0x04 -> spiStatusReg = spiStatusReg and 0xFD
                    0x05 -> spiState = SPI_05_RDSR
                    0x06 -> spiStatusReg = spiStatusReg or 0x02
                    0x0B -> spiState = SPI_0B_FAST_READ
                    0x11 -> spiState = SPI_11_UNK
                    0x15 -> spiState = SPI_15_RDCR
                    0x20 -> spiState = SPI_20_SE
                    0x31 -> spiState = SPI_31_UNK
                    0x35 -> spiState = SPI_35_RDSR2
                    0x90 -> spiState = SPI_90_REMS
                    0x9F -> spiState = SPI_9F_RDID
                    0xEB -> spiState = SPI_EB_4READ
                    0xEC -> spiState = SPI_EC_UNK
                    else -> Unit
                }
            }
            SPI_01_WRSR -> {
                spiConfigReg = data
                spiState = SPI_READY
            }
            SPI_02_PP -> {
                when (spiStep) {
                    0 -> { spiAddr = (spiAddr and 0x00FFFF) or (data shl 16); spiStep++ }
                    1 -> { spiAddr = (spiAddr and 0xFF00FF) or (data shl 8); spiStep++ }
                    2 -> { spiAddr = (spiAddr and 0xFFFF00) or data; spiStep++ }
                    else -> {
                        if ((spiStatusReg and 0x02) != 0) flashProgramByte(spiAddr, data)
                        spiAddr = (spiAddr + 1) and 0xFFFFFF
                    }
                }
            }
            SPI_03_READ -> {
                when (spiStep) {
                    0 -> { spiAddr = (spiAddr and 0x00FFFF) or (data shl 16); spiStep++ }
                    1 -> { spiAddr = (spiAddr and 0xFF00FF) or (data shl 8); spiStep++ }
                    2 -> { spiAddr = (spiAddr and 0xFFFF00) or data; spiStep++ }
                    else -> { spiLatch = flashRead8(spiAddr); spiAddr = (spiAddr + 1) and 0xFFFFFF }
                }
            }
            SPI_0B_FAST_READ -> {
                when (spiStep) {
                    0 -> { spiAddr = (spiAddr and 0x00FFFF) or (data shl 16); spiStep++ }
                    1 -> { spiAddr = (spiAddr and 0xFF00FF) or (data shl 8); spiStep++ }
                    2 -> { spiAddr = (spiAddr and 0xFFFF00) or data; spiStep++ }
                    3 -> spiStep++
                    else -> { spiLatch = flashRead8(spiAddr); spiAddr = (spiAddr + 1) and 0xFFFFFF }
                }
            }
            SPI_EB_4READ -> {
                when (spiStep) {
                    0 -> { spiAddr = (spiAddr and 0x00FFFF) or (data shl 16); spiStep++ }
                    1 -> { spiAddr = (spiAddr and 0xFF00FF) or (data shl 8); spiStep++ }
                    2 -> { spiAddr = (spiAddr and 0xFFFF00) or data; spiStep++ }
                    3, 4, 5 -> spiStep++
                    else -> { spiLatch = flashRead8(spiAddr); spiAddr = (spiAddr + 1) and 0xFFFFFF }
                }
            }
            SPI_05_RDSR -> { spiLatch = spiStatusReg; spiState = SPI_READY }
            SPI_35_RDSR2 -> { spiLatch = spiStatusReg; spiState = SPI_READY }
            SPI_15_RDCR -> { spiLatch = spiConfigReg; spiState = SPI_READY }
            SPI_9F_RDID -> {
                when (spiStep) {
                    0, 1 -> { spiLatch = 0xFE; spiStep++ }
                    else -> spiLatch = 0x00
                }
            }
            SPI_90_REMS -> {
                if (spiStep < 5) spiStep++ else spiState = SPI_READY
            }
            SPI_20_SE -> {
                when (spiStep) {
                    0 -> { spiAddr = (spiAddr and 0x00FFFF) or (data shl 16); spiStep++ }
                    1 -> { spiAddr = (spiAddr and 0xFF00FF) or (data shl 8); spiStep++ }
                    2 -> {
                        spiAddr = (spiAddr and 0xFFFF00) or data
                        flashEraseSector(spiAddr)
                        spiState = SPI_READY
                    }
                }
            }
            SPI_11_UNK, SPI_31_UNK, SPI_EC_UNK -> Unit
            else -> spiState = SPI_READY
        }
    }

    private fun sourceEnabled(i: Int): Boolean {
        if (i == 1) return !maskIrq0Timer || (interruptCtrl and 0x8000) != 0
        return true
    }

    fun requestInterrupt(which: Int) {
        if (which !in 0..31) return
        interruptStatus = interruptStatus or (1 shl which)
        updateInterrupts()
    }

    fun clearInterrupt(which: Int) {
        if (which !in 0..31) return
        interruptStatus = interruptStatus and (1 shl which).inv()
        updateInterrupts()
    }

    private fun setLine(line: Int, state: Boolean) {
        if (irqLine[line] == state) return
        irqLine[line] = state
        cpu?.setIrq(line, state)
    }

    fun updateInterrupts() {
        val s = interruptStatus
        val c = interruptCtrl
        val c2 = interrupt2Ctrl
        setLine(DmcUnspCpu.IRQ0_LINE, (s and (1 shl 31)) != 0 && (c and 0x8000) != 0)
        setLine(DmcUnspCpu.IRQ2_LINE, (s and (1 shl 29)) != 0 && (c and 0x2000) != 0)
        setLine(DmcUnspCpu.IRQ3_LINE, (s and (1 shl 24)) != 0 && (c and 0x0100) != 0)
        setLine(DmcUnspCpu.IRQ6_LINE, (s and (1 shl 9)) != 0 && (c2 and 0x0200) != 0)
        val irq7 = ((s and 1) != 0 && (c2 and 0x0001) != 0) || ((s and 4) != 0 && (c2 and 0x0004) != 0)
        setLine(DmcUnspCpu.IRQ7_LINE, irq7)
    }

    fun cyclesToNextEvent(cap: Int): Int {
        var best = Long.MAX_VALUE
        for (i in 0 until 5) { // skip index 5 (300 kHz driver source)
            if (!sourceEnabled(i)) continue
            val t = timerNext[i]
            if (t < best) best = t
        }
        if (best <= now) return 1
        val delta = best - now
        return if (delta > cap) cap else delta.toInt()
    }

    fun tick(cycles: Int) {
        if (cycles <= 0) return
        val target = now + cycles.toLong()
        var any = false
        for (i in 0 until 6) {
            if (i == 5 && !timer300kEnable) continue
            if (!sourceEnabled(i)) continue
            val period = timerPeriod[i]
            var next = timerNext[i]
            if (next > target) continue
            if (target - next >= 3L * period) {
                val n = (target - next) / period + 1L
                timerNext[i] = next + n * period
                interruptStatus = interruptStatus or (1 shl timerIrq[i])
                any = true
            } else {
                while (next <= target) {
                    now = next
                    next += period
                    interruptStatus = interruptStatus or (1 shl timerIrq[i])
                }
                timerNext[i] = next
                any = true
            }
        }
        now = target
        if (any) updateInterrupts()
    }

    fun buzzerHz(): Int {
        val c = cpu
        val xrosOut = c != null && c.callset == 3 && ((ram[0xD18].toInt() != 0) || (ram[0xD17].toInt() != 0))
        if (pwm0Ctrl == 0 || timerbRaw == 0) return 0
        if ((ioCtrl and 8) == 0 && !xrosOut) {
            if (c == null || !c.pendulum) return 0
            val vol = c.relocateRam(0xCAC)
            if (ram[vol].toInt() == 0 && ram[vol - 1].toInt() == 0) return 0
        }
        val s = timerbRaw.toShort().toInt()
        val ticks = if (s < 0) -s else s
        if (ticks < 16) return 0
        val clock = if ((timerCtrl and 0xF0) == 0xB0) 16384L else 23_986_200L
        val hz = ((clock + (ticks / 2L)) / ticks.toLong()).toInt()
        return if (hz in 40..12000) hz else 0
    }

    fun writeState(out: DataOutputStream) {
        out.writeLong(now)
        for (t in timerNext) out.writeLong(t)
        for (p in portIn) out.writeInt(p)
        out.writeInt(ioaBuffer); out.writeInt(iobBuffer)
        out.writeInt(ioaDirection); out.writeInt(iobDirection); out.writeInt(iocDirection)
        out.writeInt(ioaAttribute); out.writeInt(iobAttribute); out.writeInt(iocAttribute)
        out.writeInt(ioCtrl); out.writeInt(iobOut)
        out.writeInt(timerCtrl); out.writeInt(cacheCtrl); out.writeInt(waitCtrl)
        out.writeInt(pwm0Ctrl); out.writeInt(timerbRaw)
        out.writeInt(wakeMaskA); out.writeInt(wakeMaskB); out.writeInt(wakeMaskC)
        out.writeInt(sleepWrites); out.writeBoolean(asleep)
        out.writeInt(spiAutoCtrl); out.writeInt(spiBank); out.writeInt(spiCtrl)
        out.writeInt(spi2Ctrl); out.writeInt(spi2TxStatus); out.writeInt(spi2TxFill)
        out.writeInt(spiAddr); out.writeInt(spiState); out.writeInt(spiStep)
        out.writeInt(spiLatch); out.writeInt(spiStatusReg); out.writeInt(spiConfigReg)
        out.writeInt(rxFifoEntries); out.write(spiRxFifo)
        out.writeInt(interruptStatus); out.writeInt(interruptCtrl); out.writeInt(interrupt2Ctrl)
        out.writeInt(fiqSel); out.writeInt(fiq2Sel)
        for (l in irqLine) out.writeBoolean(l)
        for (i in ram.indices) out.writeShort(ram[i].toInt())
        out.write(nvSave)
        lcd.writeState(out)
    }

    fun readState(inp: DataInputStream) {
        now = inp.readLong()
        for (i in timerNext.indices) timerNext[i] = inp.readLong()
        for (i in portIn.indices) portIn[i] = inp.readInt()
        ioaBuffer = inp.readInt(); iobBuffer = inp.readInt()
        ioaDirection = inp.readInt(); iobDirection = inp.readInt(); iocDirection = inp.readInt()
        ioaAttribute = inp.readInt(); iobAttribute = inp.readInt(); iocAttribute = inp.readInt()
        ioCtrl = inp.readInt(); iobOut = inp.readInt()
        timerCtrl = inp.readInt(); cacheCtrl = inp.readInt(); waitCtrl = inp.readInt()
        pwm0Ctrl = inp.readInt(); timerbRaw = inp.readInt()
        wakeMaskA = inp.readInt(); wakeMaskB = inp.readInt(); wakeMaskC = inp.readInt()
        sleepWrites = inp.readInt(); asleep = inp.readBoolean()
        spiAutoCtrl = inp.readInt(); spiBank = inp.readInt(); spiCtrl = inp.readInt()
        spi2Ctrl = inp.readInt(); spi2TxStatus = inp.readInt(); spi2TxFill = inp.readInt()
        spiAddr = inp.readInt(); spiState = inp.readInt(); spiStep = inp.readInt()
        spiLatch = inp.readInt(); spiStatusReg = inp.readInt(); spiConfigReg = inp.readInt()
        rxFifoEntries = inp.readInt().coerceIn(0, 8); inp.readFully(spiRxFifo)
        interruptStatus = inp.readInt(); interruptCtrl = inp.readInt(); interrupt2Ctrl = inp.readInt()
        fiqSel = inp.readInt(); fiq2Sel = inp.readInt()
        for (i in irqLine.indices) irqLine[i] = inp.readBoolean()
        for (i in ram.indices) ram[i] = inp.readShort()
        inp.readFully(nvSave)
        lcd.readState(inp)
        nvDirty = true
        updateInterrupts()
    }
}
