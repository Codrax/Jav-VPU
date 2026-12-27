package jav.vpu

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

const val SAMPLE_RATE = 16_000

object Wav {
    /** Decodes a PCM s16 WAV (any channel count, mixed down) to float [-1, 1]. Expects 16 kHz. */
    fun decode(bytes: ByteArray): FloatArray {
        require(bytes.size >= 12 && bytes.ascii(0, 4) == "RIFF" && bytes.ascii(8, 4) == "WAVE") { "not a WAV file" }
        var pos = 12
        var channels = 1
        var bits = 16
        var rate = SAMPLE_RATE
        while (pos + 8 <= bytes.size) {
            val id = bytes.ascii(pos, 4)
            val len = bytes.le32(pos + 4)
            val body = pos + 8
            when (id) {
                "fmt " -> {
                    require(bytes.le16(body) == 1) { "only PCM WAV is supported" }
                    channels = bytes.le16(body + 2)
                    rate = bytes.le32(body + 4)
                    bits = bytes.le16(body + 14)
                }
                "data" -> {
                    require(bits == 16) { "only 16-bit WAV is supported" }
                    require(rate == SAMPLE_RATE) { "expected $SAMPLE_RATE Hz, got $rate" }
                    val end = minOf(bytes.size, body + len)
                    val frames = (end - body) / (2 * channels)
                    return FloatArray(frames) { f ->
                        var acc = 0f
                        for (c in 0 until channels) acc += bytes.le16s(body + 2 * (f * channels + c))
                        acc / channels / 32768f
                    }
                }
            }
            pos = body + len + (len and 1)
        }
        error("WAV has no data chunk")
    }

    fun encode(samples: FloatArray): ByteArray {
        val dataLen = samples.size * 2
        val out = ByteArray(44 + dataLen)
        fun put32(at: Int, v: Int) { for (i in 0..3) out[at + i] = (v ushr (8 * i)).toByte() }
        fun put16(at: Int, v: Int) { out[at] = v.toByte(); out[at + 1] = (v ushr 8).toByte() }
        "RIFF".encodeToByteArray().copyInto(out, 0); put32(4, 36 + dataLen)
        "WAVEfmt ".encodeToByteArray().copyInto(out, 8); put32(16, 16); put16(20, 1); put16(22, 1)
        put32(24, SAMPLE_RATE); put32(28, SAMPLE_RATE * 2); put16(32, 2); put16(34, 16)
        "data".encodeToByteArray().copyInto(out, 36); put32(40, dataLen)
        for (i in samples.indices) put16(44 + 2 * i, (samples[i].coerceIn(-1f, 1f) * 32767f).toInt())
        return out
    }

    private fun ByteArray.ascii(at: Int, n: Int) = (at until at + n).map { this[it].toInt().toChar() }.joinToString("")
    private fun ByteArray.le16(at: Int) = (this[at].toInt() and 0xff) or ((this[at + 1].toInt() and 0xff) shl 8)
    private fun ByteArray.le16s(at: Int) = le16(at).toShort().toFloat()
    private fun ByteArray.le32(at: Int) = le16(at) or (le16(at + 2) shl 16)
}

object AudioMath {
    fun rms(x: FloatArray, from: Int = 0, to: Int = x.size): Float {
        if (to <= from) return 0f
        var s = 0.0
        for (i in from until to) s += x[i] * x[i]
        return sqrt(s / (to - from)).toFloat()
    }

    fun dbfs(rms: Float): Float = if (rms <= 1e-9f) -120f else 20f * log10(rms)

    /**
     * Voiced speech in [from, to) of [x], in ms (owner: "it picks up a lot of background noise and breathing as voice"):
     * 30 ms frames loud enough (12 dB over the piece's quiet floor, at least −55 dBFS) whose normalised autocorrelation
     * peaks above 0.5 at a voice pitch (70–400 Hz). Breathing, fans and hiss are loud but not periodic.
     */
    fun voicedMs(x: FloatArray, from: Int = 0, to: Int = x.size, enoughMs: Int = Int.MAX_VALUE): Int {
        val frame = SAMPLE_RATE * 30 / 1000
        val a = from.coerceIn(0, x.size); val b = to.coerceIn(a, x.size)
        val n = (b - a) / frame
        if (n == 0) return 0
        val db = FloatArray(n) { dbfs(rms(x, a + it * frame, a + (it + 1) * frame)) }
        val floor = db.sorted()[n / 10]
        val loud = max(floor + 12f, -55f)
        val minLag = SAMPLE_RATE / 400; val maxLag = SAMPLE_RATE / 70
        var voiced = 0
        for (i in 0 until n) {
            if (db[i] < loud) continue
            val s = a + i * frame
            val e = minOf(x.size, s + frame + maxLag)
            if (e - s < frame + maxLag) continue
            var e0 = 0.0
            for (k in s until s + frame) e0 += x[k] * x[k]
            if (e0 <= 1e-9) continue
            var best = 0.0
            var lag = minLag
            while (lag <= maxLag) {
                var c = 0.0; var el = 0.0
                for (k in s until s + frame) { val y = x[k + lag]; c += x[k] * y; el += y * y }
                if (el > 1e-9) { val r = c / sqrt(e0 * el); if (r > best) best = r }
                lag += 2
            }
            if (best > 0.5 && ++voiced * 30 >= enoughMs) break
        }
        return voiced * 30
    }

    /**
     * Range [start, end) of [x] without quiet audio at both ends: 20 ms frames more than [dropDb] below the
     * loudest frame (and below [floorDbfs] absolute) are trimmed, keeping [marginMs] around the speech.
     * Returns the full range if nothing is loud enough.
     */
    fun speechRange(x: FloatArray, dropDb: Float = 35f, floorDbfs: Float = -50f, marginMs: Int = 300): IntRange {
        val frame = SAMPLE_RATE / 50
        val n = x.size / frame
        if (n == 0) return x.indices
        val db = FloatArray(n) { dbfs(rms(x, it * frame, (it + 1) * frame)) }
        val peak = db.max()
        val thr = max(peak - dropDb, floorDbfs)
        val first = db.indexOfFirst { it >= thr }
        val last = db.indexOfLast { it >= thr }
        if (first < 0) return x.indices
        val margin = marginMs * SAMPLE_RATE / 1000
        return max(0, first * frame - margin) until minOf(x.size, (last + 1) * frame + margin)
    }
}
