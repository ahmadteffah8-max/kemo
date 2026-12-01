package com.simpleplayer.app;

import android.graphics.Bitmap;
import android.graphics.Movie;
import android.net.Uri;

/** One item of the montage timeline: a video clip, an audio clip, or a picture/GIF placed over the video. */
final class StudioClip {

    static final int VIDEO = 0, AUDIO = 1, IMAGE = 2;

    final int kind;
    final Uri uri;
    final String name;

    /** Where the item starts on the timeline, in ms (the empty time before it is a gap). */
    long tlStartMs;

    /** Video / audio: length of the source file, in ms. */
    long durationMs;
    /** Video / audio: the part of the source that is kept, in ms. */
    long startMs, endMs;
    /** Video: displayed size (rotation applied). Image: pixel size of the picture. */
    int width, height;
    /** Video: has a sound track. */
    boolean hasAudio;
    /** Video: its own sound is switched off. */
    boolean muted;

    // ---- pictures / GIFs placed over the video
    boolean gif;
    /** Centre of the picture as a fraction of the video frame (0..1, from the top-left). */
    float cx = 0.5f, cy = 0.5f;
    /** Width of the picture as a fraction of the video frame width. */
    float size = 0.3f;
    float alpha = 1f;
    /** Pictures: the end of the time it is visible, on the timeline (the start is {@link #tlStartMs}). */
    long showToMs;
    /** Decoded GIF, used for the animated preview only. */
    Movie movie;

    /** Chip thumbnail (video frame) or sticker preview (picture). */
    Bitmap thumb;

    StudioClip(int kind, Uri uri, String name) {
        this.kind = kind;
        this.uri = uri;
        this.name = name;
    }

    /** Length of the item on the timeline. */
    long lengthMs() {
        return kind == IMAGE ? Math.max(0, showToMs - tlStartMs) : Math.max(0, endMs - startMs);
    }

    long tlEndMs() {
        return tlStartMs + lengthMs();
    }

    boolean activeAt(long ms) {
        return ms >= tlStartMs && ms < tlEndMs();
    }

    /** A copy that shares the source (used when an item is split in two). */
    StudioClip copy() {
        StudioClip c = new StudioClip(kind, uri, name);
        c.tlStartMs = tlStartMs;
        c.durationMs = durationMs;
        c.startMs = startMs;
        c.endMs = endMs;
        c.width = width;
        c.height = height;
        c.hasAudio = hasAudio;
        c.muted = muted;
        c.gif = gif;
        c.cx = cx;
        c.cy = cy;
        c.size = size;
        c.alpha = alpha;
        c.showToMs = showToMs;
        c.movie = movie;
        c.thumb = thumb;
        return c;
    }
}
