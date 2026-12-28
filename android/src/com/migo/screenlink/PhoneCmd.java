package com.migo.screenlink;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * GET /phonecmd, the PC's own short queue of what was typed at it while this phone was not
 * listening on the socket (the PC keeps the last 10 texts for two minutes). This turns that queue
 * into the same "G ..." lines the socket carries, so one place can run both.
 *
 * The parsing is a pure function: a test feeds it the PC's own body and reads the lines back.
 */
public class PhoneCmd {

    /** One poll. Items already in {@code seen} are dropped, so a queue that answers the same way
     *  twice never types the same text twice. */
    static List<String> lines(String body, Set<String> seen) {
        List<String> out = new ArrayList<String>();
        if (body == null) return out;
        String b = body.trim();
        if (b.length() == 0) return out;
        if (b.startsWith("{") || b.startsWith("[")) {
            try {
                JSONArray arr = b.startsWith("[") ? new JSONArray(b) : arrayIn(new JSONObject(b));
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        Object o = arr.opt(i);
                        if (o instanceof String) {
                            add(out, seen, (String) o, "s:" + ((String) o).trim());
                        } else if (o instanceof JSONObject) {
                            JSONObject j = (JSONObject) o;
                            String line = first(j, "line", "cmd", "command", "text", "body");
                            String id = first(j, "id", "ts", "at", "time", "seq");
                            if (line != null) {
                                add(out, seen, line, "j:" + (id == null ? "" : id) + "|" + line.trim());
                            }
                        }
                    }
                    return out;
                }
            } catch (Exception e) {
                // not the shape it looked like: read it as plain lines below
            }
        }
        String[] raw = b.split("\n");
        for (int i = 0; i < raw.length; i++) add(out, seen, raw[i], "l:" + raw[i].trim());
        return out;
    }

    /** The first array value in the object: the queue may be called items, cmds, queue or texts. */
    private static JSONArray arrayIn(JSONObject o) {
        String[] names = new String[]{"items", "cmds", "commands", "queue", "texts", "lines", "pending"};
        for (int i = 0; i < names.length; i++) {
            JSONArray a = o.optJSONArray(names[i]);
            if (a != null) return a;
        }
        // a single text, not a queue
        String one = first(o, "line", "cmd", "command", "text", "body");
        if (one != null) {
            JSONArray a = new JSONArray();
            a.put(one);
            return a;
        }
        return null;
    }

    private static String first(JSONObject o, String... names) {
        for (int i = 0; i < names.length; i++) {
            if (o.has(names[i]) && !o.isNull(names[i])) {
                String v = o.optString(names[i], null);
                if (v != null && v.length() > 0) return v;
            }
        }
        return null;
    }

    private static void add(List<String> out, Set<String> seen, String raw, String key) {
        if (raw == null) return;
        String t = raw.trim();
        if (t.length() == 0) return;
        if (seen != null && !seen.add(key)) return;
        out.add(toLine(t));
    }

    /** A full line is used as it is. A bare verb gets its G. Anything else is a text to type. */
    static String toLine(String t) {
        if (t.startsWith("G ")) return t;
        if (t.length() > 2 && t.charAt(1) == ' ' && VERBS.indexOf(t.charAt(0)) >= 0) return "G " + t;
        return "G y " + t;
    }

    /** The letters the PC's own G protocol uses. Kept here so a text that happens to start with
     *  "y " is not mistaken for a verb of another kind. */
    static final String VERBS = "tldgyvmwkbcs";
}
