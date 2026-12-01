package com.simpleplayer.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;

/**
 * Multi-track timeline: one row for video clips, one for audio clips, one for pictures / GIFs.
 *
 * Clips are placed by time, so the empty time between two of them is a gap. Touch:
 * ruler = move the playhead; empty area = scroll; tap a clip = select it; drag the selected clip = move it;
 * drag the white edges of the selected clip = trim it; two fingers = zoom.
 */
public class TimelineView extends View {

    interface Listener {
        void onSeek(long ms);

        void onSelect(StudioClip clip);

        /** A clip was moved or trimmed; {@code done} is true when the finger is lifted. */
        void onClipChanged(StudioClip clip, boolean done);
    }

    private static final long MIN_CLIP_MS = 200;
    private static final int LANES = 3;
    private static final int NONE = 0, SEEK = 1, PAN = 2, DRAG = 3, TRIM_L = 4, TRIM_R = 5, PINCH = 6;

    private List<StudioClip> videos = new ArrayList<>();
    private List<StudioClip> audios = new ArrayList<>();
    private List<StudioClip> stickers = new ArrayList<>();
    private final IdentityHashMap<StudioClip, Integer> lane = new IdentityHashMap<>();

    private final float d;
    private final float rulerH, videoH, audioH, laneH, gap, padL, handleW, handleHit;
    private final float slop;
    private float pxPerMs;
    private float scrollX;
    private long playheadMs;
    private StudioClip selected;
    private Listener listener;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bmp = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final Path clipPath = new Path();
    private final Path tri = new Path();
    private final ScaleGestureDetector scaler;

    private int mode = NONE;
    private StudioClip active;
    private float downX, downY, lastX;
    private boolean moved;
    private long dragOffsetMs;

    public TimelineView(Context c) {
        this(c, null);
    }

    public TimelineView(Context c, AttributeSet a) {
        super(c, a);
        d = c.getResources().getDisplayMetrics().density;
        rulerH = 24 * d;
        videoH = 54 * d;
        audioH = 40 * d;
        laneH = 26 * d;
        gap = 4 * d;
        padL = 12 * d;
        handleW = 9 * d;
        handleHit = 18 * d;
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        pxPerMs = 0.08f * d;
        stroke.setStyle(Paint.Style.STROKE);
        text.setTextSize(10 * d);
        scaler = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScaleBegin(ScaleGestureDetector det) {
                mode = PINCH;
                return true;
            }

            @Override
            public boolean onScale(ScaleGestureDetector det) {
                zoomAround(det.getScaleFactor(), det.getFocusX());
                return true;
            }
        });
    }

    // ================================================================== data

    void setTracks(List<StudioClip> v, List<StudioClip> a, List<StudioClip> s) {
        videos = v;
        audios = a;
        stickers = s;
        changed();
    }

    void setListener(Listener l) {
        listener = l;
    }

    void setSelected(StudioClip c) {
        selected = c;
        invalidate();
    }

    void setPlayhead(long ms) {
        playheadMs = ms;
        invalidate();
    }

    /** Called after the lists were changed from outside. */
    void changed() {
        clampScroll();
        invalidate();
    }

    /** Keeps the playhead visible while playing. */
    void followPlayhead() {
        float x = xOf(playheadMs);
        if (x > getWidth() - 36 * d || x < padL) {
            scrollX = playheadMs * pxPerMs - getWidth() * 0.3f;
            clampScroll();
        }
    }

    void zoomBy(float factor) {
        zoomAround(factor, xOf(playheadMs));
    }

    private void zoomAround(float factor, float focusX) {
        float old = pxPerMs;
        pxPerMs = Math.max(0.01f * d, Math.min(0.7f * d, pxPerMs * factor));
        if (old == pxPerMs) return;
        long focusMs = msAt(focusX, old, scrollX);
        scrollX = focusMs * pxPerMs + padL - focusX;
        clampScroll();
        invalidate();
    }

    private long contentEndMs() {
        long end = 0;
        for (StudioClip c : videos) end = Math.max(end, c.tlEndMs());
        for (StudioClip c : audios) end = Math.max(end, c.tlEndMs());
        for (StudioClip c : stickers) end = Math.max(end, c.tlEndMs());
        return end;
    }

    private void clampScroll() {
        float contentW = (contentEndMs() + 4000) * pxPerMs + padL * 2;
        float max = Math.max(0, contentW - getWidth());
        scrollX = Math.max(0, Math.min(scrollX, max));
    }

    private float xOf(long ms) {
        return padL + ms * pxPerMs - scrollX;
    }

    private long msAt(float x, float ppm, float scroll) {
        return Math.max(0, Math.round((x - padL + scroll) / ppm));
    }

    private long msAt(float x) {
        return msAt(x, pxPerMs, scrollX);
    }

    // ================================================================== layout

    private float videoTop() {
        return rulerH + gap;
    }

    private float audioTop() {
        return videoTop() + videoH + gap;
    }

    private float stickerTop() {
        return audioTop() + audioH + gap;
    }

    private float laneTop(int i) {
        return stickerTop() + i * (laneH + 2 * d);
    }

    @Override
    protected void onMeasure(int w, int h) {
        float want = laneTop(LANES - 1) + laneH + gap;
        setMeasuredDimension(resolveSize(0, w), resolveSize(Math.round(want), h));
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        clampScroll();
    }

    /** Pictures that overlap in time go on separate lines. */
    private void computeLanes() {
        lane.clear();
        ArrayList<StudioClip> sorted = new ArrayList<>(stickers);
        Collections.sort(sorted, new Comparator<StudioClip>() {
            @Override
            public int compare(StudioClip a, StudioClip b) {
                return Long.compare(a.tlStartMs, b.tlStartMs);
            }
        });
        long[] laneEnd = new long[LANES];
        for (StudioClip c : sorted) {
            int use = LANES - 1;
            for (int i = 0; i < LANES; i++) {
                if (laneEnd[i] <= c.tlStartMs) {
                    use = i;
                    break;
                }
            }
            laneEnd[use] = Math.max(laneEnd[use], c.tlEndMs());
            lane.put(c, use);
        }
    }

    private float topOf(StudioClip c) {
        if (c.kind == StudioClip.VIDEO) return videoTop();
        if (c.kind == StudioClip.AUDIO) return audioTop();
        Integer l = lane.get(c);
        return laneTop(l == null ? 0 : l);
    }

    private float heightOf(StudioClip c) {
        return c.kind == StudioClip.VIDEO ? videoH : c.kind == StudioClip.AUDIO ? audioH : laneH;
    }

    private List<StudioClip> trackOf(StudioClip c) {
        return c.kind == StudioClip.VIDEO ? videos : c.kind == StudioClip.AUDIO ? audios : stickers;
    }

    // ================================================================== drawing

    @Override
    protected void onDraw(Canvas cv) {
        int w = getWidth(), h = getHeight();
        computeLanes();
        cv.drawColor(0xFF101010);

        fill.setColor(0xFF1B1B1B);
        cv.drawRect(0, videoTop() - 1, w, videoTop() + videoH + 1, fill);
        cv.drawRect(0, audioTop() - 1, w, audioTop() + audioH + 1, fill);
        cv.drawRect(0, stickerTop() - 1, w, laneTop(LANES - 1) + laneH + 1, fill);
        text.setColor(0x55FFFFFF);
        text.setTextSize(9 * d);
        cv.drawText("VIDEO", 4 * d, videoTop() + 11 * d, text);
        cv.drawText("AUDIO", 4 * d, audioTop() + 11 * d, text);
        cv.drawText("GIF / IMG", 4 * d, stickerTop() + 11 * d, text);

        drawRuler(cv, w);
        for (StudioClip c : videos) drawClip(cv, c, w);
        for (StudioClip c : audios) drawClip(cv, c, w);
        for (StudioClip c : stickers) drawClip(cv, c, w);
        if (selected != null) drawClip(cv, selected, w); // on top of the others

        // playhead
        float px = xOf(playheadMs);
        if (px >= -4 * d && px <= w + 4 * d) {
            fill.setColor(0xFFFFFFFF);
            cv.drawRect(px - 1 * d, 0, px + 1 * d, h, fill);
            tri.reset();
            tri.moveTo(px - 6 * d, 0);
            tri.lineTo(px + 6 * d, 0);
            tri.lineTo(px, 9 * d);
            tri.close();
            cv.drawPath(tri, fill);
        }
    }

    private void drawRuler(Canvas cv, int w) {
        long[] steps = {100, 200, 500, 1000, 2000, 5000, 10000, 15000, 30000, 60000, 120000, 300000,
                600000, 1800000};
        long step = steps[steps.length - 1];
        for (long s : steps) {
            if (s * pxPerMs >= 60 * d) {
                step = s;
                break;
            }
        }
        long first = (msAt(0) / step) * step;
        text.setTextSize(9 * d);
        stroke.setStrokeWidth(1);
        stroke.setColor(0x55FFFFFF);
        for (long t = first; xOf(t) < w; t += step) {
            float x = xOf(t);
            if (x < -60 * d) continue;
            cv.drawLine(x, rulerH - 7 * d, x, rulerH, stroke);
            text.setColor(0xAAFFFFFF);
            String s = step < 1000 ? MediaUtils.formatTime(t) + "." + ((t % 1000) / 100)
                    : MediaUtils.formatTime(t);
            cv.drawText(s, x + 3 * d, rulerH - 10 * d, text);
        }
    }

    private void drawClip(Canvas cv, StudioClip c, int w) {
        float x0 = xOf(c.tlStartMs), x1 = xOf(c.tlEndMs());
        if (x1 < -handleHit || x0 > w + handleHit) return;
        float top = topOf(c), bot = top + heightOf(c);
        float rad = 6 * d;
        r.set(x0, top, Math.max(x1, x0 + 2), bot);

        int color = c.kind == StudioClip.VIDEO ? 0xFF2B3A55
                : c.kind == StudioClip.AUDIO ? 0xFF1F6F66 : 0xFF6A4CB0;
        fill.setColor(color);
        cv.drawRoundRect(r, rad, rad, fill);

        cv.save();
        clipPath.reset();
        clipPath.addRoundRect(r, rad, rad, Path.Direction.CW);
        cv.clipPath(clipPath);

        Bitmap t = c.thumb;
        if (t != null && c.kind == StudioClip.VIDEO) {
            float th = r.height();
            float tw = th * t.getWidth() / Math.max(1, t.getHeight());
            for (float x = r.left; x < r.right && x < w + tw; x += tw) {
                if (x + tw < 0) continue;
                RectF dst = new RectF(x, r.top, x + tw, r.bottom);
                bmp.setAlpha(190);
                cv.drawBitmap(t, null, dst, bmp);
            }
        } else if (t != null && c.kind == StudioClip.IMAGE) {
            float th = r.height() - 4 * d;
            float tw = th * t.getWidth() / Math.max(1, t.getHeight());
            RectF dst = new RectF(r.left + 3 * d, r.top + 2 * d, r.left + 3 * d + tw, r.top + 2 * d + th);
            bmp.setAlpha(255);
            cv.drawBitmap(t, null, dst, bmp);
        }

        // label
        text.setTextSize(10 * d);
        text.setColor(0xFFFFFFFF);
        text.setShadowLayer(2 * d, 0, 0, 0xFF000000);
        float avail = r.width() - 14 * d;
        if (avail > 24 * d) {
            String label;
            float lx = r.left + 6 * d;
            if (c.kind == StudioClip.AUDIO) {
                label = "♪ " + c.name;
            } else if (c.kind == StudioClip.IMAGE) {
                label = c.gif ? "GIF" : "IMG";
                lx += (r.height() - 4 * d) + 4 * d;
                avail -= (r.height() - 4 * d) + 4 * d;
            } else {
                label = (c.muted ? "🔇 " : "") + MediaUtils.formatTime(c.lengthMs());
            }
            CharSequence shown = TextUtils.ellipsize(label, text, Math.max(8 * d, avail),
                    TextUtils.TruncateAt.END);
            float ty = c.kind == StudioClip.VIDEO ? r.bottom - 6 * d : r.centerY() + 4 * d;
            cv.drawText(shown, 0, shown.length(), lx, ty, text);
        }
        text.clearShadowLayer();
        cv.restore();

        if (c == selected) {
            stroke.setColor(0xFFFFFFFF);
            stroke.setStrokeWidth(2 * d);
            cv.drawRoundRect(r, rad, rad, stroke);
            fill.setColor(0xFFFFFFFF);
            RectF hl = new RectF(r.left - 1 * d, r.top, r.left - 1 * d + handleW, r.bottom);
            RectF hr = new RectF(r.right + 1 * d - handleW, r.top, r.right + 1 * d, r.bottom);
            cv.drawRoundRect(hl, 4 * d, 4 * d, fill);
            cv.drawRoundRect(hr, 4 * d, 4 * d, fill);
            fill.setColor(0xFF444444);
            float cy = r.centerY(), gl = Math.min(8 * d, r.height() / 4);
            cv.drawRect(hl.centerX() - 0.8f * d, cy - gl, hl.centerX() + 0.8f * d, cy + gl, fill);
            cv.drawRect(hr.centerX() - 0.8f * d, cy - gl, hr.centerX() + 0.8f * d, cy + gl, fill);
        }
    }

    // ================================================================== touch

    private StudioClip hit(float x, float y) {
        StudioClip found = null;
        // pictures are drawn last, so they are on top
        List<StudioClip> all = new ArrayList<>();
        all.addAll(videos);
        all.addAll(audios);
        all.addAll(stickers);
        for (StudioClip c : all) {
            float top = topOf(c), bot = top + heightOf(c);
            if (y >= top - 2 * d && y <= bot + 2 * d && x >= xOf(c.tlStartMs) && x <= xOf(c.tlEndMs())) {
                found = c;
            }
        }
        return found;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        scaler.onTouchEvent(e);
        if (mode == PINCH) {
            if (e.getActionMasked() == MotionEvent.ACTION_UP
                    || e.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                mode = NONE;
            }
            return true;
        }
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                downX = x;
                downY = y;
                lastX = x;
                moved = false;
                active = null;
                computeLanes();
                if (y < rulerH) {
                    mode = SEEK;
                    seek(x);
                    return true;
                }
                mode = PAN;
                if (selected != null) {
                    float x0 = xOf(selected.tlStartMs), x1 = xOf(selected.tlEndMs());
                    float top = topOf(selected), bot = top + heightOf(selected);
                    if (y >= top - 4 * d && y <= bot + 4 * d) {
                        if (Math.abs(x - x0) <= handleHit && x <= x0 + handleW + 4 * d) {
                            mode = TRIM_L;
                            active = selected;
                            return true;
                        }
                        if (Math.abs(x - x1) <= handleHit && x >= x1 - handleW - 4 * d) {
                            mode = TRIM_R;
                            active = selected;
                            return true;
                        }
                    }
                }
                StudioClip h = hit(x, y);
                if (h != null) {
                    active = h;
                    mode = DRAG;
                    dragOffsetMs = msAt(x) - h.tlStartMs;
                    if (h != selected) {
                        selected = h;
                        if (listener != null) listener.onSelect(h);
                        invalidate();
                    }
                }
                return true;

            case MotionEvent.ACTION_MOVE:
                if (!moved && Math.abs(x - downX) + Math.abs(y - downY) > slop) moved = true;
                if (mode == SEEK) {
                    seek(x);
                } else if (mode == PAN) {
                    if (moved) {
                        scrollX -= x - lastX;
                        clampScroll();
                        invalidate();
                    }
                } else if (moved && active != null) {
                    if (mode == DRAG) dragTo(active, x);
                    else if (mode == TRIM_L) trimLeft(active, x);
                    else if (mode == TRIM_R) trimRight(active, x);
                    invalidate();
                    if (listener != null) listener.onClipChanged(active, false);
                }
                lastX = x;
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (mode == PAN && !moved && e.getActionMasked() == MotionEvent.ACTION_UP) {
                    // tap on an empty place: deselect
                    if (selected != null) {
                        selected = null;
                        if (listener != null) listener.onSelect(null);
                        invalidate();
                    }
                } else if (active != null && moved && listener != null) {
                    listener.onClipChanged(active, true);
                }
                mode = NONE;
                active = null;
                return true;
            default:
                return true;
        }
    }

    private void seek(float x) {
        playheadMs = msAt(x);
        invalidate();
        if (listener != null) listener.onSeek(playheadMs);
    }

    /** Sorted neighbours of {@code self} on its track. */
    private List<StudioClip> others(StudioClip self) {
        ArrayList<StudioClip> o = new ArrayList<>();
        for (StudioClip c : trackOf(self)) if (c != self) o.add(c);
        Collections.sort(o, new Comparator<StudioClip>() {
            @Override
            public int compare(StudioClip a, StudioClip b) {
                return Long.compare(a.tlStartMs, b.tlStartMs);
            }
        });
        return o;
    }

    /** Aligns the start or the end of a clip to the playhead, to 0 and to the edges of other clips. */
    private long snap(StudioClip self, long start, long len) {
        long thr = Math.round(10 * d / pxPerMs);
        long best = start, bestDist = thr + 1;
        ArrayList<Long> pts = new ArrayList<>();
        pts.add(0L);
        pts.add(playheadMs);
        for (StudioClip c : others(self)) {
            pts.add(c.tlStartMs);
            pts.add(c.tlEndMs());
        }
        for (long p : pts) {
            long ds = Math.abs(start - p);
            if (ds < bestDist) {
                bestDist = ds;
                best = p;
            }
            long de = Math.abs(start + len - p);
            if (de < bestDist) {
                bestDist = de;
                best = p - len;
            }
        }
        return Math.max(0, best);
    }

    /** The free place nearest to {@code desired} where a clip of length {@code len} fits. */
    private long fit(StudioClip self, long desired, long len) {
        List<StudioClip> o = others(self);
        long bestStart = -1, bestDist = Long.MAX_VALUE;
        long prevEnd = 0;
        for (int i = 0; i <= o.size(); i++) {
            long nextStart = i < o.size() ? o.get(i).tlStartMs : Long.MAX_VALUE / 4;
            if (nextStart - prevEnd >= len) {
                long cand = Math.max(prevEnd, Math.min(desired, nextStart - len));
                long dist = Math.abs(cand - desired);
                if (dist < bestDist) {
                    bestDist = dist;
                    bestStart = cand;
                }
            }
            if (i < o.size()) prevEnd = Math.max(prevEnd, o.get(i).tlEndMs());
        }
        return bestStart < 0 ? self.tlStartMs : bestStart;
    }

    private void dragTo(StudioClip c, float x) {
        long len = c.lengthMs();
        long desired = Math.max(0, msAt(x) - dragOffsetMs);
        long start = snap(c, desired, len);
        if (c.kind != StudioClip.IMAGE) start = fit(c, start, len);
        c.tlStartMs = start;
        if (c.kind == StudioClip.IMAGE) c.showToMs = start + len;
    }

    private void trimLeft(StudioClip c, float x) {
        long pointer = msAt(x);
        long end = c.tlEndMs();
        if (c.kind == StudioClip.IMAGE) {
            c.tlStartMs = Math.max(0, Math.min(pointer, end - MIN_CLIP_MS));
            return;
        }
        long lower = c.tlStartMs - c.startMs; // where the first frame of the source would sit
        for (StudioClip o : others(c)) {
            if (o.tlEndMs() <= c.tlStartMs) lower = Math.max(lower, o.tlEndMs());
        }
        lower = Math.max(0, lower);
        long newStart = Math.max(lower, Math.min(pointer, end - MIN_CLIP_MS));
        long delta = newStart - c.tlStartMs;
        c.startMs += delta;
        c.tlStartMs = newStart;
    }

    private void trimRight(StudioClip c, float x) {
        long pointer = msAt(x);
        if (c.kind == StudioClip.IMAGE) {
            c.showToMs = Math.max(c.tlStartMs + MIN_CLIP_MS, pointer);
            return;
        }
        long upper = c.tlStartMs + (c.durationMs - c.startMs); // the end of the source
        for (StudioClip o : others(c)) {
            if (o.tlStartMs >= c.tlEndMs()) upper = Math.min(upper, o.tlStartMs);
        }
        long newEnd = Math.max(c.tlStartMs + MIN_CLIP_MS, Math.min(pointer, upper));
        c.endMs = c.startMs + (newEnd - c.tlStartMs);
    }
}
