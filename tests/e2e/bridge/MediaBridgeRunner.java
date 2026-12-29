package com.vision.kiosk.e2ebridge;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.net.ServerSocket;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reflection-based JVM test bridge for Vision Stage 9 Android media classes.
 * Compiled into a temporary directory by tests/e2e; zero writes to android-kiosk/.
 */
public final class MediaBridgeRunner {

    private MediaBridgeRunner() {}

    public static void main(String[] args) throws Exception {
        String mode = "probe";
        int requestedPort = 0;
        long inactivityMs = -1L;
        long pingIntervalMs = -1L;
        for (int i = 0; i < args.length; i++) {
            if ("--mode".equals(args[i]) && i + 1 < args.length) {
                mode = args[++i];
            } else if ("--port".equals(args[i]) && i + 1 < args.length) {
                requestedPort = Integer.parseInt(args[++i]);
            } else if (("--inactivity-ms".equals(args[i]) || "--inactivity-timeout-ms".equals(args[i]))
                    && i + 1 < args.length) {
                inactivityMs = Long.parseLong(args[++i]);
            } else if ("--ping-interval-ms".equals(args[i]) && i + 1 < args.length) {
                pingIntervalMs = Long.parseLong(args[++i]);
            }
        }

        switch (mode) {
            case "probe":
                runProbe();
                break;
            case "check-prefs":
                runCheckPrefs();
                break;
            case "tcp-server":
                runTcpServer(requestedPort, pingIntervalMs, inactivityMs);
                break;
            default:
                System.err.println("Unknown mode: " + mode);
                System.exit(2);
        }
    }

    private static void runProbe() {
        String[] classes = {
            "com.vision.kiosk.model.ScreenMode",
            "com.vision.kiosk.model.MediaPlaybackStatus",
            "com.vision.kiosk.model.MediaKind",
            "com.vision.kiosk.model.MediaState",
            "com.vision.kiosk.model.MediaCommand",
            "com.vision.kiosk.model.PairedMediaDevice",
            "com.vision.kiosk.data.VisionPrefs",
            "com.vision.kiosk.media.MediaProtocol",
            "com.vision.kiosk.media.MediaPairingManager",
            "com.vision.kiosk.media.MediaSessionSelector",
            "com.vision.kiosk.media.MediaReceiverServer",
            "com.vision.kiosk.media.MediaNsdAdvertiser"
        };

        Map<String, Map<String, Object>> store = new ConcurrentHashMap<>();
        Context ctx = createInMemoryContext(store);
        boolean contextOk = (ctx.getApplicationContext() == ctx)
            && "com.vision.kiosk".equals(ctx.getPackageName());

        SharedPreferences sp = ctx.getSharedPreferences("vision_prefs", Context.MODE_PRIVATE);
        sp.edit().putString("k", "v").putInt("p", 8765).apply();
        boolean prefsStubOk = "v".equals(sp.getString("k", "")) && sp.getInt("p", 0) == 8765;
        sp.edit().remove("k").apply();
        prefsStubOk = prefsStubOk && (sp.getString("k", null) == null);
        prefsStubOk = prefsStubOk && sp.edit().clear().commit() && (sp.getInt("p", -1) == -1);

        Map<String, Boolean> found = new LinkedHashMap<>();
        for (String cls : classes) {
            try {
                Class.forName(cls);
                found.put(cls, Boolean.TRUE);
            } catch (Throwable t) {
                found.put(cls, Boolean.FALSE);
            }
        }

        boolean allRuntimePresent = Boolean.TRUE.equals(found.get("com.vision.kiosk.data.VisionPrefs"))
            && Boolean.TRUE.equals(found.get("com.vision.kiosk.media.MediaPairingManager"))
            && Boolean.TRUE.equals(found.get("com.vision.kiosk.media.MediaSessionSelector"))
            && Boolean.TRUE.equals(found.get("com.vision.kiosk.media.MediaReceiverServer"));

        boolean bridgeInstantiationOk = false;
        if (allRuntimePresent) {
            try {
                Object prefs = instantiateVisionPrefs(ctx);
                Object pm = instantiatePairingManager(prefs);
                String pin = String.valueOf(invokeNoArg(pm, "generatePin", "getOrCreateActivePin"));
                if (pin.length() != 6) {
                    throw new IllegalStateException("Expected 6-digit PIN, got: " + pin);
                }
                Object ss = instantiateSessionSelector();
                Class<?> fn1Cls = Class.forName("kotlin.jvm.functions.Function1");
                Object unitVal = kotlinUnit();
                Object noopFn1 = Proxy.newProxyInstance(
                    fn1Cls.getClassLoader(),
                    new Class<?>[]{fn1Cls},
                    (p, m, a) -> unitVal
                );
                Object srv = instantiateReceiverServer(0, pm, ss, prefs, ctx, noopFn1, -1L, -1L);
                if (srv == null) {
                    throw new IllegalStateException("instantiateReceiverServer returned null");
                }
                bridgeInstantiationOk = true;
            } catch (Throwable t) {
                t.printStackTrace(System.err);
                System.exit(1);
            }
        }

        // Format JSON purely with StringBuilder (never touch android.jar Stub! JSONObject)
        StringBuilder sb = new StringBuilder();
        sb.append("{");
        sb.append("\"context_ok\":").append(contextOk).append(",");
        sb.append("\"prefs_stub_ok\":").append(prefsStubOk).append(",");
        sb.append("\"bridge_instantiation_ok\":").append(bridgeInstantiationOk).append(",");
        sb.append("\"classes\":{");
        int idx = 0;
        for (Map.Entry<String, Boolean> entry : found.entrySet()) {
            if (idx++ > 0) sb.append(",");
            sb.append("\"").append(entry.getKey()).append("\":").append(entry.getValue());
        }
        sb.append("}}");
        System.out.println(sb.toString());
        System.out.flush();
    }

    private static void runCheckPrefs() throws Exception {
        Map<String, Map<String, Object>> store = new ConcurrentHashMap<>();
        Context ctx = createInMemoryContext(store);
        Object prefs = instantiateVisionPrefs(ctx);
        Method getMediaPort = prefs.getClass().getMethod("getMediaPort");
        Method setMediaPort = prefs.getClass().getMethod("setMediaPort", int.class);

        int defaultPort = ((Integer) getMediaPort.invoke(prefs)).intValue();
        setMediaPort.invoke(prefs, 80);
        int port80 = ((Integer) getMediaPort.invoke(prefs)).intValue();
        setMediaPort.invoke(prefs, 1024);
        int port1024 = ((Integer) getMediaPort.invoke(prefs)).intValue();
        setMediaPort.invoke(prefs, 65535);
        int port65535 = ((Integer) getMediaPort.invoke(prefs)).intValue();
        setMediaPort.invoke(prefs, 70000);
        int port70000 = ((Integer) getMediaPort.invoke(prefs)).intValue();

        StringBuilder sb = new StringBuilder();
        sb.append("{");
        sb.append("\"default_port\":").append(defaultPort).append(",");
        sb.append("\"port_80\":").append(port80).append(",");
        sb.append("\"port_1024\":").append(port1024).append(",");
        sb.append("\"port_65535\":").append(port65535).append(",");
        sb.append("\"port_70000\":").append(port70000);
        sb.append("}");
        System.out.println(sb.toString());
        System.out.flush();
    }

    private static int findFreePort() throws Exception {
        try (ServerSocket ss = new ServerSocket(0)) {
            ss.setReuseAddress(true);
            return ss.getLocalPort();
        }
    }

    private static final class InMemoryContext extends Context {
        private final Map<String, Map<String, Object>> store;

        InMemoryContext(Map<String, Map<String, Object>> store) {
            this.store = store;
        }

        @Override
        public Context getApplicationContext() {
            return this;
        }

        @Override
        public SharedPreferences getSharedPreferences(String name, int mode) {
            Map<String, Object> map = store.computeIfAbsent(
                name == null ? "default" : name,
                k -> new ConcurrentHashMap<>()
            );
            return createPrefsProxy(map);
        }

        @Override
        public String getPackageName() {
            return "com.vision.kiosk";
        }

        @Override
        public String toString() {
            return "E2EMemoryContext";
        }
    }

    private static Context createInMemoryContext(Map<String, Map<String, Object>> store) {
        return new InMemoryContext(store);
    }

    private static SharedPreferences createPrefsProxy(Map<String, Object> map) {
        return (SharedPreferences) Proxy.newProxyInstance(
            SharedPreferences.class.getClassLoader(),
            new Class<?>[]{SharedPreferences.class},
            new InvocationHandler() {
                @Override
                public Object invoke(Object proxy, Method method, Object[] args) {
                    String name = method.getName();
                    if ("getString".equals(name)) {
                        Object v = map.get(args[0]);
                        return v instanceof String ? v : args[1];
                    }
                    if ("getInt".equals(name)) {
                        Object v = map.get(args[0]);
                        return v instanceof Integer ? v : args[1];
                    }
                    if ("getLong".equals(name)) {
                        Object v = map.get(args[0]);
                        return v instanceof Long ? v : args[1];
                    }
                    if ("getFloat".equals(name)) {
                        Object v = map.get(args[0]);
                        return v instanceof Float ? v : args[1];
                    }
                    if ("getBoolean".equals(name)) {
                        Object v = map.get(args[0]);
                        return v instanceof Boolean ? v : args[1];
                    }
                    if ("getStringSet".equals(name)) {
                        Object v = map.get(args[0]);
                        return v instanceof Set ? v : args[1];
                    }
                    if ("contains".equals(name)) {
                        return map.containsKey(args[0]);
                    }
                    if ("getAll".equals(name)) {
                        return new HashMap<>(map);
                    }
                    if ("edit".equals(name)) {
                        return createEditorProxy(map);
                    }
                    if ("toString".equals(name)) return "E2ESharedPreferences";
                    if ("hashCode".equals(name)) return System.identityHashCode(proxy);
                    if ("equals".equals(name)) return proxy == (args != null && args.length > 0 ? args[0] : null);
                    return null;
                }
            }
        );
    }

    private static SharedPreferences.Editor createEditorProxy(Map<String, Object> map) {
        Map<String, Object> pending = new LinkedHashMap<>();
        Set<String> removals = new HashSet<>();
        final boolean[] clearFlag = {false};
        return (SharedPreferences.Editor) Proxy.newProxyInstance(
            SharedPreferences.Editor.class.getClassLoader(),
            new Class<?>[]{SharedPreferences.Editor.class},
            new InvocationHandler() {
                @Override
                public Object invoke(Object proxy, Method method, Object[] args) {
                    String name = method.getName();
                    if (name.startsWith("put") && args != null && args.length == 2) {
                        if (args[1] == null) {
                            removals.add(String.valueOf(args[0]));
                            pending.remove(String.valueOf(args[0]));
                        } else {
                            pending.put(String.valueOf(args[0]), args[1]);
                        }
                        return proxy;
                    }
                    if ("remove".equals(name) && args != null && args.length == 1) {
                        removals.add(String.valueOf(args[0]));
                        pending.remove(String.valueOf(args[0]));
                        return proxy;
                    }
                    if ("clear".equals(name)) {
                        clearFlag[0] = true;
                        pending.clear();
                        return proxy;
                    }
                    if ("apply".equals(name) || "commit".equals(name)) {
                        if (clearFlag[0]) {
                            map.clear();
                        }
                        for (String r : removals) {
                            map.remove(r);
                        }
                        map.putAll(pending);
                        return "commit".equals(name) ? Boolean.TRUE : null;
                    }
                    return proxy;
                }
            }
        );
    }

    private static Object kotlinUnit() {
        try {
            Class<?> unitCls = Class.forName("kotlin.Unit");
            return unitCls.getField("INSTANCE").get(null);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object instantiateVisionPrefs(Context ctx) throws Exception {
        Class<?> prefsCls = Class.forName("com.vision.kiosk.data.VisionPrefs");

        // 1. Static factory methods get(Context) / getInstance(Context)
        for (Method m : prefsCls.getMethods()) {
            if (Modifier.isStatic(m.getModifiers())
                    && ("get".equals(m.getName()) || "getInstance".equals(m.getName()))) {
                Class<?>[] params = m.getParameterTypes();
                if (params.length == 1 && params[0].isAssignableFrom(Context.class)) {
                    return m.invoke(null, ctx);
                }
            }
        }

        // 2. Kotlin Companion.get(Context) / Companion.getInstance(Context)
        try {
            Field compField = prefsCls.getField("Companion");
            Object comp = compField.get(null);
            if (comp != null) {
                for (String mName : new String[]{"get", "getInstance"}) {
                    for (Method m : comp.getClass().getMethods()) {
                        if (mName.equals(m.getName())) {
                            Class<?>[] params = m.getParameterTypes();
                            if (params.length == 1 && params[0].isAssignableFrom(Context.class)) {
                                return m.invoke(comp, ctx);
                            }
                        }
                    }
                }
            }
        } catch (NoSuchFieldException ignored) {}

        // 3. Public constructor fallback VisionPrefs(Context)
        for (Constructor<?> c : prefsCls.getConstructors()) {
            Class<?>[] params = c.getParameterTypes();
            if (params.length == 1 && params[0].isAssignableFrom(Context.class)) {
                return c.newInstance(ctx);
            }
        }
        throw new IllegalStateException("No matching VisionPrefs.get(Context) or VisionPrefs(Context) found");
    }

    private static Object instantiatePairingManager(Object visionPrefs) throws Exception {
        Class<?> pmCls = Class.forName("com.vision.kiosk.media.MediaPairingManager");
        Class<?> fn0Cls = Class.forName("kotlin.jvm.functions.Function0");
        Object clockFn = Proxy.newProxyInstance(
            fn0Cls.getClassLoader(),
            new Class<?>[]{fn0Cls},
            (p, m, a) -> System.currentTimeMillis()
        );

        // Prefer (VisionPrefs) or (VisionPrefs, Function0)
        for (Constructor<?> c : pmCls.getConstructors()) {
            Class<?>[] pt = c.getParameterTypes();
            if (pt.length == 1 && pt[0].isInstance(visionPrefs)) {
                return c.newInstance(visionPrefs);
            }
        }
        for (Constructor<?> c : pmCls.getConstructors()) {
            Class<?>[] pt = c.getParameterTypes();
            if (pt.length == 2 && pt[0].isInstance(visionPrefs) && pt[1].isAssignableFrom(fn0Cls)) {
                return c.newInstance(visionPrefs, clockFn);
            }
        }
        // Fallback: synthetic default constructor if generated by Kotlin
        for (Constructor<?> c : pmCls.getDeclaredConstructors()) {
            Class<?>[] pt = c.getParameterTypes();
            if (pt.length >= 1 && pt[0].isInstance(visionPrefs)) {
                c.setAccessible(true);
                Object[] args = new Object[pt.length];
                args[0] = visionPrefs;
                for (int i = 1; i < pt.length; i++) {
                    if (pt[i] == int.class) args[i] = 0x7FFFFFFE;
                    else if (pt[i] == boolean.class) args[i] = false;
                    else if (pt[i] == long.class) args[i] = 0L;
                    else if (pt[i].isAssignableFrom(fn0Cls)) args[i] = clockFn;
                    else args[i] = null;
                }
                return c.newInstance(args);
            }
        }
        throw new IllegalStateException("Could not instantiate MediaPairingManager");
    }

    private static Object instantiateSessionSelector() throws Exception {
        Class<?> ssCls = Class.forName("com.vision.kiosk.media.MediaSessionSelector");
        try {
            Field f = ssCls.getField("INSTANCE");
            return f.get(null);
        } catch (NoSuchFieldException ignored) {}
        for (Constructor<?> c : ssCls.getConstructors()) {
            if (c.getParameterCount() == 0) {
                return c.newInstance();
            }
        }
        Class<?> fn0Cls = Class.forName("kotlin.jvm.functions.Function0");
        Object clockFn = Proxy.newProxyInstance(
            fn0Cls.getClassLoader(),
            new Class<?>[]{fn0Cls},
            (p, m, a) -> System.currentTimeMillis()
        );
        for (Constructor<?> c : ssCls.getConstructors()) {
            Class<?>[] pt = c.getParameterTypes();
            if (pt.length == 1 && pt[0].isAssignableFrom(fn0Cls)) {
                return c.newInstance(clockFn);
            }
        }
        throw new IllegalStateException("Could not instantiate MediaSessionSelector");
    }

    private static Object tryIoDispatcher() {
        try {
            Class<?> dispatchersCls = Class.forName("kotlinx.coroutines.Dispatchers");
            Method getIO = dispatchersCls.getMethod("getIO");
            return getIO.invoke(null);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object tryCoroutineScope() {
        try {
            Object ioDispatcher = tryIoDispatcher();
            if (ioDispatcher == null) return null;
            Class<?> csKt = Class.forName("kotlinx.coroutines.CoroutineScopeKt");
            Class<?> ccCls = Class.forName("kotlin.coroutines.CoroutineContext");
            Method mkScope = csKt.getMethod("CoroutineScope", ccCls);
            return mkScope.invoke(null, ioDispatcher);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object instantiateReceiverServer(
        int port,
        Object pairingManager,
        Object sessionSelector,
        Object prefs,
        Context ctx,
        Object stateCallback,
        long pingIntervalMs,
        long inactivityMs
    ) throws Exception {
        Class<?> srvCls = Class.forName("com.vision.kiosk.media.MediaReceiverServer");
        Class<?> fn1Cls = Class.forName("kotlin.jvm.functions.Function1");
        Class<?> fn0Cls = Class.forName("kotlin.jvm.functions.Function0");

        // Priority 1: Kotlin $default constructor (preserves Kotlin defaults like 15_000L, 30_000L, 131_072, clockMs, onError)
        for (Constructor<?> c : srvCls.getDeclaredConstructors()) {
            Class<?>[] pt = c.getParameterTypes();
            if (pt.length >= 2 && pt[pt.length - 1].getName().contains("DefaultConstructorMarker")) {
                c.setAccessible(true);
                int totalLongs = 0;
                for (int i = 0; i < pt.length - 2; i++) {
                    if (pt[i] == long.class || pt[i] == Long.class) {
                        totalLongs++;
                    }
                }
                Object[] cArgs = new Object[pt.length];
                int mask = 0;
                boolean boundPort = false;
                boolean boundPairing = false;
                boolean boundSelector = false;
                boolean boundPrefs = false;
                boolean boundCtx = false;
                boolean boundStateCb = false;
                int longSeen = 0;

                for (int i = 0; i < pt.length - 2; i++) {
                    Class<?> p = pt[i];
                    if (!boundPort && (p == int.class || p == Integer.class)) {
                        cArgs[i] = port;
                        boundPort = true;
                    } else if (!boundPairing && p.isInstance(pairingManager)) {
                        cArgs[i] = pairingManager;
                        boundPairing = true;
                    } else if (!boundSelector && p.isInstance(sessionSelector)) {
                        cArgs[i] = sessionSelector;
                        boundSelector = true;
                    } else if (!boundPrefs && p.isInstance(prefs)) {
                        cArgs[i] = prefs;
                        boundPrefs = true;
                    } else if (!boundCtx && p.isInstance(ctx)) {
                        cArgs[i] = ctx;
                        boundCtx = true;
                    } else if (!boundStateCb && fn1Cls.isAssignableFrom(p)) {
                        cArgs[i] = stateCallback;
                        boundStateCb = true;
                    } else if (p == long.class || p == Long.class) {
                        longSeen++;
                        if (pingIntervalMs > 0L && totalLongs >= 2 && longSeen == 1) {
                            cArgs[i] = pingIntervalMs;
                        } else if (inactivityMs > 0L && (totalLongs == 1 || longSeen == 2)) {
                            cArgs[i] = inactivityMs;
                        } else {
                            mask |= (1 << i);
                            cArgs[i] = 0L;
                        }
                    } else {
                        mask |= (1 << i);
                        if (p == int.class) cArgs[i] = 0;
                        else if (p == boolean.class) cArgs[i] = false;
                        else if (p == float.class) cArgs[i] = 0f;
                        else if (p == double.class) cArgs[i] = 0.0;
                        else cArgs[i] = null;
                    }
                }
                cArgs[pt.length - 2] = mask;
                cArgs[pt.length - 1] = null;
                return c.newInstance(cArgs);
            }
        }

        // Priority 2: Non-default public constructor fallback with non-aliasing role guards
        Object ioDispatcher = tryIoDispatcher();
        Object scope = tryCoroutineScope();
        Object clockFn = Proxy.newProxyInstance(
            fn0Cls.getClassLoader(),
            new Class<?>[]{fn0Cls},
            (p, m, a) -> System.currentTimeMillis()
        );
        Object unitVal = kotlinUnit();
        Object noopOnError = Proxy.newProxyInstance(
            fn1Cls.getClassLoader(),
            new Class<?>[]{fn1Cls},
            (p, m, a) -> unitVal
        );

        for (Constructor<?> c : srvCls.getConstructors()) {
            Class<?>[] pt = c.getParameterTypes();
            Object[] cArgs = new Object[pt.length];
            boolean ok = true;
            boolean boundPort = false;
            boolean boundPairing = false;
            boolean boundSelector = false;
            boolean boundPrefs = false;
            boolean boundCtx = false;
            boolean boundStateCb = false;
            boolean boundClock = false;
            int intSeen = 0;
            int longSeen = 0;
            int fn1Seen = 0;

            for (int i = 0; i < pt.length; i++) {
                Class<?> p = pt[i];
                if (p == int.class || p == Integer.class) {
                    intSeen++;
                    if (!boundPort && intSeen == 1) {
                        cArgs[i] = port;
                        boundPort = true;
                    } else {
                        cArgs[i] = 131_072; // maxLineBytes
                    }
                } else if (p == long.class || p == Long.class) {
                    longSeen++;
                    if (longSeen == 1) {
                        cArgs[i] = pingIntervalMs > 0L ? pingIntervalMs : 15_000L;
                    } else {
                        cArgs[i] = inactivityMs > 0L ? inactivityMs : 30_000L;
                    }
                } else if (!boundPairing && p.isInstance(pairingManager)) {
                    cArgs[i] = pairingManager;
                    boundPairing = true;
                } else if (!boundSelector && p.isInstance(sessionSelector)) {
                    cArgs[i] = sessionSelector;
                    boundSelector = true;
                } else if (!boundPrefs && p.isInstance(prefs)) {
                    cArgs[i] = prefs;
                    boundPrefs = true;
                } else if (!boundCtx && p.isInstance(ctx)) {
                    cArgs[i] = ctx;
                    boundCtx = true;
                } else if (fn1Cls.isAssignableFrom(p)) {
                    fn1Seen++;
                    if (!boundStateCb && fn1Seen == 1) {
                        cArgs[i] = stateCallback;
                        boundStateCb = true;
                    } else {
                        cArgs[i] = noopOnError;
                    }
                } else if (!boundClock && fn0Cls.isAssignableFrom(p)) {
                    cArgs[i] = clockFn;
                    boundClock = true;
                } else if (ioDispatcher != null && p.isInstance(ioDispatcher)) {
                    cArgs[i] = ioDispatcher;
                } else if (scope != null && p.isInstance(scope)) {
                    cArgs[i] = scope;
                } else {
                    ok = false;
                    break;
                }
            }
            if (ok) {
                return c.newInstance(cArgs);
            }
        }

        throw new IllegalStateException("Could not match MediaReceiverServer constructor");
    }

    private static Object invokeNoArg(Object target, String... names) throws Exception {
        for (String name : names) {
            for (Method m : target.getClass().getMethods()) {
                if (m.getName().equals(name) && m.getParameterCount() == 0) {
                    return m.invoke(target);
                }
            }
        }
        throw new NoSuchMethodException("None of methods found on " + target.getClass() + ": " + String.join(",", names));
    }

    private static JSONObject snapshotToJson(Object snapshot) {
        JSONObject out = new JSONObject();
        if (snapshot == null) return out;
        try {
            Object count = null;
            for (String getter : new String[]{"getConnectedCount", "connectedCount"}) {
                try {
                    count = snapshot.getClass().getMethod(getter).invoke(snapshot);
                    break;
                } catch (NoSuchMethodException ignored) {}
            }
            if (count != null) out.put("connected_count", count);

            Object active = null;
            for (String getter : new String[]{"getActiveState", "activeState", "getActive", "active"}) {
                try {
                    active = snapshot.getClass().getMethod(getter).invoke(snapshot);
                    break;
                } catch (NoSuchMethodException ignored) {}
            }
            if (active != null) {
                JSONObject st = new JSONObject();
                String[] fields = {"status", "mediaKind", "aspect", "app", "title", "artist", "artHash", "artBase64", "deviceId", "deviceName"};
                for (String f : fields) {
                    String cap = Character.toUpperCase(f.charAt(0)) + f.substring(1);
                    try {
                        Object val = active.getClass().getMethod("get" + cap).invoke(active);
                        st.put(f, val == null ? JSONObject.NULL : String.valueOf(val));
                    } catch (NoSuchMethodException ignored) {}
                }
                out.put("active_state", st);
            } else {
                out.put("active_state", JSONObject.NULL);
            }
        } catch (Throwable t) {
            try {
                out.put("error", t.toString());
            } catch (Throwable ignored) {}
        }
        return out;
    }

    private static void runTcpServer(int requestedPort, long pingIntervalMs, long inactivityMs) throws Exception {
        int port = requestedPort > 0 ? requestedPort : findFreePort();
        Map<String, Map<String, Object>> store = new ConcurrentHashMap<>();
        Context ctx = createInMemoryContext(store);
        Object prefs = instantiateVisionPrefs(ctx);
        try {
            prefs.getClass().getMethod("setMediaPort", int.class).invoke(prefs, port);
        } catch (NoSuchMethodException ignored) {}

        Object pairingManager = instantiatePairingManager(prefs);
        Object sessionSelector = instantiateSessionSelector();

        Class<?> fn1Cls = Class.forName("kotlin.jvm.functions.Function1");
        Object unitVal = kotlinUnit();

        Object stateCallback = Proxy.newProxyInstance(
            fn1Cls.getClassLoader(),
            new Class<?>[]{fn1Cls},
            (proxy, method, args) -> {
                if ("invoke".equals(method.getName()) && args != null && args.length == 1) {
                    JSONObject snap = snapshotToJson(args[0]);
                    synchronized (System.out) {
                        System.out.println("SNAPSHOT " + snap.toString());
                        System.out.flush();
                    }
                }
                return unitVal;
            }
        );

        Object server = instantiateReceiverServer(
            port, pairingManager, sessionSelector, prefs, ctx, stateCallback, pingIntervalMs, inactivityMs
        );

        String pin = String.valueOf(invokeNoArg(pairingManager, "generatePin", "getOrCreateActivePin"));
        invokeNoArg(server, "start");

        // Wait briefly for asynchronous ServerSocket binding in runAcceptLoop before emitting READY
        long bindDeadline = System.currentTimeMillis() + 5000L;
        while (System.currentTimeMillis() < bindDeadline) {
            int bound = -1;
            for (String getter : new String[]{"getBoundPort", "getLocalPort", "getPort", "boundPort", "localPort"}) {
                try {
                    Object pVal = server.getClass().getMethod(getter).invoke(server);
                    if (pVal instanceof Integer && ((Integer) pVal) > 0) {
                        bound = (Integer) pVal;
                        break;
                    }
                } catch (NoSuchMethodException ignored) {}
            }
            if (bound > 0) {
                port = bound;
                break;
            }
            Thread.sleep(10L);
        }

        JSONObject ready = new JSONObject();
        ready.put("port", port);
        ready.put("pin", pin);
        synchronized (System.out) {
            System.out.println("READY " + ready.toString());
            System.out.flush();
        }

        Class<?> cmdCls = Class.forName("com.vision.kiosk.model.MediaCommand");
        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in));
        String line;
        while ((line = reader.readLine()) != null) {
            line = line.trim();
            if (line.isEmpty()) continue;
            if ("QUIT".equals(line)) {
                break;
            } else if ("NEW_PIN".equals(line)) {
                String newPin = String.valueOf(invokeNoArg(pairingManager, "generatePin"));
                synchronized (System.out) {
                    System.out.println("PIN " + newPin);
                    System.out.flush();
                }
            } else if ("CLEAR_PAIRED".equals(line)) {
                invokeNoArg(pairingManager, "clearPairedDevices");
                synchronized (System.out) {
                    System.out.println("CLEARED ok");
                    System.out.flush();
                }
            } else if ("PAIRED_COUNT".equals(line)) {
                List<?> list = (List<?>) invokeNoArg(pairingManager, "pairedDevices", "getPairedDevices");
                synchronized (System.out) {
                    System.out.println("PAIRED_COUNT " + (list == null ? 0 : list.size()));
                    System.out.flush();
                }
            } else if (line.startsWith("CMD ")) {
                String action = line.substring(4).trim().toLowerCase();
                Object enumConst = null;
                for (Object c : cmdCls.getEnumConstants()) {
                    String cname = ((Enum<?>) c).name().toLowerCase();
                    if (cname.equals(action)) {
                        enumConst = c;
                        break;
                    }
                    try {
                        String caction = String.valueOf(cmdCls.getMethod("getAction").invoke(c)).toLowerCase();
                        if (caction.equals(action)) {
                            enumConst = c;
                            break;
                        }
                    } catch (NoSuchMethodException ignored) {}
                }
                if (enumConst == null) {
                    synchronized (System.out) {
                        System.out.println("CMD_RESULT false");
                        System.out.flush();
                    }
                } else {
                    Method sendM = server.getClass().getMethod("sendCommandToActive", cmdCls);
                    Object ok = sendM.invoke(server, enumConst);
                    synchronized (System.out) {
                        System.out.println("CMD_RESULT " + ok);
                        System.out.flush();
                    }
                }
            }
        }

        invokeNoArg(server, "stop");
    }
}
