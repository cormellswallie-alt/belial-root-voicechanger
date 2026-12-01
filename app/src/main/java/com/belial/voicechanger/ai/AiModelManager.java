package com.belial.voicechanger.ai;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import com.belial.voicechanger.root.RootShellManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Manages on-device ONNX Runtime neural voice conversion models (RVC v2 / DDSP-SVC / Generic Streaming PCM).
 * Unpacks built-in verified .onnx demo models on first launch, imports external user .onnx models via SAF,
 * and mirrors models for root belial_audiod access when needed.
 */
public final class AiModelManager {

    public static final String MODELS_DIR = "onnx_models";
    public static final String[] BUILTIN_MODELS = new String[]{
        "neural_sweet_formant_16k.onnx",
        "neural_broadcast_warmth_16k.onnx"
    };

    public static class ModelEntry {
        public final String fileName;
        public final String absolutePath;
        public final long sizeBytes;
        public final boolean isBuiltin;
        public final String hintArch;

        public ModelEntry(String fileName, String absolutePath, long sizeBytes, boolean isBuiltin) {
            this.fileName = fileName;
            this.absolutePath = absolutePath;
            this.sizeBytes = sizeBytes;
            this.isBuiltin = isBuiltin;
            String low = fileName.toLowerCase();
            if (low.contains("rvc")) this.hintArch = "RVC v2";
            else if (low.contains("ddsp")) this.hintArch = "DDSP-SVC";
            else if (low.contains("hubert") || low.contains("contentvec")) this.hintArch = "Encoder";
            else this.hintArch = "Streaming ONNX";
        }
    }

    private AiModelManager() {}

    public static File getModelsDir(Context ctx) {
        File dir = new File(ctx.getFilesDir(), MODELS_DIR);
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public static void ensureBuiltinModelsUnpacked(Context ctx) {
        File dir = getModelsDir(ctx);
        for (String name : BUILTIN_MODELS) {
            File dst = new File(dir, name);
            if (dst.exists() && dst.length() > 100) continue;
            try (InputStream in = ctx.getAssets().open("models/" + name);
                 FileOutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    public static List<ModelEntry> listModels(Context ctx) {
        ensureBuiltinModelsUnpacked(ctx);
        File dir = getModelsDir(ctx);
        File[] files = dir.listFiles((d, name) -> name.toLowerCase().endsWith(".onnx"));
        List<ModelEntry> list = new ArrayList<>();
        if (files != null) {
            for (File f : files) {
                boolean builtin = false;
                for (String b : BUILTIN_MODELS) {
                    if (b.equals(f.getName())) {
                        builtin = true;
                        break;
                    }
                }
                list.add(new ModelEntry(f.getName(), f.getAbsolutePath(), f.length(), builtin));
            }
        }
        Collections.sort(list, (a, b) -> {
            if (a.isBuiltin != b.isBuiltin) return a.isBuiltin ? -1 : 1;
            return a.fileName.compareToIgnoreCase(b.fileName);
        });
        return list;
    }

    public static File importModelFromUri(Context ctx, Uri uri) throws Exception {
        String name = queryDisplayName(ctx, uri);
        if (name == null || name.trim().isEmpty()) {
            name = "imported_" + System.currentTimeMillis() + ".onnx";
        }
        name = name.replaceAll("[^a-zA-Z0-9._-]", "_");
        if (!name.toLowerCase().endsWith(".onnx")) {
            name += ".onnx";
        }
        File dst = new File(getModelsDir(ctx), name);
        try (InputStream in = ctx.getContentResolver().openInputStream(uri);
             FileOutputStream out = new FileOutputStream(dst)) {
            if (in == null) throw new IllegalStateException("无法打开所选模型文件");
            byte[] buf = new byte[32768];
            int n;
            long total = 0;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                total += n;
            }
            if (total < 64) {
                dst.delete();
                throw new IllegalArgumentException("文件过小，不是有效的 ONNX 模型");
            }
        }
        // Mirror to root-accessible tmp path in background so belial_audiod can load it cleanly
        RootShellManager.mirrorModelForDaemonAsync(dst.getAbsolutePath(), dst.getName());
        return dst;
    }

    public static String describeArch(int archCode) {
        switch (archCode) {
            case 1: return "Generic Streaming PCM";
            case 2: return "DDSP-SVC Neural";
            case 3: return "RVC v2 Neural";
            default: return "未加载";
        }
    }

    private static String queryDisplayName(Context ctx, Uri uri) {
        try (Cursor c = ctx.getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) return c.getString(idx);
            }
        } catch (Throwable ignored) {
        }
        return uri.getLastPathSegment();
    }
}
