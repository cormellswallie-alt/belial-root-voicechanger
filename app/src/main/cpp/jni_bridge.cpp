#include "belial/ipc_client.h"
#include "belial/types.h"
#include "belial/voice_engine.h"

#include <android/log.h>
#include <cstring>
#include <jni.h>
#include <memory>
#include <mutex>
#include <string>

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "BelialJNI", __VA_ARGS__)

namespace {

belial::DaemonIpcClient& getDaemonClient() {
    static belial::DaemonIpcClient client(belial::kDefaultDaemonSocket);
    return client;
}

belial::VoiceConfig parseConfigArrays(JNIEnv* env, jintArray jInts, jfloatArray jFloats,
                                      jstring jModelPath, jstring jEncoderPath) {
    belial::VoiceConfig cfg{};
    if (jInts && env->GetArrayLength(jInts) >= 15) {
        jint iv[15];
        env->GetIntArrayRegion(jInts, 0, 15, iv);
        cfg.enabled           = iv[0];
        cfg.micMuted          = iv[1];
        cfg.engineCore        = iv[2];
        cfg.denoiseEnabled    = iv[3];
        cfg.vadGateEnabled    = iv[4];
        cfg.autoTuneEnabled   = iv[5];
        cfg.autoTuneScale     = iv[6];
        cfg.eqEnabled         = iv[7];
        cfg.ottEnabled        = iv[8];
        cfg.funFxType         = iv[9];
        cfg.reverbPreset      = iv[10];
        cfg.bgmPlaying        = iv[11];
        cfg.bgmLoop           = iv[12];
        cfg.bgmDuckingEnabled = iv[13];
        cfg.aiBlockMs         = iv[14];
    }
    if (jFloats && env->GetArrayLength(jFloats) >= 20) {
        jfloat fv[20];
        env->GetFloatArrayRegion(jFloats, 0, 20, fv);
        cfg.denoiseStrength   = fv[0];
        cfg.vadThresholdDb    = fv[1];
        cfg.pitchSemitones    = fv[2];
        cfg.formantSemitones  = fv[3];
        cfg.dryWetMix         = fv[4];
        cfg.autoTuneStrength  = fv[5];
        cfg.eqLowGainDb       = fv[6];
        cfg.eqMidGainDb       = fv[7];
        cfg.eqHighGainDb      = fv[8];
        cfg.ottAmount         = fv[9];
        cfg.duixianLoudness   = fv[10];
        cfg.duixianGrit       = fv[11];
        cfg.duixianShoutSens  = fv[12];
        cfg.funFxIntensity    = fv[13];
        cfg.reverbWet         = fv[14];
        cfg.sfxVolume         = fv[15];
        cfg.bgmVolume         = fv[16];
        cfg.bgmDuckingDepth   = fv[17];
        cfg.outputGainDb      = fv[18];
        cfg.aiPitchShift      = fv[19];
    }
    if (jModelPath) {
        const char* p = env->GetStringUTFChars(jModelPath, nullptr);
        if (p) {
            std::strncpy(cfg.aiModelPath, p, belial::kMaxPathLen - 1);
            env->ReleaseStringUTFChars(jModelPath, p);
        }
    }
    if (jEncoderPath) {
        const char* p = env->GetStringUTFChars(jEncoderPath, nullptr);
        if (p) {
            std::strncpy(cfg.aiEncoderPath, p, belial::kMaxPathLen - 1);
            env->ReleaseStringUTFChars(jEncoderPath, p);
        }
    }
    cfg.sanitize();
    return cfg;
}

void packTelemetry(JNIEnv* env, const belial::TelemetrySnapshot& t, jfloatArray outArr) {
    if (!outArr || env->GetArrayLength(outArr) < 12 + belial::kSpectrumBins) return;
    jfloat buf[12 + belial::kSpectrumBins];
    buf[0]  = t.inputRmsDb;
    buf[1]  = t.inputPeakDb;
    buf[2]  = t.outputRmsDb;
    buf[3]  = t.outputPeakDb;
    buf[4]  = t.detectedPitchHz;
    buf[5]  = t.processLatencyMs;
    buf[6]  = t.shoutLevel;
    buf[7]  = t.bgmDuckGain;
    buf[8]  = static_cast<float>(t.vadActive);
    buf[9]  = static_cast<float>(t.activeEngineCore);
    buf[10] = static_cast<float>(t.aiModelLoaded);
    buf[11] = static_cast<float>(t.aiArchType);
    for (int i = 0; i < belial::kSpectrumBins; ++i) {
        buf[12 + i] = t.spectrumBins[i];
    }
    env->SetFloatArrayRegion(outArr, 0, 12 + belial::kSpectrumBins, buf);
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_belial_voicechanger_nativebridge_NativeVoiceEngine_nativeCreate(
    JNIEnv*, jclass, jint sampleRate, jint channels) {
    auto* eng = new belial::VoiceEngine(sampleRate, channels);
    return reinterpret_cast<jlong>(eng);
}

JNIEXPORT void JNICALL
Java_com_belial_voicechanger_nativebridge_NativeVoiceEngine_nativeDestroy(
    JNIEnv*, jclass, jlong handle) {
    delete reinterpret_cast<belial::VoiceEngine*>(handle);
}

JNIEXPORT void JNICALL
Java_com_belial_voicechanger_nativebridge_NativeVoiceEngine_nativeSetFormat(
    JNIEnv*, jclass, jlong handle, jint sampleRate, jint channels) {
    auto* eng = reinterpret_cast<belial::VoiceEngine*>(handle);
    if (eng) eng->setFormat(sampleRate, channels);
}

JNIEXPORT void JNICALL
Java_com_belial_voicechanger_nativebridge_NativeVoiceEngine_nativeReset(
    JNIEnv*, jclass, jlong handle) {
    auto* eng = reinterpret_cast<belial::VoiceEngine*>(handle);
    if (eng) eng->reset();
}

JNIEXPORT void JNICALL
Java_com_belial_voicechanger_nativebridge_NativeVoiceEngine_nativeSetConfig(
    JNIEnv* env, jclass, jlong handle, jintArray jInts, jfloatArray jFloats,
    jstring jModelPath, jstring jEncoderPath) {
    auto* eng = reinterpret_cast<belial::VoiceEngine*>(handle);
    if (!eng) return;
    belial::VoiceConfig cfg = parseConfigArrays(env, jInts, jFloats, jModelPath, jEncoderPath);
    eng->setConfig(cfg);
}

JNIEXPORT void JNICALL
Java_com_belial_voicechanger_nativebridge_NativeVoiceEngine_nativeProcessShorts(
    JNIEnv* env, jclass, jlong handle, jshortArray jData, jint offset, jint length) {
    auto* eng = reinterpret_cast<belial::VoiceEngine*>(handle);
    if (!eng || !jData || length <= 0) return;
    jint arrLen = env->GetArrayLength(jData);
    if (offset < 0 || offset + length > arrLen) return;
    jshort* ptr = env->GetShortArrayElements(jData, nullptr);
    if (!ptr) return;
    eng->processPcm16(reinterpret_cast<int16_t*>(ptr + offset), length);
    env->ReleaseShortArrayElements(jData, ptr, 0);
}

JNIEXPORT void JNICALL
Java_com_belial_voicechanger_nativebridge_NativeVoiceEngine_nativeProcessFloats(
    JNIEnv* env, jclass, jlong handle, jfloatArray jData, jint offset, jint length) {
    auto* eng = reinterpret_cast<belial::VoiceEngine*>(handle);
    if (!eng || !jData || length <= 0) return;
    jint arrLen = env->GetArrayLength(jData);
    if (offset < 0 || offset + length > arrLen) return;
    jfloat* ptr = env->GetFloatArrayElements(jData, nullptr);
    if (!ptr) return;
    eng->processFloat(ptr + offset, length);
    env->ReleaseFloatArrayElements(jData, ptr, 0);
}

JNIEXPORT void JNICALL
Java_com_belial_voicechanger_nativebridge_NativeVoiceEngine_nativeTriggerSfx(
    JNIEnv*, jclass, jlong handle, jint sfxId, jfloat gain) {
    auto* eng = reinterpret_cast<belial::VoiceEngine*>(handle);
    if (eng) eng->triggerSfx(sfxId, gain);
}

JNIEXPORT void JNICALL
Java_com_belial_voicechanger_nativebridge_NativeVoiceEngine_nativeStopAllSfx(
    JNIEnv*, jclass, jlong handle) {
    auto* eng = reinterpret_cast<belial::VoiceEngine*>(handle);
    if (eng) eng->stopAllSfx();
}

JNIEXPORT jboolean JNICALL
Java_com_belial_voicechanger_nativebridge_NativeVoiceEngine_nativeLoadCustomSfx(
    JNIEnv* env, jclass, jlong handle, jint slotId, jfloatArray jPcm, jint sampleRate) {
    auto* eng = reinterpret_cast<belial::VoiceEngine*>(handle);
    if (!eng || !jPcm) return JNI_FALSE;
    jint len = env->GetArrayLength(jPcm);
    jfloat* ptr = env->GetFloatArrayElements(jPcm, nullptr);
    if (!ptr) return JNI_FALSE;
    bool ok = eng->loadCustomSfx(slotId, ptr, len, sampleRate);
    env->ReleaseFloatArrayElements(jPcm, ptr, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_belial_voicechanger_nativebridge_NativeVoiceEngine_nativeLoadBgmPcm16(
    JNIEnv* env, jclass, jlong handle, jshortArray jPcm, jint sampleRate) {
    auto* eng = reinterpret_cast<belial::VoiceEngine*>(handle);
    if (!eng || !jPcm) return JNI_FALSE;
    jint len = env->GetArrayLength(jPcm);
    jshort* ptr = env->GetShortArrayElements(jPcm, nullptr);
    if (!ptr) return JNI_FALSE;
    std::vector<float> flt(static_cast<size_t>(len));
    for (jint i = 0; i < len; ++i) flt[i] = ptr[i] / 32768.0f;
    env->ReleaseShortArrayElements(jPcm, ptr, JNI_ABORT);
    bool ok = eng->loadBgmTrack(flt.data(), len, sampleRate);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_belial_voicechanger_nativebridge_NativeVoiceEngine_nativeSetBgmPlaying(
    JNIEnv*, jclass, jlong handle, jboolean playing, jboolean restart) {
    auto* eng = reinterpret_cast<belial::VoiceEngine*>(handle);
    if (eng) eng->setBgmPlaying(playing == JNI_TRUE, restart == JNI_TRUE);
}

JNIEXPORT jstring JNICALL
Java_com_belial_voicechanger_nativebridge_NativeVoiceEngine_nativeLoadAiModel(
    JNIEnv* env, jclass, jlong handle, jstring jModelPath, jstring jEncoderPath, jboolean useNnapi) {
    auto* eng = reinterpret_cast<belial::VoiceEngine*>(handle);
    if (!eng || !jModelPath) return env->NewStringUTF("ERR:Invalid engine or path");
    const char* mp = env->GetStringUTFChars(jModelPath, nullptr);
    const char* ep = jEncoderPath ? env->GetStringUTFChars(jEncoderPath, nullptr) : nullptr;
    std::string mStr = mp ? mp : "";
    std::string eStr = ep ? ep : "";
    if (mp) env->ReleaseStringUTFChars(jModelPath, mp);
    if (ep) env->ReleaseStringUTFChars(jEncoderPath, ep);

    bool ok = eng->loadAiModel(mStr, eStr, useNnapi == JNI_TRUE);
    auto info = eng->getAiModelInfo();
    std::string res = ok
        ? ("OK:" + std::to_string(static_cast<int>(info.arch)) + ":" + std::to_string(info.modelSampleRate) + ":" + info.inputSummary)
        : ("ERR:" + info.lastError);
    return env->NewStringUTF(res.c_str());
}

JNIEXPORT void JNICALL
Java_com_belial_voicechanger_nativebridge_NativeVoiceEngine_nativeUnloadAiModel(
    JNIEnv*, jclass, jlong handle) {
    auto* eng = reinterpret_cast<belial::VoiceEngine*>(handle);
    if (eng) eng->unloadAiModel();
}

JNIEXPORT void JNICALL
Java_com_belial_voicechanger_nativebridge_NativeVoiceEngine_nativeGetTelemetry(
    JNIEnv* env, jclass, jlong handle, jfloatArray outArr) {
    auto* eng = reinterpret_cast<belial::VoiceEngine*>(handle);
    if (!eng) return;
    packTelemetry(env, eng->getTelemetry(), outArr);
}

// --- Daemon IPC Bridge Methods ---

JNIEXPORT jboolean JNICALL
Java_com_belial_voicechanger_nativebridge_NativeVoiceEngine_daemonPing(JNIEnv*, jclass) {
    return getDaemonClient().ping() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_belial_voicechanger_nativebridge_NativeVoiceEngine_daemonSetConfig(
    JNIEnv* env, jclass, jintArray jInts, jfloatArray jFloats, jstring jModelPath, jstring jEncoderPath) {
    belial::VoiceConfig cfg = parseConfigArrays(env, jInts, jFloats, jModelPath, jEncoderPath);
    return getDaemonClient().setConfig(cfg) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_belial_voicechanger_nativebridge_NativeVoiceEngine_daemonGetTelemetry(
    JNIEnv* env, jclass, jfloatArray outArr) {
    belial::TelemetrySnapshot t{};
    if (!getDaemonClient().getTelemetry(t)) return JNI_FALSE;
    packTelemetry(env, t, outArr);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_belial_voicechanger_nativebridge_NativeVoiceEngine_daemonTriggerSfx(
    JNIEnv*, jclass, jint sfxId, jfloat gain) {
    return getDaemonClient().triggerSfx(sfxId, gain) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_belial_voicechanger_nativebridge_NativeVoiceEngine_daemonStopAllSfx(JNIEnv*, jclass) {
    return getDaemonClient().stopAllSfx() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_belial_voicechanger_nativebridge_NativeVoiceEngine_daemonLoadCustomSfx(
    JNIEnv* env, jclass, jint slotId, jfloatArray jPcm, jint sampleRate) {
    if (!jPcm) return JNI_FALSE;
    jint len = env->GetArrayLength(jPcm);
    jfloat* ptr = env->GetFloatArrayElements(jPcm, nullptr);
    if (!ptr) return JNI_FALSE;
    bool ok = getDaemonClient().loadCustomSfx(slotId, ptr, len, sampleRate);
    env->ReleaseFloatArrayElements(jPcm, ptr, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_belial_voicechanger_nativebridge_NativeVoiceEngine_daemonLoadBgmPcm16(
    JNIEnv* env, jclass, jshortArray jPcm, jint sampleRate) {
    if (!jPcm) return JNI_FALSE;
    jint len = env->GetArrayLength(jPcm);
    jshort* ptr = env->GetShortArrayElements(jPcm, nullptr);
    if (!ptr) return JNI_FALSE;
    bool ok = getDaemonClient().loadBgmPcm16(reinterpret_cast<const int16_t*>(ptr), len, sampleRate);
    env->ReleaseShortArrayElements(jPcm, ptr, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_belial_voicechanger_nativebridge_NativeVoiceEngine_daemonSetBgmControl(
    JNIEnv*, jclass, jboolean playing, jboolean restart) {
    return getDaemonClient().setBgmControl(playing == JNI_TRUE, restart == JNI_TRUE) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_belial_voicechanger_nativebridge_NativeVoiceEngine_daemonLoadAiModel(
    JNIEnv* env, jclass, jstring jModelPath, jstring jEncoderPath, jboolean useNnapi) {
    if (!jModelPath) return JNI_FALSE;
    const char* mp = env->GetStringUTFChars(jModelPath, nullptr);
    const char* ep = jEncoderPath ? env->GetStringUTFChars(jEncoderPath, nullptr) : nullptr;
    bool ok = getDaemonClient().loadAiModel(mp ? mp : "", ep ? ep : "", useNnapi == JNI_TRUE);
    if (mp) env->ReleaseStringUTFChars(jModelPath, mp);
    if (ep) env->ReleaseStringUTFChars(jEncoderPath, ep);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_belial_voicechanger_nativebridge_NativeVoiceEngine_daemonProcessShorts(
    JNIEnv* env, jclass, jshortArray jData, jint offset, jint length, jint sampleRate, jint channels) {
    if (!jData || length <= 0) return JNI_FALSE;
    jint arrLen = env->GetArrayLength(jData);
    if (offset < 0 || offset + length > arrLen) return JNI_FALSE;
    jshort* ptr = env->GetShortArrayElements(jData, nullptr);
    if (!ptr) return JNI_FALSE;
    bool ok = getDaemonClient().processPcm16(reinterpret_cast<int16_t*>(ptr + offset), length, sampleRate, channels);
    env->ReleaseShortArrayElements(jData, ptr, ok ? 0 : JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_belial_voicechanger_nativebridge_NativeVoiceEngine_daemonProcessFloats(
    JNIEnv* env, jclass, jfloatArray jData, jint offset, jint length, jint sampleRate, jint channels) {
    if (!jData || length <= 0) return JNI_FALSE;
    jint arrLen = env->GetArrayLength(jData);
    if (offset < 0 || offset + length > arrLen) return JNI_FALSE;
    jfloat* ptr = env->GetFloatArrayElements(jData, nullptr);
    if (!ptr) return JNI_FALSE;
    bool ok = getDaemonClient().processFloat(ptr + offset, length, sampleRate, channels);
    env->ReleaseFloatArrayElements(jData, ptr, ok ? 0 : JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

} // extern "C"
