package com.migo.screenlink;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.util.Log;

import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayDeque;

/**
 * Plays the PC's system sound: GET /audio/info for the real rate, then GET /audio.pcm
 * (raw signed 16-bit PCM, no header) into an AudioTrack in stream mode.
 *
 * The jitter buffer lives here, not in AudioTrack, so its depth is known and controlled:
 *  - it settles where the network actually is: the target climbs in small steps when the
 *    buffer starves, and otherwise holds;
 *  - it only trims when the depth is far over the target, and every trim fades in, because a
 *    hard splice is itself an audible click;
 *  - the live depth and the target are published for the Screen tab.
 * Unsynced with the video on purpose: the video stream carries no timestamps yet.
 */
public class AudioStream {
    private static final String TAG = "ScreenLink";

    private static final int START_MS = 100;
    private static final int FLOOR_MS = 90;
    private static final int STEP_UP_MS = 20;
    private static final int STEP_DOWN_MS = 10;
    private static final int MAX_MS = 300;
    private static final int HEADROOM_MS = 120;
    private static final long HEALTH_MS = 6000;
    private static final long SHRINK_EVERY_MS = 2500;
    private static final int FADE_MS = 5;

    public static volatile String state = "—";
    public static volatile String detail = "";
    public static volatile int depthMs = 0;
    public static volatile int targetMs = START_MS;
    public static volatile int trims = 0;
    public static volatile int starves = 0;
    public static volatile boolean muted = false;
    /** What /audio/info last said about the PC's own audio pump, verbatim. */
    public static volatile String infoOn = "";
    public static volatile int infoPkts = -1;
    public static volatile long infoPktAge = -1;
    /** /audio/info's own error text, verbatim, when the PC sends one. */
    public static volatile String infoErr = "";
    /** When infoPkts last moved, so «شغال» cannot be said over a frozen counter. */
    public static volatile long infoPktsAt = 0;
    /** The last audio packet that actually arrived, for the control tab's diagnostic line. */
    public static volatile long lastPacketAt = 0;
    public static volatile int lastPacketBytes = 0;
    private static volatile AudioTrack current;

    private static volatile boolean running = false;
    private static volatile boolean playing = false;
    private static volatile String baseUrl = "";
    private static Thread thread;

    private static final class Buf {
        final ArrayDeque<byte[]> chunks = new ArrayDeque<byte[]>();
        int bytes = 0;

        synchronized void add(byte[] c) {
            chunks.addLast(c);
            bytes += c.length;
            notifyAll();
        }

        synchronized int size() { return bytes; }

        synchronized void waitFor(int target, long ms) {
            long until = System.currentTimeMillis() + ms;
            while (bytes < target) {
                long left = until - System.currentTimeMillis();
                if (left <= 0) return;
                try { wait(left); } catch (InterruptedException ignored) { return; }
            }
        }

        synchronized byte[] take() throws InterruptedException {
            while (chunks.isEmpty()) wait(200);
            byte[] c = chunks.pollFirst();
            bytes -= c.length;
            return c;
        }

        /** Throws away the oldest audio until only target bytes are held. */
        synchronized int trimTo(int target) {
            int dropped = 0;
            while (bytes > target && !chunks.isEmpty()) {
                byte[] c = chunks.pollFirst();
                dropped += c.length;
                bytes -= c.length;
            }
            return dropped;
        }

        /** Ramps the first few milliseconds in, so a trim or a start is not a click. */
        synchronized void fadeInHead(int samples, int ch) {
            byte[] c = chunks.peekFirst();
            if (c == null) return;
            int n = Math.min(samples * ch * 2, c.length);
            for (int i = 0; i + 1 < n; i += 2) {
                float g = (float) i / (float) n;
                int s = (short) ((c[i] & 0xff) | (c[i + 1] << 8));
                s = (int) (s * g);
                c[i] = (byte) (s & 0xff);
                c[i + 1] = (byte) ((s >> 8) & 0xff);
            }
        }

        synchronized void clear() { chunks.clear(); bytes = 0; }
    }

    public static boolean isPlaying() { return playing; }

    /** Are the PC's audio packets actually moving? A frozen counter is not «شغال». */
    public static boolean packetsMoving() {
        long now = System.currentTimeMillis();
        if (infoPkts == 0) return false;
        if (infoPkts > 0) return infoPktsAt > 0 && now - infoPktsAt < 6000;
        return lastPacketAt > 0 && now - lastPacketAt < 3000;
    }

    /** Silences the sound on this phone only. The PC is untouched and the stream keeps running. */
    public static void setMuted(boolean m) {
        muted = m;
        AudioTrack t = current;
        if (t != null) {
            try { t.setVolume(m ? 0f : 1f); } catch (Exception ignored) { }
        }
    }

    public static synchronized void start(String base) {
        final String b = MainActivity.baseOf(base);
        if (b.length() == 0) return;
        if (running && b.equals(baseUrl)) return;
        stop();
        baseUrl = b;
        targetMs = START_MS;
        trims = 0;
        starves = 0;
        depthMs = 0;
        state = "بيتصل";
        detail = b;
        infoErr = "";
        infoPktsAt = 0;
        running = true;
        thread = new Thread(new Runnable() {
            public void run() { loop(); }
        }, "audio");
        thread.setDaemon(true);
        thread.start();
    }

    public static synchronized void stop() {
        running = false;
        playing = false;
        depthMs = 0;
        if (thread != null) state = "متوقف";
        Thread t = thread;
        thread = null;
        if (t != null) t.interrupt();
    }

    private static HttpURLConnection open(String path) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(baseUrl + path).openConnection();
        c.setConnectTimeout(4000);
        c.setReadTimeout(8000);
        c.setRequestProperty("Accept", "*/*");
        int code = c.getResponseCode();
        if (code != 200) {
            try { c.disconnect(); } catch (Exception ignored) { }
            throw new IOException("HTTP " + code + " " + path);
        }
        return c;
    }


    /** The stream's own header: audio/L16;rate=48000;channels=2. The bytes are what this says,
     *  so it beats /audio/info whenever it is present: playing 48 kHz stereo as anything else is
     *  a buzz, not music. */
    static int[] rateChFrom(String contentType, int fallbackRate, int fallbackCh) {
        int rate = fallbackRate, ch = fallbackCh;
        if (contentType != null) {
            String low = contentType.toLowerCase(java.util.Locale.US);
            int i = low.indexOf("rate=");
            if (i >= 0) {
                int j = i + 5, k = j;
                while (k < low.length() && Character.isDigit(low.charAt(k))) k++;
                try { rate = Integer.parseInt(low.substring(j, k)); } catch (Exception ignored) { }
            }
            i = low.indexOf("channels=");
            if (i >= 0) {
                int j = i + 9, k = j;
                while (k < low.length() && Character.isDigit(low.charAt(k))) k++;
                try { ch = Integer.parseInt(low.substring(j, k)); } catch (Exception ignored) { }
            }
        }
        if (rate < 8000 || rate > 192000) rate = fallbackRate;
        if (ch < 1 || ch > 2) ch = fallbackCh;
        return new int[]{rate, ch};
    }

    private static String describe(int rate, int ch) {
        StringBuilder sb = new StringBuilder();
        sb.append(rate).append("Hz · ").append(ch).append("ch · هدف ").append(targetMs).append("ms");
        if (trims > 0) sb.append(" · قص ").append(trims);
        if (starves > 0) sb.append(" · نقص ").append(starves);
        return sb.toString();
    }

    private static void loop() {
        while (running) {
            int rate = 48000;
            int ch = 2;
            try {
                JSONObject o = Net.get(baseUrl, "/audio/info");
                rate = o.optInt("rate", 48000);
                ch = o.optInt("ch", 2);
                if (o.has("on")) infoOn = o.optBoolean("on", false) ? "on" : "off";
                else infoOn = "";
                String e = o.optString("err", "");
                if (e.length() == 0) e = o.optString("error", "");
                infoErr = e == null ? "" : e.trim();
                int pk = o.has("pkts") ? o.optInt("pkts", -1) : -1;
                if (pk != infoPkts) infoPktsAt = System.currentTimeMillis();
                infoPkts = pk;
                infoPktAge = o.has("pktAgeMs") ? o.optLong("pktAgeMs", -1) : -1;
            } catch (Exception e) {
                Log.w(TAG, "audio info failed: " + e);
                if (state.equals("بيتصل") || state.equals("شغال")) {
                    state = "فشل /audio/info";
                    detail = shortText(e);
                }
            }
            if (rate < 8000 || rate > 192000) rate = 48000;
            if (ch < 1 || ch > 2) ch = 2;

            // the stream's header decides the format; /audio/info is only the fallback
            InputStream probe = null;
            HttpURLConnection probeConn = null;
            try {
                probeConn = open("/audio.pcm");
                int[] rc = rateChFrom(probeConn.getContentType(), rate, ch);
                rate = rc[0];
                ch = rc[1];
                probe = probeConn.getInputStream();
            } catch (Exception e) {
                String m = shortText(e);
                state = m.startsWith("HTTP ") ? m.split(" ")[1] : "فشل /audio.pcm";
                detail = m;
                if (probeConn != null) probeConn.disconnect();
                sleep(2000);
                continue;
            }

            final int fRate = rate;
            final int fCh = ch;
            final int channelMask = ch == 1 ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO;
            final int frameBytes = 2 * ch;
            final int bytesPerMs = Math.max(1, rate * frameBytes / 1000);
            final int chunkBytes = Math.max(1024, 20 * bytesPerMs);

            AudioTrack track = null;
            InputStream in = null;
            HttpURLConnection conn = null;
            final Buf buf = new Buf();
            try {
                int min = AudioTrack.getMinBufferSize(rate, channelMask, AudioFormat.ENCODING_PCM_16BIT);
                int trackBytes = Math.max(min > 0 ? min : chunkBytes * 3, chunkBytes * 3);
                try {
                    track = new AudioTrack.Builder()
                            .setAudioAttributes(new AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_MEDIA)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                                    .build())
                            .setAudioFormat(new AudioFormat.Builder()
                                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                    .setSampleRate(rate)
                                    .setChannelMask(channelMask)
                                    .build())
                            .setBufferSizeInBytes(trackBytes)
                            .setTransferMode(AudioTrack.MODE_STREAM)
                            .build();
                } catch (Exception e) {
                    state = "فشل إنشاء الصوت";
                    detail = shortText(e);
                    Log.e(TAG, "AudioTrack failed", e);
                    sleep(3000);
                    continue;
                }

                conn = probeConn;
                in = probe;

                current = track;
                try { track.setVolume(muted ? 0f : 1f); } catch (Exception ignored) { }
                track.play();
                playing = true;
                state = "شغال";
                final InputStream stream = in;
                final AudioTrack tr = track;

                Thread reader = new Thread(new Runnable() {
                    public void run() {
                        byte[] tmp = new byte[chunkBytes];
                        try {
                            while (running) {
                                int n = stream.read(tmp);
                                if (n <= 0) break;
                                byte[] c = new byte[n];
                                System.arraycopy(tmp, 0, c, 0, n);
                                buf.add(c);
                                lastPacketAt = System.currentTimeMillis();
                                lastPacketBytes = n;
                                int high = (targetMs + HEADROOM_MS) * bytesPerMs;
                                if (buf.size() > high) {
                                    int dropped = buf.trimTo(targetMs * bytesPerMs);
                                    if (dropped > 0) {
                                        trims++;
                                        buf.fadeInHead(FADE_MS * fRate / 1000, fCh);
                                    }
                                }
                                depthMs = buf.size() / bytesPerMs;
                                detail = describe(fRate, fCh);
                            }
                        } catch (Exception e) {
                            Log.w(TAG, "audio read ended: " + e);
                        }
                    }
                }, "audio-read");
                reader.setDaemon(true);
                reader.start();

                boolean first = true;
                long lastStarve = System.currentTimeMillis();
                long lastShrink = lastStarve;
                while (running) {
                    int want = targetMs * bytesPerMs;
                    // only the first fill waits properly; after that a short check, because a
                    // long wait here is itself a silence the user hears as a stutter
                    buf.waitFor(want, first ? 500 : 60);
                    int depth = buf.size();
                    long now = System.currentTimeMillis();
                    if (depth == 0) {
                        // a real underrun: the network is slower than the target assumes
                        if (targetMs < MAX_MS) {
                            targetMs = Math.min(MAX_MS, targetMs + STEP_UP_MS);
                            starves++;
                        }
                        lastStarve = now;
                    } else if (now - lastStarve > HEALTH_MS && now - lastShrink > SHRINK_EVERY_MS
                            && targetMs > FLOOR_MS) {
                        // healthy for a while: walk the target back down, a little at a time
                        targetMs = Math.max(FLOOR_MS, targetMs - STEP_DOWN_MS);
                        lastShrink = now;
                    }
                    if (first && depth > 0) {
                        buf.fadeInHead(FADE_MS * fRate / 1000, fCh);
                        first = false;
                    }
                    if (depth == 0) {
                        sleep(5);
                        continue;
                    }
                    byte[] c = buf.take();
                    if (c == null) break;
                    int off = 0;
                    while (off < c.length && running) {
                        int wrote = tr.write(c, off, c.length - off);
                        if (wrote <= 0) break;
                        off += wrote;
                    }
                    depthMs = buf.size() / bytesPerMs;
                }
                reader.interrupt();
                if (running) {
                    state = "بيتصل";
                    detail = "الستريم وقف، بيعيد";
                }
            } catch (Exception e) {
                state = "فشل الصوت";
                detail = shortText(e);
                Log.w(TAG, "audio stream failed: " + e);
            } finally {
                playing = false;
                current = null;
                depthMs = 0;
                buf.clear();
                if (in != null) { try { in.close(); } catch (Exception ignored) { } }
                if (conn != null) conn.disconnect();
                if (track != null) {
                    try { track.pause(); } catch (Exception ignored) { }
                    try { track.flush(); } catch (Exception ignored) { }
                    try { track.release(); } catch (Exception ignored) { }
                }
            }
            if (running) sleep(600);
        }
    }

    /** Short, readable on a phone: the message if there is one, trimmed. */
    private static String shortText(Exception e) {
        String s = e.getClass().getSimpleName();
        String m = e.getMessage();
        if (m != null && m.length() > 0) s = m;
        if (s.length() > 48) s = s.substring(0, 48);
        return s;
    }

    private static void sleep(int ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }
}
