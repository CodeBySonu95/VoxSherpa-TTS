package com.CodeBySonu.VoxSherpa.local.http;

import android.content.Context;
import android.content.SharedPreferences;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Map;

/**
 * Isolated SharedPreferences ("sp_http_server") helper for Local HTTP Server configuration
 * and cached Piper speaker-count metadata.
 * Intentionally separated from "sp1" and "sp3" to preserve UI and System TTS state isolation.
 */
public final class HttpServerConfig {

    public static final String PREFS_NAME = "sp_http_server";
    public static final int DEFAULT_PORT = 9595;
    public static final int MIN_PORT = 1024;
    public static final int MAX_PORT = 65535;

    private static final String KEY_PORT = "http_port";
    private static final String KEY_ALLOW_LAN = "allow_lan";
    private static final String KEY_TOKEN_ENABLED = "api_token_enabled";
    private static final String KEY_API_TOKEN = "api_token";
    private static final String KEY_PIPER_META = "piper_meta_json";

    private static final Gson GSON = new Gson();
    private static final Type PIPER_META_MAP_TYPE = new TypeToken<HashMap<String, PiperModelMeta>>() {}.getType();

    public static final class PiperModelMeta {
        public int speakerCount;
        public int sampleRate;

        public PiperModelMeta() {
        }

        public PiperModelMeta(int speakerCount, int sampleRate) {
            this.speakerCount = speakerCount;
            this.sampleRate = sampleRate;
        }
    }

    private HttpServerConfig() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static int getPort(Context context) {
        int port = prefs(context).getInt(KEY_PORT, DEFAULT_PORT);
        return isValidPort(port) ? port : DEFAULT_PORT;
    }

    public static void setPort(Context context, int port) {
        if (!isValidPort(port)) {
            port = DEFAULT_PORT;
        }
        prefs(context).edit().putInt(KEY_PORT, port).apply();
    }

    public static boolean isValidPort(int port) {
        return port >= MIN_PORT && port <= MAX_PORT;
    }

    public static boolean isAllowLan(Context context) {
        return prefs(context).getBoolean(KEY_ALLOW_LAN, false);
    }

    public static void setAllowLan(Context context, boolean allowLan) {
        prefs(context).edit().putBoolean(KEY_ALLOW_LAN, allowLan).apply();
    }

    public static boolean isApiTokenEnabled(Context context) {
        return prefs(context).getBoolean(KEY_TOKEN_ENABLED, false);
    }

    public static void setApiTokenEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_TOKEN_ENABLED, enabled).apply();
    }

    public static String getApiToken(Context context) {
        return prefs(context).getString(KEY_API_TOKEN, "");
    }

    public static void setApiToken(Context context, String token) {
        prefs(context).edit().putString(KEY_API_TOKEN, token != null ? token.trim() : "").apply();
    }

    public static String generateRandomToken() {
        final String chars = "abcdefghijklmnopqrstuvwxyz0123456789";
        SecureRandom rnd = new SecureRandom();
        StringBuilder sb = new StringBuilder("vox_");
        for (int i = 0; i < 16; i++) {
            sb.append(chars.charAt(rnd.nextInt(chars.length())));
        }
        return sb.toString();
    }

    public static String ensureTokenExists(Context context) {
        String existing = getApiToken(context);
        if (existing != null && !existing.trim().isEmpty()) {
            return existing.trim();
        }
        String generated = generateRandomToken();
        setApiToken(context, generated);
        return generated;
    }

    public static String getBindHost(Context context) {
        return isAllowLan(context) ? "0.0.0.0" : "127.0.0.1";
    }

    public static String getPiperMetaRaw(Context context) {
        return prefs(context).getString(KEY_PIPER_META, "{}");
    }

    public static Map<String, PiperModelMeta> getPiperMetaMap(Context context) {
        try {
            String raw = getPiperMetaRaw(context);
            if (raw == null || raw.trim().isEmpty()) {
                return new HashMap<>();
            }
            HashMap<String, PiperModelMeta> parsed = GSON.fromJson(raw, PIPER_META_MAP_TYPE);
            return parsed != null ? parsed : new HashMap<>();
        } catch (Throwable ignored) {
            return new HashMap<>();
        }
    }

    public static synchronized void savePiperMeta(Context context, String onnxPath, int speakerCount, int sampleRate) {
        if (onnxPath == null || onnxPath.isEmpty()) {
            return;
        }
        Map<String, PiperModelMeta> map = getPiperMetaMap(context);
        PiperModelMeta existing = map.get(onnxPath);
        if (existing != null && existing.speakerCount == speakerCount && existing.sampleRate == sampleRate) {
            return;
        }
        map.put(onnxPath, new PiperModelMeta(Math.max(1, speakerCount), sampleRate));
        prefs(context).edit().putString(KEY_PIPER_META, GSON.toJson(map)).apply();
    }
}
