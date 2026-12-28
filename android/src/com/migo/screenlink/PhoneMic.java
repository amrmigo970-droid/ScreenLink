package com.migo.screenlink;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;

/**
 * The phone's microphone, one owner for every caller: the camera tab and the PC's «M 1» command.
 *
 * Two wishes, one microphone. The camera asks while its tab is streaming; the PC asks with
 * «M 1» on the control socket. While either wants it the AudioRecord runs; when both let go it
 * closes. That is what keeps a second AudioRecord from fighting the first — a phone hands the
 * microphone to one client, and the loser gets silence with no error at all.
 *
 * The blocks go to the PC exactly as the camera path always sent them: POST
 * /mic/stream?rate=16000&ch=1, chunked, each block [4 bytes little-endian length][PCM].
 */
public class PhoneMic {
    public static final int RATE = 16000;
    private static final int BLOCK = 640;

    private static volatile boolean cameraWants = false;
    private static volatile boolean pcWants = false;
    private static volatile boolean running = false;
    private static volatile String state = "متوقف";
    private static volatile long bytes = 0;
    private static volatile String firstHex = null;
    private static volatile int level = 0;
    private static Thread thread;
    private static Pc.Stream stream;
    private static AudioRecord record;
    private static Context appCtx;

    public static synchronized boolean startForPc(Context c) {
        if (c != null) appCtx = c.getApplicationContext();
        pcWants = true;
        return ensure();
    }

    public static synchronized void stopForPc() {
        pcWants = false;
        if (!cameraWants) stopNow();
        else state = "شغال";
    }

    public static synchronized boolean startForCamera(Context c) {
        if (c != null) appCtx = c.getApplicationContext();
        cameraWants = true;
        return ensure();
    }

    public static synchronized void stopForCamera() {
        cameraWants = false;
        if (!pcWants) stopNow();
        else state = "شغال";
    }

    public static boolean isRunning() { return running; }
    public static String state() { return state; }
    public static long bytes() { return bytes; }
    public static String firstHex() { return firstHex; }
    public static int level() { return level; }

    /** The short reason the PC's «M no <reason>» carries. */
    public static String shortReason() {
        if ("محتاج إذن الميكروفون".equals(state)) return "permission";
        if ("الميكروفون مش راضي يفتح".equals(state)) return "busy";
        return "error";
    }

    private static boolean permitted() {
        Context c = appCtx;
        return c != null && c.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }

    private static boolean ensure() {
        if (running) return true;
        if (!permitted()) {
            state = "محتاج إذن الميكروفون";
            return false;
        }
        Context c = appCtx;
        if (c == null) { state = "الميكروفون مش راضي يفتح"; return false; }
        running = true;
        state = "بيبدأ";
        bytes = 0;
        level = 0;
        thread = new Thread(new Runnable() {
            public void run() { loop(); }
        }, "phone-mic");
        thread.setDaemon(true);
        thread.start();
        return true;
    }

    private static void loop() {
        try {
            int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
            int buf = Math.max(min, BLOCK * 8);
            record = new AudioRecord(MediaRecorder.AudioSource.MIC, RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, buf);
            record.startRecording();
            state = "شغال";
            byte[] block = new byte[BLOCK];
            while (running) {
                int n = record.read(block, 0, block.length);
                if (n <= 0) { sleep(20); continue; }
                level = rms(block, n);
                if (stream == null || !stream.alive()) {
                    stream = new Pc.Stream();
                    if (!stream.open("/mic/stream?rate=" + RATE + "&ch=1",
                            "application/octet-stream")) {
                        stream = null;
                        state = "مش قادر أوصل للكمبيوتر";
                        sleep(500);
                        continue;
                    }
                    state = "شغال";
                }
                // whole 16-bit samples only: one stray byte shifts every sample after it and the
                // speech arrives as noise
                if ((n & 1) == 1) n--;
                if (n <= 0) continue;
                byte[] out = n == block.length ? block : java.util.Arrays.copyOf(block, n);
                if (firstHex == null) {
                    // the same line the PC logs for its first block: two hexdumps of the same
                    // moment are how a format mismatch is proven instead of guessed
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < out.length && i < 32; i++) {
                        sb.append(String.format(java.util.Locale.US, "%02x", out[i] & 0xff));
                    }
                    firstHex = sb.toString();
                    android.util.Log.i("ScreenLink", "mic first block: " + firstHex
                            + " bytes=" + n + " rate=" + RATE + " ch=1 bits=16");
                }
                if (stream.write(out)) bytes += n;
                else { stream = null; sleep(300); }
            }
        } catch (Exception e) {
            state = "الميكروفون مش راضي يفتح";
        } finally {
            try { if (record != null) { record.stop(); record.release(); } } catch (Exception ignored) { }
            record = null;
            if (stream != null) { stream.close(); stream = null; }
            running = false;
            if (!cameraWants && !pcWants) state = "متوقف";
        }
    }

    private static synchronized void stopNow() {
        running = false;
        cameraWants = false;
        pcWants = false;
        Thread t = thread;
        thread = null;
        if (t != null) t.interrupt();
        state = "متوقف";
    }

    private static int rms(byte[] pcm, int n) {
        long sum = 0;
        int count = n / 2;
        for (int i = 0; i + 1 < n; i += 2) {
            int v = (short) ((pcm[i] & 0xFF) | (pcm[i + 1] << 8));
            sum += (long) v * v;
        }
        if (count <= 0) return 0;
        double r = Math.sqrt(sum / (double) count) / 32768.0;
        return (int) Math.min(100, r * 400);
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }
}
