package com.migo.screenlink;

import android.content.Context;
import android.content.Intent;
import android.util.Log;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.util.ArrayDeque;
import java.util.Locale;

/**
 * The fast control path: one persistent TCP connection to the PC on 8733, newline-delimited
 * ASCII. Handshake "CTL1 &lt;code&gt;", then "m x y" (0..1 fractions), "b down"/"b up",
 * "w n", "k name", "t text", "p" every five seconds.
 *
 * At most 120 lines a second; when the finger moves faster than that only the newest position
 * is sent, never a backlog. If the socket is not connected the Control page keeps using the
 * HTTP endpoints, so control never goes dead without saying so.
 */
public class ControlSocket {
    private static final String TAG = "ScreenLink";
    private static final int PORT = 8733;
    private static final long MIN_GAP_MS = 8;    // 120 lines a second
    private static final long PING_MS = 60000;   // the PC drops a socket silent for 180 s
    /** The same interval, shortened by a test so the keep-alive can be seen in a second. */
    static volatile long pingMs = PING_MS;
    public static void pingMsForTest(long v) { pingMs = v; }
    private static final int MAX_QUEUE = 200;

    public static volatile String state = "متوقف";

    /** The app context the socket's own commands (M, A) need to check permissions with. */
    public static void setAppContext(android.content.Context c) {
        if (c != null) appCtx = c.getApplicationContext();
    }

    /** The answer the last «M» line got, for tests and for the log. */
    static volatile String lastMicReply = "";

    /** Set once by the activity: the PC said NO, so the code has to be learned again. */
    public static volatile Runnable onRefused;

    private static void refused() {
        Runnable r = onRefused;
        if (r == null) return;
        try { MAIN.post(r); } catch (Exception ignored) { }
    }

    private static volatile boolean running = false;
    private static volatile boolean connected = false;
    private static volatile String host = "";
    private static volatile String code = "";
    private static volatile Context appCtx;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    public static final int CLIP_MAX = 64000;
    private static Thread thread;
    private static Thread pollThread;
    private static volatile String baseUrl = "";
    private static final java.util.LinkedHashSet<String> cmdSeen = new java.util.LinkedHashSet<String>();
    private static volatile String lastCmdBody = null;

    private static final ArrayDeque<String> queue = new ArrayDeque<String>();
    private static volatile float px = -1f, py = -1f;
    private static volatile boolean posDirty = false;

    public static boolean isConnected() { return connected; }

    public static synchronized void start(String base) {
        start(base, null);
    }

    public static synchronized void start(String base, Context ctx) {
        if (ctx != null) appCtx = ctx.getApplicationContext();
        String h = "";
        String c = "";
        try {
            URL u = new URL(base);
            h = u.getHost();
            String p = u.getPath();
            if (p != null) {
                while (p.startsWith("/")) p = p.substring(1);
                while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
                c = p;
            }
        } catch (Exception e) {
            Log.w(TAG, "ctl base: " + e);
        }
        if (h == null || h.length() == 0) {
            state = "مفيش لينك محفوظ";
            return;
        }
        if (running && h.equals(host) && c.equals(code)) return;
        stop();
        host = h;
        code = c;
        baseUrl = base;
        while (baseUrl.endsWith("/")) baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        state = "بيتصل";
        running = true;
        thread = new Thread(new Runnable() {
            public void run() { loop(); }
        }, "ctl");
        thread.setDaemon(true);
        thread.start();
        pollThread = new Thread(new Runnable() {
            public void run() { pollLoop(); }
        }, "ctl-cmd");
        pollThread.setDaemon(true);
        pollThread.start();
    }

    public static synchronized void stop() {
        running = false;
        connected = false;
        posDirty = false;
        synchronized (queue) { queue.clear(); }
        Thread t = thread;
        thread = null;
        if (t != null) t.interrupt();
        Thread pt = pollThread;
        pollThread = null;
        if (pt != null) pt.interrupt();
        synchronized (cmdSeen) { cmdSeen.clear(); }
        lastCmdBody = null;
        state = "متوقف";
    }

    public static void move(float x, float y) {
        px = x;
        py = y;
        posDirty = true;
    }

    /** b &lt;button&gt; &lt;down|up&gt;: the button may be a word, a number or a Windows constant. */
    public static void button(int button, boolean down) {
        add("b " + button + " " + (down ? "down" : "up"));
    }

    public static void button(boolean down) { button(1, down); }

    // One place for the PC power commands. Lock is confirmed with the PC side; the other two
    // letters are still waiting on the PC's answer, so they live here and nowhere else.
    public static final String CMD_LOCK = "G lock";        // the verb the PC reads
    public static final String CMD_RESTART = "G restart";
    public static final String CMD_SHUTDOWN = "G shutdown";

    /** Sent once per tap, never repeated. */
    public static boolean powerCommand(String line) {
        if (!connected || line == null) return false;
        add(line);
        return true;
    }

    public static void wheel(int clicks) { add("w " + clicks); }

    /** Volume over the socket: v &lt;up|down|mute&gt;. */
    public static void volume(String action) { add("v " + action); }

    /** Clipboard over the socket: c &lt;text&gt;. */
    public static boolean clipboard(String t) {
        if (t == null || t.length() == 0 || t.length() > CLIP_MAX) return false;
        add("c " + t.replace("\n", " ").replace("\r", " "));
        return true;
    }

    public static void key(String name) { add("k " + name); }

    public static void text(String t) {
        if (t == null) return;
        add("t " + t.replace("\n", " ").replace("\r", " "));
    }

    private static void add(String line) {
        if (!connected) return;
        synchronized (queue) {
            if (queue.size() < MAX_QUEUE) queue.addLast(line);
        }
    }

    private static void loop() {
        int fails = 0;
        while (running) {
            Socket s = null;
            try {
                s = new Socket();
                s.connect(new InetSocketAddress(host, PORT), 4000);
                s.setTcpNoDelay(true);
                OutputStream out = s.getOutputStream();
                out.write(("CTL1 " + code + "\n").getBytes("UTF-8"));
                out.flush();
                // the PC answers OK or NO. Until it does, this is not a connection: claiming one
                // is what made every command vanish for a whole night without an error.
                String hello = readHello(s, 3000);
                if (hello == null) {
                    state = "بيتصل";
                    throw new java.io.IOException("no hello");
                }
                if (hello.startsWith("NO")) {
                    state = "الكود مش مقبول للتحكم";
                    connected = false;
                    refused();
                    throw new java.io.IOException("handshake refused: " + hello);
                }
                if (!hello.startsWith("OK")) {
                    state = "رد غير مفهوم: " + hello;
                    connected = false;
                    throw new java.io.IOException("bad hello: " + hello);
                }
                startReader(s);
                connected = true;
                fails = 0;
                state = "تحكم مباشر";
                Log.i(TAG, "ctl connected " + host + ":" + PORT);

                long last = 0;
                long lastPing = System.currentTimeMillis();
                while (running) {
                    String line = null;
                    synchronized (queue) { line = queue.pollFirst(); }
                    if (line == null && posDirty) {
                        line = String.format(Locale.US, "m %.4f %.4f", px, py);
                        posDirty = false;
                    }
                    if (line == null && System.currentTimeMillis() - lastPing > pingMs) {
                        // «p» on its own: the PC counts it as a sign of life and never answers it.
                        // Without a line of our own a closed socket is invisible: the PC drops a
                        // silent connection, the phone keeps writing into a dead pipe and still
                        // believes it is connected, so files pushed from the PC never arrive.
                        line = "p";
                        lastPing = System.currentTimeMillis();
                    }
                    if (line == null) {
                        sleep(4);
                        continue;
                    }
                    long gap = MIN_GAP_MS - (System.currentTimeMillis() - last);
                    if (gap > 0) sleep(gap);
                    out.write((line + "\n").getBytes("UTF-8"));
                    out.flush();
                    last = System.currentTimeMillis();
                }
            } catch (Exception e) {
                Log.w(TAG, "ctl: " + e);
            } finally {
                connected = false;
                if (running) state = "بيتصل";
                if (s != null) { try { s.close(); } catch (Exception ignored) { } }
            }
            if (running) {
                // a PC that is off, a Wi-Fi that just moved: retry at once, then slower and slower,
                // so a link that is gone for a while is not hammered and a link that comes back is
                // taken within a second
                fails++;
                int shift = Math.min(fails - 1, 4);
                sleep(Math.min(15000, 1000L << shift));
            }
        }
        connected = false;
        state = "متوقف";
    }

    /** The handshake answer, one line, with a deadline. The rest of the stream goes to startReader. */
    private static String readHello(Socket s, int timeoutMs) {
        try {
            s.setSoTimeout(timeoutMs);
            java.io.InputStream in = s.getInputStream();
            StringBuilder sb = new StringBuilder();
            int b;
            while ((b = in.read()) >= 0) {
                if (b == '\n') break;
                if (b != '\r') sb.append((char) b);
                if (sb.length() > 64) break;
            }
            s.setSoTimeout(0);
            return sb.length() == 0 ? null : sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    /** One place that decides what a line from the PC does, whichever road it came on: the
     *  socket, or the PC's /phonecmd queue when the socket is not up. */
    static void dispatch(String line) {
        if (line == null) return;
        String t = line.trim();
        if (t.length() == 0) return;
        if (t.startsWith("C!")) {
            // the PC refuses oversized text outright rather than truncating it
            toast("النص كبير أوي مش هيتبعت");
            return;
        }
        if (t.startsWith("C ")) {
            setClipboardIn(unescape(t.substring(2)));
            return;
        }
        // F <bytes> <name>: the PC saved the file on its own disk and pushed it. One line, the
        // name is everything after the size, spaces and Arabic included.
        if (t.startsWith("F ")) {
            String rest = t.substring(2);
            String[] parts = rest.split(" ", 2);
            if (parts.length == 2) {
                long size = -1;
                try { size = Long.parseLong(parts[0].trim()); } catch (Exception ignored) { }
                Incoming.start(parts[1], size);
            }
            return;
        }
        // M 1 / M 0: the PC asks for the phone's microphone, and the answer goes back on the
        // same socket. An M line it does not understand gets no answer at all.
        // A 1 / A 0 / A 2: the PC asks for the phone's own sound, stops it, or mutes it without
        // closing the stream. Same shape as M: one answer line, silence for anything unknown.
        if (t.startsWith("A ")) {
            String arg = t.substring(2).trim();
            if ("1".equals(arg)) {
                String why = PhoneAudio.start(appCtx);
                lastMicReply = why.length() == 0 ? "A ok 1" : "A no " + why;
                add(lastMicReply);
            } else if ("0".equals(arg)) {
                PhoneAudio.stop();
                lastMicReply = "A ok 0";
                add(lastMicReply);
            } else if ("2".equals(arg)) {
                PhoneAudio.mute(!PhoneAudio.isMuted());
                lastMicReply = "A ok 2";
                add(lastMicReply);
            } else {
                lastMicReply = "";
            }
            return;
        }
        if (t.startsWith("M ")) {
            String arg = t.substring(2).trim();
            if ("1".equals(arg)) {
                boolean ok = PhoneMic.startForPc(appCtx);
                lastMicReply = ok ? "M ok 1" : "M no " + PhoneMic.shortReason();
                add(lastMicReply);
            } else if ("0".equals(arg)) {
                PhoneMic.stopForPc();
                lastMicReply = "M ok 0";
                add(lastMicReply);
            } else {
                lastMicReply = "";      // not an M the app knows: no answer at all
            }
            return;
        }
        if (!t.startsWith("G ")) return;
        // G s stops the phone->PC stream; the PC clears its own card itself
        if (t.equals("G s")) {
            stopStreaming();
            return;
        }
        // Typing needs no share: a text typed at the PC is for the phone in his hand, whether or
        // not its screen is being sent. Everything else that drives the phone (mouse, drags,
        // wheel, global keys, volume) still waits for the share, so a mouse on the PC cannot move
        // a phone that is idle.
        if (!isTyping(t) && !ScreenStreamService.streaming) return;
        LinkAccessibilityService.handleLine(t);
    }

    /** G y &lt;text&gt;: the PC typing into the phone. */
    static boolean isTyping(String line) {
        String t = line.trim();
        return t.equals("G y") || t.startsWith("G y ");
    }

    /** The socket is the fast road. While it is down, the PC keeps what was typed at it in
     *  /phonecmd for two minutes, so this reads that queue instead of losing the text. */
    private static void pollLoop() {
        int quiet = 0;
        while (running) {
            if (connected || baseUrl.length() < 8) { sleep(1000); quiet = 0; continue; }
            String body = null;
            try {
                body = Net.getText(baseUrl, "/phonecmd");
            } catch (Exception e) {
                // a PC older than 3.1.20 has no such route: slow right down instead of asking twice a second
                quiet = Math.min(quiet + 1, 4);
            }
            if (body != null) {
                quiet = 0;
                String b = body.trim();
                if (!b.equals(lastCmdBody)) {
                    lastCmdBody = b;
                    java.util.List<String> lines;
                    synchronized (cmdSeen) { lines = PhoneCmd.lines(b, cmdSeen); }
                    for (int i = 0; i < lines.size(); i++) dispatch(lines.get(i));
                }
            }
            sleep(quiet == 0 ? 2000 : 15000);
        }
    }

    /** Everything the PC sends back: UTF-8 lines, "G ..." means control the phone. */
    private static void startReader(final Socket s) {
        Thread r = new Thread(new Runnable() {
            public void run() {
                try {
                    java.io.BufferedReader in = new java.io.BufferedReader(
                            new java.io.InputStreamReader(s.getInputStream(), "UTF-8"));
                    String line;
                    while (running && (line = in.readLine()) != null) {
                        dispatch(line);
                    }
                } catch (Exception e) {
                    Log.w(TAG, "ctl read ended: " + e);
                } finally {
                    try { s.close(); } catch (Exception ignored) { }
                }
            }
        }, "ctl-read");
        r.setDaemon(true);
        r.start();
    }

    // ---------------- clipboard ----------------

    /** One line, so a backslash is doubled and every CR/LF becomes a literal backslash-n. */
    public static String escape(String s) {
        if (s == null) return "";
        String t = s.replace("\r\n", "\n").replace('\r', '\n');
        StringBuilder b = new StringBuilder(t.length() + 16);
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '\\') b.append("\\\\");
            else if (c == '\n') b.append("\\n");
            else b.append(c);
        }
        return b.toString();
    }

    public static String unescape(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                if (n == 'n') b.append('\n');
                else if (n == '\\') b.append('\\');
                else { b.append('\\'); b.append(n); }
            } else {
                b.append(c);
            }
        }
        return b.toString();
    }

    /** Phone to PC. Returns false when it cannot go (too long, or the socket is down). */
    public static boolean sendClipboard(String text) {
        if (text == null) return false;
        if (text.length() > CLIP_MAX) {
            toast("النص كبير أوي مش هيتبعت");
            return false;
        }
        if (!connected) return false;
        add("c " + escape(text));
        return true;
    }

    private static void setClipboardIn(String text) {
        final Context c = appCtx;
        if (c == null) return;
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    c.getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(android.content.ClipData.newPlainText("ScreenLink", text));
            toast("اتنسخ من الكمبيوتر");
        } catch (Exception e) {
            Log.w(TAG, "clipboard failed: " + e);
        }
    }

    private static void toast(final String msg) {
        final Context c = appCtx;
        if (c == null) return;
        MAIN.post(new Runnable() {
            public void run() {
                Toast.makeText(c, msg, Toast.LENGTH_SHORT).show();
            }
        });
    }

    /** The PC closed the mirror: stop the encoder, the foreground service and the UI state. */
    private static void stopStreaming() {
        final Context c = appCtx;
        if (c == null) return;
        try {
            Intent svc = new Intent(c, ScreenStreamService.class);
            svc.setAction(ScreenStreamService.ACTION_STOP);
            c.startService(svc);
            Log.i(TAG, "G s: stopping the stream");
        } catch (Exception e) {
            Log.w(TAG, "G s failed: " + e);
        }
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }
}
