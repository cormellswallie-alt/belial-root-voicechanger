package com.belial.voicechanger.config;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import com.belial.voicechanger.dsp.VoiceDspEngine;
import com.belial.voicechanger.root.RootShellManager;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Cross-process configuration manager for Belial Root Voice Changer v5.0.
 *
 * Triple-Channel Cross-Process Sync (SELinux-safe on Android 7 - 15):
 *  1) LSPosed New XSharedPreferences (xposedsharedprefs=true + MODE_WORLD_READABLE):
 *     Primary zero-root, SELinux-compliant channel for hooked apps on Android 11+.
 *  2) Android SystemProperties (`persist.belial.voice.*` via serialized Root `setprop`).
 *  3) Global file `/data/local/tmp/belial_voice_cfg.prop` (`0644`, `shell_data_file`).
 *
 * All Root sync tasks are serialized and coalesced on a single background executor to
 * eliminate race conditions and stale overwrites during rapid UI toggles/slider drags.
 */
public class VoiceConfigManager {

    public static final String PACKAGE_NAME = "com.belial.voicechanger";
    public static final String PREF_NAME = "belial_voice_prefs";
    public static final String GLOBAL_CONFIG_PATH = "/data/local/tmp/belial_voice_cfg.prop";

    public static final String KEY_ENABLED = "enabled";
    public static final String KEY_MODE = "mode";
    public static final String KEY_STYLE = "style";
    public static final String KEY_STRENGTH = "strength";
    public static final String KEY_ROOT_PROP_SYNC = "root_hal_hook";
    public static final String KEY_UPDATED_AT = "updated_at";

    private static Method sysPropGetMethod = null;
    private static volatile boolean xSharedPrefsActive = false;

    private static final ExecutorService SYNC_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final AtomicReference<PendingSync> PENDING_SYNC = new AtomicReference<>(null);

    private static final class PendingSync {
        final File localFile;
        final String content;
        final boolean enabled;
        final int mode;
        final int style;
        final int strengthPct;
        final boolean syncViaRoot;

        PendingSync(File localFile, String content, boolean enabled, int mode, int style, int strengthPct, boolean syncViaRoot) {
            this.localFile = localFile;
            this.content = content;
            this.enabled = enabled;
            this.mode = mode;
            this.style = style;
            this.strengthPct = strengthPct;
            this.syncViaRoot = syncViaRoot;
        }
    }

    static {
        try {
            Class<?> spClass = Class.forName("android.os.SystemProperties");
            sysPropGetMethod = spClass.getMethod("get", String.class, String.class);
        } catch (Throwable ignored) {
        }
    }

    public static class ConfigSnapshot {
        public boolean enabled = true;
        public int mode = VoiceDspEngine.MODE_BELIAL;
        public int style = VoiceDspEngine.STYLE_CLEAN;
        public float strength = 1.0f;
        public boolean rootPropSync = true;
        public String source = "default";
    }

    public static boolean isXSharedPrefsActive() {
        return xSharedPrefsActive;
    }

    /**
     * Opens SharedPreferences with MODE_WORLD_READABLE so LSPosed's New XSharedPreferences
     * intercepts and mirrors it into an SELinux-readable location for hooked target apps.
     * Falls back gracefully to MODE_PRIVATE when LSPosed is not active on Android 7+.
     */
    @SuppressWarnings("deprecation")
    public static SharedPreferences getPrefs(Context context) {
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_WORLD_READABLE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                xSharedPrefsActive = true;
            }
            return prefs;
        } catch (SecurityException e) {
            xSharedPrefsActive = false;
            return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        } catch (Throwable t) {
            return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        }
    }

    public static int sanitizeMode(int mode) {
        if (mode < VoiceDspEngine.MODE_ORIGINAL || mode > VoiceDspEngine.MODE_DUIXIAN) {
            return VoiceDspEngine.MODE_BELIAL;
        }
        return mode;
    }

    public static int sanitizeStyle(int style) {
        if (style != VoiceDspEngine.STYLE_CLEAN
                && style != VoiceDspEngine.STYLE_EARRAPE
                && style != VoiceDspEngine.STYLE_DUIXIAN) {
            return VoiceDspEngine.STYLE_CLEAN;
        }
        return style;
    }

    public static float sanitizeStrength(float strength) {
        if (Float.isNaN(strength) || Float.isInfinite(strength)) {
            return 1.0f;
        }
        if (strength < 0.2f) return 0.2f;
        if (strength > 1.8f) return 1.8f;
        return strength;
    }

    public static void saveConfig(Context context, boolean enabled, int mode, int style, float strength, boolean rootPropSync) {
        final int safeMode = sanitizeMode(mode);
        final int safeStyle = sanitizeStyle(style);
        final float safeStrength = sanitizeStrength(strength);
        final long now = System.currentTimeMillis();

        File localFile = null;
        if (context != null) {
            SharedPreferences prefs = getPrefs(context);
            prefs.edit()
                    .putBoolean(KEY_ENABLED, enabled)
                    .putInt(KEY_MODE, safeMode)
                    .putInt(KEY_STYLE, safeStyle)
                    .putFloat(KEY_STRENGTH, safeStrength)
                    .putBoolean(KEY_ROOT_PROP_SYNC, rootPropSync)
                    .putLong(KEY_UPDATED_AT, now)
                    .apply();
            localFile = new File(context.getFilesDir(), "belial_voice_cfg.prop");
        }

        final String content = "enabled=" + enabled + "\n"
                + "mode=" + safeMode + "\n"
                + "style=" + safeStyle + "\n"
                + "strength=" + safeStrength + "\n"
                + "root_hal_hook=" + rootPropSync + "\n"
                + "timestamp=" + now + "\n";

        final int strengthPct = Math.round(safeStrength * 100.0f);
        PendingSync task = new PendingSync(localFile, content, enabled, safeMode, safeStyle, strengthPct, rootPropSync);

        // Coalesce rapid UI updates: if a sync is already queued, replace it with the latest snapshot
        if (PENDING_SYNC.getAndSet(task) == null) {
            SYNC_EXECUTOR.execute(VoiceConfigManager::drainPendingSyncs);
        }
    }

    private static void drainPendingSyncs() {
        while (true) {
            PendingSync task = PENDING_SYNC.getAndSet(null);
            if (task == null) {
                return;
            }
            if (task.localFile != null) {
                try (FileOutputStream fos = new FileOutputStream(task.localFile)) {
                    fos.write(task.content.getBytes(StandardCharsets.UTF_8));
                    task.localFile.setReadable(true, false);
                } catch (Throwable ignored) {
                }
            }
            if (task.syncViaRoot) {
                RootShellManager.syncGlobalConfigAndProps(
                        GLOBAL_CONFIG_PATH,
                        task.content,
                        task.enabled,
                        task.mode,
                        task.style,
                        task.strengthPct
                );
            }
        }
    }

    public static ConfigSnapshot loadFromPrefs(Context context) {
        ConfigSnapshot snap = new ConfigSnapshot();
        if (context == null) return snap;
        SharedPreferences prefs = getPrefs(context);
        snap.enabled = prefs.getBoolean(KEY_ENABLED, true);
        snap.mode = sanitizeMode(prefs.getInt(KEY_MODE, VoiceDspEngine.MODE_BELIAL));
        snap.style = sanitizeStyle(prefs.getInt(KEY_STYLE, VoiceDspEngine.STYLE_CLEAN));
        snap.strength = sanitizeStrength(prefs.getFloat(KEY_STRENGTH, 1.0f));
        snap.rootPropSync = prefs.getBoolean(KEY_ROOT_PROP_SYNC, true);
        snap.source = xSharedPrefsActive ? "xposed_prefs" : "local_prefs";
        return snap;
    }

    private static String getSystemProp(String key, String def) {
        if (sysPropGetMethod != null) {
            try {
                String val = (String) sysPropGetMethod.invoke(null, key, def);
                if (val != null && !val.isEmpty()) return val;
            } catch (Throwable ignored) {
            }
        }
        return def;
    }

    /**
     * Fallback config reader called by hooked apps when XSharedPreferences is unavailable.
     * Priority: SystemProperties -> /data/local/tmp/belial_voice_cfg.prop -> defaults.
     */
    public static ConfigSnapshot readGlobalConfigFast() {
        ConfigSnapshot snap = new ConfigSnapshot();

        // 1. Try reading from SystemProperties (set via Root `setprop`)
        String propEnabled = getSystemProp("persist.belial.voice.enabled", "");
        if (!propEnabled.isEmpty()) {
            snap.enabled = "1".equals(propEnabled) || "true".equalsIgnoreCase(propEnabled);
            try {
                snap.mode = sanitizeMode(Integer.parseInt(getSystemProp("persist.belial.voice.mode", "1")));
                snap.style = sanitizeStyle(Integer.parseInt(getSystemProp("persist.belial.voice.style", "0")));
                int pct = Integer.parseInt(getSystemProp("persist.belial.voice.strength", "100"));
                snap.strength = sanitizeStrength(pct / 100.0f);
                snap.source = "sysprop";
                return snap;
            } catch (Throwable ignored) {
            }
        }

        // 2. Fallback to /data/local/tmp/belial_voice_cfg.prop
        File f = new File(GLOBAL_CONFIG_PATH);
        if (f.exists() && f.canRead()) {
            try (FileInputStream fis = new FileInputStream(f);
                 BufferedReader br = new BufferedReader(new InputStreamReader(fis, StandardCharsets.UTF_8))) {
                Properties props = new Properties();
                props.load(br);
                snap.enabled = Boolean.parseBoolean(props.getProperty(KEY_ENABLED, "true"));
                snap.mode = sanitizeMode(Integer.parseInt(props.getProperty(KEY_MODE, String.valueOf(VoiceDspEngine.MODE_BELIAL))));
                snap.style = sanitizeStyle(Integer.parseInt(props.getProperty(KEY_STYLE, String.valueOf(VoiceDspEngine.STYLE_CLEAN))));
                snap.strength = sanitizeStrength(Float.parseFloat(props.getProperty(KEY_STRENGTH, "1.0")));
                snap.source = "global_file";
                return snap;
            } catch (Throwable ignored) {
            }
        }

        snap.enabled = true;
        snap.mode = VoiceDspEngine.MODE_BELIAL;
        snap.style = VoiceDspEngine.STYLE_CLEAN;
        snap.strength = 1.0f;
        snap.source = "default";
        return snap;
    }
}
