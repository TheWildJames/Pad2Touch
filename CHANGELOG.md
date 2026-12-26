# PadTouch v0.1.12
- Replaced right joystick widget with a draggable/resizable LOOK drag box in the overlay editor: drag inside to move, drag a corner handle to resize (min 240 px canonical).
- Saved as `look_box=x1,y1,x2,y2` in canonical coordinates; the daemon converts it with the current display rotation and confines all camera touch-down/recenter/movement inside the box.
- Right joystick size slider removed from app; left joystick remains.
- App 1.6.

# PadTouch v0.1.11
- Camera look: removed asymmetric DYNAMIC_BOOST horizontal turbo; isotropic response curve (`norm^1.40`, configurable 1.00-2.00).
- Look sensitivity X / Y sliders in app (`look_sens_x`, `look_sens_y`, 25-300%, default 100/100).
- Deadzone hysteresis no longer rescales the response curve; hysteresis only decides release.
- Conditional velocity smoothing: blends only while holding a similar bearing; direction changes / slowdowns use direct target.
- 16x sub-pixel virtual touchscreen coordinates (smooth low-speed camera drags; no integer pixel staircase).
- Camera movement bounds widened to the full right-side swipe rect with inner safe start rect and smart-lead recenter.
- Recenter lifts and re-presses with immediate movement in the same tick (no gap).
- App 1.5.

# PadTouch v0.1.10

- Right-stick camera swipe updated to the PetitPad RightStickCameraProcessor model: bounded right-side camera rect (reference 0.50-0.98 x 0.15-0.90 with 15% border margin) in logical display coordinates instead of a small radius circle around the R widget; starts/recenters from the rect centre with smart recenter lead opposite travel (28% box width / 22% box height, clamped 12% margins); 8 ms lift gap before the new touch down (single pointer, no overlap); dt clamped 1-32 ms, EMA smoothing, deadzone hysteresis retained.
- Cuts recenter frequency substantially and gives the game a clean UP frame before the next DOWN.

# PadTouch v0.1.9

- Camera swipe boundary handoff switched from two simultaneous look pointers to single-pointer re-anchor (release old, press at anchor, carry residual immediately) so games that debounce look on two-finger transitions (Fortnite) don't pause ~0.1 s at each handoff.
- Camera swipe deadzone hysteresis: start at configured deadzone, release only below 65% of it, and normalize against the release deadzone so slight-tilt jitter around the threshold no longer pulses active/neutral.

# PadTouch v0.1.8

- Camera swipe: look pointers moved to slots 1 and 2 (slot 24 was outside normal low touch-pointer range on some input stacks), minimum look radius raised to 0.28 x min screen dimension (reference uses a full right-side zone; old 147 px handoff fired ~24x/s), and handoff now moves the old pointer to the boundary then carries the remaining delta onto the new pointer in the same tick instead of discarding it. Should remove hold-left stop/go stuttering.

# PadTouch v0.1.7

- Camera swipe deadzone floor raised to 2% (reference DeadzoneLimits.MIN) and slider range changed to 2-50%. At 0% deadzone, resting stick noise (8BitDo 0..255 axes resting near 127/128) kept the look pointer active forever, so the camera never stopped turning after release.
- App bumped to versionCode 5 / 1.4 (deadzone slider 2-50, reading clamped the same way).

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
