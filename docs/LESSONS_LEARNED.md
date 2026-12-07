# Lessons learned

Things found out the hard way on real devices. Read before building anything similar.

## Back button shortcuts on HyperOS (double-tap Back, 2026-12)

Tested on a Xiaomi phone running HyperOS with 3-button navigation, with SuperShade's
accessibility service enabled and bound.

### Accessibility services get no key events at all

- The service declares `flagRequestFilterKeyEvents` and `canRequestFilterKeyEvents="true"`.
  `dumpsys accessibility` shows `capabilities=9` (it may filter keys) and
  `Enabled features = [KeyboardInterceptor]`.
- Even so, `onKeyEvent` is never called: not for the nav bar's Back button, not for
  `adb shell input keyevent 4` (Back), `24` / `25` (Volume), nor Home.
- Turning the accessibility service off and on again doesn't change it.
- So on HyperOS, any screen-on shortcut built on `onKeyEvent` silently does nothing. That
  includes the accessibility path of "long-press volume skips tracks" (its screen-off path
  reads raw input through Shizuku and isn't affected).
- Shizuku's raw input (`/dev/input`) can't help with the nav bar's Back either: it's a
  software button, and SystemUI injects its `KEYCODE_BACK`. No input device ever produces it.

### What works: an overlay on the Back button

`plus/BackDoubleTap.kt` doesn't wait for the key. It puts an invisible
`TYPE_ACCESSIBILITY_OVERLAY` window exactly over the nav bar's Back button:

- **Finding the button:** walk `AccessibilityService.windows` and look at the `TYPE_SYSTEM`
  windows. Then call `root.findAccessibilityNodeInfosByViewId("com.android.systemui:id/back")`
  and use `getBoundsInScreen`. This needs `flagRetrieveInteractiveWindows`. Don't match the
  content description ("Back"): it is translated. Don't match the window title ("Navigation
  bar") either, for the same reason.
- **Keeping it in place:** accessibility overlays sit above the nav bar, so the overlay gets
  the touches. Re-place it on `TYPE_WINDOWS_CHANGED` (debounced), so it follows rotation and a
  hidden or reshown nav bar.
- **Taps:** a single tap waits the configured delay, then sends
  `performGlobalAction(GLOBAL_ACTION_BACK)`. A second tap within the delay opens the shade
  instead. A hold over 500 ms sends Back at once.
- **Shade open:** the overlay is removed while the shade is open, so the real Back button
  closes the shade.
- **Limits:**
  - 3-button navigation only. Gesture navigation has no button to cover.
  - The button's own ripple no longer shows; a `VIRTUAL_KEY` haptic replaces it.
  - Every single Back is delayed by the configured time. That is the price of telling one tap
    from two.

### Debugging on HyperOS

- HyperOS hides an app's `android.util.Log` output entirely. `logcat` shows only the system's
  lines for the app's pid, and `setprop log.tag.X V` doesn't help.
- The app's Toasts didn't show up either.
- What works is `Service.dump()`. The accessibility service overrides it, so read its state with:
  `adb shell dumpsys activity service com.supershade.debug/com.supershade.service.SuperShadeAccessibilityService`
  For a new feature, add its state there (as `BackDoubleTap.dump()` does) instead of logging.
- `adb shell uiautomator dump --windows` (not plain `dump`) includes the system windows, so it
  shows the nav bar's buttons with their ids and bounds.
- Two `input tap` calls in one `adb shell '…; …'` land about 105 ms apart. That is fast enough
  to test a double tap against the default 250 ms delay.

### Cost

Assuming `onKeyEvent` worked cost three build-and-install rounds: logs, then Toasts, then a
`dumpsys` probe, before it was clear no keys arrived at all. Next time, check key delivery with
the `dumpsys` probe first.
