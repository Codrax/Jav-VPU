package jav.vpu

import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AudioTest {
    @Test fun wavRoundTrip() {
        val x = FloatArray(1600) { 0.5f * sin(2 * PI * 440 * it / SAMPLE_RATE).toFloat() }
        val y = Wav.decode(Wav.encode(x))
        assertEquals(x.size, y.size)
        for (i in x.indices) assertTrue(kotlin.math.abs(x[i] - y[i]) < 1e-3f)
    }

    @Test fun trimsQuietEnds() {
        // 2 s silence, 1 s tone, 2 s silence
        val x = FloatArray(5 * SAMPLE_RATE) { i ->
            if (i in 2 * SAMPLE_RATE until 3 * SAMPLE_RATE) 0.3f * sin(2 * PI * 300 * i / SAMPLE_RATE).toFloat() else 0.0001f
        }
        val r = AudioMath.speechRange(x)
        assertEquals(2 * SAMPLE_RATE - 300 * 16, r.first)
        assertEquals(3 * SAMPLE_RATE + 300 * 16 - 1, r.last)
    }
}
