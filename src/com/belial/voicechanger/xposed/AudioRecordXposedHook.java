package com.belial.voicechanger.xposed;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.os.Build;

import com.belial.voicechanger.config.VoiceConfigManager;
import com.belial.voicechanger.dsp.VoiceDspEngine;

import java.nio.ByteBuffer;
import java.util.WeakHashMap;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Global Microphone AudioRecord Hook v4.0 for LSPosed / EdXposed / Xposed.
 *
 * CRITICAL QQ / WeChat Fixes in v4.0:
 *  1) ThreadLocal Re-Entrancy Guard (`IS_PROCESSING`):
 *     In Android framework, `AudioRecord.read(byte[], int, int)` internally delegates to
 *     `AudioRecord.read(byte[], int, int, int)`. Without a re-entrancy guard, hooking all `read`
 *     overloads processes the SAME audio buffer TWICE on every read call (double pitch shift,
 *     corrupted WSOLA ring buffer, and squared distortion = instant earrape in QQ!).
 *  2) Do NOT attach hardware NoiseSuppressor/AEC inside target apps:
 *     QQ PTT (Silk/Amr/Opus) and VoIP engines run their own software AGC & NS. Attaching a second
 *     hardware effect causes severe phase pumping and metallic distortion.
 *  3) Exact Odd-Byte & Offset Handling for `AudioRecord.read(byte[], offset, size)`:
 *     Ensures 16-bit Little-Endian sample boundaries are strictly respected.
 */
public class AudioRecordXposedHook implements IXposedHookLoadPackage {

    private static final WeakHashMap<AudioRecord, VoiceDspEngine> engineMap = new WeakHashMap<>();
    private static volatile long lastConfigCheckMs = 0;
    private static volatile VoiceConfigManager.ConfigSnapshot cachedConfig = new VoiceConfigManager.ConfigSnapshot();

    // Re-entrancy guard to prevent double-processing when read(3-args) calls read(4-args)
    private static final ThreadLocal<Boolean> IS_IN_READ_HOOK = new ThreadLocal<Boolean>() {
        @Override
        protected Boolean initialValue() {
            return Boolean.FALSE;
        }
    };

    private static VoiceDspEngine getEngineForRecord(AudioRecord record) {
        synchronized (engineMap) {
            VoiceDspEngine engine = engineMap.get(record);
            if (engine == null) {
                engine = new VoiceDspEngine();
                if (record != null) {
                    try {
                        int sr = record.getSampleRate();
                        if (sr > 0) {
                            engine.setSampleRate(sr);
                        }
                        int ch = record.getChannelCount();
                        if (ch >= 1 && ch <= 2) {
                            engine.setChannelCount(ch);
                        }
                    } catch (Throwable ignored) {
                    }
                }
                engineMap.put(record, engine);
            }
            return engine;
        }
    }

    private static VoiceConfigManager.ConfigSnapshot getLatestConfig() {
        long now = System.currentTimeMillis();
        if (now - lastConfigCheckMs > 300) {
            lastConfigCheckMs = now;
            cachedConfig = VoiceConfigManager.readGlobalConfigFast();
        }
        return cachedConfig;
    }

    @Override
    public void handleLoadPackage(final XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (lpparam == null || "com.belial.voicechanger".equals(lpparam.packageName)) {
            return;
        }

        try {
            hookAudioRecordMethods();
            XposedBridge.log("[BelialVoiceChanger v4.0] Hooked AudioRecord in: " + lpparam.packageName + " (" + lpparam.processName + ")");
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private void hookAudioRecordMethods() {
        // Reset DSP ring buffer cleanly whenever a new recording session starts (e.g. each QQ voice message)
        XposedHelpers.findAndHookMethod(
                AudioRecord.class,
                "startRecording",
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        AudioRecord rec = (AudioRecord) param.thisObject;
                        if (rec != null) {
                            VoiceDspEngine engine = getEngineForRecord(rec);
                            engine.resetState();
                        }
                    }
                }
        );

        // 1. Hook AudioRecord.read(byte[], int, int)
        XposedHelpers.findAndHookMethod(
                AudioRecord.class,
                "read",
                byte[].class, int.class, int.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!IS_IN_READ_HOOK.get()) {
                            IS_IN_READ_HOOK.set(Boolean.TRUE);
                            param.setObjectExtra("top_level", Boolean.TRUE);
                        }
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.getObjectExtra("top_level") == Boolean.TRUE) {
                            try {
                                Object res = param.getResult();
                                if (res instanceof Integer) {
                                    int bytesRead = (Integer) res;
                                    if (bytesRead > 0) {
                                        processByteArrayRead((AudioRecord) param.thisObject, (byte[]) param.args[0], (Integer) param.args[1], bytesRead);
                                    }
                                }
                            } finally {
                                IS_IN_READ_HOOK.set(Boolean.FALSE);
                            }
                        }
                    }
                }
        );

        // 2. Hook AudioRecord.read(byte[], int, int, int) [API 23+]
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            XposedHelpers.findAndHookMethod(
                    AudioRecord.class,
                    "read",
                    byte[].class, int.class, int.class, int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!IS_IN_READ_HOOK.get()) {
                                IS_IN_READ_HOOK.set(Boolean.TRUE);
                                param.setObjectExtra("top_level", Boolean.TRUE);
                            }
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.getObjectExtra("top_level") == Boolean.TRUE) {
                                try {
                                    Object res = param.getResult();
                                    if (res instanceof Integer) {
                                        int bytesRead = (Integer) res;
                                        if (bytesRead > 0) {
                                            processByteArrayRead((AudioRecord) param.thisObject, (byte[]) param.args[0], (Integer) param.args[1], bytesRead);
                                        }
                                    }
                                } finally {
                                    IS_IN_READ_HOOK.set(Boolean.FALSE);
                                }
                            }
                        }
                    }
            );
        }

        // 3. Hook AudioRecord.read(short[], int, int)
        XposedHelpers.findAndHookMethod(
                AudioRecord.class,
                "read",
                short[].class, int.class, int.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!IS_IN_READ_HOOK.get()) {
                            IS_IN_READ_HOOK.set(Boolean.TRUE);
                            param.setObjectExtra("top_level", Boolean.TRUE);
                        }
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.getObjectExtra("top_level") == Boolean.TRUE) {
                            try {
                                Object res = param.getResult();
                                if (res instanceof Integer) {
                                    int shortsRead = (Integer) res;
                                    if (shortsRead > 0) {
                                        processShortArrayRead((AudioRecord) param.thisObject, (short[]) param.args[0], (Integer) param.args[1], shortsRead);
                                    }
                                }
                            } finally {
                                IS_IN_READ_HOOK.set(Boolean.FALSE);
                            }
                        }
                    }
                }
        );

        // 4. Hook AudioRecord.read(short[], int, int, int) [API 23+]
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            XposedHelpers.findAndHookMethod(
                    AudioRecord.class,
                    "read",
                    short[].class, int.class, int.class, int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!IS_IN_READ_HOOK.get()) {
                                IS_IN_READ_HOOK.set(Boolean.TRUE);
                                param.setObjectExtra("top_level", Boolean.TRUE);
                            }
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.getObjectExtra("top_level") == Boolean.TRUE) {
                                try {
                                    Object res = param.getResult();
                                    if (res instanceof Integer) {
                                        int shortsRead = (Integer) res;
                                        if (shortsRead > 0) {
                                            processShortArrayRead((AudioRecord) param.thisObject, (short[]) param.args[0], (Integer) param.args[1], shortsRead);
                                        }
                                    }
                                } finally {
                                    IS_IN_READ_HOOK.set(Boolean.FALSE);
                                }
                            }
                        }
                    }
            );
        }

        // 5. Hook AudioRecord.read(ByteBuffer, int)
        XposedHelpers.findAndHookMethod(
                AudioRecord.class,
                "read",
                ByteBuffer.class, int.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!IS_IN_READ_HOOK.get()) {
                            IS_IN_READ_HOOK.set(Boolean.TRUE);
                            param.setObjectExtra("top_level", Boolean.TRUE);
                        }
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.getObjectExtra("top_level") == Boolean.TRUE) {
                            try {
                                Object res = param.getResult();
                                if (res instanceof Integer) {
                                    int bytesRead = (Integer) res;
                                    if (bytesRead > 0) {
                                        processByteBufferRead((AudioRecord) param.thisObject, (ByteBuffer) param.args[0], bytesRead);
                                    }
                                }
                            } finally {
                                IS_IN_READ_HOOK.set(Boolean.FALSE);
                            }
                        }
                    }
                }
        );

        // 6. Hook AudioRecord.read(ByteBuffer, int, int) [API 23+]
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            XposedHelpers.findAndHookMethod(
                    AudioRecord.class,
                    "read",
                    ByteBuffer.class, int.class, int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!IS_IN_READ_HOOK.get()) {
                                IS_IN_READ_HOOK.set(Boolean.TRUE);
                                param.setObjectExtra("top_level", Boolean.TRUE);
                            }
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.getObjectExtra("top_level") == Boolean.TRUE) {
                                try {
                                    Object res = param.getResult();
                                    if (res instanceof Integer) {
                                        int bytesRead = (Integer) res;
                                        if (bytesRead > 0) {
                                            processByteBufferRead((AudioRecord) param.thisObject, (ByteBuffer) param.args[0], bytesRead);
                                        }
                                    }
                                } finally {
                                    IS_IN_READ_HOOK.set(Boolean.FALSE);
                                }
                            }
                        }
                    }
            );
        }

        // 7. Hook AudioRecord.read(float[], int, int, int) [API 23+]
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            XposedHelpers.findAndHookMethod(
                    AudioRecord.class,
                    "read",
                    float[].class, int.class, int.class, int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!IS_IN_READ_HOOK.get()) {
                                IS_IN_READ_HOOK.set(Boolean.TRUE);
                                param.setObjectExtra("top_level", Boolean.TRUE);
                            }
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.getObjectExtra("top_level") == Boolean.TRUE) {
                                try {
                                    Object res = param.getResult();
                                    if (res instanceof Integer) {
                                        int floatsRead = (Integer) res;
                                        if (floatsRead > 0) {
                                            processFloatArrayRead((AudioRecord) param.thisObject, (float[]) param.args[0], (Integer) param.args[1], floatsRead);
                                        }
                                    }
                                } finally {
                                    IS_IN_READ_HOOK.set(Boolean.FALSE);
                                }
                            }
                        }
                    }
            );
        }
    }

    private static void syncEngineParams(AudioRecord record, VoiceDspEngine engine, VoiceConfigManager.ConfigSnapshot cfg) {
        if (record != null) {
            try {
                int sr = record.getSampleRate();
                if (sr > 0) engine.setSampleRate(sr);
                int ch = record.getChannelCount();
                if (ch >= 1 && ch <= 2) engine.setChannelCount(ch);
            } catch (Throwable ignored) {
            }
        }
        engine.setMode(cfg.mode);
        engine.setStyle(cfg.style);
        engine.setEffectStrength(cfg.strength);
    }

    private static void processByteArrayRead(AudioRecord record, byte[] buffer, int offset, int bytesRead) {
        VoiceConfigManager.ConfigSnapshot cfg = getLatestConfig();
        if (!cfg.enabled || cfg.mode == VoiceDspEngine.MODE_ORIGINAL) return;
        if (record != null && record.getAudioFormat() != AudioFormat.ENCODING_PCM_16BIT) return;

        VoiceDspEngine engine = getEngineForRecord(record);
        syncEngineParams(record, engine, cfg);
        engine.processBytes(buffer, offset, bytesRead);
    }

    private static void processShortArrayRead(AudioRecord record, short[] buffer, int offset, int shortsRead) {
        VoiceConfigManager.ConfigSnapshot cfg = getLatestConfig();
        if (!cfg.enabled || cfg.mode == VoiceDspEngine.MODE_ORIGINAL) return;

        VoiceDspEngine engine = getEngineForRecord(record);
        syncEngineParams(record, engine, cfg);
        engine.processShorts(buffer, offset, shortsRead);
    }

    private static void processByteBufferRead(AudioRecord record, ByteBuffer byteBuffer, int bytesRead) {
        VoiceConfigManager.ConfigSnapshot cfg = getLatestConfig();
        if (!cfg.enabled || cfg.mode == VoiceDspEngine.MODE_ORIGINAL) return;
        if (record != null && record.getAudioFormat() != AudioFormat.ENCODING_PCM_16BIT) return;

        VoiceDspEngine engine = getEngineForRecord(record);
        syncEngineParams(record, engine, cfg);
        engine.processByteBuffer(byteBuffer, bytesRead);
    }

    private static void processFloatArrayRead(AudioRecord record, float[] buffer, int offset, int floatsRead) {
        VoiceConfigManager.ConfigSnapshot cfg = getLatestConfig();
        if (!cfg.enabled || cfg.mode == VoiceDspEngine.MODE_ORIGINAL) return;

        VoiceDspEngine engine = getEngineForRecord(record);
        syncEngineParams(record, engine, cfg);
        engine.processFloats(buffer, offset, floatsRead);
    }
}
