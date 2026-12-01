package com.belial.voicechanger.xposed;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.os.Build;

import com.belial.voicechanger.config.VoiceConfigManager;
import com.belial.voicechanger.dsp.VoiceDspEngine;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.WeakHashMap;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Global Microphone AudioRecord Hook v5.0 for LSPosed / EdXposed / Xposed.
 *
 * Key Upgrades in v5.0:
 *  1) Priority-1 LSPosed New XSharedPreferences (`xposedsharedprefs=true`):
 *     SELinux-safe real-time config sync across Android 11-15 with automatic fallback
 *     to SystemProperties and `/data/local/tmp/belial_voice_cfg.prop`.
 *  2) Hooks ALL `startRecording` overloads via `hookAllMethods` and syncs sampleRate/channels
 *     before resetting DSP buffers; cleans up engine state on `release()`.
 *  3) Preserves ThreadLocal re-entrancy guard preventing double-processing across `read` overloads.
 */
public class AudioRecordXposedHook implements IXposedHookLoadPackage {

    private static final WeakHashMap<AudioRecord, VoiceDspEngine> engineMap = new WeakHashMap<>();
    private static volatile long lastConfigCheckMs = 0;
    private static volatile VoiceConfigManager.ConfigSnapshot cachedConfig = new VoiceConfigManager.ConfigSnapshot();
    private static volatile XSharedPreferences xSharedPrefs = null;
    private static volatile boolean xPrefsLoadedOnce = false;
    private static volatile String lastLoggedSource = null;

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
                syncRecordAudioFormat(record, engine);
                engineMap.put(record, engine);
            }
            return engine;
        }
    }

    private static void removeEngineForRecord(AudioRecord record) {
        if (record == null) return;
        synchronized (engineMap) {
            engineMap.remove(record);
        }
    }

    private static void syncRecordAudioFormat(AudioRecord record, VoiceDspEngine engine) {
        if (record == null || engine == null) return;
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

    private static void initXSharedPreferences() {
        try {
            XSharedPreferences prefs = new XSharedPreferences(
                    VoiceConfigManager.PACKAGE_NAME,
                    VoiceConfigManager.PREF_NAME
            );
            prefs.makeWorldReadable();
            xSharedPrefs = prefs;
            xPrefsLoadedOnce = false;
        } catch (Throwable t) {
            xSharedPrefs = null;
        }
    }

    private static VoiceConfigManager.ConfigSnapshot readFromXSharedPrefs() {
        XSharedPreferences prefs = xSharedPrefs;
        if (prefs == null) return null;
        try {
            File f = prefs.getFile();
            if (f == null || !f.canRead()) {
                return null;
            }
            if (!xPrefsLoadedOnce || prefs.hasFileChanged()) {
                prefs.reload();
                xPrefsLoadedOnce = true;
            }
            if (!prefs.contains(VoiceConfigManager.KEY_ENABLED)) {
                return null;
            }
            VoiceConfigManager.ConfigSnapshot snap = new VoiceConfigManager.ConfigSnapshot();
            snap.enabled = prefs.getBoolean(VoiceConfigManager.KEY_ENABLED, true);
            snap.mode = VoiceConfigManager.sanitizeMode(
                    prefs.getInt(VoiceConfigManager.KEY_MODE, VoiceDspEngine.MODE_BELIAL)
            );
            snap.style = VoiceConfigManager.sanitizeStyle(
                    prefs.getInt(VoiceConfigManager.KEY_STYLE, VoiceDspEngine.STYLE_CLEAN)
            );
            snap.strength = VoiceConfigManager.sanitizeStrength(
                    prefs.getFloat(VoiceConfigManager.KEY_STRENGTH, 1.0f)
            );
            snap.source = "XSharedPreferences";
            return snap;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static VoiceConfigManager.ConfigSnapshot getLatestConfig() {
        long now = System.currentTimeMillis();
        if (now - lastConfigCheckMs > 250) {
            lastConfigCheckMs = now;
            VoiceConfigManager.ConfigSnapshot snap = readFromXSharedPrefs();
            if (snap == null) {
                snap = VoiceConfigManager.readGlobalConfigFast();
            }
            cachedConfig = snap;
            if (snap != null && !snap.source.equals(lastLoggedSource)) {
                lastLoggedSource = snap.source;
                XposedBridge.log("[BelialVoiceChanger v5.0] Active config channel: " + snap.source
                        + " (enabled=" + snap.enabled + ", mode=" + snap.mode + ", style=" + snap.style + ")");
            }
        }
        return cachedConfig;
    }

    @Override
    public void handleLoadPackage(final XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (lpparam == null || VoiceConfigManager.PACKAGE_NAME.equals(lpparam.packageName)) {
            return;
        }

        try {
            initXSharedPreferences();
            hookAudioRecordMethods();
            XposedBridge.log("[BelialVoiceChanger v5.0] Hooked AudioRecord in: "
                    + lpparam.packageName + " (" + lpparam.processName + ")");
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private interface ReadAction {
        void onRead(AudioRecord record, XC_MethodHook.MethodHookParam param, int readCount);
    }

    private XC_MethodHook createGuardedReadHook(final ReadAction action) {
        return new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!Boolean.TRUE.equals(IS_IN_READ_HOOK.get())) {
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
                            int count = (Integer) res;
                            if (count > 0) {
                                action.onRead((AudioRecord) param.thisObject, param, count);
                            }
                        }
                    } finally {
                        IS_IN_READ_HOOK.set(Boolean.FALSE);
                    }
                }
            }
        };
    }

    private void hookAudioRecordMethods() {
        // Hook ALL startRecording() overloads (no-arg and startRecording(MediaSyncEvent))
        XposedBridge.hookAllMethods(
                AudioRecord.class,
                "startRecording",
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        AudioRecord rec = (AudioRecord) param.thisObject;
                        if (rec != null) {
                            VoiceDspEngine engine = getEngineForRecord(rec);
                            syncRecordAudioFormat(rec, engine);
                            engine.resetState();
                        }
                    }
                }
        );

        // Release cached DSP buffers promptly when AudioRecord is released
        XposedBridge.hookAllMethods(
                AudioRecord.class,
                "release",
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        removeEngineForRecord((AudioRecord) param.thisObject);
                    }
                }
        );

        XC_MethodHook byteArrayHook = createGuardedReadHook((record, param, bytesRead) ->
                processByteArrayRead(record, (byte[]) param.args[0], (Integer) param.args[1], bytesRead));

        XC_MethodHook shortArrayHook = createGuardedReadHook((record, param, shortsRead) ->
                processShortArrayRead(record, (short[]) param.args[0], (Integer) param.args[1], shortsRead));

        XC_MethodHook byteBufferHook = createGuardedReadHook((record, param, bytesRead) ->
                processByteBufferRead(record, (ByteBuffer) param.args[0], bytesRead));

        XC_MethodHook floatArrayHook = createGuardedReadHook((record, param, floatsRead) ->
                processFloatArrayRead(record, (float[]) param.args[0], (Integer) param.args[1], floatsRead));

        // 1. AudioRecord.read(byte[], int, int)
        XposedHelpers.findAndHookMethod(AudioRecord.class, "read", byte[].class, int.class, int.class, byteArrayHook);

        // 2. AudioRecord.read(byte[], int, int, int) [API 23+]
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            XposedHelpers.findAndHookMethod(AudioRecord.class, "read", byte[].class, int.class, int.class, int.class, byteArrayHook);
        }

        // 3. AudioRecord.read(short[], int, int)
        XposedHelpers.findAndHookMethod(AudioRecord.class, "read", short[].class, int.class, int.class, shortArrayHook);

        // 4. AudioRecord.read(short[], int, int, int) [API 23+]
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            XposedHelpers.findAndHookMethod(AudioRecord.class, "read", short[].class, int.class, int.class, int.class, shortArrayHook);
        }

        // 5. AudioRecord.read(ByteBuffer, int)
        XposedHelpers.findAndHookMethod(AudioRecord.class, "read", ByteBuffer.class, int.class, byteBufferHook);

        // 6. AudioRecord.read(ByteBuffer, int, int) [API 23+]
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            XposedHelpers.findAndHookMethod(AudioRecord.class, "read", ByteBuffer.class, int.class, int.class, byteBufferHook);
        }

        // 7. AudioRecord.read(float[], int, int, int) [API 23+]
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            XposedHelpers.findAndHookMethod(AudioRecord.class, "read", float[].class, int.class, int.class, int.class, floatArrayHook);
        }
    }

    private static void syncEngineParams(AudioRecord record, VoiceDspEngine engine, VoiceConfigManager.ConfigSnapshot cfg) {
        syncRecordAudioFormat(record, engine);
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
