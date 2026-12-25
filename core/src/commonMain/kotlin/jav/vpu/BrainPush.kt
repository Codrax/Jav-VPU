package jav.vpu

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject

/**
 * The VPU's WebSocket to the AI brain (`ws://…:7740/vpu`): the VPU connects and keeps it alive (reconnecting with
 * backoff), pushes session events, live text and transcripts in order (Jav-Brain/PROTOCOL.md), and receives the
 * brain's session commands ({"type":"extend","ms"} / {"type":"end"}), which [onCommand] passes on to voice activation.
 */
class BrainPush(
    private val scope: CoroutineScope,
    private val url: () -> String,
    private val log: (LogLevel, String) -> Unit,
    private val onCommand: suspend (JsonObject) -> Unit,
) {
    private val http = HttpClient(CIO) { install(WebSockets) { pingIntervalMillis = 20_000 } }
    /** Events while the brain is away: the newest are kept (a stale wake is still useful for context, briefly). */
    private val queue = Channel<JsonObject>(64, BufferOverflow.DROP_OLDEST)
    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    init { scope.launch { run() } }

    /** http://host:7740 (older configs) → ws://host:7740/vpu */
    private fun wsUrl(raw: String): String {
        val u = raw.trim().replace(Regex("^http"), "ws")
        return if (Regex("^wss?://[^/]+/?$").matches(u)) u.trimEnd('/') + "/vpu" else u
    }

    private suspend fun run() {
        var backoff = 1_000L
        var failing = false
        while (true) {
            val target = url().takeIf { it.isNotBlank() }?.let(::wsUrl)
            if (target == null) { delay(2_000); continue }
            try {
                val ws = http.webSocketSession(target)
                _connected.value = true
                if (failing) log(LogLevel.INFO, "Brain connected again at $target") else log(LogLevel.INFO, "Brain connected at $target")
                failing = false; backoff = 1_000L
                val sender = scope.launch { for (o in queue) ws.send(Frame.Text(o.toString())) }
                try {
                    for (f in ws.incoming) if (f is Frame.Text) {
                        runCatching { VpuJson.parseToJsonElement(f.readText()).jsonObject }.getOrNull()?.let { onCommand(it) }
                    }
                } finally { sender.cancel(); _connected.value = false }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (!failing) { failing = true; log(LogLevel.WARN, "Brain at $target not reachable (${e.message}); retrying quietly") }
            }
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(15_000)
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
