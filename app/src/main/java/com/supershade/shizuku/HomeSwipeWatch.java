package com.supershade.shizuku;

import android.os.IBinder;
import android.os.RemoteException;
import android.util.Log;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;

/**
 * Runs inside the Shizuku helper (shell user), which may read the touchscreen and the system log.
 *
 * - The touchscreen is read raw from /dev/input (shell is in the "input" group). Reading it doesn't
 *   take touches away from apps. Each frame is passed on as the fingers' centre.
 * - The system log is followed for SystemUI's line "interceptOverviewProxyTouch": HyperOS's launcher
 *   hands a swipe down on the home screen over to the shade, and SystemUI logs it once per swipe.
 *
 * With the system shade blocked, that lets SuperShade open on the home screen's swipe down and follow
 * the finger, without the system shade ever drawing.
 */
final class HomeSwipeWatch {
    private static final String TAG = "HomeSwipeWatch";

    private static final int EV_SYN = 0;
    private static final int EV_ABS = 3;
    private static final int SYN_REPORT = 0;
    private static final int SYN_DROPPED = 3;
    private static final int ABS_MT_SLOT = 0x2f;
    private static final int ABS_MT_POSITION_X = 0x35;
    private static final int ABS_MT_POSITION_Y = 0x36;
    private static final int ABS_MT_TRACKING_ID = 0x39;
    private static final int SLOTS = 16;

    private final IHomeSwipeListener listener;
    private volatile boolean running = true;
    private volatile InputStream touchStream;
    private volatile Process logcat;
    private IBinder.DeathRecipient death;

    private HomeSwipeWatch(IHomeSwipeListener listener) {
        this.listener = listener;
    }

    // --- The one running watch ---

    private static HomeSwipeWatch current;

    /** Returns "maxX maxY", or "" when no touchscreen could be found. */
    static synchronized String start(IHomeSwipeListener listener) {
        stop();
        String[] device = findTouchscreen();
        HomeSwipeWatch watch = new HomeSwipeWatch(listener);
        current = watch;
        try {
            watch.death = () -> {
                // SuperShade is gone: lift its block too, or the system shade would stay off.
                setDisabled(0, 0);
                synchronized (HomeSwipeWatch.class) {
                    if (current == watch) stop();
                }
            };
            listener.asBinder().linkToDeath(watch.death, 0);
        } catch (RemoteException e) {
            current = null;
            return "";
        }
        watch.startLogcat();
        if (device == null) return "";
        watch.startTouch(device[0]);
        return device[1] + " " + device[2];
    }

    static synchronized void stop() {
        HomeSwipeWatch w = current;
        current = null;
        if (w != null) w.close();
    }

    private void close() {
        running = false;
        IBinder.DeathRecipient d = death;
        death = null;
        if (d != null) try { listener.asBinder().unlinkToDeath(d, 0); } catch (Exception ignored) {}
        Process p = logcat;
        if (p != null) p.destroyForcibly();
        InputStream in = touchStream;
        if (in != null) try { in.close(); } catch (Exception ignored) {}
    }

    // --- Touchscreen ---

    /** {path, maxX, maxY} of the first direct-touch multitouch device, from `getevent -pl`. */
    private static String[] findTouchscreen() {
        Process p = null;
        BufferedReader r = null;
        try {
            p = new ProcessBuilder("getevent", "-pl").redirectErrorStream(true).start();
            r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String line;
            String path = null, maxX = null, maxY = null;
            boolean direct = false;
            String[] found = null;
            while ((line = r.readLine()) != null) {
                if (line.startsWith("add device")) {
                    if (found == null && path != null && direct && maxX != null && maxY != null) {
                        found = new String[] {path, maxX, maxY};
                    }
                    path = line.substring(line.indexOf('/')).trim();
                    maxX = null;
                    maxY = null;
                    direct = false;
                } else if (line.contains("ABS_MT_POSITION_X")) {
                    maxX = field(line, "max");
                } else if (line.contains("ABS_MT_POSITION_Y")) {
                    maxY = field(line, "max");
                } else if (line.contains("INPUT_PROP_DIRECT")) {
                    direct = true;
                }
            }
            if (found == null && path != null && direct && maxX != null && maxY != null) {
                found = new String[] {path, maxX, maxY};
            }
            if (!p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) p.destroyForcibly();
            if (found == null) Log.w(TAG, "No touchscreen found");
            return found;
        } catch (Exception e) {
            Log.w(TAG, "getevent -pl failed", e);
            return null;
        } finally {
            if (r != null) try { r.close(); } catch (Exception ignored) {}
            if (p != null) p.destroyForcibly();
        }
    }

    /** The number after "name " in a getevent line ("... min 0, max 126799, fuzz 0 ..."). */
    private static String field(String line, String name) {
        int i = line.indexOf(name + " ");
        if (i < 0) return null;
        int start = i + name.length() + 1;
        int end = start;
        while (end < line.length() && Character.isDigit(line.charAt(end))) end++;
        return end > start ? line.substring(start, end) : null;
    }

    private void startTouch(String path) {
        Thread t = new Thread(() -> readTouch(path), "HomeSwipeTouch");
        t.setDaemon(true);
        t.start();
    }

    private void readTouch(String path) {
        // struct input_event: timeval (two longs), u16 type, u16 code, s32 value.
        final boolean is64 = android.os.Process.is64Bit();
        final int size = is64 ? 24 : 16;
        final int[] trackingId = new int[SLOTS];
        final int[] xs = new int[SLOTS];
        final int[] ys = new int[SLOTS];
        java.util.Arrays.fill(trackingId, -1);
        int slot = 0;
        int lastCount = 0;
        int lastX = 0, lastY = 0;
        boolean dropping = false;
        byte[] buf = new byte[size * 64];
        try (FileInputStream in = new FileInputStream(path)) {
            touchStream = in;
            while (running) {
                int n = in.read(buf);
                if (n <= 0) break;
                for (int off = 0; off + size <= n; off += size) {
                    long sec = is64 ? readLong(buf, off) : readInt(buf, off);
                    long usec = is64 ? readLong(buf, off + 8) : readInt(buf, off + 4);
                    int p = off + (is64 ? 16 : 8);
                    int type = (buf[p] & 0xff) | ((buf[p + 1] & 0xff) << 8);
                    int code = (buf[p + 2] & 0xff) | ((buf[p + 3] & 0xff) << 8);
                    int value = readInt(buf, p + 4);

                    if (type == EV_SYN && code == SYN_DROPPED) {
                        dropping = true;
                        continue;
                    }
                    if (type == EV_ABS) {
                        if (dropping) continue;
                        if (code == ABS_MT_SLOT) {
                            slot = value;
                        } else if (slot >= 0 && slot < SLOTS) {
                            if (code == ABS_MT_TRACKING_ID) trackingId[slot] = value;
                            else if (code == ABS_MT_POSITION_X) xs[slot] = value;
                            else if (code == ABS_MT_POSITION_Y) ys[slot] = value;
                        }
                    } else if (type == EV_SYN && code == SYN_REPORT) {
                        if (dropping) {
                            // Events were lost: the slots can't be trusted, so end the gesture.
                            dropping = false;
                            java.util.Arrays.fill(trackingId, -1);
                        }
                        int count = 0;
                        long sx = 0, sy = 0;
                        for (int i = 0; i < SLOTS; i++) {
                            if (trackingId[i] == -1) continue;
                            count++;
                            sx += xs[i];
                            sy += ys[i];
                        }
                        long timeUs = sec * 1_000_000L + usec;
                        if (count == 0) {
                            if (lastCount > 0) send(1, lastX, lastY, 0, timeUs);
                        } else {
                            int cx = (int) (sx / count);
                            int cy = (int) (sy / count);
                            if (lastCount == 0) send(0, cx, cy, count, timeUs);
                            else if (cx != lastX || cy != lastY || count != lastCount) send(2, cx, cy, count, timeUs);
                            lastX = cx;
                            lastY = cy;
                        }
                        lastCount = count;
                    }
                }
            }
        } catch (Exception e) {
            if (running) Log.w(TAG, "Touchscreen read ended", e);
        }
        ended();
    }

    /** A thread stopped while the watch should run: lift the block and tell the app. */
    private void ended() {
        if (!running) return;
        synchronized (HomeSwipeWatch.class) {
            if (current == this) current = null;
        }
        setDisabled(0, 0);
        try { listener.onWatchEnded(); } catch (RemoteException ignored) {}
        close();
    }

    private void send(int action, int x, int y, int pointers, long timeUs) {
        try {
            listener.onTouch(action, x, y, pointers, timeUs);
        } catch (RemoteException e) {
            close();
        }
    }

    private static int readInt(byte[] b, int o) {
        return (b[o] & 0xff) | ((b[o + 1] & 0xff) << 8) | ((b[o + 2] & 0xff) << 16) | ((b[o + 3] & 0xff) << 24);
    }

    private static long readLong(byte[] b, int o) {
        return (readInt(b, o) & 0xffffffffL) | ((long) readInt(b, o + 4) << 32);
    }

    // --- Launcher handoff, from the system log ---

    private void startLogcat() {
        Thread t = new Thread(this::followLog, "HomeSwipeLog");
        t.setDaemon(true);
        t.start();
    }

    private void followLog() {
        // Lines logged before this point are old swipes: skip them.
        double since = System.currentTimeMillis() / 1000.0;
        BufferedReader r = null;
        Process lp = null;
        try {
            Process p = new ProcessBuilder(
                "logcat", "-b", "main", "-v", "epoch", "-T", "1", "-s", "MiuiShadeTouchHandler:D"
            ).redirectErrorStream(true).start();
            logcat = p;
            lp = p;
            if (!running) {
                p.destroyForcibly();
                return;
            }
            r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String line;
            while (running && (line = r.readLine()) != null) {
                if (!line.contains("interceptOverviewProxyTouch")) continue;
                String first = line.trim().split("\\s+", 2)[0];
                try {
                    if (Double.parseDouble(first) < since) continue;
                } catch (NumberFormatException ignored) {
                }
                try {
                    listener.onLauncherHandoff(line.contains("dispatchedToCtrl true"));
                } catch (RemoteException e) {
                    close();
                    return;
                }
            }
        } catch (Exception e) {
            if (running) Log.w(TAG, "logcat follow ended", e);
        } finally {
            if (r != null) try { r.close(); } catch (Exception ignored) {}
            if (lp != null) lp.destroyForcibly();
        }
        ended();
    }

    // --- Status bar disable flags, held by this process ---

    private static final IBinder DISABLE_TOKEN = new android.os.Binder();

    static boolean setDisabled(int what1, int what2) {
        try {
            IBinder b = (IBinder) Class.forName("android.os.ServiceManager")
                .getMethod("getService", String.class).invoke(null, "statusbar");
            Object service = Class.forName("com.android.internal.statusbar.IStatusBarService$Stub")
                .getMethod("asInterface", IBinder.class).invoke(null, b);
            service.getClass().getMethod("disable", int.class, IBinder.class, String.class)
                .invoke(service, what1, DISABLE_TOKEN, "com.supershade");
            service.getClass().getMethod("disable2", int.class, IBinder.class, String.class)
                .invoke(service, what2, DISABLE_TOKEN, "com.supershade");
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "setDisabled failed", t);
            return false;
        }
    }
}
