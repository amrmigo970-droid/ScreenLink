package com.migo.screenlink;

import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

/**
 * One door to the PC, built on the camera/microphone protocol: the code travels in the
 * X-ScreenLink-Code header, and any 403 means the code moved — so it asks /pair with the stored
 * pair key, takes the new code, remembers it and retries the very same request once.
 *
 * The older calls (status, clip, type, mouse) still build their URL with the code in the path;
 * they are re-paired by the same rule through MainActivity.codeError(). New work goes through here.
 */
public class Pc {

    /** Called when a re-pair finds a new code, so the app can save it where everything else reads it. */
    public interface OnCode {
        void changed(String base, String code);
    }

    private static volatile String base = "";
    private static volatile String code = "";
    private static volatile String pairKey = "";
    private static volatile OnCode listener;

    public static void setListener(OnCode l) { listener = l; }

    public static void init(String b, String c, String pair) {
        if (b != null && b.length() > 7) base = trimSlash(b);
        if (c != null) code = c;
        if (pair != null) pairKey = pair;
    }

    public static String base() { return base; }
    public static String code() { return code; }
    public static boolean ready() { return base.length() > 7; }

    private static String trimSlash(String s) {
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    /** POST a JSON body. Returns the reply; throws with the PC's own words on a refusal. */
    public static JSONObject postJson(String path, JSONObject body) throws Exception {
        return call("POST", path, body == null ? new byte[0] : body.toString().getBytes("UTF-8"),
                "application/json; charset=utf-8");
    }

    /** POST raw bytes (one JPEG frame, one PCM block). */
    public static JSONObject postBytes(String path, byte[] body, String contentType) throws Exception {
        return call("POST", path, body, contentType);
    }

    public static JSONObject get(String path) throws Exception {
        return call("GET", path, null, null);
    }

    private static JSONObject call(String method, String path, byte[] body, String ctype) throws Exception {
        String b = base;
        if (b.length() < 8) throw new Exception("مفيش لينك محفوظ");
        int attempt = 0;
        while (true) {
            HttpURLConnection c = (HttpURLConnection) new URL(b + path).openConnection();
            c.setRequestMethod(method);
            c.setConnectTimeout(4000);
            c.setReadTimeout(method.equals("GET") ? 8000 : 12000);
            if (code.length() > 0) c.setRequestProperty("X-ScreenLink-Code", code);
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", ctype == null ? "application/octet-stream" : ctype);
                c.setFixedLengthStreamingMode(body.length);
                OutputStream o = c.getOutputStream();
                o.write(body);
                o.flush();
                o.close();
            }
            int status = c.getResponseCode();
            String text = Net.readAll(status >= 400 ? c.getErrorStream() : c.getInputStream());
            c.disconnect();
            if (status == 403 && attempt == 0) {
                // the code moved: pair again and retry this same request, silently
                if (repair()) { attempt++; continue; }
                throw new Exception("الكود اتغيّر ومفتاح الاقتران مش نافع — امسح الكود من الكمبيوتر واعمل QR من جديد");
            }
            if (isCameraOff(status, text)) throw new CameraOff();
            if (status != 200) throw new Exception(Net.httpMessage(status, text));
            return text.trim().length() == 0 ? new JSONObject() : new JSONObject(text);
        }
    }

    /** The PC says its camera switch is off (409 camera_off). Its own words, in Arabic. */
    public static class CameraOff extends Exception {
        public CameraOff() { super("الكاميرا مقفولة من الكمبيوتر"); }
    }

    private static boolean isCameraOff(int status, String text) {
        return status == 409 && text != null && text.indexOf("camera_off") >= 0;
    }

    /** /settings carries "camon": whether the PC's camera switch is on. Unknown counts as on:
     *  a failed read must never look like a closed camera. */
    public static boolean camOn() {
        try { return get("/settings").optBoolean("camon", true); }
        catch (Exception e) { return true; }
    }

    /** GET /pair?key= — the only route that needs no code. */
    public static boolean repair() {
        String b = base;
        String k = pairKey;
        if (b.length() < 8 || k == null || k.length() == 0) return false;
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(b + "/pair?key=" + URLEncoder.encode(k, "UTF-8")).openConnection();
            c.setConnectTimeout(4000);
            c.setReadTimeout(6000);
            int status = c.getResponseCode();
            String text = Net.readAll(status >= 400 ? c.getErrorStream() : c.getInputStream());
            c.disconnect();
            if (status != 200) return false;
            JSONObject r = new JSONObject(text);
            if (!r.optBoolean("ok", false)) return false;
            String fresh = r.optString("code", "");
            if (fresh.length() == 0) return false;
            code = fresh;
            OnCode l = listener;
            if (l != null) l.changed(base, fresh);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** A kept-alive socket for the two streaming routes: one connection, frames back to back,
     *  each as [4-byte little-endian length][bytes]. The reply only comes when the stream ends. */
    /** One streamed block on the wire: [4 bytes little-endian length][body]. The PC strips the
     *  length; a body that is not a whole number of 16-bit samples turns speech into noise. */
    static byte[] framedBlock(byte[] body) {
        int n = body.length;
        byte[] out = new byte[4 + n];
        out[0] = (byte) (n & 0xff);
        out[1] = (byte) ((n >>> 8) & 0xff);
        out[2] = (byte) ((n >>> 16) & 0xff);
        out[3] = (byte) ((n >>> 24) & 0xff);
        System.arraycopy(body, 0, out, 4, n);
        return out;
    }

    public static class Stream {
        private HttpURLConnection conn = null;
        private OutputStream out = null;

        public boolean open(String path, String contentType) {
            close();
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(base + path).openConnection();
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setConnectTimeout(4000);
                c.setReadTimeout(0);
                c.setChunkedStreamingMode(0);
                c.setRequestProperty("Content-Type", contentType);
                if (code.length() > 0) c.setRequestProperty("X-ScreenLink-Code", code);
                out = c.getOutputStream();
                conn = c;
                return true;
            } catch (Exception e) {
                close();
                return false;
            }
        }

        public boolean write(byte[] body) {
            if (out == null || body == null || body.length == 0) return false;
            try {
                out.write(framedBlock(body));
                out.flush();
                return true;
            } catch (Exception e) {
                close();
                return false;
            }
        }

        public boolean alive() { return out != null; }

        public void close() {
            try { if (out != null) out.close(); } catch (Exception ignored) { }
            out = null;
            try { if (conn != null) conn.disconnect(); } catch (Exception ignored) { }
            conn = null;
        }
    }
}
