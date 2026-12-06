package com.carcast.gw;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.net.ServerSocket;
import java.security.KeyStore;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 局域网 HTTP 服务（v1.4）。
 *
 *   /              接收页（内置于 assets）
 *   /stream        MJPEG 长连接；无新帧超过 3 秒主动结束响应，避免连接挂死（r11）
 *   /frame.jpg     最新单帧，供不支持 multipart 的内核轮询降级
 *   /stats         运行统计（保留兼容）
 *   /api/status    轻量状态，供接收页探测循环（A 方案）
 *
 * 连接管理：clients 表记录"最后一次成功写出帧"的时间，sweep 线程淘汰长期无写出的连接（r9）。
 */
public class HttpServer {

    private static final int NO_FRAME_TIMEOUT_MS = 12000;   // 采集短暂停顿（切 App/转屏/锁屏）不该立刻断流
    private static final int IDLE_TIMEOUT_MS = 30000;       // 长连接 30s 没有写出才清掉
    private static final int SWEEP_INTERVAL_MS = 5000;
    private static final String BOUNDARY = "--carcastframe";

    private static final String P12_PASS = "carcast123";

    private final Context ctx;
    private ServerSocket serverSocket;
    private SSLServerSocket sslSocket;
    private Thread acceptThread;
    private Thread sweepThread;
    private volatile boolean running = false;
    private byte[] pageHtml;

    /** 握手失败合并用：同档 5 秒内只记第一条 */
    private long tlsFailAt = 0L;
    private int tlsFailN = 0;

    /** socket -> 最后一次成功写出帧的时间戳 */
    private final Map<Socket, Long> clients = new ConcurrentHashMap<Socket, Long>();

    public HttpServer(Context c) {
        this.ctx = c.getApplicationContext();
    }

    /**
     * 主端口直接讲 TLS，另开一个明文端口兜底。
     *
     * 依据：车机诊断日志里 tcp_in 全是 via=http（连的是 8080），紧跟着一条 tls_probe ——
     * 说明车机浏览器把 http://IP:8080 自动升级成 https://IP:8080 再连，明文端口上收到的是 TLS ClientHello。
     * 所以主入口必须在 8080 上就能完成 TLS 握手，省得用户去车机上另找一个端口。
     */
    /**
     * 只讲 TLS。
     *
     * 车机浏览器会把 http:// 地址自动升级成 https:// 再去连（日志里 8080 收到的是 TLS ClientHello），
     * 明文入口没有任何用处，按用户要求删掉：只需要一套 TLS 监听。
     */
    public int start(int port) throws IOException {
        pageHtml = loadPage();
        running = true;

        int[] tlsCandidates = {port, 8443, 8444, 9443};
        for (int i = 0; i < tlsCandidates.length && sslSocket == null; i++) {
            try {
                sslSocket = createSslServer(tlsCandidates[i]);
                Live.sslPort = tlsCandidates[i];
                final SSLServerSocket bound = sslSocket;
                Thread st = new Thread(new Runnable() {
                    public void run() {
                        acceptLoop(bound, true);
                    }
                }, "carcast-https");
                st.setDaemon(true);
                st.start();
                DiagLog.log("https_start", "port=" + tlsCandidates[i]);
            } catch (Throwable e) {
                DiagLog.log("https_failed", "port=" + tlsCandidates[i] + " " + e.getClass().getSimpleName());
            }
        }

        if (sslSocket == null) {
            running = false;
            throw new IOException("8080/8443 都不可用");
        }
        Live.port = Live.sslPort;

        sweepThread = new Thread(new Runnable() {
            public void run() {
                sweepLoop();
            }
        }, "carcast-sweep");
        sweepThread.setDaemon(true);
        sweepThread.start();

        Live.tcpIn = 0;
        Live.requests = 0;
        Live.tlsProbe = 0;
        Live.lastReq = null;
        DiagLog.log("serve_ready", "https=" + Live.sslPort);
        return Live.sslPort;
    }

    public void stop() {
        running = false;
        ServerSocket s = serverSocket;
        serverSocket = null;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
        SSLServerSocket ss = sslSocket;
        sslSocket = null;
        Live.sslPort = 0;
        if (ss != null) {
            try {
                ss.close();
            } catch (IOException ignored) {
            }
        }
        closeAll();
        DiagLog.log("http_stop", "clients=" + clients.size());
    }

    public int activeClients() {
        return clients.size();
    }

    // ---------------- 内部 ----------------

    private void closeAll() {
        Iterator<Socket> it = clients.keySet().iterator();
        while (it.hasNext()) {
            Socket s = it.next();
            try {
                s.close();
            } catch (Exception ignored) {
            }
            it.remove();
        }
        Live.clients = 0;
    }

    private void sweepLoop() {
        while (running) {
            sleep(SWEEP_INTERVAL_MS);
            long now = System.currentTimeMillis();
            Iterator<Map.Entry<Socket, Long>> it = clients.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<Socket, Long> e = it.next();
                long idle = now - e.getValue();
                if (idle > IDLE_TIMEOUT_MS) {
                    try {
                        e.getKey().close();
                    } catch (Exception ignored) {
                    }
                    it.remove();
                    DiagLog.log("client_swept", "idle=" + idle + "ms left=" + clients.size());
                }
            }
            Live.clients = clients.size();
        }
    }

    private byte[] loadPage() {
        InputStream in = null;
        try {
            in = ctx.getAssets().open("receiver.html");
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            // 把页面里的版本占位符替换成真实版本：
            // 车机页据此与 /api/status 比对，装了新版但页面没重载时会自动刷新一次
            String body = new String(bo.toByteArray(), "UTF-8")
                    .replace("__CARCAST_VER__", Live.VERSION);
            return body.getBytes("UTF-8");
        } catch (Exception e) {
            DiagLog.log("page_load_failed", String.valueOf(e));
            return "<html><meta charset=utf-8><body style='background:#000;color:#fff;font:16px sans-serif'>接收页资源缺失</body></html>".getBytes();
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    private SSLServerSocket createSslServer(int port) throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        InputStream in = ctx.getAssets().open("carcast.p12");
        try {
            ks.load(in, P12_PASS.toCharArray());
        } finally {
            in.close();
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, P12_PASS.toCharArray());
        SSLContext sc = SSLContext.getInstance("TLS");
        sc.init(kmf.getKeyManagers(), null, null);
        SSLServerSocket ss = (SSLServerSocket) sc.getServerSocketFactory().createServerSocket(port, 24);
        ss.setNeedClientAuth(false);
        return ss;
    }

    private void acceptLoop(final ServerSocket ss, final boolean ssl) {
        while (running) {
            try {
                final Socket socket = ss.accept();
                Thread t = new Thread(new Runnable() {
                    public void run() {
                        serve(socket, ssl);
                    }
                }, "carcast-conn");
                t.setDaemon(true);
                t.start();
            } catch (Exception e) {
                if (!running) break;
                if (ss.isClosed()) {
                    DiagLog.log("accept_closed", "监听已关闭，accept 循环退出");
                    break;
                }
                DiagLog.log("accept_err", e.getClass().getSimpleName() + ": " + brief(e.getMessage()));
                sleep(120);
            }
        }
    }

    private void serve(Socket socket, boolean ssl) {
        boolean registered = false;
        String peer = "-";
        try {
            socket.setTcpNoDelay(true);
            peer = socket.getInetAddress() == null ? "-" : socket.getInetAddress().getHostAddress();
            // 任何 TCP 连接都记一笔：车机到底有没有摸到手机，看这条就够了
            Live.tcpIn++;
            // 预连接很多，全记会把日志窗口刷满：只留前 5 条与每 20 次
            if (Live.tcpIn <= 5 || Live.tcpIn % 20 == 0) {
                DiagLog.log("tcp_in", "peer=" + peer + " via=" + (ssl ? "https" : "http") + " total=" + Live.tcpIn);
            }
            // 空闲连接 8 秒后收尾，避免浏览器预连接把线程挂死
            socket.setSoTimeout(8000);
            if (ssl) {
                // 显式握手并把结果写进日志：能直接区分「证书被车机拒了」与「握手过了但没发请求」
                try {
                    SSLSocket ss = (SSLSocket) socket;
                    SSLParameters sp = ss.getSSLParameters();
                    sp.setApplicationProtocols(new String[]{"http/1.1"});
                    ss.setSSLParameters(sp);
                    ss.startHandshake();
                    if (Live.tcpIn <= 5 || Live.tcpIn % 20 == 0) {
                        DiagLog.log("tls_ok", peer + " " + ss.getSession().getProtocol()
                                + " " + ss.getSession().getCipherSuite());
                    }
                } catch (Throwable t) {
                    tlsFailNote(peer, t);
                    return;
                }
            }
            PushbackInputStream pin = new PushbackInputStream(socket.getInputStream(), 2);
            int b0 = pin.read();
            if (b0 < 0) return;
            if (!ssl && b0 == 0x16) {
                // 0x16 03 = TLS ClientHello：车机是按 https 来访问的，而本服务是 http
                Live.tlsProbe++;
                DiagLog.log("tls_probe", "peer=" + peer + " 车机把 http 升级成了 https，打到了明文端口；主地址请用 https://IP:" + Live.sslPort);
                return;
            }
            pin.unread(b0);
            String path = readPath(pin);
            if (path == null) {
                DiagLog.log("bad_req", "peer=" + peer);
                return;
            }
            socket.setSoTimeout(0);   // 请求头已读完，长连接不再受 8 秒 idle 限制
            Live.requests++;
            Live.lastReq = peer + " " + path;
            if (Live.requests <= 3 || Live.requests % 20 == 0) DiagLog.log("req", peer + " " + path);
            OutputStream os = socket.getOutputStream();

            if (path.startsWith("/stream")) {
                clients.put(socket, System.currentTimeMillis());
                Live.clients = clients.size();
                registered = true;
                DiagLog.log("client_join", "total=" + clients.size());
                stream(os, socket);
            } else if (path.startsWith("/frame.jpg")) {
                frame(os);
            } else if (path.startsWith("/audio")) {
                DiagLog.log("audio_join", peer);
                audio(os);
                DiagLog.log("audio_leave", peer);
            } else if (path.startsWith("/input")) {
                // 车机网页 → 手机的触控指令（POST，JSON）。无障碍没开时返回 noctrl，页面据此提示
                int cl = readHead(pin);
                String ibody = readBody(pin, cl);
                String ires = InputInjector.handle(ibody);
                if (Live.inputCount <= 5 || Live.inputCount % 20 == 0) {
                    DiagLog.log("input", peer + " " + (ibody.length() > 48 ? ibody.substring(0, 48) : ibody) + " -> " + ires);
                }
                json(os, ires);
            } else if (path.startsWith("/api/status") || path.startsWith("/stats")) {
                json(os, statusJson());
            } else {
                html(os);
            }
        } catch (Throwable t) {
            if (t instanceof SocketTimeoutException) {
                DiagLog.log("idle_conn", "peer=" + peer + " via=" + (ssl ? "https" : "http"));
            } else {
                DiagLog.log("serve_err", "peer=" + peer + " via=" + (ssl ? "https" : "http") + " "
                        + t.getClass().getSimpleName() + ": " + brief(t.getMessage()));
            }
        } finally {
            if (registered) {
                clients.remove(socket);
                Live.clients = clients.size();
                DiagLog.log("client_leave", "total=" + clients.size());
            }
            try {
                socket.close();
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * 握手失败按 5 秒一档合并。
     *
     * 车机浏览器会并行开多条预连接，被取消时 JSSE 报 `Read error: Failure in SSL library`，
     * 这类噪音曾经把 40 条日志窗口刷满，把 client_join / stream_close 这类关键行挤掉。
     */
    private void tlsFailNote(String peer, Throwable t) {
        long now = System.currentTimeMillis();
        tlsFailN++;
        if (now - tlsFailAt < 5000) return;
        DiagLog.log("tls_fail", peer + " " + t.getClass().getSimpleName() + ": " + brief(t.getMessage())
                + " (近 5s 共 " + tlsFailN + " 次)");
        tlsFailAt = now;
        tlsFailN = 1;
    }

    private static String brief(String s) {
        if (s == null) return "";
        String one = s.replace('\n', ' ').replace('\r', ' ');
        return one.length() > 80 ? one.substring(0, 80) : one;
    }

    private String readPath(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r' && sb.length() < 512) sb.append((char) c);
        }
        String line = sb.toString();
        if (line.length() == 0) return null;
        int sp1 = line.indexOf(' ');
        if (sp1 < 0) return null;
        int sp2 = line.indexOf(' ', sp1 + 1);
        String path = sp2 > 0 ? line.substring(sp1 + 1, sp2) : line.substring(sp1 + 1);
        int q = path.indexOf('?');
        if (q >= 0) path = path.substring(0, q);
        return path.length() == 0 ? "/" : path;
    }

    /** 音频流：ADTS over chunked，浏览器 <audio src="/audio"> 直接播 */
    private void audio(OutputStream os) throws IOException {
        os.write(("HTTP/1.1 200 OK\r\n"
                + "Content-Type: audio/aac\r\n"
                + "Cache-Control: no-store\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Connection: close\r\n"
                + "Transfer-Encoding: chunked\r\n\r\n").getBytes("UTF-8"));
        os.flush();
        AudioRing ring = Live.audioRing;
        long pos = ring.written();
        byte[] tmp = new byte[8192];
        while (running) {
            int n = ring.read(pos, tmp, tmp.length);
            if (n < 0) {
                pos = ring.written();
                continue;
            }
            if (n == 0) {
                sleep(20);
                continue;
            }
            pos += n;
            os.write((Integer.toHexString(n) + "\r\n").getBytes("UTF-8"));
            os.write(tmp, 0, n);
            os.write("\r\n".getBytes("UTF-8"));
            os.flush();
        }
    }

    private void html(OutputStream os) throws IOException {
        byte[] body = pageHtml;
        String head = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n"
                + "Cache-Control: no-store\r\nConnection: close\r\nContent-Length: " + body.length + "\r\n\r\n";
        os.write(head.getBytes("UTF-8"));
        os.write(body);
        os.flush();
    }

    /** 读完请求头，返回 Content-Length（没有则 0）；只用于带体的 POST */
    private static int readHead(InputStream in) throws IOException {
        int len = 0;
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') {
                String line = sb.toString();
                sb.setLength(0);
                if (line.trim().length() == 0) break;
                int i = line.indexOf(':');
                if (i > 0 && line.substring(0, i).trim().equalsIgnoreCase("content-length")) {
                    try {
                        len = Integer.parseInt(line.substring(i + 1).trim());
                    } catch (Throwable ignored) {
                    }
                }
            } else if (c != '\r') {
                sb.append((char) c);
            }
        }
        return len;
    }

    /** 读 POST 体，上限 4KB，防止异常请求把内存撑爆 */
    private static String readBody(InputStream in, int len) throws IOException {
        if (len <= 0) return "";
        if (len > 4096) len = 4096;
        byte[] b = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(b, off, len - off);
            if (n <= 0) break;
            off += n;
        }
        return new String(b, 0, off, "UTF-8");
    }

    private void json(OutputStream os, String json) throws IOException {
        byte[] body = json.getBytes("UTF-8");
        String head = "HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\n"
                + "Cache-Control: no-store\r\nConnection: close\r\nContent-Length: " + body.length + "\r\n\r\n";
        os.write(head.getBytes("UTF-8"));
        os.write(body);
        os.flush();
    }

    private void frame(OutputStream os) throws IOException {
        byte[] f = Live.frame;
        if (f == null) {
            os.write("HTTP/1.1 204 No Content\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".getBytes("UTF-8"));
            os.flush();
            return;
        }
        String head = "HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nCache-Control: no-store\r\n"
                + "Connection: close\r\nContent-Length: " + f.length + "\r\n\r\n";
        os.write(head.getBytes("UTF-8"));
        os.write(f);
        os.flush();
    }

    private void stream(OutputStream os, Socket socket) throws IOException {
        String head = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: multipart/x-mixed-replace; boundary=" + BOUNDARY + "\r\n"
                + "Cache-Control: no-store, no-cache, must-revalidate\r\n"
                + "Pragma: no-cache\r\nConnection: close\r\n\r\n";
        os.write(head.getBytes("UTF-8"));
        os.flush();

        long startAt = System.currentTimeMillis();
        long lastSeq = -1L;
        long lastWrite = startAt;
        DiagLog.log("stream_open", "clients=" + clients.size());

        while (running && !socket.isClosed()) {
            byte[] f = Live.frame;
            long seq = Live.seq;
            long now = System.currentTimeMillis();

            if (f == null || seq == lastSeq) {
                // 采集中断（切 App、转屏、锁屏）时先等，别马上把响应结束掉让浏览器重连
                if (now - lastWrite > NO_FRAME_TIMEOUT_MS) {
                    DiagLog.log("stream_close", "reason=no_frame idle=" + (now - lastWrite)
                            + "ms dur=" + (now - startAt) + "ms");
                    return;
                }
                sleep(5);
                continue;
            }

            lastSeq = seq;
            try {
                String part = BOUNDARY + "\r\nContent-Type: image/jpeg\r\nContent-Length: " + f.length + "\r\n\r\n";
                os.write(part.getBytes("UTF-8"));
                os.write(f);
                os.write("\r\n".getBytes("UTF-8"));
                os.flush();
                lastWrite = now;
                clients.put(socket, now);
            } catch (IOException e) {
                DiagLog.log("stream_close", "reason=write_err dur=" + (now - startAt) + "ms");
                return;
            }
        }
        DiagLog.log("stream_close", "reason=stopped dur=" + (System.currentTimeMillis() - startAt) + "ms");
    }

    private String statusJson() {
        StringBuilder sb = new StringBuilder(180);
        sb.append("{\"running\":").append(Live.running ? "true" : "false");
        sb.append(",\"w\":").append(Live.w).append(",\"h\":").append(Live.h);
        sb.append(",\"fps\":").append(round(Live.fps)).append(",\"kbps\":").append(round(Live.kbps));
        sb.append(",\"clients\":").append(clients.size());
        sb.append(",\"port\":").append(Live.port);
        sb.append(",\"sslPort\":").append(Live.sslPort);
        sb.append(",\"seq\":").append(Live.seq);
        sb.append(",\"ctrl\":").append(Live.ctrlOn ? "true" : "false");
        sb.append(",\"inputs\":").append(Live.inputCount);
        sb.append(",\"shotW\":").append(Live.shotW).append(",\"shotH\":").append(Live.shotH);
        sb.append(",\"version\":\"").append(Live.VERSION).append("\"");
        sb.append(",\"error\":").append(Live.error == null ? "null" : "\"" + esc(Live.error) + "\"");
        sb.append("}");
        return sb.toString();
    }

    private String esc(String s) {
        return s.replace("\\", "\\\\").replace("\"", "'").replace("\n", " ");
    }

    private String round(float v) {
        return String.valueOf(Math.round(v * 10f) / 10f);
    }

    private void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}