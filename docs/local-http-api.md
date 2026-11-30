# VoxSherpa Local HTTP Server — User & Developer Guide (v2)

> **⚠️ Beta / Pre-Release Notice:**  
> This documentation is written for the **beta version of VoxSherpa TTS**. The Local HTTP Server feature is **not fully released to the public yet** and will become available over time as upcoming updates roll out.

> **Online Docs:** [https://codebysonu95.github.io/VoxSherpa-TTS/docs/site/docs/local-http.html](https://codebysonu95.github.io/VoxSherpa-TTS/docs/site/docs/local-http.html)  
> **SillyTavern Guide:** [sillytavern-integration.md](./sillytavern-integration.md)  
> **Related Issues:** [CodeBySonu95/VoxSherpa-TTS#55](https://github.com/CodeBySonu95/VoxSherpa-TTS/issues/55) • [SillyTavern/SillyTavern#6227](https://github.com/SillyTavern/SillyTavern/issues/6227)

VoxSherpa includes a built-in **Local HTTP Server (API v2)** that lets external apps, browsers, scripts, and **SillyTavern** (on Termux or another device on your Wi-Fi) generate speech using all of your installed offline voices (**Kokoro**, **Supertonic V3**, **Piper / VITS**, and **Pocket TTS**) — without changing Android System TTS settings.

---

## Part 1 — For Users (Quick Setup)

### 1. Enable the Server
1. Open **VoxSherpa** and go to the **Settings** tab.
2. Tap **Local HTTP Server**.
3. Turn ON the main **Local HTTP Server** switch.
   - On Android 13+, allow the notification permission so Android keeps the server running reliably in the background.

### 2. Choose Your Connection Mode
- **This Device Only (Default — Recommended for Termux):**
  - Keep **Allow Wi-Fi / LAN** turned **OFF**.
  - Use the **Device URL**: `http://127.0.0.1:9595`
  - Works 100% offline — even without Wi-Fi or mobile data.
- **Wi-Fi / LAN Mode (For PC, Laptop, or Other Devices):**
  - Turn **ON** **Allow Wi-Fi / LAN**.
  - For your security on shared Wi-Fi, **Require API Token** automatically turns **ON** and generates a random secret token (such as `vox_...`) if none is set yet. You can copy it in one tap or edit it anytime.
  - Connect your phone and PC to the same Wi-Fi network (or mobile hotspot), then copy the **Wi-Fi / LAN URL** shown in the sheet (for example `http://192.168.1.15:9595`).

### 3. Automatic Defaults & RAM Management
- **Port:** Default is **`9595`** (editable whenever the server is stopped, `1024`–`65535`).
- **Inherits Your App Settings:** Client apps only need to send `"text"` — speed, pitch, voice, style, emotion tags, smart punctuation, and multi-speaker settings automatically inherit what you already configured in VoxSherpa (and senior developers can override any parameter per request).
- **Test in Browser (Web Playground):** While the server is running, open `http://127.0.0.1:9595/` in your browser (or your LAN URL from a PC) to try voices, streaming, and advanced options directly.
- **Automatic RAM Management:** You never need to load or unload voice models manually. VoxSherpa loads the requested voice on demand and frees idle model memory automatically after 3 minutes of inactivity or when Android requests memory.

---

## Part 2 — For Developers (REST API v2 Reference)

### Base URL, Limits & Security
- **Loopback (same device / Termux):** `http://127.0.0.1:9595`
- **LAN (when Wi-Fi / LAN is enabled):** `http://<phone-ip>:9595`
- **Max Text Length:** **`20,000` characters** per request (exceeding this returns `400 INVALID_REQUEST`).
- **Speaker Playback Guard:** `"output": "play"` and `"output": "both"` (playing audio on the phone speaker) are restricted to `localhost` (`127.0.0.1` / `::1`) or LAN requests authenticated with a valid API token. Unauthenticated LAN playback attempts return `401 UNAUTHORIZED`.
- **CORS & Private Network Access (PNA):** Enabled on all responses (`Access-Control-Allow-Origin: *`, `Access-Control-Allow-Private-Network: true`). HTTP `OPTIONS` preflight requests always return `200 OK` and bypass API token authentication so browser-based apps work cleanly.

### Authentication
When **Require API Token** is enabled (auto-enabled whenever **Allow Wi-Fi / LAN** is turned on), include your token using any of:
- `Authorization: Bearer <your-token>`
- `X-API-Key: <your-token>`
- Query parameter: `?token=<your-token>`

---

### Endpoints Overview

| Method & Path | Description |
| :--- | :--- |
| `GET /` | Built-in Web Playground & quick tester HTML page |
| `GET /api/health` | Server readiness, active engine, loaded model, queue depth, features, uptime |
| `GET /api/schema` | Self-describing API v2 schema, parameter ranges, and error codes |
| `GET /api/voices` | List all installed voices & capabilities (`?voice_id=...&details=true` for deep inspection) |
| `GET /api/voices/{voice_id}` | Inspect exact `speaker_count`, `sample_rate`, and expanded `speakers[]` for a voice |
| `POST /api/tts` | Synthesize speech from JSON body (WAV/PCM, optional chunked `stream: true`) |
| `GET /api/tts` | Synthesize speech via URL query parameters |
| `POST /api/stop` | Cancel active or queued HTTP synthesis (optional `{"request_id": "..."}`) |
| `POST /api/unload` | Immediately release the active ONNX model from RAM without stopping the server |

---

### 1. `GET /api/health`
Check whether the server is ready, which model is loaded, and what features are supported.

**Response (`200 OK`, `application/json`):**
```json
{
  "status": "ok",
  "app": "VoxSherpa",
  "version": "6.0",
  "api_version": 2,
  "active_engine": "kokoro",
  "loaded_model": "Kokoro 53 Speakers",
  "active_request_id": null,
  "busy": false,
  "queue_depth": 0,
  "uptime_ms": 48210,
  "features": [
    "wav",
    "pcm",
    "stream",
    "emotion_tags",
    "smart_punctuation",
    "multi_speaker_tags",
    "clean_markdown",
    "noise_scale",
    "device_playback"
  ]
}
```

---

### 2. `GET /api/voices` & `GET /api/voices/{voice_id}`
Returns all downloaded/installed voices ready for use. Multi-speaker Piper models report `"is_multi_speaker": true` cleanly without eagerly loading heavy models into RAM; call `GET /api/voices/{voice_id}` (or `?voice_id=...&details=true`) whenever you need the exact `speaker_count` and full `speakers[]` list.

**Voice ID Formats:**
- **Kokoro:** `kokoro:<voice_key>` (e.g., `kokoro:af_heart`, `kokoro:am_adam`, `kokoro:hf_alpha`)
- **Supertonic V3:** `supertonic:<voice_key>` (e.g., `supertonic:F1`–`supertonic:F5`, `supertonic:M1`–`supertonic:M5`)
- **Piper / VITS:** `piper:<model_name>#<speaker_id>` (e.g., `piper:Cori-medium#0`, `piper:Libritts-high#12`)
- **Pocket TTS:** `pocket:<voice_name>` (e.g., `pocket:Narrator`)

**Response (`200 OK`, `application/json`):**
```json
{
  "default_voice": "piper:Cori-medium#0",
  "supertonic_languages": [
    { "code": "en", "name": "English" },
    { "code": "hi", "name": "Hindi" }
  ],
  "voices": [
    {
      "voice_id": "kokoro:af_heart",
      "name": "Heart (Kokoro • English Female)",
      "engine": "kokoro",
      "language": "English",
      "language_code": "en",
      "gender": "Female",
      "speaker_id": 3,
      "is_multi_speaker": false,
      "speaker_count": 53,
      "capabilities": {
        "emotion_tags": true,
        "speaker_tags": false,
        "noise_scale": false,
        "steps": false,
        "language_override": false,
        "default_sample_rate": 24000
      }
    },
    {
      "voice_id": "piper:Libritts-high#0",
      "name": "Libritts-high (Piper Multi-Speaker • English)",
      "engine": "piper",
      "language": "English",
      "language_code": "en",
      "gender": "Multi",
      "speaker_id": 0,
      "is_multi_speaker": true,
      "speaker_count": null,
      "capabilities": {
        "emotion_tags": true,
        "speaker_tags": true,
        "noise_scale": true,
        "steps": false,
        "language_override": false,
        "default_sample_rate": 22050
      }
    }
  ]
}
```

---

### 3. `POST /api/tts` (and `GET /api/tts`)
Synthesizes text and returns or streams audio. Minimal example (inherits all app defaults):
```json
{
  "text": "Hello from VoxSherpa!"
}
```

Full advanced example:
```json
{
  "text": "[whispers] Welcome back! [normal] Ready for our next adventure?",
  "voice_id": "kokoro:af_heart",
  "speaker_id": 0,
  "speed": 1.0,
  "pitch": 1.0,
  "silence_scale": 0.25,
  "emotion_tags": true,
  "smart_punctuation": true,
  "multi_speaker_tags": false,
  "clean_markdown": true,
  "style": "normal",
  "noise_scale": 0.667,
  "noise_scale_w": 0.80,
  "language": "en",
  "steps": 8,
  "format": "wav",
  "stream": true,
  "output": "return",
  "request_id": "chat-msg-42"
}
```

| Field | Type | Required | Default | Description |
| :--- | :--- | :--- | :--- | :--- |
| `text` | `string` | **Yes** | — | Input text or dialogue script (max **`20,000`** chars). |
| `voice_id` | `string` | No | App active voice | ID from `/api/voices` (short keys like `af_heart` or `M1` also work). |
| `speaker_id` | `int` | No | From `#id` or `0` | Numeric speaker override for multi-speaker models. |
| `speed` | `float` | No | App speed | Speech rate (`0.5` – `2.0`). |
| `pitch` | `float` | No | App pitch | Pitch multiplier (`0.5` – `1.5`). |
| `silence_scale` | `float` | No | App silence scale | Pause duration scale (`0.0` – `1.0`). |
| `emotion_tags` | `boolean` | No | App setting | Enables `[whispers]`, `[angry]`, `[sad]`, `[sarcastic]`, `[giggles]`, `[normal]`. |
| `smart_punctuation` | `boolean` | No | App setting | Adds natural pauses after punctuation (`,`, `!`, `?`, `.`, `...`). |
| `multi_speaker_tags` | `boolean` | No | App setting | Enables `[speakerN]` dialogue speaker switching mid-text. |
| `clean_markdown` | `boolean` | No | `false` | Strips markdown (`*actions*`, `**bold**`, `` `code` ``, links) before synthesis. |
| `style` | `string` | No | App style | `"audiobook"`, `"normal"`, or `"expressive"` (Piper / VITS). |
| `noise_scale` | `float` | No | From `style` | Direct Piper/VITS `noise_scale` override (`0.0` – `1.5`). |
| `noise_scale_w` | `float` | No | From `style` | Direct Piper/VITS `noise_scale_w` override (`0.0` – `1.5`). |
| `language` | `string` | No | App / model lang | ISO language code (e.g., `en`, `hi`, `ja`) for Supertonic V3 (31 languages). |
| `steps` | `int` | No | App steps | Supertonic diffusion steps (`1` – `16`). |
| `format` | `string` | No | `"wav"` | `"wav"` (default, 16-bit mono RIFF/WAV) or `"pcm"` (raw 16-bit LE mono PCM). |
| `stream` | `boolean` | No | `false` | When `true` (with `output: "return"`), streams sentence-by-sentence via chunked HTTP (`X-VoxSherpa-Stream: true`). |
| `output` | `string` | No | `"return"` | `"return"` (HTTP audio), `"play"` (phone speaker), or `"both"`. (`"play"`/`"both"` over LAN require a valid API Token.) |
| `request_id` | `string` | No | Auto UUID | Custom ID for targeted `POST /api/stop` cancellation. |

**Success Response (`200 OK`):**
- **Content-Type:** `audio/wav` (or `audio/pcm`; or `application/json` when `output="play"`)
- **Headers:** `X-VoxSherpa-Request-Id`, `X-VoxSherpa-Engine`, `X-VoxSherpa-Voice`, `X-VoxSherpa-Sample-Rate`, and `X-VoxSherpa-Duration-Ms` (or `X-VoxSherpa-Stream: true` when `stream: true`)

---

### 4. `POST /api/stop` & `POST /api/unload`
- **`POST /api/stop`** → Cancels active or queued synthesis (`{"request_id": "..."}` optional; omitting `request_id` cancels the currently active synthesis).
- **`POST /api/unload`** → Frees the loaded ONNX model from RAM while keeping the HTTP server running (`200 OK`: `{"unloaded": true}`).

---

### 5. Error Responses
All errors return JSON with a fixed machine-readable `code` and descriptive `error`:

```json
{
  "code": "VOICE_NOT_FOUND",
  "error": "Voice not found or model not downloaded: kokoro:af_heart"
}
```

| HTTP Status | `code` | Meaning |
| :--- | :--- | :--- |
| `400` | `INVALID_REQUEST` | Missing/empty `text`, `text > 20,000` chars, unsupported `format`, or malformed JSON |
| `401` | `UNAUTHORIZED` | API Token missing/invalid, or unauthenticated LAN request tried `output="play"`/`"both"` |
| `404` | `VOICE_NOT_FOUND` | Unknown `voice_id`, missing model files, or `speaker_id` out of range |
| `409` | `CANCELLED` | Aborted via `POST /api/stop` |
| `503` | `ENGINE_BUSY` | Engine busy past the wait timeout or queue limit reached |
| `500` | `SYNTHESIS_FAILED` | Model load or audio generation failure |

---

## Part 3 — Code Examples

### cURL
```bash
# Check server status
curl -H "Authorization: Bearer <your-token>" http://127.0.0.1:9595/api/health

# Minimal WAV generation (uses VoxSherpa app defaults)
curl -X POST http://127.0.0.1:9595/api/tts \
  -H "Authorization: Bearer <your-token>" \
  -H "Content-Type: application/json" \
  -d '{"text":"Hello from VoxSherpa!"}' \
  --output speech.wav

# Chunked streaming WAV with Kokoro voice + markdown cleaning
curl -X POST http://127.0.0.1:9595/api/tts \
  -H "Authorization: Bearer <your-token>" \
  -H "Content-Type: application/json" \
  -d '{"text":"*smiles* Welcome back! Ready for a story?","voice_id":"kokoro:af_heart","clean_markdown":true,"stream":true}' \
  --output stream.wav
```

### Python (`requests`)
```python
import requests

BASE_URL = "http://127.0.0.1:9595"
HEADERS = {"Authorization": "Bearer YOUR_TOKEN_IF_ENABLED"}

voices = requests.get(f"{BASE_URL}/api/voices", headers=HEADERS).json()["voices"]
print(f"Found {len(voices)} voices")

with requests.post(
    f"{BASE_URL}/api/tts",
    headers=HEADERS,
    json={
        "text": "Welcome! This audio was generated offline on Android.",
        "voice_id": "kokoro:af_heart",
        "stream": True,
        "clean_markdown": True,
    },
    stream=True,
    timeout=60,
) as resp:
    resp.raise_for_status()
    with open("output.wav", "wb") as f:
        for chunk in resp.iter_content(chunk_size=8192):
            if chunk:
                f.write(chunk)
```

### JavaScript (`fetch`)
```javascript
const BASE_URL = "http://127.0.0.1:9595";
const TOKEN = ""; // Set when Require API Token is enabled

async function speak(text, voiceId = "kokoro:af_heart") {
  const headers = { "Content-Type": "application/json" };
  if (TOKEN) headers["Authorization"] = `Bearer ${TOKEN}`;

  const res = await fetch(`${BASE_URL}/api/tts`, {
    method: "POST",
    headers,
    body: JSON.stringify({ text, voice_id: voiceId, clean_markdown: true }),
  });
  if (!res.ok) {
    const err = await res.json();
    throw new Error(`[${err.code}] ${err.error}`);
  }
  const blob = await res.blob();
  const audio = new Audio(URL.createObjectURL(blob));
  await audio.play();
}
```
