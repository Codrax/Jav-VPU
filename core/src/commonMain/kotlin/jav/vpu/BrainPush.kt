package jav.vpu

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Pushes what the VPU hears to the AI brain (POST {brainUrl}/brain/events, see PROTOCOL.md): session events,
 * live text while the user talks, final transcripts. One queue, so the brain sees them in order.
 */
class BrainPush(scope: CoroutineScope, private val url: () -> String, private val log: (LogLevel, String) -> Unit) {
    private val http = HttpClient(CIO) { install(HttpTimeout) { requestTimeoutMillis = 3_000; connectTimeoutMillis = 1_000 }; expectSuccess = false }
    private val queue = Channel<JsonObject>(64, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
    @Volatile private var failing = false

    init {
        scope.launch {
            for (body in queue) {
                val base = url().trim()
                if (base.isEmpty()) continue
                try {
                    val res = http.post(base.trimEnd('/') + "/brain/events") { contentType(ContentType.Application.Json); setBody(body.toString()) }
                    check(res.status.isSuccess()) { "${res.status}" }
                    if (failing) { failing = false; log(LogLevel.INFO, "Brain reachable again at $base") }
                } catch (e: Exception) {
                    if (!failing) { failing = true; log(LogLevel.WARN, "Brain at $base not reachable (${e.message}); retrying quietly") }
                }
            }
        }
    }

    private fun send(o: JsonObject) { if (url().isNotBlank()) queue.trySend(o) }

    fun session(e: VaEvent) = send(buildJsonObject {
        put("type", JsonPrimitive("session")); put("sessionId", JsonPrimitive(e.sessionId)); put("deviceId", JsonPrimitive(e.deviceId))
        put("timestamp", JsonPrimitive(e.timestamp)); put("event", JsonPrimitive(e.event)); e.keyword?.let { put("keyword", JsonPrimitive(it)) }
        e.score?.let { put("score", JsonPrimitive(it)) }   // wake word confidence: the proxy's referee picks who answers
    })

    fun live(l: LiveTranscript, deviceId: String, now: Long) = send(buildJsonObject {
        put("type", JsonPrimitive("live")); l.sessionId?.let { put("sessionId", JsonPrimitive(it)) }; put("deviceId", JsonPrimitive(deviceId))
        put("timestamp", JsonPrimitive(now)); put("text", JsonPrimitive(l.text)); put("audioStart", JsonPrimitive(l.audioStart))
        put("audioEnd", JsonPrimitive(l.audioEnd)); put("revision", JsonPrimitive(l.revision))
    })

    fun transcript(t: Transcript, now: Long) = send(buildJsonObject {
        put("type", JsonPrimitive("transcript")); t.sessionId?.let { put("sessionId", JsonPrimitive(it)) }; put("deviceId", JsonPrimitive(t.deviceId))
        put("timestamp", JsonPrimitive(now)); put("text", JsonPrimitive(t.text)); put("audioStart", JsonPrimitive(t.audioStart))
        put("audioEnd", JsonPrimitive(t.audioEnd)); put("transcriptId", JsonPrimitive(t.id))
    })

    fun close() = http.close()
}
