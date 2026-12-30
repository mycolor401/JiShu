#!/system/bin/sh
# 把 tools/vd_daemon/VdDaemon.java 编成 app/src/main/assets/vd_daemon.dex
#
# 为什么要有这个脚本：daemon 是 app_process 跑的独立 dex，Gradle 不会碰它。
# 之前这个 dex 只有产物没有源码，daemon 层的任何改进都落不了地。
#
# 用法：sh tools/build_vd_daemon.sh
# 依赖：容器内 JDK(javac) + build-tools(d8) + platforms/android-34/android.jar
#
# 两个踩过的坑，别改回去：
#  1) 构建目录必须在 /sdcard 下。in_container.sh 只 bind 了 /sdcard /dev /proc /sys /storage，
#     传 /data/user/0/... 进去会写进 rootfs 内的同名路径，宿主侧只看到空目录。
#  2) d8 不接目录，必须显式列 *.class（传目录报 "Unsupported source file type"）。
set -u

FILES=/data/user/0/dev.jishu.agent/files
PROJ=/sdcard/projects/JiShu
SRC="$PROJ/tools/vd_daemon/VdDaemon.java"
OUT="$PROJ/app/src/main/assets/vd_daemon.dex"
TMP="$PROJ/.vd_build"

[ -f "$SRC" ] || { echo "缺源码 $SRC" >&2; exit 2; }

rm -rf "$TMP"
mkdir -p "$TMP/classes"

sh "$FILES/in_container.sh" "
set -e
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk
export PATH=\$JAVA_HOME/bin:/opt/android-sdk/build-tools/34.0.0:\$PATH
AJ=/opt/android-sdk/platforms/android-34/android.jar
# JDK9 起 javac 不再有 -bootclasspath，用 -classpath android.jar 即可
\$JAVA_HOME/bin/javac -source 11 -target 11 -nowarn -encoding UTF-8 \
  -classpath \$AJ -d $TMP/classes $SRC
echo '--- javac ok'
d8 --min-api 26 --release --output $TMP $TMP/classes/*.class
echo '--- d8 ok'
" || { echo "编译失败" >&2; exit 3; }

[ -s "$TMP/classes.dex" ] || { echo "d8 没产出 dex" >&2; exit 4; }
cp "$TMP/classes.dex" "$OUT"
chmod 666 "$OUT"

# 校验：入口类与关键符号必须在 dex 里，否则装机后 daemon 起不来只能盲猜。
# 不用 dexdump —— 它是 x86_64 二进制，在 proot 里跑不起来（cannot execute）。
OK=1
for sym in main LVdDaemon jishu-vd jishu-vd-sock "ok created" "ok stream" daemon.log; do
    strings -a "$OUT" | grep -qF "$sym" || { echo "[vd_daemon] 缺符号：$sym" >&2; OK=0; }
done
[ "$OK" = 1 ] && echo "[vd_daemon] 符号校验通过" || { echo "[vd_daemon] 符号校验失败" >&2; exit 5; }

echo "[vd_daemon] 产物：$OUT $(stat -c %s "$OUT") 字节"
