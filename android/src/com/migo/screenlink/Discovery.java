package com.migo.screenlink;

import android.util.Log;

import org.json.JSONObject;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Finds PCs on the same WiFi: they broadcast a small JSON line on UDP 8734 every second or two.
 * A PC disappears from the list six seconds after its last beacon, so a list that goes empty
 * means broadcast is blocked on this network - typing the address by hand still works.
 *
 * The beacon carries the PC's current code, which is what makes the connect automatic: the code
 * travels in the packet, so nothing is ever opened to a PC that did not hand its own code over.
 * A packet with no code still puts the PC on the list; the app just cannot join by itself.
 *
 * Battery and lifetime: one socket, one blocking read with a one second timeout, no timers and no
 * wake locks. stop() closes the socket, which is what ends the thread - before this, the thread
 * sat inside receive() forever and the socket outlived the app.
 */
public class Discovery {
    private static final String TAG = "ScreenLink";
    private static final int PORT = 8734;
    private static final long TTL_MS = 6000;
    private static final int SO_TIMEOUT_MS = 1000;

    public static class Pc {
        public String name = "";
        public String ip = "";
        public int port = 8731;
        public int ctl = 8733;
        /** The code the PC put in its own beacon; empty when this PC build does not send one. */
        public String code = "";
        public long seen = 0;

        public String key() { return ip + ":" + port; }
    }

    /** Called once per PC per appearance, on the discovery thread, never on the UI thread. */
    public interface OnPc { void onFound(Pc pc); }

    private static final ConcurrentHashMap<String, Pc> found = new ConcurrentHashMap<String, Pc>();
    private static volatile boolean running = false;
    private static volatile OnPc listener;
    private static volatile DatagramSocket sock;
    private static Thread thread;

    public static void setListener(OnPc l) { listener = l; }

    public static synchronized void start() {
        if (running) return;
        running = true;
        thread = new Thread(new Runnable() {
            public void run() { loop(); }
        }, "discovery");
        thread.setDaemon(true);
        thread.start();
    }

    /** Closes the socket, so the blocked read returns now and the thread ends with the app. */
    public static synchronized void stop() {
        running = false;
        DatagramSocket s = sock;
        sock = null;
        if (s != null) {
            try { s.close(); } catch (Exception ignored) { }
        }
        thread = null;
        found.clear();
    }

    /** Test/render hook: pretend this PC was discovered. Never called from app code. */
    public static void addForTest(String name, String ip, int port) {
        addForTest(name, ip, port, "");
    }

    /** Test/render hook, with the code the beacon would have carried. */
    public static void addForTest(String name, String ip, int port, String code) {
        Pc p = new Pc();
        p.name = name;
        p.ip = ip;
        p.port = port;
        p.code = code == null ? "" : code;
        p.seen = System.currentTimeMillis();
        found.put(p.key(), p);
    }

    /** Live list, oldest beacons already dropped, sorted by name. */
    public static List<Pc> list() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, Pc>> it = found.entrySet().iterator();
        while (it.hasNext()) {
            Pc p = it.next().getValue();
            if (now - p.seen > TTL_MS) it.remove();
        }
        List<Pc> out = new ArrayList<Pc>(found.values());
        Collections.sort(out, new Comparator<Pc>() {
            public int compare(Pc a, Pc b) { return a.name.compareToIgnoreCase(b.name); }
        });
        return out;
    }

    /**
     * One beacon line to a Pc, or null when the line is not ours. Kept pure so the parsing can be
     * tested without a network: the field names are the PC's, and a missing ip falls back to the
     * address the packet actually came from.
     */
    public static Pc parse(String line, String fromIp) {
        if (line == null) return null;
        String s = line.trim();
        if (!s.startsWith("{")) return null;
        try {
            JSONObject o = new JSONObject(s);
            if (!"ScreenLink".equals(o.optString("app", ""))) return null;
            Pc pc = new Pc();
            pc.name = o.optString("name", "PC");
            pc.ip = o.optString("ip", "");
            pc.port = o.optInt("port", 8731);
            pc.ctl = o.optInt("ctl", 8733);
            pc.code = o.optString("code", "").trim();
            if (pc.ip.length() == 0) pc.ip = fromIp == null ? "" : fromIp;
            if (pc.ip.length() == 0) return null;
            if (pc.port <= 0 || pc.port > 65535) pc.port = 8731;
            pc.seen = System.currentTimeMillis();
            return pc;
        } catch (Exception e) {
            return null;
        }
    }

    private static void loop() {
        DatagramSocket s = null;
        try {
            s = new DatagramSocket(null);
            s.setReuseAddress(true);
            s.setBroadcast(true);
            s.setSoTimeout(SO_TIMEOUT_MS);
            s.bind(new InetSocketAddress(PORT));
            sock = s;
            byte[] buf = new byte[512];
            while (running) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    s.receive(p);
                } catch (java.net.SocketTimeoutException tick) {
                    continue;   // a quiet second: check whether the app still wants us
                } catch (Exception closed) {
                    break;      // stop() closed the socket
                }
                Pc pc = parse(new String(p.getData(), 0, p.getLength(), "UTF-8"),
                        p.getAddress() == null ? "" : p.getAddress().getHostAddress());
                if (pc == null) continue;
                boolean isNew = !found.containsKey(pc.key());
                found.put(pc.key(), pc);
                if (isNew) {
                    OnPc l = listener;
                    if (l != null) {
                        try { l.onFound(pc); } catch (Throwable ignored) { }
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "discovery stopped: " + e);
        } finally {
            if (s != null) s.close();
        }
    }
}
