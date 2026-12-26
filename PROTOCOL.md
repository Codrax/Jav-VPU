# VPU protocol (v0.1)

All JSON, UTF-8. Times are Unix epoch milliseconds. Base `http://{listenHost}:{listenPort}` (default
`127.0.0.1:7710`). If `authToken` is set, every route except `/health` needs `Authorization: Bearer {authToken}`.

| method & path | what | response |
|---|---|---|
| `GET /health` | liveness | `ok` |
| `GET /status` | state | Status |
| `WS /va` | voice activation's socket: events in, audio on request, session commands out (`Jav-VPU-VoiceActivation/PROTOCOL.md`) | – |
| `GET /transcripts?after=<id>` | transcripts with id > `after`, oldest first (in RAM, last `keepTranscripts`) | `[Transcript]` |
| `GET /live` | the utterance being spoken right now (live words), updated every `liveIntervalMs` | LiveTranscript, or 204 if nobody is talking |
| `POST /transcribe[?fast=true]` | body: 16 kHz mono 16-bit WAV. Transcribes it now (testing; never sent to the brain). `fast=true`: one live-mode pass | Transcript (fast: LiveTranscript) |

How events become utterances:
- `wake` (not a rewake): an utterance starts `preRollMs` (8 s) before the event, so words said before the wake word count.
- `speech_end`: the utterance ends here; its audio is asked from VA over the socket right away and queued for Whisper.
  The next utterance starts here.
- `speech_resume`: the user talks again.
- `sleep` while the user was talking (no `speech_end` since): what's left is transcribed.

To the brain (`brainUrl`, default `ws://127.0.0.1:7740/vpu`, empty = off): the VPU keeps a WebSocket open and
sends every VA event, live text and transcript in order (format: `Jav-Brain/PROTOCOL.md`); the brain sends
`{"type":"extend","ms"}` / `{"type":"end"}` back, which the VPU passes on to voice activation. If the brain isn't
running, that's logged once and retried quietly.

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

LiveTranscript (fast decode of the utterance so far; the Transcript at speech end replaces it):
```json
{"sessionId":"4ac808dc50","text":"Actually, make it something by","audioStart":1798211290100,"audioEnd":1798211292300,
 "decodeMs":52,"revision":41}
```

Status:
```json
{"module":"jav-vpu","version":"0.1.0","deviceId":"…","state":"IDLE","model":"whisper/ggml-base.bin",
 "modelLoaded":true,"language":"en","threads":8,"sessionId":null,"queue":0,"transcripts":3,"lastTranscriptId":3,"now":…}
```
`state`: LOADING, IDLE, FETCHING, TRANSCRIBING, ERROR.
