package com.whisper.wowaudio;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Immutable catalog for Nara Mini v1 voice packages. */
public final class NaraVoiceCatalog {
    public static final String MODEL_REPOSITORY = "YeeNyunn/nara-mini-v1";
    public static final String REVISION = "6b7a06561affaf933822c37cbbb3f98204dbabac";

    public static final class Voice {
        public final String id;
        public final String displayName;
        public final long packageSizeBytes;
        public final String packageSha256;
        public final String downloadUrl;

        Voice(String id, String displayName, long packageSizeBytes, String packageSha256) {
            this.id = id;
            this.displayName = displayName;
            this.packageSizeBytes = packageSizeBytes;
            this.packageSha256 = packageSha256;
            this.downloadUrl = "https://huggingface.co/" + MODEL_REPOSITORY + "/resolve/" + REVISION
                    + "/packages/nara-mini-1-" + id + ".nara";
        }

        /** Constructor for small, deterministic package fixtures in unit tests. */
        Voice(String id, String displayName, long packageSizeBytes, String packageSha256, String downloadUrl) {
            this.id = id;
            this.displayName = displayName;
            this.packageSizeBytes = packageSizeBytes;
            this.packageSha256 = packageSha256;
            this.downloadUrl = downloadUrl;
        }
    }

    private static final List<Voice> VOICES;
    static {
        ArrayList<Voice> voices = new ArrayList<>();
        voices.add(new Voice("shoon", "Shoon", 173121142L,
                "e31d74e809b4129d976c261105a8f9faa7c4cf772738c66f34d0e9cd0e978ce4"));
        voices.add(new Voice("thazin", "Thazin", 173128771L,
                "7a5ebd0fada86a1c603d644a1964b41602593a59d337ab2b5380fc26225854ea"));
        voices.add(new Voice("ko-banyar", "Ko Banyar", 173125747L,
                "dbddc4d0f17787ac4f29806d0c0a05317bc1560acaaf23f5fd56a25e65b31f73"));
        voices.add(new Voice("htet-myat", "Htet Myat", 173127303L,
                "e8eb76f4f08e5f5863ecb0153e7bde346e54b3eb5478c37c08ce4eb0a773a919"));
        VOICES = Collections.unmodifiableList(voices);
    }

    private NaraVoiceCatalog() { }

    public static List<Voice> all() { return VOICES; }

    public static Voice find(String id) {
        if (id == null) return null;
        for (Voice voice : VOICES) if (voice.id.equals(id)) return voice;
        return null;
    }

    static boolean isValidId(String id) { return find(id) != null; }
}
