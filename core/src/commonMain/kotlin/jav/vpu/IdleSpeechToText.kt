package jav.vpu

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Frees the speech model after [idleMs] without use and loads it again on the next transcription (owner: an option
 * to unload after inactivity). [idleMs] 0 = never. Checked every 15 s.
 */
class IdleSpeechToText(private val open: () -> SpeechToText, @Volatile var idleMs: Long, private val clock: () -> Long) : SpeechToText {
    @Volatile private var inner: SpeechToText? = null
    @Volatile private var lastUse = clock()
    @Volatile private var lastName = ""

    init {
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch { while (true) { delay(15_000); tick() } }
    }

    @Synchronized private fun get(): SpeechToText {
        lastUse = clock()
        return inner ?: open().also { inner = it; lastName = it.name }
    }

    override val name get() = inner?.name ?: if (lastName.isBlank()) "not loaded" else "$lastName (unloaded while idle)"
    override val loaded get() = inner?.loaded ?: true

    /** Transcriptions running right now: the model is never freed under them. */
    private var inUse = 0

    override fun transcribe(pcm: FloatArray, language: String, translate: Boolean, threads: Int, prompt: String, fast: Boolean): SttResult {
        val stt = synchronized(this) { get().also { inUse++ } }
        try { return stt.transcribe(pcm, language, translate, threads, prompt, fast) }
        finally { synchronized(this) { inUse--; lastUse = clock() } }
    }

    /** Unloads when idle long enough. Call it now and then. */
    @Synchronized fun tick() {
        val l = inner ?: return
        if (idleMs > 0 && inUse == 0 && clock() - lastUse > idleMs) { inner = null; l.close() }
    }

    /** Frees the model now (owner: "unload now"); the next transcription loads it again. False while it's working. */
    @Synchronized fun unloadNow(): Boolean {
        if (inUse > 0) return false
        inner?.close(); inner = null
        return true
    }

    fun load() { get() }

    @Synchronized override fun close() { inner?.close(); inner = null }
}
