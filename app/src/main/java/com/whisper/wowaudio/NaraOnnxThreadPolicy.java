package com.whisper.wowaudio;

/** Bounded CPU policy for sustained Nara inference, independent of Android APIs for JVM tests. */
final class NaraOnnxThreadPolicy {
    static final int UNKNOWN_THERMAL_STATUS = -1;
    static final int THERMAL_STATUS_MODERATE = 2;
    static final int THERMAL_STATUS_SEVERE = 3;
    static final int USE_ORT_DEFAULT_THREADS = 0;
    static final int MAX_CONSERVATIVE_THREADS = 4;
    static final int MAX_HOT_THREADS = 2;

    private NaraOnnxThreadPolicy() { }

    static int recommendThreadCount(int availableProcessors, boolean powerSaveMode, int thermalStatus) {
        int available = Math.max(1, availableProcessors);
        if (thermalStatus >= THERMAL_STATUS_SEVERE)
            return Math.min(available, MAX_HOT_THREADS);
        if (powerSaveMode || thermalStatus >= THERMAL_STATUS_MODERATE)
            return Math.min(available, MAX_CONSERVATIVE_THREADS);
        return USE_ORT_DEFAULT_THREADS;
    }
}
