package com.migo.screenlink;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.MotionEvent;
import android.view.View;

public class MousePad extends View {
    public interface Listener {
        void onMove(float x, float y);
        void onClick();
        void onWheel(int delta);
    }

    private final Listener listener;
    private float lastX = -1, lastY = -1;
    private long lastSend;
    private float downX, downY;
    // relative pointer: the pad reports a movement, not a place, so «حساسية الماوس» can mean
    // something. The pointer starts in the middle of the PC screen and every drag moves it.
    private float accX = 0.5f, accY = 0.5f;
    private float lastRawX = -1, lastRawY = -1;
    private float gain = 1f;
    private float scrollStartY;
    private int scrollAcc;
    private boolean scrolling;
    private boolean moved;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path arrow = new Path();

    public MousePad(Context c, Listener l) {
        super(c);
        listener = l;
        setBackground(Ui.round(c, Ui.CARD2, Ui.STROKE, 18));
    }

    /** Overlay mode: sits invisibly on top of the mirror and only takes touches. */
    private boolean overlay;
    private boolean grid;

    /** The dot floor: shown while there is no picture under the pad, so the area reads as a
     *  trackpad instead of a black hole. It goes away the moment a real frame is behind it. */
    /** «حساسية الماوس»: how far the pointer travels for the same finger movement. */
    public void setGain(float g) {
        gain = g < 0.2f ? 0.2f : (g > 3f ? 3f : g);
    }

    public void setGrid(boolean on) {
        if (grid == on) return;
        grid = on;
        invalidate();
    }

    public void setOverlay(boolean on) {
        overlay = on;
        setBackground(null);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float den = getResources().getDisplayMetrics().density;
        if (grid) {
            paint.setColor(0x24FFFFFF);
            float step = 24 * den;
            for (float gx = step * 0.7f; gx < w; gx += step) {
                for (float gy = step * 0.7f; gy < h; gy += step) {
                    c.drawCircle(gx, gy, 1.3f * den, paint);
                }
            }
        }
        if (overlay) return;
        float x = lastX < 0 ? w * 0.5f : lastX;
        float y = lastY < 0 ? h * 0.5f : lastY;
        float s = getResources().getDisplayMetrics().density;
        arrow.reset();
        arrow.moveTo(0, 0);
        arrow.lineTo(0, 18 * s);
        arrow.lineTo(4.6f * s, 14f * s);
        arrow.lineTo(7.4f * s, 20.4f * s);
        arrow.lineTo(10.6f * s, 19f * s);
        arrow.lineTo(7.8f * s, 12.6f * s);
        arrow.lineTo(13f * s, 12.2f * s);
        arrow.close();
        c.save();
        c.translate(x, y);
        paint.setColor(0x33000000);
        c.save();
        c.translate(1.2f * s, 1.6f * s);
        c.drawPath(arrow, paint);
        c.restore();
        paint.setColor(0xE6FFFFFF);
        c.drawPath(arrow, paint);
        c.restore();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        float w = Math.max(1, getWidth());
        float h = Math.max(1, getHeight());
        if (action == MotionEvent.ACTION_DOWN) {
            downX = e.getX();
            downY = e.getY();
            lastX = downX;
            lastY = downY;
            lastRawX = downX;
            lastRawY = downY;
            invalidate();
            moved = false;
            scrolling = false;
            scrollStartY = downY;
            scrollAcc = 0;
            return true;
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            scrolling = true;
            scrollStartY = e.getY();
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            if (scrolling || e.getPointerCount() >= 2) {
                int dy = (int) (scrollStartY - e.getY());
                if (Math.abs(dy) >= 40) {
                    int ticks = dy / 40;
                    scrollAcc += ticks;
                    scrollStartY = e.getY();
                    if (scrollAcc != 0) {
                        listener.onWheel(scrollAcc * 120);
                        scrollAcc = 0;
                    }
                }
                return true;
            }
            float x = e.getX();
            float y = e.getY();
            if (Math.abs(x - downX) > 12 || Math.abs(y - downY) > 12) moved = true;
            lastX = x;
            lastY = y;
            invalidate();
            // no throttle here: the page keeps only the newest position and sends it at its own
            // rate, so gating twice only threw samples away
            lastSend = System.currentTimeMillis();
            if (lastRawX >= 0) {
                accX = clamp(accX + (x - lastRawX) / w * gain);
                accY = clamp(accY + (y - lastRawY) / h * gain);
            }
            lastRawX = x;
            lastRawY = y;
            listener.onMove(accX, accY);
            return true;
        }
        if (action == MotionEvent.ACTION_UP) {
            if (!moved && !scrolling) listener.onClick();
            // relative mode: the pointer is already where the last MOVE put it, so lifting the
            // finger must not jump it anywhere
            return true;
        }
        if (action == MotionEvent.ACTION_CANCEL) return true;
        return super.onTouchEvent(e);
    }

    private float clamp(float v) {
        if (v < 0) return 0;
        if (v > 1) return 1;
        return v;
    }
}
