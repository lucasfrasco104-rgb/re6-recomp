package io.github.iamwilmar.mhriseport;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import java.util.function.Supplier;

// The optimization screen, between the start screen (game and data folders chosen) and the game. Small on purpose: only what
// the logs of this device (a Mali-G57 MC2) showed to matter.
//   - "Original": the settings this device ran best with (resolution 360 is the settings menu's own): no shadows, fast textures,
//     no GPU read-back copies, the 60 fps mode, and everything else of the optimization experiments back to the defaults
//     (textures as ASTC froze the game for seconds when a new area loaded; a CPU clock boost made the phone overheat and fall
//     to 4-7 fps; "quality" without the read-back shortcut glitched the textures).
//   - Shadows on / off: drawing them doubles the draw calls and costs both the GPU and the CPU (15-22 fps here).
//   - FPS mode 30 / 60.
//   - Clear the skipped-pipeline list: pipelines whose build killed the game earlier are skipped from the next start (their
//     objects are not drawn: missing limbs, faces). Deleting pipeline_skip.txt makes the game try them all again.
//   - Clear the shader cache (what keeps new shaders from stuttering: only if it is corrupt).
// The switches are written the way the settings menu writes them (Ini.setOn: on is a "name = 1" line, off removes the line and
// the old empty file). SetupActivity opens it as the last step before the game; with "manual" it was opened from the start
// screen's button and the main button just goes back.
// Its text is English, Chinese or Portuguese (Pt: the language picked in the pickers, or the phone's).
public final class OptimizeActivity extends Activity {

    static final String PREFS = "optimize", HIDE = "hide_screen";

    private static final int WINE = 0xFF08101A, PANEL = 0xFF0C1622, LIT = 0xFF1D3A5C, BRONZE = 0xFF1A3352;
    private static final int EDGE = SettingsMenu.EDGE, GOLD = SettingsMenu.GOLD, CREAM = SettingsMenu.CREAM;
    private static final int DIM = 0xFF8FA2B8, GOOD = 0xFF8FD8A8, ALERT = 0xFFFF9678;

    private boolean chinese, portuguese, manual, busy;
    private File data;
    private TextView report, status;
    private Button hideButton;
    private String doneMessage = "";

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        chinese = SettingsMenu.usesChinese(this);
        portuguese = !chinese && Pt.on(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        manual = getIntent().getBooleanExtra("manual", false);
        data = readData();
        if (!manual && prefs().getBoolean(HIDE, false)) {
            launch();
            return;
        }
        build();
        refresh();
    }

    private String tr(String english, String simplifiedChinese, String portugueseText) {
        return chinese ? simplifiedChinese : portuguese ? portugueseText : english;
    }

    private SharedPreferences prefs() {
        return getSharedPreferences(PREFS, MODE_PRIVATE);
    }

    private File readData() {
        try {
            String path = new String(Files.readAllBytes(new File(getFilesDir(), "carpeta.txt").toPath())).trim();
            return path.isEmpty() ? null : new File(path);
        } catch (IOException e) {
            return null;
        }
    }

    private void launch() {
        startActivity(new Intent(this, GameActivity.class));
        overridePendingTransition(0, 0);
        finish();
    }

    // ---- the page -------------------------------------------------------------------------------------------------------

    private void build() {
        int pad = dp(14);
        LinearLayout whole = new LinearLayout(this);
        whole.setOrientation(LinearLayout.VERTICAL);
        whole.setBackgroundColor(WINE);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.VERTICAL);
        top.setPadding(pad * 2, pad, pad * 2, dp(8));
        TextView title = text(tr("OPTIMIZATION", "优化", "OTIMIZAÇÃO"), 20, GOLD, true);
        title.setGravity(Gravity.CENTER);
        top.addView(title);
        TextView intro = text(tr("Last step before the game. Choose a profile or keep your custom settings.",
                "启动游戏前的最后一步。请选择配置，或保留自定义设置。",
                "Última etapa antes do jogo. Escolha um perfil ou mantenha suas configurações personalizadas."), 14, CREAM, false);
        intro.setGravity(Gravity.CENTER);
        intro.setPadding(0, dp(4), 0, 0);
        top.addView(intro);
        View rule = new View(this);
        rule.setBackgroundColor(EDGE);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1);
        rlp.topMargin = dp(10);
        top.addView(rule, rlp);
        whole.addView(top);

        ScrollView scroll = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        body.setPadding(pad * 2, dp(4), pad * 2, pad);
        scroll.addView(body);
        whole.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        // left: the state, and what each thing is
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setBackground(plate(PANEL, 2, 6));
        left.setPadding(dp(14), dp(10), dp(14), dp(10));
        left.addView(text(tr("STATUS", "状态", "STATUS"), 13, GOLD, true));
        report = text(data == null ? tr("No data folder chosen yet.", "尚未选择数据文件夹。", "Nenhuma pasta de dados escolhida ainda.") : "…",
                13, CREAM, false);
        report.setTypeface(Typeface.MONOSPACE);
        report.setPadding(0, dp(6), 0, dp(6));
        left.addView(report);
        View line = new View(this);
        line.setBackgroundColor(EDGE);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1);
        llp.topMargin = dp(4);
        llp.bottomMargin = dp(8);
        left.addView(line, llp);
        TextView notes = text(tr(
                "Mali stable: 360p, 30 fps, no shadows and redundant post-pass barriers skipped. Recommended for weaker Mali GPUs; the picture is softer, but the pace should be steadier.\n\n"
                        + "Balanced: 540p and up to 60 fps, with the same safe performance defaults.\n\n"
                        + "Shadows draw the scene twice and cost both GPU and CPU time.\n\n"
                        + "Skipped pipelines: an object whose pipeline crashed the driver may not be drawn. Clear the list only to try it again.\n\n"
                        + "Shader cache prevents stuttering when content appears again. Clear it only if it is corrupt.",
                "Mali 稳定：360p、30 帧、关闭阴影并跳过冗余的渲染后屏障。推荐较弱的 Mali GPU；画面较柔和，但帧率应更稳定。\n\n"
                        + "均衡：540p，最高 60 帧，其余安全性能默认值相同。\n\n"
                        + "阴影会绘制两次场景，增加 GPU 和 CPU 负担。\n\n"
                        + "跳过的管线：管线导致驱动崩溃的物体可能不显示。仅在需要重试时清除列表。\n\n"
                        + "着色器缓存可避免相同内容再次出现时卡顿。仅在缓存损坏时清除。",
                "Mali estável: 360p, 30 FPS, sem sombras e sem barreiras redundantes após render passes. Recomendado para GPUs Mali mais fracas; a imagem fica mais suave, mas o ritmo deve ficar mais estável.\n\n"
                        + "Equilibrado: 540p e até 60 FPS, com os mesmos padrões seguros de desempenho.\n\n"
                        + "Sombras desenham a cena duas vezes e pesam na GPU e na CPU.\n\n"
                        + "Pipelines ignorados: um objeto cuja pipeline travou o driver pode não aparecer. Limpe a lista apenas para tentar novamente.\n\n"
                        + "O cache de shaders evita travadas quando o conteúdo aparece de novo. Limpe somente se estiver corrompido."), 13, DIM, false);
        notes.setLineSpacing(dp(2), 1);
        left.addView(notes);
        body.addView(left, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        // right: the actions, in sections
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setPadding(dp(14), 0, 0, 0);
        body.addView(right, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        if (data != null) {
            heading(right, tr("PROFILE", "配置", "PERFIL"));
            side(right, tr("Mali stable: 360p / 30 fps (recommended)", "Mali 稳定：360p / 30 帧（推荐）",
                    "Mali estável: 360p / 30 FPS (recomendado)"), v -> work(() -> doneMessage, this::maliStable));
            side(right, tr("Balanced: 540p / up to 60 fps", "均衡：540p / 最高 60 帧", "Equilibrado: 540p / até 60 FPS"), v ->
                    work(() -> doneMessage, this::original));
            heading(right, tr("GRAPHICS", "画面", "GRÁFICOS"));
            side(right, tr("Shadows: on / off", "阴影：开 / 关", "Sombras: ligar / desligar"), v ->
                    work(() -> doneMessage, () -> flip("no_shadows", true, "Shadows", "阴影", "Sombras")));
            side(right, tr("FPS mode: 30 / 60", "帧率模式：30 / 60", "Modo de FPS: 30 / 60"), v ->
                    work(() -> doneMessage, () -> flip("60fps", false, "60 fps mode", "60 帧模式", "Modo 60 FPS")));
            side(right, tr("Lighter post-pass barriers (Mali): on / off", "更轻的渲染后屏障（Mali）：开 / 关",
                    "Barreiras leves após render pass (Mali): ligar / desligar"), v ->
                    work(() -> doneMessage, () -> flip("no_tight_barriers", true, "Lighter barriers", "轻量屏障",
                            "Barreiras leves")));
            heading(right, tr("MAINTENANCE", "维护", "MANUTENÇÃO"));
            side(right, tr("Clear skipped pipelines", "清除跳过的管线列表", "Limpar pipelines ignorados"), v ->
                    work(tr("Skipped list cleared.", "已清除跳过列表。", "Lista de ignorados limpa."),
                            () -> requireGone(new File(data, "pipeline_skip.txt"))));
            side(right, tr("Clear shader cache", "清除着色器缓存", "Limpar cache de shaders"), v -> confirmShaderWipe());
        }
        heading(right, tr("THIS SCREEN", "此界面", "ESTA TELA"));
        hideButton = side(right, "", v -> {
            prefs().edit().putBoolean(HIDE, !prefs().getBoolean(HIDE, false)).apply();
            hideLabel();
        });
        hideLabel();

        status = text("", 14, GOLD, false);
        status.setGravity(Gravity.CENTER);
        status.setPadding(pad * 2, dp(6), pad * 2, dp(6));
        status.setVisibility(View.GONE);
        whole.addView(status);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.CENTER);
        buttons.setPadding(pad, 0, pad, dp(10));
        Button main = new Button(this);
        main.setAllCaps(false);
        main.setText(manual ? tr("Back", "返回", "Voltar") : "▶  " + tr("Start game", "启动游戏", "Iniciar jogo"));
        main.setTextColor(GOLD);
        main.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        main.setTypeface(Typeface.DEFAULT_BOLD);
        main.setBackground(states(BRONZE, LIT, 2, 6));
        main.setPadding(dp(32), 0, dp(32), 0);
        main.setOnClickListener(v -> {
            if (busy) return;
            if (manual) finish();
            else launch();
        });
        buttons.addView(main, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(52)));
        whole.addView(buttons);

        whole.setOnApplyWindowInsetsListener((v, insets) -> {  // (the buttons stay above the system's bar)
            v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        setContentView(whole);
        main.requestFocus();
    }

    private void hideLabel() {
        boolean hidden = prefs().getBoolean(HIDE, false);
        hideButton.setText(hidden ? tr("Show this screen: no", "显示此界面：否", "Mostrar esta tela: não")
                : tr("Show this screen: yes", "显示此界面：是", "Mostrar esta tela: sim"));
    }

    // ---- the work -------------------------------------------------------------------------------------------------------

    private void refresh() {
        if (data == null) return;
        new Thread(() -> {
            long shaders = size(new File(data, "shaders"));
            int skipped = countLines(new File(data, "pipeline_skip.txt"));
            Ini ini = new Ini(data);
            boolean stable = ini.on("resolution_360") && ini.on("fps_30") && !ini.on("60fps");
            boolean original = ini.on("resolution_540") && ini.on("no_shadows") && ini.on("60fps") && ini.on("fast_textures")
                    && ini.on("no_readback_copies") && !ini.on("bc_astc") && !ini.on("no_af") && !ini.on("no_motion_blur")
                    && !ini.on("no_lens_flare") && !ini.on("adpf_boost") && !ini.on("no_fsr") && !ini.on("no_async_shaders")
                    && !ini.on("async_present");
            SpannableStringBuilder b = new SpannableStringBuilder();
            String profile = stable ? tr("Mali stable", "Mali 稳定", "Mali estável")
                    : original ? tr("Balanced", "均衡", "Equilibrado") : tr("custom", "自定义", "personalizado");
            append(b, tr("Profile: ", "配置：", "Perfil: ") + profile + "\n\n", GOLD);
            check(b, tr("Shadows", "阴影", "Sombras"), !ini.on("no_shadows"));
            check(b, tr("60 fps mode", "60 帧模式", "Modo 60 FPS"), ini.on("60fps"));
            check(b, tr("Fast textures", "快速纹理", "Texturas rápidas"), ini.on("fast_textures"));
            check(b, tr("No GPU read-back", "不回读 GPU", "Sem leitura GPU"), ini.on("no_readback_copies"));
            check(b, tr("Textures as ASTC", "ASTC 纹理", "Texturas ASTC"), ini.on("bc_astc"));
            check(b, tr("Lighter barriers", "轻量屏障", "Barreiras leves"), !ini.on("no_tight_barriers"));
            append(b, "\n" + tr("Skipped pipelines: ", "跳过的管线：", "Pipelines ignorados: ") + skipped + "\n", CREAM);
            append(b, tr("Shader cache: ", "着色器缓存：", "Cache de shaders: ") + human(shaders), CREAM);
            runOnUiThread(() -> report.setText(b));
        }, "OptimizeScan").start();
    }

    private void append(SpannableStringBuilder b, String s, int color) {
        int at = b.length();
        b.append(s);
        b.setSpan(new ForegroundColorSpan(color), at, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    // A switch's state: green and ticked when on, dim and crossed when off
    private void check(SpannableStringBuilder b, String label, boolean on) {
        append(b, (on ? "✓ " : "✗ ") + label + "\n", on ? GOOD : DIM);
    }

    private void work(String done, Runnable job) {
        work(() -> done, job);
    }

    private void work(Supplier<String> done, Runnable job) {
        if (busy) return;
        busy = true;
        say(tr("Working…", "处理中…", "Trabalhando…"), GOLD);
        new Thread(() -> {
            String failure = null;
            try {
                job.run();
            } catch (RuntimeException e) {
                failure = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            }
            final String error = failure;
            runOnUiThread(() -> {
                busy = false;
                say(error == null ? done.get() : tr("Could not finish: ", "未能完成：", "Não foi possível concluir: ") + error,
                        error == null ? GOOD : ALERT);
                refresh();
            });
        }, "Optimize").start();
    }

    private void confirmShaderWipe() {
        if (busy) return;
        new AlertDialog.Builder(this)
                .setTitle(tr("Clear shader cache?", "清除着色器缓存？", "Limpar cache de shaders?"))
                .setMessage(tr("Shaders will be translated again when needed. This can cause stuttering on the next runs; "
                        + "keep the cache unless it is corrupt.", "着色器将在需要时重新翻译，下次运行可能卡顿。除非缓存损坏，否则建议保留。",
                        "Os shaders serão traduzidos novamente quando necessários. Isso pode causar travadas nas próximas "
                                + "execuções; mantenha o cache, a menos que esteja corrompido."))
                .setNegativeButton(tr("Cancel", "取消", "Cancelar"), null)
                .setPositiveButton(tr("Clear cache", "清除缓存", "Limpar cache"), (dialog, which) ->
                        work(tr("Shader cache cleared.", "已清除着色器缓存。", "Cache de shaders limpo."), () -> {
                            if (!wipe(new File(data, "shaders"), false))
                                throw new RuntimeException(tr("some files could not be deleted", "部分文件无法删除",
                                        "alguns arquivos não puderam ser apagados"));
                        })).show();
    }

    private static void requireGone(File file) {
        if (file.exists() && !file.delete())
            throw new RuntimeException("could not delete " + file.getName());
    }

    private void maliStable() {
        Ini ini = new Ini(data);
        resolution(ini, "resolution_360");
        frameRates(ini, false);
        commonProfile(ini);
        doneMessage = tr("Mali stable profile applied: 360p, 30 fps and lighter GPU barriers.",
                "已应用 Mali 稳定配置：360p、30 帧和更轻的 GPU 屏障。",
                "Perfil Mali estável aplicado: 360p, 30 FPS e barreiras de GPU mais leves.");
    }

    // The settings this device ran best with, and every switch the optimization experiments touched back to its default.
    private void original() {
        Ini ini = new Ini(data);
        resolution(ini, "resolution_540");
        frameRates(ini, true);
        commonProfile(ini);
        doneMessage = tr("Balanced settings restored: 540p and up to 60 fps.", "已恢复均衡设置：540p，最高 60 帧。",
                "Configurações equilibradas restauradas: 540p e até 60 FPS.");
    }

    private void commonProfile(Ini ini) {
        ini.setOn("no_shadows", true);
        ini.setOn("fast_textures", true);
        ini.setOn("no_readback_copies", true);
        ini.setOn("bc_astc", false);
        ini.setOn("no_af", false);
        ini.setOn("no_motion_blur", false);
        ini.setOn("no_lens_flare", false);
        ini.setOn("adpf_boost", false);
        ini.setOn("no_fsr", false);
        ini.setOn("no_async_shaders", false);
        ini.setOn("async_present", false);
        ini.setOn("lsfg", false);
        ini.setOn("no_tight_barriers", false);
    }

    private void resolution(Ini ini, String selected) {
        for (String name : new String[] {"resolution_1080", "resolution_900", "resolution_720", "resolution_648",
                "resolution_576", "resolution_540", "resolution_480", "resolution_432", "resolution_360", "resolution_240"})
            ini.setOn(name, name.equals(selected));
    }

    private void frameRates(Ini ini, boolean sixty) {
        ini.setOn("60fps", sixty);
        for (String name : new String[] {"fps_144", "fps_120", "fps_90", "fps_45", "fps_40", "fps_30", "fps_25", "fps_20"})
            ini.setOn(name, !sixty && name.equals("fps_30"));
    }

    // One switch flipped. invert: the switch is the opposite of what the button names (no_shadows against Shadows).
    private void flip(String name, boolean invert, String en, String zh, String pt) {
        Ini ini = new Ini(data);
        boolean now = !ini.on(name);
        ini.setOn(name, now);
        boolean shown = invert != now;
        doneMessage = tr(en + (shown ? ": on" : ": off"), zh + (shown ? "：开" : "：关"), pt + (shown ? ": ligado" : ": desligado"));
    }

    private static long size(File f) {
        if (f == null || !f.exists()) return 0;
        if (f.isFile()) return f.length();
        long n = 0;
        File[] items = f.listFiles();
        if (items != null) for (File item : items) n += size(item);
        return n;
    }

    // Everything inside f (and f itself when self is true). False means something remained.
    private static boolean wipe(File f, boolean self) {
        if (!f.exists()) return true;
        boolean ok = true;
        File[] items = f.listFiles();
        if (items != null) for (File item : items) if (!wipe(item, true)) ok = false;
        if (self && f.exists() && !f.delete()) ok = false;
        return ok;
    }

    private static int countLines(File f) {
        try {
            int n = 0;
            for (String line : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
                String t = line.trim();
                if (!t.isEmpty() && !t.startsWith("#")) n++;
            }
            return n;
        } catch (IOException | RuntimeException e) {
            return 0;
        }
    }

    private static String human(long bytes) {
        return bytes < 1048576 ? (bytes / 1024) + " KB" : String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0);
    }

    // ---- the frame ------------------------------------------------------------------------------------------------------

    private void say(String s, int color) {
        status.setText(s);
        status.setTextColor(color);
        status.setVisibility(View.VISIBLE);
    }

    // A small gold heading over a group of buttons
    private void heading(LinearLayout parent, String label) {
        TextView t = text(label, 12, GOLD, true);
        t.setPadding(dp(2), parent.getChildCount() == 0 ? 0 : dp(6), 0, dp(4));
        parent.addView(t);
    }

    private Button side(LinearLayout parent, String label, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(CREAM);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setBackground(states(BRONZE, LIT, 1, 6));
        b.setPadding(dp(12), 0, dp(12), 0);
        b.setOnClickListener(click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46));
        lp.bottomMargin = dp(8);
        parent.addView(b, lp);
        return b;
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private GradientDrawable plate(int fill, int strokeDp, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setStroke(dp(strokeDp), EDGE);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    // Plain, and lit with a gold edge while focused (a controller) or pressed
    private StateListDrawable states(int fill, int lit, int strokeDp, int radiusDp) {
        StateListDrawable s = new StateListDrawable();
        GradientDrawable on = plate(lit, strokeDp + 1, radiusDp);
        on.setStroke(dp(strokeDp + 1), GOLD);
        s.addState(new int[] {android.R.attr.state_pressed}, on);
        s.addState(new int[] {android.R.attr.state_focused}, on);
        s.addState(new int[0], plate(fill, strokeDp, radiusDp));
        return s;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
