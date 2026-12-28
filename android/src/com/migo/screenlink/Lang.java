package com.migo.screenlink;

import java.util.HashMap;

/**
 * One switch for the whole app's language. Arabic is the source: every string in the code is
 * written in Arabic, and in English mode the same string is looked up in the table and replaced.
 * A string with no entry stays as it is, so a missing translation shows Arabic rather than a gap.
 */
public class Lang {
    public static final String PREFS = MainActivity.PREFS;
    private static volatile boolean en = false;
    private static final HashMap<String, String> TABLE = new HashMap<String, String>();

    public static boolean en() { return en; }

    public static void init(android.content.Context c) {
        if (c == null) return;
        try { en = c.getSharedPreferences(PREFS, 0).getBoolean("lang_en", false); } catch (Exception ignored) { }
    }

    public static void set(android.content.Context c, boolean english) {
        en = english;
        try { c.getSharedPreferences(PREFS, 0).edit().putBoolean("lang_en", english).apply(); } catch (Exception ignored) { }
    }

    /** The string to show: the English entry in English mode, the Arabic itself otherwise. */
    public static String t(String ar) {
        if (!en || ar == null) return ar;
        String v = TABLE.get(ar);
        return v == null ? ar : v;
    }


    public static void set(android.widget.TextView v, String ar) {
        if (v == null) return;
        v.setText(t(ar));
    }

    public static void hint(android.widget.TextView v, String ar) {
        if (v == null) return;
        v.setHint(t(ar));
    }

    static {
        Table.fill(TABLE);
    }
}
