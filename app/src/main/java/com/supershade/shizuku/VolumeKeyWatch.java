package com.supershade.shizuku;

import android.os.IBinder;
import android.os.RemoteException;
import android.util.Log;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Runs inside the Shizuku helper (shell user, member of the "input" group). Reads the volume keys
 * raw from /dev/input, so they are seen even with the screen off. Read only: the device is never
 * grabbed, so the system still receives every key.
 */
final class VolumeKeyWatch {
    private static final String TAG = "VolumeKeyWatch";

    private static final int EV_KEY = 1;
    private static final int KEY_VOLUMEDOWN = 114;
    private static final int KEY_VOLUMEUP = 115;

    private final IKeyWatchListener listener;
    private volatile boolean running = true;
    private final List<InputStream> streams = new ArrayList<>();
    private final AtomicInteger readers = new AtomicInteger();
    private IBinder.DeathRecipient death;

    private VolumeKeyWatch(IKeyWatchListener listener) {
        this.listener = listener;
    }

    // --- The one running watch ---

    private static VolumeKeyWatch current;

    /** Returns false when no device with volume keys could be opened. */
    static synchronized boolean start(IKeyWatchListener listener) {
        stop();
        VolumeKeyWatch watch = new VolumeKeyWatch(listener);
        List<String> paths = findKeyDevices();
        List<FileInputStream> opened = new ArrayList<>();
        for (String path : paths) {
            try {
                opened.add(new FileInputStream(path));
            } catch (Exception e) {
                Log.w(TAG, "Cannot open " + path, e);
            }
        }
        if (opened.isEmpty()) return false;
        try {
            watch.death = () -> {
                synchronized (VolumeKeyWatch.class) {
                    if (current == watch) stop();
                }
            };
            listener.asBinder().linkToDeath(watch.death, 0);
        } catch (RemoteException e) {
            watch.death = null;
            for (FileInputStream in : opened) try { in.close(); } catch (Exception ignored) {}
            return false;
        }
        current = watch;
        watch.readers.set(opened.size());
        synchronized (watch.streams) {
            watch.streams.addAll(opened);
        }
        for (int i = 0; i < opened.size(); i++) {
            FileInputStream in = opened.get(i);
            Thread t = new Thread(() -> watch.read(in), "VolumeKeyWatch-" + i);
            t.setDaemon(true);
            t.start();
        }
        return true;
    }

    static synchronized void stop() {
        VolumeKeyWatch w = current;
        current = null;
        if (w != null) w.close();
    }

    private void close() {
        running = false;
        IBinder.DeathRecipient d = death;
        death = null;
        if (d != null) try { listener.asBinder().unlinkToDeath(d, 0); } catch (Exception ignored) {}
        synchronized (streams) {
            for (InputStream in : streams) try { in.close(); } catch (Exception ignored) {}
            streams.clear();
        }
    }

    // --- Device discovery ---

    /** Paths of every input device whose key list has KEY_VOLUMEUP or KEY_VOLUMEDOWN, from `getevent -pl`. */
    private static List<String> findKeyDevices() {
        List<String> found = new ArrayList<>();
        Process p = null;
        BufferedReader r = null;
        try {
            p = new ProcessBuilder("getevent", "-pl").redirectErrorStream(true).start();
            r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String line;
            String path = null;
            boolean hasVolume = false;
            while ((line = r.readLine()) != null) {
                if (line.startsWith("add device")) {
                    if (path != null && hasVolume) found.add(path);
                    int slash = line.indexOf('/');
                    path = slash >= 0 ? line.substring(slash).trim() : null;
                    hasVolume = false;
                } else if (line.contains("KEY_VOLUMEUP") || line.contains("KEY_VOLUMEDOWN")) {
                    hasVolume = true;
                }
            }
            if (path != null && hasVolume) found.add(path);
            if (!p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) p.destroyForcibly();
        } catch (Exception e) {
            Log.w(TAG, "getevent -pl failed", e);
        } finally {
            if (r != null) try { r.close(); } catch (Exception ignored) {}
            if (p != null) p.destroyForcibly();
        }
        if (found.isEmpty()) Log.w(TAG, "No volume key device found");
        return found;
    }

    // --- Reading ---

    private void read(InputStream in) {
        // struct input_event: timeval (two longs), u16 type, u16 code, s32 value.
        final boolean is64 = android.os.Process.is64Bit();
        final int size = is64 ? 24 : 16;
        byte[] buf = new byte[size * 16];
        try {
            while (running) {
                int n = in.read(buf);
                if (n <= 0) break;
                for (int off = 0; off + size <= n; off += size) {
                    int p = off + (is64 ? 16 : 8);
                    int type = (buf[p] & 0xff) | ((buf[p + 1] & 0xff) << 8);
                    if (type != EV_KEY) continue;
                    int code = (buf[p + 2] & 0xff) | ((buf[p + 3] & 0xff) << 8);
                    if (code != KEY_VOLUMEUP && code != KEY_VOLUMEDOWN) continue;
                    int value = readInt(buf, p + 4);
                    if (value != 0 && value != 1) continue; // 2 is autorepeat
                    long sec = is64 ? readLong(buf, off) : readInt(buf, off);
                    long usec = is64 ? readLong(buf, off + 8) : readInt(buf, off + 4);
                    send(code, value == 1, sec * 1_000_000L + usec);
                }
            }
        } catch (Exception e) {
            if (running) Log.w(TAG, "Key read ended", e);
        } finally {
            try { in.close(); } catch (Exception ignored) {}
        }
        if (readers.decrementAndGet() == 0) ended();
    }

    /** Every reader stopped while the watch should run: tell the app. */
    private void ended() {
        if (!running) return;
        synchronized (VolumeKeyWatch.class) {
            if (current == this) current = null;
        }
        try { listener.onWatchEnded(); } catch (RemoteException ignored) {}
        close();
    }

    private void send(int code, boolean down, long timeUs) {
        try {
            listener.onKey(code, down, timeUs);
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
}
