package com.belial.voicechanger.ui;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.belial.voicechanger.ai.AiModelManager;
import com.belial.voicechanger.config.VoiceConfig;
import com.belial.voicechanger.config.VoiceConfigManager;
import com.belial.voicechanger.nativebridge.NativeVoiceEngine;
import com.belial.voicechanger.root.RootShellManager;
import com.belial.voicechanger.service.VoiceChangerService;
import com.belial.voicechanger.soundboard.SoundboardManager;

import java.io.File;
import java.util.List;

/**
 * Belial Studio Pro v6.0 — Dark Neon Pro Soundcard & AI Voice Changer Console.
 * 5-Tab Workspace: Presets | Studio DSP Rack | ONNX Neural AI | Soundboard & BGM | System & Zygisk
 */
public class MainActivity extends Activity {

    private static final int REQ_PERMS = 1001;
    private static final int REQ_IMPORT_ONNX_MODEL = 2001;
    private static final int REQ_IMPORT_ONNX_ENCODER = 2002;
    private static final int REQ_IMPORT_BGM = 2003;
    private static final int REQ_IMPORT_SFX_BASE = 2100; // + slotId (8..11)

    private static final int BG_MAIN = 0xFF090C14;
    private static final int BG_CARD = 0xFF121826;
    private static final int BG_CARD_ALT = 0xFF1A2234;
    private static final int ACCENT_CYAN = 0xFF00E5FF;
    private static final int ACCENT_PINK = 0xFFFF2E63;
    private static final int ACCENT_GREEN = 0xFF00E676;
    private static final int TEXT_PRIMARY = 0xFFF1F5F9;
    private static final int TEXT_SUB = 0xFF94A3B8;

    private VoiceConfig cfg;
    private boolean isUpdatingUi = false;
    private int currentTab = 0;

    private SpectrumView spectrumView;
    private Switch masterEnableSwitch;
    private Button muteQuickBtn;
    private Button monitorQuickBtn;
    private Button hudQuickBtn;
    private FrameLayout tabContainer;
    private final Button[] navButtons = new Button[5];

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final float[] telemetryBuf = new float[NativeVoiceEngine.TELEMETRY_SIZE];
    private boolean telemetryLoopRunning = false;

    private TextView aiStatusLabel;
    private LinearLayout aiModelListContainer;
    private TextView systemEnvLabel;

    private final Runnable telemetryTick = new Runnable() {
        @Override
        public void run() {
            if (!telemetryLoopRunning) return;
            VoiceChangerService svc = VoiceChangerService.getInstance();
            if (svc != null && (VoiceChangerService.isMonitorRunning() || NativeVoiceEngine.isDaemonAlive())) {
                boolean fromDaemon = svc.pollTelemetry(telemetryBuf);
                spectrumView.updateTelemetry(telemetryBuf, fromDaemon);
            } else {
                spectrumView.decayIdle();
            }
            refreshQuickButtons();
            uiHandler.postDelayed(this, 33); // ~30fps smooth visualizer
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        cfg = VoiceConfigManager.loadConfig(this);
        requestRuntimePermissions();
        AiModelManager.ensureBuiltinModelsUnpacked(this);

        // Start foreground audio engine service so ear-return, soundboard & HUD are instantly ready
        Intent svcIntent = new Intent(this, VoiceChangerService.class);
        svcIntent.setAction(VoiceChangerService.ACTION_START);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(svcIntent);
        } else {
            startService(svcIntent);
        }

        setContentView(buildRootLayout());
        selectTab(0);
    }

    @Override
    protected void onResume() {
        super.onResume();
        isUpdatingUi = true;
        cfg = VoiceConfigManager.loadConfig(this);
        if (masterEnableSwitch != null) masterEnableSwitch.setChecked(cfg.enabled);
        refreshQuickButtons();
        isUpdatingUi = false;

        telemetryLoopRunning = true;
        uiHandler.removeCallbacks(telemetryTick);
        uiHandler.post(telemetryTick);
    }

    @Override
    protected void onPause() {
        telemetryLoopRunning = false;
        uiHandler.removeCallbacks(telemetryTick);
        super.onPause();
    }

    private void requestRuntimePermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                String[] perms = Build.VERSION.SDK_INT >= 33
                    ? new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS}
                    : new String[]{Manifest.permission.RECORD_AUDIO};
                requestPermissions(perms, REQ_PERMS);
            }
        }
    }

    private View buildRootLayout() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG_MAIN);

        // 1. Top Studio Header Bar
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(14), dp(12), dp(14), dp(8));

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(this);
        title.setText("BELIAL STUDIO PRO");
        title.setTextColor(ACCENT_CYAN);
        title.setTextSize(17f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        TextView sub = new TextView(this);
        sub.setText("v6.0 · C++ 声码器 + ONNX AI 双核 + Zygisk");
        sub.setTextColor(TEXT_SUB);
        sub.setTextSize(11f);
        titleCol.addView(title);
        titleCol.addView(sub);
        header.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        masterEnableSwitch = new Switch(this);
        masterEnableSwitch.setText("总开关 ");
        masterEnableSwitch.setTextColor(TEXT_PRIMARY);
        masterEnableSwitch.setTextSize(12f);
        masterEnableSwitch.setChecked(cfg.enabled);
        masterEnableSwitch.setOnCheckedChangeListener((b, checked) -> {
            if (isUpdatingUi) return;
            cfg.enabled = checked;
            commitConfig();
        });
        header.addView(masterEnableSwitch);
        root.addView(header);

        // 2. Always-visible Live Spectrum Analyzer + VU + Shout/Duck Meter
        spectrumView = new SpectrumView(this);
        LinearLayout.LayoutParams specLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(142));
        specLp.setMargins(dp(12), dp(2), dp(12), dp(8));
        root.addView(spectrumView, specLp);

        // 3. Quick Studio Transport Strip
        LinearLayout quickBar = new LinearLayout(this);
        quickBar.setOrientation(LinearLayout.HORIZONTAL);
        quickBar.setPadding(dp(12), 0, dp(12), dp(8));

        monitorQuickBtn = makeActionBtn("🎧 实时耳返", 0xFF0284C7, v -> {
            Intent i = new Intent(this, VoiceChangerService.class);
            i.setAction(VoiceChangerService.ACTION_TOGGLE_MONITOR);
            startService(i);
        });
        hudQuickBtn = makeActionBtn("🎮 游戏 HUD", 0xFF7C3AED, v -> {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
                Toast.makeText(this, "请授予悬浮窗权限后再次点击", Toast.LENGTH_SHORT).show();
                return;
            }
            Intent i = new Intent(this, VoiceChangerService.class);
            i.setAction(VoiceChangerService.ACTION_TOGGLE_HUD);
            startService(i);
        });
        muteQuickBtn = makeActionBtn("🎙️ 开麦中", 0xFF16A34A, v -> {
            cfg.micMuted = !cfg.micMuted;
            commitConfig();
            refreshQuickButtons();
        });
        Button duixianQuickBtn = makeActionBtn("🔥 暴走对线", ACCENT_PINK, v -> {
            cfg = VoiceConfig.getBuiltinPresets().get(0).config.copy();
            commitConfig();
            selectTab(currentTab);
            Toast.makeText(this, "已切入 🔥 暴走对线 2.0（动态怒吼爆麦）", Toast.LENGTH_SHORT).show();
        });

        addWeighted(quickBar, monitorQuickBtn, 1f, dp(6));
        addWeighted(quickBar, hudQuickBtn, 1f, dp(6));
        addWeighted(quickBar, muteQuickBtn, 1f, dp(6));
        addWeighted(quickBar, duixianQuickBtn, 1f, 0);
        root.addView(quickBar);

        // 4. Main Scrollable Tab Content Container
        tabContainer = new FrameLayout(this);
        root.addView(tabContainer, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // 5. Bottom 5-Tab Navigation Bar
        LinearLayout navBar = new LinearLayout(this);
        navBar.setOrientation(LinearLayout.HORIZONTAL);
        navBar.setBackgroundColor(0xFF0D111C);
        navBar.setPadding(dp(4), dp(6), dp(4), dp(8));

        String[] tabTitles = {"🎚️\n预设", "🎛️\n机架", "🧠\nAI变声", "🔊\n音效板", "⚙️\n系统"};
        for (int i = 0; i < 5; i++) {
            final int idx = i;
            Button nb = new Button(this);
            nb.setText(tabTitles[i]);
            nb.setTextSize(11f);
            nb.setAllCaps(false);
            nb.setPadding(dp(2), dp(6), dp(2), dp(6));
            nb.setOnClickListener(v -> selectTab(idx));
            navButtons[i] = nb;
            navBar.addView(nb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        root.addView(navBar);
        return root;
    }

    private void selectTab(int idx) {
        currentTab = idx;
        for (int i = 0; i < navButtons.length; i++) {
            boolean active = (i == idx);
            navButtons[i].setTextColor(active ? ACCENT_CYAN : TEXT_SUB);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(active ? 0xFF17223B : Color.TRANSPARENT);
            bg.setCornerRadius(dp(12));
            navButtons[i].setBackground(bg);
        }

        tabContainer.removeAllViews();
        ScrollView sv = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(12), dp(4), dp(12), dp(20));

        switch (idx) {
            case 0: buildPresetsTab(content); break;
            case 1: buildStudioRackTab(content); break;
            case 2: buildAiNeuralTab(content); break;
            case 3: buildSoundboardTab(content); break;
            case 4: buildSystemTab(content); break;
        }
        sv.addView(content);
        tabContainer.addView(sv, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    // ==================== TAB 1: PRESETS ====================
    private void buildPresetsTab(LinearLayout parent) {
        parent.addView(makeSectionTitle("✨ 精选大师声卡预设（点击即刻生效）"));
        List<VoiceConfig.PresetEntry> presets = VoiceConfig.getBuiltinPresets();
        for (VoiceConfig.PresetEntry p : presets) {
            boolean selected = p.config.presetName.equals(cfg.presetName);
            LinearLayout card = makeCard(selected ? p.accentColor : 0xFF1F2937);
            LinearLayout top = new LinearLayout(this);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);

            TextView badge = new TextView(this);
            badge.setText(p.badge);
            badge.setTextColor(Color.WHITE);
            badge.setTextSize(10.5f);
            badge.setPadding(dp(8), dp(2), dp(8), dp(2));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(p.accentColor);
            bg.setCornerRadius(dp(8));
            badge.setBackground(bg);
            top.addView(badge);

            TextView name = new TextView(this);
            name.setText("  " + p.title + (selected ? "  ✓ 使用中" : ""));
            name.setTextColor(selected ? p.accentColor : TEXT_PRIMARY);
            name.setTextSize(15f);
            name.setTypeface(Typeface.DEFAULT_BOLD);
            top.addView(name);
            card.addView(top);

            TextView desc = new TextView(this);
            desc.setText(p.subtitle);
            desc.setTextColor(TEXT_SUB);
            desc.setTextSize(12f);
            desc.setPadding(0, dp(5), 0, 0);
            card.addView(desc);

            card.setOnClickListener(v -> {
                cfg = p.config.copy();
                commitConfig();
                selectTab(0);
                Toast.makeText(this, "已载入预设: " + p.title, Toast.LENGTH_SHORT).show();
            });
            parent.addView(card);
        }

        // Custom Presets & JSON Sharing
        parent.addView(makeSectionTitle("💾 我的配方 & JSON 预设导入导出"));
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        addWeighted(btnRow, makeActionBtn("保存当前配方", 0xFF0EA5E9, v -> showSavePresetDialog()), 1f, dp(6));
        addWeighted(btnRow, makeActionBtn("导出 JSON", 0xFF6366F1, v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("belial_preset", cfg.toJson()));
            Toast.makeText(this, "当前机架 JSON 配方已复制到剪贴板！", Toast.LENGTH_SHORT).show();
        }), 1f, dp(6));
        addWeighted(btnRow, makeActionBtn("导入 JSON", 0xFF10B981, v -> showImportJsonDialog()), 1f, 0);
        parent.addView(btnRow);

        List<VoiceConfig> customs = VoiceConfigManager.loadCustomPresets(this);
        for (VoiceConfig cp : customs) {
            LinearLayout card = makeCard(0xFF334155);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView tv = new TextView(this);
            tv.setText("🎛️ " + cp.presetName);
            tv.setTextColor(TEXT_PRIMARY);
            tv.setTextSize(14f);
            row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            Button del = makeActionBtn("删除", 0xFF991B1B, v -> {
                VoiceConfigManager.deleteCustomPreset(this, cp.presetName);
                selectTab(0);
            });
            row.addView(del);
            card.addView(row);
            card.setOnClickListener(v -> {
                cfg = cp.copy();
                commitConfig();
                selectTab(0);
                Toast.makeText(this, "已载入自定义预设: " + cp.presetName, Toast.LENGTH_SHORT).show();
            });
            parent.addView(card);
        }
    }

    // ==================== TAB 2: STUDIO DSP RACK ====================
    private void buildStudioRackTab(LinearLayout parent) {
        // Card 1: Pre-conditioning (RNNoise-inspired Denoiser + Anti-Artifact VAD)
        LinearLayout cDenoise = makeCard(0xFF1E293B);
        cDenoise.addView(makeCardHeader("🛡️ 前级处理：频谱 AI 降噪 & 防穿帮门限 (VAD)"));
        cDenoise.addView(makeSwitchRow("开启频谱降噪（过滤风扇/键盘/底噪）", cfg.denoiseEnabled, checked -> {
            cfg.denoiseEnabled = checked;
            commitConfig();
        }));
        cDenoise.addView(makeSliderRow("降噪强度", cfg.denoiseStrength, 0f, 1f, "%.0f%%", 100f, val -> {
            cfg.denoiseStrength = val;
            commitConfig();
        }));
        cDenoise.addView(makeSwitchRow("开启 VAD 智能门限（无人声静默防鬼畜）", cfg.vadGateEnabled, checked -> {
            cfg.vadGateEnabled = checked;
            commitConfig();
        }));
        cDenoise.addView(makeSliderRow("VAD 门限阈值", cfg.vadThresholdDb, -65f, -20f, "%.0f dB", 1f, val -> {
            cfg.vadThresholdDb = val;
            commitConfig();
        }));
        parent.addView(cDenoise);

        // Card 2: Decoupled Pitch & Formant Vocoder + AutoTune
        LinearLayout cVoc = makeCard(0xFF3B1D5A);
        cVoc.addView(makeCardHeader("🎤 倒谱共振峰解耦声码器 & AutoTune 电音"));
        cVoc.addView(makeSliderRow("音高移位 (Pitch)", cfg.pitchSemitones, -12f, 12f, "%+.1f 半音", 1f, val -> {
            cfg.pitchSemitones = val;
            cfg.presetName = "自定义声卡调校";
            commitConfig();
        }));
        cVoc.addView(makeSliderRow("共振峰声道 (Formant 独立)", cfg.formantSemitones, -8f, 8f, "%+.1f 半音", 1f, val -> {
            cfg.formantSemitones = val;
            cfg.presetName = "自定义声卡调校";
            commitConfig();
        }));
        cVoc.addView(makeSwitchRow("开启实时 AutoTune 电音修音", cfg.autoTuneEnabled, checked -> {
            cfg.autoTuneEnabled = checked;
            commitConfig();
        }));
        cVoc.addView(makeChipSelector("电音音阶", new String[]{"半音阶", "C 大调", "A 小调", "五声音阶"},
            cfg.autoTuneScale, sel -> {
                cfg.autoTuneScale = sel;
                commitConfig();
            }));
        cVoc.addView(makeSliderRow("电音吸附强度", cfg.autoTuneStrength, 0f, 1f, "%.0f%%", 100f, val -> {
            cfg.autoTuneStrength = val;
            commitConfig();
        }));
        parent.addView(cVoc);

        // Card 3: Duixian 2.0 & Fun FX
        LinearLayout cFx = makeCard(0xFF4C1129);
        cFx.addView(makeCardHeader("🔥 暴走对线 2.0（动态怒吼触发）& 整活特效"));
        cFx.addView(makeChipSelector("特效模块",
            new String[]{"关闭", "🔥对线2.0", "📻对讲机", "🤖机器人", "📣大喇叭", "👹魔王", "🌀回声"},
            cfg.funFxType, sel -> {
                cfg.funFxType = sel;
                commitConfig();
                selectTab(1);
            }));
        if (cfg.funFxType == VoiceConfig.FX_DUIXIAN_PRO) {
            cFx.addView(makeSliderRow("对线响度推力", cfg.duixianLoudness, 0f, 1f, "%.0f%%", 100f, val -> {
                cfg.duixianLoudness = val;
                commitConfig();
            }));
            cFx.addView(makeSliderRow("电麦电流/爆裂脏度", cfg.duixianGrit, 0f, 1f, "%.0f%%", 100f, val -> {
                cfg.duixianGrit = val;
                commitConfig();
            }));
            cFx.addView(makeSliderRow("怒吼动态触发灵敏度", cfg.duixianShoutSens, 0f, 1f, "%.0f%%", 100f, val -> {
                cfg.duixianShoutSens = val;
                commitConfig();
            }));
        } else if (cfg.funFxType != VoiceConfig.FX_NONE) {
            cFx.addView(makeSliderRow("整活特效混合度", cfg.funFxIntensity, 0f, 1f, "%.0f%%", 100f, val -> {
                cfg.funFxIntensity = val;
                commitConfig();
            }));
        }
        parent.addView(cFx);

        // Card 4: Studio 3-Band EQ, OTT Dynamics & FDN Spatial Reverb
        LinearLayout cMaster = makeCard(0xFF132A2E);
        cMaster.addView(makeCardHeader("🎚️ 3 段 EQ · OTT 压限 · FDN 空间混响"));
        cMaster.addView(makeSwitchRow("开启 3 段参数均衡器 (EQ)", cfg.eqEnabled, checked -> {
            cfg.eqEnabled = checked;
            commitConfig();
        }));
        cMaster.addView(makeSliderRow("低频胸腔 (180Hz)", cfg.eqLowGainDb, -12f, 12f, "%+.1f dB", 1f, val -> {
            cfg.eqLowGainDb = val;
            commitConfig();
        }));
        cMaster.addView(makeSliderRow("中频清晰度 (2.2kHz)", cfg.eqMidGainDb, -12f, 12f, "%+.1f dB", 1f, val -> {
            cfg.eqMidGainDb = val;
            commitConfig();
        }));
        cMaster.addView(makeSliderRow("高频空气感 (6.5kHz)", cfg.eqHighGainDb, -12f, 12f, "%+.1f dB", 1f, val -> {
            cfg.eqHighGainDb = val;
            commitConfig();
        }));
        cMaster.addView(makeSwitchRow("开启 OTT 广播级动态压限", cfg.ottEnabled, checked -> {
            cfg.ottEnabled = checked;
            commitConfig();
        }));
        cMaster.addView(makeSliderRow("OTT 饱满力度", cfg.ottAmount, 0f, 1f, "%.0f%%", 100f, val -> {
            cfg.ottAmount = val;
            commitConfig();
        }));
        cMaster.addView(makeChipSelector("FDN 空间混响", new String[]{"干声", "录音棚", "浴室", "KTV", "演唱会"},
            cfg.reverbPreset, sel -> {
                cfg.reverbPreset = sel;
                commitConfig();
            }));
        cMaster.addView(makeSliderRow("混响湿度", cfg.reverbWet, 0f, 0.85f, "%.0f%%", 100f, val -> {
            cfg.reverbWet = val;
            commitConfig();
        }));
        cMaster.addView(makeSliderRow("主输出增益", cfg.outputGainDb, -12f, 15f, "%+.1f dB", 1f, val -> {
            cfg.outputGainDb = val;
            commitConfig();
        }));
        parent.addView(cMaster);
    }

    // ==================== TAB 3: ONNX NEURAL AI ====================
    private void buildAiNeuralTab(LinearLayout parent) {
        LinearLayout cCore = makeCard(0xFF1E1B4B);
        cCore.addView(makeCardHeader("🧠 双核变声引擎切换（DSP 零延迟 <-> ONNX AI）"));
        cCore.addView(makeChipSelector("主推理核心",
            new String[]{"⚡ C++ 声码器 (<20ms)", "🧠 ONNX AI 纯神经", "✨ AI + 声卡混合"},
            cfg.engineCore, sel -> {
                cfg.engineCore = sel;
                commitConfig();
                Toast.makeText(this, "核心已切换，若未加载 AI 模型将自动安全回退 DSP", Toast.LENGTH_SHORT).show();
            }));

        aiStatusLabel = new TextView(this);
        aiStatusLabel.setTextColor(ACCENT_CYAN);
        aiStatusLabel.setTextSize(12.5f);
        aiStatusLabel.setPadding(0, dp(8), 0, dp(8));
        aiStatusLabel.setText(cfg.aiModelPath.isEmpty()
            ? "当前未加载 .onnx 音色模型（可点击下方内置模型即刻体验，或导入 RVC v2 / DDSP-SVC 模型）"
            : "当前挂载模型: " + new File(cfg.aiModelPath).getName());
        cCore.addView(aiStatusLabel);

        cCore.addView(makeSliderRow("AI 目标音高偏移 (F0 Shift)", cfg.aiPitchShift, -12f, 12f, "%+.1f 半音", 1f, val -> {
            cfg.aiPitchShift = val;
            commitConfig();
        }));
        cCore.addView(makeSliderRow("AI 流式分块长度（越小越低延迟）", cfg.aiBlockMs, 80f, 320f, "%.0f ms", 1f, val -> {
            cfg.aiBlockMs = Math.round(val);
            commitConfig();
        }));

        LinearLayout importRow = new LinearLayout(this);
        importRow.setOrientation(LinearLayout.HORIZONTAL);
        importRow.setPadding(0, dp(8), 0, 0);
        addWeighted(importRow, makeActionBtn("📂 导入 .onnx 音色模型", 0xFF7C3AED, v -> launchPicker(REQ_IMPORT_ONNX_MODEL, "*/*")), 1f, dp(6));
        addWeighted(importRow, makeActionBtn("🧩 导入 HuBERT 编码器", 0xFF2563EB, v -> launchPicker(REQ_IMPORT_ONNX_ENCODER, "*/*")), 1f, 0);
        cCore.addView(importRow);
        parent.addView(cCore);

        parent.addView(makeSectionTitle("📦 可用端侧 ONNX 模型库（兼容 RVC v2 / DDSP-SVC / Streaming PCM）"));
        aiModelListContainer = new LinearLayout(this);
        aiModelListContainer.setOrientation(LinearLayout.VERTICAL);
        parent.addView(aiModelListContainer);
        populateAiModelList();
    }

    private void populateAiModelList() {
        if (aiModelListContainer == null) return;
        aiModelListContainer.removeAllViews();
        List<AiModelManager.ModelEntry> models = AiModelManager.listModels(this);
        for (AiModelManager.ModelEntry m : models) {
            boolean active = m.absolutePath.equals(cfg.aiModelPath);
            LinearLayout card = makeCard(active ? ACCENT_CYAN : 0xFF1F2937);
            TextView title = new TextView(this);
            title.setText((m.isBuiltin ? "⚡ [内置] " : "📦 [导入] ") + m.fileName);
            title.setTextColor(active ? ACCENT_CYAN : TEXT_PRIMARY);
            title.setTextSize(14f);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            card.addView(title);

            TextView meta = new TextView(this);
            String sizeStr = m.sizeBytes > 1024 * 1024
                ? String.format("%.1f MB", m.sizeBytes / (1024.0 * 1024.0))
                : String.format("%.1f KB", m.sizeBytes / 1024.0);
            meta.setText("架构识别: " + m.hintArch + " · 体积: " + sizeStr + (active ? " · ✓ 运行中" : ""));
            meta.setTextColor(TEXT_SUB);
            meta.setTextSize(11.5f);
            meta.setPadding(0, dp(3), 0, dp(8));
            card.addView(meta);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            addWeighted(row, makeActionBtn(active ? "重新热加载" : "载入并启用 AI", 0xFF0EA5E9, v -> {
                cfg.aiModelPath = m.absolutePath;
                if (cfg.engineCore == VoiceConfig.CORE_DSP_PRO) {
                    cfg.engineCore = VoiceConfig.CORE_HYBRID;
                }
                commitConfig();
                VoiceChangerService svc = VoiceChangerService.getInstance();
                String res = svc != null ? svc.loadAiEverywhere(cfg.aiModelPath, cfg.aiEncoderPath) : "OK";
                if (aiStatusLabel != null) aiStatusLabel.setText("模型加载结果: " + res);
                Toast.makeText(this, res.startsWith("OK") ? "ONNX 模型热加载成功！" : "加载提示: " + res,
                    Toast.LENGTH_LONG).show();
                populateAiModelList();
            }), 1f, dp(6));

            if (active) {
                addWeighted(row, makeActionBtn("卸载模型", 0xFF991B1B, v -> {
                    cfg.aiModelPath = "";
                    cfg.engineCore = VoiceConfig.CORE_DSP_PRO;
                    commitConfig();
                    populateAiModelList();
                }), 0.6f, 0);
            }
            card.addView(row);
            aiModelListContainer.addView(card);
        }
    }

    // ==================== TAB 4: SOUNDBOARD & BGM ====================
    private void buildSoundboardTab(LinearLayout parent) {
        LinearLayout cSfx = makeCard(0xFF1F1638);
        cSfx.addView(makeCardHeader("🔊 麦克风高能整活音效板（直接注入游戏/连麦语音流）"));
        cSfx.addView(makeSliderRow("音效板注入音量", cfg.sfxVolume, 0f, 1.5f, "%.0f%%", 100f, val -> {
            cfg.sfxVolume = val;
            commitConfig();
        }));

        // 2-column grid of 8 built-in + 4 custom SFX pads
        SoundboardManager.SfxItem[] items = SoundboardManager.ALL_SLOTS;
        for (int i = 0; i < items.length; i += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, dp(4), 0, dp(4));
            for (int j = 0; j < 2 && (i + j) < items.length; j++) {
                final SoundboardManager.SfxItem item = items[i + j];
                String label = item.icon + " " + item.name + (item.isCustomSlot ? "\n(长按导入)" : "");
                Button pad = makeActionBtn(label, item.color, v -> {
                    VoiceChangerService svc = VoiceChangerService.getInstance();
                    if (svc != null) svc.triggerSfxEverywhere(item.id, 1.0f);
                    else NativeVoiceEngine.sendDaemonSfx(item.id, 1.0f);
                });
                pad.setPadding(dp(8), dp(12), dp(8), dp(12));
                if (item.isCustomSlot) {
                    pad.setOnLongClickListener(v -> {
                        launchPicker(REQ_IMPORT_SFX_BASE + item.id, "audio/*");
                        return true;
                    });
                }
                addWeighted(row, pad, 1f, j == 0 ? dp(8) : 0);
            }
            cSfx.addView(row);
        }

        Button stopAll = makeActionBtn("⏹ 一键停止所有正在播放的音效", 0xFF991B1B, v -> {
            Intent i = new Intent(this, VoiceChangerService.class);
            i.setAction(VoiceChangerService.ACTION_STOP_SFX);
            startService(i);
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(8);
        cSfx.addView(stopAll, slp);
        parent.addView(cSfx);

        // BGM Backing Track + Sidechain Ducking
        LinearLayout cBgm = makeCard(0xFF0F293A);
        cBgm.addView(makeCardHeader("🎵 BGM 伴奏混音台 & 主播级智能闪避 (Ducking)"));
        TextView bgmTip = new TextView(this);
        bgmTip.setText("导入本地 MP3/WAV/M4A 伴奏后直接混入麦克风；开启智能闪避后，你一开口说话伴奏自动压低，停顿自动回升！");
        bgmTip.setTextColor(TEXT_SUB);
        bgmTip.setTextSize(12f);
        bgmTip.setPadding(0, 0, 0, dp(8));
        cBgm.addView(bgmTip);

        LinearLayout bgmRow = new LinearLayout(this);
        bgmRow.setOrientation(LinearLayout.HORIZONTAL);
        addWeighted(bgmRow, makeActionBtn("📂 导入本地 BGM", 0xFF0284C7, v -> launchPicker(REQ_IMPORT_BGM, "audio/*")), 1f, dp(8));
        addWeighted(bgmRow, makeActionBtn(cfg.bgmPlaying ? "⏸ 暂停伴奏" : "▶️ 播放伴奏", 0xFF10B981, v -> {
            Intent i = new Intent(this, VoiceChangerService.class);
            i.setAction(VoiceChangerService.ACTION_BGM_TOGGLE);
            startService(i);
            cfg.bgmPlaying = !cfg.bgmPlaying;
            selectTab(3);
        }), 1f, 0);
        cBgm.addView(bgmRow);

        cBgm.addView(makeSliderRow("BGM 伴奏音量", cfg.bgmVolume, 0f, 1f, "%.0f%%", 100f, val -> {
            cfg.bgmVolume = val;
            commitConfig();
        }));
        cBgm.addView(makeSwitchRow("循环播放 BGM", cfg.bgmLoop, checked -> {
            cfg.bgmLoop = checked;
            commitConfig();
        }));
        cBgm.addView(makeSwitchRow("开启语音闪避 (Sidechain Ducking)", cfg.bgmDuckingEnabled, checked -> {
            cfg.bgmDuckingEnabled = checked;
            commitConfig();
        }));
        cBgm.addView(makeSliderRow("闪避压低深度", cfg.bgmDuckingDepth, 0f, 0.95f, "%.0f%%", 100f, val -> {
            cfg.bgmDuckingDepth = val;
            commitConfig();
        }));
        parent.addView(cBgm);
    }

    // ==================== TAB 5: SYSTEM & ZYGISK ====================
    private void buildSystemTab(LinearLayout parent) {
        LinearLayout cEnv = makeCard(0xFF132238);
        cEnv.addView(makeCardHeader("🛡️ Root / Zygisk / LSPosed 底层引擎诊断"));

        systemEnvLabel = new TextView(this);
        systemEnvLabel.setTextColor(TEXT_PRIMARY);
        systemEnvLabel.setTextSize(12.5f);
        systemEnvLabel.setText("正在探测 Magisk / KernelSU / APatch 与 belial_audiod 守护进程状态...");
        cEnv.addView(systemEnvLabel);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(10), 0, 0);
        addWeighted(row, makeActionBtn("🔄 刷新诊断", 0xFF0284C7, v -> probeSystemEnvAsync()), 1f, dp(6));
        addWeighted(row, makeActionBtn("🚀 重启守护进程", 0xFF10B981, v -> {
            Toast.makeText(this, "正在通过 Root 拉起 belial_audiod...", Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                boolean ok = RootShellManager.restartDaemon();
                if (ok) NativeVoiceEngine.pushConfigToDaemon(cfg);
                uiHandler.post(() -> {
                    Toast.makeText(this, ok ? "belial_audiod 已上线！" : "未检测到 Zygisk 模块二进制，请先刷入模块 ZIP",
                        Toast.LENGTH_LONG).show();
                    probeSystemEnvAsync();
                });
            }).start();
        }), 1f, 0);
        cEnv.addView(row);

        cEnv.addView(makeSwitchRow("Root JSON 兼容镜像（旧版/隔离环境兜底）",
            VoiceConfigManager.isRootMirrorEnabled(this), checked -> {
                VoiceConfigManager.setRootMirrorEnabled(this, checked);
                commitConfig();
            }));
        parent.addView(cEnv);

        // Zygisk Native Hook Scope Editor
        LinearLayout cScope = makeCard(0xFF1A2234);
        cScope.addView(makeCardHeader("🎯 Zygisk Native 劫持作用域（AAudio / Oboe / Native AudioRecord）"));
        TextView tip = new TextView(this);
        tip.setText("每行一个目标应用包名，或填 * 匹配全部用户 App（修改后重启目标游戏/App生效）：");
        tip.setTextColor(TEXT_SUB);
        tip.setTextSize(11.5f);
        tip.setPadding(0, 0, 0, dp(6));
        cScope.addView(tip);

        EditText scopeEdit = new EditText(this);
        scopeEdit.setText(VoiceConfigManager.getZygiskScopeList(this));
        scopeEdit.setTextColor(TEXT_PRIMARY);
        scopeEdit.setTextSize(12f);
        scopeEdit.setBackgroundColor(0xFF090C14);
        scopeEdit.setPadding(dp(10), dp(8), dp(10), dp(8));
        scopeEdit.setMinLines(5);
        cScope.addView(scopeEdit);

        Button saveScope = makeActionBtn("💾 写入 /data/adb/belial_voice/scope.list", 0xFF7C3AED, v -> {
            VoiceConfigManager.saveZygiskScopeList(this, scopeEdit.getText().toString());
            Toast.makeText(this, "Zygisk 作用域已同步！重启对应 App 即可生效", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        cScope.addView(saveScope, lp);
        parent.addView(cScope);

        probeSystemEnvAsync();
    }

    private void probeSystemEnvAsync() {
        new Thread(() -> {
            RootShellManager.EnvStatus st = RootShellManager.probeEnvironment();
            boolean xsp = VoiceConfigManager.isXSharedPrefsActive(this);
            StringBuilder sb = new StringBuilder();
            sb.append("• C++17 原生引擎库: ").append(st.nativeEngineLoaded ? "✅ 已加载 (ARM64 NEON)" : "❌ 未加载 (" + NativeVoiceEngine.getLoadError() + ")").append('\n');
            sb.append("• Root 权限框架: ").append(st.hasRoot ? "✅ " + st.rootProvider : "❌ 未授权").append(" (SELinux: ").append(st.selinuxMode).append(")\n");
            sb.append("• Zygisk 模块 ZIP: ").append(st.zygiskModuleInstalled ? "✅ 已刷入 (/data/adb/modules/belial_voicechanger)" : "⚠️ 未刷入（当前仅走 LSPosed Java/JNI 层）").append('\n');
            sb.append("• belial_audiod 守护进程: ").append(st.daemonRunning ? "✅ 在线运行中（全系统 Native 通吃）" : "⚪ 未运行").append('\n');
            sb.append("• LSPosed XSharedPreferences: ").append(xsp ? "✅ 已激活 (SELinux 安全跨进程)" : "⚠️ 未激活（请在 LSPosed 勾选本模块）");
            final String text = sb.toString();
            uiHandler.post(() -> {
                if (systemEnvLabel != null) systemEnvLabel.setText(text);
            });
        }, "BelialEnvProbe").start();
    }

    // ==================== FILE PICKER RESULTS ====================
    private void launchPicker(int reqCode, String mime) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(mime);
        startActivityForResult(i, reqCode);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();

        if (requestCode == REQ_IMPORT_ONNX_MODEL || requestCode == REQ_IMPORT_ONNX_ENCODER) {
            Toast.makeText(this, "正在导入 ONNX 模型...", Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                try {
                    File imported = AiModelManager.importModelFromUri(this, uri);
                    uiHandler.post(() -> {
                        if (requestCode == REQ_IMPORT_ONNX_MODEL) {
                            cfg.aiModelPath = imported.getAbsolutePath();
                            if (cfg.engineCore == VoiceConfig.CORE_DSP_PRO) cfg.engineCore = VoiceConfig.CORE_HYBRID;
                        } else {
                            cfg.aiEncoderPath = imported.getAbsolutePath();
                        }
                        commitConfig();
                        VoiceChangerService svc = VoiceChangerService.getInstance();
                        String res = svc != null ? svc.loadAiEverywhere(cfg.aiModelPath, cfg.aiEncoderPath) : "OK";
                        Toast.makeText(this, "导入成功: " + imported.getName() + " (" + res + ")", Toast.LENGTH_LONG).show();
                        selectTab(2);
                    });
                } catch (Throwable t) {
                    uiHandler.post(() -> Toast.makeText(this, "导入失败: " + t.getMessage(), Toast.LENGTH_LONG).show());
                }
            }).start();
        } else if (requestCode == REQ_IMPORT_BGM) {
            Toast.makeText(this, "正在解码 BGM 伴奏...", Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                try {
                    SoundboardManager.DecodedPcm pcm = SoundboardManager.decodeAudioToMonoPcm16(this, uri, 180);
                    VoiceChangerService svc = VoiceChangerService.getInstance();
                    if (svc != null) svc.loadBgmEverywhere(pcm.monoPcm16, pcm.sampleRate);
                    uiHandler.post(() -> Toast.makeText(this,
                        String.format("BGM 已载入（%.1f 秒, %dHz），点击播放即可混入麦克风！",
                            pcm.monoPcm16.length / (float) pcm.sampleRate, pcm.sampleRate),
                        Toast.LENGTH_LONG).show());
                } catch (Throwable t) {
                    uiHandler.post(() -> Toast.makeText(this, "BGM 解码失败: " + t.getMessage(), Toast.LENGTH_LONG).show());
                }
            }).start();
        } else if (requestCode >= REQ_IMPORT_SFX_BASE && requestCode < REQ_IMPORT_SFX_BASE + 12) {
            final int slotId = requestCode - REQ_IMPORT_SFX_BASE;
            Toast.makeText(this, "正在解码自定义音效...", Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                try {
                    SoundboardManager.DecodedPcm pcm = SoundboardManager.decodeAudioToMonoPcm16(this, uri, 15);
                    VoiceChangerService svc = VoiceChangerService.getInstance();
                    if (svc != null) svc.loadCustomSfxEverywhere(slotId, pcm.toFloats(), pcm.sampleRate);
                    uiHandler.post(() -> Toast.makeText(this, "自定义音效已注入槽位 " + (slotId - 7) + "！",
                        Toast.LENGTH_SHORT).show());
                } catch (Throwable t) {
                    uiHandler.post(() -> Toast.makeText(this, "音效解码失败: " + t.getMessage(), Toast.LENGTH_LONG).show());
                }
            }).start();
        }
    }

    // ==================== DIALOGS & HELPERS ====================
    private void showSavePresetDialog() {
        EditText et = new EditText(this);
        et.setHint("输入预设名称（例如：我的专属电音）");
        et.setText(cfg.presetName);
        new AlertDialog.Builder(this)
            .setTitle("保存当前声卡配方")
            .setView(et)
            .setPositiveButton("保存", (d, w) -> {
                String name = et.getText().toString().trim();
                if (!name.isEmpty()) {
                    cfg.presetName = name;
                    VoiceConfigManager.saveCustomPreset(this, cfg);
                    commitConfig();
                    selectTab(0);
                    Toast.makeText(this, "已保存预设: " + name, Toast.LENGTH_SHORT).show();
                }
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private void showImportJsonDialog() {
        EditText et = new EditText(this);
        et.setHint("粘贴 Belial Studio Pro JSON 预设字符串");
        et.setMinLines(4);
        new AlertDialog.Builder(this)
            .setTitle("导入 JSON 声卡预设")
            .setView(et)
            .setPositiveButton("导入并应用", (d, w) -> {
                String raw = et.getText().toString().trim();
                if (!raw.isEmpty()) {
                    cfg = VoiceConfig.fromJson(raw);
                    VoiceConfigManager.saveCustomPreset(this, cfg);
                    commitConfig();
                    selectTab(0);
                    Toast.makeText(this, "已导入并应用: " + cfg.presetName, Toast.LENGTH_SHORT).show();
                }
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private void commitConfig() {
        VoiceConfigManager.saveAndSync(this, cfg);
        VoiceChangerService svc = VoiceChangerService.getInstance();
        if (svc != null) svc.syncConfigNow();
    }

    private void refreshQuickButtons() {
        if (monitorQuickBtn != null) {
            boolean mon = VoiceChangerService.isMonitorRunning();
            monitorQuickBtn.setText(mon ? "🎧 停止耳返" : "🎧 实时耳返");
            tintButton(monitorQuickBtn, mon ? ACCENT_PINK : 0xFF0284C7);
        }
        if (hudQuickBtn != null) {
            boolean hud = VoiceChangerService.isHudVisible();
            hudQuickBtn.setText(hud ? "🎮 隐藏 HUD" : "🎮 游戏 HUD");
            tintButton(hudQuickBtn, hud ? 0xFF0EA5E9 : 0xFF7C3AED);
        }
        if (muteQuickBtn != null) {
            muteQuickBtn.setText(cfg.micMuted ? "🔇 已闭麦" : "🎙️ 开麦中");
            tintButton(muteQuickBtn, cfg.micMuted ? ACCENT_PINK : 0xFF16A34A);
        }
    }

    private LinearLayout makeCard(int borderColor) {
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setPadding(dp(14), dp(12), dp(14), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(BG_CARD);
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), borderColor);
        ll.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        ll.setLayoutParams(lp);
        return ll;
    }

    private TextView makeSectionTitle(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(ACCENT_CYAN);
        tv.setTextSize(13f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(2), dp(6), dp(2), dp(8));
        return tv;
    }

    private TextView makeCardHeader(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(TEXT_PRIMARY);
        tv.setTextSize(14f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(0, 0, 0, dp(8));
        return tv;
    }

    private Button makeActionBtn(String text, int color, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setTextSize(11.5f);
        b.setAllCaps(false);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(8), dp(9), dp(8), dp(9));
        tintButton(b, color);
        b.setOnClickListener(click);
        return b;
    }

    private void tintButton(Button b, int color) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(dp(10));
        b.setBackground(gd);
    }

    private void addWeighted(LinearLayout row, View child, float weight, int rightMarginPx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight);
        lp.rightMargin = rightMarginPx;
        row.addView(child, lp);
    }

    private interface BoolCallback { void onChange(boolean v); }
    private interface FloatCallback { void onChange(float v); }
    private interface IntCallback { void onChange(int v); }

    private View makeSwitchRow(String label, boolean initial, BoolCallback cb) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(4), 0, dp(4));
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(TEXT_PRIMARY);
        tv.setTextSize(13f);
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Switch sw = new Switch(this);
        sw.setChecked(initial);
        sw.setOnCheckedChangeListener((b, c) -> cb.onChange(c));
        row.addView(sw);
        return row;
    }

    private View makeSliderRow(String label, float value, float min, float max,
                               String fmt, float displayScale, FloatCallback cb) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(4), 0, dp(4));

        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        TextView name = new TextView(this);
        name.setText(label);
        name.setTextColor(TEXT_SUB);
        name.setTextSize(12f);
        hdr.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView valTv = new TextView(this);
        valTv.setText(String.format(fmt, value * displayScale));
        valTv.setTextColor(ACCENT_CYAN);
        valTv.setTextSize(12f);
        valTv.setTypeface(Typeface.DEFAULT_BOLD);
        hdr.addView(valTv);
        box.addView(hdr);

        SeekBar sb = new SeekBar(this);
        sb.setMax(1000);
        int prog = Math.round(((value - min) / Math.max(1e-5f, max - min)) * 1000f);
        sb.setProgress(Math.max(0, Math.min(1000, prog)));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int p, boolean fromUser) {
                if (!fromUser) return;
                float v = min + (p / 1000f) * (max - min);
                valTv.setText(String.format(fmt, v * displayScale));
                cb.onChange(v);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        box.addView(sb);
        return box;
    }

    private View makeChipSelector(String label, String[] options, int selected, IntCallback cb) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(4), 0, dp(6));

        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(TEXT_SUB);
        tv.setTextSize(12f);
        tv.setPadding(0, 0, 0, dp(4));
        box.addView(tv);

        // Wrap into rows of 4 chips
        for (int start = 0; start < options.length; start += 4) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, dp(2), 0, dp(2));
            for (int j = 0; j < 4 && (start + j) < options.length; j++) {
                final int idx = start + j;
                boolean isSel = (idx == selected);
                Button chip = makeActionBtn(options[idx], isSel ? 0xFF0EA5E9 : BG_CARD_ALT, v -> {
                    cb.onChange(idx);
                    selectTab(currentTab);
                });
                chip.setTextSize(11f);
                addWeighted(row, chip, 1f, j < 3 ? dp(4) : 0);
            }
            box.addView(row);
        }
        return box;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
