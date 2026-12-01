package com.belial.voicechanger.config;

import android.content.Context;
import android.content.SharedPreferences;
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

/**
 * Cross-process configuration manager for Belial Root Voice Changer v4.0.
 *
 * Dual-Channel Cross-Process Sync (SELinux-proof for QQ / WeChat):
 *  1) Android SystemProperties (`persist.belial.voice.enabled/mode/style/strength`):
 *     Readable in 100% of app processes via `android.os.SystemProperties.get(...)` with zero file
 *     SELinux restrictions.
 *  2) Global file `/data/local/tmp/belial_voice_cfg.prop` with `chcon u:object_r:shell_data_file:s0`
 *     and `chmod 0644`.
 */
public class VoiceConfigManager {

    public static final String PREF_NAME = "belial_voice_prefs";
    public static final String GLOBAL_CONFIG_PATH = "/data/local/tmp/belial_voice_cfg.prop";

    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_MODE = "mode";
    private static final String KEY_STYLE = "style";
    private static final String KEY_STRENGTH = "strength";
    private static final String KEY_ROOT_HAL_HOOK = "root_hal_hook";

    private static Method sysPropGetMethod = null;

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
        public int style = VoiceDspEngine.STYLE_CLEAN; // 默认清爽纯净模式
        public float strength = 1.0f;
        public boolean rootHalHook = true;
    }

    public static void saveConfig(Context context, boolean enabled, int mode, int style, float strength, boolean rootHalHook) {
        if (context != null) {
            SharedPreferences prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            prefs.edit()
                    .putBoolean(KEY_ENABLED, enabled)
                    .putInt(KEY_MODE, mode)
                    .putInt(KEY_STYLE, style)
                    .putFloat(KEY_STRENGTH, strength)
                    .putBoolean(KEY_ROOT_HAL_HOOK, rootHalHook)
                    .apply();
        }

        final String content = "enabled=" + enabled + "\n"
                + "mode=" + mode + "\n"
                + "style=" + style + "\n"
                + "strength=" + strength + "\n"
                + "root_hal_hook=" + rootHalHook + "\n"
                + "timestamp=" + System.currentTimeMillis() + "\n";

        try {
            if (context != null) {
                File localFile = new File(context.getFilesDir(), "belial_voice_cfg.prop");
                try (FileOutputStream fos = new FileOutputStream(localFile)) {
                    fos.write(content.getBytes(StandardCharsets.UTF_8));
                }
                localFile.setReadable(true, false);
            }
        } catch (Throwable ignored) {
        }

        final int strengthPct = Math.round(strength * 100.0f);
        new Thread(() -> {
            RootShellManager.syncGlobalConfigAndProps(
                    GLOBAL_CONFIG_PATH,
                    content,
                    enabled,
                    mode,
                    style,
                    strengthPct
            );
        }).start();
    }

    public static ConfigSnapshot loadFromPrefs(Context context) {
        ConfigSnapshot snap = new ConfigSnapshot();
        if (context == null) return snap;
        SharedPreferences prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        snap.enabled = prefs.getBoolean(KEY_ENABLED, true);
        snap.mode = prefs.getInt(KEY_MODE, VoiceDspEngine.MODE_BELIAL);
        snap.style = prefs.getInt(KEY_STYLE, VoiceDspEngine.STYLE_CLEAN);
        snap.strength = prefs.getFloat(KEY_STRENGTH, 1.0f);
        snap.rootHalHook = prefs.getBoolean(KEY_ROOT_HAL_HOOK, true);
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
     * Fast, SELinux-resilient config reader called inside hooked apps (QQ / WeChat / Games).
     * Reads from SystemProperties first (zero disk I/O & immune to SELinux file blocks),
     * then falls back to /data/local/tmp/belial_voice_cfg.prop.
     */
    public static ConfigSnapshot readGlobalConfigFast() {
        ConfigSnapshot snap = new ConfigSnapshot();

        // 1. Try reading from SystemProperties (set via Root `setprop`)
        String propEnabled = getSystemProp("persist.belial.voice.enabled", "");
        if (!propEnabled.isEmpty()) {
            snap.enabled = "1".equals(propEnabled) || "true".equalsIgnoreCase(propEnabled);
            try {
                snap.mode = Integer.parseInt(getSystemProp("persist.belial.voice.mode", "1"));
                snap.style = Integer.parseInt(getSystemProp("persist.belial.voice.style", "0"));
                int pct = Integer.parseInt(getSystemProp("persist.belial.voice.strength", "100"));
                snap.strength = pct / 100.0f;
                return snap;
            } catch (Throwable ignored) {
            }
        }

        // 2. Fallback to /data/local/tmp/belial_voice_cfg.prop
        File f = new File(GLOBAL_CONFIG_PATH);
        if (!f.exists() || !f.canRead()) {
            snap.enabled = true;
            snap.mode = VoiceDspEngine.MODE_BELIAL;
            snap.style = VoiceDspEngine.STYLE_CLEAN;
            snap.strength = 1.0f;
            return snap;
        }
        try (FileInputStream fis = new FileInputStream(f);
             BufferedReader br = new BufferedReader(new InputStreamReader(fis, StandardCharsets.UTF_8))) {
            Properties props = new Properties();
            props.load(br);
            snap.enabled = Boolean.parseBoolean(props.getProperty("enabled", "true"));
            snap.mode = Integer.parseInt(props.getProperty("mode", String.valueOf(VoiceDspEngine.MODE_BELIAL)));
            snap.style = Integer.parseInt(props.getProperty("style", String.valueOf(VoiceDspEngine.STYLE_CLEAN)));
            snap.strength = Float.parseFloat(props.getProperty("strength", "1.0"));
        } catch (Throwable ignored) {
        }
        return snap;
    }
}
