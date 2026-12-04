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

// The optimization screen, between the start screen (game and data folders chosen) and the game. It shows what the port has
// cached in the data folder and lets the user empty it before starting:
//   - pipeline_skip.txt: pipelines whose build killed the game earlier are skipped from the next start (their objects are not
//     drawn: missing limbs, faces). Deleting it makes the game try them all again.
//   - shaders/: the shader cache.
//   - astc_cache/: the ASTC texture cache (the app's own storage, and the data folder's if astc_cache_in_data_folder is on).
// The game itself (libnier.so) is untouched; this only deletes files before it reads them at start-up.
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
        TextView intro = text(tr("Last step before the game. Clear old caches if the game shows missing parts or stutters.",
                "启动游戏前的最后一步。如果游戏出现模型缺失或卡顿，可以先清理旧缓存。",
                "Última etapa antes do jogo. Limpe os caches antigos se o jogo mostrar partes faltando ou travar."), 14, CREAM, false);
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

        // left: what is cached, and what each thing is
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setBackground(plate(PANEL, 2, 6));
        left.setPadding(dp(14), dp(10), dp(14), dp(10));
        left.addView(text(tr("CACHES", "缓存", "CACHES"), 13, GOLD, true));
        report = text(data == null ? tr("No data folder chosen yet.", "尚未选择数据文件夹。", "Nenhuma pasta de dados escolhida ainda.") : "…",
                14, CREAM, false);
        report.setTypeface(Typeface.MONOSPACE);
        report.setPadding(0, dp(6), 0, dp(6));
        left.addView(report);
        TextView notes = text(tr(
                "Skipped pipelines: a pipeline whose build crashed the driver is skipped from then on, so its objects are not drawn (missing arms, faces). Clearing the list makes the game try them again.\n\n"
                        + "Shader cache: rebuilt while you play; clearing it fixes a corrupt cache but the first minutes will stutter.\n\n"
                        + "ASTC cache: converted textures; rebuilt as needed.",
                "跳过的管线：构建时让驱动崩溃的管线之后会被跳过，其模型不再绘制（缺手臂、缺脸）。清除列表后游戏会重新尝试。\n\n"
                        + "着色器缓存：游戏过程中会重新生成；清除可修复损坏的缓存，但开始几分钟会卡顿。\n\n"
                        + "ASTC 缓存：转换后的纹理，需要时会重新生成。",
                "Pipelines ignorados: um pipeline cuja compilação travou o driver passa a ser pulado, então os objetos dele não são desenhados (sem braço, sem rosto). Limpar a lista faz o jogo tentar de novo.\n\n"
                        + "Cache de shaders: é refeito enquanto você joga; limpar resolve cache corrompido, mas os primeiros minutos terão travadas.\n\n"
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
            String s = tr("Skipped pipelines  ", "跳过的管线  ", "Pipelines ignorados  ") + skipped + "\n"
                    + tr("Shader cache       ", "着色器缓存  ", "Cache de shaders    ") + human(shaders) + "\n"
                    + tr("ASTC cache         ", "ASTC 缓存  ", "Cache ASTC         ") + human(astc);
            runOnUiThread(() -> report.setText(s));
        }, "OptimizeScan").start();
    }

    private void work(String done, Runnable job) {
        if (busy) return;
        busy = true;
        say(tr("Working…", "处理中…", "Trabalhando…"), GOLD);
        new Thread(() -> {
            try {
                job.run();
            } catch (RuntimeException e) {
                // whatever couldn't be deleted stays; the sizes show it
            }
            runOnUiThread(() -> {
                busy = false;
                say(done, GOOD);
                refresh();
            });
        }, "Optimize").start();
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
