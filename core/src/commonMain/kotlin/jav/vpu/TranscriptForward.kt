package jav.vpu

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess

/** POSTs transcripts to [VpuConfig.transcriptUrl] (optional, for other listeners). */
class TranscriptForward {
    private val http = HttpClient(CIO) { install(HttpTimeout) { requestTimeoutMillis = 5_000; connectTimeoutMillis = 2_000 }; expectSuccess = false }

    suspend fun post(url: String, transcript: Transcript) {
        val res = http.post(url) { contentType(ContentType.Application.Json); setBody(VpuJson.encodeToString(Transcript.serializer(), transcript)) }
        check(res.status.isSuccess()) { "$url → ${res.status}" }
    }

    fun close() = http.close()
}
