import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;

/**
 * 通道压力与延迟测试（只在开发时用，不进 APK）。
 *
 * 测三件事：
 *  1. socket 通道单条命令往返耗时（主要看是不是真的 <5ms）
 *  2. 文件通道单条命令往返耗时（socket 不可用时的兜底要能接受）
 *  3. 取帧耗时（预览流畅度的关键）
 */
public final class ChannelBench {

    public static void main(String[] args) throws Exception {
        String dirPath = args.length > 0 ? args[0] : "/data/user/0/dev.jishu.agent/files/jishu_vd";
        String name = args.length > 1 ? args[1] : "jishu-vd-sock";

        System.out.println("== socket ==");
        LocalSocket s = null;
        try {
            s = new LocalSocket();
            s.connect(new LocalSocketAddress(name, LocalSocketAddress.Namespace.ABSTRACT));
            s.setSoTimeout(8000);
            OutputStream out = s.getOutputStream();
            InputStream in = s.getInputStream();
            // 预热一次
            rtt(s, out, in, "ping");
            long sum = 0;
            int n = 30;
            for (int i = 0; i < n; i++) sum += rtt(s, out, in, "ping");
            System.out.println("ping x" + n + " avg=" + (sum / n) + "ms");
            System.out.println("create -> " + rtt2(s, out, in, "create 1080 2376 480"));
            // 取帧耗时（含 10MB 传输）
            long t0 = System.currentTimeMillis();
            String hdr = rtt2(s, out, in, "frame 1");
            byte[] body = readBody(in, hdr);
            long t1 = System.currentTimeMillis();
            System.out.println("frame scale=1 -> " + hdr + " body=" + (body == null ? -1 : body.length)
                    + " " + (t1 - t0) + "ms");
            long t2 = System.currentTimeMillis();
            String hdr2 = rtt2(s, out, in, "frame 3");
            byte[] b2 = readBody(in, hdr2);
            long t3 = System.currentTimeMillis();
            System.out.println("frame scale=3 -> " + hdr2 + " body=" + (b2 == null ? -1 : b2.length)
                    + " " + (t3 - t2) + "ms");
            System.out.println("destroy -> " + rtt2(s, out, in, "destroy"));
        } catch (Throwable t) {
            System.out.println("socket FAIL " + t.getClass().getSimpleName() + ": " + t.getMessage());
        } finally {
            if (s != null) try { s.close(); } catch (Throwable ignored) { }
        }

        System.out.println("== file channel ==");
        File dir = new File(dirPath);
        File cmd = new File(dir, "cmd");
        File res = new File(dir, "result");
        long sum = 0;
        int n = 20;
        int okCount = 0;
        for (int i = 0; i < n; i++) {
            long seq = 900000 + i;
            long t0 = System.currentTimeMillis();
            writeText(cmd, "#" + seq + " ping");
            String got = null;
            while (System.currentTimeMillis() - t0 < 4000) {
                String r = readText(res);
                if (r != null && r.startsWith("#" + seq + " ")) { got = r; break; }
                Thread.sleep(2);
            }
            long t1 = System.currentTimeMillis();
            if (got != null) { sum += (t1 - t0); okCount++; }
        }
        System.out.println("ping x" + n + " ok=" + okCount + " avg=" + (okCount > 0 ? sum / okCount : -1) + "ms");
        System.out.println("create -> " + fileCmd(cmd, res, 900100, "create 1080 2376 480"));
        long t0 = System.currentTimeMillis();
        String shot = fileCmd(cmd, res, 900101, "shot " + new File(dir, "bench.raw").getAbsolutePath());
        long t1 = System.currentTimeMillis();
        System.out.println("shot -> " + shot + " " + (t1 - t0) + "ms");
        System.out.println("destroy -> " + fileCmd(cmd, res, 900102, "destroy"));
        System.out.println("status -> " + readText(new File(dir, "status")));
    }

    private static long rtt(LocalSocket s, OutputStream out, InputStream in, String cmd) throws Exception {
        long t0 = System.currentTimeMillis();
        writeLine(out, cmd);
        readLine(in);
        return System.currentTimeMillis() - t0;
    }

    private static String rtt2(LocalSocket s, OutputStream out, InputStream in, String cmd) throws Exception {
        writeLine(out, cmd);
        return readLine(in);
    }

    private static byte[] readBody(InputStream in, String hdr) throws Exception {
        if (hdr == null || !hdr.startsWith("ok")) return null;
        String[] p = hdr.trim().split(" ");
        int len = Integer.parseInt(p[p.length - 1]);
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int r = in.read(buf, off, len - off);
            if (r <= 0) break;
            off += r;
        }
        return off == len ? buf : null;
    }

    private static String fileCmd(File cmd, File res, long seq, String body) throws Exception {
        long t0 = System.currentTimeMillis();
        writeText(cmd, "#" + seq + " " + body);
        while (System.currentTimeMillis() - t0 < 5000) {
            String r = readText(res);
            if (r != null && r.startsWith("#" + seq + " ")) return r.substring(("#" + seq + " ").length()) + " (" + (System.currentTimeMillis() - t0) + "ms)";
            Thread.sleep(2);
        }
        return "TIMEOUT";
    }

    private static void writeLine(OutputStream out, String s) throws Exception {
        out.write((s + "\n").getBytes("UTF-8"));
        out.flush();
    }

    private static String readLine(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            sb.append((char) c);
        }
        return sb.toString();
    }

    private static void writeText(File f, String s) throws Exception {
        RandomAccessFile raf = new RandomAccessFile(f, "rw");
        try {
            raf.setLength(0);
            raf.write(s.getBytes("UTF-8"));
        } finally {
            raf.close();
        }
    }

    private static String readText(File f) {
        try {
            if (!f.isFile()) return null;
            FileInputStream in = new FileInputStream(f);
            try {
                byte[] b = new byte[(int) Math.min(f.length(), 4096)];
                int n = in.read(b);
                return n <= 0 ? null : new String(b, 0, n, "UTF-8").trim();
            } finally {
                in.close();
            }
        } catch (Throwable t) {
            return null;
        }
    }
}
