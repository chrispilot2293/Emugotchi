package com.brickemupy.android.cores.s1c33

import com.brickemupy.android.cores.KotlinAudioBatchBuilder
import com.brickemupy.android.cores.KotlinColorCore
import java.io.File
import java.io.FileInputStream

/**
 * Pure Kotlin (ART) implementation of the S1C33 Color Tamagotchi emulator (`tamaemu`, GPL-3.0).
 *
 * Supports all 8 S1C33 color handhelds:
 * - Tamagotchi Plus Color (`plus_color` / `plus-color`)
 * - Tamagotchi Plus Color Hexagontchi (`hexagontchi` / `plus-color-hexa`)
 * - Tamagotchi iD (`id`)
 * - Tamagotchi iD Melody (`id_melody` / `id-melody`)
 * - Tamagotchi iD L (`idl`)
 * - Tamagotchi P's (`ps`, including Virtual Deco Pierce / GD25Q20 SPI Deco Pierce attachment)
 * - Tamagotchi 4U (`4u-plain`) & 4U+ (`4u` / `4u_plus`) with PN512 NFC touch spots, phone target,
 *   and live peer-to-peer NFC linking
 */
class S1C33ColorCore private constructor(
    private val state: S1C33State,
    private val savPath: String
) : KotlinColorCore {

    companion object {
        private val TAMAGO_MAGIC = byteArrayOf(0x54, 0x41, 0x4D, 0x41, 0x47, 0x4F)

        /**
         * Creates an initialized [S1C33ColorCore] for [deviceKey], loading the ROM from [romPath]
         * and overlaying any existing `.sav` / `.tamasave` flash save from [savPath].
         */
        fun create(deviceKey: String, romPath: String, savPath: String): S1C33ColorCore? {
            val profile = S1C33Devices.find(deviceKey) ?: return null
            val romFile = File(romPath)
            if (!romFile.isFile) return null

            val state = S1C33State(profile)
            state.rom.fill(0xFF.toByte())
            val got = runCatching {
                FileInputStream(romFile).use { fis ->
                    var total = 0
                    while (total < profile.romSize) {
                        val n = fis.read(state.rom, total, profile.romSize - total)
                        if (n <= 0) break
                        total += n
                    }
                    total
                }
            }.getOrDefault(0)
            if (got < 65536) return null

            if (savPath.isNotBlank()) {
                S1C33Save.loadSavIntoState(state, savPath)
            }

            val core = S1C33ColorCore(state, savPath)
            core.reset()
            return core
        }
    }

    private val periph = S1C33Periph(state)
    private val mem = S1C33Mem(state, periph)
    private val cpu = S1C33Cpu(state, mem)
    private val audioBuilder = KotlinAudioBatchBuilder(64)

    // Cycle-exact 44.1 kHz piezo PCM synthesizer (exact port of tamaemu/src/main.c:1352-1392)
    private var pcmCycles: Long = 0L
    private var pcmEvRead: Int = 0
    private var pcmPhase: Double = 0.0
    private var pcmFrac: Double = 0.0
    private var pcmCurOn: Boolean = false
    private var pcmCurFreq: Double = 0.0
    private var pcmEnv: Double = 0.0
    private var pendingPcm: ShortArray? = null

    override val panelWidth: Int = S1C33Consts.PANEL_W
    override val panelHeight: Int = S1C33Consts.PANEL_H
    override val coreTag: String = "s1c33-${state.dev.name}"

    @Volatile
    private var watchLowPowerMode: Boolean = false
    private var watchFrameCounter: Int = 0

    override val isDisplayAwake: Boolean
        get() = state.lcd.sleepOut && state.lcd.dispOn

    override fun setWatchLowPowerMode(enabled: Boolean) {
        watchLowPowerMode = enabled
    }

    override fun reset() {
        cpu.reset()
        state.toneEvR = state.toneEvW
        pcmCycles = state.cycles
        pcmEvRead = state.toneEvW
        pcmPhase = 0.0
        pcmFrac = 0.0
        pcmCurOn = false
        pcmCurFreq = 0.0
        pcmEnv = 0.0
        pendingPcm = null
        audioBuilder.clear()
    }

    override val supportsLockstepSlices: Boolean = true
    override val needsFineLockstepSlices: Boolean
        get() = (state.dev.nfcPn512 && state.linkPeer != null) ||
            state.dev.irGpio || state.dev.supportsGpioIr && (
            state.irgTxBurst != 0 || state.irgRxHave != 0 || state.irgRxMarking != 0 ||
                state.link.irgRxPending() || (state.emuSecs - state.irActiveAt) < 1.5
            )
    private var sliceFrameStartCyc: Long = 0L

    override fun beginSlicedFrame() {
        sliceFrameStartCyc = state.cycles
    }

    override fun stepTimeSlice(
        sliceSecs: Double,
        btnMask: Int,
        rtcMult: Int,
        stayAwake: Boolean
    ) {
        val dev = state.dev
        state.rtcMult = rtcMult.coerceIn(1, 600)
        state.stayAwake = stayAwake

        val startCyc = state.cycles
        val targetEmuSecs = state.emuSecs + sliceSecs
        val maxSliceCycles = (state.activeMclkHz() * sliceSecs).toLong().coerceIn(256L, 1_500_000L)
        val maxCyc = startCyc + maxSliceCycles
        val mask = btnMask and 0x07

        periph.buttons(mask)

        val keepSleepClear = (state.stayAwake || (state.rtcMult > 1 && dev.wakePressLost)) && dev.hasSleepFlag
        val sleepOff = dev.sleepFlag - dev.a0ramBase
        val baseQuantum = if (watchLowPowerMode) 1024L else 256L

        while (state.emuSecs < targetEmuSecs && state.cycles < maxCyc && !state.stopped) {
            cpu.step()
            if (keepSleepClear) {
                state.a0ram[sleepOff] = 0
            }
            val elapsed = state.cycles - state.lastTick
            val tickQuantum = if (state.irgTxBurst != 0 || state.irgRxHave != 0 || state.irgRxMarking != 0) 32L else baseQuantum
            if (elapsed >= tickQuantum) {
                periph.tick(elapsed.toInt())
                state.lastTick = state.cycles
                periph.buttons(mask)
            }
        }
        val rem = state.cycles - state.lastTick
        if (rem > 0L) {
            periph.tick(rem.toInt())
            state.lastTick = state.cycles
        }
    }

    override fun finishSlicedFrame(wallRelSec: Double, outPixels: IntArray): ByteArray {
        val startCyc = sliceFrameStartCyc
        if (!watchLowPowerMode || ((watchFrameCounter++ and 1) == 0)) {
            state.lcd.render(state.stayAwake, outPixels)
        }

        // 1. Render cycle-stamped T0 piezo events into crisp, distortion-free 44.1 kHz 16-bit PCM
        val mclk = state.activeMclkHz().coerceAtLeast(32768.0)
        pendingPcm = renderPiezoPcm(mclk)

        // 2. Also emit compact square-wave AudioEngine packets for Wear OS live mirror speaker routing
        if (state.toneEvR != state.toneEvW) {
            val pending = state.toneEvW - state.toneEvR
            if (pending > S1C33Consts.TONE_EV_N) {
                state.toneEvR = state.toneEvW - S1C33Consts.TONE_EV_N
            }
            while (state.toneEvR != state.toneEvW) {
                val idx = state.toneEvR and (S1C33Consts.TONE_EV_N - 1)
                state.toneEvR++
                val evCyc = state.toneEvCyc[idx]
                val evFreq = state.toneEvFreq[idx].toDouble()
                val evOn = state.toneEvOn[idx].toInt() != 0

                val dt = if (evCyc >= startCyc) {
                    ((evCyc - startCyc).toDouble() / mclk).coerceIn(0.0, 0.05)
                } else {
                    0.0
                }
                val goalSec = wallRelSec + dt
                if (evOn && evFreq in 20.0..20000.0) {
                    audioBuilder.emitTone(
                        channel = 0,
                        freq = evFreq,
                        amplitude = 0.65,
                        goalTimeSec = goalSec,
                        durationSec = 0.0,
                        noise = false,
                        square = true
                    )
                } else {
                    audioBuilder.emitStop(channel = 0, goalTimeSec = goalSec)
                }
            }
        }
        return audioBuilder.drain()
    }

    override fun stepFrame(
        btnMask: Int,
        rtcMult: Int,
        stayAwake: Boolean,
        wallRelSec: Double,
        outPixels: IntArray
    ): ByteArray {
        beginSlicedFrame()
        stepTimeSlice(1.0 / 60.0, btnMask, rtcMult, stayAwake)
        return finishSlicedFrame(wallRelSec, outPixels)
    }

    private fun renderPiezoPcm(mclk: Double): ShortArray? {
        val sampleRate = 44100.0
        val maxSamples = 2048
        if (pcmCycles == 0L || (state.cycles - pcmCycles).toDouble() > mclk * 0.25 ||
            (state.toneEvW - pcmEvRead) > S1C33Consts.TONE_EV_N
        ) {
            pcmCycles = state.cycles
            while (pcmEvRead < state.toneEvW) {
                val idx = pcmEvRead and (S1C33Consts.TONE_EV_N - 1)
                pcmCurOn = state.toneEvOn[idx].toInt() != 0
                pcmCurFreq = state.toneEvFreq[idx].toDouble()
                pcmEvRead++
            }
            return null
        }

        val buf = ShortArray(maxSamples)
        var n = 0
        val rampStep = 1.0 / 64.0 // ~1.45 ms anti-click attack/release envelope
        while (pcmCycles < state.cycles && n < maxSamples) {
            var next = state.cycles
            if (pcmEvRead < state.toneEvW) {
                val idx = pcmEvRead and (S1C33Consts.TONE_EV_N - 1)
                val evCyc = state.toneEvCyc[idx]
                if (evCyc <= pcmCycles) {
                    pcmCurOn = state.toneEvOn[idx].toInt() != 0
                    pcmCurFreq = state.toneEvFreq[idx].toDouble()
                    pcmEvRead++
                    continue
                }
                if (evCyc < next) next = evCyc
            }
            val smp = (next - pcmCycles).toDouble() * sampleRate / mclk + pcmFrac
            var k = smp.toInt()
            pcmFrac = smp - k
            if (k > maxSamples - n) {
                k = maxSamples - n
                pcmFrac = 0.0
            }
            val active = pcmCurOn && pcmCurFreq in 20.0..20000.0
            val phaseInc = if (active) pcmCurFreq / sampleRate else 0.0
            for (i in 0 until k) {
                if (active) {
                    if (pcmEnv < 1.0) pcmEnv = (pcmEnv + rampStep).coerceAtMost(1.0)
                    pcmPhase += phaseInc
                    if (pcmPhase >= 1.0) pcmPhase -= 1.0
                    val raw = if (pcmPhase < 0.5) 12000.0 else -12000.0
                    buf[n++] = (raw * pcmEnv).toInt().toShort()
                } else if (pcmEnv > 0.0) {
                    pcmEnv = (pcmEnv - rampStep).coerceAtLeast(0.0)
                    val raw = if (pcmPhase < 0.5) 12000.0 else -12000.0
                    buf[n++] = (raw * pcmEnv).toInt().toShort()
                } else {
                    buf[n++] = 0
                }
            }
            pcmCycles = next
        }
        return if (n > 0) buf.copyOf(n) else null
    }

    override fun drainPcmSamples(): Pair<ShortArray, Int>? {
        val out = pendingPcm ?: return null
        pendingPcm = null
        return out to 44100
    }

    override fun syncClock(
        year: Int,
        month: Int,
        day: Int,
        dow: Int,
        hour24: Int,
        minute: Int,
        second: Int
    ) {
        periph.syncClock(year, month, day, dow, hour24, minute, second)
    }

    override fun needsCalendarResync(year: Int, month: Int, day: Int, hour24: Int, minute: Int, second: Int): Boolean =
        periph.needsCalendarResync(year, month, day, hour24, minute, second)

    override fun setNfcTouch(on: Boolean) {
        if (state.dev.nfcPn512) {
            val peer = state.linkPeer
            if (peer != null) {
                // Linked 4U <-> 4U+ BUMP: pulse clean external NFC field-edge wake on both units
                if (on) {
                    periph.nfcFieldEdge()
                    peer.receiveNfcPayload(byteArrayOf(0xFF.toByte(), 0x42, 0x55, 0x4D, 0x50))
                }
            } else if (on && !state.tn4u.cardArmed && !state.tn4u.peerArmed && state.nfcVPeer == null) {
                // Trigger TamaNest native 4U/4U+ BUMP cleanly without colliding with Touch Spot probe
                state.tn4u.requestBump()
            } else {
                state.pn512.probeSet(on)
            }
        }
    }

    override fun attachVdp(vdpBytes: ByteArray?): Boolean =
        state.vdp.attach(state, vdpBytes)

    override fun hasVdpAttached(): Boolean =
        state.vdp.attached

    override fun setLinkPeer(peer: KotlinColorCore?) {
        state.linkPeer = peer
        if (peer == null) {
            state.link.reset()
        } else if (state.dev.nfcPn512) {
            state.tn4u.reset()
            state.link.reset()
        }
    }

    override fun setExternalIrBridge(bridge: com.brickemupy.android.cores.ExternalIrBridge?) {
        periph.externalIrBridge = bridge
        state.irFast = (bridge?.isIrHardwareConnected() == true && !state.dev.irGpio && !state.dev.nfcPn512)
    }

    /** Internal access for TamaModsManager (Ezgotchi +9,999 GP / Tap to Pet / .tmod patches). */
    internal fun getS1C33State(): S1C33State = state
    internal fun getS1C33Mem(): S1C33Mem = mem

    override fun receiveIrBytes(data: ByteArray) {
        state.link.enqueueRxBytes(data)
    }

    override fun receiveGpioIrBytes(data: ByteArray) {
        state.link.enqueueGpioIrBytes(data)
    }

    override fun receiveNfcPayload(data: ByteArray) {
        if (!state.dev.nfcPn512 || data.isEmpty()) return
        // Control commands from 4U/4U+ UI sheet
        if (data.contentEquals(S1C33Tn4u.CMD_BUMP)) {
            val peer = state.linkPeer
            if (peer != null) {
                // Linked dual-4U BUMP: pulse external NFC field-edge IRQ on both units without touching R_DIVIRQ
                periph.nfcFieldEdge()
                peer.receiveNfcPayload(byteArrayOf(0xFF.toByte(), 0x42, 0x55, 0x4D, 0x50))
            } else {
                state.tn4u.requestBump()
            }
            return
        }
        if (data.contentEquals(S1C33Tn4u.CMD_SPOT_ON)) {
            state.tn4u.clearAll()
            state.nfcVPeer = null
            state.pn512.probeSet(true)
            return
        }
        if (data.contentEquals(S1C33Tn4u.CMD_SPOT_OFF)) {
            state.pn512.probeSet(false)
            return
        }
        if (data.contentEquals(S1C33Tn4u.CMD_CLEAR)) {
            state.tn4u.clearAll()
            state.nfcVPeer = null
            state.pn512.probeSet(false)
            return
        }
        // Virtual BUMP field-edge wake signal from linked peer 4U / 4U+
        if (data.size == 5 && data[0] == 0xFF.toByte() && data[1] == 0x42.toByte() && data[2] == 0x55.toByte()) {
            periph.nfcFieldEdge()
            return
        }
        // TamaNest TC01 Touch Card binary -> stage ISO 14443-4 / APDU card target
        if (S1C33Tn4u.isTc01TouchCard(data)) {
            state.nfcVPeer = null
            state.pn512.probeSet(false)
            state.tn4u.stageTouchCard(data)
            return
        }
        // Raw NDEF message -> stage TamaNest NFC-DEP/LLCP 1.1 SNEP peer
        if (data.size >= 16 && S1C33Tn4u.isValidNdef(data)) {
            state.nfcVPeer = null
            state.pn512.probeSet(false)
            state.tn4u.stageNdefPeer(data)
            return
        }
        // TAMAGO item download blob -> arm in-process 4U phone NFC-DEP/LLCP/SNEP target
        if (data.size >= 0x60 && isTamagoHeader(data)) {
            state.tn4u.clearAll()
            state.nfcVPeer = S1C33NfcPeer(data)
            periph.nfcFieldEdge()
            return
        }
        // .jpeg / .jpg Touch Card container -> extract embedded TC01 / TAMAGO / NDEF cleanly
        if (data.size >= 0x80 && (data[0].toInt() and 0xFF) == 0xFF && (data[1].toInt() and 0xFF) == 0xD8) {
            val extracted = S1C33Tn4u.extractTouchCardPayload(data)
            if (extracted != null) {
                when (extracted.kind) {
                    S1C33Tn4u.TouchCardPayloadKind.TC01 -> {
                        state.nfcVPeer = null
                        state.pn512.probeSet(false)
                        state.tn4u.stageTouchCard(extracted.payload)
                    }
                    S1C33Tn4u.TouchCardPayloadKind.NDEF -> {
                        state.nfcVPeer = null
                        state.pn512.probeSet(false)
                        state.tn4u.stageNdefPeer(extracted.payload)
                    }
                    S1C33Tn4u.TouchCardPayloadKind.TAMAGO -> {
                        state.tn4u.clearAll()
                        state.nfcVPeer = S1C33NfcPeer(extracted.payload)
                        periph.nfcFieldEdge()
                    }
                }
                return
            }
        }
        // Live peer-to-peer NFC RF frame from another S1C33ColorCore:
        // Match upstream tamaemu/src/pn512.c: deliver directly via rfDeliver so onFieldEdge ALWAYS
        // wakes an idle linked 4U automatically and active RX streams cleanly at 212 kbps in lockstep!
        state.pn512.rfDeliver(data, data.size)
    }

    private fun isTamagoHeader(data: ByteArray): Boolean {
        if (data.size < TAMAGO_MAGIC.size) return false
        for (i in TAMAGO_MAGIC.indices) {
            if (data[i] != TAMAGO_MAGIC[i]) return false
        }
        return true
    }

    override fun exportStateBytes(): ByteArray? =
        S1C33Save.encodeState(state)

    override fun importStateBytes(stateBytes: ByteArray): Boolean {
        val ok = S1C33Save.decodeState(state, stateBytes)
        if (ok) {
            state.toneEvR = state.toneEvW
            pcmCycles = state.cycles
            pcmEvRead = state.toneEvW
            pcmCurOn = false
            pcmEnv = 0.0
            pendingPcm = null
            audioBuilder.clear()
        }
        return ok
    }

    override fun flushSave(savPath: String?): Boolean {
        val target = if (!savPath.isNullOrBlank()) savPath else this.savPath
        return S1C33Save.flushSavFromState(state, target)
    }

    override fun destroy() {
        flushSave(null)
        state.linkPeer = null
        state.nfcVPeer = null
    }
}
