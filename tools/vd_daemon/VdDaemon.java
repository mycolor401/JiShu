import android.content.Context;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Process;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileLock;

/**
 * JiShu 虚拟屏常驻进程（v2）。
 *
 * 由 App 用 `app_process /system/bin VdDaemon <dir>` 以 root 启动，
 * 进程内持有一个 PUBLIC VirtualDisplay，生命周期跟随本进程。
 *
 * v2 相对 v1 的改动：
 *  1. 通信目录改由 App 传入（App 私有 files/jishu_vd），不再写 /data/local/tmp
 *     —— 那里会被系统清理（实测 2026-11-30 13:12 整个目录被抹掉，daemon 与 dex 一起消失），
 *     而且 untrusted_app 访问它必须 fork su，v1 每条命令 3~8 次 su 的根源就在这。
 *  2. 新增 unix domain socket（FILESYSTEM 命名空间，文件在同一目录）：
 *     读写都是普通文件 IO，App 侧不需要 root，单次往返 <5ms。
 *  3. 文件命令通道保留为兜底（socket 被 SELinux 拦时自动回落到它，两侧都不 fork su）。
 *  4. 新增流式推帧 `stream <fps> <scale>`：预览从"请求-等-取"变成连续推送，
 *     并自带整数下采样，避免 1080p 帧每帧 10MB 把 socket 灌满。
 *
 * 协议（一行一条命令，UTF-8，\n 结尾；回复同样按行，后跟可能的二进制体）：
 *   ping                            -> ok pong <dispId>
 *   create <w> <h> <dpi>            -> ok created <dispId> <w> <h> <dpi>
 *   resize <w> <h> <dpi>            -> ok resized <dispId> <w> <h> <dpi> | ok unchanged
 *   destroy                         -> ok destroyed | ok nothing
 *   status                          -> ok status <dispId> <w> <h> <dpi> <ts>
 *   frame                           -> ok frame <w> <h> <stridePx> <len>\n<raw RGBA>
 *   shot <path>                     -> ok raw <w> <h> <stridePx> <len> | ok noframe
 *   stream <fps> <scale>            -> ok stream <w> <h> <stridePx>\n 循环 F <len>\n<raw RGBA>
 *   exit                            -> ok exit 后进程退出
 * 任何失败的回复以 "err " 开头。
 *
 * 帧格式约定：裸 RGBA_8888，按 stridePx 对齐（1080 宽实测 1088），
 * 与 App 侧 Bitmap.copyPixelsFromBuffer 直接对齐（Android 上 Skia 就是 RGBA_8888 内存序）。
 */
public final class VdDaemon {

    /** 虚拟屏名字；同时是 dumpsys display 里的显示名，App 侧靠它配对 SurfaceFlinger token。 */
    private static final String NAME = "jishu-vd";

    /** socket 名（abstract namespace，不落地为文件；两侧必须一致）。 */
    private static final String SOCK_NAME = "jishu-vd-sock";

    /**
     * 协议版本。
     *
     * App 侧 ping 会校验这个版本号：对不上就说明跑的是旧版 daemon，
     * 必须杀掉重起，否则会出现「App 用新协议、daemon 用老逻辑」的诡异问题
     * （实测踩过一次：新建的逻辑没生效，因为复用了上一个版本还在跑的 daemon）。
     *
     * v4：FLAGS 从 AUTO_MIRROR(16) 改成 OWN_CONTENT_ONLY(8)。改行为必须同时升 PROTO，
     * 否则 App 升级后 ping 到旧 daemon 仍报 v3 被判定"版本匹配"，直接复用那个还在
     * 镜像主屏的旧进程——新 FLAGS 根本没机会生效（实测：装了新包第一次开还是套娃）。
     */
    private static final int PROTO = 5;

    /*
     * VirtualDisplay 标志位。常量值以 android.jar 里的 DisplayManager 为准（javap 可查）：
     *   VIRTUAL_DISPLAY_FLAG_PUBLIC            = 1
     *   VIRTUAL_DISPLAY_FLAG_PRESENTATION      = 2
     *   VIRTUAL_DISPLAY_FLAG_SECURE            = 4
     *   VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY  = 8
     *   VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR       = 16
     *
     * 【曾经的致命错误，别改回去】原来写的是 1 | 16 | 64，注释把 16 说成 FLAG_OWN_FOCUS。
     * 但 android.jar 里**根本没有 OWN_FOCUS 这个常量**，16 是 AUTO_MIRROR —— 镜像主屏。
     * 后果：这块屏一直在镜子式复制主屏，而不是跑自己的应用。主屏显示「虚拟屏」预览页时，
     * 预览抓到的正是镜像回来的自己，于是画面无限自我嵌套（实测 mFlags=81、mDisplayIdToMirror=0）。
     * 这不是刷新或截图逻辑的问题，改任何 App 侧代码都没用。
     *
     * 现在用：
     *   PUBLIC(1)            让 AccessibilityManagerService.isValidDisplay() 认这块屏，
     *                        否则读不到控件树
     *   OWN_CONTENT_ONLY(8)  只显示显式投到这块屏上的应用（am start --display N），不再镜像主屏
     *   SUPPORTS_TOUCH(64)   声明支持触摸，input 注入才会落在这个 display 上
     */
    private static final int FLAGS = 1 | 8 | 64;

    private static final int MAX_W = 3840;
    private static final int MAX_H = 3840;

    private static File dir;
    private static File logFile;
    private static DisplayManager dm;
    private static VirtualDisplay vd;
    private static ImageReader reader;

    private static volatile int dispId = -1;
    private static volatile int curW = 0;
    private static volatile int curH = 0;
    private static volatile int curDpi = 0;

    private static long startedAt;

    /** 命令处理互斥：同一时刻只允许一个连接改屏状态。 */
    private static final Object LOCK = new Object();

    /**
     * 最后一次被 grab() 取走帧的时间。
     *
     * drain 线程靠它避让：有人在取帧（截图/推流）时不要去抢 acquireLatestImage。
     * ImageReader maxImages=3，两边抢会把对方逼到 acquire 失败或拿到更旧的帧。
     */
    private static volatile long lastGrabAt = 0;

    // ------------------------------------------------------------------ 活帧缓存
    //
    // 为什么要有：预览每秒要十几帧，靠「发命令→等回复→收 2MB」撑不住。
    // 文件通道单次往返 14ms，socket 0ms，但每帧 2MB 的传输本身要几十毫秒，
    // 加上 App 侧解码，预览就卡。
    //
    // 改成：daemon 自己按固定帧率把最新帧写进磁盘双缓冲，App 直接读文件。
    // 全程 0 次命令往返，只做两次文件读（索引 + 帧）。
    //
    // 双缓冲怎么保证读不到半帧：
    //   daemon 只写「索引当前没指的那一块」，写完才把索引切过去；
    //   索引文件很小，用 rename 原子替换。
    //   读者拿到的索引永远指向一个已写完、且此刻没人写的缓冲区。
    //
    // 默认关闭（liveFps=0）：一直写盘会持续消耗 IO 和电，只有预览页打开时才开。

    private static volatile int liveFps = 0;
    private static volatile int liveScale = 3;
    private static volatile long liveSeq = 0;

    /**
     * 最后一帧缓存（按 liveScale 档位存）。
     *
     * 为什么必须有（实测）：FLAGS 改成 OWN_CONTENT_ONLY 后，虚拟屏上的应用**静止时
     * SurfaceFlinger 不再合成新帧**，ImageReader 队列是空的。连发 6 次 shot 全
     * "ok noframe"，点一下屏立刻出帧，再静止又没了——用户表现就是
     * 「投了应用却一直取帧中 / 退出重进变占位」。
     * 镜像模式下没这问题，是因为主屏一直在变、持续产帧。
     *
     * 所以取不到新帧时回落这份缓存：画面停在最后一帧，而不是变空白。
     * live 线程同理：没新帧就不写盘（索引不变 → App 侧 seq 不变 → 跳过重绘），
     * 静止时零 IO，既不卡也不费电。
     */
    private static volatile Frame lastFrame;

    private static void startLiveThread() {
        Thread t = new Thread(new Runnable() {
            public void run() {
                int buf = 0;
                while (true) {
                    try {
                        int fps = liveFps;
                        if (fps <= 0 || vd == null) {
                            Thread.sleep(200);
                            continue;
                        }
                        int gap = 1000 / Math.max(1, fps);
                        // 短等待：live 每帧都来取，等 600ms 会把 reader 长时间占住，
                        // 与 App 的 shot 命令互相抢帧（实测静止时表现为整轮空转+卡顿）。
                        Image img = grab(120);
                        if (img == null) {
                            // 屏幕静止没新帧：**不写盘**，保持上一次索引。
                            // App 读到 seq 不变就跳过重绘，画面自然停在最后一帧。
                            Thread.sleep(Math.max(30, gap));
                            continue;
                        }
                        try {
                            Frame f = copyFrame(img, liveScale);
                            lastFrame = f;
                            // 只写「索引没指的那块」：buf 就是要写的块
                            writeFrameFile(new File(dir, "f" + buf + ".raw"), f);
                            // 写完才切索引（rename 原子），读者不会读到半帧
                            writeText(new File(dir, "live"),
                                    (++liveSeq) + " " + f.w + " " + f.h + " " + buf + " "
                                            + System.currentTimeMillis());
                            buf = 1 - buf;
                        } finally {
                            img.close();
                        }
                        Thread.sleep(gap);
                    } catch (Throwable ignored) {
                        try { Thread.sleep(300); } catch (InterruptedException ignored2) { }
                    }
                }
            }
        }, "vd-live");
        t.setDaemon(true);
        t.start();
    }

    /** 写一整帧到文件（magic + 头部 + 裸像素）。双缓冲保证此刻无人读这个文件。 */
    private static void writeFrameFile(File target, Frame f) {
        try {
            FileOutputStream fo = new FileOutputStream(target);
            try {
                fo.write(("JVD1\n" + f.w + " " + f.h + " " + f.stridePx + " " + f.data.length + "\n")
                        .getBytes("UTF-8"));
                fo.write(f.data);
                fo.flush();
            } finally {
                fo.close();
            }
            target.setReadable(true, false);
        } catch (Throwable ignored) {
        }
    }

    public static void main(String[] args) {
        startedAt = System.currentTimeMillis();
        dir = new File(args.length > 0 ? args[0] : "/data/local/tmp/jishu_vd");
        logFile = new File(dir, "daemon.log");
        try {
            if (!dir.isDirectory() && !dir.mkdirs()) {
                log("cannot create dir " + dir);
                Runtime.getRuntime().halt(2);
            }
        } catch (Throwable t) {
            Runtime.getRuntime().halt(2);
        }
        log("start v2 pid=" + Process.myPid() + " dir=" + dir.getAbsolutePath());
        writePidFile();

        /*
         * 单例：用 abstract socket 名做互斥，而不是文件锁。
         *
         * 踩过的坑：原来用 FileLock，daemon 被 kill -9 后锁迟迟不释放，
         * 新 daemon 于是永远报 "ANOTHER DAEMON RUNNING" 起不来（实测踩到过）。
         * socket 名是内核独占资源：第二次 bind 必然 EADDRINUSE，进程一死立刻回收，
         * 天然就是一把不会残留的单例锁。
         *
         * bind 失败有两种原因，必须区分开，否则会把「socket 不可用」误判成「已有 daemon」：
         *  - 名字被占   → 真的已有 daemon，halt 退场
         *  - socket 不可用（SELinux 拦、名字被禁）→ 只跑文件通道，功能不受影响
         */
        LocalServerSocket server = bindSocket();
        if (server == null) {
            if (socketInUse) {
                // 名字被占 = 真的已有 daemon 在跑，本次直接退场
                log("exit: another daemon owns @" + SOCK_NAME);
                halt(0);
            }
            // socket 本身建不起来（被 SELinux 拦等）：只跑文件通道，功能不受影响，只是慢一点
            log("socket unavailable, file channel only");
        }
        clearStale();

        try {
            bootDisplayManager();
        } catch (Throwable t) {
            log("boot failed: " + describe(t));
            halt(4);
        }

        startStatusThread();
        startDrainThread();
        startLiveThread();
        startFileChannel();
        log("VDDAEMON started pid=" + Process.myPid()
                + (server != null ? " socket=@" + SOCK_NAME : " socket=off"));

        if (server != null) {
            final LocalServerSocket srv = server;
            while (true) {
                try {
                    final LocalSocket s = srv.accept();
                    Thread t = new Thread(new Runnable() {
                        public void run() { serve(s); }
                    }, "vd-conn");
                    t.setDaemon(true);
                    t.start();
                } catch (Throwable t) {
                    log("accept fail: " + describe(t));
                    try { Thread.sleep(200); } catch (InterruptedException ignored) { }
                }
            }
        } else {
            // 只跑文件通道：主线程保持存活
            while (true) {
                try { Thread.sleep(60000); } catch (InterruptedException ignored) { }
            }
        }
    }

    /**
     * 退出进程。
     *
     * 绝对不要用 System.exit()：在 app_process 环境里它会让 ART 在
     * RuntimeInit 收尾时崩成 SIGSEGV（日志里只有一句 "Segmentation fault"，
     * 完全看不出是正常退出，排查时极易误判成 dex 有问题）。
     * 用 halt 直接停 VM，干净且不留 core。
     */
    private static void halt(int code) {
        try { releaseAll(); } catch (Throwable ignored) { }
        try {
            writeText(new File(dir, "status"),
                    "idle " + Process.myPid() + " -1 0 0 0 " + System.currentTimeMillis());
        } catch (Throwable ignored) { }
        log("halt " + code);
        Runtime.getRuntime().halt(code);
    }

    // ------------------------------------------------------------------ 启动

    /**
     * 拿 system Context。
     *
     * 这里必须多级保险：app_process 环境没有正常 App 的启动流程，
     * 各家 ROM 对 ActivityThread.systemMain() 的处理不一样（实测本机 OP15 上它会抛异常）。
     * 一级失败就换下一级，全部失败才放弃，并把每一级的真实异常写进日志。
     */
    private static void bootDisplayManager() throws Exception {
        Class<?> at = Class.forName("android.app.ActivityThread");
        Context ctx = null;

        /*
         * 必须先给 main 线程建 Looper。
         *
         * 踩过的坑：ActivityThread.systemMain() 内部要 new Handler，
         * 没有 Looper 就直接抛 "Can't create handler inside thread
         * Thread[main,5,main] that has not called Looper.prepare()"，
         * 而这个异常被反射包成 InvocationTargetException，日志里只看得到
         * "systemMain fail: InvocationTargetException: null"，很容易误判成方法不可用。
         *
         * 注意这里只 prepare 不 loop：主线程要留给我们自己的 accept 循环。
         * 我们用的是 ImageReader 轮询而不是 OnImageAvailableListener，
         * 也没有注册 DisplayListener，所以不需要消息循环真的转起来。
         */
        try {
            android.os.Looper.prepareMainLooper();
            log("looper ready");
        } catch (Throwable t) {
            log("prepareMainLooper: " + describe(t));
        }

        // ① 标准路径：systemMain() 造一个 ActivityThread，再取 system context
        try {
            Object thread = at.getMethod("systemMain").invoke(null);
            if (thread != null) {
                ctx = (Context) at.getMethod("getSystemContext").invoke(thread);
            }
            if (ctx == null) log("boot① systemMain: no context");
        } catch (Throwable t) {
            log("boot① systemMain fail: " + describe(t));
        }

        // ② ContextImpl.createSystemContext(null)：绕过 ActivityThread 直接造系统 Context
        if (ctx == null) {
            try {
                Class<?> impl = Class.forName("android.app.ContextImpl");
                java.lang.reflect.Method m = impl.getDeclaredMethod("createSystemContext", at);
                m.setAccessible(true);
                ctx = (Context) m.invoke(null, new Object[]{null});
                if (ctx == null) log("boot② createSystemContext: null");
            } catch (Throwable t) {
                log("boot② createSystemContext fail: " + describe(t));
            }
        }

        // ③ AppGlobals.getInitialApplication()：process 里已经有人初始化过就能捡到
        if (ctx == null) {
            try {
                Class<?> g = Class.forName("android.app.AppGlobals");
                ctx = (Context) g.getMethod("getInitialApplication").invoke(null);
                if (ctx == null) log("boot③ getInitialApplication: null");
            } catch (Throwable t) {
                log("boot③ getInitialApplication fail: " + describe(t));
            }
        }

        if (ctx == null) throw new IllegalStateException("no system context (see daemon.log boot steps)");
        dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
        if (dm == null) throw new IllegalStateException("no DisplayManager");
        log("boot ok, displayManager=" + dm);
    }

    /** 异常链展开成一行，方便在 daemon.log 里一眼看出根因。 */
    private static String describe(Throwable t) {
        StringBuilder sb = new StringBuilder();
        int depth = 0;
        Throwable c = t;
        while (c != null && depth < 6) {
            if (depth > 0) sb.append(" <- ");
            sb.append(c.getClass().getSimpleName()).append(": ").append(c.getMessage());
            c = c.getCause();
            depth++;
        }
        return sb.toString();
    }

    private static RandomAccessFile lockRaf;
    private static FileLock lockRef;

    /** bind 失败的真正原因是「名字被占」时为 true。用来区分「已有 daemon」与「socket 不可用」。 */
    private static boolean socketInUse = false;

    /**
     * 绑定 daemon 的 abstract socket。
     *
     * 这个 bind 同时承担两件事：
     *  1. 通信服务端；2. 单例锁（名字被占 → 说明已有 daemon）。
     *
     * 为什么不用文件锁做单例：实测 FileLock 在 daemon 被 kill -9 后迟迟不释放，
     * 新 daemon 永远报 "ANOTHER DAEMON RUNNING" 起不来，只能手工删锁文件。
     * abstract socket 名是内核独占资源，进程一死立刻回收，不会残留。
     */
    private static LocalServerSocket bindSocket() {
        socketInUse = false;
        try {
            LocalServerSocket s = new LocalServerSocket(SOCK_NAME);
            log("socket ready @" + SOCK_NAME);
            return s;
        } catch (Throwable t) {
            String msg = String.valueOf(t.getMessage()).toLowerCase();
            String full = describe(t).toLowerCase();
            if (msg.contains("in use") || full.contains("in use") || full.contains("eaddrinuse")) {
                socketInUse = true;
                log("socket name in use -> another daemon owns it");
            } else {
                log("socket unavailable: " + describe(t));
            }
            return null;
        }
    }

    /** 写 pid 文件：给外部（shell/用户）看谁持有虚屏，也便于精确 kill。 */
    private static void writePidFile() {
        writeText(new File(dir, "pid"), String.valueOf(Process.myPid()));
    }

    private static void clearStale() {
        /*
         * 只清自己写的文件，绝不清 cmd。
         *
         * cmd 必须是 App 创建的：App 在 untrusted_app 域，daemon 在 root 域（本机是 u:r:ksu:s0）。
         * 实测 daemon 以 root 建出来的 cmd 是 644、owner root，App 根本写不进去
         * （Permission denied），文件通道就废了。反过来 App 建的 cmd 是 App 自己的 uid，
         * daemon 是 root 一定能读 —— 所以方向只能单向：App 写、daemon 读。
         *
         * 历史上这里 delete 了 status/cmd/result，注释是为了清「上一次的残留」。
         * 但残留问题已经用自增序号解决了（result 里带 #seq，App 只认自己那号），
         * 删文件反而会把 App 辛辛苦苦建好的、可写的 cmd 删掉，回到 root 建的不可写文件。
         */
        new File(dir, "status").delete();
    }

    /** 心跳 + 状态文件。格式与 v1 一致，便于 App 侧按老格式读。 */
    private static void startStatusThread() {
        Thread t = new Thread(new Runnable() {
            public void run() {
                while (true) {
                    writeStatusNow();
                    try { Thread.sleep(500); } catch (InterruptedException ignored) { }
                }
            }
        }, "vd-status");
        t.setDaemon(true);
        t.start();
    }

    /**
     * 立刻写一次 status。
     *
     * 光靠 500ms 心跳不够：App 在 create/resize/destroy 之后马上读 status 判断结果，
     * 那一瞬间心跳可能还没刷，读到的是旧状态（实测表现为「daemon 明明建屏成功，
     * App 却报创建失败」）。所以状态一变就同步刷一次，让 App 读到的一定是新值。
     */
    private static void writeStatusNow() {
        try {
            String state = vd == null ? "idle" : "running";
            String s = state + " " + Process.myPid() + " " + dispId + " "
                    + curW + " " + curH + " " + curDpi + " " + System.currentTimeMillis();
            writeText(new File(dir, "status"), s);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 定期把 ImageReader 队列里的旧帧丢掉。
     *
     * 不丢的后果：无人消费时 buffer 队列很快塞满，SurfaceFlinger 拿不到新 buffer，
     * 虚屏画面会长时间停在同一帧，连"点完没反应"都看不出来。
     */
    private static void startDrainThread() {
        Thread t = new Thread(new Runnable() {
            public void run() {
                while (true) {
                    try {
                        Thread.sleep(500);
                        ImageReader r = reader;
                        if (r == null) continue;
                        // 有人在取帧（截图/推流）就让路：两边都 acquireLatestImage
                        // 会互相把对方的 buffer 抢走，表现为截图偶发没有帧
                        if (System.currentTimeMillis() - lastGrabAt < 1500) continue;
                        Image img = r.acquireLatestImage();
                        if (img == null) continue;
                        /*
                         * 丢帧前必须先存一份。
                         * 上一版这里直接 close 丢掉：静止屏只有那一帧，被 drain 吃掉后
                         * 队列就彻底空了，shot 永远 noframe——这正是「投完应用变占位」的
                         * 直接推手之一。存进 lastFrame 后，丢的是队列里的旧 buffer，
                         * 缓存里仍留着可显示的最后一帧。
                         */
                        try {
                            lastFrame = copyFrame(img, liveScale > 0 ? liveScale : 3);
                        } catch (Throwable ignored) {
                        }
                        img.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }, "vd-drain");
        t.setDaemon(true);
        t.start();
    }

    // ------------------------------------------------------------------ 通道

    /**
     * 文件通道：轮询 cmd 文件，内容变了就执行并把结果写 result。
     *
     * 这条通道是 socket 不可用时的兜底（SELinux 下 untrusted_app 连不上 su 域的
     * abstract socket 时就走这里）。关键是**两侧都不 fork su**：
     * 目录在 App 私有目录，App 直接写、daemon 以 root 读，纯文件 IO。
     *
     * 用序号而不是 mtime 判新：同一毫秒内连发两条命令时 mtime 不变，
     * 旧实现会漏掉第二条；序号单调递增，绝不会漏。
     * 序号由 App 生成，cmd 内容形如 "#12 create 1080 2376 480"，
     * result 回 "#12 ok created 69 ..."；App 只认自己那号，不会把上一条的结果当这条的。
     */
    private static void startFileChannel() {
        Thread t = new Thread(new Runnable() {
            public void run() {
                long lastSeq = -1;
                /*
                 * 自适应轮询间隔。
                 *
                 * 原来固定 sleep(12)：一条命令的额外延迟平均 6ms、最坏 12ms，
                 * 而一次 launch 要连发 8 条左右，光通道等待就吃掉 ~100ms。
                 * 直接改死 5ms 又会把常驻进程推到 200Hz 唤醒——空闲时也在白耗电。
                 *
                 * 折中：最近 2 秒内有命令流过就用 5ms（连发场景快），
                 * 否则放宽到 20ms（空闲时 50Hz，可忽略）。命令是「一条接一条」来的，
                 * 所以第一次慢 20ms 之后，后续几条都能吃到 5ms 的档。
                 */
                long lastCmdAt = 0L;
                while (true) {
                    try {
                        boolean hot = System.currentTimeMillis() - lastCmdAt < 2000L;
                        Thread.sleep(hot ? 5 : 20);
                        File cmd = new File(dir, "cmd");
                        if (!cmd.isFile()) continue;
                        String text = readText(cmd);
                        if (text == null) continue;
                        text = text.trim();
                        if (text.isEmpty()) continue;
                        long seq = -1;
                        String body = text;
                        if (text.startsWith("#")) {
                            int sp = text.indexOf(' ');
                            if (sp > 0) {
                                try { seq = Long.parseLong(text.substring(1, sp)); } catch (Throwable ignored) { }
                                body = text.substring(sp + 1).trim();
                            }
                        }
                        if (seq < 0) {
                            // 没带序号的老格式：退回用内容判重
                            if (text.equals(lastBody)) continue;
                            lastBody = text;
                        } else {
                            if (seq == lastSeq) continue;
                            lastSeq = seq;
                        }
                        if (body.isEmpty()) continue;
                        // 有命令进来就记一下时间：后面 2 秒内走 5ms 快档（连发场景的关键）
                        lastCmdAt = System.currentTimeMillis();
                        String out;
                        try {
                            out = handle(body, null);
                        } catch (Throwable e) {
                            out = "err " + e;
                        }
                        if (out == null) out = "err binary unsupported on file channel";
                        if (seq >= 0) out = "#" + seq + " " + out;
                        writeText(new File(dir, "result"), out);
                    } catch (Throwable ignored) {
                    }
                }
            }
        }, "vd-file");
        t.setDaemon(true);
        t.start();
    }

    private static volatile String lastBody = "";

    private static void serve(LocalSocket s) {
        OutputStream out = null;
        try {
            s.setSoTimeout(120000);
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
            out = s.getOutputStream();
            String line;
            while ((line = in.readLine()) != null) {
                String cmd = line.trim();
                if (cmd.isEmpty()) continue;
                if (cmd.equals("exit")) {
                    writeLine(out, "ok exit");
                    out.flush();
                    shutdown(0);
                    return;
                }
                String resp;
                try {
                    resp = handle(cmd, out);
                } catch (Throwable t) {
                    resp = "err " + t;
                }
                if (resp != null) {
                    writeLine(out, resp);
                    out.flush();
                }
                if (resp != null && resp.equals("__exit__")) {
                    shutdown(0);
                    return;
                }
            }
        } catch (Throwable t) {
            // 客户端正常关闭也算异常路径，不刷日志
        } finally {
            try { if (out != null) out.flush(); } catch (Throwable ignored) { }
            try { s.close(); } catch (Throwable ignored) { }
        }
    }

    // ------------------------------------------------------------------ 命令

    /** 执行一条命令；二进制体（帧/流）直接写 out。返回值是文本回复，null 表示已自行回复。 */
    private static String handle(String cmd, OutputStream out) throws Exception {
        String[] p = cmd.split("\\s+");
        String op = p[0];

        if (op.equals("ping")) return "ok pong " + dispId + " v" + PROTO;
        if (op.equals("status")) {
            return "ok status " + dispId + " " + curW + " " + curH + " " + curDpi
                    + " " + System.currentTimeMillis();
        }
        if (op.equals("create")) {
            if (p.length < 4) return "err usage: create <w> <h> <dpi>";
            int w = clamp(num(p[1], 1080), 320, MAX_W);
            int h = clamp(num(p[2], 2376), 320, MAX_H);
            int d = clamp(num(p[3], 480), 72, 640);
            synchronized (LOCK) {
                applySize(w, h, d);
            }
            // 状态一变立刻刷 status：App 紧接着就会读它判断结果，
            // 等心跳（500ms）会读到旧值，表现为「daemon 建好了屏，App 却报创建失败」
            writeStatusNow();
            log("created displayId=" + dispId + " " + w + "x" + h + "@" + d);
            return "ok created " + dispId + " " + curW + " " + curH + " " + curDpi;
        }
        if (op.equals("resize")) {
            if (vd == null) return "err no display";
            int w = clamp(num(p.length > 1 ? p[1] : null, curW), 320, MAX_W);
            int h = clamp(num(p.length > 2 ? p[2] : null, curH), 320, MAX_H);
            int d = clamp(num(p.length > 3 ? p[3] : null, curDpi), 72, 640);
            if (w == curW && h == curH && d == curDpi) {
                return "ok unchanged " + dispId + " " + curW + " " + curH + " " + curDpi;
            }
            synchronized (LOCK) {
                applySize(w, h, d);
            }
            writeStatusNow();
            log("resized " + w + "x" + h + "@" + d);
            return "ok resized " + dispId + " " + curW + " " + curH + " " + curDpi;
        }
        if (op.equals("destroy")) {
            synchronized (LOCK) {
                if (vd == null && reader == null) return "ok nothing";
                releaseAll();
            }
            writeStatusNow();
            return "ok destroyed";
        }
        if (op.equals("frame")) {
            if (out == null) return "err binary on file channel unsupported";
            int scale = clamp(num(p.length > 1 ? p[1] : null, 1), 1, 8);
            Image img = grab();
            if (img == null) {
                Frame c = lastFrame;
                if (c == null) return "ok noframe";
                writeLine(out, "ok frame " + c.w + " " + c.h + " " + c.stridePx + " " + c.data.length);
                out.write(c.data);
                out.flush();
                return null;
            }
            try {
                Frame f = copyFrame(img, scale);
                lastFrame = f;
                writeLine(out, "ok frame " + f.w + " " + f.h + " " + f.stridePx + " " + f.data.length);
                out.write(f.data);
                out.flush();
            } finally {
                img.close();
            }
            return null;
        }
        if (op.equals("shot")) {
            if (p.length < 2) return "err usage: shot <path> [scale]";
            /*
             * scale 默认 2：原尺寸 1440x3168 的一帧裸 RGBA 是 **18MB**，
             * 写盘 + App 读盘 + 解码三笔开销叠起来，预览必然卡。
             * 预览只需要看得清界面，1/2 边长就能把数据量压到 1/4（约 4.5MB）。
             * 需要原画质时显式传 1。
             */
            int scale = clamp(num(p.length > 2 ? p[2] : null, 2), 1, 8);
            Image img = grab();
            if (img == null) {
                // 静止屏没新帧 → 回落最后一帧缓存，别让用户看空白
                Frame c = lastFrame;
                if (c == null) return "ok noframe";
                FileOutputStream fo2 = new FileOutputStream(new File(p[1]));
                try {
                    fo2.write(("JVD1\n" + c.w + " " + c.h + " " + c.stridePx + " " + c.data.length + "\n").getBytes("UTF-8"));
                    fo2.write(c.data);
                    fo2.flush();
                } finally {
                    fo2.close();
                }
                return "ok raw " + c.w + " " + c.h + " " + c.stridePx + " " + c.data.length;
            }
            try {
                Frame f = copyFrame(img, scale);
                lastFrame = f;
                FileOutputStream fo = new FileOutputStream(new File(p[1]));
                try {
                    fo.write(("JVD1\n" + f.w + " " + f.h + " " + f.stridePx + " " + f.data.length + "\n").getBytes("UTF-8"));
                    fo.write(f.data);
                    fo.flush();
                } finally {
                    fo.close();
                }
                return "ok raw " + f.w + " " + f.h + " " + f.stridePx + " " + f.data.length;
            } finally {
                img.close();
            }
        }
        if (op.equals("stream")) {
            if (out == null) return "err binary on file channel unsupported";
            if (vd == null) return "err no display";
            int fps = clamp(num(p.length > 1 ? p[1] : null, 4), 1, 30);
            int scale = clamp(num(p.length > 2 ? p[2] : null, 2), 1, 8);
            long gap = 1000L / fps;
            // 先把表头发出去：App 拿到宽高才能建 Bitmap
            writeLine(out, "ok stream " + (curW / scale) + " " + (curH / scale) + " " + (curW / scale));
            out.flush();
            int sent = 0;
            long lastSentAt = 0;
            while (true) {
                Image img = grab();
                if (img == null) {
                    if (System.currentTimeMillis() - lastSentAt > 3000) return null;
                    try { Thread.sleep(20); } catch (InterruptedException ignored) { }
                    continue;
                }
                try {
                    Frame f = copyFrame(img, scale);
                    // 帧头带长度，App 侧不用猜
                    out.write(("F " + f.data.length + "\n").getBytes("UTF-8"));
                    out.write(f.data);
                    out.flush();
                    sent++;
                    lastSentAt = System.currentTimeMillis();
                } finally {
                    img.close();
                }
                if (sent > 0 && vd == null) return null;
                long used = System.currentTimeMillis() - lastSentAt;
                if (used < gap) {
                    try { Thread.sleep(gap - used); } catch (InterruptedException ignored) { }
                }
            }
        }
        if (op.equals("live")) {
            // live <fps> <scale>：磁盘双缓冲推帧开关。fps=0 关闭。
            // App 侧预览页打开时开、离开时关，不做常驻（常驻会持续吃 IO 与电）。
            int fps = clamp(num(p.length > 1 ? p[1] : null, 0), 0, 20);
            int scale = clamp(num(p.length > 2 ? p[2] : null, 3), 1, 8);
            liveScale = scale;
            liveFps = fps;
            if (fps <= 0) {
                // 关掉就把文件清掉，别把几 MB 的裸帧留在用户存储里
                new File(dir, "f0.raw").delete();
                new File(dir, "f1.raw").delete();
                new File(dir, "live").delete();
                return "ok live off";
            }
            if (vd == null) {
                liveFps = 0;
                return "err no display";
            }
            return "ok live " + fps + " " + scale;
        }
        if (op.equals("exit")) return "__exit__";
        return "err unknown: " + op;
    }

    // ------------------------------------------------------------------ 屏操作

    private static void applySize(int w, int h, int dpi) throws Exception {
        // 换尺寸/换屏：旧帧的宽高已经不对，必须丢缓存，否则会画花
        lastFrame = null;
        ImageReader old = reader;
        // 尺寸变了必须换 reader：ImageReader 的宽高在构造后不可改
        ImageReader nr = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3);
        if (vd == null) {
            vd = dm.createVirtualDisplay(NAME, w, h, dpi, nr.getSurface(), FLAGS, null, null);
            if (vd == null) {
                nr.close();
                throw new IllegalStateException("createVirtualDisplay returned null");
            }
            dispId = vd.getDisplay().getDisplayId();
        } else {
            // 顺序不能反：先给新 surface，再 resize，最后才关旧 reader；
            // 先关旧的会让 SurfaceFlinger 拿不到 buffer，画面会黑掉
            vd.setSurface(nr.getSurface());
            vd.resize(w, h, dpi);
            dispId = vd.getDisplay().getDisplayId();
        }
        reader = nr;
        if (old != null) {
            try { old.close(); } catch (Throwable ignored) { }
        }
        curW = w;
        curH = h;
        curDpi = dpi;
    }

    private static void releaseAll() {
        try { if (vd != null) vd.release(); } catch (Throwable t) { log("release fail: " + t); }
        vd = null;
        dispId = -1;
        try { if (reader != null) reader.close(); } catch (Throwable ignored) { }
        reader = null;
        curW = 0;
        curH = 0;
        curDpi = 0;
    }

    /**
     * 取最新一帧。
     *
     * 不能只 acquireLatestImage 一次：create 之后 SurfaceFlinger 要过一会儿才把首帧
     * 推进队列，resize 之后同样有短暂空窗。原来直接返回 null，调用方看到的是
     * "ok noframe" —— 用户表现就是「刚开虚拟屏点刷新，提示取不到画面」。
     * 这里最多等 [waitMs]，正常情况下一两帧内就有；真没画面也不会卡住太久。
     */
    private static Image grab() {
        return grab(600);
    }

    private static Image grab(long waitMs) {
        ImageReader r = reader;
        if (r == null) return null;
        long deadline = System.currentTimeMillis() + waitMs;
        while (true) {
            try {
                Image img = r.acquireLatestImage();
                if (img != null) {
                    lastGrabAt = System.currentTimeMillis();
                    return img;
                }
            } catch (Throwable t) {
                // acquire 失败（比如 buffer 正被 SurfaceFlinger 持有）时稍等再试
            }
            if (System.currentTimeMillis() >= deadline) return null;
            try { Thread.sleep(25); } catch (InterruptedException ignored) { }
        }
    }

    private static final class Frame {
        int w, h, stridePx;
        byte[] data;
    }

    /**
     * 从 Image 拷出裸 RGBA 字节。
     *
     * scale>1 时按整数步长做最近邻下采样：这比"全量传给 App 再缩"省 9 倍带宽，
     * 预览只需要看得清界面，不需要原画质。
     */
    private static Frame copyFrame(Image img, int scale) {
        Frame f = new Frame();
        Image.Plane plane = img.getPlanes()[0];
        ByteBuffer buf = plane.getBuffer();
        int rowStride = plane.getRowStride();
        int pixStride = plane.getPixelStride();
        int srcW = img.getWidth();
        int srcH = img.getHeight();
        if (scale < 1) scale = 1;

        int outW = Math.max(1, srcW / scale);
        int outH = Math.max(1, srcH / scale);
        f.w = outW;
        f.h = outH;
        f.stridePx = outW;
        byte[] dst = new byte[outW * outH * 4];
        // 用绝对 get：buffer 的 position 不一定在 0
        int base = buf.position();
        byte[] row = new byte[srcW * pixStride];
        int di = 0;
        for (int y = 0; y < outH; y++) {
            int sy = y * scale;
            buf.position(base + sy * rowStride);
            int need = Math.min(row.length, buf.remaining());
            buf.get(row, 0, need);
            for (int x = 0; x < outW; x++) {
                int si = x * scale * pixStride;
                if (si + 3 >= row.length) break;
                dst[di] = row[si];
                dst[di + 1] = row[si + 1];
                dst[di + 2] = row[si + 2];
                dst[di + 3] = row[si + 3];
                di += 4;
            }
        }
        f.data = dst;
        return f;
    }

    // ------------------------------------------------------------------ 工具

    private static int num(String s, int def) {
        if (s == null) return def;
        try { return Integer.parseInt(s.trim()); } catch (Throwable t) { return def; }
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    /**
     * 退出进程（socket 收到 exit 命令时）。
     *
     * 不能用 System.exit()：app_process 下它会让 ART 在 RuntimeInit 收尾时崩成
     * SIGSEGV，日志里只剩一句 "Segmentation fault"，排查时极易误判成 dex 有问题。
     */
    private static void shutdown(int code) {
        halt(code);
    }

    private static void writeLine(OutputStream out, String s) throws IOException {
        out.write((s + "\n").getBytes("UTF-8"));
    }

    /** 日志：带大小上限，避免 daemon 跑几天把用户存储写满。 */
    private static synchronized void log(String msg) {
        try {
            if (logFile == null) return;
            if (logFile.length() > 256 * 1024) {
                // 超限就只留后半截
                RandomAccessFile raf = new RandomAccessFile(logFile, "rw");
                try {
                    long keep = 64 * 1024;
                    long len = raf.length();
                    byte[] tail = new byte[(int) keep];
                    raf.seek(len - keep);
                    raf.readFully(tail);
                    raf.setLength(0);
                    raf.write(tail);
                } finally {
                    raf.close();
                }
            }
            FileOutputStream fo = new FileOutputStream(logFile, true);
            try {
                fo.write((System.currentTimeMillis() + " " + msg + "\n").getBytes("UTF-8"));
                fo.flush();
            } finally {
                fo.close();
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 原子写：先写 .tmp 再 rename。
     *
     * 必须原子，否则 App 侧可能读到写了一半的内容（心跳每 500ms 一次，
     * 撞上窗口的概率不低），表现为偶发解析失败、误判 daemon 死了。
     */
    private static void writeText(File f, String s) {
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        try {
            FileOutputStream fo = new FileOutputStream(tmp);
            try {
                fo.write(s.getBytes("UTF-8"));
                fo.flush();
            } finally {
                fo.close();
            }
            // 本进程是 root、App 是 untrusted_app，默认 umask 可能给 600，
            // 那样 App 读到空文件会误判 daemon 死亡，这里强制放开读权限
            tmp.setReadable(true, false);
            if (!tmp.renameTo(f)) {
                // 极少数文件系统不支持覆盖式 rename，退回直接覆盖写
                f.delete();
                if (!tmp.renameTo(f)) {
                    FileOutputStream fo2 = new FileOutputStream(f);
                    try {
                        fo2.write(s.getBytes("UTF-8"));
                        fo2.flush();
                    } finally {
                        fo2.close();
                    }
                }
            }
            f.setReadable(true, false);
        } catch (Throwable ignored) {
        }
    }

    private static String readText(File f) {
        try {
            RandomAccessFile raf = new RandomAccessFile(f, "r");
            try {
                int len = (int) Math.min(raf.length(), 8192);
                byte[] b = new byte[len];
                raf.readFully(b);
                return new String(b, "UTF-8");
            } finally {
                raf.close();
            }
        } catch (Throwable t) {
            return null;
        }
    }
}
