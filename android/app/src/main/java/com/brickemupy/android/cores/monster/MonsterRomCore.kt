package com.brickemupy.android.cores.monster

import com.brickemupy.android.cores.KotlinColorCore
import dalvik.system.InMemoryDexClassLoader
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.Calendar
import java.util.zip.CRC32

/**
 * Generic external `.bin` ROM runtime loader for `MSTR` single-file binary cartridges.
 *
 * Binary ROM container layout (big-endian):
 *  - [0..3]   Magic `"MSTR"` (0x4D535452)
 *  - [4..7]   Format version (1)
 *  - [8..11]  Entry class UTF-8 byte length `nameLen`, followed by `nameLen` bytes
 *  - [...]    DEX code byte length `dexLen`, followed by `dexLen` bytes (`classes.dex`)
 *  - [...]    Resource blob length `resLen`, followed by `resLen` bytes
 *  - [last 4] CRC32 checksum of all bytes preceding the checksum
 *
 * Zero game code or game assets are compiled into the application APK.
 */
class MonsterRomCore private constructor(
    private val cartridge: MonsterRomCartridge,
    private val savPath: String?
) : KotlinColorCore {

    companion object {
        private const val MAGIC_MSTR = 0x4D535452 // "MSTR"
        private const val FORMAT_VERSION = 1

        fun isMonsterRomFile(file: File): Boolean {
            if (!file.isFile || file.length() < 32L) return false
            return try {
                file.inputStream().use { inp ->
                    val hdr = ByteArray(8)
                    if (inp.read(hdr) != 8) return false
                    val magic = ((hdr[0].toInt() and 0xFF) shl 24) or
                        ((hdr[1].toInt() and 0xFF) shl 16) or
                        ((hdr[2].toInt() and 0xFF) shl 8) or
                        (hdr[3].toInt() and 0xFF)
                    val ver = ((hdr[4].toInt() and 0xFF) shl 24) or
                        ((hdr[5].toInt() and 0xFF) shl 16) or
                        ((hdr[6].toInt() and 0xFF) shl 8) or
                        (hdr[7].toInt() and 0xFF)
                    magic == MAGIC_MSTR && ver == FORMAT_VERSION
                }
            } catch (_: Exception) {
                false
            }
        }

        fun create(romPath: String, savPath: String?): MonsterRomCore? {
            val file = File(romPath)
            if (!file.isFile || !file.canRead()) return null
            val raw = try {
                file.readBytes()
            } catch (_: Exception) {
                return null
            }
            if (raw.size < 32) return null

            return try {
                val inp = DataInputStream(ByteArrayInputStream(raw))
                val magic = inp.readInt()
                val version = inp.readInt()
                if (magic != MAGIC_MSTR || version != FORMAT_VERSION) return null

                // Verify trailing CRC32
                val payloadLen = raw.size - 4
                val expectedCrc = ((raw[payloadLen].toLong() and 0xFFL) shl 24) or
                    ((raw[payloadLen + 1].toLong() and 0xFFL) shl 16) or
                    ((raw[payloadLen + 2].toLong() and 0xFFL) shl 8) or
                    (raw[payloadLen + 3].toLong() and 0xFFL)
                val crc = CRC32()
                crc.update(raw, 0, payloadLen)
                if (crc.value != expectedCrc) return null

                val nameLen = inp.readInt()
                if (nameLen <= 0 || nameLen > 256) return null
                val nameBytes = ByteArray(nameLen)
                inp.readFully(nameBytes)
                val entryClassName = String(nameBytes, Charsets.UTF_8)

                val dexLen = inp.readInt()
                if (dexLen <= 0 || dexLen > raw.size) return null
                val dexBytes = ByteArray(dexLen)
                inp.readFully(dexBytes)

                val resLen = inp.readInt()
                if (resLen < 0 || resLen > raw.size) return null
                val resBytes = ByteArray(resLen)
                if (resLen > 0) inp.readFully(resBytes)

                val loader = InMemoryDexClassLoader(
                    ByteBuffer.wrap(dexBytes),
                    MonsterRomCartridge::class.java.classLoader
                )
                val clazz = loader.loadClass(entryClassName)
                val instance = clazz.getDeclaredConstructor().newInstance() as? MonsterRomCartridge
                    ?: return null

                val savBytes = savPath?.let { p ->
                    val sf = File(p)
                    if (sf.isFile && sf.canRead()) runCatching { sf.readBytes() }.getOrNull() else null
                }

                val cal = Calendar.getInstance()
                instance.init(
                    resourceBlob = resBytes,
                    savBytes = savBytes,
                    nowMs = cal.timeInMillis,
                    hour = cal.get(Calendar.HOUR_OF_DAY),
                    minute = cal.get(Calendar.MINUTE),
                    second = cal.get(Calendar.SECOND)
                )

                MonsterRomCore(instance, savPath)
            } catch (_: Throwable) {
                null
            }
        }
    }

    override val panelWidth: Int get() = cartridge.panelWidth
    override val panelHeight: Int get() = cartridge.panelHeight
    override val coreTag: String = "monster_rom"

    private var clockOffsetMs: Long = 0L
    private var lastPcm: ShortArray? = null
    private var lastSaveHash: Int = 0

    // Cached reflective accessors to guard early button presses on existing TamagotchiMonster.bin ROMs
    // during egg hatching / non-interactive attention cutscenes (prevents interrupting audio or disrupting init).
    private val fLoopMode = runCatching {
        cartridge.javaClass.getDeclaredField("loopMode").apply { isAccessible = true }
    }.getOrNull()
    private val fFgFlags = runCatching {
        cartridge.javaClass.getDeclaredField("fgFlags").apply { isAccessible = true }
    }.getOrNull()
    private val fValues = runCatching {
        cartridge.javaClass.getDeclaredField("values").apply { isAccessible = true }
    }.getOrNull()
    private var bootGuardFrames: Int = 0

    private fun shouldAcceptButtonInput(): Boolean {
        val valuesArr = runCatching { fValues?.get(cartridge) as? IntArray }.getOrNull()
        val loopMode = runCatching { fLoopMode?.getInt(cartridge) }.getOrNull()
        val fgFlags = runCatching { fFgFlags?.getInt(cartridge) }.getOrNull() ?: 0
        if (valuesArr != null && valuesArr.size > 35) {
            // values[34] == 0 while egg is unhatched / birth script has not completed.
            if (valuesArr[34] == 0 && valuesArr[35] == 0) {
                return false
            }
            // During non-interactive VM cutscenes (loopMode == 4 and no interactive foreground prompt bits 0x0B),
            // suppress stray presses so hatching/attention MIDI tracks and state init complete cleanly.
            if (loopMode == 4 && (fgFlags and 0x0B) == 0) {
                return false
            }
        }
        return bootGuardFrames <= 0
    }

    override fun reset() {
        bootGuardFrames = 30
        val nowMs = System.currentTimeMillis() + clockOffsetMs
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        cartridge.reset(
            nowMs = nowMs,
            hour = cal.get(Calendar.HOUR_OF_DAY),
            minute = cal.get(Calendar.MINUTE),
            second = cal.get(Calendar.SECOND)
        )
    }

    override fun stepFrame(
        btnMask: Int,
        rtcMult: Int,
        stayAwake: Boolean,
        wallRelSec: Double,
        outPixels: IntArray
    ): ByteArray {
        if (bootGuardFrames > 0) bootGuardFrames--
        val effectiveBtnMask = if (shouldAcceptButtonInput()) btnMask else 0
        val nowMs = System.currentTimeMillis() + clockOffsetMs
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        lastPcm = cartridge.stepFrame(
            btnMask = effectiveBtnMask,
            rtcMult = rtcMult,
            nowMs = nowMs,
            hour = cal.get(Calendar.HOUR_OF_DAY),
            minute = cal.get(Calendar.MINUTE),
            second = cal.get(Calendar.SECOND),
            outPixels = outPixels
        )
        return ByteArray(0)
    }

    override fun drainPcmSamples(): Pair<ShortArray, Int>? {
        val pcm = lastPcm ?: return null
        lastPcm = null
        return Pair(pcm, cartridge.sampleRate)
    }

    override fun syncClock(year: Int, month: Int, day: Int, dow: Int, hour24: Int, minute: Int, second: Int) {
        val cal = Calendar.getInstance().apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, (month - 1).coerceIn(0, 11))
            set(Calendar.DAY_OF_MONTH, day.coerceIn(1, 31))
            set(Calendar.HOUR_OF_DAY, hour24.coerceIn(0, 23))
            set(Calendar.MINUTE, minute.coerceIn(0, 59))
            set(Calendar.SECOND, second.coerceIn(0, 59))
        }
        clockOffsetMs = cal.timeInMillis - System.currentTimeMillis()
    }

    override fun exportStateBytes(): ByteArray? = cartridge.exportStateBytes()

    override fun importStateBytes(stateBytes: ByteArray): Boolean = cartridge.importStateBytes(stateBytes)

    override fun flushSave(savPath: String?): Boolean {
        val target = savPath ?: this.savPath ?: return false
        val data = cartridge.exportSaveBytes() ?: return false
        val h = data.contentHashCode()
        if (h == lastSaveHash && File(target).isFile) return true
        return try {
            val f = File(target)
            f.parentFile?.mkdirs()
            val tmp = File("$target.tmp")
            tmp.writeBytes(data)
            if (!tmp.renameTo(f)) {
                f.writeBytes(data)
                tmp.delete()
            }
            lastSaveHash = h
            true
        } catch (_: Exception) {
            false
        }
    }
}
