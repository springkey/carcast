#!/usr/bin/env bash
# 一次性准备构建环境：Android SDK（platforms 34 + build-tools 34）+ ecj 编译器
# 用法：bash scripts/setup-sdk.sh
# 说明：本环境通常只有 JRE（无 javac），因此编译使用 ecj；SDK 用 cmdline-tools 按需安装。
set -euo pipefail

SDK="${ANDROID_SDK_ROOT:-$HOME/toolchain/android-sdk}"
CMDTOOLS_ZIP="/tmp/adx/cmdtools.zip"
ECJ="${ECJ_JAR:-/tmp/adx/ecj.jar}"
JAVA_HOME_DEFAULT="/usr/lib/jvm/java-21-openjdk-amd64"

mkdir -p "$SDK/cmdline-tools" /tmp/adx

if [ ! -x "$SDK/cmdline-tools/latest/bin/sdkmanager" ]; then
  echo "[1/3] 下载 Android cmdline-tools"
  curl -sL -o "$CMDTOOLS_ZIP" \
    https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip
  rm -rf /tmp/adx/cmdt && mkdir -p /tmp/adx/cmdt
  unzip -q "$CMDTOOLS_ZIP" -d /tmp/adx/cmdt
  rm -rf "$SDK/cmdline-tools/latest"
  mv /tmp/adx/cmdt/cmdline-tools "$SDK/cmdline-tools/latest"
else
  echo "[1/3] cmdline-tools 已存在，跳过"
fi

export JAVA_HOME="${JAVA_HOME:-$JAVA_HOME_DEFAULT}"
if [ ! -x "$JAVA_HOME/bin/java" ]; then
  echo "找不到 JAVA_HOME=$JAVA_HOME 下的 java，请先设置 JAVA_HOME"
  exit 1
fi

echo "[2/3] 安装 platforms;android-34 与 build-tools;34.0.0"
yes 2>/dev/null | "$SDK/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$SDK" --licenses >/dev/null 2>&1 || true
"$SDK/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$SDK" \
  --install "platforms;android-34" "build-tools;34.0.0" 2>&1 | tail -3

echo "[3/3] 下载 ecj 编译器（替代 javac）"
if [ ! -s "$ECJ" ]; then
  curl -sL -o "$ECJ" \
    https://repo1.maven.org/maven2/org/eclipse/jdt/ecj/3.38.0/ecj-3.38.0.jar
fi
ls -lh "$ECJ"

echo
echo "环境就绪："
echo "  SDK      = $SDK"
echo "  android  = $SDK/platforms/android-34/android.jar"
echo "  ecj      = $ECJ"
echo "下一步：bash scripts/build.sh"