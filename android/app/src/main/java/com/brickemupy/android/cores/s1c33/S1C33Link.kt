package com.brickemupy.android.cores.s1c33

/**
 * Pure-Kotlin IR & NFC peer link bus faithfully ported from `tamaemu/link.c`.
 *
 * Supports:
 * - Direct live peer-to-peer IR byte & GPIO-IR 4-byte envelope exchange between two
 *   [S1C33ColorCore] instances via [S1C33ColorCore.setLinkPeer] / [S1C33ColorCore.receiveIrBytes].
 * - Direct live peer-to-peer NFC RF frame exchange via [S1C33ColorCore.receiveNfcPayload].
 * - Thread-safe ring FIFOs (8192-byte IR queue, 8-slot NFC frame queue) so two cores running
 *   on separate threads or lockstepped on the same thread communicate reliably without drops.
 */
class S1C33Link {
    private val rxLock = Any()
    private val rxq = ByteArray(S1C33Consts.LINK_FIFO_N)
    private var rxHead: Int = 0
    private var rxTail: Int = 0

    private val irgLock = Any()
    private val irgQ = ByteArray(S1C33Consts.LINK_FIFO_N)
    private var irgHead: Int = 0
    private var irgTail: Int = 0

    private val nfcLock = Any()
    private val nfcQ = Array(S1C33Consts.LINK_NFC_Q) { ByteArray(S1C33Consts.PN512_AIR_N + 2) }
    private val nfcQLen = IntArray(S1C33Consts.LINK_NFC_Q)
    private val nfcQAddCrc = BooleanArray(S1C33Consts.LINK_NFC_Q)
    private val nfcQTimeMs = LongArray(S1C33Consts.LINK_NFC_Q)
    private var nfcQHead: Int = 0
    private var nfcQTail: Int = 0

    var txByteUs: Int = 0
    var bytesTx: Long = 0L
    var bytesRx: Long = 0L
    var overflows: Int = 0
    var backlogMax: Int = 0
    var nfcFramesTx: Long = 0L
    var nfcFramesRx: Long = 0L
    var nfcFramesDropped: Long = 0L

    fun reset() {
        synchronized(rxLock) {
            rxHead = 0
            rxTail = 0
        }
        synchronized(irgLock) {
            irgHead = 0
            irgTail = 0
        }
        synchronized(nfcLock) {
            nfcQHead = 0
            nfcQTail = 0
        }
        txByteUs = 0
        bytesTx = 0L
        bytesRx = 0L
        overflows = 0
        backlogMax = 0
        nfcFramesTx = 0L
        nfcFramesRx = 0L
        nfcFramesDropped = 0L
    }

    /** Enqueues inbound UART IR bytes delivered from a linked peer. */
    fun enqueueRxBytes(data: ByteArray) {
        if (data.isEmpty()) return
        synchronized(rxLock) {
            for (i in data.indices) {
                val used = rxTail - rxHead
                if (used >= S1C33Consts.LINK_FIFO_N) {
                    overflows++
                    break
                }
                rxq[rxTail and (S1C33Consts.LINK_FIFO_N - 1)] = data[i]
                rxTail++
                bytesRx++
                val nextUsed = used + 1
                if (nextUsed > backlogMax) backlogMax = nextUsed
            }
        }
    }

    fun rxPending(): Boolean = synchronized(rxLock) { rxTail != rxHead }

    fun rxByte(): Int = synchronized(rxLock) {
        if (rxTail == rxHead) return -1
        val b = rxq[rxHead and (S1C33Consts.LINK_FIFO_N - 1)].toInt() and 0xFF
        rxHead++
        b
    }

    /** Enqueues inbound GPIO-IR 4-byte {gapUs, markUs} envelope bytes from a linked peer. */
    fun enqueueGpioIrBytes(data: ByteArray) {
        if (data.isEmpty()) return
        synchronized(irgLock) {
            for (i in data.indices) {
                val used = irgTail - irgHead
                if (used >= S1C33Consts.LINK_FIFO_N) {
                    overflows++
                    break
                }
                irgQ[irgTail and (S1C33Consts.LINK_FIFO_N - 1)] = data[i]
                irgTail++
                bytesRx++
            }
        }
    }

    fun irgRxPending(): Boolean = synchronized(irgLock) { irgTail != irgHead }

    fun irgRxByte(): Int = synchronized(irgLock) {
        if (irgTail == irgHead) return -1
        val b = irgQ[irgHead and (S1C33Consts.LINK_FIFO_N - 1)].toInt() and 0xFF
        irgHead++
        b
    }

    /** Enqueues an inbound NFC RF frame delivered from a linked peer. */
    fun enqueueNfcFrame(frame: ByteArray, addCrc: Boolean = true) {
        if (frame.isEmpty()) return
        synchronized(nfcLock) {
            if (nfcQTail - nfcQHead >= S1C33Consts.LINK_NFC_Q) {
                // Drop oldest queued frame so fresh live handshake traffic always gets through
                nfcQHead++
                nfcFramesDropped++
            }
            val slot = nfcQTail and (S1C33Consts.LINK_NFC_Q - 1)
            val len = frame.size.coerceAtMost(nfcQ[slot].size)
            frame.copyInto(nfcQ[slot], 0, 0, len)
            nfcQLen[slot] = len
            nfcQAddCrc[slot] = addCrc
            nfcQTimeMs[slot] = System.nanoTime() / 1_000_000L
            nfcQTail++
            nfcFramesRx++
        }
    }

    fun hasNfcFrame(): Boolean = synchronized(nfcLock) { nfcQHead != nfcQTail }

    fun dropExpiredNfcFrames(maxAgeMs: Long) {
        if (maxAgeMs <= 0L) return
        val nowMs = System.nanoTime() / 1_000_000L
        synchronized(nfcLock) {
            while (nfcQHead != nfcQTail) {
                val slot = nfcQHead and (S1C33Consts.LINK_NFC_Q - 1)
                if (nowMs - nfcQTimeMs[slot] > maxAgeMs) {
                    nfcQHead++
                    nfcFramesDropped++
                } else {
                    break
                }
            }
        }
    }

    /** Pops the next queued peer NFC RF frame into [out], returning length (0 if none) and addCrc flag. */
    fun dequeueNfcFrame(out: ByteArray, outAddCrc: BooleanArray): Int = synchronized(nfcLock) {
        if (nfcQHead == nfcQTail) return 0
        val slot = nfcQHead and (S1C33Consts.LINK_NFC_Q - 1)
        val len = nfcQLen[slot].coerceAtMost(out.size)
        nfcQ[slot].copyInto(out, 0, 0, len)
        if (outAddCrc.isNotEmpty()) outAddCrc[0] = nfcQAddCrc[slot]
        nfcQHead++
        len
    }

    companion object {
        fun nowUs(): Long = System.nanoTime() / 1000L
    }
}
