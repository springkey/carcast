#!/usr/bin/env bash
# 车映投屏（CarCast）构建脚本 —— 无 Gradle 方案
# 依赖：Android SDK（build-tools 34 / platforms android-34）、JRE、ecj.jar
# 用法：bash scripts/build.sh [版本名后缀]
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ANDROID_DIR="$ROOT/android"

SDK="${ANDROID_SDK_ROOT:-$HOME/toolchain/android-sdk}"
BT="$SDK/build-tools/34.0.0"
PLAT="$SDK/platforms/android-34/android.jar"
ECJ="${ECJ_JAR:-/tmp/adx/ecj.jar}"
JAVA="${JAVA_BIN:-/usr/lib/jvm/java-21-openjdk-amd64/bin/java}"
TARGET_SDK="${TARGET_SDK:-34}"
OUT_NAME="${1:-CarCast}"

for f in "$BT/aapt2" "$BT/d8" "$BT/zipalign" "$BT/apksigner" "$PLAT" "$JAVA"; do
  [ -e "$f" ] || { echo "缺失：$f"; echo "请先按 docs/03-DEVLOG-开发进度.md §4.1 准备工具链"; exit 1; }
done
[ -s "$ECJ" ] || {
  echo "ecj 缺失，正在下载…"
  mkdir -p "$(dirname "$ECJ")"
  curl -sL -o "$ECJ" https://repo1.maven.org/maven2/org/eclipse/jdt/ecj/3.38.0/ecj-3.38.0.jar
}

cd "$ANDROID_DIR"
rm -rf build && mkdir -p build/obj build/dex build/link/gen

echo "[1/6] aapt2 compile + link"
"$BT/aapt2" compile --dir res -o build/link/res.zip
"$BT/aapt2" link -o build/link/base.apk -I "$PLAT" \
  --manifest AndroidManifest.xml -A assets --java build/link/gen \
  --min-sdk-version 26 --target-sdk-version "$TARGET_SDK" \
  build/link/res.zip

echo "[2/6] ecj compile"
"$JAVA" -jar "$ECJ" -source 8 -target 8 -encoding UTF-8 -nowarn \
  -bootclasspath "$PLAT" -classpath "$PLAT" -d build/obj \
  $(find src build/link/gen -name '*.java')

echo "[3/6] d8"
"$BT/d8" --lib "$PLAT" --min-api 26 --output build/dex $(find build/obj -name '*.class')

echo "[4/6] package dex"
python3 - <<'PY'
import zipfile, shutil, os
shutil.copy('build/link/base.apk', 'build/link/unsigned.apk')
with zipfile.ZipFile('build/link/unsigned.apk', 'a', zipfile.ZIP_DEFLATED) as z:
    z.write('build/dex/classes.dex', 'classes.dex')
print('  classes.dex 已写入 APK 根')
PY

echo "[5/6] zipalign"
"$BT/zipalign" -f 4 build/link/unsigned.apk build/link/aligned.apk

echo "[6/6] sign"
KS="${KEYSTORE:-$ANDROID_DIR/carcast.jks}"
[ -f "$KS" ] || { echo "缺少签名密钥 $KS"; exit 1; }
"$BT/apksigner" sign --ks "$KS" --ks-pass "${KS_PASS:-pass:carcast123}" \
  --key-pass "${KEY_PASS:-pass:carcast123}" \
  --v1-signing-enabled true --v2-signing-enabled true \
  --out "build/${OUT_NAME}.apk" build/link/aligned.apk

echo "--- 校验 ---"
"$BT/apksigner" verify "build/${OUT_NAME}.apk" && echo "签名 OK"
"$BT/aapt2" dump badging "build/${OUT_NAME}.apk" | grep -E "^package|targetSdkVersion"
python3 - "$OUT_NAME" <<'PY'
import sys, zipfile
name = sys.argv[1]
z = zipfile.ZipFile('build/%s.apk' % name)
d = z.read('classes.dex')
print('包名 com/carcast/gw:', b'com/carcast/gw' in d)
print('旧包 com/carcast/draw 残留:', b'com/carcast/draw' in d)
print('条目:', z.namelist())
PY
echo "产物：$ANDROID_DIR/build/${OUT_NAME}.apk  ($(stat -c%s "build/${OUT_NAME}.apk") 字节)"