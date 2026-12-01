package com.belial.voicechanger.dsp;

import com.belial.voicechanger.config.VoiceConfig;

/**
 * Lightweight pure-Java fallback DSP engine used only when a sandboxed target process
 * cannot reach belial_audiod AND cannot load libbelial_engine.so.
 * Handles basic pitch shift, mic mute, and Duixian loudness overdrive safely with zero dependencies.
 */
public class VoiceDspEngine {

    private int sampleRate = 48000;
    private int channels = 1;
    private float[] ring = new float[8192];
    private int writePos = 0;
    private double readPos = 0.0;
    private float agcEnv = 0.05f;
    private float humPhase = 0.0f;
    private int rng = 0x12345678;

    public void setFormat(int sampleRate, int channels) {
        if (sampleRate > 0) this.sampleRate = sampleRate;
        this.channels = channels >= 2 ? 2 : 1;
    }

    public void reset() {
        java.util.Arrays.fill(ring, 0f);
        writePos = 0;
        readPos = 0.0;
        agcEnv = 0.05f;
        humPhase = 0.0f;
    }

    public void processShorts(short[] data, int offset, int length, VoiceConfig cfg) {
        if (data == null || length <= 0 || cfg == null || !cfg.enabled) return;
        int end = Math.min(data.length, offset + length);
        if (cfg.micMuted) {
            for (int i = offset; i < end; i++) data[i] = 0;
            return;
        }
        int step = channels == 2 ? 2 : 1;
        float pitchRatio = (float) Math.pow(2.0, cfg.pitchSemitones / 12.0);
        boolean doPitch = Math.abs(cfg.pitchSemitones) > 0.1f;
        boolean doDuixian = cfg.funFxType == VoiceConfig.FX_DUIXIAN_PRO;
        float outGain = (float) Math.pow(10.0, cfg.outputGainDb / 20.0);

        for (int i = offset; i + step - 1 < end; i += step) {
            float x = (step == 2)
                ? ((data[i] + data[i + 1]) * 0.5f / 32768.0f)
                : (data[i] / 32768.0f);

            if (doPitch) {
                ring[writePos] = x;
                int mask = ring.length - 1;
                int i0 = ((int) readPos) & mask;
                int i1 = (i0 + 1) & mask;
                float frac = (float) (readPos - Math.floor(readPos));
                x = ring[i0] * (1f - frac) + ring[i1] * frac;
                writePos = (writePos + 1) & mask;
                readPos += pitchRatio;
                if (readPos >= ring.length) readPos -= ring.length;
            }

            if (doDuixian) {
                float a = Math.abs(x);
                agcEnv += (a > agcEnv ? 0.01f : 0.0008f) * (a - agcEnv);
                float g = Math.min(6.5f, (0.48f + 0.3f * cfg.duixianLoudness) / (agcEnv + 0.025f));
                humPhase += (float) (2.0 * Math.PI * 50.0 / sampleRate);
                if (humPhase > 6.2831853f) humPhase -= 6.2831853f;
                rng ^= rng << 13; rng ^= rng >>> 17; rng ^= rng << 5;
                float nz = (rng * 4.6566e-10f) * 0.04f * cfg.duixianGrit;
                x = (float) Math.tanh((x * g + nz + 0.015f * cfg.duixianGrit * Math.sin(humPhase)) * 2.2f);
            }

            x *= outGain;
            if (Float.isNaN(x) || Float.isInfinite(x)) x = 0f;
            int pcm = Math.max(-32768, Math.min(32767, Math.round(Math.max(-0.965f, Math.min(0.965f, x)) * 32767f)));
            short out = (short) pcm;
            data[i] = out;
            if (step == 2) data[i + 1] = out;
        }
    }

    public void processFloats(float[] data, int offset, int length, VoiceConfig cfg) {
        if (data == null || length <= 0 || cfg == null || !cfg.enabled) return;
        short[] tmp = new short[length];
        for (int i = 0; i < length && offset + i < data.length; i++) {
            float v = Math.max(-1f, Math.min(1f, data[offset + i]));
            tmp[i] = (short) Math.round(v * 32767f);
        }
        processShorts(tmp, 0, length, cfg);
        for (int i = 0; i < length && offset + i < data.length; i++) {
            data[offset + i] = tmp[i] / 32768f;
        }
    }
}
