#!/bin/bash
# GryShelf manual build: Rust core -> aapt2 -> kotlinc(compose) -> javac R -> d8 -> align -> sign
set -uo pipefail
export JAVA_HOME="$HOME/workspace/jdk"; export PATH="$JAVA_HOME/bin:$PATH"
P="$HOME/workspace/reader-app"; export TMPDIR="$P/tmp"; mkdir -p "$TMPDIR"
SDK="$HOME/workspace/android-sdk"; BT="$SDK/build-tools/35.0.0"; AJAR="$SDK/platforms/android-35/android.jar"
LIBS="$P/libs"; W="$P/work"; PROJ="$P/app/src/main"
KOTLINC="$HOME/workspace/kotlinc-2.2.21/bin/kotlinc"; STDLIB="$HOME/workspace/kotlinc-2.2.21/lib/kotlin-stdlib.jar"
COMPOSE_PLUGIN="$HOME/workspace/kotlinc-2.2.21/lib/compose-compiler-plugin.jar"
VERSION_CODE="${1:-1}"; VERSION_NAME="${2:-0.1.0}"; OUT_NAME="${3:-GryShelf-$VERSION_NAME.apk}"

echo "== 0. rust core =="
export RUSTUP_HOME="$HOME/workspace/rust/rustup" CARGO_HOME="$HOME/workspace/rust/cargo" PATH="$HOME/workspace/rust/cargo/bin:$PATH"
NDK="$HOME/workspace/android-ndk-r27c/toolchains/llvm/prebuilt/linux-x86_64/bin"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$NDK/aarch64-linux-android29-clang"
export CC_aarch64_linux_android="$NDK/aarch64-linux-android29-clang"
(cd "$P/rust-core" && cargo build --release --target aarch64-linux-android 2>&1 | tail -2) || exit 1
SO="$P/rust-core/target/aarch64-linux-android/release/libgryshelf_core.so"
[ -f "$SO" ] || { echo "missing .so"; exit 1; }
ls -la "$SO"

rm -rf "$W"; mkdir -p "$W"/{aars,classes,res-compiled,gen,dex}
echo "== 1. extract AARs =="
for f in "$LIBS"/*.aar; do n=$(basename "$f" .aar); mkdir -p "$W/aars/$n"; unzip -q -o "$f" -d "$W/aars/$n"; done
ls "$W/aars" | wc -l
echo "== 2. aapt2 compile =="
"$BT/aapt2" compile --dir "$PROJ/res" -o "$W/res-compiled/app.zip" || exit 1
for d in "$W"/aars/*/; do n=$(basename "$d")
  if [ -d "$d/res" ] && [ -n "$(ls -A "$d/res" 2>/dev/null)" ]; then
    "$BT/aapt2" compile --dir "$d/res" -o "$W/res-compiled/$n.zip" 2>"$W/res-$n.err" || echo "WARN res $n"
  fi
done
echo "== 3. aapt2 link =="
PKGS=""
for d in "$W"/aars/*/; do mf="$d/AndroidManifest.xml"; [ -f "$mf" ] || continue
  p=$(grep -o 'package="[^"]*"' "$mf" | head -1 | sed 's/package="//;s/"//')
  [ -n "$p" ] && PKGS="$PKGS:$p"
done; PKGS="${PKGS#:}"
sed 's/<manifest xmlns:android="http:\/\/schemas.android.com\/apk\/res\/android">/<manifest xmlns:android="http:\/\/schemas.android.com\/apk\/res\/android" package="com.grimm.gryshelf">/' "$PROJ/AndroidManifest.xml" > "$W/AndroidManifest.xml"
"$BT/aapt2" link -o "$W/base.apk" -I "$AJAR" --manifest "$W/AndroidManifest.xml" \
  --java "$W/gen" --extra-packages "$PKGS" \
  --min-sdk-version 29 --target-sdk-version 35 --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
  "$W"/res-compiled/*.zip || exit 1
echo "== 4. kotlinc =="
CP="$AJAR"
for j in "$W"/aars/*/classes.jar "$LIBS"/*.jar; do [ -e "$j" ] && CP="$CP:$j"; done
CP="$CP:$STDLIB"
JAVA_OPTS="-Xmx900m -XX:+UseSerialGC" "$KOTLINC" -cp "$CP" -d "$W/classes" \
  -Xplugin="$COMPOSE_PLUGIN" \
  $(find "$PROJ/java" -name '*.kt') $(find "$W/gen" -name 'R.java') 2>&1 | grep -E "error:|warning: " | head -30
KEXIT=${PIPESTATUS[0]}; echo "kotlinc exit: $KEXIT"; [ "$KEXIT" = "0" ] || exit 1
echo "app classes: $(find "$W/classes" -name '*.class' | wc -l)"
echo "== 5. javac R =="
JCP="$AJAR:$W/classes"; for j in "$W"/aars/*/classes.jar; do JCP="$JCP:$j"; done
javac -cp "$JCP" -d "$W/classes" $(find "$W/gen" -name 'R.java') || exit 1
echo "== 6. d8 =="
(cd "$W/classes" && jar cf "$W/app-classes.jar" .)
DEXIN="$W/app-classes.jar"
for j in "$W"/aars/*/classes.jar "$W"/aars/*/libs/*.jar "$LIBS"/*.jar; do [ -e "$j" ] && DEXIN="$DEXIN $j"; done
DEXIN="$DEXIN $STDLIB"
java -Xmx900m -XX:+UseSerialGC -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 \
  --min-api 29 --lib "$AJAR" --output "$W/dex" $DEXIN 2>&1 | grep -vE "^Warning in" | head -20
ls -la "$W/dex"; [ "$(ls "$W"/dex/*.dex | wc -l)" -ge 1 ] || exit 1
echo "== 7. package =="
cp "$W/base.apk" "$W/unsigned.apk"
(cd "$W/dex" && zip -q "$W/unsigned.apk" classes*.dex)
rm -rf "$W/nostage"; mkdir -p "$W/nostage/lib/arm64-v8a"
cp "$SO" "$W/nostage/lib/arm64-v8a/libgryshelf_core.so"
for d in "$W"/aars/*/; do
  if [ -d "$d/jni/arm64-v8a" ]; then cp "$d"/jni/arm64-v8a/*.so "$W/nostage/lib/arm64-v8a/" 2>/dev/null || true; fi
  if [ -d "$d/assets" ] && [ -n "$(ls -A "$d/assets" 2>/dev/null)" ]; then
    if [ "$(basename "$d")" = "openpane-runtime-0.1.8" ]; then
      # OpenPane expects runtime tree at assets/unpack/*
      rm -rf "$W/unpackstage"; mkdir -p "$W/unpackstage/assets/unpack"; cp -r "$d/assets/." "$W/unpackstage/assets/unpack/"
      (cd "$W/unpackstage" && zip -q -r "$W/unsigned.apk" assets) || exit 1
    else (cd "$d" && zip -q -r "$W/unsigned.apk" assets) || true; fi
  fi
  # META-INF/services (coroutines dispatcher factory etc)
  if [ -d "$d/META-INF/services" ]; then (cd "$d" && zip -q -r "$W/unsigned.apk" META-INF/services) || true; fi
done
for j in "$LIBS"/*.jar; do
  if unzip -l "$j" 2>/dev/null | grep -q "META-INF/services/"; then
    mkdir -p "$W/svc"; (cd "$W/svc" && unzip -q -o "$j" "META-INF/services/*" 2>/dev/null; zip -q -r "$W/unsigned.apk" META-INF/services) || true
  fi
done
(cd "$W/nostage" && zip -q -6 -r "$W/unsigned.apk" lib) || exit 1
# app assets (viewer engines)
if [ -d "$PROJ/assets" ]; then (cd "$PROJ" && zip -q -r "$W/unsigned.apk" assets) || exit 1; fi
unzip -l "$W/unsigned.apk" | grep -E '\.so|classes.*dex'
"$BT/zipalign" -f -p 4 "$W/unsigned.apk" "$W/aligned.apk" || exit 1
KS="$HOME/workspace/myu-build/debug.keystore"
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --out "$P/$OUT_NAME" "$W/aligned.apk" || exit 1
echo "== built =="; ls -la "$P/$OUT_NAME"
"$BT/aapt" dump badging "$P/$OUT_NAME" 2>/dev/null | head -4
"$BT/aapt" dump permissions "$P/$OUT_NAME" 2>/dev/null
"$BT/apksigner" verify --print-certs "$P/$OUT_NAME" 2>/dev/null | head -2
