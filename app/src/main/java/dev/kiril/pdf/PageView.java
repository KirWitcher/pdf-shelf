package dev.kiril.pdf;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

final class PageView extends View {
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF page = new RectF();
    private final GestureDetector gestures;
    private final ScaleGestureDetector pinch;
    private Bitmap bitmap;
    private float zoom = 1, x, y;
    private boolean pinched;

    PageView(Context context, Runnable previous, Runnable next) {
        super(context);
        setBackgroundColor(0xffdedfd9);
        pinch = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector detector) {
                pinched = true;
                scale(zoom * detector.getScaleFactor(), detector.getFocusX(), detector.getFocusY());
                return true;
            }
        });
        pinch.setQuickScaleEnabled(false);
        gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) { return true; }
            @Override public boolean onDoubleTap(MotionEvent event) {
                scale(zoom > 1 ? 1 : 2.5f, event.getX(), event.getY());
                return true;
            }
            @Override public boolean onScroll(MotionEvent start, MotionEvent end, float dx, float dy) {
                if (!pinched && zoom > 1) {
                    x -= dx;
                    y -= dy;
                    invalidate();
                }
                return true;
            }
            @Override public boolean onFling(MotionEvent start, MotionEvent end, float vx, float vy) {
                if (pinched || zoom > 1 || start == null) return false;
                float dx = end.getX() - start.getX();
                if (Math.abs(dx) < getWidth() * .14f || Math.abs(dx) < Math.abs(end.getY() - start.getY())) {
                    return false;
                }
                (dx < 0 ? next : previous).run();
                return true;
            }
        });
    }

    void show(Bitmap bitmap) {
        this.bitmap = bitmap;
        zoom = 1;
        x = y = 0;
        invalidate();
    }

    private void scale(float desired, float focusX, float focusY) {
        float updated = Math.max(1, Math.min(5, desired));
        float ratio = updated / zoom;
        x = focusX - getWidth() / 2f - (focusX - getWidth() / 2f - x) * ratio;
        y = focusY - getHeight() / 2f - (focusY - getHeight() / 2f - y) * ratio;
        zoom = updated;
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (bitmap == null) return;
        float fit = Math.min((float) getWidth() / bitmap.getWidth(), (float) getHeight() / bitmap.getHeight());
        float width = bitmap.getWidth() * fit * zoom;
        float height = bitmap.getHeight() * fit * zoom;
        x = limit(x, Math.max(0, (width - getWidth()) / 2));
        y = limit(y, Math.max(0, (height - getHeight()) / 2));
        float left = (getWidth() - width) / 2 + x;
        float top = (getHeight() - height) / 2 + y;
        page.set(left, top, left + width, top + height);
        canvas.drawBitmap(bitmap, null, page, paint);
    }

    private float limit(float value, float bound) {
        return Math.max(-bound, Math.min(bound, value));
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) pinched = false;
        pinch.onTouchEvent(event);
        gestures.onTouchEvent(event);
        return true;
    }
}
