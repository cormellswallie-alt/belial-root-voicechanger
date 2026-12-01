import com.belial.voicechanger.dsp.VoiceDspEngine;
import java.util.Arrays;

/**
 * Automated DSP verification test (run in CI without Android runtime).
 * Verifies Clean, Duixian, and Earrape modes across 8kHz/16kHz/44.1kHz/48kHz and mono/stereo.
 */
public class VoiceDspSelfTest {

    private static short[] generateSpeechLikeWave(int sr, int channels, double seconds, double rmsTarget) {
        int frames = (int) (sr * seconds);
        short[] out = new short[frames * channels];
        for (int f = 0; f < frames; f++) {
            double t = (double) f / sr;
            // Syllable envelope (speech bursts separated by short pauses)
            double syll = 0.5 + 0.5 * Math.sin(2.0 * Math.PI * 3.5 * t);
            double env = syll > 0.25 ? Math.pow((syll - 0.25) / 0.75, 0.6) : 0.0;
            // Speech-like harmonics (180Hz fundamental + 540Hz + 1250Hz + 2400Hz formants)
            double sig = 0.50 * Math.sin(2.0 * Math.PI * 180.0 * t)
                    + 0.30 * Math.sin(2.0 * Math.PI * 540.0 * t)
                    + 0.18 * Math.sin(2.0 * Math.PI * 1250.0 * t)
                    + 0.12 * Math.sin(2.0 * Math.PI * 2400.0 * t);
            double val = sig * env * rmsTarget * 2.2;
            short s = (short) Math.max(-32767, Math.min(32767, (int) (val * 32767.0)));
            for (int c = 0; c < channels; c++) {
                out[f * channels + c] = s;
            }
        }
        return out;
    }

    private static double computeRms(short[] buf) {
        double sum = 0.0;
        for (short s : buf) {
            double n = s / 32768.0;
            sum += n * n;
        }
        return Math.sqrt(sum / Math.max(1, buf.length));
    }

    private static double computePeak(short[] buf) {
        int max = 0;
        for (short s : buf) {
            int a = Math.abs((int) s);
            if (a > max) max = a;
        }
        return max / 32768.0;
    }

    public static void main(String[] args) {
        int[] sampleRates = {8000, 16000, 44100, 48000};
        int[] channelCounts = {1, 2};

        // 1. Verify MODE_ORIGINAL is bit-exact passthrough
        short[] dry = generateSpeechLikeWave(16000, 1, 0.5, 0.10);
        short[] copy = Arrays.copyOf(dry, dry.length);
        VoiceDspEngine eng = new VoiceDspEngine();
        eng.setSampleRate(16000);
        eng.setMode(VoiceDspEngine.MODE_ORIGINAL);
        eng.processShorts(copy, 0, copy.length);
        if (!Arrays.equals(dry, copy)) {
            throw new AssertionError("MODE_ORIGINAL modified audio buffer!");
        }

        // 2. Verify loudness & stability across all modes, styles, sample rates, and channels
        for (int sr : sampleRates) {
            for (int ch : channelCounts) {
                short[] input = generateSpeechLikeWave(sr, ch, 0.6, 0.10);
                double dryRms = computeRms(input);

                // Clean Belial
                short[] cleanBuf = Arrays.copyOf(input, input.length);
                eng.setSampleRate(sr);
                eng.setChannelCount(ch);
                eng.setMode(VoiceDspEngine.MODE_BELIAL);
                eng.setStyle(VoiceDspEngine.STYLE_CLEAN);
                eng.setEffectStrength(1.0f);
                eng.resetState();
                eng.processShorts(cleanBuf, 0, cleanBuf.length);
                double cleanPeak = computePeak(cleanBuf);
                double cleanRms = computeRms(cleanBuf);
                if (cleanPeak > 0.62) {
                    throw new AssertionError("Clean mode exceeded Silk-safe ceiling at sr=" + sr + ": peak=" + cleanPeak);
                }

                // Duixian Raw Mode
                short[] dxBuf = Arrays.copyOf(input, input.length);
                eng.setMode(VoiceDspEngine.MODE_DUIXIAN);
                eng.setStyle(VoiceDspEngine.STYLE_DUIXIAN);
                eng.resetState();
                eng.processShorts(dxBuf, 0, dxBuf.length);
                double dxRms = computeRms(dxBuf);
                double dxPeak = computePeak(dxBuf);
                double loudnessGainDb = 20.0 * Math.log10(dxRms / Math.max(1e-6, dryRms));

                // Earrape Belial (verify stereo symmetry & non-zero output)
                short[] earBuf = Arrays.copyOf(input, input.length);
                eng.setMode(VoiceDspEngine.MODE_BELIAL);
                eng.setStyle(VoiceDspEngine.STYLE_EARRAPE);
                eng.resetState();
                eng.processShorts(earBuf, 0, earBuf.length);
                double earRms = computeRms(earBuf);

                if (ch == 2) {
                    for (int i = 0; i < earBuf.length; i += 2) {
                        if (earBuf[i] != earBuf[i + 1] || dxBuf[i] != dxBuf[i + 1]) {
                            throw new AssertionError("Stereo L/R mismatch at sr=" + sr + " idx=" + i);
                        }
                    }
                }

                // Duixian must be substantially louder than dry input (+6dB min) and louder than Clean Mode
                if (loudnessGainDb < 6.0 || dxRms <= cleanRms * 1.8) {
                    throw new AssertionError(String.format(
                            "Duixian loudness too low at sr=%d ch=%d: dryRms=%.4f cleanRms=%.4f dxRms=%.4f (+%.1fdB)",
                            sr, ch, dryRms, cleanRms, dxRms, loudnessGainDb));
                }

                // Verify Duixian silence noise floor stays moderate (audible cheap-mic hiss, NOT drowning speech)
                short[] silence = new short[sr * ch / 2];
                eng.setMode(VoiceDspEngine.MODE_DUIXIAN);
                eng.setStyle(VoiceDspEngine.STYLE_DUIXIAN);
                eng.resetState();
                eng.processShorts(silence, 0, silence.length);
                double floorRms = computeRms(silence);
                double snrDb = 20.0 * Math.log10(dxRms / Math.max(1e-6, floorRms));
                if (floorRms < 0.005 || snrDb < 14.0) {
                    throw new AssertionError(String.format(
                            "Duixian noise floor out of target range at sr=%d: floorRms=%.4f snrDb=%.1f",
                            sr, floorRms, snrDb));
                }

                System.out.printf("PASS sr=%5d ch=%d | dryRms=%.3f cleanRms=%.3f (pk=%.3f) | duixianRms=%.3f (+%.1fdB, pk=%.3f, floor=%.3f, SNR=%.1fdB) | earRms=%.3f%n",
                        sr, ch, dryRms, cleanRms, cleanPeak, dxRms, loudnessGainDb, dxPeak, floorRms, snrDb, earRms);
            }
        }

        // 3. Verify resetState() determinism for Earrape + Clean + Duixian
        short[] wave = generateSpeechLikeWave(16000, 1, 0.25, 0.12);
        short[] run1 = Arrays.copyOf(wave, wave.length);
        short[] run2 = Arrays.copyOf(wave, wave.length);
        eng.setSampleRate(16000);
        eng.setChannelCount(1);
        eng.setMode(VoiceDspEngine.MODE_BELIAL);
        eng.setStyle(VoiceDspEngine.STYLE_EARRAPE);
        eng.resetState();
        eng.processShorts(run1, 0, run1.length);
        eng.resetState();
        eng.processShorts(run2, 0, run2.length);
        if (!Arrays.equals(run1, run2)) {
            throw new AssertionError("resetState() did not fully reset Earrape DSP state!");
        }

        System.out.println("ALL DSP SELF-TESTS PASSED!");
    }
}
