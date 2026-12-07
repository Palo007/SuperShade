package com.supershade.shizuku;

/** Calls from the Shizuku helper while the home screen swipe watch runs. */
oneway interface IHomeSwipeListener {
    /**
     * The touchscreen changed. action: 0 first finger down, 1 last finger up, 2 move.
     * x and y are the fingers' centre in raw touchscreen units; timeUs is the event time.
     */
    void onTouch(int action, int x, int y, int pointers, long timeUs);

    /**
     * The launcher handed a swipe over to SystemUI (HyperOS logs this); controlCenter is true when
     * SystemUI gives it to Control Center (a swipe leaning left), false for the notification shade.
     */
    void onLauncherHandoff(boolean controlCenter);

    /** The watch stopped by itself (log or touchscreen read failed); the helper lifted its block. */
    void onWatchEnded();
}
