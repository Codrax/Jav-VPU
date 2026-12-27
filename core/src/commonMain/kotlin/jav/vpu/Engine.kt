package jav.vpu

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the debug UI shows. */
data class VpuSnapshot(
    val state: VpuState = VpuState.LOADING,
    val sessionId: String? = null,
    val queue: Int = 0,
    val eventsReceived: Int = 0,
    val lastEvent: String? = null,
    val lastEventAt: Long? = null,
    val transcribed: Int = 0,
    val failed: Int = 0,
    val audioSecondsTotal: Double = 0.0,
    val decodeSecondsTotal: Double = 0.0,
    val lastDecodeMs: Long? = null,
    val lastAudioMs: Long? = null,
    val lastError: String? = null,
    val sttName: String = "",
    val modelLoaded: Boolean = false,
    /** Live (partial) decoding: passes run and the last one's decode time. */
    val livePasses: Int = 0,
    val lastLiveMs: Long? = null,
)

/**
 * The VPU pipeline (for now: Whisper only).
 *
 * VA events → [Segmenter] → fetch the utterance from VA's ring buffer right away (it only keeps ~20 s)
 * → queue → Whisper, one at a time → [transcripts] (+ optional POST to `transcriptUrl`).
 *
 * Live: while the user talks, every `liveIntervalMs` the utterance so far is fetched and decoded in Whisper's
 * fast mode → [live]. The final transcript replaces it at speech end. Finals always go first.
 */
class VpuEngine(
    initialConfig: VpuConfig,
    val stt: SpeechToText,
    private val defaultThreads: Int,
    private val clock: () -> Long,
    workDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val scope = CoroutineScope(SupervisorJob() + workDispatcher)
    private val _config = MutableStateFlow(initialConfig)
    val config: StateFlow<VpuConfig> = _config.asStateFlow()

    private val _snapshot = MutableStateFlow(VpuSnapshot(state = if (stt.loaded) VpuState.IDLE else VpuState.ERROR,
        sttName = stt.name, modelLoaded = stt.loaded, lastError = if (stt.loaded) null else stt.name))
    val snapshot: StateFlow<VpuSnapshot> = _snapshot.asStateFlow()

    private val _transcripts = MutableStateFlow<List<Transcript>>(emptyList())
    /** Newest first. */
    val transcripts: StateFlow<List<Transcript>> = _transcripts.asStateFlow()

    private val _live = MutableStateFlow<LiveTranscript?>(null)
    /** The utterance in progress, or null. */
    val live: StateFlow<LiveTranscript?> = _live.asStateFlow()

    private val _log = MutableStateFlow<List<LogEntry>>(emptyList())
    val log: StateFlow<List<LogEntry>> = _log.asStateFlow()
    private val _logEvents = MutableSharedFlow<LogEntry>(extraBufferCapacity = 256)
    val logEvents: SharedFlow<LogEntry> = _logEvents.asSharedFlow()

    private val segmenter = Segmenter { _config.value.preRollMs }
    private val segLock = Mutex()
    private val fetchQueue = Channel<SegmentJob>(Channel.UNLIMITED)
    private val decodeQueue = Channel<DecodeItem>(Channel.UNLIMITED)
    /** Voice activation's WebSocket (it connects to us): events in, audio on request, commands out. */
    val vaLink = VaLink(::log) { onVaEvent(it) }
    /** The brain's WebSocket: events out; extend / end commands back, passed on to voice activation. */
    val brain by lazy { BrainPush(scope, { _config.value.brainUrl }, ::log) { cmd -> if (!vaLink.command(cmd)) log(LogLevel.WARN, "Brain command dropped: voice activation isn't connected") } }
    private val forward = TranscriptForward()
    /** whisper.cpp's context is single-threaded: finals and live passes take turns. */
    private val sttLock = Mutex()
    private var nextId = 1L
    private var liveRevision = 0L
    /** Last live text per utterance start, to repair finals that dropped the wake phrase (WakePhrase). */
    private val lastLive = LinkedHashMap<Long, String>()

    private class DecodeItem(
        val pcm: FloatArray, val audioStart: Long, val job: SegmentJob,
        val result: CompletableDeferred<Transcript?>? = null,
    )

    val threads: Int get() = _config.value.threads.takeIf { it > 0 } ?: defaultThreads

    init {
        scope.launch { for (job in fetchQueue) fetch(job) }
        scope.launch { for (item in decodeQueue) decode(item) }
        scope.launch { liveLoop() }
        brain.connected   // open the brain's socket now, not at the first event
        log(LogLevel.INFO, "Speech-to-text: ${stt.name}" + if (stt.loaded) " · $threads threads" else "")
    }

    // ------------------------------------------------------------ input

    /** A voice activation event (POST /vpu/events). */
    suspend fun onVaEvent(e: VaEvent) {
        val jobs = segLock.withLock { segmenter.onEvent(e) }
        _snapshot.update {
            it.copy(eventsReceived = it.eventsReceived + 1, lastEvent = e.event, lastEventAt = clock(),
                sessionId = segmenter.currentSession)
        }
        log(LogLevel.DEBUG, "VA ${e.event}" + (e.keyword?.let { " ($it)" } ?: "") + " · session ${e.sessionId}")
        jobs.forEach { enqueueFetch(it) }
        brain.session(e)
    }

    /** Transcribe the last [ms] of VA audio now, without a wake word (debug button). */
    fun transcribeRecent(ms: Long) {
        val now = clock()
        enqueueFetch(SegmentJob(null, now - ms, now, "manual", null, Segmenter.DEFAULT_RING_MS))
    }

    /** Transcribe uploaded audio (POST /transcribe) and wait for the result. */
    /** Transcribes uploaded / file audio (testing): shown and returned, never sent to the brain. */
    suspend fun transcribeNow(pcm: FloatArray, trigger: String = "upload"): Transcript? {
        val now = clock()
        val done = CompletableDeferred<Transcript?>()
        val job = SegmentJob(null, now - pcm.size * 1000L / SAMPLE_RATE, now, trigger, null, 0)
        decodeQueue.send(DecodeItem(pcm, job.from, job, done))
        bumpQueue(+1)
        return done.await()
    }

    /**
     * A piece of an audio file (16 kHz mono, up to ~30 s), full quality, for transcribing files (Javy's voice notes): shares
     * the recognizer with live speech, one piece at a time, so Jav keeps hearing the owner in between.
     */
    suspend fun transcribePiece(pcm: FloatArray): SttResult {
        val cfg = _config.value
        if (!stt.loaded) return SttResult("", emptyList(), "no speech model: ${stt.name}")
        val input = if (pcm.size < MIN_SAMPLES) pcm.copyOf(MIN_SAMPLES) else pcm
        return sttLock.withLock { stt.transcribe(input, cfg.language, cfg.translate, threads, "", fast = false) }
    }

    /** One fast (live-mode) pass on uploaded audio: for measuring live speed on a device. */
    suspend fun transcribeFast(pcm: FloatArray): LiveTranscript {
        val cfg = _config.value
        val now = clock()
        val input = if (pcm.size < MIN_SAMPLES) pcm.copyOf(MIN_SAMPLES) else pcm
        val t0 = clock()
        val r = sttLock.withLock { stt.transcribe(input, liveLanguage(cfg), cfg.translate, threads, cfg.prompt, fast = true) }
        val text = collapseRepeats(r.segments.joinToString(" ") { it.text.trim() }.trim())
        return LiveTranscript(null, r.error ?: text, now - pcm.size * 1000L / SAMPLE_RATE, now, clock() - t0, 0)
    }

    /** The language the last final was in: live partials use it instead of detecting every half second. */
    @Volatile private var lastLanguage = ""

    private fun liveLanguage(cfg: VpuConfig): String {
        val ls = cfg.languages
        return if (ls.size > 1) lastLanguage.takeIf { it in ls } ?: ls.first() else cfg.language
    }

    fun updateConfig(c: VpuConfig) {
        val old = _config.value
        _config.value = c
        if (c.modelFile != old.modelFile) log(LogLevel.WARN, "Model change takes effect after a restart")
        log(LogLevel.INFO, "Config updated")
    }

    fun clearTranscripts() { _transcripts.value = emptyList() }

    fun status() = _snapshot.value.let { s ->
        VpuStatus(
            deviceId = _config.value.deviceId, state = s.state, model = _config.value.model, modelLoaded = s.modelLoaded,
            language = _config.value.language, threads = threads, sessionId = s.sessionId, queue = s.queue,
            transcripts = _transcripts.value.size, lastTranscriptId = _transcripts.value.firstOrNull()?.id, now = clock(),
        )
    }

    // ------------------------------------------------------------ pipeline

    private fun enqueueFetch(job: SegmentJob) {
        fetchQueue.trySend(job)
        bumpQueue(+1)
    }

    private suspend fun fetch(job: SegmentJob) {
        val cfg = _config.value
        setState(VpuState.FETCHING)
        try {
            val now = clock()
            val wantMs = now - job.from
            val ring = job.ringMs.takeIf { it > 0 } ?: Segmenter.DEFAULT_RING_MS
            if (wantMs > ring) log(LogLevel.WARN, "Utterance longer than VA keeps (${(wantMs / 1000.0).fmt(1)} s > ${ring / 1000} s): the start is lost")
            val audio = vaLink.recentAudio(minOf(wantMs, ring))
            // The buffer ends at ~now. Cut [from, to) out of it.
            val endIdx = (audio.size - msToSamples(now - job.to)).coerceIn(0, audio.size)
            val startIdx = (endIdx - msToSamples(job.to - job.from)).coerceIn(0, endIdx)
            val pcm = audio.copyOfRange(startIdx, endIdx)
            val audioStart = job.to - pcm.size * 1000L / SAMPLE_RATE
            decodeQueue.send(DecodeItem(pcm, audioStart, job))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            bumpQueue(-1)
            fail("Couldn't get audio from voice activation: ${e.message ?: e::class.simpleName}")
        }
    }

    private suspend fun decode(item: DecodeItem) {
        val cfg = _config.value
        val job = item.job
        var result: Transcript? = null
        try {
            if (!stt.loaded) { fail("No speech model: ${stt.name}"); return }
            var pcm = item.pcm
            var offsetMs = 0L
            if (cfg.trimSilence) {
                val r = AudioMath.speechRange(pcm)
                offsetMs = r.first * 1000L / SAMPLE_RATE
                pcm = pcm.copyOfRange(r.first, r.last + 1)
            }
            // No voice in it (owner: background noise and breathing became words): not transcribed at all.
            val voiced = AudioMath.voicedMs(pcm)
            if (cfg.minVoicedMs > 0 && voiced < cfg.minVoicedMs) {
                log(LogLevel.INFO, "No voice in ${(pcm.size / SAMPLE_RATE.toDouble()).fmt(1)} s (${voiced} ms voiced): not transcribed")
                return
            }
            // Whisper wants at least 1 s.
            if (pcm.size < MIN_SAMPLES) pcm = pcm.copyOf(MIN_SAMPLES)
            setState(VpuState.TRANSCRIBING)
            val t0 = clock()
            val r = sttLock.withLock { stt.transcribe(pcm, cfg.language, cfg.translate, threads, cfg.prompt, fast = cfg.fastFinals) }
            if (r.language.isNotEmpty()) lastLanguage = r.language
            val decodeMs = clock() - t0
            if (r.error != null) { fail("Whisper: ${r.error}"); return }
            // Each segment needs some voice of its own: Whisper writes made-up sentences over noise next to real speech.
            val kept = r.segments.filter { it.noSpeech <= cfg.noSpeechThreshold && it.text.isNotBlank() && !Hallucinations.stock(it.text) &&
                (cfg.minVoicedMs <= 0 || AudioMath.voicedMs(pcm, msToSamples(it.startMs), msToSamples(it.endMs)) >= minOf(cfg.minVoicedMs, 120)) }
            val decoded = collapseRepeats(kept.joinToString(" ") { it.text.trim() }.trim())   // finals loop too (fast mode most)
            val text = WakePhrase.restore(synchronized(lastLive) { lastLive[job.from] }, decoded)
            if (text != decoded) log(LogLevel.DEBUG, "Restored the start from the live text: \"$decoded\" → \"$text\"")
            val audioMs = item.pcm.size * 1000L / SAMPLE_RATE
            val decodedMs = pcm.size * 1000L / SAMPLE_RATE
            val t = Transcript(
                id = nextId++, sessionId = job.sessionId, deviceId = cfg.deviceId,
                audioStart = item.audioStart + offsetMs, audioEnd = item.audioStart + offsetMs + decodedMs,
                text = text, language = r.language,
                segments = kept.map { it.copy(startMs = it.startMs + offsetMs, endMs = it.endMs + offsetMs) },
                trigger = job.trigger, audioMs = audioMs, decodedMs = decodedMs, decodeMs = decodeMs,
                dropped = r.segments.size - kept.size, keyword = job.keyword,
            )
            result = t
            _transcripts.update { (listOf(t) + it).take(cfg.keepTranscripts) }
            _snapshot.update {
                it.copy(transcribed = it.transcribed + 1, audioSecondsTotal = it.audioSecondsTotal + decodedMs / 1000.0,
                    decodeSecondsTotal = it.decodeSecondsTotal + decodeMs / 1000.0, lastDecodeMs = decodeMs, lastAudioMs = decodedMs)
            }
            val rtf = if (decodedMs > 0) decodeMs.toDouble() / decodedMs else 0.0
            log(LogLevel.INFO, "#${t.id} [${t.language}] \"${t.text.ifEmpty { "(nothing)" }}\" · ${(decodedMs / 1000.0).fmt(1)} s in $decodeMs ms (×${rtf.fmt(2)})")
            // Test audio (POST /transcribe, --transcribe) never reaches the brain: a speed test on the phone said "Call me
            // on my S23…" and the brain called the owner's brother twice.
            if (t.text.isNotBlank() && job.trigger !in TEST_TRIGGERS) brain.transcript(t, clock())
            if (cfg.transcriptUrl.isNotBlank()) scope.launch {
                try { forward.post(cfg.transcriptUrl, t) }
                catch (e: Exception) { log(LogLevel.WARN, "Forwarding transcript failed: ${e.message}") }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            fail("Transcription failed: ${e.message ?: e::class.simpleName}")
        } finally {
            // The final transcript replaces the live text of the same utterance.
            if (job.sessionId != null) _live.update { if (it != null && it.audioStart == job.from) null else it }
            item.result?.complete(result)
            bumpQueue(-1)
        }
    }

    // ------------------------------------------------------------ live

    private suspend fun liveLoop() {
        while (true) {
            val interval = _config.value.liveIntervalMs
            if (interval <= 0 || !stt.loaded) { delay(500); continue }
            delay(interval)
            val job = segLock.withLock { segmenter.live(clock()) }
            if (job == null) {
                // Nobody talking and nothing waiting for a final: drop stale live text (e.g. session ended in silence).
                if (_snapshot.value.queue == 0 && segmenter.currentSession == null) _live.value = null
                continue
            }
            if (_snapshot.value.queue > 0) continue   // a final is waiting: it goes first
            try {
                livePass(job)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log(LogLevel.DEBUG, "Live pass skipped: ${e.message ?: e::class.simpleName}")
            }
        }
    }

    private suspend fun livePass(job: SegmentJob) {
        val cfg = _config.value
        val ring = job.ringMs.takeIf { it > 0 } ?: Segmenter.DEFAULT_RING_MS
        var pcm = vaLink.recentAudio(minOf(job.to - job.from, ring))
        val audioStart = job.to - pcm.size * 1000L / SAMPLE_RATE
        if (cfg.trimSilence) {
            val r = AudioMath.speechRange(pcm, marginMs = 200)
            pcm = pcm.copyOfRange(r.first, r.last + 1)
        }
        // Noise and breathing aren't shown as live words either.
        if (cfg.minVoicedMs > 0 && AudioMath.voicedMs(pcm, enoughMs = cfg.minVoicedMs) < cfg.minVoicedMs) return
        if (pcm.size < MIN_SAMPLES) pcm = pcm.copyOf(MIN_SAMPLES)
        val t0 = clock()
        val r = sttLock.withLock { stt.transcribe(pcm, liveLanguage(cfg), cfg.translate, threads, cfg.prompt, fast = true) }
        val ms = clock() - t0
        _snapshot.update { it.copy(livePasses = it.livePasses + 1, lastLiveMs = ms) }
        if (r.error != null) return
        // Only publish if this utterance is still the one being spoken (its final may already be queued).
        val still = segLock.withLock { segmenter.live(clock()) }
        if (still == null || still.from != job.from) return
        val text = collapseRepeats(r.segments.filter { it.noSpeech <= cfg.noSpeechThreshold && !Hallucinations.stock(it.text) }.joinToString(" ") { it.text.trim() }.trim())
        val l = LiveTranscript(job.sessionId, text, job.from, job.to, ms, ++liveRevision)
        if (text.isNotBlank()) synchronized(lastLive) { lastLive[job.from] = text; while (lastLive.size > 8) lastLive.remove(lastLive.keys.first()) }
        _live.value = l
        if (text.isNotBlank()) brain.live(l, cfg.deviceId, clock())
    }

    private fun bumpQueue(d: Int) = _snapshot.update {
        val q = (it.queue + d).coerceAtLeast(0)
        it.copy(queue = q, state = if (q == 0 && it.state != VpuState.ERROR) VpuState.IDLE else it.state)
    }

    private fun setState(s: VpuState) = _snapshot.update { it.copy(state = s) }

    private fun fail(msg: String) {
        _snapshot.update { it.copy(failed = it.failed + 1, lastError = msg) }
        log(LogLevel.ERROR, msg)
    }

    fun log(level: LogLevel, message: String) {
        val e = LogEntry(clock(), level, message)
        _log.update { (it + e).takeLast(300) }
        _logEvents.tryEmit(e)
    }

    fun close() {
        scope.cancel()
        brain.close()
        forward.close()
        stt.close()
    }

    private fun msToSamples(ms: Long) = (ms * SAMPLE_RATE / 1000).toInt()

    private companion object {
        const val MIN_SAMPLES = SAMPLE_RATE * 11 / 10
    }
}

/** Triggers of test audio: transcribed, but not passed on to the brain. */
internal val TEST_TRIGGERS = setOf("upload", "file")
