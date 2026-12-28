package com.migo.screenlink;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.WindowManager;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;

public class ScreenStreamService extends Service {
    public static final String ACTION_START = "com.migo.screenlink.START";
    public static final String ACTION_STOP = "com.migo.screenlink.STOP";
    private static final String TAG = "ScreenLink";
    private static final String CHANNEL = "screenlink";

    /** Read by the Screen tab so the counter can show what is really happening. */
    public static volatile boolean streaming = false;
    /** The projection the screen share is already running on: the only door to audio capture.
     *  Null when nothing is being shared, which is exactly when capture is impossible. */
    public static android.media.projection.MediaProjection projectionForCapture() {
        ScreenStreamService s = instance;
        if (s == null || !streaming) return null;
        return s.projection;
    }

    public static volatile int encFps = 0;
    public static volatile int sentFps = 0;
    public static volatile int droppedTotal = 0;
    public static volatile String authError = null;

    private MediaProjection projection;
    private MediaCodec codec;
    private VirtualDisplay display;
    private android.view.Surface inputSurface;
    private static volatile ScreenStreamService live;
    /** False only while the phone's screen is off: the app being in the background must NOT
     *  stop the stream, because sharing the phone screen to the PC is done while using the
     *  phone. Nothing else may turn this off. */
    private volatile boolean sending = true;
    private android.content.BroadcastReceiver screenRx;
    private volatile int targetBits = 1200000;   // what the encoder is allowed right now
    private volatile int dropsLastSecond = 0;
    private volatile int cleanSeconds = 0;
    public static volatile int reconnects = 0;
    public static volatile String lastStall = "";
    private Thread encodeThread;
    private Thread netThread;
    private Thread tickThread;
    private volatile boolean running;
    private volatile Socket socket;
    private volatile OutputStream out;
    private String token = "";
    private String host = "192.168.1.3";
    private int port = 8732;
    private int width = 720;
    private int height = 1280;
    private int dpi = 320;
    private int maxW = 960;

    private final ArrayDeque<byte[]> queue = new ArrayDeque<byte[]>();
    private static final int MAX_QUEUE = 6;   // ~200ms of slack: 3 dropped a frame on every hiccup
    private int encCount = 0;
    private byte[] csd0, csd1;
    private int sentCount = 0;

    private static volatile ScreenStreamService instance;

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        live = this;
        // the only thing that stops the stream: the phone's screen going off. The app being in the
        // background is normal — that is what sharing a phone screen to a PC is for.
        try {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(Context.POWER_SERVICE);
            sending = pm == null || pm.isInteractive();
            screenRx = new android.content.BroadcastReceiver() {
                public void onReceive(Context c, android.content.Intent i) {
                    String a = i == null || i.getAction() == null ? "" : i.getAction();
                    if (android.content.Intent.ACTION_SCREEN_OFF.equals(a)) setVisible(false);
                    else if (android.content.Intent.ACTION_SCREEN_ON.equals(a)) setVisible(true);
                }
            };
            android.content.IntentFilter f = new android.content.IntentFilter();
            f.addAction(android.content.Intent.ACTION_SCREEN_OFF);
            f.addAction(android.content.Intent.ACTION_SCREEN_ON);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenRx, f, Context.RECEIVER_NOT_EXPORTED);
            else registerReceiver(screenRx, f);
        } catch (Exception e) {
            Log.w(TAG, "screen receiver: " + e);
        }
    }

    /**
     * A stop that cannot be missed. The intent route (ACTION_STOP) depends on the start command
     * actually arriving; this closes the projection, the encoder and the video socket right here,
     * so the PC sees the connection drop and clears its own picture.
     */
    public static void kill() {
        ScreenStreamService s = instance;
        if (s != null) {
            try { s.shutdownNow(); } catch (Throwable ignored) { }
            try { s.stopSelf(); } catch (Throwable ignored) { }
        }
        streaming = false;
    }

    /** Everything a stop has to undo, in one place, callable from kill() and onDestroy(). */
    private void shutdownNow() {
        running = false;
        streaming = false;
        encFps = 0;
        sentFps = 0;
        try { closeSocket(); } catch (Throwable ignored) { }
        try { if (display != null) { display.release(); display = null; } } catch (Throwable ignored) { }
        try {
            if (codec != null) { codec.stop(); codec.release(); codec = null; }
        } catch (Throwable ignored) { }
        try { if (projection != null) { projection.stop(); projection = null; } } catch (Throwable ignored) { }
        try { stopForeground(true); } catch (Throwable ignored) { }
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        createChannel();
        Intent stop = new Intent(this, ScreenStreamService.class);
        stop.setAction(ACTION_STOP);
        android.app.PendingIntent stopPi = android.app.PendingIntent.getService(
                this, 1, stop, android.app.PendingIntent.FLAG_UPDATE_CURRENT
                        | (Build.VERSION.SDK_INT >= 23 ? android.app.PendingIntent.FLAG_IMMUTABLE : 0));
        Notification n;
        try {
            n = new Notification.Builder(this, CHANNEL)
                    .setContentTitle("ScreenLink")
                    .setContentText("Sending this screen to the PC")
                    .setSmallIcon(R.drawable.ic_notify)
                    .setOngoing(true)
                    .addAction(new Notification.Action.Builder(
                            android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_notify),
                            "إيقاف", stopPi).build())
                    .build();
        } catch (Throwable t) {
            // a notification problem must never kill the stream: the service still goes foreground
            Log.w(TAG, "notification action failed: " + t);
            n = new Notification.Builder(this, CHANNEL)
                    .setContentTitle("ScreenLink")
                    .setContentText("Sending this screen to the PC")
                    .setSmallIcon(R.drawable.ic_notify)
                    .setOngoing(true)
                    .build();
        }
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(1, n);
        }

        if (intent == null) { stopSelf(); return START_NOT_STICKY; }
        if (running) { running = false; closeSocket(); }
        token = intent.getStringExtra("token");
        if (token == null) token = "";
        authError = null;
        host = intent.getStringExtra("host");
        if (host == null || host.length() == 0) host = "192.168.1.3";
        port = intent.getIntExtra("port", 8732);
        int resultCode = intent.getIntExtra("code", 0);
        Intent data = intent.getParcelableExtra("data");
        if (data == null) { stopSelf(); return START_NOT_STICKY; }

        measureScreen();
        try {
            startCapture(resultCode, data);
        } catch (Exception e) {
            Log.e(TAG, "capture failed", e);
            stopSelf();
            return START_NOT_STICKY;
        }
        running = true;
        streaming = true;
        // he turns the phone while sharing: the picture has to come out the new way round
        try {
            lastRotation = rotationNow();
            android.hardware.display.DisplayManager dm =
                    (android.hardware.display.DisplayManager) getSystemService(DISPLAY_SERVICE);
            if (dm != null && displayListener == null) {
                displayListener = new android.hardware.display.DisplayManager.DisplayListener() {
                    public void onDisplayAdded(int id) { }
                    public void onDisplayRemoved(int id) { }
                    public void onDisplayChanged(int id) { restartForRotation(); }
                };
                dm.registerDisplayListener(displayListener, new Handler(Looper.getMainLooper()));
            }
        } catch (Exception ignored) { }
        startNet();
        startEncoder();
        startTicker();
        return START_NOT_STICKY;
    }

    /** The screen is only sent while the app is actually on screen: a stream that keeps encoding
     *  in the background is the 22% he saw, and nobody is looking at it. The projection and the
     *  encoder stay alive, so coming back is instant. */
    public static void setVisible(boolean visible) {
        ScreenStreamService s = live;
        if (s == null) return;
        boolean was = s.sending;
        s.sending = visible;
        Log.i(TAG, visible ? "sending on" : "sending off (screen off)");
        if (visible && !was) {
            // coming back from a screen-off: the PC needs a keyframe to start decoding again.
            // The socket and the virtual display are never touched here — that is what killed
            // the stream for good on his phone.
            s.requestKeyFrame();
        }
    }

    /** Test hook: is the sender allowed to put frames on the wire right now. */
    public static boolean sendingForTest() {
        ScreenStreamService s = live;
        return s == null || s.sending;
    }

    public static boolean isLive() { return live != null; }

    private void measureScreen() {
        WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        Point p = new Point();
        int rot = 0;
        if (Build.VERSION.SDK_INT >= 17) {
            android.view.Display d = wm.getDefaultDisplay();
            d.getRealSize(p);
            try { rot = d.getRotation(); } catch (Exception ignored) { }
            dpi = getResources().getDisplayMetrics().densityDpi;
        }
        int sw = p.x > 0 ? p.x : 1080;
        int sh = p.y > 0 ? p.y : 1920;
        // some panels answer with their natural size whatever the rotation: the rotation says
        // which way round the picture has to come out, so it wins
        boolean wantLandscape = rot == android.view.Surface.ROTATION_90 || rot == android.view.Surface.ROTATION_270;
        if (wantLandscape != (sw > sh)) { int t = sw; sw = sh; sh = t; }
        Log.i(TAG, "display rotation " + rot + " -> " + sw + "x" + sh);
        maxW = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE).getInt("quality", 486);
        int w = Math.min(sw, maxW);
        int h = (int) Math.round((double) sh * w / sw);
        width = w - (w % 2);
        height = h - (h % 2);
        outW = width;
        outH = height;
        outRot = rot;
        Log.i(TAG, "capture " + width + "x" + height + " from " + sw + "x" + sh);
    }

    private void startCapture(int resultCode, Intent data) throws IOException {
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(resultCode, data);
        if (projection == null) throw new IOException("no projection");
        // the OS can end the projection on its own (its screen-cast chip, another app taking it).
        // Without this callback the service kept running with a dead display: the notification
        // stayed and the app still believed it was streaming.
        projection.registerCallback(new MediaProjection.Callback() {
            public void onStop() {
                Log.i(TAG, "projection stopped by the system");
                stopSelf();
            }
        }, new Handler(Looper.getMainLooper()));

        startCaptureBody();
    }

    /** The encoder and the virtual display, built from the current width and height. */
    private void startCaptureBody() throws IOException {
        int fps = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE).getInt("fps", 30);
        // 486x1080 does not need 2.5M: a fat stream bursts past the wifi and the queue starts
        // dropping, which is the chopping he sees. Small size, small bitrate, longer keyframe gap.
        int bits = bitrateFor(maxW);
        targetBits = bits;
        startBits = bits;

        // Ask for a fixed, predictable stream; fall back step by step if the encoder refuses.
        MediaFormat fmt = null;
        for (int attempt = 0; attempt < 3 && fmt == null; attempt++) {
            MediaFormat f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            f.setInteger(MediaFormat.KEY_BIT_RATE, bits);
            f.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
            f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, maxW >= 960 ? 1 : 2);
            if (attempt < 2) {
                try { f.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline); } catch (Exception ignored) { }
                try { f.setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel4); } catch (Exception ignored) { }
            }
            if (attempt < 1) {
                try { f.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR); } catch (Exception ignored) { }
            }
            MediaCodec c = null;
            try {
                c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
                c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                codec = c;
                fmt = f;
                Log.i(TAG, "encoder configured, attempt " + attempt);
            } catch (Exception e) {
                Log.w(TAG, "encoder configure failed, attempt " + attempt, e);
                if (c != null) { try { c.release(); } catch (Exception ignored) { } }
            }
        }
        if (fmt == null) throw new IOException("no usable encoder format");
        android.view.Surface surface = codec.createInputSurface();
        inputSurface = surface;
        codec.start();
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { stopSelf(); }
        }, new Handler(Looper.getMainLooper()));
        display = projection.createVirtualDisplay("ScreenLink", width, height, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, null);

    }

    private int rotationNow() {
        try {
            WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
            return wm.getDefaultDisplay().getRotation();
        } catch (Exception e) { return 0; }
    }

    private int lastRotation = -1;
    /** What the phone announced to the PC, for the readout on the tab while the tilt is settled. */
    public static volatile int outW = 0, outH = 0, outRot = -1;
    /** The size the encoder really produced, which is what the header must announce. */
    private volatile boolean headerSized = false;
    private volatile int encodeGen = 0;
    private android.hardware.display.DisplayManager.DisplayListener displayListener;

    /** He turned the phone: the frames have to come out the new way round, and the PC has to be
     *  told, because the size in the header is the size it draws. */
    private void restartForRotation() {
        if (!running) return;
        final int rot = rotationNow();
        if (rot == lastRotation) return;
        lastRotation = rot;
        Log.i(TAG, "rotation changed to " + rot + ", restarting the capture");
        new Thread(new Runnable() {
            public void run() {
                try {
                    try { if (display != null) display.release(); } catch (Exception ignored) { }
                    display = null;
                    encodeGen++;
                    MediaCodec old = codec;
                    codec = null;
                    Thread oldThread = encodeThread;
                    encodeThread = null;
                    if (oldThread != null) { try { oldThread.join(400); } catch (InterruptedException ignored) { } }
                    if (old != null) {
                        try { old.stop(); } catch (Exception ignored) { }
                        try { old.release(); } catch (Exception ignored) { }
                    }
                    encodeThread = null;
                    csd0 = null;
                    csd1 = null;
                    headerSized = false;
                    synchronized (queue) { queue.clear(); }
                    measureScreen();
                    startCaptureBody();
                    startEncoder();
                    closeSocket();     // a fresh SLV2 with the new size, and fresh SPS/PPS
                } catch (Exception e) {
                    Log.e(TAG, "rotation restart failed", e);
                }
            }
        }, "rot-restart").start();
    }

    private void startEncoder() {
        final int gen = ++encodeGen;
        final MediaCodec mine = codec;
        encodeThread = new Thread(new Runnable() {
            public void run() {
                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                while (running && gen == encodeGen && mine != null) {
                    try {
                        int idx = mine.dequeueOutputBuffer(info, 10000);
                        if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            MediaFormat of = mine.getOutputFormat();
                            try {
                                int ew = of.getInteger(MediaFormat.KEY_WIDTH);
                                int eh = of.getInteger(MediaFormat.KEY_HEIGHT);
                                if (ew > 0 && eh > 0) {
                                    // the surface the encoder was handed decides the frame size, not
                                    // the number read off the panel: announce what it really encodes
                                    width = ew;
                                    height = eh;
                                    outW = ew;
                                    outH = eh;
                                }
                            } catch (Exception ignored) { }
                            headerSized = true;
                            ByteBuffer b0 = of.getByteBuffer("csd-0");
                            ByteBuffer b1 = of.getByteBuffer("csd-1");
                            if (b0 != null) {
                                csd0 = bytesOf(b0);
                                enqueue(csd0);
                            }
                            if (b1 != null) {
                                csd1 = bytesOf(b1);
                                enqueue(csd1);
                            }
                        } else if (idx >= 0) {
                            ByteBuffer buf = mine.getOutputBuffer(idx);
                            if (buf != null && info.size > 0) {
                                buf.position(info.offset);
                                buf.limit(info.offset + info.size);
                                ByteBuffer copy = ByteBuffer.allocate(info.size);
                                copy.put(buf);
                                copy.flip();
                                enqueue(bytesOf(copy));
                            }
                            mine.releaseOutputBuffer(idx, false);
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "encode loop", e);
                        break;
                    }
                }
            }
        }, "encode");
        encodeThread.start();
    }

    private static byte[] bytesOf(ByteBuffer b) {
        byte[] body = new byte[b.remaining()];
        b.get(body);
        return body;
    }

    /** Hands a frame to the sender without ever blocking the encoder. */
    private void enqueue(byte[] frame) {
        synchronized (queue) {
            while (queue.size() >= MAX_QUEUE) {
                queue.pollFirst();
                droppedTotal++;
            }
            queue.addLast(frame);
            queue.notifyAll();
        }
        encCount++;
    }

    private void startNet() {
        netThread = new Thread(new Runnable() {
            public void run() {
                while (running) {
                    try {
                        Socket s = new Socket();
                        s.connect(new InetSocketAddress(host, port), 4000);
                        s.setTcpNoDelay(true);
                        OutputStream o = s.getOutputStream();
                        for (int i = 0; i < 30 && running && !headerSized; i++) {
                            try { Thread.sleep(50); } catch (InterruptedException ignored) { }
                        }
                        String hello = "SLV2 " + token + " " + width + " " + height + "\n";
                        o.write(hello.getBytes("US-ASCII"));
                        o.flush();
                        // the PC answers NOAUTH and hangs up when the code is wrong
                        try {
                            s.setSoTimeout(1500);
                            java.io.BufferedReader in = new java.io.BufferedReader(
                                    new java.io.InputStreamReader(s.getInputStream(), "US-ASCII"));
                            String first = in.readLine();
                            if (first != null && first.startsWith("NOAUTH")) {
                                authError = "الكود مش مقبول";
                                Log.w(TAG, "NOAUTH from PC");
                                running = false;
                                streaming = false;
                                throw new IOException("noauth");
                            }
                            s.setSoTimeout(0);
                        } catch (java.net.SocketTimeoutException te) {
                            s.setSoTimeout(0);
                        }
                        socket = s;
                        out = o;
                        synchronized (queue) { queue.clear(); }
                        // the decoder cannot start without SPS/PPS, and the first ones were made
                        // long before this socket existed, so put them back at the head
                        synchronized (queue) {
                            if (csd0 != null) queue.addLast(csd0);
                            if (csd1 != null) queue.addLast(csd1);
                        }
                        requestKeyFrame();
                        Log.i(TAG, "connected to " + host + ":" + port);
                        int framesOnConn = 0;
                        while (running && !s.isClosed()) {
                            byte[] frame = null;
                            synchronized (queue) {
                                if (queue.isEmpty()) {
                                    try { queue.wait(200); } catch (InterruptedException ignored) { }
                                }
                                frame = queue.pollFirst();
                            }
                            if (frame == null) continue;
                            if (!sending) { continue; }   // screen off: keep the pipe, drop the frames
                            // (not counted as a drop: the adaptive bitrate must not react to a pause)
                            long t0 = System.currentTimeMillis();
                            write(o, frame);
                            long took = System.currentTimeMillis() - t0;
                            framesOnConn++;
                            if (isStall(took, framesOnConn)) {
                                // the PC stopped reading: keeping the pipe only freezes the picture.
                                // Drop it and come back with a fresh keyframe instead.
                                lastStall = "الكتابة اتأخرت " + took + "ms — الوصل اتقفل وبيتفتح تاني";
                                Log.w(TAG, lastStall);
                                throw new IOException("write stalled " + took + "ms");
                            }
                            sentCount++;
                        }
                    } catch (Exception e) {
                        Log.w(TAG, "connect failed: " + e);
                    }
                    closeSocket();
                    if (!running) break;
                    reconnects++;
                    // a reconnect costs a black picture until the next keyframe: one second, not three
                    long wait = reconnects <= 3 ? 1000 : 3000;
                    try { Thread.sleep(wait); } catch (InterruptedException ignored) { }
                }
            }
        }, "net");
        netThread.start();
    }

    /** A write that takes over three seconds is a dead pipe, not a slow one. The first frames of a
     *  fresh connection are exempt: the PC is still starting its decoder and a slow first write is
     *  normal, not a failure. */
    static boolean isStall(long tookMs, int framesOnThisConnection) {
        return framesOnThisConnection > 5 && tookMs > 3000;
    }

    private void write(OutputStream o, byte[] body) throws IOException {
        int len = body.length;
        byte[] head = new byte[4];
        head[0] = (byte) ((len >>> 24) & 0xff);
        head[1] = (byte) ((len >>> 16) & 0xff);
        head[2] = (byte) ((len >>> 8) & 0xff);
        head[3] = (byte) (len & 0xff);
        o.write(head);
        o.write(body);
        o.flush();
    }

    /** Once a second: turn the raw counters into the two numbers the Screen tab shows. */
    private void startTicker() {
        tickThread = new Thread(new Runnable() {
            public void run() {
                int lastEnc = 0, lastSent = 0;
                int lastDrops = 0;
                while (running) {
                    try { Thread.sleep(1000); } catch (InterruptedException e) { break; }
                    int e = encCount, s = sentCount;
                    encFps = Math.max(0, e - lastEnc);
                    sentFps = Math.max(0, s - lastSent);
                    lastEnc = e;
                    lastSent = s;
                    int d = droppedTotal;
                    dropsLastSecond = Math.max(0, d - lastDrops);
                    lastDrops = d;
                    // the queue only drops when the link cannot carry what the encoder makes:
                    // ask the encoder for less instead of throwing frames away, then climb back
                    if (dropsLastSecond > 2) {
                        cleanSeconds = 0;
                        int want = stepDown(targetBits);
                        if (want < targetBits) { targetBits = want; applyBitrate(want); }
                    } else if (dropsLastSecond == 0) {
                        if (++cleanSeconds >= 5 && targetBits < startBits) {
                            cleanSeconds = 0;
                            int want = Math.min(startBits, (int) (targetBits * 1.25));
                            targetBits = want;
                            applyBitrate(want);
                        }
                    }
                }
                encFps = 0;
                sentFps = 0;
            }
        }, "ticker");
        tickThread.start();
    }

    private volatile int startBits = 1200000;

    /** What a size is allowed to start with: 486 gets 1.2M, not 2.5M. */
    static int bitrateFor(int maxW) {
        return maxW >= 1280 ? 6000000 : (maxW >= 960 ? 3000000 : 1200000);
    }

    /** One congestion step: never below 400k, and it climbs back on its own when the link is clean. */
    static int stepDown(int bits) {
        int want = (int) (bits * 0.7);
        return Math.max(400000, want);
    }

    /** Change the encoder's bitrate while it runs, so a slow link costs sharpness, not frames. */
    private void applyBitrate(int bits) {
        try {
            android.os.Bundle b = new android.os.Bundle();
            b.putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bits);
            if (codec != null) codec.setParameters(b);
            Log.i(TAG, "bitrate -> " + bits);
        } catch (Exception e) {
            Log.w(TAG, "bitrate change failed: " + e);
        }
    }

    private void requestKeyFrame() {
        try {
            android.os.Bundle b = new android.os.Bundle();
            b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
            if (codec != null) codec.setParameters(b);
        } catch (Exception e) {
            Log.w(TAG, "sync frame request failed", e);
        }
    }

    private synchronized void closeSocket() {
        out = null;
        Socket s = socket;
        socket = null;
        if (s != null) {
            try { s.close(); } catch (IOException ignored) { }
        }
        synchronized (queue) { queue.clear(); }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(new NotificationChannel(CHANNEL, "ScreenLink", NotificationManager.IMPORTANCE_LOW));
            }
        }
    }

    private void dropDisplayListener() {
        try {
            android.hardware.display.DisplayManager dm =
                    (android.hardware.display.DisplayManager) getSystemService(DISPLAY_SERVICE);
            if (dm != null && displayListener != null) dm.unregisterDisplayListener(displayListener);
        } catch (Exception ignored) { }
        displayListener = null;
    }

    @Override
    public void onDestroy() {
        dropDisplayListener();
        try { if (screenRx != null) unregisterReceiver(screenRx); } catch (Exception ignored) { }
        screenRx = null;
        shutdownNow();
        if (instance == this) instance = null;
        if (live == this) live = null;
        super.onDestroy();
    }
}
