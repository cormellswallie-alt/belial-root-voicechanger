package com.belial.voicechanger.root;

import com.belial.voicechanger.config.VoiceConfigManager;
import com.belial.voicechanger.nativebridge.NativeVoiceEngine;

import java.io.BufferedReader;
import java.io.DataOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Unified Root & Zygisk Environment Manager (Magisk / KernelSU / APatch).
 * Probes root provider, Zygisk module presence, and belial_audiod daemon health,
 * and allows one-tap daemon restart, scope sync, and model mirroring.
 */
public final class RootShellManager {

    public static final String MODULE_DIR = "/data/adb/modules/belial_voicechanger";
    public static final String DAEMON_BIN = MODULE_DIR + "/bin/belial_audiod";
    public static final String DATA_DIR = "/data/adb/belial_voice";
    public static final String SCOPE_FILE = DATA_DIR + "/scope.list";
    public static final String ROOT_MODELS_DIR = "/data/local/tmp/belial_models";

    private static final ExecutorService IO_EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "BelialRootIO");
        t.setDaemon(true);
        return t;
    });

    public static class EnvStatus {
        public boolean hasRoot = false;
        public String rootProvider = "未授权 Root";
        public boolean zygiskModuleInstalled = false;
        public boolean daemonRunning = false;
        public boolean nativeEngineLoaded = false;
        public String selinuxMode = "Unknown";
    }

    private RootShellManager() {}

    public static String execSu(String cmd) {
        Process proc = null;
        try {
            proc = Runtime.getRuntime().exec(new String[]{"su", "-c", "sh"});
            try (DataOutputStream os = new DataOutputStream(proc.getOutputStream())) {
                os.write((cmd + "\nexit\n").getBytes(StandardCharsets.UTF_8));
                os.flush();
            }
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream()))) {
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line).append('\n');
                }
            }
            proc.waitFor();
            return sb.toString().trim();
        } catch (Throwable t) {
            return "";
        } finally {
            if (proc != null) {
                try { proc.destroy(); } catch (Throwable ignored) {}
            }
        }
    }

    public static EnvStatus probeEnvironment() {
        EnvStatus st = new EnvStatus();
        st.nativeEngineLoaded = NativeVoiceEngine.isNativeLoaded();
        st.daemonRunning = NativeVoiceEngine.isDaemonAlive();

        String probe = execSu(
            "echo ROOT_OK;"
            + "if [ -d /data/adb/ksu ]; then echo PROV=KernelSU;"
            + "elif [ -d /data/adb/ap ]; then echo PROV=APatch;"
            + "elif command -v magisk >/dev/null 2>&1; then echo PROV=Magisk;"
            + "else echo PROV=GenericSU; fi;"
            + "if [ -d " + MODULE_DIR + " ]; then echo MOD=1; else echo MOD=0; fi;"
            + "getenforce 2>/dev/null | sed 's/^/SE=/'"
        );
        if (probe.contains("ROOT_OK")) {
            st.hasRoot = true;
            for (String line : probe.split("\n")) {
                if (line.startsWith("PROV=")) st.rootProvider = line.substring(5).trim();
                else if (line.equals("MOD=1")) st.zygiskModuleInstalled = true;
                else if (line.startsWith("SE=")) st.selinuxMode = line.substring(3).trim();
            }
        }
        return st;
    }

    public static boolean restartDaemon() {
        String out = execSu(
            "pkill -f belial_audiod 2>/dev/null || true; sleep 0.15; "
            + "if [ -x " + DAEMON_BIN + " ]; then "
            + "  LD_LIBRARY_PATH=" + MODULE_DIR + "/lib:/system/lib64 nohup " + DAEMON_BIN
            + " >/data/local/tmp/belial_audiod.log 2>&1 & "
            + "  sleep 0.25; echo STARTED; "
            + "else echo NO_BIN; fi"
        );
        return out.contains("STARTED") && NativeVoiceEngine.isDaemonAlive();
    }

    public static void writeRootConfigJson(String json) {
        if (json == null) return;
        String safe = json.replace("'", "'\\''");
        execSu("cat <<'BELIAL_EOF' > " + VoiceConfigManager.ROOT_JSON_PATH + "\n"
            + safe + "\nBELIAL_EOF\nchmod 0644 " + VoiceConfigManager.ROOT_JSON_PATH);
    }

    public static void writeZygiskScope(String scopeText) {
        String safe = scopeText == null ? "" : scopeText.replace("'", "'\\''");
        execSu("mkdir -p " + DATA_DIR + " && cat <<'BELIAL_EOF' > " + SCOPE_FILE + "\n"
            + safe + "\nBELIAL_EOF\nchmod 0644 " + SCOPE_FILE);
    }

    public static void mirrorModelForDaemonAsync(String srcPath, String fileName) {
        IO_EXEC.execute(() -> {
            String safeSrc = srcPath.replace("'", "'\\''");
            String safeDst = (ROOT_MODELS_DIR + "/" + fileName).replace("'", "'\\''");
            execSu("mkdir -p " + ROOT_MODELS_DIR + " && cp -f '" + safeSrc + "' '" + safeDst
                + "' && chmod 0644 '" + safeDst + "'");
        });
    }
}
