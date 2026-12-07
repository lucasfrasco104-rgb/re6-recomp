#!/usr/bin/env bash
# Compiles the APK (start screen in Java + NativeActivity with libnier.so and libnnsdk.so) into build/RE6-Recomp-v0.3.6.apk.
# Needs: Android SDK with NDK 28.2.13676358, build-tools 35.0.0 and platform android-33; a JDK (11+); cmake; python3;
# zip. Run tools/setup.sh once first (third-party sources).
#
# Signing: by default the Android debug keystore (~/.android/debug.keystore, created if missing). For your own release
# key: KEYSTORE=<file> KS_PASS=<password> [KEY_ALIAS=<alias>] tools/build_apk.sh
# RELEASE=1: the build for players (the release workflow): -O3 without debug info, unused code and duplicate functions
# dropped, symbols stripped, and an APK that isn't debuggable (ART runs a debuggable app's Java slower). Without it,
# RelWithDebInfo and a debuggable APK, for testing.
# PACKAGE=<name>: the same app under another package name (with LABEL=<name on the home screen>). Some phones give a
# benchmark's package the most CPU and GPU clock (com.antutu.ABenchMark, com.ludashi.benchmark), so the release has
# those too. The Java classes keep their own package, only what Android sees changes; each one installs next to the
# others with its own settings and drivers.
# Compila la APK. Firma con la clave de depuración de Android salvo que se pase KEYSTORE.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
NDK="${NDK_DIR:-$SDK/ndk/28.2.13676358}"  # this exact NDK (ANDROID_NDK_HOME often points to another)
BT="$SDK/build-tools/35.0.0"
JAR="$SDK/platforms/android-33/android.jar"
RELEASE="${RELEASE:-0}"
if [ "$RELEASE" = 1 ]; then
  BUILD_TYPE=Release BUILD="$ROOT/build/android-release" DEBUG_FLAG=""
else
  BUILD_TYPE=RelWithDebInfo BUILD="$ROOT/build/android" DEBUG_FLAG="--debug-mode"
fi
STAGE="$ROOT/build/apk"
APK="${APK_OUT:-$ROOT/build/RE6-Recomp-v0.3.6.apk}"
PACKAGE="${PACKAGE:-}"
# LUA_LAB=1: with the Lua runtime for mods (Lua, Dear ImGui, FreeType and JSON fetched by CMake; the releases have it)
LUA_LAB="${LUA_LAB:-0}"
JOBS="${JOBS:-$(getconf _NPROCESSORS_ONLN 2> /dev/null || echo 4)}"

for need in "$NDK/build/cmake/android.toolchain.cmake" "$BT/aapt2" "$JAR"; do
  [ -e "$need" ] || { echo "missing: $need (see README: Building)" >&2; exit 1; }
done
[ -d "$ROOT/third_party/sirit" ] || { echo "run tools/setup.sh first" >&2; exit 1; }

mkdir -p "$BUILD"
cmake -S "$ROOT/runtime" -B "$BUILD" -DCMAKE_BUILD_TYPE="$BUILD_TYPE" \
  -DMHRISE_LUA_DEBUG="$LUA_LAB" \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" -DANDROID_NDK="$NDK" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-30 -DANDROID_STL=c++_static > /dev/null
if ! cmake --build "$BUILD" -j"$JOBS" > "$BUILD/build.log" 2>&1; then
  grep -E "error" "$BUILD/build.log" >&2 || tail -40 "$BUILD/build.log" >&2
  echo "build failed (full log: $BUILD/build.log)" >&2
  exit 1
fi

rm -rf "$STAGE"
mkdir -p "$STAGE/lib/arm64-v8a" "$STAGE/classes"
# Start screen (SetupActivity: find the user's game files, then start): javac + d8 into classes.dex.
python3 "$ROOT/tools/mod_archive_dependency.py" "$STAGE"
# Brazilian Portuguese: the Java sources are compiled from a copy that tools/portuguese.py patches (the sources in the
# repository stay as they are); the dictionary goes into the assets (Pt.java reads it). If the script fails, no Portuguese.
JAVA_DIR="$STAGE/java"
mkdir -p "$JAVA_DIR" "$STAGE/assets"
cp -R "$ROOT/android/java/." "$JAVA_DIR/"
python3 "$ROOT/tools/portuguese.py" "$JAVA_DIR" "$STAGE/assets" "$ROOT/tools/pt_br.json" || echo "portuguese.py failed: building without Portuguese" >&2
# R.java: SettingsMenu references R.drawable for the rail icons, but the aapt2 link
# below runs after javac and never passed --java, so no R class ever existed.
# Generate it here from the original manifest (no --rename-manifest-package, so R
# lands in the Java package); the numeric IDs match the final APK because the
# resource set is identical.
"$BT/aapt2" compile --dir "$ROOT/android/res" -o "$STAGE/res.zip"
mkdir -p "$STAGE/gen"
"$BT/aapt2" link --manifest "$ROOT/android/AndroidManifest.xml" -I "$JAR" -R "$STAGE/res.zip" --auto-add-overlay $DEBUG_FLAG --java "$STAGE/gen" -o "$STAGE/base.apk"
# (arrays, not $(find ...): the checkout's path may have spaces)
JAVA_SRC=(); while IFS= read -r -d '' f; do JAVA_SRC+=("$f"); done < <(find "$JAVA_DIR" -name '*.java' -print0)
while IFS= read -r -d '' f; do JAVA_SRC+=("$f"); done < <(find "$STAGE/gen" -name '*.java' -print0)
javac -Xlint:-options --release 11 -encoding UTF-8 -classpath "$JAR:$STAGE/mod-archive.jar" -d "$STAGE/classes" "${JAVA_SRC[@]}"
CLASSES=(); while IFS= read -r -d '' f; do CLASSES+=("$f"); done < <(find "$STAGE/classes" -name '*.class' -print0)
"$BT/d8" --release --min-api 30 --lib "$JAR" --output "$STAGE" "$STAGE/mod-archive.jar" "${CLASSES[@]}"
cp "$BUILD/libnier.so" "$BUILD/libnnsdk.so" "$STAGE/lib/arm64-v8a/"
# Vulkan validation layers (Prompt 0): the NDK ships libVkLayer_khronos_validation.so; it goes next to libnnsdk.so
# (the Android Vulkan loader finds layers in the app's native library dir). Only copied when the NDK has it: a build
# without the layer still works, and vk.cpp logs it at start-up instead of failing. Inert unless validation_layers is on.
VALIDATION_SO="$NDK/sources/third_party/vulkan/src/build-android/jniLibs/arm64-v8a/libVkLayer_khronos_validation.so"
if [ -f "$VALIDATION_SO" ]; then cp "$VALIDATION_SO" "$STAGE/lib/arm64-v8a/"; else echo "build_apk.sh: $VALIDATION_SO not found: no validation layers in this APK" >&2; fi
# libadrenotools' hooks (a driver of the user's own, runtime/src/nnsdk/nvn/driver.h): they must be in nativeLibraryDir.
find "$BUILD/adrenotools" -name 'lib*hook*.so' -exec cp {} "$STAGE/lib/arm64-v8a/" \;
NOTICE_ARGS=()
if [ "$LUA_LAB" = 1 ]; then NOTICE_ARGS+=("$BUILD/_deps"); fi
python3 "$ROOT/tools/apk_notices.py" "$STAGE/assets/licenses" ${NOTICE_ARGS[@]+"${NOTICE_ARGS[@]}"}
# How the app knows it has the Lua runtime (GameActivity.luaBuild)
if [ "$LUA_LAB" = 1 ]; then echo 1 > "$STAGE/assets/lua_build"; fi
# The Citrus curves for Steam saves (SaveData.java)
cp "$ROOT/android/assets/citrus_curves.bin" "$STAGE/assets/"
"$BT/aapt2" compile --dir "$ROOT/android/res" -o "$STAGE/res.zip"
MANIFEST="$ROOT/android/AndroidManifest.xml" RENAME=()
if [ -n "$PACKAGE" ]; then
  MANIFEST="$STAGE/AndroidManifest.xml"
  sed "s|android:label=\"RE6 port\"|android:label=\"${LABEL:-RE6 port ($PACKAGE)}\"|" \
    "$ROOT/android/AndroidManifest.xml" > "$MANIFEST"
  RENAME=(--rename-manifest-package "$PACKAGE")
fi
# DEV_SHOW_WHEN_LOCKED=1 (dev builds only, tools/re6_dev.sh): the start screen and the game show over the lock screen
# and turn the screen on, so a test run works with the tablet locked. Only the staged copy of the manifest changes.
if [ "${DEV_SHOW_WHEN_LOCKED:-0}" = 1 ]; then
  if [ "$MANIFEST" = "$ROOT/android/AndroidManifest.xml" ]; then cp "$MANIFEST" "$STAGE/AndroidManifest.xml"; MANIFEST="$STAGE/AndroidManifest.xml"; fi
  sed -i.bak -e 's|android:name=".SetupActivity"|android:name=".SetupActivity" android:showWhenLocked="true" android:turnScreenOn="true"|' \
    -e 's|android:name=".GameActivity"|android:name=".GameActivity" android:showWhenLocked="true" android:turnScreenOn="true"|' "$MANIFEST"
  rm -f "$MANIFEST.bak"
fi
"$BT/aapt2" link --manifest "$MANIFEST" -I "$JAR" -R "$STAGE/res.zip" --auto-add-overlay \
  ${RENAME[@]+"${RENAME[@]}"} $DEBUG_FLAG -o "$STAGE/base.apk"
(cd "$STAGE" && zip -q -r base.apk lib classes.dex assets)
"$BT/zipalign" -f -p 4 "$STAGE/base.apk" "$STAGE/aligned.apk"

if [ -n "${KEYSTORE:-}" ]; then
  "$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass env:KS_PASS ${KEY_ALIAS:+--ks-key-alias "$KEY_ALIAS"} \
    --out "$APK" "$STAGE/aligned.apk"
else
  DEBUG_KS="$HOME/.android/debug.keystore"
  if [ ! -f "$DEBUG_KS" ]; then
    mkdir -p "$(dirname "$DEBUG_KS")"
    keytool -genkeypair -keystore "$DEBUG_KS" -storepass android -keypass android -alias androiddebugkey \
      -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US" > /dev/null
  fi
  "$BT/apksigner" sign --ks "$DEBUG_KS" --ks-pass pass:android --key-pass pass:android --out "$APK" "$STAGE/aligned.apk"
fi
echo "$APK"
