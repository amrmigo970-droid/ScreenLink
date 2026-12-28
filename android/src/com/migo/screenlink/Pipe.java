package com.migo.screenlink;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;

/** One HTTP/1.1 connection, opened once and kept for every pointer event.

 *  Net.postFast opens a new HttpURLConnection per move and only hopes Java reuses the
 *  socket; on a fast pad that is a connect per sample. This class owns the socket: same
 *  connection for every POST, replies read so the framing stays honest, and any error
 *  closes it so the next call reconnects instead of writing into a dead pipe.
 */
public class Pipe {
    private static Socket sock;
    private static InputStream in;
    private static OutputStream out;
    private static String key = "";
    private static int opened = 0;
    private static int requests = 0;

    /** How many TCP connections this pipe has opened since the last reset. */
    public static synchronized int connections() { return opened; }

    /** How many requests went out on the connections so far. */
    public static synchronized int requests() { return requests; }

    /** Round trip of the last pointer request, and a rolling average of the last 20: the number
     *  that tells a slow link apart from a slow picture. */
    private static int lastRtt = 0;
    private static final int[] rtts = new int[20];
    private static int rttCount = 0;

    public static synchronized int lastRtt() { return lastRtt; }

    public static synchronized int avgRtt() {
        if (rttCount == 0) return 0;
        int n = Math.min(rttCount, rtts.length);
        long sum = 0;
        for (int i = 0; i < n; i++) sum += rtts[i];
        return (int) (sum / n);
    }

    private static synchronized void noteRtt(long ms) {
        lastRtt = (int) ms;
        rtts[rttCount % rtts.length] = lastRtt;
        rttCount++;
    }

    public static synchronized void reset() {
        close();
        opened = 0;
        requests = 0;
    }

    static synchronized void close() {
        try { if (sock != null) sock.close(); } catch (Exception ignored) { }
        sock = null;
        in = null;
        out = null;
        key = "";
    }

    /** POST a small JSON body over the kept connection. Returns the reply body, or null on any error. */
    public static synchronized String post(String base, String path, JSONObject body) {
        try {
            URI u = URI.create(base);
            String host = u.getHost();
            if (host == null) return null;
            int port = u.getPort() > 0 ? u.getPort() : 80;
            String prefix = u.getRawPath() == null ? "" : u.getRawPath();
            while (prefix.endsWith("/")) prefix = prefix.substring(0, prefix.length() - 1);
            String want = host + ":" + port;
            if (sock == null || sock.isClosed() || !want.equals(key)) {
                close();
                Socket s = new Socket();
                s.setTcpNoDelay(true);
                s.connect(new InetSocketAddress(host, port), 2000);
                // a pointer sample is not worth a second of frozen finger: a late reply closes
                // the pipe, and the next move reconnects instead of waiting
                s.setSoTimeout(150);
                sock = s;
                in = s.getInputStream();
                out = s.getOutputStream();
                key = want;
                opened++;
            }
            byte[] data = (body == null ? new JSONObject() : body).toString().getBytes("UTF-8");
            String head = "POST " + prefix + path + " HTTP/1.1\r\n"
                    + "Host: " + host + (port == 80 ? "" : ":" + port) + "\r\n"
                    + "Content-Type: application/json; charset=utf-8\r\n"
                    + "Content-Length: " + data.length + "\r\n"
                    + "Connection: keep-alive\r\n\r\n";
            out.write(head.getBytes("UTF-8"));
            out.write(data);
            out.flush();
            requests++;
            long t0 = System.currentTimeMillis();
            String reply = readReply();
            noteRtt(System.currentTimeMillis() - t0);
            return reply;
        } catch (Exception e) {
            close();
            return null;
        }
    }

    private static String readReply() throws Exception {
        while (true) {
            String line = readLine();
            if (line == null) { close(); return null; }
            String[] p = line.split(" ");
            int code = 0;
            if (p.length > 1) { try { code = Integer.parseInt(p[1].trim()); } catch (Exception ignored) { } }
            int len = -1;
            boolean chunked = false, closeAfter = false;
            String h;
            while ((h = readLine()) != null && h.length() > 0) {
                String low = h.toLowerCase();
                if (low.startsWith("content-length:")) {
                    try { len = Integer.parseInt(h.substring(15).trim()); } catch (Exception ignored) { }
                } else if (low.startsWith("transfer-encoding:") && low.contains("chunked")) {
                    chunked = true;
                } else if (low.startsWith("connection:") && low.contains("close")) {
                    closeAfter = true;
                }
            }
            if (code == 100) continue;                       // the PC said "keep going", the real reply follows
            String body;
            if (chunked) body = readChunks();
            else if (len >= 0) body = readN(len);
            else { body = readRest(); closeAfter = true; }   // no length: the close is the end
            if (closeAfter) close();
            if (code != 200) throw new Exception("HTTP " + code);
            return body;
        }
    }

    private static String readLine() throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) >= 0) {
            if (b == '\n') break;
            if (b != '\r') bo.write(b);
        }
        if (b < 0 && bo.size() == 0) return null;
        return bo.toString("UTF-8");
    }

    private static String readN(int n) throws Exception {
        byte[] b = new byte[n];
        int got = 0;
        while (got < n) {
            int r = in.read(b, got, n - got);
            if (r < 0) break;
            got += r;
        }
        return new String(b, 0, got, "UTF-8");
    }

    private static String readChunks() throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        while (true) {
            String sizeLine = readLine();
            if (sizeLine == null) break;
            int semi = sizeLine.indexOf(';');
            if (semi >= 0) sizeLine = sizeLine.substring(0, semi);
            int size;
            try { size = Integer.parseInt(sizeLine.trim(), 16); } catch (Exception e) { break; }
            if (size == 0) { readLine(); break; }
            bo.write(readN(size).getBytes("UTF-8"));
            readLine();
        }
        return bo.toString("UTF-8");
    }

    private static String readRest() throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] b = new byte[4096];
        int n;
        while ((n = in.read(b)) > 0) bo.write(b, 0, n);
        return bo.toString("UTF-8");
    }
}
