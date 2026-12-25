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
