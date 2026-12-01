package com.belial.voicechanger.dsp;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * Real-time Studio-Grade Voice Changer DSP Engine v4.0 (QQ / WeChat PTT Special Edition).
 *
 * Root Causes of QQ Voice Message (PTT) Earrape Fixed in v4.0:
 *  1) Fixed Double-Hook Re-entrancy in AudioRecordXposedHook (read(byte[],int,int) -> read(byte[],int,int,int)).
 *  2) Silk / Opus 16kHz & 8kHz Narrowband Codec Anti-Clipping Headroom:
 *     QQ's Silk encoder applies aggressive software AGC (+12dB) and LPC pre-emphasis. If the PCM input
 *     exceeds 0.55 (-5.2 dBFS) or contains heavy sub-100Hz energy, Silk's LPC predictor overflows and
 *     produces explosive earrape static!
 *     -> v4.0 Clean Mode limits output peak to 0.58 (-4.7 dBFS) with ultra-clean 85Hz high-pass and
 *        subtractive formant EQ (max boost <= +1.8dB, zero nonlinear saturation).
 *  3) Normalized WSOLA Cross-Correlation + Anchor Proximity Penalty:
 *     Prevents WSOLA splice search from jumping to high-amplitude transients instead of true pitch phase,
 *     and keeps grain delay strictly centered around 24ms.
 *  4) Session Reset (`resetState()`):
 *     Clears circular buffer and filter memory whenever `AudioRecord.startRecording()` is called so
 *     previous voice messages never bleed into the start of a new QQ voice message.
 */
public class VoiceDspEngine {

    public static final int MODE_ORIGINAL = 0;
    public static final int MODE_BELIAL   = 1;
    public static final int MODE_YUJIE    = 2;
    public static final int MODE_MINION   = 3;

    public static final int STYLE_CLEAN   = 0; // 清爽纯净模式 (QQ/微信 Silk 编码防爆音专调)
    public static final int STYLE_EARRAPE = 1; // 炸麦狂暴模式 (v1.0 原版失真咆哮)

    // Circular buffer (16384 samples)
    private static final int BUF_SIZE = 16384;
    private static final int BUF_MASK = BUF_SIZE - 1;

    private final float[] delayBuf = new float[BUF_SIZE];
    private int writePos = 0;

    // WSOLA Dual-Grain Pointers for Clean Mode
    private double fadePhase = 0.0;
    private double offsetA = 512.0;
    private double offsetB = 1024.0;
    private boolean headBJustWrapped = false;

    // Earrape Mode legacy delay phase & reverb buffer
    private static final int GRAIN_EARRAPE = 1024;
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
    private int lastFilterMode = -1;
    private int lastFilterSampleRate = -1;

    // Earrape Mode legacy states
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
    }

    /**
     * Reset circular buffers and filter states at the start of each new AudioRecord session
     * (e.g., pressing and holding the QQ voice message button).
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
        dcPrevIn = 0f;
        dcPrevOut = 0f;
        rmsEnv = 0.05f;
        cleanHighPass.reset();
        cleanFormant1.reset();
        cleanFormant2.reset();
        cleanLowPass.reset();
    }

    public void setMode(int mode) {
        if (this.currentMode != mode) {
            this.currentMode = mode;
        }
    }

    public int getMode() {
        return currentMode;
    }

    public void setStyle(int style) {
        if (style != STYLE_CLEAN && style != STYLE_EARRAPE) {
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
            default:
                return "原声 (关闭变声)";
        }
    }

    public static String getStyleName(int style) {
        return style == STYLE_EARRAPE ? "💥 炸麦狂暴模式" : "✨ 清爽纯净模式";
    }

    private void updateCleanFiltersIfNeeded() {
        int mode = this.currentMode;
        int sr = this.sampleRate;
        if (mode == lastFilterMode && sr == lastFilterSampleRate) {
            return;
        }
        lastFilterMode = mode;
        lastFilterSampleRate = sr;

        // Strict Nyquist safety margin for QQ/WeChat 16000Hz / 8000Hz voice messages
        float maxSafeFreq = sr * 0.40f;

        if (mode == MODE_BELIAL) {
            // Clean Belial (QQ Silk Codec Optimized):
            // 1. High-pass at 85Hz: prevents sub-bass overload in QQ's Silk LPC predictor
            // 2. Gentle chest resonance at 155Hz (+1.8dB only - deep authority without booming)
            // 3. Cut muddy boxiness at 400Hz (-3.5dB) for crystal clear speech intelligibility
            // 4. Smooth anti-aliasing low-pass at 3800Hz (or 0.40*sr)
            cleanHighPass.setHighPass(sr, 85.0f, 0.707f);
            cleanFormant1.setPeakingEQ(sr, 155.0f, 1.0f, 1.8f);
            cleanFormant2.setPeakingEQ(sr, 400.0f, 1.1f, -3.5f);
            cleanLowPass.setLowPass(sr, Math.min(3800.0f, maxSafeFreq), 0.707f);
        } else if (mode == MODE_YUJIE) {
            // Clean Yujie:
            // 1. Cut male bass below 140Hz
            // 2. Cut 300Hz muddiness (-3.0dB)
            // 3. Gentle presence at 2200Hz (+1.8dB)
            // 4. Low-pass at 5800Hz (or 0.40*sr)
            cleanHighPass.setHighPass(sr, 140.0f, 0.707f);
            cleanFormant1.setPeakingEQ(sr, 300.0f, 1.1f, -3.0f);
            cleanFormant2.setPeakingEQ(sr, Math.min(2200.0f, maxSafeFreq * 0.85f), 1.1f, 1.8f);
            cleanLowPass.setLowPass(sr, Math.min(5800.0f, maxSafeFreq), 0.707f);
        } else {
            // Clean Minion:
            // 1. Cut below 230Hz
            // 2. Cut 450Hz (-2.5dB)
            // 3. Gentle articulation peak at 1750Hz (+2.0dB)
            // 4. Low-pass at 5200Hz (or 0.40*sr)
            cleanHighPass.setHighPass(sr, 230.0f, 0.707f);
            cleanFormant1.setPeakingEQ(sr, 450.0f, 1.1f, -2.5f);
            cleanFormant2.setPeakingEQ(sr, Math.min(1750.0f, maxSafeFreq * 0.80f), 1.2f, 2.0f);
            cleanLowPass.setLowPass(sr, Math.min(5200.0f, maxSafeFreq), 0.707f);
        }
    }

    /**
     * Process 16-bit PCM short array in-place.
     */
    public synchronized void processShorts(short[] samples, int offset, int length) {
        int mode = this.currentMode;
        if (mode == MODE_ORIGINAL || samples == null || length <= 0) {
            return;
        }

        if (this.currentStyle == STYLE_CLEAN) {
            processShortsCleanWSOLA(samples, offset, length, mode);
        } else {
            processShortsEarrape(samples, offset, length, mode);
        }
    }

    // =========================================================================
    //  MODE A: 清爽纯净模式 v4.0 (QQ / WeChat PTT Anti-Clipping WSOLA Engine)
    // =========================================================================

    private void processShortsCleanWSOLA(short[] samples, int offset, int length, int mode) {
        updateCleanFiltersIfNeeded();
        float strength = this.effectStrength;
        int sr = this.sampleRate;
        int channels = this.channelCount;

        // Clean, intelligible pitch ratios tailored for speech clarity
        double pitchRatio;
        if (mode == MODE_BELIAL) {
            // Clean Belial: -3.8 semitones (0.802x) at 100% strength — deep, clear, magnetic Belial voice
            pitchRatio = 1.0 - (0.198 * strength);
            if (pitchRatio < 0.70) pitchRatio = 0.70;
        } else if (mode == MODE_YUJIE) {
            // Clean Yujie: +2.5 semitones (1.155x)
            pitchRatio = 1.0 + (0.155 * strength);
            if (pitchRatio > 1.28) pitchRatio = 1.28;
        } else {
            // Clean Minion: +6.0 semitones (1.414x)
            pitchRatio = 1.0 + (0.414 * strength);
            if (pitchRatio > 1.60) pitchRatio = 1.60;
        }

        // Scale WSOLA window to sample rate (handles 16kHz QQ PTT and 48kHz VoIP equally well)
        final int nominalDelay = Math.max(192, (sr * 24) / 1000); // ~24ms center delay
        final int searchRange  = Math.max(48, (sr * 9) / 1000);   // ~9ms pitch period search radius
        final double fadeStep  = 1.0 / Math.max(192, (sr * 28) / 1000); // ~28ms splice cycle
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

            // 2. Pre-HighPass (removes sub-85Hz rumble & mic plosives before pitch shifting)
            //    Note: We DO NOT use an aggressive noise gate here because QQ's Silk codec has its own
            //    VAD/CNS, and double-gating creates choppy static bursts on consonant beginnings!
            in = cleanHighPass.process(in);

            // 3. Soft Input Pre-Attenuation (-2.5dB pad) so pitch shifter & filters always operate with huge headroom
            in *= 0.75f;

            // 4. Write into WSOLA circular buffer
            delayBuf[writePos] = in;

            // 5. WSOLA Dual-Grain Pitch Shifting with Normalized Cross-Correlation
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

            // Raised-cosine Hanning crossfade (winA + winB == 1.0)
            float winA = 0.5f * (1.0f - (float) Math.cos(2.0 * Math.PI * fadePhase));
            float winB = 1.0f - winA;

            float pitched = sampleA * winA + sampleB * winB;
            writePos = (writePos + 1) & BUF_MASK;

            // 6. Subtractive Formant Shaping & Smooth Low-Pass Filter
            float shaped = cleanFormant1.process(pitched);
            shaped = cleanFormant2.process(shaped);
            shaped = cleanLowPass.process(shaped);

            // 7. Smooth Automatic Gain Control & Silk-Safe Soft Ceiling (max peak <= 0.58 = -4.7 dBFS)
            //    Keeping peak <= 0.58 prevents QQ's post-record AGC/Silk encoder from ever clipping!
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

            int pcm = (int) (out * 32767.0f);
            if (pcm > 32767) pcm = 32767;
            else if (pcm < -32768) pcm = -32768;

            samples[i] = (short) pcm;
            if (channels == 2 && (i + 1) < end) {
                samples[i + 1] = (short) pcm;
            }
        }
    }

    /**
     * Normalized Cross-Correlation WSOLA Splice Alignment:
     * Divides dot-product by candidate energy so the splice pointer never jumps to a loud plosive,
     * and adds a gentle centering bias toward `targetCenterOffset`.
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

        // During silence or very quiet breath, no correlation search is needed—snap directly to center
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
            // Gentle distance penalty so offset stays close to nominal center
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
     * Silk / Opus Codec Safe Limiter:
     * Linear up to 0.45 (-7.0 dBFS), smooth saturation ceiling at 0.58 (-4.7 dBFS).
     * Leaves +4.7 dB of clean headroom for QQ/WeChat's internal post-recording AGC & Silk encoder.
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
    //  MODE B: 炸麦狂暴模式 (EARRAPE / RAGE MODE - v1.0 Raw Demonic Distortion)
    // =========================================================================

    private void processShortsEarrape(short[] samples, int offset, int length, int mode) {
        float strength = this.effectStrength;
        double pitchRatio;
        if (mode == MODE_BELIAL) {
            pitchRatio = 1.0 - (0.32 * strength);
            if (pitchRatio < 0.50) pitchRatio = 0.50;
        } else if (mode == MODE_YUJIE) {
            pitchRatio = 1.0 + (0.16 * strength);
        } else {
            pitchRatio = 1.0 + (0.58 * strength);
        }

        double phaseStep = (1.0 - pitchRatio) / GRAIN_EARRAPE;

        for (int i = offset; i < offset + length; i++) {
            float in = samples[i] / 32768.0f;

            if (Math.abs(in) < 0.0015f) {
                in *= 0.3f;
            }

            delayBuf[writePos] = in;

            double phA = earrapePhase;
            double phB = phA + 0.5;
            if (phB >= 1.0) phB -= 1.0;

            double delayA = phA * GRAIN_EARRAPE;
            double delayB = phB * GRAIN_EARRAPE;

            if (mode == MODE_MINION) {
                vibratoPhase += (2.0 * Math.PI * 6.2) / sampleRate;
                if (vibratoPhase > 2.0 * Math.PI) vibratoPhase -= 2.0 * Math.PI;
                double vibOffset = (Math.sin(vibratoPhase) + 1.0) * 18.0;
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
                out = processBelialEarrapeSample(pitched, strength);
            } else if (mode == MODE_YUJIE) {
                out = processYujieEarrapeSample(pitched, strength);
            } else {
                out = processMinionEarrapeSample(pitched, strength);
            }

            out = softClipEarrape(out);
            int pcm = (int) (out * 32767.0f);
            if (pcm > 32767) pcm = 32767;
            else if (pcm < -32768) pcm = -32768;
            samples[i] = (short) pcm;
        }
    }

    private float processBelialEarrapeSample(float pitched, float strength) {
        if (prevSample <= 0f && pitched > 0f) {
            zeroCrossCounter++;
            if ((zeroCrossCounter & 1) == 0) {
                subOctaveSign = -subOctaveSign;
            }
        }
        prevSample = pitched;

        float rawSub = Math.abs(pitched) * subOctaveSign;
        subOctaveLP += 0.045f * (rawSub - subOctaveLP);

        ringModPhase += (2.0 * Math.PI * 38.0) / sampleRate;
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

        int tap1 = (revPos - (sampleRate * 36 / 1000)) & REV_MASK;
        int tap2 = (revPos - (sampleRate * 78 / 1000)) & REV_MASK;
        int tap3 = (revPos - (sampleRate * 125 / 1000)) & REV_MASK;
        float revSample = reverbBuf[tap1] * 0.48f + reverbBuf[tap2] * 0.32f + reverbBuf[tap3] * 0.18f;
        lpState2 += 0.22f * (revSample - lpState2);
        reverbBuf[revPos] = driven + lpState2 * 0.42f;
        revPos = (revPos + 1) & REV_MASK;

        return (driven * 0.82f + lpState2 * (0.34f * strength)) * 1.25f;
    }

    private float processYujieEarrapeSample(float pitched, float strength) {
        hpState1 += 0.018f * (pitched - hpState1);
        float clean = pitched - hpState1;
        lpState1 += 0.28f * (clean - lpState1);
        float warmBody = lpState1;
        float highAir = clean - warmBody;
        float silkyExciter = (float) Math.tanh(highAir * 1.8f) * (0.38f * strength);
        float yujieCore = clean * 0.72f + warmBody * 0.36f + silkyExciter;

        int tap1 = (revPos - (sampleRate * 24 / 1000)) & REV_MASK;
        int tap2 = (revPos - (sampleRate * 52 / 1000)) & REV_MASK;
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

    private static class BiquadFilter {
        private float b0 = 1f, b1 = 0f, b2 = 0f, a1 = 0f, a2 = 0f;
        private float z1 = 0f, z2 = 0f;

        void reset() {
            z1 = 0f;
            z2 = 0f;
        }

        void setHighPass(int sampleRate, float freq, float q) {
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
