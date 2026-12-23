package com.whisper.wowaudio;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * Persistent per-book Nara speech cache. Deleting a book deletes its cached
 * speech too. Cache files from older voice engines are left on disk untouched
 * and simply never read again.
 */
final class AudioCache {
    private AudioCache() { }

    static File nara(BookStore.Book book, int index, String voiceId, String text) {
        String safeVoice = safe(voiceId);
        File dir = new File(book.directory, "speech-cache/nara/" + safeVoice);
        String signature = sha256("nara-mini-v1\n" + BurmeseProsody.RENDER_VERSION
                + "\n" + voiceId + "\n" + text);
        return new File(dir, String.format(Locale.US, "%05d-%s.wav",
                index, signature.substring(0, 16)));
    }

    static File existing(BookStore.Book book, int index, String voiceId, String text) {
        if (book == null || voiceId == null) return null;
        File f = nara(book, index, voiceId, text);
        return f.isFile() && f.length() > 44 ? f : null;
    }

    static void ensureParent(File file) {
        File parent = file == null ? null : file.getParentFile();
        if (parent != null && !parent.exists()) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
    }

    private static String safe(String value) {
        return value == null ? "voice" : value.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(digest.length * 2);
            for (byte b : digest) out.append(String.format(Locale.US, "%02x", b & 0xff));
            return out.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
