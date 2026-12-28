package com.migo.screenlink;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class ControlPage {
    private EditText kbInput;
    private TextView kbNote;
    private View kbRowView;
    /** Where the sheet rests, in dp from the page root: the mirror box ends here. */
    public static final int SHEET_REST_TOP_DP = 250;

    private final MainActivity act;
    private final FrameLayout pageRoot;
    private final FrameLayout hero;
    private final LinearLayout sheet;
    private final ScrollView scroll;
    private final LinearLayout root;
    private final TextView status;
    private final TextView diag;
    private volatile String diagText = "";
    private volatile boolean clickBad = false;
    private volatile Boolean diagSwap = null;      // the PC's swapButton, when it sends one
    private volatile String statusFacts = "";      // the PC's own numbers from /status
    private volatile long lastClickAt = 0;
    private volatile String lastClickReply = "";
    private final TextView statusChip;
    private int lastButton = 0;

    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    private Boolean lastSock = null;
    private Boolean lastShare = null;
    private int probeTick = 0;
    private String lastLine = null;

    private float sheetRest, dragStartY, sheetStartY;

    /** Control only works while the phone is actually sharing its screen to the PC. That is his
     *  rule, not a limitation: with nothing shared, a gesture on the mirror must do nothing. */
    /** The gate, and it is two facts only: the PC answers, and its newest frame is younger than
     *  five seconds. `share` is not part of it: the PC measures the wrong direction there. */
    /** The gate is the share: control works only while the phone's screen share to the PC is
     *  running. Plus the PC reachable, its own control flag true, and a tab actually showing the
     *  picture. Silence is not consent: a missing control flag or a missing share state closes it. */
    private boolean canControl() {
        return canCommand() && MainActivity.tabShowsPicture;
    }

    /** The commands that need no picture: keyboard, clipboard, volume, power. They only need the
     *  PC to answer and its own control flag to be on. The pad and the clicks stay on canControl(),
     *  because you cannot press something you are not looking at. */
    private boolean canCommand() {
        if (!MainActivity.pcReachable) return false;
        Boolean pc = MainActivity.pcControl;
        return pc != null && pc.booleanValue();
        // the share used to gate this line; the PC's own control flag decides now
        // Boolean share = MainActivity.pcShare; return share != null && share.booleanValue();
    }

    /** The PC's own share flag, shown as information only. Empty when the PC has not said. */
    private String shareNote() {
        Boolean sh = MainActivity.pcShare;
        if (sh == null) return "";
        return sh.booleanValue() ? " · شير: مفتوح" : " · شير: مقفول";
    }

    /** Why control is closed, in the words of the actual reason. */
    private String controlClosedWhy() {
        if (!MainActivity.pcReachable) return "التحكم مقفول — مفيش اتصال بالكمبيوتر";
        Boolean pc = MainActivity.pcControl;
        if (pc == null) return "التحكم مقفول — الكمبيوتر ما قالش إن التحكم شغال";
        if (!pc.booleanValue()) return "التحكم مقفول على الكمبيوتر";
        if (!MainActivity.tabShowsPicture) return "افتح شاشة الكمبيوتر الأول عشان تدوس";
        return "التحكم مقفول";
    }

    /** The same reasons without the picture clause: these commands never needed one. */
    private String commandClosedWhy() {
        if (!MainActivity.pcReachable) return "مفيش اتصال بالكمبيوتر";
        Boolean pc = MainActivity.pcControl;
        if (pc == null) return "الكمبيوتر ما قالش إن التحكم شغال";
        return "التحكم مقفول على الكمبيوتر";
    }

    private void sayControlNeedsShare() {
        setStatus(controlClosedWhy(), true);
    }

    private void sayCommandClosed() {
        setStatus(commandClosedWhy(), true);
    }

    /** Dragging on a closed gate used to be silent, and silence is what cost two hours.
     *  The reason is written once, and again only when the reason itself changes. */
    private String lastRefusal = null;

    private void refusePad() {
        String why = controlClosedWhy();
        if (why.equals(lastRefusal)) return;
        lastRefusal = why;
        setStatus(why, true);
    }

    public void refusePadForTest() { refusePad(); }

    /** A command sent from elsewhere (power) reports on this line, not only in a toast. */
    public void reportCommand(String msg, boolean bad) { setStatus(msg, bad); }

    public boolean canCommandForTest() { return canCommand(); }

    public boolean canControlForTest() { return canControl(); }

    private final Runnable sockTick = new Runnable() {
        public void run() {
            tick();
            ui.postDelayed(this, 1000);
        }
    };

    /** One look at the control path: is the direct socket up, and if not, does HTTP still work. */
    /** The socket or the stream said the code is not accepted. */
    private boolean refusedCode() {
        String st = ControlSocket.state == null ? "" : ControlSocket.state;
        return ScreenStreamService.authError != null || st.contains("الكود");
    }

    private void tick() {
            boolean c = ControlSocket.isConnected();
            if (LinkAccessibilityService.offWarned && !LinkAccessibilityService.isOn()) {
                setStatus("الكمبيوتر بيبعت أوامر — خدمة التحكم مقفولة. شغّلها من الكارت اللي فوق.", true);
                return;
            }
            boolean controlOn = canCommand();
            lastSock = Boolean.valueOf(c);
            lastShare = Boolean.valueOf(controlOn);
            // the line follows the reason, not only the on/off: a closed gate can change why
            String want;
            boolean bad = false;
            if (base().length() < 8) { want = "مفيش لينك محفوظ — افتح الشاشة ووصل بالكمبيوتر الأول"; bad = true; }
            else if (!controlOn) want = commandClosedWhy();
            else want = "التحكم شغال" + shareNote()
                        + (MainActivity.tabShowsPicture ? "" : " · الباد والكليك محتاجين صورة");
            if (lastLine == null || !lastLine.equals(want)) {
                lastLine = want;
                setStatus(want, bad);
            }
            if (controlOn) lastRefusal = null;   // open again: the next refusal is news again
            applyDiag();
            updatePadLook();
            // a refused code is proof the PC's code moved: ask for the new one now, not in 15s
            if (!c) act.maybeRefreshCode(refusedCode());
            
            if (++probeTick >= 4) { probeTick = 0; probeConnection(); }
            // the history is read only while this tab is the one on screen: never in the background
            if (++clipTick >= 3) {
                clipTick = 0;
                if (act.currentTab() == MainActivity.TAB_CONTROL) clipHistory();
            }
    }

    /** ▲▼ on the pad's strip: one real wheel tick each, counted in the pill. */
    private void wheelTick(int dir) {
        if (!canControl()) { sayControlNeedsShare(); return; }
        wheelTicks += dir;
        if (wheelPill != null) wheelPill.setText(String.valueOf(wheelTicks));
        mouse("wheel", mx, my, null, dir * 120);
    }

    /** The pad shows its dot floor and its two hints only while there is no picture behind it. */
    private void updatePadLook() {
        if (pad == null) return;
        ScreenPage sp = act.screenPageForTest();
        boolean live = sp != null && sp.isLive();
        pad.setGrid(!live);
        if (padFloor != null) padFloor.setVisibility(live ? View.GONE : View.VISIBLE);
        if (padHint != null) padHint.setVisibility(live ? View.GONE : View.VISIBLE);
        if (padHint2 != null) padHint2.setVisibility(live ? View.GONE : View.VISIBLE);
    }

    /** Test hook: run one control tick, exactly as the timer would. */
    public void tickForTest() { tick(); }

    /** Test hook: the line under the tools, and whether it is drawn as a fault. */
    public String statusForTest() { return status == null ? "" : status.getText().toString(); }

    public boolean statusIsFaultForTest() { return status != null && status.getCurrentTextColor() == Ui.DANGER; }

    public void stopTicker() { ui.removeCallbacks(sockTick); }

    public String kbNoteForTest() { return kbNote == null ? "" : kbNote.getText().toString(); }

    public boolean kbNoteIsFaultForTest() {
        return kbNote != null && kbNote.getCurrentTextColor() == Ui.DANGER;
    }

    public void kbNoteSetForTest(String s, boolean bad) { setKbNote(s, bad); }

    public void clipSetForTest() { clipSet(); }

    public static String clipTextForTest(String body) {
        try { return clipTextOf(body); } catch (Exception e) { return "!" + e.getMessage(); }
    }

    /** Put the keyboard row in the middle of the sheet, so a render shows where the answer lands. */
    public void scrollToKeyboardForTest() {
        if (scroll == null || kbRowView == null) return;
        scroll.scrollTo(0, Math.max(0, kbRowView.getTop() - Ui.dp(act, 6)));
        System.out.println("KBSCROLL y=" + scroll.getScrollY() + " top=" + kbRowView.getTop()
                + " viewport=" + scroll.getHeight());
    }

    public LinearLayout shotCardForTest(Bitmap bmp, byte[] png) { return shotCard(bmp, png, null); }

    public static String shotNameForTest(java.util.Date d) { return shotName(d); }

    /** The clipboard card near the top of the sheet, so the sound row under it is fully in shot. */
    public void scrollToSoundForTest() {
        if (scroll == null || clipCardView == null) return;
        int y = 0;
        android.view.View v = clipCardView;
        while (v != null && v != root) { y += v.getTop(); v = (android.view.View) v.getParent(); }
        scroll.scrollTo(0, Math.max(0, y - Ui.dp(act, 56)));
        System.out.println("SOUNDSCROLL y=" + scroll.getScrollY() + " card=" + y
                + " viewport=" + scroll.getHeight()
                + (soundRowView == null ? "" : (" soundTop=" + soundRowView.getTop())));
    }

    public void scrollToEndForTest() {
        // a huge target is clamped to the real maximum, so it is right even if a height is stale
        scroll.scrollTo(0, 1000000);
        System.out.println("SCROLL y=" + scroll.getScrollY() + " content=" + root.getHeight()
                + " viewport=" + scroll.getHeight() + " sheetY=" + sheet.getTranslationY());
    }

    private final Object moveLock = new Object();
    private volatile float mx = -1, my = -1;
    private volatile boolean moveDirty = false;
    private volatile boolean senderOn = false;

    /** Newest position wins: stale samples are dropped instead of queued. */
    /** Always HTTP. The socket used to be the fast path, but a socket that is up and not being
     *  read by the PC swallowed every gesture with no error, which is worse than a slow one. */
    private void mouseMove(float x, float y) {
        mx = x;
        my = y;
        moveDirty = true;
        if (!senderOn) startMouseSender();
        synchronized (moveLock) { moveLock.notifyAll(); }
    }

    private void startMouseSender() {
        senderOn = true;
        Thread t = new Thread(new Runnable() {
            public void run() {
                String cached = base();
                long refreshed = System.currentTimeMillis();
                long lastSent = 0;
                while (true) {
                    if (!moveDirty) {
                        synchronized (moveLock) {
                            try { moveLock.wait(16); } catch (InterruptedException e) { }
                        }
                        continue;
                    }
                    // 60 a second at most, and never a second request while one is in flight:
                    // this thread sends one at a time, so the wait below is the whole throttle
                    long since = System.currentTimeMillis() - lastSent;
                    if (since < 16) {
                        try { Thread.sleep(16 - since); } catch (InterruptedException e) { }
                    }
                    float x = mx, y = my;
                    moveDirty = false;
                    long now = System.currentTimeMillis();
                    lastSent = now;
                    if (now - refreshed > 2000) {
                        cached = base();
                        refreshed = now;
                    }
                    if (cached.length() == 0) continue;
                    try {
                        JSONObject o = new JSONObject();
                        o.put("type", "move");
                        o.put("x", (double) x);
                        o.put("y", (double) y);
                        Pipe.post(cached, "/mouse", o);   // one kept connection, not a connect per move
                    } catch (Exception e) {
                        try { Thread.sleep(15); } catch (InterruptedException ie) { }
                    }
                }
            }
        });
        t.setDaemon(true);
        t.setPriority(Thread.MAX_PRIORITY);
        t.start();
    }

    /** Everything that lives on the mirror slot: the card, the pad, its dots, its words and the
     *  wheel rail. The slot is emptied and refilled whenever the mirror docks, so this lives in
     *  one place instead of inline in the constructor. */
    private void buildHeroInto(Activity a) {
        // the pad is a card in the design: a rounded, bordered box with the dot floor inside it.
        // It has to go in before the pad itself, or the card paints over the dots.
        View padCard = new View(a);
        padCard.setBackground(Ui.round(a, 0xFF0F1011, 0xFF2B2D31, 20));
        FrameLayout.LayoutParams pcLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, SHEET_REST_TOP_DP) - Ui.dp(a, 24));
        pcLp.gravity = Gravity.TOP;
        pcLp.setMargins(Ui.dp(a, 12), Ui.dp(a, 12), Ui.dp(a, 12), 0);
        hero.addView(padCard, pcLp);

        pad.setOverlay(true);
        pad.setGain(0.3f + (act.prefs().getInt("sens", 60) / 100f) * 2.2f);
        FrameLayout.LayoutParams padLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, SHEET_REST_TOP_DP));
        padLp.gravity = Gravity.TOP;
        hero.addView(pad, padLp);

        // the pad's floor: a grid of dots, so the empty area reads as a trackpad. Real views, not
        // a painted canvas, because a View's own onDraw does not survive every renderer.
        padFloor = buildFloor(a);
        FrameLayout.LayoutParams floorLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, SHEET_REST_TOP_DP));
        floorLp.gravity = Gravity.TOP;
        hero.addView(padFloor, floorLp);
        addPadHints(a);

        // the scroll strip on the left of the pad: ▲▼ send a real wheel tick, the pill counts them
        LinearLayout strip = new LinearLayout(a);
        strip.setOrientation(LinearLayout.VERTICAL);
        strip.setGravity(Gravity.CENTER);
        strip.setBackground(Ui.round(a, 0xCC17181A, 0xFF2B2D31, 17));
        strip.setPadding(Ui.dp(a, 3), Ui.dp(a, 8), Ui.dp(a, 3), Ui.dp(a, 8));
        ImageView up = new ImageView(a);
        up.setImageResource(R.drawable.ic_chevron_up);
        up.setColorFilter(Ui.TEXT2);
        up.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { wheelTick(-1); }
        });
        strip.addView(up, new LinearLayout.LayoutParams(Ui.dp(a, 16), Ui.dp(a, 16)));
        wheelPill = Ui.text(a, "0", 10, Ui.TEXT2, true);
        wheelPill.setGravity(Gravity.CENTER);
        wheelPill.setPadding(0, Ui.dp(a, 4), 0, Ui.dp(a, 4));
        strip.addView(wheelPill, new LinearLayout.LayoutParams(Ui.dp(a, 28), ViewGroup.LayoutParams.WRAP_CONTENT));
        // a hairline under the arrow and the count sitting at the foot of the rail
        View hair = new View(a);
        hair.setBackgroundColor(0xFF2B2D31);
        LinearLayout.LayoutParams hairLp = new LinearLayout.LayoutParams(Ui.dp(a, 14), Ui.dp(a, 1));
        hairLp.setMargins(0, Ui.dp(a, 7), 0, 0);
        strip.addView(hair, hairLp);
        View spacer = new View(a);
        strip.addView(spacer, new LinearLayout.LayoutParams(1, 0, 1f));
        ImageView down = new ImageView(a);
        down.setImageResource(R.drawable.ic_chevron_down);
        down.setColorFilter(Ui.TEXT2);
        down.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { wheelTick(1); }
        });
        strip.addView(down, new LinearLayout.LayoutParams(Ui.dp(a, 16), Ui.dp(a, 16)));
        // a tall rail inside the card, at the physical left edge the design draws it on
        FrameLayout.LayoutParams stripLp = new FrameLayout.LayoutParams(
                Ui.dp(a, 34), Ui.dp(a, SHEET_REST_TOP_DP - 40));
        stripLp.gravity = Gravity.TOP | Gravity.LEFT;
        stripLp.setMargins(Ui.dp(a, 22), Ui.dp(a, 20), 0, 0);
        hero.addView(strip, stripLp);
    }

    /** The Control tab: the mirror is the hero, every tool lives on the sheet below it. */
    public ControlPage(MainActivity a) {
        act = a;

        pageRoot = new FrameLayout(a);
        pageRoot.setBackgroundColor(0xFF000000);

        hero = new FrameLayout(a);
        hero.setBackgroundColor(0xFF000000);
        pageRoot.addView(hero, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // the same pad that used to be its own card now sits on the mirror itself
        pad = new MousePad(a, new MousePad.Listener() {
            public void onMove(float x, float y) {
                if (!canControl()) { refusePad(); return; }
                mouseMove(x, y);
            }
            public void onClick() {
                if (!canControl()) { sayControlNeedsShare(); return; }
                clickAt(lastButton == 0 ? "left" : "right");
            }
            public void onWheel(int delta) {
                if (!canControl()) { sayControlNeedsShare(); return; }
                wheelTicks += delta / 120;
                if (wheelPill != null) wheelPill.setText(String.valueOf(wheelTicks));
                mouse("wheel", mx, my, null, delta);
            }
        });
        buildHeroInto(a);

        sheet = new LinearLayout(a);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(Ui.sheetBg(a));
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        slp.topMargin = Ui.dp(a, 84);
        pageRoot.addView(sheet, slp);
        sheetRest = Ui.dp(a, SHEET_REST_TOP_DP) - Ui.dp(a, 84);
        sheet.setTranslationY(sheetRest);

        // drag handle
        FrameLayout handle = new FrameLayout(a);
        handle.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 26)));
        View grip = new View(a);
        grip.setBackground(Ui.solid(a, Ui.TEXT3, 2));
        FrameLayout.LayoutParams glp = new FrameLayout.LayoutParams(Ui.dp(a, 38), Ui.dp(a, 4));
        glp.gravity = Gravity.CENTER;
        handle.addView(grip, glp);
        handle.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        dragStartY = e.getRawY();
                        sheetStartY = sheet.getTranslationY();
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        float t = sheetStartY + (e.getRawY() - dragStartY);
                        if (t < 0) t = 0;
                        if (t > sheetRest) t = sheetRest;
                        sheet.setTranslationY(t);
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL: {
                        float to = sheet.getTranslationY() < sheetRest / 2f ? 0f : sheetRest;
                        sheet.animate().translationY(to).setDuration(220)
                                .setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f)).start();
                        return true;
                    }
                }
                return false;
            }
        });
        sheet.addView(handle);

        scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setClipToPadding(false);
        root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        // the sheet rests translated down by sheetRest, so its bottom sits sheetRest below the
        // page: without that much extra padding the last rows could never be scrolled into view
        root.setPadding(Ui.dp(a, 16), 0, Ui.dp(a, 16), Ui.dp(a, 18) + (int) sheetRest);
        scroll.addView(root, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sheet.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // ---------- header ----------
        LinearLayout headRow = new LinearLayout(a);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView ttl = Ui.title(a, "التحكم", 19);
        headRow.addView(ttl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        // which machine these tools are driving: nothing at all when none is saved
        String pcHost = MainActivity.hostFromUrl(act.savedUrl());
        if (pcHost.length() > 0) {
            TextView hostTag = Ui.text(a, "\u202A" + pcHost + "\u202C", 10, Ui.TEXT3, false);
            hostTag.setPadding(0, 0, Ui.dp(a, 8), 0);
            headRow.addView(hostTag);
        }
        statusChip = Ui.text(a, "غير متصل", 11, Ui.TEXT3, false);
        statusChip.setGravity(Gravity.CENTER);
        statusChip.setCompoundDrawablesWithIntrinsicBounds(null, null, Ui.dot(a, Ui.TEXT3), null);
        statusChip.setCompoundDrawablePadding(Ui.dp(a, 5));
        act.registerStatusChip(statusChip);
        headRow.addView(statusChip);
        root.addView(headRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---------- clicks ----------
        LinearLayout clickRow = new LinearLayout(a);
        clickRow.setOrientation(LinearLayout.HORIZONTAL);
        // this row is a mouse, not a sentence: left must be on the left even in an RTL layout
        clickRow.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        final TextView left = Ui.secondaryBtn(a, "كليك شمال", R.drawable.ic_mouse);
        left.setBackground(Ui.round(a, 0xFF111213, 0xFF242528, 16));
        left.setPadding(Ui.dp(a, 12), Ui.dp(a, 15), Ui.dp(a, 12), Ui.dp(a, 15));
        // in an LTR row the relative icon would jump to the right edge, so pin it to the left
        left.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_mouse, 0, 0, 0);
        left.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (!canControl()) { sayControlNeedsShare(); return; }
                lastButton = 0;
                clickAt("left");
            }
        });
        final TextView right = Ui.secondaryBtn(a, "كليك يمين", R.drawable.ic_mouse);
        right.setBackground(Ui.round(a, 0xFF111213, 0xFF242528, 16));
        right.setPadding(Ui.dp(a, 12), Ui.dp(a, 15), Ui.dp(a, 12), Ui.dp(a, 15));
        right.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_mouse, 0, 0, 0);
        right.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (!canControl()) { sayControlNeedsShare(); return; }
                lastButton = 1;
                // with the position, and over HTTP on purpose: the socket has no right button
                clickAt("right");
            }
        });
        LinearLayout.LayoutParams h1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        h1.setMargins(0, Ui.dp(a, 14), Ui.dp(a, 4), 0);
        LinearLayout.LayoutParams h2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        h2.setMargins(Ui.dp(a, 4), Ui.dp(a, 14), 0, 0);
        clickRow.addView(left, h1);
        clickRow.addView(right, h2);
        root.addView(clickRow);

        // ---------- sensitivity ----------
        LinearLayout sensRow = new LinearLayout(a);
        sensRow.setOrientation(LinearLayout.HORIZONTAL);
        sensRow.setGravity(Gravity.CENTER_VERTICAL);
        sensRow.setPadding(0, Ui.dp(a, 14), 0, 0);
        final TextView sensPct = Ui.text(a, act.prefs().getInt("sens", 60) + "%", 11, Ui.TEXT2, true);
        sensPct.setGravity(Gravity.CENTER);
        sensRow.addView(sensPct, new LinearLayout.LayoutParams(Ui.dp(a, 44), ViewGroup.LayoutParams.WRAP_CONTENT));
        final android.widget.SeekBar sensBar = new android.widget.SeekBar(a);
        sensBar.setMax(100);
        sensBar.setProgress(act.prefs().getInt("sens", 60));
        sensBar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(android.widget.SeekBar sb, int v, boolean fromUser) {
                sensPct.setText(v + "%");
                act.prefs().edit().putInt("sens", v).apply();
                if (pad != null) pad.setGain(0.3f + (v / 100f) * 2.2f);
            }
            public void onStartTrackingTouch(android.widget.SeekBar sb) { }
            public void onStopTrackingTouch(android.widget.SeekBar sb) { }
        });
        sensRow.addView(sensBar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView sensLabel = Ui.text(a, "حساسية الماوس", 13, Ui.TEXT, true);
        sensLabel.setGravity(Gravity.RIGHT);
        sensLabel.setPadding(Ui.dp(a, 10), 0, 0, 0);
        sensRow.addView(sensLabel);
        root.addView(sensRow);

        // ---------- keyboard: one card, the way the design draws it ----------
        LinearLayout kbCard = new LinearLayout(a);
        kbCard.setOrientation(LinearLayout.VERTICAL);
        kbCard.setPadding(Ui.dp(a, 14), Ui.dp(a, 14), Ui.dp(a, 14), Ui.dp(a, 14));
        kbCard.setBackground(Ui.round(a, 0xFF111213, 0xFF242528, 18));
        LinearLayout kbHead = new LinearLayout(a);
        kbHead.setOrientation(LinearLayout.HORIZONTAL);
        kbHead.setGravity(Gravity.CENTER_VERTICAL);
        kbHead.setPadding(0, Ui.dp(a, 18), 0, Ui.dp(a, 8));
        final FrameLayout kbToggle = Ui.toggle(a);
        Ui.setToggle(kbToggle, LinkAccessibilityService.isOn());
        kbToggle.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openAccessibility(); }
        });
        kbHead.addView(kbToggle);
        LinearLayout kbTexts = new LinearLayout(a);
        kbTexts.setOrientation(LinearLayout.VERTICAL);
        kbTexts.setPadding(Ui.dp(a, 12), 0, 0, 0);
        TextView kbTitle = Ui.text(a, "الماوس والكيبورد", 14, Ui.TEXT, true);
        kbTitle.setGravity(Gravity.RIGHT);
        kbTexts.addView(kbTitle);
        TextView kbHint = Ui.text(a, LinkAccessibilityService.isOn()
                ? "من الكمبيوتر على التليفون"
                : "من الكمبيوتر على التليفون — دوس عليه مرة في إعدادات أندرويد", 10, Ui.TEXT3, false);
        kbHint.setGravity(Gravity.RIGHT);
        kbHint.setPadding(0, Ui.dp(a, 3), 0, 0);
        kbTexts.addView(kbHint);
        kbHead.addView(kbTexts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView kbIcon = new ImageView(a);
        kbIcon.setImageResource(R.drawable.ic_keyboard);
        kbIcon.setColorFilter(Ui.TEXT3);
        kbHead.addView(kbIcon, new LinearLayout.LayoutParams(Ui.dp(a, 16), Ui.dp(a, 16)));
        kbCard.addView(kbHead);

        final EditText input = new EditText(a);
        kbInput = input;
        Lang.hint(input, "اكتب هنا...");
        input.setHintTextColor(Ui.TEXT3);
        input.setTextColor(Ui.TEXT);
        input.setTextSize(14);
        input.setSingleLine(true);
        input.setBackground(Ui.round(a, Ui.INPUT, Ui.STROKE, 12));
        input.setPadding(Ui.dp(a, 14), Ui.dp(a, 13), Ui.dp(a, 14), Ui.dp(a, 13));
        input.setTextDirection(View.TEXT_DIRECTION_LOCALE);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEND);
        LinearLayout kbRow = new LinearLayout(a);
        kbRowView = kbRow;
        kbRow.setOrientation(LinearLayout.HORIZONTAL);
        kbRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams kbRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        kbRowLp.setMargins(0, Ui.dp(a, 12), 0, 0);
        kbRow.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView send = Ui.text(a, "ابعت", 13, Ui.PRIMARY_INK, true);
        send.setGravity(Gravity.CENTER);
        send.setBackground(Ui.solid(a, Ui.PRIMARY_BG, 12));
        LinearLayout.LayoutParams sendLp = new LinearLayout.LayoutParams(Ui.dp(a, 76), ViewGroup.LayoutParams.MATCH_PARENT);
        sendLp.setMarginStart(Ui.dp(a, 8));
        kbRow.addView(send, sendLp);
        Ui.press(send);
        // sending must not depend on which keyboard he has: a button does it, the IME key also does
        final Runnable doType = new Runnable() {
            public void run() {
                String t = input.getText().toString();
                if (t.trim().length() == 0) { setKbNote("اكتب حاجة الأول", true); return; }
                type(t);
            }
        };
        send.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { doType.run(); }
        });
        input.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent e) {
                doType.run();
                return true;
            }
        });
        kbCard.addView(kbRow, kbRowLp);

        // the answer to «إبعت» belongs under the box, not at the bottom of a long sheet where it
        // scrolled off: that is what made a working send and a failed send look the same
        kbNote = Ui.text(a, "", 11, Ui.TEXT3, false);
        kbNote.setGravity(Gravity.RIGHT);
        kbNote.setPadding(0, Ui.dp(a, 6), 0, 0);
        kbCard.addView(kbNote);

        LinearLayout keys = new LinearLayout(a);
        keys.setOrientation(LinearLayout.HORIZONTAL);
        String[] keyNames = new String[]{"Enter", "Esc", "Tab", "Ctrl+Z"};
        String[] keyVals = new String[]{"enter", "esc", "tab", "ctrl+z"};
        for (int i = 0; i < keyNames.length; i++) {
            final String val = keyVals[i];
            TextView k = Ui.text(a, keyNames[i], 12, Ui.TEXT, false);
            k.setGravity(Gravity.CENTER);
            k.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
            k.setPadding(0, Ui.dp(a, 12), 0, Ui.dp(a, 12));
            k.setBackground(Ui.solid(a, Ui.CARD, 12));
            k.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { key(val); }
            });
            Ui.press(k);
            LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            klp.setMargins(i == 0 ? 0 : Ui.dp(a, 4), Ui.dp(a, 8), 0, 0);
            keys.addView(k, klp);
        }
        kbCard.addView(keys);
        LinearLayout.LayoutParams kbCardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        kbCardLp.setMargins(0, Ui.dp(a, 16), 0, 0);
        root.addView(kbCard, kbCardLp);

        // ---------- clipboard ----------
        LinearLayout clipCard = new LinearLayout(a);
        clipCardView = clipCard;
        clipCard.setOrientation(LinearLayout.VERTICAL);
        clipCard.setPadding(Ui.dp(a, 14), Ui.dp(a, 14), Ui.dp(a, 14), Ui.dp(a, 14));
        clipCard.setBackground(Ui.solid(a, Ui.CARD, 14));

        LinearLayout clipHead = new LinearLayout(a);
        clipHead.setOrientation(LinearLayout.HORIZONTAL);
        clipHead.setGravity(Gravity.CENTER_VERTICAL);
        TextView clipTitle = Ui.text(a, "الحافظة المشتركة", 14, Ui.TEXT, true);
        clipTitle.setGravity(Gravity.RIGHT);
        clipHead.addView(clipTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView clipNew = Ui.text(a, "جديد", 10, Ui.ACC_A, true);
        clipNew.setGravity(Gravity.CENTER);
        clipNew.setPadding(Ui.dp(a, 8), Ui.dp(a, 4), Ui.dp(a, 8), Ui.dp(a, 4));
        clipNew.setBackground(Ui.solid(a, 0x1AF0B44A, 9));
        clipHead.addView(clipNew);
        clipCard.addView(clipHead);

        TextView clipSub = Ui.text(a, "النسخ هنا، الصق هناك", 11, Ui.TEXT3, false);
        clipSub.setGravity(Gravity.RIGHT);
        clipSub.setPadding(0, Ui.dp(a, 4), 0, 0);
        clipCard.addView(clipSub);

        // the design's code box, with the real thing in it: the newest item on the PC clipboard
        LinearLayout lastBox = new LinearLayout(a);
        lastBox.setOrientation(LinearLayout.VERTICAL);
        lastBox.setPadding(Ui.dp(a, 12), Ui.dp(a, 10), Ui.dp(a, 12), Ui.dp(a, 10));
        lastBox.setBackground(Ui.round(a, Ui.INPUT, Ui.STROKE, 14));
        clipLast = Ui.text(a, "لسه مفيش حاجة اتنسخت", 11, Ui.TEXT2, false);
        clipLast.setMaxLines(1);
        clipLast.setEllipsize(android.text.TextUtils.TruncateAt.END);
        clipLast.setGravity(Gravity.RIGHT);
        lastBox.addView(clipLast);
        clipLastTime = Ui.text(a, "", 9, Ui.TEXT3, false);
        clipLastTime.setGravity(Gravity.RIGHT);
        clipLastTime.setPadding(0, Ui.dp(a, 4), 0, 0);
        lastBox.addView(clipLastTime);
        LinearLayout.LayoutParams lbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lbLp.setMargins(0, Ui.dp(a, 12), 0, 0);
        clipCard.addView(lastBox, lbLp);

        // the last eight things the PC copied: tap one and it lands on the phone
        clipList = new LinearLayout(a);
        clipList.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        listLp.setMargins(0, Ui.dp(a, 10), 0, 0);
        clipCard.addView(clipList, listLp);

        LinearLayout clipBtns = new LinearLayout(a);
        clipBtns.setOrientation(LinearLayout.HORIZONTAL);
        TextView clipGet = Ui.secondaryBtn(a, "الصق على التليفون", R.drawable.ic_paste);
        clipGet.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { clipGet(); }
        });
        clipBtns.addView(clipGet, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView clipBtn = Ui.primaryBtn(a, "الصق على الكمبيوتر", 0);
        clipBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { sendClipboard(); }
        });
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cbLp.setMarginStart(Ui.dp(a, 8));
        clipBtns.addView(clipBtn, cbLp);
        LinearLayout.LayoutParams cbsLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cbsLp.setMargins(0, Ui.dp(a, 12), 0, 0);
        clipCard.addView(clipBtns, cbsLp);
        // «مرآة الحافظة»: the PC reads its own clipboard and pushes what it copies
        LinearLayout mirrorRow = new LinearLayout(a);
        mirrorRow.setOrientation(LinearLayout.HORIZONTAL);
        mirrorRow.setGravity(Gravity.CENTER_VERTICAL);
        mirrorRow.setPadding(0, Ui.dp(a, 14), 0, 0);
        TextView mirrorLabel = Ui.text(a, "مرآة الحافظة", 13, Ui.TEXT, true);
        mirrorLabel.setGravity(Gravity.RIGHT);
        mirrorRow.addView(mirrorLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        clipMirror = Ui.toggle(a);
        Ui.setToggle(clipMirror, true);
        clipMirror.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { clipMirrorSet(!clipMirrorOn); }
        });
        mirrorRow.addView(clipMirror);
        clipCard.addView(mirrorRow);



        TextView clipHint = Ui.text(a, "أندرويد مبيسمحش للتطبيق يقرا الحافظة وهو في الخلفية، فدوس هنا بعد ما تنسخ — أو شارك النص واختار ScreenLink.",
                10, Ui.TEXT3, false);
        clipHint.setGravity(Gravity.RIGHT);
        clipHint.setPadding(0, Ui.dp(a, 10), 0, 0);
        clipCard.addView(clipHint);

        TextView clipClear = Ui.text(a, "امسح الحافظة على الكمبيوتر", 11, Ui.TEXT3, false);
        clipClear.setGravity(Gravity.RIGHT);
        clipClear.setPadding(0, Ui.dp(a, 10), 0, 0);
        clipClear.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { clipClearOnPc(); }
        });
        Ui.press(clipClear);
        clipCard.addView(clipClear);

        LinearLayout.LayoutParams clipLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clipLp.setMargins(0, Ui.dp(a, 10), 0, 0);
        root.addView(clipCard, clipLp);

        // ---------- tool tiles ----------
        String[] tiles = new String[]{"سكرين شوت", "نسخ من الكمبيوتر", "لصق على الكمبيوتر",
                "صوت أعلى", "صوت أوطى", "كتم"};
        int[] tileIcons = new int[]{R.drawable.ic_camera, R.drawable.ic_clip, R.drawable.ic_paste,
                R.drawable.ic_vol_up, R.drawable.ic_vol_down, R.drawable.ic_vol_off};
        LinearLayout grid = new LinearLayout(a);
        grid.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < tiles.length; i++) {
            if (i % 3 == 0) {
                LinearLayout row = new LinearLayout(a);
                row.setOrientation(LinearLayout.HORIZONTAL);
                grid.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            LinearLayout row = (LinearLayout) grid.getChildAt(grid.getChildCount() - 1);
            if (i == 3) soundRowView = row;
            final String label = tiles[i];
            LinearLayout tile = Ui.tile(a, tileIcons[i], label);
            tile.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { onQuick(label); }
            });
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tlp.setMargins(i % 3 == 0 ? 0 : Ui.dp(a, 5), Ui.dp(a, 5), 0, 0);
            row.addView(tile, tlp);
        }
        LinearLayout.LayoutParams glp2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        glp2.setMargins(0, Ui.dp(a, 12), 0, 0);
        root.addView(grid, glp2);

        // ---------- pc power ----------
        root.addView(Ui.sectionLabel(a, "الكمبيوتر"));
        TextView lockPc = Ui.primaryBtn(a, "قفل الكمبيوتر", R.drawable.ic_lock);
        lockPc.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { act.lockPc(); }
        });
        root.addView(lockPc, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout powerRow = new LinearLayout(a);
        powerRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView restart = Ui.secondaryBtn(a, "ريستارت الكمبيوتر", R.drawable.ic_restart);
        restart.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { act.restartPc(); }
        });
        // same shape as the restart button beside it: icon at the end, same padding and radius,
        // only the colour says it is the destructive one
        TextView shut = Ui.text(a, "إغلاق الكمبيوتر", 14, Ui.DANGER, true);
        shut.setGravity(Gravity.CENTER);
        shut.setPadding(Ui.dp(a, 12), Ui.dp(a, 15), Ui.dp(a, 12), Ui.dp(a, 15));
        shut.setBackground(Ui.solid(a, Ui.CARD, 14));
        shut.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.ic_off, 0);
        shut.setCompoundDrawablePadding(Ui.dp(a, 7));
        shut.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(Ui.DANGER));
        shut.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { act.shutdownPc(); }
        });
        Ui.press(shut);
        LinearLayout.LayoutParams r1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        r1.setMargins(0, Ui.dp(a, 6), Ui.dp(a, 4), 0);
        LinearLayout.LayoutParams r2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        r2.setMargins(Ui.dp(a, 4), Ui.dp(a, 6), 0, 0);
        powerRow.addView(restart, r1);
        powerRow.addView(shut, r2);
        root.addView(powerRow);

        status = Ui.text(a, "", 11, Ui.TEXT3, false);
        status.setGravity(Gravity.CENTER);
        status.setPadding(0, Ui.dp(a, 12), 0, 0);
        root.addView(status);

        // one small diagnostic line, under the control line, and only while control has a problem
        diag = Ui.text(a, "", 10, Ui.TEXT3, false);
        diag.setGravity(Gravity.CENTER);
        diag.setPadding(Ui.dp(a, 10), Ui.dp(a, 6), Ui.dp(a, 10), 0);
        diag.setMaxLines(3);
        diag.setVisibility(View.GONE);
        // pinned at the top of the sheet: the whole point is that it is read without scrolling
        root.addView(diag, 1);

        ui.postDelayed(sockTick, 800);
    }

    /** Where the mirror lives while this tab is showing. */
    public FrameLayout hero() { return hero; }

    public void releaseHero() { hero.removeAllViews(); }

    private MousePad pad;
    private LinearLayout clipList;
    private TextView clipLast, clipLastTime;
    private FrameLayout clipMirror;
    private boolean clipMirrorOn = true;
    private int clipTick;
    private TextView padHint, padHint2;
    private android.view.View clipCardView, soundRowView;
    private TextView wheelPill;
    private int wheelTicks;
    private View padFloor;

    /** A grid of small dots: the floor of the pad while there is no picture under it. */
    private View buildFloor(Activity a) {
        LinearLayout grid = new LinearLayout(a);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setGravity(Gravity.CENTER);
        for (int r = 0; r < 7; r++) {
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER);
            for (int c = 0; c < 13; c++) {
                View d = new View(a);
                d.setBackground(Ui.solid(a, 0x30FFFFFF, 2));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(a, 2.5f), Ui.dp(a, 2.5f));
                lp.setMargins(Ui.dp(a, 5), Ui.dp(a, 6), Ui.dp(a, 5), Ui.dp(a, 6));
                row.addView(d, lp);
            }
            grid.addView(row);
        }
        return grid;
    }

    /** Keeps the touch pad on top after the mirror has been dropped into the hero slot. */
    public void addPadOverlay() {
        if (pad == null) return;
        // releaseHero() empties the slot when the mirror is docked. Put the whole shape back, not
        // just the pad: the card and the wheel rail were being lost here.
        hero.removeAllViews();
        buildHeroInto(act);
        updatePadLook();
    }

    /** The two lines that explain an empty pad. They step aside when a real frame is behind it. */
    private void addPadHints(Activity a) {
        if (padHint == null) {
            padHint = Ui.text(a, "اسحب بإصبعك — الماوس بيتحرك على الكمبيوتر", 12, Ui.TEXT2, false);
            padHint.setGravity(Gravity.CENTER);
            padHint.setMaxLines(2);
            padHint.setPadding(Ui.dp(a, 12), 0, Ui.dp(a, 12), 0);
            padHint2 = Ui.text(a, "كليك مزدوج = دبل كليك", 10, Ui.TEXT3, false);
            padHint2.setGravity(Gravity.CENTER);
            padHint2.setBackground(Ui.solid(a, 0x66000000, 8));
            padHint2.setPadding(Ui.dp(a, 8), Ui.dp(a, 4), Ui.dp(a, 8), Ui.dp(a, 4));
        }
        if (padHint.getParent() instanceof ViewGroup) ((ViewGroup) padHint.getParent()).removeView(padHint);
        if (padHint2.getParent() instanceof ViewGroup) ((ViewGroup) padHint2.getParent()).removeView(padHint2);
        FrameLayout.LayoutParams phLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        phLp.gravity = Gravity.TOP;
        phLp.topMargin = Ui.dp(a, 78);
        hero.addView(padHint, phLp);
        FrameLayout.LayoutParams ph2 = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ph2.gravity = Gravity.TOP | Gravity.RIGHT;
        ph2.setMargins(0, Ui.dp(a, 108), Ui.dp(a, 16), 0);
        hero.addView(padHint2, ph2);
    }

    /** Height of the visible mirror box on this tab, in px. */
    public int mirrorBoxPx() { return Ui.dp(act, SHEET_REST_TOP_DP); }

    public View view() { return pageRoot; }

    private String base() {
        String u = MainActivity.normalized(act.pcBase());
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }

    /** The control line. It never writes the connection chip: connection, picture and control are
     *  three separate states and none of them may overwrite another. */
    private void openAccessibility() {
        try {
            act.startActivity(new android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));
            android.widget.Toast.makeText(act, Lang.t("اختار ScreenLink وشغّله"), android.widget.Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            android.widget.Toast.makeText(act, Lang.t("مقدرتش أفتح الإعدادات"), android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    private void setStatus(String s, boolean bad) {
        if (status != null) {
            status.setText(s);
            status.setTextColor(bad ? Ui.DANGER : Ui.TEXT3);
        }
    }

    /** Is the PC reachable at all, asked of the PC itself, so the chip can be green and honest
     *  even when the control socket is down and the mirror is closed. */
    private void probeConnection() {
        final String b = base();
        if (b.length() < 8) return;
        new Thread(new Runnable() {
            public void run() {
                boolean ok;
                try {
                    JSONObject st = Net.get(b, "/status");
                    ok = true;
                    if (st != null && st.has("share")) {
                        MainActivity.pcShare = Boolean.valueOf(st.optBoolean("share", false));
                    }
                    MainActivity.pcReachable = true;
                    MainActivity.pcFrameAgeMs = st != null && st.has("frameAgeMs")
                            ? st.optLong("frameAgeMs", -1) : -1;
                    if (st != null && st.has("control")) {
                        MainActivity.pcControl = Boolean.valueOf(st.optBoolean("control", false));
                    }
                    if (st != null && st.has("swapButton")) {
                        MainActivity.pcSwap = Boolean.valueOf(st.optBoolean("swapButton", false));
                    }
                    statusFacts = factsOf(st);
                    act.runOnUiThread(new Runnable() {
                        public void run() { applyDiag(); }
                    });
                } catch (Exception e) { ok = false; MainActivity.pcReachable = false; }
                final boolean fok = ok;
                act.runOnUiThread(new Runnable() {
                    public void run() { act.setStatus(fok ? "متصل" : "غير متصل", fok); }
                });
            }
        }, "probe").start();
    }

    /** A click over HTTP: the same body as before, and the PC's reply kept for the small
     *  diagnostic line under the control line. Nothing about the click itself changed. */
    private void clickAt(final String button) {
        final String b = base();
        if (b.length() == 0) { setStatus("مفيش لينك محفوظ — افتح الشاشة الأول", true); return; }
        final JSONObject o = new JSONObject();
        try {
            o.put("type", "click");
            o.put("x", (double) mx);
            o.put("y", (double) my);
            o.put("button", button);
        } catch (Exception e) { return; }
        new Thread(new Runnable() {
            public void run() {
                String msg = null;
                boolean bad = false;
                String dg = "";
                Boolean sw = null;
                try {
                    JSONObject r = Net.post(b, "/mouse", o);
                    String raw = r == null ? "" : r.toString();
                    lastClickAt = System.currentTimeMillis();
                    lastClickReply = raw;
                    dg = diagFor(raw, button);
                    sw = swapOf(raw);
                    String err = replyError(r);
                    if (err != null) { bad = true; msg = err; }
                } catch (Exception e) {
                    bad = true;
                    msg = "مش قادر أوصل: " + e.getMessage();
                }
                final String fmsg = msg;
                final boolean fbad = bad;
                final String fdg = dg;
                final Boolean fsw = sw;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (fmsg != null) setStatus(fmsg, fbad);
                        setDiag(fdg, fbad, fsw);
                    }
                });
            }
        }).start();
    }

    /** The PC's own stream numbers, as it reports them: fps, txKbps, w×h, capfps. */
    static String factsOf(JSONObject st) {
        if (st == null) return "";
        StringBuilder b = new StringBuilder();
        if (st.has("fps")) b.append("fps ").append(one(st.optDouble("fps", 0)));
        if (st.has("txKbps")) {
            if (b.length() > 0) b.append(" · ");
            b.append("tx ").append(st.optInt("txKbps", 0)).append(" Kbps");
        }
        if (st.has("w") && st.has("h")) {
            if (b.length() > 0) b.append(" · ");
            b.append(st.optInt("w", 0)).append("×").append(st.optInt("h", 0));
        }
        if (st.has("capfps")) {
            if (b.length() > 0) b.append(" · ");
            b.append("cap ").append(one(st.optDouble("capfps", 0)));
        }
        if (st.has("volLevel")) {
            if (b.length() > 0) b.append(" · ");
            b.append("vol ").append(st.optInt("volLevel", 0));
        }
        if (st.has("volMuted")) {
            if (b.length() > 0) b.append(" · ");
            b.append("mute ").append(st.optBoolean("volMuted", false) ? "on" : "off");
        }
        return b.toString();
    }

    private static String one(double d) {
        long r = Math.round(d * 10.0);
        return (r % 10 == 0) ? String.valueOf(r / 10) : (r / 10) + "." + Math.abs(r % 10);
    }

    public static String factsForTest(String body) {
        try { return factsOf(new JSONObject(body)); } catch (Exception e) { return ""; }
    }

    /** The same line, led by the button value that was actually sent. */
    static String diagFor(String body, String button) {
        String rest = diagFor(body);
        if (button == null) return rest;
        String lead = "الزر: \u202A" + button + "\u202C";
        return rest.length() == 0 ? lead : lead + " · " + rest;
    }

    /** The PC's own swapButton answer, when it sends one. Null when the reply has none. */
    static Boolean swapOf(String body) {
        if (body == null) return null;
        try {
            JSONObject r = new JSONObject(body.trim());
            if (r.has("swapButton")) return Boolean.valueOf(r.optBoolean("swapButton", false));
        } catch (Exception ignored) { }
        return null;
    }

    /** One line for the diagnostic row: where the PC says the click landed, and whether it
     *  injected it. Only keys the PC actually sends are read; anything else is shown as its
     *  own reply, so a new field on the PC side appears without a new build. */
    static String diagFor(String body) {
        if (body == null) return "";
        String s = body.trim();
        if (s.length() == 0) return "";
        try {
            JSONObject r = new JSONObject(s);
            String[] px = {"x", "px", "atX", "cx", "mouseX", "clickX"};
            String[] py = {"y", "py", "atY", "cy", "mouseY", "clickY"};
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < px.length; i++) {
                if (!r.has(px[i]) || !r.has(py[i])) continue;
                Object a = r.opt(px[i]), c = r.opt(py[i]);
                if (!(a instanceof Number) || !(c instanceof Number)) continue;
                double dx = ((Number) a).doubleValue(), dy = ((Number) c).doubleValue();
                boolean pixels = Math.abs(dx) > 1.5 || Math.abs(dy) > 1.5;
                // LRE..PDF around the pair: in an Arabic line "812, 430" would otherwise swap
                b.append(pixels ? "مكان الضربة: " : "مكان الضربة (نسبة): ")
                        .append("\u202A").append(num(dx)).append(", ").append(num(dy)).append("\u202C");
                break;
            }
            if (r.has("injected")) {
                if (b.length() > 0) b.append(" · ");
                b.append("الحقن: ").append(r.optBoolean("injected", false) ? "تمام" : "فشل");
            }
            if (b.length() > 0) return b.toString();
        } catch (Exception ignored) { }
        if (s.length() > 130) s = s.substring(0, 130) + "…";
        return "رد الكمبيوتر: " + s;
    }

    private static String num(double d) {
        if (Math.abs(d - Math.rint(d)) < 0.0001) return String.valueOf((long) Math.rint(d));
        return String.valueOf(Math.round(d * 1000.0) / 1000.0);
    }

    /** The one line that says where the chain breaks: link, the PC's flags, last click, last audio. */
    private String liveLine() {
        StringBuilder b = new StringBuilder();
        b.append("متصل: ").append(MainActivity.pcReachable ? "نعم" : "لأ");
        b.append(" · share ").append(flag(MainActivity.pcShare));
        b.append(" · control ").append(flag(MainActivity.pcControl));
        if (lastClickAt > 0) {
            b.append(" · كليك قبل ").append((System.currentTimeMillis() - lastClickAt) / 1000).append("ث");
            if (lastClickReply.length() > 0) b.append(" (").append(cut(lastClickReply, 34)).append(")");
        } else {
            b.append(" · كليك: مفيش");
        }
        long ap = AudioStream.lastPacketAt;
        if (ap > 0) {
            b.append(" · صوت قبل ").append((System.currentTimeMillis() - ap) / 1000).append("ث ")
                    .append(AudioStream.lastPacketBytes / 1024).append("KB");
        } else {
            b.append(" · صوت: مفيش باكت");
        }
        return b.toString();
    }

    private static String flag(Boolean v) { return v == null ? "؟" : (v.booleanValue() ? "true" : "false"); }

    private static String cut(String s, int n) {
        String t = s.replace("\n", " ");
        return t.length() <= n ? t : t.substring(0, n) + "…";
    }

    public String liveLineForTest() { return liveLine(); }

    private void setDiag(String s, boolean bad) { setDiag(s, bad, null); }

    private void setDiag(String s, boolean bad, Boolean swap) {
        diagText = s == null ? "" : s;
        clickBad = bad;
        diagSwap = swap;
        applyDiag();
    }

    /** Shown only while control has a problem: the gate is closed, or the PC refused the click. */
    private void applyDiag() {
        if (diag == null) return;
        Boolean sw = diagSwap != null ? diagSwap : MainActivity.pcSwap;
        StringBuilder t = new StringBuilder();
        if (diagText.length() > 0) {
            t.append(diagText);
            if (sw != null) t.append(" · swapButton: ").append(sw.booleanValue());
        }
        String facts = statusFacts;
        if (facts.length() > 0) {
            if (t.length() > 0) t.append(" · ");
            t.append("\u202A").append(facts).append("\u202C");
        }
        String qual = ScreenPage.qualityLine;
        if (qual.length() > 0) {
            if (t.length() > 0) t.append(" · ");
            t.append("جودة ").append("\u202A").append(qual).append("\u202C");
        }
        int rtt = Pipe.avgRtt();
        if (rtt > 0) {
            if (t.length() > 0) t.append(" · ");
            t.append("ماوس \u202A").append(rtt).append("ms\u202C");
        }
        String live = liveLine();
        if (live.length() > 0) {
            if (t.length() > 0) t.append(" · ");
            t.append("\u202A").append(live).append("\u202C");
        }
        boolean problem = !canControl() || clickBad;
        boolean show = t.length() > 0 && (problem || facts.length() > 0 || live.length() > 0);
        diag.setText(show ? t.toString() : "");
        diag.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    public void diagForTest(String body, boolean bad) { setDiag(diagFor(body), bad); }
    public void diagFactsForTest(String facts) { statusFacts = facts == null ? "" : facts; applyDiag(); }

    public void diagForTest(String body, String button, boolean bad) {
        setDiag(diagFor(body, button), bad, swapOf(body));
    }
    public String diagLineForTest() { return diag == null ? "" : diag.getText().toString(); }
    public boolean diagShownForTest() { return diag != null && diag.getVisibility() == View.VISIBLE; }
    public static String diagForTest(String body) { return diagFor(body); }

    private void mouse(String type, float x, float y, String button, int delta) {
        try {
            JSONObject o = new JSONObject();
            o.put("type", type);
            if (x >= 0) { o.put("x", (double) x); o.put("y", (double) y); }
            if (button != null) o.put("button", button);
            if (delta != 0) o.put("delta", delta);
            fire("/mouse", o, null);
        } catch (Exception ignored) {}
    }

    /** Deliberate send: Android only lets a focused app read the clipboard. */
    private void sendClipboard() {
        if (base().length() < 8) {
            setStatus("مفيش لينك محفوظ — افتح الشاشة الأول", true);
            return;
        }
        String text = "";
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    act.getSystemService(Context.CLIPBOARD_SERVICE);
            android.content.ClipData cd = cm.getPrimaryClip();
            if (cd != null && cd.getItemCount() > 0) {
                text = String.valueOf(cd.getItemAt(0).coerceToText(act));
            }
        } catch (Exception ignored) { }
        if (text == null || text.trim().length() == 0) {
            setStatus("الكليبورد فاضي", true);
            return;
        }
        if (text.length() > ControlSocket.CLIP_MAX) {
            setStatus("النص كبير أوي مش هيتبعت", true);
            return;
        }
        try {
            JSONObject o = new JSONObject();
            o.put("text", text);
            fire("/clip/push", o, "اتنسخ على الكمبيوتر");
        } catch (Exception e) {
            setStatus("مش قادر أبعت الكليبورد", true);
        }
    }

    private void type(final String text) {
        final String b = base();
        if (b.length() < 8) { setKbNote("مفيش لينك محفوظ — افتح الشاشة الأول", true); return; }
        setKbNote("ببعت للكمبيوتر…", false);
        new Thread(new Runnable() {
            public void run() {
                String msg;
                boolean bad = false;
                try {
                    JSONObject o = new JSONObject();
                    o.put("text", text);
                    JSONObject r = Net.post(b, "/type", o);
                    if (r.has("ok") && !r.optBoolean("ok", true)) {
                        bad = true;
                        msg = "الكمبيوتر رفض: " + r.optString("error", r.toString()) + "\n(POST /type)";
                    } else {
                        int n = typedCount(r);
                        if (n == 0) {
                            // the PC took the request and typed nothing: no window took it
                            bad = true;
                            msg = "الكمبيوتر مستلمش حرف — مفيش نافذة بتستقبل الكتابة";
                        } else if (n > 0) {
                            msg = "اتكتب " + n + " حرف على الكمبيوتر";
                        } else {
                            msg = "اتكتب على الكمبيوتر";
                        }
                    }
                } catch (Exception e) {
                    bad = true;
                    String why = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                    if (MainActivity.codeError(why)) {
                        act.maybeRefreshCode(true);
                        msg = "الكود اتغيّر — بجيب الكود الجديد وأوصل تاني";
                    } else {
                        msg = "مش قادر أوصل: " + why + "\n" + b + "/type";
                    }
                }
                final String m = msg;
                final boolean fbad = bad;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        setKbNote(m, fbad);
                        if (!fbad && kbInput != null) kbInput.setText("");
                    }
                });
            }
        }).start();
    }

    /** The one line that answers «إبعت», right under the keyboard row. */
    private void setKbNote(String s, boolean bad) {
        if (kbNote == null) return;
        kbNote.setText(s);
        kbNote.setTextColor(bad ? Ui.DANGER : Ui.TEXT3);
        setStatus(s, bad);
    }

    /** How many characters the PC says it actually typed, or -1 when its reply does not say.
     *  The PC side is adding this; several spellings are read so a rename does not need a rebuild. */
    static int typedCount(JSONObject r) {
        if (r == null) return -1;
        String[] keys = new String[]{"typed", "chars", "injected", "typedChars", "count"};
        for (int i = 0; i < keys.length; i++) {
            if (r.has(keys[i])) {
                Object v = r.opt(keys[i]);
                if (v instanceof Number) return ((Number) v).intValue();
                if (v instanceof String) {
                    try { return Integer.parseInt(((String) v).trim()); } catch (Exception ignored) { }
                }
            }
        }
        return -1;
    }

    /** Test hook: send through the same path the button uses. */
    public void typeForTest(String t) { type(t); }

    /** Test hook: the count the PC's reply carries, or -1. */
    public static int typedCountForTest(String body) {
        try { return typedCount(new JSONObject(body)); } catch (Exception e) { return -1; }
    }

    private void key(String k) {
        if (!canCommand()) { sayCommandClosed(); return; }
        try {
            JSONObject o = new JSONObject();
            o.put("key", k);
            fire("/key", o, "اتضغط " + k);
        } catch (Exception ignored) {}
    }

    private void power(String action, String label) {
        try {
            JSONObject o = new JSONObject();
            o.put("action", action);
            fire("/power", o, label);
        } catch (Exception ignored) {}
    }

    /** Volume: the PC reports the real level from Windows, so the line says what it says. */
    private void volume(final String action, final String label) {
        final String b = base();
        if (b.length() < 8) { setStatus("مفيش لينك محفوظ — افتح الشاشة الأول", true); return; }
        new Thread(new Runnable() {
            public void run() {
                String msg;
                boolean bad = false;
                boolean showDiag = false;
                String dg = "";
                try {
                    JSONObject o = new JSONObject();
                    o.put("action", action);
                    String raw = Net.postText(b, "/volume", o);
                    JSONObject r = new JSONObject(raw);
                    if (r.has("ok") && !r.optBoolean("ok", true)) {
                        bad = true;
                        msg = "الكمبيوتر رد: " + r.optString("error", r.toString());
                    } else {
                        int lv = levelOf(r);
                        Boolean muted = muteOf(r);      // the PC says "mute"; older builds said "muted"
                        if (muted != null && muted.booleanValue()) {
                            msg = lv >= 0 ? ("الصوت مكتوم · " + lv + "%") : "الصوت مكتوم";
                        } else if (lv >= 0) {
                            msg = "الصوت " + lv + "%";
                        } else if (muted != null) {
                            msg = "الصوت رجع";
                        } else {
                            msg = label;
                        }
                        showDiag = true;                // every volume press shows its reply
                    }
                    dg = volumeDiagFor(raw, 0);
                } catch (Net.HttpErr he) {
                    bad = true;
                    showDiag = true;
                    msg = "الكمبيوتر رد: " + he.getMessage();
                    dg = volumeDiagFor(he.body, he.code);
                } catch (Exception e) {
                    bad = true;
                    showDiag = true;
                    msg = "مش قادر أوصل: " + e.getMessage();
                    dg = volumeDiagFor("", 0);
                }
                final String m = msg;
                final boolean fbad = bad;
                final boolean fshow = showDiag;
                final String fdg = dg;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        setStatus(m, fbad);
                        // a volume answer that proves nothing must be seen even when the gate is open
                        setDiag(fshow ? fdg : "", fshow, null);
                    }
                });
            }
        }).start();
    }

    /** The PC's mute state. It sends "mute"; older builds sent "muted". Either one counts. */
    static Boolean muteOf(JSONObject r) {
        if (r == null) return null;
        if (r.has("mute")) return Boolean.valueOf(r.optBoolean("mute", false));
        if (r.has("muted")) return Boolean.valueOf(r.optBoolean("muted", false));
        return null;
    }

    public static String muteForTest(String body) {
        try {
            Boolean b = muteOf(new JSONObject(body));
            return b == null ? "none" : b.toString();
        } catch (Exception e) { return "none"; }
    }

    /** The PC's volume level as a percentage 0-100, or -1 when the reply does not carry one.
     *  Windows hands out a 0..1 scalar, but a reply could just as well be 0..100, so anything at
     *  or below 1 is read as a fraction. «الصوت 1» at full volume would look like a broken button. */
    static int levelOf(JSONObject r) {
        if (r == null) return -1;
        String[] keys = new String[]{"level", "volume", "vol", "percent"};
        double d = -1;
        for (int i = 0; i < keys.length && d < 0; i++) {
            if (!r.has(keys[i])) continue;
            Object v = r.opt(keys[i]);
            if (v instanceof Number) d = ((Number) v).doubleValue();
            else if (v instanceof String) {
                try { d = Double.parseDouble(((String) v).trim()); } catch (Exception ignored) { }
            }
        }
        if (d < 0) return -1;
        if (d <= 1.0) return (int) Math.round(d * 100.0);
        return (int) Math.round(d);
    }

    /** Test hook: the level the PC's reply carries, or -1. */
    public static int levelForTest(String body) {
        try { return levelOf(new JSONObject(body)); } catch (Exception e) { return -1; }
    }

    /** The PC's own refusal, in its own words, so it reaches the screen and not only a log. */
    static String replyError(JSONObject r) {
        if (r == null) return null;
        if (r.has("ok") && !r.optBoolean("ok", true)) {
            return "الكمبيوتر رد: " + r.optString("error", r.toString());
        }
        return null;
    }

    /** Test hook: what a refusal from the PC would put on screen. */
    public static String replyErrorForTest(String body) {
        try { return replyError(new JSONObject(body)); } catch (Exception e) { return null; }
    }

    private void fire(final String path, final JSONObject body, final String okMsg) {
        final String b = base();
        if (b.length() == 0) {
            setStatus("مفيش لينك محفوظ — افتح الشاشة الأول", true);
            return;
        }
        new Thread(new Runnable() {
            public void run() {
                String msg;
                boolean bad = false;
                try {
                    JSONObject r = Net.post(b, path, body);
                    String err = replyError(r);
                    if (err != null) {
                        bad = true;
                        // name the call: the PC's own words alone do not say which route refused
                        msg = err + "\n(POST " + path + ")";
                    } else {
                        msg = okMsg == null ? "" : okMsg;
                    }
                } catch (Exception e) {
                    bad = true;
                    String why = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                    if (MainActivity.codeError(why)) {
                        act.maybeRefreshCode(true);   // the PC's code moved: fetch it and reconnect
                        msg = "الكود اتغيّر — بجيب الكود الجديد وأوصل تاني\n" + why;
                    } else {
                        msg = "مش قادر أوصل: " + why + "\n(POST " + path + ")";
                    }
                }
                final String m = msg;
                final boolean fbad = bad;
                if (m.length() == 0) return;
                act.runOnUiThread(new Runnable() {
                    public void run() { setStatus(m, fbad); }
                });
            }
        }).start();
    }

    private void addGrid(LinearLayout parent, String[] labels) {
        LinearLayout row = null;
        for (int i = 0; i < labels.length; i++) {
            if (i % 3 == 0) {
                row = new LinearLayout(act);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.setMargins(0, Ui.dp(act, 6), 0, 0);
                parent.addView(row, rlp);
            }
            final String label = labels[i];
            TextView b = Ui.chip(act, label);
            b.setGravity(Gravity.CENTER);
            b.setBackground(Glass.card(act, 14));
            b.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { onQuick(label); }
            });
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            blp.setMargins(Ui.dp(act, 3), 0, Ui.dp(act, 3), 0);
            row.addView(b, blp);
        }
    }

    /** The whole /volume answer, cut only when it is long, and a non-JSON answer cut to 120. */
    static String volumeDiagFor(String raw, int code) {
        String s = raw == null ? "" : raw.trim();
        if (s.length() == 0) return code > 0 ? ("الصوت: HTTP " + code + " · رد فاضي") : "الصوت: رد فاضي";
        boolean json = true;
        try { s = new JSONObject(s).toString(); } catch (Exception e) { json = false; }
        if (!json && s.length() > 120) s = s.substring(0, 120) + "…";
        else if (json && s.length() > 160) s = s.substring(0, 160) + "…";
        return (code > 0 ? ("الصوت: HTTP " + code + " · ") : "الصوت: ") + s;
    }

    /** Which volume action a tile label means. The tile says «كتم», so that is what is matched. */
    static String actionFor(String label) {
        if (label == null) return null;
        if (label.equals("صوت أعلى")) return "up";
        if (label.equals("صوت أوطى")) return "down";
        if (label.equals("كتم") || label.equals("مكتوم")) return "mute";
        return null;
    }

    static String okFor(String action) {
        if ("up".equals(action)) return "الصوت على";
        if ("down".equals(action)) return "الصوت وطي";
        return "الصوت مكتوم";
    }

    public static String actionForTest(String label) { return actionFor(label); }
    public static String volumeDiagForTest(String raw, int code) { return volumeDiagFor(raw, code); }

    private void onQuick(String label) {
        if (label.equals("سكرين شوت")) screenshot();
        else if (label.equals("نسخ من الكمبيوتر")) clipGet();
        else if (label.equals("لصق على الكمبيوتر")) clipSet();
        else {
            String action = actionFor(label);
            if (action != null) volume(action, okFor(action));
        }
    }

    private void confirm(String message, final String action, final String okMsg) {
        LinearLayout box = Ui.dialogCard(act);
        box.setLayoutDirection(Ui.EN ? View.LAYOUT_DIRECTION_LTR : View.LAYOUT_DIRECTION_RTL);
        TextView q = Ui.text(act, message, 16, Ui.TEXT, true);
        q.setGravity(Gravity.CENTER);
        box.addView(q);
        TextView ok = Ui.text(act, "أيوه", 14, Ui.PRIMARY_INK, true);
        ok.setGravity(Gravity.CENTER);
        ok.setPadding(0, Ui.dp(act, 13), 0, Ui.dp(act, 13));
        ok.setBackground(Ui.solid(act, Ui.PRIMARY_BG, 14));
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        olp.setMargins(0, Ui.dp(act, 14), 0, 0);
        box.addView(ok, olp);
        TextView no = Ui.text(act, "لا", 13, Ui.TEXT2, false);
        no.setGravity(Gravity.CENTER);
        no.setPadding(0, Ui.dp(act, 12), 0, 0);
        box.addView(no);
        final android.app.AlertDialog d = Ui.dialog(act, box);
        ok.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { d.dismiss(); power(action, okMsg); }
        });
        no.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { d.dismiss(); }
        });
        d.show();
    }

    /** «نسخ من الكمبيوتر»: read the PC's clipboard and put it on the phone. The PC may answer with
     *  JSON or with the bare text, so both are read; an empty clipboard says so instead of quietly
     *  writing nothing. */
    /** The PC's clipboard history: the newest eight, text only. */
    private void clipHistory() {
        final String b = base();
        if (b.length() < 8 || clipList == null) return;
        new Thread(new Runnable() {
            public void run() {
                JSONObject o = null;
                String err = null;
                try { o = Net.get(b, "/clip/history"); }
                catch (Exception e) { err = e.getMessage() == null ? e.toString() : e.getMessage(); }
                final JSONObject fo = o;
                final String fe = err;
                act.runOnUiThread(new Runnable() {
                    public void run() { renderClip(fo, fe); }
                });
            }
        }, "cliph").start();
    }

    private void renderClip(JSONObject o, String err) {
        if (clipList == null || err != null || o == null) return;
        clipMirrorOn = o.optBoolean("mirror", true);
        if (clipMirror != null) Ui.setToggle(clipMirror, clipMirrorOn);
        clipList.removeAllViews();
        // text only: a file name is not a clipboard entry, and the same text twice is one entry
        org.json.JSONArray items = textOnly(o.optJSONArray("items"), 8);
        if (clipLast != null) {
            JSONObject newest = items == null || items.length() == 0 ? null : items.optJSONObject(0);
            if (newest == null) {
                Lang.set(clipLast, "لسه مفيش حاجة اتنسخت");
                if (clipLastTime != null) clipLastTime.setText("");
            } else {
                clipLast.setText(newest.optString("text", ""));
                if (clipLastTime != null) {
                    clipLastTime.setText(("phone".equals(newest.optString("src")) ? "من التليفون · " : "من الكمبيوتر · ")
                            + newest.optString("at", ""));
                }
            }
        }
        if (items == null || items.length() == 0) {
            TextView empty = Ui.text(act, "لسه مفيش حاجة في حافظة الكمبيوتر", 11, Ui.TEXT3, false);
            empty.setGravity(Gravity.RIGHT);
            clipList.addView(empty);
            return;
        }
        for (int i = 0; i < items.length(); i++) {
            JSONObject it = items.optJSONObject(i);
            if (it == null) continue;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, Ui.dp(act, i == 0 ? 0 : 6), 0, 0);
            clipList.addView(clipRow(it), lp);
        }
    }

    /** The last two files that really landed, with the folder button the PC understands. */

    /** «افتح الفولدر»: the same call the files tab makes, so the PC has one door for it. */
    private void openFileOnPc(final String name) {
        final String b = base();
        if (b.length() < 8 || name == null || name.length() == 0) return;
        new Thread(new Runnable() {
            public void run() {
                String msg;
                boolean bad = false;
                try {
                    JSONObject o = new JSONObject();
                    o.put("name", name);
                    JSONObject r = Net.post(b, "/files/open", o);
                    if (r != null && !r.optBoolean("ok", true)) {
                        bad = true;
                        msg = r.optString("error", "الكمبيوتر رفض يفتح الفولدر");
                    } else {
                        msg = "اتفتح على الكمبيوتر";
                    }
                } catch (Exception e) {
                    bad = true;
                    msg = "الكمبيوتر ما فتحهوش: " + (e.getMessage() == null ? e.toString() : e.getMessage());
                }
                final String m = msg;
                final boolean f = bad;
                act.runOnUiThread(new Runnable() {
                    public void run() { setStatus(m, f); }
                });
            }
        }, "openfile").start();
    }

    /** The clipboard is text. Anything that is really a file name or a path stays out of it. */
    static boolean looksLikeFile(String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.length() == 0) return false;
        String low0 = t.toLowerCase(java.util.Locale.US);
        if (low0.startsWith("http://") || low0.startsWith("https://")) return false;  // a link is text
        if (t.indexOf('\n') >= 0 || t.indexOf('\r') >= 0) return false;   // real text, not a name
        if (t.indexOf('\\') >= 0) return true;                            // C:\Users\...
        if (t.indexOf('/') >= 0 && t.indexOf(' ') < 0) return true;        // /storage/... or a/b
        String low = t.toLowerCase(java.util.Locale.US);
        String[] ext = {".jpg", ".jpeg", ".png", ".gif", ".webp", ".bmp", ".heic", ".mp4", ".mov",
                ".mkv", ".avi", ".webm", ".3gp", ".mp3", ".wav", ".m4a", ".ogg", ".pdf", ".doc",
                ".docx", ".xls", ".xlsx", ".ppt", ".pptx", ".zip", ".rar", ".7z", ".apk", ".exe"};
        for (int i = 0; i < ext.length; i++) {
            if (low.endsWith(ext[i]) && t.indexOf(' ') < 0) return true;
        }
        return false;
    }

    /** The history the card may show: text entries only, newest first, each text once. */
    static org.json.JSONArray textOnly(org.json.JSONArray items, int max) {
        org.json.JSONArray out = new org.json.JSONArray();
        if (items == null) return out;
        java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<String>();
        for (int i = 0; i < items.length() && out.length() < max; i++) {
            org.json.JSONObject it = items.optJSONObject(i);
            if (it == null) continue;
            String text = it.optString("text", "");
            if (text.trim().length() == 0) continue;
            // the PC marks what it sends: a file entry is never a clipboard entry
            String kind = it.optString("kind", "");
            if (kind.length() > 0 && !"text".equals(kind)) continue;
            if (looksLikeFile(text)) continue;   // older PC builds send no kind: fall back to the shape
            if (!seen.add(text)) continue;
            out.put(it);
        }
        return out;
    }

    private View clipRow(JSONObject it) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(Ui.dp(act, 10), Ui.dp(act, 9), Ui.dp(act, 10), Ui.dp(act, 9));
        row.setBackground(Ui.round(act, Ui.CARD2, 0, 10));
        TextView t = Ui.text(act, it.optString("text", ""), 11, Ui.TEXT2, false);
        t.setMaxLines(2);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setGravity(Gravity.RIGHT);
        row.addView(t);
        String src = "phone".equals(it.optString("src")) ? "من التليفون" : "من الكمبيوتر";
        TextView m = Ui.text(act, src + " · " + it.optString("at", ""), 9, Ui.TEXT3, false);
        m.setGravity(Gravity.RIGHT);
        m.setPadding(0, Ui.dp(act, 4), 0, 0);
        row.addView(m);
        final int id = it.optInt("id", -1);
        row.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { clipFull(id); }
        });
        Ui.press(row);
        return row;
    }

    /** One item from the history, whole, onto the phone's clipboard. */
    private void clipFull(final int id) {
        final String b = base();
        if (b.length() < 8) { setStatus("مفيش لينك محفوظ", true); return; }
        if (id < 0) return;
        setStatus("بجيب العنصر…", false);
        new Thread(new Runnable() {
            public void run() {
                String text = null;
                String fail = null;
                try {
                    JSONObject o = Net.get(b, "/clip/get?id=" + id);
                    if (!o.optBoolean("ok", true)) fail = o.optString("error", "مفيش العنصر ده");
                    else text = o.optString("text", "");
                } catch (Exception e) {
                    fail = e.getMessage() == null ? e.toString() : e.getMessage();
                }
                final String ftext = text;
                final String ffail = fail;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (ffail != null) { setStatus("الكمبيوتر: " + ffail, true); return; }
                        String t = ftext == null ? "" : ftext;
                        if (t.length() == 0) { setStatus("العنصر فاضي", true); return; }
                        if (!setPhoneClipboard(t)) { setStatus("التليفون رفض يكتب في الحافظة", true); return; }
                        setStatus("اتنسخ على التليفون: " + (t.length() > 40 ? t.substring(0, 40) + "..." : t), false);
                    }
                });
            }
        }, "clipfull").start();
    }

    private void clipMirrorSet(final boolean on) {
        final String b = base();
        if (b.length() < 8) { setStatus("مفيش لينك محفوظ", true); return; }
        new Thread(new Runnable() {
            public void run() {
                String fail = null;
                try {
                    JSONObject o = new JSONObject();
                    o.put("on", on);
                    JSONObject r = Net.post(b, "/clip/mirror", o);
                    if (r != null && !r.optBoolean("ok", true)) fail = r.optString("error", "مرفوض");
                } catch (Exception e) {
                    fail = e.getMessage() == null ? e.toString() : e.getMessage();
                }
                final String f = fail;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (f != null) { setStatus("المرآة ما اتغيرتش: " + f, true); return; }
                        setStatus(on ? "مرآة الحافظة شغالة" : "مرآة الحافظة مقفولة — القديم بيفضل مقروء", false);
                        clipHistory();
                    }
                });
            }
        }, "clipmirror").start();
    }

    private void clipClearOnPc() {
        final String b = base();
        if (b.length() < 8) { setStatus("مفيش لينك محفوظ", true); return; }
        new Thread(new Runnable() {
            public void run() {
                String fail = null;
                try { Net.post(b, "/clip/clear", new JSONObject()); }
                catch (Exception e) { fail = e.getMessage() == null ? e.toString() : e.getMessage(); }
                final String f = fail;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (f != null) { setStatus("المسح فشل: " + f, true); return; }
                        setStatus("اتمسحت حافظة الكمبيوتر", false);
                        clipHistory();
                    }
                });
            }
        }, "clipclear").start();
    }

    /** «الصق على التليفون»: the newest item in the PC's history, whole. */
    private void clipGet() {
        final String b = base();
        if (b.length() == 0) { setStatus("مفيش لينك محفوظ", true); return; }
        setStatus("بجيب حافظة الكمبيوتر…", false);
        new Thread(new Runnable() {
            public void run() {
                int id = -1;
                String fail = null;
                try {
                    JSONObject h = Net.get(b, "/clip/history");
                    org.json.JSONArray items = h.optJSONArray("items");
                    if (items != null && items.length() > 0) {
                        JSONObject it = items.optJSONObject(0);
                        if (it != null) id = it.optInt("id", -1);
                    }
                } catch (Exception e) {
                    fail = e.getMessage() == null ? e.toString() : e.getMessage();
                }
                final int fid = id;
                final String ff = fail;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (ff != null) { setStatus("مش قادر أجيب حافظة الكمبيوتر: " + ff, true); return; }
                        if (fid < 0) { setStatus("حافظة الكمبيوتر فاضية", true); return; }
                        clipFull(fid);
                    }
                });
            }
        }, "clipnew").start();
    }

    /** The PC's clipboard body, whichever shape it comes in: JSON with text, or plain text. */
    static String clipTextOf(String body) throws Exception {
        if (body == null) throw new Exception("\u0645\u0641\u064a\u0634 \u0631\u062f");
        String t = body.trim();
        if (t.startsWith("{")) {
            JSONObject o = new JSONObject(t);
            if (!o.optBoolean("ok", true)) throw new Exception(o.optString("error", "\u0645\u0631\u0641\u0648\u0636"));
            return o.optString("text", "");
        }
        return t;
    }

    private boolean setPhoneClipboard(String text) {
        try {
            ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("pc", text));
            ClipData back = cm.getPrimaryClip();
            if (back == null || back.getItemCount() == 0) return true;   // nothing to check against
            CharSequence got = back.getItemAt(0).coerceToText(act);
            return got != null && got.toString().equals(text);
        } catch (Exception e) {
            return false;
        }
    }

    /** «لصق على الكمبيوتر»: take the phone's clipboard and send it. No control gate: the clipboard
     *  is not the mouse. Reading needs this app in front, and the tap is what brings it there. */
    private void clipSet() {
        String t = null;
        try {
            ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData clip = cm.getPrimaryClip();
            if (clip != null && clip.getItemCount() > 0) {
                CharSequence cs = clip.getItemAt(0).coerceToText(act);
                t = cs == null ? "" : cs.toString();
            }
        } catch (Exception e) {
            setStatus("مش قادر أقرا حافظة التليفون: " + e.getMessage(), true);
            return;
        }
        if (t == null || t.trim().length() == 0) {
            setStatus("مفيش نص في حافظة التليفون — انسخ حاجة الأول", true);
            return;
        }
        try {
            JSONObject o = new JSONObject();
            o.put("text", t);
            fire("/clip", o, "اتلصق على الكمبيوتر");
        } catch (Exception e) {
            setStatus("مش قادر أبعت الكليبورد", true);
        }
    }

    /** Write the shot into the phone's Downloads as a real PNG file he can find in any gallery or
     *  file manager. Same route the Files page uses for the phone's own files. */
    void saveShot(byte[] png, String name) throws Exception {
        Context c = act;
        if (c == null) throw new Exception("مفيش سياق");
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Downloads.DISPLAY_NAME, name);
            v.put(MediaStore.Downloads.MIME_TYPE, "image/png");
            Uri target = c.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (target == null) throw new Exception("مش قادر أعمل ملف");
            OutputStream os = c.getContentResolver().openOutputStream(target);
            if (os == null) throw new Exception("مش قادر أكتب الملف");
            os.write(png);
            os.close();
            return;
        }
        File dir = c.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (dir == null) dir = c.getFilesDir();
        File f = new File(dir, name);
        FileOutputStream os = new FileOutputStream(f);
        os.write(png);
        os.close();
    }

    private void screenshot() {
        final String b = base();
        if (b.length() == 0) { setStatus("مفيش لينك محفوظ", true); return; }
        setStatus("بجيب السكرين شوت...", false);
        new Thread(new Runnable() {
            public void run() {
                try {
                    final byte[] png = Net.getBytes(b, "/shot.png");
                    final Bitmap bmp = BitmapFactory.decodeByteArray(png, 0, png.length);
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            if (bmp == null) { setStatus("الصورة مش مفهومة", true); return; }
                            final android.app.AlertDialog[] dh = new android.app.AlertDialog[1];
                            LinearLayout shot = shotCard(bmp, png, new Runnable() {
                                public void run() { if (dh[0] != null) dh[0].dismiss(); }
                            });
                            dh[0] = Ui.dialog(act, shot);
                            dh[0].show();
                            setStatus("السكرين شوت وصل", false);
                        }
                    });
                } catch (Exception e) {
                    final String m = "السكرين شوت فشل: " + e.getMessage();
                    act.runOnUiThread(new Runnable() {
                        public void run() { setStatus(m, true); }
                    });
                }
            }
        }).start();
    }

    /** The card that shows the PC's screen: picture, then «حفظ» and «تمام». Split out of the
     *  network call so a test can render the real card instead of describing it. */
    LinearLayout shotCard(final Bitmap bmp, final byte[] png, final Runnable onClose) {
        ImageView iv = new ImageView(act);
        iv.setImageBitmap(bmp);
        iv.setAdjustViewBounds(true);
        iv.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout shot = Ui.dialogCard(act);
        shot.setLayoutDirection(Ui.EN ? View.LAYOUT_DIRECTION_LTR : View.LAYOUT_DIRECTION_RTL);
        TextView shotTitle = Ui.text(act, "شاشة الكمبيوتر", 15, Ui.TEXT, true);
        shotTitle.setGravity(Gravity.RIGHT);
        shot.addView(shotTitle);
        shot.addView(iv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout shotRow = new LinearLayout(act);
        shotRow.setOrientation(LinearLayout.HORIZONTAL);
        shotRow.setGravity(Gravity.CENTER_VERTICAL);
        shotRow.setPadding(0, Ui.dp(act, 12), 0, 0);
        final TextView shotSave = Ui.primaryBtn(act, "حفظ", 0);
        shotSave.setTextSize(13);
        shotRow.addView(shotSave, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView shotOk = Ui.secondaryBtn(act, "تمام", 0);
        shotOk.setTextSize(13);
        LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        okLp.setMarginStart(Ui.dp(act, 10));
        shotRow.addView(shotOk, okLp);
        shot.addView(shotRow);
        shotOk.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { if (onClose != null) onClose.run(); }
        });
        shotSave.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String name = shotName(new Date());
                try {
                    saveShot(png, name);
                    Lang.set(shotSave, "اتحفظت");
                    android.widget.Toast.makeText(act, Lang.t("اتحفظت في تنزيلات التليفون: ") + name, android.widget.Toast.LENGTH_LONG).show();
                } catch (Exception e) {
                    Lang.set(shotSave, "مش قادر أحفظ");
                    android.widget.Toast.makeText(act, Lang.t("الحفظ فشل: ") + e.getMessage(), android.widget.Toast.LENGTH_LONG).show();
                }
            }
        });
        return shot;
    }

    /** screenshot-2026-12-26-0241.png */
    static String shotName(Date when) {
        return "screenshot-" + new SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.US).format(when) + ".png";
    }
}
