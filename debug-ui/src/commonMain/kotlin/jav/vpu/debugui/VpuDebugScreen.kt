package jav.vpu.debugui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import jav.vpu.LogEntry
import jav.vpu.LogLevel
import jav.vpu.Transcript
import jav.vpu.VpuConfig
import jav.vpu.VpuEngine
import jav.vpu.VpuSnapshot
import jav.vpu.VpuState
import jav.vpu.fmt

private val Idle = Color(0xFF7A8290)
private val Busy = Color(0xFF3DDC84)
private val Fetch = Color(0xFF4FC3F7)
private val Warn = Color(0xFFFFB300)
private val Error = Color(0xFFFF5370)

private fun stateColor(s: VpuState) = when (s) {
    VpuState.LOADING -> Warn
    VpuState.IDLE -> Idle
    VpuState.FETCHING -> Fetch
    VpuState.TRANSCRIBING -> Busy
    VpuState.ERROR -> Error
}

/** Realtime debug view of the VPU. Shared by the desktop window and the Android debug APK. */
@Composable
fun VpuDebugScreen(
    engine: VpuEngine,
    modifier: Modifier = Modifier,
    onConfigChange: (VpuConfig) -> Unit = {},
    hostActions: @Composable () -> Unit = {},
) {
    val snap by engine.snapshot.collectAsState()
    val transcripts by engine.transcripts.collectAsState()
    val log by engine.log.collectAsState()
    val config by engine.config.collectAsState()

    MaterialTheme(colorScheme = darkColorScheme()) {
        Surface(modifier.fillMaxSize()) {
            LazyColumn(
                Modifier.fillMaxSize().padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item { Spacer(Modifier.height(4.dp)) }
                item { StatusCard(snap, engine.threads, config) }
                item {
                    Controls(
                        onRecent = { engine.transcribeRecent(it) },
                        onClear = { engine.clearTranscripts() },
                        hostActions = hostActions,
                    )
                }
                item { Text("Transcripts (${transcripts.size})", style = MaterialTheme.typography.titleSmall) }
                if (transcripts.isEmpty()) item {
                    Text("Nothing yet. Say the wake word, or press \"Transcribe last 10 s\".", color = Color.Gray, fontSize = 13.sp)
                }
                items(transcripts.take(50), key = { it.id }) { TranscriptCard(it) }
                item {
                    ConfigCard(config) {
                        engine.updateConfig(it)
                        onConfigChange(it)
                    }
                }
                item { Text("Log", style = MaterialTheme.typography.titleSmall) }
                items(log.asReversed().take(150)) { LogRow(it) }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }
}

@Composable
private fun StatusCard(s: VpuSnapshot, threads: Int, cfg: VpuConfig) {
    val color = stateColor(s.state)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(14.dp).clip(CircleShape).background(color))
                Spacer(Modifier.width(10.dp))
                Text(s.state.name, color = color, fontWeight = FontWeight.Bold, fontSize = 22.sp)
                Spacer(Modifier.weight(1f))
                if (s.queue > 0) Text("queue ${s.queue}", color = Warn, fontSize = 13.sp)
            }
            Spacer(Modifier.height(6.dp))
            Text(
                when (s.state) {
                    VpuState.LOADING -> "Loading the model…"
                    VpuState.IDLE -> if (s.sessionId != null) "Session open · waiting for the user to finish a sentence" else "Waiting for voice activation"
                    VpuState.FETCHING -> "Getting audio from voice activation"
                    VpuState.TRANSCRIBING -> "Whisper is transcribing"
                    VpuState.ERROR -> s.lastError ?: "Error"
                },
                fontSize = 15.sp,
            )
            Spacer(Modifier.height(8.dp))
            val rtf = if (s.audioSecondsTotal > 0) s.decodeSecondsTotal / s.audioSecondsTotal else null
            val lines = listOf(
                "model" to s.sttName,
                "decode" to "$threads threads · lang ${cfg.language}${if (cfg.translate) " → en" else ""}" +
                    (rtf?.let { " · avg ×${it.fmt(2)} realtime" } ?: ""),
                "session" to (s.sessionId ?: "–"),
                "from VA" to "${s.eventsReceived} events" + (s.lastEvent?.let { " · last: $it" } ?: "") + " · ${cfg.vaControlUrl}",
                "done" to "${s.transcribed} transcripts · ${s.failed} failed" +
                    (s.lastDecodeMs?.let { " · last ${((s.lastAudioMs ?: 0) / 1000.0).fmt(1)} s in $it ms" } ?: ""),
                "listen" to "http://${cfg.listenHost}:${cfg.listenPort}${if (cfg.authToken.isNotEmpty()) " (token)" else ""}",
            )
            for ((k, v) in lines) {
                Row {
                    Text(k, Modifier.width(72.dp), fontSize = 12.sp, color = Color.Gray)
                    Text(v, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                }
            }
            if (s.lastError != null && s.state != VpuState.ERROR) {
                Spacer(Modifier.height(4.dp))
                Text("last error: ${s.lastError}", fontSize = 12.sp, color = Error)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Controls(onRecent: (Long) -> Unit, onClear: () -> Unit, hostActions: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Button(onClick = { onRecent(10_000) }) { Text("Transcribe last 10 s") }
        OutlinedButton(onClick = { onRecent(20_000) }) { Text("Last 20 s") }
        OutlinedButton(onClick = onClear) { Text("Clear") }
        hostActions()
    }
}

@Composable
private fun TranscriptCard(t: Transcript) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color(0xFF23262E))) {
        Column(Modifier.padding(12.dp)) {
            if (t.text.isEmpty()) Text("(no speech)", fontSize = 16.sp, color = Color.Gray, fontStyle = FontStyle.Italic)
            else Text(t.text, fontSize = 17.sp)
            Spacer(Modifier.height(4.dp))
            val rtf = if (t.decodedMs > 0) t.decodeMs.toDouble() / t.decodedMs else 0.0
            val meta = buildString {
                append("#${t.id} · ${clock(t.audioEnd)} · ${t.trigger}")
                if (t.language.isNotEmpty()) append(" · ${t.language}")
                append(" · ${(t.decodedMs / 1000.0).fmt(1)} s")
                if (t.audioMs != t.decodedMs) append(" (of ${(t.audioMs / 1000.0).fmt(1)})")
                append(" · ${t.decodeMs} ms ×${rtf.fmt(2)}")
                if (t.dropped > 0) append(" · ${t.dropped} dropped")
                t.sessionId?.let { append(" · ${it.take(6)}") }
            }
            Text(meta, fontSize = 11.sp, color = Color.Gray, fontFamily = FontFamily.Monospace)
        }
    }
}

@Composable
private fun ConfigCard(config: VpuConfig, onApply: (VpuConfig) -> Unit) {
    var lang by remember(config) { mutableStateOf(config.language) }
    var threads by remember(config) { mutableStateOf(config.threads.toString()) }
    var preRoll by remember(config) { mutableStateOf((config.preRollMs / 1000.0).toString()) }
    var noSpeech by remember(config) { mutableStateOf(config.noSpeechThreshold.toString()) }
    var va by remember(config) { mutableStateOf(config.vaControlUrl) }
    var forward by remember(config) { mutableStateOf(config.transcriptUrl) }
    var prompt by remember(config) { mutableStateOf(config.prompt) }
    var translate by remember(config) { mutableStateOf(config.translate) }
    var trim by remember(config) { mutableStateOf(config.trimSilence) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Config", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(lang, { lang = it }, Modifier.weight(1f), label = { Text("language (auto, en, ro…)") }, singleLine = true)
                OutlinedTextField(threads, { threads = it }, Modifier.weight(1f), label = { Text("threads (0 = auto)") }, singleLine = true)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(preRoll, { preRoll = it }, Modifier.weight(1f), label = { Text("pre-roll s") }, singleLine = true)
                OutlinedTextField(noSpeech, { noSpeech = it }, Modifier.weight(1f), label = { Text("drop if no-speech >") }, singleLine = true)
            }
            OutlinedTextField(prompt, { prompt = it }, Modifier.fillMaxWidth(), label = { Text("prompt (spelling hints, e.g. names)") }, singleLine = true)
            OutlinedTextField(va, { va = it }, Modifier.fillMaxWidth(), label = { Text("voice activation URL (fallback)") }, singleLine = true)
            OutlinedTextField(forward, { forward = it }, Modifier.fillMaxWidth(), label = { Text("forward transcripts to (empty = off)") }, singleLine = true)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(translate, { translate = it }); Spacer(Modifier.width(8.dp)); Text("translate to English", fontSize = 13.sp)
                Spacer(Modifier.width(20.dp))
                Switch(trim, { trim = it }); Spacer(Modifier.width(8.dp)); Text("trim silence", fontSize = 13.sp)
            }
            Button(onClick = {
                onApply(
                    config.copy(
                        language = lang.trim().lowercase().ifEmpty { "auto" },
                        threads = threads.toIntOrNull()?.coerceIn(0, 64) ?: config.threads,
                        preRollMs = preRoll.toDoubleOrNull()?.let { (it * 1000).toLong().coerceIn(0, 20_000) } ?: config.preRollMs,
                        noSpeechThreshold = noSpeech.toFloatOrNull()?.coerceIn(0f, 1f) ?: config.noSpeechThreshold,
                        vaControlUrl = va.trim(),
                        transcriptUrl = forward.trim(),
                        prompt = prompt.trim(),
                        translate = translate,
                        trimSilence = trim,
                    )
                )
            }) { Text("Apply") }
        }
    }
}

private fun clock(epochMs: Long): String {
    val t = epochMs % 86_400_000
    return "${(t / 3_600_000).toString().padStart(2, '0')}:${(t / 60_000 % 60).toString().padStart(2, '0')}:" +
        "${(t / 1000 % 60).toString().padStart(2, '0')} UTC"
}

@Composable
private fun LogRow(e: LogEntry) {
    val color = when (e.level) {
        LogLevel.DEBUG -> Color.Gray
        LogLevel.INFO -> Color.White
        LogLevel.WARN -> Warn
        LogLevel.ERROR -> Error
    }
    val t = e.time % 86_400_000
    val hms = "${(t / 3_600_000).toString().padStart(2, '0')}:${(t / 60_000 % 60).toString().padStart(2, '0')}:" +
        "${(t / 1000 % 60).toString().padStart(2, '0')}.${(t % 1000).toString().padStart(3, '0')}"
    Text("$hms UTC  ${e.message}", color = color, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
}
