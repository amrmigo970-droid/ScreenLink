package com.migo.screenlink;

import android.content.Context;
import android.graphics.Typeface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

/** Bundled Noto Sans Arabic, so text metrics match the design renders. */
public class Typefaces {

    private static Typeface REG, MED, BOLD;
    private static String loaded;

    /** "system" (default), "noto", "plex" or "cairo". */
    public static String FAMILY = "plex";

    public static void load(Context c) {
        if (loaded != null && loaded.equals(FAMILY)) return;
        loaded = FAMILY;
        REG = MED = BOLD = null;
        if ("system".equals(FAMILY)) {
            REG = Typeface.DEFAULT;
            MED = Typeface.DEFAULT_BOLD;
            BOLD = Typeface.DEFAULT_BOLD;
            return;
        }
        String base = "noto".equals(FAMILY) ? "NotoSansArabic"
                : "plex".equals(FAMILY) ? "IBMPlexSansArabic" : "Cairo";
        String medium = "noto".equals(FAMILY) ? "Medium" : "SemiBold";
        try {
            REG = Typeface.createFromAsset(c.getAssets(), "fonts/" + base + "-Regular.ttf");
            MED = Typeface.createFromAsset(c.getAssets(), "fonts/" + base + "-" + medium + ".ttf");
            BOLD = Typeface.createFromAsset(c.getAssets(), "fonts/" + base + "-Bold.ttf");
        } catch (Throwable t) {
            REG = Typeface.DEFAULT;
            MED = Typeface.DEFAULT_BOLD;
            BOLD = Typeface.DEFAULT_BOLD;
        }
    }

    public static Typeface regular() { return REG == null ? Typeface.DEFAULT : REG; }

    public static Typeface medium() { return MED == null ? Typeface.DEFAULT_BOLD : MED; }

    public static Typeface bold() { return BOLD == null ? Typeface.DEFAULT_BOLD : BOLD; }

    /** Walks a view tree and gives every text view the bundled family. */
    public static void apply(View v) {
        if (v instanceof TextView) {
            TextView t = (TextView) v;
            boolean isBold = t.getTypeface() != null && t.getTypeface().isBold();
            t.setTypeface(isBold ? bold() : regular());
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) apply(g.getChildAt(i));
        }
    }
}
