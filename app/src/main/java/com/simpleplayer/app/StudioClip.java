package com.simpleplayer.app;

import android.graphics.Bitmap;
import android.graphics.Movie;
import android.net.Uri;

/** One item of a montage project: a video clip, an audio clip, or a picture/GIF placed over the video. */
final class StudioClip {

    static final int VIDEO = 0, AUDIO = 1, IMAGE = 2;

    final int kind;
    final Uri uri;
    final String name;

    /** Video / audio: length of the source file, in ms. */
    long durationMs;
    /** Video / audio: the part that is kept, in ms. */
    long startMs, endMs;
    /** Video: displayed size (rotation applied). Image: pixel size of the picture. */
    int width, height;
    /** Video: has a sound track. */
    boolean hasAudio;

    // ---- pictures / GIFs placed over the video
    boolean gif;
    /** Centre of the picture as a fraction of the video frame (0..1, from the top-left). */
    float cx = 0.5f, cy = 0.5f;
    /** Width of the picture as a fraction of the video frame width. */
    float size = 0.3f;
    float alpha = 1f;
    /** When the picture is visible, on the final video timeline. {@code showToMs < 0}: until the end. */
    long showFromMs = 0, showToMs = -1;
    /** Decoded GIF, used for the animated preview only. */
    Movie movie;

    /** Chip thumbnail (video frame) or sticker preview (picture). */
    Bitmap thumb;

    StudioClip(int kind, Uri uri, String name) {
        this.kind = kind;
        this.uri = uri;
        this.name = name;
    }

    long keptMs() {
        return Math.max(0, endMs - startMs);
    }
}
