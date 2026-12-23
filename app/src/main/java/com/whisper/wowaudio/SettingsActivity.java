package com.whisper.wowaudio;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Nara voice manager: download, select, preview and delete the four offline
 * Nara voices. Nara is WoW Audio's only speech engine; after a voice is
 * downloaded, listening works fully offline with no account or setup.
 */
public final class SettingsActivity extends Activity {
    private static final int NAVY = Color.rgb(11, 45, 105);
    private static final int INK = Color.rgb(23, 36, 64);
    private static final int MUTED = Color.rgb(91, 105, 132);
    private static final int PAGE = Color.rgb(246, 248, 253);
    private static final String PREVIEW_TEXT =
            "မင်္ဂလာပါ။ WoW Audio မှ ကြိုဆိုပါတယ်။ စာအုပ်ကောင်းတစ်အုပ်ကို သဘာဝကျကျ နားထောင်ကြရအောင်။";

    private LinearLayout root;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean downloadCancelled = new AtomicBoolean(false);
    private volatile String downloadingVoiceId;
    private volatile Future<?> workTask;
    private volatile boolean destroyed;
    private MediaPlayer previewPlayer;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(PAGE);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(16), dp(18), dp(40));
        scroll.addView(root, new ScrollView.LayoutParams(-1, -2));
        setContentView(scroll);
        render();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        downloadCancelled.set(true);
        Future<?> task = workTask;
        if (task != null) task.cancel(true);
        releasePreview();
        executor.shutdownNow();
        super.onDestroy();
    }

    private void render() {
        if (root == null || destroyed) return;
        root.removeAllViews();

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        Button back = smallButton("‹");
        back.setContentDescription("Back");
        back.setOnClickListener(v -> finish());
        top.addView(back, new LinearLayout.LayoutParams(dp(52), dp(52)));
        TextView title = heading("Settings", 28);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, -2, 1f);
        tp.leftMargin = dp(10);
        top.addView(title, tp);
        root.addView(top);

        root.addView(section("Nara Voice • Offline"), marginTop(18));
        String selected = NaraVoiceStore.getSelectedVoiceId(this);
        boolean anyInstalled = !NaraVoiceStore.listInstalledVoiceIds(this).isEmpty();
        if (!anyInstalled) {
            root.addView(body("ပထမဆုံး Nara အသံတစ်ခု download လုပ်ဖို့ လိုပါတယ်။ "
                    + "အသံတစ်ခုကို 173 MB ခန့် ရှိပါတယ် (Wi-Fi နဲ့ download လုပ်တာ အကောင်းဆုံးပါ)။ "
                    + "Download ပြီးသွားရင် internet မလိုဘဲ offline နားထောင်နိုင်ပါတယ်။ "
                    + "Account မလိုပါ။"), marginTop(6));
        } else {
            root.addView(body("Nara အသံတွေ offline အလုပ်လုပ်ပါတယ်။ သုံးချင်တဲ့အသံကို ရွေးပါ။ "
                    + "အသံအသစ် download လုပ်ချင်ရင် internet တစ်ခါ လိုပါတယ် (တစ်ခုကို 173 MB ခန့်)။"),
                    marginTop(6));
        }

        for (NaraVoiceCatalog.Voice voice : NaraVoiceCatalog.all()) {
            root.addView(voiceCard(voice, voice.id.equals(selected)), marginTop(14));
        }

        root.addView(section("Playback"), marginTop(24));
        root.addView(body("Speed၊ Volume၊ Tone နဲ့ Reading Style ကို စာအုပ်ဖွင့်ပြီး "
                + "Player screen ကနေ နားထောင်နေတုန်း ပြောင်းနိုင်ပါတယ်။ "
                + "အသံပြောင်းထားတာကို နောက်တစ်ကြိမ် Play/Resume စတဲ့အချိန်ကစပြီး သုံးပါမယ်။"),
                marginTop(6));

        root.addView(section("About Nara"), marginTop(24));
        root.addView(body("Nara Mini v1 offline Burmese voice (Apache License 2.0). "
                + "Voice packages are downloaded once, verified with SHA-256, and stored "
                + "only on this device. English words inside Burmese text use the device's "
                + "installed offline English voice when available. "
                + "See THIRD_PARTY_NOTICES in the app assets for full attribution."),
                marginTop(6));
    }

    private LinearLayout voiceCard(NaraVoiceCatalog.Voice voice, boolean isSelected) {
        boolean installed = NaraVoiceStore.isInstalled(this, voice.id);
        boolean downloading = voice.id.equals(downloadingVoiceId);
        long partial = installed ? 0L : NaraVoiceDownloader.getPartialDownloadBytes(this, voice);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.WHITE);
        bg.setCornerRadius(dp(18));
        bg.setStroke(dp(isSelected ? 2 : 1),
                isSelected ? NAVY : Color.rgb(220, 228, 243));
        card.setBackground(bg);
        if (Build.VERSION.SDK_INT >= 21) card.setElevation(dp(2));

        TextView name = heading(voice.displayName, 20);
        name.setContentDescription("Nara voice " + voice.displayName);
        card.addView(name);

        String status;
        if (downloading) status = "Downloading…";
        else if (isSelected) status = "✓ Selected • offline ready";
        else if (installed) status = "Downloaded • offline ready";
        else if (partial > 0) status = "Download paused • " + mb(partial) + " of "
                + mb(voice.packageSizeBytes) + " saved — tap Download to resume";
        else status = "Not downloaded • " + mb(voice.packageSizeBytes);
        TextView statusView = body(status);
        statusView.setContentDescription(voice.displayName + ": " + status);
        card.addView(statusView, marginTop(4));

        if (downloading) {
            ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            bar.setMax(100);
            bar.setProgress(0);
            bar.setContentDescription("Downloading " + voice.displayName);
            card.addView(bar, marginTop(10));
            TextView progressText = body("0%");
            card.addView(progressText, marginTop(4));
            downloadingBar = bar;
            downloadingText = progressText;

            Button cancel = secondary("Cancel download");
            cancel.setContentDescription("Cancel downloading " + voice.displayName);
            cancel.setOnClickListener(v -> {
                downloadCancelled.set(true);
                Toast.makeText(this, "Cancelling… saved progress is kept", Toast.LENGTH_SHORT).show();
            });
            card.addView(cancel, marginTop(10));
            return card;
        }

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        if (!installed) {
            Button download = primary(partial > 0 ? "Resume Download" : "Download");
            download.setContentDescription("Download Nara voice " + voice.displayName
                    + ", " + mb(voice.packageSizeBytes));
            download.setEnabled(downloadingVoiceId == null);
            download.setOnClickListener(v -> startDownload(voice));
            actions.addView(download, new LinearLayout.LayoutParams(0, dp(56), 1f));
        } else {
            if (!isSelected) {
                Button use = primary("Use this voice");
                use.setContentDescription("Use Nara voice " + voice.displayName);
                use.setOnClickListener(v -> {
                    try {
                        NaraVoiceStore.selectVoice(this, voice.id);
                        Toast.makeText(this, voice.displayName + " selected", Toast.LENGTH_SHORT).show();
                        render();
                    } catch (RuntimeException e) {
                        showError("Could not select voice", e);
                    }
                });
                actions.addView(use, new LinearLayout.LayoutParams(0, dp(56), 1f));
            }
            Button preview = secondary("▶ Preview");
            preview.setContentDescription("Preview Nara voice " + voice.displayName);
            preview.setOnClickListener(v -> previewVoice(voice));
            LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(0, dp(56), 1f);
            if (actions.getChildCount() > 0) pp.leftMargin = dp(8);
            actions.addView(preview, pp);

            Button delete = secondary("Delete");
            delete.setContentDescription("Delete downloaded Nara voice " + voice.displayName);
            delete.setOnClickListener(v -> confirmDelete(voice));
            LinearLayout.LayoutParams del = new LinearLayout.LayoutParams(0, dp(56), 1f);
            del.leftMargin = dp(8);
            actions.addView(delete, del);
        }
        card.addView(actions, marginTop(12));
        return card;
    }

    private ProgressBar downloadingBar;
    private TextView downloadingText;

    private void startDownload(NaraVoiceCatalog.Voice voice) {
        if (downloadingVoiceId != null) return;
        downloadingVoiceId = voice.id;
        downloadCancelled.set(false);
        render();
        Toast.makeText(this, "Downloading " + voice.displayName + "…", Toast.LENGTH_SHORT).show();
        workTask = executor.submit(() -> {
            try {
                NaraVoiceDownloader.downloadAndInstall(this, voice,
                        downloadCancelled::get,
                        (stage, completed, total) -> runIfActive(() -> {
                            int percent = total <= 0 ? 0
                                    : (int) Math.min(100, completed * 100 / total);
                            if (downloadingBar != null) downloadingBar.setProgress(percent);
                            if (downloadingText != null) {
                                downloadingText.setText(stageLabel(stage) + " • " + percent
                                        + "% • " + mb(completed) + " / " + mb(total));
                            }
                        }));
                if (NaraVoiceStore.getSelectedVoiceId(this) == null) {
                    NaraVoiceStore.selectVoice(this, voice.id);
                }
                runIfActive(() -> {
                    downloadingVoiceId = null;
                    Toast.makeText(this, voice.displayName
                            + " ready • offline သုံးနိုင်ပါပြီ", Toast.LENGTH_LONG).show();
                    render();
                });
            } catch (Throwable e) {
                runIfActive(() -> {
                    downloadingVoiceId = null;
                    render();
                    if (downloadCancelled.get()) {
                        Toast.makeText(this,
                                "Download paused • saved progress ကို နောက်မှ ဆက် download နိုင်ပါတယ်",
                                Toast.LENGTH_LONG).show();
                    } else {
                        showError("Download failed • internet စစ်ပြီး ပြန်ကြိုးစားပါ", e);
                    }
                });
            }
        });
    }

    private void previewVoice(NaraVoiceCatalog.Voice voice) {
        releasePreview();
        Toast.makeText(this, "Preparing " + voice.displayName + " preview…", Toast.LENGTH_SHORT).show();
        workTask = executor.submit(() -> {
            NaraMixedSpeechSynthesizer engine = null;
            try {
                engine = new NaraMixedSpeechSynthesizer(this,
                        new NaraOnnxSynthesizer(this, voice.id));
                float[] samples = engine.synthesize(PREVIEW_TEXT);
                if (samples == null || samples.length == 0) {
                    throw new IllegalStateException("Preview produced no audio.");
                }
                File target = new File(getCacheDir(), "nara-preview-" + voice.id + ".wav");
                WavFile.writeMonoPcm16(target, samples, NaraPcmOutput.SAMPLE_RATE);
                runIfActive(() -> playPreview(target));
            } catch (Throwable e) {
                runIfActive(() -> showError("Preview failed", e));
            } finally {
                if (engine != null) {
                    try { engine.close(); } catch (Throwable ignored) { }
                }
            }
        });
    }

    private void playPreview(File file) {
        if (!isUiActive()) return;
        releasePreview();
        try {
            MediaPlayer p = new MediaPlayer();
            previewPlayer = p;
            p.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build());
            p.setDataSource(file.getAbsolutePath());
            p.setOnCompletionListener(mp -> releasePreview());
            p.prepare();
            p.start();
        } catch (Exception e) {
            releasePreview();
            showError("Could not play preview", e);
        }
    }

    private void confirmDelete(NaraVoiceCatalog.Voice voice) {
        new AlertDialog.Builder(this)
                .setTitle("Delete " + voice.displayName + "?")
                .setMessage("Download ထားတဲ့ Nara အသံ (" + mb(voice.packageSizeBytes)
                        + ") ကို ဒီ device ကနေ ဖျက်ပါမယ်။ နောက်မှ ပြန် download နိုင်ပါတယ်။ "
                        + "စာအုပ်တွေနဲ့ နားထောင်ပြီးသား cache ကို မထိပါ။")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete", (d, w) -> {
                    workTask = executor.submit(() -> {
                        try {
                            NaraVoiceStore.deleteVoice(this, voice.id);
                            runIfActive(() -> {
                                Toast.makeText(this, voice.displayName + " deleted",
                                        Toast.LENGTH_SHORT).show();
                                render();
                            });
                        } catch (Throwable e) {
                            runIfActive(() -> showError("Could not delete voice", e));
                        }
                    });
                })
                .show();
    }

    private static String stageLabel(NaraVoiceDownloader.Stage stage) {
        switch (stage) {
            case VERIFY: return "Verifying";
            case EXTRACT: return "Extracting";
            case INSTALL: return "Installing";
            default: return "Downloading";
        }
    }

    private static String mb(long bytes) {
        return String.format(Locale.US, "%.0f MB", bytes / 1_000_000.0);
    }

    private void releasePreview() {
        MediaPlayer p = previewPlayer;
        previewPlayer = null;
        if (p == null) return;
        try { p.stop(); } catch (Exception ignored) { }
        try { p.reset(); } catch (Exception ignored) { }
        try { p.release(); } catch (Exception ignored) { }
    }

    private boolean isUiActive() {
        return !destroyed && !isFinishing() && !isDestroyed();
    }

    private void runIfActive(Runnable action) {
        if (destroyed) return;
        runOnUiThread(() -> {
            if (isUiActive()) action.run();
        });
    }

    private void showError(String title, Throwable error) {
        if (!isUiActive()) return;
        String message = error == null || error.getMessage() == null
                ? "Unknown error" : error.getMessage();
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("OK", null)
                .show();
    }

    private TextView section(String value) {
        TextView t = heading(value, 19);
        if (Build.VERSION.SDK_INT >= 28) t.setAccessibilityHeading(true);
        return t;
    }

    private TextView heading(String value, float size) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(INK);
        t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }

    private TextView body(String value) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(14);
        t.setTextColor(MUTED);
        t.setLineSpacing(0, 1.15f);
        return t;
    }

    private Button primary(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(16);
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        b.setTextColor(Color.WHITE);
        b.setMinHeight(dp(56));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(NAVY);
        bg.setCornerRadius(dp(16));
        b.setBackground(bg);
        return b;
    }

    private Button secondary(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTextColor(NAVY);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.rgb(235, 241, 252));
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), Color.rgb(198, 211, 236));
        b.setBackground(bg);
        return b;
    }

    private Button smallButton(String label) {
        Button b = secondary(label);
        b.setTextSize(28);
        b.setPadding(0, 0, 0, 0);
        return b;
    }

    private LinearLayout.LayoutParams marginTop(int value) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(value);
        return p;
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
