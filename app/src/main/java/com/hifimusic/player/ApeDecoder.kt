/*
 * Monkey's Audio 解码（版本 3.99+，16 位）。由 FFmpeg libavcodec/apedec.c 移植。
 * Copyright (c) 2007 Benjamin Zores, based upon libdemac from Dave Chapman.
 * 本文件按 GNU LGPL 2.1 或更高版本授权。
 */
package com.hifimusic.player

import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

private val COUNTS = intArrayOf(0, 19578, 36160, 48417, 56323, 60899, 63265, 64435, 64971, 65232, 65351,
    65416, 65447, 65466, 65476, 65482, 65485, 65488, 65490, 65491, 65492, 65493)

private fun sign(x: Int) = if (x < 0) 1 else if (x > 0) -1 else 0

/** 把 APE 解码成 WAV 写入 out。reader 读源文件，length 为源文件大小。 */
fun decodeApe(reader: RandomReader, length: Long, out: OutputStream, progress: (Int) -> Unit) {
    fun read(at: Long, n: Int) = ByteArray(n).also { reader.read(at, it, n) }
    fun le(b: ByteArray) = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
    var base = 0L
    val id3 = read(0, 10)
    if (String(id3, 0, 3) == "ID3") base = 10L + (6..9).fold(0) { a, i -> (a shl 7) or (id3[i].toInt() and 127) }
    val d = le(read(base, 52))
    if (String(d.array(), 0, 4) != "MAC ") throw IOException("不是 APE 文件")
    if (d.getShort(4) < 3990) throw IOException("暂只支持 3.99 及以上版本的 APE")
    val descriptor = d.getInt(8); val headerSize = d.getInt(12); val seekSize = d.getInt(16)
    val h = le(read(base + descriptor, 24))
    val level = h.getShort(0).toInt() / 1000 - 1
    val perFrame = h.getInt(4); val finalBlocks = h.getInt(8); val frames = h.getInt(12)
    val channels = h.getShort(18).toInt(); val rate = h.getInt(20)
    if (h.getShort(16).toInt() != 16 || channels !in 1..2 || level !in 0..4) throw IOException("暂只支持 16 位单/双声道 APE")
    val seek = le(read(base + descriptor + headerSize, seekSize))
    val positions = LongArray(frames) { (seek.getInt(it * 4).toLong() and 0xffffffffL) + base }

    val data = (((frames - 1L) * perFrame + finalBlocks) * channels * 2)
    if (data > 0xfffffff0L) throw IOException("文件过大")
    val wav = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
    wav.put("RIFF".toByteArray()).putInt((data + 36).toInt()).put("WAVEfmt ".toByteArray()).putInt(16)
        .putShort(1).putShort(channels.toShort()).putInt(rate).putInt(rate * channels * 2)
        .putShort((channels * 2).toShort()).putShort(16).put("data".toByteArray()).putInt(data.toInt())
    out.write(wav.array())

    for (f in 0 until frames) {
        val skip = ((positions[f] - positions[0]) and 3).toInt()
        val start = positions[f] - skip
        val end = if (f + 1 < frames) positions[f + 1] + 4 else length
        val size = (minOf(end, length) - start).toInt()
        val words = ByteArray((size + 3) and 3.inv())
        reader.read(start, words, size)
        for (i in words.indices step 4) {
            var t = words[i]; words[i] = words[i + 3]; words[i + 3] = t
            t = words[i + 1]; words[i + 1] = words[i + 2]; words[i + 2] = t
        }
        out.write(ApeFrame(words, skip, level, channels).decode(if (f + 1 < frames) perFrame else finalBlocks))
        progress((f + 1) * 100 / frames)
    }
}

private class Rice { var k = 10; var sum = 16384 }

private class Filter(val order: Int, val bits: Int) {
    private val coeffs = IntArray(order)
    private val h = IntArray(order * 2 + 512)
    private var delay = order * 2
    private var adapt = order
    private var avg = 0
    fun apply(data: IntArray) {
        for (n in data.indices) {
            val s = sign(data[n])
            var res = 0
            for (i in 0 until order) {
                res += coeffs[i] * h[delay - order + i]
                coeffs[i] = (coeffs[i] + s * h[adapt - order + i]).toShort().toInt()
            }
            res = ((res.toLong() + (1L shl (bits - 1))) shr bits).toInt() + data[n]
            data[n] = res
            h[delay++] = res.coerceIn(-32768, 32767)
            val abs = Math.abs(res)
            h[adapt] = if (abs == 0) 0 else
                sign(res) * (8 shl ((if (abs > avg * 3L) 1 else 0) + (if (abs > avg + avg / 3) 1 else 0)))
            avg += (abs - avg) / 16
            h[adapt - 1] = h[adapt - 1] shr 1
            h[adapt - 2] = h[adapt - 2] shr 1
            h[adapt - 8] = h[adapt - 8] shr 1
            adapt++
            if (delay == 512 + order * 2) {
                System.arraycopy(h, delay - order * 2, h, 0, order * 2)
                delay = order * 2; adapt = order
            }
        }
    }
}

private class ApeFrame(private val src: ByteArray, private var at: Int, private val level: Int, private val channels: Int) {
    private var low = 0L
    private var range = 0L
    private var help = 0L
    private var buffer = 0L

    private fun byte() = if (at < src.size) src[at++].toInt() and 255 else 0
    private fun word() = (byte() shl 24) or (byte() shl 16) or (byte() shl 8) or byte()

    private fun culfreq(total: Long): Int {
        while (range <= (1L shl 23)) {
            buffer = ((buffer shl 8) + byte()) and 0xffffffffL
            low = ((low shl 8) or ((buffer shr 1) and 255)) and 0xffffffffL
            range = (range shl 8) and 0xffffffffL
        }
        help = range / total
        if (help == 0L) throw IOException("APE 数据损坏")
        return (low / help).toInt()
    }

    private fun update(freq: Int, before: Int) { low = (low - help * before) and 0xffffffffL; range = help * freq }
    private fun rawBits(n: Int): Int { val v = culfreq(1L shl n); update(1, v); return v }

    private fun value(r: Rice): Int {
        val pivot = maxOf(r.sum ushr 5, 1)
        val cf = culfreq(65536)
        var overflow: Int
        if (cf > 65492) { overflow = cf - 65535 + 63; update(1, cf) } else {
            overflow = 0
            while (COUNTS[overflow + 1] <= cf) overflow++
            update(COUNTS[overflow + 1] - COUNTS[overflow], COUNTS[overflow])
        }
        if (overflow == 63) overflow = (rawBits(16) shl 16) or rawBits(16)
        val base: Int
        if (pivot < 0x10000) { base = culfreq(pivot.toLong()); update(1, base) } else {
            var hiPart = pivot
            var bits = 0
            while (hiPart and 0xFFFF.inv() != 0) { hiPart = hiPart shr 1; bits++ }
            val top = culfreq(hiPart + 1L); update(1, top)
            val bottom = culfreq(1L shl bits); update(1, bottom)
            base = (top shl bits) + bottom
        }
        val x = base + overflow * pivot
        val lim = if (r.k != 0) 1 shl (r.k + 4) else 0
        r.sum += ((x + 1) ushr 1) - ((r.sum + 16) ushr 5)
        if (r.sum < lim) r.k-- else if (r.k < 24 && r.sum >= (1 shl (r.k + 5))) r.k++
        return ((x ushr 1) xor ((x and 1) - 1)) + 1
    }

    fun decode(count: Int): ByteArray {
        var crc = word()
        var flags = 0
        if (crc < 0) flags = word()
        at++
        buffer = byte().toLong(); low = buffer shr 1; range = 128
        val pcm = ByteArray(count * channels * 2)
        val mono = channels == 1 || flags and 4 != 0
        if (if (mono) flags and 3 != 0 else flags and 3 == 3) return pcm
        val a = IntArray(count); val b = IntArray(if (mono) 0 else count)
        val ry = Rice(); val rx = Rice()
        for (i in 0 until count) { a[i] = value(ry); if (!mono) b[i] = value(rx) }
        val sets = arrayOf(intArrayOf(), intArrayOf(16, 11), intArrayOf(64, 11), intArrayOf(32, 10, 256, 13),
            intArrayOf(16, 11, 256, 13, 1280, 15))[level]
        for (i in sets.indices step 2) {
            Filter(sets[i], sets[i + 1]).apply(a)
            if (!mono) Filter(sets[i], sets[i + 1]).apply(b)
        }
        predict(a, b, mono)
        var o = 0
        for (i in 0 until count) {
            var l = a[i]
            var r = a[i]
            if (!mono) { l = b[i] - a[i] / 2; r = l + a[i] }
            pcm[o++] = l.toByte(); pcm[o++] = (l shr 8).toByte()
            if (channels == 2) { pcm[o++] = r.toByte(); pcm[o++] = (r shr 8).toByte() }
        }
        return pcm
    }

    private fun predict(a: IntArray, b: IntArray, mono: Boolean) {
        val h = LongArray(562)
        var p = 0
        val ca = Array(2) { longArrayOf(360, 317, -109, 98) }
        val cb = Array(2) { LongArray(5) }
        val last = LongArray(2); val fa = LongArray(2); val fb = LongArray(2)
        fun s(x: Long) = if (x < 0) 1L else if (x > 0) -1L else 0L
        fun one(decoded: Int, ch: Int, delayA: Int, delayB: Int, adaptA: Int, adaptB: Int): Int {
            h[p + delayA] = last[ch]
            h[p + adaptA] = s(h[p + delayA])
            h[p + delayA - 1] = h[p + delayA] - h[p + delayA - 1]
            h[p + adaptA - 1] = s(h[p + delayA - 1])
            var predA = 0L
            for (i in 0..3) predA += h[p + delayA - i] * ca[ch][i]
            var predB = 0L
            if (!mono) {
                h[p + delayB] = fa[ch xor 1] - ((fb[ch] * 31) shr 5)
                h[p + adaptB] = s(h[p + delayB])
                h[p + delayB - 1] = h[p + delayB] - h[p + delayB - 1]
                h[p + adaptB - 1] = s(h[p + delayB - 1])
                fb[ch] = fa[ch xor 1]
                for (i in 0..4) predB += h[p + delayB - i] * cb[ch][i]
                last[ch] = (decoded + ((predA.toInt() + (predB.toInt() shr 1)) shr 10)).toLong()
            } else last[ch] = (decoded + (predA shr 10).toInt()).toLong()
            fa[ch] = last[ch] + ((fa[ch] * 31) shr 5)
            val sg = sign(decoded)
            for (i in 0..3) ca[ch][i] += h[p + adaptA - i] * sg
            if (!mono) for (i in 0..4) cb[ch][i] += h[p + adaptB - i] * sg
            return fa[ch].toInt()
        }
        for (i in a.indices) {
            a[i] = one(a[i], 0, 50, 42, 18, 10)
            if (!mono) b[i] = one(b[i], 1, 34, 26, 14, 5)
            if (++p == 512) { System.arraycopy(h, p, h, 0, 50); p = 0 }
        }
    }
}
