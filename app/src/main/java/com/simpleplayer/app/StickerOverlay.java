package com.simpleplayer.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Movie;

import androidx.media3.effect.BitmapOverlay;
import androidx.media3.effect.OverlaySettings;

import java.io.IOException;
import java.io.InputStream;

/**
 * A picture or GIF drawn over the exported video, at a fixed place and during a chosen time window.
 *
 * The bitmap is prepared at the exact pixel size it must have on the final frame, so the position and
 * size on the exported video match what was set on the preview. PNG transparency is kept: transparent
 * pixels simply show the video underneath.
 */
final class StickerOverlay extends BitmapOverlay {

    /** A GIF is redrawn at most every 50 ms (20 fps). */
    private static final int GIF_STEP_MS = 50;

    private final Bitmap still;
    private final Movie movie;
    private final int movieMs;
    private final int w, h;
    private final long fromUs, toUs;
    private final OverlaySettings shown, hidden;

    private final Bitmap[] buffers = new Bitmap[2];
    private int bufferIdx;
    private long lastStep = -1;
    private Bitmap last;

    private StickerOverlay(Bitmap still, Movie movie, int w, int h, long fromUs, long toUs,
                           OverlaySettings shown, OverlaySettings hidden) {
        this.still = still;
        this.movie = movie;
        this.movieMs = movie != null ? movie.duration() : 0;
        this.w = w;
        this.h = h;
        this.fromUs = fromUs;
        this.toUs = toUs;
        this.shown = shown;
        this.hidden = hidden;
    }

    /** Builds the overlay for a picture/GIF clip. Does I/O: call it off the main thread. */
    static StickerOverlay create(Context ctx, StudioClip c, int outWidth, long offsetMs) throws IOException {
        int tw = Math.max(8, Math.round(c.size * outWidth));
        int srcW = Math.max(1, c.width);
        int srcH = Math.max(1, c.height);
        int th = Math.max(8, Math.round(tw * (float) srcH / srcW));

        Movie movie = null;
        Bitmap still = null;
        if (c.gif) {
            movie = decodeMovie(ctx, c);
            if (movie != null && (movie.width() <= 0 || movie.height() <= 0)) movie = null;
        }
        if (movie != null && movie.duration() <= 0) {
            // single-frame GIF: draw it once
            still = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(still);
            cv.scale(tw / (float) movie.width(), th / (float) movie.height());
            movie.setTime(0);
            movie.draw(cv, 0, 0);
            movie = null;
        } else if (movie == null) {
            still = decodeScaled(ctx, c, tw, th);
        }

        OverlaySettings shown = new OverlaySettings.Builder()
                .setBackgroundFrameAnchor(2f * c.cx - 1f, 1f - 2f * c.cy)
                .setAlphaScale(c.alpha)
                .build();
        OverlaySettings hidden = new OverlaySettings.Builder()
                .setAlphaScale(0f)
                .build();
        // times on the exported video = times on the timeline minus the empty time cut from its start
        long fromUs = Math.max(0, c.tlStartMs - offsetMs) * 1000L;
        long toUs = Math.max(0, c.showToMs - offsetMs) * 1000L;
        return new StickerOverlay(still, movie, tw, th, fromUs, toUs, shown, hidden);
    }

    private static Movie decodeMovie(Context ctx, StudioClip c) {
        try (InputStream in = ctx.getContentResolver().openInputStream(c.uri)) {
            return in == null ? null : Movie.decodeStream(in);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Bitmap decodeScaled(Context ctx, StudioClip c, int tw, int th) throws IOException {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try (InputStream in = ctx.getContentResolver().openInputStream(c.uri)) {
            if (in == null) throw new IOException("cannot open " + c.uri);
            BitmapFactory.decodeStream(in, null, o);
        }
        int sample = 1;
        while (o.outWidth / (sample * 2) >= tw && o.outHeight / (sample * 2) >= th) sample *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = sample;
        o2.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap src;
        try (InputStream in = ctx.getContentResolver().openInputStream(c.uri)) {
            if (in == null) throw new IOException("cannot open " + c.uri);
            src = BitmapFactory.decodeStream(in, null, o2);
        }
        if (src == null) throw new IOException("cannot decode " + c.uri);
        if (src.getWidth() == tw && src.getHeight() == th) return src;
        Bitmap scaled = Bitmap.createScaledBitmap(src, tw, th, true);
        if (scaled != src) src.recycle();
        return scaled;
    }

    @Override
    public Bitmap getBitmap(long presentationTimeUs) {
        if (movie == null || movieMs <= 0) return still;
        long ms = Math.max(0, (presentationTimeUs - fromUs) / 1000);
        long step = (ms % movieMs) / GIF_STEP_MS;
        if (last != null && step == lastStep) return last;
        // Two buffers are used in turn so the renderer always sees a different Bitmap when the frame changes.
        bufferIdx = 1 - bufferIdx;
        Bitmap b = buffers[bufferIdx];
        if (b == null) {
            b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            buffers[bufferIdx] = b;
        }
        b.eraseColor(Color.TRANSPARENT);
        Canvas cv = new Canvas(b);
        cv.scale(w / (float) movie.width(), h / (float) movie.height());
        movie.setTime((int) (step * GIF_STEP_MS));
        movie.draw(cv, 0, 0);
        last = b;
        lastStep = step;
        return b;
    }

    @Override
    public OverlaySettings getOverlaySettings(long presentationTimeUs) {
        return presentationTimeUs >= fromUs && presentationTimeUs < toUs ? shown : hidden;
    }
}
