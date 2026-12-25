package com.CodeBySonu.VoxSherpa.local.http;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import com.CodeBySonu.VoxSherpa.KokoroEngine;
import com.CodeBySonu.VoxSherpa.KokoroVoiceHelper;
import com.CodeBySonu.VoxSherpa.VoiceEngine;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Isolated, thread-safe TTS coordinator for the Local HTTP Server (v2).
 * Supports Kokoro and Piper/VITS engines only.
 * - Never mutates "sp1" or "sp3" UI preferences; inherits unset fields from them read-only.
 * - Supports both low-RAM temp-file responses and true sentence-level chunked streaming.
 * - Supports request-scoped cancellation (request_id), bounded queueing, and optional phone playback.
 */
public final class HttpTtsSynthesizer {

    public static final int MAX_QUEUED_REQUESTS = 4;
    public static final int MAX_TEXT_LENGTH = 20_000;

    public static final class SynthesisException extends Exception {
        public final int httpStatus;
        public final String errorCode;

        public SynthesisException(int httpStatus, String errorCode, String message) {
            super(message);
            this.httpStatus = httpStatus;
            this.errorCode = errorCode;
        }
    }

    public static final class SynthesisParams {
        public String requestId;
        public String text;
        public String voiceId;
        public Integer speakerIdOverride;
        public Float speed;
        public Float pitch;
        public Float silenceScale;
        public Boolean emotionTags;
        public Boolean smartPunctuation;
        public Boolean multiSpeakerTags;
        public Boolean cleanMarkdown;
        public String style;
        public Float noiseScale;
        public Float noiseScaleW;
        public String format = "wav"; // "wav" (default) | "pcm"
        public String output = "return"; // "return" (default) | "play" | "both"
        public boolean stream = false;
    }

    public static final class ResolvedParams {
        public String requestId;
        public String text;
        public VoiceCatalogBuilder.VoiceEntry voice;
        public float speed;
        public float pitch;
        public float silenceScale;
        public boolean emotionTags;
        public boolean smartPunctuation;
        public boolean multiSpeakerTags;
        public boolean cleanMarkdown;
        public float noiseScale;
        public float noiseScaleW;
        public String format;
        public String output;
        public boolean stream;
    }

    public static final class SynthesisResult {
        public final String requestId;
        public final File tempPcmFile;
        public final long pcmByteLength;
        public final int sampleRate;
        public final String engine;
        public final String resolvedVoiceId;
        public final long durationMs;
        public final boolean playedOnDevice;

        SynthesisResult(
                String requestId,
                File tempPcmFile,
                long pcmByteLength,
                int sampleRate,
                String engine,
                String resolvedVoiceId,
                long durationMs,
                boolean playedOnDevice) {
            this.requestId = requestId;
            this.tempPcmFile = tempPcmFile;
            this.pcmByteLength = pcmByteLength;
            this.sampleRate = sampleRate;
            this.engine = engine;
            this.resolvedVoiceId = resolvedVoiceId;
            this.durationMs = durationMs;
            this.playedOnDevice = playedOnDevice;
        }
    }

    public static final class StreamingHandle {
        public final String requestId;
        public final InputStream stream;
        public final int sampleRate;
        public final String engine;
        public final String resolvedVoiceId;

        StreamingHandle(String requestId, InputStream stream, int sampleRate, String engine, String resolvedVoiceId) {
            this.requestId = requestId;
            this.stream = stream;
            this.sampleRate = sampleRate;
            this.engine = engine;
            this.resolvedVoiceId = resolvedVoiceId;
        }
    }

    public static final class VoiceInspectionResult {
        public final VoiceCatalogBuilder.VoiceEntry voice;
        public final int speakerCount;
        public final int sampleRate;

        VoiceInspectionResult(VoiceCatalogBuilder.VoiceEntry voice, int speakerCount, int sampleRate) {
            this.voice = voice;
            this.speakerCount = speakerCount;
            this.sampleRate = sampleRate;
        }
    }

    private static final long IDLE_UNLOAD_DELAY_MS = 3 * 60 * 1000L;
    private static volatile HttpTtsSynthesizer instance;

    private final Object synthesisLock = new Object();
    private final Semaphore queueGuard = new Semaphore(MAX_QUEUED_REQUESTS, true);
    private final ConcurrentHashMap<String, AtomicBoolean> requestCancelFlags = new ConcurrentHashMap<>();
    private final Handler idleHandler = new Handler(Looper.getMainLooper());
    private final Runnable idleUnloadRunnable = () -> new Thread(this::unloadIfIdle).start();

    private volatile boolean isSynthesizing = false;
    private volatile String activeRequestId = null;

    // Isolated in-memory engine/model tracking (never written to sp1/sp3)
    private volatile String activeEngine = null;
    private volatile String loadedModelName = null;
    private volatile String loadedModelPath = "";
    private volatile String loadedKokoroLangCode = "";

    private HttpTtsSynthesizer() {
    }

    public static HttpTtsSynthesizer getInstance() {
        if (instance == null) {
            synchronized (HttpTtsSynthesizer.class) {
                if (instance == null) {
                    instance = new HttpTtsSynthesizer();
                }
            }
        }
        return instance;
    }

    public int getQueueDepth() {
        return Math.max(0, MAX_QUEUED_REQUESTS - queueGuard.availablePermits());
    }

    public boolean isBusy() {
        if (isSynthesizing) {
            return true;
        }
        try {
            return VoiceEngine.getInstance().isBusy()
                    || KokoroEngine.getInstance().isBusy();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public String getActiveEngine() {
        return activeEngine;
    }

    public String getLoadedModelName() {
        return loadedModelName;
    }

    public String getActiveRequestId() {
        return activeRequestId;
    }

    /**
     * Cancels a specific request (active or queued), or the currently active request if requestId is null/blank.
     */
    public boolean cancelRequest(String targetRequestId) {
        String id = (targetRequestId != null && !targetRequestId.trim().isEmpty())
                ? targetRequestId.trim()
                : activeRequestId;
        if (id != null) {
            AtomicBoolean flag = requestCancelFlags.get(id);
            if (flag != null) {
                flag.set(true);
            }
            if (id.equals(activeRequestId)) {
                cancelNativeEngines();
            }
            return flag != null;
        }
        cancelNativeEngines();
        return false;
    }

    public void cancelCurrent() {
        String id = activeRequestId;
        if (id != null) {
            AtomicBoolean flag = requestCancelFlags.get(id);
            if (flag != null) {
                flag.set(true);
            }
        }
        for (AtomicBoolean flag : requestCancelFlags.values()) {
            flag.set(true);
        }
        cancelNativeEngines();
    }

    private void cancelNativeEngines() {
        try { VoiceEngine.getInstance().cancel(); } catch (Throwable ignored) {}
        try { KokoroEngine.getInstance().cancel(); } catch (Throwable ignored) {}
    }

    public void unloadAll() throws SynthesisException {
        idleHandler.removeCallbacks(idleUnloadRunnable);
        if (isSynthesizing) {
            throw new SynthesisException(503, "ENGINE_BUSY",
                    "Cannot unload while synthesis is in progress. Call /api/stop first.");
        }
        synchronized (synthesisLock) {
            if (isBusy()) {
                throw new SynthesisException(503, "ENGINE_BUSY", "TTS engine is currently busy.");
            }
            destroyAllEngines();
        }
    }

    public void unloadIfIdle() {
        if (isSynthesizing || activeEngine == null) {
            return;
        }
        synchronized (synthesisLock) {
            if (!isBusy() && activeEngine != null) {
                destroyAllEngines();
            }
        }
    }

    private void scheduleIdleUnload() {
        idleHandler.removeCallbacks(idleUnloadRunnable);
        idleHandler.postDelayed(idleUnloadRunnable, IDLE_UNLOAD_DELAY_MS);
    }

    /**
     * Resolves request parameters, inheriting unset fields read-only from app defaults ("sp3" & "sp1").
     */
    public ResolvedParams resolveParams(Context context, SynthesisParams params) throws SynthesisException {
        if (params == null || params.text == null || params.text.trim().isEmpty()) {
            throw new SynthesisException(400, "INVALID_REQUEST", "Missing required field: text");
        }
        if (params.text.length() > MAX_TEXT_LENGTH) {
            throw new SynthesisException(400, "INVALID_REQUEST",
                    "Text exceeds maximum allowed length of " + MAX_TEXT_LENGTH + " characters");
        }

        String format = params.format != null ? params.format.trim().toLowerCase() : "wav";
        if (!"wav".equals(format) && !"pcm".equals(format)) {
            throw new SynthesisException(400, "INVALID_REQUEST",
                    "Unsupported format: " + format + ". Allowed: wav, pcm");
        }

        String output = params.output != null ? params.output.trim().toLowerCase() : "return";
        if (!"return".equals(output) && !"play".equals(output) && !"both".equals(output)) {
            throw new SynthesisException(400, "INVALID_REQUEST",
                    "Unsupported output mode: " + output + ". Allowed: return, play, both");
        }

        VoiceCatalogBuilder.VoiceEntry voice =
                VoiceCatalogBuilder.resolveVoice(context, params.voiceId, params.speakerIdOverride);
        if (voice == null) {
            String target = (params.voiceId == null || params.voiceId.trim().isEmpty())
                    ? "(default)"
                    : params.voiceId.trim();
            throw new SynthesisException(404, "VOICE_NOT_FOUND",
                    "Voice not found or model not downloaded: " + target);
        }

        Context appCtx = context.getApplicationContext();
        SharedPreferences sp3 = appCtx.getSharedPreferences("sp3", Context.MODE_PRIVATE);

        ResolvedParams rp = new ResolvedParams();
        rp.requestId = (params.requestId != null && !params.requestId.trim().isEmpty())
                ? params.requestId.trim()
                : UUID.randomUUID().toString().substring(0, 8);

        boolean cleanMd = params.cleanMarkdown != null && params.cleanMarkdown;
        rp.cleanMarkdown = cleanMd;
        rp.text = cleanMd ? TextProsodyProcessor.cleanMarkdown(params.text) : params.text.trim();
        if (rp.text.isEmpty()) {
            throw new SynthesisException(400, "INVALID_REQUEST", "Text became empty after markdown cleaning");
        }

        rp.voice = voice;
        rp.speed = clamp(params.speed != null ? params.speed : sp3.getFloat("voice_speed", 1.0f), 0.5f, 2.0f);
        rp.pitch = clamp(params.pitch != null ? params.pitch : sp3.getFloat("voice_pitch", 1.0f), 0.5f, 1.5f);
        rp.silenceScale = clamp(params.silenceScale != null ? params.silenceScale : sp3.getFloat("silence_scale", 0.2f), 0.0f, 1.0f);
        rp.emotionTags = params.emotionTags != null ? params.emotionTags : sp3.getBoolean("emotion_tags", false);
        rp.smartPunctuation = params.smartPunctuation != null ? params.smartPunctuation : sp3.getBoolean("smart_punct", false);
        rp.multiSpeakerTags = params.multiSpeakerTags != null ? params.multiSpeakerTags : sp3.getBoolean("multi_speaker_tags", false);

        float defaultNoise = 0.667f;
        float defaultNoiseW = 0.80f;
        int styleInt = sp3.getInt("voice_style", 1);
        if (params.style != null && !params.style.trim().isEmpty()) {
            String s = params.style.trim().toLowerCase();
            if ("audiobook".equals(s)) styleInt = 0;
            else if ("expressive".equals(s)) styleInt = 2;
            else styleInt = 1;
        }
        if (styleInt == 0) {
            defaultNoise = 0.33f;
            defaultNoiseW = 0.50f;
        } else if (styleInt == 2) {
            defaultNoise = 0.85f;
            defaultNoiseW = 0.90f;
        }

        rp.noiseScale = clamp(params.noiseScale != null ? params.noiseScale : defaultNoise, 0.0f, 1.5f);
        rp.noiseScaleW = clamp(params.noiseScaleW != null ? params.noiseScaleW : defaultNoiseW, 0.0f, 1.5f);
        rp.format = format;
        rp.output = output;
        rp.stream = params.stream && "return".equals(output);
        return rp;
    }

    /**
     * Inspects exact speaker_count & sample_rate for a voice (loading Piper on demand if unknown).
     */
    public VoiceInspectionResult inspectVoiceDetails(Context context, String voiceId) throws SynthesisException {
        VoiceCatalogBuilder.VoiceEntry voice = VoiceCatalogBuilder.resolveVoice(context, voiceId, 0);
        if (voice == null) {
            throw new SynthesisException(404, "VOICE_NOT_FOUND", "Voice not found: " + voiceId);
        }
        if (!VoiceCatalogBuilder.ENGINE_PIPER.equals(voice.engine)) {
            int count = voice.speakerCount != null ? voice.speakerCount : 1;
            int sr = voice.capabilities != null ? voice.capabilities.defaultSampleRate : 24000;
            return new VoiceInspectionResult(voice, count, sr);
        }

        if (!queueGuard.tryAcquire()) {
            throw new SynthesisException(503, "ENGINE_BUSY", "Server queue is full.");
        }
        try {
            synchronized (synthesisLock) {
                idleHandler.removeCallbacks(idleUnloadRunnable);
                waitForAnyExternalGeneration();
                int sr = prepareEngineForVoice(context, voice, 0.667f, 0.80f);
                int count = Math.max(1, VoiceEngine.getInstance().getNumSpeakers());
                HttpServerConfig.savePiperMeta(context, voice.onnxPath, count, sr);
                VoiceCatalogBuilder.invalidateCache();
                VoiceCatalogBuilder.VoiceEntry updated =
                        VoiceCatalogBuilder.resolveVoice(context, voice.voiceId, 0);
                scheduleIdleUnload();
                return new VoiceInspectionResult(updated != null ? updated : voice, count, sr);
            }
        } finally {
            queueGuard.release();
        }
    }

    /**
     * Non-streaming synthesis to a temporary cache file (and/or phone speaker playback).
     */
    public SynthesisResult synthesizeToTempFile(Context context, ResolvedParams rp) throws SynthesisException {
        if (!queueGuard.tryAcquire()) {
            throw new SynthesisException(503, "ENGINE_BUSY",
                    "Too many concurrent TTS requests queued (max " + MAX_QUEUED_REQUESTS + ").");
        }

        AtomicBoolean cancelFlag = new AtomicBoolean(false);
        requestCancelFlags.put(rp.requestId, cancelFlag);

        try {
            synchronized (synthesisLock) {
                if (cancelFlag.get()) {
                    throw new SynthesisException(409, "CANCELLED", "Synthesis cancelled");
                }

                idleHandler.removeCallbacks(idleUnloadRunnable);
                long startMs = System.currentTimeMillis();
                activeRequestId = rp.requestId;
                isSynthesizing = true;

                PowerManager.WakeLock wakeLock = null;
                File tempPcmFile = null;
                AudioTrack audioTrack = null;
                boolean success = false;
                boolean needsFile = !"play".equals(rp.output);
                boolean needsPlay = "play".equals(rp.output) || "both".equals(rp.output);

                try {
                    wakeLock = acquireWakeLock(context);
                    waitForAnyExternalGeneration();
                    if (cancelFlag.get()) {
                        throw new SynthesisException(409, "CANCELLED", "Synthesis cancelled");
                    }

                    int sampleRate = prepareEngineForVoice(
                            context, rp.voice, rp.noiseScale, rp.noiseScaleW);
                    if (cancelFlag.get()) {
                        throw new SynthesisException(409, "CANCELLED", "Synthesis cancelled");
                    }

                    if (needsFile) {
                        tempPcmFile = File.createTempFile(
                                WavUtils.TEMP_PCM_PREFIX + rp.requestId + "_",
                                WavUtils.TEMP_PCM_SUFFIX,
                                context.getCacheDir());
                    }
                    if (needsPlay) {
                        audioTrack = createAndStartAudioTrack(sampleRate);
                    }

                    long totalPcmBytes;
                    try (FileOutputStream fos = tempPcmFile != null ? new FileOutputStream(tempPcmFile) : null) {
                        totalPcmBytes = executeProsodyPipeline(
                                context, rp, sampleRate, cancelFlag, fos, audioTrack);
                        if (fos != null) {
                            fos.flush();
                        }
                    }

                    if (totalPcmBytes <= 0L) {
                        throw new SynthesisException(500, "SYNTHESIS_FAILED", "Engine produced empty audio output.");
                    }

                    long elapsed = Math.max(1L, System.currentTimeMillis() - startMs);
                    success = true;
                    return new SynthesisResult(
                            rp.requestId, tempPcmFile, totalPcmBytes, sampleRate,
                            rp.voice.engine, rp.voice.voiceId, elapsed, needsPlay);

                } catch (SynthesisException e) {
                    throw e;
                } catch (IOException e) {
                    throw new SynthesisException(500, "SYNTHESIS_FAILED",
                            "Failed to write temporary audio stream: " + e.getMessage());
                } catch (Throwable t) {
                    throw new SynthesisException(500, "SYNTHESIS_FAILED",
                            "Synthesis failed: " + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName()));
                } finally {
                    releaseAudioTrack(audioTrack);
                    if (!success && tempPcmFile != null && tempPcmFile.exists()) {
                        //noinspection ResultOfMethodCallIgnored
                        tempPcmFile.delete();
                    }
                    isSynthesizing = false;
                    activeRequestId = null;
                    releaseWakeLock(wakeLock);
                    scheduleIdleUnload();
                }
            }
        } finally {
            requestCancelFlags.remove(rp.requestId);
            queueGuard.release();
        }
    }

    /**
     * Real-time sentence-level HTTP chunked streaming via PipedInputStream/PipedOutputStream.
     * Prepares the engine before returning StreamingHandle so HTTP 200/4xx/5xx headers are accurate.
     */
    public StreamingHandle startStreaming(Context context, ResolvedParams rp) throws SynthesisException {
        if (!queueGuard.tryAcquire()) {
            throw new SynthesisException(503, "ENGINE_BUSY",
                    "Too many concurrent TTS requests queued (max " + MAX_QUEUED_REQUESTS + ").");
        }

        AtomicBoolean cancelFlag = new AtomicBoolean(false);
        requestCancelFlags.put(rp.requestId, cancelFlag);

        PipedOutputStream pipedOut = new PipedOutputStream();
        PipedInputStream pipedIn;
        try {
            pipedIn = new PipedInputStream(pipedOut, 65536);
        } catch (IOException e) {
            requestCancelFlags.remove(rp.requestId);
            queueGuard.release();
            throw new SynthesisException(500, "SYNTHESIS_FAILED", "Pipe setup failed: " + e.getMessage());
        }

        // Wait for lock & prepare engine before emitting HTTP 200 headers
        int initialSampleRate;
        try {
            synchronized (synthesisLock) {
                if (cancelFlag.get()) {
                    throw new SynthesisException(409, "CANCELLED", "Synthesis cancelled");
                }
                idleHandler.removeCallbacks(idleUnloadRunnable);
                waitForAnyExternalGeneration();
                initialSampleRate = prepareEngineForVoice(
                        context, rp.voice, rp.noiseScale, rp.noiseScaleW);
            }
        } catch (SynthesisException | RuntimeException ex) {
            try { pipedOut.close(); } catch (IOException ignored) {}
            try { pipedIn.close(); } catch (IOException ignored) {}
            requestCancelFlags.remove(rp.requestId);
            queueGuard.release();
            throw ex;
        }

        final int sampleRate = initialSampleRate;
        Thread worker = new Thread(() -> {
            synchronized (synthesisLock) {
                activeRequestId = rp.requestId;
                isSynthesizing = true;
                PowerManager.WakeLock wakeLock = null;
                try {
                    wakeLock = acquireWakeLock(context);
                    // Re-verify engine in case another thread ran briefly between prepare and worker entry
                    prepareEngineForVoice(
                            context, rp.voice, rp.noiseScale, rp.noiseScaleW);
                    if (!"pcm".equals(rp.format)) {
                        pipedOut.write(WavUtils.buildStreamingWavHeader(sampleRate, 1, 16));
                        pipedOut.flush();
                    }
                    executeProsodyPipeline(context, rp, sampleRate, cancelFlag, pipedOut, null);
                    pipedOut.flush();
                } catch (Throwable t) {
                    // Client disconnected or synthesis failed/cancelled -> abort engine
                    cancelFlag.set(true);
                    cancelNativeEngines();
                } finally {
                    try { pipedOut.close(); } catch (IOException ignored) {}
                    isSynthesizing = false;
                    activeRequestId = null;
                    releaseWakeLock(wakeLock);
                    scheduleIdleUnload();
                    requestCancelFlags.remove(rp.requestId);
                    queueGuard.release();
                }
            }
        }, "VoxHttpStream-" + rp.requestId);
        worker.start();

        return new StreamingHandle(rp.requestId, pipedIn, sampleRate, rp.voice.engine, rp.voice.voiceId);
    }

    private long executeProsodyPipeline(
            Context context,
            ResolvedParams rp,
            int sampleRate,
            AtomicBoolean cancelFlag,
            OutputStream outStream,
            AudioTrack audioTrack) throws SynthesisException, IOException {

        List<TextProsodyProcessor.SpeakerSegment> segments =
                TextProsodyProcessor.splitSpeakerSegments(rp.text, rp.multiSpeakerTags);
        long totalBytes = 0L;

        for (TextProsodyProcessor.SpeakerSegment seg : segments) {
            if (cancelFlag.get()) {
                throw new SynthesisException(409, "CANCELLED", "Synthesis cancelled");
            }

            if (seg.speakerIdOverride != null) {
                applySpeakerTagOverride(context, rp.voice, seg.speakerIdOverride);
            }

            if (seg.applySpeakerGap) {
                int gapMs = TextProsodyProcessor.computeSpeakerGapMs(rp.silenceScale);
                if (gapMs > 0) {
                    byte[] silence = WavUtils.createSilencePcm(gapMs, sampleRate);
                    totalBytes += emitBytes(silence, outStream, audioTrack);
                }
            }

            List<String> sentences = TextProsodyProcessor.splitSentences(seg.text);

            for (String sentence : sentences) {
                if (cancelFlag.get()) {
                    throw new SynthesisException(409, "CANCELLED", "Synthesis cancelled");
                }

                List<TextProsodyProcessor.ProsodyAction> actions = TextProsodyProcessor.buildProsodyActions(
                        sentence, rp.emotionTags, rp.smartPunctuation, rp.speed, rp.pitch, rp.silenceScale);

                for (TextProsodyProcessor.ProsodyAction act : actions) {
                    if (cancelFlag.get()) {
                        throw new SynthesisException(409, "CANCELLED", "Synthesis cancelled");
                    }
                    if (act.isPause) {
                        byte[] pauseBytes = WavUtils.createSilencePcm(act.pauseMs, sampleRate);
                        totalBytes += emitBytes(pauseBytes, outStream, audioTrack);
                    } else if (act.text != null && !act.text.isEmpty()) {
                        byte[] chunkPcm = generateChunkPcm(rp.voice.engine, act.text, act.speed, act.pitch);
                        if (cancelFlag.get()) {
                            throw new SynthesisException(409, "CANCELLED", "Synthesis cancelled");
                        }
                        if (chunkPcm != null && chunkPcm.length > 0) {
                            WavUtils.applyVolumeEnvelopeInPlace(
                                    chunkPcm, sampleRate, act.startVolume, act.targetVolume, act.attackTimeMs);
                            totalBytes += emitBytes(chunkPcm, outStream, audioTrack);
                        }
                    }
                }
            }
        }
        return totalBytes;
    }

    private long emitBytes(byte[] data, OutputStream outStream, AudioTrack audioTrack) throws IOException {
        if (data == null || data.length == 0) {
            return 0L;
        }
        if (outStream != null) {
            outStream.write(data);
            outStream.flush();
        }
        if (audioTrack != null && audioTrack.getState() == AudioTrack.STATE_INITIALIZED) {
            audioTrack.write(data, 0, data.length);
        }
        return data.length;
    }

    private void applySpeakerTagOverride(Context context, VoiceCatalogBuilder.VoiceEntry voice, int speakerId)
            throws SynthesisException {
        if (VoiceCatalogBuilder.ENGINE_PIPER.equals(voice.engine)) {
            VoiceEngine ve = VoiceEngine.getInstance();
            int max = Math.max(1, ve.getNumSpeakers());
            if (speakerId >= 0 && speakerId < max) {
                ve.setActiveSpeakerId(speakerId);
            }
        } else if (VoiceCatalogBuilder.ENGINE_KOKORO.equals(voice.engine)) {
            KokoroVoiceHelper.VoiceItem kv = KokoroVoiceHelper.getById(speakerId);
            if (kv != null) {
                KokoroEngine ke = KokoroEngine.getInstance();
                ke.setActiveSpeakerId(speakerId);
                if (!kv.languageCode.equals(loadedKokoroLangCode)) {
                    String res = ke.loadModel(context, voice.onnxPath, voice.tokensPath, voice.voicesBinPath);
                    if (!"Success".equals(res)) {
                        throw new SynthesisException(500, "SYNTHESIS_FAILED", "Kokoro speaker switch failed: " + res);
                    }
                    loadedKokoroLangCode = kv.languageCode;
                }
            }
        }
    }

    private void waitForAnyExternalGeneration() throws SynthesisException {
        long timeoutMs = 10_000L;
        if (!VoiceEngine.getInstance().waitUntilFree(timeoutMs)
                || !KokoroEngine.getInstance().waitUntilFree(timeoutMs)) {
            throw new SynthesisException(503, "ENGINE_BUSY", "TTS engine is currently busy with another request.");
        }
    }

    private int prepareEngineForVoice(
            Context context,
            VoiceCatalogBuilder.VoiceEntry voice,
            float noiseScale,
            float noiseScaleW) throws SynthesisException {

        boolean needHardReset = activeEngine == null || !activeEngine.equals(voice.engine);
        if (!needHardReset) {
            if (VoiceCatalogBuilder.ENGINE_KOKORO.equals(voice.engine)) {
                if (!voice.onnxPath.equals(loadedModelPath) || !voice.languageCode.equals(loadedKokoroLangCode)) {
                    needHardReset = true;
                }
            } else if (VoiceCatalogBuilder.ENGINE_PIPER.equals(voice.engine)) {
                if (!voice.onnxPath.equals(loadedModelPath)) {
                    needHardReset = true;
                }
            }
        }

        if (needHardReset) {
            destroyAllEngines();
        }

        if (VoiceCatalogBuilder.ENGINE_KOKORO.equals(voice.engine)) {
            KokoroEngine engine = KokoroEngine.getInstance();
            engine.setActiveSpeakerId(voice.speakerId);
            String loadRes = engine.loadModel(context, voice.onnxPath, voice.tokensPath, voice.voicesBinPath);
            if (!"Success".equals(loadRes)) {
                throw new SynthesisException(500, "SYNTHESIS_FAILED", "Kokoro load failed: " + loadRes);
            }
            KokoroVoiceHelper.VoiceItem kv = KokoroVoiceHelper.getById(voice.speakerId);
            activeEngine = VoiceCatalogBuilder.ENGINE_KOKORO;
            loadedModelName = voice.modelName;
            loadedModelPath = voice.onnxPath;
            loadedKokoroLangCode = kv != null ? kv.languageCode : voice.languageCode;
            int sr = engine.getSampleRate();
            return sr > 0 ? sr : 24000;
        }

        // Piper / VITS
        VoiceEngine engine = VoiceEngine.getInstance();
        engine.setNoiseScale(noiseScale);
        engine.setNoiseScaleW(noiseScaleW);
        engine.resetCancelState();
        String loadRes = engine.loadModel(context, voice.onnxPath, voice.tokensPath, voice.language);
        if (!"Success".equals(loadRes)) {
            throw new SynthesisException(500, "SYNTHESIS_FAILED", "Piper/VITS load failed: " + loadRes);
        }
        int numSpeakers = Math.max(1, engine.getNumSpeakers());
        int sr = engine.getSampleRate();
        int effectiveSr = sr > 0 ? sr : 22050;
        HttpServerConfig.savePiperMeta(context, voice.onnxPath, numSpeakers, effectiveSr);

        if (voice.speakerId < 0 || voice.speakerId >= numSpeakers) {
            throw new SynthesisException(404, "VOICE_NOT_FOUND",
                    "Speaker ID " + voice.speakerId + " out of range (0.." + (numSpeakers - 1) + ") for " + voice.modelName);
        }
        engine.setActiveSpeakerId(voice.speakerId);
        engine.resetCancelState();
        activeEngine = VoiceCatalogBuilder.ENGINE_PIPER;
        loadedModelName = voice.modelName;
        loadedModelPath = voice.onnxPath;
        loadedKokoroLangCode = "";
        return effectiveSr;
    }

    private byte[] generateChunkPcm(String engineType, String sentence, float speed, float pitch) {
        if (VoiceCatalogBuilder.ENGINE_KOKORO.equals(engineType)) {
            return KokoroEngine.getInstance().generateAudioPCM(sentence, speed, pitch);
        }
        return VoiceEngine.getInstance().generateAudioPCM(sentence, speed, pitch);
    }

    private void destroyAllEngines() {
        try { VoiceEngine.getInstance().destroy(); } catch (Throwable ignored) {}
        try { KokoroEngine.getInstance().destroy(); } catch (Throwable ignored) {}
        activeEngine = null;
        loadedModelName = null;
        loadedModelPath = "";
        loadedKokoroLangCode = "";
    }

    private PowerManager.WakeLock acquireWakeLock(Context context) {
        try {
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                PowerManager.WakeLock wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VoxSherpa:HttpSynthesisLock");
                wl.setReferenceCounted(false);
                wl.acquire(10 * 60 * 1000L);
                return wl;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private void releaseWakeLock(PowerManager.WakeLock wl) {
        if (wl != null && wl.isHeld()) {
            try {
                wl.release();
            } catch (Throwable ignored) {
            }
        }
    }

    private AudioTrack createAndStartAudioTrack(int sampleRate) {
        try {
            int minBuf = AudioTrack.getMinBufferSize(
                    sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (minBuf <= 0) minBuf = sampleRate * 2;
            AudioTrack track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build())
                    .setBufferSizeInBytes(minBuf)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build();
            track.play();
            return track;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void releaseAudioTrack(AudioTrack track) {
        if (track != null) {
            try {
                if (track.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) {
                    track.stop();
                }
            } catch (Throwable ignored) {
            }
            try {
                track.release();
            } catch (Throwable ignored) {
            }
        }
    }

    private static float clamp(float value, float min, float max) {
        if (Float.isNaN(value) || Float.isInfinite(value)) {
            return 1.0f;
        }
        return Math.max(min, Math.min(max, value));
    }
}
