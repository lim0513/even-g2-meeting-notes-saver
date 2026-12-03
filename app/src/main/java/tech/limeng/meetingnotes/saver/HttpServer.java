package tech.limeng.meetingnotes.saver;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/**
 * 只在 127.0.0.1 上监听的小 HTTP 服务：收 Even App 里的插件 POST 过来的文件，交给 Host 存盘。
 * 这个类不依赖 Android，协议见 README。
 *
 *   GET  /ping              -> {"app":"meeting-notes-saver","version":"…","protocol":1}
 *   POST /save?name=<文件名>  body＝文件内容（要有 Content-Length）
 *                           -> {"ok":true,"name":"<实际存成的名字>","folder":"Download/MeetingNotes","bytes":N}
 *   OPTIONS *               -> 204（预检；插件发的是简单请求，正常不会来）
 */
final class HttpServer implements Closeable {
    static final int PORT = 47126;
    static final int PROTOCOL = 1;
    static final long MAX_BYTES = 1L << 30;
    static final String FOLDER_LABEL = "Download/MeetingNotes";

    interface Host {
        /** 把 body 的 length 个字节存成文件，返回实际用的文件名（重名时系统会改名） */
        String save(String name, long length, InputStream body) throws IOException;

        /** 来源不被接受的请求（界面上显示出来，用户截个图就知道是哪个来源） */
        void refused(String origin);

        void log(String line);
    }

    private static final int MAX_HEAD = 16 * 1024;
    private static final long MAX_DRAIN = 8L << 20;
    private static final int MAX_NAME_BYTES = 180;

    /** 插件页面的来源：Even App 在手机本机起的 HTTP 服务（iOS 实测是 http://127.0.0.1:<随机端口>） */
    private static final Pattern LOCAL_ORIGIN =
            Pattern.compile("^https?://(127\\.0\\.0\\.1|localhost|\\[::1\\])(:\\d{1,5})?$", Pattern.CASE_INSENSITIVE);
    /** WebView 从 App 资源加载页面时的默认域名（WebViewAssetLoader） */
    private static final String ASSET_ORIGIN = "https://appassets.androidplatform.net";

    private static final Map<String, String> TYPES = new HashMap<>();

    static {
        TYPES.put("html", "text/html");
        TYPES.put("txt", "text/plain");
        TYPES.put("ogg", "audio/ogg");
        TYPES.put("wav", "audio/x-wav");
        TYPES.put("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document");
        TYPES.put("pdf", "application/pdf");
        TYPES.put("jpg", "image/jpeg");
        TYPES.put("jpeg", "image/jpeg");
        TYPES.put("png", "image/png");
        TYPES.put("zip", "application/zip");
    }

    private final ServerSocket socket;
    private final ExecutorService pool = Executors.newFixedThreadPool(4);
    private final String version;
    private final Host host;
    private volatile boolean closed;

    HttpServer(int port, String version, Host host) throws IOException {
        this.version = version;
        this.host = host;
        socket = new ServerSocket();
        socket.setReuseAddress(true);
        socket.bind(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), port), 16);
    }

    void start() {
        Thread t = new Thread(this::acceptLoop, "saver-accept");
        t.setDaemon(true);
        t.start();
    }

    @Override
    public void close() {
        closed = true;
        try {
            socket.close();
        } catch (IOException ignored) {
        }
        pool.shutdownNow();
    }

    private void acceptLoop() {
        while (!closed) {
            try {
                final Socket s = socket.accept();
                pool.execute(() -> serve(s));
            } catch (IOException e) {
                if (closed) return;
                host.log("accept: " + e);
                try {
                    Thread.sleep(200);
                } catch (InterruptedException ie) {
                    return;
                }
            } catch (RuntimeException e) {
                if (closed) return;
                host.log("accept: " + e);
            }
        }
    }

    private void serve(Socket s) {
        try (Socket sock = s) {
            sock.setSoTimeout(30_000);
            InputStream in = new BufferedInputStream(sock.getInputStream(), 64 * 1024);
            OutputStream out = sock.getOutputStream();
            handle(in, out);
            out.flush();
        } catch (Exception e) {
            host.log("request: " + e);
        }
    }

    private void handle(InputStream in, OutputStream out) throws IOException {
        String head = readHead(in);
        if (head == null) return;
        String[] lines = head.split("\r\n");
        String[] first = lines[0].split(" ");
        if (first.length < 2) {
            respond(out, 400, error("bad request"), null, false);
            return;
        }
        String method = first[0];
        String target = first[1];
        Map<String, String> headers = new HashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int c = lines[i].indexOf(':');
            if (c > 0) headers.put(lines[i].substring(0, c).trim().toLowerCase(Locale.ROOT), lines[i].substring(c + 1).trim());
        }
        int q = target.indexOf('?');
        String path = q < 0 ? target : target.substring(0, q);
        String query = q < 0 ? "" : target.substring(q + 1);
        String origin = headers.get("origin");

        if (method.equals("OPTIONS")) {
            respond(out, 204, "", origin, false);
            return;
        }
        if ((method.equals("GET") || method.equals("HEAD")) && (path.equals("/ping") || path.equals("/"))) {
            String body = "{\"app\":\"meeting-notes-saver\",\"version\":" + quote(version) + ",\"protocol\":" + PROTOCOL + "}";
            respond(out, 200, body, origin, method.equals("HEAD"));
            return;
        }
        if (method.equals("POST") && path.equals("/save")) {
            save(in, out, headers, query, origin);
            return;
        }
        drain(in, contentLength(headers));
        respond(out, 404, error("not found"), origin, false);
    }

    private void save(InputStream in, OutputStream out, Map<String, String> headers, String query, String origin) throws IOException {
        long length = contentLength(headers);
        if (!originAllowed(origin)) {
            host.refused(origin);
            drain(in, length);
            respond(out, 403, error("origin not allowed"), origin, false);
            return;
        }
        if (headers.containsKey("transfer-encoding") || length < 0) {
            respond(out, 411, error("Content-Length required"), origin, false);
            return;
        }
        if (length == 0) {
            respond(out, 400, error("empty file"), origin, false);
            return;
        }
        if (length > MAX_BYTES) {
            respond(out, 413, error("file too large"), origin, false);
            return;
        }
        String name = cleanName(param(query, "name"));
        if (name == null) {
            drain(in, length);
            respond(out, 400, error("name is missing or has no extension"), origin, false);
            return;
        }
        if (!TYPES.containsKey(extOf(name))) {
            drain(in, length);
            respond(out, 415, error("file type not accepted: ." + extOf(name)), origin, false);
            return;
        }
        if ("100-continue".equalsIgnoreCase(headers.get("expect"))) {
            out.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
        }
        Limited body = new Limited(in, length);
        String saved;
        try {
            saved = host.save(name, length, body);
        } catch (IOException | RuntimeException e) {
            host.log("save failed: " + e);
            drain(in, body.left);
            String msg = e.getMessage();
            respond(out, 500, error(msg == null || msg.isEmpty() ? e.getClass().getSimpleName() : msg), origin, false);
            return;
        }
        host.log("saved " + saved + " " + length + " bytes, origin=" + origin);
        String json = "{\"ok\":true,\"name\":" + quote(saved) + ",\"folder\":" + quote(FOLDER_LABEL) + ",\"bytes\":" + length + "}";
        respond(out, 200, json, origin, false);
    }

    // ── 可以单独测的纯函数 ──────────────────────────────────────────────

    /**
     * 挡的是「用户在浏览器里打开的任意网站往这个端口丢文件」：网站的来源一定是 http(s)://<外网主机>。
     * 没有 Origin（本机 App、adb）、"null"（file:// 页面）、自定义协议、本机回环都放行 ——
     * Android 版 Even App 里插件页面的来源没实测过，这里宁可放宽：误拒的代价是整个功能不通。
     */
    static boolean originAllowed(String origin) {
        if (origin == null || origin.isEmpty() || origin.equals("null")) return true;
        String o = origin.toLowerCase(Locale.ROOT);
        if (!o.startsWith("http://") && !o.startsWith("https://")) return true;
        return LOCAL_ORIGIN.matcher(o).matches() || o.equals(ASSET_ORIGIN);
    }

    static String extOf(String name) {
        int i = name.lastIndexOf('.');
        return i < 0 ? "" : name.substring(i + 1).toLowerCase(Locale.ROOT);
    }

    static String mimeOf(String name) {
        String m = TYPES.get(extOf(name));
        return m == null ? "application/octet-stream" : m;
    }

    /** 文件名里不留路径分隔符和控制字符；必须有扩展名；主名按 UTF-8 字节数截短。不合格返回 null */
    static String cleanName(String raw) {
        if (raw == null) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            sb.append(c < 0x20 || c == 0x7f || "\\/:*?\"<>|".indexOf(c) >= 0 ? '_' : c);
        }
        String s = sb.toString().trim();
        while (s.startsWith(".")) s = s.substring(1);
        int dot = s.lastIndexOf('.');
        if (dot <= 0 || dot == s.length() - 1) return null;
        String ext = s.substring(dot);
        String base = s.substring(0, dot).trim();
        while (base.getBytes(StandardCharsets.UTF_8).length > MAX_NAME_BYTES) {
            int cut = base.length() - 1;
            if (cut > 0 && Character.isLowSurrogate(base.charAt(cut))) cut--;
            base = base.substring(0, cut);
        }
        if (base.isEmpty() || ext.length() > 12) return null;
        return base + ext;
    }

    static String param(String query, String key) {
        for (String part : query.split("&")) {
            int eq = part.indexOf('=');
            if (eq < 0 || !part.substring(0, eq).equals(key)) continue;
            try {
                return URLDecoder.decode(part.substring(eq + 1), "UTF-8");
            } catch (Exception e) {
                return null;
            }
        }
        return null;
    }

    static String quote(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') sb.append('\\').append(c);
            else if (c < 0x20) sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            else sb.append(c);
        }
        return sb.append('"').toString();
    }

    // ── 收发 ────────────────────────────────────────────────────────────

    private static String error(String message) {
        return "{\"ok\":false,\"error\":" + quote(message) + "}";
    }

    private static long contentLength(Map<String, String> headers) {
        String v = headers.get("content-length");
        if (v == null) return -1;
        try {
            return Long.parseLong(v);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** 读到空行为止。连接一上来就关了返回 null */
    private static String readHead(InputStream in) throws IOException {
        byte[] buf = new byte[MAX_HEAD];
        int n = 0;
        while (n < buf.length) {
            int b = in.read();
            if (b < 0) {
                if (n == 0) return null;
                throw new EOFException("request head ended early");
            }
            buf[n++] = (byte) b;
            if (n >= 4 && buf[n - 4] == '\r' && buf[n - 3] == '\n' && buf[n - 2] == '\r' && buf[n - 1] == '\n') {
                return new String(buf, 0, n - 4, StandardCharsets.ISO_8859_1);
            }
        }
        throw new IOException("request head too large");
    }

    /** 回错误之前把没读的 body 读掉：不读就关连接，对方收到的是连接重置，看不到这条回应 */
    private static void drain(InputStream in, long length) {
        if (length <= 0 || length > MAX_DRAIN) return;
        byte[] buf = new byte[16 * 1024];
        long left = length;
        try {
            while (left > 0) {
                int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                if (n < 0) return;
                left -= n;
            }
        } catch (IOException ignored) {
        }
    }

    private static void respond(OutputStream out, int status, String body, String origin, boolean headOnly) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        StringBuilder h = new StringBuilder();
        h.append("HTTP/1.1 ").append(status).append(' ').append(reason(status)).append("\r\n");
        // 只对放行的来源给 CORS 头：别的网站连 /ping 的回应也读不到
        if (originAllowed(origin)) {
            h.append("Access-Control-Allow-Origin: ").append(origin == null || origin.isEmpty() ? "*" : origin).append("\r\n");
            h.append("Vary: Origin\r\n");
            h.append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n");
            h.append("Access-Control-Allow-Headers: Content-Type\r\n");
            h.append("Access-Control-Allow-Private-Network: true\r\n");
            h.append("Access-Control-Max-Age: 600\r\n");
        }
        h.append("Cache-Control: no-store\r\n");
        if (status != 204) h.append("Content-Type: application/json; charset=utf-8\r\n");
        h.append("Content-Length: ").append(bytes.length).append("\r\n");
        h.append("Connection: close\r\n\r\n");
        out.write(h.toString().getBytes(StandardCharsets.ISO_8859_1));
        if (!headOnly) out.write(bytes);
        out.flush();
    }

    private static String reason(int status) {
        switch (status) {
            case 200: return "OK";
            case 204: return "No Content";
            case 400: return "Bad Request";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 411: return "Length Required";
            case 413: return "Payload Too Large";
            case 415: return "Unsupported Media Type";
            default: return "Internal Server Error";
        }
    }

    /** 只让 Host 读到这一个请求的 body，读不过界 */
    private static final class Limited extends InputStream {
        private final InputStream in;
        long left;

        Limited(InputStream in, long length) {
            this.in = in;
            this.left = length;
        }

        @Override
        public int read() throws IOException {
            if (left <= 0) return -1;
            int b = in.read();
            if (b >= 0) left--;
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (left <= 0) return -1;
            int n = in.read(b, off, (int) Math.min(len, left));
            if (n > 0) left -= n;
            return n;
        }
    }
}
