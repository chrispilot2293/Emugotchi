package com.brickemupy.android.emulation

import android.graphics.Bitmap
import android.os.SystemClock
import com.brickemupy.android.cores.KotlinColorCore
import com.brickemupy.android.cores.capybara.CapybaraColorCore
import com.brickemupy.android.cores.dmc.DmcColorCore
import com.brickemupy.android.cores.monster.MonsterRomCore
import com.brickemupy.android.cores.nijiiro.NijiiroColorCore
import com.brickemupy.android.cores.pix.PixMachineCore
import com.brickemupy.android.cores.s1c33.S1C33ColorCore
import com.brickemupy.android.cores.smart.SmartColorCore
import com.brickemupy.android.cores.t7.T7ColorCore
import java.io.ByteArrayOutputStream
import java.util.Calendar
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

interface TamaColorCallbacks {
    fun onFrame(pixelsArgb: IntArray, width: Int, height: Int)
    fun onAudioBatch(packedEvents: ByteArray)
    fun onPcmAudio(samples: ShortArray, sampleRate: Int) {}
    fun onAudioReset()
    fun onClockSyncResult(success: Boolean, message: String)
    fun onError(message: String)
}

/**
 * 100% Pure-Kotlin (ART) 60 FPS runner for ALL Color & Advanced Series Tamagotchis:
 *  - S1C33 (Plus Color, Hexagontchi, iD, iD Melody, iD L, P's + VDP, 4U, 4U+, M!x + IR/NFC Link)
 *  - GPBT03 ARM926 (Tamagotchi ON / Meets + IR Link with ON/Meets/M!x)
 *  - Sonix Cortex-M3 (Tamagotchi Paradise + Rotary Zoom Dial + UART Link, Tamagotchi Pix)
 *  - GeneralPlus T7 6502 (TamaTown Tama-Go & Tamagotchi Friends + BUMP Link)
 *  - GeneralPlus GPL951 u'nSP 2.0 (Tamagotchi Smart + 4-Corner Capacitive Touch + Sound Link)
 */
class TamaColorSession {
    companion object {
        const val PANEL_W = 128
        const val PANEL_H = 128
        private const val FRAME_NS = 16_666_667L
        private const val FLASH_FLUSH_INTERVAL_MS = 10_000L

        fun encodeFrameJpeg(
            pixelsArgb: IntArray,
            quality: Int = 72,
            width: Int = PANEL_W,
            height: Int = PANEL_H
        ): ByteArray {
            val w = width.coerceAtLeast(1)
            val h = height.coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp.setPixels(pixelsArgb, 0, w, 0, 0, w, h)
            val baos = ByteArrayOutputStream(4096)
            bmp.compress(Bitmap.CompressFormat.JPEG, quality, baos)
            bmp.recycle()
            return baos.toByteArray()
        }

        /**
         * Fast compact JPEG encoder for Wear OS Live Mirror streaming: downscales oversized
         * Paradise/MyLab buffers (> [maxDim]) so every mirrored Bluetooth frame stays ~2-4 KB.
         */
        fun encodeFrameJpegCompact(
            pixelsArgb: IntArray,
            width: Int = PANEL_W,
            height: Int = PANEL_H,
            maxDim: Int = 240,
            quality: Int = 84
        ): ByteArray {
            val w = width.coerceAtLeast(1)
            val h = height.coerceAtLeast(1)
            val src = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            src.setPixels(pixelsArgb, 0, w, 0, 0, w, h)
            val target = if (w > maxDim || h > maxDim) {
                val scale = maxDim.toFloat() / maxOf(w, h).toFloat()
                val tw = (w * scale).toInt().coerceAtLeast(1)
                val th = (h * scale).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(src, tw, th, true).also { if (it !== src) src.recycle() }
            } else {
                src
            }
            val baos = ByteArrayOutputStream(8192)
            target.compress(Bitmap.CompressFormat.JPEG, quality, baos)
            target.recycle()
            return baos.toByteArray()
        }

        fun createCore(
            deviceKey: String,
            romPath: String,
            savPath: String,
            onProgress: ((percent: Int, message: String) -> Unit)? = null,
            biosPath: String? = null
        ): KotlinColorCore? {
            return when (deviceKey.lowercase()) {
                "on_meets", "on", "meets", "gpbt03" ->
                    NijiiroColorCore.create(romPath = romPath, savPath = savPath)
                "paradise", "sonix", "sonix_cm3", "capybara" ->
                    CapybaraColorCore.create(romPath = romPath, savPath = savPath, onProgress = onProgress)
                "paradise-mylab", "mylab" ->
                    CapybaraColorCore.create(romPath = romPath, savPath = savPath, onProgress = onProgress, forceMyLab = true)
                "pix", "sonix_pix" ->
                    PixMachineCore.create(romPath = romPath, savPath = savPath)
                "tamago", "tama_go", "friends", "t7", "t7_6502" ->
                    T7ColorCore.create(modelId = deviceKey.lowercase(), romPath = romPath, savPath = savPath)
                "smart", "unsp_smart", "gpl951" ->
                    SmartColorCore.create(romPath = romPath, savPath = savPath)
                "dmc", "digimon_color", "gpce4", "gpce4_dmc" ->
                    DmcColorCore.create(romPath = romPath, biosPath = biosPath, savPath = savPath, isPendulumHint = false)
                "penc", "pendulum_color", "digimon_pendulum_color", "gpce4_penc" ->
                    DmcColorCore.create(romPath = romPath, biosPath = biosPath, savPath = savPath, isPendulumHint = true)
                "monster", "monster_rom", "devilgotchi_color" ->
                    MonsterRomCore.create(romPath = romPath, savPath = savPath)
                else ->
                    S1C33ColorCore.create(deviceKey = deviceKey, romPath = romPath, savPath = savPath)
            }
        }
    }

    private val coreLock = Any()
    private val activeCore = AtomicReference<KotlinColorCore?>(null)
    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private val buttonMask = AtomicInteger(0)
    private val rtcMult = AtomicInteger(1)
    private val stayAwake = AtomicBoolean(false)
    private val autoSyncClock = AtomicBoolean(true)
    @Volatile
    private var thread: Thread? = null
    @Volatile
    private var savPath: String = ""
    @Volatile
    private var callbacks: TamaColorCallbacks? = null

    @Volatile
    private var linkedPeerSession: TamaColorSession? = null
    @Volatile
    private var linkSlave: Boolean = false
    @Volatile
    private var watchLowPowerMode: Boolean = false

    fun isRunning(): Boolean = running.get() && activeCore.get() != null

    fun getActiveCore(): KotlinColorCore? = activeCore.get()

    fun isDisplayAwake(): Boolean = activeCore.get()?.isDisplayAwake ?: true

    fun setLinkPeer(peer: TamaColorSession?) {
        val oldPeer = linkedPeerSession
        if (oldPeer != null && oldPeer !== peer) {
            oldPeer.linkedPeerSession = null
            oldPeer.linkSlave = false
            oldPeer.activeCore.get()?.setLinkPeer(null)
        }
        linkedPeerSession = peer
        linkSlave = false
        val myCore = activeCore.get() ?: return
        val peerCore = peer?.activeCore?.get()
        myCore.setLinkPeer(peerCore)
        if (peer != null && peerCore != null) {
            peer.linkedPeerSession = this
            peerCore.setLinkPeer(myCore)
            // When both cores support sub-ms lockstep slices, the master thread drives both in 0.52 ms slices
            if (myCore.supportsLockstepSlices && peerCore.supportsLockstepSlices) {
                peer.linkSlave = true
            }
        }
    }

    fun attachVdp(vdpBytes: ByteArray?): Boolean = synchronized(coreLock) {
        val core = activeCore.get() ?: return false
        core.attachVdp(vdpBytes)
    }

    fun hasVdpAttached(): Boolean = synchronized(coreLock) {
        activeCore.get()?.hasVdpAttached() ?: false
    }

    fun setTouchState(touchMask: Int) {
        synchronized(coreLock) {
            activeCore.get()?.setTouchState(touchMask)
        }
    }

    fun setRemoteLinkPeer(peer: KotlinColorCore?) {
        synchronized(coreLock) {
            activeCore.get()?.setLinkPeer(peer)
        }
    }

    fun deliverRemoteGpioIrBytes(data: ByteArray) {
        activeCore.get()?.receiveGpioIrBytes(data)
    }

    fun deliverRemoteUartBytes(data: ByteArray) {
        activeCore.get()?.receiveUartBytes(data)
    }

    fun deliverRemoteSoundLinkTones(data: ByteArray) {
        activeCore.get()?.receiveSoundLinkTones(data)
    }

    fun setNfcTouch(on: Boolean) {
        synchronized(coreLock) {
            activeCore.get()?.setNfcTouch(on)
        }
    }

    fun sendNfcPayload(data: ByteArray) {
        synchronized(coreLock) {
            activeCore.get()?.receiveNfcPayload(data)
        }
    }

    fun setLcdPalette(activeArgb: Int, bgArgb: Int) {
        synchronized(coreLock) {
            activeCore.get()?.setLcdPalette(activeArgb, bgArgb)
        }
    }

    /**
     * Triggers one full Paradise zoom level change (5 rapid rotary dial ticks) from a swipe gesture
     * on the SVG zoom dial: [direction] > 0 = swipe up (Zoom In), [direction] < 0 = swipe down (Zoom Out).
     */
    fun triggerDialZoomStep(direction: Int) {
        if (direction == 0) return
        val delta = if (direction > 0) +5 else -5
        synchronized(coreLock) {
            activeCore.get()?.setDialEvent(delta, false)
        }
    }

    /**
     * Triggers a single virtual Paradise rotary dial click (1 tick) for fine-grained Wear OS
     * crown/bezel rotation so one detent never jumps an entire zoom level.
     */
    fun triggerDialSingleClick(direction: Int) {
        if (direction == 0) return
        val delta = if (direction > 0) +1 else -1
        synchronized(coreLock) {
            activeCore.get()?.setDialEvent(delta, false)
        }
    }

    fun start(
        deviceKey: String,
        romPath: String,
        savPath: String,
        initialStateBytes: ByteArray?,
        autoSync: Boolean,
        cb: TamaColorCallbacks,
        initialVdpBytes: ByteArray? = null,
        initialStayAwake: Boolean = false,
        onProgress: ((percent: Int, message: String) -> Unit)? = null,
        biosPath: String? = null,
        watchLowPowerMode: Boolean = false,
        precreatedCore: KotlinColorCore? = null
    ): Boolean {
        stop()

        val core = precreatedCore ?: runCatching { createCore(deviceKey, romPath, savPath, onProgress, biosPath) }.getOrNull()
        if (core == null) {
            val hint = when (deviceKey.lowercase()) {
                "on_meets", "on", "meets", "gpbt03" -> "Verify the 8 MB Tamagotchi ON / Meets ROM dump."
                "paradise", "sonix", "sonix_cm3", "capybara" -> "Verify the Sonix Tamagotchi Paradise flash dump."
                "pix", "sonix_pix" -> {
                    val hdr = runCatching {
                        java.io.FileInputStream(romPath).use { fis ->
                            val b = ByteArray(16)
                            val n = fis.read(b)
                            if (n > 0) String(b, 0, n, Charsets.US_ASCII) else ""
                        }
                    }.getOrDefault("")
                    if (hdr.startsWith("PGps")) {
                        "This Pix Wave 1 dump uses a GeneralPlus chip that is not supported yet. Please select Tamagotchi Pix Wave 2 or Pix Party (Sonix SNC7320A)."
                    } else {
                        "Verify the 8 MB Sonix SNC7320A Tamagotchi Pix Wave 2 or Pix Party flash dump."
                    }
                }
                "tamago", "tama_go", "friends", "t7", "t7_6502" -> "Verify the 640 KB Tama-Go or 768 KB Friends ROM dump."
                "smart", "unsp_smart", "gpl951" -> "Verify the Tamagotchi Smart SPI flash dump (GP-SPIF-HEADER--)."
                "dmc", "digimon_color", "gpce4", "gpce4_dmc", "penc", "pendulum_color", "digimon_pendulum_color", "gpce4_penc" ->
                    "Verify the 8 MB Digimon Color / Pendulum Color ROM and the 64 KB BIOS (internal_rom_221017A.bin)."
                "monster", "monster_rom", "devilgotchi_color" ->
                    "Verify the standalone TamagotchiMonster.bin external ROM file."
                "mix" -> "Verify the 8 MB Tamagotchi M!x flash dump."
                else -> "Verify the 4 MB or 8 MB S1C33 firmware dump."
            }
            cb.onError("Could not initialize handheld ($deviceKey). $hint")
            return false
        }

        this.savPath = savPath
        this.callbacks = cb
        this.autoSyncClock.set(autoSync)
        this.stayAwake.set(initialStayAwake)
        this.watchLowPowerMode = watchLowPowerMode
        core.setWatchLowPowerMode(watchLowPowerMode)
        this.buttonMask.set(0)
        this.paused.set(false)
        this.activeCore.set(core)

        if (initialStateBytes != null && initialStateBytes.isNotEmpty()) {
            runCatching { core.importStateBytes(initialStateBytes) }
        }
        if (initialVdpBytes != null && initialVdpBytes.isNotEmpty()) {
            runCatching { core.attachVdp(initialVdpBytes) }
        }
        if (autoSync) {
            applyAndroidRtcInternal(core)
        }

        running.set(true)
        val t = Thread({ runLoop() }, "Emugotchi-Color-${core.coreTag}").apply {
            isDaemon = true
            priority = if (watchLowPowerMode) Thread.MAX_PRIORITY - 1 else Thread.NORM_PRIORITY + 1
            start()
        }
        thread = t
        return true
    }

    fun stop() {
        val oldPeer = linkedPeerSession
        linkedPeerSession = null
        linkSlave = false
        if (oldPeer != null) {
            oldPeer.linkedPeerSession = null
            oldPeer.linkSlave = false
        }
        running.set(false)
        paused.set(false)
        val t = thread
        thread = null
        if (t != null && t !== Thread.currentThread() && t.isAlive) {
            runCatching { t.join(1500L) }
        }
        synchronized(coreLock) {
            val core = activeCore.getAndSet(null)
            if (core != null) {
                runCatching { core.setLinkPeer(null) }
                runCatching { core.flushSave(savPath) }
                runCatching { core.destroy() }
            }
        }
        callbacks?.onAudioReset()
        callbacks = null
    }

    fun pause() {
        paused.set(true)
        callbacks?.onAudioReset()
        synchronized(coreLock) {
            activeCore.get()?.let { runCatching { it.flushSave(savPath) } }
        }
    }

    fun resume() {
        paused.set(false)
        if (autoSyncClock.get()) {
            syncClockNow(notify = false)
        }
    }

    fun reset() {
        synchronized(coreLock) {
            val core = activeCore.get()
            if (core != null) {
                core.reset()
                if (autoSyncClock.get()) applyAndroidRtcInternal(core)
            }
        }
        callbacks?.onAudioReset()
    }

    fun setSpeed(multiplier: Float) {
        val m = when {
            multiplier >= 3.5f -> 4
            multiplier >= 1.8f -> 2
            else -> 1
        }
        rtcMult.set(m)
    }

    fun setStayAwake(enabled: Boolean) {
        stayAwake.set(enabled)
    }

    fun setAutoSyncClock(enabled: Boolean) {
        autoSyncClock.set(enabled)
        if (enabled) syncClockNow(notify = false)
    }

    fun syncClockNow(notify: Boolean = true) {
        val msg = synchronized(coreLock) {
            val core = activeCore.get() ?: return@synchronized null
            applyAndroidRtcInternal(core)
        }
        if (notify && msg != null) {
            callbacks?.onClockSyncResult(true, msg)
        }
    }

    fun updateCameraFrameYuyv(yuyv: ByteArray) {
        activeCore.get()?.updateCameraFrameYuyv(yuyv)
    }

    fun isCameraActive(): Boolean = activeCore.get()?.isCameraActive == true

    fun setExternalIrBridge(bridge: com.brickemupy.android.cores.ExternalIrBridge?) {
        synchronized(coreLock) {
            activeCore.get()?.setExternalIrBridge(bridge)
        }
    }

    fun deliverExternalIrUartBytes(data: ByteArray) {
        activeCore.get()?.receiveIrBytes(data)
    }

    fun deliverExternalIrEnvelope(gapUs: Int, markUs: Int) {
        val g = gapUs.coerceIn(0, 0xFFFF)
        val m = markUs.coerceIn(0, 0xFFFF)
        val pkt = byteArrayOf(
            (g and 0xFF).toByte(),
            ((g ushr 8) and 0xFF).toByte(),
            (m and 0xFF).toByte(),
            ((m ushr 8) and 0xFF).toByte()
        )
        activeCore.get()?.receiveGpioIrBytes(pkt)
    }

    fun pressButton(buttonId: String) {
        val lower = buttonId.lowercase()
        when {
            lower == "topcap" || lower == "btnshutter" || lower == "shutter" -> {
                buttonMask.getAndUpdate { it or 8 }
                synchronized(coreLock) {
                    activeCore.get()?.setDialEvent(0, true)
                }
            }
            lower.contains("nfc") || lower.contains("touch") || lower.contains("shake") -> {
                synchronized(coreLock) {
                    activeCore.get()?.setNfcTouch(true)
                }
            }
            lower == "btndialup" || lower == "dialup" -> {
                synchronized(coreLock) {
                    activeCore.get()?.setDialEvent(+1, false)
                }
            }
            lower == "btndialdown" || lower == "dialdown" -> {
                synchronized(coreLock) {
                    activeCore.get()?.setDialEvent(-1, false)
                }
            }
            lower == "btndialpress" || lower == "dialpress" -> {
                buttonMask.getAndUpdate { it or 8 }
                synchronized(coreLock) {
                    activeCore.get()?.setDialEvent(0, true)
                }
            }
            else -> {
                val bit = mapButtonBit(lower)
                if (bit != 0) buttonMask.getAndUpdate { it or bit }
            }
        }
    }

    fun releaseButton(buttonId: String) {
        val lower = buttonId.lowercase()
        when {
            lower == "topcap" || lower == "btnshutter" || lower == "shutter" -> {
                buttonMask.getAndUpdate { it and 8.inv() }
                synchronized(coreLock) {
                    activeCore.get()?.setDialEvent(0, false)
                }
            }
            lower.contains("nfc") || lower.contains("touch") || lower.contains("shake") -> {
                synchronized(coreLock) {
                    activeCore.get()?.setNfcTouch(false)
                }
            }
            lower == "btndialpress" || lower == "dialpress" -> {
                buttonMask.getAndUpdate { it and 8.inv() }
                synchronized(coreLock) {
                    activeCore.get()?.setDialEvent(0, false)
                }
            }
            lower == "btndialup" || lower == "dialup" || lower == "btndialdown" || lower == "dialdown" -> {
                // Quadrature step already queued on press
            }
            else -> {
                val bit = mapButtonBit(lower)
                if (bit != 0) buttonMask.getAndUpdate { it and bit.inv() }
            }
        }
    }

    fun exportStateBytes(): ByteArray? = synchronized(coreLock) {
        val core = activeCore.get() ?: return null
        runCatching { core.flushSave(savPath) }
        runCatching { core.exportStateBytes() }.getOrNull()
    }

    private fun mapButtonBit(lower: String): Int = when {
        lower == "topcap" || lower == "btnshutter" || lower == "shutter" -> 8
        lower == "btnhome" || lower == "home" -> 1
        lower == "btna" || lower == "a" || lower.contains("left") || lower.contains("top") -> 1
        lower == "btnb" || lower == "b" || lower.contains("center") || lower.contains("middle") -> 2
        lower == "btnc" || lower == "c" || lower.contains("right") || lower.contains("bottom") -> 4
        else -> 0
    }

    private fun applyAndroidRtcInternal(core: KotlinColorCore): String {
        val cal = Calendar.getInstance()
        val year = cal.get(Calendar.YEAR)
        val month = cal.get(Calendar.MONTH) + 1
        val day = cal.get(Calendar.DAY_OF_MONTH)
        val dow = (cal.get(Calendar.DAY_OF_WEEK) - Calendar.SUNDAY).coerceIn(0, 6)
        val hour24 = cal.get(Calendar.HOUR_OF_DAY)
        val minute = cal.get(Calendar.MINUTE)
        val second = cal.get(Calendar.SECOND)
        core.syncClock(year, month, day, dow, hour24, minute, second)
        val h12 = if (hour24 % 12 == 0) 12 else hour24 % 12
        val ampm = if (hour24 >= 12) "PM" else "AM"
        return "Synced ${core.coreTag} RTC to $h12:${"%02d".format(minute)} $ampm ($month/$day/$year)"
    }

    private fun runLoop() {
        val initialCore = activeCore.get() ?: return
        var panelW = initialCore.panelWidth.coerceAtLeast(1)
        var panelH = initialCore.panelHeight.coerceAtLeast(1)
        var pixels = IntArray(panelW * panelH)
        var peerPixels = IntArray(PANEL_W * PANEL_H)
        val startNs = System.nanoTime()
        var nextFrameNs = startNs
        var lastFlashFlushMs = SystemClock.uptimeMillis()
        var frameCount = 0

        while (running.get()) {
            if (paused.get() || linkSlave) {
                runCatching { Thread.sleep(20L) }
                nextFrameNs = System.nanoTime()
                continue
            }

            val nowNs = System.nanoTime()
            val relSec = (nowNs - startNs) / 1e9
            var audioBatch: ByteArray? = null
            var pcmPair: Pair<ShortArray, Int>? = null
            var peerAudioBatch: ByteArray? = null
            var peerPcmPair: Pair<ShortArray, Int>? = null
            var peerW = PANEL_W
            var peerH = PANEL_H
            var peerStepped: TamaColorSession? = null
            var ok = false

            val peer = linkedPeerSession
            val peerCoreCandidate = if (peer != null && peer.running.get() && !peer.paused.get() && peer.linkSlave) {
                peer.activeCore.get()
            } else {
                null
            }
            val myCoreCandidate = activeCore.get()

            if (peer != null && peerCoreCandidate != null && myCoreCandidate != null &&
                myCoreCandidate.supportsLockstepSlices && peerCoreCandidate.supportsLockstepSlices
            ) {
                // Deterministic lock ordering by identity hash prevents any possibility of deadlock
                val firstLock = if (System.identityHashCode(coreLock) <= System.identityHashCode(peer.coreLock)) {
                    coreLock
                } else {
                    peer.coreLock
                }
                val secondLock = if (firstLock === coreLock) peer.coreLock else coreLock
                synchronized(firstLock) {
                    synchronized(secondLock) {
                        val coreA = activeCore.get() ?: return@synchronized
                        val coreB = peer.activeCore.get() ?: return@synchronized
                        if (coreA.panelWidth != panelW || coreA.panelHeight != panelH) {
                            panelW = coreA.panelWidth.coerceAtLeast(1)
                            panelH = coreA.panelHeight.coerceAtLeast(1)
                            pixels = IntArray(panelW * panelH)
                        }
                        peerW = coreB.panelWidth.coerceAtLeast(1)
                        peerH = coreB.panelHeight.coerceAtLeast(1)
                        if (peerPixels.size < peerW * peerH) {
                            peerPixels = IntArray(peerW * peerH)
                        }
                        val btnA = buttonMask.get()
                        val multA = rtcMult.get()
                        val awakeA = stayAwake.get()
                        val btnB = peer.buttonMask.get()
                        val multB = peer.rtcMult.get()
                        val awakeB = peer.stayAwake.get()

                        // Interleave sub-millisecond lockstep slices per 60 Hz frame; tighten to 128 slices
                        // (~130 us, finer than IRG_CLOSE_US=150 us) during cross-clock GPIO-IR (+C 20 MHz <-> iD 18.432 MHz)
                        val slices = if (coreA.needsFineLockstepSlices || coreB.needsFineLockstepSlices) 128 else 32
                        val sliceSecs = (1.0 / 60.0) / slices.toDouble()
                        coreA.beginSlicedFrame()
                        coreB.beginSlicedFrame()
                        for (sIdx in 0 until slices) {
                            coreA.stepTimeSlice(sliceSecs, btnA, multA, awakeA)
                            coreB.stepTimeSlice(sliceSecs, btnB, multB, awakeB)
                        }
                        audioBatch = coreA.finishSlicedFrame(relSec, pixels)
                        pcmPair = coreA.drainPcmSamples()
                        peerAudioBatch = coreB.finishSlicedFrame(relSec, peerPixels)
                        peerPcmPair = coreB.drainPcmSamples()
                        peerStepped = peer
                        ok = true
                    }
                }
            } else {
                synchronized(coreLock) {
                    val core = activeCore.get() ?: return@synchronized
                    if (core.panelWidth != panelW || core.panelHeight != panelH) {
                        panelW = core.panelWidth.coerceAtLeast(1)
                        panelH = core.panelHeight.coerceAtLeast(1)
                        pixels = IntArray(panelW * panelH)
                    }
                    audioBatch = core.stepFrame(
                        btnMask = buttonMask.get(),
                        rtcMult = rtcMult.get(),
                        stayAwake = stayAwake.get(),
                        wallRelSec = relSec,
                        outPixels = pixels
                    )
                    pcmPair = core.drainPcmSamples()
                    ok = true
                }
            }
            if (!ok) break

            val cb = callbacks
            val pushUiFrame = !watchLowPowerMode || ((frameCount and 1) == 0)
            frameCount++
            if (cb != null) {
                if (pushUiFrame) {
                    cb.onFrame(pixels, panelW, panelH)
                }
                val batch = audioBatch
                if (batch != null && batch.isNotEmpty()) {
                    cb.onAudioBatch(batch)
                }
                val pcm = pcmPair
                if (pcm != null && pcm.first.isNotEmpty()) {
                    cb.onPcmAudio(pcm.first, pcm.second)
                }
            }
            val pSess = peerStepped
            if (pSess != null) {
                val pcb = pSess.callbacks
                if (pcb != null) {
                    pcb.onFrame(peerPixels, peerW, peerH)
                    val pBatch = peerAudioBatch
                    if (pBatch != null && pBatch.isNotEmpty()) {
                        pcb.onAudioBatch(pBatch)
                    }
                    val pPcm = peerPcmPair
                    if (pPcm != null && pPcm.first.isNotEmpty()) {
                        pcb.onPcmAudio(pPcm.first, pPcm.second)
                    }
                }
            }

            val nowMs = SystemClock.uptimeMillis()
            // Match TamaCube emulation.cpp:1076-1083: compare calendar against host clock every 1 s
            // for the first 60 s (so cold boot, Load/Continue, and Paradise SRAM init are caught
            // immediately), then every 10 s thereafter.
            val checkCalendarNow = autoSyncClock.get() && (
                (frameCount <= 3600 && frameCount % 60 == 0) ||
                    (frameCount > 3600 && frameCount % 600 == 0)
                )
            if (checkCalendarNow) {
                synchronized(coreLock) {
                    val core = activeCore.get()
                    if (core != null) {
                        val cal = Calendar.getInstance()
                        val y = cal.get(Calendar.YEAR)
                        val mo = cal.get(Calendar.MONTH) + 1
                        val d = cal.get(Calendar.DAY_OF_MONTH)
                        val h = cal.get(Calendar.HOUR_OF_DAY)
                        val mn = cal.get(Calendar.MINUTE)
                        val sc = cal.get(Calendar.SECOND)
                        if (core.needsCalendarResync(y, mo, d, h, mn, sc)) {
                            val dow = (cal.get(Calendar.DAY_OF_WEEK) - Calendar.SUNDAY).coerceIn(0, 6)
                            core.syncClock(y, mo, d, dow, h, mn, sc)
                        }
                    }
                }
            }
            if (nowMs - lastFlashFlushMs >= FLASH_FLUSH_INTERVAL_MS) {
                lastFlashFlushMs = nowMs
                synchronized(coreLock) {
                    activeCore.get()?.let { runCatching { it.flushSave(savPath) } }
                }
                if (pSess != null) {
                    synchronized(pSess.coreLock) {
                        pSess.activeCore.get()?.let { runCatching { it.flushSave(pSess.savPath) } }
                    }
                }
            }

            nextFrameNs += FRAME_NS
            val sleepNs = nextFrameNs - System.nanoTime()
            if (sleepNs > 1_000_000L) {
                val ms = sleepNs / 1_000_000L
                val remNs = (sleepNs % 1_000_000L).toInt()
                runCatching { Thread.sleep(ms.coerceAtMost(20L), remNs) }
            } else if (sleepNs < -FRAME_NS) {
                // Avoid fast-forward catch-up bursts after a heavy menu/render frame
                nextFrameNs = System.nanoTime()
            }
        }
    }
}
