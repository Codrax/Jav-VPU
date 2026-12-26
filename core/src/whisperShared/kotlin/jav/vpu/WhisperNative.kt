package jav.vpu

import kotlinx.serialization.Serializable

/** JNI binding to native/jni/jav_whisper.cpp (libjavwhisper). Same on desktop and Android. */
object WhisperNative {
    @Volatile private var loaded = false

    /**
     * Loads libjavwhisper: from `-Djav.whisper.lib=/path/libjavwhisper.so` if set, otherwise from
     * java.library.path (desktop) or the APK (Android).
     */
    @Synchronized
    fun load() {
        if (loaded) return
        val explicit = System.getProperty("jav.whisper.lib")
        if (explicit != null) System.load(explicit) else System.loadLibrary("javwhisper")
        loaded = true
    }

    external fun init(modelPath: String, useGpu: Boolean): Long
    external fun free(ctx: Long)
    external fun systemInfo(): String
    external fun isMultilingual(ctx: Long): Boolean
    external fun transcribe(ctx: Long, pcm: FloatArray, language: String, threads: Int, translate: Boolean, prompt: String, audioCtx: Int): String
}

@Serializable
private data class NativeSegment(val t0: Long, val t1: Long, val text: String, val noSpeech: Int)

@Serializable
private data class NativeResult(val language: String = "", val segments: List<NativeSegment> = emptyList(), val error: String? = null)

/** whisper.cpp through JNI. */
class WhisperSpeechToText private constructor(private var ctx: Long, modelName: String, val systemInfo: String) : SpeechToText {
    override val name = "whisper.cpp · $modelName" + if (WhisperNative.isMultilingual(ctx)) " · multilingual" else " · English-only"
    override val loaded get() = ctx != 0L

    override fun transcribe(pcm: FloatArray, language: String, translate: Boolean, threads: Int, prompt: String, fast: Boolean): SttResult {
        // Encoder frames: 50 per second of audio (1500 = 30 s). Fast mode encodes just enough, plus headroom.
        val audioCtx = if (fast) minOf(1500, (pcm.size * 50 / 16_000) + FAST_CTX_HEADROOM) else 0
        val json = WhisperNative.transcribe(ctx, pcm, language, threads, translate, prompt, audioCtx)
        val r = VpuJson.decodeFromString(NativeResult.serializer(), json)
        // t0/t1 come in 10 ms units, noSpeech in 1/10000
        return SttResult(r.language, r.segments.map { TranscriptSegment(it.t0 * 10, it.t1 * 10, it.text, it.noSpeech / 10_000f) }, r.error)
    }

    override fun close() {
        if (ctx != 0L) WhisperNative.free(ctx)
        ctx = 0L
    }

    companion object {
        /** Extra encoder frames in fast mode; too tight and Whisper drops the last words. */
        var FAST_CTX_HEADROOM = 64

        /** Loads the library and the model; on failure returns a [MissingSpeechToText] saying why. */
        /** [accelerator]: run on the NPU / GPU the native library was built with (falls back to the CPU without one). */
        fun open(modelPath: String, accelerator: Boolean = false, log: (String) -> Unit = {}): SpeechToText {
            try {
                WhisperNative.load()
            } catch (e: Throwable) {
                return MissingSpeechToText("libjavwhisper not loaded: ${e.message}")
            }
            val ctx = WhisperNative.init(modelPath, accelerator)
            if (ctx == 0L) return MissingSpeechToText("could not load model $modelPath")
            val info = WhisperNative.systemInfo()
            log("whisper.cpp: $info")
            return WhisperSpeechToText(ctx, modelPath.substringAfterLast('/'), info)
        }
    }
}
