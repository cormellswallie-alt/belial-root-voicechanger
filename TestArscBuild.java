import com.reandroid.apk.ApkModule;
import com.reandroid.apk.ApkModuleXmlEncoder;
import com.reandroid.apk.APKLogger;
import java.io.File;

public class TestArscBuild {
    public static void main(String[] args) throws Exception {
        File projectDir = new File(args[0]);
        File outApk = new File(args[1]);
        ApkModuleXmlEncoder encoder = new ApkModuleXmlEncoder();
        encoder.setApkLogger(new APKLogger() {
            public void logMessage(String msg) { System.out.println("[INFO] " + msg); }
            public void logError(String msg, Throwable tr) { System.err.println("[ERR] " + msg); if (tr != null) tr.printStackTrace(); }
            public void logVerbose(String msg) { System.out.println("[VERB] " + msg); }
        });
        encoder.scanDirectory(projectDir);
        ApkModule module = encoder.getApkModule();
        module.writeApk(outApk);
        System.out.println("Successfully wrote APK: " + outApk.getAbsolutePath() + " (" + outApk.length() + " bytes)");
    }
}
