package io.github.iamwilmar.mhriseport;

import android.app.Activity;
import android.content.SharedPreferences;
import android.content.Intent;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageView;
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
//     no GPU read-back copies, 30 fps (60 fps was promised here before 2026-12-05, but the log shows 25 fps average, GPU
//     ~35 ms/frame — 60 fps needs 16.6 ms, so it is not offered any more), and everything else of the optimization
//     experiments back to the defaults (textures as ASTC froze the game for seconds when a new area loaded; a CPU clock
//     boost made the phone overheat and fall to 4-7 fps; "quality" without the read-back shortcut glitched the textures).
//   - "Equilibrado Mali (30 FPS)" (recommended on a Mali-G57): Original plus the dynamic resolution governor
//     (dynres_re6: the load steps down to 0.75x/0.50x when the frame rate stays low), GPU texture unswizzle, a
//     128 MB vertex cache, and pipeline warm-up back on (single-thread
//     pipelines off — that switch was on in the log's mhr.ini and it disables warm-up and async pipelines entirely).
//     The resolution is the Toaster's 360p (low_end = 2, like the settings menu's Toaster switch).
//   - "Torradeira (360p)": the plain low-end preset — 360p, no shadows, fast textures, 30 fps —
//     and, since 2026-12-05, also the optimization bundle on (dynamic resolution, GPU unswizzle,
//     128 MB vertex cache, upload budget, warm-up): before this it left them all off. Equilibrado
//     Mali is the same, plus single-thread pipelines off so warm-up can run.
//   - "Equilibrado 540p": the middle step between Toaster 360p and 720p, with fast textures off (accuracy over speed:
//     fewer of the big blood patches, magnified particles and one-frame-late textures) and the same 30 fps governor.
//   - Shadows on / off: drawing them doubles the draw calls and costs both the GPU and the CPU (15-22 fps here).
//   - FPS mode 30 / 60: 60 is hidden on a known Mali GPU — it cannot sustain it — and the dynamic resolution
//     governor steps the load down live instead.
//   - Clear the skipped-pipeline list: pipelines whose build killed the game earlier are skipped from the next start (their
//     objects are not drawn: missing limbs, faces). Deleting pipeline_skip.txt makes the game try them all again.
//   - Clear the shader cache (what keeps new shaders from stuttering: only if it is corrupt).
//   - Clear the pipeline cache: the driver cache (pipelines.bin, ~67 MB) and the warm-up records; the next start
//     rebuilds them, so use it only if a pipeline build keeps crashing.
//   - Brighten (Toaster): the picture filter's brightness +20, for the dark, grainy 360p picture. Off puts it back to 0.
//     (20, not 60: +60 lifts the blacks to grey and washes the whole picture out white at DR 0.50x, with the
//     shadows off — Eai's 2026-12-05 test; picture_filter.cpp also caps it at +20 while at 0.50x.)
// The switches are written the way the settings menu writes them (Ini.setOn: on is a "name = 1" line, off removes the line and
// the old empty file). SetupActivity opens it as the last step before the game; with "manual" it was opened from the start
// screen's button and the main button just goes back.
// Its text is English, Chinese or Portuguese (Pt: the language picked in the pickers, or the phone's).
// The switches are written the way the settings menu writes them (Ini.setOn: on is a "name = 1" line, off removes the line and
// the old empty file). SetupActivity opens it as the last step before the game; with "manual" it was opened from the start
// screen's button and the main button just goes back.
// Its text is English, Chinese or Portuguese (Pt: the language picked in the pickers, or the phone's).
public final class OptimizeActivity extends Activity {

    static final String PREFS = "optimize", HIDE = "hide_screen";

    // Neon Biohazard (2026-12-05, approved by Eai from the mockups): near-black glass, a gradient border
    // running EDGE -> GOLD (graffiti violet -> ice cyan, SettingsMenu), cut corners, white stencil titles
    private static final int WINE = 0xFF07070D, PANEL = 0xF20C0C18, ROW = 0xFF14141F, LIT = 0xFF2A1F4D, BRONZE = 0xFF1A1030;
    private static final int EDGE = SettingsMenu.EDGE, GOLD = SettingsMenu.GOLD, CREAM = SettingsMenu.CREAM;
    private static final int DIM = 0xFF9A93B8, GOOD = 0xFF22D3EE;

    private boolean chinese, portuguese, manual, busy, maliGpu, rebuildAfterWork;
    private File data, game;  // the data folder (mhr.ini) and the game folder (ExeFS/RomFS)
    private DumpScanner.Result found;  // the game files of the game folder, once scanned
    private boolean scanned;  // the background scan already ran (so refresh() does not rescan)
    private TextView status, versionChip, statusStrip;
    private LinearLayout detectedBox;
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
        game = readGameFolder();
        found = data != null ? DumpScanner.load(data) : null;
        // (2026-12-06, Step 0 do patch nos arquivos do jogo) Inventário do RomFS em
        // <dados>/romfs-inventario.txt, numa thread de fundo: antes do HIDE, então roda mesmo
        // quando esta tela está oculta e o jogo arranca direto.
        new Thread(() -> RomfsInventory.write(data, game, found != null ? found.romfs : null),
                "RomfsInventario").start();
        // Mali detection from <data>/gpu.txt (written by the runtime): only a known Mali GPU counts — before
        // the first start the GPU is unknown and nothing is hidden.
        GpuInfo gpu = GpuInfo.read(data);
        maliGpu = gpu.known && gpu.vendor == 0x13B5;
        // The optimization bundle on by default (2026-12-05): an old mhr.ini doesn't name the new
        // switches, and absent means off — so the player ran with them off. One-time migration (see
        // Ini.applyMaliDefaults); on a known Mali GPU it also applies the Equilibrado Mali profile
        // itself when no profile was ever chosen. Before the hide check, so it runs even when this
        // screen is hidden and the game starts straight away.
        Ini.applyMaliDefaults(data, maliGpu);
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

    // The game folder (files/game_folder.txt), or the data folder when it was never written
    // (an install from before kept everything in the game folder)
    private File readGameFolder() {
        try {
            String path = new String(Files.readAllBytes(new File(getFilesDir(), "game_folder.txt").toPath())).trim();
            if (!path.isEmpty()) return new File(path);
        } catch (IOException e) {
            // (not there yet)
        }
        return data;
    }

    private void launch() {
        startActivity(new Intent(this, GameActivity.class));
        overridePendingTransition(0, 0);
        finish();
    }

    // ---- the page -------------------------------------------------------------------------------------------------------
    // The merged pre-game screen (approved Figma frame 04, 2026-12-05): the file selection and
    // the optimization screen are ONE screen now — no more SetupActivity result page in between.
    // Left: the game and data folders (tappable rows that open the picker), the version chip,
    // the detected files with their state, and the compact status strip. Right: the four profile
    // cards (the active one gradient-filled with an ATIVO badge) and the big INICIAR JOGO button.
    // Below the fold: the graphics toggles, the maintenance actions and the "show this screen"
    // switch, as before. The old STATUS checklist panel and the long notes are gone.
    private void build() {
        int pad = dp(14);
        LinearLayout whole = new LinearLayout(this);
        whole.setOrientation(LinearLayout.VERTICAL);
        whole.setBackgroundColor(WINE);

        // The top bar, like the frame: the port's name, the biohazard, the battery and the clock
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackground(plate(PANEL, 2, 6));
        topBar.setPadding(dp(14), dp(10), dp(14), dp(10));
        TextView port = text(tr("RESIDENT EVIL 6 • PORT ANDROID", "生化危机 6 • 安卓移植版", "RESIDENT EVIL 6 • PORT ANDROID"), 13, GOLD, true);
        port.setLetterSpacing(0.08f);
        topBar.addView(port, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        TextView mark = text("\u2623\uFE0E", 18, GOLD, true);
        mark.setPadding(dp(8), 0, dp(8), 0);
        topBar.addView(mark);
        topBar.addView(text(batteryAndTime(), 13, DIM, false));
        LinearLayout topWrap = new LinearLayout(this);
        topWrap.setOrientation(LinearLayout.VERTICAL);
        topWrap.setPadding(pad * 2, pad, pad * 2, 0);
        topWrap.addView(topBar);
        whole.addView(topWrap);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.VERTICAL);
        top.setPadding(pad * 2, 0, pad * 2, dp(8));
        TextView title = text(tr("OPTIMIZATION", "优化", "OTIMIZAÇÃO"), 30, CREAM, true);
        title.setGravity(Gravity.CENTER);
        title.setLetterSpacing(0.12f);
        title.setShadowLayer(dp(6), 0, 0, GOLD);
        top.addView(title);
        TextView style = text(tr("NEON BIOHAZARD • TACTICAL MODE", "霓虹生化 • 战术模式", "NEON BIOHAZARD • MODO TÁTICO") + " • V" + appVersion(), 13, GOLD, true);
        style.setGravity(Gravity.CENTER);
        style.setLetterSpacing(0.2f);
        style.setPadding(0, dp(2), 0, 0);
        top.addView(style);
        View rule = new View(this);
        rule.setBackgroundColor(EDGE);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1);
        rlp.topMargin = dp(10);
        top.addView(rule, rlp);
        whole.addView(top);

        ScrollView scroll = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(pad * 2, dp(4), pad * 2, pad);
        scroll.addView(body);
        whole.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        // The two panels side by side (a phone is in landscape here)
        LinearLayout cols = new LinearLayout(this);
        cols.setOrientation(LinearLayout.HORIZONTAL);
        body.addView(cols);

        // left: the files
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setBackground(plate(PANEL, 2, 6));
        left.setPadding(dp(14), dp(10), dp(14), dp(10));
        left.addView(text(tr("SELECT GAME FILES", "选择游戏文件", "SELECIONAR ARQUIVOS DO JOGO"), 13, GOLD, true));
        fileRow(left, tr("GAME FOLDER", "游戏文件夹", "PASTA DO JOGO"),
                game != null ? game.getPath() : tr("None selected", "尚未选择", "Nenhuma selecionada"),
                v -> pickFolder(false));
        fileRow(left, tr("DATA FOLDER", "数据文件夹", "PASTA DE DADOS"),
                data != null ? data.getPath() : tr("None selected", "尚未选择", "Nenhuma selecionada"),
                v -> pickFolder(true));
        versionChip = text("…", 13, GOLD, true);
        versionChip.setBackground(plate(ROW, 1, 6));
        versionChip.setPadding(dp(12), dp(8), dp(12), dp(8));
        versionChip.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(10);
        versionChip.setLayoutParams(clp);
        left.addView(versionChip);
        TextView det = text(tr("DETECTED FILES:", "检测到的文件：", "ARQUIVOS DETECTADOS:"), 13, GOLD, true);
        det.setPadding(0, dp(12), 0, dp(4));
        left.addView(det);
        detectedBox = new LinearLayout(this);
        detectedBox.setOrientation(LinearLayout.VERTICAL);
        left.addView(detectedBox);
        detectedBox.addView(text(tr("Checking game files…", "正在检查游戏文件…", "Verificando arquivos do jogo…"), 13, DIM, false));
        statusStrip = text("…", 13, GOLD, true);
        statusStrip.setBackground(plate(ROW, 1, 6));
        statusStrip.setPadding(dp(12), dp(8), dp(12), dp(8));
        statusStrip.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(10);
        statusStrip.setLayoutParams(slp);
        left.addView(statusStrip);
        TextView foot = text(tr("UNOFFICIAL PORT • WORKS WITH MALI / ADRENO", "非官方移植 • 兼容 Mali / Adreno", "PORT NÃO OFICIAL • COMPATÍVEL COM MALI / ADRENO • VER DESCRIÇÃO"), 11, DIM, false);
        foot.setPadding(0, dp(10), 0, 0);
        left.addView(foot);
        cols.addView(left, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        // right: the profiles
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setPadding(dp(14), 0, 0, 0);
        cols.addView(right, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        if (data != null) {
            // The profile now, so the active card can be filled with the theme gradient (the frame's
            // active card). The opt_profile marker is written by the profile buttons below; an old ini
            // without it shows no card filled.
            String currentProfile = new Ini(data).get("opt_profile");
            heading(right, tr("PERFORMANCE PROFILE", "性能配置", "PERFIL DE PERFORMANCE"));
            profileCard(right, R.drawable.ic_rail_image, tr("Original", "原始", "Original"),
                    tr("1080P • 60 FPS • HIGH", "1080P • 60 帧 • 高", "1080P • 60 FPS • ALTO"),
                    tr("Maximum quality. Higher battery and memory use.", "画质最高。耗电和内存占用更高。", "Qualidade máxima. Maior uso de bateria e memória."),
                    "original".equals(currentProfile), v -> {
                        rebuildAfterWork = true;
                        work(() -> doneMessage, this::original);
                    });
            profileCard(right, R.drawable.ic_rail_gamepad, tr("Equilibrado Mali (30 FPS)", "Mali 均衡（30 帧）", "Equilibrado Mali (30 FPS)"),
                    tr("540P • 30 FPS • BALANCED", "540P • 30 帧 • 均衡", "540P • 30 FPS • EQUILIBRADO"),
                    tr("Tuned for Mali GPUs • Stable 30 FPS", "针对 Mali GPU 优化 • 30 帧稳定", "Otimizado para GPU Mali • 30 FPS estável"),
                    "mali".equals(currentProfile), v -> {
                        rebuildAfterWork = true;
                        work(() -> doneMessage, this::mali);
                    });
            profileCard(right, R.drawable.ic_rail_monitor, tr("Equilibrado 540p", "均衡 540p", "Equilibrado 540p"),
                    tr("540P • 30 FPS • MEDIUM", "540P • 30 帧 • 中", "540P • 30 FPS • MÉDIO"),
                    tr("Middle ground 360p–720p, no fast textures", "360p–720p 折中，不用快速纹理", "Meio-termo 360p–720p, sem texturas rápidas"),
                    "540p".equals(currentProfile), v -> {
                        rebuildAfterWork = true;
                        work(() -> doneMessage, this::balanced540);
                    });
            profileCard(right, R.drawable.ic_rail_gear, tr("Torradeira (360p)", "极低（360p）", "Torradeira (360p)"),
                    tr("360P • 30 FPS • LOW", "360P • 30 帧 • 低", "360P • 30 FPS • BAIXO"),
                    tr("Low power. For limited devices.", "低功耗，适合性能有限的设备。", "Baixo consumo. Para dispositivos limitados."),
                    "torradeira".equals(currentProfile), v -> {
                        rebuildAfterWork = true;
                        work(() -> doneMessage, this::torradeira);
                    });
            Button start = new Button(this);
            start.setAllCaps(false);
            start.setText(manual ? tr("Back", "返回", "Voltar") : "▶  " + tr("Start game", "启动游戏", "Iniciar jogo"));
            start.setTextColor(CREAM);
            start.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            start.setTypeface(Typeface.DEFAULT_BOLD);
            start.setBackground(SettingsMenu.chamfer(ROW, dp(2), dp(SettingsMenu.chamferCutDp(6))));
            start.setPadding(dp(32), 0, dp(32), 0);
            start.setOnClickListener(v -> {
                if (busy) return;
                if (manual) finish();
                else launch();
            });
            LinearLayout.LayoutParams startLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52));
            startLp.topMargin = dp(12);
            right.addView(start, startLp);
            start.requestFocus();
            TextView warn = text(tr("WARNING: CLOSE OTHER APPS FOR BETTER PERFORMANCE", "提示：关闭其他应用可获得更好性能", "AVISO: FECHAR OUTROS APPS PARA MELHOR PERFORMANCE"), 11, DIM, false);
            warn.setGravity(Gravity.CENTER);
            warn.setPadding(0, dp(8), 0, 0);
            right.addView(warn);
        }

        // Below the fold: the graphics toggles, the maintenance actions and this screen's switch
        if (data != null) {
            heading(body, tr("GRAPHICS", "画面", "GRÁFICOS"));
            side(body, tr("Shadows: on / off", "阴影：开 / 关", "Sombras: ligar / desligar"), v ->
                    work(() -> doneMessage, () -> flip("no_shadows", true, "Shadows", "阴影", "Sombras")));
            if (maliGpu) {
                side(body, tr("FPS: 30 locked (Mali)", "帧率：30 已锁定（Mali）", "FPS: 30 travado (Mali)"), v ->
                        say(tr("60 fps is not offered on this GPU: the log shows 25 fps average, GPU about 35 ms a frame, and 1% low of 9-15. The dynamic FPS governor does the 60 -> 30 step live instead.",
                                "这块 GPU 上不提供 60 帧：日志显示平均 25 帧，GPU 每帧约 35 毫秒，1% 最低帧为 9-15。动态帧率调节会在运行时完成 60 到 30 的切换。",
                                "60 FPS não é oferecido nesta GPU: o log mostra média de 25 FPS, GPU com cerca de 35 ms por quadro, e 1% low de 9-15. O governador dinâmico de FPS faz a troca de 60 para 30 ao vivo."), GOLD));
            } else {
                side(body, tr("FPS mode: 30 / 60", "帧率模式：30 / 60", "Modo de FPS: 30 / 60"), v ->
                        work(() -> doneMessage, () -> flip("60fps", false, "60 fps mode", "60 帧模式", "Modo 60 FPS")));
            }
            side(body, tr("Dynamic FPS: on / off", "动态帧率：开 / 关", "FPS dinâmico: ligar / desligar"), v ->
                    work(() -> doneMessage, () -> flip("dynres_re6", false, "Dynamic FPS", "动态帧率", "FPS dinâmico")));
            side(body, tr("Brighten (Toaster): on / off", "提亮（极低）：开 / 关", "Clarear (Torradeira): ligar / desligar"), v ->
                    work(() -> doneMessage, this::brighten));
            heading(body, tr("MAINTENANCE", "维护", "MANUTENÇÃO"));
            side(body, tr("Clear skipped pipelines", "清除跳过的管线列表", "Limpar pipelines ignorados"), v ->
                    work(tr("Skipped list cleared.", "已清除跳过列表。", "Lista de ignorados limpa."), () -> new File(data, "pipeline_skip.txt").delete()));
            side(body, tr("Clear shader cache", "清除着色器缓存", "Limpar cache de shaders"), v ->
                    work(tr("Shader cache cleared.", "已清除着色器缓存。", "Cache de shaders limpo."), () -> wipe(new File(data, "shaders"), false)));
            side(body, tr("Clear pipeline cache", "清除管线缓存", "Limpar cache de pipelines"), v ->
                    work(tr("Pipeline cache cleared.", "已清除管线缓存。", "Cache de pipelines limpo."), this::clearPipelines));
        }
        heading(body, tr("THIS SCREEN", "此界面", "ESTA TELA"));
        hideButton = side(body, "", v -> {
            prefs().edit().putBoolean(HIDE, !prefs().getBoolean(HIDE, false)).apply();
            hideLabel();
        });
        hideLabel();

        status = text("", 14, GOLD, false);
        status.setGravity(Gravity.CENTER);
        status.setPadding(pad * 2, dp(6), pad * 2, dp(6));
        status.setVisibility(View.GONE);
        whole.addView(status);

        whole.setOnApplyWindowInsetsListener((v, insets) -> {  // (the buttons stay above the system's bar)
            v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        // The biohazard watermark behind everything, like the mockup's big emblem between the panels
        android.widget.FrameLayout frame = new android.widget.FrameLayout(this);
        frame.setBackgroundColor(WINE);
        TextView watermark = text("\u2623\uFE0E", 220, 0xFF14102A, true);
        watermark.setGravity(Gravity.CENTER);
        frame.addView(watermark, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
        whole.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        frame.addView(whole);
        setContentView(frame);
    }

    // The battery % and the clock for the top bar (real values, like the frame's 78% 20:47)
    private String batteryAndTime() {
        int pct = -1;
        try {
            android.os.BatteryManager bm = (android.os.BatteryManager) getSystemService(BATTERY_SERVICE);
            if (bm != null) pct = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY);
        } catch (RuntimeException ignored) {
            // (no battery reading: the clock alone)
        }
        String time = new java.text.SimpleDateFormat("HH:mm", Locale.ROOT).format(new java.util.Date());
        return (pct >= 0 ? pct + "%   " : "") + time;
    }

    // The port's version (AndroidManifest's versionName, 0.2.4): the Figma frame shows V0.9,
    // which is not a real version — the real one is shown instead.
    private String appVersion() {
        try {
            String v = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            return v != null ? v : "0.2.4";
        } catch (Exception e) {
            return "0.2.4";
        }
    }

    // A folder row, like the frame's: caption on top, folder icon + path + chevron. Tapping it
    // opens the picker for that folder (SetupActivity, straight into its browser).
    private void fileRow(LinearLayout parent, String caption, String path, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        row.setBackground(plate(ROW, 1, 6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        row.setLayoutParams(lp);
        ImageView folder = new ImageView(this);
        folder.setImageResource(R.drawable.ic_rail_folder);
        folder.setColorFilter(GOOD, PorterDuff.Mode.SRC_IN);
        folder.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        row.addView(folder, new LinearLayout.LayoutParams(dp(28), dp(28)));
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.setPadding(dp(10), 0, 0, 0);
        labels.addView(text(caption, 11, GOLD, true));
        TextView p = text(path, 13, CREAM, false);
        p.setTypeface(Typeface.MONOSPACE);
        p.setSingleLine(true);
        p.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        labels.addView(p);
        row.addView(labels, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        row.addView(text("›", 22, GOLD, true));
        row.setOnClickListener(click);
        parent.addView(row);
    }

    // Open the folder picker for the game or the data folder. The elegir_carpeta file makes
    // SetupActivity show its screens instead of starting the game straight away; the "pick"
    // extra takes it straight into the browser for that folder.
    private void pickFolder(boolean forData) {
        if (data != null) {
            try {
                new File(data, "elegir_carpeta").createNewFile();
            } catch (IOException ignored) {
                // (SetupActivity still opens on the pick extra)
            }
        }
        startActivity(new Intent(this, SetupActivity.class).putExtra("pick", forData ? "data" : "game"));
        overridePendingTransition(0, 0);
    }

    // A profile card, like the frame's: icon + name + specs line + one-line description, and an
    // ATIVO badge on the right when selected. The selected card is the theme gradient.
    private void profileCard(LinearLayout parent, int icon, String name, String specs, String desc,
            boolean active, View.OnClickListener click) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        card.setBackground(active ? SettingsMenu.chamferActive(dp(1), dp(8)) : states(BRONZE, LIT, 1, 6));
        card.setOnClickListener(click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        ImageView iv = new ImageView(this);
        iv.setImageResource(icon);
        iv.setColorFilter(active ? WINE : GOLD, PorterDuff.Mode.SRC_IN);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        card.addView(iv, new LinearLayout.LayoutParams(dp(36), dp(36)));
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.setPadding(dp(10), 0, 0, 0);
        labels.addView(text(name, 15, active ? WINE : CREAM, true));
        labels.addView(text(specs, 12, active ? WINE : GOLD, true));
        TextView d = text(desc, 12, active ? WINE : DIM, false);
        d.setPadding(0, dp(2), 0, 0);
        labels.addView(d);
        card.addView(labels, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        if (active) {
            TextView badge = text(tr("ACTIVE", "当前", "ATIVO"), 11, CREAM, true);
            badge.setBackground(SettingsMenu.chamfer(WINE, dp(1), dp(6)));
            badge.setPadding(dp(10), dp(4), dp(10), dp(4));
            card.addView(badge);
        }
        parent.addView(card, lp);
    }

    // One detected file: a tick (or a warning) + the name + its size and state on the right
    private void detectedRow(String label, String right, boolean ok) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(8), dp(12), dp(8));
        row.setBackground(plate(ROW, 1, 6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(4);
        row.setLayoutParams(lp);
        row.addView(text(ok ? "\u2713" : "\u26A0\uFE0E", 16, ok ? GOOD : 0xFFFF5C7A, true));
        TextView name = text(label, 14, CREAM, false);
        name.setPadding(dp(10), 0, 0, 0);
        row.addView(name, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        row.addView(text(right, 13, DIM, false));
        detectedBox.addView(row);
    }

    private void hideLabel() {
        boolean hidden = prefs().getBoolean(HIDE, false);
        hideButton.setText(hidden ? tr("Show this screen: no", "显示此界面：否", "Mostrar esta tela: não")
                : tr("Show this screen: yes", "显示此界面：是", "Mostrar esta tela: sim"));
    }

    // ---- the work -------------------------------------------------------------------------------------------------------

    // The live values for the merged screen: the version chip (detected game version + the
    // whole game folder's size), the detected files with their size and state, and the compact
    // status strip (the bundle switches + the brightness). Scans the game folder once, in this
    // thread, when there is no saved scan.
    private void refresh() {
        if (data == null) return;
        new Thread(() -> {
            Ini ini = new Ini(data);
            if (found == null && !scanned) {
                scanned = true;
                if (game != null && game.isDirectory()) found = DumpScanner.scan(game);
            }
            DumpScanner.Result r = found;
            String version = r != null && r.exefsVersion >= 0 ? Game.VERSIONS[r.exefsVersion] : null;
            long total = game != null && game.isDirectory() ? size(game) : 0;
            String chip = version != null
                    ? "v" + version + " • PORT ANDROID • " + human(total)
                    : tr("Game files not found", "未找到游戏文件", "Arquivos do jogo não encontrados");
            java.util.List<String[]> rows = new java.util.ArrayList<>();
            if (r == null) {
                rows.add(new String[] {"ExeFS (main)", tr("not found", "未找到", "não encontrado"), "0"});
                rows.add(new String[] {"RomFS", tr("not found", "未找到", "não encontrado"), "0"});
            } else {
                rows.add(new String[] {"ExeFS (main)", human(size(new File(r.exefs))) + " • OK", "1"});
                if (r.romfs != null) rows.add(new String[] {"RomFS", human(size(new File(r.romfs))) + " • OK", "1"});
                else rows.add(new String[] {"RomFS",
                        r.romfsProblem != null ? r.romfsProblem.text(chinese)
                                : tr("not found", "未找到", "não encontrado"), "0"});
                for (java.util.Map.Entry<Integer, String> dlc : r.dlc.entrySet())
                    rows.add(new String[] {"DLC " + dlc.getKey(),
                            human(size(new File(dlc.getValue()))) + " • OK", "1"});
                if (r.unknownDlc > 0)
                    rows.add(new String[] {tr("DLC without title ID", "无标题 ID 的 DLC", "DLC sem ID de título"),
                            r.unknownDlc + " • " + tr("skipped", "已跳过", "ignorado"), "0"});
            }
            // The status strip, like the frame's (abbreviations, untranslated on purpose):
            // RES DINÂMICA ✓ • UNSWIZZLE ✓ • CACHE 128 MB ✓ • BRILHO 15
            String bright = ini.get("color_brightness");
            String strip = "RES DINÂMICA " + (ini.on("dynres_re6") ? "✓" : "✗")
                    + " • UNSWIZZLE " + (ini.on("gpu_unswizzle") ? "✓" : "✗")
                    + " • CACHE 128 MB " + (ini.on("vertex_cache_128") ? "✓" : "✗")
                    + " • BRILHO " + (bright == null ? "0" : bright);
            runOnUiThread(() -> {
                if (versionChip != null) versionChip.setText(chip);
                if (detectedBox != null) {
                    detectedBox.removeAllViews();
                    for (String[] row : rows) detectedRow(row[0], row[1], "1".equals(row[2]));
                }
                if (statusStrip != null) statusStrip.setText(strip);
            });
        }, "OptimizeScan").start();
    }

    private void work(String done, Runnable job) {
        work(() -> done, job);
    }

    private void work(Supplier<String> done, Runnable job) {
        if (busy) return;
        busy = true;
        say(tr("Working…", "处理中…", "Trabalhando…"), GOLD);
        new Thread(() -> {
            try {
                job.run();
            } catch (RuntimeException e) {
                // whatever couldn't be changed stays; the status shows it
            }
            runOnUiThread(() -> {
                busy = false;
                if (rebuildAfterWork) {
                    rebuildAfterWork = false;
                    build();  // (a profile tap: the active card and the status rebuild)
                }
                say(done.get(), GOOD);
                refresh();
            });
        }, "Optimize").start();
    }

    // The settings this device ran best with, and every switch the optimization experiments touched back to its default.
    // 2026-12-05: 60 fps is no longer part of it — the log shows 25 fps average and GPU ~35 ms/frame, so the
    // 60 fps mode only made the frame pacing worse; 30 fps it is. And the optimization bundle is the same
    // one every profile runs (Ini.applyBundle) — Original is the player's own resolution and frame rate
    // back (restoreLowEndPrev), shadows back on (the visual cuts belong to Torradeira), the bundle on top.
    private void original() {
        Ini ini = new Ini(data);
        String wasProfile = ini.get("opt_profile");
        boolean wasLowEnd = ini.get("low_end") != null;
        ini.set("opt_profile", "original");
        restoreLowEndPrev(ini);
        ini.setOn("no_shadows", false);
        // Torradeira -> base-resolution row -> Original: low_end was already cleared by the
        // row, so restoreLowEndPrev was a no-op — put back the cuts here, keeping the
        // resolution and frame rate the player picked (see SettingsMenu.applyOptProfile).
        if (!wasLowEnd && "torradeira".equals(wasProfile)) restoreLowEndCuts(ini);
        // One cap only: restoreLowEndPrev already re-asserts the restored one above; when the
        // preset was already off this just drops leftover cap keys above the player's own cap
        // (a stale fps_45 would otherwise outrank it in window.cpp).
        Ini.normalizeFpsCap(ini);
        Ini.applyBundle(ini);
        doneMessage = tr("Original settings restored.", "已恢复原始设置。", "Configurações originais restauradas.");
    }

    // The profile for a Mali-G57: 540p, 30 fps (60 is not sustainable: 25 fps average, GPU ~35 ms/frame),
    // the dynamic FPS governor, GPU texture unswizzle, a 128 MB vertex cache, and pipeline warm-up back
    // on (single-thread pipelines off — it was on in the log's mhr.ini and it disables warm-up and async
    // pipelines entirely). The same bundle every profile runs (Ini.applyBundle), and no low-end visual
    // cuts — those belong to Torradeira. It no longer forces the Toaster's 360p over an explicit 540p
    // pick (Eai, 2026-12-05). If a pipeline build crashes the driver with warm-up back on, the skip
    // list in Settings > Performance can turn single-thread pipelines back on.
    private void mali() {
        Ini ini = new Ini(data);
        String wasProfile = ini.get("opt_profile");
        ini.set("opt_profile", "mali");
        String wasLowEnd = ini.get("low_end");
        saveLowEndPrev(ini, "torradeira".equals(wasProfile));
        ini.set("low_end", "1");
        ini.setOn("resolution_1080", false);
        ini.setOn("resolution_900", false);
        ini.setOn("resolution_540", true);
        ini.setOn("resolution_360", false);
        ini.setOn("no_shadows", false);
        Ini.applyFpsCap(ini, "fps_30");
        ini.setOn("fast_textures", false);
        Ini.applyBundle(ini);
        if ("2".equals(wasLowEnd) || "torradeira".equals(wasProfile))
            ini.set("color_brightness", ini.get("low_end_prev_bright"));
        doneMessage = tr("Mali settings restored: 540p, 30 fps, dynamic resolution, GPU unswizzle, 128 MB vertex cache, warm-up back on.",
                "已恢复 Mali 设置：540p、30 帧、动态分辨率、GPU 解包、128 MB 顶点缓存，并重新开启预热。",
                "Configurações Mali restauradas: 540p, 30 FPS, resolução dinâmica, unswizzle na GPU, cache de vértices de 128 MB, pré-aquecimento de volta.");
    }

    // The plain low-end preset (the settings menu's Toaster switch, and the approved screen's Torradeira
    // profile): 360p, no shadows, fast textures, 30 fps — and the same optimization bundle every profile
    // runs (Ini.applyBundle), single-thread pipelines off included, so warm-up actually runs on the low
    // mode too (before this, Torradeira left single-thread pipelines on, and warm-up was a no-op).
    private void torradeira() {
        Ini ini = new Ini(data);
        String wasProfile = ini.get("opt_profile");
        ini.set("opt_profile", "torradeira");
        saveLowEndPrev(ini, "torradeira".equals(wasProfile));
        ini.set("low_end", "2");
        ini.setOn("resolution_1080", false);
        ini.setOn("resolution_900", false);
        ini.setOn("resolution_540", false);
        ini.setOn("resolution_360", true);
        ini.setOn("no_shadows", true);
        Ini.applyFpsCap(ini, "fps_30");
        ini.setOn("fast_textures", true);
        Ini.applyBundle(ini);
        toasterBrightness(ini);
        doneMessage = tr("Torradeira restored: 360p, no shadows, fast textures, 30 fps.",
                "已恢复极低设置：360p、无阴影、快速纹理、30 帧。",
                "Torradeira restaurada: 360p, sem sombras, texturas rápidas, 30 FPS.");
    }

    // Save what Toaster is about to replace, so the menu's Low-end mode can put it back (SettingsMenu.setLowEnd).
    // Nothing to save when the low-end preset is already on. fromTorradeira: the base-resolution
    // row cleared low_end without restoring the cuts, so the saved fast-textures/brightness are
    // still the pre-Torradeira values and must survive — only resolution and frame rate are
    // re-saved from the current (row-picked) state (see SettingsMenu.saveLowEndPrev).
    private void saveLowEndPrev(Ini ini, boolean fromTorradeira) {
        if (ini.get("low_end") != null) return;
        String res = null, fps = null;
        for (String r : new String[] {"resolution_1080", "resolution_900", "resolution_540", "resolution_360"})
            if (ini.on(r)) {
                res = r;
                break;
            }
        for (String f : new String[] {"fps_144", "fps_120", "fps_90", "60fps", "fps_45", "fps_40", "fps_30", "fps_25", "fps_20"})
            if (ini.on(f)) {
                fps = f;
                break;
            }
        ini.set("low_end_prev_res", res);
        ini.set("low_end_prev_fps", fps);
        if (!fromTorradeira) {
            ini.set("low_end_prev_fast", ini.on("fast_textures") ? "1" : "0");
            ini.set("low_end_prev_bright", ini.get("color_brightness"));
        }
    }

    // Put back what the low-end preset replaced (resolution, frame rate, fast textures, brightness),
    // the same restore the settings menu's setLowEnd(0) does. Nothing to restore when nothing was saved.
    private void restoreLowEndPrev(Ini ini) {
        if (ini.get("low_end") == null) return;
        String res = ini.get("low_end_prev_res"), fps = ini.get("low_end_prev_fps");
        for (String r : new String[] {"resolution_1080", "resolution_900", "resolution_540", "resolution_360"})
            ini.setOn(r, r.equals(res));
        for (String f : new String[] {"fps_144", "fps_120", "fps_90", "60fps", "fps_45", "fps_40", "fps_30", "fps_25", "fps_20"})
            ini.setOn(f, f.equals(fps));
        restoreLowEndCuts(ini);
        ini.set("low_end", null);
    }

    // Put back only the Torradeira visual cuts (fast textures, brightness) from before the
    // low-end preset, without touching resolution or frame rate (see SettingsMenu).
    private void restoreLowEndCuts(Ini ini) {
        ini.setOn("fast_textures", "1".equals(ini.get("low_end_prev_fast")));
        ini.set("color_brightness", ini.get("low_end_prev_bright"));
    }

    // The Toaster brightness: 20 when it was 0 (the dark 360p picture), untouched otherwise.
    private void toasterBrightness(Ini ini) {
        int bright = 0;
        try {
            bright = Integer.parseInt(ini.get("color_brightness"));
        } catch (RuntimeException e) {
            bright = 0;
        }
        if (bright == 0) ini.set("color_brightness", "20");
    }

    // The middle step between Toaster 360p and 720p: 540p (low_end = 1), no shadows, 30 fps with the dynamic
    // governor, fast textures off (accuracy over speed: fewer of the big blood patches, magnified particles and
    // one-frame-late textures), GPU unswizzle on. Same bundle as every profile (Ini.applyBundle).
    private void balanced540() {
        Ini ini = new Ini(data);
        String wasProfile = ini.get("opt_profile");
        ini.set("opt_profile", "540p");
        saveLowEndPrev(ini, "torradeira".equals(wasProfile));
        ini.set("low_end", "1");
        ini.setOn("resolution_1080", false);
        ini.setOn("resolution_900", false);
        ini.setOn("resolution_540", true);
        ini.setOn("resolution_360", false);
        ini.setOn("no_shadows", true);
        Ini.applyFpsCap(ini, "fps_30");
        ini.setOn("fast_textures", false);
        Ini.applyBundle(ini);
        doneMessage = tr("Equilibrado 540p restored: 540p, 30 fps, dynamic resolution, fast textures off.",
                "已恢复均衡 540p：540p、30 帧、动态分辨率，关闭快速纹理。",
                "Equilibrado 540p restaurado: 540p, 30 FPS, resolução dinâmica, texturas rápidas desligadas.");
    }

    // The picture filter's brightness, +20 for the dark 360p picture, back to 0 on the second press.
    private void brighten() {
        Ini ini = new Ini(data);
        int now = 0;
        try {
            now = Integer.parseInt(ini.get("color_brightness"));
        } catch (RuntimeException e) {
            now = 0;
        }
        int next = now > 0 ? 0 : 20;
        ini.set("color_brightness", next == 0 ? null : String.valueOf(next));
        doneMessage = tr("Brightness: " + (next == 0 ? "0" : "+20") + ".", "亮度：" + (next == 0 ? "0" : "+20") + "。", "Brilho: " + (next == 0 ? "0" : "+20") + ".");
    }

    // The driver pipeline cache and the warm-up records: the next start rebuilds both.
    private void clearPipelines() {
        new File(data, "pipelines.bin").delete();
        new File(data, "pipelines_estado.bin").delete();
        doneMessage = tr("Pipeline cache cleared: the next start rebuilds it.", "已清除管线缓存：下次启动会重新生成。", "Cache de pipelines limpo: a próxima inicialização reconstrói.");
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

    // Everything inside f (and f itself when self is true)
    private static void wipe(File f, boolean self) {
        File[] items = f.listFiles();
        if (items != null) for (File item : items) wipe(item, true);
        if (self) f.delete();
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
        return side(parent, label, false, click);
    }

    // A button; the active profile card is filled with the theme gradient (the mockup's active card)
    private Button side(LinearLayout parent, String label, boolean active, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(CREAM);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        if (active) {
            b.setTypeface(Typeface.DEFAULT_BOLD);
            b.setBackground(SettingsMenu.chamferActive(dp(1), dp(8)));
        } else {
            b.setBackground(states(BRONZE, LIT, 1, 6));
        }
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

    // A neon panel: dark fill, gradient border, cut corners (the mockups' panels, not rounded glass)
    private android.graphics.drawable.Drawable plate(int fill, int strokeDp, int radiusDp) {
        return SettingsMenu.chamfer(fill, dp(strokeDp), dp(SettingsMenu.chamferCutDp(radiusDp)));
    }

    // Plain, and lit while focused (a controller) or pressed
    private StateListDrawable states(int fill, int lit, int strokeDp, int radiusDp) {
        StateListDrawable s = new StateListDrawable();
        android.graphics.drawable.Drawable on = SettingsMenu.chamfer(lit, dp(strokeDp + 1),
                dp(SettingsMenu.chamferCutDp(radiusDp)));
        s.addState(new int[] {android.R.attr.state_pressed}, on);
        s.addState(new int[] {android.R.attr.state_focused}, on);
        s.addState(new int[0], plate(fill, strokeDp, radiusDp));
        return s;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
