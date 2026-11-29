#!/bin/bash
# 构建安卓 APK（需要先运行根目录的工具下载脚本，或已存在 downloads/ 目录）
set -e

ROOT="$(cd "$(dirname "$0")" && pwd)"
BT="$ROOT/../downloads/bt_x/android-14"
PLATFORM_JAR="$ROOT/../downloads/plat_x/android-34/android.jar"
JDK="$ROOT/../downloads/jdk_x/jdk-17.0.2/bin"
export JAVA_HOME="$ROOT/../downloads/jdk_x/jdk-17.0.2"
export PATH="$JDK:$PATH"

BUILD="$ROOT/build"
rm -rf "$BUILD"
mkdir -p "$BUILD/classes" "$BUILD/dex"
mkdir -p "$ROOT/../dist"

echo "== 1/6 编译资源 (aapt2) =="
"$BT/aapt2.exe" compile --dir "$ROOT/app/res" -o "$BUILD/res.zip"

echo "== 2/6 链接 APK + 生成 R.java (aapt2 link) =="
mkdir -p "$BUILD/gen"
"$BT/aapt2.exe" link -o "$BUILD/base.apk" -I "$(cygpath -m "$PLATFORM_JAR")" \
    --manifest "$(cygpath -m "$ROOT/app/AndroidManifest.xml")" \
    --java "$(cygpath -m "$BUILD/gen")" \
    "$(cygpath -m "$BUILD/res.zip")" --auto-add-overlay

echo "== 3/6 编译 Java =="
find "$ROOT/app/src" "$BUILD/gen" -name "*.java" | while read f; do cygpath -m "$f"; done > "$BUILD/sources.txt"
"$JDK/javac.exe" -encoding UTF-8 -source 1.8 -target 1.8 -Xlint:-options \
    -bootclasspath "$(cygpath -m "$PLATFORM_JAR")" -d "$(cygpath -m "$BUILD/classes")" @"$(cygpath -m "$BUILD/sources.txt")"

echo "== 4/6 dex (d8) =="
CLASSES=""
for f in $(find "$BUILD/classes" -name "*.class"); do
    CLASSES="$CLASSES $(cygpath -m "$f")"
done
"$BT/d8.bat" --min-api 21 --lib "$(cygpath -m "$PLATFORM_JAR")" --output "$(cygpath -m "$BUILD/dex")" $CLASSES

echo "== 5/6 注入 classes.dex + zipalign =="
python -I "$ROOT/../tools/add_dex.py" "$BUILD/base.apk" "$BUILD/dex/classes.dex" "$BUILD/unsigned.apk"
"$BT/zipalign.exe" -f 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"

echo "== 6/6 签名 (apksigner) =="
KS="$ROOT/debug.keystore"
if [ ! -f "$KS" ]; then
    "$JDK/keytool.exe" -genkeypair -keystore "$KS" -alias androiddebugkey \
        -storepass android -keypass android -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=PC Remote Lock,O=Local,C=CN" 2>/dev/null
fi
"$BT/apksigner.bat" sign --ks "$KS" --ks-pass pass:android --ks-key-alias androiddebugkey \
    --key-pass pass:android --out "$ROOT/../dist/PCRemoteLock.apk" "$BUILD/aligned.apk"
"$BT/apksigner.bat" verify --print-certs "$ROOT/../dist/PCRemoteLock.apk"

echo "BUILD-OK -> $ROOT/../dist/PCRemoteLock.apk"
