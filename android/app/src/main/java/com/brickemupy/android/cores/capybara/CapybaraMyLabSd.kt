package com.brickemupy.android.cores.capybara

import java.io.File

/**
 * Pure Kotlin port of `capybara/src/emulator/my_lab_sd.rs`:
 * Builds a minimal read-only FAT32 SD card image in memory for Tamagotchi Paradise My Lab
 * bootloader & game block-device calls (`Ioctl`, `Ready`, `Read`, `Write`).
 */
class CapybaraMyLabSd private constructor(
    private val prefix: ByteArray,
    private val data: ByteArray
) {
    var readCount: Long = 0L
        private set

    fun sectorCount(): Int = PARTITION + SECTORS

    fun read(lba: Int, out: ByteArray, outOff: Int, outLen: Int): Boolean {
        if (outLen <= 0 || (outLen % SECTOR) != 0) return false
        val count = outLen / SECTOR
        if (lba < 0 || lba.toLong() + count.toLong() > sectorCount().toLong()) return false
        for (i in 0 until count) {
            val offset = (lba + i) * SECTOR
            val dst = outOff + i * SECTOR
            if (offset < prefix.size) {
                val avail = minOf(SECTOR, prefix.size - offset)
                System.arraycopy(prefix, offset, out, dst, avail)
                if (avail < SECTOR) out.fill(0, dst + avail, dst + SECTOR)
            } else {
                val dataOff = offset - prefix.size
                if (dataOff in 0 until data.size) {
                    val avail = minOf(SECTOR, data.size - dataOff)
                    System.arraycopy(data, dataOff, out, dst, avail)
                    if (avail < SECTOR) out.fill(0, dst + avail, dst + SECTOR)
                } else {
                    out.fill(0, dst, dst + SECTOR)
                }
            }
        }
        readCount += count.toLong()
        return true
    }

    companion object {
        private const val SECTOR = 512
        private const val CLUSTER_SECTORS = 8
        private const val CLUSTER = SECTOR * CLUSTER_SECTORS
        private const val PARTITION = 2048
        private const val RESERVED = 32
        private const val FAT_SECTORS = 512
        private const val DATA_START = PARTITION + RESERVED + 2 * FAT_SECTORS
        private const val SECTORS = 0x20000 // 64 MiB FAT32 volume
        private const val FAT_EOC = 0x0FFF_FFFF

        private fun wr16(buf: ByteArray, off: Int, v: Int) {
            buf[off] = (v and 0xFF).toByte()
            buf[off + 1] = ((v ushr 8) and 0xFF).toByte()
        }

        private fun wr32(buf: ByteArray, off: Int, v: Int) {
            buf[off] = (v and 0xFF).toByte()
            buf[off + 1] = ((v ushr 8) and 0xFF).toByte()
            buf[off + 2] = ((v ushr 16) and 0xFF).toByte()
            buf[off + 3] = ((v ushr 24) and 0xFF).toByte()
        }

        /** Creates a valid empty FAT32 virtual SD card (or populates from [dir] if present). */
        fun create(dir: File? = null): CapybaraMyLabSd {
            val fat = ArrayList<Int>(16)
            fat.add(0x0FFF_FFF8)
            fat.add(FAT_EOC)
            val dataClusters = ArrayList<ByteArray>()

            // Allocate cluster 2 as root directory
            val rootCluster = fat.size // 2
            fat.add(FAT_EOC)
            val rootBuf = ByteArray(CLUSTER)
            dataClusters.add(rootBuf)

            // Optional: expose regular files in dir (up to 64 8.3 entries)
            if (dir != null && dir.isDirectory) {
                val files = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }?.take(64).orEmpty()
                var entryOff = 0
                for (f in files) {
                    val bytes = runCatching { f.readBytes() }.getOrNull() ?: continue
                    if (entryOff + 32 > rootBuf.size) break
                    val startCluster = if (bytes.isEmpty()) 0 else fat.size
                    if (bytes.isNotEmpty()) {
                        val nClusters = (bytes.size + CLUSTER - 1) / CLUSTER
                        for (c in 0 until nClusters) {
                            val nextVal = if (c + 1 < nClusters) fat.size + 1 else FAT_EOC
                            fat.add(nextVal)
                            val chunk = ByteArray(CLUSTER)
                            val srcOff = c * CLUSTER
                            val len = minOf(CLUSTER, bytes.size - srcOff)
                            System.arraycopy(bytes, srcOff, chunk, 0, len)
                            dataClusters.add(chunk)
                        }
                    }
                    val shortName = format83(f.name)
                    System.arraycopy(shortName, 0, rootBuf, entryOff, 11)
                    rootBuf[entryOff + 11] = 0x20 // archive
                    wr16(rootBuf, entryOff + 20, (startCluster ushr 16) and 0xFFFF)
                    wr16(rootBuf, entryOff + 26, startCluster and 0xFFFF)
                    wr32(rootBuf, entryOff + 28, bytes.size)
                    entryOff += 32
                }
            }

            val prefix = ByteArray(DATA_START * SECTOR)
            // MBR partition table
            val p0 = 446
            prefix[p0 + 4] = 0x0C // FAT32 LBA
            wr32(prefix, p0 + 8, PARTITION)
            wr32(prefix, p0 + 12, SECTORS)
            wr16(prefix, 510, 0xAA55)

            // FAT32 BPB + backup BPB + FSInfo
            val boot = ByteArray(SECTOR)
            boot[0] = 0xEB.toByte(); boot[1] = 0x58; boot[2] = 0x90.toByte()
            "MSDOS5.0".toByteArray(Charsets.US_ASCII).copyInto(boot, 3)
            wr16(boot, 11, SECTOR)
            boot[13] = CLUSTER_SECTORS.toByte()
            wr16(boot, 14, RESERVED)
            boot[16] = 2
            boot[21] = 0xF8.toByte()
            wr16(boot, 24, 63)
            wr16(boot, 26, 255)
            wr32(boot, 28, PARTITION)
            wr32(boot, 32, SECTORS)
            wr32(boot, 36, FAT_SECTORS)
            wr32(boot, 44, rootCluster)
            wr16(boot, 48, 1)
            wr16(boot, 50, 6)
            boot[64] = 0x80.toByte()
            boot[66] = 0x29
            "CAPYBARA SDFAT32   ".toByteArray(Charsets.US_ASCII).copyInto(boot, 71)
            wr16(boot, 510, 0xAA55)

            val partOff = PARTITION * SECTOR
            for (bpbOff in intArrayOf(partOff, partOff + 6 * SECTOR)) {
                System.arraycopy(boot, 0, prefix, bpbOff, SECTOR)
                val infoOff = bpbOff + SECTOR
                wr32(prefix, infoOff, 0x4161_5252)
                wr32(prefix, infoOff + 484, 0x6141_7272)
                wr32(prefix, infoOff + 488, -1)
                wr32(prefix, infoOff + 492, -1)
                wr32(prefix, infoOff + 508, 0xAA55_0000.toInt())
            }
            for (copy in 0 until 2) {
                val base = (PARTITION + RESERVED + copy * FAT_SECTORS) * SECTOR
                for (idx in fat.indices) {
                    wr32(prefix, base + idx * 4, fat[idx])
                }
            }

            val data = ByteArray(dataClusters.size * CLUSTER)
            for (i in dataClusters.indices) {
                System.arraycopy(dataClusters[i], 0, data, i * CLUSTER, CLUSTER)
            }
            return CapybaraMyLabSd(prefix, data)
        }

        private fun format83(name: String): ByteArray {
            val out = ByteArray(11) { ' '.code.toByte() }
            val upper = name.uppercase()
            val dot = upper.lastIndexOf('.')
            val base = (if (dot > 0) upper.substring(0, dot) else upper).filter { it in 'A'..'Z' || it in '0'..'9' || it == '_' }
            val ext = (if (dot > 0) upper.substring(dot + 1) else "").filter { it in 'A'..'Z' || it in '0'..'9' }
            for (i in 0 until minOf(8, base.length)) out[i] = base[i].code.toByte()
            for (i in 0 until minOf(3, ext.length)) out[8 + i] = ext[i].code.toByte()
            return out
        }
    }
}
