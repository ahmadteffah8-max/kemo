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
import android.view.Gravity;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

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
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Montage studio: several video clips and audio clips (each one trimmed), pictures / GIFs placed over the
 * video, then one export where the resolution (e.g. 4K to 1080p) and the file size can be chosen.
 */
public class StudioActivity extends Activity {

    private static final int REQ_VIDEO = 11, REQ_AUDIO = 12, REQ_IMAGE = 13, REQ_STORAGE = 14;
    private static final int TAB_VIDEO = 0, TAB_AUDIO = 1, TAB_IMAGE = 2;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService bg = Executors.newSingleThreadExecutor();

    private final ArrayList<StudioClip> videos = new ArrayList<>();
    private final ArrayList<StudioClip> audios = new ArrayList<>();
    private final ArrayList<StudioClip> images = new ArrayList<>();
    private final int[] sel = {-1, -1, -1};
    private int tab = TAB_VIDEO;

    // preview
    private ExoPlayer player;
    private StudioClip previewClip;
    private StudioClip trimClip;
    private int playW, playH;

    // views
    private AspectFrameLayout previewFrame;
    private TextureView textureView;
    private StickerLayerView stickerLayer;
    private TrimBarView trimBar;
    private ImageButton playBtn;
    private TextView timeText, emptyText, progressText;
    private TextView exportBtn;
    private final TextView[] tabViews = new TextView[3];
    private LinearLayout chipRow;
    private View overlayPanel, progressOverlay;
    private SeekBar seekSize, seekAlpha, seekFrom, seekTo;
    private TextView valSize, valAlpha, valFrom, valTo;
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
            handler.postDelayed(this, 40);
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
        trimBar = findViewById(R.id.trimBar);
        playBtn = findViewById(R.id.playBtn);
        timeText = findViewById(R.id.timeText);
        emptyText = findViewById(R.id.emptyText);
        exportBtn = findViewById(R.id.exportBtn);
        tabViews[TAB_VIDEO] = findViewById(R.id.tabVideo);
        tabViews[TAB_AUDIO] = findViewById(R.id.tabAudio);
        tabViews[TAB_IMAGE] = findViewById(R.id.tabImage);
        chipRow = findViewById(R.id.chipRow);
        overlayPanel = findViewById(R.id.overlayPanel);
        seekSize = findViewById(R.id.seekSize);
        seekAlpha = findViewById(R.id.seekAlpha);
        seekFrom = findViewById(R.id.seekFrom);
        seekTo = findViewById(R.id.seekTo);
        valSize = findViewById(R.id.valSize);
        valAlpha = findViewById(R.id.valAlpha);
        valFrom = findViewById(R.id.valFrom);
        valTo = findViewById(R.id.valTo);
        progressOverlay = findViewById(R.id.progressOverlay);
        progressText = findViewById(R.id.progressText);
        progressBar = findViewById(R.id.progressBar);

        findViewById(R.id.backBtn).setOnClickListener(v -> finish());
        exportBtn.setOnClickListener(v -> showExportDialog());
        playBtn.setOnClickListener(v -> togglePlay());
        findViewById(R.id.zoomIn).setOnClickListener(v -> trimBar.zoomBy(1.8f));
        findViewById(R.id.zoomOut).setOnClickListener(v -> trimBar.zoomBy(1 / 1.8f));
        findViewById(R.id.cancelBtn).setOnClickListener(v -> cancelExport());
        findViewById(R.id.addBtn).setOnClickListener(v -> addToTab());
        findViewById(R.id.leftBtn).setOnClickListener(v -> moveSelected(-1));
        findViewById(R.id.rightBtn).setOnClickListener(v -> moveSelected(1));
        findViewById(R.id.deleteBtn).setOnClickListener(v -> deleteSelected());
        for (int i = 0; i < tabViews.length; i++) {
            final int t = i;
            tabViews[i].setOnClickListener(v -> switchTab(t));
        }

        trimBar.setListener(new TrimBarView.Listener() {
            @Override
            public void onSeek(long ms) {
                if (player != null && previewClip == trimClip) player.seekTo(ms);
            }

            @Override
            public void onHandleDragging(boolean isStart, long ms) {
                if (player == null || previewClip != trimClip) return;
                player.pause();
                player.seekTo(ms);
            }

            @Override
            public void onRangeChanged(long s, long e) {
                StudioClip c = trimClip;
                if (c == null) return;
                c.startMs = s;
                c.endMs = e;
                updateChipLabel(c);
            }
        });
        stickerLayer.setListener(clip -> bindOverlayPanel(clip));
        textureView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || b - t != ob - ot) applyPreviewTransform();
        });

        seekSize.setOnSeekBarChangeListener(new Seek() {
            @Override
            void changed(int p) {
                StudioClip c = selectedClip();
                if (c == null || c.kind != StudioClip.IMAGE) return;
                c.size = 0.05f + p / 100f * 0.95f;
                valSize.setText(pct(c.size));
                stickerLayer.invalidate();
            }
        });
        seekAlpha.setOnSeekBarChangeListener(new Seek() {
            @Override
            void changed(int p) {
                StudioClip c = selectedClip();
                if (c == null || c.kind != StudioClip.IMAGE) return;
                c.alpha = Math.max(0.05f, p / 100f);
                valAlpha.setText(pct(c.alpha));
                stickerLayer.invalidate();
            }
        });
        seekFrom.setOnSeekBarChangeListener(new Seek() {
            @Override
            void changed(int p) {
                StudioClip c = selectedClip();
                if (c == null || c.kind != StudioClip.IMAGE) return;
                long total = Math.max(1000, totalVideoMs());
                long from = Math.round(p / 1000.0 * total);
                long to = c.showToMs < 0 ? total : c.showToMs;
                if (from > to - 300) {
                    from = Math.max(0, to - 300);
                    seekFrom.setProgress((int) Math.round(from * 1000.0 / total));
                }
                c.showFromMs = from;
                valFrom.setText(fmt(from));
            }
        });
        seekTo.setOnSeekBarChangeListener(new Seek() {
            @Override
            void changed(int p) {
                StudioClip c = selectedClip();
                if (c == null || c.kind != StudioClip.IMAGE) return;
                long total = Math.max(1000, totalVideoMs());
                long to = Math.round(p / 1000.0 * total);
                if (to < c.showFromMs + 300) {
                    to = Math.min(total, c.showFromMs + 300);
                    seekTo.setProgress((int) Math.round(to * 1000.0 / total));
                }
                c.showToMs = to >= total ? -1 : to;
                valTo.setText(fmt(to));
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
        return MediaUtils.formatTime(ms) + "." + ((ms % 1000) / 100);
    }

    // ================================================================== project state

    private ArrayList<StudioClip> list(int t) {
        return t == TAB_VIDEO ? videos : t == TAB_AUDIO ? audios : images;
    }

    private StudioClip selectedClip() {
        ArrayList<StudioClip> l = list(tab);
        int i = sel[tab];
        return i >= 0 && i < l.size() ? l.get(i) : null;
    }

    private long totalVideoMs() {
        long t = 0;
        for (StudioClip v : videos) t += v.keptMs();
        return t;
    }

    private void switchTab(int t) {
        if (t == tab) return;
        tab = t;
        refreshAll();
    }

    private void refreshAll() {
        updateTabs();
        refreshChips();
        updateFrameAspect();
        emptyText.setVisibility(videos.isEmpty() && audios.isEmpty() && images.isEmpty()
                ? View.VISIBLE : View.GONE);
        previewFrame.setVisibility(videos.isEmpty() ? View.INVISIBLE : View.VISIBLE);
        stickerLayer.setStickers(images);
        applySelection();
    }

    private void updateTabs() {
        int[] names = {R.string.st_tab_video, R.string.st_tab_audio, R.string.st_tab_image};
        for (int i = 0; i < tabViews.length; i++) {
            TextView t = tabViews[i];
            t.setText(getString(names[i]) + " (" + list(i).size() + ")");
            t.setSelected(i == tab);
            t.setTextColor(i == tab ? 0xFF000000 : 0xFFFFFFFF);
        }
    }

    /** The exported video has the shape of the first clip; the preview frame follows it. */
    private void updateFrameAspect() {
        if (!videos.isEmpty()) {
            StudioClip f = videos.get(0);
            if (f.width > 0 && f.height > 0) previewFrame.setAspect((float) f.width / f.height);
        }
    }

    private void select(int t, int idx) {
        tab = t;
        sel[t] = idx;
        updateTabs();
        refreshChips();
        applySelection();
    }

    private void applySelection() {
        StudioClip c = selectedClip();
        boolean image = tab == TAB_IMAGE;
        trimBar.setVisibility(image ? View.GONE : View.VISIBLE);
        overlayPanel.setVisibility(image && c != null ? View.VISIBLE : View.GONE);
        stickerLayer.setSelectedClip(image ? c : null);

        if (image) {
            if (c != null) bindOverlayPanel(c);
            // pictures are placed over a video: make sure a video is what the preview shows
            if ((previewClip == null || previewClip.kind != StudioClip.VIDEO) && !videos.isEmpty()) {
                startPreview(videos.get(0));
            }
            return;
        }
        if (c == null) {
            trimClip = null;
            trimBar.clear();
            return;
        }
        if (trimClip != c) {
            trimClip = c;
            trimBar.setSource(c.uri, c.durationMs,
                    c.kind == StudioClip.VIDEO && c.height > 0 ? (float) c.width / c.height : 1.6f);
            trimBar.setRange(c.startMs, c.endMs);
        }
        startPreview(c);
    }

    // ================================================================== chips (clips of the current tab)

    private void refreshChips() {
        chipRow.removeAllViews();
        ArrayList<StudioClip> l = list(tab);
        for (int i = 0; i < l.size(); i++) chipRow.addView(makeChip(l.get(i), i, i == sel[tab]));
    }

    private View makeChip(final StudioClip c, final int index, boolean selected) {
        FrameLayout f = new FrameLayout(this);
        f.setBackgroundResource(R.drawable.bg_clip);
        f.setSelected(selected);
        f.setPadding(dp(2), dp(2), dp(2), dp(2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(88), dp(60));
        lp.setMargins(dp(4), 0, dp(4), 0);

        ImageView iv = new ImageView(this);
        if (c.kind == StudioClip.AUDIO) {
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setPadding(dp(14), dp(10), dp(14), dp(14));
            iv.setImageResource(R.drawable.ic_music_note);
        } else {
            iv.setScaleType(c.kind == StudioClip.IMAGE ? ImageView.ScaleType.FIT_CENTER
                    : ImageView.ScaleType.CENTER_CROP);
            if (c.kind == StudioClip.IMAGE) iv.setPadding(dp(4), dp(4), dp(4), dp(10));
            if (c.thumb != null) iv.setImageBitmap(c.thumb);
        }
        f.addView(iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        TextView label = new TextView(this);
        label.setTextColor(0xFFFFFFFF);
        label.setTextSize(11);
        label.setBackgroundColor(0x99000000);
        label.setPadding(dp(4), 0, dp(4), 0);
        label.setText(chipLabel(c));
        FrameLayout.LayoutParams ll = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.END);
        f.addView(label, ll);
        f.setTag(label);

        f.setOnClickListener(v -> select(tab, index));
        f.setLayoutParams(lp);
        return f;
    }

    private static String chipLabel(StudioClip c) {
        if (c.kind == StudioClip.IMAGE) return c.gif ? "GIF" : "IMG";
        return MediaUtils.formatTime(c.keptMs());
    }

    private void updateChipLabel(StudioClip c) {
        int i = list(tab).indexOf(c);
        if (i < 0 || i >= chipRow.getChildCount()) return;
        Object tag = chipRow.getChildAt(i).getTag();
        if (tag instanceof TextView) ((TextView) tag).setText(chipLabel(c));
    }

    // ================================================================== adding / ordering / deleting

    private void addToTab() {
        if (exporting) return;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        int req;
        if (tab == TAB_VIDEO) {
            i.setType("video/*");
            req = REQ_VIDEO;
        } else if (tab == TAB_AUDIO) {
            // a video can also be used as a source of sound
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES,
                    new String[]{"audio/*", "video/*", "application/ogg", "application/x-ogg"});
            req = REQ_AUDIO;
        } else {
            if (videos.isEmpty()) {
                toast(R.string.st_add_video_first);
                return;
            }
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

        int t = req == REQ_VIDEO ? TAB_VIDEO : req == REQ_AUDIO ? TAB_AUDIO : TAB_IMAGE;
        int added = 0, failed = 0;
        for (Uri u : picked) {
            try {
                getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Throwable ignored) {
                // not every provider allows it; the file stays readable while the app is open
            }
            StudioClip c = t == TAB_VIDEO ? makeVideoClip(u) : t == TAB_AUDIO ? makeAudioClip(u)
                    : makeImageClip(u);
            if (c == null) {
                failed++;
                continue;
            }
            list(t).add(c);
            sel[t] = list(t).size() - 1;
            added++;
            if (c.kind == StudioClip.VIDEO) loadVideoThumb(c);
        }
        if (failed > 0) toast(R.string.unsupported_file);
        if (added > 0) {
            tab = t;
            refreshAll();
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
                if (tab == TAB_VIDEO) refreshChips();
            });
        });
    }

    private void moveSelected(int dir) {
        ArrayList<StudioClip> l = list(tab);
        int i = sel[tab], j = i + dir;
        if (i < 0 || i >= l.size() || j < 0 || j >= l.size()) return;
        Collections.swap(l, i, j);
        sel[tab] = j;
        refreshAll();
    }

    private void deleteSelected() {
        if (exporting) return;
        ArrayList<StudioClip> l = list(tab);
        int i = sel[tab];
        if (i < 0 || i >= l.size()) return;
        StudioClip removed = l.remove(i);
        if (removed == previewClip) stopPreview();
        if (removed == trimClip) {
            trimClip = null;
            trimBar.clear();
        }
        sel[tab] = l.isEmpty() ? -1 : Math.min(i, l.size() - 1);
        refreshAll();
    }

    // ================================================================== picture / GIF panel

    private void bindOverlayPanel(StudioClip c) {
        if (c == null || c.kind != StudioClip.IMAGE) return;
        long total = Math.max(1000, totalVideoMs());
        long to = c.showToMs < 0 ? total : Math.min(c.showToMs, total);
        long from = Math.min(c.showFromMs, Math.max(0, to - 300));
        seekSize.setProgress(Math.round((c.size - 0.05f) / 0.95f * 100f));
        seekAlpha.setProgress(Math.round(c.alpha * 100f));
        seekFrom.setProgress((int) Math.round(from * 1000.0 / total));
        seekTo.setProgress((int) Math.round(to * 1000.0 / total));
        valSize.setText(pct(c.size));
        valAlpha.setText(pct(c.alpha));
        valFrom.setText(fmt(from));
        valTo.setText(fmt(to));
    }

    // ================================================================== preview

    private void ensurePlayer() {
        if (player != null) return;
        player = MediaUtils.newPlayer(this, true);
        player.setVideoTextureView(textureView);
        player.addListener(new Player.Listener() {
            @Override
            public void onVideoSizeChanged(VideoSize size) {
                playW = size.width;
                playH = size.height;
                applyPreviewTransform();
            }

            @Override
            public void onIsPlayingChanged(boolean playing) {
                playBtn.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
            }

            @Override
            public void onPlayerError(PlaybackException error) {
                Toast.makeText(StudioActivity.this, R.string.play_error, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void startPreview(StudioClip c) {
        if (c == null || c.kind == StudioClip.IMAGE) return;
        if (previewClip == c && player != null) return;
        ensurePlayer();
        previewClip = c;
        playW = 0;
        playH = 0;
        player.setMediaItem(MediaItem.fromUri(c.uri));
        player.prepare();
        player.seekTo(c.startMs);
        player.play();
    }

    private void stopPreview() {
        previewClip = null;
        if (player != null) {
            player.stop();
            player.clearMediaItems();
        }
        playBtn.setImageResource(R.drawable.ic_play);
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

    private void togglePlay() {
        if (player == null || previewClip == null) return;
        if (player.isPlaying()) {
            player.pause();
        } else {
            long pos = player.getCurrentPosition();
            if (pos < previewClip.startMs || pos >= previewClip.endMs - 80) {
                player.seekTo(previewClip.startMs);
            }
            player.play();
        }
    }

    /** Keeps playback inside the kept range of the clip and moves the playhead. */
    private void tick() {
        if (player == null || previewClip == null || exporting) return;
        StudioClip c = previewClip;
        long pos = player.getCurrentPosition();
        if (player.isPlaying()) {
            if (pos >= c.endMs) {
                player.pause();
                player.seekTo(c.endMs);
                pos = c.endMs;
            } else if (pos < c.startMs - 200) {
                player.seekTo(c.startMs);
            }
        }
        if (c == trimClip) trimBar.setPlayhead(pos);
        timeText.setText(fmt(pos) + " / " + fmt(c.durationMs));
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
            StudioClip f = videos.get(0);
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

    private void startExport(final boolean audioOut, final int shortSide, final int level,
                             final boolean keepAudio) {
        if (exporting) return;
        final ArrayList<StudioClip> vs = new ArrayList<>(videos);
        final ArrayList<StudioClip> as = new ArrayList<>(audios);
        final ArrayList<StudioClip> is = new ArrayList<>(images);

        if (!audioOut && vs.size() == 1 && as.isEmpty() && is.isEmpty() && shortSide == 0) {
            StudioClip v = vs.get(0);
            boolean trimmed = v.startMs > 50 || v.endMs < v.durationMs - 50;
            if (!trimmed && keepAudio) {
                toast(R.string.ed_nothing);
                return;
            }
        }

        exporting = true;
        exportAudioOut = audioOut;
        if (player != null) player.pause();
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

    private static MediaItem mediaItemOf(StudioClip c, long endMs) {
        MediaItem.Builder mb = new MediaItem.Builder().setUri(c.uri);
        boolean trimmed = c.startMs > 50 || endMs < c.durationMs - 50;
        if (trimmed) {
            mb.setClippingConfiguration(new MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(c.startMs)
                    .setEndPositionMs(endMs)
                    .build());
        }
        return mb.build();
    }

    private static EditedMediaItemSequence seqOf(List<EditedMediaItem> items) {
        EditedMediaItem[] rest = items.subList(1, items.size()).toArray(new EditedMediaItem[0]);
        return new EditedMediaItemSequence(items.get(0), rest);
    }

    /** Turns the project into a Media3 Composition. Runs off the main thread (decodes pictures). */
    private Plan buildPlan(List<StudioClip> vs, List<StudioClip> as, List<StudioClip> is,
                           boolean audioOut, int shortSide, int level, boolean keepAudio)
            throws Exception {
        Plan p = new Plan();
        p.audioOut = audioOut;

        // The videos' own sound is kept only when every clip has some (a sequence can't mix both).
        boolean allHaveAudio = true;
        for (StudioClip v : vs) if (!v.hasAudio) allHaveAudio = false;
        boolean useVideoAudio = keepAudio && allHaveAudio;

        int[] out = vs.isEmpty() ? new int[]{1280, 720} : outSize(vs.get(0), shortSide);
        boolean needSize = !audioOut && (vs.size() > 1 || shortSide > 0);

        ArrayList<EditedMediaItem> vItems = new ArrayList<>();
        long videoTotal = 0;
        for (StudioClip v : vs) {
            if (audioOut && !(keepAudio && v.hasAudio)) continue;
            EditedMediaItem.Builder eb = new EditedMediaItem.Builder(mediaItemOf(v, v.endMs));
            if (audioOut) {
                eb.setRemoveVideo(true);
            } else {
                if (!useVideoAudio) eb.setRemoveAudio(true);
                if (needSize) {
                    eb.setEffects(new Effects(Collections.<AudioProcessor>emptyList(),
                            Collections.<Effect>singletonList(Presentation.createForWidthAndHeight(
                                    out[0], out[1], Presentation.LAYOUT_SCALE_TO_FIT))));
                }
            }
            vItems.add(eb.build());
            videoTotal += v.keptMs();
        }

        // Extra sound never runs past the end of the video.
        ArrayList<EditedMediaItem> aItems = new ArrayList<>();
        long remaining = audioOut ? Long.MAX_VALUE : videoTotal;
        for (StudioClip a : as) {
            if (remaining <= 0) break;
            long end = a.endMs;
            if (end - a.startMs > remaining) end = a.startMs + remaining;
            aItems.add(new EditedMediaItem.Builder(mediaItemOf(a, end)).setRemoveVideo(true).build());
            remaining -= end - a.startMs;
        }

        if (vItems.isEmpty() && aItems.isEmpty()) return null;

        Composition.Builder cb;
        if (!vItems.isEmpty() && !aItems.isEmpty()) {
            cb = new Composition.Builder(seqOf(vItems), seqOf(aItems));
        } else {
            cb = new Composition.Builder(seqOf(vItems.isEmpty() ? aItems : vItems));
        }

        if (!audioOut && !is.isEmpty() && !vItems.isEmpty()) {
            ImmutableList.Builder<TextureOverlay> ob = new ImmutableList.Builder<>();
            for (StudioClip im : is) ob.add(StickerOverlay.create(this, im, out[0]));
            cb.setEffects(new Effects(Collections.<AudioProcessor>emptyList(),
                    Collections.<Effect>singletonList(new OverlayEffect(ob.build()))));
        }

        p.composition = cb.build();
        p.simple = !audioOut && vs.size() == 1 && as.isEmpty() && is.isEmpty() && shortSide == 0;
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
        handler.post(ticker);
    }

    @Override
    protected void onStop() {
        handler.removeCallbacks(ticker);
        if (player != null) player.pause();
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
        if (player != null) {
            player.release();
            player = null;
        }
        trimBar.release();
        bg.shutdown();
        super.onDestroy();
    }
}
