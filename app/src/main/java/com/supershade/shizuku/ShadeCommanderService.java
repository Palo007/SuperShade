package com.supershade.shizuku;

import android.content.Context;
import androidx.annotation.Keep;
import java.io.BufferedReader;
import java.io.InputStreamReader;

@Keep
public class ShadeCommanderService extends IShadeCommander.Stub {

    /** Runs as the shell user, so MediaRouter2 here has MEDIA_CONTENT_CONTROL. */
    private Context context;

    @Keep
    public ShadeCommanderService() {
    }

    @Keep
    public ShadeCommanderService(Context context) {
        // MediaRouter2's proxy mode calls getApplicationContext(), which is null for the
        // context a Shizuku user service gets.
        this.context = new android.content.ContextWrapper(context) {
            @Override
            public Context getApplicationContext() {
                return this;
            }
        };
    }

    // --- Media output (the system shade's output switcher, done with MediaRouter2) ---

    private Object routerFor(String pkg) throws Exception {
        if (context == null) return null;
        return Class.forName("android.media.MediaRouter2")
            .getMethod("getInstance", Context.class, String.class)
            .invoke(null, context, pkg);
    }

    private static Object systemController(Object router) throws Exception {
        return router.getClass().getMethod("getSystemController").invoke(router);
    }

    @SuppressWarnings("unchecked")
    private static java.util.List<Object> routes(Object controller, String getter) throws Exception {
        return (java.util.List<Object>) controller.getClass().getMethod(getter).invoke(controller);
    }

    @Override
    public String listAudioOutputs(String pkg) {
        try {
            Object router = routerFor(pkg);
            if (router == null) return "[]";
            Object controller = systemController(router);
            org.json.JSONArray out = new org.json.JSONArray();
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (String getter : new String[] {"getSelectedRoutes", "getTransferableRoutes"}) {
                boolean selected = getter.equals("getSelectedRoutes");
                for (Object route : routes(controller, getter)) {
                    android.media.MediaRoute2Info info = (android.media.MediaRoute2Info) route;
                    if (!seen.add(info.getId())) continue;
                    org.json.JSONObject o = new org.json.JSONObject();
                    o.put("id", info.getId());
                    o.put("name", String.valueOf(info.getName()));
                    o.put("type", info.getType());
                    o.put("selected", selected);
                    out.put(o);
                }
            }
            return out.toString();
        } catch (Throwable t) {
            android.util.Log.w("ShadeCommander", "listAudioOutputs failed", t);
            return "[]";
        }
    }

    @Override
    public boolean selectAudioOutput(String pkg, String routeId) {
        try {
            Object router = routerFor(pkg);
            if (router == null) return false;
            for (Object route : routes(systemController(router), "getTransferableRoutes")) {
                android.media.MediaRoute2Info info = (android.media.MediaRoute2Info) route;
                if (info.getId().equals(routeId)) {
                    router.getClass().getMethod("transferTo", android.media.MediaRoute2Info.class).invoke(router, info);
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            android.util.Log.w("ShadeCommander", "selectAudioOutput failed", t);
            return false;
        }
    }

    private static final int EXEC_TIMEOUT_SECONDS = 5;
    private static final int MAX_OUTPUT_BYTES = 256 * 1024;

    /** Runs [cmd] with stderr merged into stdout; returns the (bounded) output, or null if it failed to run or timed out. */
    private static Object[] run(String[] cmd, int keep) {
        Process process = null;
        try {
            process = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            final Process p = process;
            try { p.getOutputStream().close(); } catch (Exception ignored) {}
            final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            Thread drain = new Thread(() -> {
                byte[] buf = new byte[4096];
                try (java.io.InputStream in = p.getInputStream()) {
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        int room = keep - out.size();
                        if (room > 0) out.write(buf, 0, Math.min(room, n));
                    }
                } catch (Exception ignored) {
                }
            }, "ShadeCommanderDrain");
            drain.setDaemon(true);
            drain.start();
            boolean done = p.waitFor(EXEC_TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS);
            if (!done) {
                p.destroyForcibly();
                drain.join(1000);
                return null;
            }
            drain.join(1000);
            synchronized (out) {
                return new Object[] {p.exitValue(), out.toString("UTF-8")};
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            return null;
        } finally {
            if (process != null) {
                try { process.getInputStream().close(); } catch (Exception ignored) {}
                try { process.getErrorStream().close(); } catch (Exception ignored) {}
                try { process.getOutputStream().close(); } catch (Exception ignored) {}
                process.destroyForcibly();
            }
        }
    }

    @Override
    public boolean exec(String[] cmd) {
        Object[] r = run(cmd, 0);
        return r != null && (Integer) r[0] == 0;
    }

    @Override
    public String execForOutput(String[] cmd) {
        Object[] r = run(cmd, MAX_OUTPUT_BYTES);
        return r == null ? "" : ((String) r[1]).trim();
    }

    // --- Home screen swipe (see HomeSwipeWatch) ---

    @Override
    public boolean setStatusBarDisabled(int what1, int what2) {
        return HomeSwipeWatch.setDisabled(what1, what2);
    }

    @Override
    public String startHomeSwipe(IHomeSwipeListener listener) {
        return HomeSwipeWatch.start(listener);
    }

    @Override
    public void stopHomeSwipe() {
        HomeSwipeWatch.stop();
    }

    @Override
    public boolean startKeyWatch(IKeyWatchListener listener) {
        return VolumeKeyWatch.start(listener);
    }

    @Override
    public void stopKeyWatch() {
        VolumeKeyWatch.stop();
    }

    @Override
    public void destroy() {
        // Stop the watches first: System.exit leaves child processes (the logcat reader) running.
        try { HomeSwipeWatch.stop(); } catch (Throwable ignored) {}
        try { VolumeKeyWatch.stop(); } catch (Throwable ignored) {}
        System.exit(0);
    }
}
