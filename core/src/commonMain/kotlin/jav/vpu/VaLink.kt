package jav.vpu

import io.ktor.websocket.DefaultWebSocketSession
import io.ktor.websocket.Frame
import io.ktor.websocket.readBytes
import io.ktor.websocket.readText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The WebSocket voice activation opens to the VPU (`ws://…:7710/va`) and keeps alive. Over it:
 *   VA → VPU  {"type":"hello","deviceId"} · {"type":"event","payload":{…VaEvent}} · binary audio replies
 *   VPU → VA  {"type":"audio","id","ms"} (the last ms of audio) · {"type":"extend","ms"} · {"type":"end"}
 * Audio reply: one binary frame, 8 bytes request id (big-endian) + 16-bit little-endian PCM, 16 kHz mono,
 * ending at the moment VA answered. Audio stays in RAM, as before; it just no longer needs an HTTP port.
 */
class VaLink(private val log: (LogLevel, String) -> Unit, private val onEvent: suspend (VaEvent) -> Unit) {
    private var session: DefaultWebSocketSession? = null
    private val sendLock = Mutex()
    private val pendingLock = Mutex()
    private val pending = HashMap<Long, CompletableDeferred<FloatArray>>()
    private var nextId = 1L
    private val _connected = MutableStateFlow<String?>(null)
    /** The device voice activation runs on, while connected. */
    val connected: StateFlow<String?> = _connected.asStateFlow()

    /** Runs one VA connection until it closes (a newer one replaces it). */
    suspend fun serve(ws: DefaultWebSocketSession) {
        session = ws
        _connected.value = "?"
        try {
            for (f in ws.incoming) when (f) {
                is Frame.Text -> handle(f.readText())
                is Frame.Binary -> audio(f.readBytes())
                else -> {}
            }
        } finally {
            if (session === ws) { session = null; _connected.value = null }
            pendingLock.withLock { pending.values.forEach { it.completeExceptionally(IllegalStateException("voice activation disconnected")) }; pending.clear() }
            log(LogLevel.WARN, "Voice activation disconnected")
        }
    }

    private suspend fun handle(text: String) {
        val o = runCatching { VpuJson.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
        when (o["type"]?.jsonPrimitive?.content) {
            "hello" -> {
                val id = o["deviceId"]?.jsonPrimitive?.content ?: "?"
                _connected.value = id
                log(LogLevel.INFO, "Voice activation connected ($id)")
            }
            "event" -> (o["payload"] as? JsonObject)?.let { p ->
                runCatching { VpuJson.decodeFromJsonElement(VaEvent.serializer(), p) }.getOrNull()?.let { onEvent(it) }
            }
        }
    }

    private suspend fun audio(bytes: ByteArray) {
        if (bytes.size < 8) return
        var id = 0L
        for (i in 0 until 8) id = (id shl 8) or (bytes[i].toLong() and 0xFF)
        val n = (bytes.size - 8) / 2
        val pcm = FloatArray(n) { i ->
            val lo = bytes[8 + 2 * i].toInt() and 0xFF
            val hi = bytes[9 + 2 * i].toInt()
            ((hi shl 8) or lo).toShort() / 32768f
        }
        pendingLock.withLock { pending.remove(id) }?.complete(pcm)
    }

    /** The last [ms] of voice activation's audio (pre-roll and the utterance), ending about now. */
    suspend fun recentAudio(ms: Long, timeoutMs: Long = 5_000): FloatArray {
        val ws = session ?: throw IllegalStateException("voice activation isn't connected")
        val d = CompletableDeferred<FloatArray>()
        val id = pendingLock.withLock { (nextId++).also { pending[it] = d } }
        try {
            send(ws, buildJsonObject { put("type", JsonPrimitive("audio")); put("id", JsonPrimitive(id)); put("ms", JsonPrimitive(ms)) })
            return withTimeout(timeoutMs) { d.await() }
        } finally {
            pendingLock.withLock { pending.remove(id) }
        }
    }

    /** Session commands from the brain, passed on: extend {ms} / end. False if VA isn't connected. */
    suspend fun command(o: JsonObject): Boolean {
        val ws = session ?: return false
        return runCatching { send(ws, o) }.isSuccess
    }

    private suspend fun send(ws: DefaultWebSocketSession, o: JsonObject) = sendLock.withLock { ws.send(Frame.Text(o.toString())) }
}
