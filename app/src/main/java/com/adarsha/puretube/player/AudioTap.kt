package com.adarsha.puretube.player

import androidx.media3.common.C
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import kotlinx.coroutines.flow.MutableStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Listens to the decoded audio on its way to the speaker (no microphone permission needed)
 * and turns it into [BANDS] frequency levels (0..1) for the visualiser.
 */
object AudioTap : TeeAudioProcessor.AudioBufferSink {
    const val BANDS = 40
    private const val N = 1024
    val levels = MutableStateFlow(FloatArray(BANDS))
    @Volatile var enabled = false

    private var channels = 2
    private var encoding = C.ENCODING_PCM_16BIT
    private var sampleRate = 44100
    private val buf = FloatArray(N)
    private var filled = 0
    private val re = DoubleArray(N); private val im = DoubleArray(N)
    private val window = DoubleArray(N) { 0.5 - 0.5 * cos(2 * Math.PI * it / (N - 1)) }
    private val smooth = FloatArray(BANDS)
    private var lastEmit = 0L

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        sampleRate = sampleRateHz; channels = channelCount.coerceAtLeast(1); this.encoding = encoding; filled = 0
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        if (!enabled) return
        val b = buffer.duplicate().order(ByteOrder.nativeOrder())
        val bytesPer = if (encoding == C.ENCODING_PCM_FLOAT) 4 else 2
        if (encoding != C.ENCODING_PCM_16BIT && encoding != C.ENCODING_PCM_FLOAT) return
        val frames = b.remaining() / (bytesPer * channels)
        for (f in 0 until frames) {
            var sum = 0f
            for (c in 0 until channels) sum += if (bytesPer == 4) b.float else b.short / 32768f
            buf[filled++] = sum / channels
            if (filled == N) { analyse(); filled = 0 }
        }
    }

    private fun analyse() {
        val now = System.nanoTime()
        if (now - lastEmit < 28_000_000L) return     // ~35 updates a second is plenty
        lastEmit = now
        for (i in 0 until N) { re[i] = buf[i] * window[i]; im[i] = 0.0 }
        fft(re, im)
        val out = FloatArray(BANDS)
        val nyq = sampleRate / 2.0
        for (band in 0 until BANDS) {
            // log-spaced bands from 40 Hz to ~16 kHz, like a real spectrum analyser
            val lo = 40.0 * Math.pow(400.0, band.toDouble() / BANDS)
            val hi = 40.0 * Math.pow(400.0, (band + 1).toDouble() / BANDS)
            val a = (lo / nyq * N / 2).toInt().coerceIn(1, N / 2 - 1)
            val z = (hi / nyq * N / 2).toInt().coerceIn(a + 1, N / 2)
            var m = 0.0
            for (k in a until z) m = maxOf(m, sqrt(re[k] * re[k] + im[k] * im[k]))
            val db = (20 * ln(m + 1e-9) / ln(10.0))           // roughly -60..+30
            val v = ((db + 10) / 45).toFloat().coerceIn(0f, 1f)
            smooth[band] = if (v > smooth[band]) v else smooth[band] * 0.82f + v * 0.18f   // fast attack, slow fall
            out[band] = smooth[band]
        }
        levels.value = out
    }

    private fun fft(x: DoubleArray, y: DoubleArray) {
        val n = x.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { val t = x[i]; x[i] = x[j]; x[j] = t; val u = y[i]; y[i] = y[j]; y[j] = u }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * Math.PI / len
            val wr = cos(ang); val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0; var ci = 0.0
                for (k in 0 until len / 2) {
                    val ur = x[i + k]; val ui = y[i + k]
                    val vr = x[i + k + len / 2] * cr - y[i + k + len / 2] * ci
                    val vi = x[i + k + len / 2] * ci + y[i + k + len / 2] * cr
                    x[i + k] = ur + vr; y[i + k] = ui + vi
                    x[i + k + len / 2] = ur - vr; y[i + k + len / 2] = ui - vi
                    val nr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = nr
                }
                i += len
            }
            len = len shl 1
        }
    }
}
