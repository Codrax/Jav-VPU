# Jav-VPU

Part of **Jav** ("YOU-DEVICE"), a local-first voice assistant built from separate modules that the main app
brings together. This repo is the **VPU** (voice processing unit). Overall architecture: `../CLAUDE.md`.
Its input is the **voice activation** module (`../Jav-VPU-VoiceActivation`), which owns the mic.

## What it does (v0.1: transcription only)
1. Listens on `127.0.0.1:7710`; voice activation (VA) connects its WebSocket to `/va` and keeps it open (`VaLink`):
   events in, audio on request, session commands out (VA's PROTOCOL.md).
2. `Segmenter` turns session events into utterances: `wake` starts one `preRollMs` (8 s) *before* the wake word
   (so "Yo, can you change this song, Jav?" is whole), each `speech_end` closes one, the next starts there;
   `sleep` while the user is still talking flushes the rest.
3. Right away asks VA for that audio over the socket (VA keeps only ~20 s in RAM), then queues it.
4. Whisper (whisper.cpp, `ggml-base.en.bin`, English only) transcribes, one at a time. Results: debug UI,
   log, `GET /transcripts`, pushed to the brain over a WebSocket the VPU keeps open (`brainUrl`, BrainPush.kt:
   session events + live text + transcripts in order; the brain's extend / end come back and go on to VA) and
   optionally POSTed to `transcriptUrl`.
5. **Live**: while the user talks (`Segmenter.live()`), every `liveIntervalMs` (500) the utterance so far is pulled
   and decoded in Whisper's *fast mode* (`audio_ctx` sized to the audio + 64 frames, single segment, no timestamps,
   no temperature fallback, `max_tokens` capped by duration) → `VpuEngine.live` / `GET /live` / the debug UI's
   LIVE card (words that changed since the last update are green). The final transcript replaces it at speech end.
   Finals have priority (`sttLock`, live skips while a final is queued). `collapseRepeats` removes Whisper loops
   on cut-off words. The owner wants words to appear in real time; the brain should later consume live text too
   (start thinking before the user finishes).

Not yet (planned VPU features): speaker ID (owner vs guests), addressee detection ("was this said to Jav?"),
live streaming from VA instead of pulling. Everything said in a session is transcribed for now.

Wire format: **PROTOCOL.md**. VA's side: `../Jav-VPU-VoiceActivation/PROTOCOL.md`.

## Layout
```
core/            KMP (jvm + android). All logic, no UI.
  src/commonMain   VpuConfig, Protocol (VaEvent, Transcript), Segmenter (pure), VpuEngine (fetch → decode queues),
                   VaLink (VA's socket), BrainPush (socket to the brain), VpuServer (Ktor CIO), Wav/AudioMath
  src/whisperShared  WhisperNative (JNI) + WhisperSpeechToText. Plain folder compiled into BOTH jvmMain and
                   androidMain (same JNI signature on both). Not a KMP source set.
  src/commonTest   Segmenter + audio tests
native/          CMakeLists.txt + jni/jav_whisper.cpp → libjavwhisper.so (whisper.cpp static inside)
  whisper.cpp/     git submodule, pinned to v1.9.6
debug-ui/        KMP Compose: VpuDebugScreen (desktop window + Android debug APK)
app-desktop/     JVM host: CLI, headless or --debug-ui; Gradle task buildNative runs CMake with the host compiler
android-host/    Android library: EngineHolder, the native build (same CMake project, NDK), the packaged Whisper model
                 (used by app-android and by the Javy app)
app-android/     VpuService (FGS, specialUse) on top of android-host
  src/debug        DebugActivity (Compose).  src/release: LauncherActivity (plain Views)
models/whisper/  ggml-base.bin (NOT committed; scripts/fetch-models.sh). Android: packaged as an asset, copied
                 to filesDir on first start (C can't open assets by path).
```

## Commands
```bash
git submodule update --init                      # whisper.cpp
./scripts/fetch-models.sh                        # ggml-base.bin (148 MB)
./gradlew :core:jvmTest
./gradlew :app-desktop:run                       # headless, logs to stdout (builds libjavwhisper first)
./gradlew :app-desktop:runDebug                  # debug window
java -Djava.library.path=app-desktop/build/native -cp "$(./gradlew -q :app-desktop:printClasspath 2>/dev/null | tail -1)" \
     jav.vpu.desktop.MainKt --transcribe clip.wav    # one-off; 16 kHz mono 16-bit WAV
curl -X POST --data-binary @clip.wav 127.0.0.1:7710/transcribe   # same, against a running VPU
./gradlew :app-android:assembleDebug             # ~165 MB APK (148 MB is the model). If it balloons, :app-android:clean
./gradlew :app-android:installDebug
```
`--render-png out.png` renders the debug UI offscreen after 8 s and exits. `--transcribe x.wav --fast [--headroom N]`
times the live mode; `POST /transcribe?fast=true` does the same on a device (adb forward tcp:17710 tcp:7710).
End-to-end on the PC: run the VPU, then VA with `--wav <file>` (it connects to ws://127.0.0.1:7710/va by default).
VA's `training/out/test_positives.wav` wakes reliably; synthetic "Hey Jav" clips often don't.
printClasspath output starts with CMake's log on the first run: take the last line.

## Environment facts (this PC)
- Same as VA: Gradle daemon on JDK 21 (`gradle/gradle-daemon-jvm.properties`), Android SDK `~/.android/sdk`,
  compileSdk 37.1. NDK 28.2 + SDK CMake 3.22.1 were auto-installed by AGP (owner OK'd the NDK download).
- Desktop native build uses system cmake 4.x + ninja/gcc. JAVA_HOME for CMake's FindJNI is set from the toolchain.
- The JVM runs with a Romanian locale: never print floats from C (`std::to_string` gave `0,004`). The JNI JSON
  sends no-speech probability as an integer per 10 000.

## Conventions / decisions
- Android app ID `com.codrutsoft.jav.vpu` for BOTH debug and release (no suffix). Release is debug-signed for now.
- Debug UI: swipeable tabs Dashboard / Settings / Logs (`DebugTabs`, same in VA).
- Notification (`NotificationLook`, src/debug vs src/release): debug = detailed, tap opens DebugActivity;
  release = minimal and silent (IMPORTANCE_MIN). Android requires one for a foreground service, so it can't be removed.
- Segmenter stays pure (events in, jobs out, no clock). Test it.
- Fetch immediately, decode later: VA's buffer is ~20 s; decoding can lag behind, fetching must not.
- One Whisper call at a time (`decodeQueue`), whisper.cpp context isn't thread-safe.
- Audio stays in RAM (local-first). Transcripts are kept in RAM only (`keepTranscripts`).
- Whisper `prompt` defaults to "Jav, Javy, Jarvis." so it spells the wake word instead of "Jove".
- whisper.cpp is built Release even in debug APKs (it's unusable unoptimized). arm64 build targets
  armv8.2-a+fp16+dotprod (S23 and most phones since 2018). No OpenMP (ggml thread pool), so nothing extra to ship.
- Ports: VPU = 7710 (`/va` WebSocket, HTTP API). It dials the brain (7740, `/vpu`). VA has no port any more.

## Model choice (2026-12-25)
Owner asked for better letters/numbers ("S2" came out as "AS TO"). Test set: 108 Piper clips with letters/numbers
("S2", "S23", "A4", "B12", "USB C", "HDMI", "404", "7:30", …) + 48 plain commands, 6 held-out voices.

| model | letters/numbers | plain WER | PC full / fast | S23 full / fast |
|---|---|---|---|---|
| base (multilingual, old default) | 88 % | 5.7 % | 0.28 s / 0.05 s | ~2.7 s / ~0.4 s |
| **base.en (default)** | **94 %** | **4.8 %** | **0.28 s / 0.05 s** | **~2.4–2.9 s / ~0.4 s** |
| small.en-q5_1 | 94 % | 2.6 % | 1.1 s / 0.16 s | ~9 s / ~1.1 s |
| small.en | 94 % | 3.4 % | 1.0 s / 0.17 s | ~14 s |
| medium.en-q5_0 | 89 % | 1.8 % | 3.6 s / 0.57 s | (not run: too slow) |
| large-v3-turbo-q5_0 | 97 % (70 clips) | – | 6.3 s / 0.7 s | (not run) |

- base.en is the only one fast enough on the phone; bigger models mostly help plain speech, not letters.
- The remaining misses are acoustically ambiguous ("call me on my S2" → "my stew"); every model gets "Galaxy S2".
  A prompt full of alphanumeric examples did NOT help (94 % either way). What would: the owner's own vocabulary in
  `prompt`, a bigger model on the PC/server, or the brain fixing it from context.
- Fast (live) mode costs ~10 points on letters/numbers; finals fix it.
- Tools: `--bench <dir> --model <file> [--prompt …]` (JSON lines). The phone app loads a model from
  `/sdcard/Android/data/com.codrutsoft.jav.vpu/files/<model>` if present (adb push, set `model`), so models can be
  swapped without rebuilding the APK. Only `ggml-base.en.bin` is packaged (`stageModel` task).

## Measured
- PC (8 threads): 16 s of speech in ~0.6 s; a 2 s utterance ~0.3–0.5 s (full mode always encodes a 30 s window).
  Live (fast) passes: 35–120 ms → live text ~2×/s.
- S23 (4 threads): 16 s in ~4.3 s; a 2–6 s utterance ~2.7–3 s full, **0.4–0.7 s fast** → live text ~1×/s. End-to-end VA → VPU on the phone works over localhost between the two APKs.
- E2E test (Piper voice through VA `--wav`): "I think this playlist is getting boring. Yo, can you change the song,
  Jav?" / "And turn the volume up a little." / "Actually, make it something by Daft Punk." – each ~0.5 s after speech end.

## Known limits / next steps
- Default `language` is **en** (owner's choice). `auto` misdetected short non-English clips (Romanian came out as
  Bulgarian on the phone); with `en`, non-English speech gets transcribed as (bad) English.
- Utterances longer than VA's buffer (20 s) lose their start. Fix: stream audio over the socket while a session is open.
- Final passes on the phone take ~3 s after speech end (full 30 s window). Options: finals in fast mode with more
  headroom (~4× faster, check accuracy), ggml-base-q5_1 (57 MB). GPU (Vulkan / Metal) is off.
- Live passes re-decode the whole utterance each time (cost grows with length); fine for normal sentences.
- Whisper hallucinates on noise sometimes; `noSpeechThreshold` + silence trimming help, a VAD gate would help more.
- Speaker ID and addressee detection: not started.
- iOS: not targeted yet.

- Whisper's full decode sometimes drops the wake phrase that the live decode kept ("Yo Javy, what…" →
  ", what…"), more with the `prompt` "Jav, Javy, Jarvis." (synthetic clips: name kept 15/20; other prompt
  wordings 16/20; no prompt 4/20 but never dropped, only misspelled). `WakePhrase.restore` puts the missing
  leading words back from the last live text of the same utterance when the final looks clipped.
- `fastFinals` (owner, off by default): finals decoded in the live (fast) mode. Switch in the debug Settings tab and in Javy.
- `collapseRepeats` runs on finals too (it only ran on live text): fast-mode decodes of short, silence-padded audio
  repeat the phrase ("Open music. Open music. …", owner's bug). A phrase of 2+ words repeated twice is collapsed;
  punctuation-only tokens don't break a repeat.

## Quantized model + phone NPU (2026-12-26)
- Default model is now **ggml-base.en-q8_0.bin** (82 MB; `VpuConfig.upgraded()` moves saved configs off the 16-bit
  file; the PC falls back to the 16-bit one if q8_0 isn't fetched). 15 Piper sentences with letters/numbers on the S23:
  q8_0 gives the same text as f16 on all 15; q4_0 was worse (4 differences), so not used.
- S23, whisper-cli, 4.7 s sentence, greedy: CPU f16 3.5 s → CPU q8_0 1.3 s → **NPU q8_0 0.76 s** (encode 840 → 104 ms).
  In Javy: full-mode finals ~0.55–0.7 s (were ~2.5 s). Beam search is slower on the NPU (many small batches).
- NPU = ggml's Hexagon backend (registers as a GPU device; `use_gpu`). whisper.cpp puts its KV caches on the main
  backend and the NPU can't run the CPY into them (abort): native/CMakeLists.txt compiles a patched copy of
  src/whisper.cpp with the caches in CPU memory (the submodule stays untouched; the build fails loudly if the line
  moves). ggml comes from the brain's llama.cpp (`JAV_GGML_DIR`, ../Jav-Brain) so Javy ships ONE libggml-htp-v73.so.
- Built only when the Hexagon SDK is installed (same as Jav-Brain's android-host: NDK 29, system CMake). The APK
  extracts native libs (useLegacyPackaging), ADSP_LIBRARY_PATH is set in EngineHolder. `VpuConfig.processor`:
  auto | npu | cpu (chips in the debug Settings tab, a dropdown in Javy's Speech recognition section); changing it
  reloads Whisper (`EngineHolder.restart`). Separate from the brain's processor (owner).

- **Spoken languages** (owner: "set it to ro, it still only understands English"): base.en can't hear anything else.
  `VpuConfig.language` is a list ("en,ro"; "auto" = any); `modelFile` loads ggml-base-q8_0.bin (multilingual, both in the
  APK) unless English alone is picked. Several languages: the JNI detects (whisper_lang_auto_detect) and takes the likeliest
  of those (+~0.2 s on the PC per final); live partials reuse the last final's language. Javy: Settings → Spoken languages.

## PC GPU + model picker (2026-12-27)
- Owner: "large-v3-turbo on GPU". `-DJAV_VULKAN=ON` (app-desktop turns it on when vulkan.h + glslc are there, like the
  brain; `-Pjav.cpu=true` forces CPU) builds against the brain's ggml (`JAV_GGML_DIR`): whisper.cpp's own ggml wants
  SPIRV-Headers for Vulkan, which isn't installed. The option must come before the ggml `add_subdirectory`.
  Desktop opens Whisper with `accelerator = processor != "cpu"`.
- RX 6650 XT, large-v3-turbo-q5_0: 11 s of speech in ~0.55 s (1.5 s the first call), live passes ~0.24 s (CPU: 6.3 s / 0.7 s).
  On a clip without the name it wrote "J.J.:" first: the "Jav, Javy, Jarvis." prompt leaking in.
- `speechModels(names)` / `speechModelName(path)` (VpuConfig.kt): the Whisper files on a device, one per model, smallest
  first; Javy's Settings → Speech models page and `EngineHolder.speechModels` (APK assets + external files dir).
- `VpuEngine.transcribePiece(pcm)` (Javy's voice-note transcriptions): one ≤ 30 s piece at full quality under the same lock as live speech.
- **Voice check** (owner, 2026-12-27: "after it's activated, the voice to text picks up a lot of background noise and breathing as
  voice"; the log had 9 s pieces of noise written as "I'm going to do a little bit of a quick test."): `AudioMath.voicedMs` counts
  30 ms frames that are loud (12 dB over the piece's floor) AND periodic at a voice pitch (autocorrelation > 0.5 at 70–400 Hz).
  A piece with less than `minVoicedMs` (180) isn't transcribed, live or final; each Whisper segment needs 120 ms of its own.
  Measured: Kokoro voices ~75 % voiced; the owner's room noise / breathing 30–150 ms in 2 s. `Hallucinations.stock` drops credit
  lines ("Thanks for watching", "[BLANK_AUDIO]", "Subtitles by…"), never "thanks" / "okay" (said to Jav). VoicedTest.
- Pre-roll only for the wake word (owner: holding the power button mid-conversation took what was said before): a wake by hand
  (source MANUAL / API) starts the utterance at the wake, and a manual rewake cuts there too (`Segmenter.byWord`).
