package jav.vpu

import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Owner: "after it's activated, the voice to text picks up a lot of background noise and breathing as voice".
class VoicedTest {
    private fun voice(seconds: Double, pitch: Double = 140.0, amp: Float = 0.2f) = FloatArray((seconds * SAMPLE_RATE).toInt()) { i ->
        val t = i.toDouble() / SAMPLE_RATE
        // A buzzy vowel: the pitch and a few harmonics.
        (amp * (sin(2 * PI * pitch * t) + 0.5 * sin(4 * PI * pitch * t) + 0.3 * sin(6 * PI * pitch * t)) / 1.8).toFloat()
    }
    private fun noise(seconds: Double, amp: Float, seed: Int = 1): FloatArray { val r = Random(seed); return FloatArray((seconds * SAMPLE_RATE).toInt()) { (r.nextFloat() * 2 - 1) * amp } }
    /** Breathing: noise swelling in and out. */
    private fun breath(seconds: Double): FloatArray { val n = noise(seconds, 0.25f, 7); return FloatArray(n.size) { i -> n[i] * sin(PI * (i % 24_000) / 24_000).toFloat() } }

    @Test fun voiceIsVoiced() {
        val quiet = noise(1.0, 0.002f)
        assertTrue(AudioMath.voicedMs(quiet + voice(1.0) + quiet) >= 600)
        // Voice over a fan.
        val v = voice(1.0); val fan = noise(1.0, 0.03f, 3)
        assertTrue(AudioMath.voicedMs(noise(1.0, 0.03f, 4) + FloatArray(v.size) { v[it] + fan[it] }) >= 400)
    }

    @Test fun noiseAndBreathingAreNot() {
        assertTrue(AudioMath.voicedMs(noise(3.0, 0.05f)) < 180)
        assertTrue(AudioMath.voicedMs(noise(1.0, 0.002f) + breath(3.0)) < 180)
        assertTrue(AudioMath.voicedMs(FloatArray(SAMPLE_RATE * 2)) == 0)
    }

    @Test fun stockPhrases() {
        assertTrue(Hallucinations.stock(" Thanks for watching!"))
        assertTrue(Hallucinations.stock("[BLANK_AUDIO]"))
        assertTrue(Hallucinations.stock("I'll see you in the next video."))
        assertTrue(Hallucinations.stock("Subtitles by the Amara.org community"))
        assertFalse(Hallucinations.stock("Thanks."))
        assertFalse(Hallucinations.stock("Okay, Jav, open music."))
    }
}
