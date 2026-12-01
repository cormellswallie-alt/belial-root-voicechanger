package com.belial.voicechanger.nativebridge;

import com.belial.voicechanger.config.VoiceConfig;

/**
 * JNI Bridge to libbelial_engine.so (C++17 Studio Pro DSP Vocoder + ONNX Runtime AI + Daemon IPC).
 * Gracefully detects native availability so LSPosed/App never crash if .so isn't mapped.
 */
public class NativeVoiceEngine {

    public static final int TELEMETRY_SIZE = 12 + 32; // 12 scalar meters + 32 FFT spectrum bins

    private static volatile boolean sNativeLoaded = false;
    private static volatile String sLoadError = "";

    static {
        try {
            System.loadLibrary("belial_engine");
            sNativeLoaded = true;
        } catch (Throwable t) {
            sNativeLoaded = false;
            sLoadError = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
        }
    }

    public static boolean tryLoadFromPath(String absoluteSoPath) {
        if (sNativeLoaded) return true;
        if (absoluteSoPath == null || absoluteSoPath.isEmpty()) return false;
        try {
            System.load(absoluteSoPath);
            sNativeLoaded = true;
            sLoadError = "";
            return true;
        } catch (Throwable t) {
            sLoadError = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
            return false;
        }
    }

    public static boolean isNativeLoaded() {
        return sNativeLoaded;
    }

    public static String getLoadError() {
        return sLoadError;
    }

    private long handle = 0;

    public NativeVoiceEngine(int sampleRate, int channels) {
        if (sNativeLoaded) {
            handle = nativeCreate(sampleRate, channels);
        }
    }

    public boolean isValid() {
        return sNativeLoaded && handle != 0;
    }

    public void setFormat(int sampleRate, int channels) {
        if (isValid()) nativeSetFormat(handle, sampleRate, channels);
    }

    public void reset() {
        if (isValid()) nativeReset(handle);
    }

    public void applyConfig(VoiceConfig cfg) {
        if (isValid() && cfg != null) {
            nativeSetConfig(handle, cfg.toNativeInts(), cfg.toNativeFloats(), cfg.aiModelPath, cfg.aiEncoderPath);
        }
    }

    public void processShorts(short[] data, int offset, int length) {
        if (isValid()) nativeProcessShorts(handle, data, offset, length);
    }

    public void processFloats(float[] data, int offset, int length) {
        if (isValid()) nativeProcessFloats(handle, data, offset, length);
    }

    public void triggerSfx(int sfxId, float gain) {
        if (isValid()) nativeTriggerSfx(handle, sfxId, gain);
    }

    public void stopAllSfx() {
        if (isValid()) nativeStopAllSfx(handle);
    }

    public boolean loadCustomSfx(int slotId, float[] pcm, int sampleRate) {
        return isValid() && nativeLoadCustomSfx(handle, slotId, pcm, sampleRate);
    }

    public boolean loadBgmPcm16(short[] pcm, int sampleRate) {
        return isValid() && nativeLoadBgmPcm16(handle, pcm, sampleRate);
    }

    public void setBgmPlaying(boolean playing, boolean restart) {
        if (isValid()) nativeSetBgmPlaying(handle, playing, restart);
    }

    public String loadAiModel(String modelPath, String encoderPath, boolean useNnapi) {
        if (!isValid()) return "ERR:Native engine not loaded";
        return nativeLoadAiModel(handle, modelPath, encoderPath, useNnapi);
    }

    public void unloadAiModel() {
        if (isValid()) nativeUnloadAiModel(handle);
    }

    public void getTelemetry(float[] out44) {
        if (isValid() && out44 != null && out44.length >= TELEMETRY_SIZE) {
            nativeGetTelemetry(handle, out44);
        }
    }

    public void release() {
        if (handle != 0 && sNativeLoaded) {
            nativeDestroy(handle);
            handle = 0;
        }
    }

    // --- Static Daemon IPC Helpers (talk directly to root belial_audiod) ---

    public static boolean isDaemonAlive() {
        return sNativeLoaded && daemonPing();
    }

    public static boolean pushConfigToDaemon(VoiceConfig cfg) {
        return sNativeLoaded && cfg != null &&
            daemonSetConfig(cfg.toNativeInts(), cfg.toNativeFloats(), cfg.aiModelPath, cfg.aiEncoderPath);
    }

    public static boolean fetchDaemonTelemetry(float[] out44) {
        return sNativeLoaded && out44 != null && out44.length >= TELEMETRY_SIZE && daemonGetTelemetry(out44);
    }

    public static boolean sendDaemonSfx(int sfxId, float gain) {
        return sNativeLoaded && daemonTriggerSfx(sfxId, gain);
    }

    public static boolean sendDaemonStopAllSfx() {
        return sNativeLoaded && daemonStopAllSfx();
    }

    public static boolean uploadDaemonCustomSfx(int slotId, float[] pcm, int sampleRate) {
        return sNativeLoaded && daemonLoadCustomSfx(slotId, pcm, sampleRate);
    }

    public static boolean uploadDaemonBgm(short[] pcm, int sampleRate) {
        return sNativeLoaded && daemonLoadBgmPcm16(pcm, sampleRate);
    }

    public static boolean sendDaemonBgmControl(boolean playing, boolean restart) {
        return sNativeLoaded && daemonSetBgmControl(playing, restart);
    }

    public static boolean sendDaemonLoadAiModel(String modelPath, String encoderPath, boolean useNnapi) {
        return sNativeLoaded && daemonLoadAiModel(modelPath, encoderPath, useNnapi);
    }

    public static boolean processViaDaemonShorts(short[] data, int offset, int length, int sr, int ch) {
        return sNativeLoaded && daemonProcessShorts(data, offset, length, sr, ch);
    }

    public static boolean processViaDaemonFloats(float[] data, int offset, int length, int sr, int ch) {
        return sNativeLoaded && daemonProcessFloats(data, offset, length, sr, ch);
    }

    // Native declarations
    private static native long nativeCreate(int sampleRate, int channels);
    private static native void nativeDestroy(long handle);
    private static native void nativeSetFormat(long handle, int sampleRate, int channels);
    private static native void nativeReset(long handle);
    private static native void nativeSetConfig(long handle, int[] ints, float[] floats, String modelPath, String encoderPath);
    private static native void nativeProcessShorts(long handle, short[] data, int offset, int length);
    private static native void nativeProcessFloats(long handle, float[] data, int offset, int length);
    private static native void nativeTriggerSfx(long handle, int sfxId, float gain);
    private static native void nativeStopAllSfx(long handle);
    private static native boolean nativeLoadCustomSfx(long handle, int slotId, float[] pcm, int sampleRate);
    private static native boolean nativeLoadBgmPcm16(long handle, short[] pcm, int sampleRate);
    private static native void nativeSetBgmPlaying(long handle, boolean playing, boolean restart);
    private static native String nativeLoadAiModel(long handle, String modelPath, String encoderPath, boolean useNnapi);
    private static native void nativeUnloadAiModel(long handle);
    private static native void nativeGetTelemetry(long handle, float[] outArr);

    private static native boolean daemonPing();
    private static native boolean daemonSetConfig(int[] ints, float[] floats, String modelPath, String encoderPath);
    private static native boolean daemonGetTelemetry(float[] outArr);
    private static native boolean daemonTriggerSfx(int sfxId, float gain);
    private static native boolean daemonStopAllSfx();
    private static native boolean daemonLoadCustomSfx(int slotId, float[] pcm, int sampleRate);
    private static native boolean daemonLoadBgmPcm16(short[] pcm, int sampleRate);
    private static native boolean daemonSetBgmControl(boolean playing, boolean restart);
    private static native boolean daemonLoadAiModel(String modelPath, String encoderPath, boolean useNnapi);
    private static native boolean daemonProcessShorts(short[] data, int offset, int length, int sr, int ch);
    private static native boolean daemonProcessFloats(float[] data, int offset, int length, int sr, int ch);
}
