package com.migo.screenlink;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.media.AudioManager;
import android.os.Bundle;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * The half of PC-to-phone control that only Android can do: dispatch gestures, press the
 * global keys and type into the focused field. Commands arrive as "G ..." lines on the same
 * socket the phone already keeps open to the PC (8733).
 *
 * The user has to switch this on by hand once - Android gives no way around that.
 */
public class LinkAccessibilityService extends AccessibilityService {
    private static final String TAG = "ScreenLink";
    private static volatile LinkAccessibilityService instance;

    // the pointer the PC drives: an accessibility overlay, so it needs no extra permission
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static WindowManager wm;


    public static boolean isOn() { return instance != null; }

    /** Set when the PC sends commands while the service is off, so the app can say so. */
    public static volatile boolean offWarned = false;

    @Override
    public void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        offWarned = false;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        ensureCursor();
        Log.i(TAG, "accessibility connected");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) { }

    @Override
    public void onInterrupt() { }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        instance = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        instance = null;
        MAIN.removeCallbacks(HIDE);
        hideCursorNow();
        super.onDestroy();
    }

    // ---------------- pointer overlay ----------------

    /** A small ring: dark halo, white ring, so it reads on any background. */
    static final class Cursor extends View {
        private final Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);

        Cursor(Context c) {
            super(c);
            float d = getResources().getDisplayMetrics().density;
            halo.setStyle(Paint.Style.STROKE);
            halo.setStrokeWidth(4f * d);
            halo.setColor(0xCC000000);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(2f * d);
            ring.setColor(0xFFFFFFFF);
            dot.setStyle(Paint.Style.FILL);
            dot.setColor(0xFFFFFFFF);
        }

        @Override
        protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float r = Math.min(cx, cy) - 4f * getResources().getDisplayMetrics().density;
            c.drawCircle(cx, cy, r, halo);
            c.drawCircle(cx, cy, r, ring);
            c.drawCircle(cx, cy, 1.6f * getResources().getDisplayMetrics().density, dot);
        }
    }

    // The overlay window is added once and never moved; only the child inside it moves, and only
    // once per drawn frame, gliding toward the newest position instead of snapping to it.
    private static FrameLayout cursorRoot;
    private static Cursor cursor;
    private static int cursorPx = 0;
    private static volatile float wantX = 0f, wantY = 0f;   // newest received, in fractions
    private static float curX = 0f, curY = 0f;              // what is drawn, in fractions
    private static boolean shown = false;
    private static volatile boolean frameScheduled = false;

    private static final Choreographer.FrameCallback FRAME = new Choreographer.FrameCallback() {
        public void doFrame(long frameTimeNanos) {
            frameScheduled = false;
            if (instance == null || cursor == null) return;
            // On the spot, not behind it: a ring that glides is a ring that is never where the
            // mouse is while the mouse moves, and «الدايرة مش على الماوس» is exactly that.
            curX = wantX;
            curY = wantY;
            drawCursor();
        }
    };

    private static void scheduleFrame() {
        if (frameScheduled) return;
        frameScheduled = true;
        Choreographer.getInstance().postFrameCallback(FRAME);
    }

    private static final Runnable HIDE = new Runnable() {
        public void run() { hideCursorNow(); }
    };

    private static void ensureCursor() {
        LinkAccessibilityService s = instance;
        if (s == null || wm == null || cursorRoot != null) return;
        float d = s.getResources().getDisplayMetrics().density;
        cursorPx = (int) (26 * d);
        cursorRoot = new FrameLayout(s);
        cursor = new Cursor(s);
        cursor.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        cursorRoot.addView(cursor, new FrameLayout.LayoutParams(cursorPx, cursorPx));
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        try {
            wm.addView(cursorRoot, lp);
            cursor.setVisibility(View.GONE);
        } catch (Exception e) {
            cursorRoot = null;
            cursor = null;
            Log.w(TAG, "cursor add failed: " + e);
        }
    }

    /** One draw per frame, at the glided position. */
    private static void drawCursor() {
        LinkAccessibilityService s = instance;
        if (s == null || cursor == null) return;
        android.util.DisplayMetrics dm = s.getResources().getDisplayMetrics();
        cursor.setX(leftFor(curX, dm.widthPixels, cursorPx));
        cursor.setY(leftFor(curY, dm.heightPixels, cursorPx));
        if (cursor.getVisibility() != View.VISIBLE) cursor.setVisibility(View.VISIBLE);
    }

    /** The ring's top-left for a fraction: its centre lands on the fraction, exactly. */
    static float leftFor(float f, int sizePx, int ringPx) {
        return f * sizePx - ringPx / 2f;
    }

    /** Test hook: the app's own ring view, drawn where the overlay draws it. */
    static View cursorViewForTest(Context c) { return new Cursor(c); }

    static int ringPxForTest(Context c) {
        return (int) (26 * c.getResources().getDisplayMetrics().density);
    }

    private static void hideCursorNow() {
        if (cursor != null) cursor.setVisibility(View.GONE);
        shown = false;
    }

    /** Absolute fractions of the screen. Newest wins; drawing happens once per frame. */
    public static void moveCursor(final float fx, final float fy) {
        wantX = fx;
        wantY = fy;
        MAIN.removeCallbacks(HIDE);
        MAIN.postDelayed(HIDE, 3000);
        MAIN.post(new Runnable() {
            public void run() {
                if (!shown) {
                    shown = true;
                    curX = fx;
                    curY = fy;
                    drawCursor();
                }
                scheduleFrame();
            }
        });
    }

    /** Scroll by n clicks: positive down, negative up, as a swipe down the middle of the screen. */
    public static void scroll(int n) {
        if (n == 0) return;
        float dist = Math.min(0.40f, 0.08f * Math.abs(n));
        long ms = Math.min(500, 120 + 40L * Math.abs(n));
        if (n > 0) swipe(0.5f, 0.5f + dist / 2f, 0.5f, 0.5f - dist / 2f, ms);
        else swipe(0.5f, 0.5f - dist / 2f, 0.5f, 0.5f + dist / 2f, ms);
    }

    // ---------------- gestures ----------------

    public static void tap(float x, float y) {
        LinkAccessibilityService s = instance;
        if (s == null) return;
        Path p = new Path();
        p.moveTo(x, y);
        s.play(p, 0, 45);
    }

    public static void longPress(float x, float y, long ms) {
        LinkAccessibilityService s = instance;
        if (s == null) return;
        Path p = new Path();
        p.moveTo(x, y);
        s.play(p, 0, Math.max(300, Math.min(ms, 4000)));
    }

    public static void swipe(float x1, float y1, float x2, float y2, long ms) {
        LinkAccessibilityService s = instance;
        if (s == null) return;
        Path p = new Path();
        p.moveTo(x1, y1);
        p.lineTo(x2, y2);
        s.play(p, 0, Math.max(60, Math.min(ms, 4000)));
    }

    private void play(Path path, long start, long duration) {
        GestureDescription.Builder b = new GestureDescription.Builder();
        b.addStroke(new GestureDescription.StrokeDescription(path, start, duration));
        try {
            dispatchGesture(b.build(), null, null);
        } catch (Exception e) {
            Log.w(TAG, "gesture failed: " + e);
        }
    }

    // ---------------- keys ----------------

    public static void global(String name) {
        LinkAccessibilityService s = instance;
        if (s == null) return;
        int action;
        if ("back".equals(name)) action = GLOBAL_ACTION_BACK;
        else if ("home".equals(name)) action = GLOBAL_ACTION_HOME;
        else if ("recents".equals(name)) action = GLOBAL_ACTION_RECENTS;
        else if ("notifications".equals(name)) action = GLOBAL_ACTION_NOTIFICATIONS;
        else if ("quicksettings".equals(name)) action = GLOBAL_ACTION_QUICK_SETTINGS;
        else return;
        try {
            s.performGlobalAction(action);
        } catch (Exception e) {
            Log.w(TAG, "global action failed: " + e);
        }
    }

    public static void volume(String dir) {
        LinkAccessibilityService s = instance;
        if (s == null) return;
        AudioManager am = (AudioManager) s.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        if ("up".equals(dir)) am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0);
        else if ("down".equals(dir)) am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0);
        else if ("mute".equals(dir)) am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, 0);
    }

    // ---------------- typing ----------------

    public static void typeText(String text) {
        LinkAccessibilityService s = instance;
        if (s == null || text == null) return;
        try {
            AccessibilityNodeInfo root = s.getRootInActiveWindow();
            if (root == null) return;
            AccessibilityNodeInfo focus = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            AccessibilityNodeInfo target = focus;
            if (target == null || !target.isEditable()) target = firstEditable(root);
            if (target == null) {
                Log.w(TAG, "type: no editable field");
                return;
            }
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
            target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        } catch (Exception e) {
            Log.w(TAG, "type failed: " + e);
        }
    }

    private static AccessibilityNodeInfo firstEditable(AccessibilityNodeInfo node) {
        if (node == null) return null;
        if (node.isEditable()) return node;
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo c = node.getChild(i);
            AccessibilityNodeInfo r = firstEditable(c);
            if (r != null) return r;
        }
        return null;
    }

    /** One entry point for a "G ..." line from the PC. */
    public static void handleLine(String line) {
        if (line == null) return;
        String s = line.trim();
        if (s.length() < 2 || s.charAt(0) != 'G' || s.charAt(1) != ' ') return;
        s = s.substring(2).trim();
        if (s.length() == 0) return;
        char cmd = s.charAt(0);
        String rest = s.length() > 1 ? s.substring(1).trim() : "";
        LinkAccessibilityService inst = instance;
        if (inst == null) {
            offWarned = true;
            Log.w(TAG, "G line ignored, accessibility service is off: " + s);
            return;
        }
        android.util.DisplayMetrics dm = inst.getResources().getDisplayMetrics();
        try {
            if (cmd == 't') {
                String[] p = rest.split(" ");
                if (p.length >= 2) tap(Float.parseFloat(p[0]) * dm.widthPixels, Float.parseFloat(p[1]) * dm.heightPixels);
            } else if (cmd == 'l') {
                String[] p = rest.split(" ");
                if (p.length >= 2) longPress(Float.parseFloat(p[0]) * dm.widthPixels, Float.parseFloat(p[1]) * dm.heightPixels,
                        p.length >= 3 ? Long.parseLong(p[2]) : 600);
            } else if (cmd == 'd') {
                String[] p = rest.split(" ");
                if (p.length >= 4) swipe(Float.parseFloat(p[0]) * dm.widthPixels, Float.parseFloat(p[1]) * dm.heightPixels,
                        Float.parseFloat(p[2]) * dm.widthPixels, Float.parseFloat(p[3]) * dm.heightPixels,
                        p.length >= 5 ? Long.parseLong(p[4]) : 220);
            } else if (cmd == 'g') {
                global(rest);
            } else if (cmd == 'y') {
                typeText(rest);
            } else if (cmd == 'v') {
                volume(rest);
            } else if (cmd == 'm') {
                String[] p = rest.split(" ");
                if (p.length >= 2) moveCursor(Float.parseFloat(p[0]), Float.parseFloat(p[1]));
            } else if (cmd == 'w') {
                // The two directions do not share a sign. Our own "w n" to the PC is positive up;
                // the PC's "G w n" arrives with the opposite sign, so it is flipped here.
                // scroll(+n) moves content down. If the wheel ever runs backwards, this one
                // minus is the whole fix.
                scroll(-Integer.parseInt(rest.trim()));
            }
        } catch (Exception e) {
            Log.w(TAG, "bad G line: " + s + " (" + e + ")");
        }
    }
}
