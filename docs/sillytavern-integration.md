# SillyTavern Integration Guide (Termux & LAN)

> **⚠️ Beta / Pre-Release Notice:**  
> This documentation is written for the **beta version of VoxSherpa TTS**. The Local HTTP Server feature is **not fully released to the public yet** and will become available over time as upcoming updates roll out.

> **API Reference:** [local-http-api.md](./local-http-api.md)  
> **Website Docs:** [https://codebysonu95.github.io/VoxSherpa-TTS/docs/site/docs/local-http.html](https://codebysonu95.github.io/VoxSherpa-TTS/docs/site/docs/local-http.html)  
> **Related Issues:** [SillyTavern/SillyTavern#6227](https://github.com/SillyTavern/SillyTavern/issues/6227) • [CodeBySonu95/VoxSherpa-TTS#55](https://github.com/CodeBySonu95/VoxSherpa-TTS/issues/55)

---

## 1. Why Use Local HTTP Instead of Android System TTS?

When using SillyTavern's built-in `SYSTEM` TTS provider on Android (Termux):
- Only **one** global voice can be active at a time.
- Assigning different voices to different roleplay characters requires switching back to VoxSherpa + Android System Settings every time.

With **VoxSherpa Local HTTP Server (API v2)**, SillyTavern (and any custom TTS extension/provider) can:
- Fetch every installed **Kokoro**, **Supertonic V3**, **Piper / VITS**, and **Pocket TTS** voice from `GET /api/voices` (and inspect multi-speaker Piper speaker IDs on demand via `GET /api/voices/{voice_id}`).
- Clean markdown narration (`*smiles*`, `**bold**`) automatically with `"clean_markdown": true`.
- Stream sentence-by-sentence audio for fast first-byte playback with `"stream": true`.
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
3. Turn **ON** **Allow Wi-Fi / LAN** — **Require API Token** automatically turns **ON** and generates a secret token if empty (tap Copy to grab it, or customize it).
4. Turn **ON** **Local HTTP Server**.
5. Copy the **Wi-Fi / LAN URL** (e.g., `http://192.168.1.15:9595`) and your API token into your SillyTavern TTS settings.

> **Tip:** If Android restricts background network activity on your phone brand (Xiaomi, Oppo, Vivo, Samsung), set VoxSherpa's battery mode to **Unrestricted** so background synthesis never stalls while chatting.

---

## 3. SillyTavern `TtsProvider` Reference (For Contributors / PR #6227)

SillyTavern TTS providers (`public/scripts/extensions/tts/`) implement `checkReady()`, `fetchTtsVoiceObjects()`, and `generateTts(text, voiceId)`:

| SillyTavern Method | VoxSherpa Endpoint | Notes |
| :--- | :--- | :--- |
| `checkReady()` | `GET {endpoint}/api/health` | Check `data.status === 'ok'` |
| `fetchTtsVoiceObjects()` | `GET {endpoint}/api/voices` | Map `voices[]` to `{ name, voice_id, lang }` |
| `generateTts(text, voiceId)` | `POST {endpoint}/api/tts` | Send `{ text, voice_id, clean_markdown: true, format: 'wav' }` (max 20,000 chars) |
| Stop / Skip *(optional)* | `POST {endpoint}/api/stop` | Cancel active synthesis (supports optional `request_id`) |

```javascript
export class VoxSherpaTtsProvider {
    settings = {
        provider_endpoint: 'http://127.0.0.1:9595',
        api_key: '',
        clean_markdown: true,
        stream: false,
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
                clean_markdown: Boolean(this.settings.clean_markdown),
                stream: Boolean(this.settings.stream),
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
