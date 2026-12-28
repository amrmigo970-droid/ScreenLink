package com.migo.screenlink;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

public class Net {
    /** A non-200 answer with its body kept: the PC's refusal text is what the screen must show. */
    public static class HttpErr extends Exception {
        public final int code;
        public final String body;
        public HttpErr(int c, String b) {
            super(httpMessage(c, b));
            code = c;
            body = b == null ? "" : b;
        }
    }

    /** The status and the PC's own words: a bare "HTTP 400" hid what the PC actually said. */
    public static String httpMessage(int code, String body) {
        String b = body == null ? "" : body.trim().replace('\n', ' ').replace('\r', ' ');
        while (b.indexOf("  ") >= 0) b = b.replace("  ", " ");
        if (b.length() > 140) b = b.substring(0, 140) + "...";
        return b.length() == 0 ? "HTTP " + code : "HTTP " + code + ": " + b;
    }

    public static String readAll(InputStream in) {
        if (in == null) return "";
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            in.close();
            return bo.toString("UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    public static JSONObject post(String base, String path, JSONObject body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(base + path).openConnection();
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setConnectTimeout(5000);
        c.setReadTimeout(15000);
        c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        byte[] data = (body == null ? new JSONObject() : body).toString().getBytes("UTF-8");
        c.setFixedLengthStreamingMode(data.length);
        OutputStream os = c.getOutputStream();
        os.write(data);
        os.flush();
        os.close();
        int code = c.getResponseCode();
        String s = readAll(code >= 400 ? c.getErrorStream() : c.getInputStream());
        c.disconnect();
        if (code != 200) throw new Exception(httpMessage(code, s));
        return s.length() == 0 ? new JSONObject() : new JSONObject(s);
    }

    /** POST that keeps the socket alive (no disconnect) for high-rate pointer events. */
    public static JSONObject postFast(String base, String path, JSONObject body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(base + path).openConnection();
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setConnectTimeout(2000);
        c.setReadTimeout(2000);
        c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        c.setRequestProperty("Connection", "keep-alive");
        byte[] data = (body == null ? new JSONObject() : body).toString().getBytes("UTF-8");
        c.setFixedLengthStreamingMode(data.length);
        OutputStream os = c.getOutputStream();
        os.write(data);
        os.flush();
        os.close();
        int code = c.getResponseCode();
        String s = readAll(code >= 400 ? c.getErrorStream() : c.getInputStream());
        if (code != 200) throw new Exception(httpMessage(code, s));
        return s.length() == 0 ? new JSONObject() : new JSONObject(s);
    }

    /** POST and hand back the reply text exactly as it arrived, whatever the status. */
    public static String postText(String base, String path, JSONObject body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(base + path).openConnection();
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setConnectTimeout(5000);
        c.setReadTimeout(15000);
        c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        byte[] data = (body == null ? new JSONObject() : body).toString().getBytes("UTF-8");
        c.setFixedLengthStreamingMode(data.length);
        OutputStream os = c.getOutputStream();
        os.write(data);
        os.flush();
        os.close();
        int code = c.getResponseCode();
        String s = readAll(code >= 400 ? c.getErrorStream() : c.getInputStream());
        c.disconnect();
        if (code != 200) throw new HttpErr(code, s);
        return s;
    }

    public static JSONObject get(String base, String path) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(base + path).openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(15000);
        int code = c.getResponseCode();
        String s = readAll(code >= 400 ? c.getErrorStream() : c.getInputStream());
        c.disconnect();
        if (code != 200) throw new Exception(httpMessage(code, s));
        return s.length() == 0 ? new JSONObject() : new JSONObject(s);
    }

    /** The same GET, kept as text: a queue of lines is not JSON and must not be parsed as one. */
    public static String getText(String base, String path) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(base + path).openConnection();
        c.setConnectTimeout(4000);
        c.setReadTimeout(8000);
        int code = c.getResponseCode();
        String s = readAll(code >= 400 ? c.getErrorStream() : c.getInputStream());
        c.disconnect();
        if (code != 200) throw new Exception(httpMessage(code, s));
        return s;
    }

    public static byte[] getBytes(String base, String path) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(base + path).openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(20000);
        int code = c.getResponseCode();
        if (code != 200) throw new Exception(httpMessage(code, readAll(c.getErrorStream())));
        InputStream in = c.getInputStream();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] b = new byte[16384];
        int n;
        while ((n = in.read(b)) > 0) bo.write(b, 0, n);
        in.close();
        c.disconnect();
        return bo.toByteArray();
    }
}
