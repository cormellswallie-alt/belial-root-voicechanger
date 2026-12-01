package de.robv.android.xposed;

import java.io.File;

/**
 * Compile-time stub for de.robv.android.xposed.XSharedPreferences.
 * Excluded from classes.dex; resolved at runtime by LSPosed / Xposed framework.
 */
public final class XSharedPreferences {
    public XSharedPreferences(String packageName) {}
    public XSharedPreferences(String packageName, String prefFileName) {}
    public XSharedPreferences(File prefFile) {}

    public File getFile() { return null; }
    public boolean makeWorldReadable() { return false; }
    public boolean hasFileChanged() { return false; }
    public void reload() {}
    public boolean contains(String key) { return false; }
    public boolean getBoolean(String key, boolean defValue) { return defValue; }
    public int getInt(String key, int defValue) { return defValue; }
    public float getFloat(String key, float defValue) { return defValue; }
    public long getLong(String key, long defValue) { return defValue; }
    public String getString(String key, String defValue) { return defValue; }
}
