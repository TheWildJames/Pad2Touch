# PadTouch v0.1.6

- Overlay app: right-stick "R" joystick circle is hidden during normal play; it is only shown in Edit Layout and Button Tester (the right stick is now a camera swipe zone, not a virtual joystick). Left movement joystick still shows.
- App bumped to versionCode 4 / 1.3 so the module-driven app update is verifiable.

# PadTouch v0.1.5

- Right stick replaced with the android-open-mapper CameraMode.SWIPE model: one continuously moving look pointer, radial deadzone (config deadzone) / outer 0.95 deadzone, DYNAMIC_BOOST response curve (0.25x linear + 0.75x curved, horizontal flick turbo 2.5x), EMA smoothing, and continuous per-frame motion while deflected.
- At 85% of the look radius: dual-pointer interlaced handoff — new pointer presses at the anchor before the old pointer lifts at the edge (alternating slots), no lift-then-down gap and no reverse drag.
- Neutral stick lifts at the last point with no recenter swipe; removed the nonstandard v0.1.4 ignore-decreasing-axes filter.
- Left stick remains the absolute on-screen movement joystick.

# PadTouch v0.1.4

- Right-stick look drag ignores spring-back toward center: axes whose magnitude decreases from the previous sample send no drag, so recentering (e.g. 10,10 -> 0,0) no longer counts as input. Steady deflection still drags continuously; pushing further still works instantly.

# PadTouch v0.1.3

- Right stick now performs a relative touch-look drag for FPS games (Fortnite): continuous motion while deflected, lift/re-anchor at the boundary radius carrying leftover motion, and lift without dragging back when the stick returns to center.
- Legacy `disabled=` mask is ignored and cleared on save, fixing Select/L1/R1/Start markers being hidden/ignored.
- Per-button size panel no longer shows the px readout; the chosen key now appears in a chip beside the edit button.
- `padtest` supports `rstick` (ABS_RX/ABS_RY) for look-drag testing.

# PadTouch v0.1.2

- Module now installs/updates the PadTouch Overlay app during module install (`pm install -r`).
- Action button truly starts/stops the padtouch daemon and persists the stopped state across reboots.
- Module status is mirrored in `module.prop` description as `[Running]` / `[Stopped]`.
- Cycle supports a fifth touch target (Touch 5); buttons assigned to cycle stepping are hidden from the ADD picker.
- Added KernelSU update check via `updateJson`.
