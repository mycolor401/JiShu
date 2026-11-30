#!/bin/sh
# 把 tools/vd_daemon/*.java 编成 app/src/main/assets/vd_daemon.dex
#
# 为什么要有这个脚本：daemon 是 app_process 跑的独立 dex，Gradle 不会碰它。
# 产物已随仓库提供（assets/vd_daemon.dex），只有改了 Java 源码才需要重编。
#
# 用法：
#   sh tools/build_vd_daemon.sh
#
# 依赖：javac（JDK 11+）、d8（Android build-tools 34+）、platforms/android-34/android.jar
# 环境变量：
#   ANDROID_HOME   Android SDK 根目录，默认 /opt/android-sdk
#   BUILD_TOOLS    build-tools 版本号，默认 34.0.0
#
# 两个踩过的坑，别改回去：
#  1) d8 不接目录，必须显式列 *.class（传目录报 "Unsupported source file type"）。
#  2) 校验不要用 dexdump —— 它只有 x86_64 版本，在 arm64 的 proot 容器里跑不起来
#     （cannot execute）。这里用 strings 查关键符号代替。
set -u

PROJ=$(cd "$(dirname "$0")/.." && pwd)
SRC_DIR="$PROJ/tools/vd_daemon"
OUT="$PROJ/app/src/main/assets/vd_daemon.dex"
TMP="$PROJ/.vd_build"

ANDROID_HOME="${ANDROID_HOME:-/opt/android-sdk}"
BUILD_TOOLS="${BUILD_TOOLS:-34.0.0}"
BT_DIR="$ANDROID_HOME/build-tools/$BUILD_TOOLS"
ANDROID_JAR="$ANDROID_HOME/platforms/android-34/android.jar"

[ -d "$SRC_DIR" ] || { echo "缺源码目录 $SRC_DIR" >&2; exit 2; }
[ -f "$ANDROID_JAR" ] || { echo "缺 $ANDROID_JAR（ANDROID_HOME=$ANDROID_HOME）" >&2; exit 2; }
command -v javac >/dev/null 2>&1 || { echo "缺 javac，请装 JDK 11+" >&2; exit 2; }
D8="$BT_DIR/d8"
[ -x "$D8" ] || { echo "缺 $D8，请装 build-tools $BUILD_TOOLS" >&2; exit 2; }

rm -rf "$TMP"
mkdir -p "$TMP/classes"

# JDK9 起 javac 不再有 -bootclasspath，用 -classpath android.jar 即可
javac -source 11 -target 11 -nowarn -encoding UTF-8 \
    -classpath "$ANDROID_JAR" -d "$TMP/classes" "$SRC_DIR"/*.java \
    || { echo "javac 失败" >&2; exit 3; }
echo '--- javac ok'

"$D8" --min-api 26 --release --output "$TMP" "$TMP"/classes/*.class \
    || { echo "d8 失败" >&2; exit 4; }
echo '--- d8 ok'

[ -s "$TMP/classes.dex" ] || { echo "d8 没产出 dex" >&2; exit 4; }
cp "$TMP/classes.dex" "$OUT"
chmod 644 "$OUT"

# 校验：入口类与关键符号必须在 dex 里，否则装机后 daemon 起不来只能盲猜。
OK=1
for sym in main LVdDaemon jishu-vd jishu-vd-sock "ok created" "ok stream" daemon.log; do
    strings -a "$OUT" | grep -qF "$sym" || { echo "[vd_daemon] 缺符号：$sym" >&2; OK=0; }
done
[ "$OK" = 1 ] && echo "[vd_daemon] 符号校验通过" || { echo "[vd_daemon] 符号校验失败" >&2; exit 5; }

echo "[vd_daemon] 产物：$OUT $(wc -c < "$OUT") 字节"
