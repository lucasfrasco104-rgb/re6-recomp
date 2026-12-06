---
name: android-touch-hud
description: Map and tune the port's touch controls and HUD for simultaneous multi-touch, virtual analog deadzones, and different screen aspect ratios with notches.
---

# Touch controls & HUD (re6-recomp)

Use this skill when tuning the touch gamepad, the deadzone, or the HUD
layout — or when someone proposes "adding touch controls". They already
exist; tune them, do not build them from scratch.

## How the system works today

- Touch input is a Java overlay, not the game's touchscreen. The game's
  own touchscreen is dead in this port: `GetTouchScreenState` in
  `runtime/src/nnsdk/hid.cpp` returns a sample with zero touches
  (`memset(out, 0, ...)` — "the newest sample, with no touches"), and
  `GetGestureStates` returns 0. Input reaches the game through the
  overlay injecting controller input.
- The overlay lives in `android/java/io/github/iamwilmar/mhriseport/`:
  `Controls.java` persists the layout (positions, scales, custom images);
  `TouchPad` draws and reads the touchables; touch images are stored in
  `getFilesDir()/touch_images` (`Controls.java:207`).
- The gamepad layout (frame 11, build #79): chamfered D-pad plate 202px,
  stick gradient ring 149px, A/B/X/Y 104px with A in gradient, ZL/ZR/MIRA/
  TIRO pills, thin top-center bar. Same positions as the approved mockup;
  no touch handler was touched by the retheme.
- Deadzone: the virtual-analog deadzone reaches native code as a
  parameter of `GameActivity.nativePad(float deadzone, float trigger,
  int rightAxes, long[] combos, long[] mapping)`. The menu exposes it as
  the "Zona morta" slider (frame 10, with %).
- Multi-touch is simultaneous by design of the overlay: moving the camera
  with one thumb while shooting/running with the other is the normal
  case, not an edge case — test every layout change with two fingers.
- The HUD is a CPU-rasterized overlay copied opaquely — no true
  translucency or glow inside the panel. `hud_compact` in `mhr.ini`
  switches compact mode (live, re-read every second). Aspect rows include
  `aspect_21_9` (read in `present_image.cpp`).

## The notch / aspect-ratio gotcha

- On Eai's phone (2400×1080 screen, 2291×1080 game window) the display
  cutout shifts the game window ~109 px to the right (`hud.cpp:58`).
  A spacious top-left HUD panel is geometrically impossible with the
  touch layout — the panel was moved to the free top strip right of the
  L button. Never place a panel in the top-left assuming full width.
- Aspect ratios to support: 16:9, 20:9, 21:9 (`aspect_21_9`), 4:3, 16:10,
  fit/stretch. Validate HUD placement on each — the cutout margin changes
  with the window, not with the screen.

## How to adjust

- Deadzone: change the slider value; verify in a fixed scene that the
  stick starts moving at the intended deflection and that small drift is
  gone. Too large a deadzone makes fine aim impossible; too small lets
  the stick drift.
- HUD scale/mode: `hud_compact` for the compact chips, aspect rows for
  the window shape. Keep the panel out of the cutout-shifted zone.
- Layout: edit through `Controls.java` layout persistence (saved layouts
  keep their own scales) and the frame-11 sizes; keep the approved
  mockup positions.

## What NOT to do

- Do not try to revive the game's own touchscreen without proof it can
  work — `GetTouchScreenState` returning zero touches is the current,
  deliberate behavior; the overlay is the input path.
- Do not ignore the cutout margin: any HUD or button placed assuming
  the window starts at x=0 will be misaligned on notched phones.
- Do not shrink the HUD by faking translucency — the overlay copy is
  opaque; the compact mode is the real size control.
