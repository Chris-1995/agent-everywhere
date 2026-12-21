# Research: speech-to-text on the Pi with OpenCode Go (#162)

Stand 2026-12-21, corrected 2026-12-21 after the owner's note: transcription goes through
OpenCode Go. Earlier draft wrongly recommended OpenRouter/Vosk and is withdrawn.

Sources: OpenCode Go docs (https://opencode.ai/docs/go), Console Inference API docs
(https://opencode.ai/docs/console/api/inference), the live Go model catalog
(`https://opencode.ai/inference/go/v1/models`), `opencode models` and `opencode auth list`
on the Pi, Vosk/Piper docs.

## Bottom line

- **OpenCode Go has no dedicated transcription endpoint.** `/audio/transcriptions` is a
  Console pay-as-you-go endpoint with separate transcription models (whisper, etc.); Go
  does not include those.
- **Go does have audio-capable chat models.** The Go catalog lists `modalities.input`
  with audio types for several chat models, and the Go base URL
  `https://opencode.ai/inference/go` serves every text model through the common APIs.
  That is the OpenCode Go route for transcribing a voice message: send the audio to such
  a chat model with a transcription instruction.
- **Recommendation:** `mimo-v2.6-flash` as default (audio/wav accepted, cheap, ZDR, 60
  monthly allowance on Go), alternatives `mimo-v2.6-pro` or `gemini-4-argon`.
- **Piper is not speech-to-text**; it is local TTS (answer voice). Vosk is a local STT
  option but not part of this route.

## Audio-capable models in the Go catalog (verified 2026-12-21)

| Model ID | Audio inputs | Context | Price per 1M tokens | Go monthly allowance | Notes |
|---|---|---|---|---|---|
| `mimo-v2.6-flash` | `audio/mpeg`, `audio/wav`, `audio/flac`, `audio/mp4`, `audio/ogg` | 1M | $0.14 in / $0.28 out (cache read $0.0028) | 60 | ZDR, no training; API `chat-completions` at `/inference/go/openai/v1`; open weights |
| `mimo-v2.6-pro` | same | 1M | $0.435 in / $0.87 out | 15 | same API, stronger |
| `gemini-4-argon` | `audio/wav`, `audio/mp3`, `audio/mpeg`, `audio/flac`, `audio/ogg`, `audio/l16`, `audio/opus`, `audio/aac`, `audio/m4a`, `audio/webm`, ... | 1M | $4 in / $20 out; audio input $4 per 1M | see console | API `generate-content` at `/inference/go/google/v1beta`; 55-day retention |
| `gemini-decision-1/2` | audio types | 256K | $0.10 in | 10 | decision models (System One), not for free-text transcription |

All 32 other Go chat models accept text only (plus images/video for some), so the three
above are the ones that matter.

## Request shape

Go base URL: `https://opencode.ai/inference/go`; every text model is served through the
common API families (OpenAI Chat Completions, Responses, Anthropic Messages, Gemini).
Go requires `x-opencode-session: <stable id>` on standard requests; decision and embedding
models do not need it.

For `mimo-v2.6-flash` (OpenAI-compatible Chat Completions):

```http
POST https://opencode.ai/inference/go/openai/v1/chat/completions
Authorization: Bearer <OpenCode Go key>
x-opencode-session: <stable id>
Content-Type: application/json

{
  "model": "mimo-v2.6-flash",
  "messages": [{
    "role": "user",
    "content": [
      {"type": "text", "text": "Transkribiere die Sprachnachricht wortgetreu auf Deutsch. Gib nur den Text zurück."},
      {"type": "input_audio", "input_audio": {"format": "wav", "data": "<base64 WAV>"}}
    ]
  }]
}
```

For `gemini-4-argon` the native Gemini shape at
`/inference/go/google/v1beta/models/gemini-4-argon:generateContent` takes a `contents`
list with an inline audio part (`inlineData: {mimeType: "audio/wav", data}`) plus the
instruction text. `audio/l16` raw PCM is accepted by Gemini 4 Argon, not by MiMo, so WAV
wrapping covers both.

Go's chat-completions path translates between API families; whether the
`input_audio` content part is forwarded to MiMo as expected should be confirmed with one
real call in the implementation (the catalog lists the audio modalities for the model;
a failed translation would show as 400 or as a text-only answer). If that happens, call
the model's native API listed in the catalog.

## Key and service

`opencode auth list` shows `OpenCode Go` stored on the Pi (the same key the opencode
service uses). The bridge needs it in its environment (`OPENCODE_API_KEY` or read from
the opencode auth store), and the systemd unit `deploy/agent-everywhere.service` has no
such `Environment=` line today. Do not commit the secret.

## What the bridge needs for CarAudioRecord PCM upload

`CarAudioRecord` does not appear in the repo yet; `bridge.py` accepts JSON bodies only and
stores state under `~/.local/share/agent-everywhere/` (`cards/`, `meta/`, `turns/`).

- Upload endpoint, e.g. `POST /sessions/<id>/audio`, `Content-Type: audio/l16` or
  multipart, raw 16 kHz mono signed-16-bit little-endian PCM. Reject oversized bodies;
  keep the per-session turn lock/409 behaviour of `/say`.
- Wrap PCM in a WAV container (stdlib `wave` or a 44-byte header), base64-encode, send to
  the Go chat model. Chunk long recordings (for example 60 s segments, well under the
  context limit and any proxy timeout; a 60 s 16 kHz mono PCM is about 1.92 MB raw,
  2.6 MB as base64) and join transcripts with German punctuation handling.
- Parse the model's text response; strip a leading "Transkript:" if the model adds one;
  feed the transcript into the existing `/say` turn pipeline so the channel context card,
  turn polling and answers stay the same.
- Timeout and error handling: on HTTP error/timeout return a clear error to the car (no
  phantom turn); retry once on transient errors.
- Audio only in memory or a temp file under `$STATE/audio/` deleted right after
  transcription; never in history.
- Cost: `mimo-v2.6-flash` text input is $0.14 per 1M tokens; audio token accounting for
  MiMo is not separately published in the catalog (unverified). The Go monthly allowance
  is the cap; `opencode.allowance` in responses shows usage. `gemini-4-argon` audio is
  $4 per 1M tokens input, much more expensive.
- Tests: fake Go endpoint covering upload, WAV wrapping, base64 parts, response parsing,
  timeout, error and chunk joining; docs in `docs/operations.md`.

## Vosk and Piper (context)

- **Piper** is local neural text-to-speech (answer voice), not speech recognition.
- **Vosk** is offline speech-to-text: `vosk-model-small-de-0.15` is 45 MB and runs on a
  Pi, German WER 13.75 (Tuda-de); big German models are 1.9-4.4 GB and need more RAM
  than this 4 GB Pi has free. Not part of the chosen route with OpenCode Go.
- README and `docs/architecture.md` still list Vosk as recognition and Piper as voice for
  other channels; the car transcription route uses OpenCode Go.

## Recommendation

Use OpenCode Go `mimo-v2.6-flash` through the Go Chat Completions endpoint with WAV-wrapped
audio from `CarAudioRecord`, base64 `input_audio`, a German transcription instruction and
`x-opencode-session`; keep the model ID in one constant so `mimo-v2.6-pro` or
`gemini-4-argon` can be swapped in if quality calls for it. Confirm the audio content part
with one real call during implementation.
