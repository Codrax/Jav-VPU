# Jav-VPU

Voice processing unit for **Jav**, a local-first voice assistant. v0.1 transcribes everything said in a
voice-activation session with Whisper (whisper.cpp, `ggml-base.en`), live while you talk, on the PC and on Android.
Nothing leaves the device.

![debug UI](docs/debug-ui.png)

```bash
git clone --recursive git@github.com:Codrax/Jav-VPU.git && cd Jav-VPU
./scripts/fetch-models.sh
./gradlew :app-desktop:runDebug          # PC, with the debug window
./gradlew :app-android:installDebug      # Android (debug build has the debug UI)
```
Then run voice activation (`Jav-VPU-VoiceActivation`) and say "Jav". API: [PROTOCOL.md](PROTOCOL.md).

Needs: JDK 21 (Gradle provisions it), CMake + a C++ compiler for the desktop build, Android SDK + NDK for Android.

Licenses: whisper.cpp and the ggml Whisper models are MIT.
