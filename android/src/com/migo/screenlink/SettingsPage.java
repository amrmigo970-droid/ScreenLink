package com.migo.screenlink;

import android.graphics.Color;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** Settings, in the approved order: code, saved device, appearance, control, audio and frames. */
public class SettingsPage {
    private final MainActivity act;
    private final ScrollView scroll;
    private final LinearLayout root;
    private final LinearLayout page;
    private EditText codeField;
    private TextView codeStatus;

    public SettingsPage(MainActivity a) {
        act = a;
        scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);

        root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(Ui.dp(a, 16), Ui.dp(a, 4), Ui.dp(a, 16), Ui.dp(a, 20));
        scroll.addView(root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        page = a.pageFrame("الإعدادات", null);
        // the design's settings header is the title alone: the connection state lives in the card
        try {
            LinearLayout h0 = (LinearLayout) page.getChildAt(0);
            LinearLayout r0 = (LinearLayout) h0.getChildAt(0);
            r0.getChildAt(r0.getChildCount() - 1).setVisibility(View.GONE);
        } catch (Exception ignored) { }
        a.sheetOf().addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ---------------- 1. الاتصال ----------------
        final String host = MainActivity.hostFromUrl(act.savedUrl());
        String pcName = "";
        if (host.length() > 0) {
            try { pcName = Pairing.find(act.prefs(), host, portOfSaved()).optString("name", ""); } catch (Exception ignored) { }
        }
        LinearLayout conn = card("الاتصال", R.drawable.ic_wifi, null);
        cardNote(conn, act.statusOn() ? "متصل" : "غير متصل");
        LinearLayout nameRow = new LinearLayout(a);
        nameRow.setOrientation(LinearLayout.HORIZONTAL);
        nameRow.setGravity(Gravity.CENTER_VERTICAL);
        nameRow.setPadding(0, Ui.dp(a, 2), 0, 0);
        TextView connLabel = Ui.text(a, "الكمبيوتر", 11, Ui.TEXT3, false);
        connLabel.setGravity(Gravity.RIGHT);
        nameRow.addView(connLabel);
        TextView connName = Ui.text(a, pcName.length() > 0 ? pcName : (host.length() > 0 ? host : "مفيش جهاز محفوظ لسه"), 15, Ui.TEXT, true);
        connName.setGravity(Gravity.LEFT);
        connName.setLayoutDirection(View.LAYOUT_DIRECTION_LOCALE);
        nameRow.addView(connName, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        conn.addView(nameRow);

        LinearLayout autoRow = new LinearLayout(a);
        autoRow.setOrientation(LinearLayout.HORIZONTAL);
        autoRow.setGravity(Gravity.CENTER_VERTICAL);
        autoRow.setPadding(0, Ui.dp(a, 5), 0, 0);
        TextView autoLabel = Ui.text(a, "وصل تلقائي لما أفتح التطبيق", 13, Ui.TEXT, true);
        autoLabel.setGravity(Gravity.RIGHT);
        autoRow.addView(autoLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final FrameLayout autoToggle = Ui.toggle(a);
        Ui.setToggle(autoToggle, !AutoLink.blocked(act.prefs()));
        autoToggle.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                boolean wasBlocked = AutoLink.blocked(act.prefs());
                AutoLink.setBlocked(act.prefs(), !wasBlocked);
                Ui.setToggle(autoToggle, wasBlocked);
            }
        });
        autoRow.addView(autoToggle);
        conn.addView(autoRow);


        TextView again = Ui.text(a, "دوّر على الكمبيوتر من جديد", 13, Ui.TEXT, true);
        again.setGravity(Gravity.CENTER);
        again.setPadding(Ui.dp(a, 12), Ui.dp(a, 9), Ui.dp(a, 12), Ui.dp(a, 9));
        again.setBackground(Ui.round(a, 0x00000000, Ui.STROKE, 14));
        again.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.ic_refresh, 0);
        again.setCompoundDrawablePadding(Ui.dp(a, 7));
        again.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(Ui.TEXT2));
        again.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                ScreenPage sp = act.screenPageForTest();
                if (sp != null) sp.refreshDiscovery();
                Toast.makeText(act, Lang.t("بيدوّر على الكمبيوتر"), Toast.LENGTH_SHORT).show();
            }
        });
        LinearLayout.LayoutParams againLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        againLp.setMargins(0, Ui.dp(a, 8), 0, 0);
        conn.addView(again, againLp);
        add(conn);

        // ---------------- 2. كود الاتصال ----------------
        LinearLayout codeCard = badgeCard("كود الاتصال", R.drawable.ic_link2, "بيتطلب مرة واحدة", null);
        final String[] keepLabels = new String[]{"كود ثابت", "كود متغيّر"};
        // ---- the language: Arabic or English, saved, and the page redraws at once
        TextView langTitle = Ui.text(a, "اللغة", 13, Ui.TEXT, true);
        langTitle.setGravity(Gravity.RIGHT);
        LinearLayout langCard = Ui.card(a);
        langCard.setPadding(Ui.dp(a, 16), Ui.dp(a, 14), Ui.dp(a, 16), Ui.dp(a, 14));
        langCard.addView(langTitle);
        final String[] langLabels = new String[]{"عربي", "إنجليزي"};
        LinearLayout langSeg = Ui.segment(a, langLabels, Lang.en() ? 1 : 0, new View.OnClickListener() {
            public void onClick(View v) {
                Object tag = v.getTag();
                boolean wantEn = tag instanceof Integer && ((Integer) tag).intValue() == 1;
                if (wantEn == Lang.en()) return;
                Lang.set(act, wantEn);
                act.recreate();
            }
        });
        LinearLayout.LayoutParams langLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        langLp.setMargins(0, Ui.dp(a, 8), 0, 0);
        langCard.addView(langSeg, langLp);
        root.addView(langCard, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout keepSeg = Ui.segment(a, keepLabels, "saved".equals(act.keepMode()) ? 0 : 1, new View.OnClickListener() {
            public void onClick(View v) {
                Object tag = v.getTag();
                int i = tag instanceof Integer ? ((Integer) tag).intValue() : 1;
                act.setKeepMode(i == 0 ? "saved" : "session");
            }
        });
        LinearLayout.LayoutParams keepLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        keepLp.setMargins(0, Ui.dp(a, 8), 0, 0);
        codeCard.addView(keepSeg, keepLp);

        LinearLayout codeRow = new LinearLayout(a);
        codeRow.setOrientation(LinearLayout.HORIZONTAL);
        codeRow.setGravity(Gravity.CENTER_VERTICAL);
        // a code is a word, not a sentence: it stays on the left of its row in both directions
        codeRow.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        codeRow.setPadding(0, Ui.dp(a, 8), 0, 0);

        View refreshCode = roundIcon(R.drawable.ic_refresh, Ui.TEXT2, Ui.CARD2);
        refreshCode.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { changeCode(); }
        });
        codeRow.addView(refreshCode, new LinearLayout.LayoutParams(Ui.dp(a, 44), Ui.dp(a, 44)));

        View saveCode = roundIcon(R.drawable.ic_copy, Ui.TEXT2, Ui.CARD2);
        saveCode.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                android.content.ClipboardManager cm = (android.content.ClipboardManager)
                        a.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("code",
                        codeField.getText().toString()));
                Toast.makeText(a, Lang.t("اتنسخ"), Toast.LENGTH_SHORT).show();
            }
        });
        LinearLayout.LayoutParams saveLp = new LinearLayout.LayoutParams(Ui.dp(a, 44), Ui.dp(a, 44));
        saveLp.setMarginStart(Ui.dp(a, 8));
        codeRow.addView(saveCode, saveLp);

        LinearLayout field = new LinearLayout(a);
        field.setOrientation(LinearLayout.HORIZONTAL);
        field.setGravity(Gravity.CENTER_VERTICAL);
        field.setBackground(Ui.solid(a, 0xFF0F1216, 14));
        field.setPadding(Ui.dp(a, 14), 0, Ui.dp(a, 14), 0);
        final String code = MainActivity.codeOf(act.savedUrl());
        // editable: he types his own code and it stays
        codeField = new EditText(a);
        codeField.setText(code);
        Lang.hint(codeField, "اكتب الكود بنفسك");
        codeField.setTextSize(17);
        codeField.setLetterSpacing(0.22f);
        codeField.setTextColor(Ui.TEXT);
        codeField.setHintTextColor(Ui.TEXT3);
        codeField.setSingleLine(true);
        codeField.setBackground(null);
        codeField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        codeField.setTextDirection(View.TEXT_DIRECTION_LTR);
        codeField.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
        field.addView(codeField, new LinearLayout.LayoutParams(0, Ui.dp(a, 44), 1f));
        LinearLayout.LayoutParams fieldLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        fieldLp.setMarginStart(Ui.dp(a, 8));
        codeRow.addView(field, fieldLp);
        codeField.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent e) {
                if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                        || (e != null && e.getKeyCode() == android.view.KeyEvent.KEYCODE_ENTER)) {
                    if (changedCode(codeField)) applyCustomCode(codeField, codeStatus);
                    return true;
                }
                return false;
            }
        });
        codeField.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            public void onFocusChange(View v, boolean hasFocus) {
                if (!hasFocus && changedCode(codeField)) applyCustomCode(codeField, codeStatus);
            }
        });
        codeCard.addView(codeRow);

        codeStatus = Ui.text(a, "", 10, Ui.TEXT3, false);
        codeStatus.setGravity(Gravity.RIGHT);
        codeStatus.setVisibility(View.GONE);
        codeCard.addView(codeStatus);
        codeCard.addView(caption("كود جديد كل مرة، أو اختار «كود ثابت» واكتب كودك بنفسك."));
        add(codeCard);

        // ---------------- 3. الشاشة ----------------
        LinearLayout scr = card("الشاشة", R.drawable.ic_tab_screen, null);
        final int[] quals = new int[]{1920, 1280, 854};
        int qNow = act.prefs().getInt("quality_w", 1920);
        scr.addView(segRow("الجودة الافتراضية", new String[]{"1080p", "720p", "أقل"},
                qNow >= 1920 ? 0 : (qNow >= 1280 ? 1 : 2), new View.OnClickListener() {
            public void onClick(View v) {
                Object tag = v.getTag();
                int i = tag instanceof Integer ? ((Integer) tag).intValue() : 0;
                act.prefs().edit().putInt("quality_w", quals[i]).apply();
                // the PC is the one that decides its own quality, so ask it now and let it answer
                ScreenPage.sendQuality(act, quals[i], 80);
                act.restyle();
            }
        }));
        scr.addView(segRow("معدل الإطارات", new String[]{"30", "60"},
                act.prefs().getInt("fps", 30) >= 60 ? 1 : 0, new View.OnClickListener() {
            public void onClick(View v) {
                Object tag = v.getTag();
                int i = tag instanceof Integer ? ((Integer) tag).intValue() : 0;
                act.prefs().edit().putInt("fps", i == 1 ? 60 : 30).apply();
                act.restyle();
            }
        }));
        // «تبدأ المشاركة على طول» lives in the screen card, where the design puts it
        LinearLayout shareRow = new LinearLayout(a);
        shareRow.setOrientation(LinearLayout.HORIZONTAL);
        shareRow.setGravity(Gravity.CENTER_VERTICAL);
        shareRow.setPadding(0, Ui.dp(a, 3), 0, 0);
        TextView shareLabel = Ui.text(a, "تبدأ المشاركة على طول", 13, Ui.TEXT, true);
        shareLabel.setGravity(Gravity.RIGHT);
        shareRow.addView(shareLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final FrameLayout shareToggle = Ui.toggle(a);
        Ui.setToggle(shareToggle, act.prefs().getBoolean("auto_share", false));
        shareToggle.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                boolean on = !act.prefs().getBoolean("auto_share", false);
                act.prefs().edit().putBoolean("auto_share", on).apply();
                Ui.setToggle(shareToggle, on);
            }
        });
        shareRow.addView(shareToggle);
        scr.addView(shareRow);
        add(scr);

        // ---------------- 4. الكاميرا ----------------
        LinearLayout cam = card("الكاميرا", R.drawable.ic_camera, null);
        cam.addView(segRow("الكاميرا الافتراضية", new String[]{"الخلفية", "الأمامية"},
                act.prefs().getInt("cam_facing", 1) == 0 ? 1 : 0, new View.OnClickListener() {
            public void onClick(View v) {
                Object tag = v.getTag();
                int i = tag instanceof Integer ? ((Integer) tag).intValue() : 0;
                act.prefs().edit().putInt("cam_facing", i == 1 ? 0 : 1).apply();
                act.restyle();
            }
        }));
        LinearLayout micRow = new LinearLayout(a);
        micRow.setOrientation(LinearLayout.HORIZONTAL);
        micRow.setGravity(Gravity.CENTER_VERTICAL);
        micRow.setPadding(0, Ui.dp(a, 3), 0, 0);
        TextView micLabel = Ui.text(a, "الميكروفون مع الكاميرا", 13, Ui.TEXT, true);
        micLabel.setGravity(Gravity.RIGHT);
        micRow.addView(micLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final FrameLayout micToggle = Ui.toggle(a);
        Ui.setToggle(micToggle, act.prefs().getBoolean("cam_mic", true));
        micToggle.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                boolean on = !act.prefs().getBoolean("cam_mic", true);
                act.prefs().edit().putBoolean("cam_mic", on).apply();
                Ui.setToggle(micToggle, on);
            }
        });
        micRow.addView(micToggle);
        cam.addView(micRow);
        add(cam);

        // ---------------- 5. الألوان ----------------
        LinearLayout lookCard = card("الألوان", R.drawable.ic_palette, null);
        cardNote(lookCard, "الافتراضي برتقالي");
        LinearLayout lookRow = new LinearLayout(a);
        lookRow.setOrientation(LinearLayout.HORIZONTAL);
        lookRow.setGravity(Gravity.CENTER_VERTICAL);
        lookRow.setPadding(0, Ui.dp(a, 8), 0, 0);
        TextView lookLabel = Ui.text(a, "لون التطبيق", 13, Ui.TEXT, true);
        lookLabel.setGravity(Gravity.RIGHT);
        lookRow.addView(lookLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout dots = new LinearLayout(a);
        dots.setOrientation(LinearLayout.HORIZONTAL);
        dots.setGravity(Gravity.CENTER);
        dots.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        lookRow.addView(dots, new LinearLayout.LayoutParams(Ui.dp(a, 200), ViewGroup.LayoutParams.WRAP_CONTENT));
        int current = act.prefs().getInt("accent", Ui.ACCENT_DEFAULT);
        for (int i = 0; i < Ui.PALETTE.length; i++) {
            final int idx = i;
            FrameLayout ring = new FrameLayout(a);
            View dot = new View(a);
            dot.setBackground(Ui.solid(a, Ui.PALETTE[i], 20));
            FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(Ui.dp(a, 25), Ui.dp(a, 25));
            dlp.gravity = Gravity.CENTER;
            ring.addView(dot, dlp);
            if (i == current) {
                // the tick sits on the dot's bottom-right corner, like the design
                FrameLayout badge = new FrameLayout(a);
                badge.setBackground(Ui.solid(a, 0xFF16181C, 9));
                ImageView check = new ImageView(a);
                check.setImageResource(R.drawable.ic_check);
                check.setColorFilter(Ui.ACC_A);
                FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(Ui.dp(a, 9), Ui.dp(a, 9));
                clp.gravity = Gravity.CENTER;
                badge.addView(check, clp);
                FrameLayout.LayoutParams blp2 = new FrameLayout.LayoutParams(Ui.dp(a, 18), Ui.dp(a, 18));
                blp2.gravity = Gravity.BOTTOM | Gravity.RIGHT;
                blp2.setMargins(0, 0, Ui.dp(a, 2), Ui.dp(a, 1));
                ring.addView(badge, blp2);
            }
            ring.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    act.prefs().edit().putInt("accent", idx).apply();
                    // the icon has its own section now: the app colour must not change it
                    act.restyle();
                }
            });
            dots.addView(ring, new LinearLayout.LayoutParams(0, Ui.dp(a, 34), 1f));
        }
        lookCard.addView(lookRow);
        // «لون الأيقونة»: صف تاني جوّه كارت الألوان، وله ثماني أيقونات حقيقية مش مربوطة بلون التطبيق
        TextView iconLabel = Ui.text(a, "لون الأيقونة", 13, Ui.TEXT, true);
        iconLabel.setGravity(Gravity.RIGHT);
        LinearLayout.LayoutParams iconLabelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        iconLabelLp.setMargins(0, Ui.dp(a, 16), 0, 0);
        lookCard.addView(iconLabel, iconLabelLp);
        final String[] iconNames = new String[]{"grey", "pink", "red", "blue", "purple", "green", "lime", "amber"};
        final int[] iconDrawables = new int[]{R.drawable.ic_pick_grey, R.drawable.ic_pick_pink,
                R.drawable.ic_pick_red, R.drawable.ic_pick_blue, R.drawable.ic_pick_purple,
                R.drawable.ic_pick_green, R.drawable.ic_pick_lime, R.drawable.ic_pick_amber};
        int iconNow = act.prefs().getInt("icon", 7);
        LinearLayout iconRow = new LinearLayout(a);
        iconRow.setOrientation(LinearLayout.HORIZONTAL);
        iconRow.setGravity(Gravity.CENTER);
        iconRow.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        iconRow.setPadding(0, Ui.dp(a, 8), 0, 0);
        for (int i = 0; i < iconNames.length; i++) {
            final int idx = i;
            FrameLayout box = new FrameLayout(a);
            box.setBackground(Ui.round(a, idx == iconNow ? 0x1AF0B44A : 0x0AFFFFFF,
                    idx == iconNow ? 0x66F0B44A : 0x332A2C30, 12));
            ImageView iv = new ImageView(a);
            iv.setImageResource(iconDrawables[idx]);
            FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(Ui.dp(a, 34), Ui.dp(a, 34));
            ilp.gravity = Gravity.CENTER;
            box.addView(iv, ilp);
            box.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    act.prefs().edit().putInt("icon", idx).apply();
                    IconSync.apply(act, idx);       // the real launcher alias, this one and no other
                    android.view.ViewGroup parent = (android.view.ViewGroup) v.getParent();
                    for (int k = 0; k < parent.getChildCount(); k++) {
                        View sib = parent.getChildAt(k);
                        sib.setBackground(Ui.round(act, k == idx ? 0x1AF0B44A : 0x0AFFFFFF,
                                k == idx ? 0x66F0B44A : 0x332A2C30, 12));
                    }
                }
            });
            iconRow.addView(box, new LinearLayout.LayoutParams(0, Ui.dp(a, 44), 1f));
        }
        lookCard.addView(iconRow);



        LinearLayout themeSeg = new LinearLayout(a);
        themeSeg.setOrientation(LinearLayout.HORIZONTAL);
        themeSeg.setBackground(Ui.solid(a, Ui.CARD2, 14));
        themeSeg.setPadding(Ui.dp(a, 4), Ui.dp(a, 4), Ui.dp(a, 4), Ui.dp(a, 4));
        String[] themes = new String[]{"داكن", "فاتح", "حسب النظام"};
        String[] modes = new String[]{Ui.THEME_DARK, Ui.THEME_LIGHT, Ui.THEME_SYSTEM};
        String now = act.themeMode();
        for (int i = 0; i < themes.length; i++) {
            final String tmode = modes[i];
            TextView t = segChip(themes[i], tmode.equals(now));
            t.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { act.setThemeMode(tmode); }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(a, 40), 1f);
            if (i > 0) lp.setMarginStart(Ui.dp(a, 4));
            themeSeg.addView(t, lp);
        }
        LinearLayout.LayoutParams tslp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tslp.setMargins(0, Ui.dp(a, 12), 0, 0);
        lookCard.addView(themeSeg, tslp);

        // the language switch is hidden until English is a real language: half a language
        // offered as a choice is worse than Arabic alone

        add(lookCard);

        // ---------------- the saved device ----------------
        LinearLayout devCard = card("الجهاز المحفوظ", R.drawable.ic_tab_screen,
                host.length() == 0 ? "مفيش جهاز محفوظ لسه" : host);
        if (host.length() > 0) {
            // quiet, and behind a confirm: it drops the saved machine for good
            TextView forget = Ui.text(a, "انسَ الجهاز المحفوظ", 12, Ui.TEXT3, false);
            forget.setGravity(Gravity.RIGHT);
            forget.setPadding(0, Ui.dp(a, 14), 0, Ui.dp(a, 2));
            forget.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { confirmForget(); }
            });
            Ui.press(forget);
            devCard.addView(forget);
        }
        add(devCard);

        // ---------------- remote control ----------------
        LinearLayout ctl = card("أوامر من الكمبيوتر للتليفون", R.drawable.ic_cursor, "لمس وكتابة جوه تطبيقات التليفون");
        LinearLayout ctlRow = new LinearLayout(a);
        ctlRow.setOrientation(LinearLayout.HORIZONTAL);
        ctlRow.setGravity(Gravity.CENTER_VERTICAL);
        ctlRow.setPadding(0, Ui.dp(a, 10), 0, 0);
        final FrameLayout ctlToggle = Ui.toggle(a);
        Ui.setToggle(ctlToggle, LinkAccessibilityService.isOn());
        ctlRow.addView(ctlToggle);
        TextView ctlState = Ui.text(a, LinkAccessibilityService.isOn() ? "شغال" : "مقفول — دوس عليه", 12, Ui.TEXT2, false);
        ctlState.setGravity(Gravity.RIGHT);
        ctlState.setPadding(Ui.dp(a, 10), 0, 0, 0);
        ctlRow.addView(ctlState, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        View.OnClickListener openAcc = new View.OnClickListener() {
            public void onClick(View v) {
                try {
                    act.startActivity(new android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));
                    Toast.makeText(act, Lang.t("اختار ScreenLink وشغّله"), Toast.LENGTH_LONG).show();
                } catch (Exception e) {
                    Toast.makeText(act, Lang.t("مقدرتش أفتح الإعدادات"), Toast.LENGTH_SHORT).show();
                }
            }
        };
        ctlToggle.setOnClickListener(openAcc);
        ctlRow.setOnClickListener(openAcc);
        ctl.addView(ctlRow);
        ctl.addView(caption("لأوامر الكمبيوتر للتليفون: لمس وكتابة جوه تطبيقات التليفون. التحكم في الماوس والكيبورد بيشتغل من غيره، وأندرويد لازم يتفعّل بإيدك مرة واحدة."));
        add(ctl);

        // ---------------- audio and frames ----------------
        LinearLayout av = card("الصوت والفريم", R.drawable.ic_vol_up, "اللي بيتبعت مع الشاشة");
        LinearLayout muteRow = new LinearLayout(a);
        muteRow.setOrientation(LinearLayout.HORIZONTAL);
        muteRow.setGravity(Gravity.CENTER_VERTICAL);
        muteRow.setPadding(0, Ui.dp(a, 12), 0, 0);
        TextView muteLabel = Ui.text(a, "صوت الكمبيوتر", 13, Ui.TEXT, true);
        muteLabel.setGravity(Gravity.RIGHT);
        muteRow.addView(muteLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final FrameLayout muteToggle = Ui.toggle(a);
        Ui.setToggle(muteToggle, !AudioStream.muted);
        muteToggle.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                AudioStream.setMuted(!AudioStream.muted);
                Ui.setToggle(muteToggle, !AudioStream.muted);
            }
        });
        muteRow.addView(muteToggle);
        av.addView(muteRow);
        av.addView(caption("بيشتغل من أزرار الصوت في الشاشة كمان."));

        final TextView fpsVal = valueChip("\u202A" + act.prefs().getInt("fps", 30) + " fps\u202C");
        fpsVal.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                int f = act.prefs().getInt("fps", 30);
                f = f == 30 ? 24 : (f == 24 ? 15 : 30);
                act.prefs().edit().putInt("fps", f).apply();
                fpsVal.setText("\u202A" + f + " fps\u202C");
            }
        });
        av.addView(valueRow("أعلى فريم", fpsVal));

        av.addView(caption("جودة الشاشة اللي بتشوفها وجودة اللي بتبعت الاتنين في زرار الجودة في تاب الشاشة."));
        av.addView(caption("تأخير الصوت بيتظبط لوحده حسب الشبكة."));
        add(av);

        String vn = "1.35";
        try { vn = a.getPackageManager().getPackageInfo(a.getPackageName(), 0).versionName; } catch (Exception ignored) { }
        TextView ver = Ui.text(a, "ScreenLink  " + vn, 11, Ui.TEXT3, false);
        ver.setGravity(Gravity.CENTER);
        ver.setPadding(0, Ui.dp(a, 18), 0, 0);
        root.addView(ver);
    }

    /** One row of the code choice: a title, a reason, and an amber dot on the active one. */
    private View codeChoice(final String title, final String sub, boolean active) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(act, 14), Ui.dp(act, 12), Ui.dp(act, 14), Ui.dp(act, 12));
        row.setBackground(Ui.solid(act, active ? 0x1FF0B44A : Ui.CARD2, 14));
        LinearLayout texts = new LinearLayout(act);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView t = Ui.text(act, title, 14, active ? Ui.ACC_A : Ui.TEXT, true);
        t.setGravity(Gravity.RIGHT);
        texts.addView(t);
        TextView d = Ui.text(act, sub, 10, active ? Ui.ACC_A : Ui.TEXT3, false);
        d.setGravity(Gravity.RIGHT);
        d.setPadding(0, Ui.dp(act, 3), 0, 0);
        texts.addView(d);
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView dot = Ui.text(act, active ? "\u25CF" : "\u25CB", 14, active ? Ui.ACC_A : Ui.TEXT3, false);
        row.addView(dot);
        row.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                act.setKeepMode(title.equals("ثابت") ? "saved" : "session");
                act.restyle();
            }
        });
        Ui.press(row);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, Ui.dp(act, 6), 0, 0);
        row.setLayoutParams(lp);
        return row;
    }

    private void confirmForget() {
        LinearLayout box = Ui.dialogCard(act);
        box.setLayoutDirection(Ui.EN ? View.LAYOUT_DIRECTION_LTR : View.LAYOUT_DIRECTION_RTL);
        TextView q = Ui.text(act, "أنسى الجهاز المحفوظ؟", 16, Ui.TEXT, true);
        q.setGravity(Gravity.CENTER);
        box.addView(q);
        TextView sub = Ui.text(act, "العنوان والكود والاقتران هيتشالوا، وهتحتاج توصل من الأول.", 11, Ui.TEXT2, false);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, Ui.dp(act, 8), 0, 0);
        box.addView(sub);
        TextView yes = Ui.text(act, "أنساه", 14, Ui.DANGER, true);
        yes.setGravity(Gravity.CENTER);
        yes.setPadding(0, Ui.dp(act, 14), 0, Ui.dp(act, 12));
        yes.setBackground(Ui.round(act, Ui.CARD2, 0, 14));
        box.addView(yes);
        TextView no = Ui.text(act, "لأ", 13, Ui.TEXT2, false);
        no.setGravity(Gravity.CENTER);
        no.setPadding(0, Ui.dp(act, 12), 0, 0);
        box.addView(no);
        final android.app.AlertDialog d = Ui.dialog(act, box);
        yes.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { d.dismiss(); act.forgetSavedPc(); }
        });
        no.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { d.dismiss(); }
        });
        d.show();
    }

    /** «غيّر الكود» is the same call as «حفظ الكود», with a fresh code of the PC's own shape:
     *  one path to the PC, not two. */
    private void changeCode() {
        if (codeField == null) return;
        String c = randomCode(8);
        for (int i = 0; i < 5 && Pairing.takenByOther(act.prefs(), c,
                MainActivity.hostFromUrl(act.savedUrl()), portOfSaved()); i++) {
            c = randomCode(8);
        }
        codeField.setText(c);
        applyCustomCode(codeField, codeStatus);
    }

    private static final String CODE_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

    private static String randomCode(int n) {
        java.security.SecureRandom r = new java.security.SecureRandom();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(CODE_CHARS.charAt(r.nextInt(CODE_CHARS.length())));
        return sb.toString();
    }

    private int portOfSaved() {
        try {
            int q = android.net.Uri.parse(MainActivity.normalized(act.savedUrl())).getPort();
            if (q > 0) return q;
        } catch (Exception ignored) { }
        return 8731;
    }

    /** The one place a typed code is applied: checked here, then sent to the PC, which is the
     *  only one that can accept it. Its reply decides the inline line, and on success the app
     *  saves the returned link and reconnects at once, because every open route just dropped. */
    private void applyCustomCode(final EditText field, final TextView status) {
        String c = field.getText() == null ? "" : field.getText().toString().trim();
        if (c.length() == 0) { codeStatus(status, "اكتب الكود الأول", true); return; }
        if (c.length() < 4) { codeStatus(status, "الكود أقصر من ٤ حروف", true); return; }
        if (c.length() > 32) { codeStatus(status, "الكود أطول من ٣٢ حرف", true); return; }
        if (!c.matches("[A-Za-z0-9]+")) { codeStatus(status, "حروف وأرقام إنجليزي بس، من غير رموز", true); return; }
        final String host = MainActivity.hostFromUrl(act.savedUrl());
        if (host.length() == 0) {
            codeStatus(status, "مفيش جهاز محفوظ لسه، اتوصل من شاشة البداية الأول", true);
            return;
        }
        int port = 8731;
        try {
            int q = android.net.Uri.parse(MainActivity.normalized(act.savedUrl())).getPort();
            if (q > 0) port = q;
        } catch (Exception ignored) { }
        final int fport = port;
        if (Pairing.takenByOther(act.prefs(), c, host, fport)) {
            codeStatus(status, "الكود ده مستخدم على كمبيوتر تاني محفوظ عندك", true);
            return;
        }
        final String current = MainActivity.codeOf(act.savedUrl());
        final String next = c;
        codeStatus(status, "بيتبعت للكمبيوتر…", false);
        new Thread(new Runnable() {
            public void run() {
                final org.json.JSONObject reply = Pairing.setCode(host, fport, current, next);
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (reply == null) { codeStatus(status, "مش قادر أوصل للكمبيوتر", true); return; }
                        if (!reply.optBoolean("ok", false)) {
                            String e = reply.optString("error", "");
                            if ("too_short".equals(e)) codeStatus(status, "الكود أقصر من ٤ حروف", true);
                            else if ("too_long".equals(e)) codeStatus(status, "الكود أطول من ٣٢ حرف", true);
                            else if ("bad_chars".equals(e)) codeStatus(status, "حروف وأرقام إنجليزي بس، من غير رموز", true);
                            else codeStatus(status, "الكمبيوتر رفض الكود", true);
                            return;
                        }
                        String got = reply.optString("code", next);
                        // state:not_saved is the only value that predicts a lockout: the code
                        // works now, but a PC restart brings the old one back
                        String state = reply.optString("state", "");
                        String url = reply.optString("url", "");
                        if (url.length() < 8) url = "http://" + host + ":" + fport + "/" + got;
                        Pairing.save(act.prefs(), host, fport, got, null, null);
                        field.setText(got);
                        act.reconnectWith(url);
                        if ("not_saved".equals(state)) {
                            codeStatus(status, "اتغيّر، بس مش محفوظ على الكمبيوتر. لو قفل هيرجع الكود القديم", false);
                        } else {
                            codeStatus(status, "اتغيّر، وبيتصل من جديد بالكود الجديد", false);
                        }
                    }
                });
            }
        }, "setcode").start();
    }

    private void codeStatus(TextView t, String msg, boolean bad) {
        if (t == null) return;
        t.setText(msg);
        t.setTextColor(bad ? Ui.DANGER : Ui.ACC_INK);
        t.setVisibility(View.VISIBLE);
    }

    private void add(View v) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, Ui.dp(act, 14), 0, 0);
        root.addView(v, lp);
    }

    private LinearLayout card(String title, int iconRes, String desc) {
        LinearLayout c = new LinearLayout(act);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(Ui.dp(act, 16), Ui.dp(act, 7), Ui.dp(act, 16), Ui.dp(act, 8));
        c.setBackground(Ui.solid(act, Ui.CARD, 16));

        LinearLayout head = new LinearLayout(act);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        // first child sits at the right edge in an RTL row: the glyph, then the title
        if (iconRes != 0) {
            ImageView ic = new ImageView(act);
            ic.setImageResource(iconRes);
            ic.setColorFilter(Ui.TEXT2);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(Ui.dp(act, 17), Ui.dp(act, 17));
            ilp.setMarginEnd(Ui.dp(act, 8));
            head.addView(ic, ilp);
        }
        TextView t = Ui.text(act, title, 14, Ui.TEXT, true);
        t.setGravity(Gravity.RIGHT);
        head.addView(t);
        View gap = new View(act);
        head.addView(gap, new LinearLayout.LayoutParams(0, 1, 1f));
        c.addView(head);
        if (desc != null) {
            TextView d = Ui.text(act, desc, 11, Ui.TEXT3, false);
            d.setGravity(Gravity.RIGHT);
            d.setPadding(0, Ui.dp(act, 4), 0, 0);
            c.addView(d);
        }
        return c;
    }

    private boolean changedCode(EditText f) {
        return f != null && !f.getText().toString().trim().equals(MainActivity.codeOf(act.savedUrl()));
    }

    /** A small grey note at the far left of a card's title row, like «متصل». */
    private void cardNote(LinearLayout c, String text) {
        LinearLayout head = (LinearLayout) c.getChildAt(0);
        TextView n = Ui.text(act, text, 11, Ui.TEXT3, false);
        n.setGravity(Gravity.CENTER);
        head.addView(n);
    }

    /** A card whose title row carries a small amber badge, like «بيتطلب مرة واحدة». */
    private LinearLayout badgeCard(String title, int iconRes, String badge, String desc) {
        LinearLayout c = card(title, iconRes, desc);
        LinearLayout head = (LinearLayout) c.getChildAt(0);
        TextView b = Ui.text(act, badge, 10, Ui.ACC_A, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(Ui.dp(act, 9), Ui.dp(act, 5), Ui.dp(act, 9), Ui.dp(act, 5));
        b.setBackground(Ui.solid(act, 0x1AF0B44A, 9));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.setMarginStart(Ui.dp(act, 10));
        head.addView(b, blp);
        return c;
    }

    /** A label on the right and a segment of choices on the left. */
    private LinearLayout segRow(String label, String[] labels, int active, View.OnClickListener onPick) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Ui.dp(act, 3), 0, 0);
        TextView t = Ui.text(act, label, 13, Ui.TEXT, true);
        t.setGravity(Gravity.RIGHT);
        row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout seg = Ui.segment(act, labels, active, onPick);
        row.addView(seg, new LinearLayout.LayoutParams(
                Ui.dp(act, labels.length > 2 ? 208 : 132), ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    /** A square button with one icon in the middle. */
    private View roundIcon(int icon, int tint, int bg) {
        FrameLayout box = new FrameLayout(act);
        box.setBackground(Ui.solid(act, bg, 14));
        ImageView iv = new ImageView(act);
        iv.setImageResource(icon);
        iv.setColorFilter(tint);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Ui.dp(act, 18), Ui.dp(act, 18));
        lp.gravity = Gravity.CENTER;
        box.addView(iv, lp);
        return box;
    }

    private TextView caption(String s) {
        TextView t = Ui.text(act, s, 10, Ui.TEXT3, false);
        t.setGravity(Gravity.RIGHT);
        t.setPadding(0, Ui.dp(act, 10), 0, 0);
        return t;
    }

    private TextView segChip(String s, boolean on) {
        TextView t = Ui.text(act, s, 13, on ? Ui.ACC_INK : Ui.TEXT2, on);
        t.setGravity(Gravity.CENTER);
        t.setBackground(on ? Ui.solid(act, Ui.CARD2, 11) : Ui.solid(act, 0x00000000, 11));
        return t;
    }

    private TextView valueChip(String s) {
        TextView t = Ui.text(act, s, 12, Ui.TEXT, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(act, 12), Ui.dp(act, 7), Ui.dp(act, 12), Ui.dp(act, 7));
        t.setBackground(Ui.solid(act, Ui.CARD2, 10));
        return t;
    }

    private LinearLayout valueRow(String label, View value) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Ui.dp(act, 12), 0, 0);
        TextView t = Ui.text(act, label, 13, Ui.TEXT, true);
        t.setGravity(Gravity.RIGHT);
        row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(value);
        return row;
    }

    public View view() { return page; }

    public void refresh() {
        // rebuilt on recreate; nothing to refresh in place
    }

    /** Test hooks for the code card: what «غيّر الكود» put in the field and what the line says. */
    public String codeFieldTextForTest() { return codeField == null || codeField.getText() == null ? "" : codeField.getText().toString(); }
    public String codeStatusForTest() { return codeStatus == null || codeStatus.getVisibility() != View.VISIBLE ? "" : codeStatus.getText().toString(); }
    public void clickChangeForTest() { changeCode(); }

    public void scrollToEndForTest() {
        int max = Math.max(0, root.getHeight() - scroll.getHeight());
        scroll.scrollTo(0, max);
    }
}
