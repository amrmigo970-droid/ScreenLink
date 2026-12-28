package com.migo.screenlink;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;

/** The launcher icon follows the accent colour, through one activity-alias per colour.

 *  Android has no other supported way to change an app icon at runtime: each alias is a
 *  launcher entry with its own icon, and exactly one of them stays enabled.
 */
public class IconSync {
    /** One alias per Ui.PALETTE colour, in the same order: grey, pink, red, blue, purple, green,
     *  lime, amber. Eight real two-tone icons, each with its own drawing. */
    static final String[] ALIASES = {".IconGrey", ".IconPink", ".IconRed", ".IconBlue",
            ".IconPurple", ".IconGreen", ".IconLime", ".IconAmber"};

    /**
     * Ui.PALETTE has more colours than there are icons, so every palette index maps to the icon
     * that suits it: white->grey, pink->red, red->red, blue->blue, purple->blue, green->green,
     * lime->green, amber->amber. Without this table an index past the fifth disabled every alias
     * and left the app with no launcher entry at all: tapping the icon opened App info.
     */
    static final int[] PALETTE_TO_ALIAS = {0, 1, 2, 3, 4, 5, 6, 7};

    /** The alias index for a palette colour, always inside ALIASES. */
    static int aliasIndexFor(int accentIndex) {
        if (accentIndex >= 0 && accentIndex < PALETTE_TO_ALIAS.length) return PALETTE_TO_ALIAS[accentIndex];
        int def = Ui.ACCENT_DEFAULT;
        if (def >= 0 && def < PALETTE_TO_ALIAS.length) return PALETTE_TO_ALIAS[def];
        return ALIASES.length - 1;
    }

    public static void apply(Context c, int accentIndex) {
        if (c == null) return;
        int target = aliasIndexFor(accentIndex);
        if (target < 0 || target >= ALIASES.length) target = ALIASES.length - 1;
        PackageManager pm = c.getPackageManager();
        String pkg = c.getPackageName();
        // the target goes on first: if anything below fails, the app still has one way in
        try {
            pm.setComponentEnabledSetting(new ComponentName(pkg, pkg + ALIASES[target]),
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP);
        } catch (Exception ignored) { }
        for (int i = 0; i < ALIASES.length; i++) {
            if (i == target) continue;
            try {
                pm.setComponentEnabledSetting(new ComponentName(pkg, pkg + ALIASES[i]),
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP);
            } catch (Exception ignored) { }
        }
    }

    /**
     * A repair at startup: if the system holds every alias disabled (what a bad update can leave
     * behind), turn the default one back on so the icon opens the app again.
     */
    public static void ensureOne(Context c) {
        if (c == null) return;
        PackageManager pm = c.getPackageManager();
        String pkg = c.getPackageName();
        for (String a : ALIASES) {
            try {
                int st = pm.getComponentEnabledSetting(new ComponentName(pkg, pkg + a));
                if (st == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                        || st == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT) {
                    return;   // one is already live
                }
            } catch (Exception ignored) { }
        }
        apply(c, c.getSharedPreferences("screenlink", 0).getInt("accent", Ui.ACCENT_DEFAULT));
    }

    public static String aliasFor(int accentIndex) {
        int i = aliasIndexFor(accentIndex);
        return ALIASES[i < 0 || i >= ALIASES.length ? ALIASES.length - 1 : i];
    }
}
