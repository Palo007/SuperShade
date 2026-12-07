package com.supershade.shizuku;

/** Calls from the Shizuku helper while the raw volume key watch runs. */
oneway interface IKeyWatchListener {
    /**
     * A volume key changed. code is the Linux key code (115 KEY_VOLUMEUP, 114 KEY_VOLUMEDOWN);
     * down is true on press and false on release (autorepeat is not reported). timeUs is the event time.
     */
    void onKey(int code, boolean down, long timeUs);

    /** The watch stopped by itself (every device read failed or ended). */
    void onWatchEnded();
}
