package com.whisper.wowaudio;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Playback preferences for the single offline Nara voice engine: speed, tone,
 * volume boost and reading style. Voice download/selection lives in
 * NaraVoiceStore; there is no other speech engine.
 */
final class VoiceSettings {
    static final String PREFS = "voice_settings_v2";

    static final String TONE_NORMAL = "normal";
    static final String TONE_SOFT = "soft";
    static final String TONE_DEEP = "deep";
    static final String TONE_BRIGHT = "bright";

    static final String STYLE_AUTO = "auto";
    static final String STYLE_EXPRESSIVE = "expressive";
    static final String STYLE_NORMAL = "normal";
    static final String STYLE_NARRATOR = "narrator";
    static final String STYLE_STORYTELLER = "storyteller";
    static final String STYLE_CALM = "calm";
    static final String STYLE_DRAMATIC = "dramatic";
    static final String STYLE_EMOTIONAL = "emotional";

    static final float[] PLAYBACK_SPEEDS = new float[]{0.75f, 0.9f, 1.0f, 1.1f, 1.25f, 1.5f, 1.75f, 2.0f};
    static final int[] VOLUME_BOOSTS_MB = new int[]{0, 300, 600, 900, 1200};
    static final String[] TONES = new String[]{TONE_NORMAL, TONE_SOFT, TONE_DEEP, TONE_BRIGHT};
    static final String[] READING_STYLES = new String[]{
            STYLE_AUTO, STYLE_EXPRESSIVE, STYLE_NORMAL, STYLE_NARRATOR,
            STYLE_STORYTELLER, STYLE_CALM, STYLE_DRAMATIC, STYLE_EMOTIONAL
    };

    private VoiceSettings() { }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static float playbackSpeed(Context context) {
        float value = prefs(context).getFloat("playback_speed", 1.0f);
        return clamp(value, 0.75f, 2.0f);
    }

    static void setPlaybackSpeed(Context context, float value) {
        prefs(context).edit().putFloat("playback_speed", clamp(value, 0.75f, 2.0f)).apply();
    }

    static float cyclePlaybackSpeed(Context context) {
        float current = playbackSpeed(context);
        int best = 0;
        float distance = Float.MAX_VALUE;
        for (int i = 0; i < PLAYBACK_SPEEDS.length; i++) {
            float d = Math.abs(current - PLAYBACK_SPEEDS[i]);
            if (d < distance) {
                best = i;
                distance = d;
            }
        }
        float next = PLAYBACK_SPEEDS[(best + 1) % PLAYBACK_SPEEDS.length];
        setPlaybackSpeed(context, next);
        return next;
    }

    static int volumeBoostMb(Context context) {
        int value = prefs(context).getInt("volume_boost_mb", 300);
        for (int allowed : VOLUME_BOOSTS_MB) if (allowed == value) return value;
        return 300;
    }

    static void setVolumeBoostMb(Context context, int value) {
        int safe = 300;
        for (int allowed : VOLUME_BOOSTS_MB) if (allowed == value) safe = allowed;
        prefs(context).edit().putInt("volume_boost_mb", safe).apply();
    }

    static int cycleVolumeBoost(Context context) {
        int current = volumeBoostMb(context);
        int index = 0;
        for (int i = 0; i < VOLUME_BOOSTS_MB.length; i++) if (VOLUME_BOOSTS_MB[i] == current) index = i;
        int next = VOLUME_BOOSTS_MB[(index + 1) % VOLUME_BOOSTS_MB.length];
        setVolumeBoostMb(context, next);
        return next;
    }

    static String tone(Context context) {
        String value = prefs(context).getString("voice_tone", TONE_NORMAL);
        for (String allowed : TONES) if (allowed.equals(value)) return value;
        return TONE_NORMAL;
    }

    static void setTone(Context context, String value) {
        String safe = TONE_NORMAL;
        for (String allowed : TONES) if (allowed.equals(value)) safe = allowed;
        prefs(context).edit().putString("voice_tone", safe).apply();
    }

    static String cycleTone(Context context) {
        String current = tone(context);
        int index = 0;
        for (int i = 0; i < TONES.length; i++) if (TONES[i].equals(current)) index = i;
        String next = TONES[(index + 1) % TONES.length];
        setTone(context, next);
        return next;
    }

    static float playbackPitch(Context context) {
        String tone = tone(context);
        if (TONE_SOFT.equals(tone)) return 0.97f;
        if (TONE_DEEP.equals(tone)) return 0.90f;
        if (TONE_BRIGHT.equals(tone)) return 1.08f;
        return 1.0f;
    }

    static String readingStyle(Context context) {
        String value = prefs(context).getString("reading_style", STYLE_AUTO);
        for (String allowed : READING_STYLES) if (allowed.equals(value)) return value;
        return STYLE_AUTO;
    }

    static void setReadingStyle(Context context, String value) {
        String safe = STYLE_AUTO;
        for (String allowed : READING_STYLES) if (allowed.equals(value)) safe = allowed;
        prefs(context).edit().putString("reading_style", safe).apply();
    }

    static String cycleReadingStyle(Context context) {
        String current = readingStyle(context);
        int index = 0;
        for (int i = 0; i < READING_STYLES.length; i++) if (READING_STYLES[i].equals(current)) index = i;
        String next = READING_STYLES[(index + 1) % READING_STYLES.length];
        setReadingStyle(context, next);
        return next;
    }

    static String speedLabel(Context context) {
        float value = playbackSpeed(context);
        if (near(value, 0.75f)) return "0.75x";
        if (near(value, 0.9f)) return "0.9x";
        if (near(value, 1.0f)) return "1.0x";
        if (near(value, 1.1f)) return "1.1x";
        if (near(value, 1.25f)) return "1.25x";
        if (near(value, 1.5f)) return "1.5x";
        if (near(value, 1.75f)) return "1.75x";
        return "2.0x";
    }

    static String volumeLabel(Context context) {
        int mb = volumeBoostMb(context);
        if (mb <= 0) return "Normal";
        return "+" + (mb / 100) + " dB";
    }

    static String toneLabel(Context context) {
        String value = tone(context);
        if (TONE_SOFT.equals(value)) return "Soft";
        if (TONE_DEEP.equals(value)) return "Deep";
        if (TONE_BRIGHT.equals(value)) return "Bright";
        return "Normal";
    }

    static String readingStyleLabel(Context context) {
        String value = readingStyle(context);
        if (STYLE_EXPRESSIVE.equals(value)) return "Expressive";
        if (STYLE_NORMAL.equals(value)) return "Normal";
        if (STYLE_NARRATOR.equals(value)) return "Narrator";
        if (STYLE_STORYTELLER.equals(value)) return "Storyteller";
        if (STYLE_CALM.equals(value)) return "Calm";
        if (STYLE_DRAMATIC.equals(value)) return "Dramatic";
        if (STYLE_EMOTIONAL.equals(value)) return "Emotional";
        return "Auto Mood";
    }

    /** Label for the single offline voice engine. */
    static String engineLabel(Context context) {
        String voiceId = NaraVoiceStore.getSelectedVoiceId(context);
        NaraVoiceCatalog.Voice voice = NaraVoiceCatalog.find(voiceId);
        if (voice != null) return "Nara \u2022 " + voice.displayName;
        if (!NaraVoiceStore.listInstalledVoiceIds(context).isEmpty()) return "Nara \u2022 choose a voice";
        return "Nara \u2022 download a voice";
    }

    static boolean hasUsableVoice(Context context) {
        return NaraVoiceStore.getSelectedVoiceId(context) != null
                || !NaraVoiceStore.listInstalledVoiceIds(context).isEmpty();
    }

    /** Selected installed voice, or the first installed voice (persisted), or null. */
    static String usableVoiceId(Context context) {
        String selected = NaraVoiceStore.getSelectedVoiceId(context);
        if (selected != null) return selected;
        java.util.List<String> installed = NaraVoiceStore.listInstalledVoiceIds(context);
        if (installed.isEmpty()) return null;
        String first = installed.get(0);
        try { NaraVoiceStore.selectVoice(context, first); } catch (RuntimeException ignored) { }
        return first;
    }

    private static boolean near(float a, float b) {
        return Math.abs(a - b) < 0.01f;
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
