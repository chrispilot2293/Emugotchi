package com.brickemupy.android.cores.dmc

import com.brickemupy.android.cores.KotlinColorCore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Pure Kotlin (ART) port of TamaNest's Digimon Color & Digimon Pendulum Color emulation core
 * (`WavieGotchi/TamaNest/components/dmc/dmc.cpp`).
 *
 * Supports:
 *  - Digimon Color V1-V5, V6, Monster Hunter, Godzilla, Xros Wars (JP & EN patched ROMs)
 *  - Digimon Pendulum Color V1-V7 (0..7 + 8/9), Godzilla
 *  - 96x96 RGB565 -> ARGB8888 ST7735 display rendering
 *  - 44.1 kHz square-wave PCM buzzer synthesis from GPCE4 TimerB / PWM0
 *  - Buttons A/B/C + Pendulum Color shake sensor (via [setNfcTouch] or btnMask bit 3)
 *  - 2-pin Color/PenC Battle & Jogres virtual link via [setLinkPeer] / [receiveNfcPayload]
 *  - Real-time clock synchronization, 16 KiB NV flash `.sav` persistence, and `DMCT0001` save states
 */
class DmcColorCore private constructor(
    private val flashBytes: ByteArray,
    private val biosBytes: ByteArray,
    private val edition: Edition,
    private val biosIsPenc: Boolean,
    private val savPath: String?
) : KotlinColorCore {

    data class Edition(
        val prefix: Long,
        val title: String,
        val waitPc: Int,
        val blitPc: Int,
        val tickAddr: Int,
        val callset: Int,
        val debugIdle: Int,
        val debugStatus: Int,
        val pendulum: Boolean
    )

    companion object {
        private const val STATE_MAGIC = 0x444D4354 // "DMCT"
        private const val STATE_VERSION = 1
        private const val SAMPLE_RATE = 44_100
        private const val SAMPLES_PER_FRAME = SAMPLE_RATE / 60 // 735
        private const val CYCLES_PER_FRAME = 1_600_000L        // 96 MHz / 60 Hz

        private const val BIOS_HASH_DMC = 0x49CACAD7L
        private const val BIOS_HASH_PENC = 0xEC200594L

        private const val PORT_COLOR = 1
        private const val PORT_PEN = 2
        private const val PORT_JOGRES = 3
        private const val PORT_XROS = 4

        private val EDITIONS = listOf(
            Edition(0xC0F1C9A2L, "DMC VER.1", 0x230321, 0x207CA3, 0x850, 0, 0x4680, 0x55BE, false),
            Edition(0xE05F1C5CL, "DMC VER.2", 0x230321, 0x207B96, 0x850, 0, 0x4A81, 0x54B1, false),
            Edition(0x868E0002L, "DMC VER.3", 0x230321, 0x207F7A, 0x850, 0, 0x4728, 0x5196, false),
            Edition(0xE42B880BL, "DMC VER.4", 0x230321, 0x207E8A, 0x850, 0, 0x4714, 0x5628, false),
            Edition(0xC2B6A9ABL, "DMC VER.5", 0x230321, 0x207E9F, 0x850, 0, 0x4714, 0x563D, false),
            Edition(0x2E3AC192L, "DMC GODZILLA", 0x230349, 0, 0x863, 2, 0x4ABD, 0x78D9, false),
            Edition(0x7EC74954L, "MONSTER HUNTER", 0x230339, 0, 0x857, 1, 0x4BF0, 0x5BDB, false),
            Edition(0x9CDB84C2L, "DMC XROS WARS", 0x23034B, 0, 0x8CA, 3, 0x56E9, 0x7F43, false),
            Edition(0x2F8D8E2FL, "0 VIRUS BUSTERS", 0x23037F, 0, 0x85E, 0, 0x6B89, 0x95DC, true),
            Edition(0x9D67AB38L, "1 NATURE SPIRITS", 0x23037F, 0, 0x85E, 0, 0x6E37, 0x9A2B, true),
            Edition(0x7EB0E6E3L, "2 DEEP SAVERS", 0x23037F, 0, 0x85E, 0, 0x6E16, 0x9A0A, true),
            Edition(0xD6171AA0L, "3 NIGHTMARE SOLDIERS", 0x23037F, 0, 0x85E, 0, 0x6E19, 0x9A0D, true),
            Edition(0x0588B694L, "4 WIND GUARDIANS", 0x23037F, 0, 0x85E, 0, 0x706F, 0x9552, true),
            Edition(0xD475AFADL, "5 METAL EMPIRE", 0x23037F, 0, 0x85E, 0, 0x7075, 0x9558, true),
            Edition(0x004B3989L, "6 SAIYU WARRIORS", 0x230384, 0, 0x85E, 5, 0x6C30, 0x9C96, true),
            Edition(0x8B67F6FBL, "7 TOHO BRAVES", 0x230384, 0, 0x85E, 5, 0x6BF8, 0x9C4E, true),
            Edition(0x271AF257L, "PENC GODZILLA", 0x2303AB, 0, 0x8C6, 4, 0x7173, 0x9687, true),
            Edition(0xC7FE23E5L, "8 CELESTIAL WALKER", 0x230384, 0, 0x8BC, 6, 0x7813, 0xAB2A, true),
            Edition(0x279C4AF9L, "9 ASTRAL SENTINEL", 0x230384, 0, 0x8BC, 6, 0x7837, 0xAAE7, true)
        )

        private val DEFAULT_DMC_EDITION = EDITIONS[0]
        private val DEFAULT_PENC_EDITION = EDITIONS[8]

        fun fnv1a32(data: ByteArray, offset: Int = 0, len: Int = data.size): Long {
            var h = 2166136261L
            val end = minOf(offset + len, data.size)
            for (i in offset until end) {
                h = ((h xor (data[i].toLong() and 0xFFL)) * 16777619L) and 0xFFFFFFFFL
            }
            return h
        }

        private fun identifyEdition(flash: ByteArray, forcePendulum: Boolean): Edition {
            if (flash.size >= 65536) {
                var fp = fnv1a32(flash, 0, 65536)
                if (fp == 0x685E8449L) fp = 0x868E0002L // V3 EN patch alias
                EDITIONS.firstOrNull { it.prefix == fp }?.let { return it }
            }
            // Fallback for unknown fan patches / custom builds: infer DMC vs PenC from header or model tag
            return if (forcePendulum) DEFAULT_PENC_EDITION else DEFAULT_DMC_EDITION
        }

        private fun resolveBiosBytes(biosPath: String?, romPath: String, preferPenc: Boolean): Pair<ByteArray, Boolean>? {
            val candidates = ArrayList<File>()
            val preferredNames = if (preferPenc) {
                listOf("internal_rom_231024A.bin", "231024A.bin", "internal_rom_221017A.bin", "221017A.bin")
            } else {
                listOf("internal_rom_221017A.bin", "221017A.bin", "internal_rom_231024A.bin", "231024A.bin")
            }

            if (!biosPath.isNullOrBlank()) {
                val explicit = File(biosPath)
                val parentDir = explicit.parentFile
                if (parentDir != null && parentDir.isDirectory) {
                    for (name in preferredNames) {
                        val f = File(parentDir, name)
                        if (f.isFile && f.length() == 65536L) candidates.add(f)
                    }
                }
                if (explicit.isFile && explicit.length() == 65536L) candidates.add(explicit)
            }
            val romDir = File(romPath).parentFile
            if (romDir != null && romDir.isDirectory) {
                for (name in preferredNames) {
                    val f = File(romDir, name)
                    if (f.isFile && f.length() == 65536L) candidates.add(f)
                }
                // Check parent directory too (e.g. extracted zip root)
                romDir.parentFile?.takeIf { it.isDirectory }?.let { grand ->
                    for (name in preferredNames) {
                        val f = File(grand, name)
                        if (f.isFile && f.length() == 65536L) candidates.add(f)
                    }
                }
            }

            var fallbackPair: Pair<ByteArray, Boolean>? = null
            val seen = HashSet<String>()
            for (f in candidates) {
                if (!seen.add(f.absolutePath)) continue
                val bytes = try { f.readBytes() } catch (_: Exception) { continue }
                if (bytes.size != 65536) continue
                val h = fnv1a32(bytes)
                val isPencBios = (h == BIOS_HASH_PENC)
                val isDmcBios = (h == BIOS_HASH_DMC)
                if ((preferPenc && isPencBios) || (!preferPenc && isDmcBios)) {
                    return Pair(bytes, isPencBios)
                }
                if (fallbackPair == null && (isPencBios || isDmcBios)) {
                    fallbackPair = Pair(bytes, isPencBios)
                }
            }
            // Accept any explicit 64 KiB BIOS file if hashes didn't match standard dumps
            if (fallbackPair == null && !biosPath.isNullOrBlank()) {
                val f = File(biosPath)
                if (f.isFile && f.length() == 65536L) {
                    val b = try { f.readBytes() } catch (_: Exception) { null }
                    if (b != null) fallbackPair = Pair(b, preferPenc)
                }
            }
            return fallbackPair
        }

        fun create(
            romPath: String,
            biosPath: String?,
            savPath: String?,
            isPendulumHint: Boolean = false
        ): DmcColorCore? {
            val romFile = File(romPath)
            if (!romFile.isFile || !romFile.canRead()) return null
            val flash = try { romFile.readBytes() } catch (_: Exception) { return null }
            if (flash.size < 65536) return null

            val edition = identifyEdition(flash, isPendulumHint)
            val biosResolved = resolveBiosBytes(biosPath, romPath, edition.pendulum) ?: return null
            return DmcColorCore(
                flashBytes = flash,
                biosBytes = biosResolved.first,
                edition = edition,
                biosIsPenc = biosResolved.second,
                savPath = savPath
            )
        }
    }

    override val panelWidth: Int = DmcSt7735.VISIBLE_W
    override val panelHeight: Int = DmcSt7735.VISIBLE_H
    override val coreTag: String = if (edition.pendulum) "dmc_pendulum_color" else "dmc_color"

    private val soc = DmcGpce4(biosBytes, flashBytes)
    private val cpu = DmcUnspCpu(soc)

    private var deadline = 0L
    private var shakeActive = false
    private var linkPeer: KotlinColorCore? = null
    private val pendingLinkPackets = ConcurrentLinkedQueue<ByteArray>()
    private var linkTxCooldown = 0
    private var lastTxWords = IntArray(8)
    private var lastTxCycle = 0L
    private var stayAwakeWakePulseFrames = 0

    override val supportsLockstepSlices: Boolean = true
    override val needsFineLockstepSlices: Boolean
        get() = linkPeer != null && currentLinkService() != 0

    // Audio synthesis (44.1 kHz square-wave from GPCE4 buzzerHz)
    private val pcmFrame = ShortArray(SAMPLES_PER_FRAME)
    private var audioPhase = 0.0
    private var lastBuzzerHz = 0
    private var sliceSampleCursor = 0
    private var sliceFrameStartNow = 0L
    private var sliceFrameTargetCycles = CYCLES_PER_FRAME

    init {
        loadNvSave()
        boot()
    }

    private fun loadNvSave() {
        val path = savPath ?: return
        val f = File(path)
        if (f.isFile && f.length() == DmcGpce4.NV_SIZE.toLong()) {
            try {
                val data = f.readBytes()
                System.arraycopy(data, 0, soc.nvSave, 0, DmcGpce4.NV_SIZE)
                soc.nvDirty = false
            } catch (_: Exception) {
            }
        }
    }

    private fun initEggTables() {
        if (edition.callset != 3 && edition.callset != 4) return
        for (i in 1..6) if (soc.ram[i].toInt() != 0) return
        for (k in 0 until 2) {
            val off = if (edition.callset == 4) (0x41D7 + 0x17 * k) else (0x1B18 + 4 * k)
            val base = soc.flashRead16(2 * off)
            for (j in 0 until 3) {
                soc.ram[1 + 3 * k + j] = (base + j).toShort()
            }
        }
    }

    private fun boot() {
        soc.reset()
        soc.cpu = cpu
        soc.maskIrq0Timer = true
        cpu.vectorbase = 0x4010
        cpu.pendulum = edition.pendulum
        cpu.biosIsPenc = biosIsPenc
        cpu.waitPc = edition.waitPc
        cpu.blitPc = edition.blitPc
        cpu.bandPc = if (edition.blitPc != 0) (edition.blitPc - 0x26E) else 0
        cpu.randomPc = if (edition.waitPc != 0) (0x200000 or soc.read16(edition.waitPc + 1)) else 0
        cpu.tickAddr = edition.tickAddr
        cpu.callset = edition.callset
        cpu.debugIdle = 0x200000 + edition.debugIdle
        cpu.debugStatus = 0x200000 + edition.debugStatus
        cpu.debugJumper = when {
            edition.pendulum -> cpu.relocateRam(0xCC9)
            edition.callset == 3 -> 0xD35
            edition.callset == 2 -> 0xCC8
            edition.callset == 1 -> 0xCBC
            else -> 0xCB3
        }
        cpu.debugPower = cpu.debugJumper - (if (edition.pendulum || edition.callset == 3) 27 else 26)
        cpu.reset()
        initEggTables()
        deadline = 0L
        audioPhase = 0.0
        lastBuzzerHz = 0
        lastTxWords.fill(0)
        lastTxCycle = 0L
        stayAwakeWakePulseFrames = 0
        soc.updateInterrupts()
    }

    override fun reset() {
        boot()
    }

    private fun isMotionListening(): Boolean {
        if (!edition.pendulum) return false
        if ((soc.interruptCtrl and 0x2000) == 0) return false
        if (!soc.lcd.displayOn || soc.lcd.sleep) return false
        return (soc.ram[cpu.relocateRam(0xCA0)].toInt() and 0xFFFF) == 2
    }

    private fun contactBase(): Int {
        if (edition.pendulum) return cpu.relocateRam(0xCCC)
        return when (edition.callset) {
            1 -> 0xCBF
            2 -> 0xCCB
            3 -> 0xD38
            else -> 0xCB6
        }
    }

    private fun currentLinkService(): Int {
        if ((soc.interruptCtrl and 0x2000) == 0 || !soc.lcd.displayOn || soc.lcd.sleep) return 0
        val base = contactBase()
        val st = soc.ram[base].toInt() and 0xFFFF
        if (st == 0 || st > 7) return 0
        if (edition.pendulum) {
            val state = base - 0x30
            if ((soc.ram[state + 4].toInt() and 0xFFFF) != 1) return 0
            return when (soc.ram[state].toInt() and 0xFFFF) {
                0x0F -> PORT_PEN
                0x10 -> PORT_COLOR
                0x13 -> PORT_JOGRES
                else -> 0
            }
        }
        if (edition.callset == 3 && (soc.ram[0xD08].toInt() and 0xFFFF) != 0x11) return PORT_XROS
        return PORT_COLOR
    }

    private fun contactValid(words: IntArray, service: Int): Boolean {
        val magic: Int
        val first: Int
        when (service) {
            PORT_COLOR -> { magic = 0x4C43; first = 0 }
            PORT_PEN -> { magic = 0x4470; first = 0x10 }
            PORT_JOGRES -> { magic = 0x4470; first = 0x14 }
            PORT_XROS -> { magic = 0x5758; first = 0x20 }
            else -> return false
        }
        if (words[0] != 0x4744 || words[1] != magic) return false
        val w2 = words[2]
        if (((w2 - first) and 0xFFFF) >= 4 && w2 != 0xF0 && w2 != 0xF1) return false
        var sum = 0
        for (i in 0 until 7) sum = (sum + words[i]) and 0xFFFF
        return sum == words[7]
    }

    private fun serviceVirtualLink() {
        val peer = linkPeer ?: return
        val service = currentLinkService()
        val base = contactBase()
        if (service == 0) {
            // Pull COM pin (IOB3) high when idle; clear stale contact packets when battle ends
            soc.portIn[1] = soc.portIn[1] or 0x0008
            lastTxWords.fill(0)
            return
        }
        // Pull COM contact-detect line (IOB3) low when peer is attached and ready in battle link mode
        val st = soc.ram[base].toInt() and 0xFFFF
        if ((soc.iobDirection and 8) == 0 && (st == 1 || st == 2)) {
            soc.portIn[1] = soc.portIn[1] and 0xFFF7
        } else {
            soc.portIn[1] = soc.portIn[1] or 0x0008
        }

        // 1. Check if guest prepared an outgoing 8-word contact packet at base + 20.
        // Transmit immediately whenever packet words change (or re-advertise every ~45 ms while waiting).
        val words = IntArray(8) { i -> soc.ram[base + 20 + i].toInt() and 0xFFFF }
        if (contactValid(words, service)) {
            var changed = false
            for (i in 0 until 8) {
                if (words[i] != lastTxWords[i]) {
                    changed = true
                    break
                }
            }
            if (changed || (soc.now - lastTxCycle) >= 4_200_000L) {
                for (i in 0 until 8) lastTxWords[i] = words[i]
                lastTxCycle = soc.now
                val pkt = ByteArray(17)
                pkt[0] = service.toByte()
                for (i in 0 until 8) {
                    pkt[1 + 2 * i] = (words[i] and 0xFF).toByte()
                    pkt[2 + 2 * i] = ((words[i] ushr 8) and 0xFF).toByte()
                }
                peer.receiveNfcPayload(pkt)
            }
        }

        // 2. Deliver received peer packet as soon as guest is listening (ram[base] == 2 or 1)
        if (st == 2 || st == 1) {
            val pkt = pendingLinkPackets.poll()
            if (pkt != null && pkt.size >= 17) {
                val pktSvc = pkt[0].toInt() and 0xFF
                if (pktSvc == service) {
                    val rxWords = IntArray(8)
                    for (i in 0 until 8) {
                        rxWords[i] = (pkt[1 + 2 * i].toInt() and 0xFF) or ((pkt[2 + 2 * i].toInt() and 0xFF) shl 8)
                    }
                    if (contactValid(rxWords, service)) {
                        for (i in 0 until 8) soc.ram[base + 2 + i] = rxWords[i].toShort()
                        soc.ram[base] = 6
                    }
                }
            }
        }
    }

    private fun applyInputsAndStayAwake(btnMask: Int, stayAwake: Boolean) {
        // Keep Display On: if the firmware put the LCD or GPCE4 to sleep after idle timeout,
        // clear asleep and gently tap C (cancel/wake key) for 2 frames so the LCD wakes cleanly
        // without opening menus or triggering battle/feed actions.
        var effMask = btnMask and 7
        if (stayAwake && soc.lcd.pxWrites > 256) {
            if (soc.asleep || !soc.lcd.displayOn || soc.lcd.sleep) {
                soc.asleep = false
                if (stayAwakeWakePulseFrames == 0) {
                    stayAwakeWakePulseFrames = 2
                }
            }
            // Keep screen-off countdown reset on known DMC/PenC idle counters when in idle screen
            if (stayAwakeWakePulseFrames > 0) {
                effMask = effMask or 4 // C button wakes LCD safely without selecting an icon
                stayAwakeWakePulseFrames--
            }
        } else {
            stayAwakeWakePulseFrames = 0
        }

        // Active-low keys A=bit0->IOA3, B=bit1->IOA4, C=bit2->IOA5
        var ioa = ((effMask shl 3).inv()) and 0xFFFF
        val wantShake = shakeActive || ((btnMask and 8) != 0)
        // IOA1 is active HIGH for PenC shake sensor; stay LOW at rest!
        if (edition.pendulum && (!wantShake || !isMotionListening())) {
            ioa = ioa and 0xFFFD
        }
        soc.setPort(0, ioa)
    }

    private fun runCycles(targetCycles: Long, audioFrameCycles: Long, audioStartNow: Long) {
        val sliceDeadline = soc.now + targetCycles
        var curHz = soc.buzzerHz()
        var nextLinkCheck = soc.now + 120_000L // ~1.25 ms battle-link polling cadence

        while (soc.now < sliceDeadline && !cpu.fault) {
            val remaining = (sliceDeadline - soc.now).coerceAtMost(48_000L).toInt()
            val cyc = soc.cyclesToNextEvent(remaining).coerceAtLeast(1)
            val consumed = cpu.executeRun(cyc)
            soc.tick(consumed.coerceAtLeast(1))

            if (linkPeer != null && soc.now >= nextLinkCheck) {
                serviceVirtualLink()
                nextLinkCheck = soc.now + 120_000L
            }

            val nextHz = soc.buzzerHz()
            if (nextHz != curHz) {
                val progress = ((soc.now - audioStartNow).coerceIn(0L, audioFrameCycles).toDouble() / audioFrameCycles.toDouble())
                val targetIdx = (progress * SAMPLES_PER_FRAME).toInt().coerceIn(sliceSampleCursor, SAMPLES_PER_FRAME)
                fillSquareWave(sliceSampleCursor, targetIdx, curHz)
                sliceSampleCursor = targetIdx
                curHz = nextHz
            }
        }
        lastBuzzerHz = curHz
    }

    private var lastStayAwake: Boolean = false

    override fun beginSlicedFrame() {
        sliceSampleCursor = 0
        sliceFrameStartNow = soc.now
        sliceFrameTargetCycles = CYCLES_PER_FRAME
    }

    override fun stepTimeSlice(sliceSecs: Double, btnMask: Int, rtcMult: Int, stayAwake: Boolean) {
        lastStayAwake = stayAwake
        applyInputsAndStayAwake(btnMask, stayAwake)
        val mult = rtcMult.coerceIn(1, 8).toLong()
        sliceFrameTargetCycles = CYCLES_PER_FRAME * mult
        val cyc = (DmcGpce4.CPU_CLOCK.toDouble() * sliceSecs * mult.toDouble()).toLong().coerceAtLeast(10_000L)
        runCycles(cyc, sliceFrameTargetCycles, sliceFrameStartNow)
        serviceVirtualLink()
    }

    override fun finishSlicedFrame(wallRelSec: Double, outPixels: IntArray): ByteArray {
        fillSquareWave(sliceSampleCursor, SAMPLES_PER_FRAME, lastBuzzerHz)
        deadline = soc.now
        soc.lcd.renderToArgb(outPixels, keepAwake = lastStayAwake)
        return ByteArray(0)
    }

    override fun stepFrame(
        btnMask: Int,
        rtcMult: Int,
        stayAwake: Boolean,
        wallRelSec: Double,
        outPixels: IntArray
    ): ByteArray {
        applyInputsAndStayAwake(btnMask, stayAwake)

        val frameCycles = CYCLES_PER_FRAME * rtcMult.coerceIn(1, 8).toLong()
        val startNow = soc.now
        deadline = startNow + frameCycles
        sliceSampleCursor = 0

        runCycles(frameCycles, frameCycles, startNow)
        fillSquareWave(sliceSampleCursor, SAMPLES_PER_FRAME, lastBuzzerHz)

        serviceVirtualLink()
        soc.lcd.renderToArgb(outPixels, keepAwake = stayAwake)
        return ByteArray(0)
    }

    private fun fillSquareWave(from: Int, to: Int, hz: Int) {
        if (from >= to) return
        if (hz <= 0) {
            pcmFrame.fill(0, from, to)
            audioPhase = 0.0
            return
        }
        val step = hz.toDouble() / SAMPLE_RATE.toDouble()
        val amp: Short = if (edition.pendulum && (soc.ioCtrl and 8) == 0) 2800 else 5600
        val negAmp: Short = (-amp.toInt()).toShort()
        var ph = audioPhase
        for (i in from until to) {
            pcmFrame[i] = if (ph < 0.5) amp else negAmp
            ph += step
            if (ph >= 1.0) ph -= 1.0
        }
        audioPhase = ph
    }

    override fun drainPcmSamples(): Pair<ShortArray, Int> = Pair(pcmFrame, SAMPLE_RATE)

    override fun syncClock(year: Int, month: Int, day: Int, dow: Int, hour24: Int, minute: Int, second: Int) {
        val base = if (edition.pendulum) 0xCC2 else 0xCAD
        val addr = if (edition.callset != 0) cpu.relocateRam(base) else base
        if (addr in 0 until 4092) {
            soc.ram[addr] = (second % 60).toShort()
            soc.ram[addr + 1] = (minute % 60).toShort()
            soc.ram[addr + 2] = (hour24 % 24).toShort()
        }
    }

    override fun setNfcTouch(on: Boolean) {
        shakeActive = on
    }

    override fun setLinkPeer(peer: KotlinColorCore?) {
        linkPeer = peer
        pendingLinkPackets.clear()
        linkTxCooldown = 0
        lastTxWords.fill(0)
        lastTxCycle = 0L
        if (peer == null) {
            soc.portIn[1] = soc.portIn[1] or 0x0008
        }
    }

    override fun receiveNfcPayload(data: ByteArray) {
        if (data.size >= 17) {
            pendingLinkPackets.offer(data.copyOf())
        }
    }

    override fun exportStateBytes(): ByteArray? {
        return try {
            val baos = ByteArrayOutputStream(65536)
            val out = DataOutputStream(baos)
            out.writeInt(STATE_MAGIC)
            out.writeInt(STATE_VERSION)
            out.writeLong(edition.prefix)
            out.writeLong(deadline)
            cpu.writeState(out)
            soc.writeState(out)
            out.flush()
            baos.toByteArray()
        } catch (_: Exception) {
            null
        }
    }

    override fun importStateBytes(stateBytes: ByteArray): Boolean {
        if (stateBytes.size < 1024) return false
        return try {
            val inp = DataInputStream(ByteArrayInputStream(stateBytes))
            val magic = inp.readInt()
            val ver = inp.readInt()
            if (magic != STATE_MAGIC || ver != STATE_VERSION) return false
            val savedPrefix = inp.readLong()
            if (savedPrefix != edition.prefix) return false
            deadline = inp.readLong()
            cpu.readState(inp)
            soc.readState(inp)
            initEggTables()
            true
        } catch (_: Exception) {
            false
        }
    }

    override fun flushSave(savPath: String?): Boolean {
        val target = savPath ?: this.savPath ?: return false
        if (!soc.nvDirty) return true
        return try {
            val f = File(target)
            f.parentFile?.mkdirs()
            val tmp = File("$target.tmp")
            tmp.writeBytes(soc.nvSave)
            if (!tmp.renameTo(f)) {
                f.writeBytes(soc.nvSave)
                tmp.delete()
            }
            soc.nvDirty = false
            true
        } catch (_: Exception) {
            false
        }
    }
}
