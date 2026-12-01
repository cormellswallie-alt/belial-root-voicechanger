package com.belial.voicechanger.ui;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.belial.voicechanger.config.VoiceConfigManager;
import com.belial.voicechanger.dsp.VoiceDspEngine;
import com.belial.voicechanger.root.RootShellManager;
import com.belial.voicechanger.service.VoiceChangerService;

/**
 * Main Control Dashboard for Belial Root Voice Changer v5.0.
 * Triple Audio Engine Modes:
 *  - ✨ 清爽高保真模式 (STYLE_CLEAN): 归一化互相关 WSOLA + Silk 防爆音限幅
 *  - 📢 暴走对线模式   (STYLE_DUIXIAN): 超高响度动态压榨 + 电麦破音噪点 + 2.35kHz 人声清晰穿透
 *  - 💥 炸麦狂暴模式   (STYLE_EARRAPE): 八度方波 + 38Hz 环调 + 电子管过载混响
 */
public class MainActivity extends Activity {

    private TextView tvRootBadge;
    private TextView tvActivePresetTitle;
    private TextView tvSyncStatus;
    private Switch switchGlobalEnable;
    private Switch switchRootPropSync;
    private SeekBar seekStrength;
    private TextView tvStrengthValue;
    private ProgressBar micLevelBar;
    private Button btnFloatingBall;
    private Button btnLoopbackTest;

    // Triple Engine Mode Selector Tabs (清爽 / 对线 / 炸麦)
    private LinearLayout tabCleanMode;
    private LinearLayout tabDuixianMode;
    private LinearLayout tabEarrapeMode;
    private TextView tvModeHintDesc;

    private LinearLayout cardBelial;
    private LinearLayout cardYujie;
    private LinearLayout cardMinion;
    private LinearLayout cardDuixian;

    private boolean isGlobalEnabled = true;
    private boolean isRootPropSyncEnabled = true;
    private int currentMode = VoiceDspEngine.MODE_BELIAL;
    private int currentStyle = VoiceDspEngine.STYLE_CLEAN;
    private float currentStrength = 1.0f;
    private boolean isUpdatingUi = false;

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Runnable meterUpdater = new Runnable() {
        @Override
        public void run() {
            if (micLevelBar != null) {
                int level = (int) VoiceChangerService.getCurrentMicLevel();
                micLevelBar.setProgress(level);
            }
            updateActionButtonsText();
            uiHandler.postDelayed(this, 90);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            Window window = getWindow();
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            window.setStatusBarColor(Color.parseColor("#0B0711"));
            window.setNavigationBarColor(Color.parseColor("#0B0711"));
        }

        VoiceConfigManager.ConfigSnapshot snap = VoiceConfigManager.loadFromPrefs(this);
        isGlobalEnabled = snap.enabled;
        currentMode = snap.mode;
        currentStyle = snap.style;
        currentStrength = snap.strength;
        isRootPropSyncEnabled = snap.rootPropSync;

        setContentView(buildDashboardView());
        refreshPresetCardsUI();
        refreshStyleTabsUI();

        startVoiceService(VoiceChangerService.ACTION_START_SERVICE);

        requestPermissionsIfNeeded();
        probeEnvironmentStatus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Reload config in case user switched preset/style from Floating Ball
        VoiceConfigManager.ConfigSnapshot snap = VoiceConfigManager.loadFromPrefs(this);
        isUpdatingUi = true;
        try {
            isGlobalEnabled = snap.enabled;
            currentMode = snap.mode;
            currentStyle = snap.style;
            currentStrength = snap.strength;
            isRootPropSyncEnabled = snap.rootPropSync;
            if (switchGlobalEnable != null) switchGlobalEnable.setChecked(isGlobalEnabled);
            if (switchRootPropSync != null) switchRootPropSync.setChecked(isRootPropSyncEnabled);
            if (seekStrength != null) {
                seekStrength.setProgress(Math.max(0, Math.min(130, Math.round((currentStrength - 0.40f) * 100))));
            }
            if (tvStrengthValue != null) {
                tvStrengthValue.setText(Math.round(currentStrength * 100) + "%");
            }
        } finally {
            isUpdatingUi = false;
        }
        refreshPresetCardsUI();
        refreshStyleTabsUI();
        uiHandler.post(meterUpdater);
    }

    @Override
    protected void onPause() {
        super.onPause();
        uiHandler.removeCallbacks(meterUpdater);
    }

    private void requestPermissionsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{
                        Manifest.permission.RECORD_AUDIO,
                        "android.permission.POST_NOTIFICATIONS"
                }, 101);
            }
        }
    }

    private void probeEnvironmentStatus() {
        new Thread(() -> {
            boolean granted = RootShellManager.checkRootAccess();
            if (granted) {
                RootShellManager.grantSelfPermissionsViaRoot(getPackageName());
            }
            VoiceConfigManager.saveConfig(
                    MainActivity.this,
                    isGlobalEnabled,
                    currentMode,
                    currentStyle,
                    currentStrength,
                    isRootPropSyncEnabled
            );
            final String rootDiag = granted
                    ? RootShellManager.probeRootAudioEnvironment()
                    : "未检测到 SU 授权 (请在 Magisk / KernelSU / APatch 中授予 Root)";
            final boolean xspActive = VoiceConfigManager.isXSharedPrefsActive();
            final String xspNote = xspActive
                    ? "LSPosed XSharedPreferences: 已激活 (Android 11+ SELinux 直通)"
                    : "LSPosed XSharedPreferences: 未激活 (使用 Root 属性/文件通道)";

            uiHandler.post(() -> {
                if (granted) {
                    tvRootBadge.setText(xspActive
                            ? "⚡ ROOT + LSPosed 共享配置双通道就绪"
                            : "⚡ ROOT (SU) 已授权 · 跨进程同步就绪");
                    tvRootBadge.setTextColor(Color.parseColor("#00E676"));
                    GradientDrawable bg = new GradientDrawable();
                    bg.setColor(Color.parseColor("#1A00E676"));
                    bg.setCornerRadius(dp(20));
                    bg.setStroke(dp(1), Color.parseColor("#00E676"));
                    tvRootBadge.setBackground(bg);
                } else if (xspActive) {
                    tvRootBadge.setText("✅ LSPosed 共享配置已激活 (无需 Root 也可同步)");
                    tvRootBadge.setTextColor(Color.parseColor("#00E5FF"));
                    GradientDrawable bg = new GradientDrawable();
                    bg.setColor(Color.parseColor("#1A00E5FF"));
                    bg.setCornerRadius(dp(20));
                    bg.setStroke(dp(1), Color.parseColor("#00E5FF"));
                    tvRootBadge.setBackground(bg);
                } else {
                    tvRootBadge.setText("⚠️ ROOT 权限未响应 · 点击重新检测");
                    tvRootBadge.setTextColor(Color.parseColor("#FFAB00"));
                    GradientDrawable bg = new GradientDrawable();
                    bg.setColor(Color.parseColor("#1AFFAB00"));
                    bg.setCornerRadius(dp(20));
                    bg.setStroke(dp(1), Color.parseColor("#FFAB00"));
                    tvRootBadge.setBackground(bg);
                }
                tvSyncStatus.setText(xspNote + "\n" + rootDiag);
            });
        }, "BelialEnvProbeThread").start();
    }

    private View buildDashboardView() {
        ScrollView scrollView = new ScrollView(this);
        scrollView.setBackgroundColor(Color.parseColor("#0B0711"));
        scrollView.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(20), dp(18), dp(28));

        // 1. Header Banner
        LinearLayout headerCard = new LinearLayout(this);
        headerCard.setOrientation(LinearLayout.VERTICAL);
        headerCard.setPadding(dp(18), dp(18), dp(18), dp(18));
        GradientDrawable headerBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{Color.parseColor("#2A081E"), Color.parseColor("#150A24")}
        );
        headerBg.setCornerRadius(dp(18));
        headerBg.setStroke(dp(2), Color.parseColor("#FF1744"));
        headerCard.setBackground(headerBg);

        TextView title = new TextView(this);
        title.setText("😈 贝利亚 ROOT 变声器 v5.0");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f);
        title.setTypeface(Typeface.DEFAULT_BOLD);

        TextView subtitle = new TextView(this);
        subtitle.setText("三引擎架构：【✨清爽高保真】·【📢暴走对线】·【💥炸麦狂暴】");
        subtitle.setTextColor(Color.parseColor("#80D8FF"));
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        subtitle.setPadding(0, dp(4), 0, dp(12));

        tvRootBadge = new TextView(this);
        tvRootBadge.setText("⏳ 正在检测 LSPosed 与 Root (SU) 环境...");
        tvRootBadge.setTextColor(Color.parseColor("#FFD740"));
        tvRootBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tvRootBadge.setTypeface(Typeface.DEFAULT_BOLD);
        tvRootBadge.setPadding(dp(12), dp(7), dp(12), dp(7));
        tvRootBadge.setOnClickListener(v -> {
            Toast.makeText(MainActivity.this, "正在重新检测环境与权限...", Toast.LENGTH_SHORT).show();
            probeEnvironmentStatus();
        });

        tvActivePresetTitle = new TextView(this);
        tvActivePresetTitle.setTextColor(Color.parseColor("#00E5FF"));
        tvActivePresetTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tvActivePresetTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tvActivePresetTitle.setPadding(0, dp(12), 0, 0);

        headerCard.addView(title);
        headerCard.addView(subtitle);
        headerCard.addView(tvRootBadge);
        headerCard.addView(tvActivePresetTitle);
        root.addView(headerCard);

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        cardLp.topMargin = dp(14);

        // 2. Triple Audio Engine Mode Switcher Card (清爽 / 对线 / 炸麦)
        LinearLayout styleCard = createSectionCard();
        TextView styleHeader = new TextView(this);
        styleHeader.setText("🎚️ 音质引擎模式 (清爽 / 对线破麦 / 炸麦)");
        styleHeader.setTextColor(Color.WHITE);
        styleHeader.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        styleHeader.setTypeface(Typeface.DEFAULT_BOLD);
        styleHeader.setPadding(0, 0, 0, dp(10));

        LinearLayout tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);

        tabCleanMode = createStyleTab(
                "✨ 清爽模式",
                "高保真防爆",
                VoiceDspEngine.STYLE_CLEAN
        );
        tabDuixianMode = createStyleTab(
                "📢 对线模式",
                "大声带噪清晰",
                VoiceDspEngine.STYLE_DUIXIAN
        );
        tabEarrapeMode = createStyleTab(
                "💥 炸麦模式",
                "重失真咆哮",
                VoiceDspEngine.STYLE_EARRAPE
        );

        LinearLayout.LayoutParams tabLpLeft = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tabLpLeft.rightMargin = dp(4);
        LinearLayout.LayoutParams tabLpMid = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tabLpMid.leftMargin = dp(4);
        tabLpMid.rightMargin = dp(4);
        LinearLayout.LayoutParams tabLpRight = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tabLpRight.leftMargin = dp(4);

        tabRow.addView(tabCleanMode, tabLpLeft);
        tabRow.addView(tabDuixianMode, tabLpMid);
        tabRow.addView(tabEarrapeMode, tabLpRight);

        tvModeHintDesc = new TextView(this);
        tvModeHintDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tvModeHintDesc.setPadding(0, dp(10), 0, 0);

        styleCard.addView(styleHeader);
        styleCard.addView(tabRow);
        styleCard.addView(tvModeHintDesc);
        root.addView(styleCard, cardLp);

        // 3. Global Switch & Cross-Process Sync Card
        LinearLayout switchCard = createSectionCard();

        LinearLayout rowGlobal = new LinearLayout(this);
        rowGlobal.setOrientation(LinearLayout.HORIZONTAL);
        rowGlobal.setGravity(Gravity.CENTER_VERTICAL);
        TextView lblGlobal = new TextView(this);
        lblGlobal.setText("🎙️ 开启全局麦克风变声");
        lblGlobal.setTextColor(Color.WHITE);
        lblGlobal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        lblGlobal.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams weightLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        switchGlobalEnable = new Switch(this);
        switchGlobalEnable.setChecked(isGlobalEnabled);
        switchGlobalEnable.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (isUpdatingUi) return;
            isGlobalEnabled = isChecked;
            syncAndApplyConfig();
        });
        rowGlobal.addView(lblGlobal, weightLp);
        rowGlobal.addView(switchGlobalEnable);

        LinearLayout rowPropSync = new LinearLayout(this);
        rowPropSync.setOrientation(LinearLayout.HORIZONTAL);
        rowPropSync.setGravity(Gravity.CENTER_VERTICAL);
        rowPropSync.setPadding(0, dp(10), 0, 0);
        TextView lblPropSync = new TextView(this);
        lblPropSync.setText("⚡ Root 属性兼容镜像 (setprop / tmp)");
        lblPropSync.setTextColor(Color.parseColor("#B39DDB"));
        lblPropSync.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        switchRootPropSync = new Switch(this);
        switchRootPropSync.setChecked(isRootPropSyncEnabled);
        switchRootPropSync.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (isUpdatingUi) return;
            isRootPropSyncEnabled = isChecked;
            syncAndApplyConfig();
        });
        rowPropSync.addView(lblPropSync, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        rowPropSync.addView(switchRootPropSync);

        tvSyncStatus = new TextView(this);
        tvSyncStatus.setText("正在初始化跨进程配置同步通道...");
        tvSyncStatus.setTextColor(Color.parseColor("#78909C"));
        tvSyncStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tvSyncStatus.setPadding(0, dp(8), 0, 0);

        switchCard.addView(rowGlobal);
        switchCard.addView(rowPropSync);
        switchCard.addView(tvSyncStatus);
        root.addView(switchCard, cardLp);

        // 4. Section Title: 4 Voice Presets (including Dedicated Duixian Mode)
        TextView presetHeader = new TextView(this);
        presetHeader.setText("🔥 选择变声音效 / 对线模式");
        presetHeader.setTextColor(Color.parseColor("#E0E0E0"));
        presetHeader.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        presetHeader.setTypeface(Typeface.DEFAULT_BOLD);
        presetHeader.setPadding(dp(4), dp(16), 0, dp(8));
        root.addView(presetHeader);

        LinearLayout.LayoutParams presetLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        presetLp.topMargin = dp(10);

        // Preset 1: 原声对线麦 (Featured New Mode)
        cardDuixian = createVoicePresetCard(
                VoiceDspEngine.MODE_DUIXIAN,
                "📢 01. 暴走电麦 / 原声对线",
                "本音不变调确保字字听清 + 强力动态响度压榨大幅拉高音量 + 电麦电流底噪与说话破麦颗粒感，对线压迫感直接拉满",
                "对线神器",
                "#FF6D00"
        );
        root.addView(cardDuixian);

        // Preset 2: 贝利亚音 (Ultraman Belial)
        cardBelial = createVoicePresetCard(
                VoiceDspEngine.MODE_BELIAL,
                "😈 02. 贝利亚音 (暗黑银河魔神)",
                "【清爽】-3.8半音 WSOLA 低沉胸腔共鸣与 Silk 防爆音；【对线】深沉大声带噪压制；【炸麦】八度方波+38Hz恶魔环调咆哮",
                "核心主推",
                "#D50000"
        );
        root.addView(cardBelial, presetLp);

        // Preset 3: 御姐音 (Mature Queen)
        cardYujie = createVoicePresetCard(
                VoiceDspEngine.MODE_YUJIE,
                "💋 03. 御姐音 (磁性成熟女神)",
                "+2.5 半音 WSOLA 自然女声基频 + 300Hz 去闷 + 2.2kHz 清晰高频，成熟磁性且支持叠加对线大声模式",
                "经典女声",
                "#AA00FF"
        );
        root.addView(cardYujie, presetLp);

        // Preset 4: 搞怪娃娃 / 小黄人音 (Minion / Doll)
        cardMinion = createVoicePresetCard(
                VoiceDspEngine.MODE_MINION,
                "🍌 04. 搞怪娃娃 / 小黄人音",
                "+6.0 半音高频变调 + 230Hz 低切声道缩窄 + 1.75kHz 清晰咬字，开黑整活与对线嘲讽利器",
                "娱乐整活",
                "#FF8F00"
        );
        root.addView(cardMinion, presetLp);

        // 5. DSP Intensity & Loudness/Formant Strength Slider Card
        LinearLayout sliderCard = createSectionCard();
        LinearLayout sliderHeaderRow = new LinearLayout(this);
        sliderHeaderRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView lblStrength = new TextView(this);
        lblStrength.setText("🎛️ 变声幅度 / 对线响度与噪点强度");
        lblStrength.setTextColor(Color.WHITE);
        lblStrength.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        lblStrength.setTypeface(Typeface.DEFAULT_BOLD);

        tvStrengthValue = new TextView(this);
        tvStrengthValue.setText(Math.round(currentStrength * 100) + "%");
        tvStrengthValue.setTextColor(Color.parseColor("#00E5FF"));
        tvStrengthValue.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tvStrengthValue.setTypeface(Typeface.DEFAULT_BOLD);

        sliderHeaderRow.addView(lblStrength, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sliderHeaderRow.addView(tvStrengthValue);

        seekStrength = new SeekBar(this);
        seekStrength.setMax(130); // maps 0..130 to 0.40 .. 1.70
        seekStrength.setProgress(Math.max(0, Math.min(130, Math.round((currentStrength - 0.40f) * 100))));
        seekStrength.setPadding(0, dp(10), 0, dp(4));
        seekStrength.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                currentStrength = 0.40f + (progress / 100.0f);
                tvStrengthValue.setText(Math.round(currentStrength * 100) + "%");
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                syncAndApplyConfig();
            }
        });

        TextView lblMeter = new TextView(this);
        lblMeter.setText("实时变声输出电平监测:");
        lblMeter.setTextColor(Color.parseColor("#90A4AE"));
        lblMeter.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        lblMeter.setPadding(0, dp(8), 0, dp(4));

        micLevelBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        micLevelBar.setMax(100);
        micLevelBar.setProgress(0);

        sliderCard.addView(sliderHeaderRow);
        sliderCard.addView(seekStrength);
        sliderCard.addView(lblMeter);
        sliderCard.addView(micLevelBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(10)));
        root.addView(sliderCard, cardLp);

        // 6. Action Buttons: Floating Ball & Real-time Ear-Return Test
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.VERTICAL);

        btnFloatingBall = new Button(this);
        btnFloatingBall.setAllCaps(false);
        btnFloatingBall.setTextColor(Color.WHITE);
        btnFloatingBall.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        btnFloatingBall.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable floatBtnBg = new GradientDrawable();
        floatBtnBg.setColor(Color.parseColor("#651FFF"));
        floatBtnBg.setCornerRadius(dp(14));
        btnFloatingBall.setBackground(floatBtnBg);
        btnFloatingBall.setPadding(dp(14), dp(12), dp(14), dp(12));
        btnFloatingBall.setOnClickListener(v -> {
            startVoiceService(VoiceChangerService.ACTION_TOGGLE_FLOATING);
            uiHandler.postDelayed(this::updateActionButtonsText, 200);
        });

        btnLoopbackTest = new Button(this);
        btnLoopbackTest.setAllCaps(false);
        btnLoopbackTest.setTextColor(Color.WHITE);
        btnLoopbackTest.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        btnLoopbackTest.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable loopBtnBg = new GradientDrawable();
        loopBtnBg.setColor(Color.parseColor("#00B8D4"));
        loopBtnBg.setCornerRadius(dp(14));
        btnLoopbackTest.setBackground(loopBtnBg);
        btnLoopbackTest.setPadding(dp(14), dp(12), dp(14), dp(12));
        btnLoopbackTest.setOnClickListener(v -> {
            startVoiceService(VoiceChangerService.ACTION_TOGGLE_LOOPBACK);
            uiHandler.postDelayed(this::updateActionButtonsText, 200);
        });

        LinearLayout.LayoutParams btnLp1 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        btnLp1.topMargin = dp(14);

        LinearLayout.LayoutParams btnLp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        btnLp2.topMargin = dp(10);

        btnRow.addView(btnFloatingBall, btnLp1);
        btnRow.addView(btnLoopbackTest, btnLp2);
        root.addView(btnRow);

        updateActionButtonsText();
        scrollView.addView(root);
        return scrollView;
    }

    private LinearLayout createStyleTab(String titleText, String subText, final int styleValue) {
        LinearLayout tab = new LinearLayout(this);
        tab.setOrientation(LinearLayout.VERTICAL);
        tab.setGravity(Gravity.CENTER);
        tab.setPadding(dp(6), dp(11), dp(6), dp(11));

        TextView tvTitle = new TextView(this);
        tvTitle.setText(titleText);
        tvTitle.setTextColor(Color.WHITE);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tvTitle.setGravity(Gravity.CENTER);

        TextView tvSub = new TextView(this);
        tvSub.setText(subText);
        tvSub.setTextColor(Color.parseColor("#B0BEC5"));
        tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        tvSub.setGravity(Gravity.CENTER);
        tvSub.setPadding(0, dp(3), 0, 0);

        tab.addView(tvTitle);
        tab.addView(tvSub);

        tab.setOnClickListener(v -> {
            currentStyle = styleValue;
            if (styleValue != VoiceDspEngine.STYLE_DUIXIAN && currentMode == VoiceDspEngine.MODE_DUIXIAN) {
                // Switching away from Duixian engine while on raw Duixian preset -> return to Belial preset
                currentMode = VoiceDspEngine.MODE_BELIAL;
            }
            refreshStyleTabsUI();
            refreshPresetCardsUI();
            syncAndApplyConfig();
            Toast.makeText(MainActivity.this, "已切换至: " + VoiceDspEngine.getStyleName(styleValue), Toast.LENGTH_SHORT).show();
        });

        return tab;
    }

    private void refreshStyleTabsUI() {
        boolean isClean = (currentStyle == VoiceDspEngine.STYLE_CLEAN);
        boolean isDuixian = (currentStyle == VoiceDspEngine.STYLE_DUIXIAN);
        boolean isEarrape = (currentStyle == VoiceDspEngine.STYLE_EARRAPE);

        styleTabView(tabCleanMode, isClean, "#0A2E36", "#00E5FF");
        styleTabView(tabDuixianMode, isDuixian, "#331D05", "#FF9100");
        styleTabView(tabEarrapeMode, isEarrape, "#330814", "#FF1744");

        if (tvModeHintDesc != null) {
            if (isClean) {
                tvModeHintDesc.setText("✅ 当前【清爽高保真模式】：WSOLA 归一化互相关基音对齐 + 三次 Hermite 插值 + 减法式 Biquad 共振峰 + Silk 防爆音限幅，QQ/微信语音清晰不炸麦。");
                tvModeHintDesc.setTextColor(Color.parseColor("#80D8FF"));
            } else if (isDuixian) {
                tvModeHintDesc.setText("📢 当前【暴走对线模式】：230Hz 低切防糊 + 2.35kHz 人声穿透激励 + 强力动态响度压榨 + 廉价电麦电流/说话破麦噪点，声音大幅变大、带噪同时清晰听得懂！");
                tvModeHintDesc.setTextColor(Color.parseColor("#FFCC80"));
            } else {
                tvModeHintDesc.setText("🔥 当前【炸麦狂暴模式】：八度方波分频 + 38Hz 恶魔环形调制 + 电子管过载失真与深渊混响，适合开黑整活震慑。");
                tvModeHintDesc.setTextColor(Color.parseColor("#FF8A80"));
            }
        }
    }

    private void styleTabView(LinearLayout tab, boolean active, String activeBg, String activeStroke) {
        if (tab == null) return;
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(active ? activeBg : "#15111E"));
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(active ? 2 : 1), Color.parseColor(active ? activeStroke : "#2B223C"));
        tab.setBackground(bg);
    }

    private LinearLayout createSectionCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#161120"));
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), Color.parseColor("#2D2342"));
        card.setBackground(bg);
        return card;
    }

    private LinearLayout createVoicePresetCard(final int mode, String titleText, String descText, String badgeText, String badgeHex) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvTitle = new TextView(this);
        tvTitle.setText(titleText);
        tvTitle.setTextColor(Color.WHITE);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        tvTitle.setTypeface(Typeface.DEFAULT_BOLD);

        TextView tvBadge = new TextView(this);
        tvBadge.setText(badgeText);
        tvBadge.setTextColor(Color.WHITE);
        tvBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tvBadge.setTypeface(Typeface.DEFAULT_BOLD);
        tvBadge.setPadding(dp(8), dp(3), dp(8), dp(3));
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setColor(Color.parseColor(badgeHex));
        badgeBg.setCornerRadius(dp(10));
        tvBadge.setBackground(badgeBg);

        topRow.addView(tvTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        topRow.addView(tvBadge);

        TextView tvDesc = new TextView(this);
        tvDesc.setText(descText);
        tvDesc.setTextColor(Color.parseColor("#B0BEC5"));
        tvDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tvDesc.setPadding(0, dp(6), 0, 0);

        card.addView(topRow);
        card.addView(tvDesc);

        card.setOnClickListener(v -> {
            currentMode = mode;
            if (mode == VoiceDspEngine.MODE_DUIXIAN) {
                currentStyle = VoiceDspEngine.STYLE_DUIXIAN;
            }
            if (!isGlobalEnabled) {
                isGlobalEnabled = true;
                isUpdatingUi = true;
                if (switchGlobalEnable != null) switchGlobalEnable.setChecked(true);
                isUpdatingUi = false;
            }
            refreshPresetCardsUI();
            refreshStyleTabsUI();
            syncAndApplyConfig();
            Toast.makeText(MainActivity.this, "已激活: " + VoiceDspEngine.getModeName(mode), Toast.LENGTH_SHORT).show();
        });

        return card;
    }

    private void refreshPresetCardsUI() {
        stylePresetCard(cardDuixian, currentMode == VoiceDspEngine.MODE_DUIXIAN, "#FF9100", "#331D05");
        stylePresetCard(cardBelial, currentMode == VoiceDspEngine.MODE_BELIAL, "#FF1744", "#2B0918");
        stylePresetCard(cardYujie, currentMode == VoiceDspEngine.MODE_YUJIE, "#E040FB", "#240B2E");
        stylePresetCard(cardMinion, currentMode == VoiceDspEngine.MODE_MINION, "#FFD740", "#26200B");

        if (tvActivePresetTitle != null) {
            String status = isGlobalEnabled
                    ? ("当前激活: " + VoiceDspEngine.getStyleName(currentStyle) + " · " + VoiceDspEngine.getModeName(currentMode))
                    : "当前状态: 变声已暂停 (原声直通)";
            tvActivePresetTitle.setText(status);
        }
    }

    private void stylePresetCard(LinearLayout card, boolean selected, String activeBorderHex, String activeBgHex) {
        if (card == null) return;
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(selected ? activeBgHex : "#15111E"));
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(selected ? 2 : 1), Color.parseColor(selected ? activeBorderHex : "#2B223C"));
        card.setBackground(bg);
    }

    private void syncAndApplyConfig() {
        refreshPresetCardsUI();
        refreshStyleTabsUI();
        VoiceConfigManager.saveConfig(this, isGlobalEnabled, currentMode, currentStyle, currentStrength, isRootPropSyncEnabled);
        startVoiceService(VoiceChangerService.ACTION_UPDATE_CONFIG);
    }

    private void updateActionButtonsText() {
        if (btnFloatingBall != null) {
            boolean showing = VoiceChangerService.isFloatingShowing();
            btnFloatingBall.setText(showing ? "🟣 关闭全局变声悬浮球 (运行中)" : "🟣 开启全局变声悬浮球 (一键切清爽/对线/炸麦)");
        }
        if (btnLoopbackTest != null) {
            boolean running = VoiceChangerService.isLoopbackRunning();
            btnLoopbackTest.setText(running ? "⏹️ 停止实时麦克风变声耳返 (监听中...)" : "🎧 开启实时麦克风变声耳返测试 (立即试听)");
        }
    }

    private void startVoiceService(String action) {
        try {
            Intent intent = new Intent(this, VoiceChangerService.class);
            intent.setAction(action);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent);
            } else {
                startService(intent);
            }
        } catch (Throwable ignored) {
        }
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                value,
                getResources().getDisplayMetrics()
        );
    }
}
