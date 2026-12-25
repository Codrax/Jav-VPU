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
