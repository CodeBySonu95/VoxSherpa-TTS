package com.CodeBySonu.VoxSherpa.local.http;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Zero-ByteArrayOutputStream text & prosody processor mirroring VoxSherpa's
 * AudioEmotionHelper and PiperVoiceHelper rules.
 */
public final class TextProsodyProcessor {

    private static final Pattern SPEAKER_TAG_PATTERN =
            Pattern.compile("\\[speaker(\\d+)\\]", Pattern.CASE_INSENSITIVE);
    private static final Pattern EMOTION_PUNCT_PATTERN =
            Pattern.compile("(\\[[a-zA-Z]+\\]|\\.\\.\\.|[.,!?।])");
    private static final Pattern MARKDOWN_LINK_PATTERN =
            Pattern.compile("\\[([^\\]]+)\\]\\((https?://[^)]+)\\)");

    private static final Random RANDOM = new Random();

    public static final class SpeakerSegment {
        public final Integer speakerIdOverride;
        public final String text;
        public final boolean applySpeakerGap;

        public SpeakerSegment(Integer speakerIdOverride, String text, boolean applySpeakerGap) {
            this.speakerIdOverride = speakerIdOverride;
            this.text = text;
            this.applySpeakerGap = applySpeakerGap;
        }
    }

    public static final class ProsodyAction {
        public final boolean isPause;
        public final int pauseMs;
        public final String text;
        public final float speed;
        public final float pitch;
        public final float startVolume;
        public final float targetVolume;
        public final int attackTimeMs;

        private ProsodyAction(
                boolean isPause,
                int pauseMs,
                String text,
                float speed,
                float pitch,
                float startVolume,
                float targetVolume,
                int attackTimeMs) {
            this.isPause = isPause;
            this.pauseMs = pauseMs;
            this.text = text;
            this.speed = speed;
            this.pitch = pitch;
            this.startVolume = startVolume;
            this.targetVolume = targetVolume;
            this.attackTimeMs = attackTimeMs;
        }

        public static ProsodyAction pause(int pauseMs) {
            return new ProsodyAction(true, pauseMs, null, 1f, 1f, 1f, 1f, 0);
        }

        public static ProsodyAction speak(
                String text, float speed, float pitch, float startVol, float targetVol, int attackMs) {
            return new ProsodyAction(false, 0, text, speed, pitch, startVol, targetVol, attackMs);
        }
    }

    private TextProsodyProcessor() {
    }

    /**
     * Cleans common LLM / SillyTavern markdown formatting (*actions*, **bold**, `code`, links)
     * so TTS engines don't read formatting symbols aloud.
     */
    public static String cleanMarkdown(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        String out = MARKDOWN_LINK_PATTERN.matcher(input).replaceAll("$1");
        out = out.replaceAll("```[\\s\\S]*?```", " ");
        out = out.replace("`", "");
        out = out.replaceAll("\\*{1,3}([^*]+)\\*{1,3}", "$1");
        out = out.replaceAll("_{1,3}([^_]+)_{1,3}", "$1");
        out = out.replaceAll("(?m)^#{1,6}\\s+", "");
        out = out.replaceAll("(?m)^>\\s?", "");
        out = out.replaceAll("[ \\t]{2,}", " ");
        return out.trim();
    }

    /**
     * Splits input along [speakerN] dialogue tags when multiSpeakerTags is enabled.
     */
    public static List<SpeakerSegment> splitSpeakerSegments(String text, boolean multiSpeakerTags) {
        List<SpeakerSegment> segments = new ArrayList<>();
        if (text == null || text.trim().isEmpty()) {
            return segments;
        }
        if (!multiSpeakerTags) {
            segments.add(new SpeakerSegment(null, text.trim(), false));
            return segments;
        }

        Matcher matcher = SPEAKER_TAG_PATTERN.matcher(text);
        int lastEnd = 0;
        Integer currentSpeaker = null;
        boolean seenAnySpeakerTag = false;

        while (matcher.find()) {
            String chunk = text.substring(lastEnd, matcher.start()).trim();
            if (!chunk.isEmpty()) {
                segments.add(new SpeakerSegment(currentSpeaker, chunk, seenAnySpeakerTag && segments.size() > 0));
            }
            try {
                currentSpeaker = Integer.parseInt(matcher.group(1));
                seenAnySpeakerTag = true;
            } catch (NumberFormatException ignored) {
            }
            lastEnd = matcher.end();
        }

        String tail = text.substring(lastEnd).trim();
        if (!tail.isEmpty()) {
            segments.add(new SpeakerSegment(currentSpeaker, tail, seenAnySpeakerTag && segments.size() > 0));
        }

        if (segments.isEmpty()) {
            segments.add(new SpeakerSegment(currentSpeaker, text.trim(), false));
        }
        return segments;
    }

    public static List<String> splitSentences(String text) {
        List<String> sentences = new ArrayList<>();
        if (text == null || text.trim().isEmpty()) {
            return sentences;
        }
        String[] parts = text.trim().split("(?<=[.!?\\n|।])\\s+");
        for (String part : parts) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                sentences.add(trimmed);
            }
        }
        if (sentences.isEmpty()) {
            sentences.add(text.trim());
        }
        return sentences;
    }

    public static int computeSpeakerGapMs(float silenceScale) {
        float multiplier = Math.max(0f, silenceScale) * 2.0f;
        return Math.max(0, (int) (500 * multiplier));
    }

    /**
     * Breaks a sentence into Speak and Pause actions based on AudioEmotionHelper rules.
     */
    public static List<ProsodyAction> buildProsodyActions(
            String sentence,
            boolean emotionTags,
            boolean smartPunctuation,
            float baseSpeed,
            float basePitch,
            float silenceScale) {

        List<ProsodyAction> actions = new ArrayList<>();
        if (sentence == null || sentence.trim().isEmpty()) {
            return actions;
        }

        if (!emotionTags && !smartPunctuation) {
            actions.add(ProsodyAction.speak(sentence.trim(), baseSpeed, basePitch, 1.0f, 1.0f, 0));
            return actions;
        }

        float multiplier = Math.max(0f, silenceScale) * 2.0f;
        float currentStartVol = 1.0f;
        float profVol = 1.0f;
        float profSpeed = baseSpeed;
        float profPitch = basePitch;
        int profAttackMs = 1500;

        Matcher matcher = EMOTION_PUNCT_PATTERN.matcher(sentence);
        int lastEnd = 0;

        while (matcher.find()) {
            String chunk = sentence.substring(lastEnd, matcher.start()).trim();
            if (!chunk.isEmpty() && !chunk.matches("\\[[a-zA-Z]+\\]")) {
                actions.add(ProsodyAction.speak(chunk, profSpeed, profPitch, currentStartVol, profVol, profAttackMs));
                currentStartVol = profVol;
            }

            String token = matcher.group();
            if (token.startsWith("[")) {
                if (emotionTags) {
                    String tag = token.toLowerCase();
                    switch (tag) {
                        case "[whispers]":
                        case "[whisper]":
                            profVol = 0.65f;
                            profSpeed = baseSpeed * 0.95f;
                            profPitch = basePitch * 1.05f;
                            profAttackMs = 2500;
                            break;
                        case "[angry]":
                            profVol = 1.15f;
                            profSpeed = baseSpeed * 1.05f;
                            profPitch = basePitch * 0.95f;
                            profAttackMs = 1500;
                            break;
                        case "[sad]":
                            profVol = 0.80f;
                            profSpeed = baseSpeed * 0.92f;
                            profPitch = basePitch * 0.98f;
                            profAttackMs = 2500;
                            break;
                        case "[sarcastically]":
                        case "[sarcastic]":
                            profVol = 1.0f;
                            profSpeed = baseSpeed * 1.02f;
                            profPitch = basePitch * 0.95f;
                            profAttackMs = 1500;
                            break;
                        case "[giggles]":
                        case "[giggle]":
                            profVol = 1.10f;
                            profSpeed = baseSpeed * 1.05f;
                            profPitch = basePitch * 1.10f;
                            profAttackMs = 1000;
                            break;
                        case "[normal]":
                        case "[]":
                        default:
                            profVol = 1.0f;
                            profSpeed = baseSpeed;
                            profPitch = basePitch;
                            profAttackMs = 1500;
                            break;
                    }
                }
            } else if (smartPunctuation) {
                int baseMs = 0;
                switch (token) {
                    case ",": baseMs = 150; break;
                    case "!": baseMs = 200; break;
                    case "?": baseMs = 250; break;
                    case ".":
                    case "।": baseMs = 300; break;
                    case "...": baseMs = 450; break;
                }
                if (baseMs > 0) {
                    int scaled = (int) ((baseMs * multiplier) / Math.max(0.25f, profSpeed));
                    int jitterRange = (int) (scaled * 0.10f);
                    if (jitterRange > 0) {
                        scaled += (RANDOM.nextInt(jitterRange * 2) - jitterRange);
                    }
                    if (scaled > 0) {
                        actions.add(ProsodyAction.pause(scaled));
                    }
                }
            }

            lastEnd = matcher.end();
        }

        String tail = sentence.substring(lastEnd).trim();
        if (!tail.isEmpty() && !tail.matches("\\[[a-zA-Z]+\\]")) {
            actions.add(ProsodyAction.speak(tail, profSpeed, profPitch, currentStartVol, profVol, profAttackMs));
        }
        return actions;
    }
}
