package com.supershade.shizuku;

import com.supershade.shizuku.IHomeSwipeListener;
import com.supershade.shizuku.IKeyWatchListener;

interface IShadeCommander {
    /**
     * Shizuku calls this transaction to stop the helper (SuperShade died, unbound or updated).
     * Without it the old helper never exits and a new one piles up on every app restart.
     */
    void destroy() = 16777114;

    boolean exec(in String[] cmd) = 1;
    String execForOutput(in String[] cmd) = 2;
    /** JSON array of the media outputs for the app playing as pkg: {id, name, type, selected}. */
    String listAudioOutputs(String pkg) = 3;
    /** Moves pkg's playback to the output with this route id. */
    boolean selectAudioOutput(String pkg, String routeId) = 4;

    /**
     * Sets this helper's own status bar disable flags (StatusBarManager DISABLE_* and DISABLE2_*).
     * The system drops them by itself when the helper process dies.
     */
    boolean setStatusBarDisabled(int what1, int what2) = 5;
    /**
     * Starts reading the touchscreen and watching for the launcher's shade handoff, reporting
     * to listener. Returns "maxX maxY" of the touchscreen, or "" if it can't be read.
     */
    String startHomeSwipe(IHomeSwipeListener listener) = 6;
    void stopHomeSwipe() = 7;

    /**
     * Starts reading the volume keys raw (without taking them from the system), reporting each
     * press and release to listener. Returns false if no volume key device could be read.
     */
    boolean startKeyWatch(IKeyWatchListener listener) = 8;
    void stopKeyWatch() = 9;
}
