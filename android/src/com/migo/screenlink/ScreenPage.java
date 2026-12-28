package com.migo.screenlink;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Handler;
import android.text.InputType;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebSettings;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

public class ScreenPage {
    /** Top of the sheet, in dp from the page root. The mirror box ends here: the PC page fits
     *  the frame to its own viewport, so the viewport must be the box the sheet leaves visible. */
    public static final int SHEET_TOP_DP = 236;

    private final MainActivity act;
    private final FrameLayout root;
    private final ScrollView startView;
    private final LinearLayout liveView;

    private EditText urlBox;
    private LinearLayout monRow;
    private LinearLayout mirrorDots;
    private View mirrorGhost;
    private FrameLayout mirrorInner;
    private int monCount = 1;
    private int monIndex = 1;
    private FrameLayout streamFrame;
    private FrameLayout pageRoot;
    private FrameLayout hero;
    private TextView statusChip;
    private TextView monLabel;
    /** What the PC says it is actually capturing, when that is not what he picked. */
    private TextView monNote;
    private TextView heroName, heroAddr, heroPill;
    /** The one line under the hero button: «لقيت ...», «بوصل...», or why it did not connect. */
    private TextView heroNote;
    /** An automatic connect is in flight: the PC has not answered yet. */
    private boolean autoTrying = false;
    private int autoFails = 0;
    private String autoName = "";
    private String autoUrl = null;
    /** «ابعت شاشة التليفون للكمبيوتر»: the one-tap share from the connect card. */
    private TextView shareToPcBtn;
    /** Sending the phone's screen with no mirror on it: the share button on the connect card. */
    private LinearLayout sendOnlyView;
    private TextView sendName, sendAddr;
    private boolean sendOnly = false;
    private long shareStartedAt = 0;
    /** Which line the hero note is showing: 0 default, 1 found, 2 busy, 3 error, 4 disconnected. */
    private int noteKind = 0;
    private static final String HERO_NOTE = "بيتلقى لوحده على نفس الشبكة، من غير أي حاجة";
    private static final String HERO_NO_PC = "محتاج الكمبيوتر يبان على نفس الشبكة الأول";
    private LinearLayout lockedView;
    private TextView lockedTitle;
    private TextView lockedSub;
    private LinearLayout pcList;
    private final TextView liveUrl;
    private TextView mirrorUrl;
    private final TextView resPill;
    private final TextView fpsPill;
    private TextView audioStateView;
    private TextView sendLabel;
    private View sendView;
    private boolean sendOn = false;
    private TextView localMute;
    private TextView audioDetailView;
    private final Handler fpsHandler = new Handler(android.os.Looper.getMainLooper());
    private final Runnable fpsTick = new Runnable() {
        public void run() {
            updateFps();
            fpsHandler.postDelayed(this, 500);
        }
    };
    private final TextView connPill;
    /** The mark on the picture when the stream behind it is not live. The app cannot see the
     *  WebView's frames, so this is driven by the one thing it can check: what the PC says about
     *  its own stream. A stopped stream or an unreachable PC must not look live. */
    private TextView staleChip;
    private TextView fsExit;      // the way out of fullscreen, always in sight
    private boolean statusOk = true;
    private int statusFails = 0;
    /** How old the PC says its newest frame is, in ms, or -1 when this PC build does not say.
     *  Computed on the PC on purpose: the two machines' clocks are not in step. */
    private long frameAgeMs = -1;
    /** The last size the PC reported, so the chip can be blanked while the picture is stale and
     *  put back the moment it is live again, without waiting for the next answer. */
    private String lastSize = "960 × 2080";
    /** Older than this and the picture is called stale. The PC's keepalive re-pushes an unchanged
     *  picture every 5s, so a healthy still desktop climbs to about 5.0-5.2s and drops back; the PC
     *  side puts the danger edge at ~5500 and the first honest value at 7000. Two seconds late beats
     *  a mark that cries wolf on a good stream. */
    private static final long STALE_AGE_MS = 7000;
    /** The sheet and the mirror box share one top edge; hiding the strip moves both down. */
    private FrameLayout.LayoutParams sheetLp;
    private android.view.ViewGroup topStrip;
    private TextView tiltLine;
    private WebView web;
    private boolean live;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable statusTick = new Runnable() {
        public void run() {
            if (live) pollStatus();
            ui.postDelayed(this, 2500);
        }
    };

    public ScreenPage(MainActivity a) {
        act = a;
        root = new FrameLayout(a);

        // ---------------- start screen ----------------
        startView = new ScrollView(a);
        startView.setFillViewport(true);
        startView.setBackgroundColor(Ui.BG_TOP);
        LinearLayout s = new LinearLayout(a);
        s.setOrientation(LinearLayout.VERTICAL);
        s.setPadding(Ui.dp(a, 16), Ui.dp(a, 10), Ui.dp(a, 16), Ui.dp(a, 20));

        // logo + name
        LinearLayout logoBox = new LinearLayout(a);
        logoBox.setGravity(Gravity.CENTER);
        logoBox.setBackground(Ui.solid(a, Ui.ACC_A, 16));
        ImageView logoIc = new ImageView(a);
        logoIc.setImageResource(R.drawable.ic_tab_screen);
        logoIc.setColorFilter(Ui.PRIMARY_INK);
        logoBox.addView(logoIc, new LinearLayout.LayoutParams(Ui.dp(a, 26), Ui.dp(a, 26)));
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(Ui.dp(a, 54), Ui.dp(a, 54));
        logoLp.gravity = Gravity.CENTER_HORIZONTAL;
        s.addView(logoBox, logoLp);

        TextView appName = Ui.text(a, "ScreenLink", 26, Ui.TEXT, true);
        appName.setGravity(Gravity.CENTER);
        appName.setPadding(0, Ui.dp(a, 12), 0, 0);
        s.addView(appName);
        TextView appSub = Ui.text(a, "شاشة التليفون على الكمبيوتر", 12, Ui.TEXT3, false);
        appSub.setGravity(Gravity.CENTER);
        appSub.setPadding(0, Ui.dp(a, 6), 0, Ui.dp(a, 18));
        s.addView(appSub);

        // ---- hero: the PC found on the network ----
        LinearLayout heroCard = new LinearLayout(a);
        heroCard.setOrientation(LinearLayout.VERTICAL);
        heroCard.setPadding(Ui.dp(a, 16), Ui.dp(a, 14), Ui.dp(a, 16), Ui.dp(a, 18));
        heroCard.setBackground(Ui.solid(a, Ui.CARD, 20));

        LinearLayout heroTop = new LinearLayout(a);
        heroTop.setOrientation(LinearLayout.HORIZONTAL);
        heroTop.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout foundRow = new LinearLayout(a);
        foundRow.setOrientation(LinearLayout.HORIZONTAL);
        foundRow.setGravity(Gravity.CENTER_VERTICAL);
        ImageView linkIc = new ImageView(a);
        linkIc.setImageResource(R.drawable.ic_link2);
        linkIc.setColorFilter(Ui.ACC_A);
        foundRow.addView(linkIc, new LinearLayout.LayoutParams(Ui.dp(a, 13), Ui.dp(a, 13)));
        TextView foundText = Ui.text(a, "اتلقى لوحده", 11, Ui.TEXT3, false);
        foundText.setPadding(Ui.dp(a, 5), 0, 0, 0);
        foundRow.addView(foundText);
        heroTop.addView(foundRow, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        heroPill = Ui.text(a, "بيدوّر…", 11, Ui.ACC_INK, false);
        heroPill.setGravity(Gravity.CENTER);
        heroPill.setPadding(Ui.dp(a, 10), Ui.dp(a, 5), Ui.dp(a, 10), Ui.dp(a, 5));
        heroPill.setBackground(Ui.round(a, Ui.ACC_SOFT, Ui.ACC_A, 20));
        heroTop.addView(heroPill);
        heroCard.addView(heroTop);

        LinearLayout heroArt = new LinearLayout(a);
        heroArt.setGravity(Gravity.CENTER);
        heroArt.setBackground(Ui.solid(a, Ui.CARD2, 26));
        ImageView heroIc = new ImageView(a);
        heroIc.setImageResource(R.drawable.ic_tab_screen);
        heroIc.setColorFilter(Ui.ACC_A);
        heroArt.addView(heroIc, new LinearLayout.LayoutParams(Ui.dp(a, 44), Ui.dp(a, 44)));
        LinearLayout.LayoutParams artLp = new LinearLayout.LayoutParams(Ui.dp(a, 112), Ui.dp(a, 112));
        artLp.gravity = Gravity.CENTER_HORIZONTAL;
        artLp.setMargins(0, Ui.dp(a, 16), 0, 0);
        heroCard.addView(heroArt, artLp);

        heroName = Ui.text(a, "بندوّر…", 20, Ui.TEXT, true);
        heroName.setGravity(Gravity.CENTER);
        heroName.setPadding(0, Ui.dp(a, 14), 0, 0);
        heroCard.addView(heroName);
        heroAddr = Ui.text(a, "—", 13, Ui.TEXT3, false);
        heroAddr.setGravity(Gravity.CENTER);
        heroAddr.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        heroAddr.setPadding(0, Ui.dp(a, 6), 0, 0);
        heroCard.addView(heroAddr);

        // the two directions are named for what they do: this one only shows the PC on the phone
        TextView connect = Ui.primaryBtn(a, "شوف شاشة الكمبيوتر", R.drawable.ic_link2);
        connect.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                AutoLink.setBlocked(act.prefs(), false);   // he asked for the mirror himself
                java.util.List<Discovery.Pc> pcs = Discovery.list();
                if (!pcs.isEmpty()) { pickPc(pcs.get(0)); return; }
                String u = act.savedUrl();
                if (u != null && u.length() > 7) { connectSaved(u); return; }
                Toast.makeText(a, Lang.t("مفيش كمبيوتر ظاهر — اكتب الكود تحت"), Toast.LENGTH_SHORT).show();
            }
        });
        LinearLayout.LayoutParams conLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        conLp.setMargins(0, Ui.dp(a, 16), 0, 0);
        heroCard.addView(connect, conLp);

        // one tap: join this PC and start sending the phone's screen, no trip to the Screen tab first
        buildConnectActions(a, heroCard, connect);

        heroNote = Ui.text(a, HERO_NOTE, 10, Ui.TEXT3, false);
        heroNote.setGravity(Gravity.CENTER);
        heroNote.setPadding(0, Ui.dp(a, 10), 0, 0);
        heroCard.addView(heroNote);
        s.addView(heroCard, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---- or ----
        LinearLayout orRow = new LinearLayout(a);
        orRow.setOrientation(LinearLayout.HORIZONTAL);
        orRow.setGravity(Gravity.CENTER_VERTICAL);
        orRow.setPadding(0, Ui.dp(a, 14), 0, Ui.dp(a, 6));
        View orLine1 = new View(a);
        orLine1.setBackgroundColor(Ui.DIVIDER);
        orRow.addView(orLine1, new LinearLayout.LayoutParams(0, 1, 1f));
        TextView orText = Ui.text(a, "أو", 11, Ui.TEXT3, false);
        orText.setPadding(Ui.dp(a, 12), 0, Ui.dp(a, 12), 0);
        orRow.addView(orText);
        View orLine2 = new View(a);
        orLine2.setBackgroundColor(Ui.DIVIDER);
        orRow.addView(orLine2, new LinearLayout.LayoutParams(0, 1, 1f));
        s.addView(orRow);

        // ---- code entry ----
        s.addView(Ui.sectionLabel(a, "اتوصل بكود"));
        LinearLayout codeRow = new LinearLayout(a);
        codeRow.setOrientation(LinearLayout.HORIZONTAL);
        codeRow.setGravity(Gravity.CENTER_VERTICAL);

        urlBox = new EditText(a);
        Lang.hint(urlBox, "الكود اللي على الكمبيوتر");
        urlBox.setTextSize(13);
        urlBox.setTextColor(Ui.TEXT);
        urlBox.setHintTextColor(Ui.TEXT3);
        urlBox.setSingleLine(true);
        urlBox.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        urlBox.setTextDirection(View.TEXT_DIRECTION_LTR);
        urlBox.setBackground(null);
        urlBox.setPadding(Ui.dp(a, 14), 0, Ui.dp(a, 4), 0);
        String savedNow = act.savedUrl();
        if (savedNow != null && savedNow.length() > 7) urlBox.setText(savedNow);

        LinearLayout urlWrap = new LinearLayout(a);
        urlWrap.setOrientation(LinearLayout.HORIZONTAL);
        urlWrap.setGravity(Gravity.CENTER_VERTICAL);
        urlWrap.setBackground(Ui.round(a, Ui.INPUT, Ui.STROKE, 12));
        urlWrap.addView(urlBox, new LinearLayout.LayoutParams(0, Ui.dp(a, 48), 1f));
        ImageButton pasteIn = new ImageButton(a);
        pasteIn.setImageResource(R.drawable.ic_paste);
        pasteIn.setBackground(null);
        pasteIn.setColorFilter(Ui.TEXT2);
        pasteIn.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        pasteIn.setPadding(Ui.dp(a, 9), Ui.dp(a, 9), Ui.dp(a, 9), Ui.dp(a, 9));
        pasteIn.setContentDescription("لصق");
        pasteIn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                try {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager) a.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                    CharSequence t = cm == null || cm.getPrimaryClip() == null || cm.getPrimaryClip().getItemCount() == 0
                            ? null : cm.getPrimaryClip().getItemAt(0).coerceToText(a);
                    if (t == null || t.length() == 0) {
                        Toast.makeText(a, Lang.t("مفيش حاجة في الكليبورد"), Toast.LENGTH_SHORT).show();
                        return;
                    }
                    urlBox.setText(t.toString().trim());
                    urlBox.setSelection(urlBox.getText().length());
                } catch (Exception e) {
                    Toast.makeText(a, Lang.t("اللصق فشل: ") + e, Toast.LENGTH_SHORT).show();
                }
            }
        });
        LinearLayout.LayoutParams pinLp = new LinearLayout.LayoutParams(Ui.dp(a, 40), Ui.dp(a, 40));
        pinLp.setMarginEnd(Ui.dp(a, 5));
        urlWrap.addView(pasteIn, pinLp);
        codeRow.addView(urlWrap, new LinearLayout.LayoutParams(0, Ui.dp(a, 48), 1f));

        TextView goBtn = Ui.text(a, "", 13, Ui.PRIMARY_INK, true);
        goBtn.setGravity(Gravity.CENTER);
        goBtn.setBackground(Ui.solid(a, Ui.ACC_A, 12));
        goBtn.setCompoundDrawablesRelativeWithIntrinsicBounds(0, R.drawable.ic_link2, 0, 0);
        goBtn.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(Ui.PRIMARY_INK));
        goBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String u = urlBox.getText() == null ? "" : urlBox.getText().toString().trim();
                if (u.length() < 8) {
                    Toast.makeText(a, Lang.t("اكتب أو امسح لينك الكمبيوتر الأول"), Toast.LENGTH_SHORT).show();
                    return;
                }
                AutoLink.setBlocked(a.prefs(), false);     // a code he typed is him asking again
                setUrlAndLoad(u);
            }
        });
        LinearLayout.LayoutParams goLp = new LinearLayout.LayoutParams(Ui.dp(a, 48), Ui.dp(a, 48));
        goLp.setMarginStart(Ui.dp(a, 8));
        codeRow.addView(goBtn, goLp);
        s.addView(codeRow);

        TextView scanBtn = Ui.secondaryBtn(a, "امسح الكود بالكاميرا", R.drawable.ic_qr);
        scanBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                act.startActivityForResult(new Intent(act, ScanActivity.class), MainActivity.REQ_SCAN);
            }
        });
        LinearLayout.LayoutParams scanLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scanLp.setMargins(0, Ui.dp(a, 8), 0, 0);
        s.addView(scanBtn, scanLp);

        // ---- saved device ----
        String savedHost = MainActivity.hostFromUrl(act.savedUrl());
        if (savedHost.length() > 0) {
            s.addView(Ui.sectionLabel(a, "محفوظ عندك"));
            LinearLayout savedRow = new LinearLayout(a);
            savedRow.setOrientation(LinearLayout.HORIZONTAL);
            savedRow.setGravity(Gravity.CENTER_VERTICAL);
            savedRow.setPadding(Ui.dp(a, 12), Ui.dp(a, 12), Ui.dp(a, 12), Ui.dp(a, 12));
            savedRow.setBackground(Ui.solid(a, Ui.CARD, 14));
            LinearLayout box = new LinearLayout(a);
            box.setGravity(Gravity.CENTER);
            box.setBackground(Ui.solid(a, Ui.CARD2, 10));
            ImageView mon = new ImageView(a);
            mon.setImageResource(R.drawable.ic_tab_screen);
            mon.setColorFilter(Ui.TEXT2);
            box.addView(mon, new LinearLayout.LayoutParams(Ui.dp(a, 16), Ui.dp(a, 16)));
            savedRow.addView(box, new LinearLayout.LayoutParams(Ui.dp(a, 34), Ui.dp(a, 34)));
            LinearLayout savedTexts = new LinearLayout(a);
            savedTexts.setOrientation(LinearLayout.VERTICAL);
            savedTexts.setPadding(Ui.dp(a, 10), 0, 0, 0);
            TextView savedName = Ui.text(a, savedHost, 13, Ui.TEXT, true);
            savedName.setGravity(Gravity.RIGHT);
            savedTexts.addView(savedName);
            TextView savedNote = Ui.text(a, "بيتوصل من غير كود", 10, Ui.TEXT3, false);
            savedNote.setGravity(Gravity.RIGHT);
            savedNote.setPadding(0, Ui.dp(a, 3), 0, 0);
            savedTexts.addView(savedNote);
            savedRow.addView(savedTexts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView savedPill = Ui.text(a, "محفوظ", 10, Ui.ACC_INK, false);
            savedPill.setPadding(Ui.dp(a, 9), Ui.dp(a, 4), Ui.dp(a, 9), Ui.dp(a, 4));
            savedPill.setBackground(Ui.round(a, Ui.ACC_SOFT, Ui.ACC_A, 16));
            savedRow.addView(savedPill);
            savedRow.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    AutoLink.setBlocked(act.prefs(), false);   // he tapped the saved PC
                    String u = act.savedUrl();
                    if (u != null && u.length() > 7) connectSaved(u);
                }
            });
            Ui.press(savedRow);
            s.addView(savedRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        // every other PC found on the network, so a second machine is still reachable
        pcList = new LinearLayout(a);
        pcList.setOrientation(LinearLayout.VERTICAL);
        s.addView(pcList);

        refreshPcList();

        TextView footNote = Ui.text(a, "الكمبيوتر لازم يكون فاتح البرنامج على نفس الواي فاي", 10, Ui.TEXT3, false);
        footNote.setGravity(Gravity.CENTER);
        footNote.setPadding(0, Ui.dp(a, 16), 0, 0);
        s.addView(footNote);

        startView.addView(s);
        root.addView(startView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ---------------- live screen ----------------
        liveView = new LinearLayout(a);
        liveView.setOrientation(LinearLayout.VERTICAL);
        liveView.setPadding(0, 0, 0, Ui.dp(a, 10));

        LinearLayout pills = new LinearLayout(a);
        pills.setOrientation(LinearLayout.HORIZONTAL);
        pills.setGravity(Gravity.CENTER_VERTICAL);
        pills.setPadding(Ui.dp(a, 10), Ui.dp(a, 14), Ui.dp(a, 10), 0);
        resPill = pill(a, "960 × 2080", Ui.TEXT2);
        connPill = pill(a, "متصل", Ui.TEXT);
        pills.addView(connPill, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        pills.addView(new View(a), new LinearLayout.LayoutParams(0, 1, 1f));
        pills.addView(resPill, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        fpsPill = Ui.text(a, "متوقف", 12, Ui.TEXT2, true);
        fpsPill.setGravity(Gravity.CENTER);
        fpsPill.setPadding(Ui.dp(a, 12), Ui.dp(a, 6), Ui.dp(a, 12), Ui.dp(a, 6));
        fpsPill.setBackground(Ui.round(a, Ui.CHIP_FILL, Ui.CHIP_STROKE, 20));
        LinearLayout.LayoutParams fpsLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fpsLp.setMargins(Ui.dp(a, 8), 0, 0, 0);
        pills.addView(fpsPill, fpsLp);
        // keeps the pills clear of the strip toggle pinned at the left edge
        pills.addView(new View(a), new LinearLayout.LayoutParams(Ui.dp(a, 42), 1));
        fpsHandler.postDelayed(fpsTick, 500);

        FrameLayout frame = new FrameLayout(a);
        streamFrame = frame;
        // transparent while there is no picture, so the design's grey placeholder shows through;
        // it goes black the moment a real frame is drawn
        frame.setBackgroundColor(Color.TRANSPARENT);
        frame.setClipToOutline(false);
        web = new WebView(a);
        setupWeb(web);
        FrameLayout inner = new FrameLayout(a);
        mirrorInner = inner;
        // transparent until a real frame is drawn, so the design's grey placeholder shows through
        inner.setBackgroundColor(Color.TRANSPARENT);
        inner.setClipToOutline(true);
        frame.addView(inner, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        inner.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        FrameLayout.LayoutParams ovl = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ovl.gravity = Gravity.TOP;
        // the overlay belongs to the picture, not to the top of the page
        ovl.topMargin = Ui.dp(a, 56);
        LinearLayout topStack = new LinearLayout(a);
        topStack.setOrientation(LinearLayout.VERTICAL);
        topStack.addView(pills, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout audioBox = new LinearLayout(a);
        audioBox.setOrientation(LinearLayout.VERTICAL);
        audioBox.setPadding(Ui.dp(a, 10), Ui.dp(a, 6), Ui.dp(a, 10), Ui.dp(a, 6));
        audioBox.setBackground(Ui.round(a, Ui.CHIP_FILL, Ui.CHIP_STROKE, 16));
        audioStateView = Ui.text(a, "صوت: —", 11, Ui.TEXT2, true);
        audioStateView.setMaxLines(1);
        audioStateView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        audioDetailView = Ui.text(a, "", 9, Ui.TEXT2, false);
        audioDetailView.setVisibility(View.GONE);
        audioBox.addView(audioStateView);
        audioBox.addView(audioDetailView);
        localMute = Ui.text(a, "كتم الصوت على التليفون", 10, Ui.TEXT2, true);
        localMute.setPadding(0, Ui.dp(a, 4), 0, 0);
        localMute.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                AudioStream.setMuted(!AudioStream.muted);
                updateAudioState();
            }
        });
        audioBox.addView(localMute);
        LinearLayout audioRow = new LinearLayout(a);
        audioRow.setOrientation(LinearLayout.HORIZONTAL);
        audioRow.setPadding(Ui.dp(a, 10), Ui.dp(a, 6), Ui.dp(a, 10), 0);
        audioRow.addView(audioBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams audioLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        audioLp.topMargin = Ui.dp(a, 6);
        topStack.addView(audioRow, audioLp);

        inner.addView(topStack, ovl);

        // hide the whole top strip and bring it back: a labelled pill, because a bare chevron
        // in the corner was missed twice
        final TextView stripBtn = Ui.text(a, "إخفاء", 11, Ui.TEXT, true);
        stripBtn.setGravity(Gravity.CENTER);
        stripBtn.setPadding(Ui.dp(a, 10), Ui.dp(a, 8), Ui.dp(a, 10), Ui.dp(a, 8));
        stripBtn.setCompoundDrawablePadding(Ui.dp(a, 4));
        stripBtn.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_chevron_up, 0, 0, 0);
        // hidden every time the tab opens: he asked for the picture first and the strip on demand
        boolean hidden = true;
        topStack.setVisibility(hidden ? View.GONE : View.VISIBLE);
        stripBtn.setBackground(Ui.round(a, Ui.CHIP_FILL, 0x99FFFFFF, 12));
        stripBtn.setText(hidden ? "إظهار" : "إخفاء");
        stripBtn.setCompoundDrawablesWithIntrinsicBounds(
                hidden ? R.drawable.ic_chevron_down : R.drawable.ic_chevron_up, 0, 0, 0);
        stripBtn.setContentDescription("إخفاء الشريط العلوي");
        stripBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                boolean nowHidden = topStack.getVisibility() == View.VISIBLE;
                int stripPx = topStack.getHeight();
                topStack.setVisibility(nowHidden ? View.GONE : View.VISIBLE);
                applyStripState(nowHidden, stripPx);
                stripBtn.setText(nowHidden ? "إظهار" : "إخفاء");
                stripBtn.setCompoundDrawablesWithIntrinsicBounds(
                        nowHidden ? R.drawable.ic_chevron_down : R.drawable.ic_chevron_up, 0, 0, 0);
            }
        });
        topStrip = topStack;
        topStack.setVisibility(hidden ? View.GONE : View.VISIBLE);
        inner.post(new Runnable() {
            public void run() { applyStripState(topStack.getVisibility() == View.GONE, 0); }
        });
        FrameLayout.LayoutParams sblp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(a, 34));
        sblp.gravity = Gravity.TOP | Gravity.END;
        sblp.setMargins(0, Ui.dp(a, 66), Ui.dp(a, 10), 0);   // below the header row, on the picture
        inner.addView(stripBtn, sblp);

        // the picture's own mark: a quiet chip at the bottom of the mirror, never a blank screen
        staleChip = pill(a, "مفيش صورة", Ui.TEXT);
        staleChip.setTextSize(12);
        staleChip.setClickable(false);
        staleChip.setFocusable(false);
        staleChip.setCompoundDrawablesWithIntrinsicBounds(null, null, Ui.dot(a, Ui.TEXT3), null);
        staleChip.setCompoundDrawablePadding(Ui.dp(a, 6));
        staleChip.setVisibility(View.GONE);
        FrameLayout.LayoutParams stlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stlp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        stlp.setMargins(0, 0, 0, Ui.dp(a, 14));
        inner.addView(staleChip, stlp);

        // fullscreen keeps the tab bar now; this pill is the one-click way back out of it
        fsExit = pill(a, "خروج من ملء الشاشة", Ui.TEXT);
        fsExit.setTextSize(12);
        fsExit.setVisibility(View.GONE);
        fsExit.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { toggleFullscreen(); }
        });
        FrameLayout.LayoutParams fslp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fslp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        fslp.setMargins(0, Ui.dp(a, 12), 0, 0);
        inner.addView(fsExit, fslp);
        LinearLayout mediaRow = new LinearLayout(a);
        mediaRow.setOrientation(LinearLayout.HORIZONTAL);
        mediaRow.setPadding(Ui.dp(a, 12), 0, Ui.dp(a, 12), 0);
        mediaRow.addView(frame, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        LinearLayout.LayoutParams railLp = new LinearLayout.LayoutParams(Ui.dp(a, 58), ViewGroup.LayoutParams.MATCH_PARENT);
        railLp.setMarginStart(Ui.dp(a, 10));
        mediaRow.addView(buildRail(), railLp);
        liveView.addView(mediaRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        monRow = new LinearLayout(a);
        monRow.setOrientation(LinearLayout.HORIZONTAL);
        monRow.setPadding(Ui.dp(a, 4), Ui.dp(a, 4), Ui.dp(a, 4), Ui.dp(a, 4));
        monRow.setBackground(Ui.solid(a, Ui.CARD2, 14));
        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        segLp.setMargins(Ui.dp(a, 12), Ui.dp(a, 12), Ui.dp(a, 12), 0);
        liveView.addView(monRow, segLp);
        buildMonChips();

        LinearLayout linkCard = Ui.card(a);
        linkCard.setBackground(Glass.card(a, 22));
        linkCard.setPadding(Ui.dp(a, 14), Ui.dp(a, 14), Ui.dp(a, 14), Ui.dp(a, 14));
        LinearLayout titleRow = new LinearLayout(a);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView lkTitle = Ui.text(a, "لينك الكمبيوتر", 13, Ui.TEXT, true);
        lkTitle.setMaxLines(1);
        lkTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        // the title keeps its own width and a gap: with a weight it took the spare space and the
        // English text sat hard against «Disconnect». The spacer at the end takes the spare now.
        LinearLayout.LayoutParams lkLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lkLp.setMarginEnd(Ui.dp(a, 12));
        titleRow.addView(lkTitle, lkLp);
        TextView change = Ui.text(a, "تغيير", 12, Ui.ACC_B, true);
        change.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showStart(); }
        });
        // «افصل»: يقفل الوصل الحالي، ويمنع الوصل التلقائي لحد ما هو يدوس «اتوصل» بنفسه
        TextView cut = Ui.text(a, "افصل", 12, Ui.DANGER, true);
        LinearLayout.LayoutParams cutLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cutLp.setMarginEnd(Ui.dp(a, 16));
        cut.setLayoutParams(cutLp);
        cut.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { act.disconnect(); }
        });
        titleRow.addView(cut);
        titleRow.addView(change);
        View titleGap = new View(a);
        titleRow.addView(titleGap, new LinearLayout.LayoutParams(0, 1, 1f));
        linkCard.addView(titleRow);

        LinearLayout linkRow = new LinearLayout(a);
        linkRow.setOrientation(LinearLayout.HORIZONTAL);
        linkRow.setGravity(Gravity.CENTER_VERTICAL);
        linkRow.setPadding(0, Ui.dp(a, 8), 0, 0);

        LinearLayout field = new LinearLayout(a);
        field.setOrientation(LinearLayout.HORIZONTAL);
        field.setGravity(Gravity.CENTER_VERTICAL);
        field.setBackground(Ui.round(a, Ui.INPUT, Ui.STROKE, 14));
        field.setPadding(Ui.dp(a, 13), 0, Ui.dp(a, 13), 0);
        liveUrl = Ui.text(a, "—", 12, Ui.TEXT2, false);
        liveUrl.setPadding(Ui.dp(a, 7), 0, 0, 0);
        liveUrl.setMaxLines(1);
        liveUrl.setEllipsize(android.text.TextUtils.TruncateAt.END);
        field.addView(liveUrl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        linkRow.addView(field, new LinearLayout.LayoutParams(0, Ui.dp(a, 48), 1f));

        View copyBtn = glassBtn(R.drawable.ic_paste, new Runnable() {
            public void run() { pasteFromClipboard(); }
        });
        LinearLayout.LayoutParams c2lp = new LinearLayout.LayoutParams(Ui.dp(a, 48), Ui.dp(a, 48));
        c2lp.setMarginStart(Ui.dp(a, 8));
        linkRow.addView(copyBtn, c2lp);

        View qrBtn = glassBtn(R.drawable.ic_qr, new Runnable() {
            public void run() {
                act.startActivityForResult(new Intent(act, ScanActivity.class), MainActivity.REQ_SCAN);
            }
        });
        LinearLayout.LayoutParams q2lp = new LinearLayout.LayoutParams(Ui.dp(a, 48), Ui.dp(a, 48));
        q2lp.setMarginStart(Ui.dp(a, 8));
        linkRow.addView(qrBtn, q2lp);
        linkCard.addView(linkRow);
        LinearLayout bottom = new LinearLayout(a);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setPadding(Ui.dp(a, 12), Ui.dp(a, 12), Ui.dp(a, 12), 0);
        LinearLayout.LayoutParams lclp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lclp.setMargins(0, 0, 0, Ui.dp(a, 8));
        bottom.addView(linkCard, lclp);

        View send = iconAction(a, "ابعت شاشة التليفون", R.drawable.ic_phone, true, true);
        sendView = send;
        try { sendLabel = (TextView) ((android.view.ViewGroup) send).getChildAt(0); } catch (Exception ignored) { }
        send.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (ScreenStreamService.streaming) act.stopScreenShare();
                else act.startScreenShare();
            }
        });
        bottom.addView(send, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 52)));

        LinearLayout row3 = new LinearLayout(a);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        row3.setBackground(Ui.round(a, 0xFF111213, 0xFF242528, 16));
        row3.setPadding(Ui.dp(a, 6), Ui.dp(a, 6), Ui.dp(a, 6), Ui.dp(a, 6));
        View stop = actionBtn(a, "إقفال المشاركة", R.drawable.ic_power, Ui.DANGER);
        stop.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { act.stopScreenShare(); }   // the mirror is the other direction
        });
        View reload = actionBtn(a, "رجّع الصورة", R.drawable.ic_refresh, Ui.TEXT);
        reload.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { reloadMirror(); }
        });
        View quality = actionBtn(a, "الجودة", R.drawable.ic_quality, Ui.TEXT);
        quality.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { cycleQuality(); }
        });
        View[] acts = new View[]{stop, reload};
        for (int i = 0; i < acts.length; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(a, 56), 1f);
            if (i == 0) lp.setMargins(0, 0, Ui.dp(a, 4), 0);
            else lp.setMargins(Ui.dp(a, 4), 0, 0, 0);
            row3.addView(acts[i], lp);
        }
        bottom.addView(row3);
        liveView.addView(bottom);

        liveView.setVisibility(View.GONE);

        // ---- the redesign: the mirror is the hero, everything else lives on a sheet ----
        pageRoot = new FrameLayout(a);
        pageRoot.setBackgroundColor(Ui.BG_TOP);
        hero = new FrameLayout(a);
        hero.setBackgroundColor(Color.BLACK);
        pageRoot.addView(hero, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mediaRow.removeView(frame);
        // the mirror fills the visible box only; anything taller parks the picture behind the sheet
        FrameLayout.LayoutParams mirLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, SHEET_TOP_DP));
        mirLp.gravity = Gravity.TOP;
        mirLp.setMargins(Ui.dp(a, 10), Ui.dp(a, 10), Ui.dp(a, 10), 0);
        // the picture is a card in the design, not a full-bleed rectangle
        frame.setBackground(Ui.round(a, 0xFF000000, 0, 18));
        frame.setClipToOutline(true);
        hero.addView(frame, mirLp);

        // the pill over the picture: which computer this is, and the one tap that fills the screen
        LinearLayout pill = new LinearLayout(a);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setBackground(Ui.round(a, 0xE60B0C0D, 0, 18));
        pill.setPadding(Ui.dp(a, 12), Ui.dp(a, 5), Ui.dp(a, 5), Ui.dp(a, 5));
        mirrorUrl = Ui.text(a, "—", 11, Ui.TEXT2, false);
        mirrorUrl.setMaxLines(1);
        mirrorUrl.setEllipsize(android.text.TextUtils.TruncateAt.END);
        pill.addView(mirrorUrl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        View pillFs = Ui.iconBtn(a, R.drawable.ic_fullscreen, Ui.TEXT);
        pillFs.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { toggleFullscreen(); }
        });
        pill.addView(pillFs, new LinearLayout.LayoutParams(Ui.dp(a, 30), Ui.dp(a, 30)));
        FrameLayout.LayoutParams pillLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pillLp.gravity = Gravity.TOP;
        pillLp.setMargins(Ui.dp(a, 12), Ui.dp(a, 12), Ui.dp(a, 12), 0);
        hero.addView(pill, pillLp);

        // the design's empty mirror is a grey placeholder (two bars and a row of dots), not a black
        // hole. It sits under the picture and steps aside the moment a real frame arrives.
        mirrorGhost = buildMirrorGhost(a);
        FrameLayout.LayoutParams ghostLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        // the hero is the whole screen, so a centred placeholder would land behind the sheet:
        // it sits inside the mirror box at the top instead
        ghostLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        ghostLp.setMargins(Ui.dp(a, 40), Ui.dp(a, 96), Ui.dp(a, 40), 0);
        hero.addView(mirrorGhost, ghostLp);

        // the dots under the picture: one per monitor, plus «الاتنين». Same choice as the segment
        // on the sheet, so they are a second door to the same thing, not a decoration
        mirrorDots = new LinearLayout(a);
        mirrorDots.setOrientation(LinearLayout.HORIZONTAL);
        mirrorDots.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams dotsLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dotsLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        dotsLp.setMargins(0, 0, 0, Ui.dp(a, 12));
        hero.addView(mirrorDots, dotsLp);
        // the side rail's four buttons become one row on the sheet
        View rail = buildRail();
        if (rail instanceof LinearLayout) {
            LinearLayout rl = (LinearLayout) rail;
            rl.setOrientation(LinearLayout.HORIZONTAL);
            rl.setGravity(Gravity.CENTER);
            // the buttons were built for a vertical rail: their bottom margin pushed them up in a
            // row and left a gap under them, so each one gets a row-shaped box here
            for (int i = 0; i < rl.getChildCount(); i++) {
                View b = rl.getChildAt(i);
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(Ui.dp(a, 46), Ui.dp(a, 46));
                if (i > 0) blp.setMarginStart(Ui.dp(a, 9));
                b.setLayoutParams(blp);
            }
            rl.setPadding(0, 0, 0, 0);
        }
        mediaRow.removeAllViews();

        LinearLayout sheet = new LinearLayout(a);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(Ui.sheetBg(a));
        sheetLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        sheetLp.topMargin = Ui.dp(a, SHEET_TOP_DP);
        pageRoot.addView(sheet, sheetLp);

        ScrollView sheetScroll = new ScrollView(a);
        sheetScroll.setVerticalScrollBarEnabled(false);
        sheetScroll.setClipToPadding(false);
        LinearLayout sheetBody = new LinearLayout(a);
        sheetBody.setOrientation(LinearLayout.VERTICAL);
        sheetBody.setPadding(Ui.dp(a, 16), Ui.dp(a, 4), Ui.dp(a, 16), Ui.dp(a, 16));
        sheetScroll.addView(sheetBody, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sheet.addView(sheetScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout pageHead = new LinearLayout(a);
        pageHead.setOrientation(LinearLayout.HORIZONTAL);
        pageHead.setGravity(Gravity.CENTER_VERTICAL);
        pageHead.addView(Ui.title(a, "الشاشة", 19), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        statusChip = Ui.text(a, "غير متصل", 11, Ui.TEXT3, false);
        statusChip.setCompoundDrawablesWithIntrinsicBounds(null, null, Ui.dot(a, Ui.TEXT3), null);
        statusChip.setCompoundDrawablePadding(Ui.dp(a, 5));
        act.registerStatusChip(statusChip);
        pageHead.addView(statusChip);
        // the design puts the header, the four buttons and the «which screen» segment in one card
        LinearLayout topCard = Ui.card(a);
        topCard.setBackground(Glass.card(a, 20));
        topCard.setPadding(Ui.dp(a, 16), Ui.dp(a, 14), Ui.dp(a, 16), Ui.dp(a, 14));
        topCard.addView(pageHead);
        sheetBody.addView(topCard, cardLp(a, 0));

        LinearLayout hintRow = new LinearLayout(a);
        hintRow.setOrientation(LinearLayout.HORIZONTAL);
        hintRow.setGravity(Gravity.CENTER_VERTICAL);
        hintRow.setPadding(0, Ui.dp(a, 6), 0, Ui.dp(a, 2));
        ImageView rot = new ImageView(a);
        rot.setImageResource(R.drawable.ic_rotate);
        rot.setColorFilter(Ui.TEXT3);
        hintRow.addView(rot, new LinearLayout.LayoutParams(Ui.dp(a, 13), Ui.dp(a, 13)));
        TextView rotText = Ui.text(a, "لفّ التليفون بالعرض تبقى الشاشة كاملة", 11, Ui.TEXT3, false);
        rotText.setGravity(Gravity.RIGHT);
        rotText.setPadding(Ui.dp(a, 6), 0, 0, 0);
        hintRow.addView(rotText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        topCard.addView(hintRow);

        LinearLayout.LayoutParams railRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 46));
        railRowLp.setMargins(0, Ui.dp(a, 8), 0, Ui.dp(a, 2));
        topCard.addView(rail, railRowLp);
        monLabel = Ui.sectionLabel(a, "الشاشة اللي بتتبعت");
        monLabel.setVisibility(View.VISIBLE);
        monRow.setVisibility(View.VISIBLE);
        topCard.addView(monLabel);
        detach(monRow);
        topCard.addView(monRow);
        monNote = Ui.text(a, "", 11, Ui.ACC_INK, true);
        monNote.setGravity(Gravity.RIGHT);
        monNote.setPadding(0, Ui.dp(a, 6), 0, 0);
        monNote.setVisibility(View.GONE);
        sheetBody.addView(monNote);
        detach(bottom);
        sheetBody.addView(bottom, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        liveView.removeAllViews();
        detach(startView);
        pageRoot.addView(startView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        lockedView = new LinearLayout(a);
        lockedView.setOrientation(LinearLayout.VERTICAL);
        lockedView.setGravity(Gravity.CENTER);
        lockedView.setPadding(Ui.dp(a, 24), Ui.dp(a, 24), Ui.dp(a, 24), Ui.dp(a, 24));
        LinearLayout lockedCard = Ui.card(a);
        lockedCard.setBackground(Glass.card(a, 22));
        lockedCard.setGravity(Gravity.CENTER);
        lockedTitle = Ui.text(a, "الكمبيوتر مقفول", 18, Ui.TEXT, true);
        lockedTitle.setGravity(Gravity.CENTER);
        lockedCard.addView(lockedTitle);
        lockedSub = Ui.text(a, "الشاشة اتقفلت من التليفون، فمفيش صورة بتوصل دلوقتي.", 12, Ui.TEXT2, false);
        lockedSub.setGravity(Gravity.CENTER);
        lockedSub.setPadding(0, Ui.dp(a, 8), 0, Ui.dp(a, 16));
        lockedCard.addView(lockedSub);
        TextView back = Ui.text(a, "رجّع الاتصال", 13, Color.WHITE, true);
        back.setGravity(Gravity.CENTER);
        back.setPadding(0, Ui.dp(a, 12), 0, Ui.dp(a, 12));
        back.setBackground(Ui.primary(a, 16));
        back.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { resumeFromLock(); }
        });
        lockedCard.addView(back, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        lockedView.addView(lockedCard, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        lockedView.setVisibility(View.GONE);
        pageRoot.addView(lockedView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ---- sending only: the phone shows one state, not the PC's picture on top of it ----
        buildSendOnly(a);
        sendOnlyView.setVisibility(View.GONE);
        pageRoot.addView(sendOnlyView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        buildMonChips();     // the segment and the dots are part of the shape, not of a status reply
        refreshLast();
    }

    /** The screen he sees while the phone is sending: three shapes, chosen by Ui.SKIN. */
    private void buildSendOnly(Activity a) {
        int skin = Ui.SKIN;
        sendOnlyView = new LinearLayout(a);
        sendOnlyView.setOrientation(LinearLayout.VERTICAL);
        sendOnlyView.setGravity(Gravity.CENTER);
        sendOnlyView.setBackgroundColor(Ui.BG_TOP);
        sendOnlyView.setPadding(Ui.dp(a, skin == 2 ? 0 : 22), Ui.dp(a, 22), Ui.dp(a, skin == 2 ? 0 : 22), Ui.dp(a, 22));

        // the chosen shape (send-clean) is the only one built; the other drafts stay as methods, unused
        // ---- 1: today's screen, polished: same pieces, roomier, one radius ----
        LinearLayout card = Ui.card(a);
        card.setBackground(Glass.card(a, 24));
        card.setGravity(Gravity.CENTER);
        card.setPadding(Ui.dp(a, 22), Ui.dp(a, 28), Ui.dp(a, 22), Ui.dp(a, 22));

        LinearLayout pulseBox = new LinearLayout(a);
        pulseBox.setGravity(Gravity.CENTER);
        pulseBox.setBackground(Ui.solid(a, Ui.ACC_A, 38));
        ImageView pIc = new ImageView(a);
        pIc.setImageResource(R.drawable.ic_phone);
        pIc.setColorFilter(Ui.PRIMARY_INK);
        pulseBox.addView(pIc, new LinearLayout.LayoutParams(Ui.dp(a, 34), Ui.dp(a, 34)));
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(Ui.dp(a, 76), Ui.dp(a, 76));
        pbLp.gravity = Gravity.CENTER_HORIZONTAL;
        card.addView(pulseBox, pbLp);

        TextView sendTitle = Ui.text(a, "شاشتك بتتبعت", 24, Ui.TEXT, true);
        sendTitle.setGravity(Gravity.CENTER);
        sendTitle.setPadding(0, Ui.dp(a, 20), 0, 0);
        card.addView(sendTitle);

        sendName = Ui.text(a, "—", 17, Ui.ACC_A, true);
        sendName.setGravity(Gravity.CENTER);
        sendName.setTextDirection(View.TEXT_DIRECTION_LTR);
        sendName.setPadding(0, Ui.dp(a, 10), 0, 0);
        card.addView(sendName);

        sendAddr = Ui.text(a, "—", 12, Ui.TEXT3, false);
        sendAddr.setGravity(Gravity.CENTER);
        sendAddr.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        sendAddr.setPadding(0, Ui.dp(a, 6), 0, 0);
        card.addView(sendAddr);

        TextView sendLive = Ui.text(a, "بيبعت دلوقتي", 11, Ui.ACC_INK, true);
        sendLive.setGravity(Gravity.CENTER);
        sendLive.setPadding(Ui.dp(a, 14), Ui.dp(a, 6), Ui.dp(a, 14), Ui.dp(a, 6));
        sendLive.setBackground(Ui.round(a, Ui.ACC_SOFT, Ui.ACC_A, 20));
        LinearLayout.LayoutParams slLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slLp.gravity = Gravity.CENTER_HORIZONTAL;
        slLp.setMargins(0, Ui.dp(a, 16), 0, 0);
        card.addView(sendLive, slLp);

        TextView stopShare = Ui.secondaryBtn(a, "اقفل البث", R.drawable.ic_power);
        stopShare.setTextColor(Ui.DANGER);
        stopShare.setBackground(Ui.round(a, Ui.CARD2, Ui.STROKE, 16));
        stopShare.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                act.stopScreenShare();
                hideSendOnly();
            }
        });
        LinearLayout.LayoutParams stopLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stopLp.setMargins(0, Ui.dp(a, 24), 0, 0);
        card.addView(stopShare, stopLp);

        TextView seePc = Ui.secondaryBtn(a, "شوف شاشة الكمبيوتر كمان", R.drawable.ic_tab_screen);
        seePc.setBackground(Ui.round(a, Ui.CARD2, Ui.STROKE, 16));
        seePc.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String u = act.savedUrl();
                if (u != null && u.length() > 7) setUrlAndLoad(u);
            }
        });
        LinearLayout.LayoutParams seeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        seeLp.setMargins(0, Ui.dp(a, 10), 0, 0);
        card.addView(seePc, seeLp);

        sendOnlyView.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView sendFoot = Ui.text(a, "الاتجاهين مستقلين: البث شغال لوحده، والمرآة لوحدها.", 11, Ui.TEXT3, false);
        sendFoot.setGravity(Gravity.CENTER);
        sendFoot.setPadding(Ui.dp(a, 6), Ui.dp(a, 16), Ui.dp(a, 6), 0);
        sendOnlyView.addView(sendFoot, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /** 2: character — a dark amber header band, a bordered card, one prominent amber button. */
    private void buildSendOnlyCharacter(Activity a) {
        sendOnlyView.setGravity(Gravity.TOP);

        LinearLayout band = new LinearLayout(a);
        band.setOrientation(LinearLayout.VERTICAL);
        band.setGravity(Gravity.CENTER);
        band.setBackground(Ui.round(a, Color.parseColor("#191308"), Color.parseColor("#3A2E12"), 0));
        band.setPadding(Ui.dp(a, 22), Ui.dp(a, 30), Ui.dp(a, 22), Ui.dp(a, 24));

        LinearLayout iconBox = new LinearLayout(a);
        iconBox.setGravity(Gravity.CENTER);
        iconBox.setBackground(Ui.solid(a, Ui.ACC_A, 30));
        ImageView ic = new ImageView(a);
        ic.setImageResource(R.drawable.ic_phone);
        ic.setColorFilter(Ui.PRIMARY_INK);
        iconBox.addView(ic, new LinearLayout.LayoutParams(Ui.dp(a, 28), Ui.dp(a, 28)));
        band.addView(iconBox, new LinearLayout.LayoutParams(Ui.dp(a, 60), Ui.dp(a, 60)));

        TextView title = Ui.text(a, "شاشتك بتتبعت", 26, Ui.TEXT, true);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, Ui.dp(a, 16), 0, 0);
        band.addView(title);

        TextView sub = Ui.text(a, "البث شغال من التليفون للكمبيوتر", 12, Ui.ACC_A, false);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, Ui.dp(a, 8), 0, 0);
        band.addView(sub);
        sendOnlyView.addView(band, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(Ui.dp(a, 22), Ui.dp(a, 22), Ui.dp(a, 22), Ui.dp(a, 18));

        LinearLayout who = new LinearLayout(a);
        who.setOrientation(LinearLayout.VERTICAL);
        who.setGravity(Gravity.CENTER);
        who.setBackground(Ui.round(a, Ui.CARD2, Color.parseColor("#3A2E12"), 16));
        who.setPadding(Ui.dp(a, 18), Ui.dp(a, 20), Ui.dp(a, 18), Ui.dp(a, 20));

        TextView rowLabel = Ui.text(a, "بيبعت لـ", 11, Ui.TEXT3, false);
        rowLabel.setGravity(Gravity.CENTER);
        who.addView(rowLabel);

        sendName = Ui.text(a, "—", 18, Ui.TEXT, true);
        sendName.setGravity(Gravity.CENTER);
        sendName.setTextDirection(View.TEXT_DIRECTION_LTR);
        sendName.setPadding(0, Ui.dp(a, 8), 0, 0);
        who.addView(sendName);

        sendAddr = Ui.text(a, "—", 12, Ui.TEXT3, false);
        sendAddr.setGravity(Gravity.CENTER);
        sendAddr.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        sendAddr.setPadding(0, Ui.dp(a, 6), 0, 0);
        who.addView(sendAddr);
        body.addView(who, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView seePc = Ui.text(a, "شوف شاشة الكمبيوتر كمان", 16, Ui.PRIMARY_INK, true);
        seePc.setGravity(Gravity.CENTER);
        seePc.setBackground(Ui.primary(a, 16));
        seePc.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String u = act.savedUrl();
                if (u != null && u.length() > 7) setUrlAndLoad(u);
            }
        });
        LinearLayout.LayoutParams seeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 58));
        seeLp.setMargins(0, Ui.dp(a, 18), 0, 0);
        body.addView(seePc, seeLp);

        TextView stopShare = Ui.text(a, "اقفل البث", 15, Ui.DANGER, true);
        stopShare.setGravity(Gravity.CENTER);
        stopShare.setBackground(Ui.round(a, Color.parseColor("#2A1516"), Color.parseColor("#5A2A2B"), 16));
        stopShare.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                act.stopScreenShare();
                hideSendOnly();
            }
        });
        LinearLayout.LayoutParams stopLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 52));
        stopLp.setMargins(0, Ui.dp(a, 10), 0, 0);
        body.addView(stopShare, stopLp);

        TextView sendFoot = Ui.text(a, "الاتجاهين مستقلين: البث شغال لوحده، والمرآة لوحدها.", 11, Ui.TEXT3, false);
        sendFoot.setGravity(Gravity.CENTER);
        sendFoot.setPadding(0, Ui.dp(a, 18), 0, 0);
        body.addView(sendFoot);

        sendOnlyView.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /** 3: almost nothing — words, one amber line, two plain buttons. */
    private void buildSendOnlyPlain(Activity a) {
        LinearLayout wrap = new LinearLayout(a);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(Gravity.CENTER);
        wrap.setPadding(Ui.dp(a, 28), Ui.dp(a, 28), Ui.dp(a, 28), Ui.dp(a, 28));

        TextView head = Ui.text(a, "بيبعت شاشتك", 20, Ui.TEXT, true);
        head.setGravity(Gravity.CENTER);
        wrap.addView(head);

        sendName = Ui.text(a, "—", 15, Ui.TEXT2, false);
        sendName.setGravity(Gravity.CENTER);
        sendName.setTextDirection(View.TEXT_DIRECTION_LTR);
        sendName.setPadding(0, Ui.dp(a, 10), 0, 0);
        wrap.addView(sendName);

        sendAddr = Ui.text(a, "—", 11, Ui.TEXT3, false);
        sendAddr.setGravity(Gravity.CENTER);
        sendAddr.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        sendAddr.setPadding(0, Ui.dp(a, 4), 0, 0);
        wrap.addView(sendAddr);

        View line = new View(a);
        line.setBackgroundColor(Ui.ACC_A);
        LinearLayout.LayoutParams lineLp = new LinearLayout.LayoutParams(Ui.dp(a, 40), Ui.dp(a, 2));
        lineLp.gravity = Gravity.CENTER_HORIZONTAL;
        lineLp.setMargins(0, Ui.dp(a, 24), 0, Ui.dp(a, 24));
        wrap.addView(line, lineLp);

        TextView stopShare = Ui.text(a, "اقفل البث", 15, Ui.DANGER, false);
        stopShare.setGravity(Gravity.CENTER);
        stopShare.setPadding(0, Ui.dp(a, 12), 0, Ui.dp(a, 12));
        stopShare.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                act.stopScreenShare();
                hideSendOnly();
            }
        });
        wrap.addView(stopShare, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView seePc = Ui.text(a, "شوف شاشة الكمبيوتر كمان", 13, Ui.TEXT3, false);
        seePc.setGravity(Gravity.CENTER);
        seePc.setPadding(0, Ui.dp(a, 10), 0, Ui.dp(a, 10));
        seePc.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String u = act.savedUrl();
                if (u != null && u.length() > 7) setUrlAndLoad(u);
            }
        });
        wrap.addView(seePc, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        sendOnlyView.addView(wrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /** The two directions on the connect card: the PC's screen on the phone, the phone's screen on
     *  the PC. Ui.SEND_ROW picks how the send row reads: 0 today, 1 equal buttons, 2 two cards, 3 thin row. */
    private void buildConnectActions(Activity a, LinearLayout heroCard, final TextView connect) {
        View.OnClickListener send = new View.OnClickListener() {
            public void onClick(View v) { sendScreenToPc(); }
        };
        shareToPcBtn = Ui.secondaryBtn(a, "ابعت شاشة التليفون للكمبيوتر", R.drawable.ic_phone);
        shareToPcBtn.setOnClickListener(send);
        int row = Ui.SEND_ROW;

        if (row == 2) {
            // the two directions as two cards: which way the screen goes is readable at a glance
            heroCard.removeView(connect);
            LinearLayout.LayoutParams c1 = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            c1.setMargins(0, Ui.dp(a, 16), 0, 0);
            heroCard.addView(directionCard(a, "شوف شاشة الكمبيوتر", "شاشة الكمبيوتر على تليفونك",
                    R.drawable.ic_link2, true, new View.OnClickListener() {
                        public void onClick(View v) { connect.performClick(); }
                    }), c1);
            LinearLayout.LayoutParams c2 = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            c2.setMargins(0, Ui.dp(a, 10), 0, 0);
            heroCard.addView(directionCard(a, "ابعت شاشة التليفون للكمبيوتر", "شاشة تليفونك على الكمبيوتر",
                    R.drawable.ic_phone, false, send), c2);
            return;
        }

        if (row == 1) {
            // same weight, same height: one amber, one amber-outlined
            LinearLayout.LayoutParams c1 = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 54));
            c1.setMargins(0, Ui.dp(a, 16), 0, 0);
            heroCard.updateViewLayout(connect, c1);
            connect.setGravity(Gravity.CENTER);
            shareToPcBtn.setBackground(Ui.round(a, Ui.CARD2, Ui.ACC_A, 16));
            shareToPcBtn.setTextColor(Ui.ACC_A);
            LinearLayout.LayoutParams c2 = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 54));
            c2.setMargins(0, Ui.dp(a, 10), 0, 0);
            heroCard.addView(shareToPcBtn, c2);
            return;
        }

        if (row == 11 || row == 12 || row == 13 || row == 14) {
            // the four drafts for the send row alone; the mirror button above stays exactly as it is
            if (row == 11) {
                // 1: an amber-outlined button, same weight as «شوف شاشة الكمبيوتر»
                shareToPcBtn.setBackground(Ui.round(a, Ui.CARD2, Ui.ACC_A, 16));
                shareToPcBtn.setTextColor(Ui.ACC_A);
                android.graphics.drawable.Drawable[] ds = shareToPcBtn.getCompoundDrawablesRelative();
                for (android.graphics.drawable.Drawable d : ds) {
                    if (d != null) d.setColorFilter(new android.graphics.PorterDuffColorFilter(
                            Ui.ACC_A, android.graphics.PorterDuff.Mode.SRC_IN));
                }
                LinearLayout.LayoutParams c = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 54));
                c.setMargins(0, Ui.dp(a, 10), 0, 0);
                heroCard.addView(shareToPcBtn, c);
            } else if (row == 12) {
                // 2: a dark card that reads like an entry, not a button: icon, title, arrow
                heroCard.addView(directionCard(a, "ابعت شاشة التليفون للكمبيوتر", "", R.drawable.ic_phone,
                        false, send), gapLp(a, 10));
            } else if (row == 13) {
                // 3: filled amber, character for character the same as the mirror button
                TextView amber = Ui.primaryBtn(a, "ابعت شاشة التليفون للكمبيوتر", R.drawable.ic_phone);
                amber.setOnClickListener(send);
                shareToPcBtn = amber;
                shareToPcBtn.setOnClickListener(send);
                LinearLayout.LayoutParams c = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                c.setMargins(0, Ui.dp(a, 10), 0, 0);
                heroCard.addView(shareToPcBtn, c);
            } else {
                // 4: a thin row, small text, arrow, no fill and no border
                LinearLayout thin = new LinearLayout(a);
                thin.setOrientation(LinearLayout.HORIZONTAL);
                thin.setGravity(Gravity.CENTER_VERTICAL);
                thin.setPadding(Ui.dp(a, 2), Ui.dp(a, 12), Ui.dp(a, 2), Ui.dp(a, 8));
                shareToPcBtn.setBackground(null);
                Lang.set(shareToPcBtn, "إبعت شاشة التليفون");
                shareToPcBtn.setTextColor(Ui.TEXT2);
                shareToPcBtn.setTextSize(13);
                shareToPcBtn.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, 0, 0);
                shareToPcBtn.setPadding(0, 0, 0, 0);
                shareToPcBtn.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
                thin.addView(shareToPcBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                ImageView arrow = new ImageView(a);
                arrow.setImageResource(R.drawable.ic_chevron);
                arrow.setColorFilter(Ui.TEXT3);
                thin.addView(arrow, new LinearLayout.LayoutParams(Ui.dp(a, 14), Ui.dp(a, 14)));
                thin.setOnClickListener(send);
                heroCard.addView(thin, gapLp(a, 4));
            }
            return;
        }

        if (row == 3) {
            // one heavy button, and the send under it as a thin plain row with an arrow
            LinearLayout thin = new LinearLayout(a);
            thin.setOrientation(LinearLayout.HORIZONTAL);
            thin.setGravity(Gravity.CENTER_VERTICAL);
            thin.setPadding(Ui.dp(a, 2), Ui.dp(a, 14), Ui.dp(a, 2), Ui.dp(a, 10));
            shareToPcBtn.setBackground(null);
            Lang.set(shareToPcBtn, "إبعت شاشة التليفون");
            shareToPcBtn.setTextColor(Ui.TEXT2);
            shareToPcBtn.setTextSize(13);
            shareToPcBtn.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, 0, 0);
            shareToPcBtn.setPadding(0, 0, 0, 0);
            shareToPcBtn.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            thin.addView(shareToPcBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            ImageView arrow = new ImageView(a);
            arrow.setImageResource(R.drawable.ic_chevron);
            arrow.setColorFilter(Ui.TEXT3);
            thin.addView(arrow, new LinearLayout.LayoutParams(Ui.dp(a, 14), Ui.dp(a, 14)));
            thin.setOnClickListener(send);
            LinearLayout.LayoutParams c3 = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            c3.setMargins(0, Ui.dp(a, 6), 0, 0);
            heroCard.addView(thin, c3);
            return;
        }

        // 0: today's grey box
        shareToPcBtn.setBackground(Ui.round(a, Ui.CARD2, Ui.STROKE, 14));
        LinearLayout.LayoutParams shareLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        shareLp.setMargins(0, Ui.dp(a, 8), 0, 0);
        heroCard.addView(shareToPcBtn, shareLp);
    }

    /** A full-width row with a top margin. */
    private LinearLayout.LayoutParams gapLp(Activity a, int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, Ui.dp(a, topDp), 0, 0);
        return lp;
    }

    /** One direction as a card: icon, what it does, and one line saying which way the screen goes. */
    private LinearLayout directionCard(Activity a, String title, String sub, int icon, boolean amber,
                                       View.OnClickListener click) {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(Ui.dp(a, 14), Ui.dp(a, 16), Ui.dp(a, 14), Ui.dp(a, 16));
        card.setBackground(Ui.round(a, amber ? Color.parseColor("#1D1810") : Ui.CARD2,
                amber ? Ui.ACC_A : Ui.STROKE, 16));
        LinearLayout box = new LinearLayout(a);
        box.setGravity(Gravity.CENTER);
        box.setBackground(Ui.solid(a, amber ? Ui.ACC_A : Ui.CARD, 12));
        ImageView ic = new ImageView(a);
        ic.setImageResource(icon);
        ic.setColorFilter(amber ? Ui.PRIMARY_INK : Ui.ACC_A);
        box.addView(ic, new LinearLayout.LayoutParams(Ui.dp(a, 20), Ui.dp(a, 20)));
        card.addView(box, new LinearLayout.LayoutParams(Ui.dp(a, 42), Ui.dp(a, 42)));
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(a, 12), 0, 0, 0);
        col.addView(Ui.text(a, title, 15, Ui.TEXT, true));
        if (sub != null && sub.length() > 0) {
            TextView subText = Ui.text(a, sub, 11, Ui.TEXT3, false);
            subText.setPadding(0, Ui.dp(a, 4), 0, 0);
            col.addView(subText);
        }
        card.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView chev = new ImageView(a);
        chev.setImageResource(R.drawable.ic_chevron);
        chev.setColorFilter(Ui.TEXT3);
        LinearLayout.LayoutParams chevLp = new LinearLayout.LayoutParams(Ui.dp(a, 14), Ui.dp(a, 14));
        chevLp.setMargins(Ui.dp(a, 6), 0, 0, 0);
        card.addView(chev, chevLp);
        card.setOnClickListener(click);
        return card;
    }

    /** Every mirror WebView, the first one and any rebuilt one, is configured here. */
    private void setupWeb(WebView w) {
        WebSettings ws = w.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setLoadWithOverviewMode(true);
        ws.setUseWideViewPort(true);
        // two monitors merged into one wide picture arrive tiny when the page is fitted to the
        // phone's width; a pinch is the only way to read them
        ws.setSupportZoom(true);
        ws.setBuiltInZoomControls(true);
        ws.setDisplayZoomControls(false);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        w.setBackgroundColor(Color.BLACK);
        w.setOverScrollMode(View.OVER_SCROLL_NEVER);
        w.setLongClickable(false);
        w.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView v, String url) {
                act.setStatus("متصل", true);
                // a real picture is here now: the grey placeholder steps aside
                if (mirrorGhost != null) mirrorGhost.setVisibility(View.GONE);
                if (mirrorInner != null) mirrorInner.setBackground(Ui.round(act, Color.BLACK, 0, 22));
                if (streamFrame != null) streamFrame.setBackgroundColor(Color.BLACK);
                if (streamFrame != null && streamFrame.getAlpha() < 1f) {
                    streamFrame.animate().alpha(1f).setDuration(180).start();
                }
                pollStatus();
            }

            @Override
            public void onReceivedHttpError(WebView v, WebResourceRequest req, WebResourceResponse r) {
                // the PC answers 403 with a JSON reason when the code is missing, wrong or stale,
                // and 503 while it has no frame yet. Both used to reach the screen as a black box.
                int status = r == null ? 0 : r.getStatusCode();
                if (status == 403) {
                    act.setStatus(Lang.t("الكود مش مقبول — محتاج الكود الجديد"), false);
                    act.maybeRefreshCode(true);
                } else if (status == 503) {
                    act.setStatus(Lang.t("الكمبيوتر لسه مابعتش صورة"), false);
                } else if (status >= 400) {
                    act.setStatus(Lang.t("الكمبيوتر رد ") + status, false);
                }
            }

            @Override
            public void onReceivedError(WebView v, int code, String desc, String failingUrl) {
                act.setStatus(Lang.t("الصورة ماجاتش") + " · " + (desc == null ? "" : desc), false);
                if (mirrorGhost != null) mirrorGhost.setVisibility(View.VISIBLE);
                if (mirrorInner != null) mirrorInner.setBackgroundColor(Color.TRANSPARENT);
                if (streamFrame != null) streamFrame.setBackgroundColor(Color.TRANSPARENT);
            }
        });
    }

    /**
     * Reload that actually brings the picture back. The view page holds an endless MJPEG <img>,
     * so reload() starts a load that never finishes and the old picture stays. Rebuilding the
     * WebView drops the dead connection and starts a clean one, with a cache-buster.
     */
    public void reloadMirror() {
        String want = act.pcBase() + "/view";
        String bust = want + (want.contains("?") ? "&" : "?") + "t=" + System.currentTimeMillis();
        try {
            ViewGroup parent = web.getParent() instanceof ViewGroup ? (ViewGroup) web.getParent() : null;
            if (parent == null) { openLive(act.pcBase()); return; }
            int idx = parent.indexOfChild(web);
            ViewGroup.LayoutParams lp = web.getLayoutParams();
            parent.removeView(web);
            try { web.stopLoading(); web.destroy(); } catch (Throwable ignored) { }
            WebView fresh = new WebView(act);
            setupWeb(fresh);
            parent.addView(fresh, Math.max(0, idx), lp);
            web = fresh;
            act.setStatus("بيتصل", false);
            if (streamFrame != null) { streamFrame.setAlpha(0f); streamFrame.animate().alpha(1f).setDuration(180).start(); }
            fresh.loadUrl(bust);
        } catch (Throwable t) {
            if (web != null) web.loadUrl(bust);
        }
        pollStatus();
    }

    private TextView pill(MainActivity a, String text, int color) {
        TextView t = Ui.text(a, text, 11, color, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(a, 12), Ui.dp(a, 6), Ui.dp(a, 12), Ui.dp(a, 6));
        t.setBackground(Ui.round(a, Ui.CHIP_FILL, Ui.CHIP_STROKE, 20));
        return t;
    }

    private View iconAction(MainActivity a, String label, int icon, boolean primary, boolean iconLeft) {
        android.graphics.drawable.Drawable bg = primary ? Ui.solid(a, Ui.PRIMARY_BG, 16) : Ui.solid(a, Ui.CARD, 16);
        int fg = primary ? Ui.PRIMARY_INK : Ui.TEXT;
        if (label == null || label.length() == 0) {
            FrameLayout f = new FrameLayout(a);
            f.setBackground(bg);
            ImageView iv = new ImageView(a);
            iv.setImageResource(icon);
            iv.setColorFilter(fg);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Ui.dp(a, 21), Ui.dp(a, 21));
            lp.gravity = Gravity.CENTER;
            f.addView(iv, lp);
            return f;
        }
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER);
        box.setBackground(bg);
        box.setPadding(Ui.dp(a, 14), 0, Ui.dp(a, 14), 0);
        TextView t = Ui.text(a, label, 13, fg, true);
        ImageView iv = new ImageView(a);
        iv.setImageResource(icon);
        iv.setColorFilter(fg);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(Ui.dp(a, 21), Ui.dp(a, 21));
        ilp.setMarginStart(Ui.dp(a, 8));
        if (iconLeft) { box.addView(t); box.addView(iv, ilp); }
        else { box.addView(iv, ilp); box.addView(t); }
        return box;
    }

    private View actionBtn(MainActivity a, String label, int icon, int color) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER);
        box.setBackground(Ui.solid(a, 0x00000000, 16));
        box.setPadding(Ui.dp(a, 8), 0, Ui.dp(a, 8), 0);
        TextView t = Ui.text(a, label, 12, color, true);
        box.addView(t);
        ImageView iv = new ImageView(a);
        iv.setImageResource(icon);
        iv.setColorFilter(color);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(a, 21), Ui.dp(a, 21));
        lp.setMarginStart(Ui.dp(a, 8));
        box.addView(iv, lp);
        return box;
    }

    public View view() { return pageRoot; }

    public boolean isLive() { return live; }

    // ---------------- «أنا شايف الشاشة دلوقتي» ----------------
    private final Handler watchHandler = new Handler(Looper.getMainLooper());
    private final Runnable watchTick = new Runnable() {
        public void run() {
            if (shouldWatch()) sendWatching(true);
            watchHandler.postDelayed(this, 2000);
        }
    };

    /** True only while the user is on a tab that is actually showing the loaded mirror. */
    public boolean shouldWatch() { return live && MainActivity.tabShowsPicture; }

    public void startWatching() {
        watchHandler.removeCallbacks(watchTick);
        if (!MainActivity.isTestRun()) watchHandler.post(watchTick);
    }

    public void stopWatching() { watchHandler.removeCallbacks(watchTick); }

    /** The gate just changed: pulse while a picture is up, and say "off" the moment it is not. */
    public void onPictureGateChanged() {
        if (MainActivity.tabShowsPicture) startWatching();
        else { stopWatching(); sendWatching(false); }
    }

    /** One POST to /watching. No retry: a broken link is the PC's own timeout to see. */
    void sendWatching(final boolean on) {
        final String b = act.pcBase();
        if (b.length() < 8) return;
        new Thread(new Runnable() {
            public void run() {
                try {
                    JSONObject o = new JSONObject();
                    o.put("on", on);
                    Net.post(b, "/watching", o);
                } catch (Exception ignored) { }
            }
        }, "watching").start();
    }

    public void sendWatchingForTest(boolean on) { sendWatching(on); }
    public boolean shouldWatchForTest() { return shouldWatch(); }

    /** Recomputes the mark on the picture. Two things are provable from this side: the PC stopped
     *  answering, or the PC says its stream is stopped. Both mean the picture on screen is not
     *  live, and it must not look live. Nothing else is claimed, because nothing else is known. */
    private void updateStaleChip() {
        if (staleChip == null) return;
        String why = null;
        boolean danger = false;
        if (live) {
            if (statusFails >= 2) { why = "الاتصال اتقطع"; danger = true; }
            else if (!statusOk) why = "مفيش صورة";
            else if (frameAgeMs >= STALE_AGE_MS) why = "مفيش صورة";
        }
        if (resPill != null) {
            String want = why == null ? lastSize : "—";
            if (!want.contentEquals(resPill.getText())) resPill.setText(want);
        }
        if (why == null) {
            if (staleChip.getVisibility() != View.GONE) staleChip.setVisibility(View.GONE);
            return;
        }
        if (!why.contentEquals(staleChip.getText())) {
            staleChip.setText(why);
            staleChip.setTextColor(danger ? Ui.DANGER : Ui.TEXT);
            staleChip.setCompoundDrawablesWithIntrinsicBounds(null, null,
                    Ui.dot(act, danger ? Ui.DANGER : Ui.TEXT3), null);
        }
        if (staleChip.getVisibility() != View.VISIBLE) staleChip.setVisibility(View.VISIBLE);
    }

    /** Test hook: what the mark says right now, or "" when the picture is not marked. */
    public String staleChipForTest() {
        if (staleChip == null || staleChip.getVisibility() != View.VISIBLE) return "";
        return staleChip.getText().toString();
    }

    /** No answer from the PC. The second miss in a row is a lost connection, and the header and
     *  the mark say so together: one screen never gives two answers. */
    /** The status line says what actually happened: a bare «غير متصل» is what leaves him with a
     *  black page and no way to tell a wrong code from a computer that is off. */
    private void onPollFailed(String why) {
        statusFails++;
        statusOk = false;
        pollFailNote = pollWhy(why);
        // a refused code is not a flicker: the PC said no, so say why at once
        if (why != null && why.contains("403")) {
            act.setStatus(pollFailNote, false);
            if (mirrorGhost != null) mirrorGhost.setVisibility(View.VISIBLE);
            return;
        }
        if (statusFails >= 2) {
            // one missed poll is not a lost connection; two are
            act.setStatus("غير متصل", false);
            // the frame-rate pill must stop selling a rate nothing is arriving at
            if (connPill != null) {
                Lang.set(connPill, "مفيش صورة");
                connPill.setTextColor(Ui.TEXT2);
            }
            updateStaleChip();
        }
    }

    /** One short line for a failed request, from the error the request actually threw. */
    static String pollWhy(String why) {
        String w = why == null ? "" : why.toLowerCase(java.util.Locale.US);
        if (w.contains("403") || w.contains("الكود") || w.contains("code")) return "الكود مش مقبول — محتاج الكود الجديد";
        if (w.contains("404")) return "الكمبيوتر مش لاقي المسار (نسخة قديمة؟)";
        if (w.contains("timeout") || w.contains("timed out")) return "الكمبيوتر مابيردش";
        if (w.contains("refused") || w.contains("econnrefused")) return "الكمبيوتر مش فاتح البورت";
        if (w.contains("unreachable") || w.contains("no route")) return "التليفون مش واصل للكمبيوتر";
        if (w.contains("unknownhost") || w.contains("name not")) return "عنوان الكمبيوتر مش معروف";
        return "مفيش رد من الكمبيوتر";
    }


    /** Test hook: a /status answer (or its absence), exactly as the poll would deliver it. */
    public void statusForTest(boolean ok, boolean reachable) {
        if (reachable) applyStatus(1920, 1080, 18, ok, null);
        else onPollFailed("");
    }

    /** Two numbers he can read at a glance: what the encoder made, what actually went out. */
    private void updateFps() {
        if (fpsPill == null) return;

        // the stream is gone (stopped from the notification or by the system): the state must not lie
        if (sendOnly && !ScreenStreamService.streaming) {
            // the card is shown the moment he asks: the service needs a few seconds to come up,
            // and hiding the card in that window is what made it look like it never appeared
            if (System.currentTimeMillis() - shareStartedAt < 8000) return;
            hideSendOnly();
            return;
        }
        updateAudioState();
        updateStaleChip();
        if (startView != null && startView.getVisibility() == View.VISIBLE) refreshPcList();
        if (ScreenStreamService.authError != null) {
            Lang.set(fpsPill, "الكود مش مقبول");
            fpsPill.setTextColor(Ui.DANGER);
            act.setStatus("الكود مش مقبول — بجيب الكود الجديد", false);
            // the PC's code moved: the pair key survives a code change, so ask for the new one
            // instead of sitting on a dead stream until he re-enters it by hand
            act.maybeRefreshCode(true);
            setSendState(false);
            return;
        }
        if (!ScreenStreamService.streaming) {
            Lang.set(fpsPill, "مش بتبعت");
            fpsPill.setTextColor(Ui.TEXT2);
            setSendState(false);
            return;
        }
        setSendState(true);
        int e = ScreenStreamService.encFps, s = ScreenStreamService.sentFps;
        fpsPill.setText("\u202A" + e + "\u202C ترميز · \u202A" + s + "\u202C إرسال");
        fpsPill.setTextColor(s + 1 >= e ? Ui.OK : Ui.ACC_INK);
    }

    /** One button, two states: sending the phone screen, or ready to send it. */
    private void setSendState(boolean on) {
        if (sendLabel == null || on == sendOn) return;
        sendOn = on;
        sendLabel.setText(on ? "الشاشة بتتبعت — اقفل" : "ابعت شاشة التليفون");
        if (sendView != null) {
            sendView.setBackground(on
                    ? Ui.round(act, 0x33FF5252, Ui.DANGER, 16)
                    : Ui.primary(act, 16));
        }
    }

    /** What the audio path is actually doing, in words he can read out loud. */
    private void updateAudioState() {
        if (audioStateView == null) return;
        String st = AudioStream.state;
        String d = AudioStream.detail;
        if (localMute != null) {
            localMute.setText(AudioStream.muted ? "رجّع الصوت على التليفون" : "كتم الصوت على التليفون");
            localMute.setTextColor(AudioStream.muted ? Ui.ACC_INK : Ui.TEXT2);
        }
        audioStateView.setText(audioLine(st));
        audioStateView.setTextColor("شغال".equals(st) ? Ui.OK
                : ("بيتصل".equals(st) || "متوقف".equals(st) ? Ui.TEXT2 : Ui.ACC_INK));
        String numbers = audioNumbers();
        StringBuilder det = new StringBuilder(d == null ? "" : d);
        if (numbers.length() > 0) {
            if (det.length() > 0) det.append(" · ");
            det.append(numbers);
        }
        if (det.length() > 0) {
            audioDetailView.setMaxLines(1);
            audioDetailView.setEllipsize(android.text.TextUtils.TruncateAt.END);
            audioDetailView.setText(det.toString());
            audioDetailView.setVisibility(View.VISIBLE);
        } else {
            audioDetailView.setVisibility(View.GONE);
        }
    }

    /** The chip over the mirror: one short line, never two. It is a pill, not a paragraph. */
    private String audioLine(String st) {
        boolean working = "شغال".equals(st);
        String head;
        if (!working) {
            head = st;
        } else if (AudioStream.muted) {
            head = "مكتوم على التليفون";
        } else if (AudioStream.infoErr.length() > 0) {
            head = "خطأ صوت من الكمبيوتر";      // the PC's own words are in the detail row
        } else if (!AudioStream.packetsMoving()) {
            head = AudioStream.infoPkts == 0 ? "مستني باكتات" : "واقف — مفيش باكتات جديدة";
        } else {
            head = "شغال";
        }
        int media = mediaVolumePct();
        return Lang.t("صوت: ") + Lang.t(head) + Lang.t(" · ميديا ") + (media < 0 ? Lang.t("؟") : String.valueOf(media)) + "%";
    }

    /** The numbers behind the chip: what the PC's pump and the phone's buffer are doing. */
    private String audioNumbers() {
        StringBuilder b = new StringBuilder();
        if ("شغال".equals(AudioStream.state)) {
            b.append("\u202A").append(AudioStream.depthMs).append("\u202Cms");
        }
        if (AudioStream.infoOn.length() > 0) {
            if (b.length() > 0) b.append(" · ");
            b.append("info ").append(AudioStream.infoOn);
            if (AudioStream.infoPkts >= 0) b.append(" · pkts \u202A").append(AudioStream.infoPkts).append("\u202C");
            if (AudioStream.infoPktAge >= 0) b.append(" · \u202A").append(AudioStream.infoPktAge).append("\u202Cms");
        }
        if (AudioStream.infoErr.length() > 0) {
            if (b.length() > 0) b.append(" · ");
            b.append("err ").append(AudioStream.infoErr);
        }
        if (pcAudioOn.length() > 0) {
            if (b.length() > 0) b.append(" · ");
            b.append("status ").append(pcAudioOn);
            if (pcAudioAge >= 0) b.append(" · \u202A").append(pcAudioAge).append("\u202Cms");
        }
        return b.toString();
    }

    /** What /status last said about the PC's audio pump. */
    private String pcAudioOn = "";
    private long pcAudioAge = -1;

    /** The phone's own media volume, in percent: the one cause no error message can show. */
    private int mediaVolumePct() {
        try {
            android.media.AudioManager am = (android.media.AudioManager)
                    act.getSystemService(android.content.Context.AUDIO_SERVICE);
            int v = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC);
            int m = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
            return m > 0 ? Math.round(v * 100f / m) : -1;
        } catch (Throwable t) { return -1; }
    }

    public String audioLineForTest() {
        return audioStateView == null ? "" : audioStateView.getText().toString();
    }

    public String audioDetailForTest() {
        return audioDetailView == null ? "" : audioDetailView.getText().toString();
    }

    public void setAudioForTest(String st, String detail, int depth) {
        AudioStream.state = st;
        AudioStream.detail = detail == null ? "" : detail;
        AudioStream.depthMs = depth;
        updateAudioState();
    }

    /** One row per PC the beacon found; tapping fills the address, or connects if we know its code. */
    private void refreshPcList() {
        if (pcList == null) return;
        java.util.List<Discovery.Pc> pcs = Discovery.list();
        if (heroName != null) {
            if (pcs.isEmpty()) {
                Lang.set(heroName, "بندوّر…");
                heroAddr.setText("—");
                if (heroPill != null) { Lang.set(heroPill, "مش لاقي"); heroPill.setTextColor(Ui.TEXT3); }
            } else {
                Discovery.Pc first = pcs.get(0);
                heroName.setText(first.name);
                heroAddr.setText("\u202A" + first.ip + ":" + first.port + "\u202C");
                if (heroPill != null) { Lang.set(heroPill, "متاح دلوقتي"); heroPill.setTextColor(Ui.ACC_INK); }
            }
        }
        // the share button needs a PC on the network; without one it stays visible but dead
        boolean hasPc = !pcs.isEmpty();
        if (shareToPcBtn != null) {
            shareToPcBtn.setEnabled(hasPc);
            shareToPcBtn.setAlpha(hasPc ? 1f : 0.45f);
        }
        if (!hasPc) {
            if (noteKind == 0 || noteKind == 1) setNote(0, Ui.TEXT2, HERO_NO_PC);
        } else if (noteKind == 0) {
            setNote(0, Ui.TEXT3, HERO_NOTE);
        }
        int want = Math.min(4, Math.max(0, pcs.size() - 1));
        if (pcList.getChildCount() == want && pcList.getTag() != null
                && pcList.getTag().toString().equals(signature(pcs))) return;
        pcList.setTag(signature(pcs));
        pcList.removeAllViews();
        if (want == 0) { return; }
        if (pcs.isEmpty()) {
            TextView t = Ui.text(act, "بندوّر… لو مفيش حاجة ظهرت، اكتب العنوان تحت بإيدك.", 11, Ui.TEXT2, false);
            t.setGravity(Gravity.RIGHT);
            t.setPadding(0, Ui.dp(act, 4), 0, Ui.dp(act, 4));
            pcList.addView(t);
            return;
        }
        for (int i = 0; i < want; i++) {
            final Discovery.Pc pc = pcs.get(i + 1);
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(act, 12), Ui.dp(act, 10), Ui.dp(act, 12), Ui.dp(act, 10));
            row.setBackground(Ui.round(act, Ui.CARD2, Ui.STROKE, 14));
            TextView name = Ui.text(act, pc.name, 13, Ui.TEXT, true);
            name.setGravity(Gravity.RIGHT);
            row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView addr = Ui.text(act, "\u202A" + pc.ip + ":" + pc.port + "\u202C", 10, Ui.TEXT2, false);
            row.addView(addr);
            row.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { pickPc(pc); }
            });
            Ui.press(row);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.setMargins(0, Ui.dp(act, 6), 0, 0);
            pcList.addView(row, rlp);
        }
    }

    private String signature(java.util.List<Discovery.Pc> pcs) {
        StringBuilder sb = new StringBuilder();
        for (Discovery.Pc p : pcs) sb.append(p.ip).append(':').append(p.port).append(',');
        return sb.toString();
    }

    /** Same PC we already know the code for? Connect. Otherwise fill the address and ask for the code. */
    private void pickPc(Discovery.Pc pc) {
        AutoLink.setBlocked(act.prefs(), false);   // a tap on a PC row is him asking again
        String saved = act.savedUrl();
        if (saved != null && saved.length() > 7) {
            try {
                android.net.Uri u = android.net.Uri.parse(MainActivity.normalized(saved));
                if (u.getHost() != null && u.getHost().equals(pc.ip)) {
                    connectSaved(saved);
                    return;
                }
            } catch (Exception ignored) { }
        }
        String addr = "http://" + pc.ip + ":" + pc.port + "/";
        urlBox.setText(addr);
        urlBox.setSelection(urlBox.getText().length());
        urlBox.requestFocus();
        Toast.makeText(act, Lang.t("زوّد الكود اللي على شاشة الكمبيوتر بعد العنوان"), Toast.LENGTH_LONG).show();
    }

    /** When the locked state was shown, so a poll landing before the PC actually stopped
     *  cannot flip the state straight back. */
    private long lockedAt = 0;

    /** The PC is locked: a plain state instead of a frozen frame he would have to interpret.
     *  There is no reply to the power commands, so the picture is the only proof: if frames
     *  come back on their own, the command did not take and the state clears itself. */
    public void showLocked(String title, String line) {
        if (lockedView == null) return;
        lockedAt = System.currentTimeMillis();
        if (lockedTitle != null && title != null) lockedTitle.setText(title);
        if (lockedSub != null && line != null) lockedSub.setText(line);
        liveView.setVisibility(View.GONE);
        if (hero != null) hero.setVisibility(View.GONE);
        if (pageRoot != null && pageRoot.getChildCount() > 1) pageRoot.getChildAt(1).setVisibility(View.GONE);
        startView.setVisibility(View.GONE);
        lockedView.setVisibility(View.VISIBLE);
        act.setStatus(title == null ? "الكمبيوتر مقفول" : title, false);
    }

    /** Frames are flowing again, so the locked state was wrong: go back to the mirror. */
    private void clearLocked() {
        if (lockedView == null || lockedView.getVisibility() != View.VISIBLE) return;
        lockedView.setVisibility(View.GONE);
        liveView.setVisibility(View.VISIBLE);
        if (hero != null) hero.setVisibility(View.VISIBLE);
        if (pageRoot != null && pageRoot.getChildCount() > 1) pageRoot.getChildAt(1).setVisibility(View.VISIBLE);
        act.setStatus("متصل", true);
    }

    public void resumeFromLock() {
        if (lockedView == null) return;
        lockedView.setVisibility(View.GONE);
        String u = act.savedUrl();
        if (u != null && u.length() > 7) setUrlAndLoad(u);
        else showStart();
    }

    private void detach(View v) {
        if (v != null && v.getParent() instanceof android.view.ViewGroup) {
            ((android.view.ViewGroup) v.getParent()).removeView(v);
        }
    }

    private final java.util.ArrayList<View> hiddenForMove = new java.util.ArrayList<View>();
    private android.view.ViewGroup mirrorHome;
    private android.view.ViewGroup.LayoutParams mirrorHomeLp;
    private int mirrorHomeIndex;

    /** The live mirror leaves this page for the Control tab and comes back here. */
    public View takeMirror() {
        if (streamFrame == null || !live) return null;
        if (streamFrame.getParent() instanceof android.view.ViewGroup) {
            mirrorHome = (android.view.ViewGroup) streamFrame.getParent();
            mirrorHomeLp = streamFrame.getLayoutParams();
            mirrorHomeIndex = mirrorHome.indexOfChild(streamFrame);
            // the fps/audio overlays belong to the Screen tab, not to the shared mirror
            hideOverlays(streamFrame);
            mirrorHome.removeView(streamFrame);
        }
        return streamFrame;
    }

    /** Hides every sibling of the WebView (pills, audio box, chips) but not its own chain. */
    private boolean hideOverlays(android.view.ViewGroup g) {
        boolean holdsWeb = false;
        for (int i = 0; i < g.getChildCount(); i++) {
            View ch = g.getChildAt(i);
            if (ch == web) { holdsWeb = true; continue; }
            if (ch instanceof android.view.ViewGroup && hideOverlays((android.view.ViewGroup) ch)) {
                holdsWeb = true;
                continue;
            }
            if (ch.getVisibility() == View.VISIBLE) {
                ch.setVisibility(View.GONE);
                hiddenForMove.add(ch);
            }
        }
        return holdsWeb;
    }

    public void giveMirrorBack() {
        if (streamFrame == null || mirrorHome == null) return;
        if (streamFrame.getParent() instanceof android.view.ViewGroup) {
            ((android.view.ViewGroup) streamFrame.getParent()).removeView(streamFrame);
        }
        mirrorHome.addView(streamFrame, Math.min(mirrorHomeIndex, mirrorHome.getChildCount()), mirrorHomeLp);
        for (int i = 0; i < hiddenForMove.size(); i++) hiddenForMove.get(i).setVisibility(View.VISIBLE);
        hiddenForMove.clear();
        updateStaleChip();
    }

    public void finishFadeForTest() {
        if (streamFrame != null) streamFrame.setAlpha(1f);
    }

    public void setFpsForTest(int enc, int sent) {
        if (fpsPill == null) return;
        fpsPill.setText("\u202A" + enc + "\u202C ترميز · \u202A" + sent + "\u202C إرسال");
        fpsPill.setTextColor(sent + 1 >= enc ? Ui.OK : Ui.ACC_INK);
    }

    public void stopTicker() { fpsHandler.removeCallbacks(fpsTick); }

    /** Test hook: re-reads the discovered PC list for the start screen. */
    public void previewStartRefresh() { refreshPcList(); }

    /** Test hook: the card as it looks with a PC found, without a live discovery or an auto-connect. */
    public void previewFoundForTest(String name, String ip, int port) {
        if (heroName != null) {
            heroName.setText(name);
            if (heroAddr != null) heroAddr.setText("\u202A" + ip + ":" + port + "\u202C");
            if (heroPill != null) { Lang.set(heroPill, "متاح دلوقتي"); heroPill.setTextColor(Ui.ACC_INK); }
        }
        if (shareToPcBtn != null) { shareToPcBtn.setEnabled(true); shareToPcBtn.setAlpha(1f); }
        setNote(0, Ui.TEXT3, HERO_NOTE);
    }

    /** Test hook: opens the live view without a real PC so the UI can be rendered. */
    public void previewLive(String base) { openLive(base); }

    /** True while the placeholder is on screen: the design's empty state. */
    public boolean ghostVisibleForTest() { return mirrorGhost != null && mirrorGhost.getVisibility() == View.VISIBLE; }

    private float zoom = 1f;
    private boolean fullscreen = false;

    private String base() {
        String u = MainActivity.normalized(act.savedUrl());
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }

    private View buildRail() {
        LinearLayout rail = new LinearLayout(act);
        rail.setOrientation(LinearLayout.VERTICAL);
        rail.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        rail.setPadding(0, Ui.dp(act, 6), 0, 0);
        rail.addView(railButton(R.drawable.ic_volume, new Runnable() {
            public void run() { volumeMute(); }
        }));
        rail.addView(railButton(R.drawable.ic_zoom, new Runnable() {
            public void run() { zoomStep(); }
        }));
        rail.addView(railButton(R.drawable.ic_fullscreen, new Runnable() {
            public void run() { toggleFullscreen(); }
        }));
        rail.addView(railButton(R.drawable.ic_quality, new Runnable() {
            public void run() { showQualitySheet(); }
        }));
        return rail;
    }

    /** A card sits 12dp under the one above it, like the design. */
    private LinearLayout.LayoutParams cardLp(Activity a, int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, Ui.dp(a, topDp), 0, 0);
        return lp;
    }

    private View railButton(int icon, final Runnable action) {
        FrameLayout f = new FrameLayout(act);
        // the design's four buttons are rounded squares with a border, not bare icons
        f.setBackground(Ui.round(act, 0x14FFFFFF, 0xFF2B2D31, 18));
        ImageView iv = new ImageView(act);
        iv.setImageResource(icon);
        iv.setColorFilter(Ui.TEXT);
        f.addView(iv, new FrameLayout.LayoutParams(Ui.dp(act, 22), Ui.dp(act, 22), Gravity.CENTER));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(act, 52), Ui.dp(act, 52));
        lp.setMargins(0, 0, 0, Ui.dp(act, 9));
        f.setLayoutParams(lp);
        f.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { action.run(); }
        });
        Ui.press(f);
        return f;
    }

    /**
     * Mute toggle on the PC. It only ever sends the PC's own mute action, never a level, so it
     * cannot reset his volume to a fixed number; the PC restores whatever it had.
     */
    private void volumeMute() {
        final String b = base();
        if (b.length() == 0) return;
        final boolean nowMuted = !act.prefs().getBoolean("pc_muted", false);
        act.prefs().edit().putBoolean("pc_muted", nowMuted).apply();
        android.widget.Toast.makeText(act, nowMuted ? "الكمبيوتر مكتوم" : "رجع صوت الكمبيوتر",
                android.widget.Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            public void run() {
                try {
                    JSONObject o = new JSONObject();
                    o.put("action", "mute");
                    Net.post(b, "/volume", o);
                } catch (Exception e) {
                    Log.w("ScreenLink", "mute failed: " + e);
                }
            }
        }).start();
    }

    /** Zooms the streamed picture itself (the media element inside the PC page). */
    private void zoomStep() {
        zoom = zoom >= 2f ? 1f : (zoom >= 1.5f ? 2f : 1.5f);
        applyZoom();
    }

    private void applyZoom() {
        if (web == null) return;
        String js = "(function(){var m=document.querySelector('video')||document.querySelector('canvas')"
                + "||document.querySelector('img');if(m){m.style.transformOrigin='center center';"
                + "m.style.transform='scale(" + zoom + ")';}})()";
        web.evaluateJavascript(js, null);
    }

    private void toggleFullscreen() {
        fullscreen = !fullscreen;
        act.setChromeVisible(!fullscreen);
        if (fsExit != null) fsExit.setVisibility(fullscreen ? View.VISIBLE : View.GONE);
    }

    public boolean fullscreenForTest() { return fullscreen; }

    public String currentUrl() {
        String u = act.savedUrl();
        return u == null ? "" : u;
    }

    /** The saved-device row is built from the saved link when the page is created. */
    private void refreshLast() {
    }

    private void showStart() {
        // closing the mirror must end the stream, not only hide it: a hidden WebView keeps /view
        // and its MJPEG connection open, and the PC keeps sending to a screen nobody sees
        if (web != null) web.loadUrl("about:blank");
        AudioStream.stop();
        live = false;
        sendOnly = false;
        if (sendOnlyView != null) sendOnlyView.setVisibility(View.GONE);
        act.refreshPictureGate();
        updateStaleChip();
        liveView.setVisibility(View.GONE);
        if (hero != null) hero.setVisibility(View.GONE);
        if (pageRoot != null && pageRoot.getChildCount() > 1) pageRoot.getChildAt(1).setVisibility(View.GONE);
        startView.setVisibility(View.VISIBLE);
        refreshLast();
        act.setHeaderVisible(true);
        act.setStatus("غير متصل", false);
    }

    /** Reconnect: ask the PC which code it uses now (the pair key survives code changes), then
     *  load it. With no pairing yet, the saved link is used as it is. */
    private void connectSaved(final String saved) {
        final String host = MainActivity.hostFromUrl(saved);
        int port = 8731;
        try {
            int q = android.net.Uri.parse(MainActivity.normalized(saved)).getPort();
            if (q > 0) port = q;
        } catch (Exception ignored) { }
        final int fport = port;
        if ("session".equals(act.keepMode())) {
            // كل مرة: no stored code, no pair key, so the code has to come from him every time
            if (MainActivity.codeOf(saved).length() == 0) { promptForCodeOnce(); return; }
            setUrlAndLoad(saved);
            return;
        }
        // A stored pair key outlives a code change, so it is asked first: connecting with the code
        // we happen to hold is how a changed code turned into a raw "code required" on screen.
        if (host.length() > 0 && Pairing.pairOf(act.prefs(), host, fport).length() > 0) {
            act.setStatus("بيتصل", false);
            new Thread(new Runnable() {
                public void run() {
                    final String fresh = Pairing.learnCode(act.prefs(), host, fport);
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            if (fresh != null && fresh.length() > 0) {
                                act.saveUrl("http://" + host + ":" + fport + "/" + fresh);
                                setUrlAndLoad("http://" + host + ":" + fport + "/" + fresh);
                            } else {
                                setUrlAndLoad(saved);
                            }
                        }
                    });
                }
            }, "pairlearn-connect").start();
            return;
        }
        // no pair key: the code we hold is the only one we can use
        if (MainActivity.codeOf(saved).length() > 0) {
            setUrlAndLoad(saved);
            return;
        }
        act.setStatus("بيتصل", false);
        new Thread(new Runnable() {
            public void run() {
                final String code = Pairing.learnCode(act.prefs(), host, fport);
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (code == null) {
                            Toast.makeText(act, Lang.t("الاقتران اتلغى، امسح الكود من الكمبيوتر تاني"), Toast.LENGTH_LONG).show();
                            showStart();
                            return;
                        }
                        if (code.length() > 0) setUrlAndLoad("http://" + host + ":" + fport + "/" + code);
                        else setUrlAndLoad(saved);
                    }
                });
            }
        }, "pairlearn").start();
    }

    /** The strip is drawn over the mirror, so hiding it only pays off if the mirror box and the
     *  sheet's top edge move down by exactly the strip's height: no gap, a taller picture. */
    private void applyStripState(boolean hidden, int stripPx) {
        int extra = hidden ? (stripPx > 0 ? stripPx : Ui.dp(act, 122)) : 0;
        int top = Ui.dp(act, SHEET_TOP_DP) + extra;
        if (sheetLp != null) {
            sheetLp.topMargin = top;
            if (sheetLp != null && pageRoot != null) {
                View sheetView = pageRoot.getChildAt(1);
                if (sheetView != null) sheetView.setLayoutParams(sheetLp);
            }
        }
        if (streamFrame != null && streamFrame.getLayoutParams() != null) {
            streamFrame.getLayoutParams().height = top;
            streamFrame.requestLayout();
        }
    }

    public void showStartForTest() { showStart(); }

    /** Test hook: the beacon path, exactly as the discovery callback delivers it. */
    public void onPcFoundForTest(String name, String ip, int port, String code) {
        Discovery.Pc pc = new Discovery.Pc();
        pc.name = name;
        pc.ip = ip;
        pc.port = port;
        pc.code = code == null ? "" : code;
        pc.seen = System.currentTimeMillis();
        onPcFound(pc);
    }

    public String heroNoteForTest() { return heroNote == null ? "" : heroNote.getText().toString(); }

    public boolean autoTryingForTest() { return autoTrying; }

    public boolean liveForTest() { return live; }

    /** Is the mirror open right now (a live session on the saved code). */
    public boolean mirrorOpen() { return live; }

    public String liveUrlForTest() { return liveUrl == null ? "" : liveUrl.getText().toString(); }

    public boolean shareBtnEnabledForTest() { return shareToPcBtn != null && shareToPcBtn.isEnabled(); }

    public String shareBtnLabelForTest() { return shareToPcBtn == null ? "" : shareToPcBtn.getText().toString(); }

    public void checkDiscoveryForTest() { checkDiscoveryNow(); }

    /** «دوّر على الكمبيوتر من جديد» from the settings tab: the same scan the start screen runs. */
    public void refreshDiscovery() { checkDiscoveryNow(); }

    public void autoFailedForTest() { autoTrying = true; autoName = "Amr-PC"; autoFails = 2; onPollFailed(""); }

    /** Switching back to محفوظ needs one code before it can reconnect by itself. */
    public void promptForCodeOnce() {
        showStart();
        String host = MainActivity.hostFromUrl(act.savedUrl());
        if (host.length() > 0 && urlBox != null) {
            String addr = "http://" + host + ":" + act.portOf(act.savedUrl()) + "/";
            urlBox.setText(addr);
            urlBox.setSelection(urlBox.getText().length());
        }
        Toast.makeText(act, Lang.t("اكتب الكود مرة واحدة وهيتحفظ"), Toast.LENGTH_LONG).show();
    }

    /** Closing the mirror is a video-only stop: back to the opening state, session kept, so the
     *  Control tab still drives the PC with nothing on screen. */
    public void closeMirror() {
        if (web != null) web.loadUrl("about:blank");
        showStart();
        boolean link = ControlSocket.isConnected();
        act.setStatus(link ? "متصل" : "غير متصل", link);
    }

    /** After the phone stops sharing the PC clears its own view; the mirror is an MJPEG stream
     *  that keeps running, so there is nothing to reload here. */
    public void clearStaleFrame() {
        // the share just stopped: ask the PC now, so the old frame cannot sit there looking live
        // for another poll interval while the stream behind it is gone
        if (live) pollStatus();
    }

    /** The PC's code moved under us: update the link, and only an open mirror follows it. */
    public void relinkMirror(String url) {
        if (!live) return;      // the mirror opens when he asks for it, never by itself
        setUrlAndLoad(url);
    }

    public void setUrlAndLoad(String raw) {
        String n = MainActivity.normalized(raw);
        if (n.length() < 8) return;
        autoTrying = false;
        autoUrl = null;
        act.saveUrl(n);
        openLive(n);
    }

    private void setNote(int kind, int color, String text) {
        noteKind = kind;
        if (heroNote == null) return;
        heroNote.setTextColor(color);
        Lang.set(heroNote, text);
    }

    // ---------------------------------------------------------------- وصل تلقائي

    /**
     * A beacon landed (or the app just opened): try the PC without any typing. The route is
     * decided by AutoLink, so «افصل» and the missing-code case behave the same everywhere.
     */
    public void onPcFound(Discovery.Pc pc) {
        if (pc == null) return;
        refreshPcList();
        if (live || autoTrying) return;
        if (AutoLink.blocked(act.prefs())) { showDisconnectedNote(); return; }
        String saved = act.savedUrl();
        String name = pc.name == null || pc.name.trim().length() == 0 ? "الكمبيوتر" : pc.name.trim();
        // the saved code counts only for this same PC, port and all
        boolean samePc = pc.ip.equals(MainActivity.hostFromUrl(saved)) && pc.port == act.portOf(saved);
        String savedCode = samePc ? MainActivity.codeOf(saved) : "";
        int route = AutoLink.route(false, pc.code, savedCode);
        if (route == AutoLink.WITH_MATCHING_CODE) {
            autoConnect("http://" + pc.ip + ":" + pc.port + "/" + pc.code.trim(), pc.name);
            return;
        }
        if (route == AutoLink.CODE_CHANGED) {
            setNote(3, Ui.DANGER, "الكود اتغير على " + name + " — اكتب الكود الجديد");
            if (urlBox != null) {
                String addr = "http://" + pc.ip + ":" + pc.port + "/";
                urlBox.setText(addr);
                urlBox.setSelection(urlBox.getText().length());
                urlBox.requestFocus();
            }
            return;
        }
        // found it, but nothing here can open it: say the name and keep the manual screen usable
        setNote(1, Ui.TEXT2, AutoLink.foundLabel(name) + " — اكتب الكود اللي على شاشته");
    }

    /**
     * «ابعت شاشة التليفون للكمبيوتر» on the connect card: join the PC that is on the network and
     * start the share in one tap, then land on the Screen tab with the mirror already open.
     * Every refusal says its own reason on the card; nothing fails silently.
     */
    public void sendScreenToPc() {
        // he picks which computer: the list is what the beacon found, right now
        showPcPicker();
    }

    /** The share itself, once he has picked a computer from the list. */
    private void shareTo(Discovery.Pc pc) {
        if (pc == null) return;
        // he is asking for it now, so «افصل» stops applying
        AutoLink.setBlocked(act.prefs(), false);
        String name = pc.name == null || pc.name.trim().length() == 0 ? "الكمبيوتر" : pc.name.trim();
        String saved = act.savedUrl();
        String savedCode = MainActivity.codeOf(saved);
        String url = AutoLink.urlFor(pc.ip, pc.port, pc.code, false);
        if (url == null && pc.ip.equals(MainActivity.hostFromUrl(saved)) && savedCode.length() > 0) {
            url = "http://" + pc.ip + ":" + pc.port + "/" + savedCode;
        }
        if (url == null) {
            if (Pairing.pairOf(act.prefs(), pc.ip, pc.port).length() > 0) {
                shareViaPair(pc, name);
                return;
            }
            setNote(3, Ui.DANGER, "محتاج الكود اللي على شاشة " + name + " — اكتبه تحت الأول");
            return;
        }
        startShareTo(url, name);
    }

    /**
     * The link and the control socket are what the stream needs; the mirror is not. Loading /view
     * here put the PC's picture on the phone that was sending its own screen to that PC - a mirror
     * inside a mirror - so this path never opens the WebView and never asks for /stream.mjpg.
     */
    private void startShareTo(String url, String name) {
        String n = MainActivity.normalized(url);
        if (n.length() < 8) return;
        AutoLink.setBlocked(act.prefs(), false);
        act.saveUrl(n);
        ControlSocket.start(act.pcBase(), act);
        // both directions are independent: with the mirror already up, it stays up
        if (!live) showSendOnly(name, n);
        act.showTab(0);
        act.startScreenShare();
    }

    /** The phone shows one plain state while it sends: who it is sending to, and a way to stop. */
    /** Called when the system's capture consent comes back: the clock starts here. */
    public void onShareConsent() {
        shareStartedAt = System.currentTimeMillis();
    }

    public void showSendOnly(String name, String url) {
        sendOnly = true;
        shareStartedAt = System.currentTimeMillis();
        live = false;
        if (web != null) web.loadUrl("about:blank");
        startView.setVisibility(View.GONE);
        liveView.setVisibility(View.GONE);
        if (hero != null) hero.setVisibility(View.GONE);
        if (pageRoot != null && pageRoot.getChildCount() > 1) pageRoot.getChildAt(1).setVisibility(View.GONE);
        if (lockedView != null) lockedView.setVisibility(View.GONE);
        if (sendOnlyView != null) sendOnlyView.setVisibility(View.VISIBLE);
        String who = name == null || name.trim().length() == 0 ? "الكمبيوتر" : name.trim();
        // the name alone on its line: «لـ» next to a Latin name jumps in the bidi run
        if (sendName != null) sendName.setText(who);
        if (sendAddr != null) {
            String shown = MainActivity.normalized(url).replace("http://", "").replace("https://", "");
            sendAddr.setText("\u202A" + shown + "\u202C");
        }
        act.setHeaderVisible(true);
        act.setStatus("بيبعت", true);
    }

    public void hideSendOnly() {
        if (!sendOnly) return;
        sendOnly = false;
        if (sendOnlyView != null) sendOnlyView.setVisibility(View.GONE);
        showStart();
    }

    public boolean sendOnlyForTest() { return sendOnly; }

    public String webUrlForTest() { return web == null ? "" : String.valueOf(web.getUrl()); }

    public String urlBoxForTest() { return urlBox == null || urlBox.getText() == null ? "" : urlBox.getText().toString(); }

    public void showSendOnlyForTest(String name, String url) { showSendOnly(name, url); }

    public void showClosedLineForTest() { showClosedLine(); }

    public void hideSendOnlyForTest() { hideSendOnly(); }

    /** The code is not in the packet, but this PC is paired: ask it, then share. */
    private void shareViaPair(final Discovery.Pc pc, final String name) {
        setNote(2, Ui.ACC_INK, "بوصل بـ " + name + " وبفتح الشير…");
        new Thread(new Runnable() {
            public void run() {
                final String code = Pairing.learnCode(act.prefs(), pc.ip, pc.port);
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (code == null || code.length() == 0) {
                            setNote(3, Ui.DANGER, "محتاج الكود اللي على شاشة " + name + " — اكتبه تحت الأول");
                            return;
                        }
                        startShareTo("http://" + pc.ip + ":" + pc.port + "/" + code, name);
                    }
                });
            }
        }, "sharepair").start();
    }

    /** Opening the app on the same network: join the PC he used last, if it is broadcasting. */
    public void checkDiscoveryNow() {
        if (live || autoTrying) return;
        if (AutoLink.blocked(act.prefs())) { showDisconnectedNote(); return; }
        Discovery.Pc pc = AutoLink.pick(Discovery.list(), MainActivity.hostFromUrl(act.savedUrl()));
        if (pc != null) onPcFound(pc);
    }

    /** The automatic attempt: loads without saving, and the URL is remembered only once the PC
     *  actually answers, so a dead address never becomes «محفوظ». */
    public void autoConnect(String url, String name) {
        if (url == null || url.length() < 8 || live) return;
        final String n = MainActivity.normalized(url);
        autoTrying = true;
        autoFails = 0;
        autoName = name == null ? "" : name.trim();
        autoUrl = n;
        setNote(2, Ui.ACC_INK, AutoLink.foundLabel(autoName) + " — بوصل…");
        // joining is the link and the socket. The mirror is the other direction, and it opens only
        // when he asks for it: opening it here is what made the app land on the PC's screen alone.
        new Thread(new Runnable() {
            public void run() {
                boolean ok = false;
                try {
                    JSONObject st = Net.get(n, "/status");
                    ok = st != null;
                    if (ok) {
                        MainActivity.pcReachable = true;
                        if (st.has("control")) MainActivity.pcControl = Boolean.valueOf(st.optBoolean("control", false));
                        if (st.has("share")) MainActivity.pcShare = Boolean.valueOf(st.optBoolean("share", false));
                        if (st.has("swapButton")) MainActivity.pcSwap = Boolean.valueOf(st.optBoolean("swapButton", false));
                    }
                } catch (Exception ignored) { }
                final boolean fok = ok;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (fok) autoJoined(n);
                        else autoFailed();
                    }
                });
            }
        }, "autolink").start();
    }

    /** The PC answered: the link is real, it becomes the saved PC, and the screen says so. */
    private void autoJoined(String url) {
        autoTrying = false;
        autoFails = 0;
        autoUrl = null;
        act.saveUrl(url);
        ControlSocket.start(act.pcBase(), act);
        if (heroPill != null) { Lang.set(heroPill, "متصل"); heroPill.setTextColor(Ui.ACC_INK); }
        setNote(1, Ui.ACC_INK, "المرآة مقفولة لحد ما تدوس «شوف شاشة الكمبيوتر»");
        act.setStatus("متصل", true);
        act.refreshPictureGate();
    }

    /** The PC answered: the automatic attempt worked, so this is the PC to come back to. */
    private void autoLanded() {
        if (!autoTrying) return;
        autoTrying = false;
        autoFails = 0;
        if (autoUrl != null) act.saveUrl(autoUrl);
        autoUrl = null;
        setNote(0, Ui.TEXT3, HERO_NOTE);
    }

    /** Two failed polls: no such PC. Back to the manual screen with the reason on it. */
    private void autoFailed() {
        String who = autoName.length() == 0 ? "الكمبيوتر" : autoName;
        autoTrying = false;
        autoFails = 0;
        autoUrl = null;
        if (heroPill != null) { Lang.set(heroPill, "مش لاقي"); heroPill.setTextColor(Ui.TEXT3); }
        setNote(3, Ui.DANGER, "مش لاقي " + who + " على الشبكة — اكتب الكود تحت أو جرّب تاني");
        act.setStatus("مش لاقي " + who, false);
    }

    /** «افصل» was pressed: the start screen says why nothing is connecting by itself. */
    /** After a share is closed: one plain word, no warning, no failure language. */
    public void showClosedLine() {
        setNote(0, Ui.TEXT2, "اتقفل");
        act.setStatus("اتقفل", true);
    }

    public void showDisconnectedNote() {
        if (heroNote == null || live) return;
        setNote(4, Ui.TEXT2, "فصلت — مفيش وصل تلقائي لحد ما تدوس اتوصل");
    }

    /** The grey placeholder the design draws while there is no picture: two bars and a dot row. */
    private View buildMirrorGhost(Activity a) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        for (int i = 0; i < 2; i++) {
            View bar = new View(a);
            bar.setBackground(Ui.round(a, 0x14FFFFFF, 0, 10));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 26));
            if (i > 0) blp.setMargins(0, Ui.dp(a, 10), 0, 0);
            box.addView(bar, blp);
        }
        LinearLayout dots = new LinearLayout(a);
        dots.setOrientation(LinearLayout.HORIZONTAL);
        dots.setGravity(Gravity.CENTER);
        dots.setPadding(0, Ui.dp(a, 18), 0, 0);
        for (int i = 0; i < 6; i++) {
            View d = new View(a);
            d.setBackground(Ui.solid(a, 0x33FFFFFF, 4));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(Ui.dp(a, 7), Ui.dp(a, 7));
            dlp.setMargins(Ui.dp(a, 4), 0, Ui.dp(a, 4), 0);
            dots.addView(d, dlp);
        }
        box.addView(dots);
        return box;
    }

    private void openLive(String base) {
        String viewUrl = act.pcBase() + "/view";
        // the mirror is the other direction: it replaces the send state, it does not sit under it
        sendOnly = false;
        if (sendOnlyView != null) sendOnlyView.setVisibility(View.GONE);
        startView.setVisibility(View.GONE);
        liveView.setVisibility(View.VISIBLE);
        if (hero != null) hero.setVisibility(View.VISIBLE);
        if (pageRoot != null && pageRoot.getChildCount() > 1) pageRoot.getChildAt(1).setVisibility(View.VISIBLE);
        if (hero != null) hero.setVisibility(View.VISIBLE);
        if (pageRoot != null && pageRoot.getChildCount() > 1) pageRoot.getChildAt(1).setVisibility(View.VISIBLE);
        live = true;
        statusOk = true;
        statusFails = 0;
        updateStaleChip();
        act.setHeaderVisible(true);
        String shown = base.replace("http://", "").replace("https://", "");
        liveUrl.setText("\u202A" + shown + "\u202C");
        if (mirrorUrl != null) mirrorUrl.setText("\u202A" + shown + "\u202C");
        act.setStatus("بيتصل", false);
        if (streamFrame != null) {
            streamFrame.setAlpha(0f);
            // never leave the card invisible if the page is slow or fails to finish
            streamFrame.postDelayed(new Runnable() {
                public void run() {
                    if (streamFrame != null && streamFrame.getAlpha() < 1f) {
                        streamFrame.animate().alpha(1f).setDuration(180).start();
                    }
                }
            }, 900);
        }
        web.loadUrl(viewUrl);
        // the pair key comes from the authenticated /info reply; keep it so the next connect
        // needs neither a scan nor a typed code
        final String infoBase = act.pcBase();
        new Thread(new Runnable() {
            public void run() {
                // كل مرة stores nothing, so the next connection needs the code again
                if (!"session".equals(act.keepMode())) Pairing.rememberFromInfo(act.prefs(), infoBase);
            }
        }, "pairinfo").start();
        if (!MainActivity.isTestRun()) AudioStream.start(act.pcBase());
        act.refreshPictureGate();
        ui.removeCallbacks(statusTick);
        ui.postDelayed(statusTick, 1500);
    }

    private void pasteFromClipboard() {
        try {
            ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData clip = cm.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) {
                Toast.makeText(act, Lang.t("الكليبورد فاضي"), Toast.LENGTH_SHORT).show();
                return;
            }
            CharSequence t = clip.getItemAt(0).coerceToText(act);
            if (t == null || t.length() == 0) {
                Toast.makeText(act, Lang.t("الكليبورد فاضي"), Toast.LENGTH_SHORT).show();
                return;
            }
            setUrlAndLoad(t.toString());
        } catch (Exception e) {
            Toast.makeText(act, Lang.t("اللصق فشل: ") + e, Toast.LENGTH_SHORT).show();
        }
    }

    /** What the PC says about its own stream quality: w, q, fps, exactly as it answers. */
    public static volatile String qualityLine = "";
    public static volatile String qualityError = "";

    /** POST /quality with the PC's own keys (w, q optional, w 320..3840, q 20..95), then read
     *  GET /quality back and keep the values the PC reports, never the ones we asked for. */
    public static void sendQuality(final MainActivity act, final int w, final int q) {
        final String b = act.pcBase();
        if (b.length() < 8) { act.setStatus("مفيش لينك محفوظ", true); return; }
        new Thread(new Runnable() {
            public void run() {
                String msg;
                boolean bad = false;
                try {
                    if (w > 0 && q > 0) {
                        JSONObject o = new JSONObject();
                        o.put("w", w);
                        o.put("q", q);
                        Net.post(b, "/quality", o);
                    }
                    JSONObject r = Net.get(b, "/quality");
                    qualityLine = qualityText(r);
                    msg = "جودة الشاشة: " + qualityLine;
                } catch (Exception e) {
                    bad = true;
                    qualityError = e.getMessage() == null ? e.toString() : e.getMessage();
                    msg = "الجودة ما اتغيرتش: " + qualityError;
                }
                final String m = msg;
                final boolean fbad = bad;
                act.runOnUiThread(new Runnable() { public void run() { act.setStatus(m, fbad); } });
            }
        }, "quality").start();
    }

    /** w 960 · q 50 · fps 30 — only the keys the PC actually sent back. */
    static String qualityText(JSONObject r) {
        if (r == null) return "مفيش رد";
        StringBuilder b = new StringBuilder();
        if (r.has("w")) b.append("w ").append(r.optInt("w", 0));
        if (r.has("q")) {
            if (b.length() > 0) b.append(" · ");
            b.append("q ").append(r.optInt("q", 0));
        }
        if (r.has("fps")) {
            if (b.length() > 0) b.append(" · ");
            b.append("fps ").append(r.optInt("fps", 0));
        }
        return b.length() == 0 ? r.toString() : b.toString();
    }

    /** What the phone is actually sending right now, from the prefs the service reads. */
    private String sendQualityText() {
        int w = act.prefs().getInt("quality", 486);
        int f = act.prefs().getInt("fps", 30);
        return "دلوقتي: عرض \u202A" + w + "\u202C · \u202A" + f + "\u202Cfps";
    }

    public String sendQualityForTest() { return sendQualityText(); }

    public static String qualityTextForTest(String body) {
        try { return qualityText(new JSONObject(body)); } catch (Exception e) { return "مفيش رد"; }
    }

    // ---------------- the quality sheet ----------------
    private View qualitySheet;
    private TextView qualityFooter;
    private final Handler qHandler = new Handler(Looper.getMainLooper());
    private final Runnable qTick = new Runnable() {
        public void run() {
            if (qualitySheet == null) return;
            if (qualityFooter != null) qualityFooter.setText(qualityFooterText());
            qHandler.postDelayed(this, 500);
        }
    };

    /** What the PC says its stream is right now, or «—» and the last error when it will not say. */
    String qualityFooterText() {
        String q = qualityLine;
        if (q != null && q.length() > 0) return "القياس الحالي من الكمبيوتر: \u202A" + q + "\u202C";
        String e = qualityError;
        if (e != null && e.length() > 0) return "\u202A—\u202C · آخر خطأ: " + e;
        return "\u202A—\u202C · لسه مفيش رد من الكمبيوتر";
    }

    /** The quality picker: a sheet from the bottom, the same one he picked from the mockups. */
    public void showQualitySheet() {
        if (qualitySheet != null) return;
        final android.widget.FrameLayout root = new android.widget.FrameLayout(act);
        root.setBackgroundColor(0x66000000);
        root.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { hideQualitySheet(); }
        });

        final LinearLayout panel = new LinearLayout(act);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(Ui.sheetBg(act));
        panel.setPadding(Ui.dp(act, 16), Ui.dp(act, 8), Ui.dp(act, 16), Ui.dp(act, 22));
        panel.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { }          // taps inside must not close it
        });

        FrameLayout handle = new FrameLayout(act);
        handle.setBackground(Ui.round(act, Ui.STROKE, 0, 4));
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                Ui.dp(act, 40), Ui.dp(act, 4), Gravity.CENTER_HORIZONTAL);
        hlp.topMargin = Ui.dp(act, 4);
        panel.addView(handle, hlp);

        TextView title = Ui.text(act, "جودة الشاشة اللي تشوفها", 16, Ui.TEXT, true);
        title.setGravity(Gravity.RIGHT);
        title.setPadding(0, Ui.dp(act, 12), 0, Ui.dp(act, 2));
        panel.addView(title);
        TextView titleSub = Ui.text(act, "الإعداد ده بيتبعت للكمبيوتر على مسار quality", 10, Ui.TEXT3, false);
        titleSub.setGravity(Gravity.RIGHT);
        titleSub.setPadding(0, 0, 0, Ui.dp(act, 8));
        panel.addView(titleSub);

        final int[] qw = {0, 1280, 960, 640};
        final int[] qq = {0, 60, 50, 45};
        final String[] names = {"تلقائي", "عالي", "متوسط", "منخفض"};
        final String[] sizes = {"زي ما الكمبيوتر عليه", "\u202A1280×2773 · 60fps\u202C",
                "\u202A960×2080 · 50\u202C", "\u202A640×1386 · 45\u202C"};
        int cur = act.prefs().getInt("viewq", 0);
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            boolean active = qw[i] == cur;
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setBackground(Ui.solid(act, active ? 0x1FF0B44A : Ui.CARD, 14));
            row.setPadding(Ui.dp(act, 16), Ui.dp(act, 14), Ui.dp(act, 16), Ui.dp(act, 14));
            TextView nm = Ui.text(act, names[i], 15, active ? Ui.ACC_A : Ui.TEXT, true);
            nm.setGravity(Gravity.RIGHT);
            row.addView(nm);
            TextView sz = Ui.text(act, sizes[i], 12, active ? Ui.ACC_A : Ui.TEXT2, false);
            sz.setGravity(Gravity.RIGHT);
            sz.setPadding(0, Ui.dp(act, 3), 0, 0);
            row.addView(sz);
            row.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    act.prefs().edit().putInt("viewq", qw[idx]).apply();
                    qualityError = "";
                    sendQuality(act, qw[idx], qq[idx]);
                    hideQualitySheet();
                    showQualitySheet();          // reopen with the new active row
                }
            });
            LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rl.setMargins(0, Ui.dp(act, 5), 0, 0);
            panel.addView(row, rl);
        }

        qualityFooter = Ui.text(act, qualityFooterText(), 11, Ui.TEXT3, false);
        qualityFooter.setGravity(Gravity.CENTER);
        qualityFooter.setPadding(0, Ui.dp(act, 10), 0, 0);
        panel.addView(qualityFooter);

        // ---- the other direction: what this phone sends up to the PC ----
        TextView sendTitle = Ui.text(act, "جودة الشاشة اللي بتبعت", 16, Ui.TEXT, true);
        sendTitle.setGravity(Gravity.RIGHT);
        sendTitle.setPadding(0, Ui.dp(act, 18), 0, Ui.dp(act, 8));
        panel.addView(sendTitle);

        // 486 wide: 486x1080 for a full screen, the size the PC decodes in hardware (under 1088)
        // and the size that keeps the phone near 2-3% instead of 22%
        final int[] sw = {486, 960, 1280};
        final String[] sNames = {"موفّر", "متوسط", "عالي"};
        int curSend = act.prefs().getInt("quality", 486);
        for (int i = 0; i < sw.length; i++) {
            final int width = sw[i];
            boolean activeSend = width == curSend;
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(Ui.solid(act, activeSend ? 0x1FF0B44A : Ui.CARD, 14));
            row.setPadding(Ui.dp(act, 16), Ui.dp(act, 12), Ui.dp(act, 16), Ui.dp(act, 12));
            TextView nm = Ui.text(act, sNames[i], 15, activeSend ? Ui.ACC_A : Ui.TEXT, true);
            nm.setGravity(Gravity.RIGHT);
            row.addView(nm, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            View gap = new View(act);
            row.addView(gap, new LinearLayout.LayoutParams(0, 1, 1f));
            TextView val = Ui.text(act, "\u202A" + width + " عرض\u202C", 12, activeSend ? Ui.ACC_A : Ui.TEXT2, false);
            row.addView(val);
            row.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    act.prefs().edit().putInt("quality", width).apply();
                    hideQualitySheet();
                    showQualitySheet();          // reopen with the new active row
                }
            });
            LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rl.setMargins(0, Ui.dp(act, 5), 0, 0);
            panel.addView(row, rl);
        }

        TextView sendNow = Ui.text(act, sendQualityText(), 11, Ui.TEXT3, false);
        sendNow.setGravity(Gravity.CENTER);
        sendNow.setPadding(0, Ui.dp(act, 10), 0, 0);
        panel.addView(sendNow);

        // drag the panel down to close, like the control sheet
        panel.setOnTouchListener(new View.OnTouchListener() {
            float downY = 0;
            public boolean onTouch(View v, android.view.MotionEvent e) {
                if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                    downY = e.getRawY();
                } else if (e.getActionMasked() == android.view.MotionEvent.ACTION_MOVE) {
                    float d = e.getRawY() - downY;
                    panel.setTranslationY(Math.max(0f, d));
                } else if (e.getActionMasked() == android.view.MotionEvent.ACTION_UP) {
                    if (panel.getTranslationY() > Ui.dp(act, 60)) hideQualitySheet();
                    else panel.animate().translationY(0f).setDuration(120).start();
                }
                return false;
            }
        });

        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.gravity = Gravity.BOTTOM;
        root.addView(panel, plp);
        ((ViewGroup) act.getWindow().getDecorView()).addView(root,
                new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        qualitySheet = root;
        sendQuality(act, 0, 0);              // GET only: read what the PC is on right now
        qHandler.removeCallbacks(qTick);
        qHandler.post(qTick);
    }

    public void hideQualitySheet() {
        qHandler.removeCallbacks(qTick);
        if (qualitySheet == null) return;
        ((ViewGroup) act.getWindow().getDecorView()).removeView(qualitySheet);
        qualitySheet = null;
        qualityFooter = null;
    }

    public void showQualitySheetForTest() { showQualitySheet(); }
    public void hideQualitySheetForTest() { hideQualitySheet(); }
    public boolean qualitySheetShownForTest() { return qualitySheet != null; }
    public String qualityFooterForTest() { return qualityFooterText(); }

    private void cycleQuality() {
        int q = act.prefs().getInt("quality", 486);
        q = q == 640 ? 960 : (q == 960 ? 1280 : 640);
        act.prefs().edit().putInt("quality", q).apply();
        Toast.makeText(act, Lang.t("الجودة بقت ") + q + " — هتتطبق على البث الجاي", Toast.LENGTH_SHORT).show();
    }


    // ---------------- which computer ----------------
    private View pcPickerSheet;
    private LinearLayout pcPickerList;
    private final Handler pcPickHandler = new Handler(Looper.getMainLooper());
    private final Runnable pcPickTick = new Runnable() {
        public void run() {
            if (pcPickerSheet == null) return;
            fillPcPicker();
            pcPickHandler.postDelayed(this, 1500);
        }
    };

    /** «ابعت شاشة التليفون للكمبيوتر» asks which computer, instead of taking the first one. */
    public void showPcPicker() {
        if (pcPickerSheet != null) { fillPcPicker(); return; }
        final android.widget.FrameLayout root = new android.widget.FrameLayout(act);
        root.setBackgroundColor(0x66000000);
        root.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { hidePcPicker(); }
        });

        LinearLayout panel = new LinearLayout(act);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(Ui.sheetBg(act));
        panel.setPadding(Ui.dp(act, 16), Ui.dp(act, 8), Ui.dp(act, 16), Ui.dp(act, 22));
        panel.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { }
        });

        FrameLayout handle = new FrameLayout(act);
        handle.setBackground(Ui.round(act, Ui.STROKE, 0, 4));
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                Ui.dp(act, 40), Ui.dp(act, 4), Gravity.CENTER_HORIZONTAL);
        hlp.topMargin = Ui.dp(act, 4);
        panel.addView(handle, hlp);

        TextView title = Ui.text(act, "ابعت الشاشة لأنهي كمبيوتر؟", 16, Ui.TEXT, true);
        title.setGravity(Gravity.RIGHT);
        title.setPadding(0, Ui.dp(act, 12), 0, Ui.dp(act, 2));
        panel.addView(title);

        TextView sub = Ui.text(act, "الكمبيوترات اللي لقيتها على الشبكة", 11, Ui.TEXT3, false);
        sub.setGravity(Gravity.RIGHT);
        sub.setPadding(0, 0, 0, Ui.dp(act, 8));
        panel.addView(sub);

        pcPickerList = new LinearLayout(act);
        pcPickerList.setOrientation(LinearLayout.VERTICAL);
        panel.addView(pcPickerList, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView foot = Ui.text(act, "مش لاقي حاجة؟ اكتب العنوان بإيدك من كارت الاتصال تحت.", 10, Ui.TEXT3, false);
        foot.setGravity(Gravity.RIGHT);
        foot.setPadding(0, Ui.dp(act, 10), 0, 0);
        panel.addView(foot);

        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.gravity = Gravity.BOTTOM;
        root.addView(panel, plp);
        ((ViewGroup) act.getWindow().getDecorView()).addView(root,
                new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        pcPickerSheet = root;
        fillPcPicker();
        pcPickHandler.removeCallbacks(pcPickTick);
        pcPickHandler.postDelayed(pcPickTick, 1500);
    }

    /** One row per computer the beacon found; the same card and the same tap as the connect list. */
    private void fillPcPicker() {
        if (pcPickerList == null) return;
        java.util.List<Discovery.Pc> pcs = Discovery.list();
        pcPickerList.removeAllViews();
        if (pcs.isEmpty()) {
            TextView empty = Ui.text(act, "بندوّر على الكمبيوترات على الشبكة…", 12, Ui.TEXT2, false);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, Ui.dp(act, 14), 0, Ui.dp(act, 14));
            pcPickerList.addView(empty, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return;
        }
        for (int i = 0; i < pcs.size(); i++) {
            final Discovery.Pc pc = pcs.get(i);
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(act, 12), Ui.dp(act, 10), Ui.dp(act, 12), Ui.dp(act, 10));
            row.setBackground(Ui.round(act, Ui.CARD2, Ui.STROKE, 14));
            LinearLayout mid = new LinearLayout(act);
            mid.setOrientation(LinearLayout.VERTICAL);
            String nm = pc.name == null || pc.name.trim().length() == 0 ? "كمبيوتر" : pc.name.trim();
            TextView name = Ui.text(act, nm, 13, Ui.TEXT, true);
            name.setGravity(Gravity.RIGHT);
            mid.addView(name);
            TextView addr = Ui.text(act, "\u202A" + pc.ip + ":" + pc.port + "\u202C", 10, Ui.TEXT2, false);
            addr.setGravity(Gravity.RIGHT);
            mid.addView(addr);
            row.addView(mid, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView pick = Ui.text(act, "ابعت", 12, Ui.ACC_INK, true);
            pick.setGravity(Gravity.CENTER);
            pick.setPadding(Ui.dp(act, 14), Ui.dp(act, 7), Ui.dp(act, 14), Ui.dp(act, 7));
            pick.setBackground(Ui.round(act, 0x1FF0B44A, 0x55F0B44A, 12));
            row.addView(pick);
            row.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    hidePcPicker();
                    shareTo(pc);
                }
            });
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.setMargins(0, Ui.dp(act, 6), 0, 0);
            pcPickerList.addView(row, rlp);
        }
    }

    public void hidePcPicker() {
        pcPickHandler.removeCallbacks(pcPickTick);
        if (pcPickerSheet == null) return;
        try { ((ViewGroup) act.getWindow().getDecorView()).removeView(pcPickerSheet); } catch (Exception ignored) { }
        pcPickerSheet = null;
        pcPickerList = null;
    }

    public void showPcPickerForTest() { showPcPicker(); }

    /** Test hook: the picker that «ابعت شاشة التليفون للكمبيوتر» opens, and whether it is up. */
    public boolean pickerOpenForTest() {
        return pcPickerSheet != null && pcPickerSheet.getParent() != null;
    }
    public void hidePcPickerForTest() { hidePcPicker(); }
    public boolean pcPickerShownForTest() { return pcPickerSheet != null; }

    private static final String[] AR_NUM = new String[]{"\u0660", "\u0661", "\u0662", "\u0663", "\u0664", "\u0665"};

    private String arNum(int n) {
        return (n >= 0 && n < AR_NUM.length) ? AR_NUM[n] : String.valueOf(n);
    }

    private void buildMonChips() {
        if (monRow == null) return;
        monRow.removeAllViews();
        int n = Math.max(1, monCount);
        // always there. With one screen it reads «شاشة ١ | الاتنين», which is a real choice;
        // «شاشة ٢» only appears when the PC reports a second screen
        monRow.setVisibility(View.VISIBLE);
        if (monLabel != null) monLabel.setVisibility(View.VISIBLE);
        for (int i = 0; i < n; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(act, 38), 1f);
            if (i > 0) lp.setMarginStart(Ui.dp(act, 4));
            // monIndex is the PC's numbering: 0 = all, 1..n = monitor n
            String chip = Lang.en() ? ("Screen " + (i + 1)) : ("شاشة " + arNum(i + 1));
            monRow.addView(monChip(chip, monIndex == i + 1, i), lp);
        }
        LinearLayout.LayoutParams lpAll = new LinearLayout.LayoutParams(0, Ui.dp(act, 38), 1f);
        lpAll.setMarginStart(Ui.dp(act, 4));
        monRow.addView(monChip("الاتنين", monIndex == 0, -1), lpAll);
        buildMirrorDots(n);
    }

    /** The dots under the mirror: shown only when there really is more than one screen. */
    private void buildMirrorDots(int n) {
        if (mirrorDots == null) return;
        mirrorDots.removeAllViews();
        mirrorDots.setVisibility(View.VISIBLE);
        for (int i = 0; i <= n; i++) {
            // 0 = الاتنين, then one per monitor: the same numbering selectMonitor takes
            final int idx = i;
            boolean on = monIndex == idx;
            View d = new View(act);
            d.setBackground(Ui.solid(act, on ? Ui.ACC_A : 0x66FFFFFF, 5));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    Ui.dp(act, on ? 9 : 7), Ui.dp(act, on ? 9 : 7));
            lp.setMargins(Ui.dp(act, 4), 0, Ui.dp(act, 4), 0);
            d.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { selectMonitor(idx); }
            });
            mirrorDots.addView(d, lp);
        }
    }

    private TextView monChip(String label, boolean on, final int idx) {
        TextView t = Ui.text(act, label, 13, on ? Ui.ACC_INK : Ui.TEXT2, on);
        t.setGravity(Gravity.CENTER);
        t.setBackground(on ? Ui.solid(act, Ui.CARD2, 11) : Ui.solid(act, 0x00000000, 11));
        t.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { selectMonitor(idx); }
        });
        return t;
    }

    private View glassBtn(int icon, final Runnable onClick) {
        FrameLayout f = new FrameLayout(act);
        f.setBackground(Glass.card(act, 14));
        ImageView iv = new ImageView(act);
        iv.setImageResource(icon);
        iv.setColorFilter(Ui.TEXT2);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Ui.dp(act, 20), Ui.dp(act, 20));
        lp.gravity = Gravity.CENTER;
        f.addView(iv, lp);
        f.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { onClick.run(); }
        });
        return f;
    }

    private int framesAtSwitch = -1;
    private boolean reloadedAfterSwitch = false;

    private void watchForFrameAfterSwitch() {
        framesAtSwitch = lastFrameCount();
        reloadedAfterSwitch = false;
        if (hero == null) return;
        hero.postDelayed(new Runnable() {
            public void run() {
                if (!live || reloadedAfterSwitch) return;
                if (lastFrameCount() != framesAtSwitch) return;   // the stream is alive
                reloadedAfterSwitch = true;
                reloadMirror();
                Toast.makeText(act, Lang.t("الصورة ما جاتش بعد تبديل الشاشة — بعدت التحميل"), Toast.LENGTH_SHORT).show();
            }
        }, 4000);
    }

    /** A cheap liveness number: the PC's frame age when it reports one, else the status counter. */
    private int lastFrameCount() {
        return (int) (MainActivity.pcFrameAgeMs >= 0 ? MainActivity.pcFrameAgeMs : -1);
    }

    private int monitorRetries = 0;

    /** One retry after a quiet re-pair, never a loop. */
    private void retryMonitorLater(final int idx) {
        if (monitorRetries >= 1 || hero == null) return;
        monitorRetries++;
        hero.postDelayed(new Runnable() {
            public void run() {
                monitorRetries = 0;
                selectMonitor(idx);
            }
        }, 1600);
    }

    private void selectMonitor(final int idx) {
        final String base = act.pcBase();
        if (base.length() < 8) return;
        new Thread(new Runnable() {
            public void run() {
                try {
                    JSONObject body = new JSONObject();
                    // the PC numbers monitors from 1; 0 means every monitor at once
                    body.put("index", idx < 0 ? 0 : idx + 1);
                    final JSONObject o = Net.post(base, "/monitor", body);
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            if (o.has("ok") && o.optBoolean("ok", false)) {
                                monIndex = idx < 0 ? 0 : idx + 1;
                                buildMonChips();
                                // the PC restarts its capture for a new monitor, and the page's
                                // one MJPEG stream can die with it: if no frame comes in four
                                // seconds, reload the mirror once instead of leaving it black
                                watchForFrameAfterSwitch();
                                // no reload: the page holds one MJPEG stream and the new monitor
                                // arrives inside that same stream. Reloading dropped it and left
                                // the page's placeholder up until the next frame was encoded.
                            } else {
                                String err = o.optString("error", o.toString());
                                if (MainActivity.codeError(err)) {
                                    // the code moved: re-pair quietly and do the switch again, so a
                                    // code change never costs him a tap or a QR scan
                                    act.maybeRefreshCode(true);
                                    Toast.makeText(act, Lang.t("الكود اتغيّر — بجيب الجديد وبعيد التبديل"), Toast.LENGTH_SHORT).show();
                                    retryMonitorLater(idx);
                                } else {
                                    Toast.makeText(act, Lang.t("الكمبيوتر رفض الاختيار ده"), Toast.LENGTH_SHORT).show();
                                }
                            }
                        }
                    });
                } catch (final Exception e) {
                    final String why = e.getMessage() == null ? "" : e.getMessage();
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            if (MainActivity.codeError(why)) {
                                act.maybeRefreshCode(true);
                                Toast.makeText(act, Lang.t("الكود اتغيّر — بجيب الجديد وبعيد التبديل"), Toast.LENGTH_SHORT).show();
                                retryMonitorLater(idx);
                                return;
                            }
                            Toast.makeText(act, Lang.t("مش قادر أبدّل الشاشة: ") + why, Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            }
        }).start();
    }

    private volatile boolean polling = false;
    private String pollFailNote = "";

    /** One /status answer, applied to the screen. Every size is read from the answer as it comes:
     *  nothing here remembers the size of a frame from an earlier answer or an earlier session. */
    private void applyStatus(int w, int h, double fps, boolean ok, JSONObject o) {
        autoLanded();
        int mc = 1;
        Object mo = o == null ? null : o.opt("monitors");
        if (mo instanceof JSONArray) mc = ((JSONArray) mo).length();
        else if (mo instanceof Number) mc = ((Number) mo).intValue();
        else mc = o == null ? 1 : o.optInt("monitors", 1);
        if (mc < 1) mc = 1;
        int mi = o == null ? monIndex : o.optInt("mon", monIndex);
        if (mc != monCount || mi != monIndex) { monCount = mc; monIndex = mi; buildMonChips(); }
        applyMonitorTruth(o == null ? -1 : o.optInt("monActual", -1), o == null || o.optBoolean("monOk", true));
        if (w > 0 && h > 0) {
            lastSize = "\u202A" + w + " × " + h + "\u202C";
            resPill.setText(lastSize);
        }
        statusOk = ok;
        statusFails = 0;
        frameAgeMs = -1;
        if (o != null && o.has("share")) {
            MainActivity.pcShare = Boolean.valueOf(o.optBoolean("share", false));
        }
        if (o != null && o.has("audioOn")) pcAudioOn = o.optBoolean("audioOn", false) ? "on" : "off";
        if (o != null && o.has("audioPktAgeMs")) pcAudioAge = o.optLong("audioPktAgeMs", -1);
        MainActivity.pcReachable = true;
        if (o != null && o.has("frameAgeMs")) MainActivity.pcFrameAgeMs = frameAgeMs;
        if (o != null && o.has("control")) MainActivity.pcControl = Boolean.valueOf(o.optBoolean("control", false));
        if (o != null && o.has("frameAgeMs")) {
            Object fa = o.opt("frameAgeMs");
            if (fa instanceof Number) frameAgeMs = ((Number) fa).longValue();
            else if (fa instanceof String) {
                try { frameAgeMs = Long.parseLong(((String) fa).trim()); } catch (Exception ignored) { }
            }
        }
        boolean fresh = frameAgeMs < STALE_AGE_MS;
        updateStaleChip();
        if (ok && fresh && fps > 0 && System.currentTimeMillis() - lockedAt > 4000) clearLocked();
        if (ok && fresh) {
            connPill.setText(fps > 0 ? ("متصل · \u202A" + Math.round(fps) + " fps\u202C") : "متصل");
            connPill.setTextColor(Ui.OK);
        } else if (ok) {
            // the PC is up and answering, but its own newest frame is old: the pill must not sell
            // a frame rate the picture is not getting. The picture has its own mark; the
            // connection chip is not the place for a picture statement.
            Lang.set(connPill, "مفيش صورة");
            connPill.setTextColor(Ui.TEXT2);
        } else {
            Lang.set(connPill, "واقف");
            connPill.setTextColor(Ui.TEXT2);
        }
        // the PC answered, so the connection is up whatever the picture is doing
        act.setStatus("متصل", true);
    }

    /** Test hook: one /status answer through the same path the poll uses. */
    public void statusFrameForTest(int w, int h, double fps, boolean ok) {
        applyStatus(w, h, fps, ok, null);
    }

    /** Test hook: one /status answer that carries the PC's frame age, as the PC build will. */
    public void statusFrameAgeForTest(int w, int h, double fps, boolean ok, long ageMs) {
        try {
            JSONObject o = new JSONObject();
            o.put("frameAgeMs", ageMs);
            applyStatus(w, h, fps, ok, o);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /** The PC's own account of which display it is capturing. Shown only when that is not the one
     *  he picked, because a chip that says «شاشة 2» over a picture of شاشة 1 is the worst kind of
     *  wrong: it looks answered. monActual is 0 when the display he picked is gone. */
    private void applyMonitorTruth(int actual, boolean monOk) {
        if (monNote == null) return;
        String note = null;
        if (monIndex > 0) {
            if (!monOk) note = "الكمبيوتر مش قادر يبعت شاشة " + arNum(monIndex);
            else if (actual == 0) note = "شاشة " + arNum(monIndex) + " مش موجودة دلوقتي";
            else if (actual > 0 && actual != monIndex) {
                note = "بيبعت شاشة " + arNum(actual) + " بدل شاشة " + arNum(monIndex);
            }
        }
        if (note == null) {
            if (monNote.getVisibility() != View.GONE) monNote.setVisibility(View.GONE);
            return;
        }
        if (!note.contentEquals(monNote.getText())) monNote.setText(note);
        if (monNote.getVisibility() != View.VISIBLE) monNote.setVisibility(View.VISIBLE);
    }

    /** Test hook: what the note under the monitor chips says, or "" when it is hidden. */
    /** Test hook: the mirror can be pinched (a merged 3840-wide picture is unreadable otherwise). */
    public boolean mirrorZoomForTest() {
        if (web == null) return false;
        WebSettings ws = web.getSettings();
        return ws.supportZoom() && ws.getBuiltInZoomControls();
    }

    /** Test hook: the mirror frame on screen, in pixels, so a mock picture lands exactly in it. */
    public int[] mirrorRectForTest() {
        if (streamFrame == null) return null;
        int[] loc = new int[2];
        streamFrame.getLocationOnScreen(loc);
        return new int[]{loc[0], loc[1], streamFrame.getWidth(), streamFrame.getHeight()};
    }

    public String monitorNoteForTest() {
        if (monNote == null || monNote.getVisibility() != View.VISIBLE) return "";
        return monNote.getText().toString();
    }

    /** Test hook: one /status answer that names the display actually captured. */
    public void statusMonitorForTest(int count, int mon, int actual, boolean monOk) {
        try {
            JSONObject o = new JSONObject();
            o.put("monitors", count);
            o.put("mon", mon);
            o.put("monActual", actual);
            o.put("monOk", monOk);
            applyStatus(1920, 1080, 18, true, o);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /** Test hook: the size chip, exactly as drawn. */
    public String sizeChipForTest() { return resPill.getText().toString(); }

    /** Test hook: the connection pill, exactly as drawn. */
    public String connPillForTest() { return connPill.getText().toString(); }

    private void pollStatus() {
        final String base = act.pcBase();
        if (base.length() < 8) return;
        // one poll in flight at a time: a slow answer must not stack threads on top of itself
        if (polling) return;
        polling = true;
        new Thread(new Runnable() {
            public void run() {
                try {
                    JSONObject o = Net.get(base, "/status");
                    final int w = o.optInt("w", 0);
                    final int h = o.optInt("h", 0);
                    final double fps = o.optDouble("fps", 0);
                    final boolean ok = o.optBoolean("ok", true);
                    act.runOnUiThread(new Runnable() {
                        public void run() { applyStatus(w, h, fps, ok, o); }
                    });
                } catch (final Exception e) {
                    final String why = e.getMessage() == null ? "" : e.getMessage();
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            // a refusal that names the code means the PC's code moved: ask for the
                            // new one now instead of sitting on a dead link
                            if (MainActivity.codeError(why)) act.maybeRefreshCode(true);
                            onPollFailed(why);
                        }
                    });
                } finally {
                    polling = false;
                }
            }
        }).start();
    }
}
