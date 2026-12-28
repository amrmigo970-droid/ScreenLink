package com.migo.screenlink;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.media.MediaScannerConnection;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

/**
 * A file the PC pushed. The PC saves it on its own disk first and then tells the phone on the
 * control channel; the phone pulls it from the PC's /get?name= and puts it in the phone's
 * Downloads, so a file dropped on the computer is a file in his hand.
 */
public class Incoming {
    public static final String CHANNEL = "incoming";
    private static volatile Context ctx;

    public static void bind(Context c) {
        if (c != null) ctx = c.getApplicationContext();
    }

    /** name and size come from the PC's command; size is only used for the line he reads. */
    public static void start(final String name, final long size) {
        final Context c = ctx;
        if (c == null || name == null || name.trim().length() == 0) return;
        final String clean = safeName(name.trim());
        toast(c, "بيستقبل " + clean);
        Thread t = new Thread(new Runnable() {
            public void run() { pull(c, clean, size); }
        }, "incoming");
        t.setDaemon(true);
        t.start();
    }

    private static void pull(Context c, String name, long size) {
        String base = Pc.base();
        if (base.length() < 8) {
            done(c, "مفيش لينك محفوظ للكمبيوتر", name, 0, null);
            return;
        }
        Uri saved = null;
        long got = 0;
        String err = null;
        HttpURLConnection conn = null;
        try {
            URL url = new URL(base + "/get?name=" + URLEncoder.encode(name, "UTF-8").replace("+", "%20"));
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(60000);
            String code = Pc.code();
            if (code != null && code.length() > 0) conn.setRequestProperty("X-ScreenLink-Code", code);
            int status = conn.getResponseCode();
            if (status != 200) throw new Exception("الكمبيوتر رد " + status + " على الملف");
            long total = conn.getContentLengthLong();
            saved = save(c, name, conn.getInputStream(), total >= 0 ? total : size);
            got = lastBytes;
        } catch (Exception e) {
            err = e == null ? "" : String.valueOf(e.getMessage());
        } finally {
            if (conn != null) { try { conn.disconnect(); } catch (Exception ignored) { } }
        }
        if (saved != null && size > 0 && got != size) {
            // the PC said how many bytes it saved: a short file is not the file
            deleteSaved(c, saved);
            saved = null;
            err = "الملف ناقص: " + got + " من " + size + " بايت";
        }
        if (saved != null) {
            done(c, null, name, got, saved);
            FilesPage.onIncoming(name, got, saved);
        } else {
            done(c, err == null || err.length() == 0 ? "الملف مجاش" : err, name, 0, null);
        }
    }

    private static volatile long lastBytes = 0;

    /** Where a pushed file has to land so the phone's own apps can see it: pictures and video in
     *  the gallery, everything else in Downloads, each in its own ScreenLink folder. */
    static final class Target {
        final Uri collection;
        final String relative;   // Pictures/ScreenLink, Movies/ScreenLink, Downloads/ScreenLink
        final String label;      // the words the notification shows him
        Target(Uri collection, String relative, String label) {
            this.collection = collection;
            this.relative = relative;
            this.label = label;
        }
    }

    static Target targetFor(String name) {
        String mime = mimeOf(name);
        if (mime != null && mime.startsWith("image/")) {
            return new Target(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    Environment.DIRECTORY_PICTURES + "/ScreenLink", "اتحفظ في جاليري الصور");
        }
        if (mime != null && mime.startsWith("video/")) {
            return new Target(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    Environment.DIRECTORY_MOVIES + "/ScreenLink", "اتحفظ في جاليري الفيديو");
        }
        return new Target(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                Environment.DIRECTORY_DOWNLOADS + "/ScreenLink", "اتحفظ في التنزيلات");
    }

    /** The phone's Downloads: the shared one where Android has it, the app's own folder before. */
    private static Uri save(Context c, String name, InputStream in, long size) throws Exception {
        lastBytes = 0;
        Target t = targetFor(name);
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            v.put(MediaStore.MediaColumns.MIME_TYPE, mimeOf(name));
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, t.relative);
            // pending while it is written, then cleared: the gallery only shows a finished file
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri item = c.getContentResolver().insert(t.collection, v);
            if (item == null) throw new Exception("مش قادر أعمل مكان للملف");
            OutputStream os = c.getContentResolver().openOutputStream(item);
            if (os == null) throw new Exception("مش قادر أكتب الملف");
            try { lastBytes = copy(in, os); } finally { try { os.close(); } catch (Exception ignored) { } }
            ContentValues ready = new ContentValues();
            ready.put(MediaStore.MediaColumns.IS_PENDING, 0);
            c.getContentResolver().update(item, ready, null, null);
            return item;
        }
        // Android 8 and 9: the shared folder itself, then a scan so the gallery picks it up now
        File dir = null;
        try {
            File pub = Environment.getExternalStoragePublicDirectory(t.relative.split("/")[0]);
            if (pub != null) dir = new File(pub, "ScreenLink");
            if (dir != null && !dir.exists()) dir.mkdirs();
            if (dir == null || !dir.isDirectory() || !dir.canWrite()) dir = null;
        } catch (Exception ignored) { dir = null; }
        if (dir == null) {
            // no permission to the shared storage: the app's own folder, and the file still opens
            dir = c.getExternalFilesDir(t.relative.split("/")[0]);
            if (dir == null) dir = new File(c.getFilesDir(), t.relative.split("/")[0]);
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        File f = unique(dir, name);
        FileOutputStream fo = new FileOutputStream(f);
        try { lastBytes = copy(in, fo); } finally { try { fo.close(); } catch (Exception ignored) { } }
        try {
            MediaScannerConnection.scanFile(c, new String[]{f.getAbsolutePath()}, new String[]{mimeOf(name)},
                    null);
        } catch (Exception ignored) { }
        return Uri.fromFile(f);
    }

    private static long copy(InputStream in, OutputStream out) throws Exception {
        byte[] buf = new byte[32768];
        long n = 0;
        int r;
        while ((r = in.read(buf)) > 0) {
            out.write(buf, 0, r);
            n += r;
        }
        out.flush();
        return n;
    }

    private static void deleteSaved(Context c, Uri u) {
        try {
            if (Build.VERSION.SDK_INT >= 29) c.getContentResolver().delete(u, null, null);
            else if (u != null && u.getPath() != null) {
                //noinspection ResultOfMethodCallIgnored
                new File(u.getPath()).delete();
            }
        } catch (Exception ignored) { }
    }

    private static File unique(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 2; i < 500; i++) {
            File g = new File(dir, stem + " (" + i + ")" + ext);
            if (!g.exists()) return g;
        }
        return new File(dir, System.currentTimeMillis() + "-" + name);
    }

    /** One notification, and the phone says so out loud too: he will not go looking. */
    private static void done(Context c, String err, String name, long bytes, Uri saved) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(CHANNEL, "ملفات واصلة",
                        NotificationManager.IMPORTANCE_DEFAULT);
                nm.createNotificationChannel(ch);
            }
            String title = err == null ? "وصل ملف من الكمبيوتر" : "الملف مجاش";
            String where = err == null ? targetFor(name).label : null;
            String body = err == null
                    ? name + (bytes > 0 ? " · " + sizeText(bytes) : "") + (where == null ? "" : " · " + where)
                    : name + " · " + err;
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(c, CHANNEL) : new Notification.Builder(c);
            b.setSmallIcon(R.drawable.ic_download).setContentTitle(title).setContentText(body)
                    .setAutoCancel(true);
            if (saved != null) {
                Intent view = new Intent(Intent.ACTION_VIEW);
                view.setDataAndType(saved, mimeOf(name));
                view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                PendingIntent pi = PendingIntent.getActivity(c, 41, view,
                        Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
                b.setContentIntent(pi);
            }
            nm.notify(4200 + (int) (System.currentTimeMillis() % 500), b.build());
        } catch (Exception ignored) { }
        if (err == null) toast(c, "وصل للتليفون: " + name + " · " + targetFor(name).label);
        else toast(c, "الملف مجاش: " + err);
    }

    private static void toast(final Context c, final String msg) {
        android.os.Handler h = new android.os.Handler(c.getMainLooper());
        h.post(new Runnable() {
            public void run() {
                try { android.widget.Toast.makeText(c, msg, android.widget.Toast.LENGTH_SHORT).show(); }
                catch (Exception ignored) { }
            }
        });
    }

    /** A file name from the PC is still a name from outside: keep it to a plain file name. */
    static String safeName(String name) {
        String n = name.replace('\\', '/');
        int slash = n.lastIndexOf('/');
        if (slash >= 0) n = n.substring(slash + 1);
        n = n.replaceAll("[\\p{Cntrl}]", "").trim();
        if (n.length() == 0) n = "file";
        if (n.length() > 120) {
            int dot = n.lastIndexOf('.');
            String ext = dot > 0 && n.length() - dot <= 8 ? n.substring(dot) : "";
            n = n.substring(0, 120 - ext.length()) + ext;
        }
        if (n.equals(".") || n.equals("..")) n = "file";
        return n;
    }

    static String mimeOf(String name) {
        String n = name.toLowerCase(java.util.Locale.US);
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".gif")) return "image/gif";
        if (n.endsWith(".webp")) return "image/webp";
        if (n.endsWith(".heic")) return "image/heic";
        if (n.endsWith(".pdf")) return "application/pdf";
        if (n.endsWith(".mp4")) return "video/mp4";
        if (n.endsWith(".avi")) return "video/x-msvideo";
        if (n.endsWith(".mkv")) return "video/x-matroska";
        if (n.endsWith(".mp3")) return "audio/mpeg";
        if (n.endsWith(".m4a")) return "audio/mp4";
        if (n.endsWith(".wav")) return "audio/wav";
        if (n.endsWith(".zip")) return "application/zip";
        if (n.endsWith(".apk")) return "application/vnd.android.package-archive";
        if (n.endsWith(".txt") || n.endsWith(".md")) return "text/plain";
        if (n.endsWith(".doc")) return "application/msword";
        if (n.endsWith(".docx")) return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
        if (n.endsWith(".xls")) return "application/vnd.ms-excel";
        if (n.endsWith(".xlsx")) return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        return "application/octet-stream";
    }

    static String sizeText(long b) {
        if (b <= 0) return "0";
        if (b < 1024) return b + " بايت";
        if (b < 1024L * 1024L) return String.format(java.util.Locale.US, "%.1f ك.ب", b / 1024.0);
        if (b < 1024L * 1024L * 1024L) return String.format(java.util.Locale.US, "%.1f م.ب", b / (1024.0 * 1024.0));
        return String.format(java.util.Locale.US, "%.2f ج.ب", b / (1024.0 * 1024.0 * 1024.0));
    }
}
