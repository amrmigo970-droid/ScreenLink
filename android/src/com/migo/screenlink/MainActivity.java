package com.migo.screenlink;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.PixelCopy;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONObject;

public class MainActivity extends Activity {
    public static final int REQ_CAPTURE = 1001;
    public static final int REQ_NOTIF = 1002;
    public static final int REQ_SCAN = 1003;
    public static final String PREFS = "screenlink";

    private SharedPreferences prefs;
    private MediaProjectionManager mpm;
    private FrameLayout content;
    private LinearLayout headerView;
    private View dockHost;
    private ImageView glass;
    private View glassTint;
    private String statusText;
    private boolean statusOn;
    private LinearLayout dockRow;
    private TextView pill;
    private View[] pages;
    private View dockPill;
    private float pillX;
    private boolean pillPlaced;
    private ValueAnimator pillAnim;
    private LinearLayout[] tabs;
    private TextView[] tabLabels;
    private ImageView[] tabIcons;
    private ScreenPage screenPage;
    private FilesPage filesPage;
    private SettingsPage settingsPage;
    private CameraPage cameraPage;
    private ControlPage controlPage;
    private int current = 0;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable glassTick = new Runnable() {
        public void run() {
            updateGlass();
            ui.postDelayed(this, 140);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        Ui.applyTheme(prefs, (getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES);
        mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        // the system bars have to follow the theme, or a light app sits under a dark status bar
        try {
            int flags = getWindow().getDecorView().getSystemUiVisibility();
            if (Ui.LIGHT) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            else flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                if (Ui.LIGHT) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                else flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            getWindow().getDecorView().setSystemUiVisibility(flags);
            getWindow().setStatusBarColor(Ui.LIGHT ? Ui.BG_TOP : 0xFF000000);
            getWindow().setNavigationBarColor(Ui.LIGHT ? Ui.BG_BOTTOM : 0xFF000000);
        } catch (Exception ignored) { }

        FrameLayout root = new FrameLayout(this);
        if (Ui.DARK) {
            root.setBackground(new Backdrop());
        } else {
            root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{Ui.BG_TOP, Ui.BG_BOTTOM}));
        }
        root.setLayoutDirection(Ui.EN ? View.LAYOUT_DIRECTION_LTR : View.LAYOUT_DIRECTION_RTL);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(buildHeader());
        col.setPadding(0, statusBarHeight(), 0, 0);
        content = new FrameLayout(this);
        content.setPadding(0, 0, 0, Ui.dp(this, 58));
        col.addView(content, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        View dockBar = buildDock();
        FrameLayout.LayoutParams dockLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dockLp.gravity = Gravity.BOTTOM;
        root.addView(dockBar, dockLp);
        setContentView(root);

        Discovery.start();
        // the beacon's code is what makes the connect automatic; the callback arrives on the
        // discovery thread, so everything it touches moves to the UI thread first
        Discovery.setListener(new Discovery.OnPc() {
            public void onFound(final Discovery.Pc pc) {
                runOnUiThread(new Runnable() {
                    public void run() {
                        // the first beacon of the session is the automatic check: onResume fires
                        // before the first packet usually, so it cannot be the trigger
                        discoveryChecked = true;
                        if (screenPage != null) screenPage.onPcFound(pc);
                    }
                });
            }
        });
        Pc.setListener(new Pc.OnCode() {
            public void changed(String base, String code) {
                // the PC gave us its current code: save it so every other route uses it too
                if (base != null && base.length() > 7 && code != null && code.length() > 0) {
                    saveUrl(base + "/" + code);
                }
            }
        });
        Lang.init(this);
        Incoming.bind(this);
        ControlSocket.setAppContext(this);
        // a refused handshake means the PC's code moved: learn it now, from whichever screen
        ControlSocket.onRefused = new Runnable() {
            public void run() { maybeRefreshCode(true); }
        };
        screenPage = new ScreenPage(this);
        filesPage = new FilesPage(this);
        controlPage = new ControlPage(this);
        settingsPage = new SettingsPage(this);
        cameraPage = new CameraPage(this);
        // the approved order: الشاشة، الكاميرا، الملفات، التحكم، الإعدادات
        if (pendingTab >= 0) {
            final int want = pendingTab;
            pendingTab = -1;
            new android.os.Handler(getMainLooper()).post(new Runnable() { public void run() { select(want); } });
        }
        pages = new View[]{screenPage.view(), cameraPage.view(), filesPage.view(),
                controlPage.view(), settingsPage.view()};
        for (View p : pages) {
            p.setVisibility(View.GONE);
            content.addView(p, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        select(0);

        if (!isTestRun()) askKeepModeOnce();

        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF);
        }
    }

    /** The status and navigation bars are part of the app: its own black, light icons, no
     *  system scrim on top of them. */
    private void styleSystemBars() {
        try {
            android.view.Window w = getWindow();
            w.setStatusBarColor(0xFF060708);
            w.setNavigationBarColor(0xFF060708);
            if (Build.VERSION.SDK_INT >= 29) {
                w.setNavigationBarDividerColor(0x00000000);
                w.setNavigationBarContrastEnforced(false);
                w.setStatusBarContrastEnforced(false);
            }
            if (Build.VERSION.SDK_INT >= 30) {
                android.view.WindowInsetsController c = w.getInsetsController();
                if (c != null) {
                    c.setSystemBarsAppearance(0,
                            android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                    | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
                }
            } else {
                int flags = w.getDecorView().getSystemUiVisibility();
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                w.getDecorView().setSystemUiVisibility(flags);
            }
        } catch (Throwable ignored) { }
    }

    @Override
    protected void onResume() {
        super.onResume();
        String u = savedUrl();
        if (u != null && u.length() > 0) ControlSocket.start(pcBase(), this);
        refreshPictureGate();
        styleSystemBars();
        // repair first (a bad update can leave every icon alias off), then follow the accent
        IconSync.ensureOne(this);
        IconSync.apply(this, prefs().getInt("icon", 7));
        // same network, same PC: join it once per app open, without any typing, and without
        // opening the mirror - that is the other direction and it waits for him
        if (!discoveryChecked && screenPage != null) {
            discoveryChecked = true;
            screenPage.checkDiscoveryNow();
        }
        ui.post(glassTick);
        // coming back to the app: if the screen was off, the sender picks up again from here
        ScreenStreamService.setVisible(true);
        syncPc();
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] grants) {
        super.onRequestPermissionsResult(req, perms, grants);
        if (req == CameraPage.REQ_CAM && cameraPage != null) {
            // the microphone has its own answer: the picture can work while the sound is refused
            boolean cam = cameraPage.hasPermissionForTest()
                    || (grants != null && grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED);
            boolean mic = cameraPage.micGrantedForTest();
            cameraPage.onPermissionResult(cam, mic);
        }
    }

    @Override
    protected void onDestroy() {
        Discovery.setListener(null);
        Discovery.stop();
        AudioStream.stop();
        ControlSocket.stop();
        if (controlPage != null) controlPage.stopTicker();
        if (screenPage != null) screenPage.stopTicker();
        super.onDestroy();
    }

    @Override
    protected void onPause() {
        ui.removeCallbacks(glassTick);
        // in the background nothing is being watched, and the PC must hear it now, not in 5s
        if (screenPage != null) {
            screenPage.stopWatching();
            screenPage.sendWatching(false);
        }
        // no pause here: the stream keeps running while the app is in the background. Only the
        // phone's screen going off stops it, and the service watches that itself.
        super.onPause();
    }

    private View buildHeader() {
        // The redesign has no global bar: each tab draws its own title and status chip.
        LinearLayout h = new LinearLayout(this);
        h.setVisibility(View.GONE);
        headerView = h;
        return h;
    }

    private LinearLayout currentSheet;

    /** The shared page frame: black top with a title, a status chip and a subtitle, then the sheet. */
    public LinearLayout pageFrame(String title, String subtitle) { return pageFrame(title, subtitle, null, true); }

    /** A page whose chip is not the connection: the design gives الملفات its own «في الاتجاهين» chip,
     *  because on that tab the useful fact is that files travel both ways, not whether the PC is up. */
    public LinearLayout pageFrame(String title, String subtitle, String fixedChip) { return pageFrame(title, subtitle, fixedChip, false); }

    /** fixedChip green (a live state, like «بتتبعت للكمبيوتر») or amber (a fact about the tab). */
    public LinearLayout pageFrame(String title, String subtitle, String fixedChip, boolean chipGreen) {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Ui.BG_TOP);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16), Ui.dp(this, 16));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = Ui.title(this, title, 20);
        row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView chip;
        if (fixedChip != null) {
            int ink = chipGreen ? Ui.OK : Ui.ACC_A;
            chip = Ui.text(this, fixedChip, 11, ink, false);
            chip.setCompoundDrawablesWithIntrinsicBounds(null, null, Ui.dot(this, ink), null);
            chip.setBackground(Ui.round(this, chipGreen ? 0x1F3BC98A : 0x1AF0B44A,
                    chipGreen ? 0x553BC98A : 0x55F0B44A, 20));
            int fx = Ui.dp(this, 10), fy = Ui.dp(this, 5);
            chip.setPadding(fx, fy, fx, fy);
        } else {
            chip = Ui.text(this, statusText == null ? "غير متصل" : statusText, 11, Ui.TEXT3, false);
            chip.setCompoundDrawablesWithIntrinsicBounds(null, null, Ui.dot(this, Ui.TEXT3), null);
        }
        chip.setCompoundDrawablePadding(Ui.dp(this, 5));
        row.addView(chip);
        if (fixedChip == null) registerStatusChip(chip);
        head.addView(row);

        if (subtitle != null && subtitle.length() > 0) {
            TextView sub = Ui.text(this, subtitle, 11, Ui.TEXT3, false);
            sub.setGravity(Gravity.RIGHT);
            sub.setPadding(0, Ui.dp(this, 7), 0, 0);
            head.addView(sub);
        }
        page.addView(head, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(Ui.sheetBg(this));
        page.addView(sheet, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        currentSheet = sheet;
        return page;
    }

    public LinearLayout sheetOf() { return currentSheet; }

    /** Status text that pages can set; each page shows its own chip, so setStatus updates them all. */
    private final java.util.ArrayList<TextView> statusChips = new java.util.ArrayList<TextView>();

    public void registerStatusChip(TextView t) {
        if (t == null || statusChips.contains(t)) return;
        statusChips.add(t);
        Lang.set(t, pill == null ? "غير متصل" : String.valueOf(pill.getText()));
    }

    // The approved tab order. Every index check goes through these, never through a literal.
    public static final int TAB_SCREEN = 0;
    public static final int TAB_CAMERA = 1;
    public static final int TAB_FILES = 2;
    public static final int TAB_CONTROL = 3;

    /** Which tab is on screen right now: pages that poll the PC only while they are open ask this. */
    public int currentTab() { return current; }
    public static final int TAB_SETTINGS = 4;

    private View buildDock() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(Ui.round(this, Ui.SHEET, 0, 0));
        bar.setPadding(0, Ui.dp(this, 7), 0, Ui.dp(this, 9));

        View hair = new View(this);
        hair.setBackgroundColor(Ui.DIVIDER);

        String[] labels = new String[]{"الشاشة", "الكاميرا", "الملفات", "التحكم", "الإعدادات"};
        int[] icons = new int[]{R.drawable.ic_tab_screen, R.drawable.ic_camera,
                R.drawable.ic_tab_files, R.drawable.ic_tab_control, R.drawable.ic_tab_settings};
        tabs = new LinearLayout[5];
        tabLabels = new TextView[5];
        tabIcons = new ImageView[5];
        for (int i = 0; i < 5; i++) {
            final int idx = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setPadding(0, Ui.dp(this, 4), 0, 0);

            ImageView ic = new ImageView(this);
            ic.setImageResource(icons[i]);
            ic.setColorFilter(Ui.TEXT3);
            ic.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(this, 23), Ui.dp(this, 23)));
            TextView lb = Ui.text(this, labels[i], 10, Ui.TEXT3, false);
            lb.setGravity(Gravity.CENTER);
            lb.setPadding(0, Ui.dp(this, 4), 0, 0);

            item.addView(ic);
            item.addView(lb);
            item.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { select(idx); }
            });
            bar.addView(item, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            tabs[i] = item;
            tabLabels[i] = lb;
            tabIcons[i] = ic;
        }
        dockRow = bar;
        dockHost = bar;

        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.addView(hair, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(this, 1))));
        wrap.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return wrap;
    }

    /** Colour every tab by whether it is the current one; the accent marks the active tab. */
    private void applyPill() {
        if (tabs == null) return;
        for (int i = 0; i < tabs.length; i++) {
            if (tabs[i] == null || tabLabels[i] == null || tabIcons[i] == null) continue;
            int c = i == current ? Ui.ACC_A : Ui.TEXT3;
            tabLabels[i].setTextColor(c);
            tabIcons[i].setColorFilter(c);
        }
    }

    private void updateGlass() {
        if (true) return; // the flat dock has nothing to blur
        if (Build.VERSION.SDK_INT < 26 || dockHost == null || dockHost.getVisibility() != View.VISIBLE) return;
        final int w = dockHost.getWidth();
        final int h = dockHost.getHeight();
        if (w <= 2 || h <= 2) return;
        final int[] loc = new int[2];
        dockHost.getLocationInWindow(loc);
        int bottom = loc[1];
        int srcH = Math.min(h, bottom);
        if (srcH <= 4) return;
        int top = Math.max(0, bottom - srcH);
        int div = Build.VERSION.SDK_INT >= 31 ? 4 : 10;
        int sw = Math.max(4, w / div);
        int sh = Math.max(3, srcH / div);
        final Bitmap small = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
        try {
            PixelCopy.request(getWindow(), new Rect(0, top, w, top + srcH), small,
                    new PixelCopy.OnPixelCopyFinishedListener() {
                        public void onPixelCopyFinished(int result) {
                            if (result != PixelCopy.SUCCESS) {
                                glass.setImageBitmap(null);
                                return;
                            }
                            Bitmap up = Bitmap.createScaledBitmap(small, w, h, true);
                            glass.setImageBitmap(up);
                            if (Build.VERSION.SDK_INT >= 31) {
                                try {
                                    glass.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(
                                            28f, 28f, android.graphics.Shader.TileMode.CLAMP));
                                } catch (Throwable ignored) {}
                            }
                        }
                    }, ui);
        } catch (Exception e) {
            glass.setImageBitmap(null);
        }
    }

    private void select(int idx) {
        int prev = current;
        current = idx;
        for (int i = 0; i < pages.length; i++) {
            pages[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
            tabs[i].setBackground(null);
        }
        // a short slide from the side the new tab came from; never blocks input
        if (idx != prev && pages[idx] != null && !isTestRun()) {
            View in = pages[idx];
            float from = Ui.dp(this, 34) * (idx > prev ? -1 : 1);
            in.setTranslationX(from);
            in.setAlpha(0.2f);
            in.animate().translationX(0f).alpha(1f).setDuration(170)
                    .setInterpolator(new DecelerateInterpolator(1.6f)).start();
        } else if (pages[idx] != null) {
            pages[idx].setAlpha(1f);
            pages[idx].setTranslationX(0f);
        }
        // the mirror is the hero of the Control tab too: move the live view there and back
        if (screenPage != null && controlPage != null) {
            if (idx == TAB_CONTROL) {
                controlPage.hero().removeAllViews();
                View m = screenPage.takeMirror();
                if (m != null) {
                    FrameLayout.LayoutParams mlp = new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, controlPage.mirrorBoxPx());
                    mlp.gravity = Gravity.TOP;
                    controlPage.hero().addView(m, 0, mlp);
                }
                controlPage.addPadOverlay();
            } else {
                controlPage.releaseHero();
                screenPage.giveMirrorBack();
            }
        }
        movePill(idx);
        refreshPictureGate();

        // the camera only runs while its tab is the one on screen
        if (cameraPage != null) {
            if (idx == TAB_CAMERA) cameraPage.open(); else cameraPage.close();
        }
        if (idx == TAB_SETTINGS) settingsPage.refresh();
        if (idx == TAB_FILES) filesPage.refreshAddress();
        setHeaderVisible(true);

        ui.postDelayed(new Runnable() {
            public void run() { updateGlass(); }
        }, 250);
    }

    private void movePill(final int idx) {
        applyPill();
    }

    /** The control gate needs to know whether a picture is on screen right now. */
    public void refreshPictureGate() {
        boolean onPictureTab = current == TAB_SCREEN || current == TAB_CONTROL;
        tabShowsPicture = onPictureTab && screenPage != null && screenPage.isLive();
        if (screenPage != null) screenPage.onPictureGateChanged();
    }

    public int[] dockSlotsForTest() {
        int[] out = new int[tabs == null ? 0 : tabs.length];
        for (int i = 0; i < out.length; i++) out[i] = tabs[i].getLeft();
        return out;
    }

    public void controlScrollEndForTest() {
        if (controlPage != null) controlPage.scrollToEndForTest();
    }

    public void settingsScrollEndForTest() {
        if (settingsPage != null) settingsPage.scrollToEndForTest();
    }

    public void dockFrameForTest(float x) {
        pillX = x;
        pillPlaced = true;
        applyPill();
    }

    public void setStatus(String text, boolean connected) {
        statusText = text;
        statusOn = connected;
        // «تبدأ المشاركة على طول»: one automatic start per connection, never a loop of intents
        if (connected) {
            if (!autoShareFired && prefs().getBoolean("auto_share", false) && !sharing) {
                autoShareFired = true;
                startScreenShare();
            }
        } else {
            autoShareFired = false;
        }
        if (pill == null) pill = Ui.text(this, text, 11, Ui.TEXT2, false);
        Lang.set(pill, text);
        for (int i = 0; i < statusChips.size(); i++) {
            TextView t = statusChips.get(i);
            Lang.set(t, text);
            // the design's chip is a pill in both states, not a bare line of text
            t.setTextColor(connected ? Ui.OK : Ui.TEXT2);
            t.setCompoundDrawables(null, null, Ui.dot(this, connected ? Ui.OK : Ui.TEXT3), null);
            t.setBackground(Ui.round(this, connected ? 0x1F3BC98A : 0x14FFFFFF,
                    connected ? 0x553BC98A : 0xFF2B2D31, 20));
            int px = Ui.dp(this, 10), py = Ui.dp(this, 5);
            t.setPadding(px, py, px, py);
        }
    }

    /** What the PC says about the share (its `share` field), or null until it has told us once.
     *  Information on screen only: it is not a gate, because the PC measures the wrong direction. */
    public static volatile Boolean pcShare = null;
    /** Did the PC answer at all, and how old does it say its newest frame is. The control gate is
     *  exactly these two: a connection, and a picture that is actually arriving. */
    /** The automatic connect runs once per app open, not on every return to the foreground. */
    private boolean discoveryChecked = false;
    /** «تبدأ المشاركة على طول» fires once per connection. */
    private boolean autoShareFired = false;
    public static volatile boolean sharing = false;

    public static volatile boolean pcReachable = true;
    public static volatile long pcFrameAgeMs = -1;
    /** The PC's own `control` flag (3.1.2): true when it will accept control commands. Null when
     *  the PC has not said, in which case the app falls back to connection plus a live picture. */
    public static volatile Boolean pcControl = null;
    public static volatile Boolean pcSwap = null;      // the PC says its left/right are swapped
    /** True only while the user is on a tab that actually shows the PC's picture. */
    public static volatile boolean tabShowsPicture = false;

    public String statusText() { return statusText == null ? "غير متصل" : statusText; }

    public boolean statusOn() { return statusOn; }

    private int statusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        int h = id > 0 ? getResources().getDimensionPixelSize(id) : Ui.dp(this, 24);
        return h + Ui.dp(this, 6);
    }

    public SharedPreferences prefs() { return prefs; }

    /** The one place to change the default connection mode shown on first run. */
    public static final String DEFAULT_KEEP_MODE = "saved";

    public String keepMode() {
        return prefs.getString("keep_mode", DEFAULT_KEEP_MODE);
    }

    /** dark | light | system. */
    public String themeMode() { return prefs.getString("theme", Ui.THEME_DARK); }

    public void setThemeMode(String mode) {
        prefs.edit().putString("theme", mode).apply();
        rebuildKeepingTab();
    }

    /** The keep-mode is a phone-side choice, nothing is posted: محفوظ keeps the code and the pair
     *  key and reconnects silently; كل مرة keeps only the address and asks for the code each time. */
    public void setKeepMode(String mode) {
        String before = keepMode();
        prefs.edit().putString("keep_mode", mode).apply();
        if ("session".equals(mode)) forgetCode();
        restyle();
        if ("saved".equals(mode) && !"saved".equals(before)) {
            String host = hostFromUrl(savedUrl());
            if (host.length() > 0 && screenPage != null
                    && Pairing.pairOf(prefs, host, portOf(savedUrl())).length() == 0
                    && codeOf(savedUrl()).length() == 0) {
                screenPage.promptForCodeOnce();
            }
        }
    }

    /** Forgets the saved PC completely: the address, the code and the pair key. Nothing is left to
     *  reconnect to, so الشاشة comes back as a first run and stays there. */
    public void forgetSavedPc() {
        String u = savedUrl();
        String host = hostFromUrl(u);
        // state first, screen second: nothing must be left that could reconnect
        if (host.length() > 0) Pairing.forget(prefs, host, portOf(u));
        prefs.edit().remove("last_url").apply();
        ControlSocket.stop();
        AudioStream.stop();
        if (screenPage != null) screenPage.closeMirror();
        rebuildKeepingTab();
    }

    /** كل مرة: the address stays, the code and the pair key go. */
    public void forgetCode() {
        String u = savedUrl();
        String host = hostFromUrl(u);
        if (host.length() == 0) return;
        int port = portOf(u);
        saveUrl("http://" + host + ":" + port + "/");
        Pairing.forget(prefs, host, port);
    }

    public int portOf(String u) {
        try {
            int q = android.net.Uri.parse(normalized(u)).getPort();
            if (q > 0) return q;
        } catch (Exception ignored) { }
        return 8731;
    }

    /** True under the screenshot rig, where modal dialogs would sit on top of the page. */
    static boolean isTestRun() {
        try { Class.forName("org.robolectric.RuntimeEnvironment"); return true; } catch (Throwable t) { return false; }
    }

    /** First run: asks the one question about how long the link should stay remembered. */
    private void askKeepModeOnce() {
        if (prefs.contains("keep_mode")) return;
        final android.app.AlertDialog d = new android.app.AlertDialog.Builder(this).create();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(this, 20), Ui.dp(this, 20), Ui.dp(this, 20), Ui.dp(this, 16));
        box.setBackground(Ui.round(this, Ui.CARD, Ui.STROKE, 20));
        box.setLayoutDirection(Ui.EN ? View.LAYOUT_DIRECTION_LTR : View.LAYOUT_DIRECTION_RTL);
        TextView t = Ui.text(this, "إزاي التليفون يفتكر الكمبيوتر؟", 17, Ui.TEXT, true);
        t.setGravity(Gravity.RIGHT);
        box.addView(t);
        TextView s = Ui.text(this, "محفوظ: يفتح على طول. مؤقت: كل مرة تمسح الكود من جديد.", 12, Ui.TEXT2, false);
        s.setGravity(Gravity.RIGHT);
        s.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 16));
        box.addView(s);
        TextView keep = Ui.text(this, "محفوظ", 14, Color.WHITE, true);
        keep.setGravity(Gravity.CENTER);
        keep.setBackground(Ui.primary(this, 14));
        keep.setPadding(0, Ui.dp(this, 13), 0, Ui.dp(this, 13));
        keep.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                prefs.edit().putString("keep_mode", "saved").apply();
                d.dismiss();
                restyle();
            }
        });
        box.addView(keep, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView temp = Ui.text(this, "مؤقت", 14, Ui.TEXT, false);
        temp.setGravity(Gravity.CENTER);
        temp.setBackground(Glass.card(this, 14));
        temp.setPadding(0, Ui.dp(this, 13), 0, Ui.dp(this, 13));
        temp.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                prefs.edit().putString("keep_mode", "session").apply();
                forgetCode();
                d.dismiss();
                restyle();
            }
        });
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.setMargins(0, Ui.dp(this, 8), 0, 0);
        box.addView(temp, tlp);
        d.setView(box);
        if (d.getWindow() != null) d.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
        d.setCancelable(false);
        d.show();
    }

    public void restyle() {
        rebuildKeepingTab();
    }

    public ScreenPage screenPageForTest() { return screenPage; }

    public void selectForTest(int idx) { select(idx); }

    /** The connect card's one-tap share lands on the Screen tab. */
    public void showTab(int idx) { select(idx); }

    /** A setting that needs the activity rebuilt keeps him on the tab he was on. Rebuilding used
     *  to drop him back on الشاشة, which is what made every settings control look like a back
     *  button. */
    private static int pendingTab = -1;
    public void rebuildKeepingTab() {
        pendingTab = currentTab();
        recreate();
    }

    public FilesPage filesPageForTest() { return filesPage; }

    public SettingsPage settingsPageForTest() { return settingsPage; }

    public CameraPage cameraPageForTest() { return cameraPage; }

    public ControlPage controlPageForTest() { return controlPage; }

    /** Fullscreen hides the header only. The tab bar stays: hiding it once left the app with no
     *  way back to any other tab, and no visible way to undo it. */
    public void setChromeVisible(boolean visible) {
        setHeaderVisible(visible);
        if (dockHost != null) {
            View p = (View) dockHost.getParent();
            if (p != null) p.setVisibility(View.VISIBLE);
        }
        View decor = getWindow().getDecorView();
        if (visible) {
            decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        } else {
            decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        }
    }

    public void setHeaderVisible(boolean visible) {
        if (headerView != null) headerView.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    public String savedUrl() {
        String u = prefs.getString("last_url", "");
        return u == null ? "" : u;
    }

    private long lastPairTry = 0;

    /** The PC can change its code from its own side. While the link is down, ask /pair for the
     *  current code (at most every 15s) and reconnect the moment it has moved. */
    /** The PC's answer when the request carried no code, or an old one. Its own words, so a new
     *  spelling from the PC side is caught here without another build. */
    public static boolean codeError(String msg) {
        if (msg == null) return false;
        String m = msg.toLowerCase(java.util.Locale.US);
        return m.contains("code required") || m.contains("wrong code") || m.contains("bad code")
                || m.contains("invalid code") || m.contains("no code") || m.contains("code mismatch")
                || m.contains("code expired");
    }

    public void maybeRefreshCode() { maybeRefreshCode(false); }

    /** {@code force} skips the 15s guard: a request that was refused for its code is proof that
     *  the code moved, so waiting buys nothing. */
    public void maybeRefreshCode(boolean force) {
        if (AutoLink.blocked(prefs)) return;   // he pressed «افصل»: nothing reconnects by itself
        final String u = savedUrl();
        final String host = hostFromUrl(u);
        if (host.length() == 0) return;
        int port = 8731;
        try {
            int q = android.net.Uri.parse(normalized(u)).getPort();
            if (q > 0) port = q;
        } catch (Exception ignored) { }
        final int fport = port;
        if (Pairing.pairOf(prefs, host, fport).length() == 0) return;
        long now = System.currentTimeMillis();
        if (!force && now - lastPairTry < 15000) return;
        lastPairTry = now;
        new Thread(new Runnable() {
            public void run() {
                final String code = Pairing.learnCode(prefs, host, fport);
                if (code == null || code.length() == 0) return;
                if (code.equals(codeOf(u))) return;
                final String url = "http://" + host + ":" + fport + "/" + code;
                runOnUiThread(new Runnable() {
                    public void run() {
                        boolean liveSession = (screenPage != null && screenPage.mirrorOpen())
                                || ScreenStreamService.streaming;
                        if (liveSession) {
                            // he wants a code change to log him out: nothing may keep streaming on
                            // the old code while the rest of the app already needs the new one
                            dropSessionForNewCode(host, fport);
                        } else {
                            // not connected: just move to the new code and carry on
                            reconnectWith(url);
                        }
                    }
                });
            }
        }, "pairrefresh").start();
    }

    /** The PC's code changed under a live session: close the stream and the mirror at once, drop
     *  the stale code, and leave the Screen tab asking for a connect — which re-pairs by itself. */
    public void dropSessionForNewCode(String host, int port) {
        // the address stays, the pair key stays (that is what re-pairs), the code goes
        saveUrl("http://" + host + ":" + port + "/");
        try {
            Intent svc = new Intent(this, ScreenStreamService.class);
            svc.setAction(ScreenStreamService.ACTION_STOP);
            startService(svc);
        } catch (Exception ignored) { }
        ControlSocket.stop();
        AudioStream.stop();
        if (screenPage != null) {
            screenPage.closeMirror();
            screenPage.promptForCodeOnce();
        }
        setStatus("الكود اتغيّر — اوصل تاني", false);
        Toast.makeText(this, Lang.t("الكود اتغيّر: قفلت المشاركة. اوصل تاني وهيدخل بالكود الجديد"), Toast.LENGTH_LONG).show();
    }

    /** The PC's code changed, so every open route is dead: point the app at the new link now. */
    public void reconnectWith(String url) {
        saveUrl(url);
        syncPc();
        // the link and the socket move; the mirror only follows if he already has it open
        if (screenPage != null) screenPage.relinkMirror(url);
        ControlSocket.start(pcBase(), this);
    }

    public void saveUrl(String u) {
        prefs.edit().putString("last_url", u).apply();
    }

    public static String normalized(String raw) {
        String u = raw == null ? "" : raw.trim();
        if (u.length() == 0) return "";
        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "http://" + u;
        return u;
    }

    public static String baseOf(String u) {
        String s = normalized(u);
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    /** The code that sits in the URL path, e.g. dea93c955a in http://ip:8731/dea93c955a */
    public static String codeOf(String u) {
        try {
            String p = android.net.Uri.parse(normalized(u)).getPath();
            if (p == null) return "";
            while (p.startsWith("/")) p = p.substring(1);
            while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
            // the code is the first segment of the path. A saved ".../<code>/view" used to make
            // the whole thing the code, which every request then carried and the PC refused.
            int slash = p.indexOf('/');
            if (slash > 0) p = p.substring(0, slash);
            return p;
        } catch (Exception e) {
            return "";
        }
    }

    /** The PC's link with its code, and it is the only link requests are built from: the saved
     *  URL when it has a code, otherwise the code the pairing store remembers for that PC. A
     *  request that goes out without the code is answered "code required" and the mirror dies. */
    public String pcBase() {
        String u = baseOf(savedUrl());
        if (u.length() < 8) return u;
        if (codeOf(u).length() > 0) return u;
        String host = hostFromUrl(u);
        if (host.length() == 0) return u;
        int port = portOf(u);
        String code = Pairing.codeOf(prefs, host, port);
        if (code == null || code.length() == 0) return u;
        return "http://" + host + ":" + port + "/" + code;
    }

    /** Keep the camera/mic door (Pc) pointed at the same link the rest of the app uses. */
    public void syncPc() {
        String b = pcBase();
        String code = codeOf(b);
        String host = hostFromUrl(b);
        String pair = host.length() == 0 ? "" : Pairing.pairOf(prefs, host, portOf(b));
        Pc.init(b, code, pair);
        // the PC never asks about the battery or the network: the phone pushes them
        PhoneInfo.start(this);
    }

    public static String hostFromUrl(String u) {
        try {
            String h = android.net.Uri.parse(u).getHost();
            if (h != null && h.length() > 0) return h;
        } catch (Exception ignored) {}
        return "";
    }

    public void startScreenShare() {
        try {
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE);
        } catch (Exception e) {
            Toast.makeText(this, Lang.t("مش قادر أبدأ المشاركة: ") + e, Toast.LENGTH_LONG).show();
        }
    }

    /** One tap, no question: a mis-tap on lock costs nothing. Over HTTP like every other command,
     *  so a dead control socket cannot make it silently do nothing. */
    public void lockPc() {
        power("lock", "الكمبيوتر مقفول", "الشاشة اتقفلت من التليفون، فمفيش صورة بتوصل دلوقتي.");
    }

    public void restartPc() {
        askThen("ريستارت الكمبيوتر", new Runnable() {
            public void run() {
                power("restart", "الكمبيوتر بيعمل ريستارت", "الصورة هتقطع لحد ما الكمبيوتر يرجع يفتح.");
            }
        });
    }

    public void shutdownPc() {
        askThen("إغلاق الكمبيوتر", new Runnable() {
            public void run() {
                power("shutdown", "الكمبيوتر بيتقفل", "الصورة هتقطع لحد ما تشغّله تاني.");
            }
        });
    }

    /** POST /power {"action":...}. The locked screen only goes up when the PC answered. */
    private void power(final String action, final String title, final String sub) {
        final String base = pcBase();
        if (base.length() < 8) {
            Toast.makeText(this, Lang.t("مفيش لينك محفوظ — افتح الشاشة الأول"), Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, Lang.t("بيبعت الأمر…"), Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            public void run() {
                boolean ok;
                String msg = "";
                try {
                    JSONObject o = new JSONObject();
                    o.put("action", action);
                    JSONObject r = Net.post(base, "/power", o);
                    ok = !r.has("ok") || r.optBoolean("ok", true);
                    if (!ok) msg = "الكمبيوتر رفض: " + r.optString("error", r.toString());
                } catch (Exception e) {
                    ok = false;
                    msg = "مش قادر أوصل: " + e.getMessage();
                }
                final String err = msg;
                final boolean fok = ok;
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (fok) {
                            if (controlPage != null) controlPage.reportCommand(title, false);
                            if (screenPage != null && screenPage.isLive()) screenPage.showLocked(title, sub);
                            else Toast.makeText(MainActivity.this, title, Toast.LENGTH_SHORT).show();
                        } else {
                            if (controlPage != null) controlPage.reportCommand(err, true);
                            Toast.makeText(MainActivity.this, err, Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        }, "power").start();
    }

    /** One short question with the action named, nothing else. */
    private void askThen(String action, final Runnable yes) {
        final android.app.AlertDialog d = new android.app.AlertDialog.Builder(this).create();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(this, 20), Ui.dp(this, 18), Ui.dp(this, 20), Ui.dp(this, 14));
        box.setBackground(Ui.round(this, Ui.CARD, Ui.STROKE, 20));
        box.setLayoutDirection(Ui.EN ? View.LAYOUT_DIRECTION_LTR : View.LAYOUT_DIRECTION_RTL);
        TextView q = Ui.text(this, "متأكد؟ " + action, 16, Ui.TEXT, true);
        q.setGravity(Gravity.CENTER);
        box.addView(q);
        TextView okBtn = Ui.text(this, action, 14, Color.WHITE, true);
        okBtn.setGravity(Gravity.CENTER);
        okBtn.setPadding(0, Ui.dp(this, 13), 0, Ui.dp(this, 13));
        okBtn.setBackground(Ui.round(this, 0x33FF5252, 0xFFFF5252, 14));
        okBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                d.dismiss();
                yes.run();
            }
        });
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        olp.setMargins(0, Ui.dp(this, 14), 0, 0);
        box.addView(okBtn, olp);
        TextView no = Ui.text(this, "لأ", 13, Ui.TEXT2, false);
        no.setGravity(Gravity.CENTER);
        no.setPadding(0, Ui.dp(this, 11), 0, Ui.dp(this, 11));
        no.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { d.dismiss(); }
        });
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.setMargins(0, Ui.dp(this, 6), 0, 0);
        box.addView(no, nlp);
        d.setView(box);
        if (d.getWindow() != null) d.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
        d.show();
    }

    public void stopScreenShare() {
        // tell the PC first, so it shows "closed" instead of freezing on the last frame
        final String base = pcBase();
        if (base.length() > 0) {
            new Thread(new Runnable() {
                public void run() {
                    try { Net.post(base, "/phone/clear", new JSONObject()); } catch (Exception ignored) { }
                }
            }).start();
        }
        Intent svc = new Intent(this, ScreenStreamService.class);
        svc.setAction(ScreenStreamService.ACTION_STOP);
        try {
            startService(svc);
        } catch (Exception e) {
            // the polite stop could not even be delivered: kill the service outright
            try { stopService(new Intent(this, ScreenStreamService.class)); } catch (Exception ignored) { }
        }
        setStatus("غير متصل", false);
        // the last frame must not stay painted on the phone after the share stops
        if (screenPage != null) screenPage.clearStaleFrame();
        // and if it is still alive after a moment, end it here: the intent may never have landed
        ui.postDelayed(new Runnable() {
            public void run() {
                if (!ScreenStreamService.streaming) return;
                try { stopService(new Intent(MainActivity.this, ScreenStreamService.class)); } catch (Exception ignored) { }
                ScreenStreamService.kill();
                if (screenPage != null) screenPage.clearStaleFrame();
                // one more look: if it survived both, say so instead of pretending
                ui.postDelayed(new Runnable() {
                    public void run() {
                        if (ScreenStreamService.streaming && controlPage != null) {
                            controlPage.reportCommand("البث لسه شغال — مش قادر أقفله", true);
                        }
                    }
                }, 900);
            }
        }, 700);
    }

    /** «إقفال المشاركة»: stop the phone's share and put الشاشة back to its opening state, but keep
     *  the session. The socket and the saved link stay live, so التحكم still drives the PC. */
    public void closeSession() {
        stopScreenShare();
        if (screenPage != null) screenPage.closeMirror();
    }

    /** «افصل»: drop the session and stop the automatic connect until he taps «اتوصل» himself. */
    public void disconnect() {
        AutoLink.setBlocked(prefs, true);
        closeSession();
        ControlSocket.stop();
        MainActivity.pcReachable = false;
        refreshPictureGate();
        if (screenPage != null) screenPage.showDisconnectedNote();
    }

    private Toast lastToast;

    /** One toast at a time: the new one replaces whatever is on screen. */
    void say(String msg, int length) {
        try { if (lastToast != null) lastToast.cancel(); } catch (Exception ignored) { }
        lastToast = Toast.makeText(this, msg, length);
        lastToast.show();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_SCAN) {
            if (res == RESULT_OK && data != null) {
                String u = data.getStringExtra("url");
                if (u != null && u.length() > 0) {
                    AutoLink.setBlocked(prefs, false);   // a scanned code is him asking again
                    screenPage.setUrlAndLoad(u);
                }
            }
            return;
        }
        if (req == FilesPage.REQ_PICK) {
            filesPage.onActivityResult(req, res, data);
            return;
        }
        if (req != REQ_CAPTURE) return;
        if (res != RESULT_OK || data == null) {
            // one toast at a time: a leftover cancel message must never sit under the card that
            // says the screen is being sent
            say("مشاركة الشاشة اتلغت — من غيرها التليفون مش بيبعت حاجة", Toast.LENGTH_SHORT);
            return;
        }
        // the link with its code, never the page URL: a code-less link makes the PC answer
        // "code required" and the mirror goes black
        String url = pcBase();
        if (url.length() > 7) saveUrl(url);
        Intent svc = new Intent(this, ScreenStreamService.class);
        svc.setAction(ScreenStreamService.ACTION_START);
        svc.putExtra("code", res);
        svc.putExtra("data", data);
        svc.putExtra("host", hostFromUrl(url));
        svc.putExtra("token", codeOf(url));
        svc.putExtra("port", 8732);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc); else startService(svc);
        setStatus("متصل", true);
        if (screenPage != null) screenPage.onShareConsent();
        say("بيبعت لـ " + hostFromUrl(url) + ":8732", Toast.LENGTH_SHORT);
    }
}
