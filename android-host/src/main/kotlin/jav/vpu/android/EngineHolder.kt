package jav.vpu.android

import android.content.Context
import jav.vpu.modelFile
import android.os.Build
import android.util.Log
import jav.vpu.LogLevel
import jav.vpu.MissingSpeechToText
import jav.vpu.VpuConfig
import jav.vpu.upgraded
import jav.vpu.VpuEngine
import jav.vpu.VpuJson
import jav.vpu.VpuServer
import jav.vpu.WhisperSpeechToText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

/** Process-wide owner of the engine, shared by the service and the activities. */
object EngineHolder {
    private const val TAG = "JavVPU"
    private const val PREFS = "jav_vpu"
    private const val KEY_CONFIG = "config"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _engine = MutableStateFlow<VpuEngine?>(null)
    val engine: StateFlow<VpuEngine?> = _engine.asStateFlow()
    private val _status = MutableStateFlow("Not running")
    /** What's happening before the engine exists (copying / loading the model). */
    val status: StateFlow<String> = _status.asStateFlow()
    private var server: VpuServer? = null
    private var startJob: Job? = null
    private var logJob: Job? = null

    @Synchronized
    fun start(context: Context) {
        if (_engine.value != null || startJob?.isActive == true) return
        val app = context.applicationContext
        startJob = scope.launch {
            val config = loadConfig(app)
            val startup = mutableListOf<String>()
            val stt = try {
                val model = modelFile(app, config.modelFile)
                val npu = config.processor != "cpu" && File(app.applicationInfo.nativeLibraryDir, "libggml-htp-v73.so").isFile
                if (npu) {
                    // The NPU loader finds the DSP half (libggml-htp-v73.so) through ADSP_LIBRARY_PATH: the app's extracted
                    // native libraries, then the vendor's usual places. Set before the model loads (same as the brain).
                    val dirs = listOf(app.applicationInfo.nativeLibraryDir, "/vendor/dsp/cdsp", "/vendor/lib/rfsa/adsp", "/system/lib/rfsa/adsp", "/dsp")
                    android.system.Os.setenv("ADSP_LIBRARY_PATH", dirs.joinToString(";"), true)
                    android.system.Os.setenv("GGML_HEXAGON_DEVICES", "HTP0", true)
                }
                _status.value = "Loading ${model.name}${if (npu) " on the NPU" else ""}…"
                jav.vpu.IdleSpeechToText({ WhisperSpeechToText.open(model.absolutePath, accelerator = npu) { startup += it } },
                    config.unloadAfterMin * 60_000L, System::currentTimeMillis).also { it.load() }
            } catch (e: Exception) {
                MissingSpeechToText(e.message ?: "model error")
            }
            // Big cores of a phone SoC; Whisper gets slower with more (little cores drag it down).
            val e = VpuEngine(config, stt, defaultThreads = 4, clock = System::currentTimeMillis)
            logJob = scope.launch {
                e.logEvents.collect {
                    when (it.level) {
                        LogLevel.ERROR -> Log.e(TAG, it.message)
                        LogLevel.WARN -> Log.w(TAG, it.message)
                        LogLevel.INFO -> Log.i(TAG, it.message)
                        LogLevel.DEBUG -> Log.d(TAG, it.message)
                    }
                }
            }
            startup.forEach { e.log(LogLevel.DEBUG, it) }
            server = VpuServer(e).also {
                try { it.start(config.listenHost, config.listenPort) }
                catch (ex: Exception) { e.log(LogLevel.ERROR, "VPU API failed: ${ex.message}") }
            }
            _status.value = "Running"
            _engine.value = e
        }
    }

    /** Reloads Whisper with the saved config (the processor changed). */
    fun restart(context: Context) { stop(); start(context) }

    /** The speech models on this phone: the APK's and any pushed to the external files dir (whisper/). */
    fun speechModels(context: Context): List<String> {
        val names = mutableSetOf<String>()
        runCatching { context.assets.list("whisper") }.getOrNull()?.let { names += it }
        context.getExternalFilesDir(null)?.let { java.io.File(it, "whisper").list() }?.let { names += it }
        return jav.vpu.speechModels(names)
    }

    /** The processor choices this phone has: the NPU only when the APK was built with it. */
    fun processors(context: Context): List<String> =
        if (java.io.File(context.applicationInfo.nativeLibraryDir, "libggml-htp-v73.so").isFile) listOf("auto", "npu", "cpu") else emptyList()

    @Synchronized
    fun stop() {
        startJob?.cancel()
        val e = _engine.value
        _engine.value = null
        server?.stop(); server = null
        e?.close()
        logJob?.cancel()
        _status.value = "Not running"
    }

    /**
     * Where the model comes from, first match wins:
     *  1. an absolute path
     *  2. the app's external files dir, e.g. `adb push ggml-small.en.bin /sdcard/Android/data/com.codrutsoft.jav.vpu/files/whisper/`
     *     (swap models without rebuilding the APK; set `model` to `whisper/ggml-small.en.bin`)
     *  3. the APK's assets, copied to app storage once (C can't open assets by path).
     */
    private fun modelFile(context: Context, path: String): File {
        File(path).takeIf { it.isAbsolute && it.isFile }?.let { return it }
        context.getExternalFilesDir(null)?.let { File(it, path) }?.takeIf { it.isFile }?.let { return it }
        return assetModel(context, path)
    }

    private fun assetModel(context: Context, assetPath: String): File {
        val out = File(context.filesDir, assetPath)
        val size = try {
            context.assets.openFd(assetPath).use { it.length }
        } catch (e: java.io.IOException) {
            error("model $assetPath is not in the APK or in ${context.getExternalFilesDir(null)}")
        }
        // Old models copied by earlier versions: 150+ MB each, remove.
        out.parentFile?.listFiles { f -> f.name.endsWith(".bin") && f.name != out.name }?.forEach { it.delete() }
        if (out.isFile && out.length() == size) return out
        _status.value = "Preparing the speech model (first start)…"
        out.parentFile?.mkdirs()
        val tmp = File(out.path + ".part")
        context.assets.open(assetPath).use { input -> tmp.outputStream().use { input.copyTo(it, 1 shl 20) } }
        check(tmp.renameTo(out)) { "could not write $out" }
        return out
    }

    fun loadConfig(context: Context): VpuConfig {
        val json = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_CONFIG, null)
        val cfg = json?.let { runCatching { VpuJson.decodeFromString(VpuConfig.serializer(), it).upgraded() }.getOrNull() } ?: VpuConfig()
        return if (cfg.deviceId.isBlank()) cfg.copy(deviceId = "${Build.MANUFACTURER} ${Build.MODEL}") else cfg
    }

    fun saveConfig(context: Context, config: VpuConfig) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_CONFIG, VpuJson.encodeToString(VpuConfig.serializer(), config)).apply()
    }
}
