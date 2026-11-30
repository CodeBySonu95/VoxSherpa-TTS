# SillyTavern Integration Guide (Termux & LAN)

> **API Reference:** [local-http-api.md](./local-http-api.md)  
> **Website Docs:** [https://codebysonu95.github.io/VoxSherpa-TTS/docs/site/docs/local-http.html](https://codebysonu95.github.io/VoxSherpa-TTS/docs/site/docs/local-http.html)  
> **Related Issues:** [SillyTavern/SillyTavern#6227](https://github.com/SillyTavern/SillyTavern/issues/6227) • [CodeBySonu95/VoxSherpa-TTS#55](https://github.com/CodeBySonu95/VoxSherpa-TTS/issues/55)

---

## 1. Why Use Local HTTP Instead of Android System TTS?

When using SillyTavern's built-in `SYSTEM` TTS provider on Android (Termux):
- Only **one** global voice can be active at a time.
- Assigning different voices to different roleplay characters requires switching back to VoxSherpa + Android System Settings every time.

With **VoxSherpa Local HTTP Server**, SillyTavern (and any custom TTS extension/provider) can:
- Fetch every installed **Kokoro**, **Supertonic V3**, **Piper / VITS**, and **Pocket TTS** voice from `GET /api/voices`.
- Generate speech for **any character's assigned voice** via `POST /api/tts` completely in the background.
- Run **100% offline** on the same phone via `http://127.0.0.1:9595` (no Wi-Fi required for Termux).

---

## 2. User Setup Steps

### Option A: SillyTavern Running in Termux (Same Phone)
1. Open **VoxSherpa → Settings → Local HTTP Server**.
2. Keep **Allow Wi-Fi / LAN** turned **OFF** (private to this phone).
3. Turn **ON** **Local HTTP Server** (default port `9595`).
4. In SillyTavern / your Termux TTS extension, set the server endpoint to:
   ```text
   http://127.0.0.1:9595
   ```

### Option B: SillyTavern Running on PC / Laptop (Same Wi-Fi)
1. Connect your Android phone and PC to the same Wi-Fi network.
2. Open **VoxSherpa → Settings → Local HTTP Server**.
3. Turn **ON** **Allow Wi-Fi / LAN** and turn **ON** **Local HTTP Server**.
4. *(Recommended)* Turn **ON** **Require API Token** and set a secret token.
5. Copy the **Wi-Fi / LAN URL** shown in VoxSherpa (e.g., `http://192.168.1.15:9595`) and paste it into your SillyTavern TTS settings.

> **Tip:** If Android restricts background network activity on your phone brand (Xiaomi, Oppo, Vivo, Samsung), set VoxSherpa's battery mode to **Unrestricted** so background synthesis never stalls while chatting.

---

## 3. SillyTavern `TtsProvider` Reference (For Contributors / PR #6227)

SillyTavern TTS providers (`public/scripts/extensions/tts/`) implement `checkReady()`, `fetchTtsVoiceObjects()`, and `generateTts(text, voiceId)`:

| SillyTavern Method | VoxSherpa Endpoint | Notes |
| :--- | :--- | :--- |
| `checkReady()` | `GET {endpoint}/api/health` | Check `data.status === 'ok'` |
| `fetchTtsVoiceObjects()` | `GET {endpoint}/api/voices` | Map `voices[]` to `{ name, voice_id, lang }` |
| `generateTts(text, voiceId)` | `POST {endpoint}/api/tts` | Send `{ text, voice_id, speed, pitch, format: 'wav' }` and return `Response` |
| Stop / Skip *(optional)* | `POST {endpoint}/api/stop` | Cancel active synthesis |

```javascript
export class VoxSherpaTtsProvider {
    settings = {
        provider_endpoint: 'http://127.0.0.1:9595',
        api_key: '',
        speed: 1.0,
        pitch: 1.0,
    };

    getHeaders(isJson = true) {
        const headers = {};
        if (isJson) headers['Content-Type'] = 'application/json';
        if (this.settings.api_key) {
            headers['Authorization'] = `Bearer ${this.settings.api_key}`;
        }
        return headers;
    }

    async checkReady() {
        const base = this.settings.provider_endpoint.replace(/\/$/, '');
        const res = await fetch(`${base}/api/health`, { headers: this.getHeaders(false) });
        if (!res.ok) throw new Error(`VoxSherpa HTTP ${res.status}`);
        const data = await res.json();
        return data.status === 'ok';
    }

    async fetchTtsVoiceObjects() {
        const base = this.settings.provider_endpoint.replace(/\/$/, '');
        const res = await fetch(`${base}/api/voices`, { headers: this.getHeaders(false) });
        if (!res.ok) throw new Error(`Failed to fetch voices: ${res.status}`);
        const data = await res.json();
        return (data.voices || []).map(v => ({
            name: v.name,
            voice_id: v.voice_id,
            lang: v.language_code || v.language || 'en',
        }));
    }

    async generateTts(text, voiceId) {
        const base = this.settings.provider_endpoint.replace(/\/$/, '');
        const res = await fetch(`${base}/api/tts`, {
            method: 'POST',
            headers: this.getHeaders(true),
            body: JSON.stringify({
                text,
                voice_id: voiceId,
                speed: Number(this.settings.speed ?? 1.0),
                pitch: Number(this.settings.pitch ?? 1.0),
                format: 'wav',
            }),
        });
        if (!res.ok) {
            let errMsg = `VoxSherpa HTTP ${res.status}`;
            try {
                const err = await res.json();
                errMsg = `[${err.code || res.status}] ${err.error || errMsg}`;
            } catch (_) {}
            throw new Error(errMsg);
        }
        return res;
    }
}
```
