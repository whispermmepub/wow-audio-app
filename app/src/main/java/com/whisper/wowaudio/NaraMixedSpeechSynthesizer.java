package com.whisper.wowaudio;

import android.content.Context;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Routes Burmese to Nara and embedded Latin text to an installed offline Android English voice. */
final class NaraMixedSpeechSynthesizer implements AutoCloseable {
    private static final int SAMPLE_RATE = 24_000;
    private static final int LANGUAGE_BOUNDARY_SILENCE_MS = 15;

    interface SpeechEngine extends AutoCloseable {
        float[] synthesize(String text) throws Exception;
        @Override default void close() { }
    }

    interface SpeechEngineFactory { SpeechEngine create() throws Exception; }

    private static final class AudioPart {
        final NaraMixedSpeechSegmenter.Language language;
        final float[] samples;
        AudioPart(NaraMixedSpeechSegmenter.Language language, float[] samples) {
            this.language = language;
            this.samples = samples;
        }
    }

    private final SpeechEngine burmese;
    private final SpeechEngineFactory englishFactory;
    private SpeechEngine english;
    private boolean closed;

    NaraMixedSpeechSynthesizer(Context context, NaraOnnxSynthesizer burmese) {
        if (context == null || burmese == null) throw new IllegalArgumentException("Speech synthesizers are required");
        Context appContext = context.getApplicationContext();
        this.burmese = new SpeechEngine() {
            @Override public float[] synthesize(String text) throws Exception { return burmese.synthesize(text); }
            @Override public void close() { burmese.close(); }
        };
        this.englishFactory = () -> {
            NaraEnglishOfflineSynthesizer engine = new NaraEnglishOfflineSynthesizer(appContext);
            return new SpeechEngine() {
                @Override public float[] synthesize(String text) throws Exception { return engine.synthesize(text); }
                @Override public void close() { engine.close(); }
            };
        };
    }

    /** Test seam for deterministic routing and error-policy tests. */
    NaraMixedSpeechSynthesizer(SpeechEngine burmese, SpeechEngine english) {
        if (burmese == null) throw new IllegalArgumentException("Burmese speech engine is required");
        this.burmese = burmese;
        this.english = english;
        this.englishFactory = english == null ? () -> {
            throw new IOException(NaraEnglishOfflineSynthesizer.MISSING_VOICE_MESSAGE);
        } : () -> english;
    }

    synchronized float[] synthesize(String text) throws Exception {
        if (closed) throw new IOException("Speech synthesis is closed");
        List<NaraMixedSpeechSegmenter.Segment> segments = NaraMixedSpeechSegmenter.split(text);
        if (segments.isEmpty()) return new float[0];
        List<AudioPart> audioParts = new ArrayList<>(segments.size());
        long sampleCount = 0L;
        NaraMixedSpeechSegmenter.Language previousLanguage = null;
        int boundarySamples = SAMPLE_RATE * LANGUAGE_BOUNDARY_SILENCE_MS / 1000;
        for (NaraMixedSpeechSegmenter.Segment segment : segments) {
            String spokenText = segment.text.trim();
            if (spokenText.isEmpty()) continue;
            float[] part;
            if (segment.language == NaraMixedSpeechSegmenter.Language.ENGLISH) {
                if (english == null) english = englishFactory.create();
                part = english.synthesize(spokenText);
            } else {
                try {
                    part = burmese.synthesize(spokenText);
                } catch (NaraNoSpeechException noPronounceableBurmese) {
                    // Skip only the frontend's explicit empty-phoneme result. Model, format,
                    // missing offline voice, and runtime failures continue to surface to the player.
                    continue;
                }
            }
            if (part == null) throw new IOException("Speech engine returned no audio buffer");
            if (part.length == 0) continue;
            if (previousLanguage != null && previousLanguage != segment.language)
                sampleCount += boundarySamples;
            sampleCount += part.length;
            if (sampleCount > NaraOnnxSynthesizer.MAX_AUDIO_SAMPLES)
                throw new IOException("Mixed-language speech chunk exceeds its safe audio-buffer duration");
            audioParts.add(new AudioPart(segment.language, part));
            previousLanguage = segment.language;
        }
        if (audioParts.isEmpty()) return new float[0];
        if (audioParts.size() == 1) return audioParts.get(0).samples;
        float[] output = new float[(int) sampleCount];
        int offset = 0;
        previousLanguage = null;
        for (AudioPart part : audioParts) {
            if (previousLanguage != null && previousLanguage != part.language)
                offset += boundarySamples;
            System.arraycopy(part.samples, 0, output, offset, part.samples.length);
            offset += part.samples.length;
            previousLanguage = part.language;
        }
        return output;
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        if (english != null && english != burmese) english.close();
        burmese.close();
    }
}
