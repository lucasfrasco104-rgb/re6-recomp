package io.github.iamwilmar.mhriseport;

import android.app.Activity;
import android.content.SharedPreferences;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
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

// The optimization screen, between the start screen (game and data folders chosen) and the game. It shows the state of a few
// switches of mhr.ini and what the port has cached in the data folder, and lets the user change or empty them before starting.
// The switches are written the way the settings menu writes them (Ini.setOn: on is a "name = 1" line, off removes the line and
// the old empty file), and the game reads them from the same file (most of them live, once a second; bc_astc and the base
// resolution at start-up):
//   - no_shadows: the shadow maps are not drawn (Graphics > Shadows). Drawing them doubles the draw calls, so it costs both the
//     GPU and the CPU: on a Mali-G57 MC2 the game falls to 15-22 fps with them on.
//   - bc_astc: on a GPU without BC textures (Mali), BC textures stored as ASTC instead of decompressed to RGBA8 on the CPU.
//     Less memory for the GPU, but every new texture is converted when it first appears: in the logs of this device the texture
//     work of a frame went from a few ms to 3-5 seconds with it on, so it is off in the Fluency profile.
//   - no_fsr: plain linear scaling to the screen instead of FSR 1. The scene is drawn at 640x360 but FSR (EASU + RCAS) works
//     on the whole screen (2290x1080 on this device): ten times the pixels of the scene.
//   - no_async_shaders: translate every shader where it is first used (a freeze once per new shader) instead of in the
//     background while the draws that need it are skipped for a few frames (objects missing for a moment).
//   - adpf_boost: the target of Android's performance hints is half the frame's period, so the system raises the CPU clocks
//     (native, perf_hint.cpp; hotter, more battery).
//   - no_af, no_motion_blur, no_lens_flare: anisotropic filtering, motion blur and lens flare off (less GPU work).
//   - fast_textures, no_readback_copies: shortcuts that save CPU (textures cached by handle; GPU results not returned to the
//     game). Turning them off is more accurate and costs frames.
//   - async_present: the frame is shown by a thread of its own (CPU relief, up to one frame late).
//   - 60fps: the 60 fps mode (the game's own cap is 30). The screen of this device is 60 Hz: 60, 30 and 20 fps are the caps
//     that pace evenly.
// "Fluency" is for a weak GPU: no shadows, no ASTC, aniso / motion blur / lens flare off, 60 fps mode (uncapped), fast textures
// kept. "Turbo" is Fluency plus adpf_boost. "Balanced" keeps the shadows on, ASTC on and 30 fps. Also, files in the data folder
// it can empty:
//   - pipeline_skip.txt: pipelines whose build killed the game earlier are skipped from the next start (their objects are not
//     drawn: missing limbs, faces). Deleting it makes the game try them all again.
//   - shaders/: the shader cache (what keeps new shaders from stuttering: not to be emptied without a reason).
//   - astc_cache/: the ASTC texture cache (the app's own storage, and the data folder's if astc_cache_in_data_folder is on).
// SetupActivity opens it as the last step before the game; with "manual" it was opened from the start screen's button and
// the main button just goes back.
public final class OptimizeActivity extends Activity {

    static final String PREFS = "optimize", HIDE = "hide_screen";

    private static final int WINE = 0xFF08101A, PANEL = 0xFF0C1622, LIT = 0xFF1D3A5C, BRONZE = 0xFF1A3352;
    private static final int EDGE = SettingsMenu.EDGE, GOLD = SettingsMenu.GOLD, CREAM = SettingsMenu.CREAM;
    private static final int DIM = 0xFF8FA2B8, GOOD = 0xFF8FD8A8;

    private boolean chinese, portuguese, manual, busy;
    private File data;
    private TextView report, status;
    private Button hideButton;
    private String doneMessage = "";

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        chinese = SettingsMenu.usesChinese(this);
        portuguese = !chinese && "pt".equals(Locale.getDefault().getLanguage());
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
        TextView intro = text(tr("Last step before the game. “Turbo” takes out what makes the game freeze and asks Android for more CPU clock.",
                "启动游戏前的最后一步。“极速”去掉导致卡顿的选项，并向安卓请求更高的 CPU 频率。",
                "Última etapa antes do jogo. “Turbo” tira o que faz o jogo travar e pede mais clock de CPU ao Android."), 14, CREAM, false);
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
        TextView notes = text(tr(
                "Turbo: Fluency plus a lower frame-time target for Android's performance hints, so the system raises the CPU clocks. Hotter and more battery; if the phone gets too hot, use Fluency.\n\n"
                        + "Fluency: no shadows, no ASTC, anisotropic filtering, motion blur and lens flare off, 60 fps mode (the game uses all the GPU and CPU it can). Keeps the fast-textures shortcut. Shadows draw the scene twice: on this GPU they bring the game down to 15-22 fps. ASTC converts each new texture when it first shows up and, in the logs, froze the game for seconds.\n\n"
                        + "Balanced: shadows on, textures as ASTC, 30 fps. Prettier, but heavier.\n\n"
                        + "FSR: smooths the 640x360 picture up to the whole screen, but it works on all of the screen's pixels (about ten times the scene's). Off is cheaper for the GPU and softer.\n\n"
                        + "Async shaders: on, a new shader is translated in the background and what needs it is not drawn for a few frames. Off, the game freezes for a moment once per new shader but nothing goes missing.\n\n"
                        + "CPU clock boost: the performance-hints target is half the frame's period.\n\n"
                        + "CPU shortcuts (fast textures, no GPU read-back): they save CPU. Off is more accurate but can cost frames.\n\n"
                        + "Async present: another thread shows the frame (CPU relief, up to one frame of delay).\n\n"
                        + "FPS: the screen is 60 Hz, so 60, 30 and 20 pace evenly; 40 or 25 stutter.\n\n"
                        + "Skipped pipelines: a pipeline whose build crashed the driver is skipped from then on, so its objects are not drawn (missing arms, faces). Clearing the list makes the game try them again.\n\n"
                        + "Shader cache: it is what keeps new shaders from stuttering. Clear it only if it is corrupt.\n\n"
                        + "ASTC cache: converted textures; rebuilt as needed.",
                "极速：流畅配置，并把性能提示的帧时间目标调低，让系统提高 CPU 频率。更烫、更费电；如果手机太烫，请改用流畅。\n\n"
                        + "流畅：关闭阴影、ASTC、各向异性过滤、动态模糊和镜头光晕，使用 60 帧模式（游戏会尽可能用满 GPU 和 CPU）。保留快速纹理捷径。阴影需要把场景绘制两次：在这块 GPU 上会把游戏拖到 15-22 帧。ASTC 会在每张新纹理首次出现时转换，日志显示会卡住游戏好几秒。\n\n"
                        + "均衡：开启阴影，纹理使用 ASTC，30 帧。画面更好，但更卡。\n\n"
                        + "FSR：把 640x360 的画面放大到整个屏幕，但它处理屏幕的所有像素（约为场景的十倍）。关闭对 GPU 更轻，但画面更柔和。\n\n"
                        + "异步着色器：开启时，新着色器在后台翻译，需要它的物体会有几帧不绘制。关闭时，每个新着色器会卡一下，但不会缺东西。\n\n"
                        + "CPU 频率提升：性能提示的目标为帧周期的一半。\n\n"
                        + "CPU 捷径（快速纹理、不回读 GPU）：节省 CPU。关闭更精确，但可能降低帧率。\n\n"
                        + "异步呈现：由另一个线程显示画面（减轻 CPU，最多延迟一帧）。\n\n"
                        + "帧率：屏幕为 60 Hz，所以 60、30、20 帧节奏均匀；40 或 25 帧会卡顿。\n\n"
                        + "跳过的管线：构建时让驱动崩溃的管线之后会被跳过，其模型不再绘制（缺手臂、缺脸）。清除列表后游戏会重新尝试。\n\n"
                        + "着色器缓存：它能避免新着色器造成卡顿。仅在缓存损坏时清除。\n\n"
                        + "ASTC 缓存：转换后的纹理，需要时会重新生成。",
                "Turbo: Fluidez mais um alvo de tempo de quadro menor nas pistas de desempenho do Android, para o sistema subir o clock da CPU. Esquenta mais e gasta mais bateria; se o celular esquentar demais, use a Fluidez.\n\n"
                        + "Fluidez: sem sombras, sem ASTC, anisotrópico, desfoque de movimento e lens flare desligados, modo 60 FPS (o jogo usa toda a GPU e CPU que puder). Mantém o atalho de texturas rápidas. As sombras desenham a cena duas vezes: nesta GPU derrubam o jogo para 15-22 FPS. O ASTC converte cada textura nova na primeira vez que ela aparece e, nos logs, travou o jogo por segundos.\n\n"
                        + "Equilibrado: sombras ligadas, texturas em ASTC, 30 FPS. Mais bonito, mas mais pesado.\n\n"
                        + "FSR: suaviza a imagem de 640x360 até a tela inteira, mas trabalha em todos os pixels da tela (cerca de dez vezes os da cena). Desligado, a GPU gasta menos e a imagem fica mais mole.\n\n"
                        + "Shaders assíncronos: ligado, um shader novo é traduzido em segundo plano e o que depende dele não é desenhado por alguns quadros. Desligado, o jogo trava um instante a cada shader novo, mas nada some.\n\n"
                        + "Boost de clock da CPU: o alvo das pistas de desempenho passa a ser metade do período do quadro.\n\n"
                        + "Atalhos de CPU (texturas rápidas, sem leitura de volta da GPU): poupam CPU. Desligados ficam mais precisos, mas podem custar FPS.\n\n"
                        + "Apresentação assíncrona: outra thread mostra o quadro (alívio de CPU, até um quadro de atraso).\n\n"
                        + "FPS: a tela é de 60 Hz, então 60, 30 e 20 têm ritmo uniforme; 40 ou 25 engasgam.\n\n"
                        + "Pipelines ignorados: um pipeline cuja compilação travou o driver passa a ser pulado, então os objetos dele não são desenhados (sem braço, sem rosto). Limpar a lista faz o jogo tentar de novo.\n\n"
                        + "Cache de shaders: é ele que evita travadas com shaders novos. Limpe só se estiver corrompido.\n\n"
                        + "Cache ASTC: texturas convertidas; é refeito quando preciso."), 13, DIM, false);
        notes.setLineSpacing(dp(2), 1);
        left.addView(notes);
        body.addView(left, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        // right: the actions
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setPadding(dp(14), 0, 0, 0);
        body.addView(right, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        if (data != null) {
            side(right, tr("Turbo (max performance)", "极速（最高性能）", "Turbo (máximo desempenho)"), v ->
                    work(() -> doneMessage, this::turbo));
            side(right, tr("Fluency (cooler)", "流畅（更凉）", "Fluidez (mais fria)"), v ->
                    work(() -> doneMessage, this::fluency));
            side(right, tr("Balanced (prettier, heavier)", "均衡（更好看，更卡）", "Equilibrado (mais bonito, mais pesado)"), v ->
                    work(() -> doneMessage, this::balanced));
            side(right, tr("Shadows: on / off", "阴影：开 / 关", "Sombras: ligar / desligar"), v ->
                    work(() -> doneMessage, () -> flip("no_shadows", true, "Shadows", "阴影", "Sombras")));
            side(right, tr("Textures as ASTC: on / off", "ASTC 纹理：开 / 关", "Texturas em ASTC: ligar / desligar"), v ->
                    work(() -> doneMessage, () -> flip("bc_astc", false, "Textures as ASTC", "ASTC 纹理", "Texturas em ASTC")));
            side(right, tr("FSR upscaling: on / off", "FSR 放大：开 / 关", "FSR: ligar / desligar"), v ->
                    work(() -> doneMessage, () -> flip("no_fsr", true, "FSR", "FSR", "FSR")));
            side(right, tr("Async shaders: on / off", "异步着色器：开 / 关", "Shaders assíncronos: ligar / desligar"), v ->
                    work(() -> doneMessage, () -> flip("no_async_shaders", true, "Async shaders", "异步着色器", "Shaders assíncronos")));
            side(right, tr("CPU clock boost: on / off", "CPU 频率提升：开 / 关", "Boost de clock da CPU: ligar / desligar"), v ->
                    work(() -> doneMessage, () -> flip("adpf_boost", false, "CPU clock boost", "CPU 频率提升", "Boost de clock da CPU")));
            side(right, tr("CPU shortcuts: on / off", "CPU 捷径：开 / 关", "Atalhos de CPU: ligar / desligar"), v ->
                    work(() -> doneMessage, this::shortcuts));
            side(right, tr("Async present: on / off", "异步呈现：开 / 关", "Apresentação assíncrona: ligar / desligar"), v ->
                    work(() -> doneMessage, () -> flip("async_present", false, "Async present", "异步呈现", "Apresentação assíncrona")));
            side(right, tr("FPS mode: 30 / 60", "帧率模式：30 / 60", "Modo de FPS: 30 / 60"), v ->
                    work(() -> doneMessage, () -> flip("60fps", false, "60 fps mode", "60 帧模式", "Modo 60 FPS")));
            side(right, tr("Clear skipped pipelines", "清除跳过的管线列表", "Limpar pipelines ignorados"), v ->
                    work(tr("Skipped list cleared.", "已清除跳过列表。", "Lista de ignorados limpa."), () -> new File(data, "pipeline_skip.txt").delete()));
            side(right, tr("Clear shader cache", "清除着色器缓存", "Limpar cache de shaders"), v ->
                    work(tr("Shader cache cleared.", "已清除着色器缓存。", "Cache de shaders limpo."), () -> wipe(new File(data, "shaders"), false)));
            side(right, tr("Clear ASTC cache", "清除 ASTC 缓存", "Limpar cache ASTC"), v ->
                    work(tr("ASTC cache cleared.", "已清除 ASTC 缓存。", "Cache ASTC limpo."), () -> {
                        wipe(new File(getFilesDir(), "astc_cache"), false);
                        wipe(new File(data, "astc_cache"), false);
                    }));
        }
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
        main.setText(manual ? tr("Back", "返回", "Voltar") : tr("Start game", "启动游戏", "Iniciar jogo"));
        main.setTextColor(GOLD);
        main.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        main.setTypeface(Typeface.DEFAULT_BOLD);
        main.setBackground(states(BRONZE, LIT, 2, 6));
        main.setPadding(dp(24), 0, dp(24), 0);
        main.setOnClickListener(v -> {
            if (busy) return;
            if (manual) finish();
            else launch();
        });
        buttons.addView(main, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(46)));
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
            long astc = size(new File(getFilesDir(), "astc_cache")) + size(new File(data, "astc_cache"));
            int skipped = countLines(new File(data, "pipeline_skip.txt"));
            Ini ini = new Ini(data);
            String s = tr("mhr.ini", "mhr.ini", "mhr.ini") + "\n"
                    + line(tr("Shadows", "阴影", "Sombras"), !ini.on("no_shadows"))
                    + line(tr("Textures as ASTC", "ASTC 纹理", "Texturas ASTC"), ini.on("bc_astc"))
                    + line(tr("FSR upscaling", "FSR 放大", "FSR"), !ini.on("no_fsr"))
                    + line(tr("Async shaders", "异步着色器", "Shaders assíncronos"), !ini.on("no_async_shaders"))
                    + line(tr("CPU clock boost", "CPU 频率提升", "Boost de clock CPU"), ini.on("adpf_boost"))
                    + line(tr("Fast textures", "快速纹理", "Texturas rápidas"), ini.on("fast_textures"))
                    + line(tr("No GPU read-back", "不回读 GPU", "Sem leitura GPU"), ini.on("no_readback_copies"))
                    + line(tr("Async present", "异步呈现", "Apres. assíncrona"), ini.on("async_present"))
                    + line(tr("Aniso off", "关各向异性", "Anisotrópico off"), ini.on("no_af"))
                    + line(tr("Motion blur off", "关动态模糊", "Desfoque off"), ini.on("no_motion_blur"))
                    + line(tr("Lens flare off", "关镜头光晕", "Lens flare off"), ini.on("no_lens_flare"))
                    + line(tr("60 fps mode", "60 帧模式", "Modo 60 FPS"), ini.on("60fps"))
                    + "\n"
                    + tr("Skipped pipelines: ", "跳过的管线：", "Pipelines ignorados: ") + skipped + "\n"
                    + tr("Shader cache: ", "着色器缓存：", "Cache de shaders: ") + human(shaders) + "\n"
                    + tr("ASTC cache: ", "ASTC 缓存：", "Cache ASTC: ") + human(astc);
            runOnUiThread(() -> report.setText(s));
        }, "OptimizeScan").start();
    }

    private String line(String label, boolean on) {
        return (on ? "✓ " : "✗ ") + label + "\n";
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
                say(done.get(), GOOD);
                refresh();
            });
        }, "Optimize").start();
    }

    // Turbo: Fluency, and the performance hints asking for more CPU clock.
    private void turbo() {
        fluency();
        new Ini(data).setOn("adpf_boost", true);
        doneMessage = tr("Turbo profile applied.", "已应用极速配置。", "Perfil turbo aplicado.");
    }

    // Fluency: for a weak GPU. No shadows, no ASTC, aniso / motion blur / lens flare off, 60 fps mode (uncapped), fast textures kept.
    private void fluency() {
        Ini ini = new Ini(data);
        ini.setOn("no_shadows", true);
        ini.setOn("bc_astc", false);
        ini.setOn("no_af", true);
        ini.setOn("no_motion_blur", true);
        ini.setOn("no_lens_flare", true);
        ini.setOn("60fps", true);
        ini.setOn("fast_textures", true);
        ini.setOn("adpf_boost", false);
        doneMessage = tr("Fluency profile applied.", "已应用流畅配置。", "Perfil de fluidez aplicado.");
    }

    // The balanced set: shadows on, ASTC, aniso / motion blur / lens flare off, the game's own 30 fps, fast textures kept.
    private void balanced() {
        Ini ini = new Ini(data);
        ini.setOn("no_shadows", false);
        ini.setOn("bc_astc", true);
        ini.setOn("no_af", true);
        ini.setOn("no_motion_blur", true);
        ini.setOn("no_lens_flare", true);
        ini.setOn("60fps", false);
        ini.setOn("fast_textures", true);
        ini.setOn("adpf_boost", false);
        doneMessage = tr("Balanced profile applied.", "已应用均衡配置。", "Perfil equilibrado aplicado.");
    }

    // One switch flipped. invert: the switch is the opposite of what the button names (no_shadows against Shadows).
    private void flip(String name, boolean invert, String en, String zh, String pt) {
        Ini ini = new Ini(data);
        boolean now = !ini.on(name);
        ini.setOn(name, now);
        boolean shown = invert != now;
        doneMessage = tr(en + (shown ? ": on" : ": off"), zh + (shown ? "：开" : "：关"), pt + (shown ? ": ligado" : ": desligado"));
    }

    // The two CPU-saving shortcuts together: both on unless both already are.
    private void shortcuts() {
        Ini ini = new Ini(data);
        boolean now = !(ini.on("fast_textures") && ini.on("no_readback_copies"));
        ini.setOn("fast_textures", now);
        ini.setOn("no_readback_copies", now);
        doneMessage = tr("CPU shortcuts" + (now ? ": on" : ": off"), "CPU 捷径" + (now ? "：开" : "：关"),
                "Atalhos de CPU" + (now ? ": ligados" : ": desligados"));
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
