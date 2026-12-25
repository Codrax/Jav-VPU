package jav.vpu.desktop

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import jav.vpu.LogLevel
import jav.vpu.VpuConfig
import jav.vpu.VpuEngine
import jav.vpu.VpuJson
import jav.vpu.VpuServer
import jav.vpu.Wav
import jav.vpu.WhisperSpeechToText
import jav.vpu.debugui.VpuDebugScreen
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetAddress
import java.time.LocalTime
import kotlin.system.exitProcess

private const val USAGE = """
Jav VPU (voice processing unit): Whisper transcription of everything said in a voice-activation session

  --debug-ui            open the realtime debug window
  --config <file>       JSON config (default: ./vpu-config.json if present)
  --models <dir>        model folder (default: ./models)
  --port <port>         override listenPort (7710)
  --va-url <url>        override vaControlUrl
  --language <code>     override language (auto, en, ro, …)
  --transcribe <wav>    transcribe one 16 kHz WAV, print it, exit
  --fast [--headroom N] with --transcribe: use the live-partial mode (timed; tuning)
  --render-png <file>   after 8 s, render the debug UI offscreen to a PNG and exit
"""

fun main(args: Array<String>) {
    val opts = parseArgs(args)
    if ("help" in opts) { println(USAGE.trimIndent()); return }

    val configFile = File(opts["config"] ?: "vpu-config.json")
    var config = if (configFile.isFile) VpuJson.decodeFromString(VpuConfig.serializer(), configFile.readText()) else VpuConfig()
    if (config.deviceId.isBlank()) config = config.copy(deviceId = runCatching { InetAddress.getLocalHost().hostName }.getOrDefault("desktop"))
    opts["port"]?.toIntOrNull()?.let { config = config.copy(listenPort = it) }
    opts["va-url"]?.let { config = config.copy(vaControlUrl = it) }
    opts["language"]?.let { config = config.copy(language = it) }

    val modelDir = File(opts["models"] ?: "models")
    val modelFile = File(config.model).let { if (it.isAbsolute) it else File(modelDir, config.model) }
    val startup = mutableListOf<String>()
    val stt = if (modelFile.isFile) WhisperSpeechToText.open(modelFile.absolutePath) { startup += it }
              else jav.vpu.MissingSpeechToText("model not found: ${modelFile.absolutePath} (run scripts/fetch-models.sh)")
    val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 8)
    val engine = VpuEngine(config, stt, threads, System::currentTimeMillis)
    startup.forEach { engine.log(LogLevel.DEBUG, it) }

    opts["transcribe"]?.let { path ->
        if ("fast" in opts) {   // tuning: the live-partial mode, timed, straight on the recognizer
            opts["headroom"]?.toIntOrNull()?.let { WhisperSpeechToText.FAST_CTX_HEADROOM = it }
            val pcm = Wav.decode(File(path).readBytes())
            repeat(2) {   // first run warms up
                val t0 = System.currentTimeMillis()
                val r = stt.transcribe(pcm, config.language, false, engine.threads, config.prompt, fast = true)
                if (it == 1) println("[fast] ${r.segments.joinToString(" ") { s -> s.text.trim() }} (${pcm.size / 16} ms in ${System.currentTimeMillis() - t0} ms)")
            }
            exitProcess(0)
        }
        val t = runBlocking { engine.transcribeNow(Wav.decode(File(path).readBytes()), "file") }
        if (t == null) { System.err.println(engine.snapshot.value.lastError); exitProcess(1) }
        println("[${t.language}] ${t.text}")
        println("(${t.decodedMs} ms audio, decoded in ${t.decodeMs} ms with ${engine.threads} threads)")
        engine.close()
        exitProcess(0)
    }

    val server = VpuServer(engine)
    try {
        server.start(config.listenHost, config.listenPort)
    } catch (e: Exception) {
        engine.log(LogLevel.ERROR, "VPU API failed to start on port ${config.listenPort}: ${e.message}")
    }
    Runtime.getRuntime().addShutdownHook(Thread { server.stop(); engine.close() })

    opts["render-png"]?.let { out ->
        Thread.sleep(8_000)
        val scene = androidx.compose.ui.ImageComposeScene(760, 1300, androidx.compose.ui.unit.Density(1f)) { VpuDebugScreen(engine) }
        scene.render(0)
        val img = scene.render(1_000_000_000)
        File(out).writeBytes(img.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)!!.bytes)
        scene.close()
        println("Rendered $out")
        exitProcess(0)
    }

    if ("debug-ui" in opts) {
        application {
            Window(
                onCloseRequest = ::exitApplication,
                title = "Jav · VPU · debug",
                state = rememberWindowState(width = 760.dp, height = 980.dp),
            ) {
                VpuDebugScreen(engine, onConfigChange = { saveConfig(configFile, it) })
            }
        }
        exitProcess(0)
    } else {
        runBlocking {
            launch {
                engine.logEvents.collect { e ->
                    println("${LocalTime.now().toString().take(12)} ${e.level.name.padEnd(5)} ${e.message}")
                }
            }
            awaitCancellation()
        }
    }
}

private fun saveConfig(file: File, config: VpuConfig) {
    val pretty = kotlinx.serialization.json.Json(from = VpuJson) { prettyPrint = true }
    file.writeText(pretty.encodeToString(VpuConfig.serializer(), config))
}

private fun parseArgs(args: Array<String>): Map<String, String> {
    val out = mutableMapOf<String, String>()
    var i = 0
    val flags = setOf("debug-ui", "help", "fast")
    while (i < args.size) {
        val key = args[i].removePrefix("--").removePrefix("-")
        if (key in flags || key == "h") { out[if (key == "h") "help" else key] = "true"; i++; continue }
        out[key] = args.getOrElse(i + 1) { "" }
        i += 2
    }
    return out
}
