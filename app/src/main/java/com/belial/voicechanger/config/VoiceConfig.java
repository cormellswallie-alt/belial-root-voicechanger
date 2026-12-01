package com.belial.voicechanger.config;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Full v6.0 Studio Pro audio rack & AI neural voice conversion configuration.
 * Serializes cleanly to/from JSON (for LSPosed XSharedPreferences, preset sharing, and UI state)
 * and packs deterministically into int[]/float[] arrays for zero-overhead JNI & Daemon IPC transport.
 */
public class VoiceConfig {

    // Engine core modes (matches belial::EngineCore)
    public static final int CORE_DSP_PRO = 0;
    public static final int CORE_AI_ONNX = 1;
    public static final int CORE_HYBRID = 2;

    // Fun FX types (matches belial::FunFxType)
    public static final int FX_NONE = 0;
    public static final int FX_DUIXIAN_PRO = 1;
    public static final int FX_WALKIE_TALKIE = 2;
    public static final int FX_ROBOT_CYBER = 3;
    public static final int FX_MEGAPHONE = 4;
    public static final int FX_DEMON_CHORUS = 5;
    public static final int FX_ECHO_CHAMBER = 6;

    // Reverb presets (matches belial::ReverbPreset)
    public static final int REVERB_OFF = 0;
    public static final int REVERB_STUDIO = 1;
    public static final int REVERB_BATHROOM = 2;
    public static final int REVERB_KTV = 3;
    public static final int REVERB_CONCERT = 4;

    // AutoTune scales (matches belial::AutoTuneScale)
    public static final int SCALE_CHROMATIC = 0;
    public static final int SCALE_C_MAJOR = 1;
    public static final int SCALE_A_MINOR = 2;
    public static final int SCALE_PENTATONIC = 3;

    public String presetName = "自然御姐 (共振峰解耦)";

    public boolean enabled = true;
    public boolean micMuted = false;
    public int engineCore = CORE_DSP_PRO;

    // Pre-conditioning: Spectral Denoiser + VAD
    public boolean denoiseEnabled = true;
    public float denoiseStrength = 0.65f;
    public boolean vadGateEnabled = true;
    public float vadThresholdDb = -46.0f;

    // Pitch & Formant Decoupled Vocoder
    public float pitchSemitones = 0.0f;
    public float formantSemitones = 0.0f;
    public float dryWetMix = 1.0f;

    // AutoTune
    public boolean autoTuneEnabled = false;
    public int autoTuneScale = SCALE_C_MAJOR;
    public float autoTuneStrength = 0.85f;

    // Studio Rack: 3-Band EQ & OTT Dynamics
    public boolean eqEnabled = true;
    public float eqLowGainDb = 0.0f;
    public float eqMidGainDb = 1.5f;
    public float eqHighGainDb = 1.0f;
    public boolean ottEnabled = true;
    public float ottAmount = 0.35f;

    // Fun FX & Duixian 2.0 (Shout-Triggered)
    public int funFxType = FX_NONE;
    public float duixianLoudness = 0.85f;
    public float duixianGrit = 0.65f;
    public float duixianShoutSens = 0.55f;
    public float funFxIntensity = 0.70f;

    // Spatial FDN Reverb
    public int reverbPreset = REVERB_OFF;
    public float reverbWet = 0.22f;

    // Soundboard & BGM Ducking
    public float sfxVolume = 0.85f;
    public float bgmVolume = 0.35f;
    public boolean bgmPlaying = false;
    public boolean bgmLoop = true;
    public boolean bgmDuckingEnabled = true;
    public float bgmDuckingDepth = 0.72f;

    // Master output gain
    public float outputGainDb = 0.0f;

    // ONNX AI Neural VC
    public float aiPitchShift = 0.0f;
    public int aiBlockMs = 160;
    public boolean aiUseNnapi = false;
    public String aiModelPath = "";
    public String aiEncoderPath = "";

    public VoiceConfig copy() {
        return fromJson(toJson());
    }

    public void sanitize() {
        if (engineCore < 0 || engineCore > 2) engineCore = CORE_DSP_PRO;
        denoiseStrength = clamp(denoiseStrength, 0f, 1f);
        vadThresholdDb = clamp(vadThresholdDb, -70f, -15f);
        pitchSemitones = clamp(pitchSemitones, -12f, 12f);
        formantSemitones = clamp(formantSemitones, -8f, 8f);
        dryWetMix = clamp(dryWetMix, 0f, 1f);
        if (autoTuneScale < 0 || autoTuneScale > 3) autoTuneScale = SCALE_C_MAJOR;
        autoTuneStrength = clamp(autoTuneStrength, 0f, 1f);
        eqLowGainDb = clamp(eqLowGainDb, -12f, 12f);
        eqMidGainDb = clamp(eqMidGainDb, -12f, 12f);
        eqHighGainDb = clamp(eqHighGainDb, -12f, 12f);
        ottAmount = clamp(ottAmount, 0f, 1f);
        if (funFxType < 0 || funFxType > 6) funFxType = FX_NONE;
        duixianLoudness = clamp(duixianLoudness, 0f, 1f);
        duixianGrit = clamp(duixianGrit, 0f, 1f);
        duixianShoutSens = clamp(duixianShoutSens, 0f, 1f);
        funFxIntensity = clamp(funFxIntensity, 0f, 1f);
        if (reverbPreset < 0 || reverbPreset > 4) reverbPreset = REVERB_OFF;
        reverbWet = clamp(reverbWet, 0f, 0.85f);
        sfxVolume = clamp(sfxVolume, 0f, 1.5f);
        bgmVolume = clamp(bgmVolume, 0f, 1f);
        bgmDuckingDepth = clamp(bgmDuckingDepth, 0f, 0.95f);
        outputGainDb = clamp(outputGainDb, -12f, 18f);
        aiPitchShift = clamp(aiPitchShift, -12f, 12f);
        aiBlockMs = Math.max(60, Math.min(400, aiBlockMs));
        if (aiModelPath == null) aiModelPath = "";
        if (aiEncoderPath == null) aiEncoderPath = "";
        if (presetName == null) presetName = "自定义预设";
    }

    public int[] toNativeInts() {
        sanitize();
        return new int[]{
            enabled ? 1 : 0,
            micMuted ? 1 : 0,
            engineCore,
            denoiseEnabled ? 1 : 0,
            vadGateEnabled ? 1 : 0,
            autoTuneEnabled ? 1 : 0,
            autoTuneScale,
            eqEnabled ? 1 : 0,
            ottEnabled ? 1 : 0,
            funFxType,
            reverbPreset,
            bgmPlaying ? 1 : 0,
            bgmLoop ? 1 : 0,
            bgmDuckingEnabled ? 1 : 0,
            aiBlockMs
        };
    }

    public float[] toNativeFloats() {
        sanitize();
        return new float[]{
            denoiseStrength,
            vadThresholdDb,
            pitchSemitones,
            formantSemitones,
            dryWetMix,
            autoTuneStrength,
            eqLowGainDb,
            eqMidGainDb,
            eqHighGainDb,
            ottAmount,
            duixianLoudness,
            duixianGrit,
            duixianShoutSens,
            funFxIntensity,
            reverbWet,
            sfxVolume,
            bgmVolume,
            bgmDuckingDepth,
            outputGainDb,
            aiPitchShift
        };
    }

    public String toJson() {
        sanitize();
        try {
            JSONObject o = new JSONObject();
            o.put("presetName", presetName);
            o.put("enabled", enabled);
            o.put("micMuted", micMuted);
            o.put("engineCore", engineCore);
            o.put("denoiseEnabled", denoiseEnabled);
            o.put("denoiseStrength", denoiseStrength);
            o.put("vadGateEnabled", vadGateEnabled);
            o.put("vadThresholdDb", vadThresholdDb);
            o.put("pitchSemitones", pitchSemitones);
            o.put("formantSemitones", formantSemitones);
            o.put("dryWetMix", dryWetMix);
            o.put("autoTuneEnabled", autoTuneEnabled);
            o.put("autoTuneScale", autoTuneScale);
            o.put("autoTuneStrength", autoTuneStrength);
            o.put("eqEnabled", eqEnabled);
            o.put("eqLowGainDb", eqLowGainDb);
            o.put("eqMidGainDb", eqMidGainDb);
            o.put("eqHighGainDb", eqHighGainDb);
            o.put("ottEnabled", ottEnabled);
            o.put("ottAmount", ottAmount);
            o.put("funFxType", funFxType);
            o.put("duixianLoudness", duixianLoudness);
            o.put("duixianGrit", duixianGrit);
            o.put("duixianShoutSens", duixianShoutSens);
            o.put("funFxIntensity", funFxIntensity);
            o.put("reverbPreset", reverbPreset);
            o.put("reverbWet", reverbWet);
            o.put("sfxVolume", sfxVolume);
            o.put("bgmVolume", bgmVolume);
            o.put("bgmPlaying", bgmPlaying);
            o.put("bgmLoop", bgmLoop);
            o.put("bgmDuckingEnabled", bgmDuckingEnabled);
            o.put("bgmDuckingDepth", bgmDuckingDepth);
            o.put("outputGainDb", outputGainDb);
            o.put("aiPitchShift", aiPitchShift);
            o.put("aiBlockMs", aiBlockMs);
            o.put("aiUseNnapi", aiUseNnapi);
            o.put("aiModelPath", aiModelPath);
            o.put("aiEncoderPath", aiEncoderPath);
            return o.toString();
        } catch (Throwable t) {
            return "{}";
        }
    }

    public static VoiceConfig fromJson(String json) {
        VoiceConfig c = new VoiceConfig();
        if (json == null || json.trim().isEmpty()) return c;
        try {
            JSONObject o = new JSONObject(json);
            c.presetName = o.optString("presetName", c.presetName);
            c.enabled = o.optBoolean("enabled", c.enabled);
            c.micMuted = o.optBoolean("micMuted", c.micMuted);
            c.engineCore = o.optInt("engineCore", c.engineCore);
            c.denoiseEnabled = o.optBoolean("denoiseEnabled", c.denoiseEnabled);
            c.denoiseStrength = (float) o.optDouble("denoiseStrength", c.denoiseStrength);
            c.vadGateEnabled = o.optBoolean("vadGateEnabled", c.vadGateEnabled);
            c.vadThresholdDb = (float) o.optDouble("vadThresholdDb", c.vadThresholdDb);
            c.pitchSemitones = (float) o.optDouble("pitchSemitones", c.pitchSemitones);
            c.formantSemitones = (float) o.optDouble("formantSemitones", c.formantSemitones);
            c.dryWetMix = (float) o.optDouble("dryWetMix", c.dryWetMix);
            c.autoTuneEnabled = o.optBoolean("autoTuneEnabled", c.autoTuneEnabled);
            c.autoTuneScale = o.optInt("autoTuneScale", c.autoTuneScale);
            c.autoTuneStrength = (float) o.optDouble("autoTuneStrength", c.autoTuneStrength);
            c.eqEnabled = o.optBoolean("eqEnabled", c.eqEnabled);
            c.eqLowGainDb = (float) o.optDouble("eqLowGainDb", c.eqLowGainDb);
            c.eqMidGainDb = (float) o.optDouble("eqMidGainDb", c.eqMidGainDb);
            c.eqHighGainDb = (float) o.optDouble("eqHighGainDb", c.eqHighGainDb);
            c.ottEnabled = o.optBoolean("ottEnabled", c.ottEnabled);
            c.ottAmount = (float) o.optDouble("ottAmount", c.ottAmount);
            c.funFxType = o.optInt("funFxType", c.funFxType);
            c.duixianLoudness = (float) o.optDouble("duixianLoudness", c.duixianLoudness);
            c.duixianGrit = (float) o.optDouble("duixianGrit", c.duixianGrit);
            c.duixianShoutSens = (float) o.optDouble("duixianShoutSens", c.duixianShoutSens);
            c.funFxIntensity = (float) o.optDouble("funFxIntensity", c.funFxIntensity);
            c.reverbPreset = o.optInt("reverbPreset", c.reverbPreset);
            c.reverbWet = (float) o.optDouble("reverbWet", c.reverbWet);
            c.sfxVolume = (float) o.optDouble("sfxVolume", c.sfxVolume);
            c.bgmVolume = (float) o.optDouble("bgmVolume", c.bgmVolume);
            c.bgmPlaying = o.optBoolean("bgmPlaying", c.bgmPlaying);
            c.bgmLoop = o.optBoolean("bgmLoop", c.bgmLoop);
            c.bgmDuckingEnabled = o.optBoolean("bgmDuckingEnabled", c.bgmDuckingEnabled);
            c.bgmDuckingDepth = (float) o.optDouble("bgmDuckingDepth", c.bgmDuckingDepth);
            c.outputGainDb = (float) o.optDouble("outputGainDb", c.outputGainDb);
            c.aiPitchShift = (float) o.optDouble("aiPitchShift", c.aiPitchShift);
            c.aiBlockMs = o.optInt("aiBlockMs", c.aiBlockMs);
            c.aiUseNnapi = o.optBoolean("aiUseNnapi", c.aiUseNnapi);
            c.aiModelPath = o.optString("aiModelPath", c.aiModelPath);
            c.aiEncoderPath = o.optString("aiEncoderPath", c.aiEncoderPath);
            c.sanitize();
        } catch (Throwable ignored) {
        }
        return c;
    }

    public static class PresetEntry {
        public final String id;
        public final String badge;
        public final String title;
        public final String subtitle;
        public final int accentColor;
        public final VoiceConfig config;

        public PresetEntry(String id, String badge, String title, String subtitle, int accentColor, VoiceConfig config) {
            this.id = id;
            this.badge = badge;
            this.title = title;
            this.subtitle = subtitle;
            this.accentColor = accentColor;
            this.config = config;
        }
    }

    public static List<PresetEntry> getBuiltinPresets() {
        List<PresetEntry> list = new ArrayList<>();

        // 1. Duixian 2.0 Pro (Shout-triggered)
        VoiceConfig dx = new VoiceConfig();
        dx.presetName = "暴走对线 2.0 (怒吼触发)";
        dx.denoiseEnabled = false;
        dx.vadGateEnabled = false;
        dx.funFxType = FX_DUIXIAN_PRO;
        dx.duixianLoudness = 0.92f;
        dx.duixianGrit = 0.68f;
        dx.duixianShoutSens = 0.65f;
        dx.eqMidGainDb = 4.0f;
        dx.ottAmount = 0.55f;
        dx.outputGainDb = 2.0f;
        list.add(new PresetEntry("duixian_pro", "🔥 热门", "暴走对线 2.0",
            "动态怒吼爆麦 · 平时字字清晰，一吼电流撕裂拉满压迫感", 0xFFFF2E63, dx));

        // 2. Natural Yujie (Formant decoupled)
        VoiceConfig yujie = new VoiceConfig();
        yujie.presetName = "丝滑御姐 (共振峰解耦)";
        yujie.pitchSemitones = 5.2f;
        yujie.formantSemitones = 2.6f;
        yujie.denoiseEnabled = true;
        yujie.denoiseStrength = 0.72f;
        yujie.eqLowGainDb = -1.5f;
        yujie.eqMidGainDb = 2.0f;
        yujie.eqHighGainDb = 2.5f;
        yujie.ottAmount = 0.40f;
        yujie.reverbPreset = REVERB_STUDIO;
        yujie.reverbWet = 0.14f;
        list.add(new PresetEntry("yujie_pro", "👩 社交", "丝滑御姐音",
            "Pitch +5.2 / Formant +2.6 解耦 · 拒绝花栗鼠尖嗓", 0xFFE040FB, yujie));

        // 3. Cute Loli
        VoiceConfig loli = new VoiceConfig();
        loli.presetName = "甜美萌妹 / 萝莉";
        loli.pitchSemitones = 7.4f;
        loli.formantSemitones = 4.1f;
        loli.denoiseEnabled = true;
        loli.denoiseStrength = 0.75f;
        loli.eqLowGainDb = -3.0f;
        loli.eqHighGainDb = 3.5f;
        loli.ottAmount = 0.35f;
        loli.reverbPreset = REVERB_STUDIO;
        loli.reverbWet = 0.12f;
        list.add(new PresetEntry("loli_pro", "🎀 社交", "甜美萝莉音",
            "Pitch +7.4 / Formant +4.1 声道缩短 · 甜润清脆不刺耳", 0xFFFF80AB, loli));

        // 4. Deep Magnetic Uncle / Belial
        VoiceConfig uncle = new VoiceConfig();
        uncle.presetName = "低沉磁感大叔 / 贝利亚";
        uncle.pitchSemitones = -5.5f;
        uncle.formantSemitones = -2.8f;
        uncle.eqLowGainDb = 4.0f;
        uncle.eqMidGainDb = 1.5f;
        uncle.ottAmount = 0.45f;
        uncle.reverbPreset = REVERB_STUDIO;
        uncle.reverbWet = 0.18f;
        list.add(new PresetEntry("uncle_pro", "🦁 磁性", "低沉大叔 / 贝利亚",
            "Pitch -5.5 / Formant -2.8 胸腔共鸣 · 浑厚霸气", 0xFFFF9100, uncle));

        // 5. AutoTune Rapper / KTV Singer
        VoiceConfig autotune = new VoiceConfig();
        autotune.presetName = "AutoTune 电音歌手";
        autotune.autoTuneEnabled = true;
        autotune.autoTuneScale = SCALE_C_MAJOR;
        autotune.autoTuneStrength = 0.94f;
        autotune.eqMidGainDb = 2.5f;
        autotune.eqHighGainDb = 3.0f;
        autotune.ottAmount = 0.50f;
        autotune.reverbPreset = REVERB_KTV;
        autotune.reverbWet = 0.28f;
        list.add(new PresetEntry("autotune_rap", "🎵 整活", "AutoTune 电音",
            "YIN 实时音高吸附 C 大调 + KTV 空间混响 · 说话自带电音", 0xFF00E5FF, autotune));

        // 6. Radio Broadcast Anchor
        VoiceConfig radio = new VoiceConfig();
        radio.presetName = "千元电容麦 / 电台主播";
        radio.denoiseEnabled = true;
        radio.denoiseStrength = 0.82f;
        radio.vadGateEnabled = true;
        radio.eqLowGainDb = 3.0f;
        radio.eqMidGainDb = 2.0f;
        radio.eqHighGainDb = 2.5f;
        radio.ottAmount = 0.60f;
        radio.reverbPreset = REVERB_STUDIO;
        radio.reverbWet = 0.10f;
        list.add(new PresetEntry("studio_anchor", "🎙️ 声卡", "千元电容麦主播",
            "强效降噪 + 智能门限 + OTT 饱满压限 · 拯救手机破麦", 0xFF00E676, radio));

        // 7. Tactical Walkie-Talkie
        VoiceConfig radioFx = new VoiceConfig();
        radioFx.presetName = "战术对讲机 / 无线电";
        radioFx.funFxType = FX_WALKIE_TALKIE;
        radioFx.funFxIntensity = 0.90f;
        radioFx.denoiseEnabled = false;
        list.add(new PresetEntry("walkie", "📻 整活", "战术对讲机",
            "军用频段带通 + 无线电静噪 · 吃鸡/暗区突围沉浸感拉满", 0xFFFFD740, radioFx));

        // 8. Megaphone / Bullhorn
        VoiceConfig mega = new VoiceConfig();
        mega.presetName = "广场大喇叭 / 喊麦";
        mega.funFxType = FX_MEGAPHONE;
        mega.funFxIntensity = 0.92f;
        mega.denoiseEnabled = false;
        mega.outputGainDb = 3.0f;
        list.add(new PresetEntry("megaphone", "📣 整活", "广场大喇叭",
            "2.2kHz 号角共振 + 户外反射回声 · 全场焦点", 0xFFFF6E40, mega));

        // 9. Cyber Robot
        VoiceConfig robot = new VoiceConfig();
        robot.presetName = "赛博机械人";
        robot.funFxType = FX_ROBOT_CYBER;
        robot.funFxIntensity = 0.88f;
        robot.pitchSemitones = -2.0f;
        list.add(new PresetEntry("robot", "🤖 整活", "赛博机械人",
            "65Hz 环形调制 + 金属梳状谐振 · 科幻战甲通讯感", 0xFF40C4FF, robot));

        // 10. Demon Abyss
        VoiceConfig demon = new VoiceConfig();
        demon.presetName = "深渊魔王合唱";
        demon.pitchSemitones = -7.5f;
        demon.formantSemitones = -4.0f;
        demon.funFxType = FX_DEMON_CHORUS;
        demon.funFxIntensity = 0.85f;
        demon.reverbPreset = REVERB_CONCERT;
        demon.reverbWet = 0.35f;
        list.add(new PresetEntry("demon", "👹 整活", "深渊魔王",
            "极低音 + 双 LFO 合唱 + 宏大殿堂混响 · 终极反派压场", 0xFFD500F9, demon));

        return list;
    }

    private static float clamp(float v, float lo, float hi) {
        if (Float.isNaN(v) || Float.isInfinite(v)) return lo;
        return Math.max(lo, Math.min(hi, v));
    }
}
