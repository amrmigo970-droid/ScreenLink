package com.migo.screenlink;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * The app backdrop: a dark purple base plus the four soft blooms the design
 * renders show (purple top-right, indigo left, magenta bottom-centre, teal
 * bottom-left). The glass surfaces pick these colours up, which is what makes
 * them read as glass instead of grey.
 */
public class Backdrop extends Drawable {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private LinearGradient base;
    private final RadialGradient[] blooms;
    private final Matrix m = new Matrix();
    private final float[] cx = {0.88f, 0.00f, 0.64f, 0.06f};
    private final float[] cy = {-0.08f, 0.24f, 1.06f, 0.96f};
    private final float[] rx = {0.96f, 0.80f, 0.93f, 0.70f};
    private final float[] ry = {0.31f, 0.27f, 0.33f, 0.27f};

    public Backdrop() {
        base = new LinearGradient(0, 0, 0, 1, baseColors(),
                new float[]{0f, 0.46f, 1f}, Shader.TileMode.CLAMP);
        blooms = new RadialGradient[4];
    }

    private static int[] baseColors() {
        if (Ui.GREY) return new int[]{0xFF1B1B20, 0xFF131317, 0xFF08080A};
        return new int[]{0xFF1D1234, 0xFF150D28, 0xFF0A0614};
    }

    private static int a(float alpha, int rgb) {
        return (Math.round(alpha * 255) << 24) | (rgb & 0xFFFFFF);
    }

    private void build(int w, int h) {
        base = new LinearGradient(0, 0, 0, 1, baseColors(),
                new float[]{0f, 0.46f, 1f}, Shader.TileMode.CLAMP);
        blooms[0] = blob(a(0.46f, Ui.ACC_A), w, h, 0);
        blooms[1] = blob(a(0.34f, Ui.ACC_C), w, h, 1);
        blooms[2] = blob(a(0.26f, Ui.ACC_B), w, h, 2);
        blooms[3] = blob(a(0.20f, Ui.mix(Ui.ACC_C, 0xFFFFFFFF, 0.35f)), w, h, 3);
        m.reset();
        m.setScale(1, h);
        base.setLocalMatrix(m);
    }

    private RadialGradient blob(int color, int w, int h, int i) {
        int clear = color & 0x00FFFFFF;
        RadialGradient g = new RadialGradient(0, 0, 1,
                new int[]{color, clear, clear}, new float[]{0f, 0.6f, 1f}, Shader.TileMode.CLAMP);
        Matrix bm = new Matrix();
        bm.setScale(Math.max(1f, rx[i] * w), Math.max(1f, ry[i] * h));
        bm.postTranslate(cx[i] * w, cy[i] * h);
        g.setLocalMatrix(bm);
        return g;
    }

    @Override
    protected void onBoundsChange(Rect b) {
        build(b.width(), b.height());
    }

    @Override
    public void draw(Canvas c) {
        Rect b = getBounds();
        paint.setShader(null);
        // flat dark: the redesign has no blooms
        paint.setColor(0xFF0A0B0D);
        c.drawRect(b, paint);
        if (true) return;
        c.drawRect(b, paint);
        if (blooms[0] == null) build(b.width(), b.height());
        paint.setShader(base);
        c.drawRect(b, paint);
        for (int i = 0; i < blooms.length; i++) {
            paint.setShader(blooms[i]);
            c.drawRect(b, paint);
        }
        paint.setShader(null);
    }

    @Override
    public void setAlpha(int alpha) { }

    @Override
    public void setColorFilter(ColorFilter cf) { }

    @Override
    public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
