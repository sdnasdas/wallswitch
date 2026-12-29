package io.github.sdnasdas.wallswitch;

import android.app.KeyguardManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Process;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.Lifecycle;


import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

/**
 * 编辑页：全屏手势裁剪。两种模式：
 * <ul>
 *   <li><b>导入模式</b>（{@link #EXTRA_INBOX_ID}）：添加时从收件箱取源图，确认后按当前手势导出并入库，
 *       取消则丢弃收件箱文件。</li>
 *   <li><b>重编模式</b>（{@link #EXTRA_ITEM_ID}）：点壁纸格直接进入（v3.86 起，原来是长按浮出铅笔），
 *       源图 = 库内留存的原图（v3.85 起；缺原图的存量壁纸退回成品图，并给一次性的「关联原图」入口），
 *       打开时按 library.json 里的裁剪矩形复原上次取景框；确认后覆盖成品图（保留 id/标题/归属库），
 *       取消不动任何文件。</li>
 * </ul>
 *
 * <ul>
 *   <li>v3.4 起裁剪区铺满整屏：取景框比例 = 屏幕比例 = 壁纸上屏区域，预览与实况一致。</li>
 *   <li>v3.9 起源图解码挪到后台线程：页面立刻显示，中间显示「加载中…」（解码的是像素预算内
 *       最大的那张，主线程做会把页面卡住）。</li>
 *   <li>v3.9 起<b>单击取景区</b>切换「桌面图标预览」叠加，不再用右上角按钮。</li>
 *   <li>v3.9 起导出改成<b>区域解码</b>：拿着当前取景框的矩形回原图文件取那一块，
 *       所以放大多少倍都能导出满屏幕分辨率，不再依赖事先猜测的放大余量。</li>
 *   <li>v3.85 起重编的源从成品图换成原图，并新增 {@link CropView#restoreSourceRect} 复原取景框 ——
 *       「裁上加裁」从这一刻结束，微调是在原生像素上重导而不是在旧成品图上再裁一刀。</li>
 * </ul>
 */
public class EditActivity extends AppCompatActivity implements HomePreview.Host {

    // 收件箱 id 的 Intent extra key（导入模式）
    public static final String EXTRA_INBOX_ID = "inbox_id";
    // 已入库壁纸 id 的 Intent extra key（重编模式：点壁纸格进入）
    public static final String EXTRA_ITEM_ID = "item_id";
    // 目标壁纸库 id 的 Intent extra key：导入模式是「入哪个库」；v3.117 起重编模式也带上，
    // 表示「从哪个库进来的」——挂在几个库里的那张要分叉，得点名往哪个库挂新条目
    public static final String EXTRA_LIB_ID = "lib_id";

    private CropView cropView;
    private Button btnConfirm;
    private LauncherPreviewOverlay overlay;
    /** 取景页的玻璃取样源：底图录进 RenderNode，顶栏玻璃键与「⋯」菜单都从它取色。 */
    private GlassSource glassSource;
    /** 顶栏「⋯」菜单的同窗口浮层（展开时挂在 edit_root 下）。 */
    private ViewGroup editMoreOverlay;
    private StageGlassView editMoreGlass;
    private ActivityResultLauncher<PickVisualMediaRequest> shotLauncher;
    private SeekBar brightnessSlider;
    private TextView brightnessPercent;
    /** 本次编辑的显示亮度（20%~100%，默认 1）：确认保存才写回壁纸属性，取消/返回不落盘。 */
    private float editBrightness = 1f;
    /** 进实景预览那一刻的亮度（实景预览里点「撤销并返回」要连它一起退回）。 */
    private float previewEntryBrightness = 1f;
    private boolean syncingBrightness;

    private String inboxId;
    private String itemId;
    private String libId;
    /**
     * 这一次编辑落盘（新增或覆盖）的是哪一张，由 {@link #onConfirm()} 写好。
     *
     * <p>为什么要有它：MainActivity 回来时要把这张的缩略图缓存失效掉，否则格子里停在旧图。
     * 原先是无条件把两个缩略图缓存整份清空，于是批量导入时每回一次 App 就把整屏格子在主线程
     * 重解一遍 JPEG —— 只有这一次动过的那一张需要重解。
     * 用 static 而不是 {@code setResult}：这里是普通 {@code startActivity} 进来的（编辑页可能由
     * 收件箱队列连着开好几轮，见 MainActivity#onResume 那条 pending 分支），没有回调可接。
     * volatile：写它的可能是确认那一下的线程，读它在另一个 Activity 的 onResume。
     */
    static volatile String lastTouchedId;
    // 裁剪源图文件：导入模式 = 收件箱文件；重编模式 = 库内全图
    private File sourceFile;
    // 仅链接相册：裁剪源图为相册 content URI（与 sourceFile 二选一）
    private Uri sourceUri;
    /** 关联原图弹窗选了哪种方式（true = 仅链接相册）。 */
    private boolean pendingLinkOnly;
    // 原图像素尺寸（区域解码要把取景框映射回原图坐标）
    private int originalWidth;
    private int originalHeight;
    // 导出上限：屏幕长边（比屏幕分辨率更大没有意义，系统还要再缩一次）
    private int maxDim;
    // 本次编辑的源是不是原图：导入模式的收件箱文件、重编模式找到 originals/ 的都算。
    // 只有源是原图时才写裁剪参数 —— 源是成品图时矩形坐标不同源，读回来会给出错误构图
    private boolean sourceIsOriginal;
    // 待复原的矩形（原图坐标）；解码回来后换算成位图坐标再交给 CropView
    private RectF pendingRestoreRect;
    private View noticeBar;
    private TextView noticeText;
    private View noticeLinkButton;
    /** 顶栏那行操作说明胶囊：状态提示条出现时它让位，顶部最多只留一层胶囊。 */
    private View hintPill;
    private ActivityResultLauncher<PickVisualMediaRequest> linkOriginalLauncher;
    /** 确认落盘是否在跑：跑着的时候再次确认/取消/关联原图都不接新活。 */
    private volatile boolean confirmRunning;
    /** 取景页点「保存取景」后弹出的原图方式选择窗是否开着（防连点）。 */
    private boolean origModeDialogShowing;
    /** 这次落盘选的原图方式（true = 仅链接相册）。 */
    private boolean confirmLinkOnly;
    private boolean loading = true;
    // 仅主线程读写：每次解码与销毁都推进代次，旧源结果不得覆盖当前取景。
    private int decodeGeneration;
    private RectF previewEntryFrame;
    private float[] pendingEditorFrame;
    private boolean previewWasStarted;
    private boolean previewEntryOverlayVisible;
    private ActivityResultLauncher<Intent> overlayPermissionLauncher;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_edit);
        glassSource = findViewById(R.id.edit_glass_source);
        for (int id : new int[]{R.id.btn_cancel, R.id.btn_cancel_import, R.id.btn_home_preview,
                R.id.btn_more, R.id.btn_confirm, R.id.btn_link_original}) {
            View glassButton = findViewById(id);
            if (glassButton instanceof LiquidGlassButton) {
                ((LiquidGlassButton) glassButton).setGlassSource(glassSource);
            } else if (glassButton instanceof LiquidGlassImageButton) {
                ((LiquidGlassImageButton) glassButton).setGlassSource(glassSource);
            }
        }
        overlay = findViewById(R.id.launcher_overlay);
        cropView = findViewById(R.id.crop_view);
        Bundle editorState = getLastCustomNonConfigurationInstance() instanceof Bundle
                ? (Bundle) getLastCustomNonConfigurationInstance() : savedInstanceState;
        boolean restoredBrightness = false;
        if (editorState != null) {
            pendingEditorFrame = editorState.getFloatArray("edit_frame");
            overlay.setVisibility(editorState.getBoolean("edit_overlay_visible") ? View.VISIBLE : View.GONE);
            if (editorState.containsKey("edit_brightness")) {
                editBrightness = WallpaperStore.normalizeBrightness(
                        editorState.getFloat("edit_brightness", 1f));
                restoredBrightness = true;
            }
        }
        cropView.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> applyEditorFrame());
        btnConfirm = findViewById(R.id.btn_confirm);
        shotLauncher = registerForActivityResult(
                new ActivityResultContracts.PickVisualMedia(), this::onShotPicked);
        // 存量壁纸补原图用的第二个选择器：与「桌面图标预览底图」那条互不干扰
        linkOriginalLauncher = registerForActivityResult(
                new ActivityResultContracts.PickVisualMedia(), this::onOriginalPicked);
        noticeBar = findViewById(R.id.edit_notice_bar);
        noticeText = findViewById(R.id.tv_edit_notice);
        noticeLinkButton = findViewById(R.id.btn_link_original);
        hintPill = findViewById(R.id.edit_hint_pill);
        if (noticeLinkButton != null) {
            noticeLinkButton.setOnClickListener(v -> pickOriginalForLinking());
        }
        // 全面屏/刘海屏适配：只让浮层（提示 / 加载中 / 按钮）避开状态栏与底部手势条；
        // 裁剪区本身保持满屏，取景框比例才等于壁纸上屏区域（否则预览与实况不一致）
        InsetsHelper.apply(this, R.id.edit_controls);
        setupLauncherPreview();
        overlayPermissionLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(), result ->
                        startHomePreview(Settings.canDrawOverlays(this)));
        findViewById(R.id.btn_home_preview).setOnClickListener(v -> requestHomePreview());
        // 已设过全局底图就直接加载好，单击即可叠加，不用再选图
        loadSavedOverlayAsync();
        maxDim = WallpaperStore.maxWallpaperDim(this);
        inboxId = getIntent().getStringExtra(EXTRA_INBOX_ID);
        itemId = getIntent().getStringExtra(EXTRA_ITEM_ID);
        // 重编模式从详情页带当前库；导入模式先从收件箱的目标库记录里取：
        // 从某个库里导入的那批已经在导入时定好库，不再问；没有记录的才在 onConfirm 里让用户选。
        libId = itemId == null
                ? WallpaperStore.pendingTarget(this, inboxId)
                : getIntent().getStringExtra(EXTRA_LIB_ID);
        if (itemId == null && libId != null && LibraryStore.get(this, libId) == null) {
            libId = null;
        }
        if (itemId == null && libId == null) {
            btnConfirm.setText(R.string.edit_save_to);
        }
        if (!restoredBrightness) {
            editBrightness = itemId == null ? 1f : WallpaperStore.brightnessOf(this, itemId);
        }
        cropView.setBrightness(editBrightness);
        setupBrightnessControl();
        btnConfirm.setOnClickListener(v -> onConfirm());
        findViewById(R.id.btn_cancel).setOnClickListener(v -> onCancel());
        // 退出键只有一颗，固定在顶栏左端：导入模式显式写「取消导入」，其他模式是 ✕ 图标键，两者同位互斥。
        // 以前「取消导入」在底部单占一行，跟左上角的 ✕ 是同一个动作的两个入口，白白把底部撑高一行。
        boolean importMode = itemId == null;
        View cancelImport = findViewById(R.id.btn_cancel_import);
        if (cancelImport != null) {
            cancelImport.setVisibility(importMode ? View.VISIBLE : View.GONE);
            cancelImport.setOnClickListener(v -> onCancel());
        }
        findViewById(R.id.btn_cancel).setVisibility(importMode ? View.GONE : View.VISIBLE);
        // 返回手势 / 返回键必须等同左上角 ✕：系统默认只 finish，导入模式下收件箱那张没丢，
        // 回到主界面 onResume 看见收件箱里还有它，又把同一张原样打开 ——
        // 连续导入时表现为「返回放弃不了这一张」。桌面图标预览开着时先收预览（与单张详情页一致）。
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (overlay != null && overlay.getVisibility() == View.VISIBLE) {
                    overlay.setVisibility(View.GONE);
                    return;
                }
                onCancel();
            }
        });
        // 顶栏「⋯」：重置取景 / 成品图格式两行（低频功能收进菜单，顶栏只留退出、实景预览与它）
        findViewById(R.id.btn_more).setOnClickListener(v -> showEditMore());
        chooseSource();
        startDecode();
    }

    /** 成品图格式沿用全局偏好，只在保存取景时写入成品图。入口在顶栏「⋯」菜单里。 */
    private void showFormatPicker() {
        if (loading || confirmRunning) {
            return;
        }
        new AppAlertDialogBuilder(this)
                .setTitle(R.string.edit_format_title)
                .setSingleChoiceItems(new String[]{getString(R.string.fmt_full_jpeg),
                                getString(R.string.fmt_full_png)},
                        WallpaperStore.fullPrefersJpeg(this) ? 0 : 1, (dialog, which) -> {
                            if (!loading && !confirmRunning) {
                                WallpaperStore.setFullPrefersJpeg(this, which == 0);
                            }
                            dialog.dismiss();
                        })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** 「⋯」菜单里那行的文案：成品图 · JPEG / 成品图 · 无损 PNG。 */
    private String formatEntryText() {
        return getString(R.string.edit_format_entry,
                getString(WallpaperStore.fullPrefersJpeg(this)
                        ? R.string.fmt_full_jpeg : R.string.fmt_full_png));
    }

    /** 亮度条：20%~100% 连续可拖（SeekBar 用 0~80 映射），只改预览不落盘；确认保存时随成品图一起写回。 */
    private void setupBrightnessControl() {
        brightnessSlider = findViewById(R.id.edit_brightness_slider);
        brightnessPercent = findViewById(R.id.edit_brightness_percent);
        if (brightnessSlider == null || brightnessPercent == null) {
            return;
        }
        brightnessSlider.setMax(80);
        int pct = Math.round(editBrightness * 100f);
        brightnessSlider.setProgress(brightnessProgress(pct));
        brightnessPercent.setText(getString(R.string.brightness_percent, pct));
        brightnessSlider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int shown = 20 + progress;
                if (brightnessPercent != null) {
                    brightnessPercent.setText(getString(R.string.brightness_percent, shown));
                }
                if (!fromUser || syncingBrightness) {
                    return;
                }
                applyEditBrightness(shown / 100f);
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
    }

    private static int brightnessProgress(int percent) {
        return Math.max(0, Math.min(80, percent - 20));
    }

    /** 本次编辑改亮度：只同步取景预览与实景预览，落盘归确认按钮。 */
    private void applyEditBrightness(float value) {
        float normalized = WallpaperStore.normalizeBrightness(value);
        editBrightness = normalized;
        if (cropView != null) {
            cropView.setBrightness(normalized);
        }
        if (HomePreview.isActive()) {
            HomePreview.updateBrightness(normalized);
        }
    }

    /** 同步亮度条 UI + 取景预览（实景预览遥控器拖动时用）。 */
    private void syncBrightnessUi(float value) {
        float normalized = WallpaperStore.normalizeBrightness(value);
        editBrightness = normalized;
        int pct = Math.round(normalized * 100f);
        syncingBrightness = true;
        if (brightnessSlider != null) {
            brightnessSlider.setProgress(brightnessProgress(pct));
        }
        if (brightnessPercent != null) {
            brightnessPercent.setText(getString(R.string.brightness_percent, pct));
        }
        syncingBrightness = false;
    }

    @Override
    public float brightness() {
        return editBrightness;
    }

    @Override
    public void setBrightness(float value) {
        float normalized = WallpaperStore.normalizeBrightness(value);
        if (Math.abs(editBrightness - normalized) < 0.0001f) {
            return;
        }
        editBrightness = normalized;
        if (cropView != null) {
            cropView.setBrightness(normalized);
        }
        syncBrightnessUi(normalized);
        if (HomePreview.isActive()) {
            HomePreview.updateBrightness(normalized);
        }
    }

    /**
     * 决定这次编辑的源，并顺手定下「复原还是默认构图」。四种情形：
     * <ol>
     *   <li>有原图 + 参数尺寸与原图对得上 → 源=原图，复原上次构图（微调就靠这一格）</li>
     *   <li>有原图 + 没参数（刚关联上的存量壁纸）→ 源=原图，默认构图</li>
     *   <li>有原图 + 参数尺寸对不上（换过原图）→ 源=原图，默认构图，提示位置已作废</li>
     *   <li>没原图（历史数据）→ 源=成品图，等同今天的行为，给「关联原图」按钮</li>
     * </ol>
     * 导入模式的收件箱文件本身就是原图，落进第 1/2 格（第一次多半没参数）。
     * 第 2、3 格的区分要等解码回来才知道参数是不是写给这张原图的，所以提示在
     * {@link #applyPendingRestore()} 里发。
     */
    private void chooseSource() {
        if (itemId == null) {
            sourceFile = WallpaperStore.getInboxFile(this, inboxId);
            sourceIsOriginal = true;
            return;
        }
        WallpaperStore.Item item = WallpaperStore.get(this, itemId);
        if (WallpaperStore.hasOriginal(this, itemId)) {
            sourceFile = WallpaperStore.getOriginalFile(this, itemId);
            sourceUri = null;
            sourceIsOriginal = true;
            if (item != null && item.hasCropRect()) {
                pendingRestoreRect = new RectF(item.cropLeft, item.cropTop,
                        item.cropRight, item.cropBottom);
            }
            return;
        }
        if (item != null && item.hasOriginalUri()) {
            // 仅链接相册：源图直接读相册 URI；打不开时在 startDecode 里退回成品图（缺原图处理）
            sourceFile = null;
            sourceUri = Uri.parse(item.origUri);
            sourceIsOriginal = true;
            if (item.hasCropRect()) {
                pendingRestoreRect = new RectF(item.cropLeft, item.cropTop,
                        item.cropRight, item.cropBottom);
            }
            return;
        }
        sourceFile = WallpaperStore.getFullFile(this, itemId);
        sourceUri = null;
        sourceIsOriginal = false;
        pendingRestoreRect = null;
    }

    /** 后台读取原图尺寸并解码源图；期间显示「加载中…」并禁用确认。 */
    private void startDecode() {
        final int generation = ++decodeGeneration;
        final File decodeSource = sourceFile;
        final Uri decodeUri = sourceUri;
        setLoading(true);
        new Thread(() -> {
            // 批量导入时会连开好几轮编辑页，解码跑后台优先级压峰值功耗（发热），略慢一点点
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
            Bitmap result = null;
            int width = 0;
            int height = 0;
            boolean usedFallbackFile = false;
            File fallbackFile = null;
            try {
                if (decodeUri != null) {
                    // 仅链接相册：从相册 URI 读尺寸与预览位图；URI 打不开/被撤权 → 退回成品图源（缺原图）
                    int[] bounds = WallpaperStore.decodeBounds(EditActivity.this, decodeUri);
                    width = bounds[0];
                    height = bounds[1];
                    result = WallpaperStore.decodeCropSource(EditActivity.this, decodeUri);
                    if (result == null || width <= 0 || height <= 0) {
                        if (result != null && !result.isRecycled()) {
                            result.recycle();
                        }
                        result = null;
                        usedFallbackFile = true;
                        fallbackFile = WallpaperStore.getFullFile(EditActivity.this, itemId);
                        BitmapFactory.Options fb = new BitmapFactory.Options();
                        fb.inJustDecodeBounds = true;
                        BitmapFactory.decodeFile(fallbackFile.getAbsolutePath(), fb);
                        width = fb.outWidth;
                        height = fb.outHeight;
                        result = WallpaperStore.decodeCropSource(EditActivity.this, fallbackFile);
                    }
                } else {
                    // 尺寸与预览位图必须读同一份源；文件头 IO 也不占主线程。
                    BitmapFactory.Options bounds = new BitmapFactory.Options();
                    bounds.inJustDecodeBounds = true;
                    BitmapFactory.decodeFile(decodeSource.getAbsolutePath(), bounds);
                    width = bounds.outWidth;
                    height = bounds.outHeight;
                    result = WallpaperStore.decodeCropSource(EditActivity.this, decodeSource);
                }
            } catch (Exception | OutOfMemoryError ignored) {
                // 与解码返回 null 一样，由主线程统一提示失败并退出。
            }
            final Bitmap decoded = result;
            final int finalWidth = width;
            final int finalHeight = height;
            final boolean fallback = usedFallbackFile;
            final File finalFallbackFile = fallbackFile;
            runOnUiThread(() -> {
                if (generation != decodeGeneration || decodeSource != sourceFile
                        || !java.util.Objects.equals(decodeUri, sourceUri)
                        || isFinishing() || isDestroyed()) {
                    if (decoded != null) {
                        decoded.recycle();
                    }
                    return;
                }
                if (decoded == null) {
                    Toast.makeText(this, R.string.decode_failed, Toast.LENGTH_SHORT).show();
                    if (itemId == null) {
                        WallpaperStore.cancelImport(this, inboxId);
                    }
                    finish();
                    return;
                }
                if (fallback) {
                    // 链接失效：按「缺原图」处理，源退回成品图，并露出现有的「关联原图」入口
                    sourceFile = finalFallbackFile;
                    sourceUri = null;
                    sourceIsOriginal = false;
                    pendingRestoreRect = null;
                }
                originalWidth = finalWidth;
                originalHeight = finalHeight;
                cropView.setBitmap(decoded);
                applyPendingRestore();
                applyEditorFrame();
                setLoading(false);
            });
        }, "crop-decode").start();
    }

    /**
     * 复原取景框。尺寸校验放在这里：{@link #startDecode()} 已交付当前 sourceFile 的原图尺寸，
     * 「那六个参数是不是写给眼前这张原图的」只有在这儿能判定。
     * 对不上就当作没有参数（默认构图），并把提示换成「位置已作废」—— 不单独清除，
     * 因为下一次确认会用新原图的尺寸覆盖写回，一次编辑就自好了。
     */
    private void applyPendingRestore() {
        if (pendingRestoreRect == null) {
            // 没参数：有原图就安静地用默认构图，没原图才需要提示并给「关联原图」按钮
            showNotice(sourceIsOriginal ? 0 : R.string.edit_notice_no_original, !sourceIsOriginal);
            return;
        }
        if (originalWidth <= 0 || originalHeight <= 0
                || cropView.getSourceWidth() <= 0 || cropView.getSourceHeight() <= 0) {
            showNotice(sourceIsOriginal ? 0 : R.string.edit_notice_no_original, !sourceIsOriginal);
            return;
        }
        WallpaperStore.Item item = itemId == null ? null : WallpaperStore.get(this, itemId);
        if (item == null || item.srcWidth != originalWidth || item.srcHeight != originalHeight) {
            pendingRestoreRect = null;
            showNotice(R.string.edit_notice_original_changed, false);
            return;
        }
        // 原图坐标 → 位图坐标：两轴各按「位图 / 原图」换算（与导出那次的换算反方向）
        float kx = cropView.getSourceWidth() / (float) originalWidth;
        float ky = cropView.getSourceHeight() / (float) originalHeight;
        cropView.restoreSourceRect(new RectF(
                pendingRestoreRect.left * kx, pendingRestoreRect.top * ky,
                pendingRestoreRect.right * kx, pendingRestoreRect.bottom * ky));
        pendingRestoreRect = null;
    }

    /** 顶部提示条：resId 为 0 表示不提示 —— 有原图、正常进编辑时别多占一块屏幕。 */
    private void showNotice(int resId, boolean withLinkButton) {
        if (noticeBar == null || noticeText == null) {
            return;
        }
        if (resId == 0) {
            noticeBar.setVisibility(View.GONE);
            // 状态提示没了，把操作说明胶囊放回顶部
            if (hintPill != null) {
                hintPill.setVisibility(View.VISIBLE);
            }
            return;
        }
        noticeText.setText(resId);
        noticeBar.setVisibility(View.VISIBLE);
        // 顶部最多留一层胶囊：状态提示条出现时让操作说明胶囊让位（两块同款胶囊叠着显得重复）
        if (hintPill != null) {
            hintPill.setVisibility(View.GONE);
        }
        if (noticeLinkButton != null) {
            noticeLinkButton.setVisibility(withLinkButton ? View.VISIBLE : View.GONE);
        }
    }

    /**
     * 把当前可见区域换算回**原图坐标**存下来，供下次进编辑页复原取景框。
     * 只在源是原图时写：换算用的是「原图 / 解码位图」的比例，源换成成品图时这套比例对不上，
     * 记下来的矩形读回来会给出错误构图。
     */
    private void saveCropRectIfNeeded(String id, RectF visible, int srcW, int srcH) {
        if (!sourceIsOriginal || originalWidth <= 0 || originalHeight <= 0) {
            return;
        }
        if (srcW <= 0 || srcH <= 0) {
            return;
        }
        // 与 exportByRegion 同一套换算（两轴分别算，避开 inSampleSize 向上取整的偏差），再夹回原图范围
        float kx = originalWidth / (float) srcW;
        float ky = originalHeight / (float) srcH;
        float left = Math.max(0f, Math.min(originalWidth, visible.left * kx));
        float top = Math.max(0f, Math.min(originalHeight, visible.top * ky));
        float right = Math.max(0f, Math.min(originalWidth, visible.right * kx));
        float bottom = Math.max(0f, Math.min(originalHeight, visible.bottom * ky));
        if (right <= left || bottom <= top) {
            return;
        }
        WallpaperStore.saveCropRect(this, id, originalWidth, originalHeight, left, top, right, bottom);
    }

    /**
     * 提示条上的「关联原图」：开相册选一张，选完就地换成原图源。
     * <b>临时功能</b> —— 只为用户手里那批 v3.8x 之前入库、没留原图的存量壁纸，新壁纸一律由
     * confirmImport 自动留存原图，用不到这个入口。用户已说过以后要把它删掉，删除清单见
     * `docs/reedit-from-original-design.md` 的「§6.1 以后删这一条时要动哪几处」。
     */
    private void pickOriginalForLinking() {
        if (loading || confirmRunning || itemId == null || linkOriginalLauncher == null) {
            return;
        }
        final int[] choice = {WallpaperStore.originalImportLinkOnly(this) ? 1 : 0};
        new AppAlertDialogBuilder(this)
                .setTitle(R.string.orig_mode_title)
                .setSingleChoiceItems(new CharSequence[]{
                        getString(R.string.orig_mode_copy),
                        getString(R.string.orig_mode_link)}, choice[0],
                        (dialog, which) -> choice[0] = which)
                .setPositiveButton(R.string.confirm, (dialog, which) -> {
                    if (loading || confirmRunning || itemId == null || linkOriginalLauncher == null) {
                        return;
                    }
                    boolean linkOnly = choice[0] == 1;
                    WallpaperStore.setOriginalImportLinkOnly(this, linkOnly);
                    pendingLinkOnly = linkOnly;
                    PickVisualMediaRequest.Builder builder = new PickVisualMediaRequest.Builder();
                    builder.setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE);
                    linkOriginalLauncher.launch(builder.build());
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /**
     * 关联回来：原始字节复制进 originals/ → 源换成原图 → 参数作废（历史成品图不知道自己是从哪儿裁的）
     * → 重新解码、从默认构图开始，接着裁接着保存。
     * 复制放后台线程（整张图的 IO，可能几 MB），完成时页面可能已经关了，所以只用了 Application 上下文。
     */
    private void onOriginalPicked(Uri uri) {
        if (uri == null || itemId == null) {
            return;
        }
        setLoading(true);
        final boolean linkOnly = pendingLinkOnly;
        final Context appCtx = getApplicationContext();
        new Thread(() -> {
            final boolean linked = WallpaperStore.setOriginalFromUri(appCtx, itemId, uri, linkOnly);
            runOnUiThread(() -> {
                if (linked) {
                    lastTouchedId = itemId;
                }
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                if (!linked) {
                    setLoading(false);
                    Toast.makeText(this, R.string.link_original_failed, Toast.LENGTH_SHORT).show();
                    return;
                }
                if (linkOnly) {
                    sourceFile = null;
                    sourceUri = uri;
                } else {
                    sourceFile = WallpaperStore.getOriginalFile(this, itemId);
                    sourceUri = null;
                }
                sourceIsOriginal = true;
                pendingRestoreRect = null;
                startDecode();
            });
        }, "link-original").start();
    }

    /** 加载或落盘期间，浮层按钮不接新操作。 */
    private void setLoading(boolean loading) {
        this.loading = loading;
        View box = findViewById(R.id.loading_box);
        if (box != null) {
            box.setVisibility(loading ? View.VISIBLE : View.GONE);
        }
        boolean enabled = !loading && !confirmRunning;
        if (btnConfirm != null) {
            btnConfirm.setEnabled(enabled);
        }
        for (int id : new int[]{R.id.btn_home_preview, R.id.btn_more, R.id.btn_link_original}) {
            View control = findViewById(id);
            if (control != null) {
                control.setEnabled(enabled);
            }
        }
        View brightnessBar = findViewById(R.id.edit_brightness_bar);
        if (brightnessBar != null) {
            brightnessBar.setEnabled(enabled);
            brightnessBar.setAlpha(enabled ? 1f : 0.5f);
        }
        if (brightnessSlider != null) {
            brightnessSlider.setEnabled(enabled);
        }
        // 取消只在落盘那几秒禁用：解码期间仍要能退出（大图解码要等几秒）
        View cancel = findViewById(R.id.btn_cancel);
        if (cancel != null) {
            cancel.setEnabled(!confirmRunning);
        }
        View cancelImport = findViewById(R.id.btn_cancel_import);
        if (cancelImport != null) {
            cancelImport.setEnabled(!confirmRunning);
        }
    }

    /**
     * 确认：按当前取景框做区域解码（回原图取那一块）。
     * 导入模式入库为新壁纸；重编模式覆盖原壁纸文件（保留 id/标题/归属库）。
     * 区域解码拿不到（格式不支持等）时回退到「从内存位图裁」，再不行才报失败。
     *
     * <p>重编一张<b>还挂在别的库</b>的壁纸时先问一句（v3.117）：覆盖改的是那几库共用的一份成品图，
     * 一次点按会连带把别的库那张也换掉，所以给两个出口 —— 同步修改 / 只改这个库（另存一条新的）。
     * 这一问插在落盘链起跑之前：选完才量取景框、才动文件，取消就是什么都没做。
     *
     * <p>v3.114 起整条落盘链（区域解码 + 成品图编码 + 缩略图）搬后台线程：这是数秒级重活，
     * 主线程陪跑就是「点确认卡两三秒」。取景框在主线程量好再交给后台 ——
     * {@link #exportByRegion}/{@link #saveCropRectIfNeeded} 都要读视图状态，后台线程不摸视图。
     */
    private void onConfirm() {
        if (loading || confirmRunning || origModeDialogShowing) {
            return;
        }
        // 相册选进来的图：点「保存取景」后才弹窗选原图是复制到应用还是仅链接相册
        if (itemId == null && WallpaperStore.pendingOrigUri(this, inboxId) != null) {
            showOrigModeDialogThenConfirm();
            return;
        }
        continueConfirm(false);
    }

    /** 点「保存取景」后先问原图方式（默认复制、记住上次选择）；取消则留在取景页。 */
    private void showOrigModeDialogThenConfirm() {
        origModeDialogShowing = true;
        final int[] choice = {WallpaperStore.originalImportLinkOnly(this) ? 1 : 0};
        final AlertDialog dialog = new AppAlertDialogBuilder(this)
                .setTitle(R.string.orig_mode_title)
                .setSingleChoiceItems(new CharSequence[]{
                        getString(R.string.orig_mode_copy),
                        getString(R.string.orig_mode_link)}, choice[0],
                        (d, which) -> choice[0] = which)
                .setPositiveButton(R.string.confirm, null)
                .setNegativeButton(R.string.cancel, null)
                .create();
        dialog.setOnShowListener(d -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                boolean linkOnly = choice[0] == 1;
                WallpaperStore.setOriginalImportLinkOnly(this, linkOnly);
                origModeDialogShowing = false;
                dialog.dismiss();
                if (loading || confirmRunning || isFinishing() || isDestroyed()) {
                    return;
                }
                continueConfirm(linkOnly);
            });
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> {
                origModeDialogShowing = false;
                dialog.dismiss();
            });
        });
        dialog.setOnCancelListener(d -> origModeDialogShowing = false);
        dialog.show();
    }

    private void continueConfirm(final boolean linkOnly) {
        confirmLinkOnly = linkOnly;
        if (itemId == null) {
            // 从某个库里导入的那批，目标库已经在导入时定好，直接落盘
            if (libId != null) {
                startConfirm(false);
                return;
            }
            // 其余导入：取景已经定好，先选库再落盘；取消/点外面就留在本页，取景不丢
            LibChooser.show(this, getString(R.string.import_pick_lib_title), chosen -> {
                if (loading || confirmRunning || isFinishing() || isDestroyed()) {
                    return;
                }
                libId = chosen;
                WallpaperStore.putPendingTarget(this, inboxId, chosen);
                startConfirm(false);
            });
            return;
        }
        // 当值复检（与网格那两道闸门同一个判据，这里是现读）：从进页面到点确认这段窗口里，
        // 定时任务可能刚好把这张切成当值 —— 落盘早已搬后台，这条并发是真能撞上的。
        // 新导入时 itemId 为 null，这张还不存在于任何指针里，自然放行。
        String inUse = Switcher.inUseWhere(this, itemId);
        if (inUse != null) {
            new AppAlertDialogBuilder(this)
                    .setTitle(R.string.in_use_title)
                    .setMessage(getString(R.string.in_use_msg, inUse))
                    .setPositiveButton(R.string.in_use_ok, null)
                    .show();
            return;
        }
        List<String> otherNames = sharedOtherLibNames();
        if (otherNames != null) {
            showDivergeChoice(otherNames);
            return;
        }
        startConfirm(false);
    }

    /**
     * 这次重编是不是「一张挂在几个库、改动会让别处跟着变」：是就返回<b>别的</b>那些库的名字
     * （弹窗要用），否则返回 null（直接按老行为落盘）。
     *
     * <p>靠现读而不是进页面时那份快照：他在裁剪页期间可能去整理过归属。
     * 当前库定不下来（老入口没带 lib_id）也返回 null —— 分叉需要一个明确的「挂到哪个库」。
     */
    private List<String> sharedOtherLibNames() {
        if (itemId == null || libId == null || libId.isEmpty()) {
            return null;
        }
        WallpaperStore.Item item = WallpaperStore.get(this, itemId);
        if (item == null || item.libIds.size() < 2 || !item.inLib(libId)) {
            return null;
        }
        List<String> names = new ArrayList<>();
        for (String owner : item.libIds) {
            if (owner.equals(libId)) {
                continue;
            }
            LibraryStore.Library lib = LibraryStore.get(this, owner);
            if (lib != null) {
                names.add(lib.name == null ? "" : lib.name);
            }
        }
        return names.isEmpty() ? null : names;
    }

    /** 分叉那一步的选择窗：两个出口各讲后果，点外面或返回 = 这次不落盘、留在裁剪页继续调。 */
    private void showDivergeChoice(List<String> otherNames) {
        StringBuilder joined = new StringBuilder();
        for (String name : otherNames) {
            if (joined.length() > 0) {
                joined.append("、");
            }
            joined.append("「").append(name).append("」");
        }
        new AppAlertDialogBuilder(this)
                .setTitle(R.string.diverge_title)
                .setMessage(getString(R.string.diverge_msg, joined.toString(), otherNames.size() + 1))
                .setPositiveButton(R.string.diverge_sync, (dialog, which) -> startConfirm(false))
                .setNegativeButton(R.string.diverge_fork, (dialog, which) -> startConfirm(true))
                .setNeutralButton(R.string.cancel, null)
                .show();
    }

    /** 真正起跑落盘链（取景框在这里量，必须主线程）。{@code fork} = 只改这个库，另存一条新的。 */
    private void startConfirm(boolean fork) {
        if (loading || confirmRunning) {
            return;
        }
        confirmRunning = true;
        setLoading(true);
        RectF visible = new RectF();
        boolean hasVisible = cropView.getVisibleSourceRect(visible);
        int srcW = cropView.getSourceWidth();
        int srcH = cropView.getSourceHeight();
        final Context appCtx = getApplicationContext();
        final float brightness = editBrightness;
        final boolean linkOnly = confirmLinkOnly;
        new Thread(() -> {
            // 落盘链（区域解码 + 编码 + 缩略图）是数秒级重活，后台优先级换更低的发热
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
            confirmInBackground(appCtx, visible, hasVisible, srcW, srcH, fork, brightness, linkOnly);
        }, "edit-confirm").start();
    }

    /**
     * 分叉后把「一键设置」钉住的那张也跟着换成新那条（只在本库是 pin 所在库时）。
     * 不换的话下次按通知上那颗开关会走 {@code inLibrary} 判定失败报「那张已不在库里」——
     * 而本库里这张已经是新那条了，只是 id 换了。别的库的 pin 不动，它们钉的确实是原来那张。
     */
    private static void retargetPinnedTo(Context ctx, String libId, String fromId, String toId) {
        if (libId.equals(PinnedWallpaper.libId(ctx))
                && fromId.equals(PinnedWallpaper.wallpaperId(ctx))) {
            PinnedWallpaper.set(ctx, libId, toId);
            StatusNotifier.update(ctx);
        }
    }

    /** 落盘链主体（后台线程）：导出 → 入库/覆盖/分叉 → 记构图，收尾回主线程报结果并关页。 */
    private void confirmInBackground(Context appCtx, RectF visible, boolean hasVisible,
                                     int srcW, int srcH, boolean fork, float brightness,
                                     boolean linkOnly) {
        Bitmap result = hasVisible ? exportByRegion(appCtx, visible, srcW, srcH) : null;
        if (result == null) {
            result = cropFallbackOnUi();
        }
        boolean saved = false;
        String touchedId = null;
        try {
            if (result == null) {
                // 两条导出路都失败：导入模式把收件箱丢掉，与取消同一口径
                if (itemId == null) {
                    WallpaperStore.cancelImport(appCtx, inboxId);
                }
            } else if (itemId != null) {
                // fork 前置条件不成立（归属在这期间被整理过、当前库对不上）时返回 null，退回覆盖，
                // 不该把用户这次已经调好的取景丢掉
                String freshId = fork ? WallpaperStore.forkIntoLib(appCtx, itemId, result, libId) : null;
                if (freshId != null) {
                    // 分叉：本库里这条已经是新造的那张；原来那张的文件与记录都留给别的库，
                    // 所以别处的屏不用重上屏，只有本库要把指针从旧条目挪到新条目
                    touchedId = freshId;
                    saved = true;
                    // 亮度属于这次编辑结果：新条目沿用编辑页里调好的值（而不是旧条目的保存值）
                    WallpaperStore.setBrightness(appCtx, freshId, brightness);
                    final String fromId = itemId;
                    final String toId = freshId;
                    new Thread(() -> {
                        Switcher.retargetCurrent(appCtx, libId, fromId, toId);
                        retargetPinnedTo(appCtx, libId, fromId, toId);
                    }, "reapply-wallpaper").start();
                } else {
                    WallpaperStore.overwrite(appCtx, itemId, result);
                    touchedId = itemId;
                    saved = true;
                    // 亮度随本次「保存取景」一起落盘（默认 100% 时不写该键）
                    WallpaperStore.setBrightness(appCtx, itemId, brightness);
                    // 覆盖后立刻把改动推上屏（这张若是桌面/锁屏的当前壁纸），不等下一次切换。
                    // 锁屏路径是阻塞的系统调用，放独立线程；用的是 Application 上下文
                    //（拿 Activity 当 Context 会被 lint 判 context leak）
                    new Thread(() -> {
                        WallpaperStore.Item item = WallpaperStore.get(appCtx, itemId);
                        if (item != null) {
                            // 一张现在可能挂在好几个库里，而「当前壁纸」指针是按库各存一份的：
                            // 它同时在 A 库（桌面）和 B 库（锁屏）当屏上那张时，两边都得跟上这次重编
                            for (String owner : new java.util.ArrayList<>(item.libIds)) {
                                Switcher.reapplyIfCurrent(appCtx, owner, itemId);
                            }
                        }
                    }, "reapply-wallpaper").start();
                }
            } else {
                WallpaperStore.confirmImport(appCtx, inboxId, result, libId, linkOnly);
                touchedId = inboxId;
                saved = true;
                WallpaperStore.setBrightness(appCtx, inboxId, brightness);
            }
            // 记下这次的可见矩形，下次点格子进来就落回这里。必须排在入库/覆盖之后：
            // 导入模式的条目是 confirmImport 刚建的那一条，提前写会找不到条目
            if (saved) {
                saveCropRectIfNeeded(touchedId, visible, srcW, srcH);
            }
        } catch (Exception e) {
            saved = false;
        } finally {
            // 成品图那份位图是这一次新建的，编码完再没人引用；留到 GC 就等于多占一会儿几十 MB
            if (result != null && !result.isRecycled()) {
                result.recycle();
            }
        }
        // 落盘成功了才说"这张变过"：失败时缩略图压根没重写，让缓存跟着失效只会白解一次
        if (saved) {
            lastTouchedId = touchedId;
        }
        final boolean ok = saved;
        runOnUiThread(() -> {
            confirmRunning = false;
            if (isFinishing() || isDestroyed()) {
                return;
            }
            if (!ok) {
                Toast.makeText(this, R.string.save_failed, Toast.LENGTH_SHORT).show();
            }
            finish();
        });
    }

    /**
     * 内存裁剪回退：要摸 cropView 的位图与矩阵，跳回主线程做（latch 同步等它跑完）。
     * 页面已销毁（确认途中用户按了返回）时返回 null，由失败分支收口。
     */
    private Bitmap cropFallbackOnUi() {
        final Bitmap[] out = new Bitmap[1];
        final CountDownLatch done = new CountDownLatch(1);
        runOnUiThread(() -> {
            try {
                if (!isFinishing() && !isDestroyed()) {
                    out[0] = cropView.export(maxDim);
                }
            } finally {
                done.countDown();
            }
        });
        try {
            done.await();
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        return out[0];
    }

    /**
     * 区域解码导出：把「当前可见区域」从解码图坐标映射回原图坐标，直接从原图取那一块。
     * 放得越大，可见区域在原图上越小 —— 但取的是原图原生像素，所以始终能给出满屏幕分辨率，
     * 不再受「事先解码了一张多大的图」限制。取景框与解码图尺寸由调用方（主线程）量好传入。
     */
    private Bitmap exportByRegion(Context ctx, RectF visible, int srcW, int srcH) {
        if (originalWidth <= 0 || originalHeight <= 0 || srcW <= 0 || srcH <= 0) {
            return null;
        }
        // 解码图 → 原图：两轴各自换算，避开 inSampleSize 向上取整带来的偏差
        float kx = originalWidth / (float) srcW;
        float ky = originalHeight / (float) srcH;
        Rect region = new Rect(
                Math.max(0, (int) Math.floor(visible.left * kx)),
                Math.max(0, (int) Math.floor(visible.top * ky)),
                Math.min(originalWidth, (int) Math.ceil(visible.right * kx)),
                Math.min(originalHeight, (int) Math.ceil(visible.bottom * ky)));
        if (region.width() <= 0 || region.height() <= 0) {
            return null;
        }
        if (sourceUri != null) {
            return WallpaperStore.decodeRegion(ctx, sourceUri, region, maxDim);
        }
        return WallpaperStore.decodeRegion(sourceFile, region, maxDim);
    }

    /** 取消：导入模式丢弃收件箱文件；重编模式不动任何文件，直接返回。 */
    private void onCancel() {
        if (confirmRunning) {
            // 落盘跑着的时候不接取消：几秒后确认链自己收尾，页面照关
            return;
        }
        if (itemId == null) {
            WallpaperStore.cancelImport(this, inboxId);
        }
        finish();
    }

    @Override
    protected void onDestroy() {
        ++decodeGeneration;
        dismissEditMore();
        if (HomePreview.isOwnedBy(this)) {
            HomePreview.stop();
        }
        // 预览那张大位图没人再画了，主动还掉（正常路径下它只是随 Activity 一起变垃圾，等 GC）
        if (cropView != null) {
            cropView.releaseBitmap();
        }
        super.onDestroy();
    }

    /**
     * 「桌面图标预览」现在只有单击取景区这一个入口（顶栏那颗网格键已撤掉，顶部提示胶囊里写着怎么用；
     * CropView 已按位移与时长把轻点和拖动/捏合分开，不会误触）。
     * 还没设过全局底图时，第一次单击不再直接调起选图器 —— 先问一句：可以上传一张首页截图，
     * 或者改用实景预览。
     */
    private void setupLauncherPreview() {
        if (cropView == null || overlay == null) {
            return;
        }
        cropView.setOnTapListener(this::toggleLauncherPreview);
    }

    private void toggleLauncherPreview() {
        if (loading || confirmRunning || overlay == null) {
            return;
        }
        if (overlay.getVisibility() == View.VISIBLE) {
            overlay.setVisibility(View.GONE);
            return;
        }
        if (overlay.hasScreenshot()) {
            overlay.setVisibility(View.VISIBLE);
            return;
        }
        // 没上传过桌面图标预览图：不直接调起选图器，先把「实景预览」这条路说清楚
        new AppAlertDialogBuilder(this)
                .setTitle(R.string.edit_preview_toggle)
                .setMessage(R.string.edit_launcher_preview_missing)
                .setPositiveButton(R.string.edit_launcher_preview_upload,
                        (dialog, which) -> pickLauncherScreenshot())
                .setNegativeButton(R.string.close, null)
                .show();
    }

    /** 调起相册选一张首页截图（桌面图标预览的底图）；选完存成全局底图，以后不用再选。 */
    private void pickLauncherScreenshot() {
        PickVisualMediaRequest.Builder builder = new PickVisualMediaRequest.Builder();
        builder.setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE);
        shotLauncher.launch(builder.build());
    }

    /**
     * 顶栏「⋯」：重置取景 / 成品图格式两行。
     * 同窗口玻璃浮层，往按钮下方弹、右对齐 —— 与此刻页那个「⋯」菜单同一套实现
     * （{@link StageGlassView} 吃 {@link GlassSource}，Android 13+ 出玻璃，低版本退半透底）。
     */
    private void showEditMore() {
        if (loading || confirmRunning) {
            return;
        }
        if (editMoreOverlay != null) {
            dismissEditMore();
            return;
        }
        ViewGroup root = findViewById(R.id.edit_root);
        View more = findViewById(R.id.btn_more);
        if (root == null || more == null) {
            return;
        }
        StageGlassView glass = new StageGlassView(this);
        glass.setOrientation(LinearLayout.VERTICAL);
        glass.setCornerRadiusPx(dp(18));
        glass.setClickable(true);

        View content = getLayoutInflater().inflate(R.layout.popup_edit_more, glass, false);
        TextView formatRow = content.findViewById(R.id.row_full_format);
        formatRow.setText(formatEntryText());
        applyMoreRowStyle(content.findViewById(R.id.row_reset_crop));
        applyMoreRowStyle(formatRow);
        glass.addView(content);
        glass.setSource(glassSource);

        content.findViewById(R.id.row_reset_crop).setOnClickListener(v -> {
            dismissEditMore();
            if (loading || confirmRunning) {
                return;
            }
            cropView.resetCrop();
            Toast.makeText(this, R.string.edit_reset_crop_done, Toast.LENGTH_SHORT).show();
        });
        formatRow.setOnClickListener(v -> {
            dismissEditMore();
            showFormatPicker();
        });

        content.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int width = content.getMeasuredWidth();
        int height = content.getMeasuredHeight();
        FrameLayout overlay = new FrameLayout(this);
        overlay.setClickable(true);
        overlay.setOnClickListener(v -> dismissEditMore());
        FrameLayout.LayoutParams menuParams = new FrameLayout.LayoutParams(width, height,
                Gravity.TOP | Gravity.LEFT);
        overlay.addView(glass, menuParams);
        root.addView(overlay, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        // 同窗口坐标：顶边贴按钮下沿、右沿贴按钮右沿，并给窗口边缘留 8dp。
        int[] pos = new int[2];
        int[] rootPos = new int[2];
        more.getLocationInWindow(pos);
        root.getLocationInWindow(rootPos);
        int margin = dp(8);
        int x = pos[0] - rootPos[0] + more.getWidth() - width;
        int y = pos[1] - rootPos[1] + more.getHeight() + margin;
        int maxX = Math.max(margin, root.getWidth() - width - margin);
        int maxY = Math.max(margin, root.getHeight() - height - margin);
        menuParams.leftMargin = Math.max(margin, Math.min(x, maxX));
        menuParams.topMargin = Math.max(margin, Math.min(y, maxY));
        glass.setLayoutParams(menuParams);
        editMoreOverlay = overlay;
        editMoreGlass = glass;
    }

    private void dismissEditMore() {
        ViewGroup overlay = editMoreOverlay;
        StageGlassView glass = editMoreGlass;
        editMoreOverlay = null;
        editMoreGlass = null;
        if (glass != null) {
            glass.setSource(null);
        }
        if (overlay != null && overlay.getParent() instanceof ViewGroup) {
            ((ViewGroup) overlay.getParent()).removeView(overlay);
        }
    }

    /** 菜单行的水波纹底：圆角白底 + 半透白波纹（与此刻页那个「⋯」菜单同款）。 */
    private void applyMoreRowStyle(View row) {
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.RECTANGLE);
        mask.setCornerRadius(dp(10));
        mask.setColor(Color.WHITE);
        row.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, mask));
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void requestHomePreview() {
        if (loading || confirmRunning) {
            return;
        }
        if (!WallSwitchService.isActive(this)) {
            new AppAlertDialogBuilder(this)
                    .setTitle(R.string.home_preview_title)
                    .setMessage(R.string.home_preview_inactive)
                    .setPositiveButton(R.string.home_preview_screenshot,
                            (dialog, which) -> toggleLauncherPreview())
                    .setNegativeButton(R.string.cancel, null)
                    .show();
            return;
        }
        if (Settings.canDrawOverlays(this)) {
            startHomePreview(true);
            return;
        }
        new AppAlertDialogBuilder(this)
                .setTitle(R.string.home_preview_permission_title)
                .setMessage(R.string.home_preview_permission_message)
                .setPositiveButton(R.string.home_preview_authorize, (dialog, which) -> {
                    try {
                        overlayPermissionLauncher.launch(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:" + getPackageName())));
                    } catch (ActivityNotFoundException e) {
                        startHomePreview(false);
                    }
                })
                .setNeutralButton(R.string.home_preview_watch_only,
                        (dialog, which) -> startHomePreview(false))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void startHomePreview(boolean withRemote) {
        if (loading || confirmRunning || isFinishing() || isDestroyed()) {
            return;
        }
        if (!WallSwitchService.isActive(this)) {
            Toast.makeText(this, R.string.home_preview_inactive, Toast.LENGTH_LONG).show();
            return;
        }
        final File file = sourceFile;
        final Uri uri = sourceUri;
        final int generation = ++decodeGeneration;
        setLoading(true);
        new Thread(() -> {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
            Bitmap decoded = null;
            try {
                if (uri != null) {
                    decoded = WallpaperStore.decodeCropSource(getApplicationContext(), uri);
                    if (decoded == null) {
                        decoded = WallpaperStore.decodeCropSource(getApplicationContext(),
                                WallpaperStore.getFullFile(getApplicationContext(), itemId));
                    }
                } else {
                    decoded = WallpaperStore.decodeCropSource(getApplicationContext(), file);
                }
            } catch (Exception | OutOfMemoryError ignored) {
            }
            final Bitmap preview = decoded;
            runOnUiThread(() -> {
                if (generation != decodeGeneration || file != sourceFile
                        || !java.util.Objects.equals(uri, sourceUri)
                        || isFinishing() || isDestroyed()) {
                    if (preview != null) {
                        preview.recycle();
                    }
                    return;
                }
                setLoading(false);
                if (!getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)
                        || !getSystemService(PowerManager.class).isInteractive()
                        || getSystemService(KeyguardManager.class).isKeyguardLocked()) {
                    if (preview != null) {
                        preview.recycle();
                    }
                    return;
                }
                float[] frame = cropView.normalizedSourceRect();
                if (preview == null || frame == null) {
                    if (preview != null) {
                        preview.recycle();
                    }
                    Toast.makeText(this, R.string.home_preview_failed, Toast.LENGTH_LONG).show();
                    return;
                }
                previewEntryFrame = new RectF();
                cropView.getVisibleSourceRect(previewEntryFrame);
                previewEntryBrightness = editBrightness;
                previewEntryOverlayVisible = overlay.getVisibility() == View.VISIBLE;
                previewWasStarted = true;
                overlay.setVisibility(View.GONE);
                HomePreview.start(this, this, preview, frame, editBrightness,
                        withRemote, editorReturnIntent());
                if (!withRemote) {
                    Toast.makeText(this, R.string.home_preview_watch_hint, Toast.LENGTH_LONG).show();
                }
                try {
                    startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME));
                } catch (ActivityNotFoundException e) {
                    HomePreview.stop();
                    restorePreviewOverlay();
                    Toast.makeText(this, R.string.home_preview_failed, Toast.LENGTH_LONG).show();
                }
            });
        }, "home-preview-decode").start();
    }

    private Intent editorReturnIntent() {
        return new Intent(this, EditActivity.class).putExtras(getIntent())
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }

    @Override
    public void panBy(float dx, float dy) {
        if (HomePreview.isOwnedBy(this)) {
            cropView.panBy(dx, dy);
            HomePreview.update(cropView.normalizedSourceRect());
        }
    }

    @Override
    public void zoomBy(float factor) {
        if (HomePreview.isOwnedBy(this)) {
            cropView.zoomBy(factor);
            HomePreview.update(cropView.normalizedSourceRect());
        }
    }

    @Override
    public void restoreEntryFrame() {
        if (!HomePreview.isOwnedBy(this)) {
            return;
        }
        if (previewEntryFrame != null) {
            cropView.restoreSourceRect(previewEntryFrame);
        }
        // 实景预览里点「撤销并返回」：亮度也退回进预览那一刻的值
        setBrightness(previewEntryBrightness);
    }

    @Override
    public void returnToEditor() {
        if (!HomePreview.isOwnedBy(this)) {
            return;
        }
        HomePreview.stop();
        if (!isFinishing() && !isDestroyed()) {
            startActivity(editorReturnIntent());
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (HomePreview.isOwnedBy(this)) {
            HomePreview.stop();
        }
        restorePreviewOverlay();
    }

    private void restorePreviewOverlay() {
        if (previewWasStarted) {
            overlay.setVisibility(previewEntryOverlayVisible ? View.VISIBLE : View.GONE);
            previewWasStarted = false;
        }
    }

    private void applyEditorFrame() {
        if (pendingEditorFrame == null || cropView.getWidth() == 0 || cropView.getHeight() == 0
                || cropView.getSourceWidth() == 0 || cropView.getSourceHeight() == 0) {
            return;
        }
        float[] frame = pendingEditorFrame;
        pendingEditorFrame = null;
        int w = cropView.getSourceWidth();
        int h = cropView.getSourceHeight();
        cropView.restoreSourceRect(new RectF(frame[0] * w, frame[1] * h, frame[2] * w, frame[3] * h));
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        saveEditorState(outState);
    }

    @Override
    public Object onRetainCustomNonConfigurationInstance() {
        // 遥控器在 Activity 停止后仍可调取景，旋转时不能只用之前 onStop 存的旧框。
        Bundle state = new Bundle();
        saveEditorState(state);
        return state;
    }

    private void saveEditorState(Bundle state) {
        float[] frame = cropView.normalizedSourceRect();
        state.putFloatArray("edit_frame", frame != null ? frame : pendingEditorFrame);
        state.putBoolean("edit_overlay_visible", previewWasStarted ? previewEntryOverlayVisible
                : overlay.getVisibility() == View.VISIBLE);
        state.putFloat("edit_brightness", editBrightness);
    }

    /** 读取全局底图（解码可能几十毫秒，放后台线程）。 */
    private void loadSavedOverlayAsync() {
        if (overlay == null) {
            return;
        }
        new Thread(() -> {
            final Bitmap saved = LauncherPreviewOverlay.loadSaved(EditActivity.this);
            if (saved == null) {
                return;
            }
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || overlay == null) {
                    // 位图归全局缓存管（下一张的编辑页还要复用），页面没了也不能回收
                    return;
                }
                overlay.setScreenshot(saved);
            });
        }, "overlay-load").start();
    }

    /** 页内直接选图（还没设过全局底图时）：后台抠图 → 存成全局底图 → 叠加显示。 */
    private void onShotPicked(Uri uri) {
        if (uri == null) {
            return;
        }
        Toast.makeText(this, R.string.launcher_overlay_processing, Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            final Bitmap keyed = LauncherPreviewOverlay.keyedFromUri(this, uri);
            // 顺手存成全局底图：以后进裁剪页就不用再选
            final boolean saved = keyed != null && LauncherPreviewOverlay.save(this, keyed);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || overlay == null) {
                    if (keyed != null) {
                        keyed.recycle();
                    }
                    return;
                }
                if (keyed == null) {
                    Toast.makeText(this, R.string.launcher_overlay_failed, Toast.LENGTH_SHORT).show();
                    return;
                }
                overlay.setScreenshot(keyed);
                overlay.setVisibility(View.VISIBLE);
                if (saved) {
                    Toast.makeText(this, R.string.launcher_overlay_saved, Toast.LENGTH_SHORT).show();
                }
            });
        }, "overlay-key").start();
    }
}
