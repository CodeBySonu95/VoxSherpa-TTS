package com.CodeBySonu.VoxSherpa.local.http;

import android.content.Context;
import android.content.SharedPreferences;
import com.CodeBySonu.VoxSherpa.KokoroVoiceHelper;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.io.File;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds and caches the unified voice catalog by reading "sp1" ("models_data") strictly read-only.
 * Supports Kokoro and Piper/VITS models. MMS models are intentionally excluded from Local HTTP.
 * Detects multi-speaker Piper models from metadata ("multi" in gender/language) without forcing
 * heavy model loads up front, and combines with cached Piper speaker counts when available.
 */
public final class VoiceCatalogBuilder {

    public static final String ENGINE_KOKORO = "kokoro";
    public static final String ENGINE_PIPER = "piper";

    private static final Type MODELS_LIST_TYPE = new TypeToken<ArrayList<HashMap<String, Object>>>() {}.getType();
    private static final Gson GSON = new Gson();

    private static final Object CACHE_LOCK = new Object();
    private static String cachedCacheKey = null;
    private static CatalogResult cachedCatalog = null;

    public static final class VoiceCapabilities {
        public final boolean emotionTags;
        public final boolean speakerTags;
        public final boolean noiseScale;
        public final int defaultSampleRate;

        VoiceCapabilities(
                boolean emotionTags,
                boolean speakerTags,
                boolean noiseScale,
                int defaultSampleRate) {
            this.emotionTags = emotionTags;
            this.speakerTags = speakerTags;
            this.noiseScale = noiseScale;
            this.defaultSampleRate = defaultSampleRate;
        }
    }

    public static final class VoiceEntry {
        public final String voiceId;
        public final String name;
        public final String engine;
        public final String language;
        public final String languageCode;
        public final String gender;
        public final int speakerId;
        public final boolean isMultiSpeaker;
        public final Integer speakerCount; // null if Piper model hasn't been loaded/inspected yet
        public final VoiceCapabilities capabilities;

        // Internal resolution paths (not serialized to public JSON)
        public final String modelName;
        public final String onnxPath;
        public final String tokensPath;
        public final String voicesBinPath;

        VoiceEntry(
                String voiceId,
                String name,
                String engine,
                String language,
                String languageCode,
                String gender,
                int speakerId,
                boolean isMultiSpeaker,
                Integer speakerCount,
                VoiceCapabilities capabilities,
                String modelName,
                String onnxPath,
                String tokensPath,
                String voicesBinPath) {
            this.voiceId = voiceId;
            this.name = name;
            this.engine = engine;
            this.language = language;
            this.languageCode = languageCode;
            this.gender = gender;
            this.speakerId = speakerId;
            this.isMultiSpeaker = isMultiSpeaker;
            this.speakerCount = speakerCount;
            this.capabilities = capabilities;
            this.modelName = modelName;
            this.onnxPath = onnxPath;
            this.tokensPath = tokensPath;
            this.voicesBinPath = voicesBinPath;
        }
    }

    public static final class CatalogResult {
        public final String defaultVoiceId;
        public final List<VoiceEntry> voices;

        CatalogResult(String defaultVoiceId, List<VoiceEntry> voices) {
            this.defaultVoiceId = defaultVoiceId;
            this.voices = voices;
        }
    }

    private VoiceCatalogBuilder() {
    }

    public static void invalidateCache() {
        synchronized (CACHE_LOCK) {
            cachedCacheKey = null;
            cachedCatalog = null;
        }
    }

    public static CatalogResult buildCatalog(Context context) {
        Context appCtx = context.getApplicationContext();
        SharedPreferences sp1 = appCtx.getSharedPreferences("sp1", Context.MODE_PRIVATE);

        String rawModelsData = sp1.getString("models_data", "[]");
        String rawPiperMeta = HttpServerConfig.getPiperMetaRaw(appCtx);
        String activeModelOnnx = sp1.getString("active_model", "");
        String activeType = sp1.getString("active_model_type", "");
        String activeModelName = sp1.getString("active_model_name", "");
        int activeSpeakerCount = sp1.getInt("active_speaker_count", 1);
        int activeKokoroSpeaker = sp1.getInt("active_kokoro_speaker", 31);
        int activePiperSpeaker = sp1.getInt("active_piper_speaker", 0);

        String cacheKey = (rawModelsData != null ? rawModelsData.hashCode() : 0)
                + "|" + (rawPiperMeta != null ? rawPiperMeta.hashCode() : 0)
                + "|" + activeModelOnnx + "|" + activeType + "|" + activeModelName
                + "|" + activeSpeakerCount + "|" + activeKokoroSpeaker + "|" + activePiperSpeaker;

        synchronized (CACHE_LOCK) {
            if (cachedCatalog != null && cacheKey.equals(cachedCacheKey)) {
                return cachedCatalog;
            }
        }

        CatalogResult built = buildCatalogFresh(
                appCtx, sp1, rawModelsData, activeModelOnnx, activeSpeakerCount);

        synchronized (CACHE_LOCK) {
            cachedCacheKey = cacheKey;
            cachedCatalog = built;
        }
        return built;
    }

    private static CatalogResult buildCatalogFresh(
            Context appCtx,
            SharedPreferences sp1,
            String rawModelsData,
            String activeModelOnnx,
            int activeSpeakerCount) {
        ArrayList<HashMap<String, Object>> downloadedModels = parseModelsData(rawModelsData);
        Map<String, HttpServerConfig.PiperModelMeta> piperMetaMap = HttpServerConfig.getPiperMetaMap(appCtx);

        List<VoiceEntry> voices = new ArrayList<>();
        HashMap<String, Object> kokoroModel = null;

        for (HashMap<String, Object> m : downloadedModels) {
            String type = str(m, "type");
            if (isMmsType(type)) {
                // Intentionally exclude MMS models from Local HTTP
                continue;
            }
            if (isKokoroType(type)) {
                if (kokoroModel == null && hasExistingKokoroFiles(m)) {
                    kokoroModel = m;
                }
            } else {
                String onnx = str(m, "onnx_path");
                String tokens = getTokensPath(m);
                if (!onnx.isEmpty() && !tokens.isEmpty() && new File(onnx).exists() && new File(tokens).exists()) {
                    String modelName = getDisplayModelName(m, "Piper Voice");
                    String lang = strOrDefault(m, "language", "Unknown");
                    String gender = strOrDefault(m, "gender", "Unknown");

                    HttpServerConfig.PiperModelMeta cachedMeta = piperMetaMap.get(onnx);
                    Integer knownSpeakerCount = null;
                    int knownSampleRate = 22050;
                    if (cachedMeta != null && cachedMeta.speakerCount > 0) {
                        knownSpeakerCount = cachedMeta.speakerCount;
                        if (cachedMeta.sampleRate > 0) {
                            knownSampleRate = cachedMeta.sampleRate;
                        }
                    } else if (onnx.equals(activeModelOnnx) && activeSpeakerCount > 1) {
                        knownSpeakerCount = activeSpeakerCount;
                    }

                    boolean multiHint = gender.toLowerCase().contains("multi")
                            || lang.toLowerCase().contains("multi");
                    boolean isMulti = multiHint || (knownSpeakerCount != null && knownSpeakerCount > 1);
                    if (!isMulti && knownSpeakerCount == null) {
                        knownSpeakerCount = 1;
                    }

                    String label = isMulti
                            ? modelName + " (Piper Multi-Speaker • " + lang + ")"
                            : modelName + " (Piper • " + lang + ")";

                    voices.add(new VoiceEntry(
                            "piper:" + modelName + "#0",
                            label,
                            ENGINE_PIPER,
                            lang,
                            toShortLangCode(lang),
                            gender,
                            0,
                            isMulti,
                            knownSpeakerCount,
                            new VoiceCapabilities(true, isMulti, true, knownSampleRate),
                            modelName,
                            onnx, tokens, ""
                    ));
                }
            }
        }

        if (kokoroModel != null) {
            String kName = getDisplayModelName(kokoroModel, "Kokoro 53 Speakers");
            String kOnnx = str(kokoroModel, "onnx_path");
            String kTokens = getTokensPath(kokoroModel);
            String kVoicesBin = str(kokoroModel, "voices_bin_path");
            VoiceCapabilities kokoroCaps = new VoiceCapabilities(true, false, false, 24000);
            for (KokoroVoiceHelper.VoiceItem kv : KokoroVoiceHelper.getAllVoices()) {
                voices.add(new VoiceEntry(
                        "kokoro:" + kv.voiceKey,
                        kv.displayName + " (Kokoro • " + kv.language + " " + kv.gender + ")",
                        ENGINE_KOKORO,
                        kv.language,
                        kv.languageCode,
                        kv.gender,
                        kv.speakerId,
                        false,
                        53,
                        kokoroCaps,
                        kName,
                        kOnnx, kTokens, kVoicesBin
                ));
            }
        }

        String defaultVoice = resolveDefaultVoiceId(sp1, voices);
        return new CatalogResult(defaultVoice, voices);
    }

    public static VoiceEntry resolveVoice(Context context, String requestedVoiceId, Integer speakerIdOverride) {
        CatalogResult catalog = buildCatalog(context);
        if (catalog.voices.isEmpty()) {
            return null;
        }

        String query = requestedVoiceId != null ? requestedVoiceId.trim() : "";
        if (query.isEmpty()) {
            query = catalog.defaultVoiceId != null ? catalog.defaultVoiceId : "";
        }

        // Exact match first (e.g., "kokoro:af_heart", "piper:model#0")
        for (VoiceEntry entry : catalog.voices) {
            if (entry.voiceId.equalsIgnoreCase(query)) {
                return applySpeakerOverride(entry, speakerIdOverride);
            }
        }

        // Piper explicit speaker index ("piper:<name>#<sid>" or "piper:<name>")
        if (query.toLowerCase().startsWith("piper:")) {
            String rest = query.substring("piper:".length());
            String modelPart = rest;
            int parsedSid = speakerIdOverride != null ? speakerIdOverride : 0;
            int hashIdx = rest.lastIndexOf('#');
            if (hashIdx >= 0) {
                modelPart = rest.substring(0, hashIdx);
                if (speakerIdOverride == null) {
                    try {
                        parsedSid = Integer.parseInt(rest.substring(hashIdx + 1).trim());
                    } catch (NumberFormatException ignored) {
                        return null;
                    }
                }
            }
            if (parsedSid < 0) {
                return null;
            }
            for (VoiceEntry entry : catalog.voices) {
                if (ENGINE_PIPER.equals(entry.engine) && entry.modelName.equalsIgnoreCase(modelPart.trim())) {
                    return withSpeakerId(entry, parsedSid);
                }
            }
            return null;
        }

        // Bare Kokoro key ("af_heart")
        KokoroVoiceHelper.VoiceItem kv = KokoroVoiceHelper.getByKey(query);
        if (kv != null) {
            for (VoiceEntry entry : catalog.voices) {
                if (ENGINE_KOKORO.equals(entry.engine) && entry.voiceId.equalsIgnoreCase("kokoro:" + kv.voiceKey)) {
                    return entry;
                }
            }
        }

        // Bare Piper model name (with optional #sid)
        String bareModel = query;
        int bareSid = speakerIdOverride != null ? speakerIdOverride : -1;
        int hashIdx = query.lastIndexOf('#');
        if (hashIdx >= 0) {
            bareModel = query.substring(0, hashIdx);
            if (bareSid < 0) {
                try {
                    bareSid = Integer.parseInt(query.substring(hashIdx + 1).trim());
                } catch (NumberFormatException ignored) {
                    return null;
                }
            }
        }
        for (VoiceEntry entry : catalog.voices) {
            if (ENGINE_PIPER.equals(entry.engine) && entry.modelName.equalsIgnoreCase(bareModel.trim())) {
                if (bareSid >= 0) {
                    return withSpeakerId(entry, bareSid);
                }
                return applySpeakerOverride(entry, speakerIdOverride);
            }
        }

        return null;
    }

    private static VoiceEntry applySpeakerOverride(VoiceEntry entry, Integer speakerIdOverride) {
        if (speakerIdOverride != null && ENGINE_PIPER.equals(entry.engine) && speakerIdOverride >= 0) {
            return withSpeakerId(entry, speakerIdOverride);
        }
        return entry;
    }

    private static VoiceEntry withSpeakerId(VoiceEntry base, int sid) {
        return new VoiceEntry(
                "piper:" + base.modelName + "#" + sid,
                base.modelName + " • Speaker " + sid + " (Piper • " + base.language + ")",
                base.engine,
                base.language,
                base.languageCode,
                base.gender,
                sid,
                base.isMultiSpeaker,
                base.speakerCount,
                base.capabilities,
                base.modelName,
                base.onnxPath,
                base.tokensPath,
                base.voicesBinPath
        );
    }

    private static String resolveDefaultVoiceId(SharedPreferences sp1, List<VoiceEntry> voices) {
        if (voices.isEmpty()) {
            return null;
        }
        String activeType = sp1.getString("active_model_type", "");
        String activeModelName = sp1.getString("active_model_name", "");

        if ("kokoro".equalsIgnoreCase(activeType)) {
            int sid = sp1.getInt("active_kokoro_speaker", 31);
            KokoroVoiceHelper.VoiceItem kv = KokoroVoiceHelper.getById(sid);
            String key = kv != null ? kv.voiceKey : "hf_alpha";
            String candidate = "kokoro:" + key;
            for (VoiceEntry v : voices) {
                if (v.voiceId.equalsIgnoreCase(candidate)) {
                    return v.voiceId;
                }
            }
        } else if (!activeModelName.isEmpty() && !isMmsType(activeType)) {
            String candidate = "piper:" + activeModelName + "#0";
            for (VoiceEntry v : voices) {
                if (v.voiceId.equalsIgnoreCase(candidate)) {
                    return v.voiceId;
                }
            }
        }

        return voices.get(0).voiceId;
    }

    private static ArrayList<HashMap<String, Object>> parseModelsData(String raw) {
        try {
            if (raw == null || raw.trim().isEmpty()) {
                return new ArrayList<>();
            }
            ArrayList<HashMap<String, Object>> list = GSON.fromJson(raw, MODELS_LIST_TYPE);
            return list != null ? list : new ArrayList<>();
        } catch (Throwable ignored) {
            return new ArrayList<>();
        }
    }

    private static boolean isKokoroType(String type) {
        return type != null && type.toLowerCase().contains("kokoro");
    }

    private static boolean isMmsType(String type) {
        return type != null && type.toLowerCase().contains("mms");
    }

    private static boolean hasExistingKokoroFiles(HashMap<String, Object> m) {
        String onnx = str(m, "onnx_path");
        String tokens = getTokensPath(m);
        String voices = str(m, "voices_bin_path");
        return !onnx.isEmpty() && !tokens.isEmpty() && !voices.isEmpty()
                && new File(onnx).exists() && new File(tokens).exists() && new File(voices).exists();
    }

    private static String getTokensPath(HashMap<String, Object> m) {
        String p = str(m, "tokens_path");
        if (!p.isEmpty()) return p;
        p = str(m, "lexicon_path");
        if (!p.isEmpty()) return p;
        return str(m, "config_path");
    }

    private static String getDisplayModelName(HashMap<String, Object> m, String fallback) {
        String name = str(m, "name");
        if (!name.isEmpty()) {
            return name;
        }
        String lang = str(m, "language");
        String gender = str(m, "gender");
        if (!lang.isEmpty() || !gender.isEmpty()) {
            return (lang + " " + gender).trim();
        }
        return fallback;
    }

    private static String toShortLangCode(String langName) {
        if (langName == null || langName.trim().isEmpty()) {
            return "en";
        }
        String lower = langName.trim().toLowerCase();
        for (KokoroVoiceHelper.VoiceItem kv : KokoroVoiceHelper.getAllVoices()) {
            if (kv.language.equalsIgnoreCase(lower) || kv.languageCode.equalsIgnoreCase(lower)) {
                return kv.languageCode;
            }
        }
        return lower.length() >= 2 ? lower.substring(0, 2) : lower;
    }

    private static String str(HashMap<String, Object> map, String key) {
        if (map == null || !map.containsKey(key) || map.get(key) == null) {
            return "";
        }
        return String.valueOf(map.get(key)).trim();
    }

    private static String strOrDefault(HashMap<String, Object> map, String key, String fallback) {
        String val = str(map, key);
        return val.isEmpty() ? fallback : val;
    }
}
