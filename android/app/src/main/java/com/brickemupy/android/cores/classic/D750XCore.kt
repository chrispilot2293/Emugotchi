package com.brickemupy.android.cores.classic

import com.brickemupy.android.cores.KotlinClassicCore
import org.json.JSONObject

/**
 * 100% pure-Kotlin (ART) opcode-accurate NEC uPD750x (D750X) 4-bit core
 * with PinTogglingSound synthesis (Epoch Monster Panic, etc.).
 */
class D750XCore internal constructor(
    private val rom: ByteArray,
    override val clockHz: Long,
    private val soundPort: Int,
    private val soundMask0: Int,
    private val soundMask1: Int,
    private val directInputs: Map<String, DirectButtonBinding>,
    matrixInputs: Map<String, MatrixButtonBinding>,
    private val directConnection: DirectConnectionBinding?
) : KotlinClassicCore {

    internal data class DirectConnectionBinding(
        val inputPort: Int,
        val inputMask: Int,
        val outputPort: Int,
        val outputMask: Int
    )

    override val isClockSyncSupported: Boolean = false

    private val romSize = rom.size
    private val romPowerOfTwoMask = if (romSize > 0 && (romSize and (romSize - 1)) == 0) romSize - 1 else 0
    // Matches Python ROM.get_mask(): (1 << rom_size.bit_length()) - 1
    private val romMask = if (romSize > 0) {
        (1 shl (32 - Integer.numberOfLeadingZeros(romSize))) - 1
    } else {
        0
    }

    // Memory (4-bit nibbles stored as 0..15)
    private val ram = ByteArray(RAM_SIZE)
    private val ports = IntArray(PORT_COUNT)

    // CPU registers
    private var a = 0
    private var hl = 0
    private var de = 0
    private var sp = 0
    private var pc = 0

    // Flags & control
    private var cf = 0
    private var sk = 0
    private var halt = 0
    private var stop = 0

    private var ier = 0
    private var rqf = 0
    private var ime = 0

    // Peripherals / Timer / SIO
    private var sio = 0
    private var siocr = 0
    private var tcr = 0
    private var tmr = 0xFF

    private val crystalClockDiv = clockHz.toDouble() / SUB_CLOCK.toDouble()
    private val counterDiv = doubleArrayOf(
        256.0,
        64.0 * crystalClockDiv,
        crystalClockDiv,
        crystalClockDiv
    )
    private var timerCounter = 0.0

    // Sound (PinTogglingSound)
    private val audioQueue = ClassicAudioQueue(clockHz, initialCapacity = 512)

    // Execution counters
    private var instrCounter = 0L
    private var totalCycles = 0.0
    private var cycleCarry = 0.0

    // Matrix input
    private val matrixInput = MatrixInputController(matrixInputs, PORT_COUNT) { port, mask, level ->
        pinHandler(port, mask, level)
    }

    init {
        internalReset()
    }

    private fun readRom(addr: Int): Int {
        if (romSize <= 0) return 0
        return if (romPowerOfTwoMask != 0) {
            rom[addr and romPowerOfTwoMask].toInt() and 0xFF
        } else {
            var idx = addr % romSize
            if (idx < 0) idx += romSize
            rom[idx].toInt() and 0xFF
        }
    }

    private fun readRam(addr: Int): Int = ram[addr and 0xFF].toInt() and 0xF

    private fun writeRam(addr: Int, value: Int) {
        ram[addr and 0xFF] = (value and 0xF).toByte()
    }

    private fun internalReset() {
        a = 0
        hl = 0
        de = 0
        sp = 0
        pc = 0

        cf = 0
        sk = 0
        halt = 0
        stop = 0

        ier = 0
        rqf = 0
        ime = 0

        ports.fill(0)
        sio = 0
        siocr = 0
        tcr = 0
        tmr = 0xFF
        timerCounter = 0.0

        ram.fill(0)
    }

    override fun reset() {
        internalReset()
        instrCounter = 0L
        cycleCarry = 0.0
        matrixInput.clearPressed()
        audioQueue.clear()
    }

    // --- Sound (PinTogglingSound) ---

    private fun soundToggle(halfWave1: Boolean, halfWave2: Boolean) {
        if (halfWave1 != halfWave2) {
            val amp = (if (halfWave1) 1.0 else 0.0) + (if (halfWave2) -1.0 else 0.0)
            audioQueue.emitTone(SOUND_CHANNEL, 0.0, amp, totalCycles)
        } else {
            audioQueue.emitStop(SOUND_CHANNEL, totalCycles)
        }
    }

    private fun notifyPortOutput(port: Int) {
        val value = ports[port]
        if (port == soundPort) {
            soundToggle((value and soundMask0) != 0, (value and soundMask1) != 0)
        }
        if (matrixInput.hasBindings()) {
            matrixInput.onPortChanged(port, value)
        }
        val dc = directConnection
        if (dc != null && port == dc.outputPort) {
            pinHandler(dc.inputPort, dc.inputMask, if ((value and dc.outputMask) != 0) 1 else 0)
        }
    }

    // --- Inputs ---

    private fun pinHandler(port: Int, mask: Int, level: Int) {
        if (port !in 0 until PORT_COUNT) return
        val m = mask and 0xF
        ports[port] = ports[port] and m.inv()
        if (level > 0) {
            ports[port] = (ports[port] or m) and 0xF
        }
    }

    override fun setButton(buttonName: String, pressed: Boolean) {
        val direct = directInputs[buttonName]
        if (direct != null) {
            pinHandler(direct.port, direct.mask, if (pressed) direct.level else -1)
        }
        matrixInput.setButton(buttonName, pressed)
    }

    // --- Execution ---

    private fun opcodeByteCount(data: Int): Int {
        return if ((data in 0x20..0x27) || (data in 0x30..0x3F) || (data in 0x4C..0x4F)) 2 else 1
    }

    private fun skipNext(): Int {
        val op = readRom(pc)
        val byteCount = opcodeByteCount(op)
        pc = (pc + byteCount) and romMask
        sk = 3
        return byteCount * 2
    }

    private fun interrupt(addr: Int) {
        ime = 0
        writeRam((sp - 1) and 0xFF, (pc ushr 4) and 0xF)
        writeRam((sp - 2) and 0xFF, pc and 0xF)
        writeRam((sp - 3) and 0xFF, ((sk shl 2) or cf) and 0xF)
        sp = (sp - 4) and 0xFF
        writeRam(sp, (pc ushr 8) and 0xF)
        pc = addr
    }

    override fun stepCycles(cycles: Long) {
        if (cycles <= 0L) return
        var remaining = cycles.toDouble() - cycleCarry

        while (remaining > 0.0) {
            var execCycles = 1
            if (halt == 0 && stop == 0) {
                val data = readRom(pc)
                pc = (pc + 1) and romMask
                val opcode = if (opcodeByteCount(data) == 2) {
                    val lo = readRom(pc)
                    pc = (pc + 1) and romMask
                    (data shl 8) or lo
                } else {
                    data
                }

                execCycles = executeOpcode(data, opcode)
                instrCounter++

                if (ime != 0) {
                    if ((ier and rqf and M_INT_T) != 0) {
                        rqf = rqf and M_INT_T.inv()
                        interrupt(0x10)
                    }
                }
            }

            totalCycles += execCycles.toDouble()

            if (stop == 0 || ports[P_CLOCK_MODE] > 0) {
                timerCounter -= execCycles.toDouble()
                while (timerCounter <= 0.0) {
                    timerCounter += counterDiv[ports[P_CLOCK_MODE] and 0x3]
                    tcr = (tcr + 1) and 0xFF
                    if (tcr == tmr) {
                        tcr = 0
                        rqf = rqf or M_INT_T
                        stop = 0
                        halt = 0
                    }
                }
            }

            remaining -= execCycles.toDouble()
        }

        cycleCarry = -remaining
    }

    private fun executeOpcode(data: Int, opcode: Int): Int {
        return when (data) {
            in 0x00..0x0F -> { // AISC data
                val res = a + opcode
                a = res and 0xF
                if (res > 15) {
                    val prev = readRom(pc - 2)
                    if (prev != 0x7C || cf != 0) {
                        return MCLOCK_DIV1 + skipNext()
                    }
                }
                MCLOCK_DIV1
            }
            in 0x10..0x1F -> { // LAI data
                a = opcode and 0xF
                var cycles = MCLOCK_DIV1
                while ((readRom(pc) ushr 4) == 0x1) {
                    pc = (pc + 1) and romMask
                    cycles += MCLOCK_DIV1
                }
                cycles
            }
            in 0x20..0x27 -> { // JMP addr
                pc = opcode and 0xFFF
                MCLOCK_DIV2
            }
            in 0x30..0x37 -> { // CALL addr
                writeRam((sp - 1) and 0xFF, (pc ushr 4) and 0xF)
                writeRam((sp - 2) and 0xFF, pc and 0xF)
                writeRam((sp - 3) and 0xFF, ((sk shl 2) or cf) and 0xF)
                sp = (sp - 4) and 0xFF
                writeRam(sp, (pc ushr 8) and 0xF)
                pc = opcode and 0x7FF
                MCLOCK_DIV2
            }
            0x38 -> { // LADR addr
                a = readRam(opcode and 0x7F)
                MCLOCK_DIV2
            }
            0x39 -> { // XADR
                val addr = opcode and 0x7F
                val newA = readRam(addr)
                writeRam(addr, a)
                a = newA
                MCLOCK_DIV2
            }
            0x3A -> { // XHDR
                val addr = opcode and 0x7F
                val newH = readRam(addr)
                writeRam(addr, hl ushr 4)
                hl = (newH shl 4) or (hl and 0x0F)
                MCLOCK_DIV2
            }
            0x3B -> { // XLDR
                val addr = opcode and 0x7F
                val newL = readRam(addr)
                writeRam(addr, hl and 0xF)
                hl = (hl and 0xF0) or newL
                MCLOCK_DIV2
            }
            0x3C -> { // DDRS addr
                val addr = opcode and 0x7F
                val res = (readRam(addr) - 1) and 0xF
                writeRam(addr, res)
                if (res == 0xF) MCLOCK_DIV2 + skipNext() else MCLOCK_DIV2
            }
            0x3D -> { // IDRS addr
                val addr = opcode and 0x7F
                val res = (readRam(addr) + 1) and 0xF
                writeRam(addr, res)
                if (res == 0) MCLOCK_DIV2 + skipNext() else MCLOCK_DIV2
            }
            0x3E -> executePrefix3E(opcode)
            0x3F -> executePrefix3F(opcode)
            0x40 -> { // LAM DL
                a = readRam((de and 0xF0) or (hl and 0x0F))
                MCLOCK_DIV1
            }
            0x41 -> { // LAM DE
                a = readRam(de)
                MCLOCK_DIV1
            }
            0x43 -> { // RTPSW
                pc = readRam(sp) shl 8
                val psw = readRam((sp + 1) and 0xFF)
                cf = psw and 0x1
                sk = psw ushr 2
                pc = pc or readRam((sp + 2) and 0xFF)
                pc = pc or (readRam((sp + 3) and 0xFF) shl 4)
                sp = (sp + 4) and 0xFF
                MCLOCK_DIV2
            }
            0x44 -> { // XAM DL
                val dl = (de and 0xF0) or (hl and 0x0F)
                val v = readRam(dl)
                writeRam(dl, a)
                a = v
                MCLOCK_DIV1
            }
            0x45 -> { // XAM DE
                val v = readRam(de)
                writeRam(de, a)
                a = v
                MCLOCK_DIV1
            }
            0x48 -> { // DES
                de = (de and 0xF0) or ((de - 1) and 0x0F)
                if ((de and 0x0F) == 0xF) MCLOCK_DIV1 + skipNext() else MCLOCK_DIV1
            }
            0x49 -> { // IES
                de = (de and 0xF0) or ((de + 1) and 0x0F)
                if ((de and 0x0F) == 0) MCLOCK_DIV1 + skipNext() else MCLOCK_DIV1
            }
            0x4A -> { // XAD
                val oldD = de ushr 4
                de = (a shl 4) or (de and 0x0F)
                a = oldD
                MCLOCK_DIV1
            }
            0x4B -> { // XAE
                val oldE = de and 0x0F
                de = (de and 0xF0) or a
                a = oldE
                MCLOCK_DIV1
            }
            0x4C -> { // ANP data
                val port = (opcode ushr 4) and 0xF
                ports[port] = ports[port] and (opcode and 0xF)
                notifyPortOutput(port)
                MCLOCK_DIV2
            }
            0x4D -> { // ORP data
                val port = (opcode ushr 4) and 0xF
                ports[port] = (ports[port] or (opcode and 0xF)) and 0xF
                notifyPortOutput(port)
                MCLOCK_DIV2
            }
            0x4E -> { // LHLI data
                hl = opcode and 0xFF
                var cycles = MCLOCK_DIV2
                var next = readRom(pc)
                while (next == 0x4E || (next ushr 4) == 0xC) {
                    cycles += skipNext()
                    next = readRom(pc)
                }
                cycles
            }
            0x4F -> { // LDEI data
                de = opcode and 0xFF
                MCLOCK_DIV2
            }
            0x50 -> { // LAM HL-
                a = readRam(hl)
                hl = (hl and 0xF0) or ((hl - 1) and 0x0F)
                if ((hl and 0x0F) == 0x0F) MCLOCK_DIV1 + skipNext() else MCLOCK_DIV1
            }
            0x51 -> { // LAM HL+
                a = readRam(hl)
                hl = (hl and 0xF0) or ((hl + 1) and 0x0F)
                if ((hl and 0x0F) == 0) MCLOCK_DIV1 + skipNext() else MCLOCK_DIV1
            }
            0x52 -> { // LAM HL
                a = readRam(hl)
                MCLOCK_DIV1
            }
            0x53 -> { // RT
                pc = readRam(sp) shl 8
                pc = pc or readRam((sp + 2) and 0xFF)
                pc = pc or (readRam((sp + 3) and 0xFF) shl 4)
                sp = (sp + 4) and 0xFF
                MCLOCK_DIV1
            }
            0x54 -> { // XAM HL-
                val v = readRam(hl)
                writeRam(hl, a)
                a = v
                hl = (hl and 0xF0) or ((hl - 1) and 0x0F)
                if ((hl and 0x0F) == 0x0F) MCLOCK_DIV1 + skipNext() else MCLOCK_DIV1
            }
            0x55 -> { // XAM HL+
                val v = readRam(hl)
                writeRam(hl, a)
                a = v
                hl = (hl and 0xF0) or ((hl + 1) and 0x0F)
                if ((hl and 0x0F) == 0) MCLOCK_DIV1 + skipNext() else MCLOCK_DIV1
            }
            0x56 -> { // XAM HL
                val v = readRam(hl)
                writeRam(hl, a)
                a = v
                MCLOCK_DIV1
            }
            0x57 -> { // ST
                writeRam(hl, a)
                MCLOCK_DIV1
            }
            0x58 -> { // DLS
                hl = (hl and 0xF0) or ((hl - 1) and 0x0F)
                if ((hl and 0xF) == 0xF) MCLOCK_DIV1 + skipNext() else MCLOCK_DIV1
            }
            0x59 -> { // ILS
                hl = (hl and 0xF0) or ((hl + 1) and 0x0F)
                if ((hl and 0xF) == 0) MCLOCK_DIV1 + skipNext() else MCLOCK_DIV1
            }
            0x5A -> { // SKC
                if (cf != 0) MCLOCK_DIV1 + skipNext() else MCLOCK_DIV1
            }
            0x5B -> { // RTS
                pc = readRam(sp) shl 8
                pc = pc or readRam((sp + 2) and 0xFF)
                pc = pc or (readRam((sp + 3) and 0xFF) shl 4)
                sp = (sp + 4) and 0xFF
                MCLOCK_DIV1 + skipNext()
            }
            0x5E -> { // LAMT
                val tableByte = readRom((pc and 0x7C0) or (cf shl 4) or a)
                a = (tableByte ushr 4) and 0xF
                writeRam(hl, tableByte and 0xF)
                MCLOCK_DIV2
            }
            0x5F -> { // SKAEM
                if (a == readRam(hl)) MCLOCK_DIV1 + skipNext() else MCLOCK_DIV1
            }
            in 0x60..0x63 -> { // SKMBF
                if ((readRam(hl) and (1 shl (opcode and 0x3))) == 0) {
                    MCLOCK_DIV1 + skipNext()
                } else {
                    MCLOCK_DIV1
                }
            }
            in 0x64..0x67 -> { // SKMBT
                if ((readRam(hl) and (1 shl (opcode and 0x3))) != 0) {
                    MCLOCK_DIV1 + skipNext()
                } else {
                    MCLOCK_DIV1
                }
            }
            in 0x68..0x6B -> { // RMB
                writeRam(hl, readRam(hl) and (1 shl (opcode and 0x3)).inv())
                MCLOCK_DIV1
            }
            in 0x6C..0x6F -> { // SMB
                writeRam(hl, readRam(hl) or (1 shl (opcode and 0x3)))
                MCLOCK_DIV1
            }
            0x70 -> { // IPL
                a = ports[hl and 0xF] and 0xF
                MCLOCK_DIV1
            }
            0x71 -> { // IP1
                a = ports[1] and 0xF
                MCLOCK_DIV1
            }
            0x72 -> { // OPL
                val port = hl and 0xF
                ports[port] = a and 0xF
                notifyPortOutput(port)
                MCLOCK_DIV1
            }
            0x73 -> { // OP3
                ports[3] = a and 0xF
                notifyPortOutput(3)
                MCLOCK_DIV1
            }
            in 0x74..0x77 -> { // SKABT
                if ((a and (1 shl (opcode and 0x3))) != 0) {
                    MCLOCK_DIV1 + skipNext()
                } else {
                    MCLOCK_DIV1
                }
            }
            0x78 -> { cf = 0; MCLOCK_DIV1 } // RC
            0x79 -> { cf = 1; MCLOCK_DIV1 } // SC
            0x7A -> { // XAH
                val oldH = hl ushr 4
                hl = (a shl 4) or (hl and 0x0F)
                a = oldH
                MCLOCK_DIV1
            }
            0x7B -> { // XAL
                val oldL = hl and 0xF
                hl = (hl and 0xF0) or a
                a = oldL
                MCLOCK_DIV1
            }
            0x7C -> { // ACSC
                val res = a + readRam(hl) + cf
                a = res and 0xF
                if (res > 0xF) {
                    cf = 1
                    MCLOCK_DIV1 + skipNext()
                } else {
                    cf = 0
                    MCLOCK_DIV1
                }
            }
            0x7D -> { // ASC
                val res = a + readRam(hl)
                a = res and 0xF
                if (res > 0xF) MCLOCK_DIV1 + skipNext() else MCLOCK_DIV1
            }
            0x7E -> { // EXL
                a = (a xor readRam(hl)) and 0xF
                MCLOCK_DIV1
            }
            0x7F -> { // CMA
                a = (a xor 0xF) and 0xF
                MCLOCK_DIV1
            }
            in 0x80..0xBF -> { // JCP addr
                pc = (pc and 0x7C0) or (opcode and 0x3F)
                MCLOCK_DIV1
            }
            in 0xC0..0xCF -> { // LHLT addr
                hl = readRom(0xC0 or (opcode and 0xF))
                var cycles = MCLOCK_DIV2
                var next = readRom(pc)
                while (next == 0x4E || (next ushr 4) == 0xC) {
                    cycles += skipNext()
                    next = readRom(pc)
                }
                cycles
            }
            in 0xD0..0xFF -> { // CALT addr
                writeRam((sp - 1) and 0xFF, (pc ushr 4) and 0xF)
                writeRam((sp - 2) and 0xFF, pc and 0xF)
                writeRam((sp - 3) and 0xFF, ((sk shl 2) or cf) and 0xF)
                sp = (sp - 4) and 0xFF
                writeRam(sp, (pc ushr 8) and 0xF)
                val tdata = readRom(opcode)
                pc = ((tdata shl 2) and 0x380) or (tdata and 0x1F)
                MCLOCK_DIV2
            }
            else -> MCLOCK_DIV1
        }
    }

    private fun executePrefix3E(opcode: Int): Int {
        val lo = opcode and 0xFF
        return when (lo) {
            in 0x00..0x0F -> { de = (de and 0xF0) or (lo and 0xF); MCLOCK_DIV2 } // LEI
            in 0x10..0x1F -> { hl = (hl and 0xF0) or (lo and 0xF); MCLOCK_DIV2 } // LLI
            in 0x20..0x2F -> { de = ((lo and 0xF) shl 4) or (de and 0x0F); MCLOCK_DIV2 } // LDI
            in 0x30..0x3F -> { hl = ((lo and 0xF) shl 4) or (hl and 0x0F); MCLOCK_DIV2 } // LHI
            in 0x40..0x4F -> { // SKEEI
                if ((de and 0x0F) == (lo and 0xF)) MCLOCK_DIV2 + skipNext() else MCLOCK_DIV2
            }
            in 0x50..0x5F -> { // SKLEI
                if ((hl and 0x0F) == (lo and 0xF)) MCLOCK_DIV2 + skipNext() else MCLOCK_DIV2
            }
            in 0x60..0x6F -> { // SKDEI
                if ((de ushr 4) == (lo and 0xF)) MCLOCK_DIV2 + skipNext() else MCLOCK_DIV2
            }
            in 0x70..0x7F -> { // SKHEI
                if ((hl ushr 4) == (lo and 0xF)) MCLOCK_DIV2 + skipNext() else MCLOCK_DIV2
            }
            0x8A -> { de = (de and 0xF0) or a; MCLOCK_DIV2 } // TAE
            0x8B -> { a = de and 0x0F; MCLOCK_DIV2 } // TEA
            0x8E -> { // PSHDE
                writeRam((sp - 1) and 0xFF, de ushr 4)
                sp = (sp - 2) and 0xFF
                writeRam(sp, de and 0x0F)
                MCLOCK_DIV2
            }
            0x8F -> { // POPDE
                de = (readRam((sp + 1) and 0xFF) shl 4) or readRam(sp)
                sp = (sp + 2) and 0xFF
                MCLOCK_DIV2
            }
            0x9A -> { hl = (hl and 0xF0) or a; MCLOCK_DIV2 } // TAL
            0x9B -> { a = hl and 0x0F; MCLOCK_DIV2 } // TLA
            0x9E -> { // PSHHL
                writeRam((sp - 1) and 0xFF, hl ushr 4)
                sp = (sp - 2) and 0xFF
                writeRam(sp, hl and 0x0F)
                MCLOCK_DIV2
            }
            0x9F -> { // POPHL
                hl = (readRam((sp + 1) and 0xFF) shl 4) or readRam(sp)
                sp = (sp + 2) and 0xFF
                MCLOCK_DIV2
            }
            0xAA -> { de = (a shl 4) or (de and 0x0F); MCLOCK_DIV2 } // TAD
            0xAB -> { a = de ushr 4; MCLOCK_DIV2 } // TDA
            0xBA -> { hl = (a shl 4) or (hl and 0x0F); MCLOCK_DIV2 } // TAH
            0xBB -> { a = hl ushr 4; MCLOCK_DIV2 } // THA
            else -> MCLOCK_DIV1
        }
    }

    private fun executePrefix3F(opcode: Int): Int {
        val lo = opcode and 0xFF
        return when (lo) {
            in 0x10..0x17 -> { // JAM addr
                pc = ((lo and 0x7) shl 8) or (a shl 4) or readRam(hl)
                MCLOCK_DIV2
            }
            0x31 -> { // TAMSP
                sp = ((a shl 4) or readRam(hl)) and 0xF7
                MCLOCK_DIV2
            }
            0x32 -> { // TIMER
                tcr = 0
                rqf = rqf and M_INT_T.inv()
                MCLOCK_DIV2
            }
            0x33 -> { // SIO
                siocr = 0
                rqf = rqf and M_INT_0S.inv()
                MCLOCK_DIV2
            }
            0x35 -> { // TSPAM
                a = (sp ushr 4) and 0xF
                writeRam(hl, sp and 0xE)
                MCLOCK_DIV2
            }
            0x36 -> { halt = 1; MCLOCK_DIV2 } // HALT
            0x37 -> { stop = 1; MCLOCK_DIV2 } // STOP
            0x38 -> { // IP54
                a = ports[5] and 0xF
                writeRam(hl, ports[4])
                MCLOCK_DIV2
            }
            0x3A -> { // TSIOAM
                writeRam(hl, sio and 0xF)
                a = (sio ushr 4) and 0xF
                MCLOCK_DIV2
            }
            0x3B -> { // TCNTAM
                a = (tcr ushr 4) and 0xF
                writeRam(hl, tcr and 0xF)
                MCLOCK_DIV2
            }
            0x3C -> { // OP54
                ports[5] = a and 0xF
                ports[4] = readRam(hl)
                notifyPortOutput(5)
                notifyPortOutput(4)
                MCLOCK_DIV2
            }
            0x3E -> { // TAMSIO
                sio = (a shl 4) or readRam(hl)
                MCLOCK_DIV2
            }
            0x3F -> { // TAMMOD
                tmr = (a shl 4) or readRam(hl)
                MCLOCK_DIV2
            }
            in 0x40..0x47 -> { // SKI data
                val mask = lo and 0x7
                if ((rqf and mask) != 0) {
                    rqf = rqf and mask.inv()
                    MCLOCK_DIV2 + skipNext()
                } else {
                    MCLOCK_DIV2
                }
            }
            in 0x60..0x6F -> { // SKAEI data
                if (a == (lo and 0xF)) MCLOCK_DIV2 + skipNext() else MCLOCK_DIV2
            }
            in 0x80..0x87 -> { // DI data
                val mask = lo and 0x7
                if (mask == 0) {
                    ime = 0
                } else {
                    ier = ier and mask.inv()
                }
                MCLOCK_DIV2
            }
            in 0x90..0x97 -> { // EI data
                val mask = lo and 0x7
                ier = ier or mask
                if (mask == 0) {
                    ime = 1
                }
                MCLOCK_DIV2
            }
            0xB2 -> { a = (a and readRam(hl)) and 0xF; MCLOCK_DIV2 } // ANL
            0xB3 -> { // RAR
                val ncf = a and 0x1
                a = ((cf shl 3) or (a ushr 1)) and 0xF
                cf = ncf
                MCLOCK_DIV2
            }
            0xB6 -> { a = (a or readRam(hl)) and 0xF; MCLOCK_DIV2 } // ORL
            in 0xC0..0xCF -> { // IP addr
                a = ports[lo and 0xF] and 0xF
                MCLOCK_DIV2
            }
            in 0xE0..0xEF -> { // OP addr
                val port = lo and 0xF
                ports[port] = a and 0xF
                notifyPortOutput(port)
                MCLOCK_DIV2
            }
            else -> MCLOCK_DIV1
        }
    }

    // --- Display & Audio ---

    override fun getVram(): ByteArray = ram.copyOf(GRAM_SIZE)

    override fun drainAudioEvents(wallTimeSec: Double): ByteArray {
        return audioQueue.drainToBatch(wallTimeSec, totalCycles)
    }

    override fun syncClockNow(
        month: Int,
        day: Int,
        hour24: Int,
        minute: Int,
        second: Int,
        force: Boolean
    ): Pair<Boolean, String> {
        return false to "This handheld does not have a syncable real-time clock"
    }

    // --- Binary State Export / Import ("KTD750") ---

    override fun exportStateBytes(): ByteArray {
        val w = StateWriter(512)
        w.putMagic(STATE_MAGIC)
        w.putByte(STATE_VERSION)

        w.putByte(a)
        w.putByte(hl)
        w.putByte(de)
        w.putByte(sp)
        w.putInt(pc)

        w.putByte(cf)
        w.putByte(sk)
        w.putByte(halt)
        w.putByte(stop)

        w.putByte(ier)
        w.putByte(rqf)
        w.putByte(ime)

        w.putByte(sio)
        w.putByte(siocr)
        w.putByte(tcr)
        w.putByte(tmr)
        w.putDouble(timerCounter)

        w.putLong(instrCounter)
        w.putIntArray(ports)
        w.putBytes(ram)
        return w.toByteArray()
    }

    override fun importStateBytes(stateBytes: ByteArray): Boolean {
        return try {
            val r = StateReader(stateBytes)
            if (!r.checkMagic(STATE_MAGIC)) return false
            if (r.getByte() != STATE_VERSION) return false

            val nA = r.getByte() and 0xF
            val nHl = r.getByte() and 0xFF
            val nDe = r.getByte() and 0xFF
            val nSp = r.getByte() and 0xFF
            val nPc = r.getInt() and romMask

            val nCf = r.getByte() and 1
            val nSk = r.getByte() and 3
            val nHalt = r.getByte() and 1
            val nStop = r.getByte() and 1

            val nIer = r.getByte() and 7
            val nRqf = r.getByte() and 7
            val nIme = r.getByte() and 1

            val nSio = r.getByte() and 0xFF
            val nSiocr = r.getByte() and 0xFF
            val nTcr = r.getByte() and 0xFF
            val nTmr = r.getByte() and 0xFF
            val nTimerCounter = r.getDouble()

            val nInstr = r.getLong()
            val nPorts = IntArray(PORT_COUNT)
            val nRam = ByteArray(RAM_SIZE)
            if (!r.readIntArrayInto(nPorts) || !r.readBytesInto(nRam)) return false

            a = nA
            hl = nHl
            de = nDe
            sp = nSp
            pc = nPc
            cf = nCf
            sk = nSk
            halt = nHalt
            stop = nStop
            ier = nIer
            rqf = nRqf
            ime = nIme
            sio = nSio
            siocr = nSiocr
            tcr = nTcr
            tmr = nTmr
            timerCounter = nTimerCounter
            instrCounter = nInstr
            for (i in 0 until PORT_COUNT) ports[i] = nPorts[i] and 0xF
            for (i in 0 until RAM_SIZE) ram[i] = (nRam[i].toInt() and 0xF).toByte()

            matrixInput.clearPressed()
            cycleCarry = 0.0
            audioQueue.clear()
            true
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private const val STATE_MAGIC = "KTD750"
        private const val STATE_VERSION = 1

        private const val MCLOCK_DIV1 = 2
        private const val MCLOCK_DIV2 = 4
        private const val SUB_CLOCK = 32768

        private const val RAM_SIZE = 256
        private const val GRAM_SIZE = 24
        private const val PORT_COUNT = 16

        private const val M_INT_T = 0x1
        private const val M_INT_0S = 0x2
        private const val M_INT_1 = 0x4

        private const val P_CLOCK_MODE = 0xC
        private const val SOUND_CHANNEL = 0

        internal fun portId(name: String): Int {
            val trimmed = name.trim()
            if (trimmed.isEmpty()) return -1
            val parsed = trimmed.toIntOrNull()
                ?: if ((trimmed.startsWith("P") || trimmed.startsWith("p")) && trimmed.length >= 2) {
                    trimmed.substring(1).toIntOrNull()
                } else null
            return if (parsed != null && parsed in 0 until PORT_COUNT) parsed else -1
        }

        fun fromConfig(
            clockHz: Long,
            romBytes: ByteArray,
            maskOptions: JSONObject,
            peripherals: JSONObject
        ): D750XCore {
            var soundPort = -1
            var soundMask0 = 0
            var soundMask1 = 0
            maskOptions.optJSONObject("sound")?.let { snd ->
                soundPort = snd.optInt("port", -1)
                snd.optJSONArray("mask")?.let { arr ->
                    if (arr.length() > 0) soundMask0 = arr.optInt(0, 0) and 0xF
                    if (arr.length() > 1) soundMask1 = arr.optInt(1, 0) and 0xF
                }
            }

            val directInputs = HashMap<String, DirectButtonBinding>()
            peripherals.optJSONObject("direct_input")?.let { obj ->
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val btn = keys.next()
                    val entry = obj.optJSONObject(btn) ?: continue
                    val port = portId(entry.optString("port", ""))
                    if (port >= 0) {
                        directInputs[btn] = DirectButtonBinding(
                            port = port,
                            mask = entry.optInt("mask", 0),
                            level = entry.optInt("level", 0)
                        )
                    }
                }
            }

            val matrixInputs = HashMap<String, MatrixButtonBinding>()
            peripherals.optJSONObject("matrix_input")?.let { obj ->
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val btn = keys.next()
                    val entry = obj.optJSONObject(btn) ?: continue
                    val levelObj = entry.optJSONObject("level") ?: continue
                    val port = portId(entry.optString("port", ""))
                    val levelPort = portId(levelObj.optString("port", ""))
                    if (port >= 0 && levelPort >= 0) {
                        matrixInputs[btn] = MatrixButtonBinding(
                            port = port,
                            mask = entry.optInt("mask", 0),
                            levelPort = levelPort,
                            levelMask = levelObj.optInt("mask", 0)
                        )
                    }
                }
            }

            val directConn = peripherals.optJSONObject("direct_connection")?.let { dc ->
                val inp = dc.optJSONObject("input")
                val out = dc.optJSONObject("output")
                if (inp != null && out != null) {
                    val inPort = portId(inp.optString("port", ""))
                    val outPort = portId(out.optString("port", ""))
                    if (inPort >= 0 && outPort >= 0) {
                        DirectConnectionBinding(
                            inputPort = inPort,
                            inputMask = inp.optInt("mask", 0),
                            outputPort = outPort,
                            outputMask = out.optInt("mask", 0)
                        )
                    } else null
                } else null
            }

            return D750XCore(
                rom = romBytes,
                clockHz = clockHz,
                soundPort = soundPort,
                soundMask0 = soundMask0,
                soundMask1 = soundMask1,
                directInputs = directInputs,
                matrixInputs = matrixInputs,
                directConnection = directConn
            )
        }
    }
}
