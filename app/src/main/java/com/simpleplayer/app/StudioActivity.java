package com.simpleplayer.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Movie;
import android.graphics.Typeface;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.Effect;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.effect.OverlayEffect;
import androidx.media3.effect.Presentation;
import androidx.media3.effect.TextureOverlay;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.transformer.Composition;
import androidx.media3.transformer.DefaultEncoderFactory;
import androidx.media3.transformer.EditedMediaItem;
import androidx.media3.transformer.EditedMediaItemSequence;
import androidx.media3.transformer.Effects;
import androidx.media3.transformer.ExportException;
import androidx.media3.transformer.ExportResult;
import androidx.media3.transformer.ProgressHolder;
import androidx.media3.transformer.Transformer;
import androidx.media3.transformer.VideoEncoderSettings;

import com.google.common.collect.ImmutableList;

import java.io.File;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Montage studio with a real timeline: a video row, an audio row and a row of pictures / GIFs. Every clip
 * sits at a time of its own, so the empty time between clips is a gap (black and silent). Clips can be
 * trimmed, split, moved and muted, then exported at the resolution (e.g. 4K to 1080p) and size you choose.
 */
public class StudioActivity extends Activity {

    private static final int REQ_VIDEO = 11, REQ_AUDIO = 12, REQ_IMAGE = 13, REQ_STORAGE = 14;
    private static final long MIN_SPLIT_MS = 200;
    private static final long DEFAULT_PICTURE_MS = 3000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService bg = Executors.newSingleThreadExecutor();

    private final ArrayList<StudioClip> videos = new ArrayList<>();
    private final ArrayList<StudioClip> audios = new ArrayList<>();
    private final ArrayList<StudioClip> stickers = new ArrayList<>();
    private StudioClip selected;

    // playback: one clock (the playhead) drives a video player and an audio player
    private long tlMs;
    private boolean playing;
    private long lastTick;
    private ExoPlayer vPlayer, aPlayer;
    private StudioClip currentV, currentA;
    private int playW, playH;

    // views
    private AspectFrameLayout previewFrame;
    private TextureView textureView;
    private StickerLayerView stickerLayer;
    private TimelineView timeline;
    private ImageButton playBtn;
    private TextView timeText, emptyText, progressText, muteBtn, splitBtn, deleteBtn;
    private View overlayPanel, progressOverlay;
    private SeekBar seekSize, seekAlpha;
    private TextView valSize, valAlpha;
    private ProgressBar progressBar;

    // export
    private Transformer transformer;
    private File tmpFile;
    private boolean exporting;
    private boolean exportAudioOut;
    private Runnable pendingExport;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            tick();
            handler.postDelayed(this, 33);
        }
    };
    private final Runnable progressPoll = new Runnable() {
        @Override
        public void run() {
            if (!exporting || transformer == null) return;
            ProgressHolder ph = new ProgressHolder();
            int st = transformer.getProgress(ph);
            if (st == Transformer.PROGRESS_STATE_AVAILABLE) progressBar.setProgress(ph.progress);
            handler.postDelayed(this, 250);
        }
    };

    private abstract static class Seek implements SeekBar.OnSeekBarChangeListener {
        abstract void changed(int progress);

        @Override
        public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
            if (fromUser) changed(p);
        }

        @Override
        public void onStartTrackingTouch(SeekBar s) {
        }

        @Override
        public void onStopTrackingTouch(SeekBar s) {
        }
    }

    // ================================================================== setup

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_studio);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        previewFrame = findViewById(R.id.previewFrame);
        textureView = findViewById(R.id.textureView);
        stickerLayer = findViewById(R.id.stickerLayer);
        timeline = findViewById(R.id.timeline);
        playBtn = findViewById(R.id.playBtn);
        timeText = findViewById(R.id.timeText);
        emptyText = findViewById(R.id.emptyText);
        muteBtn = findViewById(R.id.muteBtn);
        splitBtn = findViewById(R.id.splitBtn);
        deleteBtn = findViewById(R.id.deleteBtn);
        overlayPanel = findViewById(R.id.overlayPanel);
        seekSize = findViewById(R.id.seekSize);
        seekAlpha = findViewById(R.id.seekAlpha);
        valSize = findViewById(R.id.valSize);
        valAlpha = findViewById(R.id.valAlpha);
        progressOverlay = findViewById(R.id.progressOverlay);
        progressText = findViewById(R.id.progressText);
        progressBar = findViewById(R.id.progressBar);

        findViewById(R.id.backBtn).setOnClickListener(v -> finish());
        findViewById(R.id.exportBtn).setOnClickListener(v -> showExportDialog());
        playBtn.setOnClickListener(v -> setPlaying(!playing));
        findViewById(R.id.zoomIn).setOnClickListener(v -> timeline.zoomBy(1.6f));
        findViewById(R.id.zoomOut).setOnClickListener(v -> timeline.zoomBy(1 / 1.6f));
        findViewById(R.id.cancelBtn).setOnClickListener(v -> cancelExport());
        findViewById(R.id.addVideo).setOnClickListener(v -> pick(StudioClip.VIDEO));
        findViewById(R.id.addAudio).setOnClickListener(v -> pick(StudioClip.AUDIO));
        findViewById(R.id.addImage).setOnClickListener(v -> pick(StudioClip.IMAGE));
        splitBtn.setOnClickListener(v -> splitAtPlayhead());
        muteBtn.setOnClickListener(v -> toggleMute());
        deleteBtn.setOnClickListener(v -> deleteSelected());

        timeline.setTracks(videos, audios, stickers);
        timeline.setListener(new TimelineView.Listener() {
            @Override
            public void onSeek(long ms) {
                tlMs = ms;
                syncPlayers(true);
            }

            @Override
            public void onSelect(StudioClip clip) {
                onSelected(clip);
            }

            @Override
            public void onClipChanged(StudioClip clip, boolean done) {
                if (clip.kind == StudioClip.IMAGE) bindOverlayPanel(clip);
                stickerLayer.invalidate();
                if (done) {
                    syncPlayers(true);
                    updateFrameAspect();
                }
            }
        });
        stickerLayer.setListener(clip -> bindOverlayPanel(clip));
        textureView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || b - t != ob - ot) applyPreviewTransform();
        });

        seekSize.setOnSeekBarChangeListener(new Seek() {
            @Override
            void changed(int p) {
                if (selected == null || selected.kind != StudioClip.IMAGE) return;
                selected.size = 0.05f + p / 100f * 0.95f;
                valSize.setText(pct(selected.size));
                stickerLayer.invalidate();
            }
        });
        seekAlpha.setOnSeekBarChangeListener(new Seek() {
            @Override
            void changed(int p) {
                if (selected == null || selected.kind != StudioClip.IMAGE) return;
                selected.alpha = Math.max(0.05f, p / 100f);
                valAlpha.setText(pct(selected.alpha));
                stickerLayer.invalidate();
            }
        });

        refreshAll();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void toast(int res) {
        Toast.makeText(this, res, Toast.LENGTH_LONG).show();
    }

    private static String pct(float f) {
        return Math.round(f * 100f) + "%";
    }

    private static String fmt(long ms) {
        return MediaUtils.formatTime(ms) + "." + ((Math.max(0, ms) % 1000) / 100);
    }

    // ================================================================== project state

    private ArrayList<StudioClip> listOf(StudioClip c) {
        return c.kind == StudioClip.VIDEO ? videos : c.kind == StudioClip.AUDIO ? audios : stickers;
    }

    private static long trackEnd(List<StudioClip> l) {
        long end = 0;
        for (StudioClip c : l) end = Math.max(end, c.tlEndMs());
        return end;
    }

    /** Where the playback stops: the end of the video row, or of the audio row when there is no video. */
    private long projectEnd() {
        return Math.max(trackEnd(videos), trackEnd(audios));
    }

    /** The earliest video clip: it sets the shape (and default size) of the exported video. */
    private StudioClip firstVideo() {
        StudioClip f = null;
        for (StudioClip c : videos) if (f == null || c.tlStartMs < f.tlStartMs) f = c;
        return f;
    }

    private static StudioClip clipAt(List<StudioClip> l, long t) {
        for (StudioClip c : l) if (c.activeAt(t)) return c;
        return null;
    }

    private static ArrayList<StudioClip> sorted(List<StudioClip> l) {
        ArrayList<StudioClip> o = new ArrayList<>(l);
        Collections.sort(o, new Comparator<StudioClip>() {
            @Override
            public int compare(StudioClip a, StudioClip b) {
                return Long.compare(a.tlStartMs, b.tlStartMs);
            }
        });
        return o;
    }

    private void refreshAll() {
        updateFrameAspect();
        emptyText.setVisibility(videos.isEmpty() && audios.isEmpty() && stickers.isEmpty()
                ? View.VISIBLE : View.GONE);
        previewFrame.setVisibility(videos.isEmpty() ? View.INVISIBLE : View.VISIBLE);
        stickerLayer.setStickers(stickers);
        stickerLayer.setSelectedClip(selected != null && selected.kind == StudioClip.IMAGE ? selected : null);
        timeline.setSelected(selected);
        timeline.changed();
        updateTools();
        syncPlayers(true);
    }

    private void updateFrameAspect() {
        StudioClip f = firstVideo();
        if (f != null && f.width > 0 && f.height > 0) previewFrame.setAspect((float) f.width / f.height);
    }

    private void onSelected(StudioClip c) {
        selected = c;
        stickerLayer.setSelectedClip(c != null && c.kind == StudioClip.IMAGE ? c : null);
        timeline.setSelected(c);
        if (c != null && c.kind == StudioClip.IMAGE) bindOverlayPanel(c);
        updateTools();
    }

    private void updateTools() {
        boolean video = selected != null && selected.kind == StudioClip.VIDEO;
        muteBtn.setAlpha(video ? 1f : 0.4f);
        muteBtn.setText(video && selected.muted ? R.string.st_unmute : R.string.st_mute);
        splitBtn.setAlpha(selected != null ? 1f : 0.4f);
        deleteBtn.setAlpha(selected != null ? 1f : 0.4f);
        overlayPanel.setVisibility(selected != null && selected.kind == StudioClip.IMAGE
                ? View.VISIBLE : View.GONE);
    }

    // ================================================================== adding / splitting / deleting

    private void pick(int kind) {
        if (exporting) return;
        if (kind == StudioClip.IMAGE && videos.isEmpty()) {
            toast(R.string.st_add_video_first);
            return;
        }
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        int req;
        if (kind == StudioClip.VIDEO) {
            i.setType("video/*");
            req = REQ_VIDEO;
        } else if (kind == StudioClip.AUDIO) {
            // a video can also be used as a source of sound
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES,
                    new String[]{"audio/*", "video/*", "application/ogg", "application/x-ogg"});
            req = REQ_AUDIO;
        } else {
            i.setType("image/*");
            req = REQ_IMAGE;
        }
        try {
            startActivityForResult(i, req);
        } catch (Exception e) {
            toast(R.string.unsupported_file);
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null) return;
        if (req != REQ_VIDEO && req != REQ_AUDIO && req != REQ_IMAGE) return;

        ArrayList<Uri> picked = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) picked.add(clip.getItemAt(i).getUri());
        } else if (data.getData() != null) {
            picked.add(data.getData());
        }

        int kind = req == REQ_VIDEO ? StudioClip.VIDEO : req == REQ_AUDIO ? StudioClip.AUDIO
                : StudioClip.IMAGE;
        int failed = 0;
        StudioClip last = null;
        long pictureAt = tlMs;
        for (Uri u : picked) {
            try {
                getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Throwable ignored) {
                // not every provider allows it; the file stays readable while the app is open
            }
            StudioClip c = kind == StudioClip.VIDEO ? makeVideoClip(u)
                    : kind == StudioClip.AUDIO ? makeAudioClip(u) : makeImageClip(u);
            if (c == null) {
                failed++;
                continue;
            }
            if (kind == StudioClip.IMAGE) {
                // pictures start at the playhead and last a few seconds (they can be stretched)
                c.tlStartMs = pictureAt;
                c.showToMs = pictureAt + DEFAULT_PICTURE_MS;
            } else {
                // clips are added one after the other at the end of their row
                c.tlStartMs = trackEnd(kind == StudioClip.VIDEO ? videos : audios);
            }
            listOf(c).add(c);
            last = c;
            if (c.kind == StudioClip.VIDEO) loadVideoThumb(c);
        }
        if (failed > 0) toast(R.string.unsupported_file);
        if (last != null) {
            selected = last;
            if (last.kind != StudioClip.IMAGE) tlMs = last.tlStartMs;
            refreshAll();
            timeline.setPlayhead(tlMs);
            timeline.followPlayhead();
        }
    }

    private StudioClip makeVideoClip(Uri u) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(this, u);
            String dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            String w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
            String h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
            String rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
            String aud = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO);
            long d = dur != null ? Long.parseLong(dur) : 0;
            int vw = w != null ? Integer.parseInt(w) : 0;
            int vh = h != null ? Integer.parseInt(h) : 0;
            if (rot != null && (rot.equals("90") || rot.equals("270"))) {
                int tmp = vw;
                vw = vh;
                vh = tmp;
            }
            if (d <= 0 || vw <= 0 || vh <= 0) return null;
            StudioClip c = new StudioClip(StudioClip.VIDEO, u, MediaUtils.displayName(this, u));
            c.durationMs = d;
            c.startMs = 0;
            c.endMs = d;
            c.width = vw;
            c.height = vh;
            c.hasAudio = "yes".equals(aud);
            return c;
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                r.release();
            } catch (Throwable ignored) {
            }
        }
    }

    private StudioClip makeAudioClip(Uri u) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(this, u);
            String dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            String aud = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO);
            long d = dur != null ? Long.parseLong(dur) : 0;
            if (d <= 0 || "no".equals(aud)) return null;
            StudioClip c = new StudioClip(StudioClip.AUDIO, u, MediaUtils.displayName(this, u));
            c.durationMs = d;
            c.startMs = 0;
            c.endMs = d;
            c.hasAudio = true;
            return c;
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                r.release();
            } catch (Throwable ignored) {
            }
        }
    }

    private StudioClip makeImageClip(Uri u) {
        String name = MediaUtils.displayName(this, u);
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try (InputStream in = getContentResolver().openInputStream(u)) {
            if (in != null) BitmapFactory.decodeStream(in, null, o);
        } catch (Throwable ignored) {
        }
        boolean gif = "image/gif".equals(o.outMimeType) || "gif".equals(MediaUtils.extension(name));
        StudioClip c = new StudioClip(StudioClip.IMAGE, u, name);

        if (gif) {
            Movie m = null;
            try (InputStream in = getContentResolver().openInputStream(u)) {
                if (in != null) m = Movie.decodeStream(in);
            } catch (Throwable ignored) {
            }
            if (m != null && m.width() > 0 && m.height() > 0) {
                c.gif = m.duration() > 0;
                c.movie = c.gif ? m : null;
                c.width = m.width();
                c.height = m.height();
                float scale = Math.min(1f, 512f / Math.max(m.width(), m.height()));
                Bitmap b = Bitmap.createBitmap(Math.max(1, Math.round(m.width() * scale)),
                        Math.max(1, Math.round(m.height() * scale)), Bitmap.Config.ARGB_8888);
                Canvas cv = new Canvas(b);
                cv.scale(scale, scale);
                m.setTime(0);
                m.draw(cv, 0, 0);
                c.thumb = b;
                return c;
            }
        }

        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        int sample = 1;
        while (Math.max(o.outWidth, o.outHeight) / sample > 1024) sample *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = sample;
        o2.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap b = null;
        try (InputStream in = getContentResolver().openInputStream(u)) {
            if (in != null) b = BitmapFactory.decodeStream(in, null, o2);
        } catch (Throwable ignored) {
        }
        if (b == null) return null;
        c.width = o.outWidth;
        c.height = o.outHeight;
        c.thumb = b;
        return c;
    }

    private void loadVideoThumb(final StudioClip c) {
        final int th = 120;
        final int tw = Math.max(1, Math.round(th * (float) c.width / Math.max(1, c.height)));
        bg.execute(() -> {
            Bitmap bmp = null;
            MediaMetadataRetriever r = new MediaMetadataRetriever();
            try {
                r.setDataSource(this, c.uri);
                if (Build.VERSION.SDK_INT >= 27) {
                    bmp = r.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, tw, th);
                } else {
                    Bitmap full = r.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                    if (full != null) {
                        bmp = Bitmap.createScaledBitmap(full, tw, th, true);
                        if (bmp != full) full.recycle();
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                try {
                    r.release();
                } catch (Throwable ignored) {
                }
            }
            final Bitmap result = bmp;
            handler.post(() -> {
                if (result == null || isFinishing()) return;
                c.thumb = result;
                timeline.invalidate();
            });
        });
    }

    private void splitAtPlayhead() {
        StudioClip c = selected;
        if (c == null) {
            toast(R.string.st_select_clip);
            return;
        }
        long t = tlMs;
        if (t <= c.tlStartMs + MIN_SPLIT_MS || t >= c.tlEndMs() - MIN_SPLIT_MS) {
            toast(R.string.st_cant_split);
            return;
        }
        StudioClip b = c.copy();
        b.tlStartMs = t;
        if (c.kind == StudioClip.IMAGE) {
            c.showToMs = t;
        } else {
            long cut = c.startMs + (t - c.tlStartMs);
            b.startMs = cut;
            c.endMs = cut;
        }
        listOf(c).add(b);
        selected = b;
        refreshAll();
    }

    private void toggleMute() {
        if (selected == null || selected.kind != StudioClip.VIDEO) {
            toast(R.string.st_select_video);
            return;
        }
        selected.muted = !selected.muted;
        updateTools();
        timeline.invalidate();
        syncPlayers(false);
    }

    private void deleteSelected() {
        if (exporting || selected == null) return;
        StudioClip c = selected;
        listOf(c).remove(c);
        if (c == currentV) currentV = null;
        if (c == currentA) currentA = null;
        selected = null;
        refreshAll();
    }

    // ================================================================== picture / GIF panel

    private void bindOverlayPanel(StudioClip c) {
        if (c == null || c.kind != StudioClip.IMAGE) return;
        seekSize.setProgress(Math.round((c.size - 0.05f) / 0.95f * 100f));
        seekAlpha.setProgress(Math.round(c.alpha * 100f));
        valSize.setText(pct(c.size));
        valAlpha.setText(pct(c.alpha));
    }

    // ================================================================== preview: the playhead drives two players

    private ExoPlayer newPreviewPlayer(boolean video) {
        ExoPlayer p = MediaUtils.newPlayer(this, video);
        // two players sound at once: neither may take the audio focus from the other
        p.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(video ? C.AUDIO_CONTENT_TYPE_MOVIE : C.AUDIO_CONTENT_TYPE_MUSIC)
                .build(), false);
        return p;
    }

    private void ensureVideoPlayer() {
        if (vPlayer != null) return;
        vPlayer = newPreviewPlayer(true);
        vPlayer.setVideoTextureView(textureView);
        vPlayer.addListener(new Player.Listener() {
            @Override
            public void onVideoSizeChanged(VideoSize size) {
                playW = size.width;
                playH = size.height;
                applyPreviewTransform();
            }

            @Override
            public void onPlayerError(PlaybackException error) {
                Toast.makeText(StudioActivity.this, R.string.play_error, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void ensureAudioPlayer() {
        if (aPlayer != null) return;
        aPlayer = newPreviewPlayer(false);
    }

    /** Fits the clip being previewed inside the frame of the exported video (letterbox). */
    private void applyPreviewTransform() {
        int vw = textureView.getWidth(), vh = textureView.getHeight();
        if (vw == 0 || vh == 0 || playW <= 0 || playH <= 0) return;
        float frameAspect = (float) vw / vh;
        float clipAspect = (float) playW / playH;
        float sx = 1f, sy = 1f;
        if (clipAspect > frameAspect) sy = frameAspect / clipAspect;
        else sx = clipAspect / frameAspect;
        Matrix m = new Matrix();
        m.setScale(sx, sy, vw / 2f, vh / 2f);
        textureView.setTransform(m);
    }

    private void setPlaying(boolean play) {
        if (play && projectEnd() <= 0) return;
        if (play && tlMs >= projectEnd() - 50) tlMs = 0;
        playing = play;
        lastTick = SystemClock.elapsedRealtime();
        playBtn.setImageResource(play ? R.drawable.ic_pause : R.drawable.ic_play);
        syncPlayers(true);
    }

    /** Puts the players where the playhead is: the clip under it, or black / silence in a gap. */
    private void syncPlayers(boolean force) {
        syncVideo(force);
        syncAudio(force);
    }

    private void syncVideo(boolean force) {
        StudioClip c = clipAt(videos, tlMs);
        if (c == null) {
            if (vPlayer != null && currentV != null) vPlayer.setPlayWhenReady(false);
            currentV = null;
            textureView.setAlpha(0f); // gap: black
            return;
        }
        ensureVideoPlayer();
        textureView.setAlpha(1f);
        long want = c.startMs + (tlMs - c.tlStartMs);
        boolean sameFile = currentV != null && currentV.uri.equals(c.uri);
        if (currentV == null || (!sameFile && currentV != c)) {
            currentV = c;
            playW = 0;
            playH = 0;
            vPlayer.setMediaItem(MediaItem.fromUri(c.uri), want);
            vPlayer.prepare();
        } else {
            currentV = c;
            long pos = vPlayer.getCurrentPosition();
            if (force || (playing && Math.abs(pos - want) > 350)) vPlayer.seekTo(want);
        }
        vPlayer.setVolume(c.muted ? 0f : 1f);
        vPlayer.setPlayWhenReady(playing);
    }

    private void syncAudio(boolean force) {
        StudioClip c = clipAt(audios, tlMs);
        if (c == null) {
            if (aPlayer != null && currentA != null) aPlayer.setPlayWhenReady(false);
            currentA = null;
            return;
        }
        ensureAudioPlayer();
        long want = c.startMs + (tlMs - c.tlStartMs);
        boolean sameFile = currentA != null && currentA.uri.equals(c.uri);
        if (currentA == null || (!sameFile && currentA != c)) {
            currentA = c;
            aPlayer.setMediaItem(MediaItem.fromUri(c.uri), want);
            aPlayer.prepare();
        } else {
            currentA = c;
            long pos = aPlayer.getCurrentPosition();
            if (force || (playing && Math.abs(pos - want) > 350)) aPlayer.seekTo(want);
        }
        aPlayer.setPlayWhenReady(playing);
    }

    private void tick() {
        long now = SystemClock.elapsedRealtime();
        long dt = Math.min(now - lastTick, 200);
        lastTick = now;
        if (playing && !exporting) {
            // wait while a freshly loaded clip is still buffering, so the picture and sound stay in step
            boolean waiting = currentV != null && vPlayer != null
                    && vPlayer.getPlaybackState() == Player.STATE_BUFFERING;
            if (!waiting) tlMs += dt;
            long end = projectEnd();
            if (tlMs >= end) {
                tlMs = end;
                setPlaying(false);
            } else {
                syncPlayers(false);
            }
            timeline.followPlayhead();
        }
        timeline.setPlayhead(tlMs);
        stickerLayer.setTime(tlMs);
        timeText.setText(fmt(tlMs) + " / " + fmt(projectEnd()));
    }

    // ================================================================== export: settings dialog

    private RadioGroup addGroup(LinearLayout parent, String title, String[] labels, int checked) {
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(0xFFFFFFFF);
        t.setTextSize(15);
        t.setTypeface(null, Typeface.BOLD);
        t.setPadding(0, dp(12), 0, dp(4));
        parent.addView(t);
        RadioGroup g = new RadioGroup(this);
        g.setOrientation(LinearLayout.VERTICAL);
        for (String label : labels) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(label);
            rb.setTextColor(0xFFFFFFFF);
            g.addView(rb);
        }
        g.check(g.getChildAt(checked).getId());
        parent.addView(g);
        return g;
    }

    private static int checkedIndex(RadioGroup g) {
        return g.indexOfChild(g.findViewById(g.getCheckedRadioButtonId()));
    }

    private void showExportDialog() {
        if (exporting) return;
        final boolean hasVideo = !videos.isEmpty();
        if (!hasVideo && audios.isEmpty()) {
            toast(R.string.st_need_clip);
            return;
        }

        final ScrollView sv = new ScrollView(this);
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(22), dp(6), dp(22), dp(6));
        sv.addView(box);

        RadioGroup fmtGroup = null;
        if (hasVideo) {
            fmtGroup = addGroup(box, getString(R.string.st_format),
                    new String[]{getString(R.string.st_fmt_video), getString(R.string.st_fmt_audio)}, 0);
        }

        final LinearLayout videoBox = new LinearLayout(this);
        videoBox.setOrientation(LinearLayout.VERTICAL);
        box.addView(videoBox);

        final ArrayList<Integer> shorts = new ArrayList<>();
        RadioGroup resGroup = null;
        if (hasVideo) {
            StudioClip f = firstVideo();
            shorts.add(0);
            int shortSide = Math.min(f.width, f.height);
            for (int q : new int[]{2160, 1440, 1080, 720, 480, 360}) {
                if (q < shortSide - 8) shorts.add(q);
            }
            String[] labels = new String[shorts.size()];
            for (int i = 0; i < labels.length; i++) {
                int q = shorts.get(i);
                labels[i] = q == 0
                        ? getString(R.string.st_res_original, f.width + "×" + f.height)
                        : q + "p" + (q == 2160 ? " (4K)" : "");
            }
            resGroup = addGroup(videoBox, getString(R.string.st_resolution), labels, 0);
        }
        final RadioGroup lvlGroup = addGroup(videoBox, getString(R.string.st_quality),
                new String[]{getString(R.string.st_q_high), getString(R.string.st_q_mid),
                        getString(R.string.st_q_low)}, 1);

        boolean anyAudio = false;
        for (StudioClip v : videos) if (v.hasAudio) anyAudio = true;
        CheckBox keepBox = null;
        if (anyAudio) {
            keepBox = new CheckBox(this);
            keepBox.setText(R.string.st_keep_audio);
            keepBox.setTextColor(0xFFFFFFFF);
            keepBox.setChecked(true);
            keepBox.setPadding(dp(4), dp(8), 0, dp(8));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(12);
            box.addView(keepBox, lp);
        }

        final RadioGroup fmtF = fmtGroup;
        final RadioGroup resF = resGroup;
        final CheckBox keepF = keepBox;
        if (fmtF != null) {
            fmtF.setOnCheckedChangeListener((g, id) ->
                    videoBox.setVisibility(checkedIndex(g) == 0 ? View.VISIBLE : View.GONE));
        } else {
            videoBox.setVisibility(View.GONE);
        }

        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(R.string.st_export_title)
                .setView(sv)
                .setPositiveButton(R.string.st_export_go, (dlg, which) -> {
                    boolean audioOut = fmtF == null || checkedIndex(fmtF) == 1;
                    int shortSide = (!audioOut && resF != null) ? shorts.get(checkedIndex(resF)) : 0;
                    int level = checkedIndex(lvlGroup);
                    boolean keepAudio = keepF == null || keepF.isChecked();
                    beginExport(audioOut, shortSide, level, keepAudio);
                })
                .setNegativeButton(R.string.ed_cancel, null)
                .show();
    }

    // ================================================================== export: running it

    private void beginExport(final boolean audioOut, final int shortSide, final int level,
                             final boolean keepAudio) {
        if (exporting) return;
        final Runnable go = () -> startExport(audioOut, shortSide, level, keepAudio);
        // Android 9 and older: the public Simple folder needs the storage permission.
        if (MediaOutput.needsStoragePermission(this)) {
            pendingExport = go;
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE);
            return;
        }
        go.run();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code != REQ_STORAGE) return;
        if (MediaOutput.needsStoragePermission(this)) {
            Toast.makeText(this, R.string.rec_storage_denied, Toast.LENGTH_LONG).show();
        }
        Runnable go = pendingExport;
        pendingExport = null;
        if (go != null) go.run();
    }

    private static final class Plan {
        Composition composition;
        boolean audioOut;
        /** One clip, trimmed and/or muted only: keep its original encoding (fast, no quality loss). */
        boolean simple;
        int bitrate;
    }

    /** One clip of a sequence, placed at {@code startMs} on the exported timeline. */
    private static final class Piece {
        final EditedMediaItem item;
        final long startMs, lenMs;

        Piece(EditedMediaItem item, long startMs, long lenMs) {
            this.item = item;
            this.startMs = startMs;
            this.lenMs = lenMs;
        }
    }

    private void startExport(final boolean audioOut, final int shortSide, final int level,
                             final boolean keepAudio) {
        if (exporting) return;
        final ArrayList<StudioClip> vs = sorted(videos);
        final ArrayList<StudioClip> as = sorted(audios);
        final ArrayList<StudioClip> is = new ArrayList<>(stickers);

        if (!audioOut && vs.size() == 1 && as.isEmpty() && is.isEmpty() && shortSide == 0 && level != 2) {
            StudioClip v = vs.get(0);
            boolean trimmed = v.startMs > 50 || v.endMs < v.durationMs - 50;
            boolean soundChanged = v.hasAudio && (v.muted || !keepAudio);
            if (!trimmed && !soundChanged) {
                toast(R.string.ed_nothing);
                return;
            }
        }

        exporting = true;
        exportAudioOut = audioOut;
        setPlaying(false);
        progressBar.setProgress(0);
        progressText.setText(R.string.st_preparing);
        progressOverlay.setVisibility(View.VISIBLE);

        bg.execute(() -> {
            final Plan plan;
            try {
                plan = buildPlan(vs, as, is, audioOut, shortSide, level, keepAudio);
            } catch (Throwable t) {
                handler.post(() -> onExportDone(false));
                return;
            }
            handler.post(() -> {
                if (plan == null) {
                    exporting = false;
                    finishExportUi();
                    toast(R.string.st_no_audio);
                } else {
                    launchExport(plan);
                }
            });
        });
    }

    private static int[] outSize(StudioClip first, int shortSide) {
        int w = first.width, h = first.height;
        if (shortSide > 0) {
            float s = shortSide / (float) Math.min(w, h);
            w = Math.round(w * s);
            h = Math.round(h * s);
        }
        return new int[]{Math.max(2, w & ~1), Math.max(2, h & ~1)};
    }

    private static int bitrateFor(int w, int h, int level) {
        double bitsPerPixel = level == 0 ? 0.14 : level == 1 ? 0.09 : 0.05; // at 30 fps
        long br = Math.round(w * (double) h * 30 * bitsPerPixel);
        return (int) Math.max(600_000L, Math.min(br, 45_000_000L));
    }

    private static MediaItem mediaItemRange(Uri uri, long startMs, long endMs, long durationMs) {
        MediaItem.Builder mb = new MediaItem.Builder().setUri(uri);
        if (startMs > 50 || endMs < durationMs - 50) {
            mb.setClippingConfiguration(new MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(startMs)
                    .setEndPositionMs(endMs)
                    .build());
        }
        return mb.build();
    }

    /** A row of the timeline as a Media3 sequence; the empty time between clips becomes gaps. */
    private static EditedMediaItemSequence sequenceOf(List<Piece> pieces) {
        EditedMediaItemSequence.Builder b = new EditedMediaItemSequence.Builder();
        long cursor = 0;
        for (Piece p : pieces) {
            if (p.startMs > cursor + 10) b.addGap((p.startMs - cursor) * 1000L);
            b.addItem(p.item);
            cursor = p.startMs + p.lenMs;
        }
        return b.build();
    }

    /** Turns the timeline into a Media3 Composition. Runs off the main thread (decodes pictures). */
    private Plan buildPlan(List<StudioClip> vs, List<StudioClip> as, List<StudioClip> is,
                           boolean audioOut, int shortSide, int level, boolean keepAudio)
            throws Exception {
        Plan p = new Plan();
        p.audioOut = audioOut;

        // Video row: every clip for a video file; for an audio file only the clips that have sound.
        ArrayList<StudioClip> vUsed = new ArrayList<>();
        for (StudioClip v : vs) {
            if (!audioOut || (keepAudio && v.hasAudio && !v.muted)) vUsed.add(v);
        }
        if (vUsed.isEmpty() && as.isEmpty()) return null;

        // Time zero of the export is where its first clip starts: the empty time before it is cut.
        long off = vUsed.isEmpty() ? Long.MAX_VALUE : vUsed.get(0).tlStartMs;
        if ((audioOut || vUsed.isEmpty()) && !as.isEmpty()) off = Math.min(off, as.get(0).tlStartMs);

        StudioClip first = vs.isEmpty() ? null : vs.get(0);
        int[] out = first == null ? new int[]{1280, 720} : outSize(first, shortSide);
        boolean needSize = !audioOut && (vUsed.size() > 1 || shortSide > 0);

        long videoEnd = 0;
        for (StudioClip v : vUsed) videoEnd = Math.max(videoEnd, v.tlEndMs());
        long total = videoEnd - off;

        boolean hasGap = false, anyAudio = false, anyNoAudio = false;
        long cursor = 0;
        ArrayList<Piece> vp = new ArrayList<>();
        for (StudioClip v : vUsed) {
            long s = v.tlStartMs - off;
            if (s > cursor + 10) hasGap = true;
            cursor = s + v.lengthMs();
            boolean useAudio = keepAudio && v.hasAudio && !v.muted;
            EditedMediaItem.Builder eb = new EditedMediaItem.Builder(
                    mediaItemRange(v.uri, v.startMs, v.endMs, v.durationMs));
            if (audioOut) {
                eb.setRemoveVideo(true);
            } else {
                if (!useAudio) eb.setRemoveAudio(true);
                if (needSize) {
                    ArrayList<Effect> fx = new ArrayList<>();
                    fx.add(Presentation.createForWidthAndHeight(out[0], out[1],
                            Presentation.LAYOUT_SCALE_TO_FIT));
                    eb.setEffects(new Effects(Collections.<AudioProcessor>emptyList(), fx));
                }
            }
            if (useAudio) anyAudio = true;
            else anyNoAudio = true;
            vp.add(new Piece(eb.build(), s, v.lengthMs()));
        }

        // Audio row: extra sound never runs past the end of the video.
        ArrayList<Piece> ap = new ArrayList<>();
        for (StudioClip a : as) {
            long s = a.tlStartMs - off, srcStart = a.startMs, len = a.lengthMs();
            if (s < 0) { // starts before the export does: cut its beginning
                srcStart -= s;
                len += s;
                s = 0;
            }
            if (!audioOut && !vp.isEmpty()) {
                if (s >= total) continue;
                len = Math.min(len, total - s);
            }
            if (len < 100) continue;
            MediaItem mi = mediaItemRange(a.uri, srcStart, srcStart + len, a.durationMs);
            ap.add(new Piece(new EditedMediaItem.Builder(mi).setRemoveVideo(true).build(), s, len));
        }

        if (vp.isEmpty() && ap.isEmpty()) return null;

        EditedMediaItemSequence vSeq = vp.isEmpty() ? null : sequenceOf(vp);
        EditedMediaItemSequence aSeq = ap.isEmpty() ? null : sequenceOf(ap);
        Composition.Builder cb;
        if (vSeq != null && aSeq != null) cb = new Composition.Builder(ImmutableList.of(vSeq, aSeq));
        else cb = new Composition.Builder(ImmutableList.of(vSeq != null ? vSeq : aSeq));

        // Clips without sound (or muted) and gaps get silence, so the sound track has no holes.
        if (anyAudio && (anyNoAudio || hasGap)) cb.experimentalSetForceAudioTrack(true);

        // Effects on the whole video: one frame size (also for the black gaps), then the pictures.
        ArrayList<Effect> fx = new ArrayList<>();
        if (!audioOut && !vp.isEmpty() && (needSize || hasGap)) {
            fx.add(Presentation.createForWidthAndHeight(out[0], out[1], Presentation.LAYOUT_SCALE_TO_FIT));
        }
        if (!audioOut && !vp.isEmpty() && !is.isEmpty()) {
            ImmutableList.Builder<TextureOverlay> ob = new ImmutableList.Builder<>();
            for (StudioClip im : is) ob.add(StickerOverlay.create(this, im, out[0], off));
            fx.add(new OverlayEffect(ob.build()));
        }
        if (!fx.isEmpty()) cb.setEffects(new Effects(Collections.<AudioProcessor>emptyList(), fx));

        p.composition = cb.build();
        p.simple = !audioOut && vp.size() == 1 && ap.isEmpty() && is.isEmpty() && shortSide == 0
                && !hasGap && level != 2;
        p.bitrate = bitrateFor(out[0], out[1], level);
        return p;
    }

    private void launchExport(Plan p) {
        if (!exporting) return; // cancelled while preparing
        try {
            tmpFile = File.createTempFile("studio", p.audioOut ? ".m4a" : ".mp4", getCacheDir());
        } catch (Exception ex) {
            onExportDone(false);
            return;
        }

        Transformer.Builder tb = new Transformer.Builder(this)
                .addListener(new Transformer.Listener() {
                    @Override
                    public void onCompleted(Composition composition, ExportResult result) {
                        onExportDone(true);
                    }

                    @Override
                    public void onError(Composition composition, ExportResult result,
                                        ExportException ex) {
                        onExportDone(false);
                    }
                });
        if (p.audioOut) {
            tb.setAudioMimeType(MimeTypes.AUDIO_AAC);
        } else if (p.simple) {
            tb.experimentalSetTrimOptimizationEnabled(true);
        } else {
            tb.setVideoMimeType(MimeTypes.VIDEO_H264);
            tb.setAudioMimeType(MimeTypes.AUDIO_AAC);
            tb.setEncoderFactory(new DefaultEncoderFactory.Builder(this)
                    .setRequestedVideoEncoderSettings(new VideoEncoderSettings.Builder()
                            .setBitrate(p.bitrate)
                            .build())
                    .setEnableFallback(true)
                    .build());
        }
        transformer = tb.build();

        progressText.setText(R.string.ed_exporting);
        try {
            transformer.start(p.composition, tmpFile.getAbsolutePath());
            handler.postDelayed(progressPoll, 250);
        } catch (Throwable t) {
            onExportDone(false);
        }
    }

    private void cancelExport() {
        if (exporting) {
            exporting = false;
            if (transformer != null) {
                try {
                    transformer.cancel();
                } catch (Throwable ignored) {
                }
            }
        }
        finishExportUi();
        deleteTmp();
    }

    private void onExportDone(boolean ok) {
        if (!exporting) return; // cancelled
        exporting = false;
        finishExportUi();
        if (!ok || tmpFile == null || !tmpFile.exists() || tmpFile.length() == 0) {
            deleteTmp();
            toast(R.string.ed_error);
            return;
        }
        progressOverlay.setVisibility(View.VISIBLE);
        progressText.setText(R.string.rec_saving);
        final boolean audioOnly = exportAudioOut;
        final File src = tmpFile;
        final String name = "Studio_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                .format(new Date()) + (audioOnly ? ".m4a" : ".mp4");
        new Thread(() -> {
            MediaOutput out = null;
            boolean saved = false;
            try {
                out = MediaOutput.create(this, name, audioOnly ? "audio/mp4" : "video/mp4", audioOnly);
                out.copyFrom(src);
                saved = true;
            } catch (Throwable t) {
                saved = false;
            } finally {
                if (out != null) out.finish(saved);
                //noinspection ResultOfMethodCallIgnored
                src.delete();
            }
            final MediaOutput result = saved ? out : null;
            handler.post(() -> {
                progressOverlay.setVisibility(View.GONE);
                if (result == null) {
                    toast(R.string.ed_error);
                } else {
                    showDone(result);
                }
            });
        }).start();
    }

    private void finishExportUi() {
        handler.removeCallbacks(progressPoll);
        progressOverlay.setVisibility(View.GONE);
    }

    private void deleteTmp() {
        if (tmpFile != null) {
            //noinspection ResultOfMethodCallIgnored
            tmpFile.delete();
            tmpFile = null;
        }
    }

    private void showDone(final MediaOutput out) {
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(R.string.ed_done)
                .setMessage(getString(R.string.ed_done_msg_path, out.displayPath()))
                .setPositiveButton(R.string.ed_play, (d, w) -> {
                    ArrayList<Uri> list = new ArrayList<>();
                    list.add(out.uri);
                    Intent play = new Intent(this,
                            out.audio ? MusicPlayerActivity.class : VideoPlayerActivity.class);
                    play.putParcelableArrayListExtra(MediaUtils.EXTRA_URIS, list);
                    startActivity(play);
                })
                .setNegativeButton(R.string.ed_close, null)
                .show();
    }

    // ================================================================== lifecycle

    @Override
    protected void onStart() {
        super.onStart();
        lastTick = SystemClock.elapsedRealtime();
        handler.post(ticker);
    }

    @Override
    protected void onStop() {
        handler.removeCallbacks(ticker);
        if (playing) setPlaying(false);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (exporting && transformer != null) {
            exporting = false;
            try {
                transformer.cancel();
            } catch (Throwable ignored) {
            }
        }
        deleteTmp();
        if (vPlayer != null) {
            vPlayer.release();
            vPlayer = null;
        }
        if (aPlayer != null) {
            aPlayer.release();
            aPlayer = null;
        }
        bg.shutdown();
        super.onDestroy();
    }
}
