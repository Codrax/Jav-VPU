package jav.vpu

/** A stretch of VA audio to transcribe: epoch ms [from, to). */
data class SegmentJob(
    val sessionId: String?,
    val from: Long,
    val to: Long,
    val trigger: String,
    val keyword: String?,
    /** How much audio VA keeps (its `recentAudioMs`); older audio is gone. */
    val ringMs: Long,
)

/**
 * Turns VA session events into utterances. Pure: no clock, no I/O, easy to test.
 *
 *  wake           → utterance starts [preRollMs] before the wake word (speech said before "Jav" counts); a wake by
 *                   hand (a button, a tap, the power button) starts at the wake: what was said before it was to
 *                   someone else (owner)
 *  speech_end     → utterance = [start, now); the next one starts here
 *  speech_resume  → user talks again
 *  sleep          → if the user was still talking (session capped / ended), flush what's left
 */
class Segmenter(private val preRollMs: () -> Long) {
    private class Track(var cutAt: Long, var speaking: Boolean, val keyword: String?, var ringMs: Long)

    private var sessionId: String? = null
    private var track: Track? = null

    val currentSession: String? get() = sessionId

    /** The utterance being spoken right now, as a job ending at [now], or null if nobody is talking. */
    fun live(now: Long): SegmentJob? = track?.takeIf { it.speaking && now > it.cutAt }?.let { job(it, now, "live") }

    fun onEvent(e: VaEvent): List<SegmentJob> {
        val t = if (e.sessionId == sessionId) track else null
        return when (e.event) {
            "wake" -> {
                if (t != null && e.rewake == true) {
                    if (!t.speaking && !byWord(e)) t.cutAt = e.timestamp
                    t.speaking = true
                    emptyList()
                } else {
                    // A new session replaces whatever was open (VA has one session at a time).
                    val flushed = flush(track, e.timestamp, "wake")
                    sessionId = e.sessionId
                    track = Track(e.timestamp - (if (byWord(e)) preRollMs() else 0), true, e.keyword, e.recentAudioMs ?: DEFAULT_RING_MS)
                    flushed
                }
            }
            "speech_end" -> {
                val tr = t ?: adopt(e)
                val jobs = if (tr.speaking) listOf(job(tr, e.timestamp, "speech_end")) else emptyList()
                tr.cutAt = e.timestamp
                tr.speaking = false
                jobs
            }
            "speech_resume" -> {
                val tr = t ?: adopt(e)
                tr.speaking = true
                emptyList()
            }
            "sleep" -> {
                val jobs = flush(t, e.timestamp, "sleep")
                if (t != null) { sessionId = null; track = null }
                jobs
            }
            else -> emptyList()   // extended, or something newer
        }
    }

    /** Woken by the wake word (older VAs send no source: a keyword means the word). */
    private fun byWord(e: VaEvent) = e.source?.equals("WAKEWORD", ignoreCase = true) ?: (e.keyword != null)

    private fun flush(t: Track?, now: Long, trigger: String): List<SegmentJob> =
        if (t != null && t.speaking && now > t.cutAt) listOf(job(t, now, trigger)) else emptyList()

    /** The VPU started (or restarted) in the middle of a session. */
    private fun adopt(e: VaEvent): Track {
        sessionId = e.sessionId
        return Track(e.timestamp - ADOPT_MS, true, null, e.recentAudioMs ?: DEFAULT_RING_MS).also { track = it }
    }

    private fun job(t: Track, to: Long, trigger: String) =
        SegmentJob(sessionId, t.cutAt, to, trigger, t.keyword, t.ringMs)

    companion object {
        const val DEFAULT_RING_MS = 20_000L
        private const val ADOPT_MS = 10_000L
    }
}
