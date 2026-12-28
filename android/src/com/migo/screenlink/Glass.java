package com.migo.screenlink;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * Liquid-glass surface drawn natively: multi-stop gradient fill, diagonal sheen,
 * bottom inner shadow, bright specular top edge, 1dp light border and a soft
 * outer glow. All stops are explicit, so the result matches the design renders.
 */
public class Glass extends Drawable {


    public static int[] fillColors() {
        return new int[]{
                argb(0.32f, 255, 255, 255),
                tint(0.24f, 184, 146, 255, 178, 178, 188),
                argb(0.13f, 255, 255, 255),
                argb(0.075f, 255, 255, 255)};
    }
    public static final float[] FILL_STOPS = {0f, 0.30f, 0.62f, 1f};

    public static int[] dockColors() {
        return new int[]{
                argb(0.30f, 255, 255, 255),
                tint(0.20f, 196, 164, 255, 202, 202, 210),
                argb(0.12f, 255, 255, 255),
                argb(0.10f, 255, 255, 255)};
    }
    public static final float[] DOCK_STOPS = {0f, 0.30f, 0.72f, 1f};

    private static final int[] SHEEN_COLORS = {
            0x00FFFFFF, argb(0.26f, 255, 255, 255), argb(0.05f, 255, 255, 255),
            0x00FFFFFF, 0x00FFFFFF, argb(0.14f, 255, 255, 255), 0x00FFFFFF};
    private static final float[] SHEEN_STOPS = {0.06f, 0.20f, 0.33f, 0.45f, 0.66f, 0.84f, 0.96f};

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF box = new RectF();
    private final RectF inner = new RectF();

    private final float density;
    private final float radiusDp;
    private final int[] colors;
    private final float[] stops;
    private final float borderDp;
    private final float glowDp;
    private final boolean dock;

    private Glass(float density, float radiusDp, int[] colors, float[] stops,
                  float borderDp, float glowDp, boolean dock) {
        this.density = density;
        this.radiusDp = radiusDp;
        this.colors = colors;
        this.stops = stops;
        this.borderDp = borderDp;
        this.glowDp = glowDp;
        this.dock = dock;
        stroke.setStyle(Paint.Style.STROKE);
        edge.setStyle(Paint.Style.STROKE);
    }

    /** The redesign has no glass: every factory now returns a flat surface. */
    public static android.graphics.drawable.Drawable card(android.content.Context c, float radiusDp) {
        return Ui.round(c, Ui.CARD, 0, radiusDp);
    }

    public static android.graphics.drawable.Drawable dock(android.content.Context c, float radiusDp) {
        return Ui.round(c, Ui.SHEET, 0, radiusDp);
    }

    public static android.graphics.drawable.Drawable disc(android.content.Context c) {
        return Ui.round(c, Ui.CARD, 0, 200f);
    }

    /** Palette-aware tint: the violet stops become neutral greys in the neutral palette. */
    static int tint(float a, int r, int g, int b, int gr, int gg, int gb) {
        return Ui.GREY ? argb(a, gr, gg, gb) : argb(a, r, g, b);
    }

    static int argb(float a, int r, int g, int b) {
        return Color.argb(Math.round(a * 255), r, g, b);
    }

    @Override
    public void draw(Canvas canvas) {
        float g = glowDp * density;
        box.set(getBounds());
        if (box.width() <= 0 || box.height() <= 0) return;
        float rad = Math.min(radiusDp * density, Math.min(box.width(), box.height()) / 2f);

        path.reset();
        path.addRoundRect(box, rad, rad, Path.Direction.CW);

        if (g > 0) {
            canvas.save();
            canvas.clipPath(path);
            shadow.setStyle(Paint.Style.STROKE);
            int rings = 8;
            for (int i = rings; i >= 1; i--) {
                float t = i / (float) rings;
                shadow.setStrokeWidth(t * g * 1.6f);
                int alpha = (int) (255 * 0.16f * (1f - t));
                shadow.setColor(Ui.GREY ? Color.argb(alpha, 196, 196, 206) : Color.argb(alpha, 190, 140, 255));
                canvas.drawPath(path, shadow);
            }
            canvas.restore();
        }

        fill.setShader(new LinearGradient(box.left, box.top, box.right, box.bottom,
                colors, stops, Shader.TileMode.CLAMP));
        canvas.drawPath(path, fill);
        fill.setShader(null);

        canvas.save();
        canvas.clipPath(path);
        sheenPaint.setShader(new LinearGradient(box.left, box.bottom, box.right, box.top,
                SHEEN_COLORS, SHEEN_STOPS, Shader.TileMode.CLAMP));
        canvas.drawRect(box, sheenPaint);
        sheenPaint.setShader(null);

        Paint in = new Paint(Paint.ANTI_ALIAS_FLAG);
        in.setShader(new LinearGradient(0, box.bottom, 0, box.top,
                new int[]{dock ? argb(0.34f, 0, 0, 0) : argb(0.30f, 0, 0, 0),
                        argb(0.08f, 0, 0, 0), 0x00000000},
                new float[]{0f, 0.15f, 0.36f}, Shader.TileMode.CLAMP));
        canvas.drawRect(box, in);
        canvas.restore();

        edge.setStrokeWidth(Math.max(1f, density * (dock ? 1.6f : 1.2f)));
        edge.setColor(Color.argb(dock ? 216 : 180, 255, 255, 255));
        canvas.save();
        canvas.clipRect(box.left, box.top, box.right, box.top + Math.max(2f, density * 2f));
        canvas.drawPath(path, edge);
        canvas.restore();

        stroke.setStrokeWidth(Math.max(1f, borderDp * density));
        stroke.setColor(Color.argb(dock ? 107 : 92, 255, 255, 255));
        canvas.drawPath(path, stroke);
    }

    @Override
    public void setAlpha(int alpha) { fill.setAlpha(alpha); }

    @Override
    public void setColorFilter(android.graphics.ColorFilter cf) { fill.setColorFilter(cf); }

    @Override
    public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
}
