package com.belial.voicechanger.root;

import java.io.BufferedReader;
import java.io.DataOutputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/**
 * Root (su) Privilege & Cross-Process Property Sync Manager v5.0.
 */
public class RootShellManager {

    private static volatile Boolean cachedRootStatus = null;

    public static class ShellResult {
        public final int exitCode;
        public final String stdout;
        public final String stderr;

        public ShellResult(int exitCode, String stdout, String stderr) {
            this.exitCode = exitCode;
            this.stdout = stdout;
            this.stderr = stderr;
        }

        public boolean isSuccess() {
            return exitCode == 0;
        }
    }

    public static boolean checkRootAccess() {
        ShellResult res = execSu("id");
        boolean ok = res.isSuccess() && res.stdout != null && res.stdout.contains("uid=0");
        cachedRootStatus = ok;
        return ok;
    }

    public static boolean isRootGrantedCached() {
        return cachedRootStatus != null && cachedRootStatus;
    }

    public static ShellResult execSu(String... commands) {
        Process process = null;
        try {
            process = Runtime.getRuntime().exec("su");
            DataOutputStream os = new DataOutputStream(process.getOutputStream());
            for (String cmd : commands) {
                os.writeBytes(cmd + "\n");
            }
            os.writeBytes("exit\n");
            os.flush();

            StringBuilder out = new StringBuilder();
            StringBuilder err = new StringBuilder();

            try (BufferedReader brOut = new BufferedReader(new InputStreamReader(process.getInputStream()));
                 BufferedReader brErr = new BufferedReader(new InputStreamReader(process.getErrorStream()))) {
                String line;
                while ((line = brOut.readLine()) != null) {
                    out.append(line).append("\n");
                }
                while ((line = brErr.readLine()) != null) {
                    err.append(line).append("\n");
                }
            }

            int code = process.waitFor();
            return new ShellResult(code, out.toString().trim(), err.toString().trim());
        } catch (Throwable t) {
            return new ShellResult(-1, "", t.getMessage() != null ? t.getMessage() : "su execution failed");
        } finally {
            if (process != null) {
                try {
                    process.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * Synchronize both Android SystemProperties and the fallback config file via Root.
     * Called exclusively from VoiceConfigManager's serialized executor to avoid race conditions.
     */
    public static boolean syncGlobalConfigAndProps(String path, String content, boolean enabled, int mode, int style, int strengthPct) {
        // Ensure heredoc delimiter never collides with content and always ends with newline
        String safeContent = content.endsWith("\n") ? content : (content + "\n");
        ShellResult res = execSu(
                "setprop persist.belial.voice.enabled " + (enabled ? "1" : "0"),
                "setprop persist.belial.voice.mode " + mode,
                "setprop persist.belial.voice.style " + style,
                "setprop persist.belial.voice.strength " + strengthPct,
                "cat << 'EOF_BELIAL' > " + path + "\n" + safeContent + "EOF_BELIAL",
                "chmod 0644 " + path,
                "chcon u:object_r:shell_data_file:s0 " + path + " 2>/dev/null || true"
        );
        return res.isSuccess();
    }

    /**
     * Read-only diagnostic probe for Root environment (SELinux status, platform, PCM capture nodes).
     * Does NOT mutate `persist.belial.voice.*` properties (avoiding races with VoiceConfigManager).
     */
    public static String probeRootAudioEnvironment() {
        List<String> cmds = new ArrayList<>();
        cmds.add("echo \"SELinux=$(getenforce 2>/dev/null || echo unknown)\"");
        cmds.add("echo \"Platform=$(getprop ro.board.platform)\"");
        cmds.add("echo \"PCM=$(ls /dev/snd/pcmC*c 2>/dev/null | head -n 3 | tr '\\n' ' ')\"");

        ShellResult res = execSu(cmds.toArray(new String[0]));
        if (!res.isSuccess()) {
            return "Root 未授权或执行失败: " + res.stderr;
        }
        String info = res.stdout.replace("\n", " | ").trim();
        return "Root 环境已就绪 (" + (info.isEmpty() ? "uid=0" : info) + ")";
    }

    public static void grantSelfPermissionsViaRoot(String packageName) {
        new Thread(() -> {
            execSu(
                    "pm grant " + packageName + " android.permission.RECORD_AUDIO 2>/dev/null",
                    "pm grant " + packageName + " android.permission.MODIFY_AUDIO_SETTINGS 2>/dev/null",
                    "pm grant " + packageName + " android.permission.POST_NOTIFICATIONS 2>/dev/null",
                    "appops set " + packageName + " SYSTEM_ALERT_WINDOW allow 2>/dev/null",
                    "appops set " + packageName + " RECORD_AUDIO allow 2>/dev/null",
                    "appops set " + packageName + " PROJECT_MEDIA allow 2>/dev/null"
            );
        }, "BelialPermGrantThread").start();
    }
}
