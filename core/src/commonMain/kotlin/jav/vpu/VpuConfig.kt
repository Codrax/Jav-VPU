package jav.vpu

import kotlinx.serialization.Serializable

@Serializable
data class VpuConfig(
    val deviceId: String = "",
    /** Where voice activation POSTs its events (VA's `vpuEventUrl` points here). */
    val listenHost: String = "127.0.0.1",
    val listenPort: Int = 7710,
    /** If set, POST /vpu/events and the other routes need `Authorization: Bearer <token>` (VA's `vpuAuthToken`). */
    val authToken: String = "",
    /** Whisper model file (relative to the model folder, or absolute). */
    /** base.en, 8-bit (q8_0): English-only, best accuracy/speed on phones; same text as the 16-bit file on the test
     *  sentences, ~2× faster on the phone's CPU, and the only kind the NPU speeds up (see CLAUDE.md "Model choice"). */
    val model: String = DEFAULT_MODEL,
    /** Where Whisper runs: "auto" (the phone's NPU when there is one, else CPU), "npu", "cpu". */
    val processor: String = "auto",
    /** Spoken languages: "auto" (any), an ISO-639-1 code ("en", "ro", …) or several ("en,ro": detected, the likeliest
     *  of those is used). Anything but English alone needs the multilingual model ([modelFile]). */
    val language: String = "en",
    /** Translate to English instead of transcribing. */
    val translate: Boolean = false,
    /** Text Whisper sees as "what came before": biases spelling of names it doesn't know. Empty = off. */
    val prompt: String = "Jav, Javy, Jarvis.",
    /** 0 = pick for this machine. */
    val threads: Int = 0,
    /** Audio before the wake word that belongs to the first utterance ("Yo, can you change this song, Jav?"). */
    val preRollMs: Long = 8_000,
    /** Live transcription while the user talks: how often to re-decode the utterance so far. 0 = off. */
    val liveIntervalMs: Long = 500,
    /** Faster finals: decode final transcripts in the live (fast) mode, sized to the audio instead of Whisper's
     *  30 s window. ~4× quicker on a phone, a bit worse on letters and numbers. Off by default (owner's call). */
    val fastFinals: Boolean = false,
    /** Free the speech model after this many idle minutes (reloaded on the next request). 0 = keep it loaded. */
    val unloadAfterMin: Int = 0,
    /** Segments whose no-speech probability is above this are dropped (Whisper hallucinates on noise). */
    val noSpeechThreshold: Float = 0.6f,
    /** Trim quiet audio at both ends before decoding (relative to the loudest part). */
    val trimSilence: Boolean = true,
    /** A piece needs this much voiced speech (pitch, not just loudness) to be transcribed; 0 = off (owner: noise and breathing). */
    val minVoicedMs: Int = 180,
    /** Optional: POST every transcript (JSON) here, for other listeners. Empty = off. */
    val transcriptUrl: String = "",
    /** The AI brain's WebSocket: the VPU connects and pushes session events, live text and transcripts; the brain
     *  sends session commands (extend / end) back, which go on to voice activation. Empty = off. */
    val brainUrl: String = "ws://127.0.0.1:7740/vpu",
    /** Transcripts kept in RAM for the debug UI and GET /transcripts. */
    val keepTranscripts: Int = 200,
)

const val DEFAULT_MODEL = "whisper/ggml-base.en-q8_0.bin"
/** The multilingual base, 8-bit: used instead of [DEFAULT_MODEL] when other languages than English are spoken. */
const val MULTILINGUAL_MODEL = "whisper/ggml-base-q8_0.bin"

/** The spoken languages as a list ("auto" = empty: any). */
val VpuConfig.languages: List<String>
    get() = language.split(',', ' ').map { it.trim().lowercase() }.filter { it.isNotEmpty() && it != "auto" }.distinct()

/** The model file to load: the English-only default can't hear other languages (owner: "set it to ro, it still only
 *  understands English"), so any other choice than English alone uses [MULTILINGUAL_MODEL]. */
val VpuConfig.modelFile: String
    get() = if (model == DEFAULT_MODEL && languages != listOf("en")) MULTILINGUAL_MODEL else model
/** The 16-bit base.en, the default before q8_0: saved configs that name it move to [DEFAULT_MODEL]. */
const val OLD_DEFAULT_MODEL = "whisper/ggml-base.en.bin"

/** Saved configs from older versions, brought up to date. */
fun VpuConfig.upgraded(): VpuConfig = if (model == OLD_DEFAULT_MODEL) copy(model = DEFAULT_MODEL) else this

/** A model file's name for people: "whisper/ggml-large-v3-turbo-q5_0.bin" → "large-v3-turbo"; English-only ones say so. */
fun speechModelName(path: String): String {
    val n = path.substringAfterLast('/').removePrefix("ggml-").removeSuffix(".bin")
        .replace(Regex("-q\\d+_\\d+$"), "")
    return if (n.endsWith(".en")) n.removeSuffix(".en") + " (English only)" else n
}

/** The Whisper models among [names] (file names in a models/whisper folder), as `model` values, smallest name first:
 *  one per readable name (a quantized copy wins over the full one). */
fun speechModels(names: Collection<String>): List<String> =
    names.filter { it.startsWith("ggml-") && it.endsWith(".bin") && !it.contains("for-tests") }
        .groupBy { speechModelName(it) }.values
        .map { same -> same.minByOrNull { if (Regex("-q\\d+_\\d+\\.bin$").containsMatchIn(it)) 0 else 1 }!! }
        .map { "whisper/$it" }
        .sortedWith(compareBy({ ORDER.indexOfFirst { o -> speechModelName(it).startsWith(o) }.let { i -> if (i < 0) 99 else i } }, { it }))

private val ORDER = listOf("tiny", "base", "small", "medium", "large-v3-turbo", "large")
