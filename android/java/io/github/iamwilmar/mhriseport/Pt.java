package io.github.iamwilmar.mhriseport;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

// Brazilian Portuguese for the text that goes through the screens' tr(english, simplifiedChinese) helpers. tools/portuguese.py,
// run by tools/build_apk.sh on a copy of the sources, makes those helpers call Pt.tr(english) and writes the dictionary
// (English -> Portuguese pairs) to assets/pt_br.json; a text without an entry stays in English.
// The language is a choice in the language pickers ("Português"), kept in the "optimize" preferences; until one is made,
// it is Portuguese when the phone's language is. Chinese (SettingsMenu.usesChinese) keeps priority where it is on.
final class Pt {
    private static final String PREFS = "optimize", KEY = "lang", ASSET = "pt_br.json";

    private static volatile boolean ready, on;
    private static volatile Map<String, String> words = Collections.emptyMap();

    private Pt() {}

    // Reads the choice (once); called wherever the language is asked for (SettingsMenu.usesChinese)
    static void init(Context context) {
        if (ready) return;
        synchronized (Pt.class) {
            if (ready) return;
            String saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null);
            on = saved != null ? "pt".equals(saved) : "pt".equals(Locale.getDefault().getLanguage());
            if (on) load(context);
            ready = true;
        }
    }

    static boolean on(Context context) {
        init(context);
        return on;
    }

    // Without a Context: what init() found
    static boolean isOn() {
        return on;
    }

    static void set(Context context, boolean portuguese) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, portuguese ? "pt" : "en").apply();
        synchronized (Pt.class) {
            on = portuguese;
            if (portuguese && words.isEmpty()) load(context);
            ready = true;
        }
    }

    static String tr(String english) {
        if (!on) return english;
        String portuguese = words.get(english);
        return portuguese != null ? portuguese : english;
    }

    private static void load(Context context) {
        try (InputStream in = context.getAssets().open(ASSET)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[16384];
            for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
            JSONArray pairs = new JSONArray(new String(out.toByteArray(), StandardCharsets.UTF_8));
            Map<String, String> map = new HashMap<>(pairs.length() * 2);
            for (int i = 0; i < pairs.length(); i++) {
                JSONArray pair = pairs.getJSONArray(i);
                map.put(pair.getString(0), pair.getString(1));
            }
            words = map;
        } catch (IOException | JSONException | RuntimeException e) {
            // no dictionary: English
        }
    }
}
