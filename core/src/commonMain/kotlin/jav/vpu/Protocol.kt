package jav.vpu

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Wire format. Keep in sync with PROTOCOL.md. */
val VpuJson = Json {
    encodeDefaults = true
    explicitNulls = false
    ignoreUnknownKeys = true
}

/**
 * Event from voice activation (Jav-VPU-VoiceActivation PROTOCOL.md). Enums are kept as strings so a
 * newer VA with new values doesn't break the VPU.
 */
@Serializable
data class VaEvent(
    val event: String,
    val sessionId: String,
    val deviceId: String = "",
    val timestamp: Long,
    val state: String = "",
    val source: String? = null,
    val keyword: String? = null,
    val score: Float? = null,
    val rewake: Boolean? = null,
    val continuationDeadline: Long? = null,
    val extendedUntil: Long? = null,
    val reason: String? = null,
    val controlUrl: String? = null,
    val recentAudioMs: Long? = null,
)

@Serializable
data class TranscriptSegment(val startMs: Long, val endMs: Long, val text: String, val noSpeech: Float)

/** One utterance, transcribed. */
@Serializable
data class Transcript(
    val id: Long,
    val sessionId: String?,
    val deviceId: String,
    /** Epoch ms of the first and last sample of the audio that was decoded. */
    val audioStart: Long,
    val audioEnd: Long,
    val text: String,
    val language: String,
    val segments: List<TranscriptSegment>,
    /** Why this audio was transcribed: wake | speech_end | sleep | manual | upload */
    val trigger: String,
    /** Audio fetched from VA, before trimming. */
    val audioMs: Long,
    /** Audio actually decoded, after trimming silence. */
    val decodedMs: Long,
    val decodeMs: Long,
    /** Segments dropped as non-speech. */
    val dropped: Int = 0,
    val keyword: String? = null,
)

/** What has been said so far in the utterance in progress (fast decode, replaced by a [Transcript] at speech end). */
@Serializable
data class LiveTranscript(
    val sessionId: String?,
    val text: String,
    /** Epoch ms of the start of the utterance and of the newest audio included. */
    val audioStart: Long,
    val audioEnd: Long,
    val decodeMs: Long,
    /** Increases with every update. */
    val revision: Long,
)

@Serializable
data class VpuStatus(
    val module: String = "jav-vpu",
    val version: String = VERSION,
    val deviceId: String,
    val state: VpuState,
    val model: String,
    val modelLoaded: Boolean,
    val language: String,
    val threads: Int,
    val sessionId: String?,
    val queue: Int,
    val transcripts: Int,
    val lastTranscriptId: Long?,
    val now: Long,
)

enum class VpuState { LOADING, IDLE, FETCHING, TRANSCRIBING, ERROR }

const val VERSION = "0.1.0"
