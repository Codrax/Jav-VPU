package jav.vpu

/** Speech recognizer. Not thread-safe: the engine calls it from one coroutine at a time. */
interface SpeechToText {
    val name: String
    val loaded: Boolean
    /** 16 kHz mono float PCM. [language]: "auto" or ISO code. [fast]: quicker, a bit less accurate (live partials). */
    fun transcribe(pcm: FloatArray, language: String, translate: Boolean, threads: Int, prompt: String = "", fast: Boolean = false): SttResult
    fun close() {}
}

data class SttResult(val language: String, val segments: List<TranscriptSegment>, val error: String? = null)

/** Used when the model is missing, so the rest (server, UI) still runs and says why. */
class MissingSpeechToText(private val why: String) : SpeechToText {
    override val name = "none ($why)"
    override val loaded = false
    override fun transcribe(pcm: FloatArray, language: String, translate: Boolean, threads: Int, prompt: String, fast: Boolean) =
        SttResult("", emptyList(), why)
}
