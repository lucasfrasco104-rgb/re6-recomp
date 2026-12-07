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
        // (2026-12-07, 0.3.7 FPS-ONLY: deswizzle caches off by default — 0 hits in every log, 4 sessions
        // in a row (logs 51-54). no_deswizzle_cache is the master switch: it turns off the 32 MB RAM cache
        // AND the disk cache (executor.cpp: the disk cache only runs when the RAM cache does), so one key
        // covers both; the code stays, undiagnosed why it never stored anything, in case it is fixed later.)
        ini.setOn("no_deswizzle_cache", true);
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
    // "defaults". 2026-12-07 (Eai: "só coloque esses presets"): there is ONE preset
    // now — his settings (540p, 30 fps, fast textures on, shadows on, brightness 20,
    // the bundle). Fresh installs get it, and installs on a removed profile (mali /
    // 540p / torradeira) are migrated to it, with a one-time marker
    // (opt_defaults_original); after that, a switch the player turned off stays off.
    // The GPU no longer matters for the preset.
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
        if (ini.get("opt_defaults_v1") == null) {
            applyBundle(ini);
            ini.set("opt_defaults_v1", "1");
        }
        // One preset only (2026-12-07): Eai's settings. Fresh installs get them, and
        // installs on a removed profile (mali / 540p / torradeira) are migrated to them.
        // One-time marker (opt_defaults_original); after that, manual switches survive.
        if (ini.get("opt_defaults_original") == null) {
            ini.set("low_end", null);
            ini.setOn("resolution_1080", false);
            ini.setOn("resolution_900", false);
            ini.setOn("resolution_540", true);
            ini.setOn("resolution_360", false);
            applyFpsCap(ini, "fps_30");
            ini.setOn("no_shadows", false);
            ini.setOn("fast_textures", true);
            ini.set("color_brightness", "20");
            ini.set("opt_profile", "original");
            applyBundle(ini);
            ini.set("opt_defaults_original", "1");
        }
    }

    private static final String[] RESOLUTIONS = {"resolution_360", "resolution_540", "resolution_900", "resolution_1080"};
    private static final String[] FPS_CAPS = {"fps_20", "fps_25", "fps_30", "fps_40", "fps_45", "60fps", "fps_90", "fps_120", "fps_144"};

    // The one frame-rate cap a profile chooses: every other cap key off first, so a leftover
    // fps_45/fps_90/fps_120/fps_144 (or 60fps) can't outrank it — window.cpp's fps_cap() checks
    // the higher caps before fps_30, so setOn("fps_30", true) alone left a stale fps_45 winning
    // over the Mali profile's 30. cap "" or null means no cap (the game's own limit).
    static void applyFpsCap(Ini ini, String cap) {
        for (String k : FPS_CAPS) ini.setOn(k, k.equals(cap));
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
