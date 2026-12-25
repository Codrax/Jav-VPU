package jav.vpu

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess

/** Talks to voice activation's control API, and forwards transcripts to [VpuConfig.transcriptUrl]. */
class VaClient {
    private val http = HttpClient(CIO) {
        install(HttpTimeout) { requestTimeoutMillis = 5_000; connectTimeoutMillis = 2_000 }
        expectSuccess = false
    }

    /** Last [ms] of audio from VA's ring buffer (GET /audio/recent). */
    suspend fun recentAudio(baseUrl: String, token: String, ms: Long): FloatArray {
        val res = http.get("${baseUrl.trimEnd('/')}/audio/recent") {
            parameter("ms", ms)
            if (token.isNotEmpty()) header("Authorization", "Bearer $token")
        }
        check(res.status.isSuccess()) { "VA /audio/recent → ${res.status}" }
        return Wav.decode(res.bodyAsBytes())
    }

    suspend fun postTranscript(url: String, transcript: Transcript) {
        val res = http.post(url) {
            contentType(ContentType.Application.Json)
            setBody(VpuJson.encodeToString(Transcript.serializer(), transcript))
        }
        check(res.status.isSuccess()) { "$url → ${res.status}" }
    }

    fun close() = http.close()
}
