# VPU protocol (v0.1)

All JSON, UTF-8. Times are Unix epoch milliseconds. Base `http://{listenHost}:{listenPort}` (default
`127.0.0.1:7710`). If `authToken` is set, every route except `/health` needs `Authorization: Bearer {authToken}`.

| method & path | what | response |
|---|---|---|
| `GET /health` | liveness | `ok` |
| `GET /status` | state | Status |
| `POST /vpu/events` | events from voice activation (format: `Jav-VPU-VoiceActivation/PROTOCOL.md`) | 204 |
| `GET /transcripts?after=<id>` | transcripts with id > `after`, oldest first (in RAM, last `keepTranscripts`) | `[Transcript]` |
| `POST /transcribe` | body: 16 kHz mono 16-bit WAV. Transcribes it now (testing) | Transcript |

How events become utterances:
- `wake` (not a rewake): an utterance starts `preRollMs` (8 s) before the event, so words said before the wake word count.
- `speech_end`: the utterance ends here; it is fetched from VA (`GET /audio/recent`) right away and queued for Whisper.
  The next utterance starts here.
- `speech_resume`: the user talks again.
- `sleep` while the user was talking (no `speech_end` since): what's left is transcribed.

Transcript (also POSTed to `transcriptUrl` if set):
```json
{"id":3,"sessionId":"075175b6e710","deviceId":"codrut-desktop","audioStart":1798210690100,"audioEnd":1798210692600,
 "text":"Actually, make it something by Daft Punk.","language":"en",
 "segments":[{"startMs":0,"endMs":2400,"text":" Actually, make it something by Daft Punk.","noSpeech":0.01}],
 "trigger":"speech_end","audioMs":3040,"decodedMs":2500,"decodeMs":529,"dropped":0,"keyword":"jav"}
```
`trigger`: `wake` (a new session cut the previous one short), `speech_end`, `sleep`, `manual` (debug button),
`upload` (`POST /transcribe`), `file` (CLI). `segments[].startMs/endMs` are relative to `audioStart`.
`noSpeech`: Whisper's no-speech probability; segments above `noSpeechThreshold` are dropped (`dropped` counts them).

Status:
```json
{"module":"jav-vpu","version":"0.1.0","deviceId":"…","state":"IDLE","model":"whisper/ggml-base.bin",
 "modelLoaded":true,"language":"auto","threads":8,"sessionId":null,"queue":0,"transcripts":3,"lastTranscriptId":3,"now":…}
```
`state`: LOADING, IDLE, FETCHING, TRANSCRIBING, ERROR.
