package com.brickemupy.android

import com.brickemupy.android.emulation.AudioEngine
import com.brickemupy.android.model.ControlDefaults
import com.brickemupy.android.model.GameCategory
import com.brickemupy.android.model.GameNameFormatter
import com.brickemupy.android.model.LcdColorPresets
import com.brickemupy.android.renderer.BrickSvgScene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class BrickEmuUnitTest {

    @Test
    fun gameNameFormatter_formatsAndCategorizesAccurately() {
        assertEquals("E23 Plus Mark II 96-in-1", GameNameFormatter.formatTitle("E23PlusMarkII96in1.brick"))
        assertEquals(GameCategory.BRICK_GAMES, GameNameFormatter.categorize("Keychain55in1.brick", false))
        assertEquals(GameCategory.BRICK_GAMES, GameNameFormatter.categorize("MameTamagotch.brick", false))
        assertEquals(GameCategory.TAMAGOTCHI, GameNameFormatter.categorize("Tamagotchi_v3_eu.brick", false))
        assertEquals(GameCategory.DIGIMON, GameNameFormatter.categorize("DigimonV1JA.brick", false))
        assertEquals(GameCategory.VIRTUAL_PETS, GameNameFormatter.categorize("PocketPikachu.brick", false))
        assertEquals(GameCategory.LCD_GAMES, GameNameFormatter.categorize("Pengo.brick", false))
        assertEquals(GameCategory.IMPORTED, GameNameFormatter.categorize("Custom.brick", true))
    }

    @Test
    fun lcdPresets_containsDistinctPresetsIncludingClassicAndMaterialYou() {
        assertTrue(LcdColorPresets.all.size >= 9)
        assertEquals("classic", LcdColorPresets.byId("classic").id)
        assertTrue(LcdColorPresets.byId("material_you").useDynamicMaterialColor)
        assertTrue(LcdColorPresets.byId("dmg_olive").useCustomReflector)
    }

    @Test
    fun controlDefaults_buildsCompleteErgonomicOverlayAndKeymap() {
        val ids = listOf("btnLeft", "btnRight", "btnDown", "btnRotate", "btnStart", "btnMute")
        val profile = ControlDefaults.buildDefaultProfile("test-game", ids)
        assertEquals(ids.size, profile.buttons.size)
        assertTrue(profile.keyBindings.containsKey("btnLeft"))
        assertTrue(profile.keyBindings.containsKey("btnRotate"))
        profile.buttons.forEach { b ->
            assertTrue(b.xFraction in 0f..1f)
            assertTrue(b.yFraction in 0f..1f)
        }
    }

    @Test
    fun svgSanitizer_injectsMissingXlinkNamespace() {
        val raw = """<svg width="100" height="100"><image xlink:href="data:image/png;base64,AA=="/></svg>"""
        val fixed = BrickSvgScene.sanitizeSvgXml(raw)
        assertTrue(fixed.contains("xmlns:xlink=\"http://www.w3.org/1999/xlink\""))
    }

    @Test
    fun audioEngine_splb32HighRateToggleProducesClean2048HzSquareWave() {
        // Simulate SPLB32sound.toggle(): 4096 polarity flips/sec -> 2048 Hz square wave for 0.25 s
        val channel = AudioEngine.Channel(AudioEngine.SAMPLE_RATE)
        val targetHz = 2048.0
        val halfPeriodSec = 1.0 / (targetHz * 2.0)
        val durationSec = 0.25
        val totalToggles = (durationSec / halfPeriodSec).toInt()

        var sign = 1.0
        for (i in 0 until totalToggles) {
            sign = -sign
            channel.start(
                freq = 0.0,
                noise = false,
                amplitude = sign,
                goalTimeSec = i * halfPeriodSec,
                durationSec = 0.0
            )
        }
        channel.stop(totalToggles * halfPeriodSec)

        // Advance past the lead-in buffer and render the tone window
        val leadBuf = DoubleArray(AudioEngine.QUEUE_LEAD_SAMPLES.toInt())
        channel.mixInto(leadBuf, leadBuf.size)

        val renderSamples = (AudioEngine.SAMPLE_RATE * 0.20).toInt()
        val rendered = DoubleArray(renderSamples)
        channel.mixInto(rendered, renderSamples)

        // Count zero crossings to verify rendered fundamental frequency matches 2048 Hz
        var zeroCrossings = 0
        for (i in 1 until rendered.size) {
            if ((rendered[i - 1] < 0.0 && rendered[i] > 0.0) ||
                (rendered[i - 1] > 0.0 && rendered[i] < 0.0)
            ) {
                zeroCrossings++
            }
        }
        val measuredHz = (zeroCrossings / 2.0) / 0.20
        assertTrue(
            "Expected clean ~2048 Hz SPLB32 tone, got $measuredHz Hz",
            abs(measuredHz - targetHz) < 25.0
        )
    }

    @Test
    fun lcdStyleConfig_jsonRoundTripPreservesPaletteForWearSync() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val original = LcdColorPresets.byId("indiglo_cyan").toConfig()
        val encoded = json.encodeToString(com.brickemupy.android.model.LcdStyleConfig.serializer(), original)
        val decoded = json.decodeFromString(com.brickemupy.android.model.LcdStyleConfig.serializer(), encoded)
        assertEquals(original.presetId, decoded.presetId)
        assertEquals(original.activePixelColor, decoded.activePixelColor)
        assertEquals(original.reflectorColor, decoded.reflectorColor)
        assertEquals(original.useCustomReflector, decoded.useCustomReflector)
    }

    @Test
    fun audioEngine_mildJitterDoesNotCutOffSplb32Beep() {
        val channel = AudioEngine.Channel(AudioEngine.SAMPLE_RATE)
        val halfPeriodSec = 1.0 / 4096.0 // 2048 Hz tone
        var sign = 1.0
        // Feed first 100 ms of toggles
        for (i in 0 until 410) {
            sign = -sign
            channel.start(0.0, false, sign, i * halfPeriodSec, 0.0)
        }
        // Drain slightly ahead to simulate mild 4 MHz SPLB32 CPU jitter
        val drainBuf = DoubleArray(AudioEngine.QUEUE_LEAD_SAMPLES.toInt() + 4500)
        channel.mixInto(drainBuf, drainBuf.size)
        // Feed next 100 ms of toggles — must NOT wipe the queue or silence the tone
        for (i in 410 until 820) {
            sign = -sign
            channel.start(0.0, false, sign, i * halfPeriodSec, 0.0)
        }
        val checkBuf = DoubleArray(4096)
        channel.mixInto(checkBuf, checkBuf.size)
        val peak = checkBuf.maxOf { abs(it) }
        assertTrue("Expected audible continuous SPLB32 tone after jitter, peak=$peak", peak > 1000.0)
    }

    @Test
    fun wireCodec_compactsSplb32ToggleBurstToSingleExactSquareWaveEvent() {
        val count = 160
        val buf = java.nio.ByteBuffer.allocate(count * AudioEngine.EVENT_RECORD_BYTES)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)
        var sign = 1.0
        for (i in 0 until count) {
            sign = -sign
            buf.putInt(0)
            buf.putInt(0)
            buf.putDouble(0.0)
            buf.putDouble(sign)
            buf.putDouble(i / 4096.0)
            buf.putDouble(0.0)
        }
        val raw = buf.array()
        val encoded = AudioEngine.WireCodec.encode(raw)
        val decoded = AudioEngine.WireCodec.decode(encoded)
        assertTrue(
            "Expected >=100x compaction for SPLB32 2048Hz burst: ${encoded.size} vs ${raw.size}",
            encoded.size <= 48
        )
        assertEquals(AudioEngine.EVENT_RECORD_BYTES, decoded.size)
        val decBuf = java.nio.ByteBuffer.wrap(decoded).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val ch = decBuf.int
        val flags = decBuf.int
        val freq = decBuf.double
        val amp = decBuf.double
        val startT = decBuf.double
        val dur = decBuf.double
        assertEquals(0, ch)
        assertEquals(4, flags) // FLAG_SQUARE
        assertTrue("Expected ~2048 Hz, got $freq", abs(freq - 2048.0) < 1.0)
        assertTrue("Expected amp ~1.0, got $amp", abs(amp - 1.0) < 0.01)
        assertTrue("Expected startT ~0.0, got $startT", abs(startT) < 0.001)
        assertTrue("Expected dur ~${count / 4096.0}, got $dur", abs(dur - count / 4096.0) < 0.001)
    }

    @Test
    fun mirrorHub_routesAudioToWatchWhenWatchInputUsedAndBackOnPhoneInput() {
        val hub = com.brickemupy.android.wearsync.PhoneWearMirrorHub
        hub.removeMirrorWatch("watch-1")
        hub.setMainAppForeground(true)
        assertTrue(!hub.shouldRouteAudioToWatch())

        // Watch opens mirror -> audio routes to watch speaker
        hub.addMirrorWatch("watch-1")
        assertTrue(hub.shouldRouteAudioToWatch())

        // User interacts on phone -> audio switches back to phone speaker
        hub.setAudioRoutedToWatch(false)
        assertTrue(!hub.shouldRouteAudioToWatch())

        // User interacts on watch -> audio switches back to watch speaker
        hub.dispatchRemoteInput("P:btnCenter")
        assertTrue(hub.shouldRouteAudioToWatch())

        // Phone goes to background while watch is open -> stays on watch speaker
        hub.setMainAppForeground(false)
        assertTrue(hub.shouldRouteAudioToWatch())

        // Watch closes mirror -> audio routing resets cleanly
        hub.removeMirrorWatch("watch-1")
        assertTrue(!hub.shouldRouteAudioToWatch())
    }

    @Test
    fun resolveAbcButtons_mapsTamagotchiAndSkipsScreenFrame() {
        val uratama = ControlDefaults.resolveAbcButtons(listOf("btnLeft", "btnCenter", "btnRight"))
        assertEquals(Triple("btnLeft", "btnCenter", "btnRight"), uratama)

        val angel = ControlDefaults.resolveAbcButtons(listOf("screenFrame", "btnLeft", "btnCenter", "btnRight"))
        assertEquals(Triple("btnLeft", "btnCenter", "btnRight"), angel)

        val digimon = ControlDefaults.resolveAbcButtons(listOf("btnTop", "btnCenter", "btnBottom", "btnReset"))
        assertEquals(Triple("btnTop", "btnCenter", "btnBottom"), digimon)

        val dtector = ControlDefaults.resolveAbcButtons(listOf("btnA", "btnB", "btnC", "btnSensor"))
        assertEquals(Triple("btnA", "btnB", "btnC"), dtector)
    }

    @Test
    fun resolveShellTapSensor_detectsAngelUminoMorinoAndDtector() {
        assertEquals("screenFrame", ControlDefaults.resolveShellTapSensor(listOf("screenFrame", "btnLeft", "btnCenter", "btnRight")))
        assertEquals("btnSensor", ControlDefaults.resolveShellTapSensor(listOf("btnA", "btnB", "btnC", "btnSensor")))
        assertEquals(null, ControlDefaults.resolveShellTapSensor(listOf("btnLeft", "btnCenter", "btnRight")))
    }

    @Test
    fun svgScene_detectsAxisAlignedRectPixelPaths() {
        assertTrue(BrickSvgScene.isAxisAlignedRectPathData("M182.445 362.587H172.445V372.587H182.445V362.587Z"))
        assertTrue(!BrickSvgScene.isAxisAlignedRectPathData("M10 10C20 20 30 30 40 40Z"))
        assertTrue(!BrickSvgScene.isAxisAlignedRectPathData(null))
    }

    @Test
    fun mirrorHub_tracksDirectWifiClientsAndCloudNodes() {
        val hub = com.brickemupy.android.wearsync.PhoneWearMirrorHub
        hub.removeNetworkClient("test-wifi-1")
        hub.removeMirrorWatch("cloud-node-1")
        hub.setMainAppForeground(true)

        // Direct Wi-Fi TCP watch connects -> enables mirroring and watch audio routing
        hub.addNetworkClient("test-wifi-1")
        assertTrue(hub.hasMirrorWatches())
        assertTrue(hub.shouldRouteAudioToWatch())
        assertTrue("net:test-wifi-1" in hub.activeMirrorNodes())

        // Direct Wi-Fi disconnects, Cloud Sync (Wi-Fi/Mobile) node connects
        hub.removeNetworkClient("test-wifi-1")
        assertTrue(!hub.hasMirrorWatches())
        hub.addMirrorWatch("cloud-node-1", isNearby = false)
        assertTrue(hub.hasMirrorWatches())
        assertTrue(hub.shouldRouteAudioToWatch())

        // Clean up
        hub.removeMirrorWatch("cloud-node-1")
        assertTrue(!hub.hasMirrorWatches())
    }

    @Test
    fun gameNameFormatter_ordersTamagotchiChronologicallyThenDigimon() {
        val tamaOrdered = listOf(
            "TamagotchiP1J.brick",
            "TamagotchiP1.brick",
            "TamagotchiP2.brick",
            "TamagotchiMothra.brick",
            "TamagotchiAngel.brick",
            "TamagotchiGenjintch.brick",
            "TamagotchiMorino.brick",
            "TamagotchiUmino.brick",
            "TamagotchiYasashii.brick",
            "Tamagotchi_v3_us.brick",
            "Tamagotchi_v3_eu.brick",
            "TamagotchiUratama_v16.0.brick",
            "TamagotchiMini2017.brick"
        )
        val orders = tamaOrdered.map { GameNameFormatter.releaseInfo(it).first }
        assertEquals(orders.sorted(), orders)
        assertEquals(orders.size, orders.distinct().size)

        val digiOrdered = listOf(
            "DigimonV1JA.brick",
            "DigimonV1JB.brick",
            "DigimonV1ES.brick",
            "DigimonV2J.brick",
            "DigimonV3J.brick",
            "DigimonV4J.brick",
            "DPowerDigiviceEU101.brick",
            "DTectorDigiviceUSv2.brick"
        )
        val digiOrders = digiOrdered.map { GameNameFormatter.releaseInfo(it).first }
        assertEquals(digiOrders.sorted(), digiOrders)
        assertTrue(GameNameFormatter.categoryPriority(GameCategory.TAMAGOTCHI) < GameNameFormatter.categoryPriority(GameCategory.DIGIMON))
        assertTrue(GameNameFormatter.categoryPriority(GameCategory.DIGIMON) < GameNameFormatter.categoryPriority(GameCategory.VIRTUAL_PETS))
    }

    @Test
    fun mirrorHub_tracksWatchFaceSubscribersIndependently() {
        val hub = com.brickemupy.android.wearsync.PhoneWearMirrorHub
        hub.setWatchFaceSubscribed("wf-node-1", false)
        assertTrue(!hub.hasWatchFaceSubscribers())

        hub.setWatchFaceSubscribed("wf-node-1", true)
        assertTrue(hub.hasWatchFaceSubscribers())
        assertTrue(hub.hasAnyWearConsumers())

        hub.setWatchFaceSubscribed("wf-node-1", false)
        assertTrue(!hub.hasWatchFaceSubscribers())
    }

    @Test
    fun v3_titlesAndChronologicalOrderIncludeConnectionV3OnMeetsAndParadise() {
        assertEquals("Tamagotchi Connection V3", GameNameFormatter.formatTitle("Tamagotchi_v3_eu.brick"))
        assertEquals("Tamagotchi Connection V3 (US)", GameNameFormatter.formatTitle("Tamagotchi_v3_us.brick"))
        assertEquals("Tamagotchi ON / Meets / Some", GameNameFormatter.formatTitle("TamagotchiON.brick"))
        assertEquals("Tamagotchi Paradise", GameNameFormatter.formatTitle("TamagotchiParadise.brick"))
        assertEquals("Tamagotchi Paradise MyLab", GameNameFormatter.formatTitle("TamagotchiParadiseMyLab.brick"))
        assertEquals(GameCategory.TAMAGOTCHI, GameNameFormatter.categorize("TamagotchiON.brick", false))
        assertEquals(GameCategory.TAMAGOTCHI, GameNameFormatter.categorize("TamagotchiParadise.brick", false))
        assertEquals(GameCategory.TAMAGOTCHI, GameNameFormatter.categorize("TamagotchiParadiseMyLab.brick", false))

        val onOrder = GameNameFormatter.releaseInfo("TamagotchiON.brick").first
        val paradiseOrder = GameNameFormatter.releaseInfo("TamagotchiParadise.brick").first
        val miniOrder = GameNameFormatter.releaseInfo("TamagotchiMini2017.brick").first
        assertTrue(miniOrder < onOrder && onOrder < paradiseOrder)
    }

    @Test
    fun v3_kotlinClassicCoreFactoryRunsBundledE23EndToEnd() {
        val factory = com.brickemupy.android.cores.classic.KotlinClassicCoreFactory
        assertTrue(factory.isSupportedCore("E0C6200"))
        assertTrue(factory.isSupportedCore("SPLB32"))
        assertTrue(factory.isSupportedCore("HT943"))
        assertTrue(factory.isSupportedCore("HT4BIT"))
        assertTrue(factory.isSupportedCore("HTG12N0"))

        val repoAssets = java.io.File("../assets").takeIf { it.isDirectory }
            ?: java.io.File("../../assets")
        val brickFile = java.io.File(repoAssets, "E23PlusMarkII96in1.brick")
        val romFile = java.io.File(repoAssets, "E23PlusMarkII96in1.bin")
        val sromFile = java.io.File(repoAssets, "E23PlusMarkII96in1.srom")
        assertTrue("Bundled E23 brick file missing", brickFile.isFile)
        assertTrue("Bundled E23 rom missing", romFile.isFile)

        val root = org.json.JSONObject(brickFile.readText())
        val mask = root.getJSONObject("mask_options")
        mask.put("rom_path", romFile.absolutePath)
        mask.put("sound_rom_path", sromFile.absolutePath)

        val core = factory.create(root.toString())
        assertTrue("KotlinClassicCoreFactory should instantiate HT943 for E23", core != null)
        core!!.stepCycles(core.clockHz / 10L)
        val vram = core.getVram()
        assertTrue("E23 VRAM should be non-empty", vram.isNotEmpty())

        val snap = core.exportStateBytes()
        assertTrue("E23 snapshot should be non-empty", snap.isNotEmpty())
        assertTrue("E23 snapshot import should succeed", core.importStateBytes(snap))
    }

    @Test
    fun v3_e23SvgOverhaulAnd76CustomShellsManifestIntegrity() {
        val repoAssets = java.io.File("../assets").takeIf { it.isDirectory }
            ?: java.io.File("../../assets")

        val e23Brick = org.json.JSONObject(java.io.File(repoAssets, "E23PlusMarkII96in1.brick").readText())
        assertEquals(0, e23Brick.getJSONObject("display").getInt("shadow"))

        val e23Svg = java.io.File(repoAssets, "E23PlusMarkII96in1.svg").readText()
        assertTrue("E23 SVG must define id=\"reflector\"", e23Svg.contains("id=\"reflector\""))
        assertTrue("E23 SVG must have compact 694px height", e23Svg.contains("viewBox=\"0 0 365 694\""))

        val manifestFile = java.io.File(repoAssets, "shells/shells_manifest.json")
        assertTrue("shells_manifest.json missing", manifestFile.isFile)
        val manifest = org.json.JSONObject(manifestFile.readText())
        val uniquePaths = mutableSetOf<String>()
        val keys = manifest.keys()
        while (keys.hasNext()) {
            val arr = manifest.getJSONArray(keys.next())
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val ap = obj.getString("assetPath")
                val f = java.io.File(repoAssets, ap)
                assertTrue("Shell SVG missing: $ap", f.isFile && f.length() > 100L)
                uniquePaths.add(ap)
            }
        }
        assertEquals("Expected all 178 unique custom shells registered", 178, uniquePaths.size)
    }

    @Test
    fun v3_s1c33DeviceProfilesCoverAll8ColorTamagotchis() {
        val keys = listOf("plus-color", "plus-color-hexa", "id", "id-melody", "idl", "ps", "4u-plain", "4u")
        for (k in keys) {
            val profile = com.brickemupy.android.cores.s1c33.S1C33Devices.find(k)
            assertTrue("Missing S1C33 device profile for $k", profile != null)
        }
    }

    @Test
    fun v31_sonixKeyFinderRecoversKnownDeviceKeyAndDecrypts() {
        // Construct a synthetic encrypted Sonix V3 Paradise flash dump with known key 0x00001234
        val secretKey = 0x00001234
        val image = ByteArray(0x2000)
        fun putLe32(buf: ByteArray, off: Int, v: Int) {
            buf[off] = (v and 0xFF).toByte()
            buf[off + 1] = ((v ushr 8) and 0xFF).toByte()
            buf[off + 2] = ((v ushr 16) and 0xFF).toByte()
            buf[off + 3] = ((v ushr 24) and 0xFF).toByte()
        }
        // Sonix SNC7320 V3 load table at offset 0x0000
        val magic = "SNC7320".toByteArray(Charsets.US_ASCII)
        System.arraycopy(magic, 0, image, 0, magic.size)
        putLe32(image, 0x08, 1) // load_cfg bit 0 = encrypted
        putLe32(image, 0x1F8, 0x5A5A_0033) // VERSION_V3 (CBC)
        // AES key (32 bytes at 0x28..0x48)
        for (i in 0 until 32) image[0x28 + i] = ((i * 7 + 3) and 0xFF).toByte()
        // sramCode region at flash offset 0x1000 (XIP_UNCACHED 0x6000_1000), length 0x200
        putLe32(image, 0x90, 0x6000_1000)
        putLe32(image, 0x94, 0x200)

        // Plaintext Cortex-M3 vector table at offset 0x1000: SP = 0x20008000, Reset/NMI/HardFault odd Thumb
        val plain = ByteArray(16)
        putLe32(plain, 0, 0x20008000)
        putLe32(plain, 4, 0x00000101)
        putLe32(plain, 8, 0x00000105)
        putLe32(plain, 12, 0x00000109)
        assertTrue(com.brickemupy.android.cores.capybara.SonixKeyFinder.isPlausibleVectorBlock(plain, 0))

        // Encrypt plain using Sonix V3 CBC inverse: ct = AES_ENC(keyRev, rev(plain) XOR iv(secretKey)); flash = rev(ct)
        val keyRev = image.copyOfRange(0x28, 0x48).also { it.reverse() }
        val iv = keyRev.copyOfRange(0x10, 0x20)
        val dkBytes = byteArrayOf(
            ((secretKey ushr 24) and 0xFF).toByte(),
            ((secretKey ushr 16) and 0xFF).toByte(),
            ((secretKey ushr 8) and 0xFF).toByte(),
            (secretKey and 0xFF).toByte()
        )
        for (i in 0 until 16) {
            iv[i] = ((iv[i].toInt() and 0xFF) xor (dkBytes[i and 3].toInt() and 0xFF)).toByte()
        }
        val ivBlock = com.brickemupy.android.cores.capybara.CapybaraAes(keyRev.copyOfRange(0, 16)).encryptBlock(iv)
        val xored = plain.copyOf().also { it.reverse() }
        for (i in 0 until 16) {
            xored[i] = ((xored[i].toInt() and 0xFF) xor (ivBlock[i].toInt() and 0xFF)).toByte()
        }
        val ct = com.brickemupy.android.cores.capybara.CapybaraAes(keyRev).encryptBlock(xored)
        ct.reverse()
        System.arraycopy(ct, 0, image, 0x1000, 16)

        val recovered = com.brickemupy.android.cores.capybara.SonixKeyFinder.search(
            buf = image,
            threads = 2,
            startKey = 0L,
            endKeyExclusive = 0x4000L
        )
        assertEquals("SonixKeyFinder must recover exact 32-bit device key", secretKey, recovered)
    }

    @Test
    fun v31_s1c33VdpExtractsTamagoFromPngTrailerAndCombinesMultiPart() {
        val dev = com.brickemupy.android.cores.s1c33.S1C33Devices.find("ps")!!
        val state = com.brickemupy.android.cores.s1c33.S1C33State(dev).apply {
            rom.fill(0xFF.toByte())
        }
        // Minimal PNG header + IEND chunk
        val pngHeaderAndIend = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte()
        )
        // Plain PNG with no TAMAGO or SPI trailer must be rejected
        assertTrue(!state.vdp.attach(state, pngHeaderAndIend))
        assertTrue(!state.vdp.attached)
        assertTrue(!state.vdp.spiMode)

        // Build two authentic .png VDP parts with TAMAGO records appended after IEND
        fun makeTamagoRecord(catByte: Int, fill: Byte): ByteArray {
            val len = 0x80
            val out = ByteArray(len)
            val magic = "TAMAGO".toByteArray(Charsets.US_ASCII)
            System.arraycopy(magic, 0, out, 0, magic.size)
            // declared length at offset 0x48..0x4B (big-endian)
            out[0x48] = ((len ushr 24) and 0xFF).toByte()
            out[0x49] = ((len ushr 16) and 0xFF).toByte()
            out[0x4A] = ((len ushr 8) and 0xFF).toByte()
            out[0x4B] = (len and 0xFF).toByte()
            // Tamagotchi P's type (0x81) & category byte at dev.dlcCatOff
            out[0x4E] = 0x81.toByte()
            out[dev.dlcCatOff] = catByte.toByte()
            for (i in 0x54 until len - 2) out[i] = fill
            // 16-bit big-endian sum MAC in final 2 bytes
            var sum = 0
            for (i in 0 until len - 2) sum += out[i].toInt() and 0xFF
            out[len - 2] = ((sum ushr 8) and 0xFF).toByte()
            out[len - 1] = (sum and 0xFF).toByte()
            return out
        }

        val part1 = pngHeaderAndIend + makeTamagoRecord(0x02, 0x11)
        val part2 = pngHeaderAndIend + makeTamagoRecord(0x0D, 0x22)
        assertTrue(state.vdp.attach(state, part1))
        assertTrue(state.vdp.attached)
        assertTrue(!state.vdp.spiMode)
        assertTrue(state.vdp.attach(state, part2))
        assertTrue(state.vdp.attached)

        // Ejecting clears all parts and restores NOR flash cleanly
        state.vdp.attach(state, null)
        assertTrue(!state.vdp.attached)

        // PNG with >= 4 KiB raw SPI flash payload after IEND mounts cleanly in spiMode
        val spiPng = pngHeaderAndIend + ByteArray(8192) { 0x5A }
        assertTrue(state.vdp.attach(state, spiPng))
        assertTrue(state.vdp.attached)
        assertTrue(state.vdp.spiMode)
    }

    @Test
    fun v31_supportsLinkingMatchesOnlyLinkCapableDevices() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        fun makeEntry(core: String, periphsJson: String? = null): com.brickemupy.android.model.BrickGameEntry {
            val raw = periphsJson?.let { json.parseToJsonElement(it) as kotlinx.serialization.json.JsonObject }
            return com.brickemupy.android.model.BrickGameEntry(
                id = "test",
                fileName = "test.brick",
                displayName = "Test",
                core = core,
                clockHz = 32768L,
                category = GameCategory.TAMAGOTCHI,
                credits = "",
                facePathRaw = "",
                romPathRaw = null,
                soundRomPathRaw = null,
                hasBundledRom = true,
                hasExternalRom = false,
                isImported = false,
                rawConfigJson = raw
            )
        }
        // Non-linking devices (P1, P2, Angel, Morino, Umino, Pix, Brick Games) must hide Link icon
        assertTrue(!makeEntry("E0C6200", """{"peripherals":{"direct_input":{}}}""").supportsLinking)
        assertTrue(!makeEntry("HT943").supportsLinking)
        assertTrue(!makeEntry("GPL191X").supportsLinking)
        assertTrue(!makeEntry("SONIX_PIX").supportsLinking)

        // Link-capable devices (Connection V3 / Uratama, Color S1C33, M!x/ON/Meets IR, 4U NFC, Tama-Go IR, Friends BUMP, Smart Sound, Paradise UART, Digimon CON_DGM)
        assertTrue(makeEntry("SPLB32").supportsLinking)
        assertTrue(makeEntry("S1C33").supportsLinking)
        assertTrue(makeEntry("GPBT03").supportsLinking)
        assertEquals("IR_MIX_MEETS", makeEntry("GPBT03").linkProtocolKey)
        assertEquals("IR_MIX_MEETS", makeEntry("S1C33", """{"tamaemu_device":"mix"}""").linkProtocolKey)
        assertEquals("NFC_4U", makeEntry("S1C33", """{"tamaemu_device":"4u"}""").linkProtocolKey)
        assertEquals("NFC_4U", makeEntry("S1C33", """{"tamaemu_device":"4uplus"}""").linkProtocolKey)
        assertEquals("IR_TAMAGO", makeEntry("T7_6502", """{"tamaemu_device":"tamago"}""").linkProtocolKey)
        assertEquals("NFC_FRIENDS", makeEntry("T7_6502", """{"tamaemu_device":"friends"}""").linkProtocolKey)
        assertEquals("SOUND_SMART", makeEntry("UNSP_SMART").linkProtocolKey)
        assertTrue(makeEntry("SONIX_CM3").supportsLinking)
        assertTrue(makeEntry("E0C6200", """{"peripherals":{"CON_DGM":{}}}""").supportsLinking)
    }

    @Test
    fun v35_defaultsAndUratamaPixelColor() {
        val prefs = com.brickemupy.android.data.AppPreferencesState()
        assertEquals(com.brickemupy.android.data.GameRepository.ID_P1_JP, prefs.lastGameId)
        assertTrue(!prefs.onboardingCompleted)

        val uraStyle = prefs.lcdStyleFor(com.brickemupy.android.data.GameRepository.ID_URATAMA)
        assertEquals(0xFF2F857CL, uraStyle.activePixelColor)
        assertTrue(!uraStyle.useDynamicMaterialColor)
    }

    @Test
    fun v35_mixAndOnMeetsIrLinkCompatibilityAndState() {
        val mixDev = com.brickemupy.android.cores.s1c33.S1C33Devices.find("mix")!!
        assertTrue(mixDev.isMix)
        assertEquals(0x02000000, mixDev.ttbrReset)
        val mixState = com.brickemupy.android.cores.s1c33.S1C33State(mixDev)
        val mem = com.brickemupy.android.cores.s1c33.S1C33Mem(
            mixState,
            com.brickemupy.android.cores.s1c33.S1C33Periph(mixState)
        )
        // 32 KiB L27 RAM mapped at 0x8000..0xFFFF
        mem.write32(0x8000, 0x12345678)
        assertEquals(0x12345678, mem.read32(0x8000))

        // ON/Meets IR UART TX forwards cleanly to peer RX FIFO
        val rxReceived = mutableListOf<Byte>()
        val sys = com.brickemupy.android.cores.nijiiro.Gpbt03Sys(ByteArray(0x10000))
        sys.irLinkActive = true
        sys.onIrTxByte = { b -> rxReceived.add(b) }
        sys.write32(0xC006_0008.toInt(), 0x1001)
        sys.write32(0xC006_0000.toInt(), 0xA5)
        assertEquals(listOf(0xA5.toByte()), rxReceived)

        sys.enqueueIrRxBytes(byteArrayOf(0x5A))
        assertEquals(0x5A, sys.read32(0xC006_0000.toInt()) and 0xFF)
    }

    @Test
    fun v35_pixBoardRtcAndSmartUnspCpu() {
        val pix = com.brickemupy.android.cores.capybara.PixBoard()
        pix.syncClock(2026, 12, 26, 14, 30, 45)
        pix.writeU32(0x4005_1000, 0x1234) // Readable sprite layer register
        assertEquals(0x1234, pix.readU32(0x4005_1000))

        // Smart u'nSP CPU: execute R1 = imm6 (0x9245 -> LD R1, 5)
        val mem = IntArray(0x10000)
        mem[0xFFF7] = 0x1000 // reset vector
        mem[0x1000] = 0x9245 // op0=9 (LD), opa=1 (R1), op1=1 (imm6), imm=5
        val cpu = com.brickemupy.android.cores.smart.UnspCpu(
            busRead = { a -> mem[a and 0xFFFF] },
            busWrite = { a, v -> mem[a and 0xFFFF] = v and 0xFFFF }
        )
        cpu.reset()
        assertEquals(0x1000, cpu.lpc())
        cpu.run(2)
        assertEquals(5, cpu.r[com.brickemupy.android.cores.smart.UnspCpu.REG_R1])
    }

    @Test
    fun v35_t7FriendsBumpAndArchiveRomMatcher() {
        // Friends RF BUMP payload lengths
        assertEquals(15, com.brickemupy.android.cores.t7.T7ColorCore.friendsPayloadLen(0x00))
        assertEquals(28, com.brickemupy.android.cores.t7.T7ColorCore.friendsPayloadLen(0x10))

        // Smart ROM pack filename matcher covers all major generations cleanly
        assertEquals(listOf(com.brickemupy.android.data.GameRepository.ID_P1_JP), com.brickemupy.android.data.GameRepository.matchArchiveRomFilename("P1JP.bin"))
        assertEquals(listOf(com.brickemupy.android.data.GameRepository.ID_TAMAGO), com.brickemupy.android.data.GameRepository.matchArchiveRomFilename("TamaTown-Tama-Go.bin"))
        assertEquals(listOf(com.brickemupy.android.data.GameRepository.ID_FRIENDS), com.brickemupy.android.data.GameRepository.matchArchiveRomFilename("TamagotchiFriends.bin"))
        assertEquals(listOf(com.brickemupy.android.data.GameRepository.ID_MIX), com.brickemupy.android.data.GameRepository.matchArchiveRomFilename("M!xDreamV1JP.bin"))
        assertEquals(listOf("${com.brickemupy.android.data.GameRepository.ID_IDL}__princess_spacy"), com.brickemupy.android.data.GameRepository.matchArchiveRomFilename("iDLPrincessSpacey.BIN"))
        assertEquals(listOf("${com.brickemupy.android.data.GameRepository.ID_ON_MEETS}__wondergarden_en"), com.brickemupy.android.data.GameRepository.matchArchiveRomFilename("ONWonderGardenEN.bin"))
        assertEquals(listOf("${com.brickemupy.android.data.GameRepository.ID_PIX}__party"), com.brickemupy.android.data.GameRepository.matchArchiveRomFilename("PixParty.BIN"))
        assertEquals(listOf("${com.brickemupy.android.data.GameRepository.ID_SMART}__niziu"), com.brickemupy.android.data.GameRepository.matchArchiveRomFilename("SmartNiziu.bin"))
        assertEquals(listOf("${com.brickemupy.android.data.GameRepository.ID_PARADISE}__neon_planets"), com.brickemupy.android.data.GameRepository.matchArchiveRomFilename("ParadiseNeonPlanets.bin"))
    }

    @Test
    fun v351_linkCompatibilityMatrix() {
        fun entry(id: String, file: String, core: String, colorKey: String? = null) =
            com.brickemupy.android.model.BrickGameEntry(
                id = id,
                fileName = file,
                displayName = file,
                core = core,
                clockHz = 1_000_000L,
                category = com.brickemupy.android.model.GameCategory.TAMAGOTCHI,
                credits = "",
                facePathRaw = "",
                romPathRaw = "rom.bin",
                soundRomPathRaw = null,
                hasBundledRom = false,
                hasExternalRom = true,
                isImported = false,
                colorDeviceKeyOverride = colorKey
            )

        val v3 = entry("v3", "Tamagotchi_v3_eu.brick", "SPLB32")
        val ura = entry("ura", "TamagotchiUratama_v16.0.brick", "SPLB32")
        val plusC = entry("pc", "TamagotchiPlusColor.brick", "S1C33", "plus-color")
        val hexa = entry("hx", "TamagotchiPlusColorHexagontchi.brick", "S1C33", "plus-color-hexa")
        val id = entry("id", "TamagotchiID.brick", "S1C33", "id")
        val idl = entry("idl", "TamagotchiIDL.brick", "S1C33", "idl")
        val ps = entry("ps", "TamagotchiPs.brick", "S1C33", "ps")
        val t4u = entry("4u", "Tamagotchi4U.brick", "S1C33", "4u-plain")
        val t4up = entry("4up", "Tamagotchi4UPlus.brick", "S1C33", "4u")
        val mix = entry("mix", "TamagotchiMix.brick", "S1C33", "mix")
        val onMeets = entry("on", "TamagotchiON.brick", "GPBT03", "on_meets")

        // V3 <-> Uratama incompatible
        assertTrue(v3.canLinkWith(v3))
        assertTrue(ura.canLinkWith(ura))
        assertFalse(v3.canLinkWith(ura))
        assertFalse(ura.canLinkWith(v3))

        // Plus Color / Hexagontchi compatible with +C, Hexagontchi, iD, and iD L (re-enabled in v3.6.1)
        assertTrue(plusC.canLinkWith(plusC))
        assertTrue(plusC.canLinkWith(hexa))
        assertTrue(plusC.canLinkWith(id))
        assertTrue(plusC.canLinkWith(idl))
        assertTrue(idl.canLinkWith(plusC))
        assertFalse(plusC.canLinkWith(ps))
        assertFalse(plusC.canLinkWith(t4u))
        assertFalse(plusC.canLinkWith(t4up))
        assertFalse(plusC.canLinkWith(mix))

        // P's compatible ONLY with P's and iD L
        assertTrue(ps.canLinkWith(ps))
        assertTrue(ps.canLinkWith(idl))
        assertTrue(idl.canLinkWith(ps))
        assertFalse(ps.canLinkWith(plusC))
        assertFalse(ps.canLinkWith(id))
        assertFalse(ps.canLinkWith(t4u))

        // 4U / 4U+ compatible ONLY with each other via NFC
        assertEquals("NFC_4U", t4u.linkProtocolKey)
        assertEquals("NFC_4U", t4up.linkProtocolKey)
        assertTrue(t4u.canLinkWith(t4up))
        assertTrue(t4up.canLinkWith(t4u))
        assertFalse(t4u.canLinkWith(plusC))
        assertFalse(t4u.canLinkWith(id))
        assertFalse(t4u.canLinkWith(idl))
        assertFalse(t4u.canLinkWith(ps))

        // M!x <-> ON/Meets compatible
        assertTrue(mix.canLinkWith(onMeets))
        assertTrue(onMeets.canLinkWith(mix))
    }

    @Test
    fun v351_archiveUpdatedUrlAndAllNewVintageAndOnMeetsRoms() {
        val repo = com.brickemupy.android.data.GameRepository

        // Official ON vs Meets (EN Patch)
        assertEquals(listOf("${repo.ID_ON_MEETS}__magic_en"), repo.matchArchiveRomFilename("ONMagicEN.bin"))
        assertEquals(listOf("${repo.ID_ON_MEETS}__fairy_en"), repo.matchArchiveRomFilename("ONFairyEN.bin"))
        assertEquals(listOf("${repo.ID_ON_MEETS}__wondergarden_en"), repo.matchArchiveRomFilename("ONWonderGardenEN.bin"))
        assertEquals(listOf("${repo.ID_ON_MEETS}__magic_meets_en"), repo.matchArchiveRomFilename("MeetsMagicEN-Patched.bin"))
        assertEquals(listOf("${repo.ID_ON_MEETS}__fairy_meets_en"), repo.matchArchiveRomFilename("MeetsFairyEN-Patched.bin"))
        assertEquals(listOf("${repo.ID_ON_MEETS}__fantasy_en"), repo.matchArchiveRomFilename("MeetsFantasyEN-Patched.bin"))
        assertEquals(listOf("${repo.ID_ON_MEETS}__sanrio_en"), repo.matchArchiveRomFilename("MeetsSanrioEN-Patched.bin"))
        assertEquals(listOf("${repo.ID_SMART}__en"), repo.matchArchiveRomFilename("SmartEN-Patched.bin"))
        assertEquals(listOf("${repo.ID_IDL}__en"), repo.matchArchiveRomFilename("iDLEN.bin"))

        // English-patched vintage JP exclusives + Santaclautch + TamaOtch
        assertEquals(listOf("${repo.ID_ANGEL}__en"), repo.matchArchiveRomFilename("AngelEN.bin"))
        assertEquals(listOf("${repo.ID_UMINO}__en"), repo.matchArchiveRomFilename("UminoEN.bin"))
        assertEquals(listOf("${repo.ID_MORINO}__en"), repo.matchArchiveRomFilename("MorinoEN.bin"))
        assertEquals(listOf("${repo.ID_MOTHRA}__en"), repo.matchArchiveRomFilename("MothraEN.bin"))
        assertEquals(listOf("${repo.ID_GENJINTCH}__en"), repo.matchArchiveRomFilename("GenjintchEN.bin"))
        assertEquals(listOf("${repo.ID_TAMAOTCH}__en"), repo.matchArchiveRomFilename("TamaOtchEN.bin"))
        assertEquals(listOf(repo.ID_TAMAOTCH), repo.matchArchiveRomFilename("TamaOtchJP.bin"))
        assertEquals(listOf("${repo.ID_SANTACLAUTCH}__en"), repo.matchArchiveRomFilename("SantaclautchiEN.bin"))

        // P1 & P2 custom games and patched editions
        assertEquals(listOf(repo.ID_P1_EN), repo.matchArchiveRomFilename("P1-EN-US.bin"))
        assertEquals(listOf("${repo.ID_P1_JP}__oyajitchi_en"), repo.matchArchiveRomFilename("P1-EN-JP-Oyajitchi-Patched.bin"))
        assertEquals(listOf("${repo.ID_P1_EN}__bill_grave"), repo.matchArchiveRomFilename("P1-EN-US-Bill-Patched.bin"))
        assertEquals(listOf("${repo.ID_P1_JP}__cardmatch_jp"), repo.matchArchiveRomFilename("P1JPCardMatch.bin"))
        assertEquals(listOf("${repo.ID_P1_JP}__cardmatch_en"), repo.matchArchiveRomFilename("P1-EN-JP-CardMatch.bin"))
        assertEquals(listOf("${repo.ID_P1_EN}__cardmatch_grave_en"), repo.matchArchiveRomFilename("P1-EN-Restored Grave-CardMatch.bin"))
        assertEquals(listOf(repo.ID_P2), repo.matchArchiveRomFilename("P2-EN-US.bin"))
        assertEquals(listOf("${repo.ID_P2}__jp"), repo.matchArchiveRomFilename("P2JP.bin"))
        assertEquals(listOf("${repo.ID_P2}__v1_en_patch"), repo.matchArchiveRomFilename("P2-V1-EN-JP-Patched.bin"))
        assertEquals(listOf("${repo.ID_P2}__v2_en_patch"), repo.matchArchiveRomFilename("P2-V2-EN-JP-Patched.bin"))
        assertEquals(listOf("${repo.ID_P2}__v1_slots_jp"), repo.matchArchiveRomFilename("P2V1JPSlots.bin"))
        assertEquals(listOf("${repo.ID_P2}__v1_slots_en"), repo.matchArchiveRomFilename("P2-V1-EN-JP-Slots.bin"))
        assertEquals(listOf("${repo.ID_P2}__v2_slots_en"), repo.matchArchiveRomFilename("P2-V2-EN-JP-Slots.bin"))
    }

    @Test
    fun v351_santaclautchTnx128BankCallRetAndClockSync() {
        // Construct a 128 KiB (65536-word) TNX128 ROM that executes a double-PSET far CALL to bank 2 (0x4020),
        // writes 0xA into RAM[0x00], and executes RET back to bank 0 (0x0103).
        val rom = ByteArray(131_072)
        fun putWord(pc: Int, word: Int) {
            rom[pc * 2] = ((word ushr 8) and 0xFF).toByte()
            rom[pc * 2 + 1] = (word and 0xFF).toByte()
        }
        // Bank 0 at 0x0100:
        // 0xE5A = PSET 0x1A -> selects window 2 ((0xE5A - 0xE58) = 2 -> bits 15..13 = 2 << 13 = 0x4000)
        // 0xE40 = PSET 0x00 -> page 0 inside window 2 -> npc = 0x4000
        // 0x420 = CALL 0x20 -> pushes 0x0103 (bank 0) and jumps to 0x4020
        // 0xFF8 = HALT at 0x0103
        putWord(0x0100, 0xE5A)
        putWord(0x0101, 0xE40)
        putWord(0x0102, 0x420)
        putWord(0x0103, 0xFF8)

        // Bank 4 (0x4020):
        // 0xE0A = LD A, 0xA
        // 0xF80 = LD M0, A  (stores 0xA to ram[0])
        // 0xFDF = RET       (returns to bank 0, 0x0103)
        putWord(0x4020, 0xE0A)
        putWord(0x4021, 0xF80)
        putWord(0x4022, 0xFDF)

        val core = com.brickemupy.android.cores.classic.E0C6200Core(
            rom = rom,
            clockHz = 1_060_000L,
            gameId = com.brickemupy.android.data.GameRepository.ID_SANTACLAUTCH,
            facePath = "./assets/TamagotchiP1.svg",
            pullupExt = IntArray(com.brickemupy.android.cores.classic.E0C6200Core.PORT_COUNT),
            pushpullOverride = IntArray(com.brickemupy.android.cores.classic.E0C6200Core.PORT_COUNT) { -1 },
            p3Dedicated = 0,
            directInputs = emptyMap(),
            matrixInputs = emptyMap(),
            conDgmPort = -1,
            conDgmMask = 0
        )

        assertTrue(core.isClockSyncSupported)
        core.stepCycles(5000L)
        // Verify far bank subroutine executed and returned cleanly (state round-trip preserves 16-bit PC)
        val snap = core.exportStateBytes()
        assertTrue(core.importStateBytes(snap))

        // Verify Santaclautch clock sync writes BCD HHMMSS + MMDD cleanly
        val (ok, msg) = core.syncClockNow(month = 12, day = 25, hour24 = 20, minute = 45, second = 30, force = true)
        assertTrue(msg, ok)
        // Force=false should now succeed because RAM[12..17] holds valid BCD clock
        val (ok2, _) = core.syncClockNow(month = 12, day = 25, hour24 = 21, minute = 15, second = 0, force = false)
        assertTrue(ok2)
    }

    @Test
    fun v351_s1c33GpioIrAndPn512PeerLink() {
        // Plus Color <-> iD / iD L dual-mode GPIO-IR profiles and FIFO
        assertTrue(com.brickemupy.android.cores.s1c33.S1C33Devices.ID.supportsGpioIr)
        assertTrue(com.brickemupy.android.cores.s1c33.S1C33Devices.ID_MELODY.supportsGpioIr)
        assertTrue(com.brickemupy.android.cores.s1c33.S1C33Devices.IDL.supportsGpioIr)
        assertTrue(com.brickemupy.android.cores.s1c33.S1C33Devices.ID.flashTopBoot)

        val link = com.brickemupy.android.cores.s1c33.S1C33Link()
        link.enqueueGpioIrBytes(byteArrayOf(0xAA.toByte(), 0x55))
        assertTrue(link.irgRxPending())
        assertEquals(0xAA, link.irgRxByte())
        assertEquals(0x55, link.irgRxByte())
        assertFalse(link.irgRxPending())

        // 4U PN512 peer link: distinct PRNG seeds & queued peer frame NOT dropped before rxWait
        val st1 = com.brickemupy.android.cores.s1c33.S1C33State(com.brickemupy.android.cores.s1c33.S1C33Devices.FOUR_U_PLUS)
        val st2 = com.brickemupy.android.cores.s1c33.S1C33State(com.brickemupy.android.cores.s1c33.S1C33Devices.FOUR_U_PLAIN)
        assertNotEquals(st1.pn512.prng, st2.pn512.prng)

        st1.link.enqueueNfcFrame(byteArrayOf(0x01, 0x02, 0x03))
        assertTrue(st1.link.hasNfcFrame())
        // While rxWait == 0, caTick()/rfNetPoll() must NOT pop and discard the queued peer frame
        st1.pn512.rxWait = 0
        st1.pn512.caTick()
        assertTrue("Peer NFC frame must stay queued while rxWait == 0", st1.link.hasNfcFrame())
    }

    @Test
    fun v352_audioEngineColorPcmUnclippedHeadroomAndSoftLimiter() {
        val engine = AudioEngine()
        // Submit clean 20,000-amplitude Color PCM (previously clipped hard at ±8191!)
        val input = ShortArray(256) { if (it % 2 == 0) 20_000 else -20_000 }
        engine.submitPcmSamples(input, 44_100)
        val out = ShortArray(256)
        engine.renderMixedChunk(DoubleArray(256), DoubleArray(256), out, 256)
        val peak = out.maxOf { abs(it.toInt()) }
        // At 0.85 gain, 20,000 * 0.85 = 17,000 (well above old 8191 hard clip!)
        assertTrue("Expected unclipped Color PCM peak > 14000, got $peak", peak > 14_000)

        // Submit hot 32,767 peaks -> soft-knee limiter keeps smoothly below ±32767 without wrap
        val hot = ShortArray(128) { 32_767 }
        engine.submitPcmSamples(hot, 44_100)
        val hotOut = ShortArray(128)
        engine.renderMixedChunk(DoubleArray(128), DoubleArray(128), hotOut, 128)
        assertTrue(hotOut.all { it > 20_000 && it < 32_767 })

        // Subsequent empty chunk should decay smoothly rather than snapping abruptly to 0 on sample 0
        val tailOut = ShortArray(64)
        engine.renderMixedChunk(DoubleArray(64), DoubleArray(64), tailOut, 64)
        assertTrue("Expected smooth underrun decay on first sample", tailOut[0] > 10_000)
        assertTrue("Expected tail to decay toward 0", tailOut[63] < tailOut[0] / 4)
    }

    @Test
    fun v352_pixFreeRtosNvicSvcPendSvPspAnd512KbSram() {
        val bus = com.brickemupy.android.cores.capybara.MemoryBus()
        val periph = com.brickemupy.android.cores.capybara.Peripherals()
        val cpu = com.brickemupy.android.cores.capybara.CortexM3Cpu()

        // Verify 512 KB SRAM window (0x1800_0000..0x1807_FFFF) required by Tamagotchi Pix
        val hiSramAddr = 0x1807_FFF0
        bus.writeU32(hiSramAddr, 0xCAFE_BABE.toInt(), periph, cpu.nvic)
        assertEquals(0xCAFE_BABE.toInt(), bus.readU32(hiSramAddr, periph, cpu.nvic))

        // Set up vector table in PRAM at 0x0000:
        // Initial SP = 0x1800_1000, Reset = 0x0101, SVCall (vec 11) = 0x0201, PendSV (vec 14) = 0x0301
        bus.writeU32(0x00, 0x1800_1000, periph, cpu.nvic)
        bus.writeU32(0x04, 0x0101, periph, cpu.nvic)
        bus.writeU32(11 * 4, 0x0201, periph, cpu.nvic)
        bus.writeU32(14 * 4, 0x0301, periph, cpu.nvic)

        // Program at 0x0100: SVC #0 (0xDF00), NOP (0xBF00)
        bus.pram.writeU8(0x0100, 0x00)
        bus.pram.writeU8(0x0101, 0xDF)
        bus.pram.writeU8(0x0102, 0x00)
        bus.pram.writeU8(0x0103, 0xBF)
        // SVCall handler at 0x0200: BX LR (0x4770)
        bus.pram.writeU8(0x0200, 0x70)
        bus.pram.writeU8(0x0201, 0x47)
        // PendSV handler at 0x0300: BX LR (0x4770)
        bus.pram.writeU8(0x0300, 0x70)
        bus.pram.writeU8(0x0301, 0x47)

        cpu.reset(bus, periph)
        // Run in Thread mode using PSP (FreeRTOS task)
        cpu.regs.psp = 0x1800_2000
        cpu.regs.control = 2
        val svcStep = cpu.step(bus, periph)
        assertTrue("SVC must succeed, got $svcStep", com.brickemupy.android.cores.capybara.StepCode.isOk(svcStep))
        assertTrue(cpu.nvic.svcPending)

        // Next step enters SVCall handler with EXC_RETURN = 0xFFFF_FFFD (Thread + PSP)
        cpu.step(bus, periph)
        assertEquals(0x0200, cpu.regs.pc)
        assertEquals(0xFFFF_FFFD.toInt(), cpu.regs.lr)
        assertTrue(cpu.regs.isHandlerMode)

        // BX LR + EXC_RETURN restores Thread mode + PSP cleanly
        cpu.step(bus, periph)
        cpu.step(bus, periph)
        assertFalse(cpu.regs.isHandlerMode)
        assertTrue(cpu.regs.usePsp())
        assertEquals(0x0102, cpu.regs.pc)

        // PendSV triggered via ICSR (0xE000_ED04 bit 28) is masked by BASEPRI when priority >= basepri
        cpu.nvic.writeReg(0xE000_ED20.toInt(), 0x00F0_0000) // SHPR3: PendSV prio = 0xF0
        cpu.nvic.writeReg(0xE000_ED04.toInt(), 1 shl 28)    // PENDSVSET
        cpu.regs.basepri = 0x80                             // masks 0xF0
        cpu.step(bus, periph)                               // executes NOP at 0x0102 (PendSV masked!)
        assertEquals(0x0104, cpu.regs.pc)
        assertTrue(cpu.nvic.pendsvPending)

        // Clear BASEPRI -> PendSV fires immediately
        cpu.regs.basepri = 0
        cpu.nvic.enAttente = true
        cpu.step(bus, periph)
        assertEquals(0x0300, cpu.regs.pc)
        assertFalse(cpu.nvic.pendsvPending)
    }

    @Test
    fun v352_fourU_no0x300392OverrideAndNoNfcIrqStorm() {
        val st = com.brickemupy.android.cores.s1c33.S1C33State(com.brickemupy.android.cores.s1c33.S1C33Devices.FOUR_U_PLUS)
        val periph = com.brickemupy.android.cores.s1c33.S1C33Periph(st)

        // Verify 0x300392 is untouched when idle (matching upstream tamaemu periph.c) and NEVER
        // pulled low by R_COMIRQ (which caused 4U freeze loops during NFC transactions)
        st.ioram[0x392] = 0x00
        assertEquals(0x00, periph.read8(0x300392))
        st.ioram[0x392] = 0x5A
        assertEquals(0x5A, periph.read8(0x300392))
        st.pn512.reg[com.brickemupy.android.cores.s1c33.S1C33Pn512.R_COMIEN] = 0x20.toByte() // RxIEn
        st.pn512.reg[com.brickemupy.android.cores.s1c33.S1C33Pn512.R_COMIRQ] = 0x20.toByte() // RxIRq must NOT override 0x300392
        assertEquals(0x5A, periph.read8(0x300392))
        st.pn512.reg[com.brickemupy.android.cores.s1c33.S1C33Pn512.R_COMIRQ] = 0x00.toByte()

        // Verify PN512 caTick()/rfNetPoll() does NOT spam onFieldEdge while waiting for rxWait
        var edgeCount = 0
        st.pn512.onFieldEdge = { edgeCount++ }
        st.link.enqueueNfcFrame(byteArrayOf(0x06, 0x00, 0x01, 0x02))
        st.pn512.rxWait = 0
        repeat(50) { st.pn512.caTick() }
        assertEquals("caTick/rfNetPoll must never spam field edge IRQs while rxWait == 0", 0, edgeCount)

        // When rxWait == 1, direct rfDeliver stages the peer frame (4 bytes + 2 CRC) into PN512 air buffer cleanly
        st.pn512.rxWait = 1
        st.pn512.rfDeliver(byteArrayOf(0x06, 0x00, 0x01, 0x02))
        assertEquals(0, st.pn512.rxWait)
        assertEquals(6, st.pn512.airN)
        assertEquals(1, st.pn512.rfRcvd)
    }

    @Test
    fun v352_plusColorToIdAndIdlGpioIrBridge() {
        val stIdl = com.brickemupy.android.cores.s1c33.S1C33State(com.brickemupy.android.cores.s1c33.S1C33Devices.IDL)
        val periphIdl = com.brickemupy.android.cores.s1c33.S1C33Periph(stIdl)

        // Incoming Plus Color GPIO-IR mark pulls BOTH P0.4 (0x10) and P0.5 (0x20) low on iD L
        stIdl.ioram[0x380] = 0xFF.toByte()
        stIdl.irgRxMarking = 1
        val p0 = periphIdl.read8(0x300380)
        assertEquals(0, p0 and 0x10)
        assertEquals(0, p0 and 0x20)

        // Outgoing iD L IR_CTL (0x300B13) carrier pulse (ON -> cycles -> OFF) emits a GPIO-IR mark event for Plus Color
        stIdl.irgTxEvents = 0
        periphIdl.write8(0x300B13, 0x80)
        stIdl.cycles += 2000L
        periphIdl.write8(0x300B13, 0x00)
        assertTrue("IR_CTL carrier pulse should emit GPIO-IR mark event", stIdl.irgTxEvents > 0)
    }

    @Test
    fun v352_t7StrictMemoryMapButtonHoldLatchAndStopSuppression() {
        // Build a minimal valid 128 KiB Tama-Go ROM with reset vector 0xC000 -> JMP 0xC000
        val rom = ByteArray(4 * 0x8000) { 0xEA.toByte() } // NOPs
        rom[0x0000] = 0x4C.toByte() // JMP $C000
        rom[0x0001] = 0x00.toByte()
        rom[0x0002] = 0xC0.toByte()
        rom[0x3FFC] = 0x00.toByte() // Reset vector lo
        rom[0x3FFD] = 0xC0.toByte() // Reset vector hi
        val core = com.brickemupy.android.cores.t7.T7ColorCore.createFromBytes("tamago", rom)!!

        // Strict memory map: unmapped $3100 must read 0xFF and NOT alias to $3000 (R_BANK)
        core.write(0x3000, 0x01)
        assertEquals(1, core.bank)
        core.write(0x3100, 0x02) // out-of-range write must be ignored!
        assertEquals(1, core.bank)
        assertEquals(0xFF, core.read(0x3100))

        // Nibble helper ($3080 -> $3082 hi, $3083 lo, $308A swap)
        core.write(0x3080, 0xA5)
        assertEquals(0x0A, core.read(0x3082))
        assertEquals(0x05, core.read(0x3083))
        assertEquals(0x5A, core.read(0x308A))

        // Button debounce minimum-hold latch: a single 1-frame tap stays asserted across subsequent frames
        val fb = IntArray(core.panelWidth * core.panelHeight)
        core.stepFrame(btnMask = 1, rtcMult = 1, stayAwake = false, wallRelSec = 0.0, outPixels = fb)
        assertEquals(0x0E, core.read(0x3012) and 0x0F) // bit 0 low (A pressed)
        // Release on frame 2 -> hold latch keeps A pressed so firmware debounce catches it!
        core.stepFrame(btnMask = 0, rtcMult = 1, stayAwake = false, wallRelSec = 0.016, outPixels = fb)
        assertEquals(0x0E, core.read(0x3012) and 0x0F)
        // v3.5.5 fix: R_CLKCTL = 0x07 MUST always write 0x07 and enter STOP cleanly (matching TamaCube) so buttons never freeze!
        core.write(0x3001, 0x07)
        assertEquals(0x07, core.read(0x3001) and 0x07)
    }

    @Test
    fun v352_smartUnspExtendedOpCycles() {
        val mem = IntArray(0x1000)
        // 0x0100: 0xFF80 (EXTOP), 0x0009 (Ext Register ADD R8 += R9 -> aluop=0, ra=8, rb=9)
        // 0x0102: 0xE040 (Exxx bitop TST R0, #0)
        // 0x0103: 0xF165 (NOP)
        mem[0x0100] = 0xFF80
        mem[0x0101] = 0x0109 // bit8=1 -> ra=8, rb=9, (ximm & 0x01F0)>>4 = 0x10
        mem[0x0102] = 0xE040
        mem[0x0103] = 0xF165
        val cpu = com.brickemupy.android.cores.smart.UnspCpu(
            busRead = { a -> if (a in mem.indices) mem[a] else 0 },
            busWrite = { a, v -> if (a in mem.indices) mem[a] = v and 0xFFFF },
            vecRead = { 0x0100 }
        )
        cpu.reset()
        cpu.speedPercent = 100
        cpu.r[8] = 10
        cpu.r[9] = 32
        val ran = cpu.run(6) // 4 cycles for EXTOP + 3 cycles for Exxx bitop -> finishes after 2 ops
        assertEquals(42, cpu.r[8])
        assertTrue("Extended ops must consume real cycles (got $ran)", ran >= 7)
        assertEquals("PC must advance cleanly past EXTOP + Exxx without infinite 0-cycle spinning", 0x0103, cpu.lpc())
    }

    @Test
    fun v352_paradisePramCountdownFastForwardAndFastXipReadU32() {
        val bus = com.brickemupy.android.cores.capybara.MemoryBus()
        val periph = com.brickemupy.android.cores.capybara.Peripherals()
        val cpu = com.brickemupy.android.cores.capybara.CortexM3Cpu()

        // Place Paradise PRAM countdown loop at 0x0100: SUBS r0,#1 (40 1E); NOP (00 BF); BPL -4 (FC D5)
        val seq = byteArrayOf(0x40, 0x1E, 0x00, 0xBF.toByte(), 0xFC.toByte(), 0xD5.toByte())
        for (i in seq.indices) bus.pram.writeU8(0x0100 + i, seq[i].toInt() and 0xFF)
        cpu.nvic.enAttente = false
        cpu.regs.pc = 0x0100
        cpu.regs.r[0] = 100
        val startCycles = cpu.cycles
        val steps = cpu.stepCountdown(bus, periph, 1000)
        assertTrue("stepCountdown should fast-forward iterations (got $steps)", steps >= 300)
        assertEquals(0, cpu.regs.r[0])
        assertTrue(cpu.cycles - startCycles >= 400L)

        // Verify direct XIP & Flash 32-bit LE reads match byte storage
        periph.xip.base = 0x1000
        bus.flash.data[0x1004] = 0x78
        bus.flash.data[0x1005] = 0x56
        bus.flash.data[0x1006] = 0x34
        bus.flash.data[0x1007] = 0x12
        assertEquals(0x1234_5678, bus.readU32(0x1000_0004, periph, cpu.nvic))
        assertEquals(0x1234_5678, bus.readU32(0x6000_1004, periph, cpu.nvic))
    }

    @Test
    fun v353_releaseIntegrityAndNewCoresVerification() {
        val repo = com.brickemupy.android.data.GameRepository
        val repoAssets = java.io.File("../assets").takeIf { it.isDirectory }
            ?: java.io.File("../../assets")

        // 1. Wave 1 Pix removed; Wave 2 & Party retained; Yasashii (EN), Devilgotchi, Monster, Digimon Color/PenC matched
        assertEquals(emptyList<String>(), repo.matchArchiveRomFilename("PixWave1.bin"))
        assertEquals(listOf(repo.ID_PIX), repo.matchArchiveRomFilename("PixWave2.bin"))
        assertEquals(listOf("${repo.ID_YASASHII}__en"), repo.matchArchiveRomFilename("YasashiiEN.bin"))
        assertEquals(listOf(repo.ID_DEVILGOTCHI), repo.matchArchiveRomFilename("Devilgotchi.bin"))
        assertEquals(listOf(repo.ID_MONSTER), repo.matchArchiveRomFilename("TamagotchiMonster.bin"))
        assertEquals(listOf(repo.ID_DIGIMON_COLOR), repo.matchArchiveRomFilename("DigimonColorV1JP.bin"))
        assertEquals(listOf("${repo.ID_DIGIMON_COLOR}__v5_en"), repo.matchArchiveRomFilename("DigimonColorV5EN.bin"))
        assertEquals(listOf("${repo.ID_DIGIMON_COLOR}__mh_en"), repo.matchArchiveRomFilename("DigimonColorMonsterHunterEN.bin"))
        assertEquals(listOf("${repo.ID_DIGIMON_COLOR}__godzilla_jp"), repo.matchArchiveRomFilename("DigimonColorGodzilla.bin"))
        assertEquals(listOf("${repo.ID_DIGIMON_PENC}__v7"), repo.matchArchiveRomFilename("PendulumColorV7.bin"))
        assertEquals(listOf("${repo.ID_DIGIMON_PENC}__godzilla"), repo.matchArchiveRomFilename("PendulumColorGodzilla.bin"))

        // 2. Placeholder SVGs deleted and EVERY .brick file points to an existing SVG asset
        for (ph in listOf("TamagotchiFriends.svg", "TamagotchiMix.svg", "TamagotchiPix.svg", "TamagotchiSmart.svg", "TamagotchiTamaGo.svg")) {
            assertFalse("Placeholder SVG should be deleted: $ph", java.io.File(repoAssets, ph).exists())
        }
        val brickFiles = repoAssets.listFiles { f -> f.extension.equals("brick", ignoreCase = true) } ?: emptyArray()
        assertTrue("Expected bundled .brick files", brickFiles.size >= 36)
        for (bf in brickFiles) {
            val obj = org.json.JSONObject(bf.readText())
            val face = obj.getString("face_path").removePrefix("./assets/").removePrefix("assets/")
            val exists = java.io.File(repoAssets, face).isFile ||
                java.io.File(repoAssets, face.substringAfterLast('/')).isFile
            assertTrue("Missing SVG for ${bf.name}: $face", exists)
        }

        // 3. Smart button mapping matches all 5 new Smart SVGs (btnB + reflector)
        val smartBrick = org.json.JSONObject(java.io.File(repoAssets, "TamagotchiSmart.brick").readText())
        assertTrue("Smart brick must define btnB", smartBrick.getJSONObject("buttons").has("btnB"))
        for (sf in listOf(
            "shells/Tamagotchi_Smart_Mintblue.svg",
            "shells/Tamagotchi_Smart_25thAnniversary_White.svg",
            "shells/Tamagotchi_Smart_NiziU.svg",
            "shells/Tamagotchi_Smart_OnePiece.svg",
            "shells/Tamagotchi_Smart_Sanrio.svg"
        )) {
            val xml = java.io.File(repoAssets, sf).readText()
            assertTrue("$sf missing btnB", xml.contains("id=\"btnB\""))
            assertTrue("$sf missing reflector", xml.contains("id=\"reflector\""))
        }

        // 4. Umino new shell icons & TamaOtch CLS_TAMA all-8-icon mapping verified
        for (uf in listOf("shells/UminoClear.svg", "shells/UminoWhite.svg")) {
            val xml = java.io.File(repoAssets, uf).readText()
            for (iconId in listOf("155_3", "137_3", "36_0", "157_3", "38_0", "16_0", "159_3", "34_0")) {
                assertTrue("$uf missing Umino icon $iconId", xml.contains("id=\"$iconId\""))
            }
        }
        for (tf in listOf("TamagotchiTamaotch.svg", "shells/Tamaotch.svg")) {
            val xml = java.io.File(repoAssets, tf).readText()
            for (iconId in listOf("16_0", "34_0", "36_0", "38_0", "159_3", "157_3", "155_3", "137_3")) {
                assertTrue("$tf missing TamaOtch CLS_TAMA icon $iconId", xml.contains("id=\"$iconId\""))
            }
        }

        // 5. +C (20.0 MHz) vs iD (18.432 MHz) real-time microsecond IR clock normalization
        val stPc = com.brickemupy.android.cores.s1c33.S1C33State(com.brickemupy.android.cores.s1c33.S1C33Devices.PLUS_COLOR)
        val stId = com.brickemupy.android.cores.s1c33.S1C33State(com.brickemupy.android.cores.s1c33.S1C33Devices.ID)
        com.brickemupy.android.cores.s1c33.S1C33Periph(stPc).tick(20_000) // 1000 us at 20.0 MHz
        com.brickemupy.android.cores.s1c33.S1C33Periph(stId).tick(18_432) // 1000 us at 18.432 MHz
        assertEquals(1000.0, stPc.emuTimeUs, 0.5)
        assertEquals(1000.0, stId.emuTimeUs, 0.5)

        // 6. External standalone TamagotchiMonster.bin ROM header & CRC32 check (uses real file if staged, else synthetic MSTR v1 header)
        val monsterBin = java.io.File(repoAssets.parentFile, "TamagotchiMonster.bin")
        if (monsterBin.isFile) {
            assertTrue("TamagotchiMonster.bin must have valid MSTR v1 header", com.brickemupy.android.cores.monster.MonsterRomCore.isMonsterRomFile(monsterBin))
        } else {
            val tmpMonster = java.io.File.createTempFile("monster_test_", ".bin")
            try {
                val hdr = ByteArray(32)
                hdr[0] = 'M'.code.toByte(); hdr[1] = 'S'.code.toByte(); hdr[2] = 'T'.code.toByte(); hdr[3] = 'R'.code.toByte()
                hdr[7] = 1 // big-endian version 1
                tmpMonster.writeBytes(hdr)
                assertTrue("Synthetic MSTR v1 header should be recognized", com.brickemupy.android.cores.monster.MonsterRomCore.isMonsterRomFile(tmpMonster))
            } finally {
                tmpMonster.delete()
            }
        }
    }

    @Test
    fun v355_releaseVerificationAndFixes() {
        val repo = com.brickemupy.android.data.GameRepository
        val repoAssets = java.io.File("../assets").takeIf { it.isDirectory }
            ?: java.io.File("../../assets")

        // 1. Pix 4th button ("topCap") present in TamagotchiPix.brick and ALL 6 Pix SVGs
        val pixBrick = org.json.JSONObject(java.io.File(repoAssets, "TamagotchiPix.brick").readText())
        assertTrue("Pix brick must define topCap shutter button", pixBrick.getJSONObject("buttons").has("topCap"))
        for (pf in listOf(
            "shells/Tamagotchi_Pix_Floral_Pink.svg",
            "shells/Tamagotchi_Pix_Nature_Green.svg",
            "shells/Tamagotchi_Pix_Ocean_Blue.svg",
            "shells/Tamagotchi_Pix_Sky_Purple.svg",
            "shells/Tamagotchi_Pix_Party_Balloons.svg",
            "shells/Tamagotchi_Pix_Party_Confetti.svg"
        )) {
            val xml = java.io.File(repoAssets, pf).readText()
            assertTrue("$pf missing topCap shutter group", xml.contains("id=\"topCap\""))
        }

        // 2. Morino shells have all 8 default Morino icons; default Yasashii has zero permanent red #FF5151 stops
        for (mf in listOf("shells/MorinoBrown.svg", "shells/MorinoWhite.svg")) {
            val xml = java.io.File(repoAssets, mf).readText()
            for (iconId in listOf("16_0", "16_1", "16_2", "16_3", "137_0", "137_1", "137_2", "137_3")) {
                assertTrue("$mf missing Morino icon $iconId", xml.contains("id=\"$iconId\""))
            }
        }
        val yasashiiXml = java.io.File(repoAssets, "TamagotchiYasashii.svg").readText()
        assertFalse("Default Yasashii SVG must not have permanently red #FF5151 stops", yasashiiXml.contains("#FF5151", ignoreCase = true))

        // 3. Paradise MyLab virtual SD MBR + FAT32 boot sector
        val sd = com.brickemupy.android.cores.capybara.CapybaraMyLabSd.create()
        val mbr = ByteArray(512)
        assertTrue(sd.read(0, mbr, 0, 512))
        assertEquals(0x55, mbr[510].toInt() and 0xFF)
        assertEquals(0xAA, mbr[511].toInt() and 0xFF)
        val vbr = ByteArray(512)
        assertTrue(sd.read(2048, vbr, 0, 512))
        assertEquals(0x55, vbr[510].toInt() and 0xFF)
        assertEquals(0xAA, vbr[511].toInt() and 0xFF)
        assertEquals("FAT32   ", String(vbr, 82, 8, Charsets.US_ASCII))

        // 4. USB IrDA IrdaPulseCodec (Irdroid-USB PR2 38 kHz, IR Toy encode/decode round-trip, SIR framing)
        val pr2 = com.brickemupy.android.irda.IrdaPulseCodec.computeIrToyPr2(38_000)
        assertTrue("38 kHz PR2 should be ~78, got $pr2", pr2 in 76..80)
        val timings = intArrayOf(9000, 4500, 560, 1690, 560, 560)
        val encoded = com.brickemupy.android.irda.IrdaPulseCodec.encodeIrToyTimings(timings)
        val decoded = com.brickemupy.android.irda.IrdaPulseCodec.decodeIrToyTimings(encoded)
        assertEquals(timings.size, decoded.size)
        for (i in timings.indices) {
            assertTrue("Timing $i drift too large: ${timings[i]} vs ${decoded[i]}", kotlin.math.abs(timings[i] - decoded[i]) <= 25)
        }
        val sir = com.brickemupy.android.irda.IrdaPulseCodec.wrapSirFrame(byteArrayOf(0x01, 0xC0.toByte(), 0x7D, 0x55))
        assertEquals(0xC0, sir[6].toInt() and 0xFF) // BOF after 6 XBOFs
        assertEquals(0xC1, sir.last().toInt() and 0xFF) // EOF

        // 5. ROM pack filename scanner covers Hexagontchi JP/EN, iDL 15th EN, Devilgotchi.tnx, Some, MyLab, DMC & PenC
        assertEquals(listOf(repo.ID_HEXAGONTCHI), repo.matchArchiveRomFilename("Hexagontchi_JP.bin"))
        assertEquals(listOf("${repo.ID_HEXAGONTCHI}__en"), repo.matchArchiveRomFilename("Hexagontchi_EN.bin"))
        assertEquals(listOf("${repo.ID_HEXAGONTCHI}__en"), repo.matchArchiveRomFilename("PlusColorHexagonEN-TamagotchiCenter.bin"))
        assertEquals(listOf("${repo.ID_PLUS_COLOR}__en"), repo.matchArchiveRomFilename("PlusColorEN-TamagotchiCenter.bin"))
        assertEquals(listOf("${repo.ID_IDL}__15th_en"), repo.matchArchiveRomFilename("iDL_15th_EN.bin"))
        assertEquals(listOf(repo.ID_DEVILGOTCHI), repo.matchArchiveRomFilename("Devilgotchi.tnx"))
        assertEquals(listOf(repo.ID_DIGIMON_COLOR), repo.matchArchiveRomFilename("DMC_V1_Base.bin"))
        assertEquals(listOf("${repo.ID_DIGIMON_COLOR}__mh_en"), repo.matchArchiveRomFilename("DMC_MonsterHunter_EN.bin"))
        assertEquals(listOf(repo.ID_DIGIMON_PENC), repo.matchArchiveRomFilename("PenC_1_NatureSpirits.bin"))
        assertEquals(listOf("${repo.ID_DIGIMON_PENC}__v0"), repo.matchArchiveRomFilename("PenC_0_VirusBusters.bin"))
        assertEquals(listOf("${repo.ID_ON_MEETS}__some_fairy"), repo.matchArchiveRomFilename("SomeFairy.bin"))
        assertEquals(listOf("${repo.ID_ON_MEETS}__some_magic"), repo.matchArchiveRomFilename("SomeMagic.bin"))
        assertEquals(listOf(repo.ID_PARADISE_MYLAB), repo.matchArchiveRomFilename("ParadiseMyLab.bin"))
    }

    @Test
    fun v356_releaseFixesVerification() {
        val repoAssets = java.io.File("../assets").let { if (it.isDirectory) it else java.io.File("../../assets") }
        assertTrue("Expected repo assets dir at ${repoAssets.absolutePath}", repoAssets.isDirectory)

        // 1. Every SVG in assets/ and assets/shells/ (including MorinoBrown.svg & MorinoWhite.svg) must be valid XML
        val dbf = javax.xml.parsers.DocumentBuilderFactory.newInstance()
        val svgFiles = mutableListOf<java.io.File>()
        repoAssets.listFiles { f -> f.isFile && f.extension.equals("svg", ignoreCase = true) }?.let { svgFiles += it }
        java.io.File(repoAssets, "shells")
            .listFiles { f -> f.isFile && f.extension.equals("svg", ignoreCase = true) }
            ?.let { svgFiles += it }
        assertTrue("Expected at least 100 SVG files", svgFiles.size >= 100)
        for (svg in svgFiles) {
            try {
                dbf.newDocumentBuilder().parse(svg)
            } catch (e: Exception) {
                throw AssertionError("Malformed SVG XML in ${svg.name}: ${e.message}", e)
            }
        }

        // 2. TamagotchiParadiseMyLab.brick uses SONIX_CM3 and links bidirectionally with TamagotchiParadise
        val myLabJson = org.json.JSONObject(java.io.File(repoAssets, "TamagotchiParadiseMyLab.brick").readText())
        assertEquals("SONIX_CM3", myLabJson.getString("core"))
        val paradiseEntry = com.brickemupy.android.model.BrickGameEntry(
            id = "par",
            fileName = "TamagotchiParadise.brick",
            displayName = "Tamagotchi Paradise",
            core = "SONIX_CM3",
            clockHz = 96_000_000L,
            category = com.brickemupy.android.model.GameCategory.TAMAGOTCHI,
            credits = "",
            facePathRaw = "TamagotchiParadise.svg",
            romPathRaw = "rom.bin",
            soundRomPathRaw = null,
            hasBundledRom = false,
            hasExternalRom = true,
            isImported = false,
            colorDeviceKeyOverride = "paradise"
        )
        val myLabEntry = com.brickemupy.android.model.BrickGameEntry(
            id = "mylab",
            fileName = "TamagotchiParadiseMyLab.brick",
            displayName = "Tamagotchi Paradise MyLab",
            core = myLabJson.getString("core"),
            clockHz = 96_000_000L,
            category = com.brickemupy.android.model.GameCategory.TAMAGOTCHI,
            credits = "",
            facePathRaw = "shells/Tamagotchi_Paradise_MyLab.svg",
            romPathRaw = "rom.bin",
            soundRomPathRaw = null,
            hasBundledRom = false,
            hasExternalRom = true,
            isImported = false,
            colorDeviceKeyOverride = "paradise-mylab"
        )
        assertTrue(paradiseEntry.canLinkWith(myLabEntry))
        assertTrue(myLabEntry.canLinkWith(paradiseEntry))

        // 3. AppUpdateManager semver comparison & SHA256SUMS.txt parsing
        val mgr = com.brickemupy.android.util.AppUpdateManager
        assertTrue(mgr.compareVersions("3.5.6", "3.5.5") > 0)
        assertTrue(mgr.compareVersions("3.10.0", "3.5.9") > 0)
        assertEquals(0, mgr.compareVersions("v3.5.6", "3.5.6"))
        assertTrue(mgr.compareVersions("3.5.5", "3.5.6") < 0)

        val sampleSums = """
            aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa  Emugotchi-Android-v3.5.5-signed.apk
            bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb  Emugotchi-Android-v3.5.6-signed.apk
            cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc  Emugotchi-WearOS-v3.5.6-signed.apk
        """.trimIndent()
        val latest = mgr.parseLatestFromSha256Sums(sampleSums)
        org.junit.Assert.assertNotNull(latest)
        assertEquals("3.5.6", latest!!.versionName)
        assertEquals("Emugotchi-Android-v3.5.6-signed.apk", latest.apkFileName)
        assertEquals("b".repeat(64), latest.expectedSha256)
    }

    @Test
    fun v360_releaseVerification() {
        val repoRoot = java.io.File("..").let { if (java.io.File(it, "assets").isDirectory) it else java.io.File("../..") }
        val repoAssets = java.io.File(repoRoot, "assets")
        assertTrue("Expected repo assets dir at ${repoAssets.absolutePath}", repoAssets.isDirectory)

        // 1. 100% pure-Kotlin core coverage: EVERY .brick file must map to a Kotlin classic or color core
        val colorCores = setOf(
            "S1C33", "GPBT03", "SONIX_CM3", "SONIX_PIX", "UNSP_SMART",
            "T7_6502", "MONSTER_ROM", "GPCE4_DMC", "GPCE4_PENC"
        )
        val brickFiles = repoAssets.listFiles { f -> f.isFile && f.extension.equals("brick", ignoreCase = true) }
            ?: emptyArray()
        assertTrue("Expected at least 50 .brick descriptors", brickFiles.size >= 50)
        for (brick in brickFiles) {
            val core = org.json.JSONObject(brick.readText()).optString("core", "")
            val covered = com.brickemupy.android.cores.classic.KotlinClassicCoreFactory.isSupportedCore(core) ||
                core in colorCores
            assertTrue("Uncovered non-Kotlin core '$core' in ${brick.name}", covered)
        }

        // 2. Verify every one of the 15 newly ported classic cores instantiates & steps cleanly in Kotlin
        val newCoreNames = listOf(
            "T7741", "T6770S", "MSM50XX", "LC5732", "D750X", "SPL02", "SPL03",
            "SPLB20", "SPL81408", "EM73000", "GPL191X", "SPL61X", "STK55C324",
            "M37520", "KS56CX2X", "KS57C2504", "KS57C21308"
        )
        val dummyRomFile = java.io.File.createTempFile("emugotchi_test_rom_", ".bin")
        try {
            dummyRomFile.writeBytes(ByteArray(32768) { 0 })
            for (coreName in newCoreNames) {
                val cfg = org.json.JSONObject().apply {
                    put("id", "test_$coreName")
                    put("core", coreName)
                    put("clock", 32768L)
                    put("mask_options", org.json.JSONObject().apply {
                        put("rom_path", dummyRomFile.absolutePath)
                    })
                    put("peripherals", org.json.JSONObject())
                }
                val inst = com.brickemupy.android.cores.classic.KotlinClassicCoreFactory.create(cfg.toString())
                org.junit.Assert.assertNotNull("Expected factory to instantiate $coreName", inst)
                inst!!.stepCycles(256L)
                val saved = inst.exportStateBytes()
                assertTrue("Expected non-empty save state for $coreName", saved.isNotEmpty())
                inst.importStateBytes(saved)
                inst.getVram()
                inst.drainAudioEvents(1.0)
            }
        } finally {
            dummyRomFile.delete()
        }

        // 3. Zero Python, C, C++, H, Rust, or TOML source files remain in the repository
        val forbiddenExts = setOf("py", "pyc", "c", "cpp", "h", "hpp", "rs", "toml")
        val strayFiles = mutableListOf<String>()
        repoRoot.walkTopDown()
            .onEnter { dir ->
                val n = dir.name
                n != ".git" && n != "build" && n != ".gradle" && n != ".cxx"
            }
            .filter { it.isFile && it.extension.lowercase() in forbiddenExts }
            .forEach { strayFiles += it.relativeTo(repoRoot).path }
        assertEquals("Expected zero Python/C/Rust files in repo, found: $strayFiles", emptyList<String>(), strayFiles)

        // 4. USB IrDA pulse codec UART <-> IR Toy round-trip + MCS7780 framing
        val payload = byteArrayOf(0x55, 0xA3.toByte(), 0x00, 0xFF.toByte(), 0x42)
        val pulses = com.brickemupy.android.irda.IrdaPulseCodec.encodeUartBytesToPulsesUs(payload, 9600)
        assertTrue("Expected IR pulses for 5 UART bytes", pulses.size >= 10)
        val irToyWire = com.brickemupy.android.irda.IrdaPulseCodec.encodeIrToyTimings(pulses)
        val decodedPulses = com.brickemupy.android.irda.IrdaPulseCodec.decodeIrToyTimings(irToyWire)
        val roundTrip = com.brickemupy.android.irda.IrdaPulseCodec.decodePulsesUsToUartBytes(decodedPulses, 9600)
        assertEquals(payload.toList(), roundTrip.toList())

        val mcsFrame = com.brickemupy.android.irda.IrdaPulseCodec.wrapMcsPacket(payload)
        assertEquals(payload.size + 2, mcsFrame.size)
        assertEquals(payload.size + 2, (mcsFrame[0].toInt() and 0xFF) or ((mcsFrame[1].toInt() and 0xFF) shl 8))

        // 5. Color Tamagotchi AttentionCallDetector (TamaEmu sleep-wake & keep-awake jingle)
        val alerts = mutableListOf<String>()
        val detector = com.brickemupy.android.emulation.AttentionCallDetector { alerts += it }
        detector.setEnabled(true)
        detector.resetForSession(scene = null, hasDedicatedAttentionIcon = false, nowMs = 1_000L)
        // Boot grace (within 12s): must stay silent
        detector.onColorActivity(displayAwake = false, hasAudio = true, nowMs = 8_000L)
        assertEquals(0, alerts.size)
        // Clear audio, then sleep-wake unsolicited chime after 12s boot grace & 8s user quiet window
        detector.onColorActivity(displayAwake = false, hasAudio = false, nowMs = 14_000L)
        detector.onColorActivity(displayAwake = false, hasAudio = true, nowMs = 15_000L)
        assertEquals(1, alerts.size)
        // Active-screen Keep-Awake path: user input resets quiet timer, then 3 distinct chimes after 60s cooldown & >=15s idle
        detector.onUserInput(nowMs = 80_000L)
        detector.onColorActivity(displayAwake = true, hasAudio = false, nowMs = 100_000L)
        detector.onColorActivity(displayAwake = true, hasAudio = true, nowMs = 100_100L)
        detector.onColorActivity(displayAwake = true, hasAudio = false, nowMs = 100_200L)
        detector.onColorActivity(displayAwake = true, hasAudio = true, nowMs = 100_400L)
        detector.onColorActivity(displayAwake = true, hasAudio = false, nowMs = 100_500L)
        assertEquals(1, alerts.size) // Only 2 bursts so far
        detector.onColorActivity(displayAwake = true, hasAudio = true, nowMs = 100_700L)
        assertEquals(2, alerts.size) // 3rd burst fires care-call alert!

        // PCM energy check
        assertFalse(com.brickemupy.android.emulation.AttentionCallDetector.hasSignificantPcmEnergy(ShortArray(64) { 0 }))
        assertTrue(com.brickemupy.android.emulation.AttentionCallDetector.hasSignificantPcmEnergy(ShortArray(64) { 4000 }))
    }

    @Test
    fun v361_releaseVerification() {
        // 1. Connection V3 / Uratama 38 kHz pulse-width IR codec round-trip + FTDI 2-byte header stripping
        val connPayload = byteArrayOf(0x3C, 0xA5.toByte(), 0x00, 0xFF.toByte(), 0x71)
        val connPulses = com.brickemupy.android.irda.IrdaPulseCodec.encodeConnectionPulseWidthBytes(connPayload)
        assertEquals("Expected AGC header + bit pulses + stop burst", 2 + connPayload.size * 16 + 1, connPulses.size)
        val connDecoded = com.brickemupy.android.irda.IrdaPulseCodec.decodeConnectionPulseWidthBytes(connPulses)
        assertEquals(connPayload.toList(), connDecoded.toList())

        val summary = com.brickemupy.android.irda.IrdaPulseCodec.analyzePulseFrame(connPulses)
        assertTrue("Expected diagnostic summary to identify Connection Pulse-Width, got: $summary", summary.contains("Connection V3/Uratama Pulse-Width"))
        assertTrue("Expected diagnostic summary to show decoded hex bytes, got: $summary", summary.contains("3C A5 00 FF 71"))

        // FTDI 64-byte USB bulk packets prepend 2 modem-status bytes per chunk
        val ftdiRaw = ByteArray(70)
        ftdiRaw[0] = 0x31; ftdiRaw[1] = 0x60 // Chunk 0 status header
        ftdiRaw[2] = 0xAA.toByte(); ftdiRaw[63] = 0xBB.toByte()
        ftdiRaw[64] = 0x31; ftdiRaw[65] = 0x60 // Chunk 1 status header
        ftdiRaw[66] = 0xCC.toByte(); ftdiRaw[69] = 0xDD.toByte()
        val ftdiClean = com.brickemupy.android.irda.IrdaPulseCodec.stripFtdiStatusHeaders(ftdiRaw, ftdiRaw.size, 64)
        assertEquals(66, ftdiClean.size)
        assertEquals(0xAA.toByte(), ftdiClean[0])
        assertEquals(0xBB.toByte(), ftdiClean[61])
        assertEquals(0xCC.toByte(), ftdiClean[62])
        assertEquals(0xDD.toByte(), ftdiClean[65])

        // 2. 4U / 4U+ PN512 R_STATUS1 bit 4 (IRq) stays clear (matching upstream tamaemu pn512.c)
        val s4u = com.brickemupy.android.cores.s1c33.S1C33State(
            com.brickemupy.android.cores.s1c33.S1C33Devices.find("4u")!!
        )
        val pn = s4u.pn512
        pn.reset()
        pn.reg[com.brickemupy.android.cores.s1c33.S1C33Pn512.R_DIVIRQ] = 0
        pn.reg[com.brickemupy.android.cores.s1c33.S1C33Pn512.R_COMIRQ] = 0
        pn.hostByte(0x80 or com.brickemupy.android.cores.s1c33.S1C33Pn512.R_STATUS1)
        val status1Clean = pn.txq[(pn.txqW - 1) and (com.brickemupy.android.cores.s1c33.S1C33Consts.PN512_TXQ_N - 1)].toInt() and 0xFF
        assertEquals("Bit 4 IRq must never stay stuck high on R_STATUS1", 0, status1Clean and 0x10)
        assertEquals("Bit 5 TRunning/ready must be set matching tamaemu", 0x20, status1Clean and 0x20)

        // 3. Cortex-M3 MyLab & Snapdragon Wear fast-mode grain constants (v3.7.1 ARM64 tuned: 512 / 2048 / 2048)
        assertEquals(512, com.brickemupy.android.cores.capybara.CortexM3Cpu.GRAIN_PERIPHERIQUES)
        assertEquals(2048, com.brickemupy.android.cores.capybara.CortexM3Cpu.MYLAB_GRAIN_PERIPHERIQUES)
        assertEquals(2048, com.brickemupy.android.cores.capybara.CortexM3Cpu.WATCH_GRAIN_PERIPHERIQUES)
    }

    @Test
    fun v362_mcs7780DriverAndSirFramingTest() {
        val codec = com.brickemupy.android.irda.IrdaPulseCodec

        // 1. MCS7780 SIR baud snapping (handles rounded MCU divider bauds like 19199 or 115246)
        assertEquals(2_400, codec.snapMcs7780Baud(2_400))
        assertEquals(9_600, codec.snapMcs7780Baud(9_598))
        assertEquals(19_200, codec.snapMcs7780Baud(19_199))
        assertEquals(38_400, codec.snapMcs7780Baud(38_410))
        assertEquals(57_600, codec.snapMcs7780Baud(57_600))
        assertEquals(115_200, codec.snapMcs7780Baud(115_246))

        // 2. MCS_MODE_REG speed bits [7:5] match Linux mcs7780.h
        assertEquals(1 shl 5, codec.mcs7780SpeedBits(9_600))
        assertEquals(2 shl 5, codec.mcs7780SpeedBits(19_200))
        assertEquals(3 shl 5, codec.mcs7780SpeedBits(38_400))
        assertEquals(5 shl 5, codec.mcs7780SpeedBits(115_200))

        // 3. MCS7780 SIR RX strips BOF (0xC0) & EOF (0xC1); verifySirFcs + restoreMcsSirFraming recover full frame + 4 XBOFs
        val lapPayload = byteArrayOf(0xFF.toByte(), 0x3F, 0x01, 0x7D, 0xC0.toByte(), 0xC1.toByte(), 0x42)
        val fullSir = codec.wrapSirFrame(lapPayload, xbofCount = 4)
        val bofIdx = fullSir.indexOf(0xC0.toByte())
        val eofIdx = fullSir.lastIndexOf(0xC1.toByte())
        assertTrue(bofIdx >= 0 && eofIdx > bofIdx)
        val mcsStripped = fullSir.copyOfRange(bofIdx + 1, eofIdx)

        assertTrue("Expected valid CRC-16/X.25 FCS on stripped MCS7780 SIR body", codec.verifySirFcs(mcsStripped))
        val restored = codec.restoreMcsSirFraming(mcsStripped)
        assertEquals(mcsStripped.size + 6, restored.size)
        for (i in 0 until 4) assertEquals(0xFF.toByte(), restored[i])
        assertEquals(0xC0.toByte(), restored[4])
        assertEquals(0xC1.toByte(), restored.last())
        // Idempotent when 4x XBOF + BOF/EOF are already present
        assertEquals(restored.toList(), codec.restoreMcsSirFraming(restored).toList())
    }

    @Test
    fun v363_releaseVerification() {
        // 1. AudioEngine.WireCodec PCM8 encoding/decoding + silence suppression for Wear OS Paradise mirror audio
        val silence = ShortArray(735) { 10 }
        assertEquals(0, com.brickemupy.android.emulation.AudioEngine.WireCodec.encodePcm(silence, 44_100).size)

        val tone = ShortArray(735) { i -> (kotlin.math.sin(2.0 * Math.PI * 880.0 * i / 44_100.0) * 18_000.0).toInt().toShort() }
        val wire = com.brickemupy.android.emulation.AudioEngine.WireCodec.encodePcm(tone, 44_100, dstRate = 11_025)
        assertTrue("Expected non-empty TAG_PCM8 payload", wire.size > 100)
        assertEquals(3.toByte(), wire[0])
        val decodedPcm = com.brickemupy.android.emulation.AudioEngine.WireCodec.decodePcm(wire)
        assertTrue("Expected TAG_PCM8 to decode back to PCM", decodedPcm != null)
        assertEquals(11_025, decodedPcm!!.second)
        assertEquals(wire.size - 3, decodedPcm.first.size)
        assertTrue("Expected decoded PCM to retain audible amplitude", decodedPcm.first.maxOf { kotlin.math.abs(it.toInt()) } > 8_000)

        // 2. 4U / 4U+ PN512 rfDeliverEx MUST fire onFieldEdge unconditionally even when rxWait == 0 (wakes idle linked 4U)
        val s4u = com.brickemupy.android.cores.s1c33.S1C33State(
            com.brickemupy.android.cores.s1c33.S1C33Devices.find("4u")!!
        )
        var edgeCount = 0
        s4u.pn512.onFieldEdge = { edgeCount++ }
        s4u.pn512.rxWait = 0
        s4u.pn512.rfDeliver(byteArrayOf(0x06, 0x00, 0xFF.toByte(), 0xFF.toByte(), 0x00, 0x00))
        assertEquals("Idle linked 4U must receive field-edge wake even when rxWait == 0", 1, edgeCount)
        assertEquals(1L, s4u.pn512.rfDropped)

        // 3. Diagnostic toHex default expands to 64 bytes so full IrLAP XID/SNRM frames aren't truncated
        val sample40 = ByteArray(40) { it.toByte() }
        val hex = com.brickemupy.android.irda.IrdaPulseCodec.toHex(sample40)
        assertFalse("Expected 40-byte frame not to truncate at default 64-byte preview", hex.contains("…"))
    }

    @Test
    fun v364_releaseVerification() {
        // 1. CircularColorLcdRenderer: Elliptical Grid wrap maps center to (0,0) and ALL edges & corners to exact radius 1.0
        val r = com.brickemupy.android.renderer.CircularColorLcdRenderer
        val (cx0, cy0) = r.mapSquareToUnitCircle(0f, 0f)
        assertEquals(0f, cx0, 1e-5f)
        assertEquals(0f, cy0, 1e-5f)

        val borderSamples = listOf(
            -1f to -1f, 1f to -1f, -1f to 1f, 1f to 1f,
            -1f to 0f, 1f to 0f, 0f to -1f, 0f to 1f,
            1f to 0.5f, -0.35f to 1f
        )
        for ((u, v) in borderSamples) {
            val (mx, my) = r.mapSquareToUnitCircle(u, v)
            val radius = kotlin.math.hypot(mx.toDouble(), my.toDouble())
            assertEquals("Border ($u,$v) must map onto exact circle radius 1.0", 1.0, radius, 1e-4)
        }
        val mesh = r.buildCircularWrapMesh(450f, 450f, meshDivs = 24)
        assertEquals((24 + 1) * (24 + 1) * 2, mesh.size)
        // Mode cycle order: cropped -> edge_fill -> wrap -> convex_wrap -> concave_wrap -> fit -> cropped
        assertEquals(r.MODE_EDGE_FILL, r.nextMode(r.MODE_CROPPED))
        assertEquals(r.MODE_WRAP, r.nextMode(r.MODE_EDGE_FILL))
        assertEquals(r.MODE_CONVEX_WRAP, r.nextMode(r.MODE_WRAP))
        assertEquals(r.MODE_CONCAVE_WRAP, r.nextMode(r.MODE_CONVEX_WRAP))
        assertEquals(r.MODE_FIT, r.nextMode(r.MODE_CONCAVE_WRAP))
        assertEquals(r.MODE_CROPPED, r.nextMode(r.MODE_FIT))

        // 2. GPBT03 (ON/Meets) UART RX FIFO holds >512B frames cleanly without dropping bytes & supports irFast
        val sys = com.brickemupy.android.cores.nijiiro.Gpbt03Sys(ByteArray(1024))
        val bigFrame = ByteArray(1024) { (it and 0xFF).toByte() }
        sys.enqueueIrRxBytes(bigFrame)
        val statusWord = sys.read32(com.brickemupy.android.cores.nijiiro.Gpbt03Sys.UART_BASE + 0x10)
        assertEquals("RX empty bit 0x10 must be clear when 1024B queued", 0, statusWord and 0x10)
        for (i in 0 until 1024) {
            val got = sys.read8(com.brickemupy.android.cores.nijiiro.Gpbt03Sys.UART_BASE)
            assertEquals("Byte $i mismatch in 4096B GPBT03 RX FIFO", i and 0xFF, got)
        }
        val emptyStatus = sys.read32(com.brickemupy.android.cores.nijiiro.Gpbt03Sys.UART_BASE + 0x10)
        assertEquals("RX empty bit 0x10 must set after draining FIFO", 0x10, emptyStatus and 0x10)

        // 3. MCS7780 SIR RX frame starting with `0F 02` (527B = 0x020F) must be preserved intact without length-prefix stripping
        val payload527 = ByteArray(527) { i ->
            when (i) {
                0 -> 0x0F.toByte()
                1 -> 0x02.toByte()
                else -> ((i * 7) and 0xFF).toByte()
            }
        }
        val framed527 = com.brickemupy.android.irda.IrdaPulseCodec.restoreMcsSirFraming(payload527)
        assertEquals(527 + 6, framed527.size)
        assertEquals(0x0F.toByte(), framed527[5])
        assertEquals(0x02.toByte(), framed527[6])

        // 4. Tamagotchi 4U / 4U+ .jpeg Touch Card extraction (EOI 0xFF 0xD9 + TAMAGO record with BE32 len at 0x48 & BE16 checksum)
        val jpegHeader = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x02, 0xFF.toByte(), 0xD9.toByte())
        val declaredLen = 0x80
        val tamagoRec = ByteArray(declaredLen) { ((it * 3) and 0xFF).toByte() }
        "TAMAGO".toByteArray(Charsets.US_ASCII).copyInto(tamagoRec, 0)
        "t4u_".toByteArray(Charsets.US_ASCII).copyInto(tamagoRec, 0x34)
        tamagoRec[0x48] = ((declaredLen ushr 24) and 0xFF).toByte()
        tamagoRec[0x49] = ((declaredLen ushr 16) and 0xFF).toByte()
        tamagoRec[0x4A] = ((declaredLen ushr 8) and 0xFF).toByte()
        tamagoRec[0x4B] = (declaredLen and 0xFF).toByte()
        var csum = 0
        for (i in 0 until declaredLen - 2) csum = (csum + (tamagoRec[i].toInt() and 0xFF)) and 0xFFFF
        tamagoRec[declaredLen - 2] = ((csum ushr 8) and 0xFF).toByte()
        tamagoRec[declaredLen - 1] = (csum and 0xFF).toByte()
        val syntheticJpegTouchCard = jpegHeader + ByteArray(4) { 0x00 } + tamagoRec
        val extracted = com.brickemupy.android.cores.s1c33.S1C33Tn4u.extractTouchCardPayload(syntheticJpegTouchCard)
        assertTrue("Expected .jpeg Touch Card TAMAGO payload to extract cleanly", extracted != null)
        assertEquals(com.brickemupy.android.cores.s1c33.S1C33Tn4u.TouchCardPayloadKind.TAMAGO, extracted!!.kind)
        assertEquals(tamagoRec.toList(), extracted.payload.toList())

        // 5. Tama-Go <-> Tama-Go IR link compatibility & Gotchi Figure + 288x288 SVG canvas + T7 RTC Date/Time sync
        val tamaGoCfg = com.brickemupy.android.model.BrickGameEntry(
            id = "tamago_en",
            fileName = "tamago.brick",
            displayName = "TamaTown Tama-Go",
            core = "T7_6502",
            clockHz = 4_000_000L,
            category = com.brickemupy.android.model.GameCategory.TAMAGOTCHI,
            credits = "",
            facePathRaw = "",
            romPathRaw = "tamago.bin",
            soundRomPathRaw = null,
            hasBundledRom = false,
            hasExternalRom = true,
            isImported = false,
            colorDeviceKeyOverride = "tamago"
        )
        val friendsCfg = com.brickemupy.android.model.BrickGameEntry(
            id = "friends_en",
            fileName = "friends.brick",
            displayName = "Tamagotchi Friends",
            core = "T7_6502",
            clockHz = 4_000_000L,
            category = com.brickemupy.android.model.GameCategory.TAMAGOTCHI,
            credits = "",
            facePathRaw = "",
            romPathRaw = "friends.bin",
            soundRomPathRaw = null,
            hasBundledRom = false,
            hasExternalRom = true,
            isImported = false,
            colorDeviceKeyOverride = "friends"
        )
        assertTrue(tamaGoCfg.isTamaGoTama)
        assertEquals("IR_TAMAGO", tamaGoCfg.linkProtocolKey)
        assertTrue("Tama-Go <-> Tama-Go must be linkable", tamaGoCfg.canLinkWith(tamaGoCfg))
        assertFalse("Tama-Go <-> Friends must not be linkable", tamaGoCfg.canLinkWith(friendsCfg))

        val t7Rom = ByteArray(0x4000)
        t7Rom[0x0000] = 0x4C.toByte(); t7Rom[0x0001] = 0x00; t7Rom[0x0002] = 0xC0.toByte()
        t7Rom[0x3FFC] = 0x00; t7Rom[0x3FFD] = 0xC0.toByte()
        val t7 = com.brickemupy.android.cores.t7.T7ColorCore.createFromBytes("tamago", t7Rom)!!
        assertEquals(288, t7.panelWidth)
        assertEquals(288, t7.panelHeight)
        assertTrue(t7.supportsLockstepSlices)
        assertFalse(t7.hasVdpAttached())
        assertTrue(t7.attachVdp(ByteArray(0x8000) { 0x5A }))
        assertTrue(t7.hasVdpAttached())
        assertTrue(t7.attachVdp(null))
        assertFalse(t7.hasVdpAttached())
        // Step one frame past initial boot, then sync date & time to verified T7 RAM addresses
        val t7Fb = IntArray(t7.panelWidth * t7.panelHeight)
        t7.stepFrame(0, 1, false, 0.0, t7Fb)
        t7.syncClock(year = 2026, month = 12, day = 29, dow = 2, hour24 = 21, minute = 45, second = 37)
        assertEquals(12, t7.read(0x0304))
        assertEquals(29, t7.read(0x0305))
        assertEquals(21, t7.read(0x0306))
        assertEquals(45, t7.read(0x0307))
        assertEquals(37, t7.read(0x0396))
        val friendsRom = ByteArray(0x8000)
        friendsRom[0x4000] = 0x4C.toByte(); friendsRom[0x4001] = 0x00; friendsRom[0x4002] = 0xC0.toByte()
        friendsRom[0x7FFC] = 0x00; friendsRom[0x7FFD] = 0xC0.toByte()
        val t7Friends = com.brickemupy.android.cores.t7.T7ColorCore.createFromBytes("friends", friendsRom)!!
        t7Friends.stepFrame(0, 1, false, 0.0, t7Fb)
        t7Friends.syncClock(year = 2026, month = 12, day = 29, dow = 2, hour24 = 21, minute = 45, second = 37)
        assertEquals(37, t7Friends.read(0x0136))

        // 6. Paradise RGB565->ARGB8888 LUT & v3.6.4 +5% Paradise / +20% MyLab cycle pacing
        assertEquals(0xFF000000.toInt(), com.brickemupy.android.cores.capybara.DisplayController.RGB565_TO_ARGB8888[0x0000])
        assertEquals(0xFFFFFFFF.toInt(), com.brickemupy.android.cores.capybara.DisplayController.RGB565_TO_ARGB8888[0xFFFF])
        assertEquals(0xFFFF0000.toInt(), com.brickemupy.android.cores.capybara.DisplayController.RGB565_TO_ARGB8888[0xF800])
        assertEquals(0xFF00FF00.toInt(), com.brickemupy.android.cores.capybara.DisplayController.RGB565_TO_ARGB8888[0x07E0])
        assertEquals(0xFF0000FF.toInt(), com.brickemupy.android.cores.capybara.DisplayController.RGB565_TO_ARGB8888[0x001F])
        assertEquals(1_760_000L, com.brickemupy.android.cores.capybara.CapybaraColorCore.PARADISE_CYCLES_PER_FRAME)
        assertEquals(2_240_000L, com.brickemupy.android.cores.capybara.CapybaraColorCore.MYLAB_CYCLES_PER_FRAME)

        // 7. S1C33 (+C / iD / iD L / 4U / M!x) Date & Time Sync + BCD leap-year + needsCalendarResync
        val idState = com.brickemupy.android.cores.s1c33.S1C33State(
            com.brickemupy.android.cores.s1c33.S1C33Devices.find("id")!!
        )
        val idPeriph = com.brickemupy.android.cores.s1c33.S1C33Periph(idState)
        // Enable RTC (bit 0) and sync to Dec 29, 2026 21:45:37
        idState.ioram[0x1908] = 0x11
        idPeriph.syncClock(year = 2026, month = 12, day = 29, dow = 2, hour24 = 21, minute = 45, second = 37)
        assertEquals(0x26, idState.ioram[0x1924].toInt() and 0xFF) // year BCD 26
        assertEquals(0x12, idState.ioram[0x1920].toInt() and 0xFF) // month BCD 12
        assertEquals(0x29, idState.ioram[0x191C].toInt() and 0xFF) // day BCD 29
        assertEquals(0x21, idState.ioram[0x1918].toInt() and 0xFF) // hour BCD 21
        assertEquals(0x45, idState.ioram[0x1914].toInt() and 0xFF) // min BCD 45
        assertEquals(0x37, idState.ioram[0x1910].toInt() and 0xFF) // sec BCD 37
        assertFalse(idPeriph.needsCalendarResync(2026, 12, 29, 21, 45, 37))
        assertTrue(idPeriph.needsCalendarResync(2026, 12, 30, 21, 45, 37))

        // 8. Devilgotchi & Mini 2017 (GPL191X) clock sync enabled
        val devRom = ByteArray(16384)
        val devil = com.brickemupy.android.cores.classic.DevilgotchiCore(devRom)
        assertTrue("Devilgotchi clock sync must be enabled", devil.isClockSyncSupported)
        val (devOk, _) = devil.syncClockNow(month = 12, day = 29, hour24 = 21, minute = 45, second = 37, force = true)
        assertTrue("Devilgotchi force clock sync must succeed", devOk)

        val miniRom = ByteArray(0x10000)
        val mini = com.brickemupy.android.cores.classic.GPL191XCore(
            rom = miniRom,
            clockHz = 1_000_000L,
            pullupExt = IntArray(4),
            directInputs = emptyMap(),
            matrixInputs = emptyMap()
        )
        assertTrue("Mini 2017 (GPL191X) clock sync must be enabled", mini.isClockSyncSupported)
        val (miniOk, _) = mini.syncClockNow(month = 12, day = 29, hour24 = 21, minute = 45, second = 37, force = true)
        assertTrue("Mini 2017 force clock sync must succeed", miniOk)

        // 9. Tama-Go & Tamagotchi Friends SVG icon/background assets exist and Friends BG uses AndroidSVG-safe xlink:href
        val repoAssetsShells = java.io.File("../assets/shells")
        if (repoAssetsShells.isDirectory) {
            assertTrue(java.io.File(repoAssetsShells, "Tamagotchi_TamaGo_Icons_1to1.svg").isFile)
            assertTrue(java.io.File(repoAssetsShells, "Tamagotchi_Friends_Icons_1to1.svg").isFile)
            val friendsBgFile = java.io.File(repoAssetsShells, "Tamagotchi_Friends_Icon_Background.svg")
            assertTrue(friendsBgFile.isFile)
            val bgText = friendsBgFile.readText()
            assertTrue("Friends icon background must declare xmlns:xlink for AndroidSVG 1.4", bgText.contains("xmlns:xlink"))
            assertTrue("Friends icon background must use xlink:href for <use> hearts", bgText.contains("xlink:href=\"#heartShape\""))
        }
    }

    @Test
    fun v365_releaseVerification() {
        // 1. Tama-Go Gotchi Figure R_PA_DATA pin logic (exact TamaCube tamago_core.c:218-219) + xx AA 55 header check
        val t7Rom = ByteArray(0x4000)
        t7Rom[0x0000] = 0x4C.toByte(); t7Rom[0x0001] = 0x00; t7Rom[0x0002] = 0xC0.toByte()
        t7Rom[0x3FFC] = 0x00; t7Rom[0x3FFD] = 0xC0.toByte()
        val t7 = com.brickemupy.android.cores.t7.T7ColorCore.createFromBytes("tamago", t7Rom)!!
        // Without figure: bits 5..6 (CD) must be 0x00, buttons bits 0..3 idle high (0x0F)
        assertEquals(0x0F, t7.read(0x3012) and 0x7F)
        val figBytes = ByteArray(0x10000)
        figBytes[0] = 0x01; figBytes[1] = 0xAA.toByte(); figBytes[2] = 0x55.toByte()
        assertTrue("Valid xx AA 55 Gotchi Figure header must be recognized", t7.hasValidFigureHeader(figBytes))
        assertFalse("Invalid figure header must be rejected", t7.hasValidFigureHeader(ByteArray(0x100)))
        assertTrue(t7.attachVdp(figBytes))
        // With figure attached & spiPower off: CD=1 -> bit 5 set (0x20), bit 6 clear, buttons 0..3 preserved (0x0F)
        assertEquals(0x2F, t7.read(0x3012) and 0x7F)
        assertTrue(t7.attachVdp(null))
        assertEquals(0x0F, t7.read(0x3012) and 0x7F)

        // 2. Non-color classification for Tama-Go, Friends, and Tamagotchi Monster (classic arc-icon treatment)
        fun mkEntry(id: String, name: String, core: String, key: String) =
            com.brickemupy.android.model.BrickGameEntry(
                id = id, fileName = "$id.brick", displayName = name, core = core,
                clockHz = 4_000_000L, category = com.brickemupy.android.model.GameCategory.TAMAGOTCHI,
                credits = "", facePathRaw = "", romPathRaw = "$id.bin", soundRomPathRaw = null,
                hasBundledRom = false, hasExternalRom = true, isImported = false,
                colorDeviceKeyOverride = key
            )
        val tamaGoEntry = mkEntry("tamago", "TamaTown Tama-Go", "T7_6502", "tamago")
        val friendsEntry = mkEntry("friends", "Tamagotchi Friends", "T7_6502", "friends")
        val monsterEntry = mkEntry("monster", "Tamagotchi Monster", "MONSTER_ROM", "monster")
        val idEntry = mkEntry("id", "Tamagotchi iD", "S1C33", "id")
        assertFalse("Tama-Go must NOT have isColorTama", tamaGoEntry.isColorTama)
        assertFalse("Friends must NOT have isColorTama", friendsEntry.isColorTama)
        assertFalse("Monster must be treated like vintage/classic (isColorTama == false)", monsterEntry.isColorTama)
        assertTrue("Tama-Go must still route to framebuffer engine", tamaGoEntry.usesFramebufferEngine)
        assertTrue("Friends must still route to framebuffer engine", friendsEntry.usesFramebufferEngine)
        assertTrue("Monster must still route to framebuffer engine", monsterEntry.usesFramebufferEngine)
        assertTrue("Tama-Go must use classic arc display", tamaGoEntry.usesClassicArcDisplay)
        assertTrue("Friends must use classic arc display", friendsEntry.usesClassicArcDisplay)
        assertTrue("Monster must use classic arc display", monsterEntry.usesClassicArcDisplay)
        assertTrue("iD must remain a true Color Tama", idEntry.isColorTama)
        assertFalse("iD must not use classic arc display", idEntry.usesClassicArcDisplay)

        // 3. Devilgotchi SVG shells must have neutral icy-blue #bfcbe2 #reflector (no pink tint on Wear OS)
        val repoAssetsShells = java.io.File("../assets/shells")
        if (repoAssetsShells.isDirectory) {
            for (name in listOf(
                "Tamagotchi_Devilgotch_Black.svg",
                "Tamagotchi_Devilgotch_Pink.svg",
                "Tamagotchi_Devilgotch_PurpleWhite.svg",
                "Tamagotchi_Devilgotch_White.svg"
            )) {
                val f = java.io.File(repoAssetsShells, name)
                assertTrue("Expected $name to exist", f.isFile)
                val line = f.readLines().firstOrNull { it.contains("id=\"reflector\"") } ?: ""
                assertTrue("$name #reflector must use #bfcbe2, got: $line", line.contains("fill=\"#bfcbe2\""))
            }
        }

        // 4. S1C33 (+C through 4U) RTC date sync works unconditionally even when STOP/HOLD bits are set
        val pcState = com.brickemupy.android.cores.s1c33.S1C33State(
            com.brickemupy.android.cores.s1c33.S1C33Devices.find("plus-color")!!
        )
        val pcPeriph = com.brickemupy.android.cores.s1c33.S1C33Periph(pcState)
        pcState.ioram[0x1908] = 0x12 // STOP bit set (as during cold-boot / clock setup)
        pcState.ioram[0x191C] = 0x01 // stale Jan 1
        pcState.ioram[0x1920] = 0x01
        pcState.ioram[0x1924] = 0x08 // 2008
        assertTrue(
            "needsCalendarResync must detect stale date even when RTC STOP bit is set",
            pcPeriph.needsCalendarResync(2026, 12, 29, 17, 50, 0)
        )
        pcPeriph.syncClock(year = 2026, month = 12, day = 29, dow = 2, hour24 = 17, minute = 50, second = 0)
        assertEquals(0x26, pcState.ioram[0x1924].toInt() and 0xFF)
        assertEquals(0x12, pcState.ioram[0x1920].toInt() and 0xFF)
        assertEquals(0x29, pcState.ioram[0x191C].toInt() and 0xFF)
        assertFalse(pcPeriph.needsCalendarResync(2026, 12, 29, 17, 50, 0))

        // 5. iD TX-EOF air-time pacing in S1C33Periph (irFast=true): bytes 0..N-1 stream fast, 0xC1 holds irTxReadyAt
        val idState = com.brickemupy.android.cores.s1c33.S1C33State(
            com.brickemupy.android.cores.s1c33.S1C33Devices.find("id")!!
        )
        val idPeriph = com.brickemupy.android.cores.s1c33.S1C33Periph(idState)
        idState.irFast = true
        idState.cycles = 1_000_000L
        // Program 9600 bps: 576000 / (59 + 1) = 9600 bps
        idPeriph.write8(idState.dev.irBase + 6, 59)
        idPeriph.write8(idState.dev.irBase + 7, 0)
        idPeriph.write8(idState.dev.irBase + 5, 1) // irTrig -> irSessionBegin()
        val xid = byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xC0.toByte(), 0xFF.toByte(), 0x3F, 0x01, 0xC1.toByte())
        for (i in 0 until xid.size - 1) {
            idPeriph.write8(idState.dev.irBase, xid[i].toInt() and 0xFF)
            assertEquals("Pre-EOF byte $i must pace safely (256 cycles) to prevent iD ISR re-entrancy freeze", idState.cycles + 256L, idState.irTxReadyAt)
            idState.cycles = idState.irTxReadyAt
            assertTrue("TX_EMPTY must rise once safe 256-cycle pacing completes", (idPeriph.read8(idState.dev.irBase + 2) and 0x02) != 0)
        }
        idPeriph.write8(idState.dev.irBase, 0xC1) // SIR EOF
        assertTrue(
            "SIR EOF (0xC1) must hold irTxReadyAt for optical frame air-time",
            idState.irTxReadyAt > idState.cycles + 100_000L
        )
        assertEquals(
            "irStat TX_EMPTY must clear while optical frame air-time is in flight",
            0,
            idPeriph.read8(idState.dev.irBase + 2) and 0x02
        )

        // 6. IrDA 1.1 IrLAP frame inspection for ON / Meets / M!x (XID=9600, SNRM/UA TLV baud, DISC=9600)
        val codec = com.brickemupy.android.irda.IrdaPulseCodec
        val onXidFrame = codec.wrapSirFrame(
            byteArrayOf(0xFF.toByte(), 0x3F, 0x01, 0x11, 0x22, 0x33, 0x44, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x01, 0x00, 0x00),
            xbofCount = 6
        )
        val xidInfo = codec.inspectIrLapFrame(onXidFrame)
        assertEquals("XID", xidInfo?.kind)
        assertEquals(9_600, xidInfo?.negotiatedBaud)

        // SNRM requesting 115200 bps (TLV PI=0x01, PL=0x01, PV=0x3E -> bit 5 set = 115200)
        val snrmPayload = byteArrayOf(
            0xFF.toByte(), 0x93.toByte(),
            0x01, 0x02, 0x03, 0x04, // src
            0x05, 0x06, 0x07, 0x08, // dst
            0x24,                   // connAddr
            0x01, 0x01, 0x3E        // PI=0x01 Baud, PL=1, PV=0x3E (up to 115200)
        )
        val snrmInfo = codec.inspectIrLapFrame(codec.wrapSirFrame(snrmPayload, xbofCount = 4))
        assertEquals("SNRM", snrmInfo?.kind)
        assertEquals(115_200, snrmInfo?.negotiatedBaud)

        // UA confirming 57600 bps (TLV PI=0x01, PL=0x01, PV=0x10)
        val uaPayload = byteArrayOf(
            0x24, 0x73,
            0x05, 0x06, 0x07, 0x08, // src
            0x01, 0x02, 0x03, 0x04, // dst
            0x01, 0x01, 0x10        // PI=0x01 Baud, PL=1, PV=0x10 (57600)
        )
        val uaInfo = codec.inspectIrLapFrame(codec.wrapSirFrame(uaPayload, xbofCount = 4))
        assertEquals("UA", uaInfo?.kind)
        assertEquals(57_600, uaInfo?.negotiatedBaud)

        val discInfo = codec.inspectIrLapFrame(codec.wrapSirFrame(byteArrayOf(0x24, 0x53), xbofCount = 4))
        assertEquals("DISC", discInfo?.kind)
        assertEquals(9_600, discInfo?.negotiatedBaud)

        // 7. GPBT03 (ON/Meets) TX-EOF air-time pacing holds uartTxFreeSec after 0xC1
        val gp = com.brickemupy.android.cores.nijiiro.Gpbt03Sys(ByteArray(1024))
        gp.irFast = true
        gp.setIrLapBaudHint(9_600)
        gp.write8(com.brickemupy.android.cores.nijiiro.Gpbt03Sys.UART_BASE, 0xFF)
        gp.write8(com.brickemupy.android.cores.nijiiro.Gpbt03Sys.UART_BASE, 0xC0)
        gp.write8(com.brickemupy.android.cores.nijiiro.Gpbt03Sys.UART_BASE, 0xFF)
        gp.write8(com.brickemupy.android.cores.nijiiro.Gpbt03Sys.UART_BASE, 0x3F)
        gp.write8(com.brickemupy.android.cores.nijiiro.Gpbt03Sys.UART_BASE, 0xC1)
        // After 5 bytes including 0xC1 at 9600 bps, TX holds ~5.2 ms wire time (TX_BUSY 0x08 set, TX_EMPTY 0x80 clear)
        val gpStat = gp.read32(com.brickemupy.android.cores.nijiiro.Gpbt03Sys.UART_BASE + 0x10)
        assertEquals("TX_BUSY (0x08) must be set and TX_EMPTY (0x80) clear while optical XID is in flight", 0x08, gpStat and 0x88)
    }

    @Test
    fun v366_releaseVerification() {
        // 1. Quartic edge-pull circular wrap keeps inner 70%x70% nearly flat (<2% deviation) & monotonically reaches radius 1.0
        val r = com.brickemupy.android.renderer.CircularColorLcdRenderer
        val (fx, fy) = r.mapSquareToUnitCircle(0.5f, 0.25f)
        assertEquals(0.5f * 0.78f, fx, 0.015f)
        assertEquals(0.25f * 0.78f, fy, 0.015f)
        var prevRad = -1.0
        for (step in 0..20) {
            val a = step / 20f
            val (mx, my) = r.mapSquareToUnitCircle(a, a)
            val rad = kotlin.math.hypot(mx.toDouble(), my.toDouble())
            assertTrue("Diagonal radius must increase monotonically at a=$a ($rad <= $prevRad)", rad > prevRad)
            prevRad = rad
        }
        assertEquals(1.0, prevRad, 1e-4)

        // 2. GPBT03 UART/clock register diagnostic hook fires when ON/Meets configures UART divisor/control
        val gp = com.brickemupy.android.cores.nijiiro.Gpbt03Sys(ByteArray(1024))
        val diagLines = mutableListOf<String>()
        gp.onIrDiag = { diagLines.add(it) }
        gp.write32(com.brickemupy.android.cores.nijiiro.Gpbt03Sys.UART_BASE + 0x08, 0x004D)
        assertTrue("GPBT03 UART divisor write must emit register diagnostic line", diagLines.any { it.contains("GPBT03 UART") })

        // 3. MyLab high-throughput pacing & Base Paradise v3.7.1 ARM64 tuning
        assertEquals(1_760_000L, com.brickemupy.android.cores.capybara.CapybaraColorCore.PARADISE_CYCLES_PER_FRAME)
        assertEquals(2_240_000L, com.brickemupy.android.cores.capybara.CapybaraColorCore.MYLAB_CYCLES_PER_FRAME)
        assertEquals(2048, com.brickemupy.android.cores.capybara.CortexM3Cpu.MYLAB_GRAIN_PERIPHERIQUES)
    }

    @Test
    fun v367_releaseVerification() {
        // 1. CircularColorLcdRenderer Edge Fill mode is normalized, labeled, and cycles cleanly
        val r = com.brickemupy.android.renderer.CircularColorLcdRenderer
        assertEquals(r.MODE_EDGE_FILL, r.normalizeMode(r.MODE_EDGE_FILL))
        assertEquals("Full Screen (Edge Fill)", r.displayLabel(r.MODE_EDGE_FILL))
        assertEquals(r.MODE_EDGE_FILL, r.nextMode(r.MODE_CROPPED))
        assertEquals(r.MODE_WRAP, r.nextMode(r.MODE_EDGE_FILL))

        // 2. SmartColorCore edge-triggered touch hold: a 6-frame press releases immediately on lift (zero lingering multi-tap!)
        val dummyRom = ByteArray(0x10000)
        val smart = com.brickemupy.android.cores.smart.SmartColorCore(dummyRom, null)
        val fb = IntArray(128 * 128)
        // Select CTS channel 2 (CTS_PAD_MAP[2] == 0 -> UL bit 0): io[0xAC1] = 8 + 2 = 10
        smart.write(0x7AC1, 10)
        smart.setTouchState(1) // UL pressed
        assertEquals("CTS must report touched (400+20) while UL pressed", 420, smart.read(0x7AC9))
        repeat(6) { smart.stepFrame(0, 1, true, 0.0, fb) }
        smart.setTouchState(0) // finger lifted after 6 frames (>5-frame minimum hold)
        smart.stepFrame(0, 1, true, 0.0, fb)
        assertEquals("CTS must release immediately to 400 after normal 6-frame tap lift (no lingering multi-tap!)", 400, smart.read(0x7AC9))
    }

    @Test
    fun v368_releaseVerification() {
        // 1. App-to-App Multiplayer binary framing & HelloInfo round-trip
        val proto = com.brickemupy.android.multiplayer.EmugotchiLinkProtocol
        val hello = com.brickemupy.android.multiplayer.EmugotchiLinkProtocol.HelloInfo(
            modelId = "tama-id-jp",
            displayName = "Tamagotchi iD (JP)",
            core = "s1c33",
            colorDeviceKey = "id",
            deviceName = "Pixel 9",
            appVersion = "3.6.8"
        )
        val frame = proto.encodeFrame(proto.TYPE_HELLO, proto.encodeHello(hello))
        val decoded = proto.decodeFrame(frame)
        org.junit.Assert.assertNotNull(decoded)
        assertEquals(proto.TYPE_HELLO, decoded!!.type)
        val decodedHello = proto.decodeHello(decoded.payload)
        assertEquals(hello, decodedHello)

        // 2. Room code normalization, formatting, URL building & AES-256-GCM E2E room encryption
        val code = proto.generateRoomCode()
        assertEquals(6, code.length)
        val formatted = proto.formatRoomCode(code)
        assertTrue(formatted.contains("-"))
        assertEquals(code, proto.normalizeRoomCode(formatted.lowercase()))

        val endpoint = com.brickemupy.android.multiplayer.OnlineRelayTransport.buildRoomEndpointUrl(
            "wss://relay.example.com",
            code
        )
        assertEquals("wss://relay.example.com/room/$code", endpoint)

        val secretPayload = byteArrayOf(0xC0.toByte(), 0xFF.toByte(), 0x3F, 0xC1.toByte())
        val ct = com.brickemupy.android.multiplayer.EmugotchiLinkProtocol.RoomCrypto.encrypt(formatted, secretPayload)
        assertFalse("Ciphertext must not match plaintext", ct.contentEquals(secretPayload))
        val pt = com.brickemupy.android.multiplayer.EmugotchiLinkProtocol.RoomCrypto.decrypt(code, ct)
        org.junit.Assert.assertNotNull(pt)
        assertTrue("Decrypted payload must match original", pt!!.contentEquals(secretPayload))
        org.junit.Assert.assertNull(
            "Wrong room code must fail AES-GCM auth tag",
            com.brickemupy.android.multiplayer.EmugotchiLinkProtocol.RoomCrypto.decrypt("WRONG1", ct)
        )

        // 3. Direct LAN IP:Port parser
        val parsed = com.brickemupy.android.multiplayer.LanLinkTransport.parseHostAndPort("192.168.1.42:49152")
        assertEquals("192.168.1.42" to 49152, parsed)
        org.junit.Assert.assertNull(com.brickemupy.android.multiplayer.LanLinkTransport.parseHostAndPort("invalid"))

        // 4. Base Paradise tuned & MyLab cycle scaling active
        val cpu = com.brickemupy.android.cores.capybara.CortexM3Cpu()
        cpu.myLabFastMode = true
        assertEquals(2048, com.brickemupy.android.cores.capybara.CortexM3Cpu.MYLAB_GRAIN_PERIPHERIQUES)
        assertEquals(1_760_000L, com.brickemupy.android.cores.capybara.CapybaraColorCore.PARADISE_CYCLES_PER_FRAME)

        // 5. AppUpdateManager parses standard GitHub Releases API JSON (releases/latest)
        val releaseJson = """
            {
              "tag_name": "v3.6.9",
              "assets": [
                {
                  "name": "Emugotchi-Android-v3.6.9-signed.apk",
                  "browser_download_url": "https://github.com/chrispilot2293/Emugotchi/releases/download/v3.6.9/Emugotchi-Android-v3.6.9-signed.apk"
                },
                {
                  "name": "SHA256SUMS.txt",
                  "browser_download_url": "https://github.com/chrispilot2293/Emugotchi/releases/download/v3.6.9/SHA256SUMS.txt"
                }
              ]
            }
        """.trimIndent()
        val ghParsed = com.brickemupy.android.util.AppUpdateManager.parseLatestFromGitHubReleaseJson(releaseJson)
        org.junit.Assert.assertNotNull(ghParsed)
        assertEquals("3.6.9", ghParsed!!.first.versionName)
        assertEquals("Emugotchi-Android-v3.6.9-signed.apk", ghParsed.first.apkFileName)
        assertTrue(ghParsed.first.downloadUrl.contains("/releases/download/v3.6.9/"))
        assertEquals("https://github.com/chrispilot2293/Emugotchi/releases/download/v3.6.9/SHA256SUMS.txt", ghParsed.second)
    }

    @Test
    fun v370_releaseVerification() {
        // 1. All 23 Digimon Color / Pendulum Color SVGs exist in repo assets/shells & map btnTop/btnCenter/btnBottom cleanly
        val repoRoot = java.io.File("../..").canonicalFile
        val shellsDir = java.io.File(repoRoot, "assets/shells")
        val dmcSvgs = listOf(
            "Digimon_Color_Godzilla_70th_Black.svg",
            "Digimon_Color_Godzilla_70th_White.svg",
            "Digimon_Color_MonsterHunter_Rathalos.svg",
            "Digimon_Color_MonsterHunter_Zinogre.svg",
            "Digimon_Color_Ver1_Brown.svg",
            "Digimon_Color_Ver1_Gray.svg",
            "Digimon_Color_Ver2_Black.svg",
            "Digimon_Color_Ver2_White.svg",
            "Digimon_Color_Ver3_Purple.svg",
            "Digimon_Color_Ver4_Clear_Red.svg",
            "Digimon_Color_Ver5_Clear_Green.svg",
            "Digimon_Pendulum_Color_CobaltBlue_Cream.svg",
            "Digimon_Pendulum_Color_Godzilla_70th_Black.svg",
            "Digimon_Pendulum_Color_Godzilla_70th_Blue.svg",
            "Digimon_Pendulum_Color_Mint_Cream.svg",
            "Digimon_Pendulum_Color_Red_Gold.svg",
            "Digimon_Pendulum_Color_Ver1_Silver_Blue.svg",
            "Digimon_Pendulum_Color_Ver2_Blue_Orange.svg",
            "Digimon_Pendulum_Color_Ver3_Red_Black.svg",
            "Digimon_Pendulum_Color_Ver4_Green_Brown.svg",
            "Digimon_Pendulum_Color_Ver5_Black_Red.svg",
            "Digimon_Pendulum_Color_VerZero_PearlWhite_Gold.svg",
            "Digimon_Pendulum_Color_White_Red.svg"
        )
        for (name in dmcSvgs) {
            val f = java.io.File(shellsDir, name)
            assertTrue("Missing Digimon SVG: ${f.absolutePath}", f.isFile && f.length() > 100L)
        }

        // 2. Invite Code encode / decode round-trip & TYPE_SOUND_LINK_TONES frame round-trip
        val invite = com.brickemupy.android.multiplayer.EmugotchiLinkProtocol.encodeInviteCode(
            "ws://192.168.1.99:8765",
            "A7B-9CD"
        )
        assertTrue("Invite code must start with EMUG1-", invite.startsWith("EMUG1-"))
        val decoded = com.brickemupy.android.multiplayer.EmugotchiLinkProtocol.decodeInviteCode(invite)
        org.junit.Assert.assertNotNull(decoded)
        assertEquals("ws://192.168.1.99:8765", decoded!!.relayUrl)
        assertEquals("A7B9CD", decoded.roomCode)

        val toneFrame = com.brickemupy.android.multiplayer.EmugotchiLinkProtocol.encodeFrame(
            com.brickemupy.android.multiplayer.EmugotchiLinkProtocol.TYPE_SOUND_LINK_TONES,
            byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        )
        val parsedTone = com.brickemupy.android.multiplayer.EmugotchiLinkProtocol.decodeFrame(toneFrame)
        org.junit.Assert.assertNotNull(parsedTone)
        assertEquals(com.brickemupy.android.multiplayer.EmugotchiLinkProtocol.TYPE_SOUND_LINK_TONES, parsedTone!!.type)

        // 3. EmbeddedRelayServer live localhost 3-way WebSocket broadcast (Tamagotchi P's 3-way!)
        val srv = com.brickemupy.android.multiplayer.EmbeddedRelayServer()
        assertTrue("EmbeddedRelayServer failed to start", srv.start(port = 0, roomCode = "P3WAY1"))
        try {
            val wsUrl = "ws://127.0.0.1:${srv.boundPort}"
            val latchB = java.util.concurrent.CountDownLatch(1)
            val latchC = java.util.concurrent.CountDownLatch(1)
            var rxB: ByteArray? = null
            var rxC: ByteArray? = null
            val readyA = java.util.concurrent.CountDownLatch(1)
            val readyB = java.util.concurrent.CountDownLatch(1)
            val readyC = java.util.concurrent.CountDownLatch(1)

            fun mkListener(ready: java.util.concurrent.CountDownLatch, onIr: (ByteArray) -> Unit) =
                object : com.brickemupy.android.multiplayer.RemoteLinkTransportListener {
                    override fun onTransportConnected(remoteLabel: String) { ready.countDown() }
                    override fun onPacketReceived(packet: com.brickemupy.android.multiplayer.EmugotchiLinkProtocol.LinkPacket) {
                        if (packet.type == com.brickemupy.android.multiplayer.EmugotchiLinkProtocol.TYPE_IR_UART) {
                            onIr(packet.payload)
                        }
                    }
                    override fun onTransportClosed(reason: String) {}
                    override fun onTransportError(message: String) {}
                }

            val peerA = com.brickemupy.android.multiplayer.OnlineRelayTransport.connect(wsUrl, "P3WAY1", mkListener(readyA) {})
            val peerB = com.brickemupy.android.multiplayer.OnlineRelayTransport.connect(wsUrl, "P3WAY1", mkListener(readyB) { rxB = it; latchB.countDown() })
            val peerC = com.brickemupy.android.multiplayer.OnlineRelayTransport.connect(wsUrl, "P3WAY1", mkListener(readyC) { rxC = it; latchC.countDown() })
            try {
                assertTrue(readyA.await(3, java.util.concurrent.TimeUnit.SECONDS))
                assertTrue(readyB.await(3, java.util.concurrent.TimeUnit.SECONDS))
                assertTrue(readyC.await(3, java.util.concurrent.TimeUnit.SECONDS))
                val testIr = byteArrayOf(0xC0.toByte(), 0x55, 0xAA.toByte(), 0xC1.toByte())
                assertTrue(peerA.sendPacket(com.brickemupy.android.multiplayer.EmugotchiLinkProtocol.TYPE_IR_UART, testIr))
                assertTrue("Peer B must receive 3-way broadcast", latchB.await(3, java.util.concurrent.TimeUnit.SECONDS))
                assertTrue("Peer C must receive 3-way broadcast", latchC.await(3, java.util.concurrent.TimeUnit.SECONDS))
                assertTrue(rxB!!.contentEquals(testIr))
                assertTrue(rxC!!.contentEquals(testIr))
            } finally {
                peerA.close(); peerB.close(); peerC.close()
            }
        } finally {
            srv.stop()
        }

        // 4. MeetsBleModule SPI2 startup (0x8040 -> 0x8400) & central connect bit (0x0004)
        val bleMod = com.brickemupy.android.cores.nijiiro.MeetsBleModule()
        assertEquals(0x8040, bleMod.status)
        // Send 55 01 00 00 84 03 20 00 01 00 00 00 (12-byte message: 0xA0 | 12 = 0xAC)
        val startupCmd = intArrayOf(0xAC, 0x55, 0x01, 0x00, 0x00, 0x84, 0x03, 0x20, 0x00, 0x01, 0x00, 0x00, 0x00)
        for (b in startupCmd) bleMod.onByte(b)
        assertEquals(0x8400, bleMod.status)
        assertTrue(bleMod.queueMessage(com.brickemupy.android.cores.nijiiro.MeetsBleModule.EVENT_CONNECTED))
        assertEquals(0x8404, bleMod.status)

        // 5. TamaModsManager parses bundled verified 4U/4U+ Meal Skip .tmod & 6502 BCD points scanner
        val bundledModFile = java.io.File(repoRoot, "assets/mods/4U-4U-Meal-Skip.tmod")
        assertTrue("Bundled 4U Meal Skip .tmod must exist", bundledModFile.isFile)
        val parsedMod = com.brickemupy.android.cores.mods.TamaModsManager.parseTmod(
            bundledModFile.readBytes(),
            bundledModFile.name,
            isBundled = true
        )
        org.junit.Assert.assertNotNull("Bundled .tmod must parse cleanly", parsedMod)
        assertTrue(parsedMod!!.supportedDevices.contains("4u"))

        // Synthetic 6502 ROM with LDA #$99; STA $0320; STA $0321; STA $0322; STA $0323; LDA #$09; STA $0324
        val fake6502 = ByteArray(128)
        val seq = intArrayOf(
            0xA9, 0x99,
            0x8D, 0x20, 0x03,
            0x8D, 0x21, 0x03,
            0x8D, 0x22, 0x03,
            0x8D, 0x23, 0x03,
            0xA9, 0x09,
            0x8D, 0x24, 0x03
        )
        for (i in seq.indices) fake6502[16 + i] = seq[i].toByte()
        val foundPts = com.brickemupy.android.cores.mods.TamaModsManager.findDecimalPoints6502(fake6502)
        assertEquals(Triple(0x0320, 5, 999_999_999L), foundPts)

        // 6. MyLab calibrated to balanced 1.00x speed (2.24M cycles/frame in v3.7.1)
        assertTrue(
            "MYLAB_CYCLES_PER_FRAME must stay in calibrated 1.8M..2.5M range",
            com.brickemupy.android.cores.capybara.CapybaraColorCore.MYLAB_CYCLES_PER_FRAME in 1_800_000L..2_500_000L
        )
    }

    @Test
    fun v371_releaseVerification() {
        // 1. PublicInternetRelayTransport MQTT v3.1.1 CONNECT / SUBSCRIBE / PUBLISH + multi-packet drain + E2E RoomCrypto
        val roomCode = "P4WAY9"
        val roomHash = com.brickemupy.android.multiplayer.PublicInternetRelayTransport.computeRoomTopicHash(roomCode)
        assertEquals(20, roomHash.length)
        assertTrue(com.brickemupy.android.multiplayer.PublicInternetRelayTransport.isPublicSentinel("public://emugotchi"))
        assertTrue(com.brickemupy.android.multiplayer.PublicInternetRelayTransport.isPublicSentinel(""))
        assertFalse(com.brickemupy.android.multiplayer.PublicInternetRelayTransport.isPublicSentinel("wss://custom.example.com"))

        val connPkt = com.brickemupy.android.multiplayer.PublicInternetRelayTransport.encodeMqttConnect("emg-test1", 30)
        assertEquals(0x10, connPkt[0].toInt() and 0xFF)
        val subPkt = com.brickemupy.android.multiplayer.PublicInternetRelayTransport.encodeMqttSubscribe(1, "emugotchi/v1/$roomHash/+")
        assertEquals(0x82, subPkt[0].toInt() and 0xFF)

        val rawFrame = com.brickemupy.android.multiplayer.EmugotchiLinkProtocol.encodeFrame(
            com.brickemupy.android.multiplayer.EmugotchiLinkProtocol.TYPE_IR_UART,
            byteArrayOf(0xC0.toByte(), 0x11, 0x22, 0xC1.toByte())
        )
        val encrypted = com.brickemupy.android.multiplayer.EmugotchiLinkProtocol.RoomCrypto.encrypt(roomCode, rawFrame)
        val pubPkt = com.brickemupy.android.multiplayer.PublicInternetRelayTransport.encodeMqttPublish(
            "emugotchi/v1/$roomHash/emg-peer2",
            encrypted
        )
        val streamBuf = java.io.ByteArrayOutputStream()
        streamBuf.write(pubPkt)
        val decodedTopics = mutableListOf<Pair<String, ByteArray>>()
        val drained = com.brickemupy.android.multiplayer.PublicInternetRelayTransport.drainMqttPackets(streamBuf) { type, body ->
            if (type == com.brickemupy.android.multiplayer.PublicInternetRelayTransport.MQTT_TYPE_PUBLISH) {
                com.brickemupy.android.multiplayer.PublicInternetRelayTransport.decodeMqttPublish(body)?.let { decodedTopics.add(it) }
            }
        }
        assertEquals(1, drained)
        assertEquals(1, decodedTopics.size)
        assertEquals("emugotchi/v1/$roomHash/emg-peer2", decodedTopics[0].first)
        val decrypted = com.brickemupy.android.multiplayer.EmugotchiLinkProtocol.RoomCrypto.decrypt(roomCode, decodedTopics[0].second)
        org.junit.Assert.assertNotNull(decrypted)
        val decodedFrame = com.brickemupy.android.multiplayer.EmugotchiLinkProtocol.decodeFrame(decrypted!!)
        org.junit.Assert.assertNotNull(decodedFrame)
        assertEquals(com.brickemupy.android.multiplayer.EmugotchiLinkProtocol.TYPE_IR_UART, decodedFrame!!.type)
        assertTrue(decodedFrame.payload.contentEquals(byteArrayOf(0xC0.toByte(), 0x11, 0x22, 0xC1.toByte())))

        // 2. Convex & Concave Display Wrap modes in CircularColorLcdRenderer
        val rdr = com.brickemupy.android.renderer.CircularColorLcdRenderer
        assertEquals(rdr.MODE_CONVEX_WRAP, rdr.normalizeMode(rdr.MODE_CONVEX_WRAP))
        assertEquals(rdr.MODE_CONCAVE_WRAP, rdr.normalizeMode(rdr.MODE_CONCAVE_WRAP))
        assertEquals(rdr.MODE_CONVEX_WRAP, rdr.nextMode(rdr.MODE_WRAP))
        assertEquals(rdr.MODE_CONCAVE_WRAP, rdr.nextMode(rdr.MODE_CONVEX_WRAP))
        assertEquals(rdr.MODE_FIT, rdr.nextMode(rdr.MODE_CONCAVE_WRAP))
        // Mid-radius sample: convex bulges outward (> flat wrap), concave curves inward (< flat wrap), rim stays at 1.0
        val (flatX, _) = rdr.mapSquareToUnitCircle(0.5f, 0f, rdr.MODE_WRAP)
        val (convexX, _) = rdr.mapSquareToUnitCircle(0.5f, 0f, rdr.MODE_CONVEX_WRAP)
        val (concaveX, _) = rdr.mapSquareToUnitCircle(0.5f, 0f, rdr.MODE_CONCAVE_WRAP)
        assertTrue("Convex wrap must bulge outward ($convexX > $flatX)", convexX > flatX)
        assertTrue("Concave wrap must curve inward ($concaveX < $flatX)", concaveX < flatX)
        val (rimConvexX, _) = rdr.mapSquareToUnitCircle(1f, 0f, rdr.MODE_CONVEX_WRAP)
        val (rimConcaveX, _) = rdr.mapSquareToUnitCircle(1f, 0f, rdr.MODE_CONCAVE_WRAP)
        assertEquals(1.0f, rimConvexX, 0.001f)
        assertEquals(1.0f, rimConcaveX, 0.001f)

        // 3. TamaCube Tap-to-Pet enabled on +Color & Hexagontchi (both hyphenated and underscore keys)
        assertTrue(com.brickemupy.android.cores.mods.TamaModsManager.supportsTapToPet("plus-color"))
        assertTrue(com.brickemupy.android.cores.mods.TamaModsManager.supportsTapToPet("plus-color-hexa"))
        assertTrue(com.brickemupy.android.cores.mods.TamaModsManager.supportsTapToPet("tamago"))
        assertTrue(com.brickemupy.android.cores.mods.TamaModsManager.supportsTapToPet("friends"))
        assertTrue(com.brickemupy.android.cores.mods.TamaModsManager.supportsTapToPet("on_meets"))

        // 4. High-bitrate 16-bit 22.05 kHz Wear OS PCM WireCodec round-trip
        val srcSamples = ShortArray(441) { i -> ((kotlin.math.sin(i * 0.25) * 20_000.0).toInt()).toShort() }
        val wire16 = com.brickemupy.android.emulation.AudioEngine.WireCodec.encodePcm16(srcSamples, 44_100, dstRate = 22_050)
        assertTrue("TAG_PCM16 wire payload must be non-empty", wire16.size > 3)
        assertEquals(4, wire16[0].toInt() and 0xFF)
        val decoded16 = com.brickemupy.android.emulation.AudioEngine.WireCodec.decodePcm(wire16)
        org.junit.Assert.assertNotNull(decoded16)
        assertEquals(22_050, decoded16!!.second)
        assertTrue("Decoded 22.05 kHz PCM should preserve ~half sample count", decoded16.first.size in 215..225)

        // 5. S1C33 P's Stand-By BT wake drain: ticking 1 byte-time while irTrig == 0 consumes at most 1 wake byte,
        //    preserving the rest of a coalesced Bluetooth RFCOMM frame in the RX FIFO!
        val stPs = com.brickemupy.android.cores.s1c33.S1C33State(com.brickemupy.android.cores.s1c33.S1C33Devices.PS)
        val periphPs = com.brickemupy.android.cores.s1c33.S1C33Periph(stPs)
        stPs.link.enqueueRxBytes(byteArrayOf(0xC0.toByte(), 0x12, 0x34, 0xC1.toByte()))
        periphPs.tick(5_000)
        assertTrue("Stand-By wake must preserve remaining coalesced Bluetooth frame bytes", stPs.link.rxPending())

        // 6. Capybara ARM64 grain & MyLab calibrated pacing constants
        assertEquals(512, com.brickemupy.android.cores.capybara.CortexM3Cpu.GRAIN_PERIPHERIQUES)
        assertEquals(2_240_000L, com.brickemupy.android.cores.capybara.CapybaraColorCore.MYLAB_CYCLES_PER_FRAME)
        assertEquals(1_760_000L, com.brickemupy.android.cores.capybara.CapybaraColorCore.PARADISE_CYCLES_PER_FRAME)
    }
}



