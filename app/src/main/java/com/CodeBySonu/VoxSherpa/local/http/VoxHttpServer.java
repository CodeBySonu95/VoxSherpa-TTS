package com.CodeBySonu.VoxSherpa.local.http;

import android.content.Context;
import com.CodeBySonu.VoxSherpa.BuildConfig;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import fi.iki.elonen.NanoHTTPD;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Embedded NanoHTTPD server implementing VoxSherpa's v2 REST API (Kokoro & Piper/VITS):
 * - Zero-config defaults inherited from VoxSherpa app preferences for simple callers
 * - Full prosody, noise scale, streaming, request-scoped cancellation, and schema endpoints for advanced clients
 */
public class VoxHttpServer extends NanoHTTPD {

    public static final int MAX_LOGS = 30;
    private static final int API_VERSION = 2;

    public interface LogListener {
        void onLogAdded(List<String> snapshot);
    }

    private final Context appContext;
    private final long startedAtMs;
    private final Gson gson = new Gson();
    private final Deque<String> requestLogs = new ArrayDeque<>(MAX_LOGS);
    private final Object logLock = new Object();
    private volatile LogListener logListener;

    public VoxHttpServer(Context context, String bindHost, int port) {
        super(bindHost, port);
        this.appContext = context.getApplicationContext();
        this.startedAtMs = System.currentTimeMillis();
    }

    public void setLogListener(LogListener listener) {
        this.logListener = listener;
    }

    public List<String> getLogsSnapshot() {
        synchronized (logLock) {
            return new ArrayList<>(requestLogs);
        }
    }

    public void clearLogs() {
        List<String> snapshot;
        synchronized (logLock) {
            requestLogs.clear();
            snapshot = new ArrayList<>();
        }
        LogListener listener = logListener;
        if (listener != null) {
            listener.onLogAdded(snapshot);
        }
    }

    private void addLog(String line) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        String entry = "[" + ts + "] " + line;
        List<String> snapshot;
        synchronized (logLock) {
            while (requestLogs.size() >= MAX_LOGS) {
                requestLogs.pollFirst();
            }
            requestLogs.addLast(entry);
            snapshot = new ArrayList<>(requestLogs);
        }
        LogListener listener = logListener;
        if (listener != null) {
            listener.onLogAdded(snapshot);
        }
    }

    @Override
    public Response serve(IHTTPSession session) {
        Method method = session.getMethod();
        String uri = session.getUri() != null ? session.getUri() : "/";

        // 1. CORS & Private Network Access preflight ALWAYS bypasses auth
        if (Method.OPTIONS.equals(method)) {
            return withCors(newFixedLengthResponse(Response.Status.OK, "text/plain", ""));
        }

        // 2. Web Playground is public on "/"
        if (Method.GET.equals(method) && ("/".equals(uri) || "/index.html".equals(uri))) {
            return withCors(newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", buildPlaygroundHtml()));
        }

        // 3. Optional Bearer / X-API-Key authentication for API routes
        if (!isAuthorized(session)) {
            addLog(method.name() + " " + uri + " -> 401 UNAUTHORIZED");
            return errorResponse(401, "UNAUTHORIZED", "Invalid or missing API token");
        }

        try {
            if (Method.GET.equals(method) && "/api/health".equals(uri)) {
                return handleHealth();
            }
            if (Method.GET.equals(method) && "/api/schema".equals(uri)) {
                return handleSchema();
            }
            if (Method.GET.equals(method) && "/api/voices".equals(uri)) {
                return handleVoices(session);
            }
            if (Method.GET.equals(method) && uri.startsWith("/api/voices/")) {
                String encodedId = uri.substring("/api/voices/".length());
                String voiceId = URLDecoder.decode(encodedId, StandardCharsets.UTF_8.name());
                return handleVoiceDetail(voiceId);
            }
            if ((Method.POST.equals(method) || Method.GET.equals(method)) && "/api/tts".equals(uri)) {
                return handleTts(session, method);
            }
            if (Method.POST.equals(method) && "/api/stop".equals(uri)) {
                return handleStop(session);
            }
            if (Method.POST.equals(method) && "/api/unload".equals(uri)) {
                return handleUnload();
            }
            addLog(method.name() + " " + uri + " -> 404");
            return errorResponse(404, "INVALID_REQUEST", "Unknown endpoint: " + method.name() + " " + uri);
        } catch (Throwable t) {
            addLog(method.name() + " " + uri + " -> 500 " + t.getMessage());
            return errorResponse(500, "SYNTHESIS_FAILED",
                    t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
        }
    }

    private Response handleHealth() {
        HttpTtsSynthesizer synth = HttpTtsSynthesizer.getInstance();
        JsonObject json = new JsonObject();
        json.addProperty("status", "ok");
        json.addProperty("app", "VoxSherpa");
        json.addProperty("version", BuildConfig.VERSION_NAME);
        json.addProperty("api_version", API_VERSION);

        String activeEngine = synth.getActiveEngine();
        String loadedModel = synth.getLoadedModelName();
        String activeReqId = synth.getActiveRequestId();
        json.add("active_engine", activeEngine != null ? new com.google.gson.JsonPrimitive(activeEngine) : JsonNull.INSTANCE);
        json.add("loaded_model", loadedModel != null ? new com.google.gson.JsonPrimitive(loadedModel) : JsonNull.INSTANCE);
        json.add("active_request_id", activeReqId != null ? new com.google.gson.JsonPrimitive(activeReqId) : JsonNull.INSTANCE);
        json.addProperty("busy", synth.isBusy());
        json.addProperty("queue_depth", synth.getQueueDepth());
        json.addProperty("uptime_ms", Math.max(0L, System.currentTimeMillis() - startedAtMs));

        JsonArray features = new JsonArray();
        features.add("wav");
        features.add("pcm");
        features.add("stream");
        features.add("emotion_tags");
        features.add("smart_punctuation");
        features.add("multi_speaker_tags");
        features.add("clean_markdown");
        features.add("noise_scale");
        features.add("device_playback");
        json.add("features", features);
        return jsonResponse(200, json);
    }

    private Response handleSchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("api_version", API_VERSION);
        schema.addProperty("minimal_example", "{\"text\":\"Hello from VoxSherpa!\"}");

        JsonObject endpoints = new JsonObject();
        endpoints.addProperty("GET /api/health", "Server readiness, loaded model, queue depth, supported features");
        endpoints.addProperty("GET /api/schema", "Self-describing API schema and parameter ranges");
        endpoints.addProperty("GET /api/voices", "Installed voices with capabilities and multi-speaker hints (?voice_id=...&details=true for exact speaker list)");
        endpoints.addProperty("GET /api/voices/{voice_id}", "Detailed voice inspection including exact speaker_count and speakers[]");
        endpoints.addProperty("POST /api/tts", "Synthesize speech (returns WAV/PCM, supports stream:true and full prosody overrides)");
        endpoints.addProperty("GET /api/tts", "Query-string synthesis for quick testing");
        endpoints.addProperty("POST /api/stop", "Cancel active or queued request by optional request_id");
        endpoints.addProperty("POST /api/unload", "Unload active ONNX model from RAM without stopping HTTP server");
        schema.add("endpoints", endpoints);

        JsonObject params = new JsonObject();
        params.addProperty("text", "string (required, max " + HttpTtsSynthesizer.MAX_TEXT_LENGTH + " chars) - Input text or dialogue script");
        params.addProperty("voice_id", "string (optional, default: app active voice)");
        params.addProperty("speaker_id", "int (optional, default: 0) - Speaker index for multi-speaker models");
        params.addProperty("speed", "float [0.5..2.0] (optional, inherits app speed)");
        params.addProperty("pitch", "float [0.5..1.5] (optional, inherits app pitch)");
        params.addProperty("silence_scale", "float [0.0..1.0] (optional, inherits app silence_scale)");
        params.addProperty("emotion_tags", "boolean (optional, inherits app setting) - Enables [whispers],[angry],[sad],[sarcastic],[giggles],[normal]");
        params.addProperty("smart_punctuation", "boolean (optional, inherits app setting) - Natural pauses after punctuation");
        params.addProperty("multi_speaker_tags", "boolean (optional, inherits app setting) - Enables [speakerN] mid-text switching");
        params.addProperty("clean_markdown", "boolean (optional, default false) - Strips markdown formatting and *actions* markers");
        params.addProperty("style", "string (optional) - audiobook | normal | expressive");
        params.addProperty("noise_scale", "float [0.0..1.5] (optional, Piper/VITS direct override)");
        params.addProperty("noise_scale_w", "float [0.0..1.5] (optional, Piper/VITS direct override)");
        params.addProperty("format", "string (optional, default wav) - wav | pcm");
        params.addProperty("stream", "boolean (optional, default false) - Real-time sentence-level chunked streaming");
        params.addProperty("output", "string (optional, default return) - return | play | both (play/both require localhost or API Token)");
        params.addProperty("request_id", "string (optional) - Custom ID for targeted /api/stop cancellation");
        schema.add("tts_parameters", params);

        JsonArray errorCodes = new JsonArray();
        errorCodes.add("INVALID_REQUEST");
        errorCodes.add("UNAUTHORIZED");
        errorCodes.add("VOICE_NOT_FOUND");
        errorCodes.add("CANCELLED");
        errorCodes.add("ENGINE_BUSY");
        errorCodes.add("SYNTHESIS_FAILED");
        schema.add("error_codes", errorCodes);
        return jsonResponse(200, schema);
    }

    private Response handleVoices(IHTTPSession session) {
        Map<String, List<String>> query = session.getParameters();
        String detailsFlag = firstParam(query, "details");
        String queryVoiceId = firstParam(query, "voice_id");

        if ("true".equalsIgnoreCase(detailsFlag) && queryVoiceId != null && !queryVoiceId.trim().isEmpty()) {
            return handleVoiceDetail(queryVoiceId.trim());
        }

        VoiceCatalogBuilder.CatalogResult catalog = VoiceCatalogBuilder.buildCatalog(appContext);

        JsonObject root = new JsonObject();
        root.add("default_voice", catalog.defaultVoiceId != null
                ? new com.google.gson.JsonPrimitive(catalog.defaultVoiceId)
                : JsonNull.INSTANCE);

        JsonArray voicesArr = new JsonArray();
        for (VoiceCatalogBuilder.VoiceEntry v : catalog.voices) {
            voicesArr.add(voiceEntryToJson(v));
        }
        root.add("voices", voicesArr);

        addLog("GET /api/voices -> 200 (" + catalog.voices.size() + " voices)");
        return jsonResponse(200, root);
    }

    private Response handleVoiceDetail(String voiceId) {
        try {
            HttpTtsSynthesizer.VoiceInspectionResult inspected =
                    HttpTtsSynthesizer.getInstance().inspectVoiceDetails(appContext, voiceId);
            JsonObject obj = voiceEntryToJson(inspected.voice);
            obj.addProperty("speaker_count", inspected.speakerCount);
            obj.addProperty("sample_rate", inspected.sampleRate);

            if (VoiceCatalogBuilder.ENGINE_PIPER.equals(inspected.voice.engine) && inspected.speakerCount > 1) {
                JsonArray speakers = new JsonArray();
                int limit = Math.min(inspected.speakerCount, 2000);
                for (int sid = 0; sid < limit; sid++) {
                    JsonObject sp = new JsonObject();
                    sp.addProperty("speaker_id", sid);
                    sp.addProperty("voice_id", "piper:" + inspected.voice.modelName + "#" + sid);
                    speakers.add(sp);
                }
                obj.add("speakers", speakers);
            }
            addLog("GET /api/voices/" + voiceId + " -> 200 (speakers=" + inspected.speakerCount + ")");
            return jsonResponse(200, obj);
        } catch (HttpTtsSynthesizer.SynthesisException e) {
            addLog("GET /api/voices/" + voiceId + " -> " + e.httpStatus + " " + e.errorCode);
            return errorResponse(e.httpStatus, e.errorCode, e.getMessage());
        }
    }

    private JsonObject voiceEntryToJson(VoiceCatalogBuilder.VoiceEntry v) {
        JsonObject vo = new JsonObject();
        vo.addProperty("voice_id", v.voiceId);
        vo.addProperty("name", v.name);
        vo.addProperty("engine", v.engine);
        vo.addProperty("language", v.language);
        vo.addProperty("language_code", v.languageCode);
        vo.addProperty("gender", v.gender);
        vo.addProperty("speaker_id", v.speakerId);
        vo.addProperty("is_multi_speaker", v.isMultiSpeaker);
        if (v.speakerCount != null) {
            vo.addProperty("speaker_count", v.speakerCount);
        } else {
            vo.add("speaker_count", JsonNull.INSTANCE);
        }

        if (v.capabilities != null) {
            JsonObject caps = new JsonObject();
            caps.addProperty("emotion_tags", v.capabilities.emotionTags);
            caps.addProperty("speaker_tags", v.capabilities.speakerTags);
            caps.addProperty("noise_scale", v.capabilities.noiseScale);
            caps.addProperty("default_sample_rate", v.capabilities.defaultSampleRate);
            vo.add("capabilities", caps);
        }
        return vo;
    }

    private Response handleStop(IHTTPSession session) {
        String requestId = firstParam(session.getParameters(), "request_id");
        if (requestId == null || requestId.trim().isEmpty()) {
            String body = readPostBody(session);
            if (body != null && !body.trim().isEmpty()) {
                try {
                    JsonObject obj = JsonParser.parseString(body).getAsJsonObject();
                    if (obj.has("request_id") && !obj.get("request_id").isJsonNull()) {
                        requestId = obj.get("request_id").getAsString();
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        boolean matched = HttpTtsSynthesizer.getInstance().cancelRequest(requestId);
        JsonObject json = new JsonObject();
        json.addProperty("cancelled", true);
        json.addProperty("matched_active_or_queued", matched);
        if (requestId != null && !requestId.trim().isEmpty()) {
            json.addProperty("request_id", requestId.trim());
        }
        addLog("POST /api/stop -> 200 OK");
        return jsonResponse(200, json);
    }

    private Response handleUnload() {
        try {
            HttpTtsSynthesizer.getInstance().unloadAll();
            JsonObject json = new JsonObject();
            json.addProperty("unloaded", true);
            json.add("loaded_model", JsonNull.INSTANCE);
            addLog("POST /api/unload -> 200 OK (RAM freed)");
            return jsonResponse(200, json);
        } catch (HttpTtsSynthesizer.SynthesisException e) {
            addLog("POST /api/unload -> " + e.httpStatus + " " + e.errorCode);
            return errorResponse(e.httpStatus, e.errorCode, e.getMessage());
        }
    }

    private Response handleTts(IHTTPSession session, Method method) {
        HttpTtsSynthesizer.SynthesisParams rawParams;
        try {
            rawParams = Method.POST.equals(method)
                    ? parsePostTtsParams(session)
                    : parseGetTtsParams(session);
        } catch (IllegalArgumentException e) {
            addLog(method.name() + " /api/tts -> 400 INVALID_REQUEST");
            return errorResponse(400, "INVALID_REQUEST", e.getMessage());
        }

        HttpTtsSynthesizer synth = HttpTtsSynthesizer.getInstance();
        HttpTtsSynthesizer.ResolvedParams rp;
        try {
            rp = synth.resolveParams(appContext, rawParams);
        } catch (HttpTtsSynthesizer.SynthesisException e) {
            addLog(method.name() + " /api/tts -> " + e.httpStatus + " " + e.errorCode);
            return errorResponse(e.httpStatus, e.errorCode, e.getMessage());
        }

        if (("play".equals(rp.output) || "both".equals(rp.output))
                && !isLoopbackRemote(session)
                && !hasValidTokenCredential(session)) {
            addLog(method.name() + " /api/tts -> 401 UNAUTHORIZED (LAN playback denied)");
            return errorResponse(401, "UNAUTHORIZED",
                    "Phone speaker playback (output=play|both) is only allowed from localhost (127.0.0.1) or with a valid API Token");
        }

        if (rp.stream) {
            try {
                HttpTtsSynthesizer.StreamingHandle handle = synth.startStreaming(appContext, rp);
                String mime = "pcm".equals(rp.format) ? "audio/pcm" : "audio/wav";
                Response res = newChunkedResponse(status(200, "OK"), mime, handle.stream);
                res.addHeader("X-VoxSherpa-Request-Id", handle.requestId);
                res.addHeader("X-VoxSherpa-Engine", handle.engine);
                res.addHeader("X-VoxSherpa-Voice", handle.resolvedVoiceId);
                res.addHeader("X-VoxSherpa-Sample-Rate", String.valueOf(handle.sampleRate));
                res.addHeader("X-VoxSherpa-Stream", "true");
                addLog(method.name() + " /api/tts [STREAM] -> 200 (" + handle.resolvedVoiceId + ")");
                return withCors(res);
            } catch (HttpTtsSynthesizer.SynthesisException e) {
                addLog(method.name() + " /api/tts [STREAM] -> " + e.httpStatus + " " + e.errorCode);
                return errorResponse(e.httpStatus, e.errorCode, e.getMessage());
            }
        }

        HttpTtsSynthesizer.SynthesisResult result = null;
        try {
            result = synth.synthesizeToTempFile(appContext, rp);

            if ("play".equals(rp.output)) {
                JsonObject played = new JsonObject();
                played.addProperty("played", true);
                played.addProperty("request_id", result.requestId);
                played.addProperty("engine", result.engine);
                played.addProperty("voice_id", result.resolvedVoiceId);
                played.addProperty("sample_rate", result.sampleRate);
                played.addProperty("duration_ms", result.durationMs);
                addLog(method.name() + " /api/tts [PLAY] -> 200 (" + result.resolvedVoiceId + ", " + result.durationMs + "ms)");
                return jsonResponse(200, played);
            }

            Response res;
            if ("pcm".equals(rp.format)) {
                InputStream pcmStream = WavUtils.openAutoDeletingPcmStream(result.tempPcmFile);
                res = newFixedLengthResponse(status(200, "OK"), "audio/pcm", pcmStream, result.pcmByteLength);
            } else {
                InputStream wavStream = WavUtils.openAutoDeletingWavStream(
                        result.tempPcmFile, result.pcmByteLength, result.sampleRate);
                res = newFixedLengthResponse(status(200, "OK"), "audio/wav",
                        wavStream, WavUtils.WAV_HEADER_SIZE + result.pcmByteLength);
            }

            res.addHeader("X-VoxSherpa-Request-Id", result.requestId);
            res.addHeader("X-VoxSherpa-Engine", result.engine);
            res.addHeader("X-VoxSherpa-Voice", result.resolvedVoiceId);
            res.addHeader("X-VoxSherpa-Sample-Rate", String.valueOf(result.sampleRate));
            res.addHeader("X-VoxSherpa-Duration-Ms", String.valueOf(result.durationMs));
            addLog(method.name() + " /api/tts -> 200 (" + result.resolvedVoiceId + ", " + result.durationMs + "ms)");
            return withCors(res);

        } catch (HttpTtsSynthesizer.SynthesisException e) {
            if (result != null && result.tempPcmFile != null && result.tempPcmFile.exists()) {
                //noinspection ResultOfMethodCallIgnored
                result.tempPcmFile.delete();
            }
            addLog(method.name() + " /api/tts -> " + e.httpStatus + " " + e.errorCode);
            return errorResponse(e.httpStatus, e.errorCode, e.getMessage());
        } catch (IOException e) {
            if (result != null && result.tempPcmFile != null && result.tempPcmFile.exists()) {
                //noinspection ResultOfMethodCallIgnored
                result.tempPcmFile.delete();
            }
            addLog(method.name() + " /api/tts -> 500 SYNTHESIS_FAILED");
            return errorResponse(500, "SYNTHESIS_FAILED", "Failed to stream audio file: " + e.getMessage());
        }
    }

    private HttpTtsSynthesizer.SynthesisParams parsePostTtsParams(IHTTPSession session) {
        String body = readPostBody(session);
        if (body == null || body.trim().isEmpty()) {
            throw new IllegalArgumentException("Request body must be valid JSON containing 'text'");
        }
        JsonObject obj;
        try {
            obj = JsonParser.parseString(body).getAsJsonObject();
        } catch (Throwable t) {
            throw new IllegalArgumentException("Malformed JSON body");
        }

        HttpTtsSynthesizer.SynthesisParams p = new HttpTtsSynthesizer.SynthesisParams();
        p.requestId = getOptionalString(obj, "request_id");
        p.text = getOptionalString(obj, "text");
        p.voiceId = getOptionalString(obj, "voice_id");
        if (p.voiceId == null) {
            p.voiceId = getOptionalString(obj, "voice");
        }
        p.speakerIdOverride = getOptionalInt(obj, "speaker_id");
        p.speed = getOptionalFloat(obj, "speed");
        p.pitch = getOptionalFloat(obj, "pitch");
        p.silenceScale = getOptionalFloat(obj, "silence_scale");
        p.emotionTags = getOptionalBoolean(obj, "emotion_tags");
        p.smartPunctuation = getOptionalBoolean(obj, "smart_punctuation");
        p.multiSpeakerTags = getOptionalBoolean(obj, "multi_speaker_tags");
        p.cleanMarkdown = getOptionalBoolean(obj, "clean_markdown");
        p.style = getOptionalString(obj, "style");
        p.noiseScale = getOptionalFloat(obj, "noise_scale");
        p.noiseScaleW = getOptionalFloat(obj, "noise_scale_w");

        String fmt = getOptionalString(obj, "format");
        if (fmt != null) p.format = fmt;
        String out = getOptionalString(obj, "output");
        if (out != null) p.output = out;
        Boolean stream = getOptionalBoolean(obj, "stream");
        if (stream != null) p.stream = stream;

        return p;
    }

    private HttpTtsSynthesizer.SynthesisParams parseGetTtsParams(IHTTPSession session) {
        Map<String, List<String>> query = session.getParameters();
        HttpTtsSynthesizer.SynthesisParams p = new HttpTtsSynthesizer.SynthesisParams();
        p.requestId = firstParam(query, "request_id");
        p.text = firstParam(query, "text");
        p.voiceId = firstParam(query, "voice_id");
        if (p.voiceId == null) p.voiceId = firstParam(query, "voice");
        p.speakerIdOverride = parseIntParam(firstParam(query, "speaker_id"), "speaker_id");
        p.speed = parseFloatParam(firstParam(query, "speed"), "speed");
        p.pitch = parseFloatParam(firstParam(query, "pitch"), "pitch");
        p.silenceScale = parseFloatParam(firstParam(query, "silence_scale"), "silence_scale");
        p.emotionTags = parseBoolParam(firstParam(query, "emotion_tags"));
        p.smartPunctuation = parseBoolParam(firstParam(query, "smart_punctuation"));
        p.multiSpeakerTags = parseBoolParam(firstParam(query, "multi_speaker_tags"));
        p.cleanMarkdown = parseBoolParam(firstParam(query, "clean_markdown"));
        p.style = firstParam(query, "style");
        p.noiseScale = parseFloatParam(firstParam(query, "noise_scale"), "noise_scale");
        p.noiseScaleW = parseFloatParam(firstParam(query, "noise_scale_w"), "noise_scale_w");

        String fmt = firstParam(query, "format");
        if (fmt != null && !fmt.trim().isEmpty()) p.format = fmt.trim();
        String out = firstParam(query, "output");
        if (out != null && !out.trim().isEmpty()) p.output = out.trim();
        Boolean stream = parseBoolParam(firstParam(query, "stream"));
        if (stream != null) p.stream = stream;
        return p;
    }

    private static String getOptionalString(JsonObject obj, String key) {
        if (!obj.has(key) || obj.get(key).isJsonNull()) return null;
        return obj.get(key).getAsString();
    }

    private static Integer getOptionalInt(JsonObject obj, String key) {
        if (!obj.has(key) || obj.get(key).isJsonNull()) return null;
        try {
            return obj.get(key).getAsInt();
        } catch (Throwable t) {
            throw new IllegalArgumentException("Invalid integer for " + key);
        }
    }

    private static Float getOptionalFloat(JsonObject obj, String key) {
        if (!obj.has(key) || obj.get(key).isJsonNull()) return null;
        try {
            return obj.get(key).getAsFloat();
        } catch (Throwable t) {
            throw new IllegalArgumentException("Invalid float for " + key);
        }
    }

    private static Boolean getOptionalBoolean(JsonObject obj, String key) {
        if (!obj.has(key) || obj.get(key).isJsonNull()) return null;
        try {
            return obj.get(key).getAsBoolean();
        } catch (Throwable t) {
            throw new IllegalArgumentException("Invalid boolean for " + key);
        }
    }

    private static Integer parseIntParam(String val, String name) {
        if (val == null || val.trim().isEmpty()) return null;
        try {
            return Integer.parseInt(val.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid integer for " + name);
        }
    }

    private static Float parseFloatParam(String val, String name) {
        if (val == null || val.trim().isEmpty()) return null;
        try {
            return Float.parseFloat(val.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid float for " + name);
        }
    }

    private static Boolean parseBoolParam(String val) {
        if (val == null || val.trim().isEmpty()) return null;
        return "true".equalsIgnoreCase(val.trim()) || "1".equals(val.trim());
    }

    private String readPostBody(IHTTPSession session) {
        try {
            Map<String, String> files = new HashMap<>();
            session.parseBody(files);
            String postData = files.get("postData");
            if (postData != null && !postData.isEmpty()) {
                return postData;
            }
        } catch (Throwable ignored) {
        }

        try {
            String lenHeader = session.getHeaders().get("content-length");
            if (lenHeader != null) {
                int len = Integer.parseInt(lenHeader.trim());
                if (len > 0 && len <= 1024 * 1024) {
                    InputStream is = session.getInputStream();
                    ByteArrayOutputStream baos = new ByteArrayOutputStream(len);
                    byte[] buf = new byte[Math.min(4096, len)];
                    int remaining = len;
                    while (remaining > 0) {
                        int n = is.read(buf, 0, Math.min(buf.length, remaining));
                        if (n <= 0) break;
                        baos.write(buf, 0, n);
                        remaining -= n;
                    }
                    return baos.toString(StandardCharsets.UTF_8.name());
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private boolean isAuthorized(IHTTPSession session) {
        if (!HttpServerConfig.isApiTokenEnabled(appContext)) {
            return true;
        }
        String expected = HttpServerConfig.getApiToken(appContext);
        if (expected == null || expected.isEmpty()) {
            return true;
        }
        return matchesToken(session, expected);
    }

    private boolean hasValidTokenCredential(IHTTPSession session) {
        if (!HttpServerConfig.isApiTokenEnabled(appContext)) {
            return false;
        }
        String expected = HttpServerConfig.getApiToken(appContext);
        if (expected == null || expected.isEmpty()) {
            return false;
        }
        return matchesToken(session, expected);
    }

    private boolean matchesToken(IHTTPSession session, String expected) {
        Map<String, String> headers = session.getHeaders();
        String auth = headers.get("authorization");
        if (auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
            if (expected.equals(auth.substring(7).trim())) {
                return true;
            }
        }
        String apiKey = headers.get("x-api-key");
        if (apiKey != null && expected.equals(apiKey.trim())) {
            return true;
        }
        String queryToken = firstParam(session.getParameters(), "token");
        return queryToken != null && expected.equals(queryToken.trim());
    }

    static boolean isLoopbackAddress(String remoteIp) {
        if (remoteIp == null) {
            return false;
        }
        String ip = remoteIp.trim();
        if (ip.startsWith("[") && ip.endsWith("]") && ip.length() > 2) {
            ip = ip.substring(1, ip.length() - 1);
        }
        int zoneIdx = ip.indexOf('%');
        if (zoneIdx >= 0) {
            ip = ip.substring(0, zoneIdx);
        }
        return "127.0.0.1".equals(ip)
                || "::1".equals(ip)
                || "0:0:0:0:0:0:0:1".equals(ip)
                || "localhost".equalsIgnoreCase(ip);
    }

    private static boolean isLoopbackRemote(IHTTPSession session) {
        return session != null && isLoopbackAddress(session.getRemoteIpAddress());
    }

    private Response jsonResponse(int code, JsonObject obj) {
        return withCors(newFixedLengthResponse(status(code, code == 200 ? "OK" : "Error"),
                "application/json; charset=utf-8", gson.toJson(obj)));
    }

    private Response errorResponse(int httpCode, String errorCode, String message) {
        JsonObject obj = new JsonObject();
        obj.addProperty("code", errorCode);
        obj.addProperty("error", message != null ? message : "Unknown error");
        return withCors(newFixedLengthResponse(status(httpCode, errorCode),
                "application/json; charset=utf-8", gson.toJson(obj)));
    }

    private static Response withCors(Response res) {
        res.addHeader("Access-Control-Allow-Origin", "*");
        res.addHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
        res.addHeader("Access-Control-Allow-Headers", "Content-Type, Authorization, X-API-Key");
        res.addHeader("Access-Control-Expose-Headers",
                "X-VoxSherpa-Request-Id, X-VoxSherpa-Engine, X-VoxSherpa-Voice, X-VoxSherpa-Sample-Rate, X-VoxSherpa-Duration-Ms, X-VoxSherpa-Stream");
        res.addHeader("Access-Control-Allow-Private-Network", "true");
        return res;
    }

    private static Response.IStatus status(final int code, final String description) {
        return new Response.IStatus() {
            @Override
            public String getDescription() {
                return code + " " + description;
            }

            @Override
            public int getRequestStatus() {
                return code;
            }
        };
    }

    private static String firstParam(Map<String, List<String>> params, String key) {
        if (params == null) return null;
        List<String> values = params.get(key);
        return (values != null && !values.isEmpty()) ? values.get(0) : null;
    }

    private static String buildPlaygroundHtml() {
        return "<!DOCTYPE html><html lang='en'><head><meta charset='utf-8'>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<title>VoxSherpa Local HTTP</title><style>"
                + "body{margin:0;background:#0B1220;color:#fff;font-family:system-ui,-apple-system,sans-serif;padding:20px;}"
                + ".card{max-width:680px;margin:0 auto;background:#131B2D;border:1px solid #1E293B;border-radius:16px;padding:20px;}"
                + "h1{margin:0 0 6px;font-size:20px;}label{display:block;font-size:12px;color:#94A3B8;margin:12px 0 6px;font-weight:600;}"
                + "select,input,textarea{width:100%;box-sizing:border-box;background:#0B1220;color:#fff;border:1px solid #1E293B;border-radius:10px;padding:10px;font-size:14px;}"
                + ".row{display:flex;gap:10px;flex-wrap:wrap;}.row>div{flex:1;min-width:120px;}"
                + "details{margin-top:14px;background:#0B1220;border:1px solid #1E293B;border-radius:10px;padding:10px 12px;}"
                + "summary{cursor:pointer;font-size:13px;font-weight:600;color:#93C5FD;}"
                + ".checks{display:grid;grid-template-columns:1fr 1fr;gap:8px;margin-top:10px;font-size:13px;}"
                + ".checks label{margin:0;display:flex;align-items:center;gap:6px;color:#E2E8F0;}"
                + ".checks input{width:auto;}"
                + "button{margin-top:14px;background:#1D61FF;color:#fff;border:none;border-radius:10px;padding:12px 16px;font-weight:600;cursor:pointer;}"
                + "button.sec{background:#1E293B;}audio{width:100%;margin-top:14px;}"
                + "pre{background:#0B1220;padding:12px;border-radius:10px;font-size:12px;color:#93C5FD;overflow-x:auto;}"
                + ".status{font-size:12px;color:#34D399;margin-bottom:12px;}"
                + "</style></head><body><div class='card'>"
                + "<h1>VoxSherpa Local HTTP Playground</h1>"
                + "<div class='status' id='st'>Checking /api/health...</div>"
                + "<label>API Token (optional)</label><input id='tok' placeholder='Leave blank if disabled'>"
                + "<label>Voice</label><select id='voice'></select>"
                + "<div class='row'><div><label>Speed (blank = app default)</label><input id='spd' type='number' step='0.1' placeholder='auto'></div>"
                + "<div><label>Pitch (blank = app default)</label><input id='pit' type='number' step='0.1' placeholder='auto'></div></div>"
                + "<label>Text</label><textarea id='txt' rows='3'>Hello! VoxSherpa local HTTP API is running.</textarea>"
                + "<details><summary>Advanced Options</summary>"
                + "<div class='checks'>"
                + "<label><input type='checkbox' id='emo'> Emotion Tags ([whispers])</label>"
                + "<label><input type='checkbox' id='pnc'> Smart Punctuation</label>"
                + "<label><input type='checkbox' id='msp'> Multi-Speaker ([speaker1])</label>"
                + "<label><input type='checkbox' id='cmd'> Clean Markdown</label>"
                + "<label><input type='checkbox' id='stm'> Stream (Chunked WAV)</label>"
                + "</div>"
                + "<div class='row' style='margin-top:8px'><div><label>Piper Noise Scale</label><input id='ns' type='number' step='0.05' placeholder='auto'></div>"
                + "<div><label>Noise Scale W</label><input id='nsw' type='number' step='0.05' placeholder='auto'></div></div>"
                + "</details>"
                + "<div class='row'><button onclick='speak()'>Speak (POST /api/tts)</button>"
                + "<button class='sec' onclick='stopSpeak()'>Stop (/api/stop)</button></div>"
                + "<audio id='player' controls></audio>"
                + "<pre>Endpoints: GET /api/health | GET /api/schema | GET /api/voices | POST /api/tts | POST /api/stop | POST /api/unload</pre>"
                + "</div><script>"
                + "function hdrs(j){const h={};if(j)h['Content-Type']='application/json';const t=document.getElementById('tok').value.trim();if(t)h['Authorization']='Bearer '+t;return h;}"
                + "async function init(){try{const r=await fetch('/api/health',{headers:hdrs(false)});const d=await r.json();"
                + "document.getElementById('st').textContent='Status: '+d.status+' | v'+d.api_version+' | Engine: '+(d.active_engine||'none')+' | Model: '+(d.loaded_model||'unloaded');"
                + "const vr=await fetch('/api/voices',{headers:hdrs(false)});const vd=await vr.json();"
                + "const sel=document.getElementById('voice');sel.innerHTML='';"
                + "(vd.voices||[]).forEach(v=>{const o=document.createElement('option');o.value=v.voice_id;o.textContent=v.name+(v.is_multi_speaker?' [Multi]':'');if(v.voice_id===vd.default_voice)o.selected=true;sel.appendChild(o);});"
                + "}catch(e){document.getElementById('st').textContent='Error: '+e.message;}}"
                + "async function speak(){const st=document.getElementById('st');st.textContent='Generating...';"
                + "const body={text:document.getElementById('txt').value,voice_id:document.getElementById('voice').value};"
                + "const spd=document.getElementById('spd').value.trim();if(spd)body.speed=parseFloat(spd);"
                + "const pit=document.getElementById('pit').value.trim();if(pit)body.pitch=parseFloat(pit);"
                + "const ns=document.getElementById('ns').value.trim();if(ns)body.noise_scale=parseFloat(ns);"
                + "const nsw=document.getElementById('nsw').value.trim();if(nsw)body.noise_scale_w=parseFloat(nsw);"
                + "if(document.getElementById('emo').checked)body.emotion_tags=true;"
                + "if(document.getElementById('pnc').checked)body.smart_punctuation=true;"
                + "if(document.getElementById('msp').checked)body.multi_speaker_tags=true;"
                + "if(document.getElementById('cmd').checked)body.clean_markdown=true;"
                + "if(document.getElementById('stm').checked)body.stream=true;"
                + "const r=await fetch('/api/tts',{method:'POST',headers:hdrs(true),body:JSON.stringify(body)});"
                + "if(!r.ok){st.textContent='Error: '+await r.text();return;}"
                + "const blob=await r.blob();const p=document.getElementById('player');p.src=URL.createObjectURL(blob);p.play();"
                + "st.textContent='Done ('+(r.headers.get('X-VoxSherpa-Voice')||'')+(r.headers.get('X-VoxSherpa-Duration-Ms')?', '+r.headers.get('X-VoxSherpa-Duration-Ms')+' ms':' streamed')+')';}"
                + "async function stopSpeak(){await fetch('/api/stop',{method:'POST',headers:hdrs(false)});document.getElementById('st').textContent='Stopped.';}"
                + "init();</script></body></html>";
    }
}
