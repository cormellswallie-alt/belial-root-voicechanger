package com.belial.voicechanger.service;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.belial.voicechanger.config.VoiceConfig;
import com.belial.voicechanger.config.VoiceConfigManager;
import com.belial.voicechanger.nativebridge.NativeVoiceEngine;
import com.belial.voicechanger.ui.MainActivity;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Foreground Audio Studio Service + Low-Latency Ear Monitor + Gaming Floating HUD 2.0.
 * Hosts a dedicated C++17 NativeVoiceEngine for real-time ear-return preview and simultaneously
 * mirrors every Soundboard / BGM / Preset / Mute action to the system-wide root belial_audiod daemon.
 */
public class VoiceChangerService extends Service {

    private static final String CHANNEL_ID = "belial_studio_pro_v6";
    private static final int NOTIF_ID = 6001;

    public static final String ACTION_START = "com.belial.voicechanger.ACTION_START";
    public static final String ACTION_TOGGLE_MONITOR = "com.belial.voicechanger.ACTION_TOGGLE_MONITOR";
    public static final String ACTION_TOGGLE_HUD = "com.belial.voicechanger.ACTION_TOGGLE_HUD";
    public static final String ACTION_SYNC_CONFIG = "com.belial.voicechanger.ACTION_SYNC_CONFIG";
    public static final String ACTION_TRIGGER_SFX = "com.belial.voicechanger.ACTION_TRIGGER_SFX";
    public static final String ACTION_STOP_SFX = "com.belial.voicechanger.ACTION_STOP_SFX";
    public static final String ACTION_LOAD_AI = "com.belial.voicechanger.ACTION_LOAD_AI";
    public static final String ACTION_BGM_TOGGLE = "com.belial.voicechanger.ACTION_BGM_TOGGLE";
    public static final String ACTION_STOP = "com.belial.voicechanger.ACTION_STOP";

    public static final String EXTRA_SFX_ID = "sfx_id";
    public static final String EXTRA_MODEL_PATH = "model_path";
    public static final String EXTRA_ENCODER_PATH = "encoder_path";

    private static volatile VoiceChangerService sInstance;
    private static final AtomicBoolean sMonitorRunning = new AtomicBoolean(false);
    private static final AtomicBoolean sHudVisible = new AtomicBoolean(false);

    private NativeVoiceEngine localEngine;
    private Thread monitorThread;
    private final float[] telemetryBuf = new float[NativeVoiceEngine.TELEMETRY_SIZE];
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private WindowManager windowManager;
    private View hudRoot;
    private WindowManager.LayoutParams hudParams;
    private boolean hudExpanded = false;
    private TextView hudTitleView;
    private Button hudMuteBtn;
    private Button hudMonBtn;

    public static VoiceChangerService getInstance() {
        return sInstance;
    }

    public static boolean isMonitorRunning() {
        return sMonitorRunning.get();
    }

    public static boolean isHudVisible() {
        return sHudVisible.get();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
        createNotificationChannel();
        startForeground(NOTIF_ID, buildNotification("引擎待命 · C++ Studio Pro"));
        localEngine = new NativeVoiceEngine(48000, 1);
        VoiceConfig cfg = VoiceConfigManager.loadConfig(this);
        localEngine.applyConfig(cfg);
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            stopMonitor();
            hideHud();
            stopSelf();
            return START_NOT_STICKY;
        } else if (ACTION_TOGGLE_MONITOR.equals(action)) {
            if (sMonitorRunning.get()) stopMonitor();
            else startMonitor();
        } else if (ACTION_TOGGLE_HUD.equals(action)) {
            if (sHudVisible.get()) hideHud();
            else showHud();
        } else if (ACTION_SYNC_CONFIG.equals(action)) {
            syncConfigNow();
        } else if (ACTION_TRIGGER_SFX.equals(action) && intent != null) {
            int sfxId = intent.getIntExtra(EXTRA_SFX_ID, 0);
            triggerSfxEverywhere(sfxId, 1.0f);
        } else if (ACTION_STOP_SFX.equals(action)) {
            if (localEngine != null) localEngine.stopAllSfx();
            NativeVoiceEngine.sendDaemonStopAllSfx();
        } else if (ACTION_LOAD_AI.equals(action) && intent != null) {
            String mp = intent.getStringExtra(EXTRA_MODEL_PATH);
            String ep = intent.getStringExtra(EXTRA_ENCODER_PATH);
            loadAiEverywhere(mp, ep);
        } else if (ACTION_BGM_TOGGLE.equals(action)) {
            VoiceConfig cfg = VoiceConfigManager.loadConfig(this);
            cfg.bgmPlaying = !cfg.bgmPlaying;
            VoiceConfigManager.saveAndSync(this, cfg);
            if (localEngine != null) {
                localEngine.applyConfig(cfg);
                localEngine.setBgmPlaying(cfg.bgmPlaying, false);
            }
            NativeVoiceEngine.sendDaemonBgmControl(cfg.bgmPlaying, false);
        }
        return START_STICKY;
    }

    public void syncConfigNow() {
        VoiceConfig cfg = VoiceConfigManager.loadConfig(this);
        if (localEngine != null) localEngine.applyConfig(cfg);
        updateHudStatus(cfg);
    }

    public void triggerSfxEverywhere(int sfxId, float gain) {
        if (localEngine != null) localEngine.triggerSfx(sfxId, gain);
        new Thread(() -> NativeVoiceEngine.sendDaemonSfx(sfxId, gain), "BelialSfxPush").start();
    }

    public boolean loadCustomSfxEverywhere(int slotId, float[] pcm, int sampleRate) {
        boolean localOk = localEngine != null && localEngine.loadCustomSfx(slotId, pcm, sampleRate);
        new Thread(() -> NativeVoiceEngine.uploadDaemonCustomSfx(slotId, pcm, sampleRate), "BelialSfxUpload").start();
        return localOk;
    }

    public boolean loadBgmEverywhere(short[] pcm16, int sampleRate) {
        boolean localOk = localEngine != null && localEngine.loadBgmPcm16(pcm16, sampleRate);
        new Thread(() -> NativeVoiceEngine.uploadDaemonBgm(pcm16, sampleRate), "BelialBgmUpload").start();
        return localOk;
    }

    public String loadAiEverywhere(String modelPath, String encoderPath) {
        String res = localEngine != null ? localEngine.loadAiModel(modelPath, encoderPath, false) : "ERR:No engine";
        new Thread(() -> NativeVoiceEngine.sendDaemonLoadAiModel(modelPath, encoderPath, false), "BelialAiPush").start();
        return res;
    }

    public boolean pollTelemetry(float[] out44) {
        if (sMonitorRunning.get() && localEngine != null && localEngine.isValid()) {
            localEngine.getTelemetry(out44);
            return false; // local monitor source
        }
        if (NativeVoiceEngine.fetchDaemonTelemetry(out44)) {
            return true; // live system daemon source!
        }
        return false;
    }

    public void startMonitor() {
        if (sMonitorRunning.get()) return;
        VoiceConfig cfg = VoiceConfigManager.loadConfig(this);
        if (cfg.funFxType == VoiceConfig.FX_DUIXIAN_PRO) {
            Toast.makeText(this, "⚠️ 暴走对线 2.0 能量极强，建议佩戴耳机并调低返听音量！", Toast.LENGTH_SHORT).show();
        }
        sMonitorRunning.set(true);
        updateNotification("🎧 实时耳返监听中 · 48kHz 低延迟");
        updateHudStatus(cfg);

        monitorThread = new Thread(() -> {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO);
            final int sr = 48000;
            int minIn = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int minOut = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int bufBytes = Math.max(Math.max(minIn, minOut), 1920);

            AudioRecord rec = null;
            AudioTrack track = null;
            try {
                rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, sr,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufBytes * 2);
                track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build())
                    .setAudioFormat(new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sr)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build())
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(bufBytes)
                    .build();

                if (localEngine != null) {
                    localEngine.setFormat(sr, 1);
                    localEngine.reset();
                    localEngine.applyConfig(VoiceConfigManager.loadConfig(this));
                }

                rec.startRecording();
                track.play();
                short[] chunk = new short[480]; // 10ms chunks @ 48kHz

                while (sMonitorRunning.get()) {
                    int n = rec.read(chunk, 0, chunk.length);
                    if (n > 0) {
                        if (localEngine != null && localEngine.isValid()) {
                            localEngine.processShorts(chunk, 0, n);
                        }
                        track.write(chunk, 0, n);
                    }
                }
            } catch (Throwable t) {
                mainHandler.post(() -> Toast.makeText(this, "耳返启动失败（请检查麦克风权限）: " + t.getMessage(),
                    Toast.LENGTH_SHORT).show());
            } finally {
                sMonitorRunning.set(false);
                if (rec != null) {
                    try { rec.stop(); } catch (Throwable ignored) {}
                    try { rec.release(); } catch (Throwable ignored) {}
                }
                if (track != null) {
                    try { track.stop(); } catch (Throwable ignored) {}
                    try { track.release(); } catch (Throwable ignored) {}
                }
                mainHandler.post(() -> {
                    updateNotification("引擎待命 · C++ Studio Pro");
                    updateHudStatus(VoiceConfigManager.loadConfig(this));
                });
            }
        }, "BelialEarMonitor");
        monitorThread.start();
    }

    public void stopMonitor() {
        sMonitorRunning.set(false);
    }

    // --- Gaming Floating HUD 2.0 ---

    public void showHud() {
        if (sHudVisible.get() || windowManager == null) return;
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "请先授予「悬浮窗」权限以开启游戏悬浮 HUD", Toast.LENGTH_SHORT).show();
            return;
        }
        hudExpanded = false;
        rebuildHudView();
        sHudVisible.set(true);
    }

    public void hideHud() {
        if (hudRoot != null && windowManager != null) {
            try { windowManager.removeView(hudRoot); } catch (Throwable ignored) {}
            hudRoot = null;
        }
        sHudVisible.set(false);
    }

    private void rebuildHudView() {
        if (hudRoot != null && windowManager != null) {
            try { windowManager.removeView(hudRoot); } catch (Throwable ignored) {}
        }

        VoiceConfig cfg = VoiceConfigManager.loadConfig(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xE80D1322);
        bg.setCornerRadius(28f);
        bg.setStroke(3, cfg.micMuted ? 0xFFFF2E63 : 0xFF00E5FF);
        root.setBackground(bg);
        root.setPadding(20, 14, 20, 14);

        // Header capsule (always draggable + tap to expand/collapse)
        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        hudTitleView = new TextView(this);
        hudTitleView.setTextColor(0xFFE2E8F0);
        hudTitleView.setTextSize(12.5f);
        hudTitleView.setText(formatHudBadge(cfg));
        topRow.addView(hudTitleView);

        TextView toggleArrow = new TextView(this);
        toggleArrow.setText(hudExpanded ? "  ▲" : "  ▼");
        toggleArrow.setTextColor(0xFF00E5FF);
        toggleArrow.setTextSize(12f);
        topRow.addView(toggleArrow);
        root.addView(topRow);

        if (hudExpanded) {
            // Row 1: Quick Voice Presets
            LinearLayout presetRow = new LinearLayout(this);
            presetRow.setOrientation(LinearLayout.HORIZONTAL);
            presetRow.setPadding(0, 10, 0, 6);
            List<VoiceConfig.PresetEntry> presets = VoiceConfig.getBuiltinPresets();
            int[] quickIdx = {0, 1, 2, 4}; // Duixian2.0, Yujie, Loli, AutoTune
            String[] labels = {"🔥对线", "👩御姐", "🎀萝莉", "🎵电音"};
            for (int i = 0; i < quickIdx.length; i++) {
                final VoiceConfig.PresetEntry pe = presets.get(quickIdx[i]);
                Button b = makeHudChip(labels[i], pe.accentColor);
                b.setOnClickListener(v -> {
                    VoiceConfig nc = pe.config.copy();
                    VoiceConfigManager.saveAndSync(this, nc);
                    syncConfigNow();
                    Toast.makeText(this, "已切换: " + pe.title, Toast.LENGTH_SHORT).show();
                });
                presetRow.addView(b);
            }
            root.addView(presetRow);

            // Row 2: Instant Soundboard Meme SFX
            LinearLayout sfxRow = new LinearLayout(this);
            sfxRow.setOrientation(LinearLayout.HORIZONTAL);
            sfxRow.setPadding(0, 4, 0, 8);
            int[] sfxIds = {0, 2, 1, 5}; // Airhorn, Censor, Siren, Zap
            String[] sfxLabels = {"📯喇叭", "🤬哔—", "🚨警报", "⚡电击"};
            for (int i = 0; i < sfxIds.length; i++) {
                final int id = sfxIds[i];
                Button b = makeHudChip(sfxLabels[i], 0xFF334155);
                b.setOnClickListener(v -> triggerSfxEverywhere(id, 1.0f));
                sfxRow.addView(b);
            }
            root.addView(sfxRow);

            // Row 3: Mute / Ear Monitor / Close HUD
            LinearLayout ctrlRow = new LinearLayout(this);
            ctrlRow.setOrientation(LinearLayout.HORIZONTAL);
            hudMuteBtn = makeHudChip(cfg.micMuted ? "🔇已闭麦" : "🎙️开麦", cfg.micMuted ? 0xFFFF2E63 : 0xFF00E676);
            hudMuteBtn.setOnClickListener(v -> {
                VoiceConfig cur = VoiceConfigManager.loadConfig(this);
                cur.micMuted = !cur.micMuted;
                VoiceConfigManager.saveAndSync(this, cur);
                syncConfigNow();
                rebuildHudView();
            });
            ctrlRow.addView(hudMuteBtn);

            hudMonBtn = makeHudChip(sMonitorRunning.get() ? "🎧关返听" : "🎧开返听", 0xFF0284C7);
            hudMonBtn.setOnClickListener(v -> {
                if (sMonitorRunning.get()) stopMonitor();
                else startMonitor();
                mainHandler.postDelayed(this::rebuildHudView, 150);
            });
            ctrlRow.addView(hudMonBtn);

            Button closeBtn = makeHudChip("✕隐藏", 0xFF475569);
            closeBtn.setOnClickListener(v -> hideHud());
            ctrlRow.addView(closeBtn);
            root.addView(ctrlRow);
        }

        if (hudParams == null) {
            int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
            hudParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
            hudParams.gravity = Gravity.TOP | Gravity.START;
            hudParams.x = 24;
            hudParams.y = 240;
        }

        topRow.setOnTouchListener(new View.OnTouchListener() {
            int initX, initY;
            float downX, downY;
            boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        initX = hudParams.x;
                        initY = hudParams.y;
                        downX = e.getRawX();
                        downY = e.getRawY();
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - downX;
                        float dy = e.getRawY() - downY;
                        if (Math.abs(dx) > 10 || Math.abs(dy) > 10) moved = true;
                        hudParams.x = initX + Math.round(dx);
                        hudParams.y = initY + Math.round(dy);
                        if (hudRoot != null) windowManager.updateViewLayout(hudRoot, hudParams);
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (!moved) {
                            hudExpanded = !hudExpanded;
                            rebuildHudView();
                        }
                        return true;
                }
                return false;
            }
        });

        hudRoot = root;
        windowManager.addView(hudRoot, hudParams);
    }

    private Button makeHudChip(String label, int tintColor) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(0xFFFFFFFF);
        b.setTextSize(11f);
        b.setAllCaps(false);
        b.setMinHeight(0);
        b.setMinWidth(0);
        b.setMinimumHeight(0);
        b.setMinimumWidth(0);
        b.setPadding(16, 10, 16, 10);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor((tintColor & 0x00FFFFFF) | 0xCC000000);
        gd.setCornerRadius(16f);
        b.setBackground(gd);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 10, 0);
        b.setLayoutParams(lp);
        return b;
    }

    private String formatHudBadge(VoiceConfig cfg) {
        if (cfg.micMuted) return "🔇 闭麦中";
        String name = cfg.presetName != null && cfg.presetName.length() > 10
            ? cfg.presetName.substring(0, 10) : cfg.presetName;
        return "🎙️ " + name;
    }

    private void updateHudStatus(VoiceConfig cfg) {
        mainHandler.post(() -> {
            if (hudTitleView != null && cfg != null) {
                hudTitleView.setText(formatHudBadge(cfg));
            }
        });
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, "贝利亚声卡 Pro 音频引擎", NotificationManager.IMPORTANCE_LOW);
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification(String text) {
        Intent i = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
            ? new Notification.Builder(this, CHANNEL_ID)
            : new Notification.Builder(this);
        return b.setContentTitle("贝利亚声卡 Pro v6.0")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pi)
            .setOngoing(true)
            .build();
    }

    private void updateNotification(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(NOTIF_ID, buildNotification(text));
    }

    @Override
    public void onDestroy() {
        stopMonitor();
        hideHud();
        if (localEngine != null) {
            localEngine.release();
            localEngine = null;
        }
        sInstance = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
