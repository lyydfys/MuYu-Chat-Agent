package com.muyuchat.mca.priv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.view.Surface;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/**
 * MCA 内置特权通道的服务端（以 shell 身份运行）。
 *
 * 设计要点：
 * - 只监听 127.0.0.1，第一个帧必须是 AUTH <token>；token 由 App 生成并放在只有
 *   本 App 与 shell 可读的外部私有目录里，因此别的应用既猜不到也读不到。
 * - 命令是「argv 白名单」而不是一整条 shell 字符串：注入面从「任意 shell」
 *   收缩到「固定几个可执行文件 + 结构化参数」。
 * - 每条连接一个线程，命令串行执行；超时可中断。
 */
public final class PrivServer {

    private static final Set<String> ALLOWED = new HashSet<>(Arrays.asList(
        "input", "screencap", "am", "cmd", "dumpsys", "getprop", "id", "echo", "settings", "wm"
    ));

    public static void main(String[] args) throws Exception {
        String token = null;
        String proof = null;
        int port = 0;
        for (int i = 0; i < args.length - 1; i++) {
            if ("--token".equals(args[i])) token = args[i + 1];
            if ("--proof".equals(args[i])) proof = args[i + 1];
            if ("--port".equals(args[i])) port = Integer.parseInt(args[i + 1]);
        }
        if (token == null || token.isEmpty() || proof == null || proof.isEmpty() || port <= 0) {
            System.err.println("usage: --token <token> --proof <proof> --port <port>");
            System.exit(2);
        }
        initSystemContext();
        ServerSocket server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 8);
        System.out.println("MCA-PRIV-READY uid=" + android.os.Process.myUid() + " port=" + port);
        System.out.flush();

        ExecutorService pool = Executors.newCachedThreadPool();
        final String expected = token;
        final String expectedProof = proof;
        while (true) {
            Socket socket = server.accept();
            pool.submit(() -> handle(socket, expected, expectedProof));
        }
    }

    private static void handle(Socket socket, String expectedToken, String expectedProof) {
        try (Socket s = socket;
             BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
             BufferedWriter out = new BufferedWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8))) {
            String auth = in.readLine();
            if (auth == null || !auth.startsWith("AUTH ")) { reply(out, "ERR auth-required"); return; }
            if (!constantTimeEquals(auth.substring(5).trim(), expectedToken)) { reply(out, "ERR auth-failed"); return; }
            // 回传只有读得到 proof 文件的进程才知道的值：客户端据此确认对面是真服务端，
            // 而不是抢在它前面绑住端口的本机其它应用。
            reply(out, "OK " + expectedProof);
            String line;
            while ((line = in.readLine()) != null) {
                reply(out, dispatch(line));
            }
        } catch (IOException ignored) {
        }
    }

    private static String dispatch(String line) {
        try {
            if (line.startsWith("EXEC ")) {
                List<String> argv = decodeArgv(line.substring(5).trim());
                if (argv.isEmpty()) return "ERR empty-argv";
                if (!ALLOWED.contains(argv.get(0))) return "ERR command-not-allowed:" + argv.get(0);
                return "OK " + runAndEncode(argv);
            }
            if (line.startsWith("VCREATE ")) return VirtualScreens.create(line.substring(8).trim());
            if (line.startsWith("VSTART ")) return VirtualScreens.start(line.substring(7).trim());
            if (line.startsWith("VFRAME ")) return VirtualScreens.frame(line.substring(7).trim());
            if (line.startsWith("VDESTROY ")) return VirtualScreens.destroy(line.substring(9).trim());
            if (line.equals("PING")) return "OK pong";
            return "ERR unknown-command";
        } catch (Exception e) {
            return "ERR " + e.getClass().getSimpleName() + ":" + String.valueOf(e.getMessage());
        }
    }

    /** 单条命令的输出上限：超了就截断并杀掉子进程，避免一条命令把常驻服务端的内存撑爆。 */
    private static final int MAX_STREAM_BYTES = 1 << 20; // 1 MiB

    private static String runAndEncode(List<String> argv) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(argv);
        pb.redirectErrorStream(false);
        Process p = pb.start();
        p.getOutputStream().close();
        Capped out = readCapped(p.getInputStream(), MAX_STREAM_BYTES);
        Capped err = readCapped(p.getErrorStream(), MAX_STREAM_BYTES);
        boolean done = p.waitFor(30, TimeUnit.SECONDS);
        int code = done ? p.exitValue() : -1;
        if (!done || out.truncated || err.truncated) {
            // 输出被截断时子进程很可能还阻塞在写管道上，必须杀掉，否则它会一直占着线程。
            p.destroyForcibly();
        }
        StringBuilder json = new StringBuilder();
        json.append("{\"code\":").append(code)
            .append(",\"stdout\":\"").append(escape(new String(out.bytes, StandardCharsets.UTF_8)))
            .append("\",\"stderr\":\"").append(escape(new String(err.bytes, StandardCharsets.UTF_8)))
            .append("\",\"truncated\":").append(out.truncated || err.truncated)
            .append("}");
        return Base64.getEncoder().encodeToString(json.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static final class Capped {
        final byte[] bytes;
        final boolean truncated;
        Capped(byte[] bytes, boolean truncated) { this.bytes = bytes; this.truncated = truncated; }
    }

    private static Capped readCapped(InputStream in, int cap) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        boolean truncated = false;
        int n;
        while ((n = in.read(chunk)) > 0) {
            if (buffer.size() + n > cap) {
                buffer.write(chunk, 0, cap - buffer.size());
                truncated = true;
                break;
            }
            buffer.write(chunk, 0, n);
        }
        return new Capped(buffer.toByteArray(), truncated);
    }

    private static List<String> decodeArgv(String payload) {
        String json = new String(Base64.getDecoder().decode(payload), StandardCharsets.UTF_8);
        return simpleJsonArray(json);
    }

    /** 极简 JSON 字符串数组解析：只接受 ["a","b"] 这种形态，避免引入依赖。 */
    private static List<String> simpleJsonArray(String json) {
        List<String> out = new ArrayList<>();
        int i = 0;
        int n = json.length();
        while (i < n && json.charAt(i) != '[') i++;
        i++;
        StringBuilder cur = null;
        boolean inString = false;
        while (i < n) {
            char c = json.charAt(i++);
            if (inString) {
                if (c == '\\' && i < n) {
                    char e = json.charAt(i++);
                    switch (e) {
                        case 'n': cur.append('\n'); break;
                        case 't': cur.append('\t'); break;
                        case 'r': cur.append('\r'); break;
                        case '"': cur.append('"'); break;
                        case '\\': cur.append('\\'); break;
                        default: cur.append(e);
                    }
                } else if (c == '"') {
                    inString = false;
                    out.add(cur.toString());
                    cur = null;
                } else {
                    cur.append(c);
                }
            } else if (c == '"') {
                inString = true;
                cur = new StringBuilder();
            } else if (c == ']') {
                break;
            }
        }
        return out;
    }

    private static void reply(BufferedWriter out, String line) throws IOException {
        out.write(line);
        out.write("\n");
        out.flush();
    }

    private static boolean constantTimeEquals(String a, String b) {
        byte[] x = a.getBytes(StandardCharsets.UTF_8);
        byte[] y = b.getBytes(StandardCharsets.UTF_8);
        if (x.length != y.length) return false;
        int diff = 0;
        for (int i = 0; i < x.length; i++) diff |= x[i] ^ y[i];
        return diff == 0;
    }

    /**
     * 虚拟屏需要系统 Context（DisplayManager 的隐藏构造）。`app_process` 直起时没有
     * ActivityThread，必须走 `systemMain()` 正规初始化 —— 手工 new 会被系统直接 Killed（真机实测）。
     * 没有虚拟屏需求时（只跑 shell 命令）这里失败也不影响其它命令。
     */
    private static void initSystemContext() {
        try {
            android.os.Looper.prepareMainLooper();
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object thread = at.getMethod("systemMain").invoke(null);
            Object system = at.getMethod("getSystemContext").invoke(thread);
            if (system instanceof Context) {
                SystemContext.value = (Context) system;
            }
            System.out.println("MCA-PRIV-CONTEXT ok=" + (SystemContext.value != null));
        } catch (Throwable t) {
            System.out.println("MCA-PRIV-CONTEXT unavailable: " + t);
        }
        System.out.flush();
    }

    private static final class SystemContext {
        static Context value;
    }

    /** shell 身份的 Context：包名与 AttributionSource 都要声明成 shell uid，否则建屏被拒。 */
    private static final class ShellContext extends android.content.ContextWrapper {
        ShellContext(Context base) { super(base); }
        @Override public String getPackageName() { return "com.android.shell"; }
        @Override public String getOpPackageName() { return "com.android.shell"; }
        @Override public android.content.AttributionSource getAttributionSource() {
            return new android.content.AttributionSource.Builder(android.os.Process.SHELL_UID)
                .setPackageName("com.android.shell").build();
        }
    }

    /**
     * 虚拟屏会话表。
     *
     * 与 Shizuku 路径的区别：`ImageReader` 就在本进程，帧压缩后直接回传，
     * 不需要把 `Surface` 传过进程边界。
     */
    private static final class VirtualScreens {
        private static final Object LOCK = new Object();
        private static final Map<Integer, Session> SESSIONS = new LinkedHashMap<>();

        private static final int FLAG_PUBLIC = 1 << 0;
        private static final int FLAG_OWN_CONTENT_ONLY = 1 << 3;
        private static final int FLAG_SUPPORTS_TOUCH = 1 << 6;
        private static final int FLAG_ROTATES_WITH_CONTENT = 1 << 7;
        private static final int FLAG_TRUSTED = 1 << 10;
        private static final int FLAG_OWN_FOCUS = 1 << 14;
        private static final int FLAGS_PLAIN = FLAG_PUBLIC | FLAG_OWN_CONTENT_ONLY | FLAG_SUPPORTS_TOUCH
            | FLAG_ROTATES_WITH_CONTENT;
        private static final int FLAGS_TRUSTED = FLAGS_PLAIN | FLAG_TRUSTED | FLAG_OWN_FOCUS;

        private static final class Session {
            final ImageReader reader;
            final VirtualDisplay display;
            final int width;
            final int height;
            /** 最近一帧：画面静止时不产生新帧，但我们仍然应该能给出「当前长什么样」。 */
            Bitmap lastFrame;
            Session(ImageReader reader, VirtualDisplay display, int width, int height) {
                this.reader = reader; this.display = display; this.width = width; this.height = height;
            }
        }

        /** `VCREATE w h dpi` → `OK <displayId>` */
        static String create(String args) {
            Context system = SystemContext.value;
            if (system == null) return "ERR no-system-context";
            String[] parts = args.split("\\s+");
            if (parts.length < 3) return "ERR usage-VCREATE-w-h-dpi";
            int width, height, dpi;
            try {
                width = Integer.parseInt(parts[0]);
                height = Integer.parseInt(parts[1]);
                dpi = Integer.parseInt(parts[2]);
            } catch (NumberFormatException e) {
                return "ERR bad-geometry";
            }
            if (width <= 0 || height <= 0 || dpi <= 0) return "ERR bad-geometry";
            try {
                DisplayManager manager;
                java.lang.reflect.Constructor<DisplayManager> ctor =
                    DisplayManager.class.getDeclaredConstructor(Context.class);
                ctor.setAccessible(true);
                manager = ctor.newInstance(new ShellContext(system));

                ImageReader reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3);
                Surface surface = reader.getSurface();
                VirtualDisplay display = null;
                for (int flags : new int[]{FLAGS_TRUSTED, FLAGS_PLAIN}) {
                    try {
                        java.lang.reflect.Method m = DisplayManager.class.getMethod("createVirtualDisplay",
                            String.class, int.class, int.class, int.class, Surface.class, int.class);
                        m.setAccessible(true);
                        display = (VirtualDisplay) m.invoke(manager, "mca-agent", width, height, dpi, surface, flags);
                        break;
                    } catch (Throwable ignored) {
                    }
                }
                if (display == null) {
                    reader.close();
                    return "ERR create-rejected";
                }
                int id = display.getDisplay().getDisplayId();
                synchronized (LOCK) {
                    SESSIONS.put(id, new Session(reader, display, width, height));
                }
                return "OK " + id;
            } catch (Throwable t) {
                return "ERR " + t.getClass().getSimpleName() + ":" + t.getMessage();
            }
        }

        /** `VSTART id package/component` → `OK <exitCode>` */
        static String start(String args) {
            String[] parts = args.split("\\s+");
            if (parts.length < 2) return "ERR usage-VSTART-id-component";
            int id;
            try { id = Integer.parseInt(parts[0]); } catch (NumberFormatException e) { return "ERR bad-display-id"; }
            synchronized (LOCK) {
                if (!SESSIONS.containsKey(id)) return "ERR unknown-display";
            }
            String component = parts[1];
            String pkg = component.contains("/") ? component.substring(0, component.indexOf('/')) : component;
            if (!component.contains("/")) {
                // 只给了包名：先用 resolve-activity 找到 launcher 组件，再 am start。
                String resolved = resolveLauncherComponent(pkg);
                if (resolved == null) return "ERR cannot-resolve-component:" + pkg;
                component = resolved;
            }
            try {
                Process p = new ProcessBuilder("am", "start", "--display", String.valueOf(id), "-n", component).start();
                p.getInputStream().readAllBytes();
                p.getErrorStream().readAllBytes();
                int code = p.waitFor();
                return "OK " + code + " " + pkg;
            } catch (Throwable t) {
                return "ERR " + t.getClass().getSimpleName();
            }
        }

        /** 包名 → Launcher 组件；`cmd package resolve-activity --brief` 的最后一行就是它。 */
        private static String resolveLauncherComponent(String pkg) {
            try {
                Process p = new ProcessBuilder("cmd", "package", "resolve-activity", "--brief", pkg).start();
                String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                p.getErrorStream().readAllBytes();
                p.waitFor();
                String last = null;
                for (String line : out.split("\\R")) {
                    String trimmed = line.trim();
                    if (trimmed.contains("/")) last = trimmed;
                }
                return last;
            } catch (Throwable t) {
                return null;
            }
        }

        /** `VFRAME id [quality]` → `OK <base64 jpeg>` */
        static String frame(String args) {
            String[] parts = args.split("\\s+");
            int id;
            try { id = Integer.parseInt(parts[0]); } catch (Exception e) { return "ERR bad-display-id"; }
            int quality = 80;
            if (parts.length > 1) {
                try { quality = Math.max(10, Math.min(100, Integer.parseInt(parts[1]))); } catch (Exception ignored) { }
            }
            Session session;
            synchronized (LOCK) { session = SESSIONS.get(id); }
            if (session == null) return "ERR unknown-display";
            Image image = null;
            long deadline = System.currentTimeMillis() + 3000;
            while (image == null && System.currentTimeMillis() < deadline) {
                image = session.reader.acquireLatestImage();
                if (image == null) {
                    try { Thread.sleep(100); } catch (InterruptedException ignored) { }
                }
            }
            if (image == null) {
                // 没有新帧（画面没变化）就回退到上一帧：Agent 的 see 不该因为「屏幕静止」失败。
                Bitmap cached = session.lastFrame;
                if (cached != null && !cached.isRecycled()) {
                    try {
                        ByteArrayOutputStream out = new ByteArrayOutputStream();
                        cached.compress(Bitmap.CompressFormat.JPEG, quality, out);
                        return "OK " + Base64.getEncoder().encodeToString(out.toByteArray());
                    } catch (Throwable t) {
                        return "ERR " + t.getClass().getSimpleName();
                    }
                }
                return "ERR no-frame";
            }
            try {
                Image.Plane plane = image.getPlanes()[0];
                ByteBuffer buffer = plane.getBuffer();
                int rowStride = plane.getRowStride();
                int pixelStride = plane.getPixelStride();
                int paddedWidth = width(session.width, rowStride, pixelStride);
                Bitmap padded = Bitmap.createBitmap(paddedWidth, image.getHeight(), Bitmap.Config.ARGB_8888);
                padded.copyPixelsFromBuffer(buffer);
                Bitmap cropped = session.width == paddedWidth
                    ? padded
                    : Bitmap.createBitmap(padded, 0, 0, session.width, session.height);
                Bitmap previous = session.lastFrame;
                session.lastFrame = cropped;
                if (previous != null && previous != cropped && !previous.isRecycled()
                    && previous != padded) {
                    previous.recycle();
                }
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                cropped.compress(Bitmap.CompressFormat.JPEG, quality, out);
                return "OK " + Base64.getEncoder().encodeToString(out.toByteArray());
            } catch (Throwable t) {
                return "ERR " + t.getClass().getSimpleName() + ":" + t.getMessage();
            } finally {
                image.close();
            }
        }

        private static int width(int expected, int rowStride, int pixelStride) {
            if (rowStride <= 0 || pixelStride <= 0) return expected;
            int padded = rowStride / pixelStride;
            return padded >= expected ? padded : expected;
        }

        static String destroy(String args) {
            int id;
            try { id = Integer.parseInt(args.trim().split("\\s+")[0]); } catch (Exception e) { return "ERR bad-display-id"; }
            Session session;
            synchronized (LOCK) { session = SESSIONS.remove(id); }
            if (session == null) return "ERR unknown-display";
            try { session.display.release(); } catch (Throwable ignored) { }
            try { session.reader.close(); } catch (Throwable ignored) { }
            Bitmap cached = session.lastFrame;
            session.lastFrame = null;
            if (cached != null && !cached.isRecycled()) {
                try { cached.recycle(); } catch (Throwable ignored) { }
            }
            return "OK destroyed " + id;
        }
    }

    private static String escape(String s) {
        StringBuilder b = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.toString();
    }
}