#!/usr/bin/env python3
"""Brazilian Portuguese for the settings menu, the setup screens and the touch-control editor.

Run by tools/build_apk.sh on a COPY of android/java (never on the sources in the repository):

    portuguese.py <copy of android/java> <assets dir> <tools/pt_br.json>

The app's text goes through one small helper per screen, tr(english, simplifiedChinese). This script:
  1. builds the dictionary English -> Portuguese: the settings menu's strings are matched by their position in the file
     (the table carries a SHA-1 of the English list, so a changed menu is never translated out of place) and the other
     screens' strings by their English text;
  2. writes it to <assets dir>/pt_br.json, which Pt.java reads at run time;
  3. points those helpers at Pt (Pt.tr(english)) and adds Portuguese to the language pickers.
A step that doesn't find what it expects is skipped with a warning: the build never fails because of this script, and
the app falls back to English.
"""
import hashlib
import json
import pathlib
import re
import sys


def parse_string(s, i):
    """The Java string literal starting at s[i] == '"': (its value, the index after it)."""
    i += 1
    out = []
    escapes = {"n": "\n", "t": "\t", '"': '"', "\\": "\\", "'": "'", "r": "\r"}
    while s[i] != '"':
        if s[i] == "\\":
            c = s[i + 1]
            if c == "u":
                out.append(chr(int(s[i + 2:i + 6], 16)))
                i += 6
                continue
            out.append(escapes.get(c, c))
            i += 2
            continue
        out.append(s[i])
        i += 1
    return "".join(out), i + 1


def english_strings(src):
    """The English first argument of every tr("...", ...) call made only of string literals, once each, in order."""
    found, seen = [], set()
    for m in re.finditer(r"(?<![A-Za-z0-9_])tr\(", src):
        k, depth, parts = m.end(), 0, []
        while True:
            c = src[k]
            if c == '"':
                value, k = parse_string(src, k)
                parts.append(value)
                continue
            if c == "(":
                depth += 1
            elif c == ")":
                if depth == 0:
                    break
                depth -= 1
            elif c == "," and depth == 0:
                break
            k += 1
        first = src[m.end():k]
        leftovers = re.sub(r'"(?:[^"\\]|\\.)*"', "", first)
        leftovers = re.sub(r"[\s+]", "", leftovers)
        if parts and leftovers == "":
            text = "".join(parts)
            if text not in seen:
                seen.add(text)
                found.append(text)
    return found


def patch(path, old, new, regex=False):
    text = path.read_text(encoding="utf-8")
    if regex:
        changed, n = re.subn(old, lambda _m: new, text, count=1)
    else:
        n = 1 if old in text else 0
        changed = text.replace(old, new, 1) if n else text
    if n == 0:
        print(f"portuguese.py: {path.name}: not found, skipped: {old[:70]!r}", file=sys.stderr)
        return False
    path.write_text(changed, encoding="utf-8")
    return True


def main():
    java_dir, assets, table_path = (pathlib.Path(a) for a in sys.argv[1:4])
    table = json.loads(table_path.read_text(encoding="utf-8"))
    pairs = {}

    menu = next(java_dir.rglob("SettingsMenu.java"), None)
    if menu is None:
        print("portuguese.py: SettingsMenu.java not found", file=sys.stderr)
        return
    english = english_strings(menu.read_text(encoding="utf-8"))
    digest = hashlib.sha1("\0".join(english).encode("utf-8")).hexdigest()
    if digest == table.get("sha1"):
        for index, text in enumerate(english):
            portuguese = table["menu"].get(str(index))
            if portuguese:
                pairs[text] = portuguese
    else:
        print(f"portuguese.py: the settings menu's text changed ({len(english)} strings, sha1 {digest}): "
              "its Portuguese is skipped; update tools/pt_br.json", file=sys.stderr)
    pairs.update(table.get("extra", {}))

    assets.mkdir(parents=True, exist_ok=True)
    (assets / "pt_br.json").write_text(
        json.dumps([[en, pt] for en, pt in pairs.items()], ensure_ascii=False), encoding="utf-8")
    print(f"portuguese.py: {len(pairs)} strings")

    helper = "return chinese ? simplifiedChinese : english;"
    for name in ("SettingsMenu.java", "SetupActivity.java"):
        for path in java_dir.rglob(name):
            patch(path, helper, "return chinese ? simplifiedChinese : Pt.tr(english);")
    for path in java_dir.rglob("TouchPad.java"):
        patch(path, "return zh() ? zh : en; }", "return zh() ? zh : Pt.tr(en); }")

    for path in java_dir.rglob("SettingsMenu.java"):
        patch(path, 'static final String[] LANGUAGES = {"English", "简体中文"};',
              'static final String[] LANGUAGES = {"English", "简体中文", "Português"};')
        patch(path, "static boolean usesChinese(android.content.Context context) {",
              "static boolean usesChinese(android.content.Context context) {\n        Pt.init(context);")
        patch(path, "int selected = chinese ? 1 : 0;", "int selected = chinese ? 1 : Pt.isOn() ? 2 : 0;")
        patch(path, "setChinese(activity, i == 1);", "Pt.set(activity, i == 2); setChinese(activity, i == 1);")
    for path in java_dir.rglob("SetupActivity.java"):
        patch(path, r"chinese \? 1 : 0, \(dialog, choice\) -> \{", "chinese ? 1 : Pt.on(this) ? 2 : 0, (dialog, choice) -> {",
              regex=True)
        patch(path, r"if \(chinese == \(choice == 1\)\) return;", "Pt.set(this, choice == 2);", regex=True)


if __name__ == "__main__":
    try:
        main()
    except Exception as error:  # never break the build for a translation
        print(f"portuguese.py: skipped ({error!r})", file=sys.stderr)
