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
import androidx.compose.material3.FilterChip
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
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import jav.vpu.LiveTranscript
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
    /** Where Whisper may run on this host ("auto", "npu", "cpu"); empty = no choice (the PC). */
    processors: List<String> = emptyList(),
) {
    val snap by engine.snapshot.collectAsState()
    val transcripts by engine.transcripts.collectAsState()
    val live by engine.live.collectAsState()
    val log by engine.log.collectAsState()
    val config by engine.config.collectAsState()
    val vaOn by engine.vaLink.connected.collectAsState()
    val brainOn by engine.brain.connected.collectAsState()

    MaterialTheme(colorScheme = darkColorScheme()) {
        Surface(modifier.fillMaxSize()) {
            DebugTabs(
                dashboard = {
                    item { StatusCard(snap, engine.threads, config, vaOn, brainOn) }
                    item {
                        Controls(
                            onRecent = { engine.transcribeRecent(it) },
                            onClear = { engine.clearTranscripts() },
                            hostActions = hostActions,
                        )
                    }
                    item { Text("Transcripts (${transcripts.size})", style = MaterialTheme.typography.titleSmall) }
                    live?.let { l -> item(key = "live") { LiveCard(l) } }
                    if (transcripts.isEmpty() && live == null) item {
                        Text("Nothing yet. Say the wake word, or press \"Transcribe last 10 s\".", color = Color.Gray, fontSize = 13.sp)
                    }
                    items(transcripts.take(50), key = { it.id }) { TranscriptCard(it) }
                },
                settings = {
                    item {
                        ConfigCard(config, processors) {
                            engine.updateConfig(it)
                            onConfigChange(it)
                        }
                    }
                },
                logs = { items(log.asReversed().take(300)) { LogRow(it) } },
            )
        }
    }
}

@Composable
private fun StatusCard(s: VpuSnapshot, threads: Int, cfg: VpuConfig, vaOn: String?, brainOn: Boolean) {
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
                "from VA" to (vaOn?.let { "connected ($it)" } ?: "not connected") + " · ${s.eventsReceived} events" + (s.lastEvent?.let { " · last: $it" } ?: ""),
                "to brain" to (if (brainOn) "connected" else "not connected") + " · ${cfg.brainUrl.ifBlank { "off" }}",
                "done" to "${s.transcribed} transcripts · ${s.failed} failed" +
                    (s.lastDecodeMs?.let { " · last ${((s.lastAudioMs ?: 0) / 1000.0).fmt(1)} s in $it ms" } ?: ""),
                "live" to (if (cfg.liveIntervalMs > 0) "every ${cfg.liveIntervalMs} ms · ${s.livePasses} passes" +
                    (s.lastLiveMs?.let { " · last $it ms" } ?: "") else "off"),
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

private class WordMemory { var last: List<String> = emptyList() }

/** The utterance in progress. Words that changed since the previous update are highlighted. */
@Composable
private fun LiveCard(l: LiveTranscript) {
    val words = l.text.split(' ').filter { it.isNotBlank() }
    val memory = remember { WordMemory() }
    val stable = remember(l.revision) {
        val n = memory.last.zip(words).takeWhile { (a, b) -> a == b }.size
        memory.last = words
        n
    }
    val pulse by rememberInfiniteTransition().animateFloat(
        0.3f, 1f, infiniteRepeatable(tween(600), RepeatMode.Reverse),
    )
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2B24))) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(9.dp).alpha(pulse).clip(CircleShape).background(Busy))
                Spacer(Modifier.width(6.dp))
                Text("LIVE", color = Busy, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(8.dp))
                Text("${((l.audioEnd - l.audioStart) / 1000.0).fmt(1)} s · ${l.decodeMs} ms", fontSize = 11.sp,
                    color = Color.Gray, fontFamily = FontFamily.Monospace)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                buildAnnotatedString {
                    words.forEachIndexed { i, w ->
                        if (i > 0) append(' ')
                        if (i < stable) append(w) else withStyle(SpanStyle(color = Busy)) { append(w) }
                    }
                    if (words.isEmpty()) withStyle(SpanStyle(color = Color.Gray)) { append("…") }
                },
                fontSize = 17.sp,
            )
        }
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
private fun ConfigCard(config: VpuConfig, processors: List<String>, onApply: (VpuConfig) -> Unit) {
    var lang by remember(config) { mutableStateOf(config.language) }
    var threads by remember(config) { mutableStateOf(config.threads.toString()) }
    var preRoll by remember(config) { mutableStateOf((config.preRollMs / 1000.0).toString()) }
    var noSpeech by remember(config) { mutableStateOf(config.noSpeechThreshold.toString()) }
    var liveMs by remember(config) { mutableStateOf(config.liveIntervalMs.toString()) }
    var forward by remember(config) { mutableStateOf(config.transcriptUrl) }
    var brainUrl by remember(config) { mutableStateOf(config.brainUrl) }
    var prompt by remember(config) { mutableStateOf(config.prompt) }
    var translate by remember(config) { mutableStateOf(config.translate) }
    var trim by remember(config) { mutableStateOf(config.trimSilence) }
    var fastFinals by remember(config) { mutableStateOf(config.fastFinals) }
    var processor by remember(config) { mutableStateOf(config.processor) }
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
            OutlinedTextField(liveMs, { liveMs = it }, Modifier.fillMaxWidth(), label = { Text("live update every ms (0 = off)") }, singleLine = true)
            OutlinedTextField(prompt, { prompt = it }, Modifier.fillMaxWidth(), label = { Text("prompt (spelling hints, e.g. names)") }, singleLine = true)
            OutlinedTextField(brainUrl, { brainUrl = it }, Modifier.fillMaxWidth(), label = { Text("AI brain URL (empty = off)") }, singleLine = true)
            OutlinedTextField(forward, { forward = it }, Modifier.fillMaxWidth(), label = { Text("also forward transcripts to (empty = off)") }, singleLine = true)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(translate, { translate = it }); Spacer(Modifier.width(8.dp)); Text("translate to English", fontSize = 13.sp)
                Spacer(Modifier.width(20.dp))
                Switch(trim, { trim = it }); Spacer(Modifier.width(8.dp)); Text("trim silence", fontSize = 13.sp)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(fastFinals, { fastFinals = it }); Spacer(Modifier.width(8.dp))
                Text("faster finals (live mode: ~4× quicker, a bit worse on letters/numbers)", fontSize = 13.sp)
            }
            if (processors.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("processor (reloads the model)", fontSize = 13.sp, modifier = Modifier.weight(1f))
                processors.forEach { p -> FilterChip(processor == p, { processor = p }, label = { Text(p) }) }
            }
            Button(onClick = {
                onApply(
                    config.copy(
                        language = lang.trim().lowercase().ifEmpty { "auto" },
                        threads = threads.toIntOrNull()?.coerceIn(0, 64) ?: config.threads,
                        preRollMs = preRoll.toDoubleOrNull()?.let { (it * 1000).toLong().coerceIn(0, 20_000) } ?: config.preRollMs,
                        noSpeechThreshold = noSpeech.toFloatOrNull()?.coerceIn(0f, 1f) ?: config.noSpeechThreshold,
                        transcriptUrl = forward.trim(),
                        brainUrl = brainUrl.trim(),
                        prompt = prompt.trim(),
                        liveIntervalMs = liveMs.toLongOrNull()?.coerceIn(0, 10_000) ?: config.liveIntervalMs,
                        translate = translate,
                        trimSilence = trim,
                        fastFinals = fastFinals,
                        processor = processor,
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
