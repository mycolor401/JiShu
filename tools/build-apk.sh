#!/bin/sh
# JiShu 构建入口 —— 借鉴 TaiXu 的构建护栏思路：
#   1) 固定工具链（JDK17 / Gradle / Android SDK），拒绝 SDK 自动下载（会拉 x86_64 工具）
#   2) 构建前校验工具链可用性与架构
#   3) 离线优先，避免依赖网络抖动
#   4) 产物必须通过验证（dex / 原生库 / versionName）才算成功
set -u

PROJECT_DIR=$(cd "$(dirname "$0")/.." && pwd)
APP_GRADLE="$PROJECT_DIR/app/build.gradle"
OUT_DIR="${JISHU_OUT_DIR:-/sdcard}"
OFFLINE="${JISHU_OFFLINE:-1}"
TASK="${1:-assembleDebug}"

fail() { echo "[JiShu Build] ERROR: $*" >&2; exit 10; }
info() { echo "[JiShu Build] $*"; }

# ---------- 版本信息 ----------
VERSION_NAME=$(sed -n "s/.*versionName[[:space:]]*'\([^']*\)'.*/\1/p" "$APP_GRADLE" | head -n 1)
VERSION_CODE=$(sed -n "s/.*versionCode[[:space:]]*\([0-9][0-9]*\).*/\1/p" "$APP_GRADLE" | head -n 1)
test -n "$VERSION_NAME" || fail "无法从 app/build.gradle 读取 versionName"
info "目标版本: $VERSION_NAME (versionCode=$VERSION_CODE)"

# ---------- 工具链 ----------
test -n "${JAVA_HOME:-}" || JAVA_HOME=/usr/lib/jvm/java-17-openjdk
ANDROID_HOME="${ANDROID_HOME:-/opt/android-sdk}"
GRADLE_BIN="${GRADLE_BIN:-gradle}"
export JAVA_HOME ANDROID_HOME
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"

test -x "$JAVA_HOME/bin/java" || fail "缺少 JDK: $JAVA_HOME/bin/java"
test -d "$ANDROID_HOME/platforms/android-34" || fail "缺少 Android Platform 34: $ANDROID_HOME/platforms/android-34"
command -v "$GRADLE_BIN" >/dev/null 2>&1 || fail "缺少 gradle 可执行文件"

# 禁止 Gradle 自动下载 SDK 组件（否则会尝试拉取 x86_64 主机工具，在本环境必然失败）
GRADLE_PROP="${GRADLE_USER_HOME:-$HOME/.gradle}/gradle.properties"
mkdir -p "$(dirname "$GRADLE_PROP")"
grep -Fqx 'android.builder.sdkDownload=false' "$GRADLE_PROP" 2>/dev/null ||
    printf '%s\n' 'android.builder.sdkDownload=false' >>"$GRADLE_PROP"

SDK_DIR=$(sed -n 's/^sdk\.dir=//p' "$PROJECT_DIR/local.properties" 2>/dev/null)
test -n "$SDK_DIR" || fail "local.properties 缺少 sdk.dir"

# ---------- 构建 ----------
mkdir -p "$PROJECT_DIR/.gradle-tmp"
GRADLE_ARGS="--no-daemon -Dorg.gradle.vfs.watch=false -Djava.io.tmpdir=$PROJECT_DIR/.gradle-tmp --stacktrace"
if [ "$OFFLINE" = "1" ]; then
    GRADLE_ARGS="$GRADLE_ARGS --offline"
    info "离线模式构建"
fi

info "执行: $GRADLE_BIN $TASK"
cd "$PROJECT_DIR" || fail "无法进入项目目录"
# shellcheck disable=SC2086
"$GRADLE_BIN" "$TASK" $GRADLE_ARGS || fail "Gradle 构建失败"

# ---------- 产物验证 ----------
# 产物目录已重定向（1429）：app/build 搬到容器内 /root/build-cache/app（/sdcard 是 FUSE，写它慢）。
# JISHU_BUILD_DIR 与 app/build.gradle 里同一个环境变量，两处必须一致才能找到产物。
BUILD_DIR="${JISHU_BUILD_DIR:-/root/build-cache}/app"
APK=$(find "$BUILD_DIR/outputs/apk" -type f -name '*.apk' ! -name '*unaligned*' -exec ls -t {} + 2>/dev/null | head -n 1)
test -n "$APK" || fail "构建结束但未找到 APK（找的是 $BUILD_DIR/outputs/apk）"
test -s "$APK" || fail "APK 为空: $APK"

# 1) 必须包含 classes.dex 与 AndroidManifest.xml
unzip -l "$APK" 2>/dev/null | grep -q 'classes.*\.dex' || fail "APK 缺少 dex"
unzip -l "$APK" 2>/dev/null | grep -q 'AndroidManifest.xml' || fail "APK 缺少 AndroidManifest.xml"

# 2) 版本号必须与 build.gradle 一致（防止缓存导致旧产物）
BADGING=$("$ANDROID_HOME"/build-tools/34.0.0/aapt2 dump badging "$APK" 2>/dev/null | head -n 1)
echo "$BADGING" | grep -q "versionName='$VERSION_NAME'" ||
    fail "产物 versionName 与预期不一致: $BADGING"

# 3) 原生库只允许 arm64-v8a（本设备架构）
BAD_ABIS=$(unzip -l "$APK" 2>/dev/null | sed -n 's#.*lib/\([^/]*\)/.*#\1#p' | sort -u |
    grep -Ev '^(arm64-v8a)?$' || true)
test -z "$BAD_ABIS" || fail "包含非 arm64-v8a 原生库: $BAD_ABIS"

SIZE=$(stat -c %s "$APK")
info "产物验证通过: $APK ($SIZE bytes)"
info "$BADGING"

# ---------- 导出 ----------
DEST="$OUT_DIR/JiShu-$VERSION_NAME.apk"
cp -f "$APK" "$DEST" || fail "导出 APK 失败"
info "已导出: $DEST"
