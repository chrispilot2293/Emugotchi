package com.brickemupy.android.cores.s1c33

/**
 * S1C33E07 Peripherals: CMU, ITC, 6x 16-bit Timers, T0/T2 Piezo Tone Events, BCD RTC,
 * ADC Battery, GPIO/Buttons, UART/IrDA, GPIO-IR, PN512 UART pump, and Tamagotchi P's
 * SPI Deco Pierce hook — faithfully ported from `tamaemu/periph.c`.
 */
class S1C33Periph(private val s: S1C33State) {

    companion object {
        private const val CMU_BASE = 0x301B00
        private const val SIO_RX = 0x301700
        private const val SIO_TX = 0x301704
        private const val SIO_CTL = 0x301708
        private const val SIO_STAT = 0x301714

        private const val IRG_CLOSE_US = 150.0
        private const val IRG_DEMOD_STRETCH_US = 150.0

        private val PRESC_DIV = intArrayOf(1, 2, 4, 16, 64, 256, 1024, 4096)
        private val VEC_B = intArrayOf(30, 34, 38, 42, 46, 50)
        private val MONTH_DAYS = intArrayOf(
            0, 0x31, 0x28, 0x31, 0x30, 0x31, 0x30, 0x31, 0x31, 0x30, 0x31, 0x30, 0x31
        )
        private val RTC_IRQ_PERIOD = doubleArrayOf(1.0 / 64.0, 1.0, 60.0, 3600.0)
        private val SPEED_LADDER = intArrayOf(1, 2, 5, 10, 30, 60, 120, 300, 600)

        fun toBcd(v: Int): Int {
            val c = v.coerceIn(0, 99)
            return ((c / 10) shl 4) or (c % 10)
        }

        fun speedStep(cur: Int, dir: Int): Int {
            val c = if (cur < 1) 1 else cur
            if (dir > 0) {
                for (v in SPEED_LADDER) if (v > c) return v
                return c
            }
            for (i in SPEED_LADDER.size - 1 downTo 0) if (SPEED_LADDER[i] < c) return SPEED_LADDER[i]
            return c
        }
    }

    private val ioBase = s.dev.ioBase
    private val irBase = s.dev.irBase
    private val irData0 = irBase + 0
    private val irRxData = irBase + 1
    private val irStat = irBase + 2
    private val irCtl = irBase + 3
    private val irTrig = irBase + 5
    private val irBaudLo = irBase + 6
    private val irBaudHi = irBase + 7
    private val irLast = irBase + 7

    private var inTick = false
    @Volatile
    var externalIrBridge: com.brickemupy.android.cores.ExternalIrBridge? = null

    init {
        s.pn512.onFieldEdge = { nfcFieldEdge() }
    }

    private fun iob(a: Int): Int = s.ioram[a - ioBase].toInt() and 0xFF
    private fun setIob(a: Int, v: Int) {
        s.ioram[a - ioBase] = v.toByte()
    }

    private fun ioramR32(a: Int): Int {
        val o = a - ioBase
        val io = s.ioram
        return (io[o].toInt() and 0xFF) or
            ((io[o + 1].toInt() and 0xFF) shl 8) or
            ((io[o + 2].toInt() and 0xFF) shl 16) or
            ((io[o + 3].toInt() and 0xFF) shl 24)
    }

    private fun ioramW32(a: Int, v: Int) {
        val o = a - ioBase
        val io = s.ioram
        io[o] = v.toByte()
        io[o + 1] = (v ushr 8).toByte()
        io[o + 2] = (v ushr 16).toByte()
        io[o + 3] = (v ushr 24).toByte()
    }

    // ---- CMU (Clock Management Unit) ----

    private fun cmuRecalc() {
        val oscsel = (s.cmuSccr ushr 2) and 3
        val osc3div = (s.cmuSccr ushr 8) and 7
        val mclkdiv = (s.cmuSccr ushr 12) and 1
        val pllindiv = (s.cmuSccr ushr 20) and 0xF
        val pllpowr = s.cmuPllc and 1
        val plln = (s.cmuPllc ushr 4) and 0xF

        var f = when {
            oscsel == 1 -> 32768.0
            oscsel == 3 && pllpowr != 0 -> s.cmuOsc3Hz / (pllindiv + 1).toDouble() * (plln + 1).toDouble()
            else -> s.cmuOsc3Hz / (1 shl osc3div).toDouble()
        }
        if (mclkdiv != 0) f /= 2.0

        if (f != s.cmuMclkHz) {
            // Settle elapsed cycles at the previous MCLK before changing frequency to avoid RTC drift
            val pending = (s.cycles - s.lastTick).toInt()
            if (pending > 0 && s.cmuMclkHz > 0.0 && !inTick) {
                tick(pending)
                s.lastTick = s.cycles
            }
            s.cmuMclkHz = f
        }
    }

    private fun cmuWrite32(a: Int, v: Int) {
        val off = a - CMU_BASE
        if (off == 0x24) {
            s.cmuUnlocked = ((v and 0xFF) == 0x96)
            ioramW32(a, v)
            return
        }
        if (off in 0..0x14 && !s.cmuUnlocked) {
            return
        }
        ioramW32(a, v)
        when (off) {
            0x08 -> {
                s.cmuSccr = v
                cmuRecalc()
            }
            0x0C -> {
                s.cmuPllc = v
                cmuRecalc()
            }
            0x14 -> s.cmuOpt = v
        }
    }

    // ---- 32-bit Peripheral Access ----

    fun write32(a: Int, v: Int) {
        if (s.dev.isMix) {
            for (i in 0 until 4) mixWrite(a + i, (v ushr (8 * i)) and 0xFF)
            return
        }
        if (a == SIO_TX) {
            ioramW32(a, v)
            if (s.vdp.spiMode && irSessionState() == 0 && iob(irTrig) == 0) {
                val rx = s.vdp.spiTransferByte(v and 0xFF)
                ioramW32(SIO_RX, rx)
            } else {
                irTxByte(v and 0xFF)
            }
            return
        }
        if (a == SIO_CTL && s.vdp.spiMode) {
            ioramW32(a, v)
            s.vdp.setChipSelect((v and 1) != 0)
            return
        }
        val cmuOff = a - CMU_BASE
        if (cmuOff >= 0 && cmuOff <= 0x24) {
            cmuWrite32(a, v)
            return
        }
        if (a == 0x301900) {
            if ((v and 1) != 0) {
                setIob(0x301900, iob(0x301900) and 1.inv())
                s.rtcIrqClears++
            }
            return
        }
        ioramW32(a, v)
    }

    fun read32(a: Int): Int {
        if (s.dev.isMix) {
            var v = 0
            for (i in 0 until 4) v = v or ((mixRead(a + i) and 0xFF) shl (8 * i))
            return v
        }
        if (a == SIO_STAT) {
            return ioramR32(a) and 0x40.inv()
        }
        if (a == SIO_RX) {
            val b = ioramR32(a)
            setIob(irStat, iob(irStat) and 0x01.inv())
            return b
        }
        return ioramR32(a)
    }

    // ---- Tone (T0 Piezo) ----

    private fun toneUpdate() {
        val cra = iob(0x300780) or (iob(0x300781) shl 8)
        val crb = iob(0x300782) or (iob(0x300783) shl 8)
        val ctl = iob(0x300786)
        val ck = iob(0x3007E0)
        val on = if ((ctl and 1) != 0 && (ctl and 4) != 0 && (ck and 8) != 0 && cra > 0 && cra < crb) 1 else 0
        val mhz = s.activeMclkHz()
        val freq = (mhz / PRESC_DIV[ck and 7].toDouble() / (crb + 1).toDouble()).toFloat()
        if (on == s.toneOn && (on == 0 || freq == s.toneFreq)) return
        s.toneOn = on
        s.toneFreq = freq
        val idx = s.toneEvW and (S1C33Consts.TONE_EV_N - 1)
        s.toneEvCyc[idx] = s.cycles
        s.toneEvFreq[idx] = freq
        s.toneEvOn[idx] = on.toByte()
        s.toneEvW++
    }

    // ---- IR / UART / PN512 Transport ----

    private fun irByteCycles(): Long {
        val div = iob(irBaudLo) or ((iob(irBaudHi) and 0xF) shl 16)
        val mclk = s.activeMclkHz()
        val base = if (s.dev.nfcPn512) mclk / 16.0 else 576000.0
        var baud = base / (div + 1).toDouble()
        if (!(baud >= 300.0 && baud <= 1_000_000.0)) baud = 115200.0
        val c = mclk * 10.0 / baud
        return if (c > 1.0) c.toLong() else 1L
    }

    private fun irRaise(bit: Int) {
        setIob(0x300286, iob(0x300286) or (1 shl bit))
        itcScan()
    }

    private fun irTxDoneRaise() {
        if (s.dev.nfcPn512) {
            irRaise(5)
            return
        }
        val en = iob(0x300276)
        when {
            (en and 0x20) != 0 -> irRaise(5)
            (en and 0x08) != 0 -> irRaise(3)
            (en and 0x10) != 0 -> irRaise(4)
        }
    }

    private fun nfcPump() {
        val n = s.pn512
        if (n.txqR == n.txqW) return
        if (iob(irTrig) == 0) return
        if ((iob(irStat) and 0x01) != 0) {
            if (s.cycles < n.replyAt + 64L * irByteCycles()) return
            s.irOverruns++
        }
        val b = n.txq[n.txqR and (S1C33Consts.PN512_TXQ_N - 1)].toInt() and 0xFF
        n.txqR++
        setIob(irRxData, b)
        setIob(irStat, iob(irStat) or 0x01)
        n.replyAt = s.cycles
        irRaise(4)
    }

    // Track IR_CTL carrier gating / UART burst bridging for iD/iDL -> Plus Color compatibility
    private var irCarrierStartCyc: Long = 0L
    private var irCarrierStartUs: Double = 0.0
    private var irCarrierActive: Boolean = false
    private var irCarrierHadUartByte: Boolean = false
    // Track bytes in current SIR frame for TX-EOF optical air-time pacing when bridged to external USB IrDA
    private var irTxFrameBytes: Int = 0

    /** Current exact elapsed time in microseconds, normalized across MCLK changes and 20 MHz / 18.432 MHz domains. */
    private fun nowUs(): Double {
        val pending = s.cycles - s.lastTick
        val hz = s.activeMclkHz()
        return if (pending > 0L && hz > 0.0) {
            s.emuTimeUs + (pending.toDouble() * 1e6 / hz)
        } else {
            s.emuTimeUs
        }
    }

    private fun isHardwareIrFast(): Boolean {
        if (s.dev.irGpio || s.dev.nfcPn512) return false
        val bridge = externalIrBridge
        if (bridge != null) {
            val hw = bridge.isIrHardwareConnected()
            s.irFast = hw
            return hw
        }
        return s.irFast
    }

    private fun irTxByte(byte: Int) {
        s.irTxSymbols++
        irCarrierHadUartByte = true
        if (s.dev.nfcPn512) {
            s.pn512.hostByte(byte)
        } else {
            val peer = s.linkPeer
            val extIr = externalIrBridge?.takeIf { it.isIrHardwareConnected() }
            if (peer != null || extIr != null) {
                val mclk = s.activeMclkHz()
                val byteCyc = irByteCycles()
                val byteUs = byteCyc.toDouble() * 1_000_000.0 / mclk
                s.link.txByteUs = byteUs.toInt()
                s.link.bytesTx++
                val arr = byteArrayOf(byte.toByte())
                peer?.receiveIrBytes(arr)
                if (extIr != null) {
                    val baud = if (byteUs > 0.0) (10_000_000.0 / byteUs).toInt().coerceIn(1200, 115_200) else 19_200
                    extIr.onEmulatedIrUartTx(arr, baud)
                }
                // If an iD/iDL sends a high-rate UART burst train in TMGC+C mode, mirror its optical
                // envelope into irgTxBurst using normalized real-time microseconds so a linked
                // Plus Color (20.0 MHz) demodulator sees exact pulse/gap durations.
                if (peer != null && s.dev.supportsGpioIr && !s.dev.irGpio) {
                    val tUs = nowUs()
                    if (s.irgTxBurst == 0) {
                        s.irgTxBurst = 1
                        s.irgTxStart = s.cycles
                        s.irgTxStartUs = tUs
                        s.irActiveAt = s.emuSecs
                    }
                    s.irgTxLastEdge = s.cycles + (byteCyc ushr 1).coerceAtLeast(1L)
                    s.irgTxLastEdgeUs = tUs + (byteUs * 0.5).coerceAtLeast(0.5)
                }
            }
        }
        setIob(irStat, iob(irStat) and 0x20.inv())
        val fast = isHardwareIrFast()
        if (!fast) {
            // Authentic S1C33 UART pacing: TX-done IRQ fires after 1 byte-time, never mid-instruction.
            // Prevents both iD ISR lockup/freeze and P's Stand-By -> Connecting TX corruption!
            s.irTxReadyAt = s.cycles + irByteCycles()
            return
        }
        // In physical USB IrDA bridge mode (hardware dongle attached): stream bytes 0..N-1 rapidly
        // with a small minimum ISR spacing (256 cycles) so iD's TX ISR never re-enters/freezes,
        // then pace TX-done on SIR EOF (0xC1) by the frame's exact optical air-time.
        irTxFrameBytes++
        if (!s.dev.nfcPn512 && byte == 0xC1 && irTxFrameBytes >= 4) {
            val frameBytes = irTxFrameBytes.coerceAtMost(2048)
            irTxFrameBytes = 0
            s.irTxReadyAt = s.cycles + (frameBytes.toLong() * irByteCycles())
            return
        }
        s.irTxReadyAt = s.cycles + 256L
    }

    fun irSessionBegin() {
        irTxFrameBytes = 0
        s.irRxNextAt = s.cycles + irByteCycles()
    }

    private fun ramPeek8(a: Int): Int {
        val d = s.dev
        val a0Off = a - d.a0ramBase
        if (a0Off >= 0 && a0Off < d.a0ramSize) return s.a0ram[a0Off].toInt() and 0xFF
        val ivOff = a - d.ivramBase
        if (ivOff >= 0 && ivOff < d.ivramSize) return s.ivram[ivOff].toInt() and 0xFF
        val dsOff = a - d.dstramBase
        if (dsOff >= 0 && dsOff < d.dstramSize) return s.dstram[dsOff].toInt() and 0xFF
        return 0
    }

    fun irSessionState(): Int {
        val d = s.dev
        if (d.irModeFlag != 0) return ramPeek8(d.irModeFlag)
        if (d.irCtxPtr == 0) return 0
        val p = d.irCtxPtr
        val ctx = ramPeek8(p) or
            (ramPeek8(p + 1) shl 8) or
            (ramPeek8(p + 2) shl 16) or
            (ramPeek8(p + 3) shl 24)
        if (ctx == 0) return 0
        val inA0 = (ctx - d.a0ramBase).let { it >= 0 && it < d.a0ramSize }
        val inIv = (ctx - d.ivramBase).let { it >= 0 && it < d.ivramSize }
        val inDs = (ctx - d.dstramBase).let { it >= 0 && it < d.dstramSize }
        if (!inA0 && !inIv && !inDs) return 0
        return ramPeek8(ctx + S1C33Consts.IR_CTX_STATE)
    }

    private fun irRxGatedOnSession(): Boolean = s.dev.irModeFlag != 0

    private fun irRxPoll() {
        val fast = isHardwareIrFast()
        if ((irRxGatedOnSession() && irSessionState() == 0) || iob(irTrig) == 0) {
            if (fast) {
                // Physical USB IrDA: drain at most ONE wake byte per real byte-time so leading 0xFF XBOFs
                // trigger Stand-By light-detect IRQ (0x300287 bit 3) without discarding the 0xC0..0xC1 frame!
                if (s.cycles < s.irRxNextAt) return
                if (s.link.rxPending()) {
                    s.link.rxByte()
                    s.irRxDroppedIdle++
                    s.irRxNextAt = s.cycles + irByteCycles()
                    if (irSessionState() != 1) {
                        setIob(0x300287, iob(0x300287) or 0x08)
                        itcScan()
                    }
                }
            } else {
                // Virtual / Wi-Fi / BT / 3-Way link: match TamaCube periph.h:364-374 cleanly
                while (s.link.rxPending()) {
                    s.link.rxByte()
                    s.irRxDroppedIdle++
                    if (irSessionState() != 1) {
                        setIob(0x300287, iob(0x300287) or 0x08)
                        itcScan()
                    }
                }
            }
            return
        }
        val minRxPace = if (fast) (irByteCycles() ushr 2).coerceAtLeast(256L) else irByteCycles()
        if (s.cycles < s.irRxNextAt) return
        if ((iob(irStat) and 0x01) != 0) {
            if (s.cycles < s.irRxNextAt + 64L * irByteCycles()) return
            s.irOverruns++
        }
        if (!s.link.rxPending()) return
        val b = s.link.rxByte()
        if (b < 0) return
        s.irRxSymbols++
        setIob(SIO_RX, b)
        setIob(irRxData, b)
        setIob(irStat, iob(irStat) or 0x01)
        s.irRxNextAt = s.cycles + minRxPace
        irRaise(4)
    }

    // ---- 8-bit Peripheral Access ----

    fun write8(a: Int, vRaw: Int) {
        val v = vRaw and 0xFF
        if (s.dev.isMix) {
            mixWrite(a, v)
            return
        }
        val cmuOff = a - CMU_BASE
        if (cmuOff >= 0 && cmuOff <= 0x27) {
            val word = a and 3.inv()
            val cur = ioramR32(word)
            val sh = (a and 3) * 8
            cmuWrite32(word, (cur and (0xFF shl sh).inv()) or (v shl sh))
            return
        }
        if (a in 0x300280..0x30028F) {
            setIob(a, iob(a) and v.inv())
            itcScan()
            return
        }
        if (a == 0x3002A9) {
            setIob(a, iob(a) and v.inv())
            itcScan()
            return
        }
        if (a == 0x301900) {
            if ((v and 1) != 0) {
                setIob(a, iob(a) and 1.inv())
                s.rtcIrqClears++
            }
            return
        }
        // Battery ADC conversion (TamaCube 0.9.13 periph.h:408-454):
        // A conversion takes ADC_CYCLES (5120) cycles and fires only when BOTH bit 2 (enable) and bit 1 (start)
        // are written to 0x300544 so firmware that halts waiting for the ADC IRQ after a link never hangs!
        if (a == 0x300544) {
            setIob(a, v)
            tn4uAdcDue = if ((v and 0x06) == 0x06) s.cycles + 5120L else 0L
            return
        }
        // GPIO-IR (Plus Color / Hexagontchi 20.0 MHz, plus backward-compatible TMGC+C mode on iD / iD L 18.432 MHz)
        if ((s.dev.irGpio || s.dev.supportsGpioIr) && a == 0x300380) {
            val old = s.irgPortLatch
            s.irgPortLatch = v
            setIob(a, v)
            if (((old xor v) and (1 shl s.dev.irGpioTxBit)) != 0) {
                val tUs = nowUs()
                if (s.irgTxBurst == 0) {
                    s.irgTxBurst = 1
                    s.irgTxStart = s.cycles
                    s.irgTxStartUs = tUs
                    s.irActiveAt = s.emuSecs
                }
                s.irgTxLastEdge = s.cycles
                s.irgTxLastEdgeUs = tUs
            }
            return
        }
        // IR register block (irBase..irLast)
        if (a in irBase..irLast) {
            val oldTrig = iob(irTrig)
            s.irActiveAt = s.emuSecs
            val old = iob(a)
            setIob(a, v)
            if (a == irCtl) {
                val onNow = (v and 0xC0) != 0
                val onBefore = (old and 0xC0) != 0
                if (onNow != onBefore) {
                    s.irEdges++
                    s.irLastEdgeCyc = s.cycles
                    if (s.dev.supportsGpioIr && !s.dev.irGpio) {
                        val tUs = nowUs()
                        if (onNow) {
                            irCarrierActive = true
                            irCarrierStartCyc = s.cycles
                            irCarrierStartUs = tUs
                            irCarrierHadUartByte = false
                        } else if (irCarrierActive) {
                            irCarrierActive = false
                            // Direct carrier-gated pulse (no UART byte sent): forward mark to linked +C
                            if (!irCarrierHadUartByte && tUs > irCarrierStartUs) {
                                emitGpioIrMarkUs(irCarrierStartUs, tUs)
                            }
                        }
                    }
                }
            }
            if (a == irBaudLo || a == irBaudHi || (a == irCtl && (v and 0xC0) != 0)) {
                if (!s.dev.nfcPn512) {
                    val div = iob(irBaudLo) or ((iob(irBaudHi) and 0xF) shl 16)
                    val baud = (576000.0 / (div + 1).toDouble()).toInt()
                    if (baud in 1200..115_200) {
                        externalIrBridge?.onEmulatedIrBaudChanged(baud)
                    }
                }
            }
            if (a == irData0) irTxByte(v)
            if (a == irTrig && v != 0 && oldTrig == 0) irSessionBegin()
            return
        }
        // T2 tone attack latch
        if (a == 0x3007E4 && (v and 8) != 0) {
            val mhz = s.activeMclkHz()
            val cra = iob(0x300790) or (iob(0x300791) shl 8)
            val crb = iob(0x300792) or (iob(0x300793) shl 8)
            if (crb > 1) {
                s.t2Freq = mhz / PRESC_DIV[v and 7].toDouble() / (crb + 1).toDouble()
                s.t2Duty = if (cra in 1 until crb) cra.toDouble() / (crb + 1).toDouble() else 0.5
                s.t2Attacks++
            }
        }
        // 6x 16-bit Timers (T16)
        if (a in 0x300780..0x3007AF) {
            val rel = a - 0x300780
            val x = rel ushr 3
            val off = rel and 7
            if (off == 6) {
                if ((v and 2) != 0) {
                    s.t16Counter[x] = 0
                    s.t16Accum[x] = 0L
                }
                setIob(a, v and 2.inv())
                if (x == 0) toneUpdate()
                return
            }
            if (off == 4) {
                s.t16Counter[x] = (s.t16Counter[x] and 0xFF00) or v
                s.t16AFired[x] = 0
                setIob(a, v)
                return
            }
            if (off == 5) {
                s.t16Counter[x] = (s.t16Counter[x] and 0x00FF) or (v shl 8)
                setIob(a, v)
                return
            }
        }
        setIob(a, v)
        if (a in 0x300270..0x30027F || a == 0x3002A6) itcScan()
        if (a in 0x300780..0x300783 || a == 0x3007E0) toneUpdate()
    }

    fun read8(a: Int): Int {
        if (s.dev.isMix) return mixRead(a)
        if (a == 0x300380) {
            val p06 = if (s.debugStrap == s.dev.debugStrapHigh) 0x40 else 0x00
            var v = (0x07 or p06) and (s.btnMask and 7).inv()
            if (s.dev.irGpio) {
                val rb = 1 shl s.dev.irGpioRxBit
                v = v or rb
                if (s.irgRxMarking != 0) v = v and rb.inv()
            } else if (s.dev.supportsGpioIr) {
                // iD / iD L poll P0.4 (0x10) for IR light on STAND BY and P0.5 (0x20) in +C mode
                val mask = (1 shl 4) or (1 shl s.dev.irGpioRxBit)
                v = v or mask
                if (s.irgRxMarking != 0) v = v and mask.inv()
            }
            return v and 0xFF
        }
        if (a == irRxData) {
            val v = iob(a)
            setIob(irStat, iob(irStat) and 0x01.inv())
            return v
        }
        if (a == irStat) {
            var st = iob(a)
            st = if (s.cycles >= s.irTxReadyAt) {
                st or 0x02
            } else {
                st and 0x02.inv()
            }
            return st and 0xFF
        }
        // Match upstream TamaNest (tc_periph.c) for solo 4U BUMP/card ONLY (strictly DivIrq & DivIen & 3);
        // during dual-4U peer link, match upstream tamaemu (periph.c) and do not override 0x300392.
        if (s.dev.nfcPn512 && a == 0x300392 && s.linkPeer == null &&
            (s.tn4u.bumpActive || s.tn4u.fieldOn || s.tn4u.cardArmed || s.tn4u.peerArmed)
        ) {
            val v = iob(a)
            val pn = s.pn512
            val irqActive = (pn.reg[S1C33Pn512.R_DIVIRQ].toInt() and pn.reg[S1C33Pn512.R_DIVIEN].toInt() and 0x03) != 0
            return ((v and 0x10.inv()) or (if (irqActive) 0 else 0x10)) and 0xFF
        }
        return iob(a)
    }

    // ---- Buttons & ITC ----

    fun buttons(maskRaw: Int) {
        val mask = maskRaw and 7
        val newly = mask and s.btnMask.inv() and 7
        s.btnMask = mask
        if (newly != 0) {
            val reg = if (s.dev.isMix) 0x30034A else 0x300280
            setIob(reg, iob(reg) or newly)
            itcScan()
        }
    }

    private fun t16SetFlag(x: Int, isA: Boolean) {
        val freg = 0x300282 + (x ushr 1)
        val bit = if ((x and 1) != 0) (if (isA) 7 else 6) else (if (isA) 3 else 2)
        setIob(freg, iob(freg) or (1 shl bit))
        if (!isA) s.t16Fires[x]++
    }

    private fun t16Run(x: Int, clocksIn: Int) {
        val base = 0x300780 + x * 8
        val cra = iob(base) or (iob(base + 1) shl 8)
        val crb = iob(base + 2) or (iob(base + 3) shl 8)
        var counter = s.t16Counter[x] and 0xFFFF
        var aFired = s.t16AFired[x].toInt() and 0xFF
        var clocks = clocksIn
        while (clocks-- > 0) {
            counter = (counter + 1) and 0xFFFF
            if (cra != 0 && aFired == 0 && counter >= cra) {
                t16SetFlag(x, true)
                aFired = 1
            }
            if (counter >= crb) {
                t16SetFlag(x, false)
                counter = 0
                aFired = 0
            }
        }
        s.t16Counter[x] = counter
        s.t16AFired[x] = aFired.toByte()
        setIob(base + 4, counter and 0xFF)
        setIob(base + 5, (counter ushr 8) and 0xFF)
    }

    private fun itcConsider(vec: Int, lvl: Int) {
        s.wakeReq = true
        if (lvl > s.pendingLevel || s.pendingIrq == 0) {
            s.pendingIrq = vec
            s.pendingLevel = lvl
        }
    }

    fun itcScan() {
        s.pendingIrq = 0
        s.pendingLevel = 0
        s.wakeReq = false

        if (s.dev.isMix) {
            mixIrqs()
            return
        }

        // Port interrupts 0-3 -> vectors 16-19
        val portAct = iob(0x300270) and iob(0x300280) and 0x0F
        if (portAct != 0) {
            for (p in 0 until 4) {
                if ((portAct and (1 shl p)) == 0) continue
                val lr = iob(0x300260 + (p ushr 1))
                val lvl = if ((p and 1) != 0) (lr ushr 4) and 7 else lr and 7
                itcConsider(16 + p, lvl)
            }
        }

        // 6x T16 compare B / compare A
        for (x in 0 until 6) {
            val half = x ushr 1
            val act = iob(0x300272 + half) and iob(0x300282 + half)
            if (act == 0) continue
            val odd = (x and 1) != 0
            val bBit = if (odd) 6 else 2
            val aBit = if (odd) 7 else 3
            val lvlReg = iob(0x300266 + half)
            val lvl = if (odd) (lvlReg ushr 4) and 7 else lvlReg and 7
            if ((act and (1 shl bBit)) != 0) itcConsider(VEC_B[x], lvl)
            if ((act and (1 shl aBit)) != 0) itcConsider(VEC_B[x] + 1, lvl)
        }

        val r77 = iob(0x300277) and iob(0x300287)
        if (r77 != 0) {
            // RTC: bit 2 -> vector 65
            if ((r77 and 4) != 0) {
                val lvl = (iob(0x30026A) ushr 4) and 7
                itcConsider(65, if (lvl != 0) lvl else 1)
            }
            // A/D converter: bit 1 -> vector 64
            if ((r77 and 2) != 0) {
                val lvl = iob(0x30026A) and 7
                itcConsider(64, if (lvl != 0) lvl else 1)
            }
            // IR port activity: bit 3 -> vector 68, prio 4
            if ((r77 and 0x08) != 0) itcConsider(68, 4)
        }

        // PN512 field wake: vector 88, prio 4
        if ((iob(0x3002A6) and iob(0x3002A9) and 0x10) != 0) {
            itcConsider(88, 4)
        }

        // IR UART bits 3/4/5 -> vectors 60/61/62, prio 4
        val irAct = iob(0x300276) and iob(0x300286)
        if ((irAct and 0x38) != 0) {
            for (b in 3..5) {
                if ((irAct and (1 shl b)) != 0) itcConsider(57 + b, 4)
            }
        }
    }

    fun nfcFieldEdge() {
        setIob(0x3002A9, iob(0x3002A9) or 0x10)
        itcScan()
    }

    // ---- Tamagotchi M!x (S1C33L27) Peripherals (upgraded to TamaCube inc/l27.h) ----

    // Hardware 2-byte UART RX buffer + quick-refill (exact match to TamaCube l27.h:52-200)
    private val mixRxBuf = IntArray(2)
    private var mixRxN = 0
    private var mixRxErr = 0

    private fun mixIrEnabled(): Boolean = (iob(0x300E14) and 1) != 0

    private fun mixUartRefill() {
        while (mixRxN < 2 && s.link.rxPending()) {
            val b = s.link.rxByte()
            if (b < 0) break
            mixRxBuf[mixRxN++] = b
        }
    }

    private fun mixUartIrq(): Boolean {
        val ctl = iob(0x300E14)
        if ((ctl and 1) == 0) return false
        if ((ctl and 0x10) != 0) return true // TIEN: transmit buffer is always ready
        val threshold = if ((ctl and 2) != 0) 2 else 1
        if ((ctl and 0x20) != 0 && mixRxN >= threshold) return true // RIEN + RBFI
        if ((ctl and 0x40) != 0 && mixRxErr != 0) return true // REIEN
        return false
    }

    private fun mixIrqs() {
        if ((iob(0x30034A) and iob(0x300348) and 7) != 0) itcConsider(16, iob(0x300210) and 7)
        if ((iob(0x30116C) and iob(0x30116A) and 2) != 0) itcConsider(26, iob(0x30021A) and 7)
        if ((iob(0x30117C) and iob(0x30117A) and 2) != 0) itcConsider(27, iob(0x30021B) and 7)
        if (mixUartIrq()) {
            itcConsider(34, iob(0x300222) and 7)
        }
        for (i in 0 until 6) {
            val a = 0x301100 + 16 * i
            if ((iob(a + 8) and iob(a + 9) and 1) != 0) {
                itcConsider(30 + (i and 1), iob(0x30021E + (i and 1)) and 7)
            }
        }
        if ((iob(0x301304) and 2) != 0 && s.mixAdcLeft == 0) itcConsider(32, iob(0x300220) and 7)
        if ((iob(0x301900) and iob(0x301904) and 1) != 0) itcConsider(33, iob(0x300221) and 7)
    }

    private fun mixRead(a: Int): Int {
        if (a == 0x300E10) {
            return (mixRxErr or (if (mixRxN >= 2) 0x08 else 0) or (if (mixRxN > 0) 0x02 else 0) or 0x01) and 0xFF
        }
        if (a == 0x300E12) {
            if (mixRxN == 0) return 0
            val v = mixRxBuf[0]
            mixRxBuf[0] = mixRxBuf[1]
            mixRxN--
            if (mixIrEnabled()) mixUartRefill()
            itcScan()
            return v and 0xFF
        }
        if (a == 0x300306) return (iob(a) or 8) and 0xFF
        if (a == 0x300302) return ((iob(a) and 0x1C.inv()) or (((s.btnMask.inv()) and 7) shl 2)) and 0xFF
        if (a == 0x301300) return s.mixBatAdc and 0xFF
        if (a == 0x301301) return (s.mixBatAdc ushr 8) and 0xFF
        if (a in 0x300A00..0x300A0A) return iob(0x301900 + 4 * (a - 0x300A00))
        return iob(a)
    }

    private fun mixWrite(aIn: Int, vIn: Int) {
        var a = aIn
        var v = vIn and 0xFF
        if (a in 0x300A00..0x300A0A) {
            a = 0x301900 + 4 * (a - 0x300A00)
        }
        if (a == 0x300E10) {
            mixRxErr = mixRxErr and (v and 0x70).inv()
            itcScan()
            return
        }
        if (a == 0x300E11) {
            val peer = s.linkPeer
            val extIr = externalIrBridge?.takeIf { it.isIrHardwareConnected() }
            if (peer != null || extIr != null) {
                s.link.bytesTx++
                val arr = byteArrayOf(v.toByte())
                peer?.receiveIrBytes(arr)
                extIr?.onEmulatedIrUartTx(arr, 115_200)
            }
            itcScan()
            return
        }
        if (a == 0x300E14) {
            val wasOn = (iob(0x300E14) and 1) != 0
            setIob(a, v)
            if ((v and 1) == 0) {
                mixRxN = 0
                mixRxErr = 0
            } else if (!wasOn) {
                // Drop stale bytes from an earlier link when opening the IR port (TamaCube mix_ir_drop)
                while (s.link.rxPending()) s.link.rxByte()
                mixRxN = 0
                mixRxErr = 0
            }
            itcScan()
            return
        }
        if (a == 0x301170) {
            if ((v and 1) == 0 || (v and 2) != 0) {
                s.mixIrTimerAcc = 0
                s.mixTxLeft = 0
            }
            v = v and 2.inv()
        }
        if (a == 0x30117C || a == 0x30034A || a == 0x30116C || a == 0x301900 ||
            (a in 0x301100..0x30115F && (a and 15) == 8)
        ) {
            setIob(a, iob(a) and v.inv())
            itcScan()
            return
        }
        if (a in 0x301100..0x30115F && (a and 15) == 6 && (v and 2) != 0) {
            s.mixT8Acc[(a - 0x301100) / 16] = 0
            v = v and 2.inv()
        }
        if (a == 0x301160 && (v and 2) != 0) s.mixSoundAcc = 0
        if (a == 0x301190) v = v and 2.inv()
        if (a == 0x301304) {
            s.mixAdcLeft = if ((v and 2) != 0) 2048 else 0
        }
        setIob(a, v)
        if (a == 0x301304 || a == 0x300348 || a == 0x301904) itcScan()
        if (a in 0x301180..0x30118F) mixToneUpdate()
    }

    private fun mixPeriod(i: Int): Long {
        if (i == 7) {
            if ((iob(0x301170) and 1) == 0) return 0L
            val reload = 1L + (iob(0x301178) or (iob(0x301179) shl 8)).toLong()
            return reload shl (iob(0x301171) and 15)
        }
        if (i == 6) {
            if ((iob(0x301160) and 1) == 0) return 0L
            val reload = 1L + (iob(0x301168) or (iob(0x301169) shl 8)).toLong()
            return reload shl (iob(0x301161) and 15)
        }
        val a = 0x301100 + 16 * i
        if ((iob(a + 6) and 1) == 0) return 0L
        return (1L + iob(a + 2).toLong()) shl (iob(a) and 15)
    }

    fun mixToneHz(): Float {
        if ((iob(0x301180) and 1) == 0) return 0f
        val ca = iob(0x301186) or (iob(0x301187) shl 8)
        val cb = iob(0x301188) or (iob(0x301189) shl 8)
        if (ca == 0 || ca >= cb) return 0f
        val div = 1L shl (iob(0x301181) and 15)
        val hz = (s.activeMclkHz() / div.toDouble() / (1 + cb).toDouble()).toFloat()
        return if (hz in 20f..12000f) hz else 0f
    }

    private fun mixToneUpdate() {
        val freq = mixToneHz()
        val on = if (freq > 0f) 1 else 0
        if (on == s.toneOn && (on == 0 || freq == s.toneFreq)) return
        s.toneOn = on
        s.toneFreq = freq
        val idx = s.toneEvW and (S1C33Consts.TONE_EV_N - 1)
        s.toneEvCyc[idx] = s.cycles
        s.toneEvFreq[idx] = freq
        s.toneEvOn[idx] = on.toByte()
        s.toneEvW++
    }

    private fun mixTick(cycles: Int) {
        if (mixIrEnabled()) {
            if (mixRxN < 2 && s.link.rxPending()) {
                mixUartRefill()
            }
        } else if (s.link.rxPending()) {
            // Receiver off: discard stray bytes cleanly like TamaCube l27.h:340
            while (s.link.rxPending()) s.link.rxByte()
        }
        if (s.mixAdcLeft > 0) {
            s.mixAdcLeft = if (cycles >= s.mixAdcLeft) 0 else s.mixAdcLeft - cycles
        }
        val cycL = cycles.toLong()
        for (i in 0..7) {
            val period = mixPeriod(i)
            if (period <= 0L) continue
            val accOld = when (i) {
                7 -> s.mixIrTimerAcc.toLong() and 0xFFFFFFFFL
                6 -> s.mixSoundAcc.toLong() and 0xFFFFFFFFL
                else -> s.mixT8Acc[i].toLong() and 0xFFFFFFFFL
            }
            var n = accOld + cycL
            if (n >= period) {
                when (i) {
                    7 -> setIob(0x30117C, iob(0x30117C) or 2)
                    6 -> setIob(0x30116C, iob(0x30116C) or 2)
                    else -> setIob(0x301108 + i * 16, iob(0x301108 + i * 16) or 1)
                }
                n %= period
            }
            when (i) {
                7 -> s.mixIrTimerAcc = n.toInt()
                6 -> s.mixSoundAcc = n.toInt()
                else -> s.mixT8Acc[i] = n.toInt()
            }
        }
        mixToneUpdate()
        itcScan()
    }

    // ---- Hardware BCD RTC (+C, iD, iD L, P's, 4U/4U+, M!x) ----

    private var hasPendingClockSync: Boolean = false
    private var pendYear: Int = 2026
    private var pendMonth: Int = 1
    private var pendDay: Int = 1
    private var pendDow: Int = 0
    private var pendHour24: Int = 0
    private var pendMinute: Int = 0
    private var pendSecond: Int = 0
    private var pendWallMs: Long = 0L

    private fun fromBcd(v: Int): Int = ((v ushr 4) and 0x0F) * 10 + (v and 0x0F)

    private fun isRtcStoppedOrHeld(): Boolean =
        ((iob(0x301908) and 2) != 0) || ((iob(0x30190C) and 1) != 0)

    private fun writeRtcRegisters(
        year: Int,
        month: Int,
        day: Int,
        dow: Int,
        hour24: Int,
        minute: Int,
        second: Int,
        fireIrqOnChange: Boolean
    ) {
        if (0x301928 < ioBase || (0x301928 - ioBase) >= s.ioram.size) return
        val secBcd = toBcd(((second % 60) + 60) % 60)
        val minBcd = toBcd(((minute % 60) + 60) % 60)
        val hr24 = ((hour24 % 24) + 24) % 24
        val ctl0 = iob(0x301908)
        // Ensure 24-hour mode bit (bit 4) is set when RTC control was still uninitialized at boot
        if (ctl0 == 0) {
            setIob(0x301908, 0x10)
        }
        val hrBcd = toBcd(hr24)
        val dayBcd = toBcd(day.coerceIn(1, 31))
        val monBcd = toBcd(month.coerceIn(1, 12))
        val yrBcd = toBcd(((year % 100) + 100) % 100)
        val dowVal = ((dow % 7) + 7) % 7

        val dateOrMinChanged = iob(0x30191C) != dayBcd ||
            iob(0x301920) != monBcd ||
            iob(0x301924) != yrBcd ||
            iob(0x301918) != hrBcd ||
            iob(0x301914) != minBcd

        setIob(0x301910, secBcd)
        setIob(0x301914, minBcd)
        setIob(0x301918, hrBcd)
        setIob(0x30191C, dayBcd)
        setIob(0x301920, monBcd)
        setIob(0x301924, yrBcd)
        setIob(0x301928, dowVal)
        s.rtcSecFrac = 0.0
        s.rtcIrqFrac = 0.0

        // Notify running S1C33 firmware via RTC IRQ so date/calendar RAM caches refresh immediately
        if (fireIrqOnChange && dateOrMinChanged && s.cycles > 0L && (iob(0x301904) and 1) != 0) {
            setIob(0x301900, iob(0x301900) or 1)
            if (!s.dev.isMix) {
                setIob(0x300287, iob(0x300287) or 4)
            }
            itcScan()
        }
    }

    fun syncClock(year: Int, month: Int, day: Int, dow: Int, hour24: Int, minute: Int, second: Int) {
        if (0x301928 < ioBase || (0x301928 - ioBase) >= s.ioram.size) return
        pendYear = year
        pendMonth = month.coerceIn(1, 12)
        pendDay = day.coerceIn(1, 31)
        pendDow = ((dow % 7) + 7) % 7
        pendHour24 = ((hour24 % 24) + 24) % 24
        pendMinute = ((minute % 60) + 60) % 60
        pendSecond = ((second % 60) + 60) % 60
        pendWallMs = System.currentTimeMillis()

        // Match TamaCube applyBoardTime(): write all 7 BCD RTC registers unconditionally
        // (including when the ROM is on a cold-boot or clock-setup screen with STOP/HOLD set)
        // so both time AND calendar date immediately match the Android host clock.
        writeRtcRegisters(pendYear, pendMonth, pendDay, pendDow, pendHour24, pendMinute, pendSecond, fireIrqOnChange = true)
        // During early boot (< ~1 s), also keep deferred catch-up armed in case ROM boot init overwrites 0x301910..0x301928
        hasPendingClockSync = (s.cycles < 20_000_000L)
    }

    /**
     * TamaCube `calendarOffBoardTime()` equivalent: checks whether the S1C33 hardware calendar
     * date (year/month/day) mismatches Android's date OR time drifted > 90 s.
     * Matches TamaCube by not gating on STOP/HOLD so boot/Load/clock-set resets to 2008-01-01
     * or stale save dates are corrected immediately.
     */
    fun needsCalendarResync(year: Int, month: Int, day: Int, hour24: Int, minute: Int, second: Int): Boolean {
        if (0x301928 < ioBase || (0x301928 - ioBase) >= s.ioram.size) return false
        val gSec = fromBcd(iob(0x301910))
        val gMin = fromBcd(iob(0x301914))
        val gHr = fromBcd(iob(0x301918) and 0x3F)
        val gDay = fromBcd(iob(0x30191C))
        val gMon = fromBcd(iob(0x301920))
        val gYr = fromBcd(iob(0x301924))
        if (gMon !in 1..12 || gDay !in 1..31 || gHr !in 0..23 || gMin !in 0..59 || gSec !in 0..59) return true
        if (gMon != month.coerceIn(1, 12) || gDay != day.coerceIn(1, 31) || gYr != (((year % 100) + 100) % 100)) {
            return true
        }
        val hostTod = hour24 * 3600 + minute * 60 + second
        val gameTod = gHr * 3600 + gMin * 60 + gSec
        return kotlin.math.abs(hostTod - gameTod) > 90
    }

    private fun tryFlushPendingClockSync() {
        if (!hasPendingClockSync) return
        if (s.cycles < 20_000_000L || isRtcStoppedOrHeld()) return
        val elapsedSec = ((System.currentTimeMillis() - pendWallMs).coerceAtLeast(0L) / 1000L).toInt()
        val total = pendHour24 * 3600 + pendMinute * 60 + pendSecond + elapsedSec
        val hr = (total / 3600) % 24
        val mn = (total / 60) % 60
        val sc = total % 60
        writeRtcRegisters(pendYear, pendMonth, pendDay, pendDow, hr, mn, sc, fireIrqOnChange = true)
        hasPendingClockSync = false
    }

    private fun bcdInc(vIn: Int, wrapAfter: Int): Int {
        var v = (vIn + 1) and 0xFF
        if ((v and 0xF) > 9) v = ((v and 0xF0) + 0x10) and 0xFF
        return if (v > wrapAfter) 0xFF else v
    }

    /** Returns rollover depth: 0 = second, 1 = minute, 2 = hour, 3 = day/month/year. */
    private fun rtcCountSecond(): Int {
        s.rtcSecondsCounted++
        var v = bcdInc(iob(0x301910), 0x59)
        setIob(0x301910, if (v == 0xFF) 0 else v)
        if (v != 0xFF) return 0

        v = bcdInc(iob(0x301914), 0x59)
        setIob(0x301914, if (v == 0xFF) 0 else v)
        if (v != 0xFF) return 1

        v = bcdInc(iob(0x301918) and 0x3F, 0x23)
        setIob(0x301918, if (v == 0xFF) 0 else v)
        if (v != 0xFF) return 2

        setIob(0x301928, (iob(0x301928) + 1) % 7)
        val mon = iob(0x301920)
        val mi = ((mon ushr 4) and 1) * 10 + (mon and 0xF)
        var dim = if (mi in 1..12) MONTH_DAYS[mi] else 0x31
        val yrVal = fromBcd(iob(0x301924))
        if (mi == 2 && (yrVal % 4 == 0)) dim = 0x29

        v = bcdInc(iob(0x30191C), dim)
        setIob(0x30191C, if (v == 0xFF) 1 else v)
        if (v != 0xFF) return 3

        v = bcdInc(iob(0x301920), 0x12)
        setIob(0x301920, if (v == 0xFF) 1 else v)
        if (v != 0xFF) return 3

        v = bcdInc(iob(0x301924), 0x99)
        setIob(0x301924, if (v == 0xFF) 0 else v)
        return 3
    }

    private fun rtcTick(cycles: Int) {
        val hz = s.activeMclkHz()
        var secs = cycles.toDouble() / hz
        s.emuSecs += secs
        s.emuTimeUs += secs * 1e6
        if (s.rtcMult > 1) secs *= s.rtcMult.toDouble()
        if (hasPendingClockSync) {
            tryFlushPendingClockSync()
        }
        val sel = (iob(0x301904) ushr 2) and 3
        var maxCarry = -1
        if (!isRtcStoppedOrHeld()) {
            s.rtcSecFrac += secs
            while (s.rtcSecFrac >= 1.0) {
                s.rtcSecFrac -= 1.0
                val c = rtcCountSecond()
                if (c > maxCarry) maxCarry = c
            }
        }
        // Align 1 s / 1 min / 1 h cyclic interrupts directly to calendar rollovers (matching TamaNest tc_periph.c)
        // so S1C33 firmware checking the date on hourly/minute interrupts always sees exact rollover boundaries!
        val fireIrq = if (sel == 0 || isRtcStoppedOrHeld()) {
            val p = RTC_IRQ_PERIOD[sel]
            s.rtcIrqFrac += secs
            if (s.rtcIrqFrac >= p) {
                s.rtcIrqFrac -= p
                if (s.rtcIrqFrac >= p) s.rtcIrqFrac = 0.0
                true
            } else {
                false
            }
        } else {
            s.rtcIrqFrac = 0.0
            maxCarry >= (sel - 1)
        }
        if (fireIrq) {
            setIob(0x301900, iob(0x301900) or 1)
            if ((iob(0x301904) and 1) != 0 && !s.dev.isMix) {
                setIob(0x300287, iob(0x300287) or 4)
            }
        }
    }

    // ---- GPIO-IR Envelope Modem (Clock-Normalized Microsecond Timeline: +C 20.0 MHz <-> iD 18.432 MHz) ----

    private fun irgUs2Cyc(us: Double): Long {
        val mclk = s.activeMclkHz()
        return kotlin.math.round(us * mclk / 1e6).toLong()
    }

    private fun emitGpioIrMarkUs(startUs: Double, endUs: Double) {
        val markUsRaw = (endUs - startUs).coerceAtLeast(0.0)
        val hasPrev = s.irgTxPrevEndUs >= 0.0
        val markUs = kotlin.math.round(markUsRaw).toLong().coerceIn(0L, 65535L).toInt()
        val gapUs = if (hasPrev) {
            val gapUsRaw = (startUs - s.irgTxPrevEndUs).coerceAtLeast(0.0)
            kotlin.math.round(gapUsRaw).toLong().coerceIn(0L, 65535L).toInt()
        } else {
            65535
        }
        s.irgTxPrevEndUs = endUs
        s.irgTxPrevEnd = s.cycles
        s.irgTxEvents++
        s.irActiveAt = s.emuSecs
        val peer = s.linkPeer
        if (peer != null) {
            s.link.txByteUs = markUs
            val pkt = byteArrayOf(
                gapUs.toByte(),
                (gapUs ushr 8).toByte(),
                markUs.toByte(),
                (markUs ushr 8).toByte()
            )
            s.link.bytesTx += 4L
            peer.receiveGpioIrBytes(pkt)
        }
        if (s.dev.irGpio) {
            externalIrBridge?.onEmulatedIrEnvelopeTx(gapUs, markUs, 38_000)
        }
    }

    private fun irgTick() {
        val tUs = nowUs()
        if (s.irgTxBurst != 0 && (tUs - s.irgTxLastEdgeUs) > IRG_CLOSE_US) {
            val startUs = s.irgTxStartUs
            val endUs = s.irgTxLastEdgeUs
            s.irgTxBurst = 0
            emitGpioIrMarkUs(startUs, endUs)
        }

        while (s.irgRxHave == 0 && s.link.irgRxPending()) {
            val b = s.link.irgRxByte()
            if (b < 0) break
            s.irgEvt[s.irgEvtN++] = b.toByte()
            if (s.irgEvtN == 4) {
                s.irgEvtN = 0
                s.irgRxGapUs = (s.irgEvt[0].toInt() and 0xFF) or ((s.irgEvt[1].toInt() and 0xFF) shl 8)
                s.irgRxMarkUs = (s.irgEvt[2].toInt() and 0xFF) or ((s.irgEvt[3].toInt() and 0xFF) shl 8)
                s.irgRxHave = 1
                // Reconstruct exact inter-pulse spacing in real-time microseconds across clock domains:
                // - New burst (gapUs == 65535 or stale vEnd > 40ms behind): anchor cleanly to tUs
                // - Intra-burst pulse (gapUs < 20ms, e.g. +C over Bluetooth RFCOMM): preserve exact
                //   relative pulse-to-pulse cadence from irgVEndUs even if Bluetooth added latency!
                val startUs = if (s.irgVEndUs < 0.0 || s.irgRxGapUs >= 65535 || (tUs - s.irgVEndUs) > 40_000.0) {
                    tUs
                } else {
                    val scheduled = s.irgVEndUs + s.irgRxGapUs.toDouble()
                    if (scheduled >= tUs) scheduled else tUs
                }
                s.irgRxStartUs = startUs
                s.irgRxUntilUs = startUs + s.irgRxMarkUs.toDouble() + IRG_DEMOD_STRETCH_US
                s.irgRxStart = s.cycles + irgUs2Cyc((startUs - tUs).coerceAtLeast(0.0))
                s.irgRxUntil = s.irgRxStart + irgUs2Cyc(s.irgRxMarkUs.toDouble() + IRG_DEMOD_STRETCH_US)
            }
        }

        if (s.irgRxHave != 0) {
            if (s.irgRxMarking == 0 && tUs >= s.irgRxStartUs) {
                s.irgRxMarking = 1
                s.irActiveAt = s.emuSecs
                s.irgRxEvents++
                // Wake iD / iD L STAND BY IR light-detect interrupt (vector 68) on incoming +C marks
                if (s.dev.supportsGpioIr && !s.dev.irGpio) {
                    setIob(0x300287, iob(0x300287) or 0x08)
                }
            }
            if (s.irgRxMarking != 0 && tUs >= s.irgRxUntilUs) {
                s.irgRxMarking = 0
                s.irgVEndUs = s.irgRxStartUs + s.irgRxMarkUs.toDouble()
                s.irgVEnd = s.irgRxStart + irgUs2Cyc(s.irgRxMarkUs.toDouble())
                s.irgRxHave = 0
            }
        }
    }

    // ---- Master Peripheral Tick ----

    private var tn4uAdcDue: Long = 0L

    fun tick(cycles: Int) {
        if (cycles <= 0) return
        inTick = true
        try {
            rtcTick(cycles)
            if (s.dev.isMix) {
                mixTick(cycles)
                return
            }
            if (tn4uAdcDue != 0L && s.cycles >= tn4uAdcDue) {
                tn4uAdcDue = 0L
                setIob(0x300540, 0x50); setIob(0x300541, 0x03)
                setIob(0x300548, 0x50); setIob(0x300549, 0x03)
                setIob(0x300287, iob(0x300287) or 2)
            }
            if (s.irTxReadyAt != 0L && s.cycles >= s.irTxReadyAt) {
                s.irTxReadyAt = 0L
                irTxDoneRaise()
            }
            if (s.dev.nfcPn512) {
                nfcPump()
                s.pn512.caTick()
            }
            if (s.dev.irGpio) {
                irgTick()
            } else if (!s.dev.nfcPn512) {
                irRxPoll()
                if (s.dev.supportsGpioIr) {
                    irgTick()
                }
            }

            val cycL = cycles.toLong() and 0xFFFFFFFFL
            for (x in 0 until 6) {
                val ctl = iob(0x300780 + x * 8 + 6)
                if ((ctl and 1) == 0) continue
                val ck = iob(0x3007E0 + x * 2)
                if ((ck and 8) == 0) continue
                val acc = s.t16Accum[x] + cycL
                val div = PRESC_DIV[ck and 7].toLong()
                val clocks = acc / div
                s.t16Accum[x] = acc - clocks * div
                if (clocks > 0L) {
                    t16Run(x, if (clocks > 65536L) 65536 else clocks.toInt())
                }
            }
            itcScan()
        } finally {
            inTick = false
        }
    }
}
