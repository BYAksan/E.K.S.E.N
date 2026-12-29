package android.util;

/**
 * Minimal compile-time & runtime stub for android.util.Log placed ahead of android.jar
 * when executing pure/semi-pure Kotlin media classes on the host JVM during E2E bridge tests.
 */
public final class Log {
    private Log() {}

    public static int v(String tag, String msg) { return 0; }
    public static int v(String tag, String msg, Throwable tr) { return 0; }

    public static int d(String tag, String msg) { return 0; }
    public static int d(String tag, String msg, Throwable tr) { return 0; }

    public static int i(String tag, String msg) { return 0; }
    public static int i(String tag, String msg, Throwable tr) { return 0; }

    public static int w(String tag, String msg) { return 0; }
    public static int w(String tag, String msg, Throwable tr) { return 0; }
    public static int w(String tag, Throwable tr) { return 0; }

    public static int e(String tag, String msg) { return 0; }
    public static int e(String tag, String msg, Throwable tr) { return 0; }

    public static String getStackTraceString(Throwable tr) {
        return tr == null ? "" : tr.toString();
    }
}
