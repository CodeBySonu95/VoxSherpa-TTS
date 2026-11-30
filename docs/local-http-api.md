# VoxSherpa Local HTTP Server — User & Developer Guide

> **Online Docs:** [https://codebysonu95.github.io/VoxSherpa-TTS/docs/site/docs/local-http.html](https://codebysonu95.github.io/VoxSherpa-TTS/docs/site/docs/local-http.html)  
> **SillyTavern Guide:** [sillytavern-integration.md](./sillytavern-integration.md)  
> **Related Issues:** [CodeBySonu95/VoxSherpa-TTS#55](https://github.com/CodeBySonu95/VoxSherpa-TTS/issues/55) • [SillyTavern/SillyTavern#6227](https://github.com/SillyTavern/SillyTavern/issues/6227)

VoxSherpa includes a built-in **Local HTTP Server** that lets external apps, browsers, scripts, and **SillyTavern** (on Termux or another device on your Wi-Fi) generate speech using all of your installed offline voices (**Kokoro**, **Supertonic V3**, **Piper / VITS**, and **Pocket TTS Voice Cloning**) — without changing Android System TTS settings.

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
  - Connect your phone and PC to the same Wi-Fi network (or mobile hotspot).
  - Copy the **Wi-Fi / LAN URL** shown in the sheet (for example `http://192.168.1.15:9595`).

### 3. Optional Settings
- **Port:** Default is **`9595`**. You can edit it whenever the server is stopped (`1024`–`65535`).
- **Require API Token:** Turn this ON and enter a secret key if you are on a shared Wi-Fi network and want requests to require authentication.
- **Test in Browser (Web Playground):** When the server is running, open `http://127.0.0.1:9595/` in any browser on your phone (or `http://<phone-ip>:9595/` from your PC) to test voices and listen directly.
- **Automatic RAM Management:** You don't need to load or unload models manually — VoxSherpa automatically loads the requested voice and frees idle model memory in the background after inactivity or when Android requests memory.

---

## Part 2 — For Developers (REST API Reference)

### Base URL & Defaults
- **Loopback (same device / Termux):** `http://127.0.0.1:9595`
- **LAN (when Wi-Fi / LAN is enabled):** `http://<phone-ip>:9595`
- **CORS & Private Network Access (PNA):** Enabled on all responses (`Access-Control-Allow-Origin: *`, `Access-Control-Allow-Private-Network: true`). HTTP `OPTIONS` preflight requests always return `200 OK` and bypass API token authentication so browser-based apps (such as SillyTavern served on `http://localhost:8000`) work without CORS blocks.

### Authentication (Optional)
When **Require API Token** is enabled in Settings, include your token using any of:
- `Authorization: Bearer <your-token>`
- `X-API-Key: <your-token>`
- Query parameter: `?token=<your-token>`

---

### Endpoints Overview

| Method & Path | Description |
| :--- | :--- |
| `GET /` | Built-in Web Playground & quick tester HTML page |
| `GET /api/health` | Server readiness, active engine, loaded model, busy state, uptime |
| `GET /api/voices` | List all installed voices & speakers across all engines |
| `POST /api/tts` | Synthesize speech from JSON body (returns `audio/wav` or `audio/pcm`) |
| `GET /api/tts` | Synthesize speech via URL query parameters |
| `POST /api/stop` | Cancel the currently running HTTP synthesis |
| `POST /api/unload` | Manually release the currently loaded ONNX model from RAM |

---

### 1. `GET /api/health`
Check whether the server is ready and inspect what engine/model is currently loaded.

**Response (`200 OK`, `application/json`):**
```json
{
  "status": "ok",
  "app": "VoxSherpa",
  "version": "6.0",
  "api_version": 1,
  "active_engine": "kokoro",
  "loaded_model": "Kokoro 53 Speakers",
  "busy": false,
  "uptime_ms": 48210
}
```
- `active_engine`: `"kokoro"`, `"supertonic"`, `"piper"`, `"pocket_clone"`, or `null`.
- `loaded_model`: Name of the model currently in memory, or `null`.

---

### 2. `GET /api/voices`
Returns all downloaded/installed voices ready for use.

**Voice ID Formats:**
- **Kokoro:** `kokoro:<voice_key>` (e.g., `kokoro:af_heart`, `kokoro:am_adam`, `kokoro:hf_alpha`)
- **Supertonic V3:** `supertonic:<voice_key>` (e.g., `supertonic:F1`–`supertonic:F5`, `supertonic:M1`–`supertonic:M5`)
- **Piper / VITS:** `piper:<model_name>#<speaker_id>` (e.g., `piper:en_US-lessac-medium#0`)
- **Pocket TTS (Voice Clone):** `pocket:<voice_name>` (e.g., `pocket:Narrator`)

**Response (`200 OK`, `application/json`):**
```json
{
  "default_voice": "kokoro:hf_alpha",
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
      "speaker_id": 3
    },
    {
      "voice_id": "supertonic:M1",
      "name": "M1 - Lively, Upbeat (Supertonic V3)",
      "engine": "supertonic",
      "language": "Hindi",
      "language_code": "hi",
      "gender": "Male",
      "speaker_id": 5,
      "supports_language_override": true
    },
    {
      "voice_id": "piper:en_US-lessac-medium#0",
      "name": "en_US-lessac-medium (Piper • English)",
      "engine": "piper",
      "language": "English",
      "language_code": "en",
      "gender": "Female",
      "speaker_id": 0
    }
  ]
}
```

---

### 3. `POST /api/tts` (and `GET /api/tts`)
Synthesizes text and streams audio back.

**Request JSON (`POST /api/tts`):**
```json
{
  "text": "Hello from VoxSherpa!",
  "voice_id": "kokoro:af_heart",
  "speed": 1.0,
  "pitch": 1.0,
  "language": "en",
  "style": "normal",
  "steps": 8,
  "speaker_id": 0,
  "format": "wav"
}
```

| Field | Type | Required | Default | Description |
| :--- | :--- | :--- | :--- | :--- |
| `text` | `string` | **Yes** | — | Input text to synthesize. |
| `voice_id` | `string` | No | App default | ID from `/api/voices` (short Kokoro/Supertonic keys like `af_heart` or `M1` are also accepted). |
| `speaker_id` | `int` | No | From `#id` or `0` | Numeric speaker override (useful for multi-speaker Piper models). |
| `speed` | `float` | No | `1.0` | Speech rate (`0.5` – `2.0`). |
| `pitch` | `float` | No | `1.0` | Pitch multiplier (`0.5` – `1.5`). |
| `language` | `string` | No | Model default | ISO code override (e.g., `en`, `hi`, `ja`) for Supertonic V3's 31 languages. |
| `style` | `string` | No | `"normal"` | `"audiobook"`, `"normal"`, or `"expressive"` (Piper / VITS models). |
| `steps` | `int` | No | `8` | Supertonic diffusion steps (`1` – `16`). |
| `format` | `string` | No | `"wav"` | `"wav"` (16-bit mono RIFF/WAV) or `"pcm"` (raw 16-bit little-endian mono PCM). |

**Success Response (`200 OK`):**
- **Content-Type:** `audio/wav` (or `audio/pcm` when `format=pcm`)
- **Headers:**
  - `X-VoxSherpa-Engine`
  - `X-VoxSherpa-Voice`
  - `X-VoxSherpa-Sample-Rate`
  - `X-VoxSherpa-Duration-Ms`

*(Note: Real-time sentence-level HTTP chunked streaming via `"stream": true` is planned for a future v1.1 update.)*

---

### 4. `POST /api/stop` & `POST /api/unload`
- **`POST /api/stop`** → Cancels active synthesis (`200 OK`: `{"cancelled": true}`).
- **`POST /api/unload`** → Frees the loaded ONNX model from RAM while keeping the HTTP server running (`200 OK`: `{"unloaded": true, "loaded_model": null}`).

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
| `400` | `INVALID_REQUEST` | Missing/empty `text`, unsupported `format`, or malformed JSON |
| `401` | `UNAUTHORIZED` | API Token is enabled and missing/invalid |
| `404` | `VOICE_NOT_FOUND` | Unknown `voice_id`, missing model files, or `speaker_id` out of range |
| `409` | `CANCELLED` | Aborted via `POST /api/stop` |
| `503` | `ENGINE_BUSY` | Engine busy with another request past the wait timeout |
| `500` | `SYNTHESIS_FAILED` | Model load or audio generation failure |

---

## Part 3 — Code Examples

### cURL
```bash
# Check server status
curl http://127.0.0.1:9595/api/health

# Fetch available voices
curl http://127.0.0.1:9595/api/voices

# Generate WAV audio
curl -X POST http://127.0.0.1:9595/api/tts \
  -H "Content-Type: application/json" \
  -d '{"text":"Hello from VoxSherpa!","voice_id":"kokoro:af_heart","speed":1.0}' \
  --output speech.wav

# Quick GET request (with optional API token)
curl "http://127.0.0.1:9595/api/tts?text=Namaste&voice_id=supertonic:M1&language=hi" \
  -H "Authorization: Bearer my-secret-token" \
  --output hindi.wav
```

### Python (`requests`)
```python
import requests

BASE_URL = "http://127.0.0.1:9595"

voices = requests.get(f"{BASE_URL}/api/voices").json()["voices"]
print(f"Found {len(voices)} voices")

resp = requests.post(
    f"{BASE_URL}/api/tts",
    json={
        "text": "Welcome! This audio was generated offline on Android.",
        "voice_id": "kokoro:af_heart",
        "speed": 1.0,
        "pitch": 1.0,
    },
    timeout=60,
)
resp.raise_for_status()

with open("output.wav", "wb") as f:
    f.write(resp.content)
print("Saved output.wav", resp.headers.get("X-VoxSherpa-Duration-Ms"), "ms")
```

### JavaScript (`fetch`)
```javascript
const BASE_URL = "http://127.0.0.1:9595";

async function speak(text, voiceId = "kokoro:af_heart") {
  const res = await fetch(`${BASE_URL}/api/tts`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ text, voice_id: voiceId, speed: 1.0 }),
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
