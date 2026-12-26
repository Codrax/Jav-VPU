package jav.vpu

/**
 * Whisper's full decode sometimes drops the start of an utterance, typically the wake phrase ("Yo Javy, what
 * devices…" → ", what devices…"), while the live decode of the same audio kept it. When the final looks clipped
 * (it starts with punctuation, or the live text had the name and the final doesn't), the missing leading words
 * are taken from the last live text.
 */
object WakePhrase {
    private val name = Regex("""\b(jav|javy|javi|jarvis|janette|jeanette|janet|jane|youdevy|devvy)\b""", RegexOption.IGNORE_CASE)
    private const val MAX_RESTORED_WORDS = 5

    fun restore(live: String?, final: String): String {
        if (live.isNullOrBlank() || final.isBlank()) return final
        val clippedStart = final.trimStart().firstOrNull()?.let { it in ",.;:!?" } == true
        val lostName = name.containsMatchIn(live) && !name.containsMatchIn(final)
        if (!clippedStart && !lostName) return final

        val rest = final.trimStart(' ', ',', '.', ';', ':', '!', '?')
        val liveTokens = live.trim().split(Regex("\\s+"))
        val liveNorm = liveTokens.map(::norm)
        val head = rest.split(Regex("\\s+")).map(::norm).filter { it.isNotEmpty() }.take(2)
        if (head.isEmpty()) return final
        // Where the final's first words start in the live text: everything before that is what was dropped.
        val at = (1..minOf(MAX_RESTORED_WORDS, liveNorm.size - head.size)).firstOrNull { i ->
            head.indices.all { k -> liveNorm[i + k] == head[k] }
        } ?: return final
        val prefix = liveTokens.subList(0, at).joinToString(" ").trimEnd(',', ' ')
        // "What time…" continues the sentence now: lower-case it (not "I", "I'm").
        val first = rest.substringBefore(' ')
        val tail = if (first.length > 1 && first[0].isUpperCase() && first.drop(1).all { !it.isUpperCase() } && !first.startsWith("I'") && first != "I")
            rest.replaceFirstChar { it.lowercase() } else rest
        return "$prefix, $tail"
    }

    private fun norm(w: String) = w.lowercase().filter { it.isLetterOrDigit() || it == '\'' }
}
