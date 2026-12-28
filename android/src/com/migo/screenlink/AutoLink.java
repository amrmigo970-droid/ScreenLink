package com.migo.screenlink;

import android.content.SharedPreferences;

/**
 * The rules of the automatic connect, kept out of the UI so they can be tested on their own.
 *
 * Three things are true at once and must stay true:
 *  - the code is the door: no route below opens a PC that did not give its code over;
 *  - «افصل» wins until he asks again himself, so a blocked flag turns every automatic route off;
 *  - when the app cannot do it alone it says so and leaves him on the manual screen, never on a
 *    spinner that means nothing.
 */
public class AutoLink {
    /** «افصل» was pressed: no automatic connect until he taps «اتوصل» or types a code. */
    public static final String PREF_BLOCK = "auto_block";

    /** No automatic route is allowed right now. */
    public static final int NOTHING = 0;
    /** The beacon's code is the one we already have for this PC: walk in. */
    public static final int WITH_MATCHING_CODE = 1;
    /** Found the PC, but nothing here can open it: ask him for the code on screen. */
    public static final int ASK_CODE = 3;
    /** The PC's code moved: no join, and he types the new one. */
    public static final int CODE_CHANGED = 4;

    public static boolean blocked(SharedPreferences p) {
        return p != null && p.getBoolean(PREF_BLOCK, false);
    }

    public static void setBlocked(SharedPreferences p, boolean b) {
        if (p != null) p.edit().putBoolean(PREF_BLOCK, b).apply();
    }

    /**
     * What to do about this PC. His rule, word for word: unchanged code walks in, a changed code
     * has to be typed. So the beacon is a comparison only, never a credential of its own.
     */
    public static int route(boolean blocked, String packetCode, String savedCode) {
        if (blocked) return NOTHING;
        String p = packetCode == null ? "" : packetCode.trim();
        String s = savedCode == null ? "" : savedCode.trim();
        if (p.length() == 0) return ASK_CODE;        // nothing in the packet to compare with
        if (s.length() == 0) return ASK_CODE;        // first time on this PC
        if (p.equals(s)) return WITH_MATCHING_CODE;  // unchanged: walk in
        return CODE_CHANGED;                         // changed: he types the new one
    }

    /** The link for a PC whose beacon carried a code, or null when the packet cannot be used. */
    public static String urlFor(String ip, int port, String code, boolean blocked) {
        if (blocked) return null;
        if (ip == null || ip.trim().length() == 0) return null;
        if (port <= 0 || port > 65535) return null;
        String c = code == null ? "" : code.trim();
        if (c.length() == 0) return null;
        if (c.indexOf('/') >= 0 || c.indexOf(' ') >= 0) return null;
        return "http://" + ip.trim() + ":" + port + "/" + c;
    }

    /** «لقيت Amr-PC» - the one line he sees when the packet lands. */
    public static String foundLabel(String name) {
        String n = name == null ? "" : name.trim();
        return "لقيت " + (n.length() == 0 ? "الكمبيوتر" : n);
    }

    /** The PC to try: the one he connected to last when it is on this network, else the first. */
    public static Discovery.Pc pick(java.util.List<Discovery.Pc> pcs, String savedHost) {
        if (pcs == null || pcs.isEmpty()) return null;
        String h = savedHost == null ? "" : savedHost.trim();
        if (h.length() > 0) {
            for (Discovery.Pc p : pcs) {
                if (h.equals(p.ip)) return p;
            }
        }
        return pcs.get(0);
    }
}
