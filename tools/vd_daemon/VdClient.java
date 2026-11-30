import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import java.io.InputStream;
import java.io.OutputStream;

/** 最小验证客户端：连 jishu-vd-sock 发 ping，看能不能通。 */
public final class VdClient {
    public static void main(String[] args) {
        String name = args.length > 0 ? args[0] : "jishu-vd-sock";
        try {
            LocalSocket s = new LocalSocket();
            s.connect(new LocalSocketAddress(name, LocalSocketAddress.Namespace.ABSTRACT));
            OutputStream out = s.getOutputStream();
            InputStream in = s.getInputStream();
            long t0 = System.currentTimeMillis();
            out.write("ping\n".getBytes("UTF-8"));
            out.flush();
            StringBuilder sb = new StringBuilder();
            int c;
            while ((c = in.read()) >= 0) {
                if (c == '\n') break;
                sb.append((char) c);
            }
            long t1 = System.currentTimeMillis();
            System.out.println("RESULT ok " + sb + " rtt=" + (t1 - t0) + "ms");
            s.close();
        } catch (Throwable t) {
            System.out.println("RESULT fail " + t.getClass().getName() + ": " + t.getMessage());
        }
    }
}
