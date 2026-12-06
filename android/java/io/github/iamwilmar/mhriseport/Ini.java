package io.github.iamwilmar.mhriseport;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// <data>/mhr.ini: every choice of the settings menu, one "name = value" per line, instead of a file per switch. The
// runtime reads the same file (runtime/src/nnsdk/ini.h) and still takes the old empty files for switches the ini doesn't
// name, so a folder from before keeps its settings; changing a setting here moves it into the ini and drops its file.
final class Ini {
    static final String NAME = "mhr.ini";
    private static final String HEADER = "# MH Rise port settings, written by the settings menu. name = value; 1 is on.";

    private final File folder;
    private final LinkedHashMap<String, String> values = new LinkedHashMap<>();

    Ini(File folder) {
        this.folder = folder;
        load();
        if (folder != null) migrateDriverEnv();
    }

    // Again before each change: the in-game panel also writes the file (the FPS counter).
    private void load() {
        values.clear();
        if (folder == null) return;
        try {
            for (String line : Files.readAllLines(new File(folder, NAME).toPath(), StandardCharsets.UTF_8)) {
                String l = line.trim();
                int eq = l.indexOf('=');
                if (l.isEmpty() || l.startsWith("#") || l.startsWith(";") || l.startsWith("[") || eq <= 0) continue;
                values.put(l.substring(0, eq).trim(), l.substring(eq + 1).trim());
            }
        } catch (IOException ignored) {
            // (not there yet)
        }
    }

    String get(String name) {
        return values.get(name);
    }

    // On in the ini, or (when the ini doesn't name it) the old empty file is there.
    boolean on(String name) {
        String v = values.get(name);
        if (v == null) return folder != null && new File(folder, name).exists();
        if (v.equals("on") || v.equals("true") || v.equals("yes")) return true;
        try {
            return Float.parseFloat(v) != 0f;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    // null or empty removes the line. Drops the old file of that name too, so the two can't disagree.
    void set(String name, String value) {
        load();
        if (value == null || value.isEmpty()) values.remove(name);
        else values.put(name, value);
        if (folder != null) new File(folder, name).delete();
        save();
    }

    void setOn(String name, boolean on) {
        set(name, on ? "1" : null);
    }

    // The optimization bundle, identical for every profile (2026-12-05: Eai wants all modes
    // optimized equally — no more one mode at a time). It lives in ONE place now, so the
    // profiles, the low-end preset and the first-run migration can never drift apart again:
    // dynres_re6, gpu_unswizzle, vertex_cache_128, upload_budget, warmup_on_load,
    // no_readback_copies, single_thread_pipelines off (warm-up can only run without it —
    // request_warmup() is a no-op while single_thread_pipelines is on), and the switches
    // that stay off (bc_astc, no_af, no_motion_blur, no_lens_flare, adpf_boost, no_fsr,
    // no_async_shaders, async_present). What is NOT here on purpose: the resolution, the
    // frame-rate cap, and Torradeira's visual cuts (no_shadows, fast_textures, brightness) —
    // those are what define a profile, and only Torradeira has them.
    static void applyBundle(Ini ini) {
        ini.setOn("dynres_re6", true);
        ini.setOn("gpu_unswizzle", true);
        ini.setOn("vertex_cache_128", true);
        ini.setOn("upload_budget", true);
        ini.setOn("warmup_on_load", true);
        // An old no_warmup (the Performance page's warm-up toggle) skips warm-up entirely in the
        // runtime even with warmup_on_load on — and every profile promises "warm-up back on", so
        // the bundle clears it. The toggle itself still writes the key when the player turns
        // warm-up off in the menu; it just doesn't survive a profile application.
        ini.setOn("no_warmup", false);
        ini.setOn("no_readback_copies", true);
        ini.setOn("single_thread_pipelines", false);
        ini.setOn("bc_astc", false);
        ini.setOn("no_af", false);
        ini.setOn("no_motion_blur", false);
        ini.setOn("no_lens_flare", false);
        ini.setOn("adpf_boost", false);
        ini.setOn("no_fsr", false);
        ini.setOn("no_async_shaders", false);
        ini.setOn("async_present", false);
    }

    // The Mali optimization bundle, on by default (2026-12-05, Eai: "ative tudo isso"):
    // applyBundle above. Before this, an old mhr.ini simply didn't name them, and absent
    // means off in the runtime (ini.h) — so a player on the Torradeira preset ran with
    // every one of them off (the 2026-12-05 14:13 log: dynres_re6 off, vertex_cache_128
    // off, upload_budget off, 60fps on, in-game 22.6 fps).
    // Runs once (opt_defaults_v1): after that, a switch the player turned off stays off, because
    // the marker is already there — the Dynamic resolution switch in the Optimization page, for
    // example, keeps working. "Restore defaults" in the settings menu deletes mhr.ini, which also
    // deletes the marker, so the next start applies the defaults again — that is the point of
    // "defaults". On a known Mali GPU it also applies the Equilibrado 540p profile itself (low_end
    // 1, 540p, 30 fps, shadows off — the one profile every profile picker writes, never 360p any more) when no
    // profile was ever chosen (no opt_profile key yet) and no low-end preset is on; on other GPUs
    // it only turns the bundle on and leaves the resolution and frame rate the player had. The GPU
    // is only known after the first game start (gpu.txt), so on a very first run the Equilibrado profile
    // applies on the next start, once the GPU is known — the profile attempt therefore has its own
    // marker (opt_defaults_profile), set only on a start that knows the GPU; the v1 marker covers
    // just the bundle. (Before this split, v1 was set on the first run even without gpu.txt and
    // the profile block was skipped forever after.)
    // Before applying the Equilibrado profile it snapshots what the profile is about to replace
    // (resolution, frame rate, fast textures, brightness) in low_end_prev_*, the same keys
    // SettingsMenu.saveLowEndPrev writes — so turning the preset off later puts back what the
    // player had (2026-12-06: before this the migration wrote low_end=1 with no snapshot, and
    // turning it off restored nothing). Only when no snapshot exists yet.
    // v2 (2026-12-06) is gone: it turned LSFG frame generation on by default (lsfg = 1 when the
    // ini didn't name the switch and no <dados>/lsfg file existed). Reverted the same day — Eai
    // doesn't want the input lag (frame generation shows the picture ~1 frame behind the game
    // state), and the #80 log proved the built-in generator never generated in his session
    // anyway (pace gate). Fresh installs now stay on the native default: LSFG off, until the
    // player turns it on (HUD "Frame gen" row, Drivers import, or the <dados>/lsfg file).
    // Installs that already ran v2 keep their opt_defaults_v2 marker (now an orphan key nothing
    // reads) and whatever lsfg value they have; the player can still switch it off in the HUD.
    static void applyMaliDefaults(File folder, boolean maliGpu) {
        if (folder == null) return;
        Ini ini = new Ini(folder);
        // 0.3.4: the Equilibrado Mali profile is gone (it was the same as Equilibrado 540p except for
        // shadows on). An install that still carries the "mali" marker becomes the Equilibrado: same
        // 540p/30fps, shadows off. Idempotent — once the marker is "540p" this never runs again. A
        // player who turned shadows back on by hand while on Mali loses them here and can turn them on
        // again with the Shadows toggle.
        if ("mali".equals(ini.get("opt_profile"))) {
            ini.set("opt_profile", "540p");
            ini.setOn("no_shadows", true);
        }
        // 0.3.5: the Equilibrado 540p profile used to turn fast textures OFF (accuracy over
        // speed), but the log 52 proved the cost is ~1 ms/frame of texture hashing — and the
        // user had it ON under Original. Equilibrado keeps fast textures ON now (a
        // bundle-level optimization, not a visual cut). Installs already on 540p carry no
        // fast_textures key (the old preset removed it): give them fast textures ON once.
        // One-time marker (opt_defaults_fast540): without it the migration would fight the
        // player — turning fast textures off by hand also removes the key, so the next start
        // would turn it back on. With the marker, a player who turns it off keeps it off.
        if ("540p".equals(ini.get("opt_profile")) && ini.get("opt_defaults_fast540") == null) {
            ini.setOn("fast_textures", true);
            ini.set("opt_defaults_fast540", "1");
        }
        if (ini.get("opt_defaults_v1") == null) {
            applyBundle(ini);
            ini.set("opt_defaults_v1", "1");
        }
        // The Equilibrado profile attempt has its own marker, set only on a start that knows the GPU:
        // on a very first run gpu.txt doesn't exist yet (maliGpu false), and marking the attempt
        // done then — as the v1 block used to, setting v1 after the profile branch — skipped the
        // block on every later start, so the profile never applied on a fresh install. Now it
        // runs on the first start that knows the GPU, exactly as the comment above promises.
        if (maliGpu && ini.get("opt_defaults_profile") == null) {
            // The Equilibrado profile below replaces the player's resolution and frame rate: snapshot
            // them FIRST, before any write in this block, so turning the preset off later puts
            // back what the player had (2026-12-06: before this the migration wrote low_end=1
            // with no snapshot at all, and turning it off restored nothing). The same keys
            // SettingsMenu.saveLowEndPrev writes, and only when no snapshot exists yet.
            boolean freshProfile = ini.get("opt_profile") == null && ini.get("low_end") == null;
            if (freshProfile && ini.get("low_end_prev_res") == null && ini.get("low_end_prev_fps") == null) {
                ini.set("low_end_prev_res", chosen(ini, RESOLUTIONS));
                ini.set("low_end_prev_fps", chosen(ini, FPS_CAPS));
                ini.set("low_end_prev_fast", ini.on("fast_textures") ? "1" : "0");
                ini.set("low_end_prev_bright", ini.get("color_brightness"));
            }
            applyFpsCap(ini, "fps_30");
            if (freshProfile) {
                ini.set("low_end", "1");
                ini.setOn("resolution_1080", false);
                ini.setOn("resolution_900", false);
                ini.setOn("resolution_540", true);
                ini.setOn("resolution_360", false);
                ini.setOn("no_shadows", true);
                ini.setOn("fast_textures", true);
                ini.set("opt_profile", "540p");
            }
            ini.set("opt_defaults_profile", "1");
        }
    }

    // The resolution / frame-rate cap the player has now ("" when none is chosen — the same ""
    // SettingsMenu.chosen returns), for the low-end snapshot above: the highest one on wins.
    private static final String[] RESOLUTIONS = {"resolution_360", "resolution_540", "resolution_900", "resolution_1080"};
    private static final String[] FPS_CAPS = {"fps_20", "fps_25", "fps_30", "fps_40", "fps_45", "60fps", "fps_90", "fps_120", "fps_144"};

    private static String chosen(Ini ini, String[] keys) {
        for (int i = keys.length - 1; i >= 0; i--)
            if (ini.on(keys[i])) return keys[i];
        return "";
    }

    // The one frame-rate cap a profile chooses: every other cap key off first, so a leftover
    // fps_45/fps_90/fps_120/fps_144 (or 60fps) can't outrank it — window.cpp's fps_cap() checks
    // the higher caps before fps_30, so setOn("fps_30", true) alone left a stale fps_45 winning
    // over the Equilibrado profile's 30. cap "" or null means no cap (the game's own limit).
    static void applyFpsCap(Ini ini, String cap) {
        for (String k : FPS_CAPS) ini.setOn(k, k.equals(cap));
    }

    // The cap currently in force, alone: leftover cap keys off, keeping the one window.cpp would
    // pick (its fps_cap() order below) — the effective cap doesn't change, only the stale keys
    // that could outrank it later go away.
    static void normalizeFpsCap(Ini ini) {
        String cap = "";
        for (String k : new String[] {"fps_144", "fps_120", "fps_90", "60fps", "fps_45", "fps_30", "fps_40", "fps_25", "fps_20"})
            if (ini.on(k)) {
                cap = k;
                break;
            }
        applyFpsCap(ini, cap);
    }

    // Everything back to the defaults: the ini goes, and so do the old empty files of the given switches.
    void reset(String[] oldFiles) {
        values.clear();
        if (folder == null) return;
        new File(folder, NAME).delete();
        for (String name : oldFiles) new File(folder, name).delete();
    }

    // The driver variables (Debug → Driver environment) as NAME=value, from their "env.NAME" lines.
    List<String> env() {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, String> e : values.entrySet())
            if (e.getKey().startsWith("env.")) out.add(e.getKey().substring(4) + "=" + e.getValue());
        return out;
    }

    void setEnv(List<String> list) {
        load();
        values.keySet().removeIf(k -> k.startsWith("env."));
        for (String l : list) {
            int eq = l.indexOf('=');
            if (eq > 0) values.put("env." + l.substring(0, eq).trim(), l.substring(eq + 1).trim());
        }
        save();
    }

    boolean removeSystemMemoryOverride() {
        String key = "env.TU_DEBUG";
        String value = get(key);
        if (value == null) return true;
        List<String> tokens = new ArrayList<>();
        boolean removed = false;
        for (String token : value.split(",")) {
            token = token.trim();
            if (token.equals("sysmem")) removed = true;
            else if (!token.isEmpty()) tokens.add(token);
        }
        if (!removed) return true;
        String expected = String.join(",", tokens);
        set(key, expected);
        load();
        return expected.isEmpty() ? get(key) == null : expected.equals(get(key));
    }

    // driver_env.txt from earlier builds: its variables go into the ini.
    private void migrateDriverEnv() {
        File old = new File(folder, "driver_env.txt");
        if (!old.isFile()) return;
        try {
            List<String> list = env();
            for (String line : Files.readAllLines(old.toPath(), StandardCharsets.UTF_8)) {
                String l = line.trim();
                if (!l.isEmpty() && !l.startsWith("#") && l.indexOf('=') > 0) list.add(l);
            }
            setEnv(list);
            old.delete();
        } catch (IOException ignored) {
            // (unreadable: left where it is)
        }
    }

    private void save() {
        if (folder == null) return;
        StringBuilder out = new StringBuilder(HEADER).append('\n');
        for (Map.Entry<String, String> e : values.entrySet()) out.append(e.getKey()).append(" = ").append(e.getValue()).append('\n');
        File tmp = new File(folder, NAME + ".tmp");
        try {
            Files.write(tmp.toPath(), out.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(tmp.toPath(), new File(folder, NAME).toPath(), StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ignored) {
            // (storage refused: the row shows the old value next time)
            tmp.delete();
        }
    }
}
