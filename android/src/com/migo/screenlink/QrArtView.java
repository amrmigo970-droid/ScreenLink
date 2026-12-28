package com.migo.screenlink;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/** Decorative QR artwork for the start screen: white modules, gradient corner brackets, a gradient scan line. */
public class QrArtView extends View {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grad = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int[][] modules = new int[21][21];

    public QrArtView(Context c) {
        super(c);
        long seed = 20261225L;
        for (int y = 0; y < 21; y++) {
            for (int x = 0; x < 21; x++) {
                seed = seed * 6364136223846793005L + 1442695040888963407L;
                modules[y][x] = ((seed >>> 33) & 1) == 0 ? 0 : 1;
            }
        }
        // clear the three finder squares
        clearBox(0, 0);
        clearBox(14, 0);
        clearBox(0, 14);
    }

    private void clearBox(int cx, int cy) {
        for (int y = cy; y < cy + 7 && y < 21; y++) {
            for (int x = cx; x < cx + 7 && x < 21; x++) modules[y][x] = 0;
        }
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth();
        int h = getHeight();
        int pad = (int) (Math.min(w, h) * 0.10f);
        int side = Math.min(w, h) - pad * 2;
        float cell = side / 21f;
        int left = (w - side) / 2;
        int top = (h - side) / 2;

        p.setShader(null);
        p.setColor(0xFFFFFFFF);
        p.setStyle(Paint.Style.FILL);
        for (int y = 0; y < 21; y++) {
            for (int x = 0; x < 21; x++) {
                if (modules[y][x] == 1) {
                    float cx = left + x * cell;
                    float cy = top + y * cell;
                    float r = cell * 0.34f;
                    c.drawRoundRect(new RectF(cx + cell * 0.08f, cy + cell * 0.08f,
                            cx + cell * 0.92f, cy + cell * 0.92f), r, r, p);
                }
            }
        }
        // finder squares
        float fs = cell * 7f;
        int[][] corners = new int[][]{{0, 0}, {14, 0}, {0, 14}};
        for (int[] cr : corners) {
            float x0 = left + cr[0] * cell;
            float y0 = top + cr[1] * cell;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(cell * 1.15f);
            p.setStrokeCap(Paint.Cap.ROUND);
            c.drawRoundRect(new RectF(x0 + cell * 0.6f, y0 + cell * 0.6f, x0 + fs - cell * 0.6f, y0 + fs - cell * 0.6f), cell, cell, p);
            p.setStyle(Paint.Style.FILL);
            c.drawRoundRect(new RectF(x0 + cell * 2.4f, y0 + cell * 2.4f, x0 + fs - cell * 2.4f, y0 + fs - cell * 2.4f), cell * 0.6f, cell * 0.6f, p);
        }

        // gradient brackets around the artwork
        int a = Ui.ACC_A, b = Ui.ACC_B;
        grad.setShader(new LinearGradient(left, top, left + side, top + side, new int[]{a, b}, null, Shader.TileMode.CLAMP));
        grad.setStyle(Paint.Style.STROKE);
        grad.setStrokeWidth(Math.max(4f, cell * 0.9f));
        grad.setStrokeCap(Paint.Cap.ROUND);
        float m = pad * 0.35f;
        float len = side * 0.22f;
        float x0 = left - m, y0 = top - m, x1 = left + side + m, y1 = top + side + m;
        Path path = new Path();
        path.moveTo(x0, y0 + len); path.lineTo(x0, y0 + len * 0.25f);
        path.quadTo(x0, y0, x0 + len * 0.25f, y0); path.lineTo(x0 + len, y0);
        path.moveTo(x1 - len, y0); path.lineTo(x1 - len * 0.25f, y0);
        path.quadTo(x1, y0, x1, y0 + len * 0.25f); path.lineTo(x1, y0 + len);
        path.moveTo(x0, y1 - len); path.lineTo(x0, y1 - len * 0.25f);
        path.quadTo(x0, y1, x0 + len * 0.25f, y1); path.lineTo(x0 + len, y1);
        path.moveTo(x1 - len, y1); path.lineTo(x1 - len * 0.25f, y1);
        path.quadTo(x1, y1, x1, y1 - len * 0.25f); path.lineTo(x1, y1 - len);
        c.drawPath(path, grad);

        // scan line
        grad.setShader(new LinearGradient(left, 0, left + side, 0,
                new int[]{0x00FFFFFF, a, b, 0x00FFFFFF}, new float[]{0f, 0.25f, 0.75f, 1f}, Shader.TileMode.CLAMP));
        grad.setStyle(Paint.Style.FILL);
        float ly = top + side * 0.52f;
        c.drawRoundRect(new RectF(left - m, ly - cell * 0.35f, left + side + m, ly + cell * 0.35f), cell * 0.35f, cell * 0.35f, grad);
    }
}
