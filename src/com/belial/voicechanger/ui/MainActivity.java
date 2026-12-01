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
 * Main Control Dashboard for Belial Root Voice Changer v2.0 (贝利亚 Root 变声器).
 * Supports Dual Sound Quality Modes:
 *  - ✨ 清爽高保真模式 (STYLE_CLEAN): 智能降噪门限 + 三次 Hermite 插值 + 纯净共振峰滤波，彻底告别杂音底噪
 *  - 💥 炸麦狂暴模式 (STYLE_EARRAPE): 原版八度方波下潜 + 38Hz 恶魔环调 + 咆哮失真混响，极致炸麦压迫感
 */
public class MainActivity extends Activity {

    private TextView tvRootBadge;
    private TextView tvActivePresetTitle;
    private TextView tvHalStatus;
    private Switch switchGlobalEnable;
    private Switch switchRootHal;
    private SeekBar seekStrength;
    private TextView tvStrengthValue;
    private ProgressBar micLevelBar;
    private Button btnFloatingBall;
    private Button btnLoopbackTest;

    // Dual Mode Selector Tabs (清爽模式 vs 炸麦模式)
    private LinearLayout tabCleanMode;
    private LinearLayout tabEarrapeMode;
    private TextView tvModeHintDesc;

    private LinearLayout cardBelial;
    private LinearLayout cardYujie;
    private LinearLayout cardMinion;

    private boolean isGlobalEnabled = true;
    private boolean isRootHalEnabled = true;
    private int currentMode = VoiceDspEngine.MODE_BELIAL;
    private int currentStyle = VoiceDspEngine.STYLE_CLEAN;
    private float currentStrength = 1.0f;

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
        isRootHalEnabled = snap.rootHalHook;

        setContentView(buildDashboardView());
        refreshPresetCardsUI();
        refreshStyleTabsUI();

        startVoiceService(VoiceChangerService.ACTION_START_SERVICE);

        requestPermissionsIfNeeded();
        probeRootAndInitializeHal();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Reload config in case user switched from Floating Ball
        VoiceConfigManager.ConfigSnapshot snap = VoiceConfigManager.loadFromPrefs(this);
        isGlobalEnabled = snap.enabled;
        currentMode = snap.mode;
        currentStyle = snap.style;
        currentStrength = snap.strength;
        if (switchGlobalEnable != null) switchGlobalEnable.setChecked(isGlobalEnabled);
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

    private void probeRootAndInitializeHal() {
        new Thread(() -> {
            boolean granted = RootShellManager.checkRootAccess();
            if (granted) {
                RootShellManager.grantSelfPermissionsViaRoot(getPackageName());
            }
            VoiceConfigManager.saveConfig(MainActivity.this, isGlobalEnabled, currentMode, currentStyle, currentStrength, isRootHalEnabled);
            final String halResult = granted
                    ? RootShellManager.setupRootAudioHalEnvironment(isGlobalEnabled && isRootHalEnabled, currentMode)
                    : "未检测到 SU 授权 (请在 Magisk / KernelSU / APatch 中授予 Root)";

            uiHandler.post(() -> {
                if (granted) {
                    tvRootBadge.setText("⚡ ROOT (SU) 已授权 · 全局麦克风劫持就绪");
                    tvRootBadge.setTextColor(Color.parseColor("#00E676"));
                    GradientDrawable bg = new GradientDrawable();
                    bg.setColor(Color.parseColor("#1A00E676"));
                    bg.setCornerRadius(dp(20));
                    bg.setStroke(dp(1), Color.parseColor("#00E676"));
                    tvRootBadge.setBackground(bg);
                } else {
                    tvRootBadge.setText("⚠️ ROOT 权限未响应 · 点击重新请求 SU");
                    tvRootBadge.setTextColor(Color.parseColor("#FFAB00"));
                    GradientDrawable bg = new GradientDrawable();
                    bg.setColor(Color.parseColor("#1AFFAB00"));
                    bg.setCornerRadius(dp(20));
                    bg.setStroke(dp(1), Color.parseColor("#FFAB00"));
                    tvRootBadge.setBackground(bg);
                }
                tvHalStatus.setText(halResult);
            });
        }).start();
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
        title.setText("😈 贝利亚 ROOT 变声器 v2.0");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f);
        title.setTypeface(Typeface.DEFAULT_BOLD);

        TextView subtitle = new TextView(this);
        subtitle.setText("双引擎架构：【✨清爽高保真】与【💥炸麦狂暴版】一键切换");
        subtitle.setTextColor(Color.parseColor("#80D8FF"));
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        subtitle.setPadding(0, dp(4), 0, dp(12));

        tvRootBadge = new TextView(this);
        tvRootBadge.setText("⏳ 正在请求 Root (SU) 权限与检测音频节点...");
        tvRootBadge.setTextColor(Color.parseColor("#FFD740"));
        tvRootBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tvRootBadge.setTypeface(Typeface.DEFAULT_BOLD);
        tvRootBadge.setPadding(dp(12), dp(7), dp(12), dp(7));
        tvRootBadge.setOnClickListener(v -> {
            Toast.makeText(MainActivity.this, "正在重新请求 su 权限...", Toast.LENGTH_SHORT).show();
            probeRootAndInitializeHal();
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

        // 2. Dual Audio Engine Mode Switcher Card (清爽模式 vs 炸麦模式)
        LinearLayout dualModeCard = createSectionCard();
        TextView dualModeHeader = new TextView(this);
        dualModeHeader.setText("🎚️ 音质引擎模式 (清爽无杂音 / 炸麦重失真)");
        dualModeHeader.setTextColor(Color.WHITE);
        dualModeHeader.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        dualModeHeader.setTypeface(Typeface.DEFAULT_BOLD);
        dualModeHeader.setPadding(0, 0, 0, dp(10));

        LinearLayout tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);

        tabCleanMode = createStyleTab(
                "✨ 清爽模式 (推荐)",
                "零底噪 · 字字清晰",
                VoiceDspEngine.STYLE_CLEAN
        );
        tabEarrapeMode = createStyleTab(
                "💥 炸麦模式 (原版)",
                "重度失真 · 狂暴咆哮",
                VoiceDspEngine.STYLE_EARRAPE
        );

        LinearLayout.LayoutParams tabLpLeft = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tabLpLeft.rightMargin = dp(6);
        LinearLayout.LayoutParams tabLpRight = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tabLpRight.leftMargin = dp(6);

        tabRow.addView(tabCleanMode, tabLpLeft);
        tabRow.addView(tabEarrapeMode, tabLpRight);

        tvModeHintDesc = new TextView(this);
        tvModeHintDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tvModeHintDesc.setPadding(0, dp(10), 0, 0);

        dualModeCard.addView(dualModeHeader);
        dualModeCard.addView(tabRow);
        dualModeCard.addView(tvModeHintDesc);
        root.addView(dualModeCard, cardLp);

        // 3. Global Switch & Root HAL Hook Switch Card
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
            isGlobalEnabled = isChecked;
            syncAndApplyConfig();
        });
        rowGlobal.addView(lblGlobal, weightLp);
        rowGlobal.addView(switchGlobalEnable);

        LinearLayout rowHal = new LinearLayout(this);
        rowHal.setOrientation(LinearLayout.HORIZONTAL);
        rowHal.setGravity(Gravity.CENTER_VERTICAL);
        rowHal.setPadding(0, dp(10), 0, 0);
        TextView lblHal = new TextView(this);
        lblHal.setText("⚡ Root 音频 HAL + LSPosed 双擎劫持");
        lblHal.setTextColor(Color.parseColor("#B39DDB"));
        lblHal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        switchRootHal = new Switch(this);
        switchRootHal.setChecked(isRootHalEnabled);
        switchRootHal.setOnCheckedChangeListener((buttonView, isChecked) -> {
            isRootHalEnabled = isChecked;
            syncAndApplyConfig();
        });
        rowHal.addView(lblHal, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        rowHal.addView(switchRootHal);

        tvHalStatus = new TextView(this);
        tvHalStatus.setText("正在初始化底层音频路由...");
        tvHalStatus.setTextColor(Color.parseColor("#78909C"));
        tvHalStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tvHalStatus.setPadding(0, dp(8), 0, 0);

        switchCard.addView(rowGlobal);
        switchCard.addView(rowHal);
        switchCard.addView(tvHalStatus);
        root.addView(switchCard, cardLp);

        // 4. Section Title: 3 Classic Voice Presets
        TextView presetHeader = new TextView(this);
        presetHeader.setText("🔥 选择 3 种经典变声音效");
        presetHeader.setTextColor(Color.parseColor("#E0E0E0"));
        presetHeader.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        presetHeader.setTypeface(Typeface.DEFAULT_BOLD);
        presetHeader.setPadding(dp(4), dp(16), 0, dp(8));
        root.addView(presetHeader);

        // Preset 1: 贝利亚音 (Ultraman Belial)
        cardBelial = createVoicePresetCard(
                VoiceDspEngine.MODE_BELIAL,
                "😈 01. 贝利亚音 (暗黑银河魔神)",
                "【清爽模式】-4.8半音纯净胸腔共鸣+智能降噪门限，低沉霸气且字字清晰；【炸麦模式】八度方波+38Hz恶魔环调咆哮失真",
                "核心主推"
        );
        root.addView(cardBelial);

        // Preset 2: 御姐音 (Mature Queen)
        LinearLayout.LayoutParams presetLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        presetLp.topMargin = dp(10);
        cardYujie = createVoicePresetCard(
                VoiceDspEngine.MODE_YUJIE,
                "💋 02. 御姐音 (磁性成熟女神)",
                "+2.6 半音自然女声基频 + 620Hz 温暖胸腔共振峰 + 2.85kHz 丝滑高频激励，声音成熟自然无电流杂音",
                "经典女声"
        );
        root.addView(cardYujie, presetLp);

        // Preset 3: 搞怪娃娃 / 小黄人音 (Minion / Doll)
        cardMinion = createVoicePresetCard(
                VoiceDspEngine.MODE_MINION,
                "🍌 03. 搞怪娃娃 / 小黄人音",
                "+7.0 半音高频氦气变调 + 260Hz 低切声道缩窄 + 灵动微颤音，干净清脆的游戏开黑整活音效",
                "娱乐整活"
        );
        root.addView(cardMinion, presetLp);

        // 5. DSP Intensity & Formant Strength Slider Card
        LinearLayout sliderCard = createSectionCard();
        LinearLayout sliderHeaderRow = new LinearLayout(this);
        sliderHeaderRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView lblStrength = new TextView(this);
        lblStrength.setText("🎛️ 变声幅度 / 共振深度调节");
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
        lblMeter.setText("实时麦克风变声电平监测:");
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
        tab.setPadding(dp(10), dp(12), dp(10), dp(12));

        TextView tvTitle = new TextView(this);
        tvTitle.setText(titleText);
        tvTitle.setTextColor(Color.WHITE);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tvTitle.setGravity(Gravity.CENTER);

        TextView tvSub = new TextView(this);
        tvSub.setText(subText);
        tvSub.setTextColor(Color.parseColor("#B0BEC5"));
        tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tvSub.setGravity(Gravity.CENTER);
        tvSub.setPadding(0, dp(3), 0, 0);

        tab.addView(tvTitle);
        tab.addView(tvSub);

        tab.setOnClickListener(v -> {
            currentStyle = styleValue;
            refreshStyleTabsUI();
            syncAndApplyConfig();
            Toast.makeText(MainActivity.this, "已切换至: " + VoiceDspEngine.getStyleName(styleValue), Toast.LENGTH_SHORT).show();
        });

        return tab;
    }

    private void refreshStyleTabsUI() {
        boolean isClean = (currentStyle == VoiceDspEngine.STYLE_CLEAN);
        if (tabCleanMode != null) {
            GradientDrawable bgClean = new GradientDrawable();
            bgClean.setColor(Color.parseColor(isClean ? "#0A2E36" : "#15111E"));
            bgClean.setCornerRadius(dp(14));
            bgClean.setStroke(dp(isClean ? 2 : 1), Color.parseColor(isClean ? "#00E5FF" : "#2B223C"));
            tabCleanMode.setBackground(bgClean);
        }
        if (tabEarrapeMode != null) {
            GradientDrawable bgEarrape = new GradientDrawable();
            bgEarrape.setColor(Color.parseColor(!isClean ? "#330814" : "#15111E"));
            bgEarrape.setCornerRadius(dp(14));
            bgEarrape.setStroke(dp(!isClean ? 2 : 1), Color.parseColor(!isClean ? "#FF1744" : "#2B223C"));
            tabEarrapeMode.setBackground(bgEarrape);
        }
        if (tvModeHintDesc != null) {
            if (isClean) {
                tvModeHintDesc.setText("✅ 当前【清爽高保真模式】：已启用智能包络降噪门限 + 4点三次 Hermite 插值 + 纯净 Biquad 共振峰滤波，彻底消除电流杂音与底噪。");
                tvModeHintDesc.setTextColor(Color.parseColor("#80D8FF"));
            } else {
                tvModeHintDesc.setText("🔥 当前【炸麦狂暴模式】：已启用过零八度方波发生器 + 38Hz 恶魔环形调制 + 电子管过载失真，适合整活炸麦震慑。");
                tvModeHintDesc.setTextColor(Color.parseColor("#FF8A80"));
            }
        }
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

    private LinearLayout createVoicePresetCard(final int mode, String titleText, String descText, String badgeText) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvTitle = new TextView(this);
        tvTitle.setText(titleText);
        tvTitle.setTextColor(Color.WHITE);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        tvTitle.setTypeface(Typeface.DEFAULT_BOLD);

        TextView tvBadge = new TextView(this);
        tvBadge.setText(badgeText);
        tvBadge.setTextColor(Color.WHITE);
        tvBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tvBadge.setTypeface(Typeface.DEFAULT_BOLD);
        tvBadge.setPadding(dp(8), dp(3), dp(8), dp(3));
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setColor(Color.parseColor("#D50000"));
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
            if (!isGlobalEnabled) {
                isGlobalEnabled = true;
                if (switchGlobalEnable != null) switchGlobalEnable.setChecked(true);
            }
            refreshPresetCardsUI();
            syncAndApplyConfig();
            Toast.makeText(MainActivity.this, "已激活: " + VoiceDspEngine.getModeName(mode), Toast.LENGTH_SHORT).show();
        });

        return card;
    }

    private void refreshPresetCardsUI() {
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
        VoiceConfigManager.saveConfig(this, isGlobalEnabled, currentMode, currentStyle, currentStrength, isRootHalEnabled);
        startVoiceService(VoiceChangerService.ACTION_UPDATE_CONFIG);
        new Thread(() -> {
            if (RootShellManager.isRootGrantedCached()) {
                RootShellManager.setupRootAudioHalEnvironment(isGlobalEnabled && isRootHalEnabled, currentMode);
            }
        }).start();
    }

    private void updateActionButtonsText() {
        if (btnFloatingBall != null) {
            boolean showing = VoiceChangerService.isFloatingShowing();
            btnFloatingBall.setText(showing ? "🟣 关闭全局变声悬浮球 (运行中)" : "🟣 开启全局变声悬浮球 (游戏内一键切清爽/炸麦)");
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
