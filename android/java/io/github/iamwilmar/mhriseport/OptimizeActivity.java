package io.github.iamwilmar.mhriseport;

import android.app.Activity;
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
    private static final int WINE = 0xFF07070D, PANEL = 0xF20C0C18, LIT = 0xFF2A1F4D, BRONZE = 0xFF1A1030;
    private static final int EDGE = SettingsMenu.EDGE, GOLD = SettingsMenu.GOLD, CREAM = SettingsMenu.CREAM;
    private static final int DIM = 0xFF9A93B8, GOOD = 0xFF22D3EE;

    private boolean chinese, portuguese, manual, busy, maliGpu, rebuildAfterWork;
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
        TextView title = text(tr("OPTIMIZATION", "优化", "OTIMIZAÇÃO"), 30, CREAM, true);
        title.setGravity(Gravity.CENTER);
        title.setLetterSpacing(0.12f);
        title.setShadowLayer(dp(6), 0, 0, GOLD);
        top.addView(title);
        TextView style = text(tr("NEON BIOHAZARD • TACTICAL MODE", "霓虹生化 • 战术模式", "NEON BIOHAZARD • MODO TÁTICO"), 13, GOLD, true);
        style.setGravity(Gravity.CENTER);
        style.setLetterSpacing(0.2f);
        style.setPadding(0, dp(2), 0, 0);
        top.addView(style);
        TextView intro = text(tr("Last step before the game. “Equilibrado Mali” is the profile for this GPU: 30 fps, because 60 fps needs 16.6 ms a frame and this GPU takes about 35 ms.",
                "启动游戏前的最后一步。“Mali 均衡”是这块 GPU 的配置：30 帧，因为 60 帧每帧需要 16.6 毫秒，而这块 GPU 需要约 35 毫秒。",
                "Última etapa antes do jogo. “Equilibrado Mali” é o perfil desta GPU: 30 FPS, porque 60 FPS precisa de 16,6 ms por quadro e esta GPU leva cerca de 35 ms."), 14, CREAM, false);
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
                "Equilibrado Mali (30 FPS) (recommended on this GPU): 30 fps, dynamic resolution (the load steps down to 0.75x/0.50x when the frame rate stays low), GPU texture unswizzle, 128 MB vertex cache, a per-frame texture upload budget, and pipeline warm-up back on. 60 fps is not offered on a Mali-G57: the log shows 25 fps average and 1% low of 9-15 at 60 fps on.\n\n"
                        + "Equilibrado 540p: the middle step between Toaster 360p and 720p, with fast textures off, so the picture is sharper and darker areas grain less. The dark, grainy look of Toaster is mostly the 360p upscaled to a wide screen, with fast textures and no shadows or filtering — it is the cost of the frame rate, not a bug in the game.\n\n"
                        + "Torradeira (360p): the plain low-end preset — 360p, no shadows, fast textures, 30 fps — now also with dynamic resolution, GPU texture unswizzle, 128 MB vertex cache, a per-frame texture upload budget and pipeline warm-up on. They are on by default; the Dynamic FPS button below turns the governor off. Equilibrado Mali is the same, plus single-thread pipelines off so warm-up can run. It is what the settings menu's Toaster switch does.\n\n"
                        + "Original: no shadows, fast textures, no GPU read-back, 30 fps; the optimization bundle (dynamic resolution, GPU unswizzle, 128 MB vertex cache, upload budget, warm-up) on by default. In the logs, textures as ASTC froze the game for seconds and the CPU clock boost overheated the phone.\n\n"
                        + "Shadows: they draw the scene twice, so they cost both the GPU and the CPU (15-22 fps on this GPU).\n\n"
                        + "Dynamic resolution: when the frame rate stays below 25 for 5 seconds the load steps down to 0.75x (30 fps cap), and to 0.50x (shadows off) below 20; it only steps back up above 28 for 10 seconds. Heat steps it down the same way. RE6 has no live resolution control (its render size is fixed at start, unlike MH Rise), so this steps the render load instead — the resolution itself is chosen by the profile, for the next start.\n\n"
                        + "Brighten (Toaster): picture brightness +20, for the dark 360p picture. It does not fix the grain, it only lifts the blacks.\n\n"
                        + "Skipped pipelines: a pipeline whose build crashed the driver is skipped from then on, so its objects are not drawn (missing arms, faces). Clearing the list makes the game try them again.\n\n"
                        + "Shader cache: it is what keeps new shaders from stuttering. Clear it only if it is corrupt. Pipeline cache: the driver cache (~67 MB) is saved in the background, at most every 10 min on Mali; clearing it only makes the next start rebuild it.",
                "Mali 均衡（30 帧）（这块 GPU 推荐）：30 帧、动态分辨率（帧率持续偏低时负载降至 0.75 倍/0.50 倍），GPU 纹理解包，128 MB 顶点缓存、每帧纹理上传上限，并重新开启管线预热。Mali-G57 上不提供 60 帧：日志显示平均 25 帧，1% 最低帧为 9-15。\n\n"
                        + "均衡 540p：360p 与 720p 之间的中间档，关闭快速纹理，画面更清晰，暗部颗粒更少。极低模式画面发暗、有颗粒，主要是 360p 放大到宽屏、快速纹理且无阴影和滤波造成的，是帧率的代价，不是游戏本身的问题。\n\n"
                        + "极低（360p）：纯粹的低配预设——360p、无阴影、快速纹理、30 帧，如今也开启动态分辨率、GPU 解包、128 MB 顶点缓存、每帧纹理上传上限和管线预热。这些默认开启；下面的动态帧率按钮可以关闭调节器。Mali 均衡与之相同，另有关闭单线程管线以便预热运行。与设置菜单里的极低开关相同。\n\n"
                        + "原始：关闭阴影，快速纹理，不回读 GPU，30 帧；优化套件（动态分辨率、GPU 解包、128 MB 顶点缓存、上传上限、预热）默认开启。日志显示，ASTC 纹理会让游戏卡住好几秒，CPU 频率提升会让手机过热。\n\n"
                        + "阴影：会把场景绘制两次，因此 GPU 和 CPU 都会受影响（这块 GPU 上为 15-22 帧）。\n\n"
                        + "动态分辨率：帧率持续 5 秒低于 25 时负载降至 0.75 倍（限制 30 帧），低于 20 时降至 0.50 倍（关闭阴影）；只有高于 28 持续 10 秒才回升。过热时同样会降低。RE6 没有实时分辨率控制（渲染尺寸在启动时固定，与 MH Rise 不同），所以这里降低的是渲染负载，分辨率由配置决定，下次启动生效。\n\n"
                        + "提亮（极低）：画面亮度 +20，适合发暗的 360p 画面。不能消除颗粒，只能提亮暗部。\n\n"
                        + "跳过的管线：构建时让驱动崩溃的管线之后会被跳过，其模型不再绘制（缺手臂、缺脸）。清除列表后游戏会重新尝试。\n\n"
                        + "着色器缓存：它能避免新着色器造成卡顿。仅在缓存损坏时清除。管线缓存：驱动缓存（约 67 MB）在后台保存，Mali 上最多每 10 分钟一次；清除后下次启动会重新生成。",
                "Equilibrado Mali (30 FPS) (recomendado nesta GPU): 30 FPS, resolução dinâmica (a carga cai para 0,75x/0,5x quando o FPS fica baixo), unswizzle de texturas na GPU, cache de vértices de 128 MB, limite de upload de texturas por quadro, e pré-aquecimento de pipelines de volta. 60 FPS não é oferecido num Mali-G57: o log mostra média de 25 FPS e 1% low de 9-15 com 60 FPS ligado.\n\n"
                        + "Equilibrado 540p: o meio-termo entre Torradeira 360p e 720p, com texturas rápidas desligadas, então a imagem fica mais nítida e as áreas escuras granuladas diminuem. O visual escuro e granulado da Torradeira é, em grande parte, o 360p ampliado para a tela larga, com texturas rápidas e sem sombras nem filtragem — é o custo do FPS, não um bug do jogo.\n\n"
                        + "Torradeira (360p): o preset simples de baixo desempenho — 360p, sem sombras, texturas rápidas, 30 FPS — agora também com resolução dinâmica, unswizzle na GPU, cache de vértices de 128 MB, limite de upload de texturas por quadro e pré-aquecimento de pipelines ligado. Eles ficam ligados por padrão; o botão de FPS dinâmico abaixo desliga o governador. Equilibrado Mali é o mesmo, mais o single-thread de pipelines desligado para o pré-aquecimento rodar. É o mesmo que o interruptor Torradeira do menu de configurações.\n\n"
                        + "Original: sem sombras, texturas rápidas, sem leitura de volta da GPU, 30 FPS; o conjunto de otimização (resolução dinâmica, unswizzle na GPU, cache de vértices de 128 MB, limite de upload, pré-aquecimento) ligado por padrão. Nos logs, texturas em ASTC travaram o jogo por segundos e o boost de clock da CPU esquentou o celular.\n\n"
                        + "Sombras: desenham a cena duas vezes, então pesam na GPU e na CPU (15-22 FPS nesta GPU).\n\n"
                        + "Resolução dinâmica: quando o FPS fica abaixo de 25 por 5 segundos a carga cai para 0,75x (trava em 30 FPS), e para 0,5x (sombras desligadas) abaixo de 20; só volta a subir acima de 28 por 10 segundos. O calor faz cair do mesmo jeito. O RE6 não tem controle de resolução ao vivo (o tamanho da renderização é fixado na inicialização, diferente do MH Rise), então isto reduz a carga de renderização — a resolução em si é escolhida pelo perfil, para a próxima inicialização.\n\n"
                        + "Clarear (Torradeira): brilho da imagem +20, para a imagem escura do 360p. Não tira o granulado, só levanta os pretos.\n\n"
                        + "Pipelines ignorados: um pipeline cuja compilação travou o driver passa a ser pulado, então os objetos dele não são desenhados (sem braço, sem rosto). Limpar a lista faz o jogo tentar de novo.\n\n"
                        + "Cache de shaders: é ele que evita travadas com shaders novos. Limpe só se estiver corrompido. Cache de pipelines: a cache do driver (~67 MB) é salva em segundo plano, no máximo a cada 10 min no Mali; limpar só faz a próxima inicialização reconstruir."), 13, DIM, false);
        notes.setLineSpacing(dp(2), 1);
        left.addView(notes);
        body.addView(left, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        // right: the actions, in sections
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setPadding(dp(14), 0, 0, 0);
        body.addView(right, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        if (data != null) {
            // The profile now, so the active card can be filled with the theme gradient (the mockup's
            // active card). The opt_profile marker is written by the profile buttons below; an old ini
            // without it shows no card filled, and the STATUS panel still names the profile.
            String currentProfile = new Ini(data).get("opt_profile");
            heading(right, tr("PROFILE", "配置", "PERFIL"));
            side(right, tr("Equilibrado Mali (30 FPS)", "Mali 均衡（30 帧）", "Equilibrado Mali (30 FPS)"),
                    "mali".equals(currentProfile), v -> {
                        rebuildAfterWork = true;
                        work(() -> doneMessage, this::mali);
                    });
            side(right, tr("Torradeira (360p)", "极低（360p）", "Torradeira (360p)"),
                    "torradeira".equals(currentProfile), v -> {
                        rebuildAfterWork = true;
                        work(() -> doneMessage, this::torradeira);
                    });
            side(right, tr("Equilibrado 540p", "均衡 540p", "Equilibrado 540p"),
                    "540p".equals(currentProfile), v -> {
                        rebuildAfterWork = true;
                        work(() -> doneMessage, this::balanced540);
                    });
            side(right, tr("Original", "原始", "Original"),
                    "original".equals(currentProfile), v -> {
                        rebuildAfterWork = true;
                        work(() -> doneMessage, this::original);
                    });
            heading(right, tr("GRAPHICS", "画面", "GRÁFICOS"));
            side(right, tr("Shadows: on / off", "阴影：开 / 关", "Sombras: ligar / desligar"), v ->
                    work(() -> doneMessage, () -> flip("no_shadows", true, "Shadows", "阴影", "Sombras")));
            if (maliGpu) {
                side(right, tr("FPS: 30 locked (Mali)", "帧率：30 已锁定（Mali）", "FPS: 30 travado (Mali)"), v ->
                        say(tr("60 fps is not offered on this GPU: the log shows 25 fps average, GPU about 35 ms a frame, and 1% low of 9-15. The dynamic FPS governor does the 60 -> 30 step live instead.",
                                "这块 GPU 上不提供 60 帧：日志显示平均 25 帧，GPU 每帧约 35 毫秒，1% 最低帧为 9-15。动态帧率调节会在运行时完成 60 到 30 的切换。",
                                "60 FPS não é oferecido nesta GPU: o log mostra média de 25 FPS, GPU com cerca de 35 ms por quadro, e 1% low de 9-15. O governador dinâmico de FPS faz a troca de 60 para 30 ao vivo."), GOLD));
            } else {
                side(right, tr("FPS mode: 30 / 60", "帧率模式：30 / 60", "Modo de FPS: 30 / 60"), v ->
                        work(() -> doneMessage, () -> flip("60fps", false, "60 fps mode", "60 帧模式", "Modo 60 FPS")));
            }
            side(right, tr("Dynamic FPS: on / off", "动态帧率：开 / 关", "FPS dinâmico: ligar / desligar"), v ->
                    work(() -> doneMessage, () -> flip("dynres_re6", false, "Dynamic FPS", "动态帧率", "FPS dinâmico")));
            side(right, tr("Brighten (Toaster): on / off", "提亮（极低）：开 / 关", "Clarear (Torradeira): ligar / desligar"), v ->
                    work(() -> doneMessage, this::brighten));
            heading(right, tr("MAINTENANCE", "维护", "MANUTENÇÃO"));
            side(right, tr("Clear skipped pipelines", "清除跳过的管线列表", "Limpar pipelines ignorados"), v ->
                    work(tr("Skipped list cleared.", "已清除跳过列表。", "Lista de ignorados limpa."), () -> new File(data, "pipeline_skip.txt").delete()));
            side(right, tr("Clear shader cache", "清除着色器缓存", "Limpar cache de shaders"), v ->
                    work(tr("Shader cache cleared.", "已清除着色器缓存。", "Cache de shaders limpo."), () -> wipe(new File(data, "shaders"), false)));
            side(right, tr("Clear pipeline cache", "清除管线缓存", "Limpar cache de pipelines"), v ->
                    work(tr("Pipeline cache cleared.", "已清除管线缓存。", "Cache de pipelines limpo."), this::clearPipelines));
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
        main.setTextColor(CREAM);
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
        // The biohazard watermark behind everything, like the mockup's big emblem between the panels
        android.widget.FrameLayout frame = new android.widget.FrameLayout(this);
        frame.setBackgroundColor(WINE);
        TextView mark = text("\u2623\uFE0E", 220, 0xFF14102A, true);
        mark.setGravity(Gravity.CENTER);
        frame.addView(mark, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
        whole.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        frame.addView(whole);
        setContentView(frame);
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
            // The profile, from the opt_profile marker when there is one (applyOptProfile / the
            // profile buttons write it). Old inis without the marker fall back to the switch
            // inference below — the profiles share one bundle now and differ only in resolution,
            // frame-rate cap and Torradeira's visual cuts, so: Torradeira is low-end 2 + 360p;
            // Mali is low-end 1 + 540p + 30 fps + the bundle and no visual cuts; balanced 540p
            // is 540p + 30 fps with no shadows and fast textures off; anything else is Original.
            String profile = ini.get("opt_profile");
            boolean mali = "mali".equals(profile);
            boolean torradeira = "torradeira".equals(profile);
            boolean balanced = "540p".equals(profile);
            boolean original = "original".equals(profile);
            if (profile == null) {
                mali = "1".equals(ini.get("low_end")) && ini.on("resolution_540") && !ini.on("resolution_360")
                        && ini.on("fps_30") && !ini.on("fast_textures") && !ini.on("no_shadows")
                        && ini.on("dynres_re6") && ini.on("gpu_unswizzle") && ini.on("vertex_cache_128")
                        && !ini.on("single_thread_pipelines");
                torradeira = "2".equals(ini.get("low_end")) && ini.on("resolution_360") && !mali;
                balanced = ini.on("resolution_540") && !ini.on("resolution_360") && ini.on("no_shadows")
                        && !ini.on("60fps") && ini.on("fps_30") && !ini.on("fast_textures") && ini.on("dynres_re6");
                original = ini.get("low_end") == null && ini.on("dynres_re6") && ini.on("gpu_unswizzle")
                        && ini.on("vertex_cache_128") && ini.on("upload_budget") && ini.on("warmup_on_load")
                        && !ini.on("single_thread_pipelines");
            }
            SpannableStringBuilder b = new SpannableStringBuilder();
            append(b, tr("Profile: ", "配置：", "Perfil: ") + (mali ? tr("Equilibrado Mali (30 FPS)", "Mali 均衡（30 帧）", "Equilibrado Mali (30 FPS)")
                    : torradeira ? tr("Torradeira (360p)", "极低（360p）", "Torradeira (360p)")
                    : balanced ? tr("Equilibrado 540p", "均衡 540p", "Equilibrado 540p")
                    : original ? tr("Original", "原始", "Original")
                    : tr("custom", "自定义", "personalizado")) + "\n\n", GOLD);
            check(b, tr("Shadows", "阴影", "Sombras"), !ini.on("no_shadows"));
            check(b, tr("60 fps mode", "60 帧模式", "Modo 60 FPS"), ini.on("60fps"));
            check(b, tr("30 fps mode", "30 帧模式", "Modo 30 FPS"), ini.on("fps_30"));
            check(b, tr("Fast textures", "快速纹理", "Texturas rápidas"), ini.on("fast_textures"));
            check(b, tr("No GPU read-back", "不回读 GPU", "Sem leitura GPU"), ini.on("no_readback_copies"));
            check(b, tr("Textures as ASTC", "ASTC 纹理", "Texturas ASTC"), ini.on("bc_astc"));
            check(b, tr("Dynamic FPS", "动态帧率", "FPS dinâmico"), ini.on("dynres_re6"));
            check(b, tr("GPU texture unswizzle", "GPU 纹理解包", "Unswizzle na GPU"), ini.on("gpu_unswizzle"));
            check(b, tr("128 MB vertex cache", "128 MB 顶点缓存", "Cache de vértices 128 MB"), ini.on("vertex_cache_128"));
            check(b, tr("Resolution 540p", "540p 分辨率", "Resolução 540p"), ini.on("resolution_540"));
            String brightness = ini.get("color_brightness");
            append(b, tr("Brightness: ", "亮度：", "Brilho: ") + (brightness == null ? "0" : brightness) + "\n", CREAM);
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
        ini.setOn("60fps", false);
        ini.setOn("fps_30", true);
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
        ini.setOn("60fps", false);
        ini.setOn("fps_30", true);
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
        ini.setOn("60fps", false);
        ini.setOn("fps_30", true);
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
