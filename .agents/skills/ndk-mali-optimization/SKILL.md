---
name: ndk-mali-optimization
description: Diagnose CPU/GPU bottlenecks on Android devices with Mali GPUs, tune NDK build flags, and fix shader/rendering issues without breaking visual fidelity.
---

# ndk-mali-optimization

Skill for diagnosing and fixing performance problems in this native Android
port (Resident Evil 6, Switch version, ARM64, NVN→Vulkan) on Mali GPUs.
Everything here is verified against the repo and the phone logs — do not
apply generic Android/Mali advice without checking it against the facts
below.

## When to use

- FPS is low or falling across a session on a Mali phone.
- A new optimization idea arrives (from a user, a log, or another AI):
  check it against the known-bottleneck map and the "Do NOT do" list
  before writing any code.
- A shader, deswizzle, or render change is proposed: verify the
  fidelity constraints first.

## How to read the port's logs

The phone's bug-report zip contains `log.txt`, `mhr.ini`, `crash.txt`,
`pipelines_driver.txt`, plus `gpu.txt` / `pipeline_skip.txt` / `rutas.txt`
when present. Read them in this order:

- **`ritmo` lines (one per interval):** fps, GPU ms, executor ms,
  draws/frame, dynamic-resolution level (DR), draws omitted by
  translation (`skip_repeats`). This is the ground truth: executor ms
  is the CPU cost, GPU ms is the GPU cost. Compare the SAME scene across
  builds — different scenes are not comparable.
- **`perfil oclusión`:** draws by category and how many the occlusion
  culler removed. In every heavy scene tested so far it removes 0 draws —
  occlusion is not the lever here.
- **`perfil deswizzle`:** RAM cache entries/MB, disk cache hits/files/MB,
  deswizzled bytes. Disk cache barely accumulates (0 hits, 1 file in one
  session) — check the write path before trusting it.
- **`perfil RAM`:** process RAM, free system RAM, GPU textures, views,
  framebuffers. Process RAM growing without stopping (1772 → 2792 MB in
  one session) means Android kills the app (LMK), not a game crash.
- **`perfil cargas`:** per-submit costs — command loop, `vk_defer::finish`,
  `vkQueueSubmit`, texture uploads, shaders. The command loop is the
  biggest per-submit cost (~4.7 ms/submit in the heavy scene).
- **Worst submits:** shader translation dominates area-entry hitches
  (100–500 ms), then deswizzle (80–94 ms) and `vk_defer::finish`
  (up to 107 ms before the NvnRecord nice −10 fix).
- **`perfil distancia` / `perfil sombras`:** only print when the matching
  `mhr.ini` keys are on. `perf_stats = 1` in `mhr.ini` turns the profiles
  on — but the settings menu rewrites `mhr.ini` from its own state and
  wipes manually added lines, so the line only survives until the next
  menu save. Play without opening the menu first.
- **`crash.txt`:** check the date and the thread (`AudioVideoInput`,
  signal 11 in the intro/menus phase, ~30–40 s after launch). Old
  `crash.txt` files linger in the data folder — a crash file is only
  evidence if its timestamp matches the session.

## Known bottleneck map (measured, not guessed)

1. **Serial executor on CPU** — the main bottleneck. GPU 33–41 ms and
   executor 19–27 ms in the heavy scene; both matter, but the executor
   is the serial path.
2. **`vk_defer::finish`** — was unbounded `drain()` (10–15k calls per
   batch); capped at 1024. Still visible in slow submits.
3. **Shader translation at area entry** — the biggest single hitch
   (100–500 ms worst submits). Warmup covers ~97–99% of pipelines;
   a cache save that never runs (or is wiped by "clear cache") brings
   the hitches back.
4. **BC deswizzle** — 80–94 ms at area entry; GPU decode exists with a
   compute→compute barrier. The 32 MB RAM cache does not retain (0
   entries in profiles); the 512 MB disk cache barely accumulates.
5. **Command loop** — ~4.7 ms/submit, the biggest steady per-submit
   cost in `perfil cargas`.
6. **Dynamic resolution governor** — works (1.00x → 0.75x → 0.50x), but
   only when `dynres_re6` is ON in `mhr.ini`; the menu toggle has been
   found OFF in a session without anyone noticing. Live resolution
   change is impossible (render size is fixed at init); the port writes
   `dynres_next` for the next launch instead.
7. **Thermal** — HEAT 85–86% constant in the heavy scene; fps declines
   steadily across a session (28 → 14 fps). Thermal throttling is the
   leading hypothesis for the decline, unproven without a same-scene
   A/B against an older build.

## Mali facts (Helio G99 / Mali-G57 MC2, stock driver)

- TBDR architecture. No `multiDrawIndirect` (`maxDrawIndirectCount=1`)
  — collapsing multi-draws is impossible on stock Mali.
- No hardware BC decode (`bc 0` in `gpu.txt`) — the port decodes BC on
  GPU/CPU. ASTC supported (`astc 1`).
- Stock Vulkan 1.3.303 driver. PanVK (Mesa) exists as an alternative
  driver; the port's custom-driver mechanism accepts it by name, but
  the stock driver stays the default.
- Shaders go through the Eden recompiler (Maxwell → IR → SPIR-V).
  The Eden IR has **no precision control for arithmetic** — half
  precision (`mediump`) is not an available lever, and reducing
  precision in lighting/shadows is forbidden without an explicit
  request.
- RE6 Switch is MT Framework, not RE Engine: no TDB reflection table,
  no RE Engine names. Game-tweaks ports are dead. There is no depth
  pre-pass in this game (`fast_depth` is a dead key).

## NDK build flags (exact)

- NDK 28.2.13676358, ABI `arm64-v8a`, platform `android-30`,
  `CMAKE_BUILD_TYPE=Release` via `RELEASE=1` in `tools/build_apk.sh`.
- Release gives: `-O3`, `-DNDEBUG` (CMake Release defaults),
  `-ffunction-sections`/`-fdata-sections`,
  `--gc-sections`/`--icf=safe`, strip `-s`, non-debuggable APK.
- **No LTO.** `runtime/CMakeLists.txt` says so explicitly: the game
  links symbols by name and LTO is untested. Never add `-flto`.
- The CI step "Build APK" in `.github/workflows/build.yml` MUST carry
  `RELEASE=1` in its env. Builds #76–#86 shipped `RelWithDebInfo` +
  debuggable APK by mistake (fixed in #87, 0.3.3).
- `runtime/CMakeLists.txt:12` strips the `.so` at link time (`-s`) —
  the shipped `.so` has no symbols; publishing it for crash analysis
  is useless. A real symbols build needs `-s` removed from the link
  plus stripping at packaging time (generating `.sym`).

## Shader / render fidelity rules

- Never reduce precision in lighting or shadows without an explicit
  request — and know it is not implementable through the Eden IR anyway.
- GPU BC decode has a compute→compute barrier between unswizzle and
  decode; if a format corrupts textures, fall back without a rebuild:
  menu GPU unswizzle OFF or `<data>/no_gpu_bc`.
- The tiny-draw cut (`<24` indices at DR 0.50x) and the pixel cut
  (`render_distance`) skip only draws proven invisible — check for
  missing small objects in a fixed scene after any change.
- `shadow_half_rate` redraws shadows every 2 frames; draws + clear must
  be skipped together or it flickers. Test order: `shadow_half_rate` →
  `shadow_off_75` → `shadow_scale = 2` (with restart).
- The game stacks menu panels by design (each confirm opens a new
  one); the port's fault was a fixed 60 ms latch shorter than one frame
  at 5 fps. The latch is adaptive now (`max(60 ms, 1.5 × frame)`,
  cap 500 ms). Do not "fix" the stacking in the game — it is the
  game's own behavior.

## mhr.ini keys that matter and kill-switches

- Keys that actually do something: `dynres_re6`, `gpu_unswizzle`,
  `vertex_cache_128`, `upload_budget`, `warmup_on_load`,
  `no_readback_copies`, `perf_stats`, `lsfg` (off by default),
  `shadow_off_75`, `shadow_half_rate`, `shadow_scale`,
  `dynres_level`, `render_distance`, `effects_dynres`, `game_volume`.
- Keys that do nothing (dead — no native reader): `no_motion_blur`,
  `no_lens_flare`, `no_bloom`, `fast_depth`, and the rest of the
  `no_*` family the bundle forces off. Never expose one in the UI.
- Kill-switches in `<data>/` (no rebuild needed): `no_deswizzle_disk_cache`,
  `no_pixel_cut`, `no_gpu_bc`, `no_tiny_cut`, `no_pipeline_skip`,
  `no_deswizzle_cache`, `no_mip_bias`.

## Verification

- No local Android compile in a plain VM — the GitHub Actions run is
  the compile proof.
- Simulate behavior in Python before pushing when a change is
  behavioral (draw skips, latch timing, thread pins).
- Bump `versionName`/`versionCode` on every player build — one unique
  version per build — so the phone test can be tied to a build.
- Phone test: same scene, same settings, log with `perf_stats = 1`,
  compare ritmo lines. Different scenes are not proof.

## Do NOT do

- `-flto` (unprobed, breaks name-based symbol linking).
- SDL2 or OpenGL ES — neither is in this port.
- Dead `mhr.ini` keys in the UI.
- LSFG / frame generation ON by default (input lag — user veto).
- `mediump` / half precision in shaders.
- Multi-draw collapsing (impossible on stock Mali).
- Porting RE Engine game tweaks (no TDB, MT Framework).
- Claiming an fps gain without a same-scene log comparison.
