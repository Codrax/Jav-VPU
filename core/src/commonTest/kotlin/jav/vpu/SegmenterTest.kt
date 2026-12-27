package jav.vpu

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SegmenterTest {
    private fun ev(event: String, t: Long, session: String = "s1", rewake: Boolean? = null) =
        VaEvent(event = event, sessionId = session, timestamp = t, rewake = rewake, keyword = "jav",
            recentAudioMs = 20_000)

    private val seg = Segmenter { 8_000 }

    @Test fun firstUtteranceIncludesPreRoll() {
        assertTrue(seg.onEvent(ev("wake", 100_000)).isEmpty())
        val jobs = seg.onEvent(ev("speech_end", 103_000))
        assertEquals(1, jobs.size)
        assertEquals(92_000, jobs[0].from)
        assertEquals(103_000, jobs[0].to)
        assertEquals("speech_end", jobs[0].trigger)
    }

    @Test fun continuationStartsWhereLastEnded() {
        seg.onEvent(ev("wake", 100_000))
        seg.onEvent(ev("speech_end", 103_000))
        assertTrue(seg.onEvent(ev("speech_resume", 110_000)).isEmpty())
        val jobs = seg.onEvent(ev("speech_end", 114_000))
        assertEquals(103_000, jobs.single().from)
        assertEquals(114_000, jobs.single().to)
    }

    @Test fun sleepAfterSilenceFlushesNothing() {
        seg.onEvent(ev("wake", 100_000))
        seg.onEvent(ev("speech_end", 103_000))
        assertTrue(seg.onEvent(ev("sleep", 163_000)).isEmpty())
        assertEquals(null, seg.currentSession)
    }

    @Test fun sleepWhileTalkingFlushesTheRest() {
        seg.onEvent(ev("wake", 100_000))
        val jobs = seg.onEvent(ev("sleep", 105_000))
        assertEquals(92_000, jobs.single().from)
        assertEquals("sleep", jobs.single().trigger)
    }

    @Test fun rewakeKeepsTheUtterance() {
        seg.onEvent(ev("wake", 100_000))
        seg.onEvent(ev("speech_end", 103_000))
        assertTrue(seg.onEvent(ev("wake", 108_000, rewake = true)).isEmpty())
        assertEquals(103_000, seg.onEvent(ev("speech_end", 110_000)).single().from)
    }

    @Test fun newSessionFlushesTheOldOneIfTalking() {
        seg.onEvent(ev("wake", 100_000))
        val jobs = seg.onEvent(ev("wake", 104_000, session = "s2"))
        assertEquals("s1", jobs.single().sessionId)
        assertEquals("s2", seg.currentSession)
        assertEquals(96_000, seg.onEvent(ev("speech_end", 106_000, session = "s2")).single().from)
    }

    @Test fun speechEndForUnknownSessionIsAdopted() {
        val jobs = seg.onEvent(ev("speech_end", 50_000, session = "x"))
        assertEquals(40_000, jobs.single().from)
        assertEquals("x", seg.currentSession)
    }

    @Test fun liveOnlyWhileTalking() {
        assertEquals(null, seg.live(100_000))
        seg.onEvent(ev("wake", 100_000))
        assertEquals(92_000, seg.live(101_000)!!.from)
        seg.onEvent(ev("speech_end", 103_000))
        assertEquals(null, seg.live(104_000))
        seg.onEvent(ev("speech_resume", 110_000))
        val l = seg.live(111_000)!!
        assertEquals(103_000, l.from)
        assertEquals(111_000, l.to)
    }

    @Test fun manualWakeTakesNothingFromBefore() {
        seg.onEvent(VaEvent(event = "wake", sessionId = "m1", timestamp = 100_000, source = "MANUAL", recentAudioMs = 20_000))
        val jobs = seg.onEvent(VaEvent(event = "speech_end", sessionId = "m1", timestamp = 103_000))
        assertEquals(100_000, jobs.single().from)
    }

    @Test fun manualRewakeStartsAtTheTap() {
        seg.onEvent(ev("wake", 100_000))
        seg.onEvent(ev("speech_end", 103_000))
        seg.onEvent(VaEvent(event = "wake", sessionId = "s1", timestamp = 110_000, source = "API", rewake = true))
        val jobs = seg.onEvent(ev("speech_end", 113_000))
        assertEquals(110_000, jobs.single().from)
    }
}
