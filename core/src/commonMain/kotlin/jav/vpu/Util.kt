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
 * Collapses a phrase of 1–8 words repeated 3+ times in a row to one copy ("turn the volume. turn the volume. …").
 * Whisper loops like that on cut-off audio.
 */
fun collapseRepeats(text: String): String {
    val w = text.split(' ').filter { it.isNotEmpty() }.toMutableList()
    fun norm(s: String) = s.lowercase().trim('.', ',', '!', '?')
    var n = 1
    while (n <= 8) {
        var i = 0
        var changed = false
        while (i + 3 * n <= w.size) {
            var reps = 1
            while (i + (reps + 1) * n <= w.size &&
                (0 until n).all { k -> norm(w[i + k]) == norm(w[i + reps * n + k]) }) reps++
            if (reps >= 3) {
                repeat((reps - 1) * n) { w.removeAt(i + n) }
                changed = true
            }
            i++
        }
        if (!changed) n++
    }
    return w.joinToString(" ")
}
