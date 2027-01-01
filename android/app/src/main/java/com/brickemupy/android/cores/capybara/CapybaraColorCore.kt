package com.brickemupy.android.cores.capybara

import com.brickemupy.android.cores.KotlinColorCore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.ArrayDeque
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs

/**
 * Pure-Kotlin (ART) Tamagotchi Paradise (Sonix SNC73410 ARM Cortex-M3) emulator core implementing
 * [KotlinColorCore], faithfully ported from `infinition/capybara` (`emulator/mod.rs`,
 * `sauvegarde.rs`, `etat.rs`).
 */
class CapybaraColorCore private constructor(
    private val romPath: String,
    private val defaultSavPath: String?,
    val edition: CapybaraEdition,
    val bus: MemoryBus,
    private val loadReport: LoadReport,
    private val isMyLab: Boolean,
    val isPix: Boolean = false
) : KotlinColorCore {

    val cpu = CortexM3Cpu()
    val periph = Peripherals()
    private val audio = CapybaraAudio()

    override val panelWidth: Int
        get() = if (isPix) 128 else periph.display.width

    override val panelHeight: Int
        get() = if (isPix) 128 else periph.display.height

    override val coreTag: String = if (isPix) "sonix-pix" else "capybara"

    private var isRunning: Boolean = false
    private var veilleWfiVu: Int = -1
    private var attenteTeDecalage: Int? = null
    private var attenteTe: AttenteTe? = null
    private var revisionEcrite: Long = 0L

    // Rotary zoom dial quadrature queue & dial click state
    private val encoderPhases = ArrayDeque<Int>()
    @Volatile
    private var dialPressed: Boolean = false
    private var prevBtnMask: Int = 0

    // Peer-to-peer virtual UART linking & real hardware USB-UART bridge
    @Volatile
    private var linkPeer: KotlinColorCore? = null
    @Volatile
    private var externalUartBridge: com.brickemupy.android.cores.ExternalUartBridge? = null
    private val uartRxLock = Any()
    private val pendingPeerRx = ArrayDeque<ByteArray>()

    // Wall-clock + hardware-RTC baseline for syncClock offline-gap catch-up (prevents double-counting live ticks!)
    private var lastSyncEpochSec: Long = -1L
    private var lastSyncSnsysSec: Long = -1L

    private fun finishInit(savPath: String?) {
        periph.fuses.deviceKey = loadReport.resolvedKey
        if (isPix && loadReport.xipBase != 0) {
            periph.xip.base = loadReport.xipBase
        }
        bus.flash.freezeReference()

        if (isPix) {
            bus.extRam = ByteArray(8 shl 20)
            bus.pixBoard = PixBoard()
            periph.tic.irq = 4
            periph.tic.periode = 96_000L // 1 ms tick at 96 MHz
            periph.display.reset(forMyLab = false)
            periph.display.width = 128
            periph.display.height = 128
            // Pix buttons idle low (read high when pressed)
            for (pin in 0..2) {
                periph.port2.appuyer(pin)
            }
        } else {
            val tePin = if (isMyLab) 12 else GpioPort.TE_PIN
            periph.port1.hasPeriodique = true
            periph.port1.periodiquePin = tePin
            periph.port1.periodiqueDemi = GpioPort.TE_DEMI_PERIODE
            periph.display.reset(forMyLab = isMyLab)
        }

        // Load persistent .sav / .tamasave if present
        if (!savPath.isNullOrBlank()) {
            val savFile = File(savPath)
            if (savFile.isFile && savFile.length() > 0L) {
                runCatching { loadTamaSave(savFile.readBytes()) }
            }
        }

        // Clear low-battery flag in Paradise save pages so factory dumps boot cleanly
        if (!isMyLab && !isPix) {
            remplacerLaPile()
        }

        revisionEcrite = bus.flash.revision
        val tePinId = if (isMyLab) 0x1C else 0x1A
        attenteTeDecalage = if (isPix) null else AttenteTe.chercher(bus.flash.data, tePinId)
        attenteTe = null

        cpu.myLabFastMode = isMyLab
        cpu.watchFastMode = watchLowPowerMode
        cpu.reset(bus, periph)
        periph.uart.reinitialiser()
        audio.reset(cpu.cycles)
        lastSyncSnsysSec = periph.snsys.secondes.toLong() and 0xFFFF_FFFFL
        isRunning = loadReport.bootable
    }

    @Volatile
    private var watchLowPowerMode: Boolean = false
    private var watchFrameCounter: Int = 0

    override fun setWatchLowPowerMode(enabled: Boolean) {
        watchLowPowerMode = enabled
        cpu.watchFastMode = enabled
    }

    override val isDisplayAwake: Boolean
        get() = if (isPix) true else (periph.display.isEnabled && !enVeilleProfonde())

    override fun reset() {
        if (isPix && loadReport.xipBase != 0) {
            periph.xip.base = loadReport.xipBase
        } else {
            periph.xip.base = XipController.DEFAULT_BASE
        }
        cpu.reset(bus, periph)
        periph.uart.reinitialiser()
        periph.timers.buzzerRegs.fill(0)
        bus.pixBoard?.reset()
        if (isPix) {
            bus.extRam.fill(0)
            for (pin in 0..2) periph.port2.appuyer(pin)
        }
        veilleWfiVu = -1
        synchronized(encoderPhases) {
            encoderPhases.clear()
        }
        audio.reset(cpu.cycles)
        isRunning = loadReport.bootable
    }

    override fun stepFrame(
        btnMask: Int,
        rtcMult: Int,
        stayAwake: Boolean,
        wallRelSec: Double,
        outPixels: IntArray
    ): ByteArray {
        applyInputs(btnMask)
        val hasLink = linkPeer != null || externalUartBridge?.isUartHardwareConnected() == true
        if (hasLink) drainPendingPeerRx()
        if (stayAwake && (periph.pmu.deepSleepActive || periph.snsys.powerDownActive())) {
            periph.snsys.declencherReveil()
            periph.pmu.deepSleepActive = false
            periph.snsys.powerDownRequested = false
        }

        val lowPower = watchLowPowerMode
        if (isRunning) {
            val mult = rtcMult.coerceIn(1, 8)
            val baseFrameCycles = when {
                lowPower -> CYCLES_PER_FRAME
                isMyLab -> MYLAB_CYCLES_PER_FRAME
                else -> PARADISE_CYCLES_PER_FRAME
            }
            // Keep 1 Hz hardware RTC strictly accurate to real-world seconds regardless of CPU pacing
            periph.snsys.cyclesPerSecond = baseFrameCycles * 60L
            val targetCycles = baseFrameCycles * mult.toLong()
            val startCycles = cpu.cycles
            val budgetNs = when {
                lowPower -> WATCH_FRAME_BUDGET_NS
                isMyLab -> MYLAB_FRAME_BUDGET_NS
                else -> FRAME_BUDGET_NS
            }
            val chunkCycles = when {
                lowPower -> WATCH_CYCLES_PER_CHUNK
                isMyLab -> MYLAB_CYCLES_PER_CHUNK
                else -> CYCLES_PER_CHUNK
            }
            val deadlineNs = System.nanoTime() + budgetNs
            var chunks = 0

            while (chunks == 0 || ((cpu.cycles - startCycles) < targetCycles && System.nanoTime() < deadlineNs)) {
                val remainingCycles = (targetCycles - (cpu.cycles - startCycles)).coerceAtLeast(1L)
                val chunkCycleBudget = minOf(remainingCycles, chunkCycles * mult.toLong())
                val res = runChunk(chunkCycleBudget)
                chunks++
                if (hasLink) {
                    forwardPeerUart()
                    drainPendingPeerRx()
                }
                if (!lowPower || (chunks and 1) == 1) {
                    audio.sampleAfterChunk(
                        cycles = cpu.cycles,
                        bus = bus,
                        periph = periph,
                        edition = edition,
                        entrySp = loadReport.entrySp,
                        entryPc = loadReport.entryPc,
                        hasReport = true
                    )
                }
                if (!StepCode.isOk(res)) break
                if (chunks >= MAX_CHUNKS_PER_FRAME * mult) break
            }
        }

        if (hasLink) forwardPeerUart()
        audio.finishFrame(cpu.cycles, 1.0f / 60.0f)
        val shouldRender = !lowPower || ((watchFrameCounter++ and 1) == 0)
        if (shouldRender) {
            val pb = bus.pixBoard
            if (isPix && pb != null) {
                pb.renderArgb8888(bus.sram.data, bus.extRam, outPixels)
            } else if (periph.display.dirty || watchFrameCounter <= 2) {
                periph.display.renderArgb8888(outPixels)
                periph.display.dirty = false
            }
        }
        return EMPTY_AUDIO_EVENTS
    }

    override fun drainPcmSamples(): Pair<ShortArray, Int>? = audio.drainPcmSamples()

    override fun syncClock(
        year: Int,
        month: Int,
        day: Int,
        dow: Int,
        hour24: Int,
        minute: Int,
        second: Int
    ) {
        if (isPix) {
            bus.pixBoard?.syncClock(year, month, day, hour24, minute, second)
            return
        }
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        cal.clear()
        cal.set(year, (month - 1).coerceIn(0, 11), day.coerceIn(1, 31), hour24.coerceIn(0, 23), minute.coerceIn(0, 59), second.coerceIn(0, 59))
        val nowEpoch = cal.timeInMillis / 1000L
        val curSnsys = periph.snsys.secondes.toLong() and 0xFFFF_FFFFL
        if (lastSyncEpochSec >= 0L) {
            val wallDelta = nowEpoch - lastSyncEpochSec
            // Subtract seconds already ticked live by periph.snsys so we NEVER double-count live play time!
            val alreadyTicked = if (lastSyncSnsysSec >= 0L && curSnsys >= lastSyncSnsysSec) {
                curSnsys - lastSyncSnsysSec
            } else {
                0L
            }
            val offlineGap = wallDelta - alreadyTicked
            // Only apply genuine offline / pause / save-reload gaps (>5s forward or >30s backward)
            if (offlineGap in 6L..(5L * 365L * 86400L)) {
                val secU = (curSnsys + offlineGap).coerceAtMost(0xFFFF_FFFFL)
                periph.snsys.secondes = secU.toInt()
                periph.snsys.reste = 0L
                val alarm = periph.snsys.readReg(SnSysRegisters.ALARME)
                val status = periph.snsys.readReg(SnSysRegisters.STATUT_ALARME)
                val armed = (status and SnSysRegisters.ALARME_ARMEE) != 0
                if (armed && alarm != 0 && secU > (alarm.toLong() and 0xFFFF_FFFFL)) {
                    periph.snsys.declencherReveil()
                }
            } else if (offlineGap < -30L && offlineGap >= -86400L) {
                val secU = (curSnsys + offlineGap).coerceAtLeast(0L)
                periph.snsys.secondes = secU.toInt()
                periph.snsys.reste = 0L
            }
        }
        // Align Paradise's 12-byte u16[6] SRAM calendar struct on initial sync / resume
        val patchedSram = syncParadiseSramCalendar(year, month, day, hour24, minute, second)
        if (lastSyncEpochSec < 0L && patchedSram == 0 && periph.snsys.secondes == 0) {
            // Cold boot before SRAM calendar is populated: seed hardware seconds to time-of-day
            val todSec = hour24.coerceIn(0, 23) * 3600 + minute.coerceIn(0, 59) * 60 + second.coerceIn(0, 59)
            periph.snsys.secondes = todSec
            periph.snsys.reste = 0L
        }
        lastSyncEpochSec = nowEpoch
        lastSyncSnsysSec = periph.snsys.secondes.toLong() and 0xFFFF_FFFFL
    }

    override fun needsCalendarResync(
        year: Int,
        month: Int,
        day: Int,
        hour24: Int,
        minute: Int,
        second: Int
    ): Boolean {
        // Once synced on boot/resume/load, let hardware snsys.secondes tick naturally at 1 Hz.
        // Never scan SRAM for static hatch/birthday dates every 10s (that previously triggered rapid clock jumps!).
        return !isPix && lastSyncEpochSec < 0L && cpu.cycles >= 1_000_000L
    }

    private fun readU16Le(ram: ByteArray, offset: Int): Int =
        (ram[offset].toInt() and 0xFF) or ((ram[offset + 1].toInt() and 0xFF) shl 8)

    private fun writeU16Le(ram: ByteArray, offset: Int, value: Int) {
        ram[offset] = (value and 0xFF).toByte()
        ram[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    /**
     * Scans Paradise's SRAM for its 12-byte little-endian `u16[6]` calendar struct
     * (`[year, month, day, hour, minute, second]`, proven in `infinition/capybara/examples/time_replay_probe.rs`)
     * at 2-byte alignment and aligns both date and time safely without touching unrelated game data.
     */
    private fun syncParadiseSramCalendar(
        year: Int,
        month: Int,
        day: Int,
        hour24: Int,
        minute: Int,
        second: Int
    ): Int {
        val ram = bus.sram.data
        if (ram.size < 12 || cpu.cycles < 1_000_000L) return 0
        val yr = year.coerceIn(2020, 2099)
        val mo = month.coerceIn(1, 12)
        val dy = day.coerceIn(1, 31)
        val hr = hour24.coerceIn(0, 23)
        val mn = minute.coerceIn(0, 59)
        val sc = second.coerceIn(0, 59)
        var patched = 0
        var i = 0
        val lim = ram.size - 12
        while (i <= lim) {
            val ry = readU16Le(ram, i)
            if (ry in 2020..2099) {
                val rmo = readU16Le(ram, i + 2)
                val rdy = readU16Le(ram, i + 4)
                val rhr = readU16Le(ram, i + 6)
                val rmn = readU16Le(ram, i + 8)
                val rsc = readU16Le(ram, i + 10)
                if (rmo in 1..12 && rdy in 1..31 && rhr in 0..23 && rmn in 0..59 && rsc in 0..59) {
                    writeU16Le(ram, i, yr)
                    writeU16Le(ram, i + 2, mo)
                    writeU16Le(ram, i + 4, dy)
                    writeU16Le(ram, i + 6, hr)
                    writeU16Le(ram, i + 8, mn)
                    writeU16Le(ram, i + 10, sc)
                    patched++
                    i += 12
                    continue
                }
            }
            i += 2
        }
        return patched
    }

    override fun setDialEvent(delta: Int, pressed: Boolean) {
        dialPressed = pressed
        if (delta != 0 && !isMyLab) {
            periph.gpio.stepDial(delta)
            val steps = abs(delta).coerceAtMost(8)
            synchronized(encoderPhases) {
                for (s in 0 until steps) {
                    if (delta > 0) {
                        // Forward Gray quadrature: (0,1), (0,0), (1,0), (1,1)
                        encoderPhases.addLast(0b10)
                        encoderPhases.addLast(0b00)
                        encoderPhases.addLast(0b01)
                        encoderPhases.addLast(0b11)
                    } else {
                        // Reverse Gray quadrature: (1,0), (0,0), (0,1), (1,1)
                        encoderPhases.addLast(0b01)
                        encoderPhases.addLast(0b00)
                        encoderPhases.addLast(0b10)
                        encoderPhases.addLast(0b11)
                    }
                }
            }
        }
    }

    override fun setLinkPeer(peer: KotlinColorCore?) {
        val changed = linkPeer !== peer
        linkPeer = peer
        if (changed && peer != null) {
            periph.uart.viderLaLigne()
            synchronized(uartRxLock) {
                pendingPeerRx.clear()
            }
        }
    }

    fun setExternalUartBridge(bridge: com.brickemupy.android.cores.ExternalUartBridge?) {
        externalUartBridge = bridge
        if (bridge != null && bridge.isUartHardwareConnected()) {
            periph.uart.viderLaLigne()
        }
    }

    override fun receiveUartBytes(data: ByteArray) {
        if (data.isEmpty()) return
        synchronized(uartRxLock) {
            pendingPeerRx.addLast(data.copyOf())
        }
    }

    override fun exportStateBytes(): ByteArray? {
        return runCatching {
            val baos = ByteArrayOutputStream(256 * 1024)
            val out = DataOutputStream(baos)
            out.write(STATE_MAGIC)
            out.writeInt(STATE_VERSION)
            out.writeBoolean(isRunning)
            out.writeInt(veilleWfiVu)
            out.writeLong(lastSyncEpochSec)
            cpu.writeState(out)
            bus.writeState(out)
            periph.writeState(out)
            out.writeBoolean(isPix)
            if (isPix) {
                bus.pixBoard?.writeState(out)
                out.writeInt(bus.extRam.size)
                out.write(bus.extRam)
            }
            out.flush()
            baos.toByteArray()
        }.getOrNull()
    }

    override fun importStateBytes(stateBytes: ByteArray): Boolean {
        if (stateBytes.size < STATE_MAGIC.size + 4) return false
        return runCatching {
            val inp = DataInputStream(ByteArrayInputStream(stateBytes))
            val magic = ByteArray(STATE_MAGIC.size)
            inp.readFully(magic)
            if (!magic.contentEquals(STATE_MAGIC)) return false
            val version = inp.readInt()
            if (version != 1 && version != STATE_VERSION) return false

            isRunning = inp.readBoolean()
            veilleWfiVu = inp.readInt()
            lastSyncEpochSec = inp.readLong()
            cpu.readState(inp, includeExtendedNvic = (version >= 2))
            bus.readState(inp)
            periph.readState(inp)
            lastSyncSnsysSec = periph.snsys.secondes.toLong() and 0xFFFF_FFFFL
            if (inp.available() >= 1) {
                val savedPix = inp.readBoolean()
                if (savedPix && isPix) {
                    bus.pixBoard?.readState(inp)
                    val extLen = inp.readInt()
                    if (extLen == bus.extRam.size) {
                        inp.readFully(bus.extRam)
                    }
                }
            }
            audio.reset(cpu.cycles)
            periph.display.dirty = true
            attenteTe = null
            synchronized(encoderPhases) {
                encoderPhases.clear()
            }
            true
        }.getOrDefault(false)
    }

    override fun flushSave(savPath: String?): Boolean {
        val targetPath = savPath?.takeIf { it.isNotBlank() } ?: defaultSavPath ?: return false
        return runCatching {
            val encoded = encodeTamaSave()
            val target = File(targetPath)
            target.parentFile?.mkdirs()
            val tmp = File("${target.absolutePath}.tmp")
            tmp.writeBytes(encoded)
            if (!tmp.renameTo(target)) {
                target.writeBytes(encoded)
                tmp.delete()
            }
            revisionEcrite = bus.flash.revision
            true
        }.getOrDefault(false)
    }

    override fun destroy() {
        linkPeer = null
        synchronized(uartRxLock) {
            pendingPeerRx.clear()
        }
        synchronized(encoderPhases) {
            encoderPhases.clear()
        }
    }

    // -------------------------------------------------------------------------
    // Input, Sleep/Wake, TE Skip, and Execution Chunk Loop
    // -------------------------------------------------------------------------

    private fun inputPin(id: Int): Int {
        if (isPix) {
            return when (id) {
                BOUTON_A -> 0x20
                BOUTON_B -> 0x21
                BOUTON_C -> 0x22
                else -> 0xFF
            }
        }
        if (!isMyLab) return id
        return when (id) {
            BOUTON_A -> 0x1F
            BOUTON_B -> 0x1E
            BOUTON_C -> 0x1D
            else -> id
        }
    }

    private fun portOf(id: Int): GpioPort? = when (id ushr 4) {
        0 -> periph.port0
        1 -> periph.port1
        2 -> periph.port2
        else -> null
    }

    private fun appuyer(id: Int) {
        val pinId = inputPin(id)
        if (pinId == 0xFF) return
        if (!isPix && reveillerParBroche()) return
        if (isPix) {
            portOf(pinId)?.relacher(pinId and 0xF) // Pix buttons are active-high
        } else {
            portOf(pinId)?.appuyer(pinId and 0xF)
        }
    }

    private fun relacher(id: Int) {
        val pinId = inputPin(id)
        if (pinId == 0xFF) return
        if (isPix) {
            portOf(pinId)?.appuyer(pinId and 0xF) // Pix buttons idle low
        } else {
            portOf(pinId)?.relacher(pinId and 0xF)
        }
    }

    private fun enVeilleProfonde(): Boolean =
        periph.pmu.deepSleepActive || periph.snsys.powerDownActive()

    private fun reveillerParBroche(): Boolean {
        if (!enVeilleProfonde()) return false
        periph.snsys.declencherReveil()
        periph.pmu.declencherReveilBroche()
        periph.snsys.reveilDemande = false
        reset()
        isRunning = true
        return true
    }

    private fun reveilMateriel(): Boolean {
        if (!periph.snsys.reveilDemande) return false
        periph.snsys.reveilDemande = false
        if (!enVeilleProfonde()) return false
        reset()
        isRunning = true
        return true
    }

    private fun applyInputs(btnMask: Int) {
        val btnA = (btnMask and 1) != 0
        val btnB = (btnMask and 2) != 0
        val btnC = (btnMask and 4) != 0
        val btnDial = dialPressed || ((btnMask and 8) != 0)

        val nextPhase: Int
        val hasDialActivity: Boolean
        synchronized(encoderPhases) {
            hasDialActivity = encoderPhases.isNotEmpty()
            nextPhase = if (hasDialActivity) encoderPhases.removeFirst() else -1
        }

        val wakeRequested = btnA || btnB || btnC || btnDial || hasDialActivity
        if (wakeRequested && reveillerParBroche()) {
            synchronized(encoderPhases) { encoderPhases.clear() }
            relacher(BOUTON_A)
            relacher(BOUTON_B)
            relacher(BOUTON_C)
            relacher(BOUTON_MOLETTE)
            relacher(ENCODEUR_1)
            relacher(ENCODEUR_2)
            periph.gpio.btnA = false
            periph.gpio.btnB = false
            periph.gpio.btnC = false
            prevBtnMask = btnMask
            return
        }

        periph.gpio.btnA = btnA
        periph.gpio.btnB = btnB
        periph.gpio.btnC = btnC

        if (btnA) appuyer(BOUTON_A) else relacher(BOUTON_A)
        if (btnB) appuyer(BOUTON_B) else relacher(BOUTON_B)
        if (btnC) appuyer(BOUTON_C) else relacher(BOUTON_C)
        if (btnDial) appuyer(BOUTON_MOLETTE) else relacher(BOUTON_MOLETTE)

        if (nextPhase >= 0) {
            val ch1High = (nextPhase and 1) != 0
            val ch2High = (nextPhase and 2) != 0
            if (ch1High) relacher(ENCODEUR_1) else appuyer(ENCODEUR_1)
            if (ch2High) relacher(ENCODEUR_2) else appuyer(ENCODEUR_2)
        }
        prevBtnMask = btnMask
    }

    private fun actualiserAttenteTe() {
        val decalage = attenteTeDecalage ?: return
        val base = periph.xip.base
        val cur = attenteTe
        if (cur == null || cur.baseXip != base) {
            attenteTe = AttenteTe.placer(decalage, base)
        }
    }

    private fun attentePossible(): Boolean {
        if (periph.snsys.powerDownRequested || periph.pmu.deepSleepActive || veilleWfiVu >= 0) {
            return true
        }
        val te = attenteTe
        return te != null && te.boucle(cpu.regs.pc) >= 0
    }

    private fun sauterUneAttente(maxCycles: Int): Int {
        val sleepSkipped = sauterVeilleProfonde(maxCycles)
        if (sleepSkipped != 0) return sleepSkipped
        return sauterAttenteTe(maxCycles)
    }

    private fun sauterVeilleProfonde(maxCycles: Int): Int {
        if (!(periph.snsys.powerDownRequested || periph.pmu.deepSleepActive)) {
            if (veilleWfiVu >= 0) veilleWfiVu = -1
            return 0
        }
        val pc = cpu.regs.pc
        val packed = bus.fetchPairPacked(pc, periph)
        if (packed < 0L || (packed and 0xFFFFL).toInt() != WFI_OPCODE) {
            return 0
        }
        if (veilleWfiVu != pc) {
            veilleWfiVu = pc
            return 0
        }
        return cpu.laisserPasserVeille(periph, minOf(PLAFOND_ATTENTE, maxCycles.coerceAtLeast(1)))
    }

    private var attenteTeFlashRev: Long = -1L
    private var attenteTeValid: Boolean = false
    private val myLabCard: CapybaraMyLabSd? = if (isMyLab) {
        val romParent = File(romPath).parentFile
        val sdDir = romParent?.let { File(it, "mylab_sd").takeIf { d -> d.isDirectory } }
        CapybaraMyLabSd.create(sdDir)
    } else null

    private fun sauterAttenteTe(maxCycles: Int): Int {
        val attente = attenteTe ?: return 0
        val mode = attente.boucle(cpu.regs.pc)
        if (mode < 0) return 0
        val decalage = attenteTeDecalage ?: return 0
        val tePin = if (isMyLab) 12 else GpioPort.TE_PIN
        val tePinId = if (isMyLab) 0x1C else 0x1A
        val rev = bus.flash.revision
        if (rev != attenteTeFlashRev) {
            attenteTeFlashRev = rev
            attenteTeValid = AttenteTe.correspond(bus.flash.data, decalage, tePinId)
        }
        if (!attenteTeValid) return 0
        val port = periph.port1
        if ((port.direction and (1 shl tePin)) != 0 ||
            !port.hasPeriodique || port.periodiquePin != tePin
        ) {
            return 0
        }
        val tantQueHaut = mode == 1
        val mask = 1 shl tePin
        return cpu.laisserPasserTe(periph, minOf(PLAFOND_ATTENTE, maxCycles.coerceAtLeast(1)), mask, tantQueHaut)
    }

    /**
     * Exact Kotlin port of `capybara/src/emulator/mod.rs:step_my_lab_card`:
     * Serves MyLab bootloader & game block-device calls (`Ioctl`, `Ready`, `Read`, `Write`).
     */
    private fun stepMyLabCard(): Boolean {
        val card = myLabCard ?: return false
        if (!periph.display.myLab || !periph.xip.isEnabled()) return false
        val pc = cpu.regs.pc
        val base = periph.xip.base
        val callKind: Int // 1=Ioctl, 2=Ready, 3=Read, 4=Write
        val sig: ByteArray
        when {
            (base == 0x6001_1000 && pc == 0x1000_9110) || (base == 0x6011_1000 && pc == 0x1000_F348) -> {
                callKind = 1; sig = MYLAB_SIG_IOCTL
            }
            base == 0x6001_1000 && pc == 0x1000_914C -> {
                callKind = 2; sig = MYLAB_SIG_READY_A
            }
            base == 0x6001_1000 && pc == 0x1000_9150 -> {
                callKind = 2; sig = MYLAB_SIG_READY_B
            }
            base == 0x6011_1000 && pc == 0x1000_F388 -> {
                callKind = 2; sig = MYLAB_SIG_READY_C
            }
            (base == 0x6001_1000 && pc == 0x1000_9178) || (base == 0x6011_1000 && pc == 0x1000_F3B0) -> {
                callKind = 3; sig = MYLAB_SIG_RW
            }
            base == 0x6001_1000 && pc == 0x1000_9194 -> {
                callKind = 4; sig = MYLAB_SIG_RW
            }
            else -> return false
        }
        val start = periph.xip.flashOffset(pc - 0x1000_0000)
        if (!SonixLoadTable.startsWith(bus.flash.data, start, sig)) return false
        val lr = cpu.regs.lr
        if ((lr and 1) == 0) return false
        val r0 = cpu.regs.getReg(0)
        val r1 = cpu.regs.getReg(1)
        val r2 = cpu.regs.getReg(2)
        val status = when (callKind) {
            1 -> {
                if (r0 == 1) {
                    val off = r1 - MemoryMap.SRAM_BASE
                    if (off >= 0 && off + 8 <= bus.sram.data.size) {
                        val sc = card.sectorCount().toLong() and 0xFFFF_FFFFL
                        for (i in 0 until 8) {
                            bus.sram.data[off + i] = ((sc ushr (i * 8)) and 0xFFL).toByte()
                        }
                        0
                    } else 255
                } else 255
            }
            2 -> 0
            3 -> {
                val off = r0 - MemoryMap.SRAM_BASE
                val len = r2 * 512
                if (off >= 0 && len > 0 && off + len <= bus.sram.data.size && card.read(r1, bus.sram.data, off, len)) {
                    0
                } else 255
            }
            else -> 255 // read-only card
        }
        cpu.regs.setReg(0, status)
        cpu.regs.pc = lr and -2
        cpu.finishExecution(12, periph)
        return true
    }

    private fun runChunk(cycleBudget: Long): Int {
        actualiserAttenteTe()
        val pb = bus.pixBoard
        val te = attenteTe
        val w0 = te?.teteTantQueHaut ?: -1
        val w1 = te?.teteTantQueBas0 ?: -1
        val w2 = te?.teteTantQueBas1 ?: -1
        val hasMyLabCard = myLabCard != null
        val canFastBatch = (pb == null)
        val maxInstrPerChunk = when {
            watchLowPowerMode -> WATCH_INSTRUCTIONS_PER_CHUNK
            isMyLab -> MYLAB_INSTRUCTIONS_PER_CHUNK
            else -> INSTRUCTIONS_PER_CHUNK
        }
        val chunkStartCycles = cpu.cycles
        var executed = 0
        while (executed < maxInstrPerChunk) {
            val elapsedCycles = cpu.cycles - chunkStartCycles
            if (elapsedCycles >= cycleBudget) break
            val remCycles = (cycleBudget - elapsedCycles).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

            if (periph.snsys.reveilDemande && reveilMateriel()) {
                executed++
                continue
            }
            val pc = cpu.regs.pc
            // Fast-forward Paradise / MyLab PRAM busy-wait countdown loops (SUBS r0,#1; NOP; BPL -4) bounded by remCycles
            if (pc in 1 until MemoryMap.PRAM_SIZE) {
                val cdMaxInstr = minOf(maxInstrPerChunk - executed, (remCycles / 4).coerceAtLeast(3))
                val cdSteps = cpu.stepCountdown(bus, periph, cdMaxInstr)
                if (cdSteps > 0) {
                    executed += cdSteps
                    continue
                }
            }
            if (periph.snsys.powerDownRequested || periph.pmu.deepSleepActive || veilleWfiVu >= 0 ||
                (te != null && te.boucle(pc) >= 0)
            ) {
                val skipped = sauterUneAttente(remCycles)
                if (skipped != 0) {
                    executed += 16
                    continue
                }
            }
            if (hasMyLabCard && stepMyLabCard()) {
                executed++
                continue
            }
            if (canFastBatch && !cpu.nvic.resetRequested && !cpu.isHalted) {
                val batchBudget = minOf(maxInstrPerChunk - executed, remCycles.coerceAtLeast(1))
                val batchRes = cpu.executerDAffilee(
                    bus = bus,
                    periph = periph,
                    budget = batchBudget,
                    watch0 = w0,
                    watch1 = w1,
                    watch2 = w2,
                    myLabTraps = hasMyLabCard
                )
                if (batchRes > 0) {
                    executed += batchRes
                    continue
                } else if (batchRes < 0) {
                    isRunning = false
                    return batchRes
                }
            }
            if (pb != null && (cpu.cycles and 0x3FFL) < 8L) {
                pb.tick(cpu.cycles)
            }
            val res = cpu.step(bus, periph)
            if (res >= 0) {
                executed++
            } else {
                isRunning = false
                return res
            }
        }
        return executed
    }

    // -------------------------------------------------------------------------
    // Virtual UART Peer Linking
    // -------------------------------------------------------------------------

    private fun drainPendingPeerRx() {
        synchronized(uartRxLock) {
            while (pendingPeerRx.isNotEmpty()) {
                periph.uart.injectRxBytes(pendingPeerRx.removeFirst())
            }
        }
    }

    private fun forwardPeerUart() {
        val peer = linkPeer
        val hw = externalUartBridge?.takeIf { it.isUartHardwareConnected() }
        if (peer == null && hw == null) return
        if (periph.uart.hasTxOut()) {
            val bytes = periph.uart.drainHost()
            if (bytes.isNotEmpty()) {
                peer?.receiveUartBytes(bytes)
                hw?.onEmulatedUartTx(bytes)
            }
        }
    }

    // -------------------------------------------------------------------------
    // Paradise Battery Flag Fix & TAMASAVE v3 Flash Persistence (sauvegarde.rs)
    // -------------------------------------------------------------------------

    private fun sommeSauvegarde(pageOffset: Int): Int {
        var crc = 0
        for (i in 4 until TAILLE_PAGE_SAUVEGARDE) {
            crc = crc xor bus.flash.readU8(pageOffset + i)
            for (bit in 0 until 8) {
                crc = if ((crc and 1) != 0) ((crc ushr 1) xor POLYNOME_SAUVEGARDE) else (crc ushr 1)
            }
        }
        return crc and 0xFFFF
    }

    private fun remplacerLaPile() {
        for (page in PAGES_SAUVEGARDE) {
            val etat = bus.flash.readU8(page + 4)
            if ((etat and DRAPEAU_PILE_FAIBLE) == 0) continue
            bus.flash.writeU8(page + 4, etat and DRAPEAU_PILE_FAIBLE.inv())
            val somme = sommeSauvegarde(page)
            bus.flash.writeU8(page, somme and 0xFF)
            bus.flash.writeU8(page + 1, (somme ushr 8) and 0xFF)
            val comp = somme.inv() and 0xFFFF
            bus.flash.writeU8(page + 2, comp and 0xFF)
            bus.flash.writeU8(page + 3, (comp ushr 8) and 0xFF)
        }
    }

    private fun encodeTamaSave(): ByteArray {
        val dirty = bus.flash.dirtyPageIndices()
        val compteur = periph.snsys.secondes
        val compteurU = compteur.toLong() and 0xFFFF_FFFFL
        val alarme = if (compteurU == 0L) 0 else (compteurU - 1L).toInt()
        val statut = periph.snsys.readReg(SnSysRegisters.STATUT_ALARME) or SnSysRegisters.ALARME_ARMEE
        val sysRegs = periph.snsys.registresSorted().map { (off, v) ->
            when (off) {
                SnSysRegisters.ALARME -> off to alarme
                SnSysRegisters.STATUT_ALARME -> off to statut
                else -> off to v
            }
        }

        val baos = ByteArrayOutputStream(dirty.size * (MemoryMap.PAGE_FLASH + 8) + 64)
        fun writeU32Le(v: Int) {
            baos.write(v and 0xFF)
            baos.write((v ushr 8) and 0xFF)
            baos.write((v ushr 16) and 0xFF)
            baos.write((v ushr 24) and 0xFF)
        }
        fun writeU64Le(v: Long) {
            writeU32Le(v.toInt())
            writeU32Le((v ushr 32).toInt())
        }

        baos.write(TAMASAVE_MAGIC)
        writeU32Le(TAMASAVE_VERSION)
        writeU64Le(System.currentTimeMillis() / 1000L)
        writeU32Le(compteur)
        writeU32Le(alarme)
        writeU32Le(statut)
        writeU32Le(sysRegs.size)
        for ((off, v) in sysRegs) {
            writeU32Le(off)
            writeU32Le(v)
        }
        writeU32Le(dirty.size)
        for (page in dirty) {
            val start = page shl 12
            val len = minOf(MemoryMap.PAGE_FLASH, bus.flash.size - start)
            writeU32Le(page)
            writeU32Le(len)
            baos.write(bus.flash.data, start, len)
        }
        return baos.toByteArray()
    }

    private fun loadTamaSave(octets: ByteArray): Boolean {
        if (octets.size < 36) return false
        for (k in TAMASAVE_MAGIC.indices) {
            if (octets[k] != TAMASAVE_MAGIC[k]) return false
        }
        fun rd32(i: Int): Int = SonixLoadTable.rd32Le(octets, i)
        val version = rd32(8)
        if (version != TAMASAVE_VERSION) return false

        val horodatage = (rd32(12).toLong() and 0xFFFF_FFFFL) or ((rd32(16).toLong() and 0xFFFF_FFFFL) shl 32)
        val compteur = rd32(20)
        val alarme = rd32(24)
        val statutAlarme = rd32(28)
        val regCount = rd32(32)
        if (regCount < 0 || 36 + regCount * 8 + 4 > octets.size) return false

        val sysRegs = ArrayList<Pair<Int, Int>>(regCount)
        var i = 36
        for (r in 0 until regCount) {
            sysRegs.add(rd32(i) to rd32(i + 4))
            i += 8
        }
        if (i + 4 > octets.size) return false
        val pageCount = rd32(i)
        i += 4
        if (pageCount < 0) return false

        for (p in 0 until pageCount) {
            if (i + 8 > octets.size) return false
            val page = rd32(i)
            val len = rd32(i + 4)
            i += 8
            if (len < 0 || i + len > octets.size) return false
            val start = page shl 12
            if (start >= 0 && start < bus.flash.size) {
                val copyLen = minOf(len, bus.flash.size - start)
                System.arraycopy(octets, i, bus.flash.data, start, copyLen)
                bus.flash.markPageDirty(page)
            }
            i += len
        }

        // Restore console RTC advanced by elapsed wall-clock seconds
        if (horodatage != 0L || compteur != 0) {
            val nowSec = System.currentTimeMillis() / 1000L
            val elapsed = (nowSec - horodatage).coerceAtLeast(0L)
            val newSec = ((compteur.toLong() and 0xFFFF_FFFFL) + elapsed).coerceAtMost(0xFFFF_FFFFL)
            periph.snsys.secondes = newSec.toInt()
            periph.snsys.poserRegistres(sysRegs)
            periph.snsys.writeReg(SnSysRegisters.ALARME, alarme)
            periph.snsys.writeReg(SnSysRegisters.STATUT_ALARME, statutAlarme)
            val armed = (statutAlarme and SnSysRegisters.ALARME_ARMEE) != 0
            if (armed && alarme != 0 && newSec > (alarme.toLong() and 0xFFFF_FFFFL)) {
                periph.snsys.declencherReveil()
                periph.snsys.reveilDemande = false
            }
        }
        bus.flash.revision++
        lastSyncSnsysSec = periph.snsys.secondes.toLong() and 0xFFFF_FFFFL
        return true
    }

    companion object {
        // GPIO pin IDs matching capybara/src/emulator/mod.rs
        const val BOUTON_MOLETTE: Int = 0x08
        const val BOUTON_A: Int = 0x09
        const val BOUTON_C: Int = 0x0A
        const val BOUTON_B: Int = 0x0B
        const val ENCODEUR_1: Int = 0x20
        const val ENCODEUR_2: Int = 0x21

        private val PAGES_SAUVEGARDE = intArrayOf(0xEFE000, 0xEFF000)
        private const val TAILLE_PAGE_SAUVEGARDE: Int = 0x1000
        private const val POLYNOME_SAUVEGARDE: Int = 0xA001
        private const val DRAPEAU_PILE_FAIBLE: Int = 1 shl 3

        private const val CYCLES_PER_FRAME: Long = 1_600_000L // 96 MHz / 60 Hz baseline (Watch / reference)
        const val PARADISE_CYCLES_PER_FRAME: Long = 1_720_000L // Crisp 1.00x real-device pacing & pitch for Base Paradise
        const val MYLAB_CYCLES_PER_FRAME: Long = 1_840_000L // Tuned down from 2.56M (slightly fast) to authentic 1.00x My Lab pacing
        private const val CYCLES_PER_CHUNK: Long = 172_000L // 10 clean audio slices per 60 Hz frame
        private const val MYLAB_CYCLES_PER_CHUNK: Long = 460_000L // 4 clean audio slices per My Lab frame
        private const val WATCH_CYCLES_PER_CHUNK: Long = 800_000L // 2 slices/frame on Snapdragon Wear OS
        private const val INSTRUCTIONS_PER_CHUNK: Int = 48_000 // Prevents premature chunk exits that caused slight Base Paradise slowdown
        private const val MYLAB_INSTRUCTIONS_PER_CHUNK: Int = 128_000
        private const val WATCH_INSTRUCTIONS_PER_CHUNK: Int = 60_000
        private const val MAX_CHUNKS_PER_FRAME: Int = 128
        private const val FRAME_BUDGET_NS: Long = 28_000_000L // Clean headroom so Base Paradise hits 100% target every frame
        private const val MYLAB_FRAME_BUDGET_NS: Long = 30_000_000L
        private const val WATCH_FRAME_BUDGET_NS: Long = 28_000_000L // Clean watch frame pacing on Cortex-A53
        private const val PLAFOND_ATTENTE: Int = 65_536
        private const val WFI_OPCODE: Int = 0xBF30

        private val TAMASAVE_MAGIC = "TAMASAVE".toByteArray(Charsets.US_ASCII)
        private const val TAMASAVE_VERSION: Int = 3

        private val STATE_MAGIC = "CAPYSTAT".toByteArray(Charsets.US_ASCII)
        private const val STATE_VERSION: Int = 2

        private val EMPTY_AUDIO_EVENTS = ByteArray(0)

        private val MY_LAB_DRIVER = byteArrayOf(
            0x81.toByte(), 0xB0.toByte(), 0x49.toByte(), 0xF2.toByte(),
            0x04.toByte(), 0x00.toByte(), 0xC4.toByte(), 0xF2.toByte(),
            0x02.toByte(), 0x00.toByte(), 0x00.toByte(), 0x68.toByte(),
            0x18.toByte(), 0xB1.toByte(), 0xFF.toByte(), 0xE7.toByte()
        )
        private val MY_LAB_EXCLUDE = "PXMLABP1".toByteArray(Charsets.US_ASCII)
        private val MYLAB_SIG_IOCTL = byteArrayOf(
            0x80.toByte(), 0xB5.toByte(), 0x84.toByte(), 0xB0.toByte(),
            0x03.toByte(), 0x90.toByte(), 0x02.toByte(), 0x91.toByte(),
            0x03.toByte(), 0x98.toByte(), 0x01.toByte(), 0x28.toByte()
        )
        private val MYLAB_SIG_READY_A = byteArrayOf(
            0x00.toByte(), 0x20.toByte(), 0x70.toByte(), 0x47.toByte(),
            0x80.toByte(), 0xB5.toByte(), 0x82.toByte(), 0xB0.toByte()
        )
        private val MYLAB_SIG_READY_B = byteArrayOf(
            0x80.toByte(), 0xB5.toByte(), 0x82.toByte(), 0xB0.toByte(),
            0x03.toByte(), 0xF0.toByte(), 0x94.toByte(), 0xFF.toByte(),
            0x20.toByte(), 0xB9.toByte()
        )
        private val MYLAB_SIG_READY_C = byteArrayOf(
            0x80.toByte(), 0xB5.toByte(), 0x82.toByte(), 0xB0.toByte(),
            0x0E.toByte(), 0xF0.toByte(), 0x38.toByte(), 0xFC.toByte(),
            0x20.toByte(), 0xB9.toByte()
        )
        private val MYLAB_SIG_RW = byteArrayOf(
            0x80.toByte(), 0xB5.toByte(), 0x84.toByte(), 0xB0.toByte(),
            0x03.toByte(), 0x90.toByte(), 0x02.toByte(), 0x91.toByte(),
            0x01.toByte(), 0x92.toByte()
        )

        fun create(
            romPath: String,
            savPath: String,
            onProgress: ((percent: Int, message: String) -> Unit)? = null,
            forcePix: Boolean = false,
            forceMyLab: Boolean = false
        ): CapybaraColorCore? =
            create(romPath, savPath, null, onProgress, forcePix, forceMyLab)

        fun create(
            romPath: String,
            savPath: String,
            deviceKey: Int?,
            onProgress: ((percent: Int, message: String) -> Unit)? = null,
            forcePix: Boolean = false,
            forceMyLab: Boolean = false
        ): CapybaraColorCore? {
            val romFile = File(romPath)
            if (!romFile.isFile || romFile.length() < 8L) return null
            val romBytes = runCatching { romFile.readBytes() }.getOrNull() ?: return null

            val bus = MemoryBus()
            val report = FirmwareLoader.loadFlashBytes(bus, romBytes, romPath, deviceKey, onProgress)
            if (!report.bootable) return null

            val looksLikePix = forcePix || (
                !forceMyLab &&
                    !report.encrypted &&
                    romBytes.size <= (8 shl 20) &&
                    SonixLoadTable.startsWith(romBytes, 0, SonixLoadTable.MAGICS[0])
                )
            val isMyLab = !looksLikePix && (
                forceMyLab || (
                    SonixLoadTable.startsWith(bus.flash.data, 0x11000, MY_LAB_DRIVER) &&
                        !SonixLoadTable.startsWith(bus.flash.data, 0x19D100, MY_LAB_EXCLUDE)
                    )
                )
            val edition = CapybaraEdition.fromFilename(romPath)

            val core = CapybaraColorCore(
                romPath = romPath,
                defaultSavPath = savPath.takeIf { it.isNotBlank() },
                edition = edition,
                bus = bus,
                loadReport = report,
                isMyLab = isMyLab,
                isPix = looksLikePix
            )
            core.finishInit(savPath)
            return core
        }
    }
}
