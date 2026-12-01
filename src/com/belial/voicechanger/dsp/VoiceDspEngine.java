package com.belial.voicechanger.dsp;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * Real-time Voice Changer DSP Engine v5.0 (Clean WSOLA + Duixian Loud Grit + Earrape Triple Engine).
 *
 * Key Upgrades in v5.0:
 *  1) Added Duixian Mode (STYLE_DUIXIAN / MODE_DUIXIAN):
 *     - Massive perceived loudness boost via fast-leveling speech AGC + asymmetric overdrive + brickwall limiter
 *     - Authentic cheap-mic electric hum/hiss + speech-coupled capsule crackle/grit
 *     - High-intelligibility vocal path (230Hz low-cut + 1.15kHz/2.35kHz presence boost + 4.8kHz post-LP)
 *       so every syllable stays loud, gritty, and clearly understandable.
 *  2) Fixed resetState() to clear ALL clean, duixian, and earrape states completely on new sessions.
 *  3) Fixed stereo (2-channel) handling and sample-rate scaling in Earrape Mode.
 *  4) Hardened Biquad Nyquist frequency clamping for 8kHz/16kHz narrowband calls.
 */
public class VoiceDspEngine {

    public static final int MODE_ORIGINAL = 0;
    public static final int MODE_BELIAL   = 1;
    public static final int MODE_YUJIE    = 2;
    public static final int MODE_MINION   = 3;
    public static final int MODE_DUIXIAN  = 4; // 原声对线麦（不变调 · 超大声带噪清晰）

    public static final int STYLE_CLEAN   = 0; // 清爽纯净模式 (QQ/微信 Silk 编码防爆音专调)
    public static final int STYLE_EARRAPE = 1; // 炸麦狂暴模式 (重度失真咆哮)
    public static final int STYLE_DUIXIAN = 2; // 暴走对线模式 (超高响度 + 电麦破音噪音 + 高清晰人声)

    // Circular buffer (16384 samples)
    private static final int BUF_SIZE = 16384;
    private static final int BUF_MASK = BUF_SIZE - 1;

    private final float[] delayBuf = new float[BUF_SIZE];
    private int writePos = 0;

    // WSOLA Dual-Grain Pointers (shared by Clean Mode & pitched Duixian Mode)
    private double fadePhase = 0.0;
    private double offsetA = 512.0;
    private double offsetB = 1024.0;
    private boolean headBJustWrapped = false;

    // Earrape Mode delay phase & reverb buffer
    private double earrapePhase = 0.0;
    private static final int REV_SIZE = 16384;
    private static final int REV_MASK = REV_SIZE - 1;
    private final float[] reverbBuf = new float[REV_SIZE];
    private int revPos = 0;

    // Smooth DC Blocker & RMS Leveller states (Clean Mode)
    private float dcPrevIn = 0f;
    private float dcPrevOut = 0f;
    private float rmsEnv = 0.05f;

    // Clean Studio Biquad Filters (Zero-Clip Subtractive Headroom Design for 8kHz/16kHz/44.1kHz/48kHz)
    private final BiquadFilter cleanHighPass = new BiquadFilter();
    private final BiquadFilter cleanFormant1 = new BiquadFilter();
    private final BiquadFilter cleanFormant2 = new BiquadFilter();
    private final BiquadFilter cleanLowPass  = new BiquadFilter();
    private int lastCleanFilterMode = -1;
    private int lastCleanFilterSampleRate = -1;

    // Duixian Mode Filters & States (High-Loudness Gritty Intelligible Mic)
    private final BiquadFilter duixianPreHp    = new BiquadFilter();
    private final BiquadFilter duixianMidPunch = new BiquadFilter();
    private final BiquadFilter duixianPresence = new BiquadFilter();
    private final BiquadFilter duixianPostLp   = new BiquadFilter();
    private int lastDuixianFilterSampleRate = -1;

    private float duixianEnv = 0.02f;
    private float duixianGainSmooth = 1.6f;
    private double duixianHumPhase = 0.0;
    private float duixianNoiseHpPrevIn = 0f;
    private float duixianNoiseHpPrevOut = 0f;
    private float duixianNoiseLpState = 0f;
    private float duixianPostHpPrevIn = 0f;
    private float duixianPostHpPrevOut = 0f;
    private int duixianCrackleHold = 0;
    private float duixianCrackleAmp = 0f;
    private int noiseSeed = 0x5A3C9E21;

    // Earrape Mode states
    private float prevSample = 0f;
    private float subOctaveSign = 1.0f;
    private int zeroCrossCounter = 0;
    private float subOctaveLP = 0f;
    private double ringModPhase = 0.0;
    private float lpState1 = 0f;
    private float lpState2 = 0f;
    private float hpState1 = 0f;
    private float bpState1 = 0f;
    private float bpState2 = 0f;
    private double vibratoPhase = 0.0;

    private volatile int currentMode = MODE_BELIAL;
    private volatile int currentStyle = STYLE_CLEAN;
    private volatile float effectStrength = 1.0f;
    private volatile int sampleRate = 44100;
    private volatile int channelCount = 1;

    public VoiceDspEngine() {
        updateCleanFiltersIfNeeded();
        updateDuixianFiltersIfNeeded();
    }

    /**
     * Reset all circular buffers, envelopes, noise generators, and filter states
     * at the start of each new AudioRecord session.
     */
    public synchronized void resetState() {
        Arrays.fill(delayBuf, 0f);
        Arrays.fill(reverbBuf, 0f);
        writePos = 0;
        fadePhase = 0.0;
        int nom = Math.max(192, (sampleRate * 24) / 1000);
        offsetA = nom;
        offsetB = nom;
        headBJustWrapped = false;

        // Clean states
        dcPrevIn = 0f;
        dcPrevOut = 0f;
        rmsEnv = 0.05f;
        cleanHighPass.reset();
        cleanFormant1.reset();
        cleanFormant2.reset();
        cleanLowPass.reset();

        // Duixian states
        duixianPreHp.reset();
        duixianMidPunch.reset();
        duixianPresence.reset();
        duixianPostLp.reset();
        duixianEnv = 0.02f;
        duixianGainSmooth = 1.6f;
        duixianHumPhase = 0.0;
        duixianNoiseHpPrevIn = 0f;
        duixianNoiseHpPrevOut = 0f;
        duixianNoiseLpState = 0f;
        duixianPostHpPrevIn = 0f;
        duixianPostHpPrevOut = 0f;
        duixianCrackleHold = 0;
        duixianCrackleAmp = 0f;

        // Earrape states
        earrapePhase = 0.0;
        revPos = 0;
        prevSample = 0f;
        subOctaveSign = 1.0f;
        zeroCrossCounter = 0;
        subOctaveLP = 0f;
        ringModPhase = 0.0;
        lpState1 = 0f;
        lpState2 = 0f;
        hpState1 = 0f;
        bpState1 = 0f;
        bpState2 = 0f;
        vibratoPhase = 0.0;
    }

    public void setMode(int mode) {
        if (mode < MODE_ORIGINAL || mode > MODE_DUIXIAN) {
            mode = MODE_BELIAL;
        }
        if (this.currentMode != mode) {
            this.currentMode = mode;
        }
    }

    public int getMode() {
        return currentMode;
    }

    public void setStyle(int style) {
        if (style != STYLE_CLEAN && style != STYLE_EARRAPE && style != STYLE_DUIXIAN) {
            style = STYLE_CLEAN;
        }
        this.currentStyle = style;
    }

    public int getStyle() {
        return currentStyle;
    }

    public void setEffectStrength(float strength) {
        if (strength < 0.2f) strength = 0.2f;
        if (strength > 1.8f) strength = 1.8f;
        this.effectStrength = strength;
    }

    public float getEffectStrength() {
        return effectStrength;
    }

    public void setSampleRate(int sr) {
        if (sr >= 8000 && sr <= 96000 && this.sampleRate != sr) {
            this.sampleRate = sr;
            int nom = Math.max(192, (sr * 24) / 1000);
            this.offsetA = nom;
            this.offsetB = nom;
        }
    }

    public void setChannelCount(int channels) {
        if (channels >= 1 && channels <= 2) {
            this.channelCount = channels;
        }
    }

    public static String getModeName(int mode) {
        switch (mode) {
            case MODE_BELIAL:
                return "贝利亚音 (黑暗魔神)";
            case MODE_YUJIE:
                return "御姐音 (磁性女神)";
            case MODE_MINION:
                return "搞怪娃娃 / 小黄人音";
            case MODE_DUIXIAN:
                return "暴走电麦 (原声对线)";
            default:
                return "原声 (关闭变声)";
        }
    }

    public static String getStyleName(int style) {
        if (style == STYLE_EARRAPE) {
            return "💥 炸麦狂暴模式";
        }
        if (style == STYLE_DUIXIAN) {
            return "📢 对线破麦模式";
        }
        return "✨ 清爽纯净模式";
    }

    private void updateCleanFiltersIfNeeded() {
        int mode = this.currentMode;
        int sr = this.sampleRate;
        if (mode == lastCleanFilterMode && sr == lastCleanFilterSampleRate) {
            return;
        }
        lastCleanFilterMode = mode;
        lastCleanFilterSampleRate = sr;

        // Strict Nyquist safety margin for QQ/WeChat 16000Hz / 8000Hz voice messages
        float maxSafeFreq = sr * 0.40f;

        if (mode == MODE_BELIAL) {
            cleanHighPass.setHighPass(sr, 85.0f, 0.707f);
            cleanFormant1.setPeakingEQ(sr, 155.0f, 1.0f, 1.8f);
            cleanFormant2.setPeakingEQ(sr, 400.0f, 1.1f, -3.5f);
            cleanLowPass.setLowPass(sr, Math.min(3800.0f, maxSafeFreq), 0.707f);
        } else if (mode == MODE_YUJIE) {
            cleanHighPass.setHighPass(sr, 140.0f, 0.707f);
            cleanFormant1.setPeakingEQ(sr, 300.0f, 1.1f, -3.0f);
            cleanFormant2.setPeakingEQ(sr, Math.min(2200.0f, maxSafeFreq * 0.85f), 1.1f, 1.8f);
            cleanLowPass.setLowPass(sr, Math.min(5800.0f, maxSafeFreq), 0.707f);
        } else {
            cleanHighPass.setHighPass(sr, 230.0f, 0.707f);
            cleanFormant1.setPeakingEQ(sr, 450.0f, 1.1f, -2.5f);
            cleanFormant2.setPeakingEQ(sr, Math.min(1750.0f, maxSafeFreq * 0.80f), 1.2f, 2.0f);
            cleanLowPass.setLowPass(sr, Math.min(5200.0f, maxSafeFreq), 0.707f);
        }
    }

    private void updateDuixianFiltersIfNeeded() {
        int sr = this.sampleRate;
        if (sr == lastDuixianFilterSampleRate) {
            return;
        }
        lastDuixianFilterSampleRate = sr;

        float maxSafeFreq = sr * 0.42f;
        // 1. Tight low-cut at 230Hz: keeps heavy clipping from turning low bass into unreadable mud
        duixianPreHp.setHighPass(sr, Math.min(230.0f, sr * 0.12f), 0.707f);
        // 2. Megaphone/intercom mid punch at 1150Hz (+2.5dB)
        duixianMidPunch.setPeakingEQ(sr, Math.min(1150.0f, maxSafeFreq * 0.65f), 1.1f, 2.5f);
        // 3. Vocal consonant intelligibility boost at 2350Hz (+5.5dB)
        duixianPresence.setPeakingEQ(sr, Math.min(2350.0f, maxSafeFreq * 0.82f), 0.95f, 5.5f);
        // 4. Post-clip bandwidth limiter at 4800Hz (cheap headset/megaphone bite without aliasing screech)
        duixianPostLp.setLowPass(sr, Math.min(4800.0f, maxSafeFreq), 0.707f);
    }

    /**
     * Process 16-bit PCM short array in-place.
     */
    public synchronized void processShorts(short[] samples, int offset, int length) {
        int mode = this.currentMode;
        if (mode == MODE_ORIGINAL || samples == null || length <= 0) {
            return;
        }

        if (mode == MODE_DUIXIAN || this.currentStyle == STYLE_DUIXIAN) {
            processShortsDuixian(samples, offset, length, mode);
        } else if (this.currentStyle == STYLE_CLEAN) {
            processShortsCleanWSOLA(samples, offset, length, mode);
        } else {
            processShortsEarrape(samples, offset, length, mode);
        }
    }

    // =========================================================================
    //  SHARED WSOLA PITCH-SHIFTING CORE
    // =========================================================================

    private double computeCleanPitchRatio(int mode, float strength) {
        double pitchRatio;
        if (mode == MODE_BELIAL) {
            // Clean Belial: -3.8 semitones (0.802x) at 100% strength
            pitchRatio = 1.0 - (0.198 * strength);
            if (pitchRatio < 0.70) pitchRatio = 0.70;
        } else if (mode == MODE_YUJIE) {
            // Clean Yujie: +2.5 semitones (1.155x)
            pitchRatio = 1.0 + (0.155 * strength);
            if (pitchRatio > 1.28) pitchRatio = 1.28;
        } else if (mode == MODE_MINION) {
            // Clean Minion: +6.0 semitones (1.414x)
            pitchRatio = 1.0 + (0.414 * strength);
            if (pitchRatio > 1.60) pitchRatio = 1.60;
        } else {
            pitchRatio = 1.0;
        }
        return pitchRatio;
    }

    private float processWsolaSample(float in, int nominalDelay, int searchRange, double fadeStep, double driftStep) {
        delayBuf[writePos] = in;

        fadePhase += fadeStep;
        if (fadePhase >= 1.0) {
            fadePhase -= 1.0;
            headBJustWrapped = false;
            offsetA = findBestNormalizedOffset(writePos, offsetB, nominalDelay, searchRange);
        } else if (fadePhase >= 0.5 && !headBJustWrapped) {
            headBJustWrapped = true;
            offsetB = findBestNormalizedOffset(writePos, offsetA, nominalDelay, searchRange);
        }

        offsetA += driftStep;
        offsetB += driftStep;

        if (offsetA < 8.0) offsetA = 8.0;
        if (offsetA > BUF_SIZE - 16) offsetA = BUF_SIZE - 16;
        if (offsetB < 8.0) offsetB = 8.0;
        if (offsetB > BUF_SIZE - 16) offsetB = BUF_SIZE - 16;

        float sampleA = readCubicHermite(writePos - offsetA);
        float sampleB = readCubicHermite(writePos - offsetB);

        float winA = 0.5f * (1.0f - (float) Math.cos(2.0 * Math.PI * fadePhase));
        float winB = 1.0f - winA;

        float pitched = sampleA * winA + sampleB * winB;
        writePos = (writePos + 1) & BUF_MASK;
        return pitched;
    }

    // =========================================================================
    //  MODE A: 清爽纯净模式 (QQ / WeChat PTT Anti-Clipping WSOLA Engine)
    // =========================================================================

    private void processShortsCleanWSOLA(short[] samples, int offset, int length, int mode) {
        updateCleanFiltersIfNeeded();
        float strength = this.effectStrength;
        int sr = this.sampleRate;
        int channels = this.channelCount;

        double pitchRatio = computeCleanPitchRatio(mode, strength);

        final int nominalDelay = Math.max(192, (sr * 24) / 1000);
        final int searchRange  = Math.max(48, (sr * 9) / 1000);
        final double fadeStep  = 1.0 / Math.max(192, (sr * 28) / 1000);
        final double driftStep = 1.0 - pitchRatio;

        int end = offset + length;
        for (int i = offset; i < end; i += channels) {
            float raw;
            if (channels == 2 && (i + 1) < end) {
                raw = ((samples[i] + samples[i + 1]) * 0.5f) / 32768.0f;
            } else {
                raw = samples[i] / 32768.0f;
            }

            // 1. DC Offset Blocker
            float in = raw - dcPrevIn + 0.995f * dcPrevOut;
            dcPrevIn = raw;
            dcPrevOut = in;

            // 2. Pre-HighPass & -2.5dB headroom pad
            in = cleanHighPass.process(in) * 0.75f;

            // 3. WSOLA Dual-Grain Pitch Shifting
            float pitched = processWsolaSample(in, nominalDelay, searchRange, fadeStep, driftStep);

            // 4. Subtractive Formant Shaping & Smooth Low-Pass Filter
            float shaped = cleanFormant1.process(pitched);
            shaped = cleanFormant2.process(shaped);
            shaped = cleanLowPass.process(shaped);

            // 5. Smooth AGC & Silk-Safe Soft Ceiling (max peak <= 0.58 = -4.7 dBFS)
            float absOut = Math.abs(shaped);
            if (absOut > rmsEnv) {
                rmsEnv += 0.015f * (absOut - rmsEnv);
            } else {
                rmsEnv += 0.0004f * (absOut - rmsEnv);
            }
            float gain = 0.88f;
            if (rmsEnv > 0.35f) {
                gain = 0.35f / rmsEnv;
            }
            float out = silkSafeLimiter(shaped * gain);

            int pcm = clampPcm16(out);
            samples[i] = (short) pcm;
            if (channels == 2 && (i + 1) < end) {
                samples[i + 1] = (short) pcm;
            }
        }
    }

    // =========================================================================
    //  MODE C: 暴走对线模式 (Ultra-Loud + Gritty Mic Noise + Clear Speech)
    // =========================================================================

    private void processShortsDuixian(short[] samples, int offset, int length, int mode) {
        updateDuixianFiltersIfNeeded();
        float strength = this.effectStrength;
        int sr = this.sampleRate;
        int channels = this.channelCount;

        final boolean applyPitch = (mode != MODE_DUIXIAN && mode != MODE_ORIGINAL);
        double pitchRatio = applyPitch ? computeCleanPitchRatio(mode, strength) : 1.0;

        final int nominalDelay = Math.max(192, (sr * 24) / 1000);
        final int searchRange  = Math.max(48, (sr * 9) / 1000);
        final double fadeStep  = 1.0 / Math.max(192, (sr * 28) / 1000);
        final double driftStep = 1.0 - pitchRatio;

        // Sample-rate invariant envelope & noise shaping constants
        final float attCoeff = 1.0f - (float) Math.exp(-1.0 / (0.0025 * sr));
        final float relCoeff = 1.0f - (float) Math.exp(-1.0 / (0.095 * sr));
        final float gainSmoothCoeff = 1.0f - (float) Math.exp(-1.0 / (0.006 * sr));
        final double humStep = (2.0 * Math.PI * 50.0) / sr;
        final float noiseHpAlpha = (float) Math.exp(-2.0 * Math.PI * 650.0 / sr);
        final float noiseLpAlpha = 1.0f - (float) Math.exp(-2.0 * Math.PI * Math.min(4200.0, sr * 0.40) / sr);
        final float postHpAlpha  = (float) Math.exp(-2.0 * Math.PI * 160.0 / sr);

        // Loudness & grit parameters scaled by strength (default 1.0)
        final float targetEnv = 0.56f + 0.14f * strength;
        final float maxGain   = 3.8f + 3.2f * strength; // up to +16.9dB at 100% strength
        final float drive     = 1.45f + 0.75f * strength;
        final float floorHissAmt = 0.015f + 0.011f * strength;
        final float floorHumAmt  = 0.008f + 0.005f * strength;
        final float voiceGritAmt = 0.060f + 0.048f * strength;
        final int crackleTriggerMask = Math.max(64, sr / 55); // ~55 micro-crackles/sec on loud peaks
        final int crackleMinSamples  = Math.max(4, sr / 2200);
        final int crackleMaxExtra    = Math.max(6, sr / 1200);

        int end = offset + length;
        for (int i = offset; i < end; i += channels) {
            float raw;
            if (channels == 2 && (i + 1) < end) {
                raw = ((samples[i] + samples[i + 1]) * 0.5f) / 32768.0f;
            } else {
                raw = samples[i] / 32768.0f;
            }

            // 1. DC Blocker
            float sig = raw - dcPrevIn + 0.995f * dcPrevOut;
            dcPrevIn = raw;
            dcPrevOut = sig;

            // 2. Optional clean WSOLA pitch shift (skipped for MODE_DUIXIAN raw voice)
            if (applyPitch) {
                sig = processWsolaSample(sig, nominalDelay, searchRange, fadeStep, driftStep);
            }

            // 3. Pre-distortion vocal clarity conditioning:
            //    Cut boomy sub-230Hz rumble and boost 1.15kHz + 2.35kHz speech presence
            //    so every word stays sharply intelligible even under heavy loudness compression.
            sig = duixianPreHp.process(sig);
            sig = duixianMidPunch.process(sig);
            sig = duixianPresence.process(sig);

            // 4. Aggressive fast-leveling speech AGC (massive loudness boost)
            float absSig = Math.abs(sig);
            if (absSig > duixianEnv) {
                duixianEnv += attCoeff * (absSig - duixianEnv);
            } else {
                duixianEnv += relCoeff * (absSig - duixianEnv);
            }

            float speechActivity = (duixianEnv - 0.012f) / 0.040f;
            if (speechActivity < 0f) speechActivity = 0f;
            else if (speechActivity > 1f) speechActivity = 1f;

            float desiredGain;
            if (speechActivity > 0f) {
                float activeGain = targetEnv / (duixianEnv + 0.042f);
                if (activeGain < 1.8f) activeGain = 1.8f;
                else if (activeGain > maxGain) activeGain = maxGain;
                desiredGain = 1.45f + speechActivity * (activeGain - 1.45f);
            } else {
                desiredGain = 1.45f;
            }
            duixianGainSmooth += gainSmoothCoeff * (desiredGain - duixianGainSmooth);
            float boosted = sig * duixianGainSmooth;

            // 5. Cheap-mic electric noise floor + speech-coupled capsule crackle/grit
            float white = nextWhiteNoise();
            float nHp = white - duixianNoiseHpPrevIn + noiseHpAlpha * duixianNoiseHpPrevOut;
            duixianNoiseHpPrevIn = white;
            duixianNoiseHpPrevOut = nHp;
            duixianNoiseLpState += noiseLpAlpha * (nHp - duixianNoiseLpState);
            float bandNoise = duixianNoiseLpState;

            duixianHumPhase += humStep;
            if (duixianHumPhase > 2.0 * Math.PI) duixianHumPhase -= 2.0 * Math.PI;
            float hum = (float) (Math.sin(duixianHumPhase) * 0.65 + Math.sin(duixianHumPhase * 3.0) * 0.35);

            // Subtle constant cheap-mic hiss & 50Hz/150Hz line hum
            float floorNoise = bandNoise * floorHissAmt + hum * floorHumAmt;

            // Speech-coupled gritty mic overload noise (tracks speech envelope so words stay clear)
            float absBoosted = Math.abs(boosted);
            float voiceGrit = bandNoise * speechActivity * voiceGritAmt * (0.35f + 0.65f * Math.min(1.0f, absBoosted));

            // Brief capsule overload micro-crackles on loud shouting peaks
            float crackle = 0f;
            if (duixianCrackleHold > 0) {
                crackle = duixianCrackleAmp * (0.5f + 0.5f * white);
                duixianCrackleHold--;
            } else if (absBoosted > 0.52f && (nextRandInt() % crackleTriggerMask) == 0) {
                duixianCrackleHold = crackleMinSamples + (nextRandInt() % crackleMaxExtra);
                float sign = boosted >= 0f ? 1.0f : -1.0f;
                duixianCrackleAmp = sign * (0.14f + 0.08f * strength);
                crackle = duixianCrackleAmp;
            }

            // 6. Asymmetric Overdrive + Subtle Lo-Fi ADC Crunch
            float driven = (boosted + floorNoise + voiceGrit + crackle) * drive;
            float saturated;
            if (driven >= 0f) {
                saturated = (float) Math.tanh(driven * 1.24);
            } else {
                saturated = (float) Math.tanh(driven * 0.94) * 1.03f;
            }

            // Subtle 12% wet lo-fi bit-crunch during speech for iconic cheap-headset bite
            if (speechActivity > 0.05f) {
                float crushed = Math.round(saturated * 24.0f) / 24.0f;
                saturated = saturated * 0.88f + crushed * 0.12f;
            }

            // 7. Post-clip bandwidth guard (4.8kHz LP + 160Hz HP) & brickwall loudness maximizer
            float out = duixianPostLp.process(saturated);
            float outHp = out - duixianPostHpPrevIn + postHpAlpha * duixianPostHpPrevOut;
            duixianPostHpPrevIn = out;
            duixianPostHpPrevOut = outHp;

            out = brickwallMaximizer(outHp * 1.18f);

            int pcm = clampPcm16(out);
            samples[i] = (short) pcm;
            if (channels == 2 && (i + 1) < end) {
                samples[i + 1] = (short) pcm;
            }
        }
    }

    private int nextRandInt() {
        int x = noiseSeed;
        x ^= (x << 13);
        x ^= (x >>> 17);
        x ^= (x << 5);
        noiseSeed = x;
        return x & 0x7FFFFFFF;
    }

    private float nextWhiteNoise() {
        int x = noiseSeed;
        x ^= (x << 13);
        x ^= (x >>> 17);
        x ^= (x << 5);
        noiseSeed = x;
        return (x >> 8) * (1.0f / 8388608.0f); // [-1.0, 1.0)
    }

    /**
     * Brickwall Loudness Maximizer for Duixian Mode:
     * Linear up to 0.86, hard-knee soft saturation ceiling at 0.965 (-0.3 dBFS)
     * to maximize perceived loudness without digital wraparound harshness.
     */
    private static float brickwallMaximizer(float x) {
        float abs = Math.abs(x);
        if (abs <= 0.86f) {
            return x;
        }
        float sign = x >= 0f ? 1.0f : -1.0f;
        float excess = abs - 0.86f;
        float limited = 0.86f + 0.105f * (float) Math.tanh(excess / 0.105f);
        return sign * limited;
    }

    /**
     * Normalized Cross-Correlation WSOLA Splice Alignment.
     */
    private double findBestNormalizedOffset(int currentWritePos, double activeOffset, int targetCenterOffset, int searchRadius) {
        int activePos = (currentWritePos - (int) Math.round(activeOffset)) & BUF_MASK;

        float ref0 = delayBuf[activePos];
        float ref1 = delayBuf[(activePos - 2) & BUF_MASK];
        float ref2 = delayBuf[(activePos - 4) & BUF_MASK];
        float ref3 = delayBuf[(activePos - 6) & BUF_MASK];
        float ref4 = delayBuf[(activePos - 8) & BUF_MASK];
        float ref5 = delayBuf[(activePos - 10) & BUF_MASK];
        float ref6 = delayBuf[(activePos - 12) & BUF_MASK];
        float ref7 = delayBuf[(activePos - 14) & BUF_MASK];

        float refEnergy = ref0 * ref0 + ref1 * ref1 + ref2 * ref2 + ref3 * ref3
                + ref4 * ref4 + ref5 * ref5 + ref6 * ref6 + ref7 * ref7;

        if (refEnergy < 1e-6f) {
            return (double) targetCenterOffset;
        }

        float refSlope = ref0 - delayBuf[(activePos - 1) & BUF_MASK];
        int minOffset = Math.max(24, targetCenterOffset - searchRadius);
        int maxOffset = Math.min(BUF_SIZE - 32, targetCenterOffset + searchRadius);

        int bestCandidateOffset = targetCenterOffset;
        float bestNormScore = -1e9f;

        for (int candOffset = minOffset; candOffset <= maxOffset; candOffset += 2) {
            int candPos = (currentWritePos - candOffset) & BUF_MASK;
            float c0 = delayBuf[candPos];
            float cSlope = c0 - delayBuf[(candPos - 1) & BUF_MASK];

            if (refSlope * cSlope < 0f && Math.abs(refSlope) > 0.002f) {
                continue;
            }

            float c1 = delayBuf[(candPos - 2) & BUF_MASK];
            float c2 = delayBuf[(candPos - 4) & BUF_MASK];
            float c3 = delayBuf[(candPos - 6) & BUF_MASK];
            float c4 = delayBuf[(candPos - 8) & BUF_MASK];
            float c5 = delayBuf[(candPos - 10) & BUF_MASK];
            float c6 = delayBuf[(candPos - 12) & BUF_MASK];
            float c7 = delayBuf[(candPos - 14) & BUF_MASK];

            float dot = ref0 * c0 + ref1 * c1 + ref2 * c2 + ref3 * c3
                    + ref4 * c4 + ref5 * c5 + ref6 * c6 + ref7 * c7;
            float candEnergy = c0 * c0 + c1 * c1 + c2 * c2 + c3 * c3
                    + c4 * c4 + c5 * c5 + c6 * c6 + c7 * c7;

            float normCorr = dot / (float) Math.sqrt(refEnergy * candEnergy + 1e-7f);
            float distFraction = (float) Math.abs(candOffset - targetCenterOffset) / (float) searchRadius;
            float score = normCorr - 0.08f * distFraction;

            if (score > bestNormScore) {
                bestNormScore = score;
                bestCandidateOffset = candOffset;
            }
        }

        return (double) bestCandidateOffset;
    }

    /**
     * Silk / Opus Codec Safe Limiter (Clean Mode):
     * Linear up to 0.45 (-7.0 dBFS), smooth saturation ceiling at 0.58 (-4.7 dBFS).
     */
    private static float silkSafeLimiter(float x) {
        float abs = Math.abs(x);
        if (abs <= 0.45f) {
            return x;
        }
        float sign = x >= 0f ? 1.0f : -1.0f;
        float excess = abs - 0.45f;
        float compressed = 0.45f + 0.13f * (float) Math.tanh(excess / 0.13f);
        return sign * compressed;
    }

    // =========================================================================
    //  MODE B: 炸麦狂暴模式 (EARRAPE / RAGE MODE - Sample-Rate & Stereo Fixed)
    // =========================================================================

    private void processShortsEarrape(short[] samples, int offset, int length, int mode) {
        float strength = this.effectStrength;
        int sr = this.sampleRate;
        int channels = this.channelCount;

        double pitchRatio;
        if (mode == MODE_BELIAL) {
            pitchRatio = 1.0 - (0.32 * strength);
            if (pitchRatio < 0.50) pitchRatio = 0.50;
        } else if (mode == MODE_YUJIE) {
            pitchRatio = 1.0 + (0.16 * strength);
        } else {
            pitchRatio = 1.0 + (0.58 * strength);
        }

        // Scale grain window & vibrato depth to actual sample rate (handles 8kHz/16kHz/44.1kHz/48kHz)
        final int grainSize = Math.max(256, Math.min(2048, (sr * 24) / 1000));
        final double phaseStep = (1.0 - pitchRatio) / grainSize;
        final double vibDepth = Math.max(4.0, (sr * 0.40) / 1000.0);

        int end = offset + length;
        for (int i = offset; i < end; i += channels) {
            float in;
            if (channels == 2 && (i + 1) < end) {
                in = ((samples[i] + samples[i + 1]) * 0.5f) / 32768.0f;
            } else {
                in = samples[i] / 32768.0f;
            }

            if (Math.abs(in) < 0.0015f) {
                in *= 0.3f;
            }

            delayBuf[writePos] = in;

            double phA = earrapePhase;
            double phB = phA + 0.5;
            if (phB >= 1.0) phB -= 1.0;

            double delayA = phA * grainSize;
            double delayB = phB * grainSize;

            if (mode == MODE_MINION) {
                vibratoPhase += (2.0 * Math.PI * 6.2) / sr;
                if (vibratoPhase > 2.0 * Math.PI) vibratoPhase -= 2.0 * Math.PI;
                double vibOffset = (Math.sin(vibratoPhase) + 1.0) * vibDepth;
                delayA += vibOffset;
                delayB += vibOffset;
            }

            float sampleA = readLinear(writePos - delayA - 2.0);
            float sampleB = readLinear(writePos - delayB - 2.0);

            float winA = (float) Math.sin(Math.PI * phA);
            winA = winA * winA;
            float winB = (float) Math.sin(Math.PI * phB);
            winB = winB * winB;

            float pitched = sampleA * winA + sampleB * winB;

            writePos = (writePos + 1) & BUF_MASK;
            earrapePhase += phaseStep;
            if (earrapePhase >= 1.0) earrapePhase -= 1.0;
            if (earrapePhase < 0.0) earrapePhase += 1.0;

            float out;
            if (mode == MODE_BELIAL) {
                out = processBelialEarrapeSample(pitched, strength, sr);
            } else if (mode == MODE_YUJIE) {
                out = processYujieEarrapeSample(pitched, strength, sr);
            } else {
                out = processMinionEarrapeSample(pitched, strength);
            }

            out = softClipEarrape(out);
            int pcm = clampPcm16(out);
            samples[i] = (short) pcm;
            if (channels == 2 && (i + 1) < end) {
                samples[i + 1] = (short) pcm;
            }
        }
    }

    private float processBelialEarrapeSample(float pitched, float strength, int sr) {
        if (prevSample <= 0f && pitched > 0f) {
            zeroCrossCounter++;
            if ((zeroCrossCounter & 1) == 0) {
                subOctaveSign = -subOctaveSign;
            }
        }
        prevSample = pitched;

        float rawSub = Math.abs(pitched) * subOctaveSign;
        subOctaveLP += 0.045f * (rawSub - subOctaveLP);

        ringModPhase += (2.0 * Math.PI * 38.0) / sr;
        if (ringModPhase > 2.0 * Math.PI) ringModPhase -= 2.0 * Math.PI;
        float ringCarrier = (float) Math.cos(ringModPhase);
        float ringModulated = pitched * (1.0f + 0.28f * strength * ringCarrier);

        float combined = ringModulated * 0.78f + subOctaveLP * (0.45f * strength);

        lpState1 += 0.12f * (combined - lpState1);
        combined = combined * 0.65f + lpState1 * 0.70f;

        float drive = 1.45f + 0.45f * strength;
        float driven = combined * drive;
        if (driven >= 0f) {
            driven = (float) Math.tanh(driven * 1.15);
        } else {
            driven = (float) Math.tanh(driven * 0.90) * 1.08f;
        }

        int d1 = Math.min(REV_SIZE - 4, Math.max(1, (sr * 36) / 1000));
        int d2 = Math.min(REV_SIZE - 4, Math.max(2, (sr * 78) / 1000));
        int d3 = Math.min(REV_SIZE - 4, Math.max(3, (sr * 125) / 1000));
        int tap1 = (revPos - d1) & REV_MASK;
        int tap2 = (revPos - d2) & REV_MASK;
        int tap3 = (revPos - d3) & REV_MASK;
        float revSample = reverbBuf[tap1] * 0.48f + reverbBuf[tap2] * 0.32f + reverbBuf[tap3] * 0.18f;
        lpState2 += 0.22f * (revSample - lpState2);
        reverbBuf[revPos] = driven + lpState2 * 0.42f;
        revPos = (revPos + 1) & REV_MASK;

        return (driven * 0.82f + lpState2 * (0.34f * strength)) * 1.25f;
    }

    private float processYujieEarrapeSample(float pitched, float strength, int sr) {
        hpState1 += 0.018f * (pitched - hpState1);
        float clean = pitched - hpState1;
        lpState1 += 0.28f * (clean - lpState1);
        float warmBody = lpState1;
        float highAir = clean - warmBody;
        float silkyExciter = (float) Math.tanh(highAir * 1.8f) * (0.38f * strength);
        float yujieCore = clean * 0.72f + warmBody * 0.36f + silkyExciter;

        int d1 = Math.min(REV_SIZE - 4, Math.max(1, (sr * 24) / 1000));
        int d2 = Math.min(REV_SIZE - 4, Math.max(2, (sr * 52) / 1000));
        int tap1 = (revPos - d1) & REV_MASK;
        int tap2 = (revPos - d2) & REV_MASK;
        float ambience = reverbBuf[tap1] * 0.35f + reverbBuf[tap2] * 0.20f;
        reverbBuf[revPos] = yujieCore + ambience * 0.22f;
        revPos = (revPos + 1) & REV_MASK;

        return (yujieCore * 0.90f + ambience * 0.16f) * 1.18f;
    }

    private float processMinionEarrapeSample(float pitched, float strength) {
        hpState1 += 0.065f * (pitched - hpState1);
        float tinyTract = pitched - hpState1;
        bpState1 += 0.45f * (tinyTract - bpState1);
        bpState2 += 0.15f * (bpState1 - bpState2);
        float nasalBand = bpState1 - bpState2;
        float cartoon = tinyTract * 0.75f + nasalBand * (0.65f * strength);
        return cartoon * 1.32f;
    }

    private float readCubicHermite(double pos) {
        while (pos < 0) pos += BUF_SIZE;
        int i0 = ((int) pos) & BUF_MASK;
        int im1 = (i0 - 1) & BUF_MASK;
        int i1 = (i0 + 1) & BUF_MASK;
        int i2 = (i0 + 2) & BUF_MASK;

        float frac = (float) (pos - Math.floor(pos));
        float ym1 = delayBuf[im1];
        float y0  = delayBuf[i0];
        float y1  = delayBuf[i1];
        float y2  = delayBuf[i2];

        float c0 = y0;
        float c1 = 0.5f * (y1 - ym1);
        float c2 = ym1 - 2.5f * y0 + 2.0f * y1 - 0.5f * y2;
        float c3 = 0.5f * (y2 - ym1) + 1.5f * (y0 - y1);

        return ((c3 * frac + c2) * frac + c1) * frac + c0;
    }

    private float readLinear(double pos) {
        while (pos < 0) pos += BUF_SIZE;
        int idx0 = ((int) pos) & BUF_MASK;
        int idx1 = (idx0 + 1) & BUF_MASK;
        float frac = (float) (pos - Math.floor(pos));
        return delayBuf[idx0] * (1.0f - frac) + delayBuf[idx1] * frac;
    }

    private static float softClipEarrape(float x) {
        if (x > 1.2f) return 0.96f;
        if (x < -1.2f) return -0.96f;
        return (float) Math.tanh(x);
    }

    private static int clampPcm16(float out) {
        if (Float.isNaN(out) || Float.isInfinite(out)) {
            return 0;
        }
        int pcm = (int) (out * 32767.0f);
        if (pcm > 32767) return 32767;
        if (pcm < -32768) return -32768;
        return pcm;
    }

    private static class BiquadFilter {
        private float b0 = 1f, b1 = 0f, b2 = 0f, a1 = 0f, a2 = 0f;
        private float z1 = 0f, z2 = 0f;

        void reset() {
            z1 = 0f;
            z2 = 0f;
        }

        private static float clampFreq(int sampleRate, float freq) {
            float maxF = sampleRate * 0.45f;
            if (freq < 20.0f) return 20.0f;
            if (freq > maxF) return maxF;
            return freq;
        }

        void setHighPass(int sampleRate, float freq, float q) {
            freq = clampFreq(sampleRate, freq);
            double w0 = 2.0 * Math.PI * freq / sampleRate;
            double cos = Math.cos(w0);
            double sin = Math.sin(w0);
            double alpha = sin / (2.0 * q);
            double a0 = 1.0 + alpha;
            this.b0 = (float) (((1.0 + cos) / 2.0) / a0);
            this.b1 = (float) (-(1.0 + cos) / a0);
            this.b2 = (float) (((1.0 + cos) / 2.0) / a0);
            this.a1 = (float) ((-2.0 * cos) / a0);
            this.a2 = (float) ((1.0 - alpha) / a0);
        }

        void setLowPass(int sampleRate, float freq, float q) {
            freq = clampFreq(sampleRate, freq);
            double w0 = 2.0 * Math.PI * freq / sampleRate;
            double cos = Math.cos(w0);
            double sin = Math.sin(w0);
            double alpha = sin / (2.0 * q);
            double a0 = 1.0 + alpha;
            this.b0 = (float) (((1.0 - cos) / 2.0) / a0);
            this.b1 = (float) ((1.0 - cos) / a0);
            this.b2 = (float) (((1.0 - cos) / 2.0) / a0);
            this.a1 = (float) ((-2.0 * cos) / a0);
            this.a2 = (float) ((1.0 - alpha) / a0);
        }

        void setPeakingEQ(int sampleRate, float freq, float q, float gainDb) {
            freq = clampFreq(sampleRate, freq);
            double A = Math.pow(10.0, gainDb / 40.0);
            double w0 = 2.0 * Math.PI * freq / sampleRate;
            double cos = Math.cos(w0);
            double sin = Math.sin(w0);
            double alpha = sin / (2.0 * q);
            double a0 = 1.0 + alpha / A;
            this.b0 = (float) ((1.0 + alpha * A) / a0);
            this.b1 = (float) ((-2.0 * cos) / a0);
            this.b2 = (float) ((1.0 - alpha * A) / a0);
            this.a1 = (float) ((-2.0 * cos) / a0);
            this.a2 = (float) ((1.0 - alpha / A) / a0);
        }

        float process(float in) {
            float out = in * b0 + z1;
            z1 = in * b1 - out * a1 + z2;
            z2 = in * b2 - out * a2;
            return out;
        }
    }

    /**
     * Process 16-bit Little-Endian PCM byte array in-place.
     */
    public synchronized void processBytes(byte[] buffer, int offset, int byteCount) {
        if (this.currentMode == MODE_ORIGINAL || buffer == null || byteCount < 2) {
            return;
        }
        if (offset < 0 || offset + byteCount > buffer.length) {
            return;
        }
        int sampleCount = byteCount / 2;
        short[] shorts = new short[sampleCount];
        for (int i = 0; i < sampleCount; i++) {
            int bIdx = offset + (i * 2);
            int lo = buffer[bIdx] & 0xFF;
            int hi = buffer[bIdx + 1];
            shorts[i] = (short) ((hi << 8) | lo);
        }

        processShorts(shorts, 0, sampleCount);

        for (int i = 0; i < sampleCount; i++) {
            int bIdx = offset + (i * 2);
            short s = shorts[i];
            buffer[bIdx] = (byte) (s & 0xFF);
            buffer[bIdx + 1] = (byte) ((s >> 8) & 0xFF);
        }
    }

    public synchronized void processByteBuffer(ByteBuffer byteBuffer, int bytesRead) {
        if (this.currentMode == MODE_ORIGINAL || byteBuffer == null || bytesRead < 2) {
            return;
        }
        try {
            int pos = byteBuffer.position();
            int limit = byteBuffer.limit();
            int startPos;
            if (pos + bytesRead <= limit) {
                startPos = pos;
            } else if (pos >= bytesRead) {
                startPos = pos - bytesRead;
            } else {
                startPos = 0;
            }

            int evenBytes = bytesRead & ~1;
            if (evenBytes < 2) return;

            if (byteBuffer.hasArray()) {
                byte[] arr = byteBuffer.array();
                int arrOffset = byteBuffer.arrayOffset() + startPos;
                if (arrOffset >= 0 && arrOffset + evenBytes <= arr.length) {
                    processBytes(arr, arrOffset, evenBytes);
                    return;
                }
            }

            byte[] temp = new byte[evenBytes];
            ByteBuffer dup = byteBuffer.duplicate();
            dup.order(ByteOrder.LITTLE_ENDIAN);
            dup.position(startPos);
            dup.get(temp, 0, evenBytes);

            processBytes(temp, 0, evenBytes);

            dup.position(startPos);
            dup.put(temp, 0, evenBytes);
        } catch (Throwable ignored) {
        }
    }

    public synchronized void processFloats(float[] audioData, int offset, int size) {
        if (this.currentMode == MODE_ORIGINAL || audioData == null || size <= 0) {
            return;
        }
        short[] temp = new short[size];
        for (int i = 0; i < size; i++) {
            float v = audioData[offset + i];
            if (v > 1.0f) v = 1.0f;
            if (v < -1.0f) v = -1.0f;
            temp[i] = (short) (v * 32767.0f);
        }
        processShorts(temp, 0, size);
        for (int i = 0; i < size; i++) {
            audioData[offset + i] = temp[i] / 32768.0f;
        }
    }
}
