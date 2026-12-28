package com.migo.screenlink;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.media.Image;
import android.media.ImageReader;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Size;
import android.view.Surface;
import android.view.TextureView;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.LuminanceSource;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

public class ScanActivity extends Activity {
    private TextureView preview;
    private TextView hint;
    private CameraDevice camera;
    private CameraCaptureSession session;
    private ImageReader reader;
    private HandlerThread bg;
    private Handler bgHandler;
    private volatile boolean busy;
    private volatile boolean done;
    private volatile long lastTry;
    /** The turn that read the code last time: tried first, so a steady phone needs one decode. */
    private volatile int lastGoodTurn = 0;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        FrameLayout root = new FrameLayout(this);
        preview = new TextureView(this);
        hint = new TextView(this);
        hint.setText("Point the camera at the QR code on the PC page");
        hint.setTextColor(0xFFFFFFFF);
        hint.setBackgroundColor(0x99000000);
        hint.setPadding(24, 24, 24, 24);
        root.addView(preview, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(hint, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(root);

        bg = new HandlerThread("scan");
        bg.start();
        bgHandler = new Handler(bg.getLooper());

        preview.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) { ensurePermission(); }
            public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {}
            public boolean onSurfaceTextureDestroyed(SurfaceTexture st) { return true; }
            public void onSurfaceTextureUpdated(SurfaceTexture st) {}
        });
    }

    private void ensurePermission() {
        if (checkSelfPermission("android.permission.CAMERA") == PackageManager.PERMISSION_GRANTED) {
            openCamera();
        } else {
            requestPermissions(new String[]{"android.permission.CAMERA"}, 1);
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        if (res != null && res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) {
            openCamera();
        } else {
            Toast.makeText(this, "Camera permission is needed to scan the QR", Toast.LENGTH_LONG).show();
            finish();
        }
    }

    private void openCamera() {
        try {
            CameraManager cm = (CameraManager) getSystemService(CAMERA_SERVICE);
            String id = null;
            for (String c : cm.getCameraIdList()) {
                CameraCharacteristics ch = cm.getCameraCharacteristics(c);
                Integer facing = ch.get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) { id = c; break; }
            }
            if (id == null && cm.getCameraIdList().length > 0) id = cm.getCameraIdList()[0];
            if (id == null) { Toast.makeText(this, "No camera", Toast.LENGTH_LONG).show(); finish(); return; }

            CameraCharacteristics ch = cm.getCameraCharacteristics(id);
            Size pick = analysisSize(ch);

            reader = ImageReader.newInstance(pick.getWidth(), pick.getHeight(),
                    android.graphics.ImageFormat.YUV_420_888, 2);
            reader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
                public void onImageAvailable(ImageReader r) { onFrame(r); }
            }, bgHandler);

            cm.openCamera(id, new CameraDevice.StateCallback() {
                public void onOpened(CameraDevice c) { camera = c; startPreview(); }
                public void onDisconnected(CameraDevice c) { c.close(); camera = null; }
                public void onError(CameraDevice c, int err) { c.close(); camera = null; }
            }, bgHandler);
        } catch (Exception e) {
            Toast.makeText(this, "Camera failed: " + e, Toast.LENGTH_LONG).show();
            finish();
        }
    }

    private void startPreview() {
        try {
            SurfaceTexture st = preview.getSurfaceTexture();
            if (st == null) return;
            st.setDefaultBufferSize(1280, 720);   // a small preview opens faster than the panel size
            Surface previewSurface = new Surface(st);
            List<Surface> targets = new ArrayList<Surface>();
            targets.add(previewSurface);
            targets.add(reader.getSurface());
            camera.createCaptureSession(targets, new CameraCaptureSession.StateCallback() {
                public void onConfigured(CameraCaptureSession s) {
                    session = s;
                    try {
                        CaptureRequest.Builder b = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                        b.addTarget(previewSurface);
                        b.addTarget(reader.getSurface());
                        b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
                        // ask for a focus sweep straight away instead of waiting for the lens to drift
                        b.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START);
                        s.setRepeatingRequest(b.build(), null, bgHandler);
                    } catch (Exception e) {
                        Toast.makeText(ScanActivity.this, "Preview failed: " + e, Toast.LENGTH_LONG).show();
                    }
                }
                public void onConfigureFailed(CameraCaptureSession s) {
                    Toast.makeText(ScanActivity.this, "Camera config failed", Toast.LENGTH_LONG).show();
                }
            }, bgHandler);
        } catch (Exception e) {
            Toast.makeText(this, "Preview failed: " + e, Toast.LENGTH_LONG).show();
        }
    }

    /** A scanner needs a modest analysis surface: 1280x720 or the nearest thing the camera has,
     *  in YUV so there is no JPEG encode on the way in and no JPEG decode on the way out. */
    private Size analysisSize(CameraCharacteristics ch) {
        try {
            Size[] sizes = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                    .getOutputSizes(android.graphics.ImageFormat.YUV_420_888);
            if (sizes != null && sizes.length > 0) {
                Size best = null;
                for (Size s : sizes) {
                    int longSide = Math.max(s.getWidth(), s.getHeight());
                    int shortSide = Math.min(s.getWidth(), s.getHeight());
                    if (longSide > 1280 || shortSide > 720) continue;
                    if (best == null || longSide > Math.max(best.getWidth(), best.getHeight())) best = s;
                }
                if (best != null) return best;
                Size small = sizes[0];
                for (Size s : sizes) {
                    if (Math.max(s.getWidth(), s.getHeight()) < Math.max(small.getWidth(), small.getHeight())) small = s;
                }
                return small;
            }
        } catch (Exception ignored) { }
        return new Size(640, 480);
    }

    private void onFrame(ImageReader r) {
        Image img = null;
        try {
            img = r.acquireNextImage();
            if (img == null) return;
            if (busy || done) { img.close(); return; }
            lastTry = System.currentTimeMillis();
            busy = true;
            Image.Plane plane = img.getPlanes()[0];
            ByteBuffer buf = plane.getBuffer();
            int w = img.getWidth(), h = img.getHeight();
            int rowStride = plane.getRowStride();
            byte[] data = new byte[w * h];
            if (rowStride == w) {
                buf.get(data);
            } else {
                byte[] row = new byte[rowStride];
                for (int y = 0; y < h; y++) {
                    int left = buf.remaining();
                    if (left < rowStride) break;
                    buf.get(row, 0, rowStride);
                    System.arraycopy(row, 0, data, y * w, w);
                }
            }
            img.close();
            img = null;
            String text = decode(data, w, h);
            if (text != null && text.length() > 0) {
                done = true;
                final String out = text;
                runOnUiThread(new Runnable() {
                    public void run() {
                        Intent i = new Intent();
                        i.putExtra("url", out);
                        setResult(RESULT_OK, i);
                        finish();
                    }
                });
            }
        } catch (Exception ignored) {
        } finally {
            if (img != null) img.close();
            busy = false;
        }
    }

    private String decode(byte[] y, int w, int h) {
        int first = lastGoodTurn;
        String t = first == 0 ? tryDecode(y, w, h) : tryTurned(y, w, h, first);
        if (t != null) return t;
        int[] turns = new int[]{0, 90, 270, 180};
        for (int deg : turns) {
            if (deg == first) continue;
            t = tryTurned(y, w, h, deg);
            if (t != null) { lastGoodTurn = deg; return t; }
        }
        return null;
    }

    private String tryTurned(byte[] y, int w, int h, int deg) {
        byte[] turned = rotate(y, w, h, deg);
        int tw = (deg == 90 || deg == 270) ? h : w;
        int th = (deg == 90 || deg == 270) ? w : h;
        return tryDecode(turned, tw, th);
    }

    private String tryDecode(byte[] y, int w, int h) {
        try {
            LuminanceSource src = new PlanarYUVLuminanceSource(y, w, h, 0, 0, w, h, false);
            BinaryBitmap bb = new BinaryBitmap(new HybridBinarizer(src));
            Result res = new QRCodeReader().decode(bb);
            return res == null ? null : res.getText();
        } catch (Exception e) {
            return null;
        }
    }

    /** Quarter turns of the luminance plane: a copy of a small buffer, no Bitmap in sight. */
    private byte[] rotate(byte[] src, int w, int h, int deg) {
        byte[] out = new byte[w * h];
        if (deg == 90) {
            for (int y = 0; y < h; y++) {
                int row = y * w;
                for (int x = 0; x < w; x++) out[(x * h) + (h - 1 - y)] = src[row + x];
            }
        } else if (deg == 270) {
            for (int y = 0; y < h; y++) {
                int row = y * w;
                for (int x = 0; x < w; x++) out[((w - 1 - x) * h) + y] = src[row + x];
            }
        } else {
            for (int y = 0; y < h; y++) {
                int row = y * w;
                int orow = (h - 1 - y) * w;
                for (int x = 0; x < w; x++) out[orow + (w - 1 - x)] = src[row + x];
            }
        }
        return out;
    }

    @Override
    protected void onPause() {
        closeAll();
        super.onPause();
    }

    private void closeAll() {
        try { if (session != null) session.close(); } catch (Exception ignored) {}
        session = null;
        try { if (camera != null) camera.close(); } catch (Exception ignored) {}
        camera = null;
        try { if (reader != null) reader.close(); } catch (Exception ignored) {}
        reader = null;
    }

    @Override
    protected void onDestroy() {
        closeAll();
        try { if (bg != null) bg.quitSafely(); } catch (Exception ignored) {}
        super.onDestroy();
    }
}
