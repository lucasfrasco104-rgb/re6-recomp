---
name: shader-cache-stuttering
description: Diagnose and tune the port's persistent shader pipeline cache to reduce real-time shader compilation stuttering on Mali GPUs without breaking visual fidelity.
---

# Shader cache stuttering (re6-recomp)

Use this skill when the game hitches on area entry, when the log shows
long shader-translate submits, or when someone proposes "adding a shader
cache". The cache already exists — diagnose it first, do not build a new
one.

## How the cache works today

- `DriverPipelineCache`, in `runtime/src/nnsdk/nvn/driver_pipeline_cache.{h,cpp}`.
  `load()` reads the cache file and creates the `VkPipelineCache` with the
  stored data; `save(frame)` writes it back on a schedule; `save_now_sync()`
  saves synchronously on exit (called from `pump()` via
  `executor.cpp:1151` `save_cache_now()`), so nothing is lost on quit.
- Save interval is Mali-aware: on Mali at most every 10 min (2 min when
  ≥300 new pipelines); on other GPUs 3 min (30 s when ≥300 new). The
  driver read inside `save()` once stalled NvnSubmit 1.5–2.8 s on
  Mali-G57 — that is why the interval is long.
- Invalidation is by driver version: `<data>/pipelines_driver.txt` records
  the driver; a driver change invalidates the cache.
- Graphics AND compute pipelines compile asynchronously and are cached
  (compute was always synchronous before build #82).
- Warmup: at load, the warmup data starts as a copy of the cache
  (`warm_cache_data_`), unless `<data>/no_warmup`. Warmup coverage in
  recent logs is 97–99% in ~1 s (688/754, 707/774, 717/784).
- `pipeline_skip.txt` (header `pipeline_skip 3`, in `pipeline_compiler.cpp`)
  lists pipelines that failed to build; their draws are skipped. An
  empty list (header only) is healthy. `<data>/no_pipeline_skip` ignores
  the list.

## How to read the signs in the log

- Warmup line: `N/M` pipelines in `X` s and coverage %. Below ~90% or
  several seconds means the cache did not load or the warmup was skipped
  (check `no_warmup`, and whether the player wiped the cache with the
  menu's clear-cache button).
- `save` lines: a background save of a few hundred KB with 0 stalls on
  the submit thread is healthy. Proof from the #82 log: cache saved in
  background (3738 KB, 204 new, 287 ms), ZERO pipeline stalls on the
  submit thread.
- Worst submits: shader translate still dominates area-entry hitches
  (529 ms on frame 0, 134–147 ms in gameplay). The cache reduces
  stuttering, it does not eliminate it — the warmup is what covers the
  first frames. If hitches persist with a warm cache, the problem is
  translation cost on new shaders, not the cache.
- `perfil deswizzle` / `perfil cargas` tell whether the hitch is shader
  translation, deswizzle, or `vk_defer::finish` — do not blame the cache
  until the breakdown says so.

## What to adjust and how to validate

- Kill-switches: `<data>/no_warmup` (skip warmup),
  `<data>/no_pipeline_skip` (ignore the skip list). There is no switch to
  turn the cache itself off — that is deliberate.
- Validate by comparing the same scene before/after: warmup coverage,
  worst-submit breakdown, and whether the submit thread shows pipeline
  stalls. A change that lowers coverage or adds stalls is a regression.
- If the cache file is corrupt or stale, the fix is deleting it from
  `<data>/` (or the menu's clear-cache action) and letting warmup rebuild
  it — not adding a second cache.

## What NOT to do

- Do not "implement a shader cache" — one already exists and works.
- Do not promise zero stutter: new shaders at area entry still translate
  on first sight; the cache only pays for shaders seen before.
- Do not disable the cache to "test" — that measures a cold start, not
  the player's experience.
- No OpenGL ES program binaries: this port is Vulkan only.
