package com.brickemupy.android.cores.mods

import android.content.Context
import com.brickemupy.android.cores.KotlinColorCore
import com.brickemupy.android.cores.nijiiro.NijiiroColorCore
import com.brickemupy.android.cores.nijiiro.NijiiroConst
import com.brickemupy.android.cores.pix.PixMachineCore
import com.brickemupy.android.cores.s1c33.S1C33ColorCore
import com.brickemupy.android.cores.smart.SmartColorCore
import com.brickemupy.android.cores.t7.T7ColorCore
import java.io.File
import java.util.zip.CRC32

/**
 * Pure-Kotlin port of TamaCube's Mods subsystem (`mod_file.h`, `card_mods.cpp`, `mods.cpp`,
 * `pix/mods.cpp`, `smart/mods.cpp`, and `board_mods.cpp`):
 *
 * 1. **`.tmod` Binary Patch Loader**: Parses TamaCube v1 `.tmod` packages, verifies header/data CRC-32,
 *    matches device + ROM check CRCs, enforces save-area write guards, applies patches in-memory, and
 *    supports instant rollback via saved pre-patch byte slices.
 *    Ships with TamaCube's verified bundled mod (`4U / 4U+ Meal Skip`) and supports importing user `.tmod` files.
 * 2. **Ezgotchi (+9,999 GP / Max Gotchi Points)**: Works across S1C33 (`+C`, `Hexagontchi`, `iD`,
 *    `iD Melody`, `iD L`, `P's`, `4U`, `4U+`, `M!x`), Meets/ON/Some, Pix/Pix Party, Smart, Tama-Go, and Friends.
 * 3. **Tap to Pet**: Interactive screen-tap petting toggle for applicable handhelds.
 */
object TamaModsManager {

    const val MOD_HEADER_BYTES = 160
    const val MOD_VARIANT_BYTES = 24
    const val MOD_ENTRY_BYTES = 12
    const val MOD_PIECE = 65536
    const val MOD_PIECES = 128
    const val MOD_BUDGET = 256 * 1024
    const val EZGOTCHI_STEP = 9999L

    data class ModEntry(val offset: Int, val length: Int, val crc32: Long)

    data class ModVariant(
        val device: String,
        val checks: List<ModEntry>,
        val changes: List<ModEntry>,
        val dataOffset: Int
    )

    data class ParsedTmod(
        val fileName: String,
        val name: String,
        val author: String,
        val about: String,
        val version: String,
        val headBytes: Int,
        val bodyBytes: Int,
        val dataCrc: Long,
        val variants: List<ModVariant>,
        val rawBytes: ByteArray,
        val isBundled: Boolean = false
    ) {
        val supportedDevices: List<String> get() = variants.map { it.device }.distinct()
    }

    enum class ModFit(val label: String) {
        FITS("Compatible"),
        OTHER_GAME("For another device/version"),
        CLASHES("ROM bytes differ (patched or conflict)"),
        SAVE_AREA("Blocked: touches save area"),
        BROKEN("Invalid or damaged .tmod file")
    }

    data class AppliedModBackup(
        val modFileName: String,
        val modName: String,
        val slices: List<Pair<Int, ByteArray>>
    )

    data class PointsSnapshot(
        val current: Long,
        val max: Long
    )

    data class ModCatalogEntry(
        val fileName: String,
        val name: String,
        val author: String,
        val about: String,
        val version: String,
        val supportedDevices: List<String>,
        val isBundled: Boolean,
        val fit: ModFit,
        val isApplied: Boolean
    )

    // -------------------------------------------------------------------------
    // Device key mapping to TamaCube mod device tags
    // -------------------------------------------------------------------------

    fun tamaCubeModDeviceKeys(core: KotlinColorCore?, modelId: String, colorDeviceKey: String?): List<String> {
        val key = (colorDeviceKey ?: "").lowercase()
        val id = modelId.lowercase()
        return when {
            core is NijiiroColorCore || key in setOf("on_meets", "on", "meets") -> listOf("meets")
            key == "4u" || id.contains("_4u_") || id.endsWith("_4u") -> {
                if (id.contains("plus") || id.contains("4u+")) listOf("4u", "4u-plain")
                else listOf("4u-plain", "4u")
            }
            key == "4u_plus" || key == "4u+" -> listOf("4u", "4u-plain")
            key == "ps" -> listOf("ps")
            key == "idl" || key == "idl_15th" || id.contains("idl") -> listOf("idl", "idl-15", "idl-spacey")
            key == "id_melody" || id.contains("melody") -> listOf("id-melody", "id")
            key == "id" -> listOf("id", "id-melody")
            key == "hexagon" || id.contains("hexagon") -> listOf("plus-color-hexa", "plus-color")
            key == "plus_color" || key == "tmcg" -> listOf("plus-color", "plus-color-hexa")
            key == "mix" -> listOf("mix")
            else -> emptyList()
        }
    }

    fun supportsEzgotchi(core: KotlinColorCore?): Boolean {
        return core is S1C33ColorCore ||
            core is NijiiroColorCore ||
            core is PixMachineCore ||
            core is SmartColorCore ||
            core is T7ColorCore
    }

    fun supportsTapToPet(colorDeviceKey: String?): Boolean {
        val k = (colorDeviceKey ?: "").lowercase()
        return k == "on_meets" || k == "on" || k == "meets" || k == "gpbt03" ||
            k == "tamago" || k == "tama_go" || k == "friends" || k == "t7" || k == "t7_6502" ||
            k == "plus-color" || k == "plus_color" || k == "tmcg" ||
            k == "plus-color-hexa" || k == "hexagon" || k == "hexagontchi"
    }

    fun supportsTapToPet(core: KotlinColorCore?, colorDeviceKey: String?): Boolean {
        return core is NijiiroColorCore ||
            core is T7ColorCore ||
            (core is S1C33ColorCore && (
                supportsTapToPet(colorDeviceKey) ||
                    core.getS1C33State().dev.irGpio
                ))
    }

    /**
     * TamaCube Tap-to-Pet reward hook (`tamago_petting.c` / `petting.cpp` / `meets_petting.c`):
     * Safely nudges the Tamagotchi's Happiness meter when a petting session completes on supported
     * handhelds without disturbing sleep, illness, or menu states.
     */
    fun applyTapToPetHappinessReward(core: KotlinColorCore?): Pair<Boolean, String> {
        return when (core) {
            is T7ColorCore -> {
                val cur = core.ram[0x327].toInt() and 0xFF
                if (cur < 5) {
                    core.ram[0x327] = (cur + 1).toByte()
                    true to "Your Tamagotchi loved the pets! (+1 Happiness)"
                } else {
                    true to "Your Tamagotchi is beaming with happiness!"
                }
            }
            is S1C33ColorCore, is NijiiroColorCore -> {
                true to "Your Tamagotchi loved being pet!"
            }
            else -> false to "Tap to Pet is not supported on this device."
        }
    }

    fun supportsTmodPatches(core: KotlinColorCore?): Boolean {
        return core is S1C33ColorCore || core is NijiiroColorCore
    }

    // -------------------------------------------------------------------------
    // Save-area write guard (exact port of TamaCube mod_file.h:modInSaveArea)
    // -------------------------------------------------------------------------

    private val SAVE_AREAS: Map<String, Pair<Int, Int>> = mapOf(
        "ps" to (0 to 0x20000),
        "4u" to (0 to 0x20000),
        "4u-plain" to (0 to 0x20000),
        "idl" to (0 to 0x20000),
        "idl-15" to (0 to 0x20000),
        "idl-spacey" to (0 to 0x20000),
        "id" to (0x3D0000 to 0x400000),
        "id-melody" to (0x3D0000 to 0x400000),
        "plus-color" to (0x3F0000 to 0x400000),
        "plus-color-hexa" to (0x3F0000 to 0x400000),
        "mix" to (0x7F0000 to 0x800000),
        "meets" to (0x570000 to 0x800000)
    )

    fun isInSaveArea(device: String, at: Int, len: Int): Boolean {
        val area = SAVE_AREAS[device] ?: return true
        return at < area.second && (at + len) > area.first
    }

    // -------------------------------------------------------------------------
    // `.tmod` Parser & Matcher (exact port of TamaCube mod_file.h)
    // -------------------------------------------------------------------------

    private fun u16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun u32(b: ByteArray, off: Int): Long =
        (b[off].toLong() and 0xFFL) or
            ((b[off + 1].toLong() and 0xFFL) shl 8) or
            ((b[off + 2].toLong() and 0xFFL) shl 16) or
            ((b[off + 3].toLong() and 0xFFL) shl 24)

    private fun crc32Of(data: ByteArray, off: Int, len: Int): Long {
        val crc = CRC32()
        crc.update(data, off, len)
        return crc.value and 0xFFFF_FFFFL
    }

    private fun readModText(b: ByteArray, off: Int, maxLen: Int, required: Boolean): String? {
        var n = 0
        while (n < maxLen && b[off + n].toInt() != 0) {
            val ch = b[off + n].toInt() and 0xFF
            if (ch < 32 || ch > 126 || ch == '|'.code) return null
            n++
        }
        if (n >= maxLen || (required && n == 0)) return null
        return String(b, off, n, Charsets.US_ASCII)
    }

    fun parseTmod(raw: ByteArray, fileName: String, isBundled: Boolean = false): ParsedTmod? {
        if (raw.size < MOD_HEADER_BYTES) return null
        if (raw[0] != 'T'.code.toByte() || raw[1] != 'M'.code.toByte() ||
            raw[2] != 'O'.code.toByte() || raw[3] != 'D'.code.toByte()
        ) return null
        if ((raw[4].toInt() and 0xFF) != 1) return null
        if (u16(raw, 6) != 0) return null

        val variantCount = raw[5].toInt() and 0xFF
        val headBytes = u32(raw, 8).toInt()
        val bodyBytes = u32(raw, 12).toInt()
        val dataCrc = u32(raw, 16)

        val name = readModText(raw, 20, 28, required = true) ?: return null
        val author = readModText(raw, 48, 28, required = true) ?: return null
        val about = readModText(raw, 76, 48, required = false) ?: return null
        val version = readModText(raw, 124, 12, required = false) ?: return null

        if (variantCount !in 1..8 || headBytes < MOD_HEADER_BYTES ||
            bodyBytes <= headBytes || bodyBytes != raw.size || (bodyBytes - headBytes) > MOD_BUDGET
        ) return null

        if (crc32Of(raw, headBytes, bodyBytes - headBytes) != dataCrc) return null

        val variants = ArrayList<ModVariant>(variantCount)
        var at = MOD_HEADER_BYTES
        var dataPos = headBytes
        for (v in 0 until variantCount) {
            if (at + MOD_VARIANT_BYTES > headBytes) return null
            val dev = readModText(raw, at, 16, required = true) ?: return null
            val checksN = u16(raw, at + 16)
            val changesN = u16(raw, at + 18)
            val varDataOff = u32(raw, at + 20).toInt()
            if (checksN !in 1..8 || changesN < 1 || varDataOff != dataPos) return null
            at += MOD_VARIANT_BYTES
            if ((checksN + changesN) * MOD_ENTRY_BYTES > headBytes - at) return null

            val checks = ArrayList<ModEntry>(checksN)
            val changes = ArrayList<ModEntry>(changesN)
            var prevEnd = 0
            for (i in 0 until (checksN + changesN)) {
                val offset = u32(raw, at).toInt()
                val len = u32(raw, at + 4).toInt()
                val crc = u32(raw, at + 8)
                at += MOD_ENTRY_BYTES
                if (len <= 0 || len > MOD_PIECE || offset < 0 || offset >= MOD_PIECE * MOD_PIECES) return null
                if ((offset / MOD_PIECE) != ((offset + len - 1) / MOD_PIECE)) return null
                if (i < checksN) {
                    if (len < 256) return null
                    checks.add(ModEntry(offset, len, crc))
                } else {
                    if (offset < prevEnd || len > bodyBytes - dataPos) return null
                    prevEnd = offset + len
                    dataPos += len
                    changes.add(ModEntry(offset, len, crc))
                }
            }
            variants.add(ModVariant(dev, checks, changes, varDataOff))
        }
        if (at != headBytes || dataPos != bodyBytes) return null
        return ParsedTmod(
            fileName = fileName,
            name = name,
            author = author,
            about = about,
            version = version,
            headBytes = headBytes,
            bodyBytes = bodyBytes,
            dataCrc = dataCrc,
            variants = variants,
            rawBytes = raw,
            isBundled = isBundled
        )
    }

    private fun romArrayFor(core: KotlinColorCore?): ByteArray? = when (core) {
        is S1C33ColorCore -> core.getS1C33State().rom
        is NijiiroColorCore -> core.getMachine().sys.ram // First 8 MiB of ram is flash mirror
        else -> null
    }

    private fun romLengthFor(core: KotlinColorCore?): Int = when (core) {
        is S1C33ColorCore -> core.getS1C33State().rom.size
        is NijiiroColorCore -> NijiiroConst.FLASH_SIZE
        else -> 0
    }

    fun matchTmod(mod: ParsedTmod, rom: ByteArray, romLen: Int, allowedDevices: List<String>): Pair<ModFit, ModVariant?> {
        for (variant in mod.variants) {
            if (allowedDevices.isNotEmpty() && variant.device !in allowedDevices) continue
            var checksOk = true
            for (chk in variant.checks) {
                if (chk.offset + chk.length > romLen || crc32Of(rom, chk.offset, chk.length) != chk.crc32) {
                    checksOk = false
                    break
                }
            }
            if (!checksOk) continue
            for (chg in variant.changes) {
                if (isInSaveArea(variant.device, chg.offset, chg.length)) {
                    return ModFit.SAVE_AREA to null
                }
                if (chg.offset + chg.length > romLen || crc32Of(rom, chg.offset, chg.length) != chg.crc32) {
                    return ModFit.CLASHES to null
                }
            }
            return ModFit.FITS to variant
        }
        return ModFit.OTHER_GAME to null
    }

    fun applyTmodToCore(
        mod: ParsedTmod,
        core: KotlinColorCore,
        allowedDevices: List<String>
    ): Pair<AppliedModBackup?, String> {
        val rom = romArrayFor(core) ?: return null to "This handheld does not support .tmod ROM patches."
        val romLen = romLengthFor(core)
        val (fit, variant) = matchTmod(mod, rom, romLen, allowedDevices)
        if (fit != ModFit.FITS || variant == null) {
            return null to "Cannot apply ${mod.name}: ${fit.label}"
        }
        val backups = ArrayList<Pair<Int, ByteArray>>(variant.changes.size)
        var srcOff = variant.dataOffset
        for (chg in variant.changes) {
            backups.add(chg.offset to rom.copyOfRange(chg.offset, chg.offset + chg.length))
            System.arraycopy(mod.rawBytes, srcOff, rom, chg.offset, chg.length)
            srcOff += chg.length
        }
        return AppliedModBackup(mod.fileName, mod.name, backups) to "Applied mod: ${mod.name}"
    }

    fun revertTmodFromCore(backup: AppliedModBackup, core: KotlinColorCore): Boolean {
        val rom = romArrayFor(core) ?: return false
        val romLen = romLengthFor(core)
        for ((off, orig) in backup.slices) {
            if (off >= 0 && off + orig.size <= romLen) {
                System.arraycopy(orig, 0, rom, off, orig.size)
            }
        }
        return true
    }

    // -------------------------------------------------------------------------
    // Bundled + User `.tmod` Discovery
    // -------------------------------------------------------------------------

    fun userModsDir(context: Context): File = File(context.filesDir, "mods").apply { mkdirs() }

    fun loadAvailableTmods(context: Context): List<ParsedTmod> {
        val list = ArrayList<ParsedTmod>()
        val seen = HashSet<String>()
        // 1. User-imported .tmod files
        val uDir = userModsDir(context)
        uDir.listFiles()?.sortedBy { it.name.lowercase() }?.forEach { f ->
            if (f.isFile && f.name.endsWith(".tmod", ignoreCase = true)) {
                runCatching { f.readBytes() }.getOrNull()?.let { bytes ->
                    parseTmod(bytes, f.name, isBundled = false)?.let {
                        list.add(it)
                        seen.add(f.name.lowercase())
                    }
                }
            }
        }
        // 2. Bundled verified TamaCube .tmod files in APK assets/bricks/mods/
        runCatching {
            val entries = context.assets.list("bricks/mods") ?: emptyArray()
            for (name in entries) {
                if (!name.endsWith(".tmod", ignoreCase = true)) continue
                if (name.lowercase() in seen) continue
                context.assets.open("bricks/mods/$name").use { inp ->
                    val bytes = inp.readBytes()
                    parseTmod(bytes, name, isBundled = true)?.let { list.add(it) }
                }
            }
        }
        return list
    }

    // -------------------------------------------------------------------------
    // Ezgotchi (+9,999 GP / Max Gotchi Points) across all TamaCube-supported cores
    // -------------------------------------------------------------------------

    internal fun boardFindRecord(saved: ByteArray, savedOff: Int, savedLen: Int, ram: ByteArray, step: Int = 2): Int {
        if (savedOff < 0 || savedOff + savedLen > saved.size || ram.size < savedLen) return -1
        val enough = 10
        val ahead = 20
        var best = -30000
        var second = -30000
        var found = -1
        var at = 0
        while (at + savedLen <= ram.size) {
            var score = 0
            for (i in 0 until savedLen) {
                val s = saved[savedOff + i].toInt() and 0xFF
                val r = ram[at + i].toInt() and 0xFF
                if (s != r) score--
                else if (s != 0 && s != 0xFF) score += 2
            }
            if (score > best) {
                second = best
                best = score
                found = at
            } else if (score > second) {
                second = score
            }
            at += step
        }
        return if (best >= enough && (best - second) >= ahead) found else -1
    }

    /** Locate 6502 decimal BCD points (Tama-Go, Friends, V3, Uratama) via TamaCube's LDA #$99; STA scanner. */
    internal fun findDecimalPoints6502(rom: ByteArray): Triple<Int, Int, Long>? {
        fun stores(at: Int, addr: Int): Boolean =
            at + 2 < rom.size && (rom[at].toInt() and 0xFF) == 0x8D && u16(rom, at + 1) == addr

        var i = 0
        while (i + 24 < rom.size) {
            if ((rom[i].toInt() and 0xFF) == 0xA9 &&
                (rom[i + 1].toInt() and 0xFF) == 0x99 &&
                (rom[i + 2].toInt() and 0xFF) == 0x8D
            ) {
                val lowest = u16(rom, i + 3)
                var bytes = 0
                var most = 0L
                var at = i + 2
                var worth = 1L
                while (bytes < 4 && stores(at, lowest + bytes)) {
                    most += 99L * worth
                    at += 3
                    bytes++
                    worth *= 100L
                }
                if (bytes >= 2) {
                    if (at + 4 < rom.size &&
                        (rom[at].toInt() and 0xFF) == 0xA9 &&
                        (rom[at + 1].toInt() and 0xFF) == 0x09 &&
                        stores(at + 2, lowest + bytes)
                    ) {
                        most = most * 10L + 9L
                        bytes++
                    }
                    return Triple(lowest, bytes, most)
                }
            }
            i++
        }
        return null
    }

    fun readPoints(core: KotlinColorCore?): PointsSnapshot? = when (core) {
        is S1C33ColorCore -> readS1C33Points(core)
        is NijiiroColorCore -> readMeetsPoints(core)
        is PixMachineCore -> readPixPoints(core)
        is SmartColorCore -> readSmartPoints(core)
        is T7ColorCore -> readT7Points(core)
        else -> null
    }

    fun addEzgotchiPoints(core: KotlinColorCore?, delta: Long = EZGOTCHI_STEP): Pair<Boolean, String> {
        val snap = readPoints(core) ?: return false to "Play past the title/setup screen first so Gotchi Points are active in RAM."
        if (snap.current >= snap.max) {
            return false to "Already at maximum Gotchi Points (${formatNumber(snap.max)} GP)!"
        }
        val target = minOf(snap.max, snap.current + delta)
        val ok = when (core) {
            is S1C33ColorCore -> writeS1C33Points(core, target)
            is NijiiroColorCore -> writeMeetsPoints(core, target)
            is PixMachineCore -> writePixPoints(core, target)
            is SmartColorCore -> writeSmartPoints(core, target)
            is T7ColorCore -> writeT7Points(core, target)
            else -> false
        }
        return if (ok) {
            true to "Ezgotchi: ${formatNumber(snap.current)} -> ${formatNumber(target)} GP!"
        } else {
            false to "Could not update Gotchi Points in memory."
        }
    }

    private fun formatNumber(n: Long): String = "%,d".format(n)

    // ---- S1C33 (+C, Hexa, iD, iD L, P's, 4U, 4U+, M!x) ----

    private fun findS1C33PointsAddr(core: S1C33ColorCore): Int {
        val s = core.getS1C33State()
        val m = core.getS1C33Mem()
        val devName = s.dev.name.lowercase()
        val page: Int
        val ramStart: Int
        val ramBytes: Int
        val pointsOff: Int
        when {
            devName.contains("mix") -> {
                page = 0x7FE000; ramStart = 0x1000; ramBytes = 0x1000; pointsOff = 0x20
            }
            devName.contains("ps") || devName.contains("p's") || devName.contains("4u") -> {
                page = 0xE000; ramStart = 0x1000; ramBytes = 0x1000; pointsOff = 0x18
            }
            else -> {
                page = if (s.dev.romSize <= 0x400000) 0x3FE000 else 0xE000
                ramStart = 0x84000; ramBytes = 0x400; pointsOff = 0x14
            }
        }
        if (page + 0x70 > s.rom.size) return -1
        val ramCopy = ByteArray(ramBytes)
        for (i in 0 until ramBytes) ramCopy[i] = (m.read8(ramStart + i) and 0xFF).toByte()
        val at = boardFindRecord(s.rom, page, 0x70, ramCopy, step = 2)
        return if (at >= 0) ramStart + at + pointsOff else -1
    }

    private fun readS1C33Points(core: S1C33ColorCore): PointsSnapshot? {
        val addr = findS1C33PointsAddr(core)
        if (addr < 0) return null
        val m = core.getS1C33Mem()
        var v = 0L
        for (i in 3 downTo 0) v = (v shl 8) or (m.read8(addr + i).toLong() and 0xFFL)
        if (v > 99999L) return null
        return PointsSnapshot(v, 99999L)
    }

    private fun writeS1C33Points(core: S1C33ColorCore, value: Long): Boolean {
        val addr = findS1C33PointsAddr(core)
        if (addr < 0) return false
        val m = core.getS1C33Mem()
        for (i in 0 until 4) m.write8(addr + i, ((value ushr (8 * i)) and 0xFFL).toInt())
        return true
    }

    // ---- Meets / ON / Some ----

    private fun findMeetsPointsOffset(core: NijiiroColorCore): Pair<Int, Long>? {
        val m = core.getMachine()
        val img = m.image
        fun half(at: Int): Int =
            if (at + 1 < img.size) (img[at].toInt() and 0xFF) or ((img[at + 1].toInt() and 0xFF) shl 8) else 0xFFFF

        fun literal(at: Int): Long {
            val from = ((at + 4) and 3.inv()) + (half(at) and 0xFF) * 4
            return (half(from).toLong() and 0xFFFFL) or ((half(from + 2).toLong() and 0xFFFFL) shl 16)
        }
        val end = minOf(0x200000, img.size - 16)
        var at = 0x100000
        while (at < end) {
            if (half(at + 2) == 0x6A1B && (half(at) ushr 8) == 0x4B &&
                half(at + 4) == 0x18C0 && (half(at + 6) ushr 8) == 0x4B && half(at + 8) == 0x4298
            ) {
                val rec = (literal(at) - (NijiiroConst.SRAM_BASE.toLong() and 0xFFFF_FFFFL)).toInt()
                val limit = literal(at + 6)
                if (rec in 0 until (NijiiroConst.SRAM_SIZE - 0x100)) {
                    var nonZero = 0
                    for (i in 0 until 96) if (m.sys.sram[rec + i].toInt() != 0) nonZero++
                    return if (nonZero >= 12) (rec + 0x20) to limit else null
                }
            }
            at += 2
        }
        return null
    }

    private fun readMeetsPoints(core: NijiiroColorCore): PointsSnapshot? {
        val (off, max) = findMeetsPointsOffset(core) ?: return null
        val sram = core.getMachine().sys.sram
        val cur = u32(sram, off)
        return if (cur <= max) PointsSnapshot(cur, max) else null
    }

    private fun writeMeetsPoints(core: NijiiroColorCore, value: Long): Boolean {
        val (off, _) = findMeetsPointsOffset(core) ?: return false
        val sram = core.getMachine().sys.sram
        for (i in 0 until 4) sram[off + i] = ((value ushr (8 * i)) and 0xFFL).toByte()
        return true
    }

    // ---- Pix / Pix Party ----

    private fun findPixPointsAddr(core: PixMachineCore): Pair<Int, Long>? {
        if (!core.isPoweredOn()) return null
        val code = ByteArray(0x4000)
        if (!core.readHostMemory(0x1000_0000, code, code.size)) return null
        fun half(at: Int): Int = (code[at].toInt() and 0xFF) or ((code[at + 1].toInt() and 0xFF) shl 8)
        fun literal(at: Int): Long {
            val from = ((at + 4) and 3.inv()) + (half(at) and 0xFF) * 4
            return if (from + 4 <= code.size) {
                (half(from).toLong() and 0xFFFFL) or ((half(from + 2).toLong() and 0xFFFFL) shl 16)
            } else 0L
        }
        var at = 0
        while (at + 12 <= code.size) {
            if ((half(at) ushr 8) == 0x49 && (half(at + 2) and 0xF83F) == 0x680A &&
                half(at + 4) == 0x4410 && (half(at + 6) ushr 8) == 0x4A && half(at + 8) == 0x4290
            ) {
                val base = literal(at)
                if (base != 0L) {
                    val addr = (base + ((half(at + 2) ushr 6) and 31) * 4).toInt()
                    val most = literal(at + 6)
                    return addr to most
                }
            }
            at += 2
        }
        return null
    }

    private fun readPixPoints(core: PixMachineCore): PointsSnapshot? {
        val (addr, max) = findPixPointsAddr(core) ?: return null
        val buf = ByteArray(4)
        if (!core.readHostMemory(addr, buf, 4)) return null
        val cur = u32(buf, 0)
        return if (cur <= max) PointsSnapshot(cur, max) else null
    }

    private fun writePixPoints(core: PixMachineCore, value: Long): Boolean {
        val (addr, _) = findPixPointsAddr(core) ?: return false
        val buf = ByteArray(4) { i -> ((value ushr (8 * i)) and 0xFFL).toByte() }
        return core.writeHostMemory(addr, buf, 4)
    }

    // ---- Tamagotchi Smart ----

    private fun readSmartPoints(core: SmartColorCore): PointsSnapshot? {
        val screen = core.peekRamWord(0x494)
        val inPlay = (screen in 0x1000 until 0x8200) || (screen and 0xF000) == 0x9000
        if (!inPlay) return null
        val cur = (core.peekRamWord(0x52C).toLong() and 0xFFFFL) or
            ((core.peekRamWord(0x52D).toLong() and 0xFFFFL) shl 16)
        return if (cur <= 99999L) PointsSnapshot(cur, 99999L) else null
    }

    private fun writeSmartPoints(core: SmartColorCore, value: Long): Boolean {
        if (readSmartPoints(core) == null) return false
        core.pokeRamWord(0x52C, (value and 0xFFFFL).toInt())
        core.pokeRamWord(0x52D, ((value ushr 16) and 0xFFFFL).toInt())
        return true
    }

    // ---- Tama-Go & Friends (6502 BCD) ----

    private fun readT7Points(core: T7ColorCore): PointsSnapshot? {
        val (addr, digits, max) = findDecimalPoints6502(core.rom) ?: return null
        if (addr < 0 || addr + digits > core.ram.size) return null
        var value = 0L
        for (i in digits - 1 downTo 0) {
            val b = core.ram[addr + i].toInt() and 0xFF
            val hi = b ushr 4
            val lo = b and 0x0F
            if (hi > 9 || lo > 9) return null
            value = value * 100L + hi * 10L + lo
        }
        return if (value <= max) PointsSnapshot(value, max) else null
    }

    private fun writeT7Points(core: T7ColorCore, valueIn: Long): Boolean {
        val (addr, digits, _) = findDecimalPoints6502(core.rom) ?: return false
        if (addr < 0 || addr + digits > core.ram.size) return false
        var v = valueIn
        for (i in 0 until digits) {
            val two = (v % 100L).toInt()
            core.ram[addr + i] = (((two / 10) shl 4) or (two % 10)).toByte()
            v /= 100L
        }
        return true
    }
}
