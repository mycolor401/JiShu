import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.File;

/**
 * 最小验证客户端：连 jishu-vd-sock 握手后发 ping，看能不能通。
 *
 * 用法：VdClient [socket名] [token文件路径] [token]
 *   - 协议 v6 起 socket 第一条命令必须是 `auth <token>`，token 由 daemon 启动时
 *     写到传入的通信目录（通常是 App 私有 dir/jishu_vd/token）；
 *   - 不给 token 时会去读默认路径的 token 文件（调试时最常用）。
 *   不握手的话 daemon 会直接回 `err auth required` 并断开 —— 这是预期行为。
 */
public final class VdClient {
    public static void main(String[] args) {
        String name = args.length > 0 ? args[0] : "jishu-vd-sock";
        String tokenPath = args.length > 1 ? args[1] : null;
        String token = args.length > 2 ? args[2] : null;
        try {
            if (token == null) {
                if (tokenPath == null) {
                    // 默认：App 私有通信目录（调试时按实际路径传第 2 个参数覆盖）
                    tokenPath = "/data/user/0/dev.jishu.agent/files/jishu_vd/token";
                }
                File tf = new File(tokenPath);
                if (tf.isFile()) {
                    java.io.BufferedReader br = new java.io.BufferedReader(
                            new java.io.InputStreamReader(new java.io.FileInputStream(tf), "UTF-8"));
                    try { token = br.readLine(); } finally { br.close(); }
                    if (token != null) token = token.trim();
                }
            }
            if (token == null || token.isEmpty()) {
                System.out.println("RESULT fail no token (pass token file path or token string)");
                return;
            }
            LocalSocket s = new LocalSocket();
            s.connect(new LocalSocketAddress(name, LocalSocketAddress.Namespace.ABSTRACT));
            OutputStream out = s.getOutputStream();
            InputStream in = s.getInputStream();
            long t0 = System.currentTimeMillis();
            // 必须先握手
            out.write(("auth " + token + "\n").getBytes("UTF-8"));
            out.flush();
            String authReply = readLine(in);
            if (authReply == null || !authReply.startsWith("ok auth")) {
                System.out.println("RESULT fail auth rejected: " + authReply);
                s.close();
                return;
            }
            out.write("ping\n".getBytes("UTF-8"));
            out.flush();
            String reply = readLine(in);
            long t1 = System.currentTimeMillis();
            System.out.println("RESULT ok " + (reply == null ? "(no reply)" : reply)
                    + " rtt=" + (t1 - t0) + "ms");
            s.close();
        } catch (Throwable t) {
            System.out.println("RESULT fail " + t.getClass().getName() + ": " + t.getMessage());
        }
    }

    private static String readLine(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            sb.append((char) c);
        }
        return sb.length() == 0 ? null : sb.toString();
    }
}
