package com.migo.screenlink;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

/**
 * The camera tab: a live preview, one «تسجيل» card with the record button, the running duration
 * and the stop button, and «آخر تسجيل» with «افتح» underneath.
 *
 * Sending the camera to the PC is not wired yet: that waits for the PC's protocol. What is here is
 * the real camera and a real recording to the phone's own Movies folder, so the shape can be judged
 * on a device.
 */
public class CameraPage {
    public static final int REQ_CAM = 3101;
    private static final String CHANNEL = "recording";
    private static final int NOTE_ID = 41;

    private final MainActivity act;
    private final LinearLayout page;
    private final LinearLayout root;
    private final TextureView preview;
    private final TextView durView;
    private final TextView lastName;

    private final TextView stopBtn;
    private final TextView facingBadge;
    private TextView resBadge;
    private TextView lastMeta;
    private LinearLayout micBars;
    private View[] micBarViews;
    private LinearLayout srcRow, resRow, fpsRow;
    private TextView flashChip, mirrorChip, afChip;
    private String camId;
    private boolean torchOn = false, mirrorOn = false, afOn = true;
    private int targetW = 1080, targetFps = 30;
    private final TextView recState;
    private final android.widget.FrameLayout recCircle;
    private final TextView hint;

    private final Handler ui = new Handler(Looper.getMainLooper());

    private CameraDevice cam;
    private CameraCaptureSession session;
    private MediaRecorder rec;
    private android.hardware.camera2.params.StreamConfigurationMap map;
    private boolean recording = false;
    private long startAt = 0;
    private int facing = CameraCharacteristics.LENS_FACING_BACK;
    private Uri lastUri = null;
    private String lastTitle = "";
    private boolean wantOpen = false;

    // ---- camera/mic to the PC (protocol: X-ScreenLink-Code, 403 -> /pair -> retry)
    private android.media.ImageReader jpegR;
    // the pushed frame size, separate from the recorder's: the PC recording is built from these,
    // so it starts at the selected size and steps down only when the PC reports it cannot keep up
    private int pushW = 1080;
    private int pushStep = 0;
    private Pc.Stream camStream;
    private boolean streamRoute = true;
    private int streamFails = 0;
    private volatile long framesSent = 0;
    private Thread infoThread;
    private android.os.HandlerThread camBg;
    private android.os.Handler camH;
    private android.hardware.camera2.CaptureRequest.Builder reqB;
    private int[] afModes;
    private View focusRing;
    private TextView camCloseChip;
    private boolean cameraClosedByUser = false;   // read from prefs in the constructor
    // the frames go to the PC the way a person would hold them: the sensor turns the picture,
    // the phone's own rotation decides which way is up
    private int frameRot = 0;
    private boolean frameMirror = false;
    private volatile byte[] newestFrame;
    private volatile boolean streaming = false;
    // the PC's camera switch: a 409 camera_off stops the frames and puts a retry in front of him
    private volatile boolean cameraOff = false;
    private volatile boolean cameraWatchStop = false;
    private TextView retryBtn;
    private Thread cameraWatch;
    private Thread frameSender;
    private Thread micThread;
    private Pc.Stream micStream;
    private android.media.AudioRecord audio;
    // the microphone line tells the truth: «شغال» only while AudioRecord is really running
    private TextView micOnView;
    private View micDotView;
    private volatile String micState = "مقفول";
    private volatile long micBytes = 0;
    private volatile int micLevel = 0;
    private boolean micAsked = false;
    private volatile String pcRecordingId = "";

    public CameraPage(MainActivity a) {
        act = a;
        cameraClosedByUser = a.prefs().getBoolean("cam_closed", false);
        page = a.pageFrame("الكاميرا", null, "بتتبعت للكمبيوتر", true);
        root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(Ui.dp(a, 16), 0, Ui.dp(a, 16), Ui.dp(a, 22));

        // ---- the preview: the picture, «خلفية» on the right, «1080p · 30» at the bottom left
        android.widget.FrameLayout box = new android.widget.FrameLayout(a);
        android.graphics.drawable.GradientDrawable pv = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF2A313C, 0xFF262E3B, 0xFF1C2126, 0xFF0F1012});
        pv.setCornerRadius(Ui.dp(a, 18));
        pv.setStroke(Ui.dp(a, 1), 0xFF20242A);
        box.setBackground(pv);
        preview = new TextureView(a);
        box.addView(preview, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        hint = Ui.text(a, "بفتح الكاميرا…", 12, Ui.TEXT3, false);
        hint.setGravity(Gravity.CENTER);
        android.widget.FrameLayout.LayoutParams hintLp = new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hintLp.gravity = Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM;
        hintLp.setMargins(0, 0, 0, Ui.dp(a, 46));
        box.addView(hint, hintLp);

        facing = a.prefs().getInt("cam_facing", CameraCharacteristics.LENS_FACING_BACK);
        facingBadge = Ui.text(a, facing == CameraCharacteristics.LENS_FACING_FRONT ? "أمامية" : "خلفية", 12, Ui.TEXT, true);
        facingBadge.setGravity(Gravity.CENTER);
        facingBadge.setPadding(Ui.dp(a, 12), Ui.dp(a, 7), Ui.dp(a, 12), Ui.dp(a, 7));
        facingBadge.setBackground(Glass.card(a, 14));
        android.widget.FrameLayout.LayoutParams fbLp = new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fbLp.gravity = Gravity.TOP | Gravity.START;
        fbLp.setMargins(Ui.dp(a, 10), Ui.dp(a, 34), 0, 0);
        box.addView(facingBadge, fbLp);

        resBadge = Ui.text(a, "1080p · 30", 11, Ui.TEXT2, false);
        resBadge.setGravity(Gravity.CENTER);
        resBadge.setPadding(Ui.dp(a, 10), Ui.dp(a, 6), Ui.dp(a, 10), Ui.dp(a, 6));
        resBadge.setBackground(Glass.card(a, 12));
        android.widget.FrameLayout.LayoutParams rbLp = new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rbLp.gravity = Gravity.BOTTOM | Gravity.END;
        rbLp.setMargins(0, 0, Ui.dp(a, 10), Ui.dp(a, 34));
        box.addView(resBadge, rbLp);

        // viewfinder brackets and the grid, as real views (a custom onDraw does not survive
        // every renderer), then the focus ring
        box.addView(buildViewfinder(a), new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        View focus = new View(a);
        focus.setBackground(Ui.round(a, 0x00FFFFFF, 0x66FFFFFF, 46));
        android.widget.FrameLayout.LayoutParams focusLp = new android.widget.FrameLayout.LayoutParams(
                Ui.dp(a, 92), Ui.dp(a, 92));
        focusLp.gravity = Gravity.CENTER;
        box.addView(focus, focusLp);
        focusRing = focus;
        View focusDot = new View(a);
        focusDot.setBackground(Ui.round(a, 0xFFFFFFFF, 0xFFFFFFFF, 4));
        android.widget.FrameLayout.LayoutParams dotC = new android.widget.FrameLayout.LayoutParams(
                Ui.dp(a, 7), Ui.dp(a, 7));
        dotC.gravity = Gravity.CENTER;
        box.addView(focusDot, dotC);

        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 235));
        root.addView(box, boxLp);
        // a close switch for the camera on the phone too: one tap stops it, and it stays stopped
        camCloseChip = Ui.text(a, "اقفل الكاميرا", 11, Ui.TEXT2, true);
        camCloseChip.setGravity(Gravity.CENTER);
        camCloseChip.setPadding(Ui.dp(a, 12), Ui.dp(a, 7), Ui.dp(a, 12), Ui.dp(a, 7));
        camCloseChip.setBackground(Ui.round(a, 0xCC111213, 0x66FFFFFF, 12));
        camCloseChip.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { toggleCameraClosed(); }
        });
        android.widget.FrameLayout.LayoutParams cclp = new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cclp.gravity = Gravity.TOP | Gravity.END;   // the facing badge owns the other corner
        cclp.setMargins(Ui.dp(a, 10), Ui.dp(a, 10), 0, 0);
        box.addView(camCloseChip, cclp);
        preview.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { triggerFocus(); }
        });

        // ---- the microphone line: «الميكروفون» with its green dot and «شغال», and a level meter
        LinearLayout micRow = new LinearLayout(a);
        micRow.setOrientation(LinearLayout.HORIZONTAL);
        micRow.setGravity(Gravity.CENTER_VERTICAL);
        micRow.setPadding(Ui.dp(a, 4), Ui.dp(a, 8), Ui.dp(a, 4), Ui.dp(a, 0));

        TextView micName = Ui.text(a, "الميكروفون", 12, Ui.TEXT2, false);
        micRow.addView(micName);
        View micGap = new View(a);
        micRow.addView(micGap, new LinearLayout.LayoutParams(0, 1, 1f));

        // eight bars that move with the microphone, so «شغال» is a fact and not a label
        micBars = new LinearLayout(a);
        micBars.setOrientation(LinearLayout.HORIZONTAL);
        micBars.setGravity(Gravity.CENTER_VERTICAL);
        micBarViews = new View[8];
        for (int i = 0; i < 8; i++) {
            View bar = new View(a);
            bar.setBackground(Ui.round(a, 0xFF3DDC84, 0xFF3DDC84, 2));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(Ui.dp(a, 3), Ui.dp(a, 6 + i % 3 * 3));
            blp.setMarginStart(Ui.dp(a, 2));
            micBars.addView(bar, blp);
            micBarViews[i] = bar;
        }
        micRow.addView(micBars);
        // «شغال» and its dot sit at the far left, the way the design has them
        micOnView = Ui.text(a, "مقفول", 11, Ui.TEXT3, true);
        micOnView.setPadding(Ui.dp(a, 10), 0, Ui.dp(a, 6), 0);
        micRow.addView(micOnView);
        micDotView = new View(a);
        micDotView.setBackground(Ui.round(a, Ui.TEXT3, Ui.TEXT3, 8));
        micRow.addView(micDotView, new LinearLayout.LayoutParams(Ui.dp(a, 8), Ui.dp(a, 8)));
        root.addView(micRow);

        // ---- «تسجيل»: «جاهز» on the left, «المدة» with big digits, the red circle on the right
        LinearLayout card = Ui.card(a);
        card.setPadding(Ui.dp(a, 16), Ui.dp(a, 14), Ui.dp(a, 16), Ui.dp(a, 14));

        LinearLayout head = new LinearLayout(a);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = Ui.text(a, "تسجيل", 16, Ui.TEXT, true);
        head.addView(title);
        View headGap = new View(a);
        head.addView(headGap, new LinearLayout.LayoutParams(0, 1, 1f));
        recState = Ui.text(a, "جاهز", 11, Ui.TEXT2, false);
        recState.setGravity(Gravity.CENTER);
        head.addView(recState);
        card.addView(head);

        LinearLayout mid = new LinearLayout(a);
        mid.setOrientation(LinearLayout.HORIZONTAL);
        mid.setGravity(Gravity.CENTER_VERTICAL);
        mid.setPadding(0, Ui.dp(a, 6), 0, Ui.dp(a, 4));

        // the big red circle on the right; the white ring is its inner disc
        recCircle = new android.widget.FrameLayout(a);
        recCircle.setBackground(Ui.round(a, 0xFFE23B3B, 0xFFE23B3B, 29));
        View inner = new View(a);
        inner.setBackground(Ui.round(a, 0xFFFFFFFF, 0xFFFFFFFF, 12));
        android.widget.FrameLayout.LayoutParams inLp = new android.widget.FrameLayout.LayoutParams(
                Ui.dp(a, 22), Ui.dp(a, 22));
        inLp.gravity = Gravity.CENTER;
        recCircle.addView(inner, inLp);
        mid.addView(recCircle, new LinearLayout.LayoutParams(Ui.dp(a, 58), Ui.dp(a, 58)));

        LinearLayout durCol = new LinearLayout(a);
        durCol.setOrientation(LinearLayout.VERTICAL);
        durCol.setGravity(Gravity.CENTER_VERTICAL);
        durCol.setPadding(Ui.dp(a, 18), 0, 0, 0);
        TextView durCap = Ui.text(a, "المدة", 11, Ui.TEXT3, false);
        durCol.addView(durCap);
        durView = Ui.text(a, "00:00", 32, Ui.TEXT, true);
        durView.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        durView.setPadding(0, Ui.dp(a, 2), 0, 0);
        durCol.addView(durView);
        // RTL order: red button rightmost, ابدأ التسجيل beside it, المدة at the far left


        LinearLayout startCol = new LinearLayout(a);
        startCol.setOrientation(LinearLayout.VERTICAL);
        startCol.setGravity(Gravity.CENTER);
        startCol.setPadding(0, 0, Ui.dp(a, 12), 0);
        TextView startLbl = Ui.text(a, "ابدأ التسجيل", 12, Ui.TEXT, true);
        startLbl.setGravity(Gravity.CENTER);
        startCol.addView(startLbl);
        TextView startHint = Ui.text(a, "دوسة واحدة والتسجيل يبدأ على الكمبيوتر", 9, Ui.TEXT3, false);
        startHint.setGravity(Gravity.CENTER);
        startCol.addView(startHint);
        mid.addView(startCol, 1, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        mid.addView(durCol, 2);
        card.addView(mid);

        // the stop bar is always there: grey and quiet while idle, red and live while recording
        stopBtn = Ui.text(a, "▢   وقّف التسجيل", 14, Ui.TEXT3, false);
        stopBtn.setGravity(Gravity.CENTER);
        stopBtn.setPadding(0, Ui.dp(a, 10), 0, Ui.dp(a, 10));
        stopBtn.setBackground(Ui.solid(a, Ui.CARD2, 14));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMargins(0, Ui.dp(a, 4), 0, 0);
        card.addView(stopBtn, slp);

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.setMargins(0, Ui.dp(a, 6), 0, 0);
        root.addView(card, cardLp);

        // ---- «آخر تسجيل»: name, size and length, with «افتح» on the left
        LinearLayout last = Ui.card(a);
        last.setOrientation(LinearLayout.HORIZONTAL);
        last.setGravity(Gravity.CENTER_VERTICAL);
        last.setPadding(Ui.dp(a, 14), Ui.dp(a, 9), Ui.dp(a, 14), Ui.dp(a, 9));
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        // the design keeps it to one line: آخر تسجيل: <time> · <size> · <name>
        lastName = Ui.text(a, "آخر تسجيل: مفيش تسجيل لسه", 12, Ui.TEXT, true);
        lastName.setMaxLines(2);
        lastName.setGravity(Gravity.RIGHT);
        lastName.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        col.setPadding(0, 0, Ui.dp(a, 24), 0);
        col.addView(lastName);
        // kept for the tests and for callers that read it, never drawn: the two lines live in lastName
        lastMeta = Ui.text(a, "", 10, Ui.TEXT3, false);
        lastMeta.setVisibility(View.GONE);
        col.addView(lastMeta);
        android.widget.ImageView lastFolder = new android.widget.ImageView(a);
        lastFolder.setImageResource(R.drawable.ic_folder);
        lastFolder.setColorFilter(Ui.ACC_A);
        LinearLayout.LayoutParams lflp = new LinearLayout.LayoutParams(Ui.dp(a, 18), Ui.dp(a, 18));
        lflp.setMarginStart(Ui.dp(a, 10));
        last.addView(lastFolder, lflp);
        last.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final TextView openBtn = Ui.text(a, "افتح", 12, Ui.ACC_A, true);
        openBtn.setGravity(Gravity.CENTER);
        openBtn.setPadding(Ui.dp(a, 14), Ui.dp(a, 7), Ui.dp(a, 14), Ui.dp(a, 7));
        openBtn.setBackground(Ui.round(a, 0x1FF0B44A, 0x55F0B44A, 12));
        last.addView(openBtn);
        LinearLayout.LayoutParams lastLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lastLp.setMargins(0, Ui.dp(a, 6), 0, 0);
        root.addView(last, lastLp);

        // ---- «المصادر»: which camera, what size, how many frames
        LinearLayout src = new LinearLayout(a);
        src.setOrientation(LinearLayout.VERTICAL);
        LinearLayout facingBox = new LinearLayout(a);
        facingBox.setOrientation(LinearLayout.HORIZONTAL);
        facingBox.setBackground(Ui.solid(a, 0xFF0E1013, 16));
        int fp0 = Ui.dp(a, 5);
        facingBox.setPadding(fp0, fp0, fp0, fp0);
        srcRow = new LinearLayout(a);
        srcRow.setOrientation(LinearLayout.HORIZONTAL);
        srcRow.setPadding(0, Ui.dp(a, 10), 0, 0);
        facingBox.addView(srcRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams facingLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        facingLp.setMargins(0, Ui.dp(a, 6), 0, 0);
        src.addView(facingBox, facingLp);

        // one row for size and frames, the way the design has it
        LinearLayout oneRow = new LinearLayout(a);
        oneRow.setOrientation(LinearLayout.HORIZONTAL);
        oneRow.setPadding(0, Ui.dp(a, 8), 0, 0);
        resRow = new LinearLayout(a);
        resRow.setOrientation(LinearLayout.HORIZONTAL);
        fpsRow = new LinearLayout(a);
        fpsRow.setOrientation(LinearLayout.HORIZONTAL);
        oneRow.addView(resRow, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 3f));
        LinearLayout.LayoutParams fpsLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        fpsLp.setMarginStart(Ui.dp(a, 4));
        oneRow.addView(fpsRow, fpsLp);
        LinearLayout resBox = new LinearLayout(a);
        resBox.setOrientation(LinearLayout.VERTICAL);
        resBox.addView(oneRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams resLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        resLp.setMargins(0, Ui.dp(a, 6), 0, 0);
        src.addView(resBox, resLp);

        LinearLayout.LayoutParams srcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srcLp.setMargins(0, Ui.dp(a, 6), 0, 0);
        root.addView(src, srcLp);

        // ---- the three tools the design puts under the resolution chips. Each one is a real
        // function, and one the device cannot do is not drawn at all instead of sitting dead.
        LinearLayout tools = new LinearLayout(a);
        tools.setOrientation(LinearLayout.HORIZONTAL);
        tools.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        tools.setPadding(0, Ui.dp(a, 12), 0, 0);
        flashChip = iconChip("فلاش", R.drawable.ic_bolt, torchOn, new Runnable() { public void run() { toggleTorch(); } });
        LinearLayout.LayoutParams flp2 = new LinearLayout.LayoutParams(0, Ui.dp(a, 28), 0.75f);
        flp2.setMarginEnd(Ui.dp(a, 6));
        tools.addView(flashChip, flp2);
        mirrorChip = iconChip("مرآة", R.drawable.ic_mirror, mirrorOn, new Runnable() { public void run() { toggleMirror(); } });
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0, Ui.dp(a, 28), 0.75f);
        mlp.setMarginEnd(Ui.dp(a, 6));
        tools.addView(mirrorChip, mlp);
        afChip = iconChip("تركيز تلقائي", R.drawable.ic_target, afOn, new Runnable() { public void run() { toggleAf(); } });
        tools.addView(afChip, new LinearLayout.LayoutParams(0, Ui.dp(a, 28), 1.55f));
        // three chips in one row: the long label needs the smaller size to stay on one line
        flashChip.setTextSize(11);
        mirrorChip.setTextSize(11);
        afChip.setTextSize(11);
        LinearLayout toolsBox = new LinearLayout(a);
        toolsBox.setOrientation(LinearLayout.HORIZONTAL);
        toolsBox.setBackground(Ui.solid(a, Ui.CARD, 16));
        int tp0 = Ui.dp(a, 5);
        toolsBox.setPadding(tp0, tp0, tp0, tp0);
        toolsBox.addView(tools, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams toolsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        toolsLp.setMargins(0, Ui.dp(a, 6), 0, 0);
        src.addView(toolsBox, toolsLp);

        TextView foot = Ui.text(a, "التسجيل بيان على الكمبيوتر على طول", 11, Ui.TEXT3, false);
        foot.setGravity(Gravity.CENTER);
        foot.setPadding(0, Ui.dp(a, 6), 0, 0);
        src.addView(foot);
        buildSourceChips();

        ScrollView sc = new ScrollView(a);
        sc.setVerticalScrollBarEnabled(false);
        sc.setClipToPadding(false);
        sc.addView(root, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        a.sheetOf().addView(sc, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        stopBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (Pc.ready() && pcRecordingId.length() >= 0 && recording && rec == null) stopPcRecording();
                else stopRecording(true);
            }
        });
        facingBadge.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { flip(); }
        });
        recCircle.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (recording) return;
                if (Pc.ready()) startPcRecording(); else startRecording();
            }
        });
        openBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openOnPc(); }
        });
        preview.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
                if (wantOpen) startPreview();
            }
            public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) { }
            public boolean onSurfaceTextureDestroyed(SurfaceTexture st) { return true; }
            public void onSurfaceTextureUpdated(SurfaceTexture st) { }
        });
    }

    public View view() { return page; }

    // ------------------------------------------------------------------ camera

    /** Called when the tab is shown. */
    public void open() {
        wantOpen = true;
        // closed is closed: entering the tab, coming back to it, or the app returning from the
        // background must not open the camera he switched off
        if (cameraClosedByUser) {
            if (camCloseChip != null) Lang.set(camCloseChip, "افتح الكاميرا");
            if (hint != null) Lang.set(hint, "الكاميرا مقفولة — دوس «افتح الكاميرا»");
            return;
        }
        if (!hasPermission()) {
            Lang.set(hint, "محتاج إذن الكاميرا والميكروفون");
            act.requestPermissions(new String[]{Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO}, REQ_CAM);
            return;
        }
        if (act.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
                && !micAsked) {
            // the camera is already granted here, so ask for the microphone by itself: asking for
            // both at once is how it got lost the first time
            micAsked = true;
            act.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_CAM);
        }
        startPreview();
        startStreaming();
    }

    /** Called when the tab is left, and when the app goes away. */
    public void close() {
        wantOpen = false;
        stopStreaming();
        if (recording) {
            if (pcRecordingId.length() > 0) stopPcRecording(); else stopRecording(false);
        }
        closeCamera();
    }

    public void onPermissionResult(boolean granted) {
        onPermissionResult(granted, micGrantedForTest());
    }

    /** The camera and the microphone are two permissions: the picture can work while the sound
     *  is refused, and then the mic line has to say so instead of showing a green «شغال». */
    public void onPermissionResult(boolean camGranted, boolean micGranted) {
        if (camGranted) { hint.setText(""); open(); }
        else Lang.set(hint, "من غير إذن الكاميرا مفيش صورة");
        if (micGranted) startMic();
        else if (hasPermission()) setMicState("محتاج إذن الميكروفون", Ui.DANGER);
    }

    public boolean hasPermissionForTest() { return hasPermission(); }

    public boolean micGrantedForTest() {
        return act.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasPermission() {
        return act.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    /** The sensor's own turn, minus the way the phone is being held, for the camera in use. */
    private void computeFrameRotation() {
        try {
            CameraManager cm = (CameraManager) act.getSystemService(Context.CAMERA_SERVICE);
            if (cm == null || camId == null) { frameRot = 0; frameMirror = false; return; }
            Integer so = cm.getCameraCharacteristics(camId).get(CameraCharacteristics.SENSOR_ORIENTATION);
            int sensor = so == null ? 90 : so.intValue();
            int deg = 0;
            try {
                android.view.WindowManager wm = (android.view.WindowManager) act.getSystemService(Context.WINDOW_SERVICE);
                int r = wm.getDefaultDisplay().getRotation();
                deg = r == android.view.Surface.ROTATION_90 ? 90
                        : r == android.view.Surface.ROTATION_180 ? 180
                        : r == android.view.Surface.ROTATION_270 ? 270 : 0;
            } catch (Exception ignored) { }
            frameRot = facing == CameraCharacteristics.LENS_FACING_FRONT
                    ? (sensor + deg) % 360
                    : (sensor - deg + 360) % 360;
            frameMirror = mirrorOn && facing == CameraCharacteristics.LENS_FACING_FRONT;
        } catch (Exception e) {
            frameRot = 0;
            frameMirror = false;
        }
    }

    /** Turn one JPEG upright, and mirror it when the phone shows it mirrored. A frame that cannot
     *  be turned is sent as it came rather than dropped. */
    private byte[] turn(byte[] jpeg, int deg, boolean mirror) {
        try {
            android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
            if (b == null) return jpeg;
            android.graphics.Matrix m = new android.graphics.Matrix();
            // the turn first, the mirror second: the other way round puts the flip on the wrong
            // axis once the picture has been turned, which is a head upside down
            if (deg != 0) m.postRotate(deg);
            if (mirror) m.postScale(-1f, 1f);
            // a cap on the turned frame: a full-size decode, turn and encode per frame starved
            // the audio, and this is the PC's preview, not the recording
            int longSide = Math.max(b.getWidth(), b.getHeight());
            if (longSide > 960) {
                float k = 960f / longSide;
                m.postScale(k, k);
            }
            android.graphics.Bitmap r = android.graphics.Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream(jpeg.length);
            r.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, bo);
            if (r != b) b.recycle();
            r.recycle();
            return bo.toByteArray();
        } catch (Exception e) {
            return jpeg;
        }
    }

    /** One background looper for the frames: the copy off the ImageReader must never sit on the
     *  main thread, where the timer, the touch and the rest of the UI live. */
    private android.os.Handler camHandler() {
        if (camH == null) {
            camBg = new android.os.HandlerThread("cam-bg");
            camBg.start();
            camH = new android.os.Handler(camBg.getLooper());
        }
        return camH;
    }

    /** The PC closed its camera switch: the phone closes its own and waits for his tap, instead of
     *  sending frames into a refusal. */
    private void closeBecausePc() {
        if (cameraClosedByUser) return;
        cameraClosedByUser = true;
        act.prefs().edit().putBoolean("cam_closed", true).apply();
        if (camCloseChip != null) Lang.set(camCloseChip, "افتح الكاميرا");
        stopStreaming();
        closeCamera();
        if (hint != null) {
            hint.setTextColor(Ui.TEXT2);
            Lang.set(hint, "الكاميرا مقفولة من الكمبيوتر — افتحها هناك، وبعدين دوس «افتح الكاميرا»");
        }
    }

    /** One tap: the camera stops, the frames stop, and it stays that way until he opens it again. */
    private void toggleCameraClosed() {
        if (cameraClosedByUser) {
            cameraClosedByUser = false;
            act.prefs().edit().putBoolean("cam_closed", false).apply();
            if (camCloseChip != null) Lang.set(camCloseChip, "اقفل الكاميرا");
            open();
            return;
        }
        cameraClosedByUser = true;
        act.prefs().edit().putBoolean("cam_closed", true).apply();
        if (camCloseChip != null) Lang.set(camCloseChip, "افتح الكاميرا");
        stopStreaming();
        closeCamera();
        if (hint != null) Lang.set(hint, "الكاميرا مقفولة — دوس «افتح الكاميرا»");
    }

    private void startPreview() {
        if (cam != null) return;
        try {
            CameraManager cm = (CameraManager) act.getSystemService(Context.CAMERA_SERVICE);
            if (cm == null) { Lang.set(hint, "مفيش كاميرا على الجهاز"); return; }
            String id = pick(cm, facing);
            if (id == null) { Lang.set(hint, "مفيش كاميرا بالاتجاه ده"); return; }
            camId = id;
            map = cm.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            cm.openCamera(id, new CameraDevice.StateCallback() {
                public void onOpened(CameraDevice d) {
                    cam = d;
                    hint.setText("");
                    openSession(null);
                }
                public void onDisconnected(CameraDevice d) { d.close(); cam = null; }
                public void onError(CameraDevice d, int code) {
                    d.close();
                    cam = null;
                    hint.setText(Lang.t("الكاميرا مش راضية تفتح (") + code + ")");
                }
            }, ui);
        } catch (Exception e) {
            hint.setText(Lang.t("الكاميرا مش راضية تفتح: ") + e.getMessage());
        }
    }

    private String pick(CameraManager cm, int want) throws Exception {
        String fallback = null;
        for (String id : cm.getCameraIdList()) {
            Integer f = cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
            if (f == null) continue;
            if (f.intValue() == want) return id;
            if (fallback == null) fallback = id;
        }
        return fallback;
    }

    /** One session, with the recorder's surface too when a recording is running. */
    private void openSession(final android.view.Surface recSurface) {
        if (cam == null || preview.getSurfaceTexture() == null) return;
        try {
            SurfaceTexture st = preview.getSurfaceTexture();
            st.setDefaultBufferSize(720, 1280);
            computeFrameRotation();
            android.view.Surface surface = new android.view.Surface(st);
            java.util.List<android.view.Surface> targets = new java.util.ArrayList<android.view.Surface>();
            targets.add(surface);
            if (recSurface != null) targets.add(recSurface);
            // the PC's picture: JPEG frames off the same session, newest wins
            if (jpegR == null) {
                int h = Math.max(2, (pushW * 9 / 16) & ~1);
                jpegR = android.media.ImageReader.newInstance(pushW, h,
                        android.graphics.ImageFormat.JPEG, 2);
                jpegR.setOnImageAvailableListener(new android.media.ImageReader.OnImageAvailableListener() {
                    public void onImageAvailable(android.media.ImageReader r) {
                        try {
                            android.media.Image img = r.acquireNextImage();
                            if (img == null) return;
                            java.nio.ByteBuffer b = img.getPlanes()[0].getBuffer();
                            byte[] d = new byte[b.remaining()];
                            b.get(d);
                            img.close();
                            if (frameRot != 0 || frameMirror) d = turn(d, frameRot, frameMirror);
                            if (streaming) newestFrame = d;
                        } catch (Exception ignored) { }
                    }
                }, camHandler());
            }
            targets.add(jpegR.getSurface());
            final CaptureRequest.Builder b = cam.createCaptureRequest(
                    recSurface == null ? CameraDevice.TEMPLATE_PREVIEW : CameraDevice.TEMPLATE_RECORD);
            for (android.view.Surface t : targets) b.addTarget(t);
            reqB = b;
            applyRequestFields();
            cam.createCaptureSession(targets, new CameraCaptureSession.StateCallback() {
                public void onConfigured(CameraCaptureSession s) {
                    session = s;
                    try { s.setRepeatingRequest(b.build(), null, camHandler()); } catch (Exception ignored) { }
                }
                public void onConfigureFailed(CameraCaptureSession s) {
                    Lang.set(hint, "الشاشة مش راضية تعرض الكاميرا");
                }
            }, ui);
        } catch (Exception e) {
            hint.setText(Lang.t("مشكلة في الكاميرا: ") + e.getMessage());
        }
    }

    private void closeCamera() {
        try { if (session != null) session.close(); } catch (Exception ignored) { }
        session = null;
        try { if (cam != null) cam.close(); } catch (Exception ignored) { }
        cam = null;
    }

    private boolean hasFlash() {
        try {
            CameraManager cm = (CameraManager) act.getSystemService(Context.CAMERA_SERVICE);
            if (cm == null || camId == null) return false;
            Boolean f = cm.getCameraCharacteristics(camId).get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
            return f != null && f.booleanValue();
        } catch (Exception e) { return false; }
    }

    /** Any focusing mode counts: a camera that lists continuous video, or plain auto, has autofocus. */
    private boolean hasAutofocus() {
        int[] modes = afModes;
        if (modes == null) {
            try {
                CameraManager cm = (CameraManager) act.getSystemService(Context.CAMERA_SERVICE);
                if (cm == null || camId == null) return false;
                modes = cm.getCameraCharacteristics(camId).get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
                afModes = modes;
            } catch (Exception e) { return false; }
        }
        if (modes == null) return false;
        for (int m : modes) {
            if (m == CameraCharacteristics.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                    || m == CameraCharacteristics.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                    || m == CameraCharacteristics.CONTROL_AF_MODE_AUTO
                    || m == CameraCharacteristics.CONTROL_AF_MODE_MACRO) return true;
        }
        return false;
    }

    /** Continuous video is the mode that holds focus on a stream; the others are the fallbacks. */
    private int afModeOn() {
        int[] modes = afModes;
        if (modes != null) {
            for (int m : modes) if (m == CameraCharacteristics.CONTROL_AF_MODE_CONTINUOUS_VIDEO) return m;
            for (int m : modes) if (m == CameraCharacteristics.CONTROL_AF_MODE_CONTINUOUS_PICTURE) return m;
            for (int m : modes) if (m == CameraCharacteristics.CONTROL_AF_MODE_AUTO) return m;
        }
        return CameraCharacteristics.CONTROL_AF_MODE_CONTINUOUS_PICTURE;
    }

    /** Autofocus and the torch are fields on the session's own request: no camera restart, and the
     *  light works while the app holds the camera, which a camera-service torch request cannot. */
    private void applyRequestFields() {
        if (reqB == null) return;
        try {
            reqB.set(android.hardware.camera2.CaptureRequest.CONTROL_AF_MODE,
                    afOn ? afModeOn() : CameraCharacteristics.CONTROL_AF_MODE_OFF);
        } catch (Exception ignored) { }
        try {
            reqB.set(android.hardware.camera2.CaptureRequest.FLASH_MODE,
                    torchOn ? android.hardware.camera2.CaptureRequest.FLASH_MODE_TORCH
                            : android.hardware.camera2.CaptureRequest.FLASH_MODE_OFF);
        } catch (Exception ignored) { }
    }

    /** Re-set the running session with the current fields. */
    private void applyRequest() {
        applyRequestFields();
        if (session == null || reqB == null) return;
        try { session.setRepeatingRequest(reqB.build(), null, camHandler()); } catch (Exception ignored) { }
    }

    /** A tap on the picture focuses there and then, and the ring pulses so he sees it landed. */
    private void triggerFocus() {
        if (session == null || reqB == null) return;
        try {
            reqB.set(android.hardware.camera2.CaptureRequest.CONTROL_AF_TRIGGER,
                    android.hardware.camera2.CaptureRequest.CONTROL_AF_TRIGGER_START);
            session.capture(reqB.build(), null, camHandler());
            reqB.set(android.hardware.camera2.CaptureRequest.CONTROL_AF_TRIGGER,
                    android.hardware.camera2.CaptureRequest.CONTROL_AF_TRIGGER_IDLE);
            session.setRepeatingRequest(reqB.build(), null, camHandler());
        } catch (Exception ignored) { }
        if (focusRing != null) {
            focusRing.animate().scaleX(1.18f).scaleY(1.18f).setDuration(110).withEndAction(new Runnable() {
                public void run() {
                    if (focusRing != null) focusRing.animate().scaleX(1f).scaleY(1f).setDuration(160).start();
                }
            }).start();
        }
    }

    /** The torch, through the camera service: it does not touch the session or the recording. */
    private void toggleTorch() {
        try {
            CameraManager cm = (CameraManager) act.getSystemService(Context.CAMERA_SERVICE);
            if (cm == null || camId == null) { Lang.set(hint, "مش قادر أوصل للفلاش"); return; }
            if (!hasFlash()) { Lang.set(hint, "الكاميرا دي ملهاش فلاش"); return; }
            torchOn = !torchOn;
            applyRequest();
            if (flashChip != null) {
                flashChip.setTextColor(torchOn ? Ui.ACC_INK : Ui.TEXT2);
                flashChip.setBackground(null);
            }
        } catch (Exception e) {
            torchOn = false;
            Lang.set(hint, "الفلاش مش مدعوم على الكاميرا دي");
        }
    }

    /** Mirror the picture: a real transform of the preview, not a label. */
    private void toggleMirror() {
        mirrorOn = !mirrorOn;
        preview.setScaleX(mirrorOn ? -1f : 1f);
        computeFrameRotation();
        if (mirrorChip != null) {
            mirrorChip.setTextColor(mirrorOn ? Ui.ACC_INK : Ui.TEXT2);
            mirrorChip.setBackground(null);
        }
    }

    /** Autofocus on or off, as a capture setting: the session is rebuilt with the new mode. */
    private void toggleAf() {
        if (recording) { Toast.makeText(act, Lang.t("وقّف التسجيل الأول"), Toast.LENGTH_SHORT).show(); return; }
        if (!hasAutofocus()) { Lang.set(hint, "الكاميرا دي ملهاش تركيز تلقائي"); return; }
        afOn = !afOn;
        applyRequest();
        if (afChip != null) {
            afChip.setTextColor(afOn ? Ui.ACC_INK : Ui.TEXT2);
            afChip.setBackground(null);
        }
    }

    private void flip() {
        if (recording) { Toast.makeText(act, Lang.t("وقف التسجيل الأول"), Toast.LENGTH_SHORT).show(); return; }
        facing = facing == CameraCharacteristics.LENS_FACING_BACK
                ? CameraCharacteristics.LENS_FACING_FRONT : CameraCharacteristics.LENS_FACING_BACK;
        closeCamera();
        startPreview();
    }

    // ------------------------------------------------------------------ recording

    private void startRecording() {
        if (recording) return;
        if (!hasPermission() || act.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            open();
            return;
        }
        if (cam == null) { Lang.set(hint, "الكاميرا لسه مش جاهزة"); return; }
        // one microphone: the recorder takes it, so the live mic stream lets go first
        stopMic();
        try { Thread.sleep(120); } catch (InterruptedException ignored) { }
        try {
            Uri target = newRecordingUri();
            if (target == null) { Lang.set(hint, "مش قادر أعمل ملف"); return; }
            android.content.res.AssetFileDescriptor afd = act.getContentResolver().openAssetFileDescriptor(target, "rw");
            if (afd == null) { Lang.set(hint, "مش قادر أكتب الملف"); return; }
            rec = new MediaRecorder();
            rec.setAudioSource(MediaRecorder.AudioSource.MIC);
            rec.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            rec.setOutputFile(afd.getFileDescriptor());
            rec.setVideoEncodingBitRate(6000000);
            rec.setVideoFrameRate(30);
            rec.setVideoSize(720, 1280);
            rec.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            rec.prepare();

            try { if (session != null) session.close(); } catch (Exception ignored) { }
            session = null;
            openSession(rec.getSurface());
            rec.start();
            recording = true;
            startAt = System.currentTimeMillis();
            lastUri = target;
            lastTitle = nameOf(System.currentTimeMillis());
            Lang.set(recState, "●  بيتسجل");
            recState.setTextColor(0xFFE23B3B);
            stopBar(true);
            ui.post(ticker);
        } catch (Exception e) {
            hint.setText(Lang.t("التسجيل مش راضي يبدأ: ") + e.getMessage());
            try { if (rec != null) rec.release(); } catch (Exception ignored) { }
            rec = null;
        }
    }

    private void stopRecording(boolean restart) {
        if (!recording) return;
        recording = false;
        ui.removeCallbacks(ticker);
        String saved = lastTitle;
        try { rec.stop(); } catch (Exception e) { saved = ""; }
        try { rec.release(); } catch (Exception ignored) { }
        rec = null;
        Lang.set(recState, "جاهز");
        recState.setTextColor(Ui.TEXT2);
        stopBar(false);
        durView.setText("00:00");
        if (saved.length() > 0) {
            lastName.setText(saved + " · اتحفظ على التليفون");
            notifySaved(saved);
        } else {
            Lang.set(lastName, "التسجيل ما اتحفظش");
        }
        closeCamera();
        if (restart) startPreview();
        if (streaming) startMic();   // the microphone goes back to the PC after the file is closed
    }

    private final Runnable ticker = new Runnable() {
        public void run() {
            if (!recording) return;
            long s = (System.currentTimeMillis() - startAt) / 1000;
            durView.setText(String.format(java.util.Locale.US, "%02d:%02d", s / 60, s % 60));
            ui.postDelayed(this, 250);
        }
    };

    static String sizeText(long bytes) {
        if (bytes >= 1024L * 1024L * 1024L) return String.format(java.util.Locale.US, "%.1f جيجا", bytes / 1073741824.0);
        if (bytes >= 1024L * 1024L) return String.format(java.util.Locale.US, "%.0f ميجا", bytes / 1048576.0);
        if (bytes >= 1024L) return String.format(java.util.Locale.US, "%.0f كيلو", bytes / 1024.0);
        return bytes + " بايت";
    }

    private String nameOf(long ms) {
        return "camera-" + new java.text.SimpleDateFormat("yyyy-MM-dd-HHmm", java.util.Locale.US)
                .format(new java.util.Date(ms)) + ".mp4";
    }

    private Uri newRecordingUri() {
        try {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Video.Media.DISPLAY_NAME, nameOf(System.currentTimeMillis()));
            v.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
            if (Build.VERSION.SDK_INT >= 29) {
                return act.getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v);
            }
            java.io.File dir = act.getExternalFilesDir(android.os.Environment.DIRECTORY_MOVIES);
            if (dir == null) dir = act.getFilesDir();
            java.io.File f = new java.io.File(dir, nameOf(System.currentTimeMillis()));
            v.put(MediaStore.Video.Media.DATA, f.getAbsolutePath());
            return act.getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v);
        } catch (Exception e) {
            return null;
        }
    }

    /** «افتح»: the PC opens its own newest recording. The phone keeps its own copy as a fallback
     *  for when there is no link, and the PC's own words are what he sees when it refuses. */
    private void openOnPc() {
        if (!Pc.ready()) {
            if (lastUri != null) { openLast(); return; }
            Toast.makeText(act, Lang.t("محتاج وصلة بالكمبيوتر الأول"), Toast.LENGTH_SHORT).show();
            return;
        }
        new Thread(new Runnable() {
            public void run() {
                String err = null;
                try {
                    Pc.postJson("/rec/open", new org.json.JSONObject());
                } catch (Exception e) {
                    err = e.getMessage();
                }
                final String msg = err;
                ui.post(new Runnable() {
                    public void run() {
                        if (msg == null) Toast.makeText(act, Lang.t("اتفتح على الكمبيوتر"), Toast.LENGTH_SHORT).show();
                        else hint.setText(Lang.t("الكمبيوتر مردش على الفتح: ") + msg);
                    }
                });
            }
        }, "rec-open").start();
    }

    private void openLast() {
        if (lastUri == null) { Toast.makeText(act, Lang.t("مفيش تسجيل لسه"), Toast.LENGTH_SHORT).show(); return; }
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(lastUri, "video/mp4");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            act.startActivity(i);
        } catch (Exception e) {
            Toast.makeText(act, Lang.t("مفيش برنامج يفتح الفيديو"), Toast.LENGTH_SHORT).show();
        }
    }

    /** The phone tells him the moment a recording is saved. */
    void notifySaved(String name) {
        try {
            NotificationManager nm = (NotificationManager) act.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(CHANNEL, "تسجيل محفوظ", NotificationManager.IMPORTANCE_DEFAULT);
                nm.createNotificationChannel(ch);
            }
            Intent open = new Intent(act, MainActivity.class);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getActivity(act, 0, open, flags);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(act, CHANNEL) : new Notification.Builder(act);
            b.setSmallIcon(R.drawable.ic_camera)
                    .setContentTitle("التسجيل اتحفظ")
                    .setContentText(name)
                    .setContentIntent(pi)
                    .setAutoCancel(true);
            nm.notify(NOTE_ID, b.build());
        } catch (Exception ignored) { }
    }

    // ------------------------------------------------------------------ sources

    private void buildSourceChips() {
        if (srcRow == null) return;
        srcRow.removeAllViews();
        srcRow.addView(chip("الأمامية", facing == CameraCharacteristics.LENS_FACING_FRONT, new Runnable() {
            public void run() { setFacing(CameraCharacteristics.LENS_FACING_FRONT); }
        }), weight());
        srcRow.addView(chip("الخلفية", facing == CameraCharacteristics.LENS_FACING_BACK, new Runnable() {
            public void run() { setFacing(CameraCharacteristics.LENS_FACING_BACK); }
        }), weight());
        // the design's row is three sizes plus one frames chip: 1080p 720p 480p «30 إطار»
        int[] sizes = {1080, 720, 480};
        resRow.removeAllViews();
        for (int i = 0; i < sizes.length; i++) {
            final int w = sizes[i];
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0, Ui.dp(act, 28), 1f);
            rlp.setMarginStart(Ui.dp(act, i == 0 ? 0 : 8));
            resRow.addView(chipPill(w + "p", targetW == w, new Runnable() {
                public void run() { setTarget(w, targetFps); }
            }), rlp);
        }
        // one chip that cycles the frame rate: three chips in a quarter of the row wrapped into
        // a tower of text, and the design only ever shows one rate at a time
        // the design draws exactly one frame-rate chip, 30, so that is the rate we send
        fpsRow.removeAllViews();
        fpsRow.addView(chipPill("30 إطار", false, new Runnable() {
            public void run() { setTarget(targetW, 30); }
        }), new LinearLayout.LayoutParams(0, Ui.dp(act, 28), 1f));
        if (targetFps != 30) setTarget(targetW, 30);
        if (resBadge != null) resBadge.setText(targetW + "p · " + targetFps);
    }

    private LinearLayout.LayoutParams weight() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(act, 38), 1f);
        lp.setMarginStart(Ui.dp(act, 4));
        return lp;
    }

    /** A chip that stands on the page by itself: the sheet's inactive pill, and its active one. */
    private TextView chipPill(String label, boolean on, final Runnable tap) {
        TextView t = Ui.text(act, label, 12, on ? Ui.ACC_A : Ui.TEXT, on);
        t.setGravity(Gravity.CENTER);
        t.setBackground(on ? Ui.round(act, 0x1FF0B44A, Ui.ACC_A, 12) : Ui.solid(act, Ui.CARD2, 12));
        t.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { tap.run(); }
        });
        return t;
    }

    private TextView iconChip(String label, int iconRes, boolean on, final Runnable tap) {
        TextView t = chip(label, on, tap);
        t.setBackground(null);
        t.setCompoundDrawablesRelativeWithIntrinsicBounds(iconRes, 0, 0, 0);
        t.setCompoundDrawablePadding(Ui.dp(act, 5));
        t.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(on ? Ui.ACC_INK : Ui.TEXT2));
        return t;
    }

    private TextView chip(String label, boolean on, final Runnable tap) {
        TextView t = Ui.text(act, label, 12, on ? Ui.ACC_A : Ui.TEXT2, on);
        t.setGravity(Gravity.CENTER);
        t.setBackground(on ? Ui.solid(act, 0xFF1C2024, 12) : null);
        t.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { tap.run(); }
        });
        return t;
    }

    private void setFacing(int f) {
        if (facing == f) return;
        if (recording) { Toast.makeText(act, Lang.t("وقّف التسجيل الأول"), Toast.LENGTH_SHORT).show(); return; }
        facing = f;
        facingBadge.setText(f == CameraCharacteristics.LENS_FACING_FRONT ? "أمامية" : "خلفية");
        buildSourceChips();
        closeCamera();
        startPreview();
    }

    private void setTarget(int w, int fps) {
        if (targetW == w && targetFps == fps) return;
        targetW = w;
        targetFps = fps;
        pushW = w;
        pushStep = 0;
        buildSourceChips();
        if (recording) return;
        try { if (session != null) session.close(); } catch (Exception ignored) { }
        session = null;
        if (jpegR != null) { try { jpegR.close(); } catch (Exception ignored) { } jpegR = null; }
        startPreview();
    }

    // ------------------------------------------------------------------ to the PC

    /** The camera and the microphone go to the PC while this tab is open. The PC keeps only the
     *  newest picture, so a slow frame is dropped instead of queued. */
    private String facingPath() {
        return facing == CameraCharacteristics.LENS_FACING_FRONT ? "front" : "back";
    }

    /** One connection for the whole feed: frames go back to back on it, the way the protocol's
     *  /cam/stream route wants them. A fresh connection per frame was the old cost. */
    private boolean openCamStream() {
        if (camStream != null && camStream.alive()) return true;
        camStream = new Pc.Stream();
        if (camStream.open("/cam/stream?facing=" + facingPath(), "application/octet-stream")) return true;
        camStream = null;
        return false;
    }

    private void closeCamStream() {
        Pc.Stream st = camStream;
        camStream = null;
        if (st != null) st.close();
    }

    private void startStreaming() {
        if (streaming) return;
        if (!Pc.ready()) { Lang.set(hint, "محتاج وصلة بالكمبيوتر الأول"); return; }
        streaming = true;
        newestFrame = null;
        streamRoute = true;
        streamFails = 0;
        framesSent = 0;
        frameSender = new Thread(new Runnable() {
            public void run() {
                long period = Math.max(1, 1000 / Math.max(1, targetFps));
                while (streaming) {
                    byte[] f = newestFrame;
                    if (f == null) { sleep(4); continue; }
                    newestFrame = null;
                    long t0 = android.os.SystemClock.elapsedRealtime();
                    boolean ok = true;
                    if (streamRoute) {
                        if (!openCamStream()) {
                            streamFails++;
                            if (streamFails > 3) streamRoute = false;
                            sleep(200);
                            continue;
                        }
                        ok = camStream.write(f);
                        if (!ok) {
                            closeCamStream();
                            streamFails++;
                            if (streamFails > 3) streamRoute = false;
                            sleep(120);
                            continue;
                        }
                    } else {
                        try {
                            Pc.postBytes("/cam/frame?facing=" + facingPath(), f, "image/jpeg");
                            if (cameraOff) {
                                cameraOff = false;
                                ui.post(new Runnable() { public void run() { hint.setText(""); } });
                            }
                        } catch (Pc.CameraOff off) {
                            ui.post(new Runnable() { public void run() { closeBecausePc(); } });
                            break;
                        } catch (Exception e) {
                            ok = false;
                            sleep(80);
                        }
                    }
                    long dt = android.os.SystemClock.elapsedRealtime() - t0;
                    if (ok) { framesSent++; streamFails = 0; }
                    long wait = period - dt;
                    if (wait > 0) sleep(wait);
                }
            }
        }, "cam-frames");
        frameSender.setDaemon(true);
        frameSender.start();
        startMic();
        startInfoWatch();
    }

    /** What the PC actually receives, straight from /cam/info: the rate it reports is the one the
     *  recording will have, so it decides whether the pushed size is worth keeping. */
    private void startInfoWatch() {
        if (infoThread != null) return;
        infoThread = new Thread(new Runnable() {
            public void run() {
                int low = 0, high = 0, micTick = 0;
                while (streaming) {
                    sleep(500);
                    // the microphone line follows the one owner: «شغال» only while it really is
                    ui.post(new Runnable() { public void run() { refreshMicRow(); } });
                    if (micTick++ % 4 != 0) continue;
                    if (!streaming) break;
                    if (framesSent < 20) continue;
                    org.json.JSONObject r;
                    try { r = Pc.get("/cam/info"); } catch (Exception e) { continue; }
                    // the PC closed its camera: close ours and stay closed until HE opens it
                    if (!r.optBoolean("camon", true) || (!r.optBoolean("on", true) && !Pc.camOn())) {
                        ui.post(new Runnable() { public void run() { closeBecausePc(); } });
                        break;
                    }
                    double fps = r.optDouble("fps", -1);
                    if (fps < 0) continue;
                    if (fps < targetFps * 0.7) { low++; high = 0; }
                    else if (fps >= targetFps * 0.85) { high++; low = 0; }
                    else { low = 0; high = 0; }
                    if (low >= 2) { low = 0; stepPush(1); }
                    else if (high >= 5) { high = 0; stepPush(-1); }
                }
                infoThread = null;
            }
        }, "cam-info");
        infoThread.setDaemon(true);
        infoThread.start();
    }

    /** Step the pushed frame one notch, never above the selected chip, and never while the phone
     *  itself is recording: that recorder owns the camera. */
    private void stepPush(int dir) {
        if (rec != null) return;
        int[] steps = {1080, 720, 480};
        int cur = 0;
        for (int i = 0; i < steps.length; i++) if (steps[i] == pushW) cur = i;
        int next = cur + dir;
        if (next < 0) next = 0;
        if (next >= steps.length) next = steps.length - 1;
        if (steps[next] == pushW) return;
        if (steps[next] > targetW) return;
        pushW = steps[next];
        pushStep = next;
        ui.post(new Runnable() {
            public void run() {
                try { if (jpegR != null) { jpegR.close(); jpegR = null; } } catch (Exception ignored) { }
                closeCamera();
                startPreview();
            }
        });
    }

    /** «الكاميرا مقفولة من الكمبيوتر» + a real retry, and a quiet re-check until it opens again. */
    private void showCameraOff() {
        Lang.set(hint, "الكاميرا مقفولة من الكمبيوتر — افتحها هناك أو دوس إعادة المحاولة");
        hint.setTextColor(Ui.DANGER);
        if (retryBtn == null) {
            retryBtn = Ui.text(act, "إعادة المحاولة", 12, Ui.TEXT, true);
            retryBtn.setGravity(Gravity.CENTER);
            retryBtn.setPadding(Ui.dp(act, 14), Ui.dp(act, 8), Ui.dp(act, 14), Ui.dp(act, 8));
            retryBtn.setBackground(Ui.round(act, 0x1AF0B44A, 0x66F0B44A, 12));
            retryBtn.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { retryCamera(); }
            });
        }
        android.view.ViewParent parent = hint.getParent();
        if (parent instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) parent;
            if (retryBtn.getParent() == null) {
                android.widget.FrameLayout.LayoutParams rlp = new android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.gravity = Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM;
                rlp.setMargins(0, 0, 0, Ui.dp(act, 14));
                g.addView(retryBtn, rlp);
            }
        }
        retryBtn.setVisibility(View.VISIBLE);
        // and keep checking on our own: when he flips the switch back, it starts by itself
        if (cameraWatch == null) {
            cameraWatch = new Thread(new Runnable() {
                public void run() {
                    while (!cameraWatchStop) {
                        sleep(4000);
                        if (!cameraOff) { cameraWatch = null; return; }
                        if (Pc.camOn()) { ui.post(new Runnable() { public void run() { retryCamera(); } }); return; }
                    }
                    cameraWatch = null;
                }
            }, "cam-watch");
            cameraWatch.setDaemon(true);
            cameraWatch.start();
        }
    }

    private void retryCamera() {
        cameraOff = false;
        if (retryBtn != null) retryBtn.setVisibility(View.GONE);
        hint.setTextColor(Ui.TEXT3);
        hint.setText("");
        if (!streaming) startStreaming();
    }

    private void stopStreaming() {
        if (!streaming && micThread == null) return;
        streaming = false;
        cameraWatchStop = true;
        cameraOff = false;
        stopMic();
        closeCamStream();
        Thread t = frameSender;
        frameSender = null;
        if (t != null) t.interrupt();
        new Thread(new Runnable() {
            public void run() {
                try { Pc.postJson("/cam/stop", new JSONObject()); } catch (Exception ignored) { }
            }
        }, "cam-stop").start();
    }

    /** 16-bit little-endian mono PCM at 16 kHz, 640-byte blocks, 50 a second. */
    /** Test hook: a sample last recording, so a render shows that row filled like the design. */
    /** Test hook: a README picture shows the frame, not a message about a missing sensor. */
    public void clearPreviewNoteForTest() {
        if (hint != null) hint.setText("");
    }

    public void seedForTest() {
        setLastLines("آخر تسجيل: 12:44 · 184 م.ب", "ScreenLink-2026-12-27-0220.mp4");
    }

    private void setLastLines(String head, String name) {
        if (lastName == null) return;
        android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder(head);
        sb.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                0, sb.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (name != null && name.length() > 0) {
            int start = sb.length();
            sb.append("\n").append(name);
            sb.setSpan(new android.text.style.RelativeSizeSpan(0.82f), start, sb.length(),
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new android.text.style.ForegroundColorSpan(Ui.TEXT3), start, sb.length(),
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        lastName.setText(sb);
        if (lastMeta != null) lastMeta.setText(name == null ? "" : name);
    }

    private void startMic() {
        if (!act.prefs().getBoolean("cam_mic", true)) {        // «الميكروفون مع الكاميرا» is off
            setMicState("مقفول", Ui.TEXT3);
            return;
        }
        if (act.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            setMicState("محتاج إذن الميكروفون", Ui.DANGER);
            if (!micAsked) {
                micAsked = true;
                act.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_CAM);
            }
            return;
        }
        // one microphone for the whole app: PhoneMic owns it, the camera only asks for it
        PhoneMic.startForCamera(act);
        setMicState(PhoneMic.state(), "شغال".equals(PhoneMic.state()) ? 0xFF3DDC84 : Ui.DANGER);
    }

    private void stopMic() {
        PhoneMic.stopForCamera();
        setMicState(PhoneMic.state(), "شغال".equals(PhoneMic.state()) ? 0xFF3DDC84 : Ui.TEXT3);
    }

    /** The row follows the one owner, so a PC-driven microphone shows on the camera tab too. */
    private void refreshMicRow() {
        String st = PhoneMic.state();
        if (!st.equals(micState)) {
            setMicState(st, "شغال".equals(st) ? 0xFF3DDC84
                    : ("متوقف".equals(st) ? Ui.TEXT3 : Ui.DANGER));
        }
        micBytes = PhoneMic.bytes();
        int lv = PhoneMic.level();
        if (Math.abs(lv - micLevel) >= 4) {
            micLevel = lv;
            setMicState(micState, "شغال".equals(micState) ? 0xFF3DDC84 : Ui.DANGER);
        }
    }

    /** Test hooks: what the microphone line says, and whether anything was really sent. */
    public String micStateForTest() { return micState; }
    /** Test hook: the microphone start path on its own, without the camera in the way. */
    public void startMicForTest() { startMic(); }
    public long micBytesForTest() { return micBytes; }

    /** The line under the picture: one place that decides what «الميكروفون» says. */
    private void setMicState(final String ar, final int color) {
        micState = ar;
        act.runOnUiThread(new Runnable() {
            public void run() {
                if (micOnView != null) {
                    Lang.set(micOnView, ar);
                    micOnView.setTextColor(color);
                }
                if (micDotView != null) {
                    micDotView.setBackground(Ui.round(act, color, color, 8));
                }
                if (micBars != null && micBarViews != null) {
                    int lit = micLevel * micBarViews.length / 100;
                    for (int i = 0; i < micBarViews.length; i++) {
                        if (micBarViews[i] != null) micBarViews[i].setAlpha(i < lit ? 1f : 0.25f);
                    }
                }
            }
        });
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }

    /** The PC records what it is showing; the phone asks it to start and stop. */
    private void startPcRecording() {
        new Thread(new Runnable() {
            public void run() {
                try {
                    JSONObject body = new JSONObject();
                    body.put("source", "camera");
                    final JSONObject r = Pc.postJson("/rec/start", body);
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            if (r.optBoolean("ok", false)) {
                                pcRecordingId = r.optString("id", "");
                                beginTimer();
                            } else {
                                hint.setText(Lang.t("الكمبيوتر رفض التسجيل: ") + r.optString("error", ""));
                            }
                        }
                    });
                } catch (final Exception e) {
                    act.runOnUiThread(new Runnable() {
                        public void run() { hint.setText(Lang.t("مش قادر أبدأ تسجيل على الكمبيوتر: ") + e.getMessage()); }
                    });
                }
            }
        }, "rec-start").start();
    }

    private void stopPcRecording() {
        new Thread(new Runnable() {
            public void run() {
                try {
                    final JSONObject r = Pc.postJson("/rec/stop", new JSONObject());
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            String file = r.optString("file", "");
                            String name = file.length() == 0 ? pcRecordingId : file.substring(file.lastIndexOf('\\') + 1);
                            if (r.optBoolean("ok", false)) {
                                long ms = r.optLong("ms", 0), bytes = r.optLong("bytes", 0);
                                String meta = String.format(java.util.Locale.US, "%02d:%02d",
                                        (ms / 1000) / 60, (ms / 1000) % 60)
                                        + (bytes > 0 ? " · " + sizeText(bytes) : "");
                                setLastLines("آخر تسجيل: " + meta, name);
                                notifySaved(name);
                            } else {
                                lastName.setText(Lang.t("التسجيل ما اتحفظش: ") + r.optString("error", ""));
                            }
                            pcRecordingId = "";
                            endTimer();
                        }
                    });
                } catch (final Exception e) {
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            lastName.setText(Lang.t("مش قادر أوقف التسجيل: ") + e.getMessage());
                            endTimer();
                        }
                    });
                }
            }
        }, "rec-stop").start();
    }

    /** The bar is always there: quiet grey while idle, live red while a recording runs. */
    private void stopBar(boolean live) {
        if (stopBtn == null) return;
        stopBtn.setTextColor(live ? 0xFFE23B3B : Ui.TEXT3);
        stopBtn.setBackground(Ui.round(act, live ? 0x1FE23B3B : 0x14FFFFFF,
                live ? 0x66E23B3B : 0x22FFFFFF, 14));
        stopBtn.setAlpha(live ? 1f : 0.7f);
    }

    private void beginTimer() {
        recording = true;
        startAt = System.currentTimeMillis();
        Lang.set(recState, "●  بيتسجل");
        recState.setTextColor(0xFFE23B3B);
        stopBar(true);
        ui.post(ticker);
    }

    private void endTimer() {
        recording = false;
        ui.removeCallbacks(ticker);
        durView.setText("00:00");
        Lang.set(recState, "جاهز");
        recState.setTextColor(Ui.TEXT2);
        stopBar(false);
    }

    /** Four corner brackets and a rule-of-thirds grid, the way the design draws the frame. */
    private View buildViewfinder(Activity a) {
        android.widget.FrameLayout f = new android.widget.FrameLayout(a);
        int m = Ui.dp(a, 14), len = Ui.dp(a, 22), th = Ui.dp(a, 2), ink = 0x59FFFFFF;
        int[][] corners = new int[][]{{0, 0, 1, 1}, {1, 0, -1, 1}, {0, 1, 1, -1}, {1, 1, -1, -1}};
        for (int[] c : corners) {
            // each corner is two bars: one along the top/bottom edge and one down the side
            View h = new View(a);
            h.setBackgroundColor(ink);
            android.widget.FrameLayout.LayoutParams hlp = new android.widget.FrameLayout.LayoutParams(len, th);
            hlp.gravity = (c[1] == 0 ? Gravity.TOP : Gravity.BOTTOM) | (c[0] == 0 ? Gravity.LEFT : Gravity.RIGHT);
            hlp.setMargins(c[0] == 0 ? m : 0, c[1] == 0 ? m : 0, c[0] == 0 ? 0 : m, c[1] == 0 ? 0 : m);
            f.addView(h, hlp);
            View v = new View(a);
            v.setBackgroundColor(ink);
            android.widget.FrameLayout.LayoutParams vlp = new android.widget.FrameLayout.LayoutParams(th, len);
            vlp.gravity = hlp.gravity;
            vlp.setMargins(c[0] == 0 ? m : 0, c[1] == 0 ? m : 0, c[0] == 0 ? 0 : m, c[1] == 0 ? 0 : m);
            f.addView(v, vlp);
        }
        for (int i = 1; i <= 2; i++) {
            View v = new View(a);
            v.setBackgroundColor(0x14FFFFFF);
            android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams(
                    Ui.dp(a, 1), ViewGroup.LayoutParams.MATCH_PARENT);
            lp.gravity = Gravity.TOP | Gravity.LEFT;
            lp.leftMargin = Ui.dp(a, 26) + (i * (Ui.dp(a, 260))) / 3;
            f.addView(v, lp);
            View h = new View(a);
            h.setBackgroundColor(0x14FFFFFF);
            android.widget.FrameLayout.LayoutParams hp = new android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 1));
            hp.gravity = Gravity.TOP | Gravity.LEFT;
            hp.topMargin = Ui.dp(a, 26) + (i * (Ui.dp(a, 240))) / 3;
            f.addView(h, hp);
        }
        return f;
    }

    /** Four corner brackets over the preview, like the design's viewfinder. */
    private static class Viewfinder extends View {
        private final android.graphics.Paint p = new android.graphics.Paint();
        Viewfinder(Context c) {
            super(c);
            p.setStyle(android.graphics.Paint.Style.STROKE);
            p.setStrokeWidth(c.getResources().getDisplayMetrics().density * 2f);
            p.setColor(0x66FFFFFF);
            p.setAntiAlias(true);
        }
        protected void onDraw(android.graphics.Canvas c) {
            float m = getResources().getDisplayMetrics().density * 16f;
            float len = getResources().getDisplayMetrics().density * 22f;
            android.graphics.RectF tl = new android.graphics.RectF(m, m, m + len, m + len);
            c.drawArc(tl, 180, 90, false, p);
            android.graphics.RectF tr = new android.graphics.RectF(getWidth() - m - len, m, getWidth() - m, m + len);
            c.drawArc(tr, 270, 90, false, p);
            android.graphics.RectF bl = new android.graphics.RectF(m, getHeight() - m - len, m + len, getHeight() - m);
            c.drawArc(bl, 90, 90, false, p);
            android.graphics.RectF br = new android.graphics.RectF(getWidth() - m - len, getHeight() - m - len,
                    getWidth() - m, getHeight() - m);
            c.drawArc(br, 0, 90, false, p);
        }
    }

    // ------------------------------------------------------------------ test hooks

    public String durationForTest() { return durView.getText().toString(); }
    public boolean recordingForTest() { return recording; }
    public String lastNameForTest() { return lastName.getText().toString(); }
}
