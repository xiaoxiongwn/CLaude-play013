package com.hifimusic.player

object DtsNative {
    init { System.loadLibrary("dts") }
    external fun dtsToWav(fd: Int, path: String): Int
}

/** DTS 同步字（16/14 位，大小端）。出现两次以上才认定，避免把普通 PCM 误判。 */
fun looksLikeDts(data: ByteArray, length: Int): Boolean {
    val syncs = listOf(0x7FFE8001.toInt(), 0xFE7F0180.toInt(), 0x1FFFE800, 0xFF1F00E8.toInt())
    val hits = IntArray(syncs.size)
    var window = 0
    for (i in 0 until length) {
        window = (window shl 8) or (data[i].toInt() and 255)
        val at = syncs.indexOf(window)
        if (i >= 3 && at >= 0 && ++hits[at] >= 3) return true
    }
    return false
}
