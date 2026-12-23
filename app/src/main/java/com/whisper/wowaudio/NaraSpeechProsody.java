package com.whisper.wowaudio;

import java.util.Locale;

/**
 * Small passage-level playback adjustments inspired by the supplied WoW Audio reference APK.
 * This is a deterministic heuristic, not semantic emotion recognition or a change to Nara inference.
 */
final class NaraSpeechProsody {
    enum Cue {
        NEUTRAL, SENTENCE_END, QUESTION, EMPHASIS, DIALOGUE, REFLECTIVE,
        TENDER, CALM, TENSE, BRIGHT, FIRM, WARM
    }

    static final class Profile {
        final float speedMultiplier;
        final float pitchMultiplier;
        final float volumeMultiplier;
        final Cue cue;

        private Profile(float speedMultiplier, float pitchMultiplier, float volumeMultiplier, Cue cue) {
            this.speedMultiplier = speedMultiplier;
            this.pitchMultiplier = pitchMultiplier;
            this.volumeMultiplier = volumeMultiplier;
            this.cue = cue;
        }
    }

    private static final String[] SAD = {
            "heartbroken", "missed", "ဝမ်းနည်း", "မျက်ရည်", "ငို", "ဆုံးရှုံး", "နာကျင်",
            "ကြေကွဲ", "လွမ်း", "သေဆုံး", "စိတ်မကောင်း", "အထီးကျန်", "စိတ်ပျက်", "မေ့မရ",
            "sad", "sorrow", "grief", "cry", "tears", "lonely"
    };
    private static final String[] TENSE = {
            "panic", "threat", "ကြောက်", "ထိတ်လန့်", "အန္တရာယ်", "ပြေး", "အော်ဟစ်",
            "တိုက်ခိုက်", "အရေးပေါ်", "တုန်", "ခြိမ်းခြောက်", "ရုတ်တရက်", "လိုက်", "လွတ်မြောက်",
            "fear", "afraid", "danger", "ran", "chase", "attack", "urgent"
    };
    private static final String[] CALM = {
            "stillness", "serene", "တိတ်ဆိတ်", "ငြိမ်သက်", "အေးချမ်း", "ညင်သာ", "ဖြည်းဖြည်း",
            "နူးညံ့", "တည်ငြိမ်", "အေးဆေး", "တိုးတိုး", "တိတ်တိတ်", "quiet", "calm",
            "peaceful", "gently", "softly"
    };
    private static final String[] JOYFUL = {
            "celebrate", "success", "ပျော်", "ဝမ်းသာ", "ရယ်", "ကြည်နူး", "ပီတိ", "အောင်မြင်",
            "ပြုံး", "ရွှင်လန်း", "အားရ", "စိတ်ချမ်းသာ", "joy", "happy", "happily", "laugh",
            "smile", "delighted"
    };
    private static final String[] ANGRY = {
            "annoyed", "rage", "ဒေါသ", "စိတ်ဆိုး", "အော်", "မုန်း", "တင်းမာ", "ကျိန်",
            "စွပ်စွဲ", "မာန်", "မကျေနပ်", "စိတ်တို", "angry", "anger", "furious", "shouted",
            "hate", "accused"
    };
    private static final String[] TENDER = {
            "comforted", "carefully", "ချစ်", "ကြင်နာ", "နွေးထွေး", "ပွေ့ဖက်", "သတိရ",
            "လွမ်းဆွတ်", "ဂရုစိုက်", "မေတ္တာ", "နှစ်သိမ့်", "love", "kind", "warmly", "embraced",
            "tender"
    };

    private NaraSpeechProsody() { }

    static Profile analyze(String text) {
        if (text == null || text.trim().isEmpty()) return profile(1f, 1f, 1f, Cue.NEUTRAL);
        String original = text;
        String ending = stripClosingMarks(text.trim());
        if (ending.isEmpty()) return profile(1f, 1f, 1f, Cue.NEUTRAL);

        Cue cue = strongestEmotion(ending.toLowerCase(Locale.ROOT));
        float speed = 1f;
        float pitch = 1f;
        float volume = 1f;
        switch (cue) {
            case TENDER: speed = 0.978f; pitch = 0.992f; volume = 1.015f; break;
            case CALM: speed = 0.984f; pitch = 0.992f; volume = 1.020f; break;
            case TENSE: speed = 1.008f; pitch = 1.012f; volume = 1.035f; break;
            case BRIGHT: speed = 1.010f; pitch = 1.008f; volume = 1.035f; break;
            case FIRM: speed = 1.005f; pitch = 0.996f; volume = 1.045f; break;
            case WARM: speed = 0.984f; pitch = 0.992f; volume = 1.020f; break;
            default: break;
        }

        if (ending.endsWith("?")) {
            speed *= 0.994f;
            pitch *= 1.016f;
            if (cue == Cue.NEUTRAL) cue = Cue.QUESTION;
        }
        if (ending.endsWith("!")) {
            speed *= 1.006f;
            pitch *= 1.010f;
            volume *= 1.045f;
            if (cue == Cue.NEUTRAL) cue = Cue.EMPHASIS;
        }
        if (isDialogue(original)) {
            pitch *= original.indexOf('\n') >= 0 ? 1.045f : 1.004f;
            if (cue == Cue.NEUTRAL) cue = Cue.DIALOGUE;
        }
        if (endsWithEllipsis(ending)) {
            speed *= 0.975f;
            pitch *= 0.992f;
            if (cue == Cue.NEUTRAL) cue = Cue.REFLECTIVE;
        } else if (ending.endsWith("။") || ending.endsWith(".")) {
            speed *= 0.990f;
            pitch *= 0.988f;
            if (cue == Cue.NEUTRAL) cue = Cue.SENTENCE_END;
        } else if (ending.endsWith("၊") || ending.endsWith(",")
                || ending.endsWith(";") || ending.endsWith(":")) {
            speed *= 0.994f;
            pitch *= 0.995f;
        }
        if (original.indexOf('\n') >= 0) {
            speed *= 0.988f;
            pitch *= 0.992f;
        }
        return profile(speed, pitch, volume, cue);
    }

    private static Cue strongestEmotion(String text) {
        int sad = score(text, SAD);
        int tense = score(text, TENSE);
        int calm = score(text, CALM);
        int joyful = score(text, JOYFUL);
        int angry = score(text, ANGRY);
        int tender = score(text, TENDER);
        int strongest = Math.max(Math.max(sad, tense), Math.max(Math.max(calm, joyful), Math.max(angry, tender)));
        if (strongest == 0) return Cue.NEUTRAL;
        if (sad == strongest) return Cue.TENDER;
        if (calm == strongest) return Cue.CALM;
        if (tense == strongest) return Cue.TENSE;
        if (joyful == strongest) return Cue.BRIGHT;
        if (angry == strongest) return Cue.FIRM;
        return Cue.WARM;
    }

    private static int score(String text, String[] words) {
        int count = 0;
        for (String word : words) if (text.contains(word)) count++;
        return count;
    }

    private static boolean isDialogue(String text) {
        int quotationMarks = 0;
        for (int i = 0; i < text.length(); i++) {
            char value = text.charAt(i);
            if (value == '“' || value == '”' || value == '"' || value == '‘'
                    || value == '’' || value == '\'') quotationMarks++;
        }
        if (quotationMarks >= 2) return true;
        String trimmed = text.trim();
        return trimmed.startsWith("—") || trimmed.startsWith("–") || trimmed.startsWith("- ");
    }

    private static boolean endsWithEllipsis(String text) {
        return text.endsWith("…") || text.endsWith("...") || text.endsWith("……");
    }

    private static String stripClosingMarks(String text) {
        String value = text;
        while (!value.isEmpty()) {
            char last = value.charAt(value.length() - 1);
            if (last == '”' || last == '’' || last == '"' || last == '\'' || last == ')'
                    || last == ']' || last == '}' || last == '»' || last == '›') {
                value = value.substring(0, value.length() - 1).trim();
            } else {
                break;
            }
        }
        return value;
    }

    private static Profile profile(float speed, float pitch, float volume, Cue cue) {
        return new Profile(clamp(speed, 0.95f, 1.05f), clamp(pitch, 0.95f, 1.05f),
                clamp(volume, 0.95f, 1.08f), cue);
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
