package com.hifimusic.player

/** DSD（DSF 位序：低位在前）低通降采样为 88.2kHz PCM。每声道一个实例。 */
class Decimator(private val step: Int) {          // step = 每个 PCM 样本对应的 DSD 字节数
    private val history = IntArray(64)
    private var at = 0
    private var count = 0
    private val bytes = 16 * step                 // 滤波器长度随采样率增加
    private val table = Array(bytes) { FloatArray(256) }

    init {
        val n = bytes * 8
        val fc = 30000.0 / (step * 8 * 88200.0)
        val h = DoubleArray(n) {
            val x = it - (n - 1) / 2.0
            val w = 0.42 - 0.5 * Math.cos(2 * Math.PI * it / (n - 1)) + 0.08 * Math.cos(4 * Math.PI * it / (n - 1))
            Math.sin(2 * Math.PI * fc * x) / (Math.PI * x) * w
        }
        val gain = 1.0 / h.sum()
        for (t in 0 until bytes) for (v in 0..255)
            table[t][v] = (0..7).sumOf { h[t * 8 + it] * (if (v shr it and 1 == 1) gain else -gain) }.toFloat()
    }

    /** 输入一个字节；凑够 step 个字节时返回样本，否则返回 NaN。 */
    fun push(b: Int): Float {
        history[at] = b; at = (at + 1) and 63
        if (++count < step) return Float.NaN
        count = 0
        var sum = 0f
        for (t in 0 until bytes) sum += table[t][history[(at - bytes + t) and 63]]
        return sum.coerceIn(-1f, 1f)
    }
}
