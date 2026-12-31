package com.hifimusic.player

object DtsNative {
    init { System.loadLibrary("dts") }
    external fun dtsToWav(fd: Int, path: String): Int
}

/** DTS 同步字（16/14 位，大小端）。出现两次以上才认定，避免把普通 PCM 误判。 */
fun looksLikeDts(data: ByteArray, length: Int): Boolean {
    val syncs = listOf(0x7FFE8001.toInt(), 0xFE7F0180.toInt(), 0x1FFFE800, 0xFF1F00E8.toInt())
    // 真正的 DTS 帧间距固定：要求同一种同步字连续 4 次等距出现
    val last = IntArray(syncs.size)
    val spacing = IntArray(syncs.size)
    val run = IntArray(syncs.size)
    var window = 0
    for (i in 0 until length) {
        window = (window shl 8) or (data[i].toInt() and 255)
        val at = syncs.indexOf(window)
        if (i < 3 || at < 0) continue
        val gap = i - last[at]
        run[at] = if (gap == spacing[at] && gap in 512..16384) run[at] + 1 else 0
        spacing[at] = gap
        last[at] = i
        if (run[at] >= 2) return true
    }
    return false
}
