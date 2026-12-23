package com.whisper.wowaudio;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Owns local Nara models and their private listening preferences. */
public final class NaraVoiceStore {
    public static final String PREFERENCES_NAME = "wow_audio_nara";
    public static final String PROFILE_NARA_FULL = "full";
    public static final String PROFILE_NARA_LITE = "lite";
    private static final String PREF_SELECTED_VOICE = "nara_mini_v1_selected_voice";
    private static final String PREF_NARA_PROFILE = "nara_playback_profile";

    private NaraVoiceStore() { }

    /** Returns the only allowed model root: noBackupFilesDir/nara_mini_v1/v1. */
    public static File modelRoot(Context context) throws IOException {
        if (context == null) throw new IllegalArgumentException("Context is required");
        File noBackup = context.getNoBackupFilesDir().getCanonicalFile();
        File root = new File(new File(noBackup, "nara_mini_v1"), "v1");
        File canonical = root.getCanonicalFile();
        if (!canonical.equals(root.getAbsoluteFile()))
            throw new IOException("Nara model storage must not follow a symbolic link");
        if (!canonical.exists() && !canonical.mkdirs() && !canonical.isDirectory())
            throw new IOException("Unable to create Nara model storage");
        if (!canonical.isDirectory()) throw new IOException("Nara model storage is unavailable");
        return canonical;
    }

    /** Path-only variant for tests and internal filesystem operations. */
    static File modelRootFromNoBackupDirectory(File noBackupDirectory) throws IOException {
        if (noBackupDirectory == null) throw new IllegalArgumentException("No-backup directory is required");
        File base = noBackupDirectory.getCanonicalFile();
        File root = new File(new File(base, "nara_mini_v1"), "v1");
        File canonical = root.getCanonicalFile();
        if (!canonical.equals(root.getAbsoluteFile()))
            throw new IOException("Nara model storage must not follow a symbolic link");
        if (!canonical.exists() && !canonical.mkdirs() && !canonical.isDirectory())
            throw new IOException("Unable to create Nara model storage");
        if (!canonical.isDirectory()) throw new IOException("Nara model storage is unavailable");
        return canonical;
    }

    public static File voiceDirectory(Context context, String voiceId) throws IOException {
        NaraVoiceCatalog.Voice voice = NaraVoiceCatalog.find(voiceId);
        if (voice == null) throw new IllegalArgumentException("Unknown Nara voice");
        return new File(modelRoot(context), voice.id);
    }

    static File voiceDirectory(File modelRoot, String voiceId) throws IOException {
        NaraVoiceCatalog.Voice voice = NaraVoiceCatalog.find(voiceId);
        if (voice == null) throw new IllegalArgumentException("Unknown Nara voice");
        File root = modelRoot.getCanonicalFile();
        File directory = new File(root, voice.id);
        if (!directory.getCanonicalFile().equals(directory.getAbsoluteFile()))
            throw new IOException("Nara voice path must not follow a symbolic link");
        return directory;
    }

    public static boolean isInstalled(Context context, String voiceId) {
        if (context == null || !NaraVoiceCatalog.isValidId(voiceId)) return false;
        try { return isInstalled(voiceDirectory(context, voiceId)); }
        catch (IOException e) { return false; }
    }

    static boolean isInstalled(File directory) {
        return directory != null && directory.isDirectory()
                && new File(directory, "encoder.onnx").isFile()
                && new File(directory, "decoder.onnx").isFile()
                && new File(directory, "voice.json").isFile()
                && new File(directory, "manifest.json").isFile();
    }

    public static List<String> listInstalledVoiceIds(Context context) {
        if (context == null) return Collections.emptyList();
        ArrayList<String> result = new ArrayList<>();
        for (NaraVoiceCatalog.Voice voice : NaraVoiceCatalog.all())
            if (isInstalled(context, voice.id)) result.add(voice.id);
        return Collections.unmodifiableList(result);
    }

    public static String getSelectedVoiceId(Context context) {
        if (context == null) return null;
        String id = preferences(context).getString(PREF_SELECTED_VOICE, null);
        return NaraVoiceCatalog.isValidId(id) && isInstalled(context, id) ? id : null;
    }

    public static String getNaraProfile(Context context) {
        if (context == null) return PROFILE_NARA_FULL;
        String profile = preferences(context).getString(PREF_NARA_PROFILE, PROFILE_NARA_FULL);
        return PROFILE_NARA_LITE.equals(profile) ? PROFILE_NARA_LITE : PROFILE_NARA_FULL;
    }

    public static boolean isNaraLite(Context context) {
        return PROFILE_NARA_LITE.equals(getNaraProfile(context));
    }

    public static void selectNaraProfile(Context context, String profile) {
        if (context == null) throw new IllegalArgumentException("Context is required");
        if (!PROFILE_NARA_FULL.equals(profile) && !PROFILE_NARA_LITE.equals(profile))
            throw new IllegalArgumentException("Unknown Nara playback profile");
        preferences(context).edit().putString(PREF_NARA_PROFILE, profile).apply();
    }

    /** Selects an already-installed model; selection can never refer to a missing package. */
    public static void selectVoice(Context context, String voiceId) {
        if (context == null || !NaraVoiceCatalog.isValidId(voiceId) || !isInstalled(context, voiceId))
            throw new IllegalArgumentException("Select a voice that is installed on this device");
        preferences(context).edit().putString(PREF_SELECTED_VOICE, voiceId).apply();
    }

    public static boolean deleteVoice(Context context, String voiceId) throws IOException {
        if (context == null) throw new IllegalArgumentException("Context is required");
        NaraVoiceCatalog.Voice voice = NaraVoiceCatalog.find(voiceId);
        if (voice == null) throw new IllegalArgumentException("Unknown Nara voice");
        File root = modelRoot(context).getCanonicalFile();
        File target = voiceDirectory(root, voice.id).getCanonicalFile();
        if (!root.equals(target.getParentFile())) throw new IOException("Refusing to delete outside Nara storage");
        boolean removed = !target.exists() || deleteTreeWithoutFollowingLinks(target, root);
        if (voice.id.equals(preferences(context).getString(PREF_SELECTED_VOICE, null)))
            preferences(context).edit().remove(PREF_SELECTED_VOICE).apply();
        return removed;
    }

    static boolean deleteVoice(File root, String voiceId) throws IOException {
        NaraVoiceCatalog.Voice voice = NaraVoiceCatalog.find(voiceId);
        if (voice == null) throw new IllegalArgumentException("Unknown Nara voice");
        File canonicalRoot = root.getCanonicalFile();
        File target = voiceDirectory(canonicalRoot, voice.id).getCanonicalFile();
        if (!canonicalRoot.equals(target.getParentFile())) throw new IOException("Refusing to delete outside Nara storage");
        return !target.exists() || deleteTreeWithoutFollowingLinks(target, canonicalRoot);
    }

    private static boolean deleteTreeWithoutFollowingLinks(File target, File root) throws IOException {
        File canonical = target.getCanonicalFile();
        if (canonical.equals(root) || !root.equals(canonical.getParentFile()))
            throw new IOException("Refusing unsafe Nara model deletion");
        File[] children = target.listFiles();
        if (children != null) {
            for (File child : children) {
                File childCanonical = child.getCanonicalFile();
                if (!canonical.equals(childCanonical.getParentFile()))
                    throw new IOException("Refusing to follow a link while deleting Nara model");
                if (child.isDirectory() && !deleteTreeWithoutLinks(child, canonical)) return false;
                if (child.isFile() && !child.delete()) return false;
                if (!child.isDirectory() && !child.isFile() && !child.delete()) return false;
            }
        }
        return !target.exists() || target.delete();
    }

    private static boolean deleteTreeWithoutLinks(File target, File parent) throws IOException {
        if (!parent.equals(target.getCanonicalFile().getParentFile()))
            throw new IOException("Refusing unsafe nested model deletion");
        File[] children = target.listFiles();
        if (children != null) for (File child : children) {
            File canonical = child.getCanonicalFile();
            if (!target.getCanonicalFile().equals(canonical.getParentFile()))
                throw new IOException("Refusing to follow a link while deleting Nara model");
            if (child.isDirectory()) {
                if (!deleteTreeWithoutLinks(child, target.getCanonicalFile())) return false;
            } else if (!child.delete()) return false;
        }
        return !target.exists() || target.delete();
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE);
    }
}
