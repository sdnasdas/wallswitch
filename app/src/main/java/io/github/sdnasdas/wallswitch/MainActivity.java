package io.github.sdnasdas.wallswitch;

import android.Manifest;
import android.animation.ValueAnimator;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.TypedArray;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.text.InputType;
import android.text.Layout;
import android.util.DisplayMetrics;
import android.util.LruCache;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.NumberPicker;
import android.widget.PopupWindow;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.splashscreen.SplashScreen;
import androidx.core.view.WindowCompat;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.LinearSmoothScroller;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.ViewPager2;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton;
import com.google.android.material.imageview.ShapeableImageView;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.shape.ShapeAppearanceModel;
import com.google.android.material.tabs.TabLayout;
import com.google.android.material.textfield.TextInputLayout;

import java.io.File;
import java.io.FileInputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * 主界面 v3.134：单 Activity + 底部三栏。
 * <ul>
 *   <li><b>此刻</b>：整屏壁纸舞台 —— 整屏等比呈现当前在屏那张成品图（fitCenter，零裁切零变形），
 *       控件全浮在图上：左上分面胶囊（免费态两个并排图标不可切 / PRO 态可切换）、右上切换日志，
 *       底部是三颗控制键 + 「⋯」（快捷设置 / 一键设置）、库名、规则行（点开切换配置）与「下次切换」一行；
 *       没配好时整屏是空白底 + 单步引导卡。</li>
 *   <li><b>图库</b>：库卡片两列网格，点进库详情（三列壁纸网格 + 「设为桌面 / 设为锁屏」），
 *       点一张进全屏单张详情（调整取景 / 设为桌面 / 改标题 / 删除）；长按进多选。</li>
 *   <li><b>设置</b>：{@link SettingsFragment}（原左侧抽屉）。</li>
 * </ul>
 * 原来藏在手势里的操作都换成了看得见的入口：双击切换 → 三颗键；拖头像设库 → 「设为桌面」；
 * 点库名改名 → 铅笔；长按排序 → 「⋯ → 调整顺序」；删除态 → 长按多选；长按三颗圆键 → 详情页动作条；
 * 长按 ＋ → 来源面板；抽屉里的长按清除 → 点开后的「清除」。
 */
public class MainActivity extends AppCompatActivity {

    // SharedPreferences 文件名
    private static final String PREFS_NAME = "settings";
    // 相册单次多选上限
    private static final int MAX_PICK = 50;
    // 通知权限提示是否已弹过的记录 key（避免每次打开应用都打扰）
    private static final String KEY_NOTIFY_PROMPTED = "notify_prompted";
    private static final String STATE_TAB = "tab";
    private static final String STATE_LIB_OPEN = "lib_open";
    private static final String STATE_LOG_OPEN = "log_open";
    private static final String STATE_SETTINGS_SCREEN = "settings_screen";
    private static final String STATE_SETTINGS_TITLE = "settings_title";
    private static final String STATE_STAGE_FOR_HOME = "stage_for_home";
    // 底部导航统一使用悬浮胶囊
    private static final int CAPSULE_NAV_HEIGHT_DP = 58;

    ActivityResultLauncher<PickVisualMediaRequest> pickLauncher;
    // 相册多选回调转给 ImportController（注册仍须在 Activity 生命周期内）
    // 通知权限请求（Android 13+ 自动切换提示需要 POST_NOTIFICATIONS）
    ActivityResultLauncher<String> notifyPermissionLauncher;
    /** 读取系统壁纸存档用（Android 13+ 是 READ_MEDIA_IMAGES，低版本 READ_EXTERNAL_STORAGE） */
    ActivityResultLauncher<String> savePermLauncher;
    // 全局「桌面图标预览底图」的单张选图（选一次、抠图后存应用目录，之后裁剪页直接复用）
    ActivityResultLauncher<PickVisualMediaRequest> overlayLauncher;
    // 设置页「视频转 Live」的单段选视频（选完交裁剪页，产出直接进相册，不落壁纸库）
    ActivityResultLauncher<PickVisualMediaRequest> liveVideoLauncher;
    // 详情页切换原图方式（复制 → 仅链接需重新选相册原图；缺原图关联原图）
    ActivityResultLauncher<PickVisualMediaRequest> relinkOriginalLauncher;
    // SAF 导出目录选择（ACTION_OPEN_DOCUMENT_TREE）
    ActivityResultLauncher<Uri> exportDirLauncher;
    /** 详情页正在改原图方式的条目与目标方式（true = 仅链接相册）。 */
    private String relinkTargetId;
    private boolean relinkLinkOnly;
    // 还原：用户直接指一个备份包（ACTION_OPEN_DOCUMENT，每次现授临时读权限，不依赖卸载前那个目录授权）
    ActivityResultLauncher<String[]> restoreZipLauncher;
    // 还原兜底：让用户把默认目录授给我们（SAF 目录授权不受属主限制，卸载清了 MediaStore 条目也能列出）
    ActivityResultLauncher<Uri> restoreTreeLauncher;
    SharedPreferences prefs;
    /** 保存当前壁纸 / 读备份包时的不可关闭进度弹窗（showProgress/dismissTakeoverProgress 管理）。 */
    private androidx.appcompat.app.AlertDialog takeoverProgress;
    // 库详情正在看的库 id（也兼作「上次查看的库」，导入壁纸时的目标库）
    private String currentLibId;
    /** 整理动作的三档（{@link #applyOrganizeChange} 的 kind）：复制只挂归属，移动摘挂各一次，移出可能删文件。 */
    static final int ORGANIZE_COPY = 1;
    static final int ORGANIZE_MOVE = 2;
    static final int ORGANIZE_REMOVE = 3;

    // ---- 页面骨架 ----
    private BottomNavigationView bottomNav;
    private LiquidGlassView navGlass;
    View pageNow, pageGallery, pageRanking, pageLibrary, pageSettings, pageSettingsSecondary,
            pageDetail, pageLog, selectionBar;
    private int currentTab;
    UiMotion motion;
    UiImages images;
    boolean detailOpen;
    boolean logOpen;
    private String settingsSecondaryKey;
    private String settingsSecondaryTitle;
    /** 图库那一栏现在停在库详情（true）还是库卡片网格（false）。 */
    boolean libraryOpen;
    /** 最近一次系统栏避让尺寸（左、上、右、下），底部那档随底栏显隐换人垫。 */
    private final int[] barInsets = new int[4];

    // ---- 此刻（整屏壁纸舞台） ----
    private StageViews stageViews;
    private StageBackdrop stageBackdrop;
    private GlassSource stageSource;
    private View stageMoreOverlay;
    private StageGlassView stageMoreGlass;
    private final List<StageGlassView> stageGlass = new ArrayList<>();
    /** 舞台现在展示哪一面：PRO 态跟着左上角那枚胶囊走，免费态恒为桌面。 */
    private boolean stageForHome = true;
    /** 引导卡是否露着：露着时整屏是空白底，不放控制键、展签、「⋯」与切换日志。 */
    private boolean stageGuideVisible;
    /** 沉浸全屏：单击壁纸空白处进，只留壁纸与右上角那枚编辑键；再点一下壁纸或按返回键退出。 */
    private boolean stageImmersive;
    /** 舞台上现在有没有一张成品图可看（引导态 / 未设置库时没有，点了也不进沉浸）。 */
    private boolean stageHasImage;
    private int stageGuideStep = 1;
    private String stageBlurKey;
    /** 舞台当前绑的那张成品图 id（尺寸变了要按新尺寸重算预模糊底）。 */
    private String stageImageId;
    /** 当前舞台展示那张的显示亮度（交叉淡入时旧层仍沿用上一张的亮度）。 */
    private float stageBrightness = 1f;
    /** 「下次切换」那半句相对时间每 30 秒跳一次字，只在页面可见时跑。 */
    private final Handler stageTicker = new Handler(Looper.getMainLooper());
    private final Runnable stageTick = new Runnable() {
        @Override
        public void run() {
            if (currentTab != R.id.nav_now || stageViews == null || stageGuideVisible) {
                return;
            }
            bindNextLine(stageFace());
            stageTicker.postDelayed(this, 30_000L);
        }
    };
    private BottomSheetDialog quickSheet;
    private BottomSheetDialog pinnedSheet;
    private List<LibraryStore.Library> quickLibs = new ArrayList<>();
    private QuickPickAdapter quickPickAdapter;
    private String quickLibId;

    // ---- 图库 / 库详情 / 单张详情 ----
    MaterialToolbar libraryToolbar, detailToolbar;
    private RecyclerView libraryRecycler;
    WallpaperAdapter wallpaperAdapter;
    private GridLayoutManager wallpaperLayout;
    /** 库内「整理」态拖动排序的拖拽器（与图库那套同一做法，落位即写回 library.json）。 */
    private ItemTouchHelper wallpaperSortHelper;
    /** 上次库详情顶栏所处的态（0 普通 / 1 多选 / 2 整理），只在切态时做淡入过渡。 */
    private int lastWallpaperToolbarMode = -1;
    private int wallpaperColumns = 2;
    private int wallpaperFilter;
    /** 日志/此刻卡跳库时待定位的壁纸；只按 id 记，不靠列表下标。 */
    private String pendingLocateLibId;
    private String pendingLocateWallpaperId;
    private int locateGeneration;
    private long locateDeadline;
    private final Handler locateHandler = new Handler(Looper.getMainLooper());
    private RecyclerView.OnScrollListener locateScrollListener;
    private Runnable locateScrollFallback;
    private int locateTargetPosition;
    private String detailLibId;
    private boolean detailUsesFilter;
    /** 正在后台上屏（设为桌面/锁屏）：详情与快捷设置共用，期间禁掉重复触发。 */
    boolean settingWallpaper;
    ViewPager2 detailPager;
    private DetailAdapter detailAdapter;
    private DetailInfoDrawer detailInfoDrawer;

    // ---- 全屏切换记录页（控件/快照/卡片 adapter 都在 SwitchLogController） ----
    final SwitchLogController log = new SwitchLogController(this);

    // ---- 单张详情的实况播放（播放器/播放层/起播参数都在 LivePlayerController） ----
    final LivePlayerController live = new LivePlayerController(this);

    // ---- 单张详情的桌面图标预览（单击画面开关，与裁剪页同一张全局底图） ----
    LauncherPreviewOverlay detailOverlay;
    boolean detailPreview;
    // 还没设过底图时单击画面会去相册选；选完回来要接着把预览打开，而从设置页选的不用
    boolean overlayPickForDetail;

    // 缩略图（方形 JPEG）缓存与大图（预览卡 / 详情页按屏降采样的成品图）缓存
    private final LruCache<String, Bitmap> thumbs = new LruCache<String, Bitmap>(16 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };
    final LruCache<String, Bitmap> previews = new LruCache<String, Bitmap>(48 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };
    final ExecutorService imageLoader = Executors.newFixedThreadPool(2);
    // 日志看图的旧解码路径也要服从图片修订；只在主线程提交缓存。
    long imageEpoch;
    long imageClearEpoch;
    private final Map<String, Long> imageRevisions = new HashMap<>();
    private final java.util.WeakHashMap<View, CellInfo> cellInfos = new java.util.WeakHashMap<>();

    // ---- 检查更新（状态/轮询/弹窗都在 UpdateController） ----
    final UpdateController update = new UpdateController(this);
    // ---- 通知/存档权限与电池优化白名单 ----
    final PermissionHelper perm = new PermissionHelper(this);
    // ---- 桌面接管与保存当前壁纸 ----
    final TakeoverController takeover = new TakeoverController(this);
    // ---- 桌面图标预览底图 ----
    final LauncherOverlayController overlay = new LauncherOverlayController(this);
    // ---- 导入管线（相册/分享/直链/批量） ----
    final ImportController importer = new ImportController(this);
    // ---- 备份/还原/导出/清理 ----
    final BackupController backup = new BackupController(this);
    // ---- 设为壁纸/删除/一键设置 ----
    final WallpaperActions actions = new WallpaperActions(this);
    // ---- 图库页（库卡片网格/三态/排序/删库） ----
    final GalleryController gallery = new GalleryController(this);
    // ---- 排行榜页（桌面/锁屏上屏次数排行，数据在 WallpaperStats） ----
    final RankingController ranking = new RankingController(this);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        SplashScreen.installSplashScreen(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        readSharedImportIntent(getIntent());
        // 注册系统相册多选（PickVisualMedia，无需存储权限）
        pickLauncher = registerForActivityResult(
                new ActivityResultContracts.PickMultipleVisualMedia(MAX_PICK),
                this::onPicked);
        notifyPermissionLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestPermission(),
                this::onNotifyPermissionResult);
        savePermLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestPermission(),
                this::onSavePermissionResult);
        overlayLauncher = registerForActivityResult(
                new ActivityResultContracts.PickVisualMedia(), this::onOverlayPicked);
        liveVideoLauncher = registerForActivityResult(
                new ActivityResultContracts.PickVisualMedia(), this::onLiveVideoPicked);
        relinkOriginalLauncher = registerForActivityResult(
                new ActivityResultContracts.PickVisualMedia(), this::onRelinkOriginalPicked);
        exportDirLauncher = registerForActivityResult(
                new ActivityResultContracts.OpenDocumentTree(), this::onExportDirPicked);
        restoreZipLauncher = registerForActivityResult(
                new ActivityResultContracts.OpenDocument(), this::onRestoreZipPicked);
        restoreTreeLauncher = registerForActivityResult(
                new ActivityResultContracts.OpenDocumentTree(), this::onRestoreTreePicked);

        bottomNav = findViewById(R.id.bottom_nav);
        navGlass = findViewById(R.id.nav_glass);
        pageNow = findViewById(R.id.page_now);
        pageGallery = findViewById(R.id.page_gallery);
        pageRanking = findViewById(R.id.page_ranking);
        pageLibrary = findViewById(R.id.page_library);
        pageSettings = findViewById(R.id.page_settings);
        pageSettingsSecondary = findViewById(R.id.page_settings_secondary);
        pageLog = findViewById(R.id.page_switch_log);
        pageDetail = findViewById(R.id.page_detail);
        selectionBar = findViewById(R.id.selection_bar);
        currentTab = R.id.nav_now;
        motion = new UiMotion(this);
        images = new UiImages(this, imageLoader, thumbs, previews, motion::whenIdle, motion::discard);
        motion.setLayers(findViewById(R.id.main_root), pageSettingsSecondary, pageLog, pageLibrary, pageDetail);
        motion.setTab(pageNow, () -> { });

        setupInsets();
        setupNowPage();
        setupGalleryPage();
        setupRankingPage();
        setupLibraryPage();
        setupDetailPage();
        setupSwitchLogPage();
        setupSettingsSecondaryPage();
        setupSelectionBar();
        setupBackPressed();
        if (getSupportFragmentManager().findFragmentById(R.id.settings_container) == null) {
            getSupportFragmentManager().beginTransaction()
                    .replace(R.id.settings_container, new SettingsFragment())
                    .commitNow();
        }

        // 默认开启且尚未授权时，首次打开应用请求一次通知权限（已请求过就不再打扰）
        if (SwitchNotifier.isEnabled(this) && !prefs.getBoolean(KEY_NOTIFY_PROMPTED, false)
                && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            prefs.edit().putBoolean(KEY_NOTIFY_PROMPTED, true).apply();
            notifyPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
        }
        // 电池优化引导（荣耀等机型避免后台被杀）
        maybePromptBattery();
        maybeShowMetaNotice();
        maybePromptRestore();
        update.checkOnLaunch();

        int tab = savedInstanceState == null ? R.id.nav_now
                : savedInstanceState.getInt(STATE_TAB, R.id.nav_now);
        if (savedInstanceState != null) {
            stageForHome = savedInstanceState.getBoolean(STATE_STAGE_FOR_HOME, true);
        }
        bottomNav.setSelectedItemId(tab);
        showTab(tab, false);
        setupNavigation();
        if (savedInstanceState != null) {
            // 日志是库页的底层：先恢复日志，再把库页恢复在它上面。
            if (savedInstanceState.getBoolean(STATE_LOG_OPEN, false)) {
                log.restoreSwitchLog();
            }
            if (savedInstanceState.getBoolean(STATE_LIB_OPEN, false)
                    && currentLib() != null) {
                libraryOpen = true;
                refreshList();
                motion.restore(pageLibrary);
            }
            if (tab == R.id.nav_settings) {
                settingsSecondaryKey = savedInstanceState.getString(STATE_SETTINGS_SCREEN);
                settingsSecondaryTitle = savedInstanceState.getString(STATE_SETTINGS_TITLE);
                if (settingsSecondaryKey != null) {
                    ensureSettingsSecondary(settingsSecondaryKey);
                    setSettingsSecondaryTitle(settingsSecondaryTitle);
                    motion.restore(pageSettingsSecondary);
                }
            }
        }

        // 老版本缩略图（长边 256 的等比图）在方格上会被放大发虚：
        // 后台一次性重做成「中心正方形 + 按屏幕取边长」，做完清缓存重绑一次
        new Thread(() -> {
            List<String> changed = WallpaperStore.regenerateThumbs(getApplicationContext());
            if (!changed.isEmpty()) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    for (String id : changed) {
                        evictImages(id);
                    }
                    motion.whenIdle("refresh", this::refreshCurrentPage);
                });
            }
        }, "thumb-regen").start();
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(STATE_TAB, currentTab);
        outState.putBoolean(STATE_LIB_OPEN, libraryOpen);
        outState.putBoolean(STATE_LOG_OPEN, log.isOpenOrPending());
        outState.putString(STATE_SETTINGS_SCREEN, settingsSecondaryKey);
        outState.putString(STATE_SETTINGS_TITLE, settingsSecondaryTitle);
        outState.putBoolean(STATE_STAGE_FOR_HOME, stageForHome);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        readSharedImportIntent(intent);
        // 已经在前台时不会再走 onResume（分屏多窗口下可能如此），这就在这里接着处理
        if (getLifecycle().getCurrentState().isAtLeast(
                androidx.lifecycle.Lifecycle.State.RESUMED)) {
            consumeSharedImport();
        }
    }

    @Override
    protected void onPause() {
        // 离开前台（进裁剪页、切走、锁屏）就把实况停掉，播放器与解码器一并释放
        stopLive();
        stopStageTicker();
        super.onPause();
    }

    @Override
    protected void onStop() {
        dismissStageMore();
        // 退到后台后未完成的定位/平滑滚动不留到下一次恢复再猜。
        clearPendingLocate();
        if (wallpaperAdapter != null) {
            wallpaperAdapter.clearLocateHighlight();
        }
        motion.finish();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        // 菜单开着时重建（切深色、改字号）不能留下挂在旧窗口上的浮层 / PopupWindow。
        dismissStageMore();
        dismissSelectionMore();
        clearPendingLocate();
        if (wallpaperAdapter != null) {
            wallpaperAdapter.clearLocateHighlight();
        }
        super.onDestroy();
        stopLive();
        images.close();
        motion.close();
        update.dispose();
        imageLoader.shutdownNow();
    }

    // 经典底栏负责导航条内边距，胶囊在浮层留出系统栏间距。
    private void setupInsets() {
        InsetsHelper.edgeToEdge(this);
        final View detailTop = findViewById(R.id.detail_top);
        final View detailBottom = findViewById(R.id.detail_bottom);
        final View detailDrawer = findViewById(R.id.detail_info_drawer);
        // <include android:id="page_switch_log"> 会覆盖被包含布局根上的 log_root id，
        // 不能再按 log_root 查（会是 null，第一次分发 insets 就启动崩溃）。pageLog 就是那棵根。
        final View logRoot = pageLog;
        findViewById(R.id.app_root).setOnApplyWindowInsetsListener((v, insets) -> {
            int[] b = InsetsHelper.bars(insets);
            System.arraycopy(b, 0, barInsets, 0, 4);
            applyBottomInset();
            detailTop.setPadding(b[0], b[1], b[2], 0);
            detailBottom.setPadding(b[0], dp(32), b[2], b[3]);
            detailDrawer.setPadding(b[0], 0, b[2], b[3]);
            pageLibrary.setPadding(b[0], b[1], b[2], b[3]);
            pageSettingsSecondary.setPadding(b[0], b[1], b[2], b[3]);
            logRoot.setPadding(b[0], b[1], b[2], b[3]);
            // 悬浮胶囊离手势条 16dp：底边距随系统栏高度补
            ViewGroup.MarginLayoutParams sel = (ViewGroup.MarginLayoutParams) selectionBar.getLayoutParams();
            if (sel.bottomMargin != b[3] + dp(16)) {
                sel.bottomMargin = b[3] + dp(16);
                selectionBar.setLayoutParams(sel);
            }
            return insets;
        });
    }

    // 浮层的避让留在滚动内容里，不能用页面 padding 再造一块固定底区。
    private void applyBottomInset() {
        boolean barShown = bottomNav.getVisibility() == View.VISIBLE
                || selectionBar.getVisibility() == View.VISIBLE;
        // 一级页统一钻到状态栏下（与此刻页一致）：根布局不再垫状态栏，那截由各页自己的底色铺满，
        // 切页时它跟着页面一起淡入淡出 —— 否则此刻是壁纸、别页是窗口底色，切换会在状态栏那一截突然变色。
        // 各页内容仍从状态栏下方开始，由 applyPageTopInset 自己垫。
        // 沉浸全屏时底栏已收起，底部也不能再垫系统栏内边距（壁纸要铺到屏幕最底）
        int bottom = barShown || stageImmersive ? 0 : barInsets[3];
        findViewById(R.id.main_root).setPadding(barInsets[0], 0, barInsets[2], bottom);
        applyPageTopInset(pageGallery);
        applyPageTopInset(pageRanking);
        applyPageTopInset(pageSettings);
        ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) navGlass.getLayoutParams();
        int bottomMargin = barInsets[3] + dp(12);
        if (lp.bottomMargin != bottomMargin) {
            lp.bottomMargin = bottomMargin;
            navGlass.setLayoutParams(lp);
        }
        int glass = bottomNav.getVisibility() == View.VISIBLE ? View.VISIBLE : View.GONE;
        if (navGlass.getVisibility() != glass) {
            navGlass.setVisibility(glass);
        }
        int inset = floatingNavInset();
        applyStageInsets();
        if (gallery.isInitialized()) {
            gallery.setBottomInset(inset);
        }
        ranking.setBottomInset(inset);
        androidx.fragment.app.Fragment settings = getSupportFragmentManager()
                .findFragmentById(R.id.settings_container);
        if (settings instanceof SettingsFragment) {
            ((SettingsFragment) settings).updateBottomPadding();
        }
    }

    /** 此刻之外的一级页自己垫状态栏：底色铺满那截，内容从状态栏下方开始。 */
    private void applyPageTopInset(View page) {
        if (page == null || page.getPaddingTop() == barInsets[1]) {
            return;
        }
        page.setPadding(page.getPaddingLeft(), barInsets[1], page.getPaddingRight(),
                page.getPaddingBottom());
    }

    int floatingNavInset() {
        if (bottomNav.getVisibility() != View.VISIBLE) {
            return 0;
        }
        ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) navGlass.getLayoutParams();
        return Math.max(dp(CAPSULE_NAV_HEIGHT_DP), bottomNav.getHeight()) + lp.bottomMargin;
    }

    /**
     * 舞台的避让：成品图从屏幕顶端铺起，顶栏浮层自己把状态栏让出来；
     * 底部浮层与引导卡让开底栏胶囊，底部遮罩按舞台高度取 45%。
     */
    private void applyStageInsets() {
        if (stageViews == null) {
            return;
        }
        stageViews.top.setPadding(dp(12), barInsets[1] + dp(4), dp(6), 0);
        // 沉浸全屏那枚编辑键与顶栏同一套避让
        ViewGroup.MarginLayoutParams editLp =
                (ViewGroup.MarginLayoutParams) stageViews.edit.getLayoutParams();
        int editTop = barInsets[1] + dp(4);
        if (editLp.topMargin != editTop) {
            editLp.topMargin = editTop;
            stageViews.edit.setLayoutParams(editLp);
        }
        int bottom = floatingNavInset() + dp(10);
        stageViews.bottom.setPadding(dp(16), dp(8), dp(16), bottom);
        ViewGroup.MarginLayoutParams guide =
                (ViewGroup.MarginLayoutParams) stageViews.guide.getLayoutParams();
        if (guide.bottomMargin != bottom) {
            guide.bottomMargin = bottom;
            stageViews.guide.setLayoutParams(guide);
        }
        int stageHeight = pageNow.getHeight();
        if (stageHeight > 0) {
            View scrim = pageNow.findViewById(R.id.stage_scrim_bottom);
            ViewGroup.LayoutParams scrimLp = scrim.getLayoutParams();
            int want = Math.round(stageHeight * 0.45f);
            if (scrimLp.height != want) {
                scrimLp.height = want;
                scrim.setLayoutParams(scrimLp);
            }
        }
    }

    /**
     * 状态栏一律透明：那截由各页自己的底色铺满（此刻是壁纸、别页是页面底色），
     * 切页时跟着页面一起淡入淡出，不会出现「状态栏那一截突然变色」的割裂。
     * 图标明暗：舞台露着时恒为白色（壁纸明暗不定），其余按主题深浅色。
     */
    private void syncStageSystemBars() {
        boolean stage = currentTab == R.id.nav_now && !detailOpen && !libraryOpen
                && !log.isOpenOrPending() && settingsSecondaryKey == null;
        Window window = getWindow();
        window.setStatusBarColor(Color.TRANSPARENT);
        WindowCompat.getInsetsController(window, window.getDecorView())
                .setAppearanceLightStatusBars(stage ? false
                        : getResources().getBoolean(R.bool.light_system_bars));
    }

    /** 底部导航统一使用悬浮胶囊外观。 */
    void applyBottomNavStyle() {
        // 菜单到四栏起，BottomNavigationView 默认（LABEL_VISIBILITY_AUTO）只给选中项出文字；
        // 四个词都是两个字放得下，强制全部常显。
        bottomNav.setLabelVisibilityMode(
                com.google.android.material.bottomnavigation.LabelVisibilityMode.LABEL_VISIBILITY_LABELED);
        bottomNav.setBackground(null);
        bottomNav.setElevation(0f);
        bottomNav.setItemTextAppearanceActive(R.style.TextAppearance_Ws_NavLabel);
        bottomNav.setItemTextAppearanceInactive(R.style.TextAppearance_Ws_NavLabel);
        bottomNav.setItemTextAppearanceActiveBoldEnabled(false);
        bottomNav.setItemIconTintList(getColorStateList(R.color.bottom_nav_capsule_icon));
        bottomNav.setItemTextColor(getColorStateList(R.color.bottom_nav_capsule_text));
        bottomNav.setItemActiveIndicatorEnabled(false);
        bottomNav.setMinimumHeight(dp(CAPSULE_NAV_HEIGHT_DP));
        bottomNav.setItemIconSize(dp(28));
        // 图标贴顶、文字贴底，间距 = 高度 - 上下内边距；按真机截图量出约 7dp，上下留白相等
        bottomNav.setItemPaddingTop(dp(6.5f));
        bottomNav.setItemPaddingBottom(dp(11.5f));
        applyBottomInset();
    }

    /** 设置页拨动开发用 PRO 开关：立刻按新的权益重绑此刻页两卡。 */
    void onDevProModeChanged() {
        refreshNowPage();
    }


    int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    // ==================== 导航 ====================

    private void setupNavigation() {
        navGlass.setSource(findViewById(R.id.page_host));
        bottomNav.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (b - t != ob - ot) {
                applyBottomInset();
            }
        });
        bottomNav.setOnItemSelectedListener(item -> {
            showTab(item.getItemId(), true);
            return true;
        });
        // 已选中项再次点击：图库回库列表；此刻切换首页当前展示的作用面。
        // 从其他页切回此刻走 OnItemSelected，不会触发这里，因此不会误切作用面。
        bottomNav.setOnItemReselectedListener(item -> {
            if (item.getItemId() == R.id.nav_gallery && libraryOpen) {
                closeLibrary();
            } else if (item.getItemId() == R.id.nav_now && currentTab == R.id.nav_now) {
                selectStageFace(!stageForHome);
            }
        });
        // 系统栏高度由 navGlass 的 bottomMargin 统一避让，底栏自身不再追加底部内边距。
        bottomNav.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(), 0);
            return insets;
        });
        bottomNav.requestApplyInsets();
        applyBottomNavStyle();
    }

    private void showTab(int id, boolean animate) {
        dismissStageMore();
        if (currentTab != id) {
            log.cancelPendingOpen();
            if (settingsSecondaryKey != null) {
                closeSettingsSecondary();
            }
            if (libraryOpen) {
                closeLibrary();
            }
        }
        if (wallpaperAdapter.isOrganizeMode()) {
            exitOrganizeMode();
        }
        if (wallpaperAdapter.isSortMode()) {
            exitWallpaperSortMode(false);
        }
        if (gallery.inMode()) {
            gallery.exitGalleryMode();
        }
        View target = id == R.id.nav_gallery ? pageGallery
                : id == R.id.nav_ranking ? pageRanking
                : id == R.id.nav_settings ? pageSettings : pageNow;
        currentTab = id;
        updateBottomNav();
        syncStageSystemBars();
        startStageTicker();
        Runnable prepare = () -> {
            android.os.Trace.beginSection("ui.page.prepare");
            try {
                if (id == R.id.nav_gallery) {
                    gallery.refreshLibs();
                } else if (id == R.id.nav_ranking) {
                    ranking.refreshRanking();
                } else if (id == R.id.nav_settings) {
                    androidx.fragment.app.Fragment fragment = getSupportFragmentManager()
                            .findFragmentById(R.id.settings_container);
                    if (fragment instanceof SettingsFragment) {
                        ((SettingsFragment) fragment).refreshAll();
                    }
                } else {
                    refreshNowPage();
                }
            } finally {
                android.os.Trace.endSection();
            }
        };
        if (animate) {
            motion.replace(target, prepare, () -> {
                if (id == R.id.nav_settings) return settingsReady(R.id.settings_container);
                if (id == R.id.nav_ranking) return ranking.prepareVisible();
                return id != R.id.nav_gallery || gallery.prepareVisible();
            });
        } else {
            motion.setTab(target, prepare);
        }
    }

    private boolean settingsReady(int container) {
        androidx.fragment.app.Fragment fragment = getSupportFragmentManager().findFragmentById(container);
        return fragment instanceof SettingsFragment && ((SettingsFragment) fragment).isContentReady();
    }

    private boolean bottomNavSecondary() {
        return gallery.inMode()
                || wallpaperAdapter.isOrganizeMode()
                || wallpaperAdapter.isSortMode()
                || stageImmersive;
    }

    /** 图库多选/排序、库内多选用动作模式顶替底部三栏；全屏二级覆盖页不改变它。 */
    void updateBottomNav() {
        // 进程重建时设置页的 Fragment 会在 super.onCreate 里就跑完 onCreatePreferences，
        // 那时骨架还没 findViewById、两个 adapter 也还没建，先放过（onCreate 末尾会再算一次）。
        if (bottomNav == null || !gallery.isInitialized() || wallpaperAdapter == null) {
            return;
        }
        boolean secondary = bottomNavSecondary();
        int target = secondary ? View.GONE : View.VISIBLE;
        navGlass.animate().cancel();
        if (bottomNav.getVisibility() == target) {
            if (!secondary) {
                navGlass.setVisibility(View.VISIBLE);
                navGlass.setAlpha(1f);
                navGlass.setTranslationY(0f);
            }
            applyBottomInset();
            return;
        }
        if (!bottomNav.isLaidOut() || !navGlass.isLaidOut() || !ValueAnimator.areAnimatorsEnabled()) {
            bottomNav.setVisibility(target);
            navGlass.setVisibility(target);
            navGlass.setAlpha(1f);
            navGlass.setTranslationY(0f);
            applyBottomInset();
            return;
        }
        if (secondary) {
            // 先整体淡出下沉，再真正隐藏并同步底栏内边距，避免瞬间消失造成内容跳动
            navGlass.animate().alpha(0f).translationY(dp(14)).setDuration(150L)
                    .setInterpolator(new AccelerateInterpolator())
                    .withEndAction(() -> {
                        if (bottomNavSecondary() && bottomNav.getVisibility() == View.VISIBLE) {
                            bottomNav.setVisibility(View.GONE);
                            navGlass.setVisibility(View.GONE);
                            navGlass.setAlpha(1f);
                            navGlass.setTranslationY(0f);
                            applyBottomInset();
                        }
                    }).start();
        } else {
            bottomNav.setVisibility(View.VISIBLE);
            navGlass.setVisibility(View.VISIBLE);
            navGlass.setAlpha(0f);
            navGlass.setTranslationY(dp(14));
            applyBottomInset();
            navGlass.animate().alpha(1f).translationY(0f).setDuration(220L)
                    .setInterpolator(new DecelerateInterpolator()).start();
        }
    }

    void openLibrary(String libId) {
        openLibrary(libId, null);
    }

    /** 日志/此刻卡专用：进原库并定位这一张；目标不在原库时明确提示，不拿别的库顶包。 */
    void openLibraryAndLocate(String libId, String wallpaperId) {
        WallpaperStore.Item item = wallpaperId == null ? null : WallpaperStore.get(this, wallpaperId);
        if (item == null) {
            Toast.makeText(this, R.string.locate_gone, Toast.LENGTH_SHORT).show();
            return;
        }
        // 「全部壁纸」是虚拟库，没有可进入的库详情；落到它剩下的第一个真实归属。
        if (LibraryStore.isAll(libId)) {
            libId = null;
            for (String owner : item.libIds) {
                if (!LibraryStore.isVirtual(owner) && LibraryStore.get(this, owner) != null) {
                    libId = owner;
                    break;
                }
            }
        }
        LibraryStore.Library lib = LibraryStore.get(this, libId);
        if (lib == null || !item.inLib(lib.id)) {
            Toast.makeText(this, R.string.locate_gone, Toast.LENGTH_SHORT).show();
            return;
        }
        // 库页是当前页之上的全屏覆盖层：先切底栏页，日志/首页会留在下面，返回即可原路露出。
        openLibrary(lib.id, item.id);
    }

    private void openLibrary(String libId, String locateWallpaperId) {
        if (LibraryStore.get(this, libId) == null) {
            return;
        }
        clearPendingLocate();
        wallpaperAdapter.clearLocateHighlight();
        log.cancelPendingOpen();
        currentLibId = libId;
        wallpaperFilter = 0;
        prefs.edit().putString(LibraryStore.KEY_CURRENT_LIB, libId).apply();
        libraryOpen = true;
        syncStageSystemBars();
        if (locateWallpaperId == null) {
            libraryRecycler.scrollToPosition(0);
        }
        refreshList();
        libraryRecycler.post(this::syncAddFab);
        // 数据身份已同步即可进覆盖页；图片/列表绑定各自后台完成，不再让转场等它们。
        motion.show(pageLibrary, wallpaperAdapter::isDataReady);
        if (locateWallpaperId != null) {
            pendingLocateLibId = libId;
            pendingLocateWallpaperId = locateWallpaperId;
            locateGeneration++;
            locateDeadline = SystemClock.uptimeMillis() + 2000L;
            motion.whenIdle("library-locate", this::tryLocatePendingWallpaper);
        }
    }

    /** 等进库转场结束后按 id 重查下标；数据尚未发布时在超时前继续等。 */
    private void tryLocatePendingWallpaper() {
        final String libId = pendingLocateLibId;
        final String wallpaperId = pendingLocateWallpaperId;
        final int generation = locateGeneration;
        if (libId == null || wallpaperId == null || locateScrollListener != null) {
            return;
        }
        if (!libraryOpen || pageLibrary.getVisibility() != View.VISIBLE
                || !libId.equals(currentLibId())) {
            clearPendingLocate();
            return;
        }
        if (SystemClock.uptimeMillis() > locateDeadline) {
            clearPendingLocate();
            Toast.makeText(this, R.string.locate_timeout, Toast.LENGTH_SHORT).show();
            return;
        }
        int itemIndex = wallpaperAdapter.positionOf(wallpaperId);
        if (itemIndex < 0) {
            WallpaperStore.Item item = WallpaperStore.get(this, wallpaperId);
            if (item == null || !item.inLib(libId)) {
                clearPendingLocate();
                Toast.makeText(this, R.string.locate_gone, Toast.LENGTH_SHORT).show();
            } else {
                // 条目还在、只是列表数据还没发布：等到发布后再定位，不误报“已删除”。
                libraryRecycler.postOnAnimation(() -> {
                    if (generation == locateGeneration) tryLocatePendingWallpaper();
                });
            }
            return;
        }
        if (libraryRecycler.hasPendingAdapterUpdates() || libraryRecycler.isLayoutRequested()) {
            libraryRecycler.postOnAnimation(() -> {
                if (generation == locateGeneration) tryLocatePendingWallpaper();
            });
            return;
        }
        startLocateSmoothScroll(itemIndex + wallpaperAdapter.headerOffset(),
                libId, wallpaperId, generation);
    }

    /** 快速但可见地滑到目标；适配器下标 = 条目下标 + 头部占位（最近删除没有头部）。 */
    private void startLocateSmoothScroll(int position, String libId,
                                         String wallpaperId, int generation) {
        removeLocateScrollListener();
        locateTargetPosition = position;
        // 必须先停旧滚动再注册监听：否则 stopScroll 的同步 IDLE 会被当成新滚动已结束。
        libraryRecycler.stopScroll();
        if (!ValueAnimator.areAnimatorsEnabled()) {
            locateDeadline = SystemClock.uptimeMillis() + 1200L;
            wallpaperLayout.scrollToPositionWithOffset(position, dp(16));
            libraryRecycler.post(() -> finishLocateWallpaper(libId, wallpaperId, generation));
            return;
        }

        // 距离只在起滚时量一次：scroller 每个 seek step 都问速度，不能在回调里反复遍历子视图。
        final int travelPx = locateTravelPx(position);
        final float screens = travelPx / (float) Math.max(1, libraryRecycler.getHeight());
        final float msPerPixel = 25f / getResources().getDisplayMetrics().densityDpi
                * locateSpeedFactor(screens);
        long fallbackMs = estimateLocateFallbackMs(travelPx, msPerPixel);
        locateDeadline = SystemClock.uptimeMillis() + fallbackMs;
        locateScrollListener = new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    finishLocateIfIdle(libId, wallpaperId, generation);
                }
            }
        };
        libraryRecycler.addOnScrollListener(locateScrollListener);
        locateScrollFallback = () -> {
            if (generation != locateGeneration) return;
            removeLocateScrollListener();
            clearPendingLocate();
            Toast.makeText(this, R.string.locate_timeout, Toast.LENGTH_SHORT).show();
        };
        libraryRecycler.postDelayed(locateScrollFallback, fallbackMs);

        LinearSmoothScroller scroller = new LinearSmoothScroller(this) {
            @Override
            protected float calculateSpeedPerPixel(DisplayMetrics displayMetrics) {
                // 约 25ms/英寸：80 张库约 1 秒内滑到；近距离按 locateSpeedFactor 放慢，过程仍清楚可见。
                return msPerPixel;
            }

            @Override
            protected void onTargetFound(@NonNull View targetView, RecyclerView.State state,
                                         @NonNull Action action) {
                int dy = targetView.getTop() - libraryRecycler.getPaddingTop() - dp(16);
                action.update(0, dy, locateSettleMs(screens), null);
            }
        };
        scroller.setTargetPosition(position);
        wallpaperLayout.startSmoothScroll(scroller);
        libraryRecycler.postDelayed(() -> finishLocateIfIdle(libId, wallpaperId, generation), 50L);
    }

    /** 目标距当前首行的滚动距离（像素）；首行取不到时按第 1 行算。 */
    private int locateTravelPx(int position) {
        int firstVisible = wallpaperLayout.findFirstVisibleItemPosition();
        if (firstVisible <= 0) firstVisible = 1;
        int rows = Math.max(1, Math.abs(position - firstVisible) / wallpaperColumns);
        int cell = Math.max(1, libraryRecycler.getWidth() / wallpaperColumns);
        return rows * cell;
    }

    /** 一屏内放慢到 1.8 倍（过程看得清），三屏以上回到原速，中间线性过渡。 */
    private static float locateSpeedFactor(float screens) {
        if (screens <= 1f) {
            return 1.8f;
        }
        if (screens >= 3f) {
            return 1f;
        }
        return 1.8f - 0.4f * (screens - 1f);
    }

    /** 收尾时长：近距离 140ms、远距离 260ms，同样按屏数线性过渡。 */
    private static int locateSettleMs(float screens) {
        if (screens <= 1f) {
            return 140;
        }
        if (screens >= 3f) {
            return 260;
        }
        return Math.round(140 + 60 * (screens - 1f));
    }

    private long estimateLocateFallbackMs(int travelPx, float msPerPixel) {
        long travelMs = (long) (travelPx * msPerPixel);
        return Math.max(900L, Math.min(3000L, travelMs + 600L));
    }

    private void finishLocateIfIdle(String libId, String wallpaperId, int generation) {
        if (generation != locateGeneration || libraryRecycler.getScrollState() != RecyclerView.SCROLL_STATE_IDLE) {
            return;
        }
        // 监听留到最终高亮前：旧 settling 的伪 IDLE 或 holder 未就绪都不能提前收尾。
        libraryRecycler.post(() -> finishLocateWallpaper(libId, wallpaperId, generation));
    }

    private void finishLocateWallpaper(String libId, String wallpaperId, int generation) {
        if (generation != locateGeneration || !libraryOpen || !libId.equals(currentLibId())) {
            clearPendingLocate();
            return;
        }
        if (SystemClock.uptimeMillis() > locateDeadline) {
            clearPendingLocate();
            Toast.makeText(this, R.string.locate_timeout, Toast.LENGTH_SHORT).show();
            return;
        }
        if (libraryRecycler.getScrollState() != RecyclerView.SCROLL_STATE_IDLE) {
            return;
        }
        int itemIndex = wallpaperAdapter.positionOf(wallpaperId);
        if (itemIndex < 0) {
            clearPendingLocate();
            Toast.makeText(this, R.string.locate_gone, Toast.LENGTH_SHORT).show();
            return;
        }
        int position = itemIndex + wallpaperAdapter.headerOffset();
        if (position != locateTargetPosition) {
            startLocateSmoothScroll(position, libId, wallpaperId, generation);
            return;
        }
        RecyclerView.ViewHolder holder = libraryRecycler.findViewHolderForAdapterPosition(position);
        if (holder == null) {
            libraryRecycler.postOnAnimation(() -> finishLocateWallpaper(libId, wallpaperId, generation));
            return;
        }
        clearPendingLocate();
        wallpaperAdapter.animateLocateHighlight(holder.itemView, wallpaperId, position);
    }

    private void removeLocateScrollListener() {
        if (locateScrollListener != null) {
            libraryRecycler.removeOnScrollListener(locateScrollListener);
            locateScrollListener = null;
        }
        if (locateScrollFallback != null) {
            libraryRecycler.removeCallbacks(locateScrollFallback);
            locateScrollFallback = null;
        }
    }

    private void clearPendingLocate() {
        pendingLocateLibId = null;
        pendingLocateWallpaperId = null;
        locateGeneration++;
        locateDeadline = 0L;
        removeLocateScrollListener();
        libraryRecycler.stopScroll();
    }

    void closeLibrary() {
        final boolean logBelow = log.isOpenOrPending();
        clearPendingLocate();
        wallpaperAdapter.clearLocateHighlight();
        exitOrganizeMode();
        exitWallpaperSortMode(false);
        closeDetail();
        libraryOpen = false;
        syncStageSystemBars();
        refreshLibs();
        motion.hide(pageLibrary);
        motion.whenIdle("library-close", () -> {
            if (libraryOpen) {
                return;
            }
            // 覆盖层撤掉后按真正露出的页面刷新：日志重新读盘，此刻/图库刷新当前内容。
            if (logBelow && log.isOpenOrPending()) {
                refreshSwitchLogKeepingPosition();
            } else {
                refreshCurrentPage();
            }
        });
    }

    void onCurrentLibraryDeleted() {
        currentLibId = null;
        prefs.edit().remove(LibraryStore.KEY_CURRENT_LIB).apply();
        if (libraryOpen) {
            closeLibrary();
        }
    }

    private void setupSettingsSecondaryPage() {
        MaterialToolbar toolbar = findViewById(R.id.toolbar_settings_secondary);
        toolbar.setNavigationOnClickListener(v -> closeSettingsSecondary());
    }

    void openSettingsSecondary(String key, CharSequence title) {
        if (key == null || key.equals(settingsSecondaryKey)) {
            return;
        }
        settingsSecondaryKey = key;
        settingsSecondaryTitle = title == null ? "" : title.toString();
        syncStageSystemBars();
        ensureSettingsSecondary(key);
        setSettingsSecondaryTitle(settingsSecondaryTitle);
        motion.show(pageSettingsSecondary, () -> settingsReady(R.id.settings_secondary_container));
    }

    private void ensureSettingsSecondary(String key) {
        androidx.fragment.app.Fragment fragment = getSupportFragmentManager()
                .findFragmentById(R.id.settings_secondary_container);
        if (fragment instanceof SettingsFragment) {
            ((SettingsFragment) fragment).showScreen(key);
        } else {
            getSupportFragmentManager().beginTransaction()
                    .replace(R.id.settings_secondary_container, SettingsFragment.secondary(key))
                    .commitNow();
        }
    }

    private void setSettingsSecondaryTitle(CharSequence title) {
        ((MaterialToolbar) findViewById(R.id.toolbar_settings_secondary)).setTitle(title);
    }

    private void closeSettingsSecondary() {
        settingsSecondaryKey = null;
        settingsSecondaryTitle = null;
        syncStageSystemBars();
        motion.hide(pageSettingsSecondary);
        motion.whenIdle("settings-home", this::refreshSettings);
    }

    /**
     * 返回键/返回手势的分层：详情 → 库内多选 → 库覆盖页 → 日志 → 图库多选/排序 → 非「此刻」栏回「此刻」。
     */
    private void setupBackPressed() {
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (stageMoreOverlay != null) {
                    dismissStageMore();
                    return;
                }
                if (stageImmersive) {
                    setStageImmersive(false);
                    return;
                }
                if (detailOpen) {
                    if (detailInfoDrawer != null && detailInfoDrawer.isOpen()) {
                        closeDetailInfoDrawer();
                        return;
                    }
                    if (detailPreview) {
                        exitDetailPreview();
                        return;
                    }
                    closeDetail();
                    return;
                }
                // 库页直接盖在日志/首页/图库之上，先关最上层；日志仍保留在下面。
                if (libraryOpen) {
                    if (wallpaperAdapter.isOrganizeMode()) {
                        exitOrganizeMode();
                    } else if (wallpaperAdapter.isSortMode()) {
                        exitWallpaperSortMode(false);
                    } else {
                        closeLibrary();
                    }
                    return;
                }
                if (log.isOpenOrPending()) {
                    closeSwitchLogPage();
                    return;
                }
                if (gallery.inMode()) {
                    gallery.exitGalleryMode();
                    return;
                }
                if (settingsSecondaryKey != null) {
                    closeSettingsSecondary();
                    return;
                }
                if (currentTab != R.id.nav_now) {
                    bottomNav.setSelectedItemId(R.id.nav_now);
                    return;
                }
                // 交回系统默认行为（退出 App）。默认动作若只是把任务切到后台、没销毁本实例
                // （部分 ROM 如此），这个回调必须立刻恢复启用，否则分层永久失效
                setEnabled(false);
                getOnBackPressedDispatcher().onBackPressed();
                setEnabled(true);
            }
        });
    }

    /** 按当前所在页刷新：库详情先看库还在不在。 */
    void refreshCurrentPage() {
        // 删除/移走当前详情必须先处理；普通页面刷新等导航空闲后按 key 合并。
        if (detailOpen) {
            pruneDetailItems();
        }
        if (motion.isRunning()) {
            motion.whenIdle("refresh", this::refreshCurrentPage);
            return;
        }
        if (libraryOpen) {
            if (currentLib() == null) {
                closeLibrary();
                return;
            }
            refreshList();
        } else if (log.isOpenOrPending()) {
            refreshSwitchLogKeepingPosition();
        } else if (currentTab == R.id.nav_gallery) {
            refreshLibs();
        } else if (currentTab == R.id.nav_settings) {
            refreshSettings();
        } else {
            refreshNowPage();
        }
        if (detailOpen && !libraryOpen) {
            refreshDetail();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        syncStageSystemBars();
        startStageTicker();
        // 自愈：每次回到应用都核对一遍排定（槽位配置没变时走 KEEP，不碰系统里已有的周期格子）
        TimerScheduler.scheduleAll(this);
        // 最近删除每天清理一次（到期清理，WorkManager 周期任务）
        WallpaperStore.scheduleTrashCleanup(this);
        // 时段换库的边界任务同样核对一遍（指纹相同不重排；被 ROM 清掉时这里补上）
        LibScheduler.rescheduleAll(this);
        // 打开应用同样是“设备活跃”时机：后台补跑被 Doze/ROM 冻结而漏掉的定时切换
        new Thread(() -> {
            Context app = getApplicationContext();
            if (Switcher.lockFollowsHome(app)) {
                Switcher.syncLockToHome(app);
            }
            final boolean did = TimerScheduler.catchUp(app)
                    | LibScheduler.catchUp(app);
            if (did) {
                runOnUiThread(() -> {
                    if (!isFinishing()) {
                        refreshCurrentPage();
                    }
                });
            }
        }, "app-catchup").start();
        // 上屏统计（v3.202）：当前这张若已停留满 5 分钟且没结算过，回到前台当场记一笔
        WallpaperStats.settleVisible(this, true);
        WallpaperStats.settleVisible(this, false);
        WidgetProvider.updateWidget(this);
        // 通知不跨重启存活、也可能被 ROM 清掉：回到应用时兜底补发/刷新常驻通知
        StatusNotifier.update(this);
        // 通知上那颗一键设置开关可能在后台被人拨过：回来对一次此刻页卡片的态
        refreshPinnedCard();
        // 从安装页/安装授权页返回：更新那一行按当前下载状态重刷
        update.refreshOnResume();
        if (consumeSharedImport()) {
            return;
        }
        List<String> pending = WallpaperStore.pendingInbox(this);
        if (!pending.isEmpty()) {
            // 批量落盘/选择弹窗进行中：别让 onResume 抢先弹逐张编辑页
            if (importer.busy()) {
                return;
            }
            // 还有待编辑项：继续逐张处理（取景完成后在编辑页里选库）
            openEdit(pending.get(0));
            return;
        }
        // 裁剪页这次动过哪一张，就只重解那一张（缩略图与大图两份缓存都摘掉）
        String touched = EditActivity.lastTouchedId;
        if (touched != null) {
            EditActivity.lastTouchedId = null;
            evictImages(touched);
        }
        refreshCurrentPage();
    }

    void evictImages(String id) {
        imageEpoch++;
        imageRevisions.put(id, imageRevision(id) + 1);
        images.evict(id);
        if (id.equals(live.playingId())) {
            stopLive();
        }
    }

    long imageRevision(String id) {
        return imageRevisions.getOrDefault(id, 0L);
    }

    void clearImages() {
        imageEpoch++;
        imageClearEpoch++;
        imageRevisions.clear();
        cellInfos.clear();
        stopLive();
        images.clear();
    }

    // ==================== 图片加载 / 列表快照 ====================

    void unbindImageTree(View view) {
        images.unbind(view);
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                unbindImageTree(group.getChildAt(i));
            }
        }
    }

    private record CellInfo(String id, long revision, UiImages.Info info) { }

    private void bindCellInfo(View owner, String id, boolean organize,
                              java.util.function.BiConsumer<View, UiImages.Info> apply) {
        CellInfo cached = cellInfos.get(owner);
        if (!id.equals(owner.getTag()) || cached == null || !id.equals(cached.id)
                || cached.revision != imageRevision(id)) {
            cellInfos.remove(owner);
            owner.findViewById(R.id.tv_full_format).setVisibility(View.GONE);
            owner.findViewById(R.id.tv_live_badge).setVisibility(View.GONE);
        } else {
            applyCellInfo(owner, cached.info, organize);
        }
        images.metadata(owner, id, apply);
    }

    private void applyCellInfo(View owner, UiImages.Info info, boolean organize) {
        String id = (String) owner.getTag();
        cellInfos.put(owner, new CellInfo(id, imageRevision(id), info));
        TextView format = owner.findViewById(R.id.tv_full_format);
        format.setVisibility(organize || info.jpeg == null ? View.GONE : View.VISIBLE);
        if (info.jpeg != null) {
            format.setText(info.jpeg ? R.string.fmt_badge_jpeg : R.string.fmt_badge_png);
        }
        owner.findViewById(R.id.tv_live_badge).setVisibility(info.live ? View.VISIBLE : View.GONE);
    }

    /** 不保存可变 Item/Library 引用，避免同 id 的标题、归属和封面变化漏刷。 */
    record DisplayRow(String id, List<?> fields) { }

    static DisplayRow displayRow(String id, Object... fields) {
        return new DisplayRow(id, java.util.Arrays.asList(fields));
    }

    private List<DisplayRow> wallpaperRows(List<WallpaperStore.Item> items) {
        List<DisplayRow> rows = new ArrayList<>();
        for (WallpaperStore.Item item : items) {
            rows.add(displayRow(item.id, item.title, item.libId, new ArrayList<>(item.libIds),
                    item.srcWidth, item.srcHeight, item.cropLeft, item.cropTop, item.cropRight,
                    item.cropBottom, imageRevision(item.id), imageClearEpoch,
                    Switcher.inUseWhere(this, item.id), item.favorite, item.brightness));
        }
        return rows;
    }

    static DiffUtil.DiffResult diffRows(List<DisplayRow> before, List<DisplayRow> after) {
        return DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override public int getOldListSize() { return before.size(); }
            @Override public int getNewListSize() { return after.size(); }
            @Override public boolean areItemsTheSame(int oldPos, int newPos) {
                return before.get(oldPos).id.equals(after.get(newPos).id);
            }
            @Override public boolean areContentsTheSame(int oldPos, int newPos) {
                return before.get(oldPos).equals(after.get(newPos));
            }
        });
    }

    /** 按长边上限做 2 的幂降采样解码（只为看，不写盘）。 */
    private static Bitmap decodeBounded(File file, int maxSide) {
        if (file == null || !file.isFile()) {
            return null;
        }
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
            int longSide = Math.max(bounds.outWidth, bounds.outHeight);
            if (longSide <= 0) {
                return null;
            }
            int sample = 1;
            while (longSide / (sample * 2) >= maxSide) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            return BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
        } catch (OutOfMemoryError | Exception e) {
            return null;
        }
    }

    /** 成品图宽高各半解码（点日志看图小窗用，长边约 1400）：读头算出一半再喂 decodeBounded。 */
    static Bitmap decodeFullHalf(Context app, String id) {
        File file = WallpaperStore.getFullFile(app, id);
        if (file == null || !file.isFile()) {
            return null;
        }
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
        int longSide = Math.max(bounds.outWidth, bounds.outHeight);
        return longSide <= 0 ? null : decodeBounded(file, longSide / 2);
    }

    // ==================== 此刻 ====================

    /** 此刻页的整屏舞台：成品图 + 浮在上面的顶栏、展签与控制键（PRO 态可在桌面 / 锁屏两面之间切换）。 */
    private final class StageViews {
        final ImageView image, blur, fading;
        final View top, bottom, scrimTop, scrimBottom, faceFree, facePro, segHome, segLock,
                log, more, edit, guide;
        final ImageButton prev, pause, nextBtn;
        final TextView lib, rule, nextAbs, nextRel, queue;

        StageViews(View root) {
            image = root.findViewById(R.id.img_stage);
            blur = root.findViewById(R.id.img_stage_blur);
            fading = root.findViewById(R.id.img_stage_prev);
            top = root.findViewById(R.id.stage_top);
            bottom = root.findViewById(R.id.stage_bottom);
            scrimTop = root.findViewById(R.id.stage_scrim_top);
            scrimBottom = root.findViewById(R.id.stage_scrim_bottom);
            faceFree = root.findViewById(R.id.face_free);
            facePro = root.findViewById(R.id.face_pro);
            segHome = root.findViewById(R.id.seg_home);
            segLock = root.findViewById(R.id.seg_lock);
            log = root.findViewById(R.id.btn_stage_log);
            more = root.findViewById(R.id.btn_stage_more);
            edit = root.findViewById(R.id.btn_stage_edit);
            guide = root.findViewById(R.id.card_guide);
            prev = root.findViewById(R.id.btn_stage_prev);
            pause = root.findViewById(R.id.btn_stage_pause);
            nextBtn = root.findViewById(R.id.btn_stage_next);
            lib = root.findViewById(R.id.tv_stage_lib);
            rule = root.findViewById(R.id.tv_stage_rule);
            nextAbs = root.findViewById(R.id.tv_stage_next_abs);
            nextRel = root.findViewById(R.id.tv_stage_next_rel);
            queue = root.findViewById(R.id.tv_stage_queue);
        }
    }

    private void setupNowPage() {
        stageViews = new StageViews(pageNow);
        stageBackdrop = new StageBackdrop(pageNow);
        collectStageGlass(pageNow);
        stageSource = pageNow.findViewById(R.id.stage_source);
        for (StageGlassView glass : stageGlass) {
            glass.setBackdrop(stageBackdrop);
            glass.setSource(stageSource);
        }
        // 相对时间跳字不影响排版：按最长文案把宽度预留出来
        String longest = getString(R.string.now_next_rel,
                getString(R.string.now_next_rel_hours_minutes, 23, 59));
        stageViews.nextRel.setMinWidth(
                (int) Math.ceil(stageViews.nextRel.getPaint().measureText(longest)) + 1);

        stageViews.log.setOnClickListener(v -> showSwitchLog());
        stageViews.more.setOnClickListener(v -> showStageMore());
        stageViews.edit.setOnClickListener(v -> openStagePreview());
        stageViews.segHome.setOnClickListener(v -> selectStageFace(true));
        stageViews.segLock.setOnClickListener(v -> selectStageFace(false));
        // 单击壁纸空白处：进/出沉浸全屏（只留壁纸与右上角那枚编辑键）
        stageViews.image.setOnClickListener(v -> {
            if (stageImmersive) {
                setStageImmersive(false);
            } else if (stageHasImage) {
                setStageImmersive(true);
            }
        });
        // 整屏长按保留给老用户：与规则行同一个「切换配置」面板
        stageViews.image.setOnLongClickListener(v -> {
            showSlotSettingsSheet(stageFace());
            return true;
        });
        // 单击、长按与上滑统一走手势识别：手指划过触摸阈值后不再算单击，
        // 明显上滑则打开配置面板，避免随手一划就进入纯享模式。
        final int touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();
        final int swipeDistance = Math.max(dp(64), touchSlop * 2);
        android.view.GestureDetector stageGestures = new android.view.GestureDetector(this,
                new android.view.GestureDetector.SimpleOnGestureListener() {
                    private boolean handled;

                    @Override
                    public boolean onDown(MotionEvent e) {
                        handled = false;
                        return true;
                    }

                    @Override
                    public boolean onSingleTapUp(MotionEvent e) {
                        if (!handled) {
                            stageViews.image.performClick();
                        }
                        return true;
                    }

                    @Override
                    public void onLongPress(MotionEvent e) {
                        if (!handled) {
                            handled = true;
                            stageViews.image.performLongClick();
                        }
                    }

                    @Override
                    public boolean onScroll(MotionEvent e1, MotionEvent e2,
                            float distanceX, float distanceY) {
                        if (handled || e1 == null || e2 == null) {
                            return true;
                        }
                        float dx = e2.getX() - e1.getX();
                        float up = e1.getY() - e2.getY();
                        if (up >= swipeDistance && up > Math.abs(dx) * 1.25f) {
                            handled = true;
                            showSlotSettingsSheet(stageFace());
                        }
                        return true;
                    }
                });
        stageViews.image.setOnTouchListener((v, event) -> {
            stageGestures.onTouchEvent(event);
            return true;
        });
        stageViews.lib.setOnClickListener(v -> openScopeLibrary(stageFace()));
        stageViews.rule.setOnClickListener(v -> showSlotSettingsSheet(stageFace()));
        stageViews.prev.setOnClickListener(v -> slotSwitchPrev(stageFace()));
        stageViews.pause.setOnClickListener(v -> toggleSlotPause(stageFace()));
        stageViews.nextBtn.setOnClickListener(v -> slotSwitchNow(stageFace()));
        stageViews.queue.setOnClickListener(v -> showQueueCancelDialog());
        stageViews.guide.findViewById(R.id.btn_guide_go).setOnClickListener(v -> onGuideGo());
        // 舞台尺寸变了（首帧布局、转屏、分屏）避让与预模糊底都要跟着重算
        pageNow.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (b - t != ob - ot || r - l != or - ol) {
                applyStageInsets();
                requestStageBlur(stageImageId);
            }
        });
    }

    private void collectStageGlass(View root) {
        if (root instanceof StageGlassView) {
            stageGlass.add((StageGlassView) root);
        }
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectStageGlass(group.getChildAt(i));
            }
        }
    }

    /** 舞台现在展示哪一面：免费态只有桌面一面，PRO 态跟着左上角那枚胶囊走。 */
    private boolean stageFace() {
        return !ProGate.isPro(this) || stageForHome;
    }

    private void selectStageFace(boolean forHome) {
        if (!ProGate.isPro(this) || stageForHome == forHome) {
            return;
        }
        stageForHome = forHome;
        bindStage();
    }

    void refreshNowPage() {
        refreshTakeoverUi();
    }

    /** 两面预览卡重绑（老名字留着：切换、改槽位、改配色之后各处都调它）。 */
    void refreshSlotCards() {
        bindStage();
    }

    /** 绑舞台：整屏那张成品图 + 浮在上面的展签与控制键；引导态下整屏留空白底。 */
    private void bindStage() {
        if (stageViews == null) {
            return;
        }
        StageViews v = stageViews;
        boolean pro = ProGate.isPro(this);
        boolean forHome = stageFace();
        v.faceFree.setVisibility(pro ? View.GONE : View.VISIBLE);
        v.facePro.setVisibility(pro ? View.VISIBLE : View.GONE);
        v.segHome.setSelected(forHome);
        v.segLock.setSelected(!forHome);
        stageHasImage = false;
        if (stageGuideVisible) {
            clearStageImage();
            return;
        }

        LibraryStore.Library lib = LibraryStore.slotLib(this, forHome);
        boolean paused = LibraryStore.slotPaused(this, forHome);
        v.pause.setImageResource(paused ? R.drawable.ic_play : R.drawable.ic_pause);
        v.pause.setContentDescription(
                getString(paused ? R.string.design_resume_switch : R.string.design_pause_switch));
        float controlAlpha = lib == null ? 0.35f : 1f;
        v.prev.setEnabled(lib != null);
        v.pause.setEnabled(lib != null);
        v.nextBtn.setEnabled(lib != null);
        v.prev.setAlpha(controlAlpha);
        v.pause.setAlpha(controlAlpha);
        v.nextBtn.setAlpha(controlAlpha);
        bindNextLine(forHome);

        if (lib == null) {
            v.lib.setText(R.string.now_unset_lib);
            v.rule.setText(R.string.now_unset_desc);
            clearStageImage();
            return;
        }
        v.lib.setText(lib.name);
        v.rule.setText(ruleLine(forHome));
        String id = slotThumbId(lib.id, forHome);
        if (id == null) {
            clearStageImage();
            return;
        }
        // 整屏展示要按屏幕长边解码（沿用 widthPixels 会把竖图降采样糊掉）
        DisplayMetrics dm = getResources().getDisplayMetrics();
        float brightness = WallpaperStore.brightnessOf(this, id);
        // 换面 / 换图走交叉淡入：旧图先挪到 fading 那层压着，等新图到位再把它淡出
        boolean cross = !id.equals(stageImageId) && v.image.getDrawable() != null;
        Drawable old = cross ? v.image.getDrawable() : null;
        if (cross) {
            v.fading.setColorFilter(BrightnessFilter.colorFilter(stageBrightness));
            v.fading.setImageDrawable(old);
        }
        stageImageId = id;
        stageHasImage = true;
        applyStageBrightness(brightness);
        images.full(v.image, id, "s:", Math.max(dm.widthPixels, dm.heightPixels));
        requestStageBlur(id);
        if (cross) {
            fadeOutStageFading(old);
        }
    }

    private void clearStageImage() {
        stageImageId = null;
        stageHasImage = false;
        stageBrightness = 1f;
        stageViews.fading.animate().cancel();
        stageViews.fading.setVisibility(View.GONE);
        stageViews.fading.setColorFilter(null);
        stageViews.fading.setImageDrawable(null);
        stageViews.image.setTag(null);
        stageViews.image.setColorFilter(null);
        stageViews.image.setImageDrawable(null);
        stageViews.blur.setColorFilter(null);
        if (stageBackdrop != null) {
            stageBackdrop.brightness = 1f;
        }
        for (StageGlassView glass : stageGlass) {
            glass.invalidate();
        }
        requestStageBlur(null);
    }

    /** 把舞台当前图的亮度滤镜同步到主图、预模糊底与玻璃控件（只压暗画面，不压暗文字/控件）。 */
    private void applyStageBrightness(float brightness) {
        stageBrightness = WallpaperStore.normalizeBrightness(brightness);
        if (stageViews != null) {
            BrightnessFilter.apply(stageViews.image, stageBrightness);
            BrightnessFilter.apply(stageViews.blur, stageBrightness);
        }
        if (stageBackdrop != null) {
            stageBackdrop.brightness = stageBrightness;
            for (StageGlassView glass : stageGlass) {
                glass.invalidate();
            }
        }
    }

    /** 交叉淡入：等新图到位（最多等 600ms）后把旧图层淡出，手感跟桌面换壁纸一致。 */
    private void fadeOutStageFading(Drawable old) {
        final ImageView fading = stageViews.fading;
        final ImageView image = stageViews.image;
        final long deadline = SystemClock.uptimeMillis() + 600L;
        fading.animate().cancel();
        fading.setAlpha(1f);
        fading.setVisibility(View.VISIBLE);
        image.post(new Runnable() {
            @Override
            public void run() {
                Drawable now = image.getDrawable();
                if ((now == null || now == old) && SystemClock.uptimeMillis() < deadline) {
                    image.postDelayed(this, 16L);
                    return;
                }
                fading.animate().alpha(0f).setDuration(280L)
                        .withEndAction(() -> {
                            fading.setVisibility(View.GONE);
                            fading.setImageDrawable(null);
                        })
                        .start();
            }
        });
    }

    /** 舞台上的浮层显隐：引导态只留左上角两个图标，沉浸全屏只留右上角那枚编辑键。 */
    private void syncStageChrome() {
        if (stageViews == null) {
            return;
        }
        boolean plain = !stageGuideVisible && !stageImmersive;
        stageViews.top.setVisibility(stageImmersive ? View.GONE : View.VISIBLE);
        stageViews.log.setVisibility(plain ? View.VISIBLE : View.GONE);
        stageViews.bottom.setVisibility(plain ? View.VISIBLE : View.GONE);
        stageViews.scrimTop.setVisibility(stageImmersive ? View.GONE : View.VISIBLE);
        stageViews.scrimBottom.setVisibility(stageImmersive ? View.GONE : View.VISIBLE);
        stageViews.edit.setVisibility(stageImmersive ? View.VISIBLE : View.GONE);
    }

    /** 进/出沉浸全屏：只留壁纸与编辑键，底栏胶囊也一并收起（底部不再留系统栏内边距）。 */
    private void setStageImmersive(boolean on) {
        dismissStageMore();
        if (stageImmersive == on) {
            return;
        }
        stageImmersive = on;
        syncStageChrome();
        updateBottomNav();
    }

    /** 沉浸全屏里那枚编辑键：开单张详情并直接进「桌面图标预览」。 */
    private void openStagePreview() {
        setStageImmersive(false);
        if (!openStageDetail()) {
            Toast.makeText(this, R.string.design_no_preview, Toast.LENGTH_SHORT).show();
            return;
        }
        // 详情页进场放完再进预览：预览要收顶栏/底栏并藏系统栏，和进场动效抢会闪
        motion.whenIdle("stage-preview", this::toggleDetailPreview);
    }

    /** 打开当前这一面在屏那张的单张详情；找不到那张返回 false。 */
    private boolean openStageDetail() {
        boolean forHome = stageFace();
        LibraryStore.Library lib = LibraryStore.slotLib(this, forHome);
        if (lib == null) {
            return false;
        }
        String id = slotThumbId(lib.id, forHome);
        List<WallpaperStore.Item> items = WallpaperStore.loadByLib(this, lib.id);
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).id.equals(id)) {
                openDetail(items, lib.id, i, false);
                return true;
            }
        }
        return false;
    }

    /** 展签的规则行：模式 · 间隔 · 作用面（免费态两面同步，PRO 态只报当前这一面）。 */
    private String ruleLine(boolean forHome) {
        String base = slotIntervalDisplay(forHome);
        if (!ProGate.isPro(this)) {
            return base + " · " + getString(R.string.now_rule_sync);
        }
        return base + " · " + getString(forHome ? R.string.now_rule_home_only : R.string.now_rule_lock_only);
    }

    /** 「下次切换」一行：绝对时间 + 相对时间（相对部分 60% 白）；没排定 / 已暂停 / 事件档只给绝对那半。 */
    private void bindNextLine(boolean forHome) {
        if (stageViews == null) {
            return;
        }
        String abs = "";
        String rel = null;
        if (LibraryStore.slotLibId(this, forHome) != null) {
            if (LibraryStore.slotPaused(this, forHome)) {
                abs = getString(R.string.slot_paused_label);
            } else if (LibraryStore.isEventTrigger(this, forHome)) {
                // 事件档没有定时格子，「尚未排定」会让人以为没生效
                abs = getString(forHome ? R.string.now_next_return : R.string.now_next_screen_off);
            } else {
                long next = TimerScheduler.scopeTrigger(this, forHome);
                if (next < 0) {
                    abs = getString(R.string.now_next_none);
                } else if (next <= System.currentTimeMillis()) {
                    abs = getString(R.string.now_next_overdue);
                } else {
                    abs = getString(R.string.now_next_switch_at, formatClock(next));
                    rel = getString(R.string.now_next_rel, relativeUntil(next));
                }
            }
        }
        stageViews.nextAbs.setText(abs);
        stageViews.nextRel.setText(rel == null ? "" : rel);
        stageViews.nextRel.setVisibility(rel == null ? View.GONE : View.VISIBLE);
        NextSwitchQueue.Entry queued = NextSwitchQueue.get(this, forHome);
        if (queued != null) {
            LibraryStore.Library queuedLib = LibraryStore.get(this, queued.libId);
            stageViews.queue.setText(getString(R.string.now_queue_line,
                    queuedLib == null || queuedLib.name == null
                            ? getString(R.string.queue_lib_missing) : queuedLib.name));
            stageViews.queue.setVisibility(View.VISIBLE);
        } else {
            stageViews.queue.setVisibility(View.GONE);
        }
    }

    /** 此刻页「下一张」状态行点了之后：确认取消这一面的预约。 */
    private void showQueueCancelDialog() {
        final boolean forHome = stageFace();
        NextSwitchQueue.Entry queued = NextSwitchQueue.get(this, forHome);
        if (queued == null) {
            bindNextLine(forHome);
            return;
        }
        new AppAlertDialogBuilder(this)
                .setTitle(R.string.queue_cancel_title)
                .setMessage(R.string.queue_cancel_message)
                .setPositiveButton(R.string.queue_cancel_confirm, (d, w) -> {
                    NextSwitchQueue.clear(this, forHome);
                    bindNextLine(forHome);
                    Toast.makeText(this, R.string.queue_cancelled, Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(R.string.queue_keep, null)
                .show();
    }

    /** 距下次切换还有多久：即将切换 / N 分钟 / N 小时 / N 小时 M 分。 */
    private String relativeUntil(long next) {
        long seconds = Math.max(0, (next - System.currentTimeMillis()) / 1000);
        if (seconds < 60) {
            return getString(R.string.now_next_rel_soon);
        }
        long minutes = seconds / 60;
        if (minutes < 60) {
            return getString(R.string.now_next_rel_minutes, minutes);
        }
        long hours = minutes / 60;
        long rest = minutes % 60;
        return rest == 0
                ? getString(R.string.now_next_rel_hours, hours)
                : getString(R.string.now_next_rel_hours_minutes, hours, rest);
    }

    private void startStageTicker() {
        stageTicker.removeCallbacks(stageTick);
        stageTicker.postDelayed(stageTick, 30_000L);
    }

    private void stopStageTicker() {
        stageTicker.removeCallbacks(stageTick);
    }

    /** 预模糊底：把当前成品图低分辨率解码后按 fitCenter 摆进舞台尺寸（放大即模糊，零实时模糊开销）。 */
    private void requestStageBlur(String id) {
        if (stageBackdrop == null) {
            return;
        }
        if (id == null) {
            stageBlurKey = null;
            applyStageBackdrop(null);
            return;
        }
        int w = pageNow.getWidth() > 0 ? pageNow.getWidth()
                : getResources().getDisplayMetrics().widthPixels;
        int h = pageNow.getHeight() > 0 ? pageNow.getHeight()
                : getResources().getDisplayMetrics().heightPixels;
        final String key = id + "#" + imageRevision(id) + "#" + imageClearEpoch + "#" + w + "x" + h;
        if (key.equals(stageBlurKey)) {
            return;
        }
        stageBlurKey = key;
        final int stageWidth = w;
        final int stageHeight = h;
        new Thread(() -> {
            Bitmap small = decodeBounded(WallpaperStore.getFullFile(this, id), 48);
            Bitmap out = small == null ? null : blurToStage(small, stageWidth, stageHeight);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || !key.equals(stageBlurKey)) {
                    return;
                }
                applyStageBackdrop(out);
            });
        }, "stage-blur").start();
    }

    /** 与成品图同一套 fitCenter 摆放，玻璃里透出的那一块才和下面那张图对得上。 */
    private static Bitmap blurToStage(Bitmap small, int width, int height) {
        Bitmap out = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565);
        Canvas canvas = new Canvas(out);
        canvas.drawColor(Color.BLACK);
        float scale = Math.min(width / (float) small.getWidth(), height / (float) small.getHeight());
        float dw = small.getWidth() * scale;
        float dh = small.getHeight() * scale;
        canvas.drawBitmap(small, null,
                new RectF((width - dw) / 2f, (height - dh) / 2f, (width + dw) / 2f, (height + dh) / 2f),
                new Paint(Paint.FILTER_BITMAP_FLAG));
        return out;
    }

    private void applyStageBackdrop(Bitmap blur) {
        if (stageBackdrop == null || stageViews == null) {
            return;
        }
        stageBackdrop.bitmap = blur;
        stageBackdrop.brightness = stageBrightness;
        stageViews.blur.setImageBitmap(blur);
        BrightnessFilter.apply(stageViews.blur, stageBrightness);
        for (StageGlassView glass : stageGlass) {
            glass.invalidate();
        }
    }

    /** 「⋯」：快捷设置与一键设置两项；同窗口玻璃浮层往按钮上方弹，不往下压住展签。 */
    private void showStageMore() {
        if (stageMoreOverlay != null) {
            dismissStageMore();
            return;
        }
        ViewGroup root = findViewById(R.id.app_root);
        StageGlassView glass = new StageGlassView(this);
        glass.setOrientation(LinearLayout.VERTICAL);
        glass.setCornerRadiusPx(dp(18));
        glass.setClickable(true);
        glass.setElevation(dp(8));

        View content = getLayoutInflater().inflate(R.layout.popup_stage_more, glass, false);
        applyStageMoreRowStyle(content.findViewById(R.id.row_quick_set));
        applyStageMoreRowStyle(content.findViewById(R.id.row_pinned));
        glass.addView(content);
        glass.setBackdrop(stageBackdrop);
        glass.setSource(stageSource);

        content.findViewById(R.id.row_quick_set).setOnClickListener(v -> {
            dismissStageMore();
            showQuickSetSheet();
        });
        content.findViewById(R.id.row_pinned).setOnClickListener(v -> {
            dismissStageMore();
            showPinnedSheet();
        });

        content.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int width = content.getMeasuredWidth();
        int height = content.getMeasuredHeight();
        FrameLayout overlay = new FrameLayout(this);
        overlay.setClickable(true);
        overlay.setOnClickListener(v -> dismissStageMore());
        FrameLayout.LayoutParams menuParams = new FrameLayout.LayoutParams(width, height,
                Gravity.TOP | Gravity.LEFT);
        overlay.addView(glass, menuParams);
        root.addView(overlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        // 同窗口坐标：底边贴按钮上沿、右沿贴按钮右沿，并为窗口边缘留 8dp。
        int[] pos = new int[2];
        int[] rootPos = new int[2];
        stageViews.more.getLocationInWindow(pos);
        root.getLocationInWindow(rootPos);
        int margin = dp(8);
        int x = pos[0] - rootPos[0] + stageViews.more.getWidth() - width;
        int y = pos[1] - rootPos[1] - height;
        int maxX = Math.max(margin, root.getWidth() - width - margin);
        int maxY = Math.max(margin, root.getHeight() - height - margin);
        menuParams.leftMargin = Math.max(margin, Math.min(x, maxX));
        menuParams.topMargin = Math.max(margin, Math.min(y, maxY));
        glass.setLayoutParams(menuParams);
        stageMoreOverlay = overlay;
        stageMoreGlass = glass;
    }

    private void applyStageMoreRowStyle(View row) {
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.RECTANGLE);
        mask.setCornerRadius(dp(10));
        mask.setColor(Color.WHITE);
        row.setBackground(new android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(0x33FFFFFF), null, mask));
    }

    private void dismissStageMore() {
        View overlay = stageMoreOverlay;
        StageGlassView glass = stageMoreGlass;
        stageMoreOverlay = null;
        stageMoreGlass = null;
        if (glass != null) {
            glass.setSource(null);
            glass.setBackdrop(null);
        }
        if (overlay != null && overlay.getParent() instanceof ViewGroup) {
            ((ViewGroup) overlay.getParent()).removeView(overlay);
        }
    }

    /** 菜单的底与海拔取主题 popupMenuStyle 里的值，和应用里别的 PopupMenu 一致。 */
    private void applyPopupMenuStyle(PopupWindow popup) {
        TypedArray style = getTheme().obtainStyledAttributes(
                new int[]{androidx.appcompat.R.attr.popupMenuStyle});
        int styleRes = style.getResourceId(0, 0);
        style.recycle();
        if (styleRes == 0) {
            popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            return;
        }
        TypedArray attrs = getTheme().obtainStyledAttributes(styleRes,
                new int[]{android.R.attr.popupBackground, android.R.attr.popupElevation});
        Drawable background = attrs.getDrawable(0);
        float elevation = attrs.getDimension(1, 0f);
        attrs.recycle();
        popup.setBackgroundDrawable(background != null ? background : new ColorDrawable(Color.TRANSPARENT));
        if (elevation > 0f) {
            popup.setElevation(elevation);
        }
    }

    /** 一键设置面板：整行点按是配置入口，右侧开关是执行键（与通知栏那颗同一件事）。 */
    private void showPinnedSheet() {
        dismissStageMore();
        if (pinnedSheet != null) {
            return;
        }
        final View content = LayoutInflater.from(this).inflate(R.layout.sheet_pinned, null, false);
        final BottomSheetDialog sheet = new BottomSheetDialog(this);
        sheet.setContentView(content);
        pinnedSheet = sheet;
        content.findViewById(R.id.row_pinned).setOnClickListener(v -> onPinnedCardTapped());
        ((MaterialSwitch) content.findViewById(R.id.switch_pinned)).setOnCheckedChangeListener(
                (b, on) -> onPinnedSwitchToggled(on));
        sheet.setOnDismissListener(d -> {
            if (pinnedSheet == sheet) {
                pinnedSheet = null;
                actions.setPinnedRoot(null);
            }
            refreshCurrentPage();
        });
        actions.setPinnedRoot(content);
        actions.refreshPinnedCard();
        sheet.show();
    }

    /**
     * 暂停键：撤掉/重排这一面的周期任务，屏上那张原样停着。
     * WorkManager 的撤与排是进程内 IPC，跟其它设置写点一样放主线程调用。
     */
    private void toggleSlotPause(final boolean forHome) {
        if (LibraryStore.slotLib(this, forHome) == null) {
            Toast.makeText(this, R.string.slot_none_toast, Toast.LENGTH_SHORT).show();
            return;
        }
        final boolean paused = !LibraryStore.slotPaused(this, forHome);
        TimerScheduler.setPaused(getApplicationContext(), forHome, paused);
        refreshSlotCards();
        if (paused) {
            Toast.makeText(this, R.string.slot_paused_toast, Toast.LENGTH_SHORT).show();
        } else {
            long next = TimerScheduler.scopeTrigger(this, forHome);
            Toast.makeText(this, getString(R.string.slot_resumed_toast,
                    TimerScheduler.clockText(this, next)), Toast.LENGTH_SHORT).show();
        }
    }

    /** 下一张：槽位没库先提示去点预览图选库。 */
    private void slotSwitchNow(boolean forHome) {
        LibraryStore.Library lib = LibraryStore.slotLib(this, forHome);
        if (lib == null) {
            Toast.makeText(this, R.string.slot_none_toast, Toast.LENGTH_SHORT).show();
            return;
        }
        switchAndToast(lib, forHome);
    }

    /** 上一张（原来只有通知栏有这颗键）：随机模式没有可退的上一张时静默不动，与通知那颗一致。 */
    private void slotSwitchPrev(final boolean forHome) {
        final LibraryStore.Library lib = LibraryStore.slotLib(this, forHome);
        if (lib == null) {
            Toast.makeText(this, R.string.slot_none_toast, Toast.LENGTH_SHORT).show();
            return;
        }
        final Context app = getApplicationContext();
        new Thread(() -> {
            final boolean ok = Switcher.prev(app, lib.id, forHome);
            if (ok) {
                TimerScheduler.restartScope(app, forHome);
            }
            final String error = ok ? null : Switcher.lastError();
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                if (ok) {
                    Toast.makeText(this, R.string.switch_done, Toast.LENGTH_SHORT).show();
                    refreshNowPage();
                } else if (error != null) {
                    Toast.makeText(this, Switcher.errorText(this, error), Toast.LENGTH_LONG).show();
                }
            });
        }, "manual-prev").start();
    }

    /** 三步引导：引导卡露着时整屏是空白底，不放控制键、展签、「⋯」与切换日志（状态全读系统真值）。 */
    void refreshTakeoverUi() {
        if (stageViews == null) {
            return;
        }
        boolean active = TakeoverManager.isHomeTakenOver(this);
        boolean s1 = false;
        Map<String, Integer> counts = WallpaperStore.libMemberCounts(this);
        for (LibraryStore.Library lib : LibraryStore.load(this)) {
            Integer n = counts.get(lib.id);
            if (n != null && n > 0) {
                s1 = true;
                break;
            }
        }
        boolean s2 = LibraryStore.slotLibId(this, true) != null;
        stageGuideVisible = !(s1 && s2 && active);
        stageViews.guide.setVisibility(stageGuideVisible ? View.VISIBLE : View.GONE);
        syncStageChrome();
        if (stageGuideVisible) {
            bindGuideCard(s1, s2);
        }
        bindStage();
        refreshSettings();
    }

    /** 引导卡：当前步 = 第一个还没做完的步；圆点、标题、说明与按钮文案都跟着这一步走。 */
    private void bindGuideCard(boolean s1, boolean s2) {
        int step = !s1 ? 1 : !s2 ? 2 : 3;
        stageGuideStep = step;
        View card = stageViews.guide;
        ((TextView) card.findViewById(R.id.tv_guide_counter))
                .setText(getString(R.string.guide_step_counter, step));
        ((TextView) card.findViewById(R.id.tv_guide_title)).setText(
                step == 1 ? R.string.guide_step1_title : step == 2 ? R.string.guide_step2 : R.string.guide_step3);
        ((TextView) card.findViewById(R.id.tv_guide_hint)).setText(
                step == 1 ? R.string.guide_hint_1 : step == 2 ? R.string.guide_hint_2 : R.string.guide_hint_3);
        ((MaterialButton) card.findViewById(R.id.btn_guide_go))
                .setText(step == 3 ? R.string.guide_go_enable : R.string.guide_go_choose);
        int[] dots = {R.id.guide_dot_1, R.id.guide_dot_2, R.id.guide_dot_3};
        for (int i = 0; i < dots.length; i++) {
            View dot = card.findViewById(dots[i]);
            boolean current = i + 1 == step;
            ViewGroup.LayoutParams lp = dot.getLayoutParams();
            lp.width = dp(current ? 16 : 6);
            dot.setLayoutParams(lp);
            dot.setBackgroundTintList(ColorStateList.valueOf(
                    getColor(current ? R.color.nav_selected_icon : R.color.m3_outline_variant)));
        }
    }

    /** 引导卡那颗主按钮：三步各自去原来的入口（新建库 / 选库 / 开启接管）。 */
    private void onGuideGo() {
        if (stageGuideStep == 1) {
            bottomNav.setSelectedItemId(R.id.nav_gallery);
            if (LibraryStore.load(this).isEmpty()) {
                showNewLibDialog();
            }
        } else if (stageGuideStep == 2) {
            showSlotSettingsSheet(true);
        } else {
            enableTakeover();
        }
    }

    /** 切换 / 设为桌面之后：在屏那张变了，此刻页预览、格子的「使用中」与详情页那行都要跟上。 */
    void refreshTakeoverStatus() {
        refreshCurrentPage();
    }

    // ==================== 快捷设置 ====================

    /**
     * 此刻页的快捷设置：任意库、任意一张，应用到桌面或锁屏。
     * 应用时若这张不在该面正在用的库里，先把该面的活动库换成它所在的库，再设为当值。
     */
    private void showQuickSetSheet() {
        dismissStageMore();
        if (quickSheet != null) {
            return;
        }
        quickLibs = LibraryStore.load(this);
        final View content = LayoutInflater.from(this).inflate(R.layout.dialog_quick_set, null, false);
        final BottomSheetDialog sheet = new QuickSetSheetDialog(this, content);
        quickSheet = sheet;

        quickPickAdapter = new QuickPickAdapter();
        RecyclerView picks = content.findViewById(R.id.rv_quick_picks);
        picks.setLayoutManager(new GridLayoutManager(this, 3));
        picks.setAdapter(quickPickAdapter);
        quickPickAdapter.onPick = () -> updateQuickApplyButton(content);

        content.findViewById(R.id.row_quick_lib).setOnClickListener(v -> showQuickLibPicker(content));

        if (quickLibs.isEmpty()) {
            content.findViewById(R.id.tv_quick_lib_heading).setVisibility(View.GONE);
            content.findViewById(R.id.row_quick_lib).setVisibility(View.GONE);
            picks.setVisibility(View.GONE);
            content.findViewById(R.id.btn_quick_apply).setVisibility(View.GONE);
            TextView empty = content.findViewById(R.id.tv_quick_empty);
            empty.setText(R.string.design_quick_set_no_lib);
            empty.setVisibility(View.VISIBLE);
        } else {
            String preferred = LibraryStore.slotLibId(this, true);
            boolean preferredExists = false;
            for (LibraryStore.Library lib : quickLibs) {
                if (lib.id.equals(preferred)) {
                    preferredExists = true;
                    break;
                }
            }
            loadQuickLib(content, preferredExists ? preferred : quickLibs.get(0).id);
        }

        content.findViewById(R.id.btn_quick_apply).setOnClickListener(v -> {
            if (settingWallpaper) {
                return;
            }
            WallpaperStore.Item item = quickPickAdapter.selected();
            if (item == null) {
                Toast.makeText(this, R.string.design_quick_set_need_pick, Toast.LENGTH_SHORT).show();
                return;
            }
            final String libId = quickLibId;
            if (libId == null) {
                return;
            }
            sheet.dismiss();
            actions.showSetWallpaperDialog(item, libId);
        });

        sheet.setOnDismissListener(d -> {
            if (quickSheet == sheet) {
                quickSheet = null;
            }
            refreshCurrentPage();
        });
        sheet.show();
    }

    /** 当前库那一行：缩略图 + 库名 + 箭头，点开与卡片设置同一套库列表。 */
    private void bindQuickLibRow(View content) {
        TextView name = content.findViewById(R.id.tv_quick_lib_value);
        ImageView thumb = content.findViewById(R.id.img_quick_lib_thumb);
        LibraryStore.Library lib = quickLibId == null ? null : LibraryStore.get(this, quickLibId);
        if (lib == null) {
            name.setText(R.string.design_quick_set_none);
            bindThumb(thumb, null, R.drawable.ic_tab_wallpaper, 10);
            return;
        }
        name.setText(lib.name);
        bindThumb(thumb, libCoverId(lib), R.drawable.ic_tab_wallpaper, 10);
    }

    /** 选库：与卡片设置一样用缩略图 + 库名 + 张数的竖列表。 */
    private void showQuickLibPicker(View content) {
        final List<LibraryStore.Library> libs = LibraryStore.load(this);
        if (libs.isEmpty()) {
            return;
        }
        new AppAlertDialogBuilder(this)
                .setTitle(R.string.slot_pick_lib_title)
                .setAdapter(new QuickLibPickerAdapter(libs), (dialog, which) ->
                        loadQuickLib(content, libs.get(which).id))
                .setNegativeButton(R.string.close, null)
                .show();
    }

    private void loadQuickLib(View content, String libId) {
        quickLibId = libId;
        List<WallpaperStore.Item> items = WallpaperStore.loadByLib(this, libId);
        quickPickAdapter.setItems(items);
        boolean empty = items.isEmpty();
        content.findViewById(R.id.rv_quick_picks).setVisibility(empty ? View.GONE : View.VISIBLE);
        TextView emptyView = content.findViewById(R.id.tv_quick_empty);
        emptyView.setVisibility(empty ? View.VISIBLE : View.GONE);
        emptyView.setText(R.string.design_quick_set_empty_lib);
        bindQuickLibRow(content);
        updateQuickApplyButton(content);
    }

    private void updateQuickApplyButton(View content) {
        WallpaperStore.Item item = quickPickAdapter == null ? null : quickPickAdapter.selected();
        MaterialButton apply = content.findViewById(R.id.btn_quick_apply);
        apply.setEnabled(item != null);
    }

    /** 设为壁纸前的接管前置条件；详情页的「设为壁纸」也走这一份判断。 */
    boolean ensureTakeoverForScope(boolean forHome) {
        if (!TakeoverManager.isEnabled(this)
                || (forHome && !TakeoverManager.isHomeTakenOver(this))) {
            new AppAlertDialogBuilder(this)
                    .setTitle(R.string.design_enable_first)
                    .setMessage(R.string.design_enable_first_message)
                    .setPositiveButton(R.string.guide_go_enable, (d, w) -> enableTakeover())
                    .setNegativeButton(R.string.cancel, null)
                    .show();
            return false;
        }
        return true;
    }

    /** 快设壁纸格：复用库详情的格子（缩略图 / 格式角标 / 实况角标 / 使用中），选中画勾与描边。 */
    private class QuickPickAdapter extends ImageAdapter {

        QuickPickAdapter() { super(MainActivity.this); }

        private final List<WallpaperStore.Item> items = new ArrayList<>();
        private String selectedId;
        private Runnable onPick;

        void setItems(List<WallpaperStore.Item> newItems) {
            List<DisplayRow> before = quickRows();
            items.clear();
            items.addAll(newItems);
            selectedId = items.isEmpty() ? null : items.get(0).id;
            List<DisplayRow> after = quickRows();
            if (!before.equals(after)) {
                diffRows(before, after).dispatchUpdatesTo(this);
            }
        }

        private List<DisplayRow> quickRows() {
            List<DisplayRow> out = new ArrayList<>();
            for (WallpaperStore.Item item : items) {
                out.add(displayRow(item.id, item.favorite,
                        Switcher.inUseWhere(MainActivity.this, item.id),
                        imageRevision(item.id), imageClearEpoch, item.id.equals(selectedId)));
            }
            return out;
        }

        WallpaperStore.Item selected() {
            for (WallpaperStore.Item item : items) {
                if (item.id.equals(selectedId)) {
                    return item;
                }
            }
            return null;
        }

        int indexOfSelected() {
            for (int i = 0; i < items.size(); i++) {
                if (items.get(i).id.equals(selectedId)) {
                    return i;
                }
            }
            return -1;
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new RecyclerView.ViewHolder(LayoutInflater.from(MainActivity.this)
                    .inflate(R.layout.item_wallpaper, parent, false)) {
            };
        }

        @Override
        void bindRow(RecyclerView.ViewHolder holder, int position) {
            View v = holder.itemView;
            final WallpaperStore.Item item = items.get(position);
            ImageView img = v.findViewById(R.id.img_thumb);
            images.thumbnail(img, item.id);
            img.setImageAlpha(255);
            bindCellInfo(v, item.id, false,
                    (owner, info) -> applyCellInfo(owner, info, false));
            TextView inUse = v.findViewById(R.id.tv_in_use);
            inUse.setVisibility(Switcher.inUseWhere(MainActivity.this, item.id) != null
                    ? View.VISIBLE : View.GONE);
            inUse.setText(R.string.in_use_badge);
            v.findViewById(R.id.iv_fav_badge).setVisibility(item.favorite ? View.VISIBLE : View.GONE);
            boolean selected = item.id.equals(selectedId);
            v.findViewById(R.id.iv_selected_check).setVisibility(selected ? View.VISIBLE : View.GONE);
            v.setOnClickListener(x -> {
                int pos = holder.getBindingAdapterPosition();
                if (pos == RecyclerView.NO_POSITION || pos >= items.size()) {
                    return;
                }
                int previous = indexOfSelected();
                selectedId = items.get(pos).id;
                if (previous >= 0 && previous != pos) {
                    notifyItemChanged(previous);
                }
                notifyItemChanged(pos);
                if (onPick != null) {
                    onPick.run();
                }
            });
        }
    }

    /** 快设选库列表：与卡片设置同一行式，只列库、不列「不切换」。 */
    private class QuickLibPickerAdapter extends BaseAdapter {

        private final List<LibraryStore.Library> libs;
        private final Map<String, Integer> counts = WallpaperStore.libMemberCounts(MainActivity.this);

        QuickLibPickerAdapter(List<LibraryStore.Library> libs) {
            this.libs = libs;
        }

        @Override
        public int getCount() {
            return libs.size();
        }

        @Override
        public Object getItem(int position) {
            return libs.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @NonNull
        @Override
        public View getView(int position, View convertView, @NonNull ViewGroup parent) {
            View row = convertView != null ? convertView
                    : LayoutInflater.from(MainActivity.this)
                            .inflate(R.layout.item_slot_lib, parent, false);
            LibraryStore.Library lib = libs.get(position);
            ((TextView) row.findViewById(R.id.tv_pick_name)).setText(lib.name);
            Integer count = counts.get(lib.id);
            ((TextView) row.findViewById(R.id.tv_pick_sub)).setText(getString(R.string.lib_count,
                    count == null ? 0 : count));
            bindThumb((ImageView) row.findViewById(R.id.img_pick_thumb),
                    libCoverId(lib), R.drawable.ic_tab_wallpaper, 10);
            row.findViewById(R.id.iv_pick_check).setVisibility(
                    lib.id.equals(quickLibId) ? View.VISIBLE : View.INVISIBLE);
            return row;
        }
    }

    // ==================== 一面的设置面板 ====================

    /**
     * 一面的设置底部面板：壁纸库、顺序/随机、触发方式、间隔、按时段换库。
     * 五项都只在内存草稿里改，点右上角「保存」才落库；没保存就关面板会弹一次提示。
     */
    private void showSlotSettingsSheet(final boolean forHome) {
        final BottomSheetDialog sheet = new BottomSheetDialog(this);
        final View content = LayoutInflater.from(this).inflate(R.layout.dialog_slot_settings, null, false);
        sheet.setContentView(content);
        ((TextView) content.findViewById(R.id.tv_sheet_title)).setText(
                forHome ? R.string.slot_home_title : R.string.slot_lock_title);

        // 草稿：面板里的改动只动这几格，点「保存」才一次性落库
        final String[] libId = {LibraryStore.slotLibId(this, forHome)};
        final String[] mode = {LibraryStore.scopeMode(this, forHome)};
        final String[] trigger = {LibraryStore.scopeTriggerMode(this, forHome)};
        final int[] interval = {LibraryStore.scopeIntervalSeconds(this, forHome)};
        // 定时档的另一种排法：每日固定时刻（daily = true 时间隔那格不参与调度，草稿里只保留数值不显示）
        final boolean[] daily = {LibraryStore.scopeDaily(this, forHome)};
        final int[] dailyMinute = {LibraryStore.scopeDailyMinute(this, forHome)};
        final int[] minGap = {Switcher.eventMinGapMinutes(this, forHome)};
        final boolean[] paused = {LibraryStore.slotPaused(this, forHome)};
        final boolean[] copiedHome = {false};
        final List<LibScheduleStore.Rule> rules = new ArrayList<>(LibScheduleStore.load(this, forHome));

        final Runnable bindRows = () -> {
            bindSlotLibRow(content, forHome, libId[0]);
            ((TextView) content.findViewById(R.id.tv_time_lib_value)).setText(timeLibSummary(rules));
            boolean event = !LibraryStore.TRIGGER_TIMER.equals(trigger[0]);
            ((TextView) content.findViewById(R.id.tv_interval_label))
                    .setText(event ? R.string.min_gap_label
                            : daily[0] ? R.string.schedule_daily_title : R.string.lib_interval_label);
            ((TextView) content.findViewById(R.id.tv_interval))
                    .setText(draftIntervalText(mode[0], trigger[0], daily[0], dailyMinute[0],
                            interval[0], minGap[0]));
            TextView hint = content.findViewById(R.id.tv_trigger_hint);
            hint.setVisibility(event ? View.VISIBLE : View.GONE);
            hint.setText(forHome ? R.string.trigger_hint_return : R.string.trigger_hint_screen_off);
        };
        bindRows.run();

        final Runnable applyFollowState = () -> {
            boolean follow = Switcher.lockFollowsHome(this);
            boolean editable = forHome || !follow;
            content.findViewById(R.id.row_lock_follow).setVisibility(forHome ? View.GONE : View.VISIBLE);
            MaterialSwitch followSwitch = content.findViewById(R.id.switch_lock_follow);
            followSwitch.setChecked(follow);
            followSwitch.setEnabled(!forHome && ProGate.isPro(this));
            setSlotControlsEnabled(content, editable);
            content.findViewById(R.id.btn_slot_save).setEnabled(editable);
            content.findViewById(R.id.btn_slot_save).setAlpha(editable ? 1f : 0.45f);
        };
        applyFollowState.run();

        final Runnable copyHome = () -> {
            libId[0] = LibraryStore.slotLibId(this, true);
            mode[0] = LibraryStore.scopeMode(this, true);
            String homeTrigger = LibraryStore.scopeTriggerMode(this, true);
            trigger[0] = LibraryStore.TRIGGER_TIMER.equals(homeTrigger)
                    ? LibraryStore.TRIGGER_TIMER : LibraryStore.eventTrigger(false);
            interval[0] = LibraryStore.scopeIntervalSeconds(this, true);
            daily[0] = LibraryStore.scopeDaily(this, true);
            dailyMinute[0] = LibraryStore.scopeDailyMinute(this, true);
            minGap[0] = Switcher.eventMinGapMinutes(this, true);
            paused[0] = LibraryStore.slotPaused(this, true);
            rules.clear();
            rules.addAll(LibScheduleStore.load(this, true));
            copiedHome[0] = true;
            bindRows.run();
        };

        MaterialSwitch followSwitch = content.findViewById(R.id.switch_lock_follow);
        followSwitch.setOnCheckedChangeListener((buttonView, checked) -> {
            if (!ProGate.isPro(this) && !checked) {
                followSwitch.setChecked(true);
                return;
            }
            LibraryStore.setLockFollowingHome(this, checked);
            libId[0] = LibraryStore.slotLibId(this, false);
            mode[0] = LibraryStore.scopeMode(this, false);
            trigger[0] = LibraryStore.scopeTriggerMode(this, false);
            interval[0] = LibraryStore.scopeIntervalSeconds(this, false);
            daily[0] = LibraryStore.scopeDaily(this, false);
            dailyMinute[0] = LibraryStore.scopeDailyMinute(this, false);
            minGap[0] = Switcher.eventMinGapMinutes(this, false);
            paused[0] = LibraryStore.slotPaused(this, false);
            rules.clear();
            rules.addAll(LibScheduleStore.load(this, false));
            copiedHome[0] = false;
            bindRows.run();
            applyFollowState.run();
            Context app = getApplicationContext();
            new Thread(() -> Switcher.applyScopePolicy(app), "lock-follow-home").start();
        });

        content.findViewById(R.id.row_slot_lib).setOnClickListener(v ->
                showLibPickerDialog(forHome, libId[0], copyHome, picked -> {
                    libId[0] = picked;
                    bindRows.run();
                }));
        content.findViewById(R.id.row_time_lib).setOnClickListener(v -> {
            if (libId[0] == null) {
                Toast.makeText(this, R.string.time_lib_need_slot, Toast.LENGTH_SHORT).show();
                return;
            }
            showTimeLibSheet(forHome, rules, bindRows);
        });
        // 先 check 再挂监听，程序化 check 不触发写回
        CapsuleTabsView modeTabs = content.findViewById(R.id.toggle_mode);
        modeTabs.check(LibraryStore.MODE_RANDOM.equals(mode[0])
                ? R.id.btn_mode_random : R.id.btn_mode_order);
        modeTabs.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) {
                return;
            }
            mode[0] = checkedId == R.id.btn_mode_random
                    ? LibraryStore.MODE_RANDOM : LibraryStore.MODE_ORDER;
            bindRows.run();
        });
        // 触发方式：右边那颗按面填字
        ((TextView) content.findViewById(R.id.btn_trigger_event)).setText(forHome
                ? R.string.trigger_short_return : R.string.trigger_short_screen_off);
        CapsuleTabsView triggerTabs = content.findViewById(R.id.toggle_trigger);
        triggerTabs.check(LibraryStore.TRIGGER_TIMER.equals(trigger[0])
                ? R.id.btn_trigger_timer : R.id.btn_trigger_event);
        triggerTabs.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) {
                return;
            }
            trigger[0] = checkedId == R.id.btn_trigger_event
                    ? LibraryStore.eventTrigger(forHome) : LibraryStore.TRIGGER_TIMER;
            bindRows.run();
        });
        content.findViewById(R.id.row_interval).setOnClickListener(v -> {
            // 同一行两用：定时档调「切换间隔 / 每日一切」，事件档调「最小间隔」
            if (LibraryStore.TRIGGER_TIMER.equals(trigger[0])) {
                showScheduleModeChoice(daily[0], choiceDaily -> {
                    if (choiceDaily) {
                        showDailyPicker(dailyMinute[0], minute -> {
                            daily[0] = true;
                            dailyMinute[0] = minute;
                            bindRows.run();
                        });
                    } else {
                        showIntervalPicker(forHome, interval[0], seconds -> {
                            daily[0] = false;
                            interval[0] = seconds;
                            bindRows.run();
                        });
                    }
                });
            } else {
                showMinGapPicker(forHome, minGap[0], minutes -> {
                    minGap[0] = minutes;
                    bindRows.run();
                });
            }
        });

        final boolean[] saved = {false};
        final Runnable save = () -> {
            if (!forHome && Switcher.lockFollowsHome(this)) {
                saved[0] = true;
                return;
            }
            // 库先落：触发方式与间隔都按「有库」才重排定时
            if (!Objects.equals(libId[0], LibraryStore.slotLibId(this, forHome))) {
                applySlotLib(forHome, libId[0]);
            }
            LibraryStore.setScopeTriggerMode(this, forHome, trigger[0]);
            LibraryStore.setScopeMode(this, forHome, mode[0]);
            if (LibraryStore.TRIGGER_TIMER.equals(trigger[0])) {
                LibraryStore.setScopeInterval(this, forHome, interval[0]);
                LibraryStore.setScopeDaily(this, forHome, daily[0], dailyMinute[0]);
            } else {
                Switcher.setEventMinGapMinutes(this, forHome, minGap[0]);
            }
            if (!sameRules(rules, LibScheduleStore.load(this, forHome))) {
                LibScheduleStore.save(this, forHome, rules);
                LibScheduler.reschedule(this, forHome);
                // 时段配置变了：此刻所属时段的目标库与当前库不同就当场换，让配置可见地生效
                String target = LibScheduleStore.currentLibId(this, forHome,
                        LibScheduleStore.minutesOfDay(System.currentTimeMillis()));
                String live = LibraryStore.slotLibId(this, forHome);
                if (target != null && !target.equals(live)
                        && !LibraryStore.slotPaused(this, forHome)) {
                    confirmSlotLib(forHome, target);
                }
            }
            if (!forHome && copiedHome[0]) {
                TimerScheduler.setPaused(this, false, paused[0]);
            }
            refreshSlotCards();
            saved[0] = true;
        };
        content.findViewById(R.id.btn_slot_save).setOnClickListener(v -> {
            save.run();
            sheet.dismiss();
        });
        sheet.setOnDismissListener(d -> {
            if (!saved[0] && (copiedHome[0] || slotDraftDirty(forHome, libId[0], mode[0], trigger[0],
                    daily[0], dailyMinute[0], interval[0], minGap[0], rules))) {
                new AppAlertDialogBuilder(this)
                        .setTitle(R.string.slot_unsaved_title)
                        .setMessage(R.string.slot_unsaved_msg)
                        .setPositiveButton(R.string.save, (x, w) -> save.run())
                        .setNegativeButton(R.string.slot_unsaved_discard, null)
                        .show();
            }
            refreshCurrentPage();
        });
        sheet.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
        sheet.getBehavior().setSkipCollapsed(true);
        sheet.show();
    }

    /** 跟随桌面时锁屏配置整体只读；分段控件是普通 TextView，需要逐颗禁用。 */
    private void setSlotControlsEnabled(View content, boolean enabled) {
        int[] rows = {R.id.row_slot_lib, R.id.row_time_lib, R.id.row_interval};
        for (int id : rows) {
            View row = content.findViewById(id);
            row.setEnabled(enabled);
            row.setAlpha(enabled ? 1f : 0.45f);
        }
        int[] tabs = {R.id.toggle_mode, R.id.toggle_trigger};
        for (int id : tabs) {
            CapsuleTabsView group = content.findViewById(id);
            group.setAlpha(enabled ? 1f : 0.45f);
            for (int i = 0; i < group.getChildCount(); i++) {
                group.getChildAt(i).setEnabled(enabled);
            }
        }
    }

    /** 草稿与已落库的配置是否不一致（改回原值不算动过）。 */
    private boolean slotDraftDirty(boolean forHome, String libId, String mode, String trigger,
            boolean daily, int dailyMinute, int interval, int minGap,
            List<LibScheduleStore.Rule> rules) {
        return !Objects.equals(libId, LibraryStore.slotLibId(this, forHome))
                || !mode.equals(LibraryStore.scopeMode(this, forHome))
                || !trigger.equals(LibraryStore.scopeTriggerMode(this, forHome))
                || daily != LibraryStore.scopeDaily(this, forHome)
                || dailyMinute != LibraryStore.scopeDailyMinute(this, forHome)
                || interval != LibraryStore.scopeIntervalSeconds(this, forHome)
                || minGap != Switcher.eventMinGapMinutes(this, forHome)
                || !sameRules(rules, LibScheduleStore.load(this, forHome));
    }

    /** 两份时段规则是否等价（条数相同、逐条起止与库一致）。 */
    private static boolean sameRules(List<LibScheduleStore.Rule> a, List<LibScheduleStore.Rule> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            LibScheduleStore.Rule x = a.get(i);
            LibScheduleStore.Rule y = b.get(i);
            if (x.start != y.start || x.end != y.end || !Objects.equals(x.libId, y.libId)) {
                return false;
            }
        }
        return true;
    }

    /** 草稿态那一行的值：定时档 = 模式 · 每 X（或 模式 · 每日 HH:mm），事件档 = 最小间隔。 */
    private String draftIntervalText(String mode, String trigger, boolean daily, int dailyMinute,
            int intervalSeconds, int minGap) {
        if (!LibraryStore.TRIGGER_TIMER.equals(trigger)) {
            return minGap <= 0 ? getString(R.string.min_gap_every)
                    : getString(R.string.min_gap_value, minGap);
        }
        String modeText = getString(LibraryStore.MODE_RANDOM.equals(mode)
                ? R.string.mode_random : R.string.mode_order);
        if (daily) {
            return modeText + " · " + getString(R.string.schedule_daily_value, formatDaily(dailyMinute));
        }
        return modeText + " · " + getString(R.string.slot_every_prefix)
                + formatInterval(intervalSeconds);
    }

    // ==================== 按时段换库（v3.191） ====================

    /** 面板里「按时段换库」那一行的摘要（按草稿算）：关 / 07:00 山景 · 23:00 星空（多于两条折叠成「等N段」）。 */
    String timeLibSummary(List<LibScheduleStore.Rule> rules) {
        if (rules.isEmpty()) {
            return getString(R.string.time_lib_off);
        }
        StringBuilder sb = new StringBuilder();
        int shown = Math.min(2, rules.size());
        for (int i = 0; i < shown; i++) {
            LibScheduleStore.Rule r = rules.get(i);
            if (sb.length() > 0) {
                sb.append(getString(R.string.time_lib_summary_sep));
            }
            sb.append(timeText(r.start)).append(' ').append(libNameOf(r.libId));
        }
        if (rules.size() > shown) {
            sb.append(getString(R.string.time_lib_more, rules.size() - shown));
        }
        return sb.toString();
    }

    /** 时刻文案：当天分钟数 → HH:mm。 */
    private String timeText(int minutes) {
        return String.format(Locale.getDefault(), "%02d:%02d", minutes / 60, minutes % 60);
    }

    /** 库名（「全部壁纸」也认；库已删返回空串）。 */
    private String libNameOf(String libId) {
        LibraryStore.Library lib = LibraryStore.get(this, libId);
        return lib == null ? "" : lib.name;
    }

    /**
     * 二级配置面板：时段列表（点行编辑、行尾删除键移除）+「添加时段」。
     * 只改主面板那份草稿（rules），不落库；主面板点「保存」时才写盘并续排边界任务。
     */
    private void showTimeLibSheet(final boolean forHome, final List<LibScheduleStore.Rule> rules,
            final Runnable onChanged) {
        final BottomSheetDialog sheet = new BottomSheetDialog(this);
        final View content = LayoutInflater.from(this).inflate(R.layout.dialog_time_lib, null, false);
        sheet.setContentView(content);
        final LinearLayout box = content.findViewById(R.id.box_time_rules);
        final View emptyHint = content.findViewById(R.id.tv_time_rules_empty);
        final Runnable[] render = new Runnable[1];
        render[0] = () -> {
            box.removeAllViews();
            emptyHint.setVisibility(rules.isEmpty() ? View.VISIBLE : View.GONE);
            for (int i = 0; i < rules.size(); i++) {
                final int index = i;
                LibScheduleStore.Rule r = rules.get(i);
                View row = LayoutInflater.from(MainActivity.this)
                        .inflate(R.layout.item_time_rule, box, false);
                ((TextView) row.findViewById(R.id.tv_rule_time)).setText(getString(
                        R.string.time_lib_rule_time, timeText(r.start), timeText(r.end)));
                ((TextView) row.findViewById(R.id.tv_rule_lib)).setText(libNameOf(r.libId));
                row.setOnClickListener(v ->
                        showTimeRuleDialog(forHome, rules, index, onChanged, render[0]));
                row.findViewById(R.id.iv_rule_delete).setOnClickListener(v -> {
                    new AppAlertDialogBuilder(MainActivity.this)
                            .setTitle(R.string.time_lib_delete_title)
                            .setMessage(getString(R.string.time_lib_delete_msg,
                                    timeText(r.start), timeText(r.end), libNameOf(r.libId)))
                            .setPositiveButton(R.string.confirm, (d, w) -> {
                                rules.remove(index);
                                onChanged.run();
                                render[0].run();
                            })
                            .setNegativeButton(R.string.cancel, null)
                            .show();
                });
                box.addView(row);
            }
        };
        render[0].run();
        content.findViewById(R.id.btn_time_add).setOnClickListener(v ->
                showTimeRuleDialog(forHome, rules, -1, onChanged, render[0]));
        content.findViewById(R.id.btn_time_done).setOnClickListener(v -> sheet.dismiss());
        sheet.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
        sheet.getBehavior().setSkipCollapsed(true);
        sheet.show();
    }

    /** 新增/编辑时段：主弹窗显示时间字段与库列表，点时间字段再开滚轮。 */
    private void showTimeRuleDialog(boolean forHome, final List<LibScheduleStore.Rule> rules,
            final int index, final Runnable onChanged, final Runnable render) {
        final boolean isNew = index < 0;
        final LibScheduleStore.Rule draft = isNew
                ? new LibScheduleStore.Rule(7 * 60, 23 * 60, null)
                : new LibScheduleStore.Rule(rules.get(index).start, rules.get(index).end,
                        rules.get(index).libId);
        final View content = LayoutInflater.from(this)
                .inflate(R.layout.dialog_time_rule_fields, null, false);
        final TextView startTime = content.findViewById(R.id.tv_rule_start_time);
        final TextView endTime = content.findViewById(R.id.tv_rule_end_time);
        final TextView timeError = content.findViewById(R.id.tv_rule_time_error);
        final Runnable refreshTimes = () -> {
            startTime.setText(timeText(draft.start));
            endTime.setText(timeText(draft.end));
        };
        refreshTimes.run();

        final LinearLayout libBox = content.findViewById(R.id.box_rule_libs);
        final List<LibraryStore.Library> libs = LibraryStore.loadWithAll(this);
        for (LibraryStore.Library lib : libs) {
            View row = LayoutInflater.from(this).inflate(R.layout.item_time_rule_lib, libBox, false);
            ((TextView) row.findViewById(R.id.tv_rule_lib_name)).setText(lib.name);
            int count = WallpaperStore.loadByLib(this, lib.id).size();
            ((TextView) row.findViewById(R.id.tv_rule_lib_sub)).setText(
                    LibraryStore.isAll(lib.id)
                            ? getString(R.string.lib_all_sub, count)
                            : getString(R.string.lib_count, count));
            bindThumb((ImageView) row.findViewById(R.id.img_rule_lib_thumb),
                    slotThumbId(lib.id, forHome), R.drawable.ic_tab_wallpaper, 8);
            row.setTag(lib.id);
            libBox.addView(row);
        }
        final Runnable refreshLibSelection = () -> {
            for (int i = 0; i < libBox.getChildCount(); i++) {
                View row = libBox.getChildAt(i);
                row.findViewById(R.id.iv_rule_lib_radio).setVisibility(
                        row.getTag().equals(draft.libId) ? View.VISIBLE : View.INVISIBLE);
            }
        };
        refreshLibSelection.run();
        for (int i = 0; i < libBox.getChildCount(); i++) {
            final String libId = (String) libBox.getChildAt(i).getTag();
            libBox.getChildAt(i).setOnClickListener(v -> {
                draft.libId = libId;
                refreshLibSelection.run();
            });
        }

        AlertDialog dialog = new AppAlertDialogBuilder(this)
                .setTitle(isNew ? R.string.time_lib_new_title : R.string.time_lib_edit_title)
                .setView(content)
                .setPositiveButton(R.string.confirm, null)
                .setNegativeButton(R.string.cancel, null)
                .create();
        dialog.show();
        final Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        final Runnable validateTime = () -> {
            String error = timeRuleValidationError(rules, index, draft.start, draft.end);
            timeError.setText(error);
            timeError.setVisibility(error == null ? View.GONE : View.VISIBLE);
            positive.setEnabled(error == null);
        };
        final Runnable onTimeChanged = () -> {
            refreshTimes.run();
            validateTime.run();
        };
        content.findViewById(R.id.field_rule_start).setOnClickListener(v ->
                showTimeWheelPicker(rules, index, draft, true, onTimeChanged));
        content.findViewById(R.id.field_rule_end).setOnClickListener(v ->
                showTimeWheelPicker(rules, index, draft, false, onTimeChanged));
        validateTime.run();
        positive.setOnClickListener(v -> {
            if (timeRuleValidationError(rules, index, draft.start, draft.end) != null) {
                validateTime.run();
                return;
            }
            if (draft.libId == null) {
                Toast.makeText(this, R.string.time_lib_no_lib, Toast.LENGTH_SHORT).show();
                return;
            }
            if (isNew) {
                rules.add(draft);
            } else {
                rules.set(index, draft);
            }
            onChanged.run();
            render.run();
            dialog.dismiss();
        });
    }

    /** 单个时刻的滚轮弹窗：变化即校验，冲突时禁用「完成」。 */
    private void showTimeWheelPicker(final List<LibScheduleStore.Rule> rules, final int index,
            final LibScheduleStore.Rule draft, final boolean editingStart, final Runnable onChanged) {
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        int pad8 = (int) (8 * getResources().getDisplayMetrics().density);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, pad8);
        final NumberPicker[] wheels = timeWheels(editingStart ? draft.start : draft.end);
        box.addView(ruleWheelRow(wheels));
        final TextView timeError = new TextView(this);
        timeError.setTextSize(12);
        timeError.setTextColor(getColor(R.color.danger));
        timeError.setPadding(0, pad8, 0, 0);
        timeError.setVisibility(View.GONE);
        box.addView(timeError);

        AlertDialog dialog = new AppAlertDialogBuilder(this)
                .setTitle(editingStart ? R.string.time_lib_pick_start_title : R.string.time_lib_pick_end_title)
                .setView(box)
                .setPositiveButton(R.string.done, null)
                .setNegativeButton(R.string.cancel, null)
                .create();
        dialog.show();
        final Button done = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        final Runnable validate = () -> {
            int chosen = wheels[0].getValue() * 60 + wheels[1].getValue() * 15;
            int start = editingStart ? chosen : draft.start;
            int end = editingStart ? draft.end : chosen;
            String error = timeRuleValidationError(rules, index, start, end);
            timeError.setText(error);
            timeError.setVisibility(error == null ? View.GONE : View.VISIBLE);
            done.setEnabled(error == null);
        };
        NumberPicker.OnValueChangeListener listener = (picker, oldValue, newValue) -> validate.run();
        for (NumberPicker wheel : wheels) {
            wheel.setOnValueChangedListener(listener);
        }
        validate.run();
        done.setOnClickListener(v -> {
            if (!done.isEnabled()) {
                return;
            }
            int chosen = wheels[0].getValue() * 60 + wheels[1].getValue() * 15;
            if (editingStart) {
                draft.start = chosen;
            } else {
                draft.end = chosen;
            }
            onChanged.run();
            dialog.dismiss();
        });
    }

    private String timeRuleValidationError(List<LibScheduleStore.Rule> rules, int index,
            int start, int end) {
        if (start == end) {
            return getString(R.string.time_lib_same_hint);
        }
        for (int i = 0; i < rules.size(); i++) {
            if (i == index) {
                continue;
            }
            LibScheduleStore.Rule other = rules.get(i);
            if (LibScheduleStore.overlaps(start, end, other.start, other.end)) {
                return getString(R.string.time_lib_overlap_hint,
                        timeText(other.start), timeText(other.end), libNameOf(other.libId));
            }
        }
        return null;
    }

    /** 一对「时 / 分」滚轮（分钟按 15 步进，与间隔滚轮同口径）。 */
    private NumberPicker[] timeWheels(int minutes) {
        NumberPicker hour = new NumberPicker(this);
        hour.setMinValue(0);
        hour.setMaxValue(23);
        hour.setWrapSelectorWheel(true);
        hour.setFormatter(value -> String.format(Locale.getDefault(), "%02d", value));
        hour.setValue(minutes / 60);
        NumberPicker minute = new NumberPicker(this);
        minute.setMinValue(0);
        minute.setMaxValue(3);
        minute.setWrapSelectorWheel(true);
        minute.setDisplayedValues(new String[]{"00", "15", "30", "45"});
        minute.setValue((minutes % 60) / 15);
        return new NumberPicker[]{hour, minute};
    }

    /** 一组「时 / 分」滚轮排成一行（复用间隔滚轮的 wheelColumn 列样式）。 */
    private LinearLayout ruleWheelRow(NumberPicker[] wheels) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.addView(wheelColumn(wheels[0], getString(R.string.interval_hour)));
        row.addView(wheelColumn(wheels[1], getString(R.string.interval_minute)));
        return row;
    }

    // ==================== 图库 ====================

    void setupGalleryPage() {
        gallery.setupGalleryPage();
    }

    void refreshLibs() {
        gallery.refreshLibs();
    }

    void confirmDeleteLibs(final List<LibraryStore.Library> libs) {
        gallery.confirmDeleteLibs(libs);
    }

    // ==================== 库详情 ====================

    private void setupLibraryPage() {
        libraryToolbar = findViewById(R.id.toolbar_library);
        libraryRecycler = findViewById(R.id.recycler_library);
        wallpaperAdapter = new WallpaperAdapter();
        wallpaperColumns = prefs.getInt("wallpaper_columns", 2) == 3 ? 3 : 2;
        wallpaperLayout = new GridLayoutManager(this, wallpaperColumns);
        wallpaperLayout.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override
            public int getSpanSize(int position) {
                return wallpaperAdapter != null && wallpaperAdapter.isHeaderPosition(position)
                        ? wallpaperColumns : 1;
            }
        });
        libraryRecycler.setLayoutManager(wallpaperLayout);
        libraryRecycler.setAdapter(wallpaperAdapter);
        // 「整理」态拖动排序：按下即拎起（与图库卡片同一手感），落位只改内存顺序，点 ✓ 才写回
        wallpaperSortHelper = new ItemTouchHelper(new ItemTouchHelper.SimpleCallback(
                ItemTouchHelper.UP | ItemTouchHelper.DOWN | ItemTouchHelper.START | ItemTouchHelper.END, 0) {
            @Override
            public boolean isLongPressDragEnabled() {
                return false;
            }

            @Override
            public boolean onMove(@NonNull RecyclerView rv, @NonNull RecyclerView.ViewHolder from,
                                  @NonNull RecyclerView.ViewHolder to) {
                return wallpaperAdapter.isSortMode() && wallpaperAdapter.moveItem(
                        from.getBindingAdapterPosition(), to.getBindingAdapterPosition());
            }

            @Override
            public void clearView(@NonNull RecyclerView rv, @NonNull RecyclerView.ViewHolder holder) {
                super.clearView(rv, holder);
            }

            @Override
            public void onSwiped(@NonNull RecyclerView.ViewHolder holder, int direction) {
            }
        });
        wallpaperSortHelper.attachToRecyclerView(libraryRecycler);
        libraryToolbar.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == R.id.action_rename_lib) {
                showRenameLibDialog();
            } else if (id == R.id.action_sort_wallpapers) {
                if (!LibraryStore.isVirtual(currentLibId())) {
                    enterWallpaperSortMode();
                }
            } else if (id == R.id.action_select_wallpapers) {
                enterOrganizeMode();
            } else if (id == R.id.action_delete_lib) {
                LibraryStore.Library lib = currentLib();
                if (lib != null && !LibraryStore.isVirtual(lib.id)) {
                    confirmDeleteLibs(Collections.singletonList(lib));
                }
            } else if (id == R.id.action_trash_restore_all) {
                restoreAllTrash();
            } else if (id == R.id.action_trash_empty) {
                confirmEmptyTrash();
            } else if (id == R.id.action_select_all) {
                wallpaperAdapter.toggleSelectAll();
            } else if (id == R.id.action_sort_done) {
                exitWallpaperSortMode(true);
            }
            return true;
        });
        findViewById(R.id.btn_add).setOnClickListener(v -> showAddSourceSheet());
        setupAddFab();
        updateWallpaperOrganizeToolbar();
    }

    /**
     * 「添加」那颗键的两件事：
     * 一是网格往下滚就收成圆钮、回到顶部再摊开长条（三列时一格只有一百来 dp，长条压着右下角那格太显眼）；
     * 二是网格底部按它实测高度留位，而不是写死 96dp —— 大字体 / 大显示尺寸下这颗键会更高，
     * 写死的话滚到底最后一排仍被压住。
     */
    private void setupAddFab() {
        final ExtendedFloatingActionButton add = findViewById(R.id.btn_add);
        add.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            // 收起/摊开只变宽不变高，这里不会来回抖；相等就不再 setPadding，免得层层触发重排
            int reserve = add.getHeight() + dp(32);
            if (add.getHeight() > 0 && libraryRecycler.getPaddingBottom() != reserve) {
                libraryRecycler.setPadding(libraryRecycler.getPaddingStart(),
                        libraryRecycler.getPaddingTop(), libraryRecycler.getPaddingEnd(), reserve);
            }
        });
        libraryRecycler.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                syncAddFab();
            }
        });
    }

    /** 顶部摊开、离开顶部收起。EFAB 自己会忽略重复的 extend/shrink，可以每帧照调。 */
    private void syncAddFab() {
        ExtendedFloatingActionButton add = findViewById(R.id.btn_add);
        if (libraryRecycler.canScrollVertically(-1)) {
            add.shrink();
        } else {
            add.extend();
        }
    }

    /** 刷新库详情（头部 + 网格），单张详情开着的话一起跟上。 */
    void refreshList() {
        pruneDetailItems();
        LibraryStore.Library lib = currentLib();
        List<WallpaperStore.Item> items = lib == null
                ? new ArrayList<>() : WallpaperStore.loadByLib(this, lib.id);
        wallpaperAdapter.setItems(items);
        updateWallpaperOrganizeToolbar();
        // 虚拟库（收藏 / 最近删除）不能直接往里导入：收起「添加」
        if (!wallpaperAdapter.isOrganizeMode() && !wallpaperAdapter.isSortMode()) {
            ExtendedFloatingActionButton add = findViewById(R.id.btn_add);
            if (lib == null || LibraryStore.isVirtual(lib.id)) {
                add.hide();
            } else {
                add.show();
            }
        }
        // 删/移之后列表可能短到滚不动了，这时不会再来滚动回调，收起的「添加」得自己摊回去
        libraryRecycler.post(this::syncAddFab);
        // 筛选态下 setItems 是异步发布的，这一拍 items() 还是旧的；刷详情交给它的回调，
        // 否则会闪一下已经删掉/移走的那张
        if (wallpaperFilter == 0) {
            refreshDetail();
        }
    }

    /** 当前库 id（未初始化时从持久化恢复；指的是库详情正在看的库）。 */
    String currentLibId() {
        if (currentLibId == null) {
            currentLibId = prefs.getString(LibraryStore.KEY_CURRENT_LIB, null);
        }
        return currentLibId;
    }

    /** 库详情正在看的库，可能为 null。 */
    private LibraryStore.Library currentLib() {
        String id = currentLibId();
        return id == null ? null : LibraryStore.get(this, id);
    }

    /** 改库名（原来是点库名就地改，现在是顶栏铅笔开小窗）；留空保留原名。 */
    private void showRenameLibDialog() {
        final LibraryStore.Library lib = currentLib();
        if (lib == null || LibraryStore.isVirtual(lib.id)) {
            return;
        }
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setText(lib.name);
        input.selectAll();
        new AppAlertDialogBuilder(this)
                .setTitle(R.string.lib_rename)
                .setView(wrapInput(input, R.string.lib_name_hint))
                .setPositiveButton(R.string.confirm, (dialog, which) -> {
                    LibraryStore.setName(this, lib.id, input.getText().toString());
                    refreshList();
                    refreshSlotCards();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
        input.requestFocus();
    }

    /** 进多选：底部动作条（移动到 / 复制到 / 移出）顶上，「添加」收起。 */
    private void enterOrganizeMode() {
        wallpaperAdapter.setOrganizeMode(true);
        ((ExtendedFloatingActionButton) findViewById(R.id.btn_add)).hide();
        selectionBar.setVisibility(View.VISIBLE);
        updateBottomNav();
        updateWallpaperOrganizeToolbar();
    }

    /** 退多选：勾选清空，动作条与「添加」回到原样。 */
    private void exitOrganizeMode() {
        if (!wallpaperAdapter.isOrganizeMode()) {
            return;
        }
        wallpaperAdapter.setOrganizeMode(false);
        if (LibraryStore.isVirtual(currentLibId())) {
            ((ExtendedFloatingActionButton) findViewById(R.id.btn_add)).hide();
        } else {
            ((ExtendedFloatingActionButton) findViewById(R.id.btn_add)).show();
        }
        selectionBar.setVisibility(View.GONE);
        updateBottomNav();
        updateWallpaperOrganizeToolbar();
    }

    /**
     * 进「整理」：拖动格子改这个库的壁纸顺序（写进 library.json，网格与顺序切换都按它走）。
     * 与多选互斥（一次只做一件事）；筛选态下只排子集，所以先退回「全部」再看得到真实顺序。
     */
    private void enterWallpaperSortMode() {
        if (wallpaperAdapter.isOrganizeMode()) {
            exitOrganizeMode();
        }
        if (wallpaperFilter != 0) {
            wallpaperFilter = 0;
            refreshList();
        }
        wallpaperAdapter.setSortMode(true);
        ((ExtendedFloatingActionButton) findViewById(R.id.btn_add)).hide();
        selectionBar.setVisibility(View.GONE);
        updateBottomNav();
        updateWallpaperOrganizeToolbar();
    }

    /** 退「整理」：save=true（✓）落盘当前顺序；save=false（返回/✕）放弃本次调整并还原顺序。 */
    private void exitWallpaperSortMode(boolean save) {
        if (!wallpaperAdapter.isSortMode()) {
            return;
        }
        if (save) {
            saveWallpaperOrder();
        } else {
            wallpaperAdapter.restoreSortOrder();
        }
        wallpaperAdapter.setSortMode(false);
        if (LibraryStore.isVirtual(currentLibId())) {
            ((ExtendedFloatingActionButton) findViewById(R.id.btn_add)).hide();
        } else {
            ((ExtendedFloatingActionButton) findViewById(R.id.btn_add)).show();
        }
        updateBottomNav();
        updateWallpaperOrganizeToolbar();
    }

    /** 把网格现在的顺序写回这个库（后台线程，写盘失败不打断界面）。 */
    private void saveWallpaperOrder() {
        final String libId = currentLibId();
        if (libId == null || LibraryStore.isVirtual(libId)) {
            return;
        }
        final List<String> ids = wallpaperAdapter.currentIdsInOrder();
        final Context app = getApplicationContext();
        new Thread(() -> {
            try {
                WallpaperStore.setLibOrder(app, libId, ids);
            } catch (Exception ignored) {
            }
        }, "wallpaper-order").start();
    }

    /** 顶栏随多选态刷新：普通 = ← 库名 + 铅笔 + ⋯；多选 = ✕ + 已选 N 张 + 全选。 */
    private void updateWallpaperOrganizeToolbar() {
        if (libraryToolbar == null) {
            return;
        }
        boolean organize = wallpaperAdapter.isOrganizeMode();
        int count = wallpaperAdapter.selectedCount();
        boolean selected = count > 0;
        boolean favoriteLib = LibraryStore.isFavorite(currentLibId());
        boolean trashLib = LibraryStore.isTrash(currentLibId());
        // 悬浮栏只有图标：不可点的那几颗压到 38% 透明度，ImageButton 自己不会变灰
        bindSelectionButton(R.id.sel_fav, selected);
        bindSelectionButton(R.id.sel_save, selected);
        bindSelectionButton(R.id.sel_set_wallpaper, count == 1 && !trashLib);
        bindSelectionButton(R.id.sel_remove, selected && !favoriteLib);
        bindSelectionButton(R.id.sel_more, selected);
        bindFavoriteButton();
        if (!organize || !selected) {
            dismissSelectionMore();
        }
        boolean sorting = wallpaperAdapter.isSortMode();
        int modeKey = sorting ? 2 : organize ? 1 : 0;
        boolean modeChanged = modeKey != lastWallpaperToolbarMode;
        lastWallpaperToolbarMode = modeKey;
        UiMotion.refreshToolbar(libraryToolbar, modeChanged, () -> {
            Menu menu = libraryToolbar.getMenu();
            menu.setGroupVisible(R.id.group_library_normal, !organize && !sorting);
            menu.setGroupVisible(R.id.group_library_select, organize);
            menu.setGroupVisible(R.id.group_library_sort, sorting);
            boolean virtual = LibraryStore.isVirtual(currentLibId());
            boolean trash = LibraryStore.isTrash(currentLibId());
            boolean hasItems = !wallpaperAdapter.items().isEmpty();
            MenuItem renameItem = menu.findItem(R.id.action_rename_lib);
            if (renameItem != null) renameItem.setVisible(!virtual);
            MenuItem sortItem = menu.findItem(R.id.action_sort_wallpapers);
            if (sortItem != null) sortItem.setVisible(!virtual);
            MenuItem deleteItem = menu.findItem(R.id.action_delete_lib);
            if (deleteItem != null) deleteItem.setVisible(!virtual);
            MenuItem restoreAll = menu.findItem(R.id.action_trash_restore_all);
            if (restoreAll != null) restoreAll.setVisible(trash && hasItems);
            MenuItem emptyTrash = menu.findItem(R.id.action_trash_empty);
            if (emptyTrash != null) emptyTrash.setVisible(trash && hasItems);
            if (sorting) {
                libraryToolbar.setNavigationIcon(R.drawable.ic_close);
                libraryToolbar.setNavigationOnClickListener(v -> exitWallpaperSortMode(false));
                libraryToolbar.setTitle(R.string.gallery_reorder);
            } else if (organize) {
                libraryToolbar.setNavigationIcon(R.drawable.ic_close);
                libraryToolbar.setNavigationOnClickListener(v -> exitOrganizeMode());
                libraryToolbar.setTitle(getString(R.string.sel_count, wallpaperAdapter.selectedCount()));
            } else {
                libraryToolbar.setNavigationIcon(R.drawable.ic_back);
                libraryToolbar.setNavigationOnClickListener(v -> closeLibrary());
                LibraryStore.Library lib = currentLib();
                libraryToolbar.setTitle(lib == null ? "" : lib.name);
            }
        });
        UiMotion.animateHintVisibility((ViewGroup) pageLibrary,
                findViewById(R.id.tv_library_sort_hint), sorting);
    }

    private void setupSelectionBar() {
        findViewById(R.id.sel_fav).setOnClickListener(v -> toggleFavoriteForSelection());
        findViewById(R.id.sel_save).setOnClickListener(v -> saveSelectionToAlbum());
        findViewById(R.id.sel_set_wallpaper).setOnClickListener(v -> setWallpaperForSelection());
        findViewById(R.id.sel_remove).setOnClickListener(v -> {
            List<String> ids = wallpaperAdapter.selectedIdsInOrder();
            if (LibraryStore.isTrash(currentLibId())) {
                confirmPurgeSelected(ids);
            } else {
                confirmRemoveSelected(ids);
            }
        });
        findViewById(R.id.sel_more).setOnClickListener(v -> showSelectionMore(v));
    }

    private void bindSelectionButton(int id, boolean enabled) {
        View button = findViewById(id);
        button.setEnabled(enabled);
        button.setAlpha(enabled ? 1f : 0.32f);
    }

    /** 勾的全都收藏了：心形实心，再点就是取消收藏；否则空心，点了把没收藏的那些都收藏上。 */
    private boolean selectionAllFavorite() {
        List<String> ids = wallpaperAdapter.selectedIdsInOrder();
        if (ids.isEmpty()) {
            return false;
        }
        for (String id : ids) {
            WallpaperStore.Item item = WallpaperStore.get(this, id);
            if (item == null || !item.favorite) {
                return false;
            }
        }
        return true;
    }

    private void bindFavoriteButton() {
        ImageButton fav = findViewById(R.id.sel_fav);
        boolean all = selectionAllFavorite();
        fav.setImageResource(all ? R.drawable.ic_sel_heart_filled : R.drawable.ic_sel_heart);
        CharSequence label = getString(all ? R.string.sel_unfav : R.string.sel_fav);
        fav.setContentDescription(label);
        fav.setTooltipText(label);
    }

    /**
     * 批量收藏 / 取消收藏：勾的里面还有没收藏的就一律收藏，全都收藏了就一律取消。
     * 只改 library.json 的 fav 字段；做完<b>不退出多选</b>，心形当场变实心/空心就是反馈。
     */
    private void toggleFavoriteForSelection() {
        List<String> ids = wallpaperAdapter.selectedIdsInOrder();
        if (ids.isEmpty()) {
            return;
        }
        boolean target = !selectionAllFavorite();
        List<WallpaperStore.Item> items = WallpaperStore.load(this);
        for (WallpaperStore.Item item : items) {
            if (ids.contains(item.id)) {
                item.favorite = target;
            }
        }
        try {
            WallpaperStore.saveItems(this, items);
        } catch (Exception e) {
            Toast.makeText(this, R.string.organize_failed, Toast.LENGTH_LONG).show();
            return;
        }
        bindFavoriteButton();
        Toast.makeText(this, target ? R.string.fav_done : R.string.unfav_done, Toast.LENGTH_SHORT).show();
        // 格子右下角的粉心当场跟上（DisplayRow 带着 favorite，只重绑变了的那几格）
        refreshList();
    }

    /**
     * 保存：先问存哪一份（成品图 / 原图，v3.189），再把勾的那几张的原始字节存进相册 Pictures/WallSwitch。
     * 同一张同一份再存是覆盖，不叠副本；原图名字带 _original，和成品图分开。
     * 选原图时没留存原图的老壁纸跳过并报数。弹窗是纯列表（不配 setMessage，否则列表被量成零高）。
     */
    private void saveSelectionToAlbum() {
        final List<String> ids = wallpaperAdapter.selectedIdsInOrder();
        if (ids.isEmpty()) {
            return;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Toast.makeText(this, R.string.album_save_unsupported, Toast.LENGTH_LONG).show();
            return;
        }
        new AppAlertDialogBuilder(this)
                .setTitle(R.string.save_pick_title)
                .setItems(new CharSequence[]{getString(R.string.save_pick_full),
                        getString(R.string.save_pick_original), getString(R.string.save_pick_both)},
                        (d, which) -> saveToAlbum(ids, which != 1, which != 0))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** @param full 存成品图；@param original 存原图（「均下载」两个都为真） */
    private void saveToAlbum(final List<String> ids, final boolean full, final boolean original) {
        final Context app = getApplicationContext();
        Toast.makeText(this, getString(R.string.album_save_running, ids.size()), Toast.LENGTH_SHORT).show();
        exitOrganizeMode();
        new Thread(() -> {
            int fullOk = 0;
            int originalOk = 0;
            int missing = 0;
            int failed = 0;
            for (String id : ids) {
                String tag = id.substring(0, Math.min(8, id.length()));
                if (full) {
                    File file = WallpaperStore.getFullFile(app, id);
                    boolean png = file.getName().endsWith(".png");
                    if (file.isFile() && saveFileToAlbum(app, file,
                            "wallswitch_" + tag + (png ? ".png" : ".jpg"), png ? "image/png" : "image/jpeg")) {
                        fullOk++;
                    } else {
                        failed++;
                    }
                }
                if (original) {
                    File file = WallpaperStore.getOriginalFile(app, id);
                    if (!file.isFile() || file.length() == 0L) {
                        missing++;
                    } else {
                        String[] type = WallpaperInfo.albumTypeOf(WallpaperInfo.sniffFileFormat(file));
                        if (saveFileToAlbum(app, file, "wallswitch_" + tag + "_original" + type[0], type[1])) {
                            originalOk++;
                        } else {
                            failed++;
                        }
                    }
                }
            }
            final int savedFull = fullOk;
            final int savedOriginal = originalOk;
            final int saved = fullOk + originalOk;
            final int skipped = missing;
            final int failedCount = failed;
            runOnUiThread(() -> {
                String text;
                if (full && original && saved > 0 && failedCount == 0) {
                    // 均下载：两份分开报数（缺原图的老壁纸只少了原图那一份）
                    text = getString(R.string.album_save_both_done, savedFull, savedOriginal);
                } else if (saved == 0 && skipped > 0 && failedCount == 0) {
                    text = getString(R.string.album_save_none_original);
                } else if (saved == 0) {
                    text = getString(R.string.album_save_failed);
                } else if (failedCount > 0) {
                    text = getString(R.string.album_save_partial, saved, failedCount + skipped);
                } else if (skipped > 0) {
                    text = getString(R.string.album_save_no_original, saved, skipped);
                } else {
                    text = getString(R.string.album_save_done, saved);
                }
                Toast.makeText(app, text, Toast.LENGTH_LONG).show();
            });
        }, "save-selection").start();
    }

    private static boolean saveFileToAlbum(Context app, File file, String name, String mime) {
        try (FileInputStream in = new FileInputStream(file)) {
            return TakeoverManager.saveStreamToAlbum(app, name, mime, in) != null;
        } catch (Exception | OutOfMemoryError e) {
            return false;
        }
    }

    /** 设为壁纸：恰好勾一张时可点，走单张预览页那个「桌面 / 锁屏 / 均应用」弹窗。 */
    private void setWallpaperForSelection() {
        List<String> ids = wallpaperAdapter.selectedIdsInOrder();
        if (ids.size() != 1) {
            return;
        }
        WallpaperStore.Item item = WallpaperStore.get(this, ids.get(0));
        if (item == null) {
            return;
        }
        exitOrganizeMode();
        showSetWallpaperDialog(item);
    }

    private android.widget.PopupWindow selectionMore;
    private long selectionMoreDismissedAt;

    private void dismissSelectionMore() {
        if (selectionMore != null) {
            selectionMore.dismiss();
            selectionMore = null;
        }
    }

    /**
     * 「更多」：向上弹出 移动到 / 复制到 / 设为封面 / 夜间禁用 / 详细信息。
     * 设为封面与详细信息只在恰好勾一张时可点；封面、夜间两行的文案按勾选的现状取反。
     * 展开期间那颗「更多」变实心，收起复原。
     */
    private void showSelectionMore(View anchor) {
        if (selectionMore != null) {
            dismissSelectionMore();
            return;
        }
        // 菜单开着时点「更多」：触摸先在窗外把菜单收掉，紧接着这次点击又会把它打开 —— 刚收起就当是在收
        if (android.os.SystemClock.uptimeMillis() - selectionMoreDismissedAt < 300) {
            return;
        }
        final List<String> ids = wallpaperAdapter.selectedIdsInOrder();
        if (ids.isEmpty()) {
            return;
        }
        View content = LayoutInflater.from(this).inflate(R.layout.popup_selection_more, null, false);
        // inflate 时没有父容器，根上的 220dp 不会生效：宽度在这里给死
        final android.widget.PopupWindow popup = new android.widget.PopupWindow(content,
                dp(220), ViewGroup.LayoutParams.WRAP_CONTENT, true);
        // 底放在窗口上（不是内容上），elevation 才有轮廓可投阴影
        popup.setBackgroundDrawable(getDrawable(R.drawable.popup_menu_background));
        popup.setElevation(dp(8));
        popup.setOutsideTouchable(true);
        boolean single = ids.size() == 1;
        boolean virtualSource = LibraryStore.isVirtual(itemActionLibId());
        boolean trashSource = LibraryStore.isTrash(itemActionLibId());
        boolean isCover = single && ids.get(0).equals(LibraryStore.coverId(this, currentLibId()));
        TextView cover = content.findViewById(R.id.more_cover);
        cover.setText(isCover ? R.string.sel_uncover : R.string.sel_cover);
        TextView night = content.findViewById(R.id.more_night);
        night.setText(selectionAllNightOff(ids) ? R.string.sel_night_off : R.string.sel_night);
        if (virtualSource) {
            content.findViewById(R.id.more_move).setVisibility(View.GONE);
            content.findViewById(R.id.more_copy).setVisibility(View.GONE);
        }
        if (trashSource) {
            cover.setVisibility(View.GONE);
        }
        for (int id : new int[]{R.id.more_cover, R.id.more_info}) {
            View row = content.findViewById(id);
            if (id == R.id.more_cover && trashSource) {
                continue;
            }
            row.setEnabled(single);
            row.setAlpha(single ? 1f : 0.38f);
        }
        content.findViewById(R.id.more_move).setOnClickListener(v -> {
            dismissSelectionMore();
            showOrganizeTargetDialog(true, wallpaperAdapter.selectedIdsInOrder());
        });
        content.findViewById(R.id.more_copy).setOnClickListener(v -> {
            dismissSelectionMore();
            showOrganizeTargetDialog(false, wallpaperAdapter.selectedIdsInOrder());
        });
        cover.setOnClickListener(v -> {
            dismissSelectionMore();
            toggleCoverForSelection();
        });
        night.setOnClickListener(v -> {
            dismissSelectionMore();
            toggleNightForSelection();
        });
        content.findViewById(R.id.more_info).setOnClickListener(v -> {
            dismissSelectionMore();
            List<String> now = wallpaperAdapter.selectedIdsInOrder();
            WallpaperStore.Item item = now.size() == 1 ? WallpaperStore.get(this, now.get(0)) : null;
            if (item != null) {
                WallpaperInfoSheet.show(this, item);
            }
        });
        final ImageButton more = (ImageButton) anchor;
        more.setBackgroundResource(R.drawable.sel_more_open_bg);
        more.setImageTintList(ColorStateList.valueOf(MaterialColors.getColor(more,
                com.google.android.material.R.attr.colorSurface)));
        popup.setOnDismissListener(() -> {
            if (selectionMore == popup) {
                selectionMore = null;
            }
            selectionMoreDismissedAt = android.os.SystemClock.uptimeMillis();
            android.util.TypedValue ripple = new android.util.TypedValue();
            getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true);
            more.setBackgroundResource(ripple.resourceId);
            more.setImageTintList(ColorStateList.valueOf(MaterialColors.getColor(more,
                    com.google.android.material.R.attr.colorOnSurface)));
        });
        // 贴着悬浮栏右上方弹出：右边与悬浮栏右缘对齐，底边比悬浮栏顶高 8dp
        content.measure(View.MeasureSpec.makeMeasureSpec(dp(220), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.UNSPECIFIED);
        View bar = findViewById(R.id.selection_bar);
        int[] barPos = new int[2];
        bar.getLocationInWindow(barPos);
        View root = findViewById(R.id.app_root);
        int x = barPos[0] + bar.getWidth() - content.getMeasuredWidth();
        int y = barPos[1] - content.getMeasuredHeight() - dp(8);
        selectionMore = popup;
        popup.showAtLocation(root, Gravity.TOP | Gravity.START, Math.max(0, x), Math.max(0, y));
    }

    private boolean selectionAllNightOff(List<String> ids) {
        if (ids.isEmpty()) {
            return false;
        }
        for (String id : ids) {
            WallpaperStore.Item item = WallpaperStore.get(this, id);
            if (item == null || !item.nightOff) {
                return false;
            }
        }
        return true;
    }

    /**
     * 批量打/摘「夜间禁用」标（v3.152）：勾选集合里还有没禁用的就一律禁用，全都禁用了就一律解除。
     * 只改 library.json 的 night_off 字段，不动文件、不动指针 —— 屏上那张被禁用了也不当场换，
     * 下一轮切换（或白天切回）自然修正。
     */
    private void toggleNightForSelection() {
        List<String> ids = wallpaperAdapter.selectedIdsInOrder();
        if (ids.isEmpty()) {
            return;
        }
        List<WallpaperStore.Item> items = WallpaperStore.load(this);
        boolean targetOff = false;
        for (WallpaperStore.Item item : items) {
            if (ids.contains(item.id) && !item.nightOff) {
                targetOff = true;
                break;
            }
        }
        for (WallpaperStore.Item item : items) {
            if (ids.contains(item.id)) {
                item.nightOff = targetOff;
            }
        }
        try {
            WallpaperStore.saveItems(this, items);
        } catch (Exception e) {
            Toast.makeText(this, R.string.organize_failed, Toast.LENGTH_LONG).show();
            return;
        }
        Toast.makeText(this, getString(targetOff ? R.string.night_mark_done
                : R.string.night_unmark_done, ids.size()), Toast.LENGTH_SHORT).show();
        exitOrganizeMode();
    }

    /**
     * 把勾的那一张设为当前库封面（已经是就取消，恢复自动挑选）。只改 libraries.json 的 cover 字段，
     * 图库卡片、库头部横幅与各个选库列表都是现读。做完退出多选，头部横幅当场换。
     */
    private void toggleCoverForSelection() {
        List<String> ids = wallpaperAdapter.selectedIdsInOrder();
        LibraryStore.Library lib = currentLib();
        if (ids.size() != 1 || lib == null) {
            return;
        }
        String id = ids.get(0);
        boolean unset = id.equals(LibraryStore.coverId(this, lib.id));
        LibraryStore.setCover(this, lib.id, unset ? null : id);
        Toast.makeText(this, unset ? getString(R.string.cover_unset_done)
                : getString(R.string.cover_set_done, lib.name), Toast.LENGTH_SHORT).show();
        exitOrganizeMode();
        wallpaperAdapter.refreshHeader();
    }

    /** 「添加」的来源面板：相册（图片与 MP4 混选）/ 图片或视频链接。 */
    private void showAddSourceSheet() {
        final BottomSheetDialog sheet = new BottomSheetDialog(this);
        View content = LayoutInflater.from(this).inflate(R.layout.sheet_add_source, null, false);
        sheet.setContentView(content);
        LibraryStore.Library target = currentLib();
        TextView hint = content.findViewById(R.id.tv_add_target);
        hint.setText(target == null ? getString(R.string.design_import_note)
                : getString(R.string.design_import_target, target.name) + "\n"
                        + getString(R.string.design_import_note));
        content.findViewById(R.id.row_add_album).setOnClickListener(v -> {
            sheet.dismiss();
            launchPicker();
        });
        content.findViewById(R.id.row_add_link).setOnClickListener(v -> {
            sheet.dismiss();
            showLinkInputDialog();
        });
        sheet.show();
    }

    /** 头部两颗键：这一面在用这个库 = 「使用中」（点开那一面的设置面板），否则 = 「设为…」（二次确认）。 */
    private void bindScopeButton(MaterialButton button, final boolean forHome, final String libId) {
        boolean using = LibraryStore.ownsScope(this, libId, forHome);
        button.setText(using ? (forHome ? R.string.lib_using_home : R.string.lib_using_lock)
                : (forHome ? R.string.lib_set_home : R.string.lib_set_lock));
        button.setIconResource(using ? R.drawable.ic_check : (forHome ? R.drawable.ic_home : R.drawable.ic_lock));
        int primary = MaterialColors.getColor(button, androidx.appcompat.R.attr.colorPrimary);
        if (using) {
            button.setBackgroundTintList(ColorStateList.valueOf(MaterialColors.getColor(button,
                    com.google.android.material.R.attr.colorSecondaryContainer)));
            int on = MaterialColors.getColor(button, com.google.android.material.R.attr.colorOnSecondaryContainer);
            button.setTextColor(on);
            button.setIconTint(ColorStateList.valueOf(on));
            button.setStrokeWidth(0);
        } else {
            button.setBackgroundTintList(ColorStateList.valueOf(Color.TRANSPARENT));
            button.setTextColor(primary);
            button.setIconTint(ColorStateList.valueOf(primary));
            button.setStrokeWidth(dp(1));
            button.setStrokeColor(ColorStateList.valueOf(MaterialColors.getColor(button,
                    com.google.android.material.R.attr.colorOutline)));
        }
        button.setOnClickListener(v -> {
            if (LibraryStore.ownsScope(this, libId, forHome)) {
                showSlotSettingsSheet(forHome);
            } else {
                confirmSlotLib(forHome, libId);
            }
        });
    }

    /**
     * 库详情适配器：第 0 格是头部（占满三列），其余是三列正方形壁纸格。
     * 点格 = 单张详情（多选态 = 勾选）；长按 = 进多选并勾上这张。
     */
    class WallpaperAdapter extends ImageAdapter {

        WallpaperAdapter() { super(MainActivity.this); }

        private static final int TYPE_HEADER = 0;
        private static final int TYPE_CELL = 1;
        private List<WallpaperStore.Item> allItems = new ArrayList<>();
        private List<WallpaperStore.Item> items = new ArrayList<>();
        private List<DisplayRow> snapshots = Collections.singletonList(displayRow("library-header"));
        private int filterGeneration;
        private String entryLibraryId;
        private String entryCoverId;
        private boolean organizeMode;
        // 「整理」态：拖动格子改这个库的顺序（与多选互斥，勾选集合与它无关）
        private boolean sortMode;
        // 进入整理时的顺序快照（id 串）：返回/✕ 放弃时用它把内存顺序原样还原
        private List<String> sortStartIds;
        private long sortModeChangedAt;
        // 勾选按壁纸 id 记，不按下标：一次整理会把选中的那几张从这一页摘走，下标会串位
        private final Set<String> selectedIds = new HashSet<>();
        // 定位高亮按 id 保存；重绑同一格时保留正在进行的整格放大呼吸。
        private String locateHighlightId;
        private View locatePulseView;
        private int locateHighlightPosition;
        private long locateHighlightUntil;

        List<WallpaperStore.Item> items() {
            return items;
        }

        /** 最近删除没有头部（不预留封面与设为桌面/锁屏的占位）；其它库照常显示头部。 */
        private boolean showHeader() {
            String id = currentLibId();
            return id == null || !LibraryStore.isTrash(id);
        }

        /** 头部占用的适配器格数（0 或 1）：条目下标换算适配器下标统一加它。 */
        int headerOffset() {
            return showHeader() ? 1 : 0;
        }

        boolean isHeaderPosition(int adapterPosition) {
            return showHeader() && adapterPosition == 0;
        }

        int positionOf(String wallpaperId) {
            if (wallpaperId == null) {
                return -1;
            }
            for (int i = 0; i < items.size(); i++) {
                if (wallpaperId.equals(items.get(i).id)) {
                    return i;
                }
            }
            return -1;
        }

        void clearLocateHighlight() {
            locateHandler.removeCallbacksAndMessages(null);
            locateHighlightId = null;
            locatePulseView = null;
            locateHighlightPosition = 0;
            locateHighlightUntil = 0L;
            for (int i = 0; i < libraryRecycler.getChildCount(); i++) {
                resetLocateHighlight(libraryRecycler.getChildAt(i));
            }
        }

        private void resetLocateHighlight(View itemView) {
            if (itemView == null) {
                return;
            }
            itemView.animate().cancel();
            itemView.setAlpha(1f);
            itemView.setScaleX(1f);
            itemView.setScaleY(1f);
            itemView.setTranslationX(0f);
            itemView.setTranslationY(0f);
            itemView.setTranslationZ(0f);
            itemView.setPivotX(itemView.getWidth() * 0.5f);
            itemView.setPivotY(itemView.getHeight() * 0.5f);
            if (locatePulseView == itemView) {
                locatePulseView = null;
            }
        }

        private void dimLocateHighlight(View itemView) {
            if (itemView == null || itemView == locatePulseView) {
                return;
            }
            itemView.animate().cancel();
            itemView.setScaleX(1f);
            itemView.setScaleY(1f);
            itemView.setTranslationX(0f);
            itemView.setTranslationY(0f);
            itemView.setTranslationZ(0f);
            itemView.setPivotX(itemView.getWidth() * 0.5f);
            itemView.setPivotY(itemView.getHeight() * 0.5f);
            itemView.setAlpha(0.35f);
        }

        private void bindLocateHighlight(View itemView, String wallpaperId) {
            boolean active = locateHighlightId != null
                    && SystemClock.elapsedRealtime() < locateHighlightUntil;
            if (active) {
                if (wallpaperId != null && wallpaperId.equals(locateHighlightId)) {
                    showLocateHighlightOnView(itemView);
                } else {
                    dimLocateHighlight(itemView);
                }
            } else {
                if (wallpaperId != null && wallpaperId.equals(locateHighlightId)) {
                    clearLocateHighlight();
                } else {
                    resetLocateHighlight(itemView);
                }
            }
        }

        private void showLocateHighlightOnView(View itemView) {
            if (itemView == null || locatePulseView == itemView) {
                return;
            }
            locatePulseView = itemView;
            itemView.animate().cancel();
            itemView.setAlpha(1f);
            itemView.setScaleX(1f);
            itemView.setScaleY(1f);
            itemView.setTranslationX(0f);
            itemView.setTranslationY(0f);
            itemView.setTranslationZ(dp(8));
            applyLocatePivot(itemView);
            if (ValueAnimator.areAnimatorsEnabled()) {
                pulseLocateCell(itemView, 2);
            } else {
                itemView.setScaleX(1.12f);
                itemView.setScaleY(1.12f);
            }
        }

        /** 边缘格锚定外侧边，只向网格内部放大；不挪位置，也不会被屏幕裁掉。 */
        private void applyLocatePivot(View itemView) {
            int column = (locateHighlightPosition - headerOffset()) % wallpaperColumns;
            float pivotX = itemView.getWidth() * 0.5f;
            if (column == 0) {
                pivotX = 0f;
            } else if (column == wallpaperColumns - 1) {
                pivotX = itemView.getWidth();
            }

            float extra = itemView.getHeight() * 0.06f;
            int top = itemView.getTop() - libraryRecycler.getPaddingTop();
            int bottom = libraryRecycler.getHeight() - libraryRecycler.getPaddingBottom() - itemView.getBottom();
            float pivotY = itemView.getHeight() * 0.5f;
            if (top < extra) {
                pivotY = 0f;
            } else if (bottom < extra) {
                pivotY = itemView.getHeight();
            }
            itemView.setPivotX(pivotX);
            itemView.setPivotY(pivotY);
        }

        private void dimLocateNeighbors(View target) {
            for (int i = 0; i < libraryRecycler.getChildCount(); i++) {
                View child = libraryRecycler.getChildAt(i);
                RecyclerView.ViewHolder holder = libraryRecycler.getChildViewHolder(child);
                if (holder.getBindingAdapterPosition() >= headerOffset() && child != target) {
                    dimLocateHighlight(child);
                }
            }
        }

        /** 目标整格放大呼吸两次并临时压暗周围格子；边缘格通过缩放锚点向网格内部长大。 */
        void animateLocateHighlight(View itemView, String wallpaperId, int adapterPosition) {
            if (wallpaperId == null || itemView == null) {
                return;
            }
            clearLocateHighlight();
            locateHighlightId = wallpaperId;
            locateHighlightPosition = adapterPosition;
            locateHighlightUntil = SystemClock.elapsedRealtime() + 900L;
            dimLocateNeighbors(itemView);
            showLocateHighlightOnView(itemView);
            locateHandler.postDelayed(this::clearLocateHighlight, 900L);
        }

        private void pulseLocateCell(View itemView, int remaining) {
            if (remaining <= 0 || !ValueAnimator.areAnimatorsEnabled()) {
                itemView.setScaleX(1f);
                itemView.setScaleY(1f);
                return;
            }
            itemView.animate().scaleX(1.12f).scaleY(1.12f).setDuration(180)
                    .withEndAction(() -> itemView.animate().scaleX(1f).scaleY(1f).setDuration(160)
                            .withEndAction(() -> pulseLocateCell(itemView, remaining - 1))
                            .start())
                    .start();
        }

        void setItems(List<WallpaperStore.Item> newItems) {
            allItems = new ArrayList<>(newItems);
            final int generation = ++filterGeneration;
            final int filter = wallpaperFilter;
            if (filter == 0) {
                publishItems(newItems);
                return;
            }
            imageLoader.execute(() -> {
                List<WallpaperStore.Item> filtered = new ArrayList<>();
                for (WallpaperStore.Item item : newItems) {
                    if (WallpaperStore.isLive(MainActivity.this, item.id) == (filter == 1)) {
                        filtered.add(item);
                    }
                }
                runOnUiThread(() -> {
                    if (isDestroyed() || generation != filterGeneration) return;
                    motion.whenIdle("wallpaper-filter", () -> {
                        if (!isDestroyed() && generation == filterGeneration) {
                            publishItems(filtered);
                            updateWallpaperOrganizeToolbar();
                            refreshDetail();
                        }
                    });
                });
            });
        }

        private void publishItems(List<WallpaperStore.Item> visible) {
            List<DisplayRow> next = new ArrayList<>();
            LibraryStore.Library lib = currentLib();
            String cover = lib == null ? null : libCoverId(lib);
            entryLibraryId = lib == null ? null : lib.id;
            entryCoverId = cover;
            // 最近删除不需要封面与「设为桌面/锁屏」头部，直接不占这一行
            if (showHeader()) {
                next.add(displayRow("library-header", lib == null ? null : lib.id,
                        lib == null ? null : lib.name, cover, imageRevision(cover), imageClearEpoch, allItems.size(),
                        visible.isEmpty(), wallpaperFilter,
                        lib != null && LibraryStore.ownsScope(MainActivity.this, lib.id, true),
                        lib != null && LibraryStore.ownsScope(MainActivity.this, lib.id, false)));
            }
            next.addAll(wallpaperRows(visible));
            List<DisplayRow> before = snapshots;
            snapshots = next;
            items = new ArrayList<>(visible);
            Set<String> alive = new HashSet<>();
            for (WallpaperStore.Item item : visible) {
                alive.add(item.id);
            }
            selectedIds.retainAll(alive);
            if (!before.equals(next)) diffRows(before, next).dispatchUpdatesTo(this);
        }

        void refreshHeader() {
            publishItems(items);
        }

        /** 只确认列表数据已经切成当前库；真正布局/图片绑定不阻塞覆盖层转场。 */
        boolean isDataReady() {
            return entryLibraryId != null && entryLibraryId.equals(currentLibId());
        }

        boolean isOrganizeMode() {
            return organizeMode;
        }

        int selectedCount() {
            return selectedIds.size();
        }

        /** 勾中的那几张 id，按这一页的显示顺序给（弹窗与报数都用它）。 */
        List<String> selectedIdsInOrder() {
            List<String> ids = new ArrayList<>();
            for (WallpaperStore.Item item : items) {
                if (selectedIds.contains(item.id)) {
                    ids.add(item.id);
                }
            }
            return ids;
        }

        void setOrganizeMode(boolean on) {
            organizeMode = on;
            if (on) {
                sortMode = false;
            }
            selectedIds.clear();
            // 不用 notifyDataSetChanged：那样格子会被作废、拆进回收池再重新 inflate，换手的 ImageView 被清图重解，壁纸一多整屏闪一下
            int offset = headerOffset();
            if (offset > 0) {
                notifyItemChanged(0);
            }
            if (!items.isEmpty()) {
                notifyItemRangeChanged(offset, items.size());
            }
        }

        boolean isSortMode() {
            return sortMode;
        }

        void setSortMode(boolean on) {
            if (on) {
                sortStartIds = currentIdsInOrder();
            } else {
                sortStartIds = null;
            }
            sortModeChangedAt = SystemClock.elapsedRealtime();
            setReorderAnimator(on);
            sortMode = on;
            if (on) {
                organizeMode = false;
                selectedIds.clear();
            }
            int offset = headerOffset();
            if (offset > 0) {
                notifyItemChanged(0);
            }
            if (!items.isEmpty()) {
                notifyItemRangeChanged(offset, items.size());
            }
        }

        /** 放弃整理：把内存里的顺序退回到进入整理时的样子（不动 library.json）。 */
        void restoreSortOrder() {
            if (sortStartIds == null) {
                return;
            }
            List<WallpaperStore.Item> ordered = new ArrayList<>();
            for (String id : sortStartIds) {
                for (WallpaperStore.Item item : items) {
                    if (item.id.equals(id)) {
                        ordered.add(item);
                        break;
                    }
                }
            }
            if (ordered.size() != items.size()) {
                return;
            }
            items = ordered;
            allItems = new ArrayList<>(ordered);
            publishItems(items);
        }

        /** 该库当前显示顺序的 id（不含头部）：整理完写回 library.json 用。 */
        List<String> currentIdsInOrder() {
            List<String> ids = new ArrayList<>();
            for (WallpaperStore.Item item : items) {
                ids.add(item.id);
            }
            return ids;
        }

        /**
         * 整理态的一次落位：把条目从 from 挪到 to（两个都是适配器下标，0 是头部所以一律拒绝）。
         * 只动内存里的显示顺序，点 ✓ 后由 {@code saveWallpaperOrder} 统一写盘。
         */
        boolean moveItem(int from, int to) {
            int offset = headerOffset();
            int maxPos = items.size() + offset - 1;
            if (from < offset || to < offset || from > maxPos || to > maxPos || from == to) {
                return false;
            }
            items.add(to - offset, items.remove(from - offset));
            allItems = new ArrayList<>(items);
            notifyItemMoved(from, to);
            return true;
        }

        void toggleSelectAll() {
            if (selectedIds.size() == items.size()) {
                selectedIds.clear();
            } else {
                for (WallpaperStore.Item item : items) {
                    selectedIds.add(item.id);
                }
            }
            int offset = headerOffset();
            if (offset > 0) {
                notifyItemChanged(0);
            }
            if (!items.isEmpty()) {
                notifyItemRangeChanged(offset, items.size());
            }
            updateWallpaperOrganizeToolbar();
        }

        private void toggleSelect(WallpaperStore.Item item, int adapterPosition) {
            if (!selectedIds.remove(item.id)) {
                selectedIds.add(item.id);
            }
            notifyItemChanged(adapterPosition);
            updateWallpaperOrganizeToolbar();
        }

        @Override
        public int getItemViewType(int position) {
            return isHeaderPosition(position) ? TYPE_HEADER : TYPE_CELL;
        }

        @Override
        public int getItemCount() {
            return items.size() + headerOffset();
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            int layout = viewType == TYPE_HEADER ? R.layout.item_library_header : R.layout.item_wallpaper;
            View view = LayoutInflater.from(MainActivity.this).inflate(layout, parent, false);
            return new RecyclerView.ViewHolder(view) {
            };
        }

        @Override
        void bindRow(RecyclerView.ViewHolder holder, int position) {
            View v = holder.itemView;
            int offset = headerOffset();
            if (offset > 0 && position == 0) {
                resetLocateHighlight(v);
                bindHeader(v);
                return;
            }
            final WallpaperStore.Item item = items.get(position - offset);
            bindLocateHighlight(v, item.id);
            ImageView img = v.findViewById(R.id.img_thumb);
            images.thumbnail(img, item.id);
            // 回填读取此刻的多选态，不捕获旧 itemView 或绑定时的 mode。
            bindCellInfo(v, item.id, organizeMode,
                    (owner, info) -> applyCellInfo(owner, info, organizeMode));
            TextView inUse = v.findViewById(R.id.tv_in_use);
            inUse.setVisibility(Switcher.inUseWhere(MainActivity.this, item.id) != null
                    ? View.VISIBLE : View.GONE);
            inUse.setText(R.string.in_use_badge);
            boolean selected = selectedIds.contains(item.id);
            // 与图库库卡片同一枚蓝勾：只在勾中时出现，没勾的格子不放空心框
            v.findViewById(R.id.iv_selected_check).setVisibility(
                    organizeMode && selected ? View.VISIBLE : View.GONE);
            // 整理态：右下角换成一枚拖动把手，「已收藏」让位（同一格不叠两枚）；切态时淡入淡出
            boolean recentSortChange = SystemClock.elapsedRealtime() - sortModeChangedAt < 450L;
            UiMotion.setVisibleAnimated(v.findViewById(R.id.iv_sort_handle), sortMode, recentSortChange);
            UiMotion.setVisibleAnimated(v.findViewById(R.id.iv_fav_badge),
                    !sortMode && item.favorite, recentSortChange);
            v.setOnClickListener(x -> {
                int pos = holder.getBindingAdapterPosition();
                if (pos < offset || sortMode) {
                    return;
                }
                if (organizeMode) {
                    toggleSelect(item, pos);
                } else {
                    openDetail(pos - offset);
                }
            });
            v.setOnLongClickListener(x -> {
                int pos = holder.getBindingAdapterPosition();
                if (pos < offset || sortMode) {
                    return false;
                }
                if (!organizeMode) {
                    enterOrganizeMode();
                }
                toggleSelect(item, pos);
                return true;
            });
            // 整理态：按下就拎起来（与图库卡片同一手感，不用等长按），松手只落位，点 ✓ 才写盘
            if (sortMode) {
                v.setOnTouchListener((view, event) -> {
                    if (event.getActionMasked() == MotionEvent.ACTION_DOWN && wallpaperSortHelper != null) {
                        wallpaperSortHelper.startDrag(holder);
                        return true;
                    }
                    return false;
                });
            } else {
                v.setOnTouchListener(null);
            }
        }

        private void bindHeader(View v) {
            LibraryStore.Library lib = currentLib();
            v.setTag(lib == null ? null : lib.id);
            // 多选时头部照常显示：列表项设 GONE 仍会按原高度占位，以前那块就成了一大片空白；
            // 保留头部还能让格子不跳位，长按的那张始终在手指下面
            v.setVisibility(lib == null ? View.GONE : View.VISIBLE);
            if (lib == null) {
                unbindImageTree(v);
                return;
            }
            ImageView cover = v.findViewById(R.id.img_header_cover);
            String coverId = entryCoverId;
            if (coverId != null) {
                images.full(cover, coverId, "p:", getResources().getDisplayMetrics().widthPixels);
            } else {
                images.unbind(cover);
                cover.setTag(null);
                cover.setImageDrawable(null);
            }
            ((TextView) v.findViewById(R.id.tv_header_name)).setText(lib.name);
            ((TextView) v.findViewById(R.id.tv_header_count)).setText(getString(R.string.lib_count, allItems.size()));
            bindScopeButton(v.findViewById(R.id.btn_lib_home), true, lib.id);
            bindScopeButton(v.findViewById(R.id.btn_lib_lock), false, lib.id);
            // 多选期间这两颗不可点（一次只做一件事：要么整理选中的图，要么换这个库的去向）
            for (int id : new int[]{R.id.btn_lib_home, R.id.btn_lib_lock}) {
                View scope = v.findViewById(id);
                scope.setEnabled(!organizeMode);
                scope.setAlpha(organizeMode ? 0.38f : 1f);
            }
            CapsuleTabsView filters = v.findViewById(R.id.wallpaper_filters);
            filters.clearOnButtonCheckedListeners();
            filters.check(wallpaperFilter == 1 ? R.id.filter_live
                    : wallpaperFilter == 2 ? R.id.filter_static : R.id.filter_all);
            filters.addOnButtonCheckedListener((group, checkedId, checked) -> {
                if (!checked) {
                    return;
                }
                wallpaperFilter = checkedId == R.id.filter_live ? 1 : checkedId == R.id.filter_static ? 2 : 0;
                setItems(allItems);
            });
            MaterialButton columns = v.findViewById(R.id.btn_grid_columns);
            columns.setText(getString(R.string.design_grid_columns, wallpaperColumns));
            columns.setOnClickListener(view -> {
                wallpaperColumns = wallpaperColumns == 2 ? 3 : 2;
                prefs.edit().putInt("wallpaper_columns", wallpaperColumns).apply();
                wallpaperLayout.setSpanCount(wallpaperColumns);
                columns.setText(getString(R.string.design_grid_columns, wallpaperColumns));
                // 换成三列后整列变矮，可能一下就滚不动了，同样要把「添加」摊回去
                libraryRecycler.post(MainActivity.this::syncAddFab);
            });
            TextView empty = v.findViewById(R.id.tv_lib_empty);
            empty.setText(allItems.isEmpty() ? R.string.empty_wallpapers_full : R.string.design_filter_empty);
            empty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
        }
    }

    // ==================== 虚拟库操作（最近删除 / 收藏 / 原图方式） ====================

    /** 最近删除：全部恢复（按 trash_from 挂回仍存在的库，追加到表尾）。 */
    private void restoreAllTrash() {
        List<String> ids = new ArrayList<>();
        for (WallpaperStore.Item item : wallpaperAdapter.items()) {
            ids.add(item.id);
        }
        if (ids.isEmpty()) {
            return;
        }
        int restored = WallpaperStore.restoreFromTrash(this, ids);
        if (restored > 0) {
            Toast.makeText(this, getString(R.string.trash_restored, restored), Toast.LENGTH_SHORT).show();
        }
        exitOrganizeMode();
        refreshList();
        refreshLibs();
    }

    /** 最近删除：清空前二次确认（彻底删除，不可恢复）。 */
    private void confirmEmptyTrash() {
        List<String> ids = new ArrayList<>();
        for (WallpaperStore.Item item : wallpaperAdapter.items()) {
            ids.add(item.id);
        }
        if (ids.isEmpty()) {
            return;
        }
        AlertDialog dialog = new AppAlertDialogBuilder(this)
                .setTitle(R.string.trash_empty_title)
                .setMessage(getString(R.string.trash_empty_msg, ids.size()))
                .setPositiveButton(R.string.trash_empty_confirm,
                        (d, which) -> purgeTrashIds(ids))
                .setNegativeButton(R.string.cancel, null)
                .show();
        Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        positive.setTextColor(getColor(R.color.danger));
    }

    /** 回收站内多选「永久删除」前二次确认。 */
    private void confirmPurgeSelected(final List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            Toast.makeText(this, R.string.organize_none, Toast.LENGTH_SHORT).show();
            return;
        }
        AlertDialog dialog = new AppAlertDialogBuilder(this)
                .setTitle(R.string.trash_purge_title)
                .setMessage(getString(R.string.trash_purge_msg, ids.size()))
                .setPositiveButton(R.string.delete_purge,
                        (d, which) -> purgeTrashIds(ids))
                .setNegativeButton(R.string.cancel, null)
                .show();
        Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        positive.setTextColor(getColor(R.color.danger));
    }

    /** 彻底删除回收站条目（后台线程删三份文件并清统计）。 */
    private void purgeTrashIds(final List<String> ids) {
        final List<String> copy = new ArrayList<>(ids);
        final Context app = getApplicationContext();
        new Thread(() -> {
            final int deleted = WallpaperStore.purgeTrash(app, copy);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                for (String id : copy) {
                    evictImages(id);
                }
                exitOrganizeMode();
                refreshList();
                refreshLibs();
                if (deleted > 0) {
                    Toast.makeText(MainActivity.this,
                            getString(R.string.trash_purged, deleted), Toast.LENGTH_SHORT).show();
                }
            });
        }, "trash-purge").start();
    }

    private void restoreDetailItem(WallpaperStore.Item item) {
        if (item == null) {
            return;
        }
        int restored = WallpaperStore.restoreFromTrash(this, Collections.singletonList(item.id));
        if (restored > 0) {
            Toast.makeText(this, getString(R.string.trash_restored, restored), Toast.LENGTH_SHORT).show();
        }
        refreshList();
        refreshLibs();
        refreshDetail();
    }

    /** 收藏虚拟库：定位到这张所属的真实库；多归属时列出多个库供选择。 */
    private void locateFromFavorite(WallpaperStore.Item item) {
        if (item == null) {
            return;
        }
        final List<LibraryStore.Library> owners = new ArrayList<>();
        for (String owner : item.libIds) {
            if (LibraryStore.isVirtual(owner) || owner.isEmpty()) {
                continue;
            }
            LibraryStore.Library lib = LibraryStore.get(this, owner);
            if (lib != null) {
                owners.add(lib);
            }
        }
        if (owners.isEmpty()) {
            Toast.makeText(this, R.string.locate_gone, Toast.LENGTH_SHORT).show();
            return;
        }
        if (owners.size() == 1) {
            openLibraryAndLocate(owners.get(0).id, item.id);
            return;
        }
        CharSequence[] names = new CharSequence[owners.size()];
        for (int i = 0; i < owners.size(); i++) {
            names[i] = owners.get(i).name;
        }
        new AppAlertDialogBuilder(this)
                .setTitle(R.string.locate_pick_lib_title)
                .setItems(names, (dialog, which) -> openLibraryAndLocate(owners.get(which).id, item.id))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** 详情页原图方式切换入口：复制 ↔ 仅链接；缺原图时选复制或仅链接重新关联。 */
    private void showOriginalModeDialog(final WallpaperStore.Item item) {
        if (item == null || LibraryStore.isTrash(detailLibId)) {
            return;
        }
        boolean hasLocal = WallpaperStore.hasOriginal(this, item.id);
        boolean hasLink = item.hasOriginalUri();
        if (hasLink && !hasLocal) {
            new AppAlertDialogBuilder(this)
                    .setTitle(R.string.orig_mode_title)
                    .setItems(new CharSequence[]{getString(R.string.orig_mode_to_copy)},
                            (d, which) -> startRelinkCopy(item.id))
                    .setNegativeButton(R.string.cancel, null)
                    .show();
            return;
        }
        if (hasLocal) {
            new AppAlertDialogBuilder(this)
                    .setTitle(R.string.orig_mode_title)
                    .setItems(new CharSequence[]{getString(R.string.orig_mode_to_link_repick)},
                            (d, which) -> launchRelinkPicker(item.id, true))
                    .setNegativeButton(R.string.cancel, null)
                    .show();
            return;
        }
        new AppAlertDialogBuilder(this)
                .setTitle(R.string.orig_mode_title)
                .setItems(new CharSequence[]{
                                getString(R.string.orig_mode_link_pick),
                                getString(R.string.orig_mode_copy_pick)},
                        (d, which) -> launchRelinkPicker(item.id, which == 0))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void launchRelinkPicker(String itemId, boolean linkOnly) {
        relinkTargetId = itemId;
        relinkLinkOnly = linkOnly;
        PickVisualMediaRequest.Builder builder = new PickVisualMediaRequest.Builder();
        builder.setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE);
        relinkOriginalLauncher.launch(builder.build());
    }

    /** 链接 → 复制：从相册 URI 拷一份进 originals/ 并清 orig_uri。 */
    private void startRelinkCopy(final String itemId) {
        final Context app = getApplicationContext();
        Toast.makeText(this, R.string.orig_mode_switching, Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            final boolean ok = WallpaperStore.copyLinkedOriginalToStore(app, itemId);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                Toast.makeText(this, ok ? R.string.orig_mode_switched : R.string.link_original_failed,
                        Toast.LENGTH_SHORT).show();
                if (ok) {
                    evictImages(itemId);
                    refreshList();
                    refreshDetail();
                    if (detailInfoDrawer != null && detailInfoDrawer.isOpen()) {
                        WallpaperStore.Item now = detailItem();
                        if (now != null) {
                            detailInfoDrawer.showInfo(now);
                        }
                    }
                }
            });
        }, "orig-mode-copy").start();
    }

    private void onRelinkOriginalPicked(Uri uri) {
        final String itemId = relinkTargetId;
        final boolean linkOnly = relinkLinkOnly;
        relinkTargetId = null;
        if (uri == null || itemId == null) {
            return;
        }
        final Context app = getApplicationContext();
        new Thread(() -> {
            final boolean ok = WallpaperStore.setOriginalFromUri(app, itemId, uri, linkOnly);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                Toast.makeText(this, ok ? R.string.orig_mode_switched : R.string.link_original_failed,
                        Toast.LENGTH_SHORT).show();
                if (ok) {
                    evictImages(itemId);
                    refreshList();
                    refreshDetail();
                    if (detailInfoDrawer != null && detailInfoDrawer.isOpen()) {
                        WallpaperStore.Item now = detailItem();
                        if (now != null) {
                            detailInfoDrawer.showInfo(now);
                        }
                    }
                }
            });
        }, "orig-mode-link").start();
    }

    // ==================== 单张详情 ====================

    private void setupDetailPage() {
        detailToolbar = findViewById(R.id.toolbar_detail);
        GlassSource detailGlassSource = findViewById(R.id.detail_glass_source);
        View detailCrop = findViewById(R.id.btn_detail_crop);
        if (detailCrop instanceof LiquidGlassButton) {
            LiquidGlassButton glass = (LiquidGlassButton) detailCrop;
            glass.setGlassSource(detailGlassSource);
            glass.setCenteredIcon(R.drawable.ic_crop);
        }
        View detailHome = findViewById(R.id.btn_detail_home);
        if (detailHome instanceof LiquidGlassButton) {
            LiquidGlassButton glass = (LiquidGlassButton) detailHome;
            glass.setGlassSource(detailGlassSource);
            glass.setCenteredIcon(R.drawable.ic_home);
        }
        detailPager = findViewById(R.id.pager_detail);
        detailAdapter = new DetailAdapter();
        detailPager.setAdapter(detailAdapter);
        detailPager.setOffscreenPageLimit(1);
        detailPager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
                // 翻走了就停：实况层是盖在「当前那页」上的，留着会盖到下一张上面
                stopLive();
                bindDetailChrome();
            }
        });
        setupLiveView();
        detailOverlay = findViewById(R.id.detail_launcher_overlay);
        detailInfoDrawer = findViewById(R.id.detail_info_drawer);
        detailInfoDrawer.setSource(findViewById(R.id.detail_glass_source));
        ((DetailPageLayout) pageDetail).bind(detailInfoDrawer, this::openDetailInfoDrawer);
        detailToolbar.setNavigationOnClickListener(v -> closeDetail());
        detailToolbar.setOnMenuItemClickListener(item -> {
            WallpaperStore.Item current = detailItem();
            if (current == null) {
                return true;
            }
            List<String> one = Collections.singletonList(current.id);
            int id = item.getItemId();
            if (id == R.id.action_detail_live) {
                if (live.isPlaying()) {
                    stopLive();
                } else {
                    startLive(current, false);
                }
            } else if (id == R.id.action_detail_move) {
                showOrganizeTargetDialog(true, one);
            } else if (id == R.id.action_detail_copy) {
                showOrganizeTargetDialog(false, one);
            } else if (id == R.id.action_detail_unlink) {
                confirmRemoveSelected(one);
            } else if (id == R.id.action_detail_preview) {
                toggleDetailPreview();
            } else if (id == R.id.action_detail_restore) {
                restoreDetailItem(current);
            } else if (id == R.id.action_detail_locate) {
                locateFromFavorite(current);
            } else if (id == R.id.action_detail_original_mode) {
                showOriginalModeDialog(current);
            } else if (id == R.id.action_detail_delete) {
                handleTrashClick(current);
            }
            return true;
        });
        findViewById(R.id.btn_detail_crop).setOnClickListener(v -> {
            WallpaperStore.Item item = detailItem();
            if (item != null) {
                openEditItem(item);
            }
        });
        findViewById(R.id.btn_detail_home).setOnClickListener(v -> {
            WallpaperStore.Item item = detailItem();
            if (item != null && !settingWallpaper) {
                showSetWallpaperDialog(item);
            }
        });
    }

    /** 此刻卡的库名入口：保留原来的进库行为，当前这张有效时再追加定位高亮。 */
    private void openScopeLibrary(boolean forHome) {
        String libId = LibraryStore.slotLibId(this, forHome);
        if (libId == null) {
            showSlotSettingsSheet(forHome);
            return;
        }
        String wallpaperId = slotThumbId(libId, forHome);
        WallpaperStore.Item item = wallpaperId == null ? null : WallpaperStore.get(this, wallpaperId);
        // 「全部壁纸」没有自己的库详情：反查当前壁纸的第一个真实归属库并定位。
        if (LibraryStore.isAll(libId)) {
            if (item != null) {
                for (String owner : item.libIds) {
                    if (!LibraryStore.isVirtual(owner) && LibraryStore.get(this, owner) != null) {
                        openLibraryAndLocate(owner, item.id);
                        return;
                    }
                }
            }
            showSlotSettingsSheet(forHome);
            return;
        }
        if (item != null && item.inLib(libId)) {
            openLibraryAndLocate(libId, item.id);
        } else {
            // 空库/旧指针失效也要能进库，不能因为“没有可定位的图”把入口堵死。
            openLibrary(libId);
        }
    }

    String itemActionLibId() {
        return pageDetail.getVisibility() == View.VISIBLE ? detailLibId : currentLibId();
    }

    private void openDetail(int index) {
        openDetail(new ArrayList<>(wallpaperAdapter.items()), currentLibId(), index, true);
    }

    private void openDetail(List<WallpaperStore.Item> items, String libId, int index, boolean filtered) {
        if (items.isEmpty() || index < 0 || index >= items.size()) {
            return;
        }
        detailOpen = true;
        detailLibId = libId;
        detailUsesFilter = filtered;
        detailAdapter.setItems(items);
        detailPager.setCurrentItem(index, false);
        ((DetailPageLayout) pageDetail).setSwipeUpEnabled(true);
        motion.show(pageDetail, detailAdapter::isEntryReady);
        // 黑底上状态栏图标得是浅色
        WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView())
                .setAppearanceLightStatusBars(false);
        bindDetailChrome();
    }

    private void closeDetail() {
        if (!detailOpen) {
            return;
        }
        detailOpen = false;
        stopLive();
        if (detailInfoDrawer != null) {
            detailInfoDrawer.close(false);
        }
        unbindImageTree(pageDetail);
        if (detailPreview) {
            exitDetailPreview(false);
        }
        motion.hide(pageDetail);
        syncStageSystemBars();
    }

    WallpaperStore.Item detailItem() {
        int pos = detailPager.getCurrentItem();
        List<WallpaperStore.Item> items = detailAdapter.items;
        return pos >= 0 && pos < items.size() ? items.get(pos) : null;
    }

    /** 筛选在后台尚未完成时也先摘走已删除/移出的详情，不能等动画或筛选回调。 */
    private void pruneDetailItems() {
        if (!detailOpen) return;
        Map<String, WallpaperStore.Item> alive = new HashMap<>();
        for (WallpaperStore.Item item : WallpaperStore.loadByLib(this, detailLibId)) {
            alive.put(item.id, item);
        }
        List<WallpaperStore.Item> remaining = new ArrayList<>();
        for (WallpaperStore.Item item : detailAdapter.items) {
            if (alive.containsKey(item.id)) remaining.add(alive.get(item.id));
        }
        if (remaining.size() != detailAdapter.items.size()) updateDetailItems(remaining);
    }

    /** 列表变了（改标题、删除、移走）：停在原来那张上，它没了就停在同一位置的下一张，一张不剩就关掉。 */
    void refreshDetail() {
        if (!detailOpen) return;
        updateDetailItems(detailUsesFilter ? new ArrayList<>(wallpaperAdapter.items())
                : WallpaperStore.loadByLib(this, detailLibId));
    }

    private void updateDetailItems(List<WallpaperStore.Item> items) {
        WallpaperStore.Item before = detailItem();
        int oldPos = detailPager.getCurrentItem();
        if (items.isEmpty()) {
            closeDetail();
            return;
        }
        int pos = Math.min(oldPos, items.size() - 1);
        if (before != null) {
            for (int i = 0; i < items.size(); i++) {
                if (items.get(i).id.equals(before.id)) {
                    pos = i;
                    break;
                }
            }
        }
        detailAdapter.setItems(items);
        detailPager.setCurrentItem(pos, false);
        WallpaperStore.Item now = detailItem();
        if (live.isPlaying() && (now == null || !live.playingId().equals(now.id))) {
            stopLive();
        }
        bindDetailChrome();
    }

    /** 顶栏页码 + 当值那张的编辑权限。 */
    private void bindDetailChrome() {
        WallpaperStore.Item item = detailItem();
        if (item == null) {
            return;
        }
        detailToolbar.setTitle(getString(R.string.detail_position,
                detailPager.getCurrentItem() + 1, detailAdapter.items.size()));
        // 当值那张改不动也删不掉（闸门在 blockWhileInUse）：直接把两个入口置灰，别让人点了才知道
        boolean editable = Switcher.inUseWhere(this, item.id) == null;
        boolean trash = LibraryStore.isTrash(detailLibId);
        boolean favorite = LibraryStore.isFavorite(detailLibId);
        boolean virtual = LibraryStore.isVirtual(detailLibId);
        findViewById(R.id.btn_detail_crop).setEnabled(editable);
        MenuItem delete = detailToolbar.getMenu().findItem(R.id.action_detail_delete);
        if (delete != null) {
            delete.setEnabled(trash || editable);
            delete.setTitle(trash ? R.string.trash_purge_one : R.string.delete);
        }
        // 虚拟库没有「本库归属」：移动 / 复制 / 从本库移出收起；收藏给「定位到库」，最近删除给「恢复」
        MenuItem move = detailToolbar.getMenu().findItem(R.id.action_detail_move);
        if (move != null) {
            move.setVisible(!virtual);
        }
        MenuItem copyItem = detailToolbar.getMenu().findItem(R.id.action_detail_copy);
        if (copyItem != null) {
            copyItem.setVisible(!virtual);
        }
        MenuItem unlink = detailToolbar.getMenu().findItem(R.id.action_detail_unlink);
        if (unlink != null) {
            unlink.setVisible(!virtual);
        }
        MenuItem restore = detailToolbar.getMenu().findItem(R.id.action_detail_restore);
        if (restore != null) {
            restore.setVisible(trash);
        }
        MenuItem locate = detailToolbar.getMenu().findItem(R.id.action_detail_locate);
        if (locate != null) {
            locate.setVisible(favorite);
        }
        MenuItem originalMode = detailToolbar.getMenu().findItem(R.id.action_detail_original_mode);
        if (originalMode != null) {
            originalMode.setVisible(!trash);
        }
        refreshLiveMenu();
        if (detailInfoDrawer != null && detailInfoDrawer.isOpen()) {
            detailInfoDrawer.showInfo(item);
        }
    }

    private void openDetailInfoDrawer() {
        if (!detailOpen || detailInfoDrawer == null) {
            return;
        }
        stopLive();
        detailInfoDrawer.open();
        WallpaperStore.Item item = detailItem();
        if (item != null) {
            detailInfoDrawer.showInfo(item);
        }
    }

    private void closeDetailInfoDrawer() {
        if (detailInfoDrawer != null) {
            detailInfoDrawer.close(true);
        }
    }

    /** 详情页翻页：每页一张成品图按屏幕长边降采样，先放缩略图占位。 */
    private class DetailAdapter extends ImageAdapter {

        DetailAdapter() { super(MainActivity.this); }

        List<WallpaperStore.Item> items = new ArrayList<>();
        private List<DisplayRow> snapshots = new ArrayList<>();

        boolean isEntryReady() {
            if (!prepareVisible() || detailPager.isLayoutRequested()) return false;
            WallpaperStore.Item item = detailItem();
            RecyclerView recycler = (RecyclerView) detailPager.getChildAt(0);
            RecyclerView.ViewHolder holder = recycler.findViewHolderForAdapterPosition(detailPager.getCurrentItem());
            return item != null && holder != null && images.isBound((ImageView) holder.itemView, item.id);
        }

        void setItems(List<WallpaperStore.Item> newItems) {
            List<DisplayRow> next = wallpaperRows(newItems);
            List<DisplayRow> before = snapshots;
            snapshots = next;
            items = new ArrayList<>(newItems);
            if (!before.equals(next)) diffRows(before, next).dispatchUpdatesTo(this);
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        @Override
        public void onViewAttachedToWindow(@NonNull RecyclerView.ViewHolder holder) {
            super.onViewAttachedToWindow(holder);
            // 从缓存里直接拿回来的页重新订阅图片，并恢复预览铺法。
            ((ImageView) holder.itemView).setScaleType(detailPreview
                    ? ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.FIT_CENTER);
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(MainActivity.this).inflate(R.layout.item_detail_page, parent, false);
            return new RecyclerView.ViewHolder(view) {
            };
        }

        @Override
        void bindRow(RecyclerView.ViewHolder holder, int position) {
            WallpaperStore.Item item = items.get(position);
            String id = item.id;
            int maxSide = Math.max(getResources().getDisplayMetrics().widthPixels,
                    getResources().getDisplayMetrics().heightPixels);
            ImageView page = (ImageView) holder.itemView;
            images.full(page, id, "d:", maxSide);
            // 详情页整屏也要按壁纸保存的显示亮度压暗（只作用于画面，不压暗顶栏/底栏/抽屉）
            BrightnessFilter.apply(page, item.brightness);
            // 桌面预览时按桌面的方式铺（centerCrop，和引擎上屏一样），平时整张看全（fitCenter）
            page.setScaleType(detailPreview
                    ? ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.FIT_CENTER);
            // 单击画面：抽屉开着先收起抽屉，否则开关桌面图标预览（不用进裁剪页）
            holder.itemView.setOnClickListener(v -> {
                if (detailInfoDrawer != null && detailInfoDrawer.isOpen()) {
                    closeDetailInfoDrawer();
                    return;
                }
                toggleDetailPreview();
            });
            // 长按画面播实况：按住期间循环，松手即停。不是实况的那张不吃长按（返回 false，什么都不发生）
            holder.itemView.setOnLongClickListener(v -> {
                WallpaperStore.Item current = detailItem();
                if (!detailOpen || current == null || !current.id.equals(v.getTag())
                        || Boolean.FALSE.equals(images.cachedLive(current.id))) {
                    return false;
                }
                // 按住看实况时不让 ViewPager2 把这次手势抢去翻页
                if (v.getParent() != null) {
                    v.getParent().requestDisallowInterceptTouchEvent(true);
                }
                startLive(current, true);
                return true;
            });
            holder.itemView.setOnTouchListener((v, event) -> {
                int action = event.getActionMasked();
                if (live.isHeld() && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)) {
                    stopLive();
                }
                // 不吃事件：长按判定仍交给 View 自己
                return false;
            });
        }
    }

    // ==================== 单张详情：桌面图标预览 ====================

    /**
     * 单击画面：开关桌面图标预览。与裁剪页那个单击是同一个功能、同一张全局底图，
     * 区别只是这里不用进裁剪页就能看「这张上桌面后会被图标挡住哪」。
     * 还没设过底图时先去相册选一张首页截图（选完存成全局底图，回来直接打开预览）。
     */
    private void toggleDetailPreview() {
        if (detailPreview) {
            exitDetailPreview();
            return;
        }
        if (detailInfoDrawer != null && detailInfoDrawer.isOpen()) {
            detailInfoDrawer.close(false);
        }
        if (!LauncherPreviewOverlay.overlayFile(this).exists()) {
            overlayPickForDetail = true;
            pickLauncherOverlay();
            return;
        }
        if (!detailOverlay.hasScreenshot()) {
            final Context app = getApplicationContext();
            imageLoader.execute(() -> {
                // loadSaved 给的是共享缓存实例，不许回收
                final Bitmap saved = LauncherPreviewOverlay.loadSaved(app);
                runOnUiThread(() -> {
                    if (isDestroyed() || pageDetail.getVisibility() != View.VISIBLE) {
                        return;
                    }
                    if (saved == null) {
                        Toast.makeText(this, R.string.launcher_overlay_load_failed, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    detailOverlay.setScreenshot(saved);
                    enterDetailPreview();
                });
            });
            return;
        }
        enterDetailPreview();
    }

    /** 进预览：收起顶栏、底栏与系统栏（截图里自带状态栏图标，真状态栏再叠一层就重了），画面改按桌面那样铺满。 */
    void enterDetailPreview() {
        if (detailPreview) {
            return;
        }
        // 实况层是按「整张看全」的位置摆的，铺法一换就对不上，先停掉；预览里长按再播会按新铺法摆
        stopLive();
        if (detailInfoDrawer != null) {
            detailInfoDrawer.close(false);
        }
        ((DetailPageLayout) pageDetail).setSwipeUpEnabled(false);
        UiMotion.preview(this, detailPager.getChildAt(0), detailOverlay,
                findViewById(R.id.detail_top), findViewById(R.id.detail_bottom));
        detailPreview = true;
        detailOverlay.setVisibility(View.VISIBLE);
        findViewById(R.id.detail_top).setVisibility(View.GONE);
        findViewById(R.id.detail_bottom).setVisibility(View.GONE);
        // 系统栏藏起来后，默认的刘海模式会把窗口从挖孔那一条往下挪，画面和底图就错位了；
        // 预览期间改成贴着短边铺满（和状态栏露着时的位置一致）
        setCutoutShortEdges(true);
        androidx.core.view.WindowInsetsControllerCompat bars =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        bars.setSystemBarsBehavior(
                androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        bars.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars());
        applyDetailScaleType();
    }

    private void exitDetailPreview() {
        exitDetailPreview(true);
    }

    private void exitDetailPreview(boolean animate) {
        if (!detailPreview) {
            return;
        }
        stopLive();
        if (animate) {
            UiMotion.preview(this, detailPager.getChildAt(0), detailOverlay,
                    findViewById(R.id.detail_top), findViewById(R.id.detail_bottom));
        } else {
            UiMotion.finishPreview(this);
        }
        detailPreview = false;
        detailOverlay.setVisibility(View.GONE);
        findViewById(R.id.detail_top).setVisibility(View.VISIBLE);
        findViewById(R.id.detail_bottom).setVisibility(View.VISIBLE);
        WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView())
                .show(androidx.core.view.WindowInsetsCompat.Type.systemBars());
        setCutoutShortEdges(false);
        ((DetailPageLayout) pageDetail).setSwipeUpEnabled(true);
        applyDetailScaleType();
        if (detailOpen) {
            refreshLiveMenu();
            detailAdapter.rebindVisible();
        }
    }

    private void setCutoutShortEdges(boolean on) {
        if (Build.VERSION.SDK_INT < 28) {
            return;
        }
        android.view.WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.layoutInDisplayCutoutMode = on
                ? android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                : android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT;
        getWindow().setAttributes(lp);
    }

    /** 已经摆在屏上的那几页（当前页 + 左右预载的）就地换铺法，不重新绑定、不重解图。 */
    private void applyDetailScaleType() {
        ImageView.ScaleType type = detailPreview
                ? ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.FIT_CENTER;
        View inner = detailPager.getChildAt(0);
        if (inner instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) inner;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (child instanceof ImageView) {
                    ((ImageView) child).setScaleType(type);
                }
            }
        }
    }

    // ==================== 单张详情：实况播放 ====================

    void setupLiveView() {
        live.setupLiveView();
    }

    void refreshLiveMenu() {
        live.refreshLiveMenu();
    }

    void startLive(WallpaperStore.Item item, boolean held) {
        live.startLive(item, held);
    }

    /** 停播并收起播放层（任何时候都可以调，没在播就只是把状态归零）。 */
    void stopLive() {
        live.stopLive();
    }

    // ==================== 设置页的入口（SettingsFragment 调这些） ====================

    /** 设置页只在露着时现算；切过去时 showTab 会刷一遍，不在后台白读日志文件。 */
    void refreshSettings() {
        if (currentTab != R.id.nav_settings) {
            return;
        }
        int container = settingsSecondaryKey != null
                ? R.id.settings_secondary_container : R.id.settings_container;
        androidx.fragment.app.Fragment f = getSupportFragmentManager().findFragmentById(container);
        if (f instanceof SettingsFragment) {
            ((SettingsFragment) f).refreshAll();
        }
    }

    boolean isActiveSettings(SettingsFragment fragment) {
        if (currentTab != R.id.nav_settings) {
            return false;
        }
        int container = settingsSecondaryKey == null
                ? R.id.settings_container : R.id.settings_secondary_container;
        return fragment == getSupportFragmentManager().findFragmentById(container);
    }

    void publishSettingsRefresh(Object key, Runnable action) {
        if (motion != null && motion.isAnimating()) {
            motion.whenIdle(key, action);
        } else {
            action.run();
        }
    }

    /** 接管那一行：已接管 = 说明怎么关；未接管 = 去系统选择器启用。 */
    void onTakeoverRowTapped() {
        if (TakeoverManager.isHomeTakenOver(this)) {
            showTakeoverInfoDialog();
        } else {
            enableTakeover();
        }
    }

    void pickExportDir() {
        backup.pickExportDir();
    }

    void launchRestorePicker() {
        backup.launchRestorePicker();
    }

    String updateStatus() {
        return update.status();
    }

    void onUpdateRowTapped() {
        update.onRowTapped();
    }

    /** 电池优化白名单行：设置页那一行自己读，这里只是给老调用点留个名字。 */
    private void refreshBatteryRow() {
        refreshSettings();
    }

    /** 新建库弹窗：建好直接进它的库详情（接着就是「添加」）。 */
    private void showNewLibDialog() {
        gallery.showNewLibDialog();
    }

    /** 滚轮选择器的一列：上下滚轮 + 底部「时/分/秒」标签（设置页的循环间隔也用它）。 */
    LinearLayout wheelColumn(NumberPicker picker, String label) {
        InsetsHelper.hideScrollbars(picker);
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER);
        column.addView(picker);
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(getColor(R.color.text_secondary));
        tv.setTextSize(12);
        tv.setGravity(Gravity.CENTER);
        column.addView(tv);
        return column;
    }

    // ==================== 以下沿用 v3.133 的实现（逻辑不变） ====================

    /** 占位图标用默认次级灰的简写。 */
    void bindThumb(ImageView view, String wallpaperId, int placeholderRes, int padDp) {
        bindThumb(view, wallpaperId, placeholderRes, padDp, getColor(R.color.text_secondary));
    }

    /**
     * 缩略图位统一绑定：有图清掉占位用的内边距与着色（不清会把真图按 SRC_IN 染成剪影），
     * 没图退回指定线性图标（按 padDp 居中、用 placeholderTint 着色）。
     * 回收复用时两条路径都显式设置，状态才不串。
     */
    void bindThumb(ImageView view, String wallpaperId, int placeholderRes, int padDp,
                           int placeholderTint) {
        if (view == null) {
            return;
        }
        if (wallpaperId != null) {
            view.setPadding(0, 0, 0, 0);
            images.thumbnail(view, wallpaperId);
        } else {
            images.unbind(view);
            view.setTag(null);
            int pad = (int) (padDp * getResources().getDisplayMetrics().density);
            view.setPadding(pad, pad, pad, pad);
            view.setImageTintList(ColorStateList.valueOf(placeholderTint));
            view.setImageResource(placeholderRes);
        }
    }

    /** 某库某范围的代表图：该范围在屏的那张优先，其次另一范围，再次库内第一张；空库 null。 */
    /**
     * 库的「代表图」：用户在单张详情里指定过封面、且那张还在库里就用它，否则退回 {@link #slotThumbId}。
     * 只用在「把库当一个整体展示」的地方（图库卡片、库详情头部、各个选库列表）；
     * 此刻页两张卡、切换设置那一行画的是「这一面现在在屏的那张」，仍走 slotThumbId，不受封面影响。
     */
    String libCoverId(LibraryStore.Library lib) {
        if (lib == null || LibraryStore.isTrash(lib.id)) {
            // 最近删除不需要封面
            return null;
        }
        if (LibraryStore.isFavorite(lib.id)) {
            String cover = LibraryStore.coverId(this, lib.id);
            if (cover != null) {
                return cover;
            }
            return slotThumbId(lib.id, true);
        }
        if (lib.cover != null) {
            WallpaperStore.Item item = WallpaperStore.get(this, lib.cover);
            if (item != null && item.inLib(lib.id)) {
                return lib.cover;
            }
        }
        return slotThumbId(lib.id, true);
    }

    private boolean thumbIdValidForLib(String libId, String id) {
        if (id == null || id.isEmpty() || LibraryStore.isTrash(libId)) {
            return false;
        }
        if (LibraryStore.isFavorite(libId)) {
            WallpaperStore.Item item = WallpaperStore.get(this, id);
            return item != null && item.favorite && !item.isTrashed();
        }
        return true;
    }

    String slotThumbId(String libId, boolean forHome) {
        if (LibraryStore.isTrash(libId)) {
            return null;
        }
        String id = Switcher.getCurrent(this, libId, forHome);
        if (!thumbIdValidForLib(libId, id)) {
            id = null;
        }
        if (id == null) {
            id = Switcher.getCurrent(this, libId, !forHome);
            if (!thumbIdValidForLib(libId, id)) {
                id = null;
            }
        }
        if (id == null) {
            List<WallpaperStore.Item> items = WallpaperStore.loadByLib(this, libId);
            if (!items.isEmpty()) {
                id = items.get(0).id;
            }
        }
        return id;
    }

    /**
     * 元数据文件出过事时如实告诉用户（MetaFiles 在读 library.json / libraries.json 时登记）。
     * 救回来的一律自动写回；整份读不动的原样留在原地并另存留档，
     * 让用户把留档拷走手工捡 id/标题，而不是静默显示「库是空的」。
     */
    void maybeShowMetaNotice() {
        backup.maybeShowMetaNotice();
    }

    void maybePromptRestore() {
        backup.maybePromptRestore();
    }

    void launchRestoreTreePicker() {
        backup.launchRestoreTreePicker();
    }

    void onRestoreTreePicked(Uri treeUri) {
        backup.onRestoreTreePicked(treeUri);
    }

    void ensureNotificationsEnabled() {
        perm.ensureNotificationsEnabled();
    }

    void onNotifyPermissionResult(boolean granted) {
        perm.onNotifyPermissionResult(granted);
    }

    void onSavePermissionResult(boolean granted) {
        perm.onSavePermissionResult(granted);
    }

    /**
     * 整理态点「移动到其它库…／复制到其它库…」：先问去哪个库。
     * 两个动作都不二次确认 —— 多归属下它们只是给这张多挂/少挂一个归属，零磁盘、随时能搬回来；
     * 会真删东西的只有「从本库移除」，那条走 {@link #confirmRemoveSelected}。
     */
    void showOrganizeTargetDialog(final boolean move, final List<String> ids) {
        if (ids.isEmpty()) {
            Toast.makeText(this, R.string.organize_none, Toast.LENGTH_SHORT).show();
            return;
        }
        final String src = itemActionLibId();
        if (src == null || LibraryStore.isVirtual(src) || LibraryStore.get(this, src) == null) {
            return;
        }
        final List<LibraryStore.Library> libs = LibraryStore.load(this);
        boolean hasOther = false;
        for (LibraryStore.Library lib : libs) {
            if (!lib.id.equals(src)) {
                hasOther = true;
                break;
            }
        }
        if (!hasOther) {
            Toast.makeText(this, R.string.organize_no_other_lib, Toast.LENGTH_LONG).show();
            return;
        }
        new AppAlertDialogBuilder(this)
                .setTitle(move ? R.string.organize_move_title : R.string.organize_copy_title)
                .setAdapter(new OrganizeLibAdapter(libs, src, ids), (dialog, which) -> {
                    LibraryStore.Library target = libs.get(which);
                    if (target.id.equals(src)) {
                        // 这一行是压暗的当前库，理论上点不到；真点到了就如实说一句，弹窗不收
                        Toast.makeText(this, R.string.organize_same_lib, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    applyOrganizeChange(move ? ORGANIZE_MOVE : ORGANIZE_COPY,
                            ids, src, target.id, target.name);
                })
                .setNegativeButton(R.string.close, null)
                .show();
    }

    /**
     * 整理态点「移出本库」：一律二次确认（v3.189 用户要求，删不删文件都问），并把账算明：
     * 几张只挂在这个库里（移出 = 成品图、缩略图、原图一起没），几张还挂在别的库里（移出 = 这一页不再显示）。
     */
    void confirmRemoveSelected(final List<String> ids) {
        if (ids.isEmpty()) {
            Toast.makeText(this, R.string.organize_none, Toast.LENGTH_SHORT).show();
            return;
        }
        final String src = itemActionLibId();
        LibraryStore.Library lib = src == null ? null : LibraryStore.get(this, src);
        if (lib == null) {
            return;
        }
        int[] preview = WallpaperStore.previewRemovalFromLib(this, ids, src);
        // v3.189 起不管删不删文件都要确认：以前「一张都不会删」时直接办，用户要求移出也先问一句
        String msg = preview[0] == 0
                ? getString(R.string.organize_remove_msg_shared, ids.size(), lib.name)
                : preview[1] == 0
                ? getString(R.string.organize_remove_msg_all, preview[0])
                : getString(R.string.organize_remove_msg_mixed, preview[0], preview[1]);
        AlertDialog dialog = new AppAlertDialogBuilder(this)
                .setTitle(getString(R.string.organize_remove_title, ids.size(), lib.name))
                .setMessage(msg)
                .setPositiveButton(R.string.organize_remove_confirm, (d, which) ->
                        applyOrganizeChange(ORGANIZE_REMOVE, ids, src, null, null))
                .setNegativeButton(R.string.cancel, null)
                .show();
        // 会删文件的那种用红字，提醒这一下找不回来
        if (preview[0] > 0) {
            Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            positive.setTextColor(getColor(R.color.danger));
        }
    }

    /**
     * 三条整理动作的共同落点：一次元数据改写（{@code library.json} 整表原子重写，图片文件不动，
     * 只有摘到「不再挂任何库」才删那三份），然后收整理态、刷网格，并把「这张刚从哪个库被摘走」
     * 的当前指针各自核对一遍。
     *
     * <p>收尾与长按垃圾桶同一条链路：摘走的若是那个库屏上那一张，清指针并推进下一张上屏，
     * 真推进了就连带重排那一轮的定时（都在 {@link Switcher#reapplyIfCurrent} 内部）。
     * 锁屏那一路是阻塞的系统调用，所以照旧放后台线程、用 Application 上下文。
     */
    void applyOrganizeChange(int kind, List<String> ids, String fromLibId,
                                     String toLibId, String toName) {
        int destroyed = 0;
        int affected = ids.size();
        try {
            if (kind == ORGANIZE_COPY) {
                // 已经在目标库里的那些不该被计入「复制了几张」，不然报数比实际动的大
                affected = WallpaperStore.addToLib(this, ids, toLibId);
            } else if (kind == ORGANIZE_MOVE) {
                destroyed = WallpaperStore.moveToLib(this, ids, fromLibId, toLibId);
            } else {
                destroyed = WallpaperStore.removeFromLib(this, ids, fromLibId);
            }
        } catch (Exception | OutOfMemoryError e) {
            Toast.makeText(this, R.string.organize_failed, Toast.LENGTH_LONG).show();
            return;
        }
        if (kind != ORGANIZE_COPY) {
            repointPinnedAwayFrom(fromLibId, ids);
        }
        if (destroyed > 0) {
            for (String id : ids) {
                if (WallpaperStore.get(this, id) == null) {
                    evictImages(id);
                }
            }
        }
        exitOrganizeMode();
        refreshList();
        final List<String> touched = new ArrayList<>(ids);
        final String src = fromLibId;
        final boolean removedFromLib = kind != ORGANIZE_COPY;
        new Thread(() -> {
            for (String id : touched) {
                if (removedFromLib) {
                    // 移动/移出/进最近删除：这张已不在来源库里，文件还在也要按「不在库」清指针
                    Switcher.reapplyIfRemoved(getApplicationContext(), src, id);
                } else {
                    Switcher.reapplyIfCurrent(getApplicationContext(), src, id);
                }
            }
        }, "reapply-organize").start();
        if (kind == ORGANIZE_COPY) {
            Toast.makeText(this, affected == 0
                    ? getString(R.string.organize_copied_all_already, ids.size(), toName)
                    : (affected == ids.size()
                            ? getString(R.string.organize_copied, affected, toName)
                            : getString(R.string.organize_copied_skipped, affected, toName,
                                    ids.size() - affected)), Toast.LENGTH_SHORT).show();
        } else if (kind == ORGANIZE_MOVE) {
            Toast.makeText(this, getString(R.string.organize_moved, ids.size(), toName),
                    Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(this, destroyed == 0
                    ? getString(R.string.organize_removed_shared, ids.size())
                    : getString(R.string.organize_removed, ids.size(), destroyed),
                    Toast.LENGTH_SHORT).show();
        }
        // 收尾就这两下，与长按删一张同口径：这一页的网格跟上，库行的张数与槽位卡片的代表图
        // 等回库列表页时 applyLibPage 各自重算（壁纸页上那排卡片本来就是收起的，不在这里白刷）
    }

    /**
     * 图钉跟着走：一键设置钉住的那张刚从某个库被摘走、但还挂在别的库里，就把 {@code pin_lib}
     * 改成它剩下的第一个归属。不改的话下次按通知上那颗开关会走 {@code inLibrary} 判定失败，
     * 报「那张已不在库里」，而图明明还在手机上、那个库也还看得到它。
     *
     * <p>整张彻底没了（归属摘空）就照旧不管：与现在删一张的口径一致，那次是真没图可钉了。
     */
    void repointPinnedAwayFrom(String fromLibId, List<String> ids) {
        String pinId = PinnedWallpaper.wallpaperId(this);
        if (pinId == null || !ids.contains(pinId)
                || !fromLibId.equals(PinnedWallpaper.libId(this))) {
            return;
        }
        WallpaperStore.Item after = WallpaperStore.get(this, pinId);
        if (after == null || after.isTrashed() || after.libIds.isEmpty()) {
            return;
        }
        String nextLib = null;
        for (String owner : after.libIds) {
            if (!LibraryStore.isVirtual(owner)) {
                nextLib = owner;
                break;
            }
        }
        if (nextLib == null) {
            return;
        }
        PinnedWallpaper.set(this, nextLib, pinId);
        refreshSettings();
        StatusNotifier.update(this);
    }

    /**
     * 整理动作的选库列表：行样式沿用一键设置第一级那套（代表图 + 库名 + 张数）。
     * 正在看的这个库压暗、不可选（移动和复制都是往别的库挂/摘归属，挂到自己头上没有意义）；
     * 副标题顺带说清「这次选里的有几张已经在这个库里」，免得点了复制才发现是白点。
     */
    private class OrganizeLibAdapter extends BaseAdapter {

        private final List<LibraryStore.Library> libs;
        private final String srcLibId;
        private final Map<String, Integer> counts = new HashMap<>();
        private final Map<String, Integer> already = new HashMap<>();

        OrganizeLibAdapter(List<LibraryStore.Library> libs, String srcLibId, List<String> ids) {
            this.libs = libs;
            this.srcLibId = srcLibId;
            counts.putAll(WallpaperStore.libMemberCounts(MainActivity.this));
            for (WallpaperStore.Item item : WallpaperStore.load(MainActivity.this)) {
                if (!ids.contains(item.id)) {
                    continue;
                }
                // 共享的一张在它挂着的每个库里都算「已经在」，逐归属数
                for (String owner : item.libIds) {
                    Integer seen = already.get(owner);
                    already.put(owner, seen == null ? 1 : seen + 1);
                }
            }
        }

        @Override
        public int getCount() {
            return libs.size();
        }

        @Override
        public Object getItem(int position) {
            return libs.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @NonNull
        @Override
        public View getView(int position, View convertView, @NonNull ViewGroup parent) {
            View row = newPinRow(convertView, parent);
            LibraryStore.Library lib = libs.get(position);
            int count = counts.get(lib.id) == null ? 0 : counts.get(lib.id);
            int had = already.get(lib.id) == null ? 0 : already.get(lib.id);
            ((TextView) row.findViewById(R.id.tv_pick_name)).setText(lib.name);
            ((TextView) row.findViewById(R.id.tv_pick_sub)).setText(
                    lib.id.equals(srcLibId)
                            ? getString(R.string.organize_lib_sub_current, count)
                            : (had > 0
                                    ? getString(R.string.organize_lib_sub_already, count, had)
                                    : getString(R.string.lib_count, count)));
            bindThumb((ImageView) row.findViewById(R.id.img_pick_thumb),
                    libCoverId(lib), R.drawable.ic_tab_wallpaper, 10);
            // 这一列是 ListView 复用的视图，两档都得显式赋值，不然滚回来还带着上一行的状态
            row.findViewById(R.id.iv_pick_check).setVisibility(View.INVISIBLE);
            row.setAlpha(lib.id.equals(srcLibId) ? 0.4f : 1f);
            return row;
        }
    }

    /** 面板里「当前库」那一行的回填（按草稿里的库 id 绑定，缩略图跟着换）。 */
    void bindSlotLibRow(View content, boolean forHome, String libId) {
        TextView row = content.findViewById(R.id.tv_slot_lib);
        ImageView thumb = content.findViewById(R.id.img_slot_lib_thumb);
        LibraryStore.Library lib = libId == null ? null : LibraryStore.get(this, libId);
        if (lib == null) {
            row.setText(R.string.slot_lib_none);
            bindThumb(thumb, null, R.drawable.ic_tab_wallpaper, 10);
            return;
        }
        row.setText(lib.name);
        bindThumb(thumb, slotThumbId(lib.id, forHome), R.drawable.ic_tab_wallpaper, 10);
    }

    /**
     * 库选择列表：锁屏且未跟随时第 0 项「复制桌面」，之后是「不切换」和库列表。
     * 点选只回填草稿，落库由面板的「保存」负责。
     */
    void showLibPickerDialog(final boolean forHome, final String currentId,
            final Runnable onCopyHome, final Consumer<String> onPick) {
        final List<LibraryStore.Library> libs = LibraryStore.loadWithAll(this);
        boolean canCopyHome = !forHome && !Switcher.lockFollowsHome(this);
        int noneIndex = canCopyHome ? 1 : 0;
        new AppAlertDialogBuilder(this)
                .setTitle(R.string.slot_pick_lib_title)
                .setAdapter(new SlotLibPickerAdapter(libs, forHome, currentId, canCopyHome),
                        (dialog, which) -> {
                            if (canCopyHome && which == 0) {
                                onCopyHome.run();
                                return;
                            }
                            onPick.accept(which == noneIndex ? null : libs.get(which - noneIndex - 1).id);
                        })
                .setNegativeButton(R.string.close, null)
                .show();
    }

    /** 范围内库变更：槽位写入 + 受影响的两处界面刷新（角标与卡片），接管状态同步一次。 */
    void applySlotLib(boolean forHome, String libId) {
        LibraryStore.setSlotLib(this, forHome, libId);
        // 桌面这一面由引擎在画：换了占位库要主动标脏，否则得等下次亮屏（onVisibilityChanged 重放）
        // 才换成新库那张 —— 刚选完看不出动，像没生效。锁屏那面走静态存档，由下面的 syncTakeover 负责。
        // 引擎没被系统选中时 ENGINES 是空的，这一声就是空响，不必额外判断。
        if (forHome) {
            WallSwitchService.notifyWallpaperChanged();
        }
        gallery.refreshBadges();
        refreshSlotCards();
        syncTakeoverAsync();
    }

    /** 选库的二次确认：中性文案说明要改成哪个库（清空那档另说一句会停止切换）。 */
    void confirmSlotLib(final boolean forHome, final String newLibId) {
        String slotName = getString(forHome ? R.string.slot_home_title : R.string.slot_lock_title);
        String message;
        if (newLibId == null) {
            message = getString(R.string.slot_confirm_clear, slotName);
        } else {
            LibraryStore.Library target = LibraryStore.get(this, newLibId);
            message = getString(R.string.slot_confirm_msg, slotName,
                    target == null ? "" : target.name);
        }
        new AppAlertDialogBuilder(this)
                .setTitle(R.string.slot_confirm_title)
                .setMessage(message)
                .setPositiveButton(R.string.confirm, (dialog, which) -> applySlotLib(forHome, newLibId))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** 该范围的设置摘要行：模式 · 每 X（或 模式 · 每日 HH:mm）；事件档显示触发方式而非间隔。 */
    String slotIntervalDisplay(boolean forHome) {
        boolean random = LibraryStore.MODE_RANDOM.equals(LibraryStore.scopeMode(this, forHome));
        String modeText = getString(random ? R.string.mode_random : R.string.mode_order);
        if (LibraryStore.isEventTrigger(this, forHome)) {
            return modeText + " · " + getString(
                    LibraryStore.triggerLabelRes(LibraryStore.scopeTriggerMode(this, forHome)));
        }
        if (LibraryStore.scopeDaily(this, forHome)) {
            return modeText + " · " + getString(R.string.schedule_daily_value,
                    formatDaily(LibraryStore.scopeDailyMinute(this, forHome)));
        }
        return modeText + " · " + getString(R.string.slot_every_prefix)
                + formatInterval(LibraryStore.scopeIntervalSeconds(this, forHome));
    }

    /** 事件档最小间隔：0~60 分钟滚轮（0 = 每次都换），两面各存各的；只回填草稿。 */
    void showMinGapPicker(final boolean forHome, final int currentMinutes, final IntConsumer onPicked) {
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setPadding(pad, pad / 2, pad, 0);
        final NumberPicker picker = new NumberPicker(this);
        picker.setMinValue(0);
        picker.setMaxValue(60);
        picker.setWrapSelectorWheel(false);
        picker.setValue(Math.min(60, currentMinutes));
        row.addView(wheelColumn(picker, getString(R.string.return_gap_unit)));
        new AppAlertDialogBuilder(this)
                .setTitle(forHome ? R.string.return_gap_title : R.string.screen_off_gap_title)
                .setView(row)
                .setPositiveButton(R.string.confirm,
                        (dialog, which) -> onPicked.accept(picker.getValue()))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /**
     * 定时档的排法选择：按间隔 / 每日一切（单选列表，标题写在标题栏，不配 setMessage ——
     * 列表项配了 message 会被量成零高，真机上选项整块消失）。
     */
    void showScheduleModeChoice(final boolean currentDaily, final Consumer<Boolean> onPicked) {
        String[] items = {getString(R.string.schedule_mode_interval), getString(R.string.schedule_mode_daily)};
        new AppAlertDialogBuilder(this)
                .setTitle(R.string.lib_interval)
                .setSingleChoiceItems(items, currentDaily ? 1 : 0, (dialog, which) -> {
                    dialog.dismiss();
                    onPicked.accept(which == 1);
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** 「每日一切」的时刻滚轮（时 / 分，分钟 15 步进，默认 00:00）：只回填草稿。 */
    void showDailyPicker(final int currentMinute, final IntConsumer onPicked) {
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setPadding(pad, pad / 2, pad, 0);
        final NumberPicker[] wheels = timeWheels(currentMinute);
        row.addView(wheelColumn(wheels[0], getString(R.string.interval_hour)));
        row.addView(wheelColumn(wheels[1], getString(R.string.interval_minute)));
        new AppAlertDialogBuilder(this)
                .setTitle(R.string.schedule_daily_title)
                .setView(row)
                .setPositiveButton(R.string.confirm, (dialog, which) -> onPicked.accept(
                        wheels[0].getValue() * 60 + wheels[1].getValue() * 15))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** 每日时刻文案：分钟数 → HH:mm。 */
    String formatDaily(int minuteOfDay) {
        return timeText(minuteOfDay);
    }

    /** 间隔滚轮选择器（时/分上下滑）：分钟按 15 步进（00/15/30/45），下限 15 分钟、上限 23:45；只回填草稿。 */
    void showIntervalPicker(final boolean forHome, final int currentSeconds, final IntConsumer onPicked) {
        int minutesTotal = Math.max(15, currentSeconds / 60);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setPadding(pad, pad / 2, pad, 0);
        final NumberPicker hourPicker = new NumberPicker(this);
        hourPicker.setMinValue(0);
        hourPicker.setMaxValue(23);
        hourPicker.setWrapSelectorWheel(true);
        hourPicker.setFormatter(value -> String.format(Locale.getDefault(), "%02d", value));
        hourPicker.setValue(minutesTotal / 60);
        final NumberPicker minutePicker = new NumberPicker(this);
        minutePicker.setMinValue(0);
        minutePicker.setMaxValue(3);
        minutePicker.setWrapSelectorWheel(true);
        minutePicker.setDisplayedValues(new String[]{"00", "15", "30", "45"});
        minutePicker.setValue((minutesTotal % 60) / 15);
        row.addView(wheelColumn(hourPicker, getString(R.string.interval_hour)));
        row.addView(wheelColumn(minutePicker, getString(R.string.interval_minute)));
        new AppAlertDialogBuilder(this)
                .setTitle(R.string.lib_interval)
                .setView(row)
                .setPositiveButton(R.string.confirm, (dialog, which) -> onPicked.accept(
                        (hourPicker.getValue() * 60 + minutePicker.getValue() * 15) * 60))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }


    /** 间隔展示：60 的整数倍显示分钟，其余显示「X分Y秒」或「X秒」（兼容历史秒级值）。 */
    String formatInterval(int seconds) {
        if (seconds >= 60 && seconds % 60 == 0) {
            return (seconds / 60) + "分钟";
        }
        if (seconds >= 60) {
            return (seconds / 60) + "分" + (seconds % 60) + "秒";
        }
        return seconds + "秒";
    }

    /**
     * 手动切换：按该库自己的进度推进一张并上屏（与小组件、定时共用 Switcher.next 收口）。
     * 切换含大图解码、系统调用与失败时的延迟重试（Switcher 内部），放后台线程避免卡 UI。
     */
    void switchAndToast(final LibraryStore.Library lib, final boolean forHome) {
        final Context app = getApplicationContext();
        new Thread(() -> {
            final boolean ok = Switcher.next(app, lib.id, forHome);
            if (ok) {
                // 手动切完 = 这一轮已经切过一次，定时从此刻重新起算（免得刚切完紧接着又被自动切）
                TimerScheduler.restartScope(app, forHome);
            }
            runOnUiThread(() -> {
                if (ok) {
                    Toast.makeText(this, R.string.switch_done, Toast.LENGTH_SHORT).show();
                    // 切完锁屏后「桌面/锁屏：WallPaper / 系统」这行会变，立刻刷新，别等下次进应用
                    refreshTakeoverStatus();
                    // 范围卡片的缩略图 = 该范围在屏那张，切完就该换
                    refreshSlotCards();
                } else {
                    // 带上具体失败原因（如桌面被动态壁纸占用），方便对症处理
                    Toast.makeText(this, Switcher.errorText(this, Switcher.lastError()),
                            Toast.LENGTH_LONG).show();
                }
            });
        }, "manual-switch").start();
    }

    /** 时间戳 → HH:mm。 */
    String formatClock(long millis) {
        return new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(millis));
    }

    /** 是否已允许忽略电池优化。 */
    boolean isIgnoringBatteryOptimizations() {
        return perm.isIgnoringBatteryOptimizations();
    }

    /** 检查电池优化白名单：未忽略且未提示过时弹一次引导。 */
    void maybePromptBattery() {
        perm.maybePromptBattery();
    }

    /** 打开本应用的系统详情页（荣耀/华为在此开启自启动、后台运行白名单）。 */
    void openAppDetails() {
        perm.openAppDetails();
    }

    /** 跳转系统「忽略电池优化」授权页（个别机型不支持该 action 时静默）。 */
    void requestIgnoreBattery() {
        perm.requestIgnoreBattery();
    }

    /** 打开系统相册多选。 */
    void launchPicker() {
        importer.launchPicker();
    }

    void onPicked(List<Uri> uris) {
        importer.onPicked(uris);
    }

    /** 外部导入页交过来的 id 列表；取完把 extra 抹掉，避免旋转重建再消费一次。 */
    private void readSharedImportIntent(Intent intent) {
        importer.readSharedIntent(intent);
    }

    private boolean consumeSharedImport() {
        return importer.consumeSharedImport();
    }

    /** 进程重启后收件箱也走同一分流，避免 MP4 被当成图片解码后删掉。 */
    void openEdit(String inboxId) {
        importer.openEdit(inboxId);
    }

    void cancelVideoInbox(String inboxId) {
        importer.cancelVideoInbox(inboxId);
    }

    void launchInboxEditor(String inboxId, boolean video) {
        importer.launchInboxEditor(inboxId, video);
    }

    void showLinkInputDialog() {
        importer.showLinkInputDialog();
    }

    void pasteClipboardInto(EditText input) {
        importer.pasteClipboardInto(input);
    }

    void downloadFromUrl(String url) {
        importer.downloadFromUrl(url);
    }

    boolean blockWhileInUse(WallpaperStore.Item item) {
        return importer.blockWhileInUse(item);
    }

    /** 打开编辑页重新裁剪一张已入库壁纸（点壁纸格直接进入；确认后覆盖成品图，源是原图）。 */
    void openEditItem(WallpaperStore.Item item) {
        importer.openEditItem(item);
    }

    void showTakeoverInfoDialog() {
        takeover.showInfoDialog();
    }

    void enableTakeover() {
        takeover.enable();
    }

    void startSaveCurrentWallpaper() {
        takeover.startSaveCurrentWallpaper();
    }

    void doSaveCurrentWallpaper() {
        takeover.doSaveCurrentWallpaper();
    }

    void syncTakeoverAsync() {
        takeover.syncAsync();
    }

    /** 进度弹窗：转圈提示、不可关闭（假进度；存档/导出全程只有几秒）。 */
    void showProgress(int titleRes, int msgRes) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(android.view.Gravity.CENTER_VERTICAL);
        int pad = (int) (getResources().getDisplayMetrics().density * 20);
        box.setPadding(pad, pad, pad, pad);
        ProgressBar bar = new ProgressBar(this);
        box.addView(bar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView tv = new TextView(this);
        tv.setText(msgRes);
        tv.setPadding(pad / 2, 0, 0, 0);
        tv.setTextColor(getColor(R.color.text_primary));
        box.addView(tv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        takeoverProgress = new AppAlertDialogBuilder(this)
                .setTitle(titleRes)
                .setView(box)
                .setCancelable(false)
                .create();
        takeoverProgress.show();
    }

    /** 收起进度弹窗（容错：Activity 已销毁时 dismiss 会抛，吞掉即可）。 */
    void dismissTakeoverProgress() {
        if (takeoverProgress != null) {
            try {
                takeoverProgress.dismiss();
            } catch (Exception ignored) {
            }
            takeoverProgress = null;
        }
    }

    /**
     * 设置页「视频转 Live」入口：挑一段视频交裁剪页。
     * 这一档不限片段长度，产出直接写相册（Pictures/WallSwitch），不进壁纸库、也不占收件箱。
     */
    void pickLiveConverterVideo() {
        live.pickLiveConverterVideo();
    }

    /** 视频到手就开裁剪页；读权限跟着这次结果走，所以裁剪页第一步先把整段复制进缓存。 */
    void onLiveVideoPicked(Uri uri) {
        live.onLiveVideoPicked(uri);
    }

    void pickLauncherOverlay() {
        overlay.pick();
    }

    void onOverlayPicked(Uri uri) {
        overlay.onPicked(uri);
    }

    void confirmClearLauncherOverlay() {
        overlay.confirmClear();
    }

    void showLauncherOverlayMenu() {
        overlay.showMenu();
    }

    void showLauncherOverlayPreview() {
        overlay.showPreview();
    }

    /** 选一个导出目录（SAF）：选完记住并申请持久化授权。 */
    void onExportDirPicked(Uri uri) {
        backup.onExportDirPicked(uri);
    }

    /** 取消导出目录（不清除已经导出的文件）。 */
    void confirmClearExportDir() {
        backup.confirmClearExportDir();
    }

    /** 把库内全部壁纸导出到导出目录（自定义 SAF 目录或默认目录，纯 IO，放后台线程）。 */
    void exportAllWallpapers() {
        backup.exportAllWallpapers();
    }

    /** 把私有目录里的切换日志与引擎日志打包导出到导出目录。 */
    void exportLogs() {
        backup.exportLogs();
    }

    void startPrune() {
        backup.startPrune();
    }

    /** 备份整库：一个 zip 装下图、缩略图、两个 json 和 prefs，写进导出目录（没设自定义目录则落默认目录）。 */
    void startBackup() {
        backup.startBackup();
    }

    /** 选中备份包后先回显现场，确认了才动本机数据。 */
    void onRestoreZipPicked(Uri uri) {
        backup.onRestoreZipPicked(uri);
    }

    /**
     * 清空日志的确认窗（抽屉里长按那一行、日志弹窗里点「清空」都走这一处）：两面一起删，
     * 日志删了不可回，所以这一发要拦；老格式记录不会自动改写，留着一堆旧格式照样难看。
     *
     * @param logDialog 从日志弹窗点进来时传那个窗：确认清了顺手关掉它（里面显示的已经是没了的旧账）；
     *                  在确认窗按取消则什么都不动，日志窗还开着
     */
    void confirmClearSwitchLog(AlertDialog logDialog) {
        log.confirmClearSwitchLog(logDialog);
    }

    void setupSwitchLogPage() {
        log.setupSwitchLogPage();
    }

    void setupRankingPage() {
        ranking.setupRankingPage();
    }

    void showSwitchLog() {
        log.showSwitchLog();
        syncStageSystemBars();
    }

    void refreshSwitchLogKeepingPosition() {
        log.refreshSwitchLogKeepingPosition();
    }

    void closeSwitchLogPage() {
        log.closeSwitchLogPage();
        syncStageSystemBars();
    }

    void copySwitchLog(String content) {
        log.copySwitchLog(content);
    }

    int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    void showSetWallpaperDialog(WallpaperStore.Item item) {
        actions.showSetWallpaperDialog(item);
    }

    /** 选库列表共用的一行（现成的 {@code item_slot_lib}：缩略图 + 主标题 + 副标题 + 选中勾）。 */
    private View newPinRow(View convertView, ViewGroup parent) {
        return convertView != null ? convertView
                : LayoutInflater.from(this).inflate(R.layout.item_slot_lib, parent, false);
    }

    void handleTrashClick(final WallpaperStore.Item item) {
        actions.handleTrashClick(item);
    }

    void deleteWallpaperEverywhere(WallpaperStore.Item item) {
        actions.deleteWallpaperEverywhere(item);
    }

    void clearPinned() {
        actions.clearPinned();
    }

    /** 两级选图的第一级：这张在哪个库里。选完直接进第二级。 */
    void showPinnedPicker() {
        actions.showPinnedPicker();
    }

    /** 此刻页一键设置卡的状态刷新：开关是否钉着、副标题三态（未设置 / 已配未钉 / 已钉住）。 */
    void refreshPinnedCard() {
        actions.refreshPinnedCard();
    }

    /** 卡身点按 = 配置入口：没配直接选图；配过了给「挑一张 / 清除」，与设置页那行同款。 */
    void onPinnedCardTapped() {
        actions.onPinnedCardTapped();
    }

    /** 右侧开关 = 执行键，与通知栏那颗同一件事：拨上去钉（apply），拨回去退（undo）。 */
    void onPinnedSwitchToggled(boolean on) {
        actions.onPinnedSwitchToggled(on);
    }

    /** 弹窗输入框统一套一层 TextInputLayout（M3 描边 + 浮动提示），返回可直接 setView 的容器。 */
    TextInputLayout wrapInput(EditText input, int hintRes) {
        TextInputLayout wrapper = new TextInputLayout(this);
        wrapper.setHint(getString(hintRes));
        int padding = (int) (20 * getResources().getDisplayMetrics().density);
        wrapper.setPadding(padding, 0, padding, 0);
        input.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        wrapper.addView(input);
        return wrapper;
    }

    /**
     * 库选择列表的适配器（范围设置弹窗点「壁纸库」后弹出）：
     * 行 = 该范围的代表缩略图 + 库名 + 张数，当前占位库右侧打勾；第 0 项固定是「不切换」。
     * 走 ListView 复用，只解码可见行，库多了也不卡。
     */
    private class SlotLibPickerAdapter extends BaseAdapter {

        private final List<LibraryStore.Library> libs;
        private final boolean forHome;
        private final boolean copyHome;
        // 打开列表时草稿里的占位库：整个列表的勾都按它画，不必每行重读 prefs
        private final String liveId;

        SlotLibPickerAdapter(List<LibraryStore.Library> libs, boolean forHome,
                String liveId, boolean copyHome) {
            this.libs = libs;
            this.forHome = forHome;
            this.liveId = liveId;
            this.copyHome = copyHome;
        }

        @Override
        public int getCount() {
            return libs.size() + 1 + (copyHome ? 1 : 0);
        }

        @Override
        public Object getItem(int position) {
            int noneIndex = copyHome ? 1 : 0;
            return position <= noneIndex ? null : libs.get(position - noneIndex - 1);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @NonNull
        @Override
        public View getView(int position, View convertView, @NonNull ViewGroup parent) {
            View row = convertView != null ? convertView
                    : LayoutInflater.from(MainActivity.this)
                            .inflate(R.layout.item_slot_lib, parent, false);
            TextView name = row.findViewById(R.id.tv_pick_name);
            TextView sub = row.findViewById(R.id.tv_pick_sub);
            ImageView thumb = row.findViewById(R.id.img_pick_thumb);
            View check = row.findViewById(R.id.iv_pick_check);
            row.setAlpha(1f);
            if (copyHome && position == 0) {
                name.setText(R.string.slot_copy_home);
                sub.setText(R.string.slot_copy_home_sub);
                bindThumb(thumb, null, R.drawable.ic_copy, 10);
                check.setVisibility(View.INVISIBLE);
                return row;
            }
            int noneIndex = copyHome ? 1 : 0;
            if (position == noneIndex) {
                name.setText(R.string.slot_lib_none);
                sub.setText(R.string.slot_none_sub);
                bindThumb(thumb, null, R.drawable.ic_tab_wallpaper, 10);
                check.setVisibility(liveId == null ? View.VISIBLE : View.INVISIBLE);
                return row;
            }
            LibraryStore.Library lib = libs.get(position - noneIndex - 1);
            name.setText(lib.name);
            int count = WallpaperStore.loadByLib(MainActivity.this, lib.id).size();
            sub.setText(LibraryStore.isAll(lib.id)
                    ? getString(R.string.lib_all_sub, count)
                    : getString(R.string.lib_count, count));
            bindThumb(thumb, slotThumbId(lib.id, forHome), R.drawable.ic_tab_wallpaper, 10);
            check.setVisibility(lib.id.equals(liveId) ? View.VISIBLE : View.INVISIBLE);
            return row;
        }
    }
}
