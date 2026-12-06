# AGENTS.md — re6-recomp

Rules for any agent working on this repo. This is a native Android port of
Resident Evil 6 (Switch version, ARM64, NVN→Vulkan, no emulation, no game
files included). Do not assume — verify in the code before changing anything.

## Target

- `arm64-v8a` only. Android NDK 28.2.13676358, platform `android-30`, CMake.
  Build with `tools/build_apk.sh`.
- No SDL2 in this port. No OpenGL ES — Vulkan only (NVN→Vulkan).
  Do not add either.
- There is no local Android build in a plain VM (no SDK/NDK there).
  GitHub Actions (`.github/workflows/build.yml`) is the compile proof.

## Build & performance

- Player APKs are built with `RELEASE=1` (`tools/build_apk.sh` env):
  `CMAKE_BUILD_TYPE=Release` → `-O3`, `-DNDEBUG`,
  `-ffunction-sections`/`-fdata-sections`, `--gc-sections`/`--icf=safe`,
  strip `-s`, non-debuggable APK. The CI step "Build APK" in `build.yml`
  MUST carry `RELEASE=1`. `RelWithDebInfo` + debuggable APK is test mode
  only — builds #76–#86 shipped it by mistake.
- NO LTO, deliberate: `runtime/CMakeLists.txt` — the game links symbols by
  name and LTO is untested. Never add `-flto`.
- The measured bottleneck is the serial executor on CPU, not the GPU.
  Avoid heap allocations and heavy JNI calls inside the main
  render/game loop.
- Never expose a menu/`mhr.ini` key with no native reader. Dead keys
  (`no_motion_blur`, `no_lens_flare`, `no_bloom`, etc.) are read by no
  native code — a key that does nothing is a lie in the UI.
- Frame generation (LSFG) stays OFF by default (input lag). Never
  re-enable it by default without an explicit user request.

## Graphics (Vulkan, Mali)

- Respect Vulkan UBO/SSBO alignment rules and mobile GPU limits,
  especially Mali (TBDR).
- Mali-G57 MC2 (Helio G99): no `multiDrawIndirect`
  (`maxDrawIndirectCount=1`), no hardware BC decode (the port decodes BC
  on GPU/CPU), ASTC supported, stock Vulkan 1.3.303 driver; PanVK exists
  as an alternative driver.
- Never reduce shader precision (`mediump`) in lighting or shadows
  without an explicit request. The Eden shader recompiler
  (Maxwell → IR → SPIR-V) has no precision control for arithmetic —
  half precision is not an available lever here.

## Memory (Android LMK)

- The game does not crash from memory — Android kills it. Log 51: the
  process grew 1772 → 2792 MB in one session (GPU textures 46 → 402 MB,
  views 25 → 531, framebuffers 10 → 218); the previous session was
  LMK-killed at 2002 MB. The LMK is the enemy, not the crash.
- Monitor native heap usage. Free unused assets/textures between loading
  screens. Avoid memory leaks. Treat any unbounded cache or growth as a
  bug until proven otherwise.

## Threads (ARM Big.LITTLE)

- Thread pinning already exists in `runtime/src/nnsdk/os.cpp`
  (`refresh_critical_threads`, `sched_setaffinity`; kill-switches
  `<data>/no_affinity` and `<data>/pin_always`). NvnSubmit runs on the 2
  fastest cores, NvnRecord off them.
- The guest main thread does NOT go to the A76 cores on 2+6 chips —
  deliberate, with measured precedent (G99 item 4). Do not move a
  critical thread to a big core without measured evidence.
- A lock-free rewrite was investigated (G99 item 3) and found no real
  stall (`pipelines` in NvnSubmit 0 ms, no `vkDeviceWaitIdle`) — do not
  rewrite locks without a measured stall. Avoid mutex/lock contention
  inside the frame loop.

## ABI & reverse engineering

- Preserve exact struct sizes, field offsets and alignment
  (`static_assert(sizeof(...))`) when translating native console
  structures or syscalls.
- Map console input, audio and file I/O to Android NDK APIs directly.
  Do not block the UI thread.
- Keep `CMakeLists.txt` and `tools/build_apk.sh` compatible with
  headless CI / GitHub Actions builds.

## Paths (Android persistence)

- App-internal files go to `getFilesDir()`: touch images
  (`Controls.java:207`), `carpeta.txt` (`DriverActivity.java:272`,
  `SetupActivity.java:515/528`), drivers / `Lossless.dll`
  (`Drivers.java:37/41`), `ultimo_arranque.txt`
  (`SetupActivity.java:109`), `reframework` (`GameActivity.java:77`).
- Game data — saves, logs, caches, mods (`mhr.ini`, `log.txt`,
  `pipelines_estado.bin`) — lives in the `<data>` folder the user picks
  at setup. The path is stored in `carpeta.txt` inside `getFilesDir()`.
  Never a fixed console path.
- No SDL2 here — `SDL_AndroidGetInternalStoragePath()` does not apply.

## Verification

- The GitHub Actions run is the compile proof. Simulate behavior in
  Python before pushing when a change is behavioral.
- Bump `versionName`/`versionCode` on every player build — one unique
  version per build.
- Kill-switches live in `<data>/`: `no_deswizzle_disk_cache`,
  `no_pixel_cut`, `no_gpu_bc`, `no_tiny_cut`, `no_pipeline_skip`,
  `no_deswizzle_cache`, `no_mip_bias`.
