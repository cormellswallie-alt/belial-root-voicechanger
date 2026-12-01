package com.belial.voicechanger.xposed;

import android.media.AudioFormat;
import android.media.AudioRecord;

import com.belial.voicechanger.config.VoiceConfig;
import com.belial.voicechanger.config.VoiceConfigManager;
import com.belial.voicechanger.dsp.VoiceDspEngine;
import com.belial.voicechanger.nativebridge.NativeVoiceEngine;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.IXposedHookZygoteInit;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * LSPosed / Xposed AudioRecord Hook (v6.0 Studio Pro).
 * 3-Tier Intelligent Routing:
 *   Tier 1: Root belial_audiod daemon via low-latency Unix socket IPC (full AI + Soundboard + BGM + Telemetry)
 *   Tier 2: Direct in-process libbelial_engine.so loaded from this APK's native lib dir (full C++17 Studio Pro DSP + ONNX)
 *   Tier 3: Pure-Java VoiceDspEngine fallback if both daemon and .so are unavailable
 */
public class AudioRecordXposedHook implements IXposedHookZygoteInit, IXposedHookLoadPackage {

    private static final String MODULE_PKG = "com.belial.voicechanger";
    private static final long CONFIG_POLL_MS = 350L;

    private static String sModuleApkPath = "";
    private static volatile boolean sTriedLoadModuleSo = false;

    private static XSharedPreferences sXPrefs;
    private static volatile long sLastConfigFetchMs = 0L;
    private static volatile VoiceConfig sCachedConfig = new VoiceConfig();

    private static final ThreadLocal<Boolean> IN_READ_HOOK = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private static class RecordSession {
        int sampleRate = 48000;
        int channels = 1;
        int audioFormat = AudioFormat.ENCODING_PCM_16BIT;
        NativeVoiceEngine nativeEngine;
        VoiceDspEngine javaFallback;
        long lastConfigHash = 0;

        void syncFormat(AudioRecord ar) {
            try {
                int sr = ar.getSampleRate();
                if (sr > 0) sampleRate = sr;
                int ch = ar.getChannelCount();
                if (ch > 0) channels = ch;
                audioFormat = ar.getAudioFormat();
            } catch (Throwable ignored) {
            }
            if (nativeEngine != null) nativeEngine.setFormat(sampleRate, channels);
            if (javaFallback != null) javaFallback.setFormat(sampleRate, channels);
        }

        void release() {
            if (nativeEngine != null) {
                nativeEngine.release();
                nativeEngine = null;
            }
        }
    }

    private static final Map<AudioRecord, RecordSession> SESSIONS =
        Collections.synchronizedMap(new WeakHashMap<>());

    @Override
    public void initZygote(StartupParam startupParam) {
        if (startupParam != null && startupParam.modulePath != null) {
            sModuleApkPath = startupParam.modulePath;
        }
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || MODULE_PKG.equals(lpparam.packageName)) return;

        ensureNativeLibLoaded();

        try {
            sXPrefs = new XSharedPreferences(MODULE_PKG, VoiceConfigManager.PREF_NAME);
            sXPrefs.makeWorldReadable();
        } catch (Throwable ignored) {
        }

        try {
            XposedBridge.hookAllMethods(AudioRecord.class, "startRecording", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    AudioRecord ar = (AudioRecord) param.thisObject;
                    if (ar == null) return;
                    RecordSession sess = getOrCreateSession(ar);
                    sess.syncFormat(ar);
                    if (sess.nativeEngine != null) sess.nativeEngine.reset();
                    if (sess.javaFallback != null) sess.javaFallback.reset();
                }
            });

            XposedBridge.hookAllMethods(AudioRecord.class, "release", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    AudioRecord ar = (AudioRecord) param.thisObject;
                    if (ar == null) return;
                    RecordSession removed = SESSIONS.remove(ar);
                    if (removed != null) removed.release();
                }
            });

            XposedBridge.hookAllMethods(AudioRecord.class, "read", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (Boolean.TRUE.equals(IN_READ_HOOK.get())) return;
                    IN_READ_HOOK.set(Boolean.TRUE);
                    param.setObjectExtra("belial_entered", Boolean.TRUE);
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!Boolean.TRUE.equals(param.getObjectExtra("belial_entered"))) return;
                    try {
                        handleReadResult(param);
                    } catch (Throwable t) {
                        XposedBridge.log("BelialXposed read error: " + t.getMessage());
                    } finally {
                        IN_READ_HOOK.set(Boolean.FALSE);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log("BelialXposed init failed: " + t.getMessage());
        }
    }

    private static void ensureNativeLibLoaded() {
        if (NativeVoiceEngine.isNativeLoaded() || sTriedLoadModuleSo) return;
        sTriedLoadModuleSo = true;
        try {
            if (sModuleApkPath != null && !sModuleApkPath.isEmpty()) {
                File apkDir = new File(sModuleApkPath).getParentFile();
                if (apkDir != null) {
                    File so = new File(apkDir, "lib/arm64/libbelial_engine.so");
                    if (!so.exists()) so = new File(apkDir, "lib/arm64-v8a/libbelial_engine.so");
                    if (so.exists()) {
                        NativeVoiceEngine.tryLoadFromPath(so.getAbsolutePath());
                    }
                }
            }
            if (!NativeVoiceEngine.isNativeLoaded()) {
                File modSo = new File("/data/adb/modules/belial_voicechanger/lib/libbelial_engine.so");
                if (modSo.exists()) {
                    NativeVoiceEngine.tryLoadFromPath(modSo.getAbsolutePath());
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static RecordSession getOrCreateSession(AudioRecord ar) {
        synchronized (SESSIONS) {
            RecordSession s = SESSIONS.get(ar);
            if (s == null) {
                s = new RecordSession();
                s.syncFormat(ar);
                SESSIONS.put(ar, s);
            }
            return s;
        }
    }

    private static VoiceConfig fetchLatestConfig() {
        long now = System.currentTimeMillis();
        if (now - sLastConfigFetchMs < CONFIG_POLL_MS) {
            return sCachedConfig;
        }
        sLastConfigFetchMs = now;
        String json = "";
        try {
            if (sXPrefs != null) {
                sXPrefs.reload();
                json = sXPrefs.getString(VoiceConfigManager.KEY_CONFIG_JSON, "");
            }
        } catch (Throwable ignored) {
        }
        if (json == null || json.isEmpty()) {
            json = readFileQuietly(VoiceConfigManager.ROOT_JSON_PATH);
        }
        if (json != null && !json.isEmpty()) {
            sCachedConfig = VoiceConfig.fromJson(json);
        }
        return sCachedConfig;
    }

    private static String readFileQuietly(String path) {
        File f = new File(path);
        if (!f.exists() || !f.canRead()) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new FileReader(f))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
        } catch (Throwable ignored) {
            return "";
        }
        return sb.toString();
    }

    private static void handleReadResult(XC_MethodHook.MethodHookParam param) {
        if (!(param.getResult() instanceof Integer)) return;
        int ret = (Integer) param.getResult();
        if (ret <= 0 || param.args == null || param.args.length < 2) return;

        AudioRecord ar = (AudioRecord) param.thisObject;
        if (ar == null) return;
        VoiceConfig cfg = fetchLatestConfig();
        if (!cfg.enabled) return;

        RecordSession sess = getOrCreateSession(ar);
        Object firstArg = param.args[0];

        if (firstArg instanceof short[]) {
            int offset = (param.args.length >= 3 && param.args[1] instanceof Integer) ? (Integer) param.args[1] : 0;
            processShortsTiered(sess, (short[]) firstArg, offset, ret, cfg);
        } else if (firstArg instanceof float[]) {
            int offset = (param.args.length >= 3 && param.args[1] instanceof Integer) ? (Integer) param.args[1] : 0;
            processFloatsTiered(sess, (float[]) firstArg, offset, ret, cfg);
        } else if (firstArg instanceof byte[]) {
            int offset = (param.args.length >= 3 && param.args[1] instanceof Integer) ? (Integer) param.args[1] : 0;
            byte[] bytes = (byte[]) firstArg;
            if (sess.audioFormat == AudioFormat.ENCODING_PCM_FLOAT && ret >= 4) {
                int count = ret / 4;
                float[] tmp = new float[count];
                ByteBuffer.wrap(bytes, offset, count * 4).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(tmp);
                processFloatsTiered(sess, tmp, 0, count, cfg);
                ByteBuffer.wrap(bytes, offset, count * 4).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().put(tmp);
            } else if (ret >= 2) {
                int count = ret / 2;
                short[] tmp = new short[count];
                ByteBuffer.wrap(bytes, offset, count * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(tmp);
                processShortsTiered(sess, tmp, 0, count, cfg);
                ByteBuffer.wrap(bytes, offset, count * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(tmp);
            }
        } else if (firstArg instanceof ByteBuffer) {
            ByteBuffer bb = (ByteBuffer) firstArg;
            int pos = bb.position();
            int start = Math.max(0, pos - ret);
            ByteBuffer dup = bb.duplicate().order(ByteOrder.LITTLE_ENDIAN);
            dup.position(start);
            if (sess.audioFormat == AudioFormat.ENCODING_PCM_FLOAT && ret >= 4) {
                int count = ret / 4;
                float[] tmp = new float[count];
                for (int i = 0; i < count; i++) tmp[i] = dup.getFloat();
                processFloatsTiered(sess, tmp, 0, count, cfg);
                dup.position(start);
                for (int i = 0; i < count; i++) dup.putFloat(tmp[i]);
            } else if (ret >= 2) {
                int count = ret / 2;
                short[] tmp = new short[count];
                for (int i = 0; i < count; i++) tmp[i] = dup.getShort();
                processShortsTiered(sess, tmp, 0, count, cfg);
                dup.position(start);
                for (int i = 0; i < count; i++) dup.putShort(tmp[i]);
            }
        }
    }

    private static void processShortsTiered(RecordSession sess, short[] data, int off, int len, VoiceConfig cfg) {
        // Tier 1: Root belial_audiod daemon (full AI + Soundboard + BGM + zero app RAM overhead)
        if (NativeVoiceEngine.isNativeLoaded() &&
            NativeVoiceEngine.processViaDaemonShorts(data, off, len, sess.sampleRate, sess.channels)) {
            return;
        }
        // Tier 2: Direct in-process C++17 Studio Pro engine
        if (NativeVoiceEngine.isNativeLoaded()) {
            if (sess.nativeEngine == null) {
                sess.nativeEngine = new NativeVoiceEngine(sess.sampleRate, sess.channels);
            }
            long hash = cfg.toJson().hashCode();
            if (hash != sess.lastConfigHash) {
                sess.nativeEngine.applyConfig(cfg);
                sess.lastConfigHash = hash;
            }
            sess.nativeEngine.processShorts(data, off, len);
            return;
        }
        // Tier 3: Pure-Java fallback
        if (sess.javaFallback == null) {
            sess.javaFallback = new VoiceDspEngine();
            sess.javaFallback.setFormat(sess.sampleRate, sess.channels);
        }
        sess.javaFallback.processShorts(data, off, len, cfg);
    }

    private static void processFloatsTiered(RecordSession sess, float[] data, int off, int len, VoiceConfig cfg) {
        if (NativeVoiceEngine.isNativeLoaded() &&
            NativeVoiceEngine.processViaDaemonFloats(data, off, len, sess.sampleRate, sess.channels)) {
            return;
        }
        if (NativeVoiceEngine.isNativeLoaded()) {
            if (sess.nativeEngine == null) {
                sess.nativeEngine = new NativeVoiceEngine(sess.sampleRate, sess.channels);
            }
            long hash = cfg.toJson().hashCode();
            if (hash != sess.lastConfigHash) {
                sess.nativeEngine.applyConfig(cfg);
                sess.lastConfigHash = hash;
            }
            sess.nativeEngine.processFloats(data, off, len);
            return;
        }
        if (sess.javaFallback == null) {
            sess.javaFallback = new VoiceDspEngine();
            sess.javaFallback.setFormat(sess.sampleRate, sess.channels);
        }
        sess.javaFallback.processFloats(data, off, len, cfg);
    }
}
