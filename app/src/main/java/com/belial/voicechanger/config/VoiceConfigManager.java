package com.belial.voicechanger.config;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.belial.voicechanger.nativebridge.NativeVoiceEngine;
import com.belial.voicechanger.root.RootShellManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Unified Configuration Store & Sync Hub (v6.0 Studio Pro).
 * Syncs changes simultaneously to:
 *   1) LSPosed New XSharedPreferences (MODE_WORLD_READABLE, SELinux-safe)
 *   2) Root belial_audiod Native Daemon (via low-latency Unix socket IPC)
 *   3) Optional Root JSON fallback file (/data/local/tmp/belial_voice_v6.json)
 *
 * Strictly avoids importing de.robv.android.xposed.* so App UI & Service never hit NoClassDefFoundError.
 */
public final class VoiceConfigManager {

    private static final String TAG = "BelialConfigMgr";
    public static final String PREF_NAME = "belial_voice_v6_prefs";
    public static final String KEY_CONFIG_JSON = "active_config_json";
    public static final String KEY_CUSTOM_PRESETS = "custom_presets_json";
    public static final String KEY_ROOT_MIRROR = "root_mirror_enabled";
    public static final String KEY_SCOPE_PACKAGES = "zygisk_scope_packages";
    public static final String ROOT_JSON_PATH = "/data/local/tmp/belial_voice_v6.json";

    private static final ExecutorService SYNC_EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "BelialConfigSync");
        t.setDaemon(true);
        return t;
    });
    private static final AtomicReference<VoiceConfig> PENDING_SYNC = new AtomicReference<>();

    private VoiceConfigManager() {}

    @SuppressWarnings("deprecation")
    public static SharedPreferences openPrefs(Context ctx) {
        try {
            return ctx.getSharedPreferences(PREF_NAME, Context.MODE_WORLD_READABLE);
        } catch (SecurityException e) {
            return ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        }
    }

    @SuppressWarnings("deprecation")
    public static boolean isXSharedPrefsActive(Context ctx) {
        try {
            ctx.getSharedPreferences(PREF_NAME, Context.MODE_WORLD_READABLE);
            return true;
        } catch (SecurityException e) {
            return false;
        }
    }

    public static VoiceConfig loadConfig(Context ctx) {
        SharedPreferences sp = openPrefs(ctx);
        String json = sp.getString(KEY_CONFIG_JSON, "");
        if (json == null || json.isEmpty()) {
            // Default to Natural Yujie preset on first launch
            VoiceConfig def = VoiceConfig.getBuiltinPresets().get(1).config.copy();
            return def;
        }
        return VoiceConfig.fromJson(json);
    }

    public static void saveAndSync(Context ctx, VoiceConfig cfg) {
        if (cfg == null) return;
        VoiceConfig copy = cfg.copy();
        copy.sanitize();
        String json = copy.toJson();

        SharedPreferences sp = openPrefs(ctx);
        sp.edit().putString(KEY_CONFIG_JSON, json).apply();

        final boolean rootMirror = sp.getBoolean(KEY_ROOT_MIRROR, true);
        PENDING_SYNC.set(copy);
        SYNC_EXEC.execute(() -> {
            VoiceConfig latest = PENDING_SYNC.getAndSet(null);
            if (latest == null) return;
            try {
                NativeVoiceEngine.pushConfigToDaemon(latest);
            } catch (Throwable t) {
                Log.w(TAG, "Daemon IPC push skipped: " + t.getMessage());
            }
            if (rootMirror) {
                try {
                    RootShellManager.writeRootConfigJson(latest.toJson());
                } catch (Throwable t) {
                    Log.w(TAG, "Root config mirror skipped: " + t.getMessage());
                }
            }
        });
    }

    public static boolean isRootMirrorEnabled(Context ctx) {
        return openPrefs(ctx).getBoolean(KEY_ROOT_MIRROR, true);
    }

    public static void setRootMirrorEnabled(Context ctx, boolean enabled) {
        openPrefs(ctx).edit().putBoolean(KEY_ROOT_MIRROR, enabled).apply();
    }

    public static String getZygiskScopeList(Context ctx) {
        String def = "com.tencent.tmgp.sgame\ncom.tencent.tmgp.pubgmhd\ncom.tencent.mm\n"
            + "com.tencent.mobileqq\ncom.ss.android.ugc.aweme\ncom.discord\ncn.soulapp.android\ncom.duowan.mobile";
        return openPrefs(ctx).getString(KEY_SCOPE_PACKAGES, def);
    }

    public static void saveZygiskScopeList(Context ctx, String scopeText) {
        String clean = scopeText == null ? "" : scopeText.trim();
        openPrefs(ctx).edit().putString(KEY_SCOPE_PACKAGES, clean).apply();
        SYNC_EXEC.execute(() -> RootShellManager.writeZygiskScope(clean));
    }

    public static List<VoiceConfig> loadCustomPresets(Context ctx) {
        List<VoiceConfig> out = new ArrayList<>();
        String raw = openPrefs(ctx).getString(KEY_CUSTOM_PRESETS, "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) out.add(VoiceConfig.fromJson(o.toString()));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    public static void saveCustomPreset(Context ctx, VoiceConfig preset) {
        if (preset == null) return;
        List<VoiceConfig> all = loadCustomPresets(ctx);
        all.removeIf(p -> p.presetName != null && p.presetName.equals(preset.presetName));
        all.add(0, preset.copy());
        writeCustomPresets(ctx, all);
    }

    public static void deleteCustomPreset(Context ctx, String name) {
        List<VoiceConfig> all = loadCustomPresets(ctx);
        all.removeIf(p -> p.presetName != null && p.presetName.equals(name));
        writeCustomPresets(ctx, all);
    }

    private static void writeCustomPresets(Context ctx, List<VoiceConfig> list) {
        JSONArray arr = new JSONArray();
        for (VoiceConfig c : list) {
            try {
                arr.put(new JSONObject(c.toJson()));
            } catch (Throwable ignored) {
            }
        }
        openPrefs(ctx).edit().putString(KEY_CUSTOM_PRESETS, arr.toString()).apply();
    }
}
