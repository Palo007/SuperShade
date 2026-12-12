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

## Unlock and notification bursts (2026-12)

Symptom on a Xiaomi phone with HyperOS: after many notifications arrived and the phone was
unlocked, pop-ups jumped around at the top of the screen, and the shade's bottom edge stopped at
the notification area instead of opening fully.

### Causes

- **A pull-open sends two open requests.** The swipe strip opens the shade directly *and*
  starts `ShadeService` with `ACTION_OPEN_SHADE`. The intent arrives later. It used to reset the
  pull to `Idle`, wiping a quick flick's `Released` state before the shade read it, so the
  panel stayed where the finger left it. Or it re-opened a shade that the flick had just closed.
  The intent now carries `EXTRA_FROM_PULL`, and for a pull `onStartCommand` does nothing.
- **Two collectors feed the pop-ups.** `ShadeService` and the accessibility service both
  collect `newNotifications` and call `HeadsUpOverlay.show()`. Every notification popped up
  twice. `show()` now drops a repeat of the same key + post time.
- **Every arrival swapped the pop-up window.** Each `show()` removed one window and added
  another. In a burst, the top of the screen flickered. A card now stays at least 700 ms
  (`BURST_GAP_MS`); later arrivals wait, and only the newest is shown.
- **The listener reconnects at unlock.** `ListenerGuard` re-binds the listener on screen-on
  and unlock. The replay treated everything posted meanwhile as new, which meant one pop-up each.
  A replay now shows one pop-up (the newest). After a real reconnect it drops rows whose
  notifications are gone. That doesn't happen on the open-time `refresh()`, because it would
  remove a row the user just brought back with Undo.
- **Lock screen.** App overlays draw *under* the keyguard. A pull there opened an invisible
  shade that still counted as open and blocked pop-ups after unlock. The strip now ignores
  touches while the keyguard is locked, and screen-off closes the shade.
- **HyperOS delays broadcasts.** A `SCREEN_OFF` can arrive long after the screen came back on.
  Check `PowerManager.isInteractive` before acting on it.

### Debugging

- The accessibility service's `dump()` prints `pull=` and the last 40 shade events: open,
  pull release with distance and speed, settle open/close, and who called hide/close. Run it
  right after a glitch:
  `adb shell dumpsys activity service com.supershade.debug/com.supershade.service.SuperShadeAccessibilityService`
- `dumpsys window windows`: SuperShade's two 221 px windows at the top are the swipe strips
  (`GestureOverlay` + the accessibility strip), not a stuck shade. The open shade is a
  full-screen `APPLICATION_OVERLAY` plus a status-bar-height blocker. A pop-up is a full-width
  window about 540 px tall.

### ADB testing limits

- `adb shell input swipe` sends only 1–2 move events on this phone, so the pull speed is always
  0. Flicks can't be tested over ADB. Test with slow pulls (over 20 % of the screen) and check
  real flicks by hand. A real flick traced at 5,000–9,000 px/s.
- Test notifications: `cmd notification post -t <title> <tag> <text>` posts as
  `com.android.shell`. Android drops fast bursts (rate limit), so post a few per second.
  `am force-stop com.android.shell` removes them all without touching real notifications.
- A phone with a lock credential stays locked after `input keyevent KEYCODE_SLEEP`.
  `wm dismiss-keyguard` can't get past it. Unlock tests need someone at the phone.

## Pop-up flicker on a single notification (2026-12)

Symptom: one notification arriving made the top of the screen blink.

### Causes

- **The old pop-up vanished before the new one existed.** `show()` removed the old window in one
  frame, then built a new `ComposeView`. Its first frame took about 140 ms, so the top of the
  screen was empty in between. The old card now fades out under the new card's slide-in
  (`fadeOutCurrent(underNew = true)`), and a timed-out card fades instead of vanishing.
- **The theme arrived a frame late.** Theme and dark mode were read with `produceState`, which
  starts from the default (OneUI). DataStore answered after the first frame, the theme wrapper
  changed, and the whole card was rebuilt, so the slide-in played twice. They are now cached in
  fields, as the popup style already was.
- **The window started at 0 px.** `AnimatedVisibility(visible = false → true)` measures nothing in
  the first layout. A `MutableTransitionState` with the target already set gives the window its
  real height from the start. The header has a minimum height, so a late avatar doesn't resize it.
- **Identical re-posts re-rendered the feed.** `Icon`, `Bitmap` and `RemoteInput` compare by
  identity, so every re-post (Android re-posts a whole app's notifications when it auto-groups
  them) looked like a change. `sameDisplayAs` skips a re-post that looks the same.

### Testing it

`adb shell screenrecord` records at ~120 fps and drops still frames. Use ffmpeg `showinfo` for
timestamps, `crop` + `signalstats` for per-frame brightness of the top area (a one-frame step is a
window vanishing), and `tile` for a contact sheet of the frames around it.

## Status bar block that outlives the app (2026-12)

- `cmd statusbar send-disable-flag statusbar-expansion` is held by a token inside
  system_server, not by SuperShade. After a force-stop, crash or uninstall nothing sends `none`,
  and the system shade stays blocked until reboot.
- The Shizuku helper (`:commander`, a non-daemon user service) dies with the app. Flags it sets
  through `StatusBarManager.disable` die with it. So the block now goes through the helper
  (`DISABLE_EXPAND`, in the same token as HomeSwipe's flags), and `cmd` is only the fallback
  while no helper is connected. Every connect sends `cmd … none` once to clear an old block.
- Checked on the phone: `am crash com.supershade.debug` removes the app and `:commander` within
  2 s, and `dumpsys statusbar` (`mDisableRecords`) shows no flag left.
- Each flag write goes through one lock, with a cache that skips identical writes. HomeSwipe's
  lift never waits for that lock: it must beat the launcher's ~35 ms handoff.

## A pull that never ends (2026-12)

- The settle animations ran inside the pull collector's own coroutine. Anything else that moved
  the panel (Back, an overscroll snap, a tile closing the shade) cancelled it, which ended the
  collector for good: the shade counted as open, parked off-screen, and ate every touch.
  The settle now runs in a child job.
- Testable over ADB: `input swipe 634 15 634 1900 500`, then Back, then a second swipe 0.15 s
  later (inside the 260 ms close), and read `pull=` / `open=` from the accessibility `dump()`.
