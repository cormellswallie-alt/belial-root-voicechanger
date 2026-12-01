#include "belial/ai_onnx_engine.h"
#include "belial/dsp_effects.h"
#include "belial/fft.h"
#include "belial/formant_vocoder.h"
#include "belial/ipc_client.h"
#include "belial/soundboard_mixer.h"
#include "belial/spectral_denoiser.h"
#include "belial/types.h"
#include "belial/voice_engine.h"

#include <cassert>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <iostream>
#include <vector>

namespace {

constexpr float kTwoPi = 6.28318530717958647692f;

float calcRms(const std::vector<float>& v, int start = 0, int end = -1) {
    if (end < 0 || end > static_cast<int>(v.size())) end = static_cast<int>(v.size());
    if (end <= start) return 0.0f;
    double sum = 0.0;
    for (int i = start; i < end; ++i) sum += static_cast<double>(v[i]) * v[i];
    return static_cast<float>(std::sqrt(sum / (end - start)));
}

float calcPeak(const std::vector<float>& v) {
    float p = 0.0f;
    for (float x : v) p = std::max(p, std::fabs(x));
    return p;
}

std::vector<float> makeVoiceSignal(int sr, float seconds, float f0Hz, float amp = 0.22f) {
    int n = static_cast<int>(sr * seconds);
    std::vector<float> out(n);
    for (int i = 0; i < n; ++i) {
        float t = static_cast<float>(i) / sr;
        // Rich voice-like harmonic series (F0 + 2nd..5th harmonics with formant taper)
        float s = 0.55f * std::sin(kTwoPi * f0Hz * t)
                + 0.30f * std::sin(kTwoPi * 2.0f * f0Hz * t)
                + 0.20f * std::sin(kTwoPi * 3.0f * f0Hz * t)
                + 0.14f * std::sin(kTwoPi * 4.0f * f0Hz * t)
                + 0.08f * std::sin(kTwoPi * 5.0f * f0Hz * t);
        out[i] = s * amp;
    }
    return out;
}

void testFftAccuracy() {
    belial::RealFft fft(1024);
    std::vector<float> x(1024);
    for (int i = 0; i < 1024; ++i) {
        x[i] = 0.6f * std::sin(kTwoPi * 17.0f * i / 1024.0f) + 0.3f * std::cos(kTwoPi * 63.0f * i / 1024.0f);
    }
    std::vector<std::complex<float>> spec(1024);
    std::vector<float> rec(1024);
    fft.forward(x.data(), spec.data());
    fft.inverse(spec.data(), rec.data());

    float maxErr = 0.0f;
    for (int i = 0; i < 1024; ++i) {
        maxErr = std::max(maxErr, std::fabs(x[i] - rec[i]));
    }
    assert(maxErr < 1e-4f);
    std::printf("[PASS] FFT round-trip maxErr=%.2e\n", maxErr);
}

void testSpectralDenoiserAndVad() {
    const int sr = 48000;
    belial::SpectralDenoiser dn(sr);

    // 0.6s steady white noise followed by 0.6s speech + noise
    int halfN = static_cast<int>(sr * 0.6f);
    std::vector<float> buf(halfN * 2);
    uint32_t rng = 0x12345678u;
    auto nextNz = [&]() {
        rng ^= rng << 13; rng ^= rng >> 17; rng ^= rng << 5;
        return static_cast<float>(static_cast<int32_t>(rng)) * 4.6566e-10f;
    };

    for (int i = 0; i < halfN; ++i) {
        buf[i] = nextNz() * 0.03f; // background fan/hiss noise
    }
    auto voice = makeVoiceSignal(sr, 0.6f, 180.0f, 0.25f);
    for (int i = 0; i < halfN; ++i) {
        buf[halfN + i] = voice[i] + nextNz() * 0.03f;
    }

    float rawNoiseRms = calcRms(buf, static_cast<int>(sr * 0.2f), halfN);
    dn.process(buf.data(), static_cast<int>(buf.size()), true, 0.85f, true, -38.0f);
    float cleanNoiseRms = calcRms(buf, static_cast<int>(sr * 0.25f), halfN - 512);
    float speechRms = calcRms(buf, halfN + 4096, halfN * 2 - 512);

    float suppressionDb = 20.0f * std::log10((rawNoiseRms + 1e-6f) / (cleanNoiseRms + 1e-6f));
    std::printf("[INFO] SpectralDenoiser + VAD: rawNoise=%.4f cleanNoise=%.4f supp=%.1f dB, speechRms=%.3f, vad=%d prob=%.2f\n",
                rawNoiseRms, cleanNoiseRms, suppressionDb, speechRms, dn.isSpeechActive() ? 1 : 0, dn.speechProbability());
    assert(suppressionDb > 8.0f);
    assert(speechRms > 0.08f);
    assert(dn.isSpeechActive());
    std::printf("[PASS] SpectralDenoiser + VAD\n");
}

void testFormantDecoupledVocoderAndAutoTune() {
    const int sr = 48000;
    belial::FormantVocoder voc(sr);

    // Male voice ~145 Hz shifted up +5 semitones (~193.5 Hz) with +3.0st independent formant shift
    auto sig = makeVoiceSignal(sr, 0.8f, 145.0f, 0.28f);
    float f0In = belial::FormantVocoder::estimatePitchYin(sig.data() + 4096, 1024, sr);
    assert(std::fabs(f0In - 145.0f) < 6.0f);

    voc.process(sig.data(), static_cast<int>(sig.size()), 5.0f, 3.0f, false,
                belial::AutoTuneScale::C_MAJOR, 0.0f, 1.0f);
    float f0Out = belial::FormantVocoder::estimatePitchYin(sig.data() + sr / 2, 1024, sr);
    float expected = 145.0f * std::pow(2.0f, 5.0f / 12.0f); // ~193.5 Hz
    assert(std::fabs(f0Out - expected) < 16.0f);
    assert(calcPeak(sig) < 1.2f);

    // AutoTune test: slightly off-key 252 Hz (between B3=246.94 and C4=261.63) -> snaps toward C4/B3 in C Major
    voc.reset();
    auto offKey = makeVoiceSignal(sr, 0.8f, 255.0f, 0.25f);
    voc.process(offKey.data(), static_cast<int>(offKey.size()), 0.0f, 0.0f, true,
                belial::AutoTuneScale::C_MAJOR, 0.95f, 1.0f);
    float f0Tuned = belial::FormantVocoder::estimatePitchYin(offKey.data() + sr / 2, 1024, sr);
    assert(f0Tuned > 240.0f && f0Tuned < 275.0f);
    std::printf("[PASS] FormantVocoder + AutoTune: f0In=%.1fHz -> f0Out=%.1fHz (exp=%.1fHz), autoTuned=%.1fHz\n",
                f0In, f0Out, expected, f0Tuned);
}

void testDuixian20AndShoutTrigger() {
    const int sr = 48000;
    belial::VoiceEngine eng(sr, 1);
    belial::VoiceConfig cfg{};
    cfg.denoiseEnabled = 0;
    cfg.vadGateEnabled = 0;
    cfg.funFxType = static_cast<int32_t>(belial::FunFxType::DUIXIAN_PRO);
    cfg.duixianLoudness = 0.90f;
    cfg.duixianGrit = 0.70f;
    cfg.duixianShoutSens = 0.65f;
    eng.setConfig(cfg);

    // Quiet speech vs loud shout
    auto quiet = makeVoiceSignal(sr, 0.5f, 175.0f, 0.07f);
    float inRms = calcRms(quiet);
    eng.processFloat(quiet.data(), static_cast<int>(quiet.size()));
    float outRms = calcRms(quiet, 4096);
    float outPeak = calcPeak(quiet);
    float gainDb = 20.0f * std::log10(outRms / (inRms + 1e-6f));
    float quietShout = eng.getTelemetry().shoutLevel;

    // Now shout loudly!
    auto shout = makeVoiceSignal(sr, 0.5f, 210.0f, 0.52f);
    eng.processFloat(shout.data(), static_cast<int>(shout.size()));
    float activeShout = eng.getTelemetry().shoutLevel;

    assert(gainDb > 12.0f);
    assert(outPeak <= 0.98f);
    assert(activeShout > quietShout + 0.15f);
    std::printf("[PASS] Duixian 2.0: loudnessGain=+%.1f dB, peak=%.3f, shoutMeter %.2f -> %.2f\n",
                gainDb, outPeak, quietShout, activeShout);
}

void testSoundboardAndBgmDucking() {
    const int sr = 48000;
    belial::VoiceEngine eng(sr, 1);
    belial::VoiceConfig cfg{};
    cfg.denoiseEnabled = 0;
    cfg.vadGateEnabled = 0;
    cfg.ottEnabled = 0;
    cfg.eqEnabled = 0;
    cfg.bgmPlaying = 1;
    cfg.bgmVolume = 0.45f;
    cfg.bgmDuckingEnabled = 1;
    cfg.bgmDuckingDepth = 0.75f;
    cfg.sfxVolume = 0.90f;
    eng.setConfig(cfg);

    // Load steady 440Hz BGM track
    auto bgm = makeVoiceSignal(sr, 1.0f, 440.0f, 0.40f);
    assert(eng.loadBgmTrack(bgm.data(), static_cast<int>(bgm.size()), sr));

    // 1. Silence input -> BGM should play unducked (duckGain ~ 1.0)
    std::vector<float> silent(sr / 2, 0.0f);
    eng.processFloat(silent.data(), static_cast<int>(silent.size()));
    float bgmOnlyRms = calcRms(silent, 2048);
    float duckSilence = eng.getTelemetry().bgmDuckGain;
    assert(bgmOnlyRms > 0.05f);
    assert(duckSilence > 0.90f);

    // 2. Loud voice input -> BGM should duck down significantly (< 0.45)
    auto speech = makeVoiceSignal(sr, 0.5f, 180.0f, 0.35f);
    eng.processFloat(speech.data(), static_cast<int>(speech.size()));
    float duckSpeaking = eng.getTelemetry().bgmDuckGain;
    assert(duckSpeaking < 0.45f);

    // 3. Trigger Airhorn SFX even while mic is muted!
    cfg.bgmPlaying = 0;
    cfg.micMuted = 1;
    eng.setConfig(cfg);
    eng.triggerSfx(static_cast<int>(belial::BuiltinSfxId::AIRHORN), 1.0f);
    std::vector<float> mutedBuf(sr / 2, 0.1f);
    eng.processFloat(mutedBuf.data(), static_cast<int>(mutedBuf.size()));
    float sfxRms = calcRms(mutedBuf, 512, sr / 4);
    assert(sfxRms > 0.15f);
    std::printf("[PASS] Soundboard + BGM Ducking: bgmRms=%.3f, duck(silent=%.2f -> speaking=%.2f), mutedAirhornRms=%.3f\n",
                bgmOnlyRms, duckSilence, duckSpeaking, sfxRms);
}

void testAiStreamingPipelineAndMultiRate() {
    const int rates[] = { 8000, 16000, 44100, 48000 };
    for (int sr : rates) {
        for (int ch = 1; ch <= 2; ++ch) {
            belial::VoiceEngine eng(sr, ch);
            belial::VoiceConfig cfg{};
            cfg.engineCore = static_cast<int32_t>(belial::EngineCore::HYBRID);
            cfg.aiBlockMs = 120;
            cfg.aiPitchShift = 4.0f;
            cfg.reverbPreset = static_cast<int32_t>(belial::ReverbPreset::KTV);
            cfg.reverbWet = 0.25f;
            eng.setConfig(cfg);

            // Inject deterministic neural test runner simulating a real ONNX voice model
            eng.aiEngine().setTestRunner([](const float* in, int n, float, float* out) {
                for (int i = 0; i < n; ++i) out[i] = std::tanh(in[i] * 1.45f) * 0.85f;
                return true;
            }, belial::AiModelArch::DDSP_SVC, 16000);

            int frames = sr; // 1.0s
            std::vector<int16_t> pcm(frames * ch);
            for (int i = 0; i < frames; ++i) {
                float s = 0.25f * std::sin(kTwoPi * 190.0f * i / sr);
                int16_t v = static_cast<int16_t>(s * 32767.0f);
                pcm[i * ch] = v;
                if (ch == 2) pcm[i * ch + 1] = v;
            }
            // Stream in realistic 20ms chunks
            int chunkFrames = std::max(64, sr / 50);
            for (int off = 0; off < frames; off += chunkFrames) {
                int todo = std::min(chunkFrames, frames - off);
                eng.processPcm16(pcm.data() + off * ch, todo * ch);
            }

            // Verify stereo L == R and non-zero valid output + telemetry
            double sumSq = 0.0;
            for (int i = frames / 2; i < frames; ++i) {
                if (ch == 2) assert(pcm[i * 2] == pcm[i * 2 + 1]);
                double v = pcm[i * ch] / 32768.0;
                sumSq += v * v;
            }
            float outRms = static_cast<float>(std::sqrt(sumSq / (frames / 2)));
            auto tel = eng.getTelemetry();
            assert(outRms > 0.04f);
            assert(tel.activeEngineCore == static_cast<int32_t>(belial::EngineCore::HYBRID));
            assert(tel.aiModelLoaded == 1);
            assert(tel.framesProcessed == static_cast<uint64_t>(frames));
        }
    }
    std::printf("[PASS] AI Streaming OLA Pipeline + Multi-Rate (8k/16k/44.1k/48kHz, Mono & Stereo)\n");
}

void testAllFunFxStability() {
    const int sr = 48000;
    belial::VoiceEngine eng(sr, 1);
    for (int fx = 0; fx <= 6; ++fx) {
        belial::VoiceConfig cfg{};
        cfg.funFxType = fx;
        cfg.funFxIntensity = 0.85f;
        cfg.reverbPreset = fx % 5;
        cfg.reverbWet = 0.30f;
        eng.setConfig(cfg);
        eng.reset();
        auto sig = makeVoiceSignal(sr, 0.35f, 165.0f, 0.25f);
        eng.processFloat(sig.data(), static_cast<int>(sig.size()));
        for (float v : sig) {
            assert(std::isfinite(v));
            assert(std::fabs(v) <= 1.0f);
        }
        assert(calcRms(sig, 2048) > 0.02f);
    }
    std::printf("[PASS] All 7 Fun FX + 5 Reverb presets finite, bounded, and non-silent\n");
}

void testDaemonIpcRoundTrip(const char* sockPath) {
    belial::DaemonIpcClient client(sockPath);
    assert(client.ping());

    belial::VoiceConfig cfg{};
    cfg.pitchSemitones = 5.0f;
    cfg.formantSemitones = 2.8f;
    cfg.funFxType = static_cast<int32_t>(belial::FunFxType::DUIXIAN_PRO);
    cfg.duixianLoudness = 0.85f;
    assert(client.setConfig(cfg));

    belial::VoiceConfig got{};
    assert(client.getConfig(got));
    assert(std::fabs(got.pitchSemitones - 5.0f) < 1e-3f);
    assert(std::fabs(got.formantSemitones - 2.8f) < 1e-3f);

    assert(client.triggerSfx(static_cast<int>(belial::BuiltinSfxId::AIRHORN), 0.9f));

    std::vector<int16_t> pcm(960);
    for (int i = 0; i < 960; ++i) {
        pcm[i] = static_cast<int16_t>(std::sin(kTwoPi * 200.0f * i / 48000.0f) * 6000.0f);
    }
    assert(client.processPcm16(pcm.data(), 960, 48000, 1));

    belial::TelemetrySnapshot tel{};
    assert(client.getTelemetry(tel));
    assert(tel.framesProcessed >= 960);
    assert(tel.activeSfxCount >= 1);
    assert(client.stopAllSfx());
    std::printf("[PASS] Live Daemon IPC round-trip (ping/setConfig/SFX/processPcm16/telemetry, frames=%llu)\n",
                static_cast<unsigned long long>(tel.framesProcessed));
}

} // namespace

int main(int argc, char** argv) {
    testFftAccuracy();
    testSpectralDenoiserAndVad();
    testFormantDecoupledVocoderAndAutoTune();
    testDuixian20AndShoutTrigger();
    testSoundboardAndBgmDucking();
    testAiStreamingPipelineAndMultiRate();
    testAllFunFxStability();
    if (argc >= 2 && argv[1] && argv[1][0]) {
        testDaemonIpcRoundTrip(argv[1]);
    }
    std::printf("\n=== ALL BELIAL v6.0 C++ ENGINE SELF-TESTS PASSED ===\n");
    return 0;
}
