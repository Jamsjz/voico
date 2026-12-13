package com.voico.app;

/** Implemented in the app process; called from the Shizuku UserService process. */
oneway interface IKeyEventCallback {
    /** A quick click (<= maxDurationMs) on key 025d / KEY_ASSISTANT was detected. */
    void onQuickClick();

    /** The getevent listener failed (e.g. no read permission on the device node). */
    void onError(String message);
}
