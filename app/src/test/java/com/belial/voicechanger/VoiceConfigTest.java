package com.belial.voicechanger;

import com.belial.voicechanger.config.VoiceConfig;
import com.belial.voicechanger.dsp.VoiceDspEngine;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

public class VoiceConfigTest {

    @Test
    public void testJsonRoundTripAndSanitize() {
        VoiceConfig c = new VoiceConfig();
        c.presetName = "测试配方";
        c.pitchSemitones = 99.0f; // should clamp to +12
        c.formantSemitones = -50.0f; // should clamp to -8
        c.duixianLoudness = 0.92f;
        c.funFxType = VoiceConfig.FX_DUIXIAN_PRO;
        c.autoTuneEnabled = true;
        c.aiBlockMs = 160;
        c.aiModelPath = "/data/local/tmp/test.onnx";

        String json = c.toJson();
        VoiceConfig parsed = VoiceConfig.fromJson(json);

        assertEquals("测试配方", parsed.presetName);
        assertEquals(12.0f, parsed.pitchSemitones, 0.001f);
        assertEquals(-8.0f, parsed.formantSemitones, 0.001f);
        assertEquals(0.92f, parsed.duixianLoudness, 0.001f);
        assertEquals(VoiceConfig.FX_DUIXIAN_PRO, parsed.funFxType);
        assertTrue(parsed.autoTuneEnabled);
        assertEquals("/data/local/tmp/test.onnx", parsed.aiModelPath);
        assertEquals(15, parsed.toNativeInts().length);
        assertEquals(20, parsed.toNativeFloats().length);
    }

    @Test
    public void testBuiltinPresetsComplete() {
        List<VoiceConfig.PresetEntry> presets = VoiceConfig.getBuiltinPresets();
        assertTrue("Expected at least 10 curated studio presets", presets.size() >= 10);
        for (VoiceConfig.PresetEntry p : presets) {
            assertNotNull(p.title);
            assertNotNull(p.config);
            p.config.sanitize();
            assertEquals(15, p.config.toNativeInts().length);
            assertEquals(20, p.config.toNativeFloats().length);
        }
    }

    @Test
    public void testJavaFallbackDspStability() {
        VoiceDspEngine dsp = new VoiceDspEngine();
        dsp.setFormat(48000, 2);
        VoiceConfig cfg = VoiceConfig.getBuiltinPresets().get(0).config.copy(); // Duixian 2.0
        short[] stereo = new short[4800 * 2];
        for (int i = 0; i < 4800; i++) {
            short v = (short) (Math.sin(2.0 * Math.PI * 180.0 * i / 48000.0) * 5000.0);
            stereo[2 * i] = v;
            stereo[2 * i + 1] = v;
        }
        dsp.processShorts(stereo, 0, stereo.length, cfg);
        int peak = 0;
        for (int i = 0; i < 4800; i++) {
            assertEquals(stereo[2 * i], stereo[2 * i + 1]);
            peak = Math.max(peak, Math.abs(stereo[2 * i]));
        }
        assertTrue("Expected boosted Duixian output", peak > 15000);
    }
}
