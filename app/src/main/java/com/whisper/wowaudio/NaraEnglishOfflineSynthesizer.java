package com.whisper.wowaudio;

import android.content.Context;
import android.media.AudioFormat;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** Captures an installed, explicitly offline Android English TTS voice as 24 kHz mono PCM. */
final class NaraEnglishOfflineSynthesizer implements AutoCloseable {
    static final String MISSING_VOICE_MESSAGE =
            "No offline English voice is installed. Download an English voice in your device’s Text-to-speech settings, then retry.";
    private static final int OUTPUT_SAMPLE_RATE = 24_000;
    private static final int MAX_UTTERANCE_SECONDS = 120;
    private static final AtomicLong NEXT_ID = new AtomicLong();

    private final Context context;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final CountDownLatch ready = new CountDownLatch(1);
    private final AtomicReference<Exception> initializationFailure = new AtomicReference<>();
    private final Map<String, Capture> captures = new ConcurrentHashMap<>();
    private volatile TextToSpeech tts;
    private volatile boolean closed;

    NaraEnglishOfflineSynthesizer(Context context) throws IOException, InterruptedException {
        if (context == null) throw new IllegalArgumentException("Context is required");
        this.context = context.getApplicationContext();
        Runnable initialize = this::createEngine;
        if (Looper.myLooper() == Looper.getMainLooper()) initialize.run();
        else mainHandler.post(initialize);
        if (!ready.await(20, TimeUnit.SECONDS))
            throw new IOException("Android Text-to-speech did not become ready");
        Exception failure = initializationFailure.get();
        if (failure != null) throw new IOException(failure.getMessage(), failure);
        if (tts == null) throw new IOException("Android Text-to-speech is unavailable");
    }

    private void createEngine() {
        if (closed) { ready.countDown(); return; }
        final AtomicReference<TextToSpeech> engineReference = new AtomicReference<>();
        TextToSpeech created;
        try {
            created = new TextToSpeech(context,
                    status -> mainHandler.post(() -> initializeEngine(engineReference.get(), status)));
        } catch (RuntimeException failure) {
            initializationFailure.set(new IOException("Android Text-to-speech is unavailable", failure));
            ready.countDown();
            return;
        }
        engineReference.set(created);
        if (closed) created.shutdown(); else tts = created;
    }

    private void initializeEngine(TextToSpeech engine, int status) {
        if (engine == null || closed) {
            if (engine != null) engine.shutdown();
            ready.countDown();
            return;
        }
        try {
            if (status != TextToSpeech.SUCCESS) throw new IOException("Android Text-to-speech is unavailable");
            Voice selected = bestOfflineEnglishVoice(engine.getVoices());
            if (selected == null) throw new IOException(MISSING_VOICE_MESSAGE);
            if (engine.setVoice(selected) != TextToSpeech.SUCCESS)
                throw new IOException(MISSING_VOICE_MESSAGE);
            engine.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String utteranceId) { }
                @Override public void onDone(String utteranceId) {
                    Capture capture = captures.get(utteranceId);
                    if (capture != null) capture.finish(null);
                }
                @Override public void onError(String utteranceId) {
                    Capture capture = captures.get(utteranceId);
                    if (capture != null) capture.finish(new IOException("Offline English speech synthesis failed"));
                }
                @Override public void onError(String utteranceId, int errorCode) {
                    Capture capture = captures.get(utteranceId);
                    if (capture != null) capture.finish(new IOException(
                            "Offline English speech synthesis failed (" + errorCode + ")"));
                }
                @Override public void onBeginSynthesis(String utteranceId, int sampleRateInHz,
                        int audioFormat, int channelCount) {
                    Capture capture = captures.get(utteranceId);
                    if (capture != null) capture.setFormat(sampleRateInHz, audioFormat, channelCount);
                }
                @Override public void onAudioAvailable(String utteranceId, byte[] audio) {
                    Capture capture = captures.get(utteranceId);
                    if (capture != null) capture.append(audio);
                }
            });
            tts = engine;
        } catch (Exception failure) {
            initializationFailure.set(failure);
            engine.shutdown();
            if (tts == engine) tts = null;
        } finally {
            ready.countDown();
        }
    }

    float[] synthesize(String text) throws Exception {
        if (closed) throw new IOException("Offline English speech is closed");
        if (text == null || text.trim().isEmpty()) return new float[0];
        TextToSpeech engine = tts;
        if (engine == null) throw new IOException("Android Text-to-speech is unavailable");

        String id = "nara-english-" + NEXT_ID.incrementAndGet();
        Capture capture = new Capture();
        captures.put(id, capture);
        File output = File.createTempFile("nara-english-", ".wav", context.getCacheDir());
        try {
            int status = engine.synthesizeToFile(text.trim(), new Bundle(), output, id);
            if (status != TextToSpeech.SUCCESS) throw new IOException("Offline English speech could not be queued");
            if (!capture.done.await(60, TimeUnit.SECONDS)) {
                engine.stop();
                throw new IOException("Offline English speech took too long to prepare");
            }
            if (capture.failure != null) throw capture.failure;
            byte[] pcm = capture.bytes();
            if (pcm.length == 0) throw new IOException("The installed offline English voice returned no audio");
            return convertToOutput(capture.sampleRate, capture.encoding, capture.channels, pcm);
        } finally {
            captures.remove(id);
            if (output.exists()) output.delete();
        }
    }

    static boolean isOfflineEnglishVoice(Locale locale, boolean needsNetwork) {
        return locale != null && "en".equalsIgnoreCase(locale.getLanguage()) && !needsNetwork;
    }

    static boolean hasInstalledVoiceData(Set<String> features) {
        return features == null || !features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED);
    }

    private static Voice bestOfflineEnglishVoice(Set<Voice> voices) {
        if (voices == null || voices.isEmpty()) return null;
        Voice best = null;
        for (Voice voice : voices) {
            if (!isOfflineEnglishVoice(voice.getLocale(), voice.isNetworkConnectionRequired())
                    || !hasInstalledVoiceData(voice.getFeatures())) continue;
            if (best == null || voice.getQuality() > best.getQuality()
                    || (voice.getQuality() == best.getQuality() && voice.getLatency() < best.getLatency()))
                best = voice;
        }
        return best;
    }

    static float[] convertToOutput(int sampleRate, int encoding, int channels, byte[] pcm)
            throws IOException {
        if (sampleRate <= 0 || channels <= 0 || channels > 8)
            throw new IOException("The installed English voice returned an unsupported audio format");
        int bytesPerSample;
        if (encoding == AudioFormat.ENCODING_PCM_8BIT) bytesPerSample = 1;
        else if (encoding == AudioFormat.ENCODING_PCM_16BIT) bytesPerSample = 2;
        else if (encoding == AudioFormat.ENCODING_PCM_FLOAT) bytesPerSample = 4;
        else throw new IOException("The installed English voice returned an unsupported audio format");
        long frameBytes = (long) bytesPerSample * channels;
        int frames = (int) Math.min(Integer.MAX_VALUE, pcm.length / frameBytes);
        long maximumInputFrames = (long) sampleRate * MAX_UTTERANCE_SECONDS;
        if (frames <= 0 || frames > maximumInputFrames)
            throw new IOException("The English speech passage is outside the safe audio-buffer limit");

        ByteBuffer input = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN);
        float[] mono = new float[frames];
        for (int frame = 0; frame < frames; frame++) {
            float sum = 0f;
            for (int channel = 0; channel < channels; channel++) {
                float value;
                if (encoding == AudioFormat.ENCODING_PCM_8BIT) {
                    value = ((input.get() & 0xff) - 128) / 128f;
                } else if (encoding == AudioFormat.ENCODING_PCM_16BIT) {
                    value = input.getShort() / 32768f;
                } else {
                    value = input.getFloat();
                    if (!Float.isFinite(value)) throw new IOException("The English voice returned invalid audio samples");
                }
                sum += value;
            }
            mono[frame] = Math.max(-1f, Math.min(1f, sum / channels));
        }
        if (sampleRate == OUTPUT_SAMPLE_RATE) return mono;
        long outputCountLong = Math.round(frames * (double) OUTPUT_SAMPLE_RATE / sampleRate);
        if (outputCountLong <= 0 || outputCountLong > (long) OUTPUT_SAMPLE_RATE * MAX_UTTERANCE_SECONDS)
            throw new IOException("The English speech passage is outside the safe audio-buffer limit");
        int outputCount = (int) outputCountLong;
        float[] resampled = new float[outputCount];
        double sourceStep = sampleRate / (double) OUTPUT_SAMPLE_RATE;
        for (int i = 0; i < outputCount; i++) {
            double position = i * sourceStep;
            int left = Math.min(frames - 1, (int) position);
            int right = Math.min(frames - 1, left + 1);
            float fraction = (float) (position - left);
            resampled[i] = mono[left] + (mono[right] - mono[left]) * fraction;
        }
        return resampled;
    }

    private static final class Capture {
        final CountDownLatch done = new CountDownLatch(1);
        private final ByteArrayOutputStream output = new ByteArrayOutputStream();
        private long maximumBytes = 0L;
        volatile int sampleRate;
        volatile int encoding;
        volatile int channels;
        volatile Exception failure;

        synchronized void setFormat(int sampleRate, int encoding, int channels) {
            this.sampleRate = sampleRate;
            this.encoding = encoding;
            this.channels = channels;
            int bytesPerSample = encoding == AudioFormat.ENCODING_PCM_8BIT ? 1
                    : encoding == AudioFormat.ENCODING_PCM_FLOAT ? 4 : 2;
            maximumBytes = Math.max(0L, (long) sampleRate * MAX_UTTERANCE_SECONDS * channels * bytesPerSample);
        }

        synchronized void append(byte[] chunk) {
            if (chunk == null || chunk.length == 0 || failure != null) return;
            if (maximumBytes <= 0L || output.size() + (long) chunk.length > maximumBytes) {
                failure = new IOException("The English speech passage exceeds the safe audio-buffer limit");
                done.countDown();
                return;
            }
            output.write(chunk, 0, chunk.length);
        }

        synchronized byte[] bytes() { return output.toByteArray(); }

        void finish(Exception error) {
            if (error != null) failure = error;
            done.countDown();
        }
    }

    @Override public void close() {
        closed = true;
        TextToSpeech engine = tts;
        if (engine != null) engine.shutdown();
        for (Capture capture : captures.values()) capture.finish(new IOException("Offline English speech closed"));
        captures.clear();
    }
}
