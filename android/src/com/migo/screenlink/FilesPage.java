package com.migo.screenlink;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

public class FilesPage {
    public static final int REQ_PICK = 2001;
    private final MainActivity act;
    private final LinearLayout root;
    private final LinearLayout page;
    private final TextView addr;
    private final TextView log;
    private LinearLayout flyingBox, doneBox;
    private TextView freeLine;
    private TextView flyHead, doneHead, flyEmpty, doneEmpty;
    private final LinearLayout list;
    private final TextView dirLabel;
    /** The page that is on screen, so a file pushed from the PC can put itself in it. */
    private static volatile FilesPage live;

    public FilesPage(MainActivity a) {
        act = a;
        live = this;
        root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(Ui.dp(a, 16), Ui.dp(a, 2), Ui.dp(a, 16), Ui.dp(a, 20));
        page = a.pageFrame("الملفات", null, "في الاتجاهين");
        ScrollView sc = new ScrollView(a);
        sc.setVerticalScrollBarEnabled(false);
        sc.setClipToPadding(false);
        sc.addView(root, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        a.sheetOf().addView(sc, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout up = Ui.card(a);
        up.setPadding(Ui.dp(a, 14), Ui.dp(a, 14), Ui.dp(a, 14), Ui.dp(a, 16));

        LinearLayout upHead = new LinearLayout(a);
        upHead.setOrientation(LinearLayout.HORIZONTAL);
        upHead.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = Ui.text(a, "ابعت من التليفون للكمبيوتر", 15, Ui.TEXT, true);
        t.setGravity(Gravity.RIGHT);
        upHead.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView upIcon = Ui.iconBtn(a, R.drawable.ic_upload, Ui.TEXT);
        upHead.addView(upIcon, new LinearLayout.LayoutParams(Ui.dp(a, 38), Ui.dp(a, 38)));
        up.addView(upHead);

        // the PC's own address lives on the «ملفات الكمبيوتر» card below, not in this one: the
        // design's send card is the zone and the button, nothing else
        LinearLayout addrRow = new LinearLayout(a);
        addrRow.setOrientation(LinearLayout.HORIZONTAL);
        addrRow.setGravity(Gravity.CENTER_VERTICAL);
        addrRow.setBackground(Ui.round(a, Ui.INPUT, Ui.STROKE, 12));
        addrRow.setPadding(Ui.dp(a, 12), Ui.dp(a, 11), Ui.dp(a, 12), Ui.dp(a, 11));
        addr = Ui.text(a, "—", 13, Ui.TEXT2, false);
        addr.setGravity(Gravity.RIGHT);
        addr.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        addrRow.addView(addr, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView folder = new ImageView(a);
        folder.setImageResource(R.drawable.ic_folder);
        folder.setColorFilter(Ui.TEXT3);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(Ui.dp(a, 16), Ui.dp(a, 16));
        flp.setMarginStart(Ui.dp(a, 10));
        addrRow.addView(folder, flp);

        // «اسحب الملفات وارميها هنا»: the design's zone — a dashed amber frame, the two devices
        // with an arrow between them, the line, and the amber picker button under it.
        final LinearLayout drop = new LinearLayout(a);
        drop.setOrientation(LinearLayout.VERTICAL);
        drop.setGravity(Gravity.CENTER);
        drop.setBackground(new DashedBox(a));
        drop.setPadding(Ui.dp(a, 12), Ui.dp(a, 16), Ui.dp(a, 12), Ui.dp(a, 16));

        // the design puts الكمبيوتر on the right and التليفون on the left, with the arrow between
        // them pointing at the phone: pinned LTR so the picture does not depend on the page direction
        LinearLayout devices = new LinearLayout(a);
        devices.setOrientation(LinearLayout.HORIZONTAL);
        devices.setGravity(Gravity.CENTER);
        devices.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        devices.addView(deviceChip(a, R.drawable.ic_phone, "التليفون"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView arrow = Ui.text(a, "\u2039", 18, Ui.TEXT3, false);
        arrow.setGravity(Gravity.CENTER);
        arrow.setPadding(Ui.dp(a, 10), 0, Ui.dp(a, 10), 0);
        devices.addView(arrow);
        devices.addView(deviceChip(a, R.drawable.ic_tab_screen, "الكمبيوتر"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        drop.addView(devices);

        TextView dropTitle = Ui.text(a, "اسحب الملفات وارميها هنا", 14, Ui.TEXT, true);
        dropTitle.setGravity(Gravity.CENTER);
        dropTitle.setPadding(0, Ui.dp(a, 14), 0, 0);
        drop.addView(dropTitle);
        TextView dropSub = Ui.text(a, "في الاتجاهين — الكمبيوتر والتليفون", 11, Ui.TEXT3, false);
        dropSub.setGravity(Gravity.CENTER);
        dropSub.setPadding(0, Ui.dp(a, 5), 0, 0);
        drop.addView(dropSub);
        TextView dropSub2 = Ui.text(a, "أو اسحب من نافذة الكمبيوتر على طول", 11, Ui.TEXT3, false);
        dropSub2.setGravity(Gravity.CENTER);
        dropSub2.setPadding(0, Ui.dp(a, 2), 0, 0);
        drop.addView(dropSub2);

        drop.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { pickFiles(); }
        });
        drop.setOnDragListener(new View.OnDragListener() {
            public boolean onDrag(View v, android.view.DragEvent e) {
                switch (e.getAction()) {
                    case android.view.DragEvent.ACTION_DRAG_STARTED:
                        return e.getClipDescription() != null
                                && (e.getClipDescription().hasMimeType("*/*")
                                    || e.getClipDescription().hasMimeType("text/uri-list"));
                    case android.view.DragEvent.ACTION_DRAG_ENTERED:
                        drop.setBackground(Ui.round(a, 0x1FF0B44A, 0xFFF0B44A, 14));
                        return true;
                    case android.view.DragEvent.ACTION_DRAG_EXITED:
                    case android.view.DragEvent.ACTION_DRAG_ENDED:
                        drop.setBackground(new DashedBox(a));
                        return true;
                    case android.view.DragEvent.ACTION_DROP:
                        drop.setBackground(new DashedBox(a));
                        java.util.ArrayList<Uri> dropped = new java.util.ArrayList<Uri>();
                        android.content.ClipData cd = e.getClipData();
                        if (cd != null) {
                            for (int i = 0; i < cd.getItemCount(); i++) {
                                Uri u = cd.getItemAt(i).getUri();
                                if (u != null) dropped.add(u);
                            }
                        } else if (e.getLocalState() instanceof Uri) {
                            dropped.add((Uri) e.getLocalState());
                        }
                        if (!dropped.isEmpty()) sendUris(dropped);
                        return true;
                }
                return false;
            }
        });
        LinearLayout.LayoutParams dropLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dropLp.setMargins(0, Ui.dp(a, 10), 0, 0);
        up.addView(drop, dropLp);

        // the amber picker button and the small folder button under the zone
        LinearLayout pickRow = new LinearLayout(a);
        pickRow.setOrientation(LinearLayout.HORIZONTAL);
        pickRow.setGravity(Gravity.CENTER_VERTICAL);
        pickRow.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        // the small folder square sits on the left in the design, the amber button takes the rest
        FrameLayout folderBtn = new FrameLayout(a);
        // the design draws this one as a circle, not a square card
        folderBtn.setBackground(Ui.round(a, 0xFF111213, 0xFF242528, 25));
        ImageView folderIcon = new ImageView(a);
        folderIcon.setImageResource(R.drawable.ic_folder);
        folderIcon.setColorFilter(Ui.TEXT2);
        FrameLayout.LayoutParams fiLp = new FrameLayout.LayoutParams(Ui.dp(a, 22), Ui.dp(a, 22));
        fiLp.gravity = Gravity.CENTER;
        folderBtn.addView(folderIcon, fiLp);
        folderBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { pickFiles(); }
        });
        TextView pickBtn = Ui.primaryBtn(a, "+  اختار ملف من التليفون", 0);
        pickBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { pickFiles(); }
        });
        LinearLayout.LayoutParams fbLp = new LinearLayout.LayoutParams(Ui.dp(a, 54), Ui.dp(a, 50));
        fbLp.setMarginEnd(Ui.dp(a, 10));
        pickRow.addView(folderBtn, fbLp);
        pickRow.addView(pickBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams pickLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pickLp.setMargins(0, Ui.dp(a, 10), 0, 0);
        up.addView(pickRow, pickLp);

        // «بيتبعت دلوقتي» and «وصل خلاص», the two lists the design puts under the zone
        flyHead = Ui.text(a, "بيتبعت دلوقتي", 11, Ui.TEXT3, false);
        flyHead.setGravity(Gravity.RIGHT);
        flyHead.setPadding(0, Ui.dp(a, 14), 0, 0);
        up.addView(flyHead);
        flyingBox = new LinearLayout(a);
        flyingBox.setOrientation(LinearLayout.VERTICAL);
        up.addView(flyingBox);
        flyEmpty = Ui.text(a, "مفيش حاجة بتتبعت دلوقتي", 11, Ui.TEXT3, false);
        flyEmpty.setGravity(Gravity.RIGHT);
        flyEmpty.setPadding(0, Ui.dp(a, 8), 0, 0);
        up.addView(flyEmpty);

        doneHead = Ui.text(a, "وصل خلاص", 11, Ui.TEXT3, false);
        doneHead.setGravity(Gravity.RIGHT);
        doneHead.setPadding(0, Ui.dp(a, 14), 0, 0);
        up.addView(doneHead);
        doneBox = new LinearLayout(a);
        doneBox.setOrientation(LinearLayout.VERTICAL);
        up.addView(doneBox);
        doneEmpty = Ui.text(a, "لسه مفيش ملفات وصلت", 11, Ui.TEXT3, false);
        doneEmpty.setGravity(Gravity.RIGHT);
        doneEmpty.setPadding(0, Ui.dp(a, 8), 0, 0);
        up.addView(doneEmpty);

        log = Ui.text(a, "", 11, Ui.TEXT3, false);
        log.setGravity(Gravity.CENTER);
        log.setPadding(0, Ui.dp(a, 8), 0, 0);
        up.addView(log);
        refreshEmpty();
        root.addView(up);

        LinearLayout pcCard = Ui.card(a);
        pcCard.setBackground(Glass.card(a, 22));
        pcCard.setMinimumHeight(Ui.dp(a, 332));
        LinearLayout head = new LinearLayout(a);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView t2 = Ui.text(a, "ملفات الكمبيوتر", 15, Ui.TEXT, true);
        head.addView(t2, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView refresh = Ui.text(a, "تحديث", 12, Ui.TEXT, true);
        refresh.setGravity(Gravity.CENTER);
        refresh.setBackground(Glass.card(a, 14));
        refresh.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_refresh, 0, 0, 0);
        refresh.setCompoundDrawablePadding(Ui.dp(a, 6));
        refresh.setPadding(Ui.dp(a, 12), Ui.dp(a, 8), Ui.dp(a, 12), Ui.dp(a, 8));
        refresh.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { loadList(); }
        });
        head.addView(refresh);
        pcCard.addView(head);
        LinearLayout.LayoutParams addrLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        addrLp.setMargins(0, Ui.dp(a, 10), 0, 0);
        pcCard.addView(addrRow, addrLp);
        dirLabel = Ui.text(a, "", 10, Ui.TEXT2, false);
        dirLabel.setGravity(Gravity.RIGHT);
        dirLabel.setPadding(0, Ui.dp(a, 6), 0, Ui.dp(a, 6));
        pcCard.addView(dirLabel);

        list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        pcCard.addView(list);
        freeLine = Ui.text(a, "", 11, Ui.TEXT3, false);
        freeLine.setGravity(Gravity.RIGHT);
        freeLine.setPadding(0, Ui.dp(a, 10), 0, 0);
        freeLine.setVisibility(View.GONE);
        pcCard.addView(freeLine);
        // «ملفات الكمبيوتر» stays on the tab but sits at the end, under a clear gap
        LinearLayout.LayoutParams pcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pcLp.setMargins(0, Ui.dp(a, 22), 0, Ui.dp(a, 8));
        root.addView(pcCard, pcLp);
    }

    public View view() { return page; }

    /** Fills the list with sample rows so the layout can be screenshotted without a PC. */
    public void previewList(String base) {
        try {
            String host = base.replace("http://", "").replace("https://", "");
            int slash = host.indexOf('/');
            if (slash > 0) host = host.substring(0, slash);
            addr.setText("\u202A" + host + "\u202C");
            JSONObject o = new JSONObject();
            o.put("dir", "/Downloads");
            o.put("count", 4);
            String[][] rows = {
                    {"ScreenLink-2.8.exe", "19293798", "10:12"},
                    {"notes.txt", "4300", "09:58"},
                    {"screen-2026-12-25.png", "1887436", "09:41"},
                    {"setup.pdf", "3250585", "أمس"}};
            JSONArray arr = new JSONArray();
            for (String[] r : rows) {
                JSONObject f = new JSONObject();
                f.put("name", r[0]);
                f.put("size", Long.parseLong(r[1]));
                f.put("time", r[2]);
                arr.put(f);
            }
            o.put("files", arr);
            renderList(o, null);
            Lang.set(log, "تم — اتبعت ٢ ملف");
        } catch (Exception e) {
            // preview only
        }
    }

    private String baseUrl() {
        String u = MainActivity.normalized(act.savedUrl());
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }

    public void refreshAddress() {
        String b = baseUrl();
        Lang.set(addr, b.length() > 0 ? b : "لسه مفيش لينك محفوظ — افتح الشاشة الأول");
        if (b.length() > 0) loadList();
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return s;
        }
    }

    /** A dashed amber frame, the way the design draws the drop zone. */
    private static class DashedBox extends android.graphics.drawable.Drawable {
        private final android.graphics.Paint p = new android.graphics.Paint();
        private final float radius;
        DashedBox(android.content.Context c) {
            float d = c.getResources().getDisplayMetrics().density;
            radius = 14 * d;
            p.setStyle(android.graphics.Paint.Style.STROKE);
            p.setStrokeWidth(1.4f * d);
            p.setColor(0x99F0B44A);
            p.setAntiAlias(true);
            p.setPathEffect(new android.graphics.DashPathEffect(new float[]{6 * d, 5 * d}, 0));
        }
        public void draw(android.graphics.Canvas c) {
            android.graphics.RectF r = new android.graphics.RectF(getBounds());
            r.inset(p.getStrokeWidth(), p.getStrokeWidth());
            c.drawRoundRect(r, radius, radius, p);
        }
        public void setAlpha(int a) { }
        public void setColorFilter(android.graphics.ColorFilter f) { }
        public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    /** One device chip inside the drop zone. */
    private LinearLayout deviceChip(Activity a, int icon, String label) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackground(Ui.round(a, 0xFF15161A, 0xFF26282D, 12));
        box.setPadding(0, Ui.dp(a, 12), 0, Ui.dp(a, 10));
        ImageView iv = new ImageView(a);
        iv.setImageResource(icon);
        iv.setColorFilter(Ui.TEXT2);
        box.addView(iv, new LinearLayout.LayoutParams(Ui.dp(a, 22), Ui.dp(a, 22)));
        TextView t = Ui.text(a, label, 11, Ui.TEXT2, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, Ui.dp(a, 6), 0, 0);
        box.addView(t);
        return box;
    }

    private void pickFiles() {
        if (baseUrl().length() == 0) {
            Toast.makeText(act, Lang.t("افتح الشاشة الأول عشان أعرف عنوان الكمبيوتر"), Toast.LENGTH_SHORT).show();
            return;
        }
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            act.startActivityForResult(i, REQ_PICK);
        } catch (Exception e) {
            Toast.makeText(act, Lang.t("مش قادر أفتح الملفات: ") + e, Toast.LENGTH_SHORT).show();
        }
    }

    public void onActivityResult(int req, int res, Intent data) {
        if (req != REQ_PICK || res != Activity.RESULT_OK || data == null) return;
        final java.util.ArrayList<Uri> uris = new java.util.ArrayList<Uri>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) {
                uris.add(data.getClipData().getItemAt(i).getUri());
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (uris.isEmpty()) return;
        sendUris(uris);
    }

    /** One road for both: the picker and a drop on the zone. */
    /** The in-flight list under the drop zone: one row per file, with a real bar, moving to
     *  «وصل خلاص» when it lands. */
    private final java.util.ArrayList<android.view.View> flying = new java.util.ArrayList<android.view.View>();

    private LinearLayout flightRow(String name, String meta) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        row.setBackground(Ui.round(act, 0xFF101114, 0xFF1E2024, 14));
        row.setPadding(Ui.dp(act, 10), Ui.dp(act, 10), Ui.dp(act, 10), Ui.dp(act, 10));

        // the X on the left really stops the transfer: the upload loop asks this flag between
        // blocks and drops the connection, so the row disappears and the PC gets a broken PUT
        final boolean[] cancel = new boolean[]{false};
        FrameLayout kill = new FrameLayout(act);
        kill.setBackground(Ui.solid(act, 0x16FF6B6B, 12));
        TextView x = Ui.text(act, "✕", 14, Ui.DANGER, true);
        x.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams xl = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        xl.gravity = Gravity.CENTER;
        kill.addView(x, xl);
        kill.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { cancel[0] = true; }
        });
        row.addView(kill, new LinearLayout.LayoutParams(Ui.dp(act, 34), Ui.dp(act, 34)));

        LinearLayout mid = new LinearLayout(act);
        mid.setOrientation(LinearLayout.VERTICAL);
        TextView n = Ui.text(act, name, 12, Ui.TEXT, true);
        n.setMaxLines(1);
        n.setGravity(Gravity.RIGHT);
        n.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        mid.addView(n, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout metaRow = new LinearLayout(act);
        metaRow.setOrientation(LinearLayout.HORIZONTAL);
        metaRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView m = Ui.text(act, meta, 10, Ui.TEXT3, false);
        m.setMaxLines(1);
        m.setGravity(Gravity.RIGHT);
        metaRow.addView(m, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final TextView pct = Ui.text(act, "٠٪", 10, Ui.TEXT3, false);
        pct.setPadding(Ui.dp(act, 8), 0, 0, 0);
        metaRow.addView(pct);
        mid.addView(metaRow);

        android.widget.FrameLayout track = new android.widget.FrameLayout(act);
        track.setBackground(Ui.round(act, 0xFF1A1C20, 0xFF1A1C20, 4));
        final View bar = new View(act);
        bar.setBackground(Ui.round(act, Ui.ACC_A, Ui.ACC_A, 4));
        track.addView(bar, new android.widget.FrameLayout.LayoutParams(0, Ui.dp(act, 4)));
        LinearLayout.LayoutParams trackLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(act, 4));
        trackLp.setMargins(0, Ui.dp(act, 7), 0, 0);
        mid.addView(track, trackLp);

        LinearLayout.LayoutParams midLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        midLp.setMargins(Ui.dp(act, 10), 0, Ui.dp(act, 10), 0);
        row.addView(mid, midLp);

        row.addView(typeChip(R.drawable.ic_file), new LinearLayout.LayoutParams(Ui.dp(act, 34), Ui.dp(act, 34)));

        row.setTag(new Object[]{bar, pct, track, cancel});
        return row;
    }

    /** The small square that says what kind of file it is, on the far side of the row. */
    private FrameLayout typeChip(int icon) {
        FrameLayout box = new FrameLayout(act);
        box.setBackground(Ui.solid(act, Ui.CARD2, 11));
        ImageView iv = new ImageView(act);
        iv.setImageResource(icon);
        iv.setColorFilter(Ui.TEXT2);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Ui.dp(act, 17), Ui.dp(act, 17));
        lp.gravity = Gravity.CENTER;
        box.addView(iv, lp);
        return box;
    }

    private void progressFor(android.view.View row, long sent, long total) {
        Object[] tag = (Object[]) row.getTag();
        if (tag == null || total <= 0) return;
        int p = (int) Math.min(100, sent * 100 / total);
        android.view.View bar = (android.view.View) tag[0];
        TextView pct = (TextView) tag[1];
        android.widget.FrameLayout track = (android.widget.FrameLayout) tag[2];
        pct.setText(p + "٪");
        int w = track.getWidth();
        if (w > 0) {
            android.widget.FrameLayout.LayoutParams lp = (android.widget.FrameLayout.LayoutParams) bar.getLayoutParams();
            lp.width = Math.max(1, w * p / 100);
            bar.setLayoutParams(lp);
        }
    }

    private void sendUris(final java.util.ArrayList<Uri> uris) {
        log.setText("");
        final java.util.ArrayList<android.view.View> rows = new java.util.ArrayList<android.view.View>();
        for (Uri u : uris) {
            long size = sizeOf(u);
            String meta = size < 0 ? "من التليفون للكمبيوتر" : sizeText(size) + " · من التليفون للكمبيوتر";
            android.view.View row = flightRow(displayName(u), meta);
            rows.add(row);
            if (flyingBox != null) flyingBox.addView(row, marginTop(8));
        }
        refreshEmpty();
        new Thread(new Runnable() {
            public void run() {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < uris.size(); i++) {
                    Uri u = uris.get(i);
                    String name = displayName(u);
                    final android.view.View row = rows.get(i);
                    final boolean[] cancel = (boolean[]) ((Object[]) row.getTag())[3];
                    boolean ok = false;
                    String reply = "";
                    final android.view.View mine = row;
                    progressSink = new Progress() {
                        public void on(String name, long sent, long total) {
                            final long fs = sent, ft = total;
                            act.runOnUiThread(new Runnable() {
                                public void run() { progressFor(mine, fs, ft); }
                            });
                        }
                        public boolean cancelled() { return cancel[0]; }
                    };
                    try {
                        reply = upload(u, name);
                        ok = true;
                        sb.append(name).append(" → ").append(reply).append("\n");
                    } catch (Exception e) {
                        reply = name;
                        sb.append(name).append(" → خطأ: ").append(e.getMessage()).append("\n");
                    }
                    final boolean fok = ok;
                    final String rowName = name;
                    final boolean fcancel = cancel[0];
                    final String freply = reply;
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            if (flyingBox != null) flyingBox.removeView(row);
                            refreshEmpty();
                            // a row he stopped himself is not a failure and not a delivery: it just goes
                            if (fcancel) return;
                            if (fok) addDoneRow(freply, rowName); else addFailedRow(freply);
                        }
                    });
                }
                progressSink = null;
                final String out = sb.toString().trim();
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (out.length() > 0) log.setText(out);
                        loadList();
                    }
                });
            }
        }).start();
    }

    private LinearLayout.LayoutParams marginTop(int dp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, Ui.dp(act, dp), 0, 0);
        return lp;
    }

    /** «وصل خلاص»: one row per file that landed, with a green tick on the far side. */
    /** A file the PC pushed landed on the phone: a row that says so, and a fresh list. */
    public static void onIncoming(final String name, final long size, final android.net.Uri saved) {
        final FilesPage p = live;
        if (p == null) return;
        p.act.runOnUiThread(new Runnable() {
            public void run() {
                p.addIncomingRow(name, size, saved);
                p.loadList();
            }
        });
    }

    private void addIncomingRow(String name, long size, final android.net.Uri saved) {
        if (doneBox == null) return;
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        row.setBackground(Ui.round(act, 0xFF101114, 0xFF1E2024, 14));
        row.setPadding(Ui.dp(act, 10), Ui.dp(act, 10), Ui.dp(act, 10), Ui.dp(act, 10));
        FrameLayout bin = smallBtn(R.drawable.ic_trash, Ui.TEXT2);
        bin.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                View row2 = (View) v.getParent();
                if (row2 != null && row2.getParent() instanceof ViewGroup) {
                    ((ViewGroup) row2.getParent()).removeView(row2);
                    refreshEmpty();
                }
            }
        });
        row.addView(bin, new LinearLayout.LayoutParams(Ui.dp(act, 34), Ui.dp(act, 34)));
        FrameLayout open = smallBtn(R.drawable.ic_folder, Ui.TEXT3);
        open.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openLocal(saved, name); }
        });
        LinearLayout.LayoutParams openLp = new LinearLayout.LayoutParams(Ui.dp(act, 34), Ui.dp(act, 34));
        openLp.setMarginStart(Ui.dp(act, 8));
        row.addView(open, openLp);
        LinearLayout mid = new LinearLayout(act);
        mid.setOrientation(LinearLayout.VERTICAL);
        TextView n = Ui.text(act, name, 12, Ui.TEXT, true);
        n.setMaxLines(1);
        n.setGravity(Gravity.RIGHT);
        n.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        mid.addView(n, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView m = Ui.text(act, "من الكمبيوتر للتليفون · في التنزيلات" + (size > 0 ? " · " + sizeText(size) : ""),
                10, Ui.TEXT3, false);
        m.setGravity(Gravity.RIGHT);
        m.setPadding(0, Ui.dp(act, 3), 0, 0);
        mid.addView(m);
        LinearLayout.LayoutParams midLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        midLp.setMargins(Ui.dp(act, 10), 0, Ui.dp(act, 10), 0);
        row.addView(mid, midLp);
        TextView ok = Ui.text(act, "✓", 15, Ui.OK, true);
        ok.setGravity(Gravity.CENTER);
        ok.setBackground(Ui.solid(act, 0x1A3DDC84, 11));
        row.addView(ok, new LinearLayout.LayoutParams(Ui.dp(act, 30), Ui.dp(act, 30)));
        doneBox.addView(row, marginTop(6));
        refreshEmpty();
    }

    /** Open the copy that is on the phone, not the one on the PC. */
    private void openLocal(android.net.Uri saved, String name) {
        if (saved == null) return;
        try {
            String type = null;
            try { type = act.getContentResolver().getType(saved); } catch (Exception ignored) { }
            if (type == null || type.length() == 0 || type.startsWith("application/octet")) {
                type = Incoming.mimeOf(name == null ? "" : name);
            }
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(saved, type);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            act.startActivity(i);
        } catch (Exception e) {
            Toast.makeText(act, Lang.t("مفيش تطبيق يفتح الملف ده"), Toast.LENGTH_SHORT).show();
        }
    }

    private void addDoneRow(String reply) {
        addDoneRow(reply, "");
    }

    private void addDoneRow(String reply, final String name) {
        if (doneBox == null) return;
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        row.setBackground(Ui.round(act, 0xFF101114, 0xFF1E2024, 14));
        row.setPadding(Ui.dp(act, 10), Ui.dp(act, 10), Ui.dp(act, 10), Ui.dp(act, 10));
        FrameLayout bin = smallBtn(R.drawable.ic_trash, Ui.TEXT2);
        bin.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                View row2 = (View) v.getParent();
                if (row2 != null && row2.getParent() instanceof ViewGroup) {
                    ((ViewGroup) row2.getParent()).removeView(row2);
                    refreshEmpty();
                }
            }
        });
        row.addView(bin, new LinearLayout.LayoutParams(Ui.dp(act, 34), Ui.dp(act, 34)));
        FrameLayout open = smallBtn(R.drawable.ic_folder, Ui.TEXT3);
        open.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openOnPc(name); }
        });
        LinearLayout.LayoutParams openLp = new LinearLayout.LayoutParams(Ui.dp(act, 34), Ui.dp(act, 34));
        openLp.setMarginStart(Ui.dp(act, 8));
        row.addView(open, openLp);
        LinearLayout mid = new LinearLayout(act);
        mid.setOrientation(LinearLayout.VERTICAL);
        TextView n = Ui.text(act, reply, 12, Ui.TEXT, true);
        n.setMaxLines(1);
        n.setGravity(Gravity.RIGHT);
        n.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        mid.addView(n, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView m = Ui.text(act, "من التليفون للكمبيوتر · خلص", 10, Ui.TEXT3, false);
        m.setGravity(Gravity.RIGHT);
        m.setPadding(0, Ui.dp(act, 3), 0, 0);
        mid.addView(m);
        LinearLayout.LayoutParams midLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        midLp.setMargins(Ui.dp(act, 10), 0, Ui.dp(act, 10), 0);
        row.addView(mid, midLp);
        TextView ok = Ui.text(act, "✓", 15, Ui.OK, true);
        ok.setGravity(Gravity.CENTER);
        ok.setBackground(Ui.solid(act, 0x1A3DDC84, 11));
        row.addView(ok, new LinearLayout.LayoutParams(Ui.dp(act, 30), Ui.dp(act, 30)));
        doneBox.addView(row, marginTop(6));
        refreshEmpty();
    }


    /** A small square button with one icon: the bin and the folder on a delivered row. */
    private FrameLayout smallBtn(int icon, int tint) {
        FrameLayout box = new FrameLayout(act);
        box.setBackground(Ui.solid(act, Ui.CARD2, 11));
        ImageView iv = new ImageView(act);
        iv.setImageResource(icon);
        iv.setColorFilter(tint);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Ui.dp(act, 16), Ui.dp(act, 16));
        lp.gravity = Gravity.CENTER;
        box.addView(iv, lp);
        return box;
    }

    /** «افتح الفولدر»: the PC opens the folder this file landed in. Its own words on refusal. */
    private void openOnPc(final String name) {
        if (name == null || name.length() == 0) {
            Toast.makeText(act, Lang.t("مش عارف اسم الملف"), Toast.LENGTH_SHORT).show();
            return;
        }
        final String base = baseUrl();
        if (base.length() == 0) {
            Toast.makeText(act, Lang.t("افتح الشاشة الأول عشان أعرف عنوان الكمبيوتر"), Toast.LENGTH_SHORT).show();
            return;
        }
        new Thread(new Runnable() {
            public void run() {
                String msg;
                boolean bad = false;
                try {
                    JSONObject o = new JSONObject();
                    o.put("name", name);
                    JSONObject r = Net.post(base, "/files/open", o);
                    // the PC answers with its own Arabic line: show it word for word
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
                    public void run() { Toast.makeText(act, m, f ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT).show(); }
                });
            }
        }, "openpc").start();
    }

    /** A file that did not land: the PC's own words, in red, in the same list. */
    private void addFailedRow(String reply) {
        if (doneBox == null) return;
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        row.setBackground(Ui.round(act, 0xFF101114, 0xFF1E2024, 14));
        row.setPadding(Ui.dp(act, 10), Ui.dp(act, 10), Ui.dp(act, 10), Ui.dp(act, 10));
        row.addView(typeChip(R.drawable.ic_file), new LinearLayout.LayoutParams(Ui.dp(act, 34), Ui.dp(act, 34)));
        LinearLayout mid = new LinearLayout(act);
        mid.setOrientation(LinearLayout.VERTICAL);
        TextView n = Ui.text(act, reply, 12, Ui.TEXT, true);
        n.setMaxLines(1);
        n.setGravity(Gravity.RIGHT);
        n.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        mid.addView(n, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView m = Ui.text(act, log.getText().length() > 0 ? lastErrorLine() : "مكملش", 10, Ui.DANGER, false);
        m.setGravity(Gravity.RIGHT);
        m.setMaxLines(1);
        m.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        m.setPadding(0, Ui.dp(act, 3), 0, 0);
        mid.addView(m);
        LinearLayout.LayoutParams midLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        midLp.setMargins(Ui.dp(act, 10), 0, Ui.dp(act, 10), 0);
        row.addView(mid, midLp);
        TextView bad = Ui.text(act, "✕", 15, Ui.DANGER, true);
        bad.setGravity(Gravity.CENTER);
        bad.setBackground(Ui.solid(act, 0x1AFF6B6B, 11));
        row.addView(bad, new LinearLayout.LayoutParams(Ui.dp(act, 30), Ui.dp(act, 30)));
        doneBox.addView(row, marginTop(6));
        refreshEmpty();
    }

    private String lastErrorLine() {
        String all = log.getText().toString();
        int at = all.indexOf("خطأ:");
        if (at < 0) return "مكملش";
        String line = all.substring(at + 5).trim();
        int nl = line.indexOf('\n');
        return nl < 0 ? line : line.substring(0, nl);
    }

    /** The two lists say so when they are empty instead of disappearing. */
    private void refreshEmpty() {
        if (flyEmpty != null) flyEmpty.setVisibility(flyingBox == null || flyingBox.getChildCount() == 0 ? View.VISIBLE : View.GONE);
        if (doneEmpty != null) doneEmpty.setVisibility(doneBox == null || doneBox.getChildCount() == 0 ? View.VISIBLE : View.GONE);
    }

    /** The size the provider reports, or -1 when it will not say. */
    private long sizeOf(Uri u) {
        try {
            Cursor c = act.getContentResolver().query(u, null, null, null, null);
            if (c != null) {
                int idx = c.getColumnIndex(OpenableColumns.SIZE);
                long v = -1;
                if (c.moveToFirst() && idx >= 0) v = c.getLong(idx);
                c.close();
                return v;
            }
        } catch (Exception ignored) { }
        return -1;
    }

    /** Test hook: sample rows in both lists, so a screenshot shows the shape without a PC. */
    public void seedForTest() {
        if (flyingBox == null || doneBox == null) return;
        android.view.View a1 = flightRow("screenlink-demo.mp4", "86 ميجا · من التليفون للكمبيوتر");
        flyingBox.addView(a1, marginTop(8));
        progressFor(a1, 36, 86);
        android.view.View a2 = flightRow("مشروع-الريل.zip", "24 ميجا · من التليفون للكمبيوتر");
        flyingBox.addView(a2, marginTop(6));
        progressFor(a2, 18, 24);
        addDoneRow("notes.txt (4 كيلو)", "notes.txt");
        addDoneRow("shot-021.png (1.2 ميجا)", "shot-021.png");
        addDoneRow("voice-note.m4a (2.4 ميجا)", "voice-note.m4a");
        refreshEmpty();
    }

    /** Test hook: only the «arrived» rows, for a screenshot that is not about failures. */
    public void seedDoneOnlyForTest() {
        if (doneBox == null) return;
        addDoneRow("notes.txt (4 كيلو)", "notes.txt");
        addDoneRow("shot-021.png (1.2 ميجا)", "shot-021.png");
        addDoneRow("voice-note.m4a (2.4 ميجا)", "voice-note.m4a");
        refreshEmpty();
    }

    private String displayName(Uri u) {
        String name = "file";
        try {
            Cursor c = act.getContentResolver().query(u, null, null, null, null);
            if (c != null) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (c.moveToFirst() && idx >= 0) name = c.getString(idx);
                c.close();
            }
        } catch (Exception ignored) {}
        return name;
    }

    /** Uploads one picked file. The PC now refuses a request without a Content-Length (411), so
     *  the length is always known before the body is sent: the provider's size when it reports one,
     *  and otherwise a counted copy in the cache. */
    private String upload(Uri u, String name) throws Exception {
        String base = baseUrl();
        if (base.length() == 0) throw new Exception("مفيش لينك");
        long size = -1;
        try {
            Cursor c = act.getContentResolver().query(u, null, null, null, null);
            if (c != null) {
                int idx = c.getColumnIndex(OpenableColumns.SIZE);
                if (c.moveToFirst() && idx >= 0) size = c.getLong(idx);
                c.close();
            }
        } catch (Exception ignored) { }

        if (size < 0) {
            // the provider will not say how big it is: copy it once, counting, so the header is
            // exact by construction instead of chunked and rejected
            File staged = stage(u);
            try {
                long n = staged.length();
                InputStream in = new FileInputStream(staged);
                try { return putStream(base, name, in, n); } finally { in.close(); }
            } finally {
                //noinspection ResultOfMethodCallIgnored
                staged.delete();
            }
        }
        InputStream in = act.getContentResolver().openInputStream(u);
        if (in == null) throw new Exception("مش قادر أفتح الملف");
        try { return putStream(base, name, in, size); } finally { in.close(); }
    }

    /** Copies the picked file into the cache, counting the bytes as they land. */
    private File stage(Uri u) throws Exception {
        File f = new File(act.getCacheDir(), "up-" + System.currentTimeMillis() + ".bin");
        InputStream in = act.getContentResolver().openInputStream(u);
        if (in == null) throw new Exception("مش قادر أفتح الملف");
        FileOutputStream fo = new FileOutputStream(f);
        try {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) fo.write(buf, 0, n);
        } finally {
            try { in.close(); } catch (Exception ignored) { }
            fo.close();
        }
        return f;
    }

    /** One PUT with an exact Content-Length, and a reply read as JSON whatever the code is. */
    /** Upload progress, so the file list can show «بيتبعت دلوقتي» with a real bar. */
    public interface Progress {
        void on(String name, long sent, long total);
        boolean cancelled();
    }
    private static volatile Progress progressSink = null;

    private static String putStream(String base, String name, InputStream in, long len) throws Exception {
        URL url = new URL(base + "/up?name=" + enc(name));
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setRequestMethod("PUT");
        c.setDoOutput(true);
        c.setConnectTimeout(8000);
        c.setReadTimeout(60000);
        c.setRequestProperty("Content-Type", "application/octet-stream");
        c.setFixedLengthStreamingMode(len);
        OutputStream os = c.getOutputStream();
        long sent = 0;
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) {
            os.write(buf, 0, n);
            sent += n;
            Progress p = progressSink;
            if (p != null) {
                // «✕» on the row stops the transfer here, between blocks: the PC sees a PUT that
                // ends early and says so, and nothing is left half-written on the phone's side
                if (p.cancelled()) {
                    try { c.disconnect(); } catch (Exception ignored) { }
                    throw new Exception("اتلغى");
                }
                p.on(name, sent, len);
            }
        }
        os.flush();
        os.close();
        if (sent != len) {
            // the header said len and the file gave sent: say the numbers, do not blame the PC
            throw new Exception("الملف اتغير وهو بيتبعت: " + sizeText(sent) + " من " + sizeText(len));
        }
        int code = c.getResponseCode();
        String body = readAllStatic(code >= 400 ? c.getErrorStream() : c.getInputStream());
        c.disconnect();
        if (code != 200) throw new Exception(upErrorLine(code, body));
        try {
            JSONObject o = new JSONObject(body);
            return o.optString("name", name) + " (" + sizeText(o.optLong("size", len)) + ")";
        } catch (Exception e) {
            return "تم (" + sizeText(len) + ")";
        }
    }

    /** The PC's own words about a failed upload, with the numbers when it gives them. */
    static String upErrorLine(int code, String body) {
        String err = "";
        long got = -1, want = -1;
        try {
            JSONObject o = new JSONObject(body == null ? "" : body);
            err = o.optString("error", "");
            if (o.has("got")) got = o.optLong("got", -1);
            if (o.has("want")) want = o.optLong("want", -1);
        } catch (Exception ignored) { }
        if (code == 411 || "no_length".equals(err)) return "الكمبيوتر رفض: الحجم مش معروف";
        if (got >= 0 && want > 0) return "وصل " + sizeText(got) + " من " + sizeText(want);
        if (err.length() > 0) return "الكمبيوتر رفض: " + err;
        return "فشل الإرسال (HTTP " + code + ")";
    }

    /** Bytes as something he can read at a glance. */
    static String sizeText(long b) {
        if (b >= 1024L * 1024L) return String.format(java.util.Locale.US, "%.1f", b / (1024.0 * 1024.0)) + " ميجا";
        if (b >= 1024L) return String.format(java.util.Locale.US, "%.0f", b / 1024.0) + " كيلو";
        return b + " بايت";
    }

    /** Test hook: the same PUT the upload uses, from memory, so the header can be checked. */
    public static String putStreamForTest(String base, String name, byte[] data) throws Exception {
        java.io.ByteArrayInputStream in = new java.io.ByteArrayInputStream(data);
        return putStream(base, name, in, data.length);
    }

    private static String readAllStatic(InputStream in) {
        if (in == null) return "";
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            in.close();
            return bo.toString("UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private String readAll(InputStream in) {
        if (in == null) return "";
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            in.close();
            return bo.toString("UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private void loadList() {
        final String base = baseUrl();
        if (base.length() == 0) return;
        new Thread(new Runnable() {
            public void run() {
                String err = null;
                JSONObject obj = null;
                try {
                    URL url = new URL(base + "/files");
                    HttpURLConnection c = (HttpURLConnection) url.openConnection();
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(15000);
                    int code = c.getResponseCode();
                    String body = readAll(code >= 400 ? c.getErrorStream() : c.getInputStream());
                    c.disconnect();
                    if (code != 200) throw new Exception("HTTP " + code);
                    obj = new JSONObject(body);
                } catch (Exception e) {
                    err = e.getMessage();
                }
                final String ferr = err;
                final JSONObject fobj = obj;
                act.runOnUiThread(new Runnable() {
                    public void run() { renderList(fobj, ferr); }
                });
            }
        }).start();
    }

    private void renderList(JSONObject obj, String err) {
        list.removeAllViews();
        if (freeLine != null) freeLine.setVisibility(View.GONE);
        if (err != null || obj == null) {
            dirLabel.setText(Lang.t("مش قادر أجيب الليستة: ") + (err == null ? Lang.t("خطأ") : err));
            return;
        }
        // the PC's own free space, only when it says it: an empty line is worse than no line
        long free = obj.optLong("freeBytes", -1);
        if (freeLine != null && free > 0) {
            freeLine.setText(Lang.t("مساحة فاضية على الكمبيوتر    ") + sizeText(free));
            freeLine.setVisibility(View.VISIBLE);
        }
        dirLabel.setText(obj.optString("dir", "") + "  ·  " + obj.optInt("count", 0) + " ملف");
        JSONArray arr = obj.optJSONArray("files");
        if (arr == null || arr.length() == 0) {
            TextView empty = Ui.text(act, "مفيش ملفات", 11, Ui.TEXT2, false);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, Ui.dp(act, 10), 0, Ui.dp(act, 10));
            list.addView(empty);
            return;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject f = arr.optJSONObject(i);
            if (f == null) continue;
            final String name = f.optString("name", "");
            list.addView(row(name, f.optLong("size", 0), f.optString("time", "")));
        }
    }

    private View row(final String name, long size, String time) {
        LinearLayout r = new LinearLayout(act);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, Ui.dp(act, 11), 0, Ui.dp(act, 11));

        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView n = Ui.text(act, name, 13, Ui.TEXT, false);
        n.setMaxLines(1);
        n.setEllipsize(android.text.TextUtils.TruncateAt.END);
        n.setGravity(Gravity.RIGHT);
        TextView sub = Ui.text(act, human(size) + "  ·  " + time, 11, Ui.TEXT3, false);
        sub.setGravity(Gravity.RIGHT);
        sub.setPadding(0, Ui.dp(act, 3), 0, 0);
        col.addView(n);
        col.addView(sub);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        colLp.setMarginEnd(Ui.dp(act, 14));
        r.addView(col, colLp);

        LinearLayout iconBox = new LinearLayout(act);
        iconBox.setGravity(Gravity.CENTER);
        iconBox.setBackground(Ui.solid(act, Ui.CARD2, 10));
        ImageView fi = new ImageView(act);
        fi.setImageResource(R.drawable.ic_file);
        fi.setColorFilter(Ui.TEXT2);
        iconBox.addView(fi, new LinearLayout.LayoutParams(Ui.dp(act, 16), Ui.dp(act, 16)));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(Ui.dp(act, 34), Ui.dp(act, 34));
        ilp.setMarginEnd(Ui.dp(act, 10));
        r.addView(iconBox, 0, ilp);

        TextView dl = Ui.chip(act, "تنزيل");
        dl.setBackground(Ui.solid(act, Ui.CARD2, 12));
        dl.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { download(name); }
        });
        r.addView(dl);

        View line = new View(act);
        LinearLayout wrap = new LinearLayout(act);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.addView(r);
        line.setBackgroundColor(Ui.STROKE);
        wrap.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        return wrap;
    }

    private String human(long b) {
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return (b / 1024) + " KB";
        if (b < 1024L * 1024 * 1024) return String.format("%.1f MB", b / 1048576.0);
        return String.format("%.2f GB", b / 1073741824.0);
    }

    private void download(final String name) {
        Toast.makeText(act, Lang.t("بنزّل ") + name, Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            public void run() {
                String msg;
                try {
                    URL url = new URL(baseUrl() + "/get?name=" + enc(name));
                    HttpURLConnection c = (HttpURLConnection) url.openConnection();
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(60000);
                    int code = c.getResponseCode();
                    if (code != 200) throw new Exception("HTTP " + code);
                    InputStream in = c.getInputStream();
                    String saved = save(name, in);
                    in.close();
                    c.disconnect();
                    msg = "اتحفظ في " + saved;
                } catch (Exception e) {
                    msg = "التنزيل فشل: " + e.getMessage();
                }
                final String m = msg;
                act.runOnUiThread(new Runnable() {
                    public void run() { Toast.makeText(act, m, Toast.LENGTH_LONG).show(); }
                });
            }
        }).start();
    }

    private String save(String name, InputStream in) throws Exception {
        byte[] buf = new byte[16384];
        int n;
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Downloads.DISPLAY_NAME, name);
            Uri target = act.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (target == null) throw new Exception("مش قادر أعمل ملف");
            OutputStream os = act.getContentResolver().openOutputStream(target);
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
            os.close();
            return "Downloads/" + name;
        }
        File dir = act.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (dir == null) dir = act.getFilesDir();
        File f = new File(dir, name);
        FileOutputStream os = new FileOutputStream(f);
        while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
        os.close();
        return f.getAbsolutePath();
    }
}
