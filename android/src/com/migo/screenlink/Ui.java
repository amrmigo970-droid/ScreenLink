package com.migo.screenlink;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.HashMap;

public class Ui {
    // ---- flat dark theme (the approved redesign) ----
    /** Design direction for the three mockups only. 0 = the app as it is today. */
    public static int SKIN = 0;
    /** Shape of the «إبعت شاشة التليفون للكمبيوتر» row on the connect card: 0 today, 1/2/3 the three drafts. */
    public static int SEND_ROW = 11;   // 11 = the chosen shape: amber outline, same size as the mirror button

    public static int BG_TOP = Color.parseColor("#0A0B0D");
    public static int BG_BOTTOM = Color.parseColor("#060708");
    public static int SHEET = Color.parseColor("#0F1011");
    public static int CARD = Color.parseColor("#141619");
    public static int CARD2 = Color.parseColor("#1A1D21");
    public static int INPUT = Color.parseColor("#060708");
    public static int STROKE = Color.parseColor("#242528");
    public static int TEXT = Color.parseColor("#FFFFFF");
    public static int TEXT2 = Color.parseColor("#98A0A8");
    public static int TEXT3 = Color.parseColor("#6E767E");
    public static int ACC_A = Color.parseColor("#F0B44A");
    public static int ACC_B = Color.parseColor("#F0B44A");
    public static int ACC_C = 0xFFF0B44A;
    public static boolean DARK = true;
    /** Light theme: same layout, same amber, surfaces inverted. */
    public static boolean LIGHT = false;
    /** The accent used as text or as an icon, darker in light so it stays readable on white. */
    public static int ACC_INK = ACC_A;
    /** The accent as a wash behind a pill. */
    public static int ACC_SOFT = 0x14F0B44A;
    /** The one primary action: white on dark, near-black on light. */
    public static int PRIMARY_BG = 0xFFF0B44A, PRIMARY_INK = 0xFF0B0C0E;
    /** Chips that sit over the mirror and on the sheets. */
    public static int CHIP_FILL = 0x66060708, CHIP_STROKE = 0x33FFFFFF;
    public static int DIVIDER = 0xFF1A1B1D;
    public static int TOGGLE_OFF = 0xFF2A2F37, TOGGLE_OFF_KNOB = 0xFFD5DAE1, TOGGLE_ON_KNOB = 0xFF16181C;
    public static int GLASS_TOP = 0x33FFFFFF, GLASS_BOT = 0x17FFFFFF, GLASS_EDGE = 0x4DFFFFFF,
            GLASS_INNER = 0x40000000, GLASS_SHEEN = 0x1FFFFFFF;
    public static int DANGER = Color.parseColor("#FF6B6B");
    public static int OK = Color.parseColor("#3DDC84");
    public static int DOCK_BASE = Color.parseColor("#0B0C0D");
    public static int DOCK_TINT = 0x00000000;
    public static int DOCK_BORDER = Color.parseColor("#1A1B1D");
    public static boolean EN = false;

    public static final String[] ACCENT_NAMES_AR = {"بنفسجي", "أزرق", "سماوي", "تركواز", "أخضر",
            "ليموني", "عسلي", "برتقالي", "برتقالي غامق", "أحمر",
            "وردي", "ماجنتا", "بنفسجي غامق", "نيلي", "رمادي"};
    public static final String[] ACCENT_NAMES_EN = {"Purple", "Blue", "Cyan", "Teal", "Green",
            "Lime", "Amber", "Orange", "Deep orange", "Red",
            "Pink", "Magenta", "Violet", "Indigo", "Slate"};
    public static final int[][] ACCENTS = new int[][]{
            {Color.parseColor("#872AF5"), Color.parseColor("#A057F7"), Color.parseColor("#B175F8")},
            {Color.parseColor("#303ECB"), Color.parseColor("#4F5BD5"), Color.parseColor("#6F79DD")},
            {Color.parseColor("#1A3796"), Color.parseColor("#1E40AF"), Color.parseColor("#2A53DA")},
            {Color.parseColor("#044DFF"), Color.parseColor("#2E6BFF"), Color.parseColor("#5486FF")},
            {Color.parseColor("#0FAFF7"), Color.parseColor("#38BDF8"), Color.parseColor("#5CC9F9")},
            {Color.parseColor("#00A7BF"), Color.parseColor("#00C2DE"), Color.parseColor("#13E1FF")},
            {Color.parseColor("#00A48E"), Color.parseColor("#00BFA5"), Color.parseColor("#00F8D7")},
            {Color.parseColor("#1DA951"), Color.parseColor("#22C55E"), Color.parseColor("#3CDD77")},
            {Color.parseColor("#A4C532"), Color.parseColor("#B4D24E"), Color.parseColor("#C2DA6E")},
            {Color.parseColor("#DB9A00"), Color.parseColor("#FFB300"), Color.parseColor("#FFC12E")},
            {Color.parseColor("#F06600"), Color.parseColor("#FF7A18"), Color.parseColor("#FF9242")},
            {Color.parseColor("#D7201C"), Color.parseColor("#E53935"), Color.parseColor("#EA5D59")},
            {Color.parseColor("#9A0F36"), Color.parseColor("#B3123F"), Color.parseColor("#E61751")},
            {Color.parseColor("#FF1F6F"), Color.parseColor("#FF4D8D"), Color.parseColor("#FF6DA2")},
            {Color.parseColor("#D915FA"), Color.parseColor("#E040FB"), Color.parseColor("#E662FC")},
            {Color.parseColor("#8A8A96"), Color.parseColor("#B4B4C0"), Color.parseColor("#D8D8E2")}
    };

    /** The five accents the redesign offers: grey, red, blue, green, amber. */
    public static final int[] PALETTE = {
            Color.parseColor("#FFFFFF"),
            Color.parseColor("#FF3E9D"),
            Color.parseColor("#FF5A5A"),
            Color.parseColor("#4D9EFF"),
            Color.parseColor("#A66BFF"),
            Color.parseColor("#3DDC84"),
            Color.parseColor("#B6E24A"),
            Color.parseColor("#F0B44A")};
    public static final int ACCENT_DEFAULT = 7;

    /** Index of the neutral grey palette: no purple anywhere in that mode. */
    public static final int NEUTRAL = 0;
    public static boolean GREY = false;

    private static final HashMap<String, String> DICT = new HashMap<String, String>();

    static {
        d("الماوس", "Mouse");
        d("اسحب عشان تحرك المؤشر · دوس عشان كليك · بإصبعين عشان تعمل سكرول", "Drag to move the cursor · tap to click · two fingers to scroll");
        d("كليك شمال", "Left click");
        d("كليك يمين", "Right click");
        d("الكيبورد", "Keyboard");
        d("اكتب هنا وهيتكتب على الكمبيوتر", "Type here, it types on the PC");
        d("اكتب على الكمبيوتر", "Type on the PC");
        d("أزرار سريعة", "Quick buttons");
        d("سكرين شوت", "Screenshot");
        d("نسخ من الكمبيوتر", "Copy from PC");
        d("لصق على الكمبيوتر", "Paste to PC");
        d("صوت أعلى", "Volume up");
        d("صوت أوطى", "Volume down");
        d("مكتوم", "Mute");
        d("قفل الجهاز", "Lock PC");
        d("إعادة تشغيل", "Restart");
        d("إغلاق الجهاز", "Shut down");
        d("لا", "No");
        d("أيوه", "Yes");
        d("شاشة الكمبيوتر", "PC screen");
        d("تمام", "OK");
        d("ارسل من التليفون للكمبيوتر", "Send from phone to PC");
        d("اختار ملفات وبعت", "Pick files and send");
        d("ملفات الكمبيوتر", "PC files");
        d("تحديث", "Refresh");
        d("مفيش ملفات", "No files");
        d("تنزيل", "Download");
        d("شاشة التليفون على الكمبيوتر", "Phone screen on the PC");
        d("غير متصل", "Offline");
        d("الشاشة", "Screen");
        d("الملفات", "Files");
        d("التحكم", "Controls");
        d("الإعدادات", "Settings");
        d("متصل", "Online");
        d("افتح شاشة الكمبيوتر", "Open the PC screen");
        d("صوّر الكود اللي على شاشة الكمبيوتر، أو الصق اللينك، وهيفتح على طول.", "Scan the code on the PC screen, or paste the link, and it opens right away.");
        d("لينك الكمبيوتر", "Computer link");
        d("إزاي توصل أول مرة", "First-time setup");
        d("افتح صفحة ScreenLink على الكمبيوتر", "Open the ScreenLink page on the PC");
        d("دوس «ابدأ مشاركة الشاشة»", "Press \"Start screen share\"");
        d("صوّر الكود اللي بيظهر بالـScan", "Scan the code that appears");
        d("تغيير اللينك", "Change link");
        d("بث شاشة التليفون", "Send phone screen");
        d("إقفال المشاركة", "Stop sharing");
        d("إعادة تحميل", "Reload");
        d("الجودة", "Quality");
        d("الفريمات", "Frame rate");
        d("الشكل", "Appearance");
        d("اللغة", "Language");
        d("عن التطبيق", "About");
        d("الوضع الداكن", "Dark mode");
        d("لون التطبيق", "Accent colour");
        d("العربية", "Arabic");
        d("الإنجليزية", "English");
    }

    private static void d(String ar, String en) { DICT.put(ar, en); }

    public static String tr(String s) {
        if (!EN || s == null) return s;
        String v = DICT.get(s);
        return v == null ? s : v;
    }

    public static final String THEME_DARK = "dark", THEME_LIGHT = "light", THEME_SYSTEM = "system";

    /** Resolves the theme the way the app shows it: dark, light, or whatever Android is set to. */
    public static boolean isLight(SharedPreferences p, boolean systemNight) {
        String mode = p.getString("theme", THEME_DARK);
        if (THEME_LIGHT.equals(mode)) return true;
        if (THEME_SYSTEM.equals(mode)) return !systemNight;
        return false;
    }

    public static void applyTheme(SharedPreferences p) {
        applyTheme(p, false);
    }

    public static void applyTheme(SharedPreferences p, boolean systemNight) {
        // English is hidden in Settings until it is a real language, so a stale "en" from an
        // earlier build must not leave the app in half-English with no way back
        EN = false;
        int idx = p.getInt("accent", ACCENT_DEFAULT);
        if (idx < 0 || idx >= PALETTE.length) idx = ACCENT_DEFAULT;
        ACC_A = PALETTE[idx];
        ACC_B = PALETTE[idx];
        ACC_C = PALETTE[idx];
        GREY = idx == 0;
        LIGHT = isLight(p, systemNight);
        DARK = !LIGHT;
        if (LIGHT) {
            BG_TOP = Color.parseColor("#FFFFFF");
            BG_BOTTOM = Color.parseColor("#F4F6F8");
            SHEET = Color.parseColor("#FFFFFF");
            CARD = Color.parseColor("#F2F4F7");
            CARD2 = Color.parseColor("#E7EBF0");
            INPUT = Color.parseColor("#F7F9FB");
            STROKE = Color.parseColor("#D9DFE6");
            TEXT = Color.parseColor("#0C0E11");
            TEXT2 = Color.parseColor("#4A525C");
            TEXT3 = Color.parseColor("#66707B");
            DANGER = Color.parseColor("#C62828");
            OK = Color.parseColor("#117A43");
            DOCK_BASE = Color.parseColor("#FFFFFF");
            DOCK_TINT = 0x00000000;
            DOCK_BORDER = Color.parseColor("#E1E6EC");
            ACC_INK = Color.parseColor("#8A5A00");
            ACC_SOFT = 0x1FF0B44A;
            PRIMARY_BG = 0xFFF0B44A;
            PRIMARY_INK = 0xFF0B0C0E;
            CHIP_FILL = 0xF2FFFFFF;
            CHIP_STROKE = 0xFFD9DFE6;
            DIVIDER = 0xFFE1E6EC;
            TOGGLE_OFF = 0xFFD3D9E0;
            TOGGLE_OFF_KNOB = 0xFFFFFFFF;
            TOGGLE_ON_KNOB = 0xFF16181C;
        } else {
            BG_TOP = Color.parseColor("#0A0B0D");
            BG_BOTTOM = Color.parseColor("#060708");
            SHEET = Color.parseColor("#0F1011");
            CARD = Color.parseColor("#141619");
            CARD2 = Color.parseColor("#1A1D21");
            INPUT = Color.parseColor("#060708");
            STROKE = Color.parseColor("#242528");
            TEXT = Color.parseColor("#FFFFFF");
            TEXT2 = Color.parseColor("#98A0A8");
            TEXT3 = Color.parseColor("#6E767E");
            DANGER = Color.parseColor("#FF6B6B");
            OK = Color.parseColor("#3DDC84");
            DOCK_BASE = Color.parseColor("#0B0C0D");
            DOCK_TINT = 0x00000000;
            DOCK_BORDER = Color.parseColor("#1A1B1D");
            ACC_INK = ACC_A;
            ACC_SOFT = 0x14F0B44A;
            PRIMARY_BG = 0xFFF0B44A;
            PRIMARY_INK = 0xFF0B0C0E;
            CHIP_FILL = 0x66060708;
            CHIP_STROKE = 0x33FFFFFF;
            DIVIDER = 0xFF1A1B1D;
            TOGGLE_OFF = 0xFF2A2F37;
            TOGGLE_OFF_KNOB = 0xFFD5DAE1;
            TOGGLE_ON_KNOB = 0xFF16181C;
        }
        GLASS_TOP = 0; GLASS_BOT = 0; GLASS_EDGE = 0; GLASS_INNER = 0; GLASS_SHEEN = 0;
    }

    /** The one primary button on a screen: white, black label. */
    public static GradientDrawable solid(Context c, int fill, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(c, radius));
        return d;
    }

    /** A flat surface: fill plus a hairline, no gradient, no glow. */
    public static GradientDrawable surface(Context c, int fill, float radius) {
        return round(c, fill, STROKE, radius);
    }

    public static int dp(Context c, float v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    public static GradientDrawable round(Context c, int fill, int stroke, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(c, radius));
        if (stroke != 0) d.setStroke(Math.max(1, dp(c, 1)), stroke);
        return d;
    }

    public static GradientDrawable grad3(Context c, int a, int b, int m, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColors(new int[]{a, b, m});
        d.setOrientation(GradientDrawable.Orientation.TL_BR);
        d.setCornerRadius(dp(c, radius));
        return d;
    }

    public static int mix(int a, int b, float t) {
        if (t <= 0f) return a;
        if (t >= 1f) return b;
        return Color.rgb(
                Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * t),
                Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * t),
                Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t));
    }

    public static int blend(int a, int b) {
        return Color.rgb((Color.red(a) + Color.red(b)) / 2,
                (Color.green(a) + Color.green(b)) / 2,
                (Color.blue(a) + Color.blue(b)) / 2);
    }

    public static GradientDrawable grad(Context c, int a, int b, float radius) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{a, b});
        d.setCornerRadius(dp(c, radius));
        return d;
    }
    public static GradientDrawable primary(Context c, float radius) {
        return solid(c, ACC_A, radius);
    }

    public static GradientDrawable tri(Context c, int a, int b, int e, float radius) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{a, b, e});
        d.setCornerRadius(dp(c, radius));
        return d;
    }

    public static GradientDrawable dot(Context c, int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        d.setBounds(0, 0, dp(c, 8), dp(c, 8));
        return d;
    }

    public static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        // one door for the language: Arabic is the source, English comes from the table
        t.setText(Lang.en() ? Lang.t(s) : tr(s));
        t.setTextSize(sp);
        t.setTextColor(color);
        Typefaces.load(c);
        t.setTypeface(bold ? Typefaces.bold() : Typefaces.regular());
        return t;
    }

    public static TextView chip(Context c, String s) {
        TextView t = text(c, s, 12, TEXT, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 14), dp(c, 8), dp(c, 14), dp(c, 8));
        t.setBackground(round(c, CARD2, STROKE, 14));
        return t;
    }

    public static TextView action(Context c, String s, boolean primary) {
        TextView t = text(c, s, 13, primary ? Color.WHITE : TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 10), dp(c, 12), dp(c, 10), dp(c, 12));
        t.setBackground(primary ? grad(c, ACC_A, ACC_B, 16) : round(c, CARD2, STROKE, 16));
        return t;
    }

    /** Press feedback: a short, small scale so a tap feels like it landed. */
    public static void press(final android.view.View v) {
        if (v == null) return;
        v.setOnTouchListener(new android.view.View.OnTouchListener() {
            public boolean onTouch(android.view.View view, android.view.MotionEvent e) {
                int a = e.getActionMasked();
                if (a == android.view.MotionEvent.ACTION_DOWN) {
                    view.animate().scaleX(0.96f).scaleY(0.96f).alpha(0.85f).setDuration(80).start();
                } else if (a == android.view.MotionEvent.ACTION_UP || a == android.view.MotionEvent.ACTION_CANCEL) {
                    view.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(120).start();
                }
                return false;
            }
        });
    }

    public static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        if (SKIN == 1) {
            l.setPadding(dp(c, 18), dp(c, 18), dp(c, 18), dp(c, 18));
            l.setBackground(round(c, Color.parseColor("#14161A"), Color.parseColor("#1E2023"), 20));
        } else if (SKIN == 2) {
            l.setPadding(dp(c, 16), dp(c, 16), dp(c, 16), dp(c, 16));
            l.setBackground(round(c, Color.parseColor("#1A1C20"), Color.parseColor("#3A2E12"), 14));
        } else if (SKIN == 3) {
            l.setPadding(dp(c, 0), dp(c, 16), dp(c, 0), dp(c, 16));
            l.setBackground(null);
        } else {
            l.setPadding(dp(c, 16), dp(c, 16), dp(c, 16), dp(c, 16));
            l.setBackground(round(c, CARD, 0, 16));
        }
        return l;
    }


    /** A page sheet: flat surface, rounded top corners only, sitting over the black top area. */
    /** A themed dialog: the card is ours, the window behind it is transparent, so it follows the
     *  theme instead of the platform's dark dialog chrome. */
    public static android.app.AlertDialog dialog(Context c, View content) {
        android.app.AlertDialog d = new android.app.AlertDialog.Builder(c).create();
        d.setView(content);
        if (d.getWindow() != null) d.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
        return d;
    }

    /** A plain themed card for a dialog body. */
    public static LinearLayout dialogCard(Context c) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(c, 20), dp(c, 18), dp(c, 20), dp(c, 14));
        box.setBackground(round(c, SHEET, STROKE, 20));
        return box;
    }

    public static GradientDrawable sheetBg(Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(SHEET);
        float r = dp(c, 26);
        d.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        // a hairline on the two rounded shoulders only: the sheet keeps its edge on a black page
        d.setStroke(Math.max(1, (int) dp(c, 1)), 0xFF1E2023);
        return d;
    }

    public static TextView sectionLabel(Context c, String s) {
        if (SKIN == 3) {
            TextView t3 = text(c, s, 10, TEXT3, true);
            t3.setGravity(Gravity.RIGHT);
            t3.setPadding(0, dp(c, 22), dp(c, 0), dp(c, 10));
            return t3;
        }
        if (SKIN == 1) {
            TextView t1 = text(c, s, 11, TEXT2, true);
            t1.setGravity(Gravity.RIGHT);
            t1.setPadding(0, dp(c, 20), dp(c, 0), dp(c, 8));
            return t1;
        }
        TextView t = text(c, s, 11, ACC_INK, false);   // the promo identity: amber section marks
        t.setGravity(Gravity.RIGHT);
        t.setPadding(0, dp(c, 14), dp(c, 0), dp(c, 6));
        return t;
    }

    /** The white primary action: one per screen, black label. */
    public static TextView primaryBtn(Context c, String s, int iconRes) {
        TextView t = text(c, s, SKIN == 2 ? 16 : 15, PRIMARY_INK, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 14), SKIN == 3 ? dp(c, 18) : dp(c, 16), dp(c, 14), SKIN == 3 ? dp(c, 18) : dp(c, 16));
        t.setBackground(solid(c, PRIMARY_BG, SKIN == 1 ? 16 : (SKIN == 2 ? 20 : (SKIN == 3 ? 8 : 14))));
        if (iconRes != 0) {
            t.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, iconRes, 0);
            t.setCompoundDrawablePadding(dp(c, 8));
            t.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(PRIMARY_INK));
        }
        press(t);
        return t;
    }

    /** A plain secondary button: flat card, white label, optional trailing icon. */
    public static TextView secondaryBtn(Context c, String s, int iconRes) {
        TextView t = text(c, s, 14, SKIN == 3 ? TEXT2 : TEXT, SKIN != 3);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 12), dp(c, 15), dp(c, 12), dp(c, 15));
        if (SKIN == 1) t.setBackground(round(c, Color.parseColor("#14161A"), Color.parseColor("#1E2023"), 16));
        else if (SKIN == 2) t.setBackground(round(c, Color.parseColor("#22252A"), Color.parseColor("#3A2E12"), 12));
        else if (SKIN == 3) t.setBackground(null);
        else t.setBackground(solid(c, CARD, 14));
        if (iconRes != 0) {
            t.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, iconRes, 0);
            t.setCompoundDrawablePadding(dp(c, 7));
            t.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(TEXT));
        }
        press(t);
        return t;
    }

    /** Small square icon button used beside fields and rows. */
    public static android.widget.ImageView iconBtn(Context c, int iconRes, int tint) {
        android.widget.ImageView v = new android.widget.ImageView(c);
        v.setImageResource(iconRes);
        v.setColorFilter(tint);
        v.setPadding(dp(c, 10), dp(c, 10), dp(c, 10), dp(c, 10));
        v.setBackground(solid(c, CARD, 12));
        return v;
    }

    /** A tool tile: icon above its label, flat card. */
    public static LinearLayout tile(Context c, int iconRes, String label) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER);
        l.setPadding(dp(c, 4), dp(c, 14), dp(c, 4), dp(c, 12));
        l.setBackground(solid(c, CARD, 14));
        android.widget.ImageView iv = new android.widget.ImageView(c);
        iv.setImageResource(iconRes);
        iv.setColorFilter(ACC_A);
        l.addView(iv, new LinearLayout.LayoutParams(dp(c, 22), dp(c, 22)));
        TextView t = text(c, label, 11, TEXT2, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(c, 8), 0, 0);
        l.addView(t);
        press(l);
        return l;
    }

    /** A row of segmented choices; the active one takes the accent. */
    public static LinearLayout segment(Context c, String[] labels, int active, View.OnClickListener onPick) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setBackground(solid(c, 0xFF0B0E12, 14));
        box.setPadding(dp(c, 4), dp(c, 4), dp(c, 4), dp(c, 4));
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            TextView t = text(c, labels[i], 13, i == active ? ACC_A : TEXT2, i == active);
            t.setGravity(Gravity.CENTER);
            t.setPadding(dp(c, 8), dp(c, 4), dp(c, 8), dp(c, 4));
            if (i == active) t.setBackground(solid(c, CARD2, 11));
            if (onPick != null) {
                t.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) { onPick.onClick(v); }
                });
                t.setTag(Integer.valueOf(idx));
            }
            box.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        return box;
    }

    /** A rounded container that holds one segmented row, the way the sheet groups them. */
    public static LinearLayout solidBox(Context c, int radius) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setBackground(solid(c, CARD2, radius));
        int p = dp(c, 5);
        l.setPadding(p, p, p, p);
        return l;
    }

    /** A flat switch: amber track with a dark knob when on. */
    public static FrameLayout toggle(Context c) {
        FrameLayout f = new FrameLayout(c);
        View track = new View(c);
        track.setBackground(round(c, TOGGLE_OFF, 0, 13));
        f.addView(track, new FrameLayout.LayoutParams(dp(c, 46), dp(c, 26)));
        View knob = new View(c);
        knob.setBackground(solid(c, TOGGLE_OFF_KNOB, 11));
        FrameLayout.LayoutParams klp = new FrameLayout.LayoutParams(dp(c, 20), dp(c, 20));
        klp.gravity = Gravity.START;
        klp.setMargins(dp(c, 3), dp(c, 3), dp(c, 3), dp(c, 3));
        f.addView(knob, klp);
        f.setTag(knob);
        f.setLayoutParams(new LinearLayout.LayoutParams(dp(c, 46), dp(c, 26)));
        return f;
    }

    public static void setToggle(FrameLayout f, boolean on) {
        if (f == null || !(f.getTag() instanceof View)) return;
        Context c = f.getContext();
        View knob = (View) f.getTag();
        f.getChildAt(0).setBackground(round(c, on ? ACC_A : TOGGLE_OFF, 0, 13));
        FrameLayout.LayoutParams klp = (FrameLayout.LayoutParams) knob.getLayoutParams();
        klp.gravity = on ? Gravity.END : Gravity.START;
        klp.setMargins(dp(c, 3), dp(c, 3), dp(c, 3), dp(c, 3));
        knob.setLayoutParams(klp);
        knob.setBackground(solid(c, on ? TOGGLE_ON_KNOB : TOGGLE_OFF_KNOB, 11));
    }

    public static TextView title(Context c, String s, float sp) {
        TextView t = text(c, s, sp, TEXT, true);
        t.setGravity(Gravity.RIGHT);
        if (SKIN == 2) {
            // the direction with character: every page title is amber and heavier
            t.setTextColor(ACC_A);
            t.setPadding(0, 0, 0, dp(c, 6));
        }
        return t;
    }

    /** A flat amber rule that sits under a title. */
    private static GradientDrawable ruleUnder(Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(0x00000000);
        d.setStroke(Math.max(2, (int) dp(c, 2)), ACC_A);
        return d;
    }

    public static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    public static View spacer(Context c, int h) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, h)));
        return v;
    }
}
