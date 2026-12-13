package com.voico.app;

import com.voico.app.IKeyEventCallback;

/**
 * Runs in the Shizuku UserService (shell uid) process.
 * The service has a no-arg constructor and is bound via Shizuku.bindUserService.
 */
interface IUserKeyService {
    /**
     * @param devicePath      e.g. "/dev/input/event0"
     * @param keyCode         key to watch, as printed by getevent ("025d"),
     *                        a decimal ("605"), or a symbolic name ("KEY_ASSISTANT")
     * @param triggerMode     0 = quick click (release within maxDurationMs),
     *                        1 = long press (fires while still held at longPressMs)
     * @param longPressMs     long-press threshold, 400..1200 (default 900)
     * @param maxDurationMs   quick-click threshold, 300..400 (default 350)
     * @param componentName   "<package>/<fully-qualified activity>" used as an
     *                        `am start` fallback if the AIDL callback cannot
     *                        start the activity from the background
     *                        (Android 10+ background-activity-start limits)
     * @param callback        invoked on every quick click
     */
    void start(String devicePath, String keyCode, int triggerMode, int longPressMs, int maxDurationMs, String componentName, IKeyEventCallback callback);

    /** Stop reading getevent (does not kill the UserService process). */
    void stop();

    /** Stop listening and exit the UserService process. */
    void destroy();
}
