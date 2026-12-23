package com.whisper.wowaudio;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.util.List;

/** Nara is the only voice engine: catalog, cache keying and chunk bounds. */
public final class NaraOnlyTest {

    @Test public void catalogHasFourPinnedVoices() {
        List<NaraVoiceCatalog.Voice> voices = NaraVoiceCatalog.all();
        assertEquals(4, voices.size());
        assertEquals("shoon", voices.get(0).id);
        assertEquals("thazin", voices.get(1).id);
        assertEquals("ko-banyar", voices.get(2).id);
        assertEquals("htet-myat", voices.get(3).id);
        for (NaraVoiceCatalog.Voice voice : voices) {
            assertTrue(voice.packageSizeBytes > 170_000_000L);
            assertTrue(voice.packageSizeBytes < 180_000_000L);
            assertEquals(64, voice.packageSha256.length());
            assertTrue(voice.downloadUrl.startsWith("https://huggingface.co/YeeNyunn/nara-mini-v1/resolve/"));
            assertTrue(voice.downloadUrl.endsWith("/packages/nara-mini-1-" + voice.id + ".nara"));
            assertTrue(NaraVoiceCatalog.isValidId(voice.id));
        }
        assertNull(NaraVoiceCatalog.find("unknown-voice"));
        assertFalse(NaraVoiceCatalog.isValidId(null));
    }

    @Test public void cacheIsKeyedByVoiceAndText() {
        File root = new File(System.getProperty("java.io.tmpdir"), "wow-audio-nara-cache-test");
        BookStore.Book book = new BookStore.Book("book1", "Title", "", "t.epub",
                "epub", 0L, root);
        File shoon = AudioCache.nara(book, 3, "shoon", "မင်္ဂလာပါ။");
        File thazin = AudioCache.nara(book, 3, "thazin", "မင်္ဂလာပါ။");
        File otherText = AudioCache.nara(book, 3, "shoon", "နေကောင်းလား။");
        assertNotEquals(shoon.getPath(), thazin.getPath());
        assertNotEquals(shoon.getPath(), otherText.getPath());
        assertTrue(shoon.getPath().contains("speech-cache/nara/shoon"));
        assertTrue(shoon.getName().startsWith("00003-"));
        assertTrue(shoon.getName().endsWith(".wav"));
        // Deterministic: same voice+text+index always maps to the same cache file.
        assertEquals(shoon.getPath(), AudioCache.nara(book, 3, "shoon", "မင်္ဂလာပါ။").getPath());
        assertNull(AudioCache.existing(book, 3, null, "မင်္ဂလာပါ။"));
        assertNull(AudioCache.existing(book, 3, "shoon", "မင်္ဂလာပါ။"));
    }

    @Test public void playbackChunksAreBounded() {
        StringBuilder longText = new StringBuilder();
        for (int i = 0; i < 40; i++) longText.append("ဒါက စမ်းသပ်စာကြောင်းတစ်ခု ဖြစ်ပါတယ်။ ");
        List<NaraSpeechChunker.Chunk> chunks =
                NaraSpeechChunker.splitForPlayback(longText.toString());
        assertTrue(chunks.size() > 1);
        for (NaraSpeechChunker.Chunk chunk : chunks) {
            assertTrue(chunk.text.codePointCount(0, chunk.text.length())
                    <= NaraSpeechChunker.MAX_CODE_POINTS);
            assertTrue(chunk.pauseMs > 0);
        }
        assertTrue(NaraSpeechChunker.splitForPlayback("").isEmpty());
        assertTrue(NaraSpeechChunker.splitForPlayback(null).isEmpty());
    }

    @Test public void readingStylesHaveNoRemovedEngine() {
        assertEquals(8, VoiceSettings.READING_STYLES.length);
        assertEquals("expressive", VoiceSettings.STYLE_EXPRESSIVE);
    }
}
