package com.whisper.wowaudio;

import android.content.Context;
import android.os.Build;
import android.os.PowerManager;
import android.util.Log;

import ai.onnxruntime.NodeInfo;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import ai.onnxruntime.TensorInfo;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** CPU-only Nara Mini v1 inference using the pinned ONNX packages and Burmese frontend. */
final class NaraOnnxSynthesizer implements AutoCloseable {
    static final int MAX_PHONEME_TOKENS = 508;
    static final long MAX_DURATION_FRAMES = 20_000L;
    static final int MAX_AUDIO_SAMPLES = 24_000 * 120;
    private final OrtEnvironment environment;
    private final OrtSession encoder;
    private final OrtSession decoder;
    private final NaraMyanmarFrontend frontend;
    private final Map<String, Integer> vocabulary;
    private final int[] centers;
    private final float[][] styles;
    private final int sampleRate;
    private volatile boolean closed;

    NaraOnnxSynthesizer(Context context, String voiceId) throws Exception {
        if (context == null) throw new IllegalArgumentException("Context is required");
        if (!NaraVoiceStore.isInstalled(context, voiceId)) throw new IOException("Download a Nara voice before listening");
        File voiceDirectory = NaraVoiceStore.voiceDirectory(context, voiceId);
        File encoderFile = new File(voiceDirectory, "encoder.onnx");
        File decoderFile = new File(voiceDirectory, "decoder.onnx");
        File voiceFile = new File(voiceDirectory, "voice.json");
        if (!encoderFile.isFile() || !decoderFile.isFile() || !voiceFile.isFile())
            throw new IOException("The selected Nara voice is incomplete; download it again");

        JSONObject metadata;
        try (InputStream input = new FileInputStream(voiceFile);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8_192];
            int read;
            while ((read = input.read(buffer)) >= 0) if (read > 0) output.write(buffer, 0, read);
            byte[] bytes = output.toByteArray();
            metadata = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
        } catch (IOException | JSONException e) {
            throw new IOException("Nara voice metadata could not be read", e);
        }
        this.sampleRate = metadata.optInt("sample_rate", 24_000);
        if (sampleRate != 24_000) throw new IOException("Unsupported Nara audio sample rate");
        JSONObject vocabJson = metadata.optJSONObject("vocab");
        org.json.JSONArray centersJson = metadata.optJSONArray("centers");
        org.json.JSONArray stylesJson = metadata.optJSONArray("styles");
        if (vocabJson == null || centersJson == null || stylesJson == null
                || centersJson.length() == 0 || centersJson.length() != stylesJson.length())
            throw new IOException("Nara voice metadata is incomplete");
        this.vocabulary = new HashMap<>();
        for (Iterator<String> it = vocabJson.keys(); it.hasNext();) {
            String symbol = it.next();
            int token = vocabJson.optInt(symbol, -1);
            if (token >= 0) vocabulary.put(symbol, token);
        }
        this.centers = new int[centersJson.length()];
        this.styles = new float[stylesJson.length()][];
        try {
            for (int i = 0; i < centers.length; i++) {
                centers[i] = centersJson.getInt(i);
                org.json.JSONArray vector = stylesJson.getJSONArray(i);
                if (vector.length() != 256) throw new IOException("Unexpected Nara style-vector length");
                styles[i] = new float[vector.length()];
                for (int j = 0; j < vector.length(); j++) styles[i][j] = (float) vector.getDouble(j);
            }
        } catch (JSONException e) {
            throw new IOException("Nara voice style metadata is invalid", e);
        }
        this.frontend = new NaraMyanmarFrontend(assetName -> context.getAssets().open(assetName));
        this.environment = OrtEnvironment.getEnvironment();
        OrtSession.SessionOptions options = new OrtSession.SessionOptions();
        OrtSession openedEncoder = null;
        OrtSession openedDecoder = null;
        try {
            int availableProcessors = Math.max(1, Runtime.getRuntime().availableProcessors());
            PowerManager powerManager = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            boolean powerSaveMode = powerManager != null && powerManager.isPowerSaveMode();
            int thermalStatus = NaraOnnxThreadPolicy.UNKNOWN_THERMAL_STATUS;
            if (powerManager != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try { thermalStatus = powerManager.getCurrentThermalStatus(); }
                catch (RuntimeException ignored) { }
            }
            int intraOpThreads = NaraOnnxThreadPolicy.recommendThreadCount(
                    availableProcessors, powerSaveMode, thermalStatus);
            if (intraOpThreads != NaraOnnxThreadPolicy.USE_ORT_DEFAULT_THREADS)
                options.setIntraOpNumThreads(intraOpThreads);
            options.setInterOpNumThreads(1);
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            Log.i("NaraTTS", "onnx_config intra_threads="
                    + (intraOpThreads == NaraOnnxThreadPolicy.USE_ORT_DEFAULT_THREADS ? "ort_default" : intraOpThreads)
                    + " available_processors=" + availableProcessors + " power_save=" + powerSaveMode
                    + " thermal_status=" + thermalStatus);
            openedEncoder = environment.createSession(encoderFile.getAbsolutePath(), options);
            openedDecoder = environment.createSession(decoderFile.getAbsolutePath(), options);
            validateSessionMetadata(openedEncoder, true);
            validateSessionMetadata(openedDecoder, false);
        } catch (OrtException | IOException | RuntimeException e) {
            closeSession(openedEncoder);
            closeSession(openedDecoder);
            if (e instanceof IOException) throw (IOException) e;
            throw new IOException("The Nara ONNX model could not be loaded on this device", e);
        } finally {
            try { options.close(); } catch (Exception ignored) { }
        }
        this.encoder = openedEncoder;
        this.decoder = openedDecoder;
    }

    int sampleRate() { return sampleRate; }

    float[] synthesize(String text) throws Exception {
        if (closed) throw new IllegalStateException("Nara synthesizer is closed");
        if (text == null || text.trim().isEmpty()) return new float[0];
        if (frontend.hasUnsupportedLatinWords(text))
            throw new IOException("Nara Mini v1 supports Burmese speech only; English or other languages are not supported.");
        int[] tokenIds = mapPhonemes(frontend.phonemizePrepared(text));
        if (tokenIds.length == 0) throw new NaraNoSpeechException();
        if (tokenIds.length > MAX_PHONEME_TOKENS) throw new IOException("This speech passage is too long for Nara Mini");
        int styleIndex = nearestStyle(tokenIds.length);
        float[] style = styles[styleIndex];
        long[] wrappedTokens = new long[tokenIds.length + 2];
        for (int i = 0; i < tokenIds.length; i++) wrappedTokens[i + 1] = tokenIds[i];

        try (OnnxTensor tokenTensor = OnnxTensor.createTensor(environment,
                     LongBuffer.wrap(wrappedTokens), new long[]{1L, wrappedTokens.length});
             OnnxTensor styleTensor = OnnxTensor.createTensor(environment,
                     FloatBuffer.wrap(style), new long[]{1L, style.length});
             OrtSession.Result encoded = encoder.run(tensors("tokens", tokenTensor, "style", styleTensor))) {
            OnnxTensor durationTensor = tensor(encoded, "durations");
            OnnxTensor prosodyTensor = tensor(encoded, "prosody");
            OnnxTensor textTensor = tensor(encoded, "text");
            long[] durations = readDurations(durationTensor, wrappedTokens.length);
            long frameCount = 0L;
            for (long duration : durations) {
                if (duration < 1L) throw new IOException("Nara produced an invalid phoneme duration");
                frameCount += duration;
                if (frameCount > MAX_DURATION_FRAMES) throw new IOException("Nara speech chunk exceeds its safe duration");
            }
            TensorInfo prosodyInfo = (TensorInfo) prosodyTensor.getInfo();
            TensorInfo textInfo = (TensorInfo) textTensor.getInfo();
            long[] prosodyShape = prosodyInfo.getShape();
            long[] textShape = textInfo.getShape();
            if (prosodyShape.length != 3 || textShape.length != 3
                    || prosodyShape[0] != 1L || textShape[0] != 1L
                    || prosodyShape[2] != durations.length || textShape[2] != durations.length)
                throw new IOException("Nara encoder output shape does not match its phoneme durations");
            float[] repeatedProsody = repeatLastAxis(prosodyTensor.getFloatBuffer(),
                    Math.toIntExact(prosodyShape[1]), durations, Math.toIntExact(frameCount));
            float[] repeatedText = repeatLastAxis(textTensor.getFloatBuffer(),
                    Math.toIntExact(textShape[1]), durations, Math.toIntExact(frameCount));
            try (OnnxTensor decoderProsody = OnnxTensor.createTensor(environment,
                         FloatBuffer.wrap(repeatedProsody), new long[]{1L, prosodyShape[1], frameCount});
                 OnnxTensor decoderText = OnnxTensor.createTensor(environment,
                         FloatBuffer.wrap(repeatedText), new long[]{1L, textShape[1], frameCount});
                 OnnxTensor decoderStyle = OnnxTensor.createTensor(environment,
                         FloatBuffer.wrap(style), new long[]{1L, style.length});
                 OrtSession.Result decoded = decoder.run(tensors("prosody", decoderProsody,
                         "text", decoderText, "style", decoderStyle))) {
                OnnxTensor audioTensor = tensor(decoded, "audio");
                FloatBuffer audio = audioTensor.getFloatBuffer();
                if (audio.remaining() > MAX_AUDIO_SAMPLES)
                    throw new IOException("Nara speech chunk exceeds its safe audio-buffer duration");
                float[] samples = new float[audio.remaining()];
                audio.get(samples);
                if (samples.length < 2_400) throw new IOException("Nara produced too little audio for this passage");
                for (float sample : samples) if (!Float.isFinite(sample))
                    throw new IOException("Nara produced invalid audio samples");
                return samples;
            }
        } catch (OrtException | ArithmeticException e) {
            throw new IOException("Nara could not synthesize this passage", e);
        }
    }

    private int[] mapPhonemes(String phonemes) throws IOException {
        if (phonemes == null || phonemes.trim().isEmpty()) return new int[0];
        String[] symbols = phonemes.trim().split("\\s+");
        List<Integer> ids = new ArrayList<>();
        Integer space = vocabulary.get(" ");
        for (int i = 0; i < symbols.length; i++) {
            if (i > 0 && space != null) ids.add(space);
            String symbol = symbols[i];
            for (int offset = 0; offset < symbol.length();) {
                int codePoint = symbol.codePointAt(offset);
                String key = new String(Character.toChars(codePoint));
                Integer token = vocabulary.get(key);
                if (token == null) throw new IOException("This passage contains symbols not supported by the Burmese-only Nara voice");
                ids.add(token);
                offset += Character.charCount(codePoint);
            }
        }
        if (ids.size() > MAX_PHONEME_TOKENS) throw new IOException("This speech passage is too long for Nara Mini");
        int[] out = new int[ids.size()];
        for (int i = 0; i < ids.size(); i++) out[i] = ids.get(i);
        return out;
    }

    private int nearestStyle(int tokenCount) {
        int best = 0;
        int distance = Math.abs(centers[0] - tokenCount);
        for (int i = 1; i < centers.length; i++) {
            int candidate = Math.abs(centers[i] - tokenCount);
            if (candidate < distance) { best = i; distance = candidate; }
        }
        return best;
    }

    private static long[] readDurations(OnnxTensor tensor, int expectedCount) throws OrtException, IOException {
        long[] shape = ((TensorInfo) tensor.getInfo()).getShape();
        if (shape.length != 2 || shape[0] != 1L || shape[1] != expectedCount)
            throw new IOException("Unexpected Nara duration tensor shape");
        LongBuffer buffer = tensor.getLongBuffer();
        if (buffer.remaining() != expectedCount) throw new IOException("Nara duration output is incomplete");
        long[] result = new long[expectedCount];
        buffer.get(result);
        return result;
    }

    static float[] repeatLastAxis(FloatBuffer source, int channels, long[] durations,
                                  int frameCount) throws IOException {
        if (source == null || durations == null)
            throw new IOException("Nara encoder output tensor has an unexpected size");
        int tokenCount = durations.length;
        int expectedInput;
        int expandedLength;
        long durationTotal = 0L;
        try {
            expectedInput = Math.multiplyExact(channels, tokenCount);
            expandedLength = Math.multiplyExact(channels, frameCount);
            for (long duration : durations) {
                if (duration <= 0L) throw new IOException("Nara produced an invalid phoneme duration");
                durationTotal = Math.addExact(durationTotal, duration);
            }
        } catch (ArithmeticException overflow) {
            throw new IOException("Nara encoder output tensor is too large", overflow);
        }
        if (channels <= 0 || frameCount <= 0 || durationTotal != frameCount
                || source.remaining() != expectedInput)
            throw new IOException("Nara encoder output tensor has an unexpected size");
        int sourceStart = source.position();
        float[] expanded = new float[expandedLength];
        int destination = 0;
        for (int channel = 0; channel < channels; channel++) {
            for (int token = 0; token < tokenCount; token++) {
                float value = source.get(sourceStart + channel * tokenCount + token);
                int repeat = Math.toIntExact(durations[token]);
                Arrays.fill(expanded, destination, destination + repeat, value);
                destination += repeat;
            }
        }
        return expanded;
    }

    private static OnnxTensor tensor(OrtSession.Result result, String name) throws OrtException, IOException {
        Optional<ai.onnxruntime.OnnxValue> value = result.get(name);
        if (!value.isPresent() || !(value.get() instanceof OnnxTensor))
            throw new IOException("Nara model is missing tensor output " + name);
        return (OnnxTensor) value.get();
    }

    private static void validateSessionMetadata(OrtSession session, boolean isEncoder) throws OrtException, IOException {
        Map<String, NodeInfo> inputs = session.getInputInfo();
        Map<String, NodeInfo> outputs = session.getOutputInfo();
        if (isEncoder) {
            requireNode(inputs, "tokens", 2);
            requireNode(inputs, "style", 2);
            requireNode(outputs, "durations", 2);
            requireNode(outputs, "prosody", 3);
            requireNode(outputs, "text", 3);
            if (dimension(inputs, "style", 1) != 256L
                    || dimension(outputs, "prosody", 1) != 640L
                    || dimension(outputs, "text", 1) != 512L)
                throw new IOException("Nara encoder tensor dimensions do not match Nara Mini v1");
        } else {
            requireNode(inputs, "prosody", 3);
            requireNode(inputs, "text", 3);
            requireNode(inputs, "style", 2);
            requireNode(outputs, "audio", -1);
            if (dimension(inputs, "prosody", 1) != 640L
                    || dimension(inputs, "text", 1) != 512L
                    || dimension(inputs, "style", 1) != 256L)
                throw new IOException("Nara decoder tensor dimensions do not match Nara Mini v1");
        }
    }

    private static void requireNode(Map<String, NodeInfo> nodes, String name, int rank) throws IOException {
        NodeInfo node = nodes.get(name);
        if (node == null || !(node.getInfo() instanceof TensorInfo)
                || (rank >= 0 && ((TensorInfo) node.getInfo()).getShape().length != rank))
            throw new IOException("Nara model graph is missing expected node " + name);
    }

    private static long dimension(Map<String, NodeInfo> nodes, String name, int index) throws IOException {
        NodeInfo node = nodes == null ? null : nodes.get(name);
        if (node == null || !(node.getInfo() instanceof TensorInfo))
            throw new IOException("Nara model graph metadata is missing " + name);
        TensorInfo info = (TensorInfo) node.getInfo();
        long[] shape = info.getShape();
        return index >= 0 && index < shape.length ? shape[index] : -1L;
    }

    private static Map<String, OnnxTensor> tensors(String firstName, OnnxTensor first,
                                                    String secondName, OnnxTensor second) {
        Map<String, OnnxTensor> values = new HashMap<>();
        values.put(firstName, first);
        values.put(secondName, second);
        return values;
    }

    private static Map<String, OnnxTensor> tensors(String firstName, OnnxTensor first,
                                                    String secondName, OnnxTensor second,
                                                    String thirdName, OnnxTensor third) {
        Map<String, OnnxTensor> values = tensors(firstName, first, secondName, second);
        values.put(thirdName, third);
        return values;
    }

    private static void closeSession(OrtSession session) {
        if (session == null) return;
        try { session.close(); } catch (Exception ignored) { }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        try { encoder.close(); } catch (Exception ignored) { }
        try { decoder.close(); } catch (Exception ignored) { }
    }
}
