package com.simpleplayer.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * Transparent layer on top of the preview that shows the pictures / GIFs of the project exactly where
 * they will be on the exported video. The selected one can be dragged and pinched.
 */
public class StickerLayerView extends View {

    interface Listener {
        void onStickerChanged(StudioClip clip);
    }

    private final ArrayList<StudioClip> stickers = new ArrayList<>();
    private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint selPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final ScaleGestureDetector scaler;
    private final float d;

    private StudioClip selected;
    private long timeMs;
    private Listener listener;
    private float lastX, lastY;

    public StickerLayerView(Context c) {
        this(c, null);
    }

    public StickerLayerView(Context c, AttributeSet a) {
        super(c, a);
        d = c.getResources().getDisplayMetrics().density;
        // android.graphics.Movie (GIF) can only be drawn on a software canvas.
        setLayerType(LAYER_TYPE_SOFTWARE, null);
        selPaint.setColor(0xFFFFFFFF);
        selPaint.setStyle(Paint.Style.STROKE);
        selPaint.setStrokeWidth(1.5f * d);
        selPaint.setPathEffect(new DashPathEffect(new float[]{10 * d, 6 * d}, 0));
        scaler = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector det) {
                if (selected == null) return false;
                selected.size = Math.max(0.05f, Math.min(1f, selected.size * det.getScaleFactor()));
                invalidate();
                if (listener != null) listener.onStickerChanged(selected);
                return true;
            }
        });
    }

    void setListener(Listener l) {
        listener = l;
    }

    void setStickers(List<StudioClip> list) {
        stickers.clear();
        stickers.addAll(list);
        invalidate();
    }

    /** Playhead position: only the pictures visible at this time are drawn. */
    void setTime(long ms) {
        timeMs = ms;
        invalidate();
    }

    /** The picture that can be moved; null makes the layer untouchable (touches go through). */
    void setSelectedClip(StudioClip c) {
        selected = c;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float vw = getWidth(), vh = getHeight();
        if (vw == 0 || vh == 0) return;
        boolean animate = false;
        for (StudioClip c : stickers) {
            if (c.width <= 0 || c.height <= 0) continue;
            boolean visible = c.activeAt(timeMs);
            // the selected picture is always shown (faded outside its time) so it can be positioned
            if (!visible && c != selected) continue;
            float sw = c.size * vw;
            float sh = sw * c.height / c.width;
            float left = c.cx * vw - sw / 2f;
            float top = c.cy * vh - sh / 2f;
            bmpPaint.setAlpha(Math.round(255f * c.alpha * (visible ? 1f : 0.3f)));
            if (c.movie != null && c.movie.duration() > 0 && c.movie.width() > 0) {
                canvas.save();
                canvas.translate(left, top);
                canvas.scale(sw / c.movie.width(), sh / c.movie.height());
                c.movie.setTime((int) (SystemClock.uptimeMillis() % c.movie.duration()));
                c.movie.draw(canvas, 0, 0, bmpPaint);
                canvas.restore();
                animate = true;
            } else if (c.thumb != null) {
                rect.set(left, top, left + sw, top + sh);
                canvas.drawBitmap(c.thumb, null, rect, bmpPaint);
            }
            if (c == selected) {
                rect.set(left, top, left + sw, top + sh);
                canvas.drawRect(rect, selPaint);
            }
        }
        if (animate) postInvalidateOnAnimation();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (selected == null) return false;
        scaler.onTouchEvent(e);
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastX = x;
                lastY = y;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!scaler.isInProgress() && e.getPointerCount() == 1 && getWidth() > 0 && getHeight() > 0) {
                    selected.cx = Math.max(0f, Math.min(1f, selected.cx + (x - lastX) / getWidth()));
                    selected.cy = Math.max(0f, Math.min(1f, selected.cy + (y - lastY) / getHeight()));
                    invalidate();
                    if (listener != null) listener.onStickerChanged(selected);
                }
                lastX = x;
                lastY = y;
                return true;
            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                // after a pinch, continue dragging from the finger that is still down
                int idx = e.getActionIndex() == 0 ? 1 : 0;
                if (e.getActionMasked() == MotionEvent.ACTION_POINTER_UP && idx < e.getPointerCount()) {
                    lastX = e.getX(idx);
                    lastY = e.getY(idx);
                }
                return true;
            default:
                return true;
        }
    }
}
