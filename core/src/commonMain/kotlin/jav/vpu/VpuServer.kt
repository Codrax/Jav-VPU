package jav.vpu

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.request.receive
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing

/**
 * HTTP API (see PROTOCOL.md):
 *
 *   GET  /health
 *   GET  /status
 *   POST /vpu/events                 – events from voice activation
 *   GET  /transcripts?after=<id>     – transcripts newer than id, oldest first
 *   GET  /live                       – the utterance in progress (live words), 204 if none
 *   POST /transcribe[?fast=true]     – body: 16 kHz mono s16 WAV → Transcript (testing); fast → LiveTranscript
 */
class VpuServer(private val vpu: VpuEngine) {
    private var server: EmbeddedServer<*, *>? = null

    fun start(host: String, port: Int) {
        server = embeddedServer(CIO, port = port, host = host) {
            install(ContentNegotiation) { json(VpuJson) }
            routing {
                get("/health") { call.respondText("ok") }
                get("/status") { if (authorized()) call.respond(vpu.status()) }
                post("/vpu/events") {
                    if (!authorized()) return@post
                    val e = try {
                        VpuJson.decodeFromString(VaEvent.serializer(), call.receiveText())
                    } catch (ex: Exception) {
                        call.respondText("bad event: ${ex.message}", status = HttpStatusCode.BadRequest)
                        return@post
                    }
                    vpu.onVaEvent(e)
                    call.respond(HttpStatusCode.NoContent)
                }
                get("/transcripts") {
                    if (!authorized()) return@get
                    val after = call.request.queryParameters["after"]?.toLongOrNull() ?: 0L
                    call.respond(vpu.transcripts.value.filter { it.id > after }.reversed())
                }
                get("/live") {
                    if (!authorized()) return@get
                    val l = vpu.live.value
                    if (l == null) call.respond(HttpStatusCode.NoContent) else call.respond(l)
                }
                post("/transcribe") {
                    if (!authorized()) return@post
                    val pcm = try {
                        Wav.decode(call.receive<ByteArray>())
                    } catch (ex: Exception) {
                        call.respondText("expected a 16 kHz mono 16-bit WAV body: ${ex.message}", status = HttpStatusCode.BadRequest)
                        return@post
                    }
                    if (call.request.queryParameters["fast"] == "true") {
                        call.respond(vpu.transcribeFast(pcm))
                        return@post
                    }
                    val t = vpu.transcribeNow(pcm)
                    if (t == null) call.respondText(vpu.snapshot.value.lastError ?: "failed", status = HttpStatusCode.InternalServerError)
                    else call.respond(t)
                }
            }
        }.start(wait = false)
        vpu.log(LogLevel.INFO, "VPU API on http://$host:$port (events: POST /vpu/events)")
    }

    private suspend fun RoutingContext.authorized(): Boolean {
        val token = vpu.config.value.authToken
        if (token.isEmpty() || call.request.headers["Authorization"] == "Bearer $token") return true
        call.respond(HttpStatusCode.Unauthorized)
        return false
    }

    fun stop() {
        server?.stop(200, 1_000)
        server = null
    }
}
