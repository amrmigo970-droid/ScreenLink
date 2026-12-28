package com.migo.screenlink;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The PCs this app has paired with. One record per ip:port keeps the code and the pair key the
 * PC hands out on /info. The pair key is fixed for the life of the PC's install and survives code
 * changes, so GET /pair?key=... is how the app comes back without a scan and without typing:
 * it returns the code the PC is using right now.
 */
public class Pairing {
    private static final String LIST = "pc_list";

    private static JSONArray all(SharedPreferences p) {
        try {
            return new JSONArray(p.getString(LIST, "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    private static void write(SharedPreferences p, JSONArray a) {
        p.edit().putString(LIST, a.toString()).apply();
    }

    private static int indexOf(JSONArray a, String ip, int port) {
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            if (ip.equals(o.optString("ip")) && o.optInt("port", 8731) == port) return i;
        }
        return -1;
    }

    public static JSONObject find(SharedPreferences p, String ip, int port) {
        JSONArray a = all(p);
        int i = indexOf(a, ip, port);
        return i < 0 ? null : a.optJSONObject(i);
    }

    /** Merges one field set into the record for this PC; empty strings leave the old value. */
    public static void save(SharedPreferences p, String ip, int port, String code, String pair, String name) {
        if (ip == null || ip.length() == 0) return;
        // one parse only: a record taken from a second parse would not be the one written back
        JSONArray a = all(p);
        int at = indexOf(a, ip, port);
        try {
            JSONObject o;
            if (at < 0) {
                o = new JSONObject();
                o.put("ip", ip);
                o.put("port", port);
                a.put(o);
            } else {
                o = a.getJSONObject(at);
            }
            if (code != null && code.length() > 0) o.put("code", code);
            if (pair != null && pair.length() > 0) o.put("pair", pair);
            if (name != null && name.length() > 0) o.put("name", name);
            write(p, a);
        } catch (Exception ignored) { }
    }

    /** Removes the record entirely: the code and the pair key both go. */
    public static void forget(SharedPreferences p, String ip, int port) {
        JSONArray a = all(p);
        int at = indexOf(a, ip, port);
        if (at < 0) return;
        a.remove(at);
        write(p, a);
    }

    public static void dropPair(SharedPreferences p, String ip, int port) {
        JSONArray a = all(p);
        int at = indexOf(a, ip, port);
        if (at < 0) return;
        try {
            a.getJSONObject(at).remove("pair");
            write(p, a);
        } catch (Exception ignored) { }
    }

    public static String pairOf(SharedPreferences p, String ip, int port) {
        JSONObject o = find(p, ip, port);
        return o == null ? "" : o.optString("pair", "");
    }

    public static String codeOf(SharedPreferences p, String ip, int port) {
        JSONObject o = find(p, ip, port);
        return o == null ? "" : o.optString("code", "");
    }

    /** The PC cannot see the other machines on the network, so the app checks its own saved PCs. */
    public static boolean takenByOther(SharedPreferences p, String code, String ip, int port) {
        JSONArray a = all(p);
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            if (ip.equals(o.optString("ip")) && o.optInt("port", 8731) == port) continue;
            if (code.equals(o.optString("code", ""))) return true;
        }
        return false;
    }

    public static String base(String ip, int port) {
        return "http://" + ip + ":" + port;
    }

    /**
     * GET /pair?key=... answers with the code the PC uses now.
     * Returns the code, "" when the app has no key or the PC did not answer (keep the saved link),
     * or null when the PC answered and refused the key, which means the pairing is dead.
     */
    public static String learnCode(SharedPreferences p, String ip, int port) {
        String pair = pairOf(p, ip, port);
        if (pair.length() == 0) return "";
        JSONObject o;
        try {
            o = Net.get(base(ip, port), "/pair?key=" + pair);
        } catch (Exception e) {
            return "";
        }
        if (o.optBoolean("ok", false)) {
            String code = o.optString("code", "");
            if (code.length() > 0) {
                save(p, ip, port, code, pair, o.optString("name", ""));
                return code;
            }
            return "";
        }
        if ("bad_key".equals(o.optString("error", ""))) {
            dropPair(p, ip, port);
            return null;
        }
        return "";
    }

    /** POST /<currentCode>/setcode. The reply is the PC's own: ok plus the url, or an error name. */
    public static JSONObject setCode(String ip, int port, String currentCode, String newCode) {
        try {
            JSONObject body = new JSONObject();
            body.put("code", newCode);
            return Net.post(base(ip, port) + "/" + currentCode, "/setcode", body);
        } catch (Exception e) {
            return null;
        }
    }

    /** After a connect, take the pair key the PC reports on /<code>/info and keep it. */
    public static void rememberFromInfo(SharedPreferences p, String baseUrl) {
        String ip = MainActivity.hostFromUrl(baseUrl);
        if (ip.length() == 0) return;
        int port = 8731;
        String code = MainActivity.codeOf(baseUrl);
        try {
            int q = android.net.Uri.parse(MainActivity.normalized(baseUrl)).getPort();
            if (q > 0) port = q;
        } catch (Exception ignored) { }
        try {
            JSONObject o = Net.get(MainActivity.baseOf(baseUrl), "/info");
            String pair = o.optString("pair", "");
            if (pair.length() > 0) save(p, ip, port, code, pair, o.optString("name", ""));
        } catch (Exception ignored) { }
    }
}
