package com.hifimusic.player

import android.media.*
import java.io.IOException
import java.io.OutputStream

/** 播放 DSF 格式的数据块（左 4096 字节 + 右 4096 字节）。 */
class DsdPlayer(
    private val groups: Long, private val rate: Int,
    private val feed: (Long, OutputStream) -> Unit,
    private val onEnd: () -> Unit, private val onError: (String) -> Unit
) {
    @Volatile private var session = 0
    @Volatile var isPlaying = true; private set
    @Volatile private var track: AudioTrack? = null
    @Volatile private var startMs = 0L
    val durationMs = groups * 4096 * 8 * 1000 / rate
    val positionMs: Long get() = startMs + try { (track?.playbackHeadPosition ?: 0) * 1000L / 88200 } catch (_: IllegalStateException) { 0L }

    init { seekTo(0) }

    fun pause() { isPlaying = false; try { track?.pause() } catch (_: IllegalStateException) { } }
    fun start() { isPlaying = true; try { track?.play() } catch (_: IllegalStateException) { } }
    fun release() { session++; isPlaying = false; try { track?.pause(); track?.flush() } catch (_: IllegalStateException) { } }

    fun seekTo(ms: Long) {
        release(); isPlaying = true
        val mine = ++session
        val group = (ms.coerceIn(0, durationMs) * rate / 8000 / 4096).coerceAtMost(groups - 1)
        startMs = group * 4096 * 8 * 1000 / rate
        track = null
        Thread { run(mine, group) }.start()
    }

    private fun run(mine: Int, group: Long) {
        var out: AudioTrack? = null
        try {
            val format = AudioFormat.Builder().setSampleRate(88200)
                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
            val min = AudioTrack.getMinBufferSize(88200, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
            val t = AudioTrack.Builder().setAudioFormat(format).setBufferSizeInBytes(maxOf(min * 4, 705600)).build()
            out = t
            if (mine != session) return
            track = t; t.play()
            val left = Decimator(rate / 705600); val right = Decimator(rate / 705600)
            val pcm = FloatArray(2048)
            var written = 0L
            fun send(n: Int) {
                var at = 0
                while (at < n) {
                    if (mine != session) throw IOException("cancelled")
                    val k = t.write(pcm, at, n - at, AudioTrack.WRITE_NON_BLOCKING)
                    if (k < 0) throw IOException("音频输出错误 $k")
                    at += k; written += k / 2
                    if (k == 0) Thread.sleep(10)
                }
            }
            val block = ByteArray(8192)
            var filled = 0
            feed(group, object : OutputStream() {
                override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
                override fun write(b: ByteArray, off: Int, len: Int) {
                    var from = off
                    while (from < off + len) {
                        val c = minOf(8192 - filled, off + len - from)
                        System.arraycopy(b, from, block, filled, c); filled += c; from += c
                        if (filled < 8192) continue
                        filled = 0
                        var n = 0
                        for (i in 0 until 4096) {
                            val l = left.push(block[i].toInt() and 255)
                            val r = right.push(block[4096 + i].toInt() and 255)
                            if (!l.isNaN()) { pcm[n++] = l; pcm[n++] = r }
                            if (n == pcm.size) { send(n); n = 0 }
                        }
                        send(n)
                    }
                }
            })
            while (mine == session && t.playbackHeadPosition < written - 1000) Thread.sleep(100)
            if (mine == session) onEnd()
        } catch (e: Exception) {
            if (mine == session) onError(e.message ?: e.javaClass.simpleName)
        } finally { out?.release() }
    }
}
