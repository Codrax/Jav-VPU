package jav.vpu

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.round

/** Fixed-decimal formatting that works in common code (no String.format). */
fun Number.fmt(decimals: Int = 2): String {
    val x = toDouble()
    val p = 10.0.pow(decimals)
    val n = round(abs(x) * p).toLong()
    val whole = n / p.toLong()
    val frac = (n % p.toLong()).toString().padStart(decimals, '0')
    val sign = if (x < 0 && n != 0L) "-" else ""
    return if (decimals > 0) "$sign$whole.$frac" else "$sign$whole"
}

/**
 * Collapses Whisper's loops to one copy: a word repeated 3+ times in a row, or a phrase of 2–24 words repeated 2+
 * times ("Open music. Open music. Open music…", owner's bug: the live mode does it on short, padded audio).
 * Tokens that are only punctuation ("-", "…") don't break a repeat, and are dropped.
 */
private val GLUED = Regex("""(?<=\p{Ll}\p{Ll})([.!?])(?=\p{Lu})""")
private val WS = Regex("""\s+""")

fun collapseRepeats(text: String): String {
    fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() || it == '\'' }
    // Whisper glues sentences now and then ("script.Run this"): split there too, or the repeat isn't seen (owner: the
    // live text showed "Run this script." seven times).
    val spaced = text.replace(GLUED, "$1 ")
    val w = spaced.split(WS).filter { it.isNotEmpty() && norm(it).isNotEmpty() }.toMutableList()
    var n = 1
    // Up to 24 words (owner: "Yo, what is in my task list on my phone?", 9 words, looped seven times in the live text).
    while (n <= 24) {
        val minReps = if (n == 1) 3 else 2
        var i = 0
        var changed = false
        while (i + minReps * n <= w.size) {
            var reps = 1
            while (i + (reps + 1) * n <= w.size &&
                (0 until n).all { k -> norm(w[i + k]) == norm(w[i + reps * n + k]) }) reps++
            if (reps >= minReps) {
                repeat((reps - 1) * n) { w.removeAt(i + n) }
                changed = true
            }
            i++
        }
        if (!changed) n++
    }
    return w.joinToString(" ")
}

/**
 * What Whisper writes over silence and noise (subtitle credits, video sign-offs): a segment that is only this is dropped.
 * Not "thanks" / "okay" / "bye": the owner says those to Jav (the voice check in [AudioMath.voicedMs] handles noise).
 */
object Hallucinations {
    private fun norm(t: String) = t.lowercase().replace("'", "").replace(Regex("""[^a-z0-9.]+"""), " ").replace(Regex("""\.(?!\w)"""), " ").replace(Regex("\\s+"), " ").trim()
    private val STOCK = listOf(
        "you", "thanks for watching", "thank you for watching", "thanks for listening", "thank you for listening", "please subscribe",
        "like and subscribe", "dont forget to subscribe", "see you in the next video", "ill see you in the next video", "see you next time",
        "music", "applause", "laughter", "silence", "blank audio", "inaudible", "no audio").map(::norm).toSet()
    fun stock(text: String): Boolean {
        val t = norm(text)
        return t.isEmpty() || t in STOCK || t.startsWith("subtitles by") || t.startsWith("captions by") || t.startsWith("transcribed by")
    }
}
