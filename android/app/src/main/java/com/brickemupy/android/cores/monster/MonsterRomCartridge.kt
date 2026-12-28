package com.brickemupy.android.cores.monster

/**
 * Generic binary cartridge contract implemented by external loadable ROM modules.
 * The host application contains zero game logic or assets; everything is loaded at
 * runtime from the user-supplied external `.bin` ROM file.
 */
interface MonsterRomCartridge {
    val panelWidth: Int
    val panelHeight: Int
    val sampleRate: Int

    fun init(
        resourceBlob: ByteArray,
        savBytes: ByteArray?,
        nowMs: Long,
        hour: Int,
        minute: Int,
        second: Int
    )

    fun reset(nowMs: Long, hour: Int, minute: Int, second: Int)

    fun stepFrame(
        btnMask: Int,
        rtcMult: Int,
        nowMs: Long,
        hour: Int,
        minute: Int,
        second: Int,
        outPixels: IntArray
    ): ShortArray?

    fun exportStateBytes(): ByteArray?
    fun importStateBytes(stateBytes: ByteArray): Boolean
    fun exportSaveBytes(): ByteArray?
}
