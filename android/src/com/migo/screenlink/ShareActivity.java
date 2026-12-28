package com.migo.screenlink;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

/**
 * Share-sheet target: select text anywhere, Share, ScreenLink - it lands on the PC clipboard.
 * Android blocks reading the clipboard in the background, so this is the reliable way to send.
 */
public class ShareActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Intent in = getIntent();
        String text = null;
        if (in != null && Intent.ACTION_SEND.equals(in.getAction())) {
            CharSequence cs = in.getCharSequenceExtra(Intent.EXTRA_TEXT);
            if (cs != null) text = cs.toString();
        }
        final String body = text == null ? "" : text.trim();
        if (body.length() == 0) {
            finish();
            return;
        }
        String saved = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE).getString("last_url", "");
        final String base = MainActivity.baseOf(saved == null ? "" : saved);
        if (base.length() < 8) {
            Toast.makeText(this, Lang.t("افتح ScreenLink ووصل بالكمبيوتر الأول"), Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        new Thread(new Runnable() {
            public void run() {
                String msg;
                if (body.length() > ControlSocket.CLIP_MAX) {
                    msg = "النص كبير أوي مش هيتبعت";
                } else {
                    if (!ControlSocket.isConnected()) {
                        ControlSocket.start(base, getApplicationContext());
                        for (int i = 0; i < 25 && !ControlSocket.isConnected(); i++) {
                            try { Thread.sleep(100); } catch (InterruptedException ignored) { }
                        }
                    }
                    msg = ControlSocket.sendClipboard(body) ? "اتنسخ على الكمبيوتر" : "مش قادر أبعت للكمبيوتر";
                }
                final String m = msg;
                runOnUiThread(new Runnable() {
                    public void run() {
                        Toast.makeText(ShareActivity.this, m, Toast.LENGTH_SHORT).show();
                        finish();
                    }
                });
            }
        }).start();
    }
}
