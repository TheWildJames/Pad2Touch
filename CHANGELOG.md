# PadTouch v0.1.2

- Module now installs/updates the PadTouch Overlay app during module install (`pm install -r`).
- Action button truly starts/stops the padtouch daemon and persists the stopped state across reboots.
- Module status is mirrored in `module.prop` description as `[Running]` / `[Stopped]`.
- Cycle supports a fifth touch target (Touch 5); buttons assigned to cycle stepping are hidden from the ADD picker.
- Added KernelSU update check via `updateJson`.
