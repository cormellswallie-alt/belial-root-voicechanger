package com.belial.voicechanger.service;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.AutomaticGainControl;
import android.media.audiofx.NoiseSuppressor;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.belial.voicechanger.config.VoiceConfigManager;
import com.belial.voicechanger.dsp.VoiceDspEngine;
import com.belial.voicechanger.root.RootShellManager;
import com.belial.voicechanger.ui.MainActivity;

/**
 * Foreground Root Voice Changer Service v3.0:
 * 1. Manages the Global Floating Ball (全局悬浮球) with Clean Mode / Earrape Mode quick switch
 * 2. Runs Hardware-Denoised (NS + AEC) Real-time Microphone Ear-Return Monitor (实时麦克风变声耳返测试)
 * 3. Synchronizes Root HAL & Xposed Global Voice Config
 */
public class VoiceChangerService extends Service {

    public static final String ACTION_START_SERVICE = "com.belial.voicechanger.START_SERVICE";
    public static final String ACTION_TOGGLE_FLOATING = "com.belial.voicechanger.TOGGLE_FLOATING";
    public static final String ACTION_TOGGLE_LOOPBACK = "com.belial.voicechanger.TOGGLE_LOOPBACK";
    public static final String ACTION_UPDATE_CONFIG = "com.belial.voicechanger.UPDATE_CONFIG";
    public static final String ACTION_STOP_SERVICE = "com.belial.voicechanger.STOP_SERVICE";

    private static final String CHANNEL_ID = "belial_voice_channel";
    private static final int NOTIF_ID = 1001;

    private static volatile boolean isFloatingShowing = false;
    private static volatile boolean isLoopbackRunning = false;
    private static volatile float currentMicLevelDb = 0f;

    private WindowManager windowManager;
    private View floatingRootView;
    private TextView floatingBadgeText;
    private TextView floatingStyleToggleBtn;
    private LinearLayout floatingExpandedPanel;
    private boolean isPanelExpanded = false;

    private Thread loopbackThread;
    private final VoiceDspEngine loopbackEngine = new VoiceDspEngine();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public static boolean isFloatingShowing() {
        return isFloatingShowing;
    }

    public static boolean isLoopbackRunning() {
        return isLoopbackRunning;
    }

    public static float getCurrentMicLevel() {
        return currentMicLevelDb;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        windowManager = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        startForegroundWithNotification();
        refreshEngineFromConfig();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.getAction() != null) {
            String action = intent.getAction();
            switch (action) {
                case ACTION_TOGGLE_FLOATING:
                    if (isFloatingShowing) {
                        removeFloatingBall();
                    } else {
                        showFloatingBall();
                    }
                    break;
                case ACTION_TOGGLE_LOOPBACK:
                    if (isLoopbackRunning) {
                        stopLoopbackMonitor();
                    } else {
                        startLoopbackMonitor();
                    }
                    break;
                case ACTION_UPDATE_CONFIG:
                    refreshEngineFromConfig();
                    updateFloatingBallUI();
                    updateNotification();
                    break;
                case ACTION_STOP_SERVICE:
                    stopLoopbackMonitor();
                    removeFloatingBall();
                    stopForeground(true);
                    stopSelf();
                    return START_NOT_STICKY;
                default:
                    refreshEngineFromConfig();
                    break;
            }
        }
        return START_STICKY;
    }

    private void refreshEngineFromConfig() {
        VoiceConfigManager.ConfigSnapshot cfg = VoiceConfigManager.loadFromPrefs(this);
        loopbackEngine.setMode(cfg.enabled ? cfg.mode : VoiceDspEngine.MODE_ORIGINAL);
        loopbackEngine.setStyle(cfg.style);
        loopbackEngine.setEffectStrength(cfg.strength);
    }

    private void startForegroundWithNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm != null) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "贝利亚 Root 变声服务",
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription("保持后台变声引擎与悬浮窗运行");
            nm.createNotificationChannel(channel);
        }
        startForeground(NOTIF_ID, buildNotification());
    }

    private void updateNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIF_ID, buildNotification());
        }
    }

    private Notification buildNotification() {
        VoiceConfigManager.ConfigSnapshot cfg = VoiceConfigManager.loadFromPrefs(this);
        String styleTag = (cfg.style == VoiceDspEngine.STYLE_EARRAPE) ? "[炸麦模式]" : "[清爽模式]";
        String modeTitle = cfg.enabled ? (styleTag + " " + VoiceDspEngine.getModeName(cfg.mode)) : "原声 (变声已暂停)";
        String subText = isLoopbackRunning ? "实时麦克风耳返监听中 (硬件降噪已开启)..." : "全局 Root & Xposed 变声守护中";

        Intent openIntent = new Intent(this, MainActivity.class);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            piFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pi = PendingIntent.getActivity(this, 0, openIntent, piFlags);

        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder = new Notification.Builder(this, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(this);
        }

        builder.setContentTitle("贝利亚变声器 · " + modeTitle)
                .setContentText(subText)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentIntent(pi)
                .setOngoing(true);

        return builder.build();
    }

    // ===================== GLOBAL FLOATING BALL (全局悬浮球) =====================

    private void showFloatingBall() {
        if (isFloatingShowing) return;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            RootShellManager.execSu("appops set " + getPackageName() + " SYSTEM_ALERT_WINDOW allow");
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "请授予悬浮窗权限 (已尝试通过 Root 自动开启)", Toast.LENGTH_LONG).show();
                try {
                    Intent permIntent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION);
                    permIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(permIntent);
                } catch (Throwable ignored) {
                }
                return;
            }
        }

        try {
            int layoutType;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                layoutType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
            } else {
                layoutType = WindowManager.LayoutParams.TYPE_PHONE;
            }

            final WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    layoutType,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
            );
            params.gravity = Gravity.TOP | Gravity.START;
            params.x = dp(16);
            params.y = dp(180);

            LinearLayout container = new LinearLayout(this);
            container.setOrientation(LinearLayout.VERTICAL);

            floatingBadgeText = new TextView(this);
            floatingBadgeText.setTextColor(Color.WHITE);
            floatingBadgeText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            floatingBadgeText.setTypeface(Typeface.DEFAULT_BOLD);
            floatingBadgeText.setPadding(dp(14), dp(9), dp(14), dp(9));
            floatingBadgeText.setGravity(Gravity.CENTER);

            GradientDrawable badgeBg = new GradientDrawable();
            badgeBg.setColor(Color.parseColor("#E61A0926"));
            badgeBg.setCornerRadius(dp(24));
            badgeBg.setStroke(dp(2), Color.parseColor("#00E5FF"));
            floatingBadgeText.setBackground(badgeBg);

            floatingExpandedPanel = new LinearLayout(this);
            floatingExpandedPanel.setOrientation(LinearLayout.VERTICAL);
            floatingExpandedPanel.setPadding(dp(10), dp(10), dp(10), dp(10));
            floatingExpandedPanel.setVisibility(View.GONE);

            GradientDrawable panelBg = new GradientDrawable();
            panelBg.setColor(Color.parseColor("#F212121A"));
            panelBg.setCornerRadius(dp(16));
            panelBg.setStroke(dp(1), Color.parseColor("#7C4DFF"));
            floatingExpandedPanel.setBackground(panelBg);

            LinearLayout.LayoutParams panelLp = new LinearLayout.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT
            );
            panelLp.topMargin = dp(6);

            floatingStyleToggleBtn = new TextView(this);
            floatingStyleToggleBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            floatingStyleToggleBtn.setTypeface(Typeface.DEFAULT_BOLD);
            floatingStyleToggleBtn.setPadding(dp(12), dp(8), dp(12), dp(8));
            floatingStyleToggleBtn.setOnClickListener(v -> {
                VoiceConfigManager.ConfigSnapshot cfg = VoiceConfigManager.loadFromPrefs(VoiceChangerService.this);
                int nextStyle = (cfg.style == VoiceDspEngine.STYLE_CLEAN)
                        ? VoiceDspEngine.STYLE_EARRAPE
                        : VoiceDspEngine.STYLE_CLEAN;
                VoiceConfigManager.saveConfig(VoiceChangerService.this, cfg.enabled, cfg.mode, nextStyle, cfg.strength, cfg.rootHalHook);
                refreshEngineFromConfig();
                updateFloatingBallUI();
                updateNotification();
                Toast.makeText(VoiceChangerService.this, "已切换音质: " + VoiceDspEngine.getStyleName(nextStyle), Toast.LENGTH_SHORT).show();
            });

            floatingExpandedPanel.addView(floatingStyleToggleBtn);
            floatingExpandedPanel.addView(createQuickModeItem("😈 贝利亚音 (暗黑魔神)", VoiceDspEngine.MODE_BELIAL, "#FF1744"));
            floatingExpandedPanel.addView(createQuickModeItem("💋 御姐音 (磁性女神)", VoiceDspEngine.MODE_YUJIE, "#E040FB"));
            floatingExpandedPanel.addView(createQuickModeItem("🍌 小黄人/搞怪娃娃", VoiceDspEngine.MODE_MINION, "#FFD740"));
            floatingExpandedPanel.addView(createQuickModeItem("🔇 原声 (关闭变声)", VoiceDspEngine.MODE_ORIGINAL, "#90A4AE"));

            container.addView(floatingBadgeText);
            container.addView(floatingExpandedPanel, panelLp);

            floatingBadgeText.setOnTouchListener(new View.OnTouchListener() {
                private int initialX, initialY;
                private float touchX, touchY;
                private boolean isDragging = false;

                @Override
                public boolean onTouch(View v, MotionEvent event) {
                    switch (event.getAction()) {
                        case MotionEvent.ACTION_DOWN:
                            initialX = params.x;
                            initialY = params.y;
                            touchX = event.getRawX();
                            touchY = event.getRawY();
                            isDragging = false;
                            return true;
                        case MotionEvent.ACTION_MOVE:
                            int dx = (int) (event.getRawX() - touchX);
                            int dy = (int) (event.getRawY() - touchY);
                            if (Math.abs(dx) > 10 || Math.abs(dy) > 10) {
                                isDragging = true;
                                params.x = initialX + dx;
                                params.y = initialY + dy;
                                if (floatingRootView != null) {
                                    windowManager.updateViewLayout(floatingRootView, params);
                                }
                            }
                            return true;
                        case MotionEvent.ACTION_UP:
                            if (!isDragging) {
                                isPanelExpanded = !isPanelExpanded;
                                floatingExpandedPanel.setVisibility(isPanelExpanded ? View.VISIBLE : View.GONE);
                            }
                            return true;
                    }
                    return false;
                }
            });

            floatingRootView = container;
            updateFloatingBallUI();
            windowManager.addView(floatingRootView, params);
            isFloatingShowing = true;
        } catch (Throwable t) {
            Toast.makeText(this, "悬浮球启动失败: " + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private View createQuickModeItem(String title, final int targetMode, String hexColor) {
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextColor(Color.parseColor(hexColor));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(12), dp(8), dp(12), dp(8));
        tv.setOnClickListener(v -> {
            VoiceConfigManager.ConfigSnapshot cfg = VoiceConfigManager.loadFromPrefs(VoiceChangerService.this);
            boolean enabled = (targetMode != VoiceDspEngine.MODE_ORIGINAL);
            int newMode = enabled ? targetMode : cfg.mode;
            VoiceConfigManager.saveConfig(VoiceChangerService.this, enabled, newMode, cfg.style, cfg.strength, cfg.rootHalHook);
            RootShellManager.setupRootAudioHalEnvironment(enabled && cfg.rootHalHook, newMode);
            refreshEngineFromConfig();
            isPanelExpanded = false;
            if (floatingExpandedPanel != null) {
                floatingExpandedPanel.setVisibility(View.GONE);
            }
            updateFloatingBallUI();
            updateNotification();
            Toast.makeText(VoiceChangerService.this, "已切换: " + VoiceDspEngine.getModeName(targetMode), Toast.LENGTH_SHORT).show();
        });
        return tv;
    }

    private void updateFloatingBallUI() {
        if (floatingBadgeText == null) return;
        VoiceConfigManager.ConfigSnapshot cfg = VoiceConfigManager.loadFromPrefs(this);
        String stylePrefix = (cfg.style == VoiceDspEngine.STYLE_EARRAPE) ? "💥" : "✨";
        String badge;
        String strokeColor;
        if (!cfg.enabled) {
            badge = "🎙️ 原声";
            strokeColor = "#78909C";
        } else if (cfg.mode == VoiceDspEngine.MODE_BELIAL) {
            badge = stylePrefix + " 贝利亚音";
            strokeColor = (cfg.style == VoiceDspEngine.STYLE_EARRAPE) ? "#FF1744" : "#00E5FF";
        } else if (cfg.mode == VoiceDspEngine.MODE_YUJIE) {
            badge = stylePrefix + " 御姐音";
            strokeColor = "#E040FB";
        } else {
            badge = stylePrefix + " 小黄人音";
            strokeColor = "#FFD740";
        }
        floatingBadgeText.setText(badge);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#E61A0926"));
        bg.setCornerRadius(dp(24));
        bg.setStroke(dp(2), Color.parseColor(strokeColor));
        floatingBadgeText.setBackground(bg);

        if (floatingStyleToggleBtn != null) {
            if (cfg.style == VoiceDspEngine.STYLE_CLEAN) {
                floatingStyleToggleBtn.setText("✨ 当前: 清爽纯净 (点此切炸麦)");
                floatingStyleToggleBtn.setTextColor(Color.parseColor("#00E5FF"));
            } else {
                floatingStyleToggleBtn.setText("💥 当前: 炸麦狂暴版 (点此切清爽)");
                floatingStyleToggleBtn.setTextColor(Color.parseColor("#FF5252"));
            }
        }
    }

    private void removeFloatingBall() {
        if (floatingRootView != null && windowManager != null) {
            try {
                windowManager.removeView(floatingRootView);
            } catch (Throwable ignored) {
            }
            floatingRootView = null;
        }
        isFloatingShowing = false;
    }

    // ===================== REAL-TIME MIC EAR-RETURN MONITOR (硬件降噪 + 防啸叫实时变声耳返) =====================

    private void startLoopbackMonitor() {
        if (isLoopbackRunning) return;
        isLoopbackRunning = true;
        updateNotification();

        loopbackThread = new Thread(() -> {
            final int sampleRate = 44100;
            loopbackEngine.setSampleRate(sampleRate);
            loopbackEngine.setChannelCount(1);

            int minRecBuf = AudioRecord.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
            );
            int minPlayBuf = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
            );
            int bufSize = Math.max(minRecBuf, minPlayBuf);
            if (bufSize <= 0) bufSize = 4096;

            AudioRecord recorder = null;
            AudioTrack player = null;
            NoiseSuppressor ns = null;
            AcousticEchoCanceler aec = null;
            AutomaticGainControl agc = null;

            try {
                // Use VOICE_COMMUNICATION so Android's hardware DSP activates built-in Echo Cancellation & Noise Suppression!
                recorder = new AudioRecord(
                        MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                        sampleRate,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        bufSize * 2
                );

                if (recorder.getState() != AudioRecord.STATE_INITIALIZED) {
                    // Fallback to MIC if VOICE_COMMUNICATION is busy
                    recorder.release();
                    recorder = new AudioRecord(
                            MediaRecorder.AudioSource.MIC,
                            sampleRate,
                            AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT,
                            bufSize * 2
                    );
                }

                if (recorder.getState() != AudioRecord.STATE_INITIALIZED) {
                    showToastOnMain("麦克风初始化失败，请确认录音权限");
                    isLoopbackRunning = false;
                    return;
                }

                // Explicitly enable hardware NoiseSuppressor & AcousticEchoCanceler on the audio session
                int sessionId = recorder.getAudioSessionId();
                try {
                    if (NoiseSuppressor.isAvailable()) {
                        ns = NoiseSuppressor.create(sessionId);
                        if (ns != null) ns.setEnabled(true);
                    }
                    if (AcousticEchoCanceler.isAvailable()) {
                        aec = AcousticEchoCanceler.create(sessionId);
                        if (aec != null) aec.setEnabled(true);
                    }
                    // Turn OFF aggressive hardware AGC if it pumps background hiss
                    if (AutomaticGainControl.isAvailable()) {
                        agc = AutomaticGainControl.create(sessionId);
                        if (agc != null) agc.setEnabled(false);
                    }
                } catch (Throwable ignored) {
                }

                player = new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build())
                        .setAudioFormat(new AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(sampleRate)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                .build())
                        .setBufferSizeInBytes(bufSize * 2)
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build();

                recorder.startRecording();
                player.play();
                showToastOnMain("已开启硬件降噪 + WSOLA 纯净变声耳返");

                short[] pcmBuf = new short[1024];
                while (isLoopbackRunning) {
                    int read = recorder.read(pcmBuf, 0, pcmBuf.length);
                    if (read > 0) {
                        double sumSq = 0;
                        for (int i = 0; i < read; i++) {
                            double norm = pcmBuf[i] / 32768.0;
                            sumSq += norm * norm;
                        }
                        double rms = Math.sqrt(sumSq / read);
                        currentMicLevelDb = (float) Math.min(100.0, Math.max(0.0, (rms * 350.0)));

                        loopbackEngine.processShorts(pcmBuf, 0, read);
                        player.write(pcmBuf, 0, read);
                    }
                }
            } catch (Throwable t) {
                showToastOnMain("耳返运行异常: " + t.getMessage());
            } finally {
                currentMicLevelDb = 0f;
                try { if (ns != null) ns.release(); } catch (Throwable ignored) {}
                try { if (aec != null) aec.release(); } catch (Throwable ignored) {}
                try { if (agc != null) agc.release(); } catch (Throwable ignored) {}
                if (recorder != null) {
                    try {
                        recorder.stop();
                        recorder.release();
                    } catch (Throwable ignored) {
                    }
                }
                if (player != null) {
                    try {
                        player.stop();
                        player.release();
                    } catch (Throwable ignored) {
                    }
                }
                isLoopbackRunning = false;
                mainHandler.post(this::updateNotification);
            }
        }, "BelialMicLoopbackThread");
        loopbackThread.setPriority(Thread.MAX_PRIORITY);
        loopbackThread.start();
    }

    private void stopLoopbackMonitor() {
        isLoopbackRunning = false;
        if (loopbackThread != null) {
            try {
                loopbackThread.join(400);
            } catch (InterruptedException ignored) {
            }
            loopbackThread = null;
        }
        currentMicLevelDb = 0f;
        updateNotification();
    }

    private void showToastOnMain(final String msg) {
        mainHandler.post(() -> Toast.makeText(VoiceChangerService.this, msg, Toast.LENGTH_SHORT).show());
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                value,
                getResources().getDisplayMetrics()
        );
    }

    @Override
    public void onDestroy() {
        stopLoopbackMonitor();
        removeFloatingBall();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
