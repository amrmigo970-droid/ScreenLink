package com.migo.screenlink;

import android.app.Activity;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.BatteryManager;

import org.json.JSONObject;

/**
 * What the phone tells the PC about itself: battery and network.
 *
 * The PC never asks. The phone pushes once when the link comes up, then every 25 seconds, and the
 * moment a value changes (charging started, the Wi-Fi dropped), which is the only way the PC's
 * status card can be right instead of a guess.
 */
public class PhoneInfo {
    private static Thread loop;
    private static volatile boolean running;
    private static String lastLine = "";

    public static synchronized void start(final Activity act) {
        if (running) return;
        running = true;
        loop = new Thread(new Runnable() {
            public void run() {
                long lastSent = 0;
                String lastSentLine = "";
                while (running) {
                    try {
                        Thread.sleep(5000);
                    } catch (InterruptedException e) {
                        return;
                    }
                    MainActivity a = act instanceof MainActivity ? (MainActivity) act : null;
                    if (a == null) continue;
                    String base = a.pcBase();
                    if (base == null || base.length() < 8) continue;
                    JSONObject o = snapshot(act);
                    String line = o.toString();
                    long now = System.currentTimeMillis();
                    boolean changed = !line.equals(lastSentLine);
                    boolean due = now - lastSent >= 25000;
                    if (!changed && !due) continue;
                    try {
                        Net.post(base, "/phone/info", o);
                        lastSent = now;
                        lastSentLine = line;
                        lastLine = line;
                    } catch (Exception e) {
                        // the PC is not there right now: the next round tries again, and the line
                        // stays unsent so a change is not lost
                    }
                }
            }
        }, "phoneinfo");
        loop.setDaemon(true);
        loop.start();
    }

    public static synchronized void stop() {
        running = false;
        if (loop != null) loop.interrupt();
        loop = null;
    }

    /** battery 0-100 (or -1 when the phone will not say), charging, network, rssi when known. */
    public static JSONObject snapshot(Activity act) {
        JSONObject o = new JSONObject();
        int level = -1;
        boolean charging = false;
        try {
            Intent b = act.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (b != null) {
                int l = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                if (l >= 0 && scale > 0) level = Math.round(l * 100f / scale);
                int st = b.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                charging = st == BatteryManager.BATTERY_STATUS_CHARGING
                        || st == BatteryManager.BATTERY_STATUS_FULL;
            }
        } catch (Exception ignored) { }
        String net = "none";
        try {
            ConnectivityManager cm = (ConnectivityManager) act.getSystemService(Activity.CONNECTIVITY_SERVICE);
            if (cm != null) {
                Network n = cm.getActiveNetwork();
                NetworkCapabilities caps = n == null ? null : cm.getNetworkCapabilities(n);
                if (caps != null) {
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) net = "wifi";
                    else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) net = "mobile";
                    else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) net = "ethernet";
                }
            }
        } catch (Exception ignored) { }
        try {
            o.put("battery", level);
            o.put("charging", charging);
            o.put("network", net);
            // which Android this phone runs: the PC card shows it, and a feature like phone audio
            // to the PC depends on it (AudioPlaybackCapture needs 10)
            try {
                o.put("android", android.os.Build.VERSION.RELEASE);
                o.put("sdk", android.os.Build.VERSION.SDK_INT);
            } catch (Exception ignored) { }
        } catch (Exception ignored) { }
        return o;
    }

    /** Test hook: the last line the phone actually sent. */
    public static String lastLineForTest() { return lastLine; }
}
