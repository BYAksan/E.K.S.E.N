package android.content;

import android.os.Looper;
import java.io.File;

/**
 * Minimal non-throwing stub for android.content.Context placed ahead of android.jar
 * when running Vision Stage 9 Kotlin classes on the host JVM.
 */
public abstract class Context {
    public static final int MODE_PRIVATE = 0;
    public static final String NSD_SERVICE = "servicediscovery";
    public static final String WIFI_SERVICE = "wifi";

    public Context() {}

    public abstract Context getApplicationContext();
    public abstract SharedPreferences getSharedPreferences(String name, int mode);
    public abstract String getPackageName();

    public Object getSystemService(String name) { return null; }
    public final <T> T getSystemService(Class<T> serviceClass) { return null; }
    public int checkSelfPermission(String permission) { return 0; }
    public File getFilesDir() { return new File("."); }
    public File getCacheDir() { return new File("."); }
    public Looper getMainLooper() { return null; }
}
