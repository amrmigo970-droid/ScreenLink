package com.migo.screenlink;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.projection.MediaProjection;
import android.os.Build;

/**
 * The phone's own sound, sent to the PC: what plays on the phone comes out of the computer's
 * speakers. The PC asks for it with «A 1» on the control socket and stops it with «A 0»; «A 2»
 * mutes without tearing the stream down, so coming back is instant.
 *
 * The source is AudioPlaybackCapture on the projection that is already running for screen sharing
 * (Android 10 and up). That is also its limit: no projection, no sound. Calls are never captured
 * (the system keeps USAGE_VOICE_COMMUNICATION out), apps that set allowAudioPlaybackCapture=false
 * stay silent (Netflix and its like), DRM audio is silent, and everything else playing is mixed
 * into one stream.
 *
 * The wire is the microphone's wire: POST /ph/audio?rate=<hz>&ch=<n>, chunked, each block
 * [4 bytes little-endian length][16-bit little-endian PCM].
 */
public class PhoneAudio {
    private static volatile boolean running = false;
    private static volatile boolean muted = false;
    private static volatile String state = "متوقف";
    private static Thread thread;
    private static Pc.Stream stream;
    private static AudioRecord record;
    private static Context appCtx;
    private static volatile long bytes = 0;

    public static boolean isRunning() { return running; }
    public static boolean isMuted() { return muted; }
    public static String state() { return state; }
    public static long bytes() { return bytes; }

    /** «A 1»: start sending. Returns "" when it worked, or the short reason for «A no <reason>». */
    public static synchronized String start(Context c) {
        if (c != null) appCtx = c.getApplicationContext();
        if (running) { muted = false; return ""; }
        if (Build.VERSION.SDK_INT < 29) { state = "محتاج أندرويد 10"; return "sdk"; }
        Context ctx = appCtx;
        if (ctx == null) { state = "مفيش سياق"; return "error"; }
        if (ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            state = "محتاج إذن الميكروفون";
            return "permission";
        }
        MediaProjection projection = ScreenStreamService.projectionForCapture();
        if (projection == null) {
            state = "بث الشاشة مش شغال";
            return "noshare";
        }
        running = true;
        muted = false;
        bytes = 0;
        state = "بيبدأ";
        final MediaProjection p = projection;
        thread = new Thread(new Runnable() {
            public void run() { loop(p); }
        }, "phone-audio");
        thread.setDaemon(true);
        thread.start();
        return "";
    }

    /** «A 0»: stop, and close the stream for real. */
    public static synchronized void stop() {
        running = false;
        muted = false;
        Thread t = thread;
        thread = null;
        if (t != null) t.interrupt();
        state = "متوقف";
    }

    /** «A 2»: mute or unmute without touching the stream. */
    public static void mute(boolean on) {
        muted = on;
        if (running) state = on ? "مكتوم" : "شغال";
    }

    private static void loop(MediaProjection projection) {
        try {
            int rate = 48000;
            int ch = 2;
            AudioPlaybackCaptureConfiguration cfg =
                    new AudioPlaybackCaptureConfiguration.Builder(projection)
                            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                            .addMatchingUsage(AudioAttributes.USAGE_GAME)
                            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                            .build();
            int min = AudioRecord.getMinBufferSize(rate,
                    ch == 1 ? AudioFormat.CHANNEL_IN_MONO : AudioFormat.CHANNEL_IN_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT);
            int buf = Math.max(min > 0 ? min : 0, 3840 * 4);
            record = new AudioRecord.Builder()
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(ch == 1 ? AudioFormat.CHANNEL_IN_MONO
                                    : AudioFormat.CHANNEL_IN_STEREO)
                            .build())
                    .setBufferSizeInBytes(buf)
                    .setAudioPlaybackCaptureConfig(cfg)
                    .build();
            record.startRecording();
            state = "شغال";
            byte[] block = new byte[3840];   // 20 ms at 48 kHz stereo
            while (running) {
                int n = record.read(block, 0, block.length);
                if (n <= 0) { sleep(20); continue; }
                if ((n & 1) == 1) n--;       // whole 16-bit samples only
                if (n <= 0) continue;
                byte[] out = n == block.length ? block : java.util.Arrays.copyOf(block, n);
                if (muted) {
                    out = new byte[n];       // silence on the wire, stream stays open
                }
                if (stream == null || !stream.alive()) {
                    stream = new Pc.Stream();
                    if (!stream.open("/ph/audio?rate=" + rate + "&ch=" + ch,
                            "application/octet-stream")) {
                        stream = null;
                        state = "مش قادر أوصل للكمبيوتر";
                        sleep(500);
                        continue;
                    }
                    state = muted ? "مكتوم" : "شغال";
                }
                if (stream.write(out)) bytes += n;
                else { stream = null; sleep(300); }
            }
        } catch (Exception e) {
            state = "الصوت مش راضي يبدأ";
        } finally {
            try { if (record != null) { record.stop(); record.release(); } } catch (Exception ignored) { }
            record = null;
            if (stream != null) { stream.close(); stream = null; }
            running = false;
            state = "متوقف";
        }
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }
}
