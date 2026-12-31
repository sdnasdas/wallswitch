package io.github.sdnasdas.wallswitch;

import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadataRetriever;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.Log;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.OptIn;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.core.content.IntentCompat;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.SeekParameters;
import androidx.media3.transformer.Codec;
import androidx.media3.transformer.Composition;
import androidx.media3.transformer.DefaultEncoderFactory;
import androidx.media3.transformer.EditedMediaItem;
import androidx.media3.transformer.EditedMediaItemSequence;
import androidx.media3.transformer.ExportException;
import androidx.media3.transformer.ExportResult;
import androidx.media3.transformer.Transformer;
import androidx.media3.ui.PlayerView;

import com.google.android.material.slider.RangeSlider;
import com.google.android.material.slider.Slider;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

@OptIn(markerClass = UnstableApi.class)
public final class VideoTrimActivity extends AppCompatActivity {
    private static final String TAG = "VideoTrimActivity";
    /**
     * 独立「视频转 Live」的输入：相册/文件选择器给的视频 Uri。
     * 带着它这一页就是「裁完存相册」，不带着它仍是导入壁纸那条（源在收件箱、成品交回编辑页取景）。
     */
    public static final String EXTRA_SOURCE_URI = "video_source_uri";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(() -> {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
        r.run();
    }, "video-live-files"));
    private final List<Bitmap> thumbnails = new ArrayList<>();
    private PlayerView playerView;
    private ImageView coverImage;
    private RangeSlider rangeSlider;
    private Slider coverSlider;
    private TextView rangeLabel;
    private TextView coverLabel;
    private TextView status;
    private View busy;
    private TextView confirm;
    private TextView play;
    private View coverMarker;
    private LinearLayout thumbnailStrip;
    private ExoPlayer player;
    private Transformer transformer;
    private VideoSelection selection;
    private VideoFrameTimes frameTimes;
    private long selectedCoverUs = -1;
    private Bitmap coverBitmap;
    /** 常驻封面提帧器：只开一次容器，拖动中才能跟上手指；仅 worker 线程使用。 */
    private MediaMetadataRetriever coverRetriever;
    private File source;
    private File scratch;
    private File pendingLive;
    private String inboxId;
    private Uri sourceUri;
    private boolean toAlbum;
    private String albumName;
    private Bundle restored;
    private boolean binding;
    private volatile boolean exporting;
    private boolean previewing;
    private boolean started;
    private boolean handedOff;
    private volatile boolean closed;
    /** 拖动中最新的封面位置，单槽位只记最新；-1 表示没有待解的请求。 */
    private final AtomicLong pendingCoverUs = new AtomicLong(-1);
    /** 是否已有提帧任务在排队消化 pendingCoverUs。 */
    private final AtomicBoolean coverScheduled = new AtomicBoolean(false);

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_video_trim);
        InsetsHelper.apply(this, R.id.video_trim_root);
        restored = state;
        sourceUri = IntentCompat.getParcelableExtra(getIntent(), EXTRA_SOURCE_URI, Uri.class);
        toAlbum = sourceUri != null;
        inboxId = getIntent().getStringExtra(EditActivity.EXTRA_INBOX_ID);
        if (!toAlbum && inboxId == null) {
            finish();
            return;
        }
        try {
            scratch = Files.createTempDirectory(getCacheDir().toPath(), "video-live-").toFile();
        } catch (IOException e) {
            Toast.makeText(this, getString(R.string.video_trim_failed, e.getMessage()), Toast.LENGTH_LONG).show();
            leave();
            return;
        }
        if (toAlbum) {
            source = new File(scratch, "input");
        } else {
            source = WallpaperStore.getInboxFile(this, inboxId);
        }
        Toolbar toolbar = findViewById(R.id.video_trim_toolbar);
        toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material);
        toolbar.getNavigationIcon().mutate().setTint(getColor(R.color.text_secondary));
        toolbar.setNavigationContentDescription(R.string.cancel);
        toolbar.setNavigationOnClickListener(v -> leave());
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() { leave(); }
        });
        playerView = findViewById(R.id.video_trim_player);
        coverImage = findViewById(R.id.video_trim_cover_image);
        rangeSlider = findViewById(R.id.video_trim_range_slider);
        coverSlider = findViewById(R.id.video_trim_cover_slider);
        rangeLabel = findViewById(R.id.video_trim_range_label);
        coverLabel = findViewById(R.id.video_trim_cover_label);
        status = findViewById(R.id.video_trim_status);
        busy = findViewById(R.id.video_trim_busy);
        confirm = findViewById(R.id.video_trim_confirm);
        play = findViewById(R.id.video_trim_play);
        coverMarker = findViewById(R.id.video_trim_cover_marker);
        thumbnailStrip = findViewById(R.id.video_trim_thumbnails);
        GradientDrawable window = new GradientDrawable();
        window.setColor(0x221e88e5);
        window.setCornerRadius(4 * getResources().getDisplayMetrics().density);
        window.setStroke(Math.max(1, Math.round(2 * getResources().getDisplayMetrics().density)),
                getColor(R.color.brand));
        findViewById(R.id.video_trim_range_window).setBackground(window);
        adaptLayout();
        rangeSlider.addOnChangeListener((slider, value, fromUser) -> {
            if (binding || !fromUser || selection == null) {
                return;
            }
            stopPreview();
            long time = Math.round(value * selection.durationMs());
            if (value == slider.getValues().get(0)) {
                selection.setStart(time);
            } else {
                selection.setEnd(time);
            }
            bindSelection();
            requestCover();
        });
        coverSlider.addOnChangeListener((slider, value, fromUser) -> {
            if (binding || !fromUser || selection == null) {
                return;
            }
            stopPreview();
            selection.setCover(selection.startMs()
                    + Math.round(value * (selection.endMs() - selection.startMs() - 1)));
            bindSelection();
            requestCover();
        });
        rangeSlider.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> positionTimeline());
        findViewById(R.id.video_trim_cancel).setOnClickListener(v -> leave());
        play.setOnClickListener(v -> togglePreview());
        confirm.setOnClickListener(v -> generateLive());
        if (toAlbum) {
            applyAlbumMode();
            worker.execute(this::copySourceAndRead);
        } else {
            worker.execute(this::readVideo);
        }
    }

    /**
     * 「裁完存相册」那一档的文案：产出不回编辑页取景，生成按钮和提示语用保存的说法
     * （布局里写死的是壁纸档那套）。片段上限已放开，两档的时长文案一致，不用再换。
     */
    private void applyAlbumMode() {
        confirm.setText(R.string.video_trim_confirm_save);
    }

    /** 相册那一档的起手：先把选中的视频整份复制进缓存再读。 */
    private void copySourceAndRead() {
        try (InputStream in = getContentResolver().openInputStream(sourceUri)) {
            if (in == null) {
                throw new IOException("打不开选中的视频");
            }
            // 扩展名无所谓：抽取、播放、重编码三处都靠内容嗅探，不认文件名
            Files.copy(in, source.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception | OutOfMemoryError e) {
            handler.post(() -> showFailure(e));
            return;
        }
        readVideo();
    }

    /** 退出这一页：壁纸那一档要顺手把收件箱那份待编辑文件删掉，相册那一档只删缓存。 */
    private void leave() {
        closed = true;
        if (inboxId != null) {
            WallpaperStore.cancelImport(this, inboxId);
        }
        finish();
    }

    private void adaptLayout() {
        if (getResources().getConfiguration().orientation != Configuration.ORIENTATION_LANDSCAPE) {
            return;
        }
        LinearLayout body = findViewById(R.id.video_trim_body);
        body.setOrientation(LinearLayout.HORIZONTAL);
        findViewById(R.id.video_trim_preview).setLayoutParams(
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1));
        findViewById(R.id.video_trim_panel).setLayoutParams(
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1));
    }

    private void readVideo() {
        List<Bitmap> frames = new ArrayList<>();
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            normalizeSource();
            retriever.setDataSource(source.getAbsolutePath());
            if (!"yes".equals(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))) {
                throw new IOException("文件中没有视频轨");
            }
            long duration = Long.parseLong(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
            VideoSelection initial = new VideoSelection(duration);
            VideoFrameTimes timestamps = readFrameTimes();
            if (restored != null) {
                initial.setEnd(restored.getLong("end", initial.endMs()));
                initial.setStart(restored.getLong("start", initial.startMs()));
                initial.setCover(restored.getLong("cover", initial.coverMs()));
            }
            for (int i = 0; i < 8 && !closed; i++) {
                // 取不到就少放一张：整批放弃会让这一页直接失败，比缺一张缩略图难受得多
                Bitmap frame = frameAtUsOrNull(retriever, (duration - 1) * 1000 * i / 7, 160);
                if (frame != null) {
                    frames.add(frame);
                }
            }
            handler.post(() -> {
                if (closed) {
                    recycle(frames);
                    return;
                }
                selection = initial;
                frameTimes = timestamps;
                thumbnails.addAll(frames);
                for (Bitmap bitmap : frames) {
                    ImageView image = new ImageView(this);
                    image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    image.setImageBitmap(bitmap);
                    image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                    thumbnailStrip.addView(image, new LinearLayout.LayoutParams(0,
                            LinearLayout.LayoutParams.MATCH_PARENT, 1));
                }
                bindSelection();
                setExporting(false);
                if (started) {
                    createPlayer();
                }
                requestCover();
            });
        } catch (Exception | OutOfMemoryError e) {
            recycle(frames);
            handler.post(() -> showFailure(e));
        } finally {
            closeRetriever(retriever);
        }
    }

    private VideoFrameTimes readFrameTimes() throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(source.getAbsolutePath());
            int track = -1;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                String mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")) {
                    track = i;
                    break;
                }
            }
            if (track < 0) {
                throw new IOException("文件中没有视频轨");
            }
            extractor.selectTrack(track);
            List<Long> times = new ArrayList<>();
            long time;
            while (!closed && (time = extractor.getSampleTime()) != -1) {
                if (time >= 0) {
                    times.add(time);
                }
                extractor.advance();
            }
            long[] values = new long[times.size()];
            for (int i = 0; i < values.length; i++) {
                values[i] = times.get(i);
            }
            return new VideoFrameTimes(values);
        } finally {
            extractor.release();
        }
    }

    /**
     * 读视频之前，先把这个副本里的剪辑列表（elst）归零。
     *
     * <p>有些厂商转出来的 mp4 会在**视频轨**上写一条「从媒体第 N 秒开始播、播 M 秒」的
     * 编辑列表，而媒体本身没有那么多余量 —— 越出媒体末尾的那段根本没有素材。
     * Android 的 MP4 解析器（平台的 MediaExtractor / MediaMetadataRetriever、media3 的
     * Mp4Extractor）默认**认这份编辑列表**，于是能解出的画面比 mvhd 声称的整段短；
     * 后面按整段时长去取帧就会取到媒体之外，{@code getScaledFrameAtTime} 返回 null，
     * 导入直接失败（真样本：媒体 12.4s，elst 写「从第 6 秒播 12.4 秒」，实际只有 6.4s 画面）。
     *
     * <p>归零只改 4 字节、不动 box 长度，文件仍是合法 mp4；改完平台解析器、取帧器和
     * media3 三边看到的是同一条时间轴（媒体的原始时间轴），完整画面就能用了。
     *
     * <p>改的是 App 自己这份副本（收件箱里的、或相册档缓存里的），用户原件不动；
     * 最终入库的「原图」是 App 生成的 live（封面 + 重编码的干净 mp4 + 尾标），
     * 不含这份源文件的字节。
     *
     * <p>改不动的情况（多条编辑列表、空编辑、改了仍然越界）只提示一句，
     * 后面取帧还有退到首帧的兜底，不会整个导入失败。
     */
    private void normalizeSource() {
        Mp4EditListFix.Result result = Mp4EditListFix.normalizeVideoEditList(source);
        if (result.state == Mp4EditListFix.State.UNFIXABLE) {
            Log.w(TAG, "视频剪辑列表归零跳过：" + result.reason);
            handler.post(() -> Toast.makeText(this, R.string.video_trim_editlist, Toast.LENGTH_LONG).show());
        }
    }

    private void bindSelection() {
        selectedCoverUs = frameTimes.nearest(selection.coverMs() * 1000, selection.startMs(), selection.endMs());
        if (selectedCoverUs >= 0) {
            selection.setCover(selectedCoverUs / 1000);
        }
        binding = true;
        rangeSlider.setValues(selection.startMs() / (float) selection.durationMs(),
                selection.endMs() / (float) selection.durationMs());
        long spanUs = (selection.endMs() - selection.startMs()) * 1000 - 1;
        coverSlider.setValue(selectedCoverUs < 0 ? 0
                : (selectedCoverUs - selection.startMs() * 1000) / (float) spanUs);
        binding = false;
        rangeLabel.setText(getString(R.string.video_trim_range_time,
                selection.startMs() / 1000d, selection.endMs() / 1000d,
                (selection.endMs() - selection.startMs()) / 1000d));
        coverLabel.setText(selectedCoverUs < 0 ? "—"
                : getString(R.string.video_trim_seconds, selectedCoverUs / 1_000_000d));
        positionTimeline();
        setExporting(exporting);
    }

    private void positionTimeline() {
        int padding = rangeSlider.getTrackSidePadding();
        FrameLayout.LayoutParams strip = (FrameLayout.LayoutParams) thumbnailStrip.getLayoutParams();
        strip.leftMargin = padding;
        strip.rightMargin = padding;
        thumbnailStrip.setLayoutParams(strip);
        if (selection != null) {
            int width = Math.max(0, rangeSlider.getWidth() - 2 * padding);
            int left = Math.round(width * selection.startMs() / (float) selection.durationMs());
            int right = Math.round(width * selection.endMs() / (float) selection.durationMs());
            positionOverlay(R.id.video_trim_shade_left, padding, left);
            positionOverlay(R.id.video_trim_shade_right, padding + right, width - right);
            positionOverlay(R.id.video_trim_range_window, padding + left, Math.max(1, right - left));
            coverMarker.setVisibility(selectedCoverUs < 0 ? View.INVISIBLE : View.VISIBLE);
            coverMarker.setTranslationX(padding + width * Math.max(0, selectedCoverUs)
                    / (selection.durationMs() * 1000f));
        }
    }

    private void positionOverlay(int id, int left, int width) {
        View view = findViewById(id);
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) view.getLayoutParams();
        params.width = width;
        view.setLayoutParams(params);
        view.setTranslationX(left);
    }

    private void createPlayer() {
        if (player != null || exporting || selection == null) {
            return;
        }
        player = new ExoPlayer.Builder(this).build();
        player.setSeekParameters(SeekParameters.EXACT);
        player.setVolume(0);
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build());
        player.addListener(new Player.Listener() {
            @Override public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_ENDED) {
                    stopPreview();
                }
            }
            @Override public void onPlayerError(PlaybackException error) {
                stopPreview();
                showFailure(error);
            }
        });
        playerView.setPlayer(player);
    }

    private MediaItem clipItem() {
        return new MediaItem.Builder().setUri(Uri.fromFile(source))
                .setClippingConfiguration(new MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(selection.startMs()).setEndPositionMs(selection.endMs()).build())
                .build();
    }

    private void togglePreview() {
        if (previewing) {
            stopPreview();
            return;
        }
        createPlayer();
        if (player == null) {
            return;
        }
        previewing = true;
        coverImage.setVisibility(View.INVISIBLE);
        play.setText(R.string.video_trim_pause);
        player.setMediaItem(clipItem());
        player.prepare();
        player.play();
    }

    private void stopPreview() {
        previewing = false;
        if (player != null) {
            player.pause();
        }
        if (coverImage != null) {
            coverImage.setVisibility(View.VISIBLE);
            play.setText(R.string.video_trim_play);
        }
    }

    private void releasePlayer() {
        stopPreview();
        if (player != null) {
            playerView.setPlayer(null);
            player.release();
            player = null;
        }
    }

    /**
     * 排一次封面提帧：只把最新位置写进 {@code pendingCoverUs}，没有任务在跑就排一个。
     * 旧方案靠「请求号作废」不行——解码比拖动的变更事件慢，解完送回主线程时
     * 请求号已经前进，每一帧都被当过时丢掉，看起来就是松手才出图。
     */
    private void requestCover() {
        pendingCoverUs.set(selectedCoverUs);
        if (coverScheduled.compareAndSet(false, true)) {
            worker.execute(this::drainCover);
        }
    }

    /**
     * 常驻提帧任务：循环取最新位置提帧、解完立刻上屏（允许滞后一点点），
     * 然后看有没有更新的位置，有就接着解，没有才收摊。
     */
    private void drainCover() {
        while (!closed && !exporting) {
            long timeUs = pendingCoverUs.getAndSet(-1);
            if (timeUs < 0) {
                coverScheduled.set(false);
                // 清空调度标记的一瞬间又来了新位置：自己续上，不等主线程再排
                if (pendingCoverUs.get() >= 0 && coverScheduled.compareAndSet(false, true)) {
                    continue;
                }
                return;
            }
            Bitmap frame = null;
            try {
                if (coverRetriever == null) {
                    MediaMetadataRetriever retriever = new MediaMetadataRetriever();
                    try {
                        retriever.setDataSource(source.getAbsolutePath());
                    } catch (Exception e) {
                        closeRetriever(retriever);
                        throw e;
                    }
                    coverRetriever = retriever;
                }
                frame = frameAtUs(coverRetriever, timeUs, 1080);
                Bitmap result = frame;
                handler.post(() -> {
                    // 不校验"还是不是最新位置"：滞后一拍也比干等松手强
                    if (closed || exporting) {
                        result.recycle();
                        return;
                    }
                    Bitmap old = coverBitmap;
                    coverBitmap = result;
                    coverImage.setImageBitmap(result);
                    if (old != null) {
                        old.recycle();
                    }
                });
            } catch (Exception | OutOfMemoryError e) {
                if (frame != null) {
                    frame.recycle();
                }
                closeRetriever(coverRetriever);
                coverRetriever = null;
                pendingCoverUs.set(-1);
                coverScheduled.set(false);
                handler.post(() -> {
                    if (!closed && !exporting) {
                        showFailure(e);
                    }
                });
                return;
            }
        }
        pendingCoverUs.set(-1);
        coverScheduled.set(false);
    }

    private void generateLive() {
        if (selection == null || selectedCoverUs < 0 || exporting) {
            return;
        }
        releasePlayer();
        setExporting(true);
        // 等上一轮系统提帧释放解码器，再启动导出，避免同时占用两个硬解码器；
        // 常驻提帧器也顺手关掉，导出期间不占解码资源。
        worker.execute(() -> {
            closeRetriever(coverRetriever);
            coverRetriever = null;
            handler.post(this::startExport);
        });
    }

    private void startExport() {
        if (closed || isFinishing() || !exporting) {
            return;
        }
        File video = new File(scratch, "clip.mp4");
        try {
            Files.deleteIfExists(video.toPath());
            Codec.EncoderFactory encoder = new DefaultEncoderFactory.Builder(this).build();
            // 任意起点必须重编视频；仅重封装会被关键帧对齐而保留用户没选的画面。
            Codec.EncoderFactory exactEncoder = new Codec.EncoderFactory() {
                @Override public Codec createForAudioEncoding(Format format) throws ExportException {
                    return encoder.createForAudioEncoding(format);
                }
                @Override public Codec createForVideoEncoding(Format format) throws ExportException {
                    return encoder.createForVideoEncoding(format);
                }
                @Override public boolean videoNeedsEncoding() { return true; }
            };
            EditedMediaItem edited = new EditedMediaItem.Builder(clipItem()).setRemoveAudio(true).build();
            Composition composition = new Composition.Builder(new EditedMediaItemSequence(edited))
                    .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL).build();
            long sourceCoverUs = selectedCoverUs;
            long coverTime = (sourceCoverUs - selection.startMs() * 1000) / 1000;
            transformer = new Transformer.Builder(this)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setEncoderFactory(exactEncoder)
                    .addListener(new Transformer.Listener() {
                        @Override public void onCompleted(Composition composition, ExportResult result) {
                            transformer = null;
                            if (!closed && !isFinishing()) {
                                worker.execute(() -> packageLive(video, sourceCoverUs, coverTime));
                            }
                        }
                        @Override public void onError(Composition composition, ExportResult result, ExportException error) {
                            transformer = null;
                            showFailure(error);
                        }
                    }).build();
            transformer.start(composition, video.getAbsolutePath());
        } catch (Exception | OutOfMemoryError e) {
            if (transformer != null) {
                transformer.cancel();
                transformer = null;
            }
            showFailure(e);
        }
    }

    private void packageLive(File video, long sourceCoverUs, long coverTime) {
        if (closed) {
            return;
        }
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        Bitmap bitmap = null;
        try {
            retriever.setDataSource(video.getAbsolutePath());
            long duration = Long.parseLong(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
            long expected = selection.endMs() - selection.startMs();
            if (duration <= 0 || duration > expected + 50) {
                throw new IOException("导出片段时长异常");
            }
            retriever.setDataSource(source.getAbsolutePath());
            // 壁纸档按屏幕长边压（成品图要上屏）；相册那一档再小一档就照视频原尺寸出，不放大
            bitmap = frameAtUs(retriever, sourceCoverUs, toAlbum
                    ? coverMaxSide(retriever, WallpaperStore.maxWallpaperDim(this))
                    : WallpaperStore.maxWallpaperDim(this));
            File jpeg = new File(scratch, "cover.jpg");
            try (FileOutputStream out = new FileOutputStream(jpeg)) {
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)) {
                    throw new IOException("封面生成失败");
                }
            }
            File live = new File(scratch, "live.jpg");
            LivePhotoFiles.write(jpeg, video, live, Math.min(coverTime, duration - 1));
            handler.post(() -> handOff(live));
        } catch (Exception | OutOfMemoryError e) {
            handler.post(() -> showFailure(e));
        } finally {
            if (bitmap != null) {
                bitmap.recycle();
            }
            closeRetriever(retriever);
        }
    }

    private void handOff(File live) {
        if (closed || isFinishing()) {
            return;
        }
        if (!started) {
            pendingLive = live;
            return;
        }
        pendingLive = null;
        if (toAlbum) {
            saveToAlbum(live);
            return;
        }
        try {
            Files.move(live.toPath(), source.toPath(), StandardCopyOption.REPLACE_EXISTING);
            // 视频拼出来的 live.jpg 是 App 生成的新原图，不是相册里那张文件本身：按复制留存
            if (inboxId != null) {
                WallpaperStore.putPendingOrigUri(this, inboxId, null);
            }
            Intent intent = new Intent(this, EditActivity.class);
            intent.putExtra(EditActivity.EXTRA_INBOX_ID, inboxId);
            startActivity(intent);
            handedOff = true;
            finish();
        } catch (Exception e) {
            showFailure(e);
        }
    }

    /**
     * 相册那一档的出口：把拼好的 live.jpg 原样写进 Pictures/WallSwitch（和「保存当前壁纸」同一个目录、
     * 同一条 MediaStore 链路），写完给一颗「打开相册」。全程流式，不再落中间文件。
     */
    private void saveToAlbum(File live) {
        albumName = "live_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault())
                .format(new Date()) + ".jpg";
        status.setText(R.string.video_trim_saving);
        worker.execute(() -> {
            Uri saved;
            try (InputStream in = new FileInputStream(live)) {
                saved = TakeoverManager.saveStreamToAlbum(this, albumName, in);
            } catch (Exception | OutOfMemoryError e) {
                saved = null;
            }
            final Uri result = saved;
            final long bytes = live.length();
            handler.post(() -> {
                if (closed || isFinishing()) {
                    return;
                }
                if (result == null) {
                    showFailure(new IOException(getString(R.string.video_trim_save_failed)));
                    return;
                }
                showSaved(result, bytes);
            });
        });
    }

    /** 成功窗：正键直接打开那张（相册/看图器会把它当动态照片播），负键收掉这一页。 */
    private void showSaved(Uri saved, long bytes) {
        // 生成已完成：转圈收掉、状态行报落点。这一档仍留着 exporting，控件保持禁用，
        // 免得这扇窗还开着时又点一次生成、把 albumName 顶掉。
        busy.setVisibility(View.GONE);
        status.setText(getString(R.string.video_trim_saved_at, albumName));
        new AppAlertDialogBuilder(this)
                .setTitle(R.string.video_trim_saved_title)
                .setMessage(getString(R.string.video_trim_saved_message, sizeText(bytes)))
                .setPositiveButton(R.string.video_trim_open_album, (dialog, which) -> openInAlbum(saved))
                .setNegativeButton(R.string.video_trim_done, (dialog, which) -> leave())
                .setOnCancelListener(dialog -> leave())
                .show();
    }

    /** 大小文案：不足 1MB 用 KB，免得一条几 MB 的 Live 显示成「0.0 MB」。 */
    private static String sizeText(long bytes) {
        return bytes < 1024 * 1024
                ? String.format(Locale.getDefault(), "%.0f KB", bytes / 1024d)
                : String.format(Locale.getDefault(), "%.1f MB", bytes / 1048576d);
    }

    private void openInAlbum(Uri saved) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(saved, "image/jpeg")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (Exception e) {
            Toast.makeText(this, R.string.video_trim_no_viewer, Toast.LENGTH_LONG).show();
        }
    }

    private void setExporting(boolean value) {
        exporting = value;
        boolean editable = selection != null && !value;
        boolean hasFrame = selectedCoverUs >= 0;
        confirm.setEnabled(editable && hasFrame);
        play.setEnabled(editable && hasFrame);
        rangeSlider.setEnabled(editable);
        coverSlider.setEnabled(editable && hasFrame);
        busy.setVisibility(value ? View.VISIBLE : View.GONE);
        status.setText(value ? R.string.video_trim_exporting
                : editable && !hasFrame ? R.string.video_trim_no_frames
                : toAlbum ? R.string.video_trim_hint_save : R.string.video_trim_hint);
    }

    private void showFailure(Throwable error) {
        if (closed || isFinishing()) {
            return;
        }
        setExporting(false);
        if (started) {
            createPlayer();
        }
        String message = error.getMessage();
        status.setText(getString(R.string.video_trim_failed,
                message == null ? error.getClass().getSimpleName() : message));
        new AppAlertDialogBuilder(this)
                .setTitle(R.string.video_trim_title)
                .setMessage(status.getText())
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    /**
     * 封面取「视频长边」和屏幕长边（{@code ceiling}）里小的那个：相册也是全屏显示这张，
     * 比屏幕还大的封面只是多占内存。带 rotation 换算 —— 元数据给的是编码宽高，竖着拍的
     * 视频要把它换过来，否则长边取小了，封面会被白压一档。
     */
    private static int coverMaxSide(MediaMetadataRetriever retriever, int ceiling) {
        try {
            int width = Integer.parseInt(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
            int height = Integer.parseInt(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
            int rotation = Integer.parseInt(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION));
            if (rotation == 90 || rotation == 270) {
                int swap = width;
                width = height;
                height = swap;
            }
            return Math.max(1, Math.min(ceiling, Math.max(width, height)));
        } catch (Exception e) {
            return ceiling;
        }
    }

    /**
     * 取一帧；取不到就退到首帧。
     *
     * <p>退到首帧而不是直接失败：容器带剪辑信息、或请求点落在媒体末尾之外时，
     * 宁可给一张不精确的画面，也别把整个导入打断（取帧失败会一路冒到「视频处理失败」）。
     */
    private static Bitmap frameAtUs(MediaMetadataRetriever retriever, long timeUs, int maxSide) throws IOException {
        Bitmap bitmap = frameAtUsOrNull(retriever, timeUs, maxSide);
        if (bitmap == null) {
            bitmap = frameAtUsOrNull(retriever, 0, maxSide);
        }
        if (bitmap == null) {
            throw new IOException("无法提取视频帧");
        }
        return bitmap;
    }

    /** 取一帧，取不到返回 null（不抛）。 */
    private static Bitmap frameAtUsOrNull(MediaMetadataRetriever retriever, long timeUs, int maxSide) {
        Bitmap bitmap;
        if (Build.VERSION.SDK_INT >= 27) {
            // 系统提帧已转正；方形边界框等比缩放，不能把横向编码宽高当作竖向帧的边界。
            bitmap = retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST,
                    maxSide, maxSide);
        } else {
            bitmap = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST);
            if (bitmap != null && Math.max(bitmap.getWidth(), bitmap.getHeight()) > maxSide) {
                float scale = maxSide / (float) Math.max(bitmap.getWidth(), bitmap.getHeight());
                Bitmap resized = Bitmap.createScaledBitmap(bitmap, Math.max(1, Math.round(bitmap.getWidth() * scale)),
                        Math.max(1, Math.round(bitmap.getHeight() * scale)), true);
                bitmap.recycle();
                bitmap = resized;
            }
        }
        return bitmap;
    }

    private static void closeRetriever(MediaMetadataRetriever retriever) {
        try {
            retriever.release();
        } catch (Exception ignored) {
        }
    }

    private static void recycle(List<Bitmap> bitmaps) {
        for (Bitmap bitmap : bitmaps) {
            bitmap.recycle();
        }
    }

    @Override protected void onStart() {
        super.onStart();
        started = true;
        if (pendingLive != null) {
            handOff(pendingLive);
        } else if (playerView != null) {
            createPlayer();
        }
    }

    @Override protected void onStop() {
        started = false;
        if (playerView != null) {
            releasePlayer();
        }
        super.onStop();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        if (selection != null) {
            out.putLong("start", selection.startMs());
            out.putLong("end", selection.endMs());
            out.putLong("cover", selection.coverMs());
        }
        super.onSaveInstanceState(out);
    }

    @Override protected void onDestroy() {
        closed = true;
        if (transformer != null) {
            transformer.cancel();
            transformer = null;
        }
        if (playerView != null) {
            releasePlayer();
            coverImage.setImageDrawable(null);
            thumbnailStrip.removeAllViews();
        }
        if (coverBitmap != null) {
            coverBitmap.recycle();
        }
        recycle(thumbnails);
        if (inboxId != null && isFinishing() && !handedOff) {
            WallpaperStore.cancelImport(this, inboxId);
        }
        File directory = scratch;
        worker.execute(() -> {
            closeRetriever(coverRetriever);
            coverRetriever = null;
            if (directory != null) {
                File[] files = directory.listFiles();
                if (files != null) {
                    for (File file : files) {
                        file.delete();
                    }
                }
                directory.delete();
            }
        });
        worker.shutdown();
        super.onDestroy();
    }
}
