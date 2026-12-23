package com.whisper.wowaudio;

/** Small output-stage safeguards for PCM conversion; does not alter the synthesis sample rate. */
final class NaraPcmOutput {
    static final float PEAK_HEADROOM = 0.98f;
    static final int SAMPLE_RATE = 24_000;
    static final int EDGE_FADE_SAMPLES = SAMPLE_RATE * 5 / 1_000;

    private NaraPcmOutput() { }

    /** Attenuates only when the requested gain would hard-clip a chunk; it never boosts audio. */
    static float peakSafeGain(float[] samples, float requestedGain) {
        if (!Float.isFinite(requestedGain)) throw new IllegalArgumentException("Audio gain must be finite");
        float gain = Math.max(0f, requestedGain);
        if (samples == null || samples.length == 0 || gain == 0f) return gain;
        float peak = 0f;
        for (float sample : samples) {
            if (!Float.isFinite(sample)) throw new IllegalArgumentException("Audio samples must be finite");
            peak = Math.max(peak, Math.abs(sample));
        }
        if (peak == 0f || peak * gain <= PEAK_HEADROOM) return gain;
        return (float) (gain * (PEAK_HEADROOM / ((double) peak * gain)));
    }

    /** Five-millisecond linear edge ramp prevents abrupt PCM discontinuities between chunks. */
    static float edgeFadeFactor(int sampleIndex, int sampleCount) {
        if (sampleCount <= 1 || sampleIndex < 0 || sampleIndex >= sampleCount) return 1f;
        int fadeSamples = Math.min(EDGE_FADE_SAMPLES, sampleCount / 2);
        if (fadeSamples <= 1) return 1f;
        float fadeIn = Math.min(1f, sampleIndex / (float) (fadeSamples - 1));
        float fadeOut = Math.min(1f, (sampleCount - 1 - sampleIndex) / (float) (fadeSamples - 1));
        return Math.min(fadeIn, fadeOut);
    }
}
