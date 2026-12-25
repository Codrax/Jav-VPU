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
    /** base.en: English-only, best accuracy/speed on phones (see CLAUDE.md "Model choice"). */
    val model: String = "whisper/ggml-base.en.bin",
    /** "auto" or an ISO-639-1 code ("en", "ro", …). */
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
    /** Segments whose no-speech probability is above this are dropped (Whisper hallucinates on noise). */
    val noSpeechThreshold: Float = 0.6f,
    /** Trim quiet audio at both ends before decoding (relative to the loudest part). */
    val trimSilence: Boolean = true,
    /** Optional: POST every transcript (JSON) here, for other listeners. Empty = off. */
    val transcriptUrl: String = "",
    /** The AI brain's WebSocket: the VPU connects and pushes session events, live text and transcripts; the brain
     *  sends session commands (extend / end) back, which go on to voice activation. Empty = off. */
    val brainUrl: String = "ws://127.0.0.1:7740/vpu",
    /** Transcripts kept in RAM for the debug UI and GET /transcripts. */
    val keepTranscripts: Int = 200,
)
