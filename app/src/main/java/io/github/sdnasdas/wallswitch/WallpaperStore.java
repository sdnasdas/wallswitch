package io.github.sdnasdas.wallswitch;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Rect;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.util.DisplayMetrics;

import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 壁纸库存储层。
 * 目录约定（均在 App 私有 filesDir 下）：
 * - wallpapers/ 成品图，文件名 &lt;uuid&gt;.png 或 &lt;uuid&gt;.jpg（两档由用户在裁剪页挑，一张只有其中一份）
 * - thumbs/     缩略图，同名，最长边 256px
 * - inbox/      待编辑收件箱，文件名 &lt;uuid&gt;，保留原始字节
 * - originals/  原图（重复调整的源），文件名 &lt;uuid&gt;，保留原始字节；历史数据可能没有
 * 元数据：filesDir/library.json，JSON 数组，每个元素 {"id":"&lt;uuid&gt;","lib_id":"&lt;库 uuid&gt;"}
 * 条目另可带 src_w/src_h/crop_l/crop_t/crop_r/crop_b —— 上次成品图在原图坐标下的裁剪矩形
 *
 * <h3>归属可以是多个库（v3.11x 整理功能）</h3>
 * 一份图片文件可以同时挂在几个壁纸库下，各库看到的是<b>同一份像素</b>：
 * 在 A 库点格子重编（挪位置、重新裁）改的就是那一份，B 库那张跟着一起变，构图参数也共用
 * （原图字节一样，所以记在原图坐标下的矩形对两边都成立）。因此：
 * <ul>
 *   <li>「复制到别的库」只是多挂一个归属，不拷文件、不占磁盘；「移动」= 从这个库摘、挂到那个库。</li>
 *   <li>只挂在一个库里的图被删除/移出最后一个归属/随库删除时，不直接删文件，而是移入「最近删除」
 *       （特殊归属 __trash__，记录 trash_from/deleted_at）；彻底删除只发生在回收站的永久删除/清空/到期清理。
 *       删一个库时，还挂在别的库的图与元数据都留着。</li>
 *   <li>权威是条目里的 {@code libIds} 这份集合。{@code lib_id} 退化成「主归属 = 集合第一个」，
 *       只为降级回滚留着（老版本只认这一个键，读回来这张就落在它挂的第一个库里，不会出现
 *       文件在、界面进不去的孤儿）。所以 {@code lib_ids} 只在归属多于一个时才写，
 *       单归属的老文件格式一个字节都不变。</li>
 * </ul>
 */
public class WallpaperStore {

    // 目录名常量
    private static final String DIR_FULL = "wallpapers";
    private static final String DIR_THUMB = "thumbs";
    private static final String DIR_INBOX = "inbox";
    // 原图目录：用户从相册选的那张的原始字节，重复调整的源。文件名跟 id 一样、不带扩展名 ——
    // 读它的一方（BitmapFactory / BitmapRegionDecoder）都靠嗅探格式，不用扩展名猜
    private static final String DIR_ORIGINAL = "originals";
    // 元数据文件名
    private static final String LIB_FILE = "library.json";
    // 待编辑项在导入时已经明确的库（从某个库里导入的那批）。没有记录 = 编辑页再让用户选。
    private static final String TARGET_PREFS = "pending_targets";
    // 待编辑项在导入时选的是「仅链接相册」：inbox id -> content URI（确认导入时写进 library.json 的 orig_uri）
    private static final String PENDING_ORIG_PREFS = "pending_orig_uris";
    // 上次相册导入选的原图方式（默认复制；记住上次选择）
    private static final String ORIG_LINK_PREF_KEY = "orig_import_link_only";
    // 最近删除保留天数 / 不清理（默认 30 天，可任意输入数字）
    private static final String TRASH_KEEP_DAYS_KEY = "trash_keep_days";
    private static final String TRASH_NEVER_CLEAN_KEY = "trash_never_clean";
    private static final int DEFAULT_TRASH_KEEP_DAYS = 30;
    private static final long DAY_MILLIS = 24 * 60 * 60 * 1000L;
    // 通用设置偏好（与其它模块共用 settings 文件）：缩略图一次性升级标记
    private static final String PREFS_NAME = "settings";
    // 缩略图升级标记：老版本存的是「长边 256 的等比缩略图」，两列方格上会被放大 2 倍多发虚
    private static final String THUMB_REGEN_KEY = "thumb_regen_v315";
    // 缩略图的 JPEG 压缩质量（缩略图只用于列表显示，没必要无损）
    private static final int JPEG_QUALITY = 90;
    /** 壁纸显示亮度的下限（20%）：再低压暗得几乎看不见壁纸，调过头不好找回。 */
    public static final float MIN_BRIGHTNESS = 0.2f;
    // 成品图两档扩展名：无损 PNG 与 JPEG q90，用户在裁剪页那粒胶囊里挑（见下面的 FULL_JPEG_KEY）。
    // 变量名里的 FULL/LEGACY 是历史留下的：早期成品图一律 .jpg，v3.6 起默认改 PNG，v3.121 起两档随用户选，
    // 所以 LEGACY 那份现在只是「老条目与新选 JPEG 的那档」，不再是"待兼容的旧数据"。
    private static final String FULL_EXT = ".png";
    private static final String LEGACY_FULL_EXT = ".jpg";
    // 成品图格式：用户在裁剪页「确认」前那粒胶囊里选，默认 JPEG（无损 PNG 是可切的那一档）。
    // 读侧不用改 —— getFullFile 先认 .png 再回退 .jpg，而引擎、锁屏 setStream、备份、导出都只经它拿文件，
    // 解码方靠嗅探认格式。键存在通用 settings 里，选一次就记住，下次进裁剪页仍是上次那一档。
    private static final String FULL_JPEG_KEY = "full_jpeg";
    private static final int FULL_JPEG_QUALITY = 90;
    // 成品图格式标记（网格右上角那粒角标用）：进程内记着「这张盘上是哪一份」，免得每帧绑格子都摸盘。
    // 键是 id（UUID 不复用，条目删了留下的键只是内存垃圾）。失效点跟着写盘走：writeFull 写完直接填对，
    // deleteFullFiles 抹掉；还原是整批覆盖文件，由调用方 clearFullFormatMarks()。
    private static final ConcurrentHashMap<String, Boolean> FULL_JPEG_MARKS = new ConcurrentHashMap<>();

    // 实况标记（网格左上角那粒 LIVE 角标用）：判法与引擎播实况同一套 —— 原图里能不能定位到
    // 实况段。进程内记着免得每帧绑格子都读盘；id 是 uuid，新入库天然没有陈旧 entry，
    // 整批还原走 clearFullFormatMarks 一并清。
    private static final ConcurrentHashMap<String, Boolean> LIVE_MARKS = new ConcurrentHashMap<>();
    private static final Object IMAGE_MARK_LOCK = new Object();
    private static long imageMarkGeneration;
    // 壁纸分辨率下限：小屏机型也至少按这个处理
    private static final int MIN_WALLPAPER_DIM = 2048;
    // 壁纸分辨率上限：控内存（ARGB_8888 下约 4.6M 像素 ≈ 18MB）
    private static final int MAX_WALLPAPER_DIM = 4096;
    // 缩略图边长上下限：实际值按两列方格在屏幕上的显示宽度算（见 thumbSide）
    private static final int THUMB_MIN_SIDE = 384;
    private static final int THUMB_MAX_SIDE = 768;

    /** 屏幕长边：壁纸要铺满整屏，这就是「不被放大」所需的最小长边。 */
    public static int screenLongSide(Context context) {
        DisplayMetrics dm = context.getResources().getDisplayMetrics();
        return Math.max(dm.widthPixels, dm.heightPixels);
    }

    /**
     * 壁纸处理的分辨率上限（解码 / 导出 / 上屏统一用它）。
     * 下限 2048 保住小屏机型质量；上限按屏幕长边抬高 —— 写死 2048 而屏幕长边是 2800 时，
     * 存下来的图会被上屏放大 1.37 倍，肉眼可见发虚。封顶 4096 控制内存。
     */
    public static int maxWallpaperDim(Context context) {
        return Math.max(MIN_WALLPAPER_DIM, Math.min(screenLongSide(context), MAX_WALLPAPER_DIM));
    }

    /**
     * 壁纸条目元数据：id 为图片文件标识，libIds 为它挂在的壁纸库集合（可多于一库）。
     *
     * <p>{@link #libId} 不是第二份真相：它恒等于 {@code libIds} 的第一个（集合空时为空串），
     * 存在的唯一理由是老版本只认 library.json 里的 {@code lib_id} —— 装回旧包时这张仍落在
     * 它挂着的一个库里，而不是被 {@code lib_id} 为空的分支整个塞进默认库。
     */
    public static class Item {
        public String id;
        public String libId;
        /** 挂在的库 id 集合，按挂上的先后排；判定归属一律用它（{@link #inLib}），别再用 libId 比等。 */
        public final List<String> libIds = new ArrayList<>();
        // 标题功能已下线：不再显示、不再写盘。这个字段只在 load 时接住老数据里的存量 title，
        // 让老备份包还原时旧键被解析掉而不报错；新代码不许再赋值
        public String title;
        // 上次成品图是从原图的哪块矩形导出的。坐标一律是**原图像素坐标**，与导出用的区域解码同一套，
        // 不另立归一化约定 —— 少一次换算就少一处能错的地方。
        // srcWidth/srcHeight <= 0 就是「没有参数」，此时那四个 crop 值不参与任何判断。
        public int srcWidth;
        public int srcHeight;
        public float cropLeft;
        public float cropTop;
        public float cropRight;
        public float cropBottom;
        /**
         * 成品图的平均亮度（0~255，由缩略图算）：夜间过滤分档用（v3.152）。
         * -1 = 还没算过（存量老条目），过滤时按缩略图现场补算（{@link #probeBrightness}）。
         */
        public int bright = -1;
        /**
         * 用户给这张壁纸调的显示亮度（0.2~1.0，默认 1.0 = 全亮度）：桌面 GL 引擎上屏时按这个倍率压暗 RGB。
         * 与上面的 {@link #bright}（夜间过滤用的画面平均亮度 0~255）是两回事，别混用。
         * 只在非默认时写进 library.json；老条目/老备份没有这个键，读出来就是 1.0。
         */
        public float brightness = 1f;
        /** 用户手动标的「夜间禁用」：夜间时段永不切到这张（与亮度分档无关，v3.152）。 */
        public boolean nightOff;
        /** 收藏：随机切换时被抽中的机会是普通图的 {@link Switcher#FAVORITE_WEIGHT} 倍（v3.188）。 */
        public boolean favorite;
        /**
         * 用户手动标的「排除排行」（v3.197）：排行榜里不计名次、不进汇总，灰显沉底。
         * 典型场景：钉图/固定上屏的那张频次天然畸高，把它摘出去别的榜才有看头。按图生效，桌面锁屏都不计。
         */
        public boolean rankExclude;
        /**
         * 入库时刻（墙钟毫秒，v3.188 起导入时写）。0 = 不知道：之前导入的老壁纸没记过，
         * 详细信息里显示「—」，不拿文件修改时间去凑（备份还原、重编都会改它）。
         */
        public long importedAt;
        public String credit;
        public String link;
        /** 仅链接相册：原图在相册里的 content URI，持久化读权限；没有本地 originals/<id>。 */
        public String origUri;
        /** 进最近删除前的原归属库集合（恢复时挂回仍存在的库；原库已删的跳过）。 */
        public final List<String> trashFrom = new ArrayList<>();
        /** 进入最近删除的时刻（墙钟毫秒）；0 = 不在回收站。 */
        public long deletedAt;
        /**
         * 各库内的手动顺序（库 id → 序号，0 起）：用户在图库「整理」里拖出来的排列（v3.2xx）。
         * 一张图可以挂在几个库里，而各库可以各自排，所以按库分别记；没记过的库按 library.json
         * 里的原始数组顺序排在后面（见 {@link #loadByLib}）。
         */
        public final Map<String, Integer> libOrder = new HashMap<>();

        /** 有没有可复原的构图参数（尺寸有效 + 矩形不退化）。 */
        public boolean hasCropRect() {
            return srcWidth > 0 && srcHeight > 0 && cropRight > cropLeft && cropBottom > cropTop;
        }

        /** 这张挂不挂在某个库里（多归属下的唯一正确问法）。 */
        public boolean inLib(String libId) {
            return libId != null && libIds.contains(libId);
        }

        /** 是否在「最近删除」里（特殊归属 __trash__）。 */
        public boolean isTrashed() {
            return inLib(LibraryStore.TRASH_ID);
        }

        /** 原图是否只链接相册（没有本地 originals/<id>）。 */
        public boolean hasOriginalUri() {
            return origUri != null && !origUri.isEmpty();
        }

        /** 挂上某个库（已经在就不动）。 */
        public void joinLib(String libId) {
            if (libId != null && !libId.isEmpty() && !libIds.contains(libId)) {
                libIds.add(libId);
            }
            syncPrimaryLib();
        }

        /**
         * 从某个库摘下来。
         *
         * @return true = 摘完不再挂任何库（调用方得把这张连文件一起清掉，并处理各库指针）
         */
        public boolean leaveLib(String libId) {
            libIds.remove(libId);
            syncPrimaryLib();
            return libIds.isEmpty();
        }

        /** 主归属跟着集合第一个走，两处不能各说各话。 */
        private void syncPrimaryLib() {
            libId = libIds.isEmpty() ? "" : libIds.get(0);
        }
    }

    /**
     * library.json 的解析缓存。<b>文件是权威，这份缓存是派生物</b>：
     * 命中条件是「文件长度 + 修改时间」跟上次读时一致，所以别的写路径（备份还原、别的线程）
     * 换过文件，指纹就变、下一次自然重读。
     *
     * <p>为什么要它：一次手动切换的链路里这份表被解析 6~8 遍（{@code loadByLib}、
     * {@code TimerScheduler.switchDetail}、{@code StatusNotifier → slotLib}、
     * 小组件 {@code scopeThumbId}、引擎 {@code drawCurrent}），而 {@code libAdapter.setItems}
     * 刷新库列表时是「每个库各解析一遍」。全都在同一进程内（Activity / Service / Worker / Receiver
     * 同一个进程，备份还原也是），所以一个 static 缓存加指纹判失效就够，不需要跨进程一致。
     *
     * <p>为什么交出去的是新 {@code ArrayList} 而不是缓存本身：调用方会往列表里增删条目，
     * 共享同一个 List 就把缓存改掉了。条目对象是共享的，这靠一条<b>不变量</b>兜着：
     * 改了 {@code Item} 的字段就必须跟着调 {@link #saveLibrary}（现在两个改写点
     * {@code saveCropRect}、{@code migrateLegacyToLib} 都是改完立刻存），
     * 写完回填缓存 —— 缓存里就是盘上的内容。<b>以后谁加一个"改字段不存"的调用点，就会读到
     * 一份文件里并不存在的状态</b>，这条是这份缓存唯一的前提，别破。
     */
    private static volatile List<Item> cachedItems;
    private static volatile String cachedStamp;

    /** 自记探针：读盘+解析的次数、命中缓存的次数、累计耗时、最近一次的条目数与文件字节数。 */
    public static final AtomicLong metaParses = new AtomicLong();
    public static final AtomicLong metaCacheHits = new AtomicLong();
    public static final AtomicLong metaParseMs = new AtomicLong();
    public static volatile long metaBytes;
    public static volatile int metaItems;

    /** 缓存指纹：长度 + 修改时间。原子写是 rename 换文件，所以这两项一定跟着变。 */
    private static String fileStamp(File file) {
        return file.length() + ":" + file.lastModified();
    }

    /**
     * 让解析缓存立刻作废。
     *
     * <p>给<b>不走 {@link #saveLibrary} 的写手</b>用：备份还原是把包里的 `library.json` 直接
     * `extract` 到 filesDir 的（`BackupStore` 的还原循环里那条分支），指纹理论上会因为长度/时间变化
     * 自己失效，但那是在赌修改时间的精度 —— 换一个明确的作废调用，不靠时序。
     */
    public static void invalidateCache() {
        cachedItems = null;
        cachedStamp = null;
    }

    /** 从 library.json 读取壁纸库列表，文件不存在时返回空列表。 */
    public static List<Item> load(Context context) {
        List<Item> result = new ArrayList<>();
        File libFile = new File(context.getFilesDir(), LIB_FILE);
        if (!libFile.exists()) {
            // 文件没了就把缓存一起抹掉：留着的话，"文件不存在"和"缓存里有内容"会同时成立
            cachedItems = null;
            cachedStamp = null;
            return result;
        }
        String stamp = fileStamp(libFile);
        List<Item> cached = cachedItems;
        if (cached != null && stamp.equals(cachedStamp)) {
            metaCacheHits.incrementAndGet();
            return new ArrayList<>(cached);
        }
        JSONArray arr;
        byte[] raw;
        long t0 = SystemClock.elapsedRealtime();
        try {
            raw = Files.readAllBytes(libFile.toPath());
            arr = MetaFiles.readJson(context, LIB_FILE, raw);
        } catch (Exception | OutOfMemoryError ignored) {
            // 读不动或整份解析不出（MetaFiles 的退让救回也救不了）：不缓存，下次照样重来一遍
            return result;
        }
        metaParseMs.addAndGet(SystemClock.elapsedRealtime() - t0);
        metaParses.incrementAndGet();
        metaBytes = raw.length;
        try {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.getJSONObject(i);
                Item item = new Item();
                item.id = obj.getString("id");
                item.libId = obj.optString("lib_id", "");
                // 归属集合：多于一个才有这个键（见类注释），老文件/老包读不到就按 lib_id 单归属接上
                JSONArray belongs = obj.optJSONArray("lib_ids");
                if (belongs != null) {
                    for (int b = 0; b < belongs.length(); b++) {
                        String lid = belongs.optString(b, "");
                        if (!lid.isEmpty() && !item.libIds.contains(lid)) {
                            item.libIds.add(lid);
                        }
                    }
                }
                if (item.libIds.isEmpty() && !item.libId.isEmpty()) {
                    item.libIds.add(item.libId);
                } else if (!item.libIds.isEmpty()) {
                    item.libId = item.libIds.get(0);
                }
                item.title = obj.optString("title", "");
                // 裁剪矩形：旧文件/旧包读不出就是 0，按「没有参数」处理
                item.srcWidth = obj.optInt("src_w", 0);
                item.srcHeight = obj.optInt("src_h", 0);
                item.cropLeft = (float) obj.optDouble("crop_l", 0d);
                item.cropTop = (float) obj.optDouble("crop_t", 0d);
                item.cropRight = (float) obj.optDouble("crop_r", 0d);
                item.cropBottom = (float) obj.optDouble("crop_b", 0d);
                // 亮度分档与夜间禁用：老文件读不到就取默认（-1 待补算 / 未禁用）
                item.bright = obj.optInt("bright", -1);
                item.brightness = normalizeBrightness((float) obj.optDouble("brightness", 1d));
                item.nightOff = obj.optBoolean("night_off", false);
                item.rankExclude = obj.optBoolean("rank_off", false);
                item.favorite = obj.optBoolean("fav", false);
                item.importedAt = obj.optLong("imported_at", 0L);
                item.credit = optNonEmpty(obj, "credit");
                item.link = optNonEmpty(obj, "link");
                item.origUri = optNonEmpty(obj, "orig_uri");
                JSONArray trashFromArr = obj.optJSONArray("trash_from");
                if (trashFromArr != null) {
                    for (int t = 0; t < trashFromArr.length(); t++) {
                        String lid = trashFromArr.optString(t, "");
                        if (!lid.isEmpty() && !item.trashFrom.contains(lid)) {
                            item.trashFrom.add(lid);
                        }
                    }
                }
                item.deletedAt = obj.optLong("deleted_at", 0L);
                // 各库内的手动顺序：老文件/老备份包读不到就是空（按原始数组顺序显示）
                JSONObject orderObj = obj.optJSONObject("lib_order");
                if (orderObj != null) {
                    java.util.Iterator<String> keys = orderObj.keys();
                    while (keys.hasNext()) {
                        String lid = keys.next();
                        item.libOrder.put(lid, orderObj.optInt(lid, 0));
                    }
                }
                result.add(item);
            }
        } catch (Exception ignored) {
            // 数组本身已经过解析（或前缀救回），单个条目缺 id 属于历史脏数据，跳过该条
        }
        metaItems = result.size();
        cachedItems = result;
        cachedStamp = stamp;
        return new ArrayList<>(result);
    }

    /** 把相册选中的图片原样复制进收件箱，返回仅带 id 与标题的条目（尚未入库）。失败时清理半截文件后再抛出。 */
    public static Item importToInbox(Context context, Uri uri) throws Exception {
        String id = UUID.randomUUID().toString();
        File inboxDir = new File(context.getFilesDir(), DIR_INBOX);
        if (!inboxDir.exists()) {
            inboxDir.mkdirs();
        }
        File target = new File(inboxDir, id);
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in == null) {
                throw new IllegalStateException("内容提供者返回空流");
            }
            Files.copy(in, target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            // 复制中断会残留半截文件，必须清掉，否则会被当成待编辑项反复弹编辑页再解码失败
            try {
                Files.deleteIfExists(target.toPath());
            } catch (Exception ignored) {
            }
            throw e;
        }
        Item item = new Item();
        item.id = id;
        return item;
    }

    /** 直链下载的单文件上限（64MB）：再大基本不是壁纸，也防坏链接把流量拖穿。 */
    private static final long URL_MAX_BYTES = 64L * 1024 * 1024;

    /**
     * 从网络直链下载图片原始字节进收件箱 —— 不经过相册，与相册导入共用同一条待编辑管线。
     * 不解码不转码，进来的字节就是 `originals/&lt;id&gt;` 以后要留存的原图字节。
     * 失败（打不开 / HTTP 错误 / 空响应 / 超上限）清掉半截文件后再抛出 —— 收件箱脏文件会被
     * 当成待编辑项反复弹编辑页又解码失败，与 {@link #importToInbox} 同一条纪律。
     */
    public static Item importUrlToInbox(Context context, String url) throws Exception {
        String id = UUID.randomUUID().toString();
        File inboxDir = new File(context.getFilesDir(), DIR_INBOX);
        if (!inboxDir.exists()) {
            inboxDir.mkdirs();
        }
        File target = new File(inboxDir, id);
        // 收件箱恢复只看完整文件，不能在下载未完时把半截 MP4 交给裁剪页。
        File staging = new File(context.getCacheDir(), "url-" + id + ".download");
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        // 坏链入最怕挂着不回：连接 10s、读 15s，超时就当失败，别让用户对着转圈的进度干等
        conn.setConnectTimeout(10_000);
        conn.setReadTimeout(15_000);
        conn.setInstanceFollowRedirects(true);
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("HTTP " + code);
            }
            try (InputStream in = conn.getInputStream();
                 FileOutputStream out = new FileOutputStream(staging)) {
                byte[] buffer = new byte[64 * 1024];
                long total = 0;
                int n;
                while ((n = in.read(buffer)) > 0) {
                    total += n;
                    if (total > URL_MAX_BYTES) {
                        throw new IOException("超过 64MB 上限");
                    }
                    out.write(buffer, 0, n);
                }
                out.flush();
                if (total == 0) {
                    throw new IOException("响应为空");
                }
            }
        } catch (Exception e) {
            try {
                Files.deleteIfExists(staging.toPath());
            } catch (Exception ignored) {
            }
            throw e;
        } finally {
            conn.disconnect();
        }
        // URL 路径末段当默认标题的那段解析已随标题功能一起删除；这里只管把下载完的字节落位
        try {
            Files.move(staging.toPath(), target.toPath());
        } catch (Exception e) {
            Files.deleteIfExists(staging.toPath());
            cancelImport(context, id);
            throw e;
        }
        Item item = new Item();
        item.id = id;
        return item;
    }

    /**
     * 给一张已入库的存量壁纸补原图：把相册 URI 的原始字节复制进 originals/&lt;id&gt;。
     * 只服务历史数据 —— 新导入的走 confirmImport 里的移动，不需要这个动作。
     * 复制失败（授权失效、流断了）返回 false 并清掉半截文件，绝不留下一个「存在但解不开」的原图。
     */
    public static boolean linkOriginal(Context context, String id, Uri uri) {
        if (id == null || id.isEmpty() || uri == null) {
            return false;
        }
        File target = getOriginalFile(context, id);
        try {
            target.getParentFile().mkdirs();
        } catch (Exception ignored) {
        }
        boolean copied;
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in == null) {
                return false;
            }
            Files.copy(in, target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            copied = target.isFile() && target.length() > 0L;
        } catch (Exception | OutOfMemoryError e) {
            try {
                Files.deleteIfExists(target.toPath());
            } catch (Exception ignored) {
            }
            return false;
        } finally {
            invalidateImageMarks(id);
        }
        if (copied) {
            // 链接 → 复制 / 关联为复制：清掉 orig_uri，一张原图只保留一种存储方式
            setOrigUri(context, id, null);
        }
        return copied;
    }

    /** 仅链接相册：校验 URI 可读、持久化读权限，删除本地原图并记 orig_uri。 */
    public static boolean linkOriginalOnly(Context context, String id, Uri uri) {
        if (context == null || id == null || id.isEmpty() || uri == null) {
            return false;
        }
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in == null) {
                return false;
            }
            if (in.read() < 0) {
                return false;
            }
        } catch (Exception | OutOfMemoryError e) {
            return false;
        }
        try {
            context.getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {
        }
        // 先记 orig_uri 再删本地原图：写表失败时原图还在，不会两头落空
        if (!setOrigUri(context, id, uri.toString())) {
            return false;
        }
        try {
            Files.deleteIfExists(getOriginalFile(context, id).toPath());
        } catch (Exception ignored) {
        }
        invalidateImageMarks(id);
        return true;
    }

    /** 关联原图（编辑页「关联原图」/ 详情切换入口共用）：linkOnly = 仅链接，false = 复制进 originals/。 */
    public static boolean setOriginalFromUri(Context context, String id, Uri uri, boolean linkOnly) {
        return linkOnly ? linkOriginalOnly(context, id, uri) : linkOriginal(context, id, uri);
    }

    /** 链接 → 复制：从 orig_uri 读字节拷进 originals/<id>，成功后清 orig_uri。 */
    public static boolean copyLinkedOriginalToStore(Context context, String id) {
        Item item = id == null ? null : get(context, id);
        if (item == null || !item.hasOriginalUri()) {
            return false;
        }
        try {
            return linkOriginal(context, id, Uri.parse(item.origUri));
        } catch (Exception e) {
            return false;
        }
    }

    /** 只改某张壁纸条目的 orig_uri（null = 清除），找不到条目或写盘失败返回 false。 */
    private static boolean setOrigUri(Context context, String id, String uri) {
        try {
            List<Item> items = load(context);
            boolean found = false;
            boolean changed = false;
            for (Item item : items) {
                if (item.id.equals(id)) {
                    found = true;
                    String normalized = uri == null || uri.isEmpty() ? null : uri;
                    if ((normalized == null && item.origUri != null)
                            || (normalized != null && !normalized.equals(item.origUri))) {
                        item.origUri = normalized;
                        changed = true;
                    }
                }
            }
            if (!found) {
                return false;
            }
            if (changed) {
                saveLibrary(context, items);
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 这条待编辑项已经明确的库；null 表示还没选（编辑页会弹选库）。 */
    public static String pendingTarget(Context context, String inboxId) {
        if (inboxId == null || inboxId.isEmpty()) {
            return null;
        }
        return context.getSharedPreferences(TARGET_PREFS, Context.MODE_PRIVATE)
                .getString(inboxId, null);
    }

    /** 记录/清除某待编辑项目标库。清除传 null。 */
    public static void putPendingTarget(Context context, String inboxId, String libId) {
        if (inboxId == null || inboxId.isEmpty()) {
            return;
        }
        android.content.SharedPreferences.Editor edit = context
                .getSharedPreferences(TARGET_PREFS, Context.MODE_PRIVATE).edit();
        if (libId == null || libId.isEmpty()) {
            edit.remove(inboxId);
        } else {
            edit.putString(inboxId, libId);
        }
        edit.apply();
    }

    /** 上次相册导入选的是否为「仅链接相册」（默认 false = 复制到应用）。 */
    public static boolean originalImportLinkOnly(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(ORIG_LINK_PREF_KEY, false);
    }

    /** 记住相册导入的原图方式，下次进入选择弹窗默认勾选上次那一档。 */
    public static void setOriginalImportLinkOnly(Context context, boolean linkOnly) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putBoolean(ORIG_LINK_PREF_KEY, linkOnly).apply();
    }

    /** 待编辑项（inbox id）已选「仅链接相册」时暂存的相册 URI；没有记录返回 null。 */
    public static String pendingOrigUri(Context context, String inboxId) {
        if (inboxId == null || inboxId.isEmpty()) {
            return null;
        }
        return context.getSharedPreferences(PENDING_ORIG_PREFS, Context.MODE_PRIVATE)
                .getString(inboxId, null);
    }

    /** 记录/清除某待编辑项暂存的相册 URI；传 null 清除。 */
    public static void putPendingOrigUri(Context context, String inboxId, String uri) {
        if (inboxId == null || inboxId.isEmpty()) {
            return;
        }
        SharedPreferences.Editor edit = context
                .getSharedPreferences(PENDING_ORIG_PREFS, Context.MODE_PRIVATE).edit();
        if (uri == null || uri.isEmpty()) {
            edit.remove(inboxId);
        } else {
            edit.putString(inboxId, uri);
        }
        edit.apply();
    }

    /** 最近删除保留天数（任意输入的数字，默认 30）。 */
    public static int trashRetentionDays(Context context) {
        return Math.max(0, context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(TRASH_KEEP_DAYS_KEY, DEFAULT_TRASH_KEEP_DAYS));
    }

    public static void setTrashRetentionDays(Context context, int days) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putInt(TRASH_KEEP_DAYS_KEY, Math.max(0, days)).apply();
    }

    /** 最近删除是否选「不清理」。 */
    public static boolean trashNeverClean(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(TRASH_NEVER_CLEAN_KEY, false);
    }

    public static void setTrashNeverClean(Context context, boolean never) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putBoolean(TRASH_NEVER_CLEAN_KEY, never).apply();
    }

    /** 每天跑一次最近删除到期清理（WorkManager 周期任务，重启/覆盖安装自动恢复）。 */
    public static void scheduleTrashCleanup(Context context) {
        try {
            PeriodicWorkRequest request = new PeriodicWorkRequest.Builder(
                    TrashCleanupWorker.class, 24, TimeUnit.HOURS).build();
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                    "trash_cleanup", ExistingPeriodicWorkPolicy.KEEP, request);
        } catch (Exception ignored) {
        }
    }

    /**
     * 记下这次成品图是从原图的哪块矩形导出的（原图像素坐标），供下次进编辑页复原取景框。
     * 只在「本次编辑的源确实是原图」时调用：源是成品图时那块矩形的坐标意义是成品图坐标，
     * 跟 src_w/src_h 想记的原图尺寸不同源，读回来会给出错误构图。
     * 读-改-写整份 library.json：这条只有编辑页确认那一下触发，属用户手速级并发，不额外加锁。
     */
    public static void saveCropRect(Context context, String id, int srcWidth, int srcHeight,
                                    float left, float top, float right, float bottom) {
        if (id == null || id.isEmpty() || srcWidth <= 0 || srcHeight <= 0) {
            return;
        }
        try {
            List<Item> items = load(context);
            boolean changed = false;
            for (Item item : items) {
                if (!item.id.equals(id)) {
                    continue;
                }
                item.srcWidth = srcWidth;
                item.srcHeight = srcHeight;
                item.cropLeft = left;
                item.cropTop = top;
                item.cropRight = right;
                item.cropBottom = bottom;
                changed = true;
            }
            if (changed) {
                saveLibrary(context, items);
            }
        } catch (Exception ignored) {
        }
    }

    /** 成品图存 JPEG 还是无损 PNG（裁剪页那粒胶囊选，默认 JPEG）。 */
    public static boolean fullPrefersJpeg(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(FULL_JPEG_KEY, true);
    }

    /** 记住用户选的那一档。只影响此后写入的成品图，已入库的一张都不动。 */
    public static void setFullPrefersJpeg(Context context, boolean jpeg) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putBoolean(FULL_JPEG_KEY, jpeg).apply();
    }

    /**
     * 写成品图：按 {@link #fullPrefersJpeg} 选 JPEG q90 或无损 PNG。
     *
     * <p>写完必须删掉另一种扩展名那份：读侧 {@code getFullFile} 是先认 .png 再回退 .jpg，
     * 留着旧的那份就把刚写的这张盖住了 —— 换了格式重编时尤其致命（屏上看的还是改动前那张），
     * 而且白占一份空间。新导入、分叉、重编三处落盘都走这里，所以扩展名只在这一处决定。
     */
    private static void writeFull(Context context, String id, Bitmap bitmap) throws IOException {
        File fullDir = new File(context.getFilesDir(), DIR_FULL);
        if (!fullDir.exists()) {
            fullDir.mkdirs();
        }
        boolean jpeg = fullPrefersJpeg(context);
        FileOutputStream fullOut = new FileOutputStream(
                new File(fullDir, id + (jpeg ? LEGACY_FULL_EXT : FULL_EXT)));
        bitmap.compress(jpeg ? Bitmap.CompressFormat.JPEG : Bitmap.CompressFormat.PNG,
                jpeg ? FULL_JPEG_QUALITY : 100, fullOut);
        fullOut.close();
        Files.deleteIfExists(
                new File(fullDir, id + (jpeg ? FULL_EXT : LEGACY_FULL_EXT)).toPath());
        synchronized (IMAGE_MARK_LOCK) {
            imageMarkGeneration++;
            FULL_JPEG_MARKS.put(id, jpeg);
        }
    }

    /**
     * 这张的成品图是不是 JPEG（网格右上角那粒角标用）。盘上两种都没有时返回 null ——
     * 那种格子点开是黑图，角标宁可什么都不画，也别猜一个看着对的。
     *
     * <p>优先序必须跟 {@code getFullFile} 一样先认 {@code .png}：万一两种并存（半途失手过），
     * 角标要说的是「上屏实际读到的那一份」，而不是盘上碰巧存在过的某一份。
     */
    public static Boolean fullIsJpeg(Context context, String id) {
        if (id == null || id.isEmpty()) {
            return null;
        }
        final long generation;
        synchronized (IMAGE_MARK_LOCK) {
            Boolean cached = FULL_JPEG_MARKS.get(id);
            if (cached != null) {
                return cached;
            }
            generation = imageMarkGeneration;
        }
        File dir = new File(context.getFilesDir(), DIR_FULL);
        boolean jpeg;
        if (new File(dir, id + FULL_EXT).isFile()) {
            jpeg = false;
        } else if (new File(dir, id + LEGACY_FULL_EXT).isFile()) {
            jpeg = true;
        } else {
            return null;
        }
        synchronized (IMAGE_MARK_LOCK) {
            if (generation == imageMarkGeneration) {
                FULL_JPEG_MARKS.put(id, jpeg);
            }
        }
        return jpeg;
    }

    /** 抹掉全部格式标记：只有「整批覆盖成品图文件」的那条路需要它（从备份包还原）。 */
    public static void clearFullFormatMarks() {
        synchronized (IMAGE_MARK_LOCK) {
            imageMarkGeneration++;
            LIVE_MARKS.clear();
            FULL_JPEG_MARKS.clear();
        }
    }

    static void invalidateImageMarks(String id) {
        synchronized (IMAGE_MARK_LOCK) {
            imageMarkGeneration++;
            LIVE_MARKS.remove(id);
            FULL_JPEG_MARKS.remove(id);
        }
    }

    /**
     * 这张有没有实况段（网格左上角那粒 LIVE 角标用）。判法直接交给引擎播实况的
     * {@link io.github.sdnasdas.wallswitch.gl.MotionSource#locate} —— 三层识别（小红书尾部 LIVE_&lt;N&gt; / XMP 头 / JPEG EOI 后扫
     * ftyp）与上屏判定共用，永远同一个答案。原图是新导入永远齐的；存量老壁纸没有原图，
     * 就当没有实况。文件改过不用管：MotionSource 的缓存指纹带 mtime，自动重算。
     */
    public static boolean isLive(Context context, String id) {
        if (id == null || id.isEmpty()) {
            return false;
        }
        final long generation;
        synchronized (IMAGE_MARK_LOCK) {
            Boolean cached = LIVE_MARKS.get(id);
            if (cached != null) {
                return cached;
            }
            generation = imageMarkGeneration;
        }
        boolean live = false;
        try {
            File original = getOriginalFile(context, id);
            live = original.isFile()
                    && io.github.sdnasdas.wallswitch.gl.MotionSource.locate(original) != null;
        } catch (Exception ignored) {
        }
        synchronized (IMAGE_MARK_LOCK) {
            if (generation == imageMarkGeneration) {
                LIVE_MARKS.put(id, live);
            }
        }
        return live;
    }

    /** 确认导入（默认复制原图到应用）：保存成品图与缩略图、按所属壁纸库追加元数据，并把收件箱那份原图搬进 originals/。 */
    public static Item confirmImport(Context context, String inboxId, Bitmap edited, String libId) throws Exception {
        return confirmImport(context, inboxId, edited, libId, false);
    }

    /**
     * 确认导入。linkOriginal = true 且该收件箱条目有相册原始 URI 时走「仅链接相册」：
     * 不写 originals/&lt;id&gt;，把 URI 记进 orig_uri；否则复制收件箱那份进 originals/。
     */
    public static Item confirmImport(Context context, String inboxId, Bitmap edited, String libId,
                                     boolean linkOriginal) throws Exception {
        Bitmap bitmap = edited;
        if (bitmap == null) {
            File sourceFile = getInboxFile(context, inboxId);
            bitmap = decodeBounded(sourceFile, maxWallpaperDim(context));
        }
        if (bitmap == null) {
            throw new IllegalStateException("图片解码失败");
        }
        String id = inboxId;
        writeFull(context, id, bitmap);
        // 保存缩略图（中心正方形，边长按屏幕上的方格宽度取），亮度随缩略图一并算出
        int bright = writeThumb(context, id, bitmap);
        // 追加元数据（归属指定壁纸库）
        String pendingOrig = pendingOrigUri(context, inboxId);
        boolean linked = linkOriginal && pendingOrig != null && !pendingOrig.isEmpty();
        List<Item> items = load(context);
        Item item = new Item();
        item.id = id;
        item.joinLib(libId);
        item.importedAt = System.currentTimeMillis();
        if (linked) {
            item.origUri = pendingOrig;
        }
        if (bright >= 0) {
            item.bright = bright;
        }
        items.add(item);
        saveLibrary(context, items);
        // 这里以前会「顺手导出一份到导出目录」，v3.89 起删掉：导出目录改成只有两个手动入口
        // （设置页「立即导出全部壁纸」与「备份整库」）。自动导出会让用户在自己没动手的情况下
        // 往那个目录里塞图，而且重编过的壁纸并不会更新那一份，只会叠副本。
        // 原图搬进 originals/ 长期留存（重复调整的源）：用移动而不是复制，省一次全量 IO，
        // 也不会让收件箱留下已经入库的孤儿文件。搬不走（极少数 ROM 的权限限制）就退回原来的
        // 删除语义 —— 元数据与成品图此时都已落盘，这一步失败不该让调用方误报「保存失败」。
        File inboxFile = getInboxFile(context, inboxId);
        if (linked) {
            // 仅链接相册：不写 originals/<id>，收件箱里用于编辑的那份用完即删
            try {
                Files.deleteIfExists(inboxFile.toPath());
            } catch (Exception ignored) {
            }
        } else {
            File originalFile = getOriginalFile(context, id);
            try {
                originalFile.getParentFile().mkdirs();
                Files.move(inboxFile.toPath(), originalFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            } catch (Exception | OutOfMemoryError e) {
                try {
                    Files.deleteIfExists(inboxFile.toPath());
                } catch (Exception ignored) {
                }
            }
        }
        // 已经入库：目标库与链接 URI 记录到此为止；重试/取消都不该再带着它
        putPendingTarget(context, inboxId, null);
        putPendingOrigUri(context, inboxId, null);
        return item;
    }

    /**
     * 重编分叉：一张挂在几个库里时「只改这个库」那一条。用这次导出的成品图<b>新造一条壁纸</b>
     * （新 id、新成品图、新缩略图，原图字节拷一份过来）挂到当前库，同时把原来那条从当前库摘掉
     * —— 原来那条留给别的库，它们看到的还是改动前的取景。
     *
     * <p>为什么原图要拷而不是共用：原图是按 id 存在 {@code originals/<id>} 的，两个 id 共用一份就得
     * 引入引用计数，备份包「每张三个文件」的布局也会跟着变形。拷一次的代价是那张原图字节在盘上
     * 多存一遍（几 MB），换来的是这两张以后能各自分头取景、各自重复调整。
     *
     * <p>顺序是先写文件、后写表（与摘除那条路相反）：这里最坏的失手方式是留下几个没人引用的文件，
     * 而反过来一旦整表写失败就成「记录在、点开是黑图」。
     *
     * @return 新建那条的 id；前置条件不成立（不是多归属、当前库对不上、没有可保存的图）时返回
     *         null，调用方据此退回覆盖，不丢用户这次的编辑
     */
    public static String forkIntoLib(Context context, String srcId, Bitmap result, String libId)
            throws Exception {
        Item src = get(context, srcId);
        if (src == null || result == null || libId == null || libId.isEmpty()
                || !src.inLib(libId) || src.libIds.size() < 2) {
            return null;
        }
        String newId = UUID.randomUUID().toString();
        writeFull(context, newId, result);
        int bright = writeThumb(context, newId, result);
        File srcOriginal = getOriginalFile(context, srcId);
        boolean freshLinked = false;
        if (srcOriginal.isFile() && srcOriginal.length() > 0L) {
            File freshOriginal = getOriginalFile(context, newId);
            try {
                freshOriginal.getParentFile().mkdirs();
                Files.copy(srcOriginal.toPath(), freshOriginal.toPath(),
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (Exception | OutOfMemoryError e) {
                // 半截原图比没有原图更糟（解不开还占地方），清掉后退成「缺原图的存量壁纸」
                try {
                    Files.deleteIfExists(freshOriginal.toPath());
                } catch (Exception ignored) {
                }
            }
        } else if (src.hasOriginalUri()) {
            // 仅链接相册：分叉出的新条目也链接同一张相册原图（不复制字节进 App）
            freshLinked = true;
        }
        // 新条目挂上当前库 + 原来那条从当前库摘掉：必须同一次改写落定，
        // 分两次写的话中途被杀就留下「两张都在本库」或「两张都不在本库」
        List<Item> items = load(context);
        Item fresh = new Item();
        fresh.id = newId;
        fresh.joinLib(libId);
        // 分叉是「这个库里换一版取景」，在用户眼里还是同一张：收藏、亮度与入库时间跟着走
        fresh.favorite = src.favorite;
        fresh.importedAt = src.importedAt;
        fresh.brightness = src.brightness;
        if (freshLinked) {
            fresh.origUri = src.origUri;
        }
        if (bright >= 0) {
            fresh.bright = bright;
        }
        items.add(fresh);
        for (Item item : items) {
            if (item.id.equals(srcId)) {
                item.leaveLib(libId);
            }
        }
        saveLibrary(context, items);
        WallpaperStats.copy(context, srcId, newId);
        return newId;
    }

    /**
     * 用裁剪结果覆盖一张已入库壁纸的全图与缩略图（保留 id、标题与归属库）。
     * 点壁纸格重新裁剪后调用；缩略图一并重生成，列表下次刷新显示新图。
     */
    public static void overwrite(Context context, String id, Bitmap bitmap) throws IOException {
        if (bitmap == null) {
            throw new IOException("没有可保存的图像");
        }
        writeFull(context, id, bitmap);
        int bright = writeThumb(context, id, bitmap);
        // 覆盖等于换了张图：亮度跟着重算落盘（失败不拦覆盖本身，下回切换还会补算）
        if (bright >= 0) {
            List<Item> items = load(context);
            for (Item item : items) {
                if (item.id.equals(id)) {
                    item.bright = bright;
                    break;
                }
            }
            try {
                saveLibrary(context, items);
            } catch (Exception ignored) {
            }
        }
    }

    /** 取消导入：删除收件箱中的待编辑文件与其中的标题记录。 */
    public static void cancelImport(Context context, String inboxId) {
        try {
            File inboxFile = getInboxFile(context, inboxId);
            Files.deleteIfExists(inboxFile.toPath());
        } catch (Exception ignored) {
        }
        putPendingTarget(context, inboxId, null);
        putPendingOrigUri(context, inboxId, null);
    }

    /** 列出收件箱中待编辑的文件 id（按名称排序，保证顺序稳定）。 */
    public static List<String> pendingInbox(Context context) {
        List<String> ids = new ArrayList<>();
        File inboxDir = new File(context.getFilesDir(), DIR_INBOX);
        File[] files = inboxDir.listFiles();
        if (files == null) {
            return ids;
        }
        for (File file : files) {
            // 空文件是复制中断残留的半截文件，无法解码，直接清理并跳过
            if (file.length() <= 0L) {
                try {
                    Files.deleteIfExists(file.toPath());
                } catch (Exception ignored) {
                }
                continue;
            }
            ids.add(file.getName());
        }
        Collections.sort(ids);
        return ids;
    }

    /**
     * 彻底删除一张壁纸：三份文件与记录一起没，<b>所有库</b>里都不再出现它。
     * 只想让它从某一个库消失（还挂在别的库时不碰文件）用 {@link #removeFromLib}；
     * 普通删除请走 {@link #moveToTrash}（进最近删除），本方法仅用于回收站永久删除/清理。
     */
    public static void delete(Context context, String id) {
        try {
            destroyStoredFiles(context, id);
            List<Item> items = load(context);
            List<Item> remain = new ArrayList<>();
            for (Item item : items) {
                if (!item.id.equals(id)) {
                    remain.add(item);
                }
            }
            saveLibrary(context, remain);
        } catch (Exception ignored) {
        }
    }

    /**
     * 删掉一张壁纸的三份文件（成品图 / 缩略图 / 原图）。
     * 只在「这张不再挂任何库」时调用 —— 多归属下这些文件是各库共用的，提前删就让别的库也黑图。
     * 实况段就躺在原图字节尾部，所以它跟着原图一起走，不需要单独清理。
     */
    private static void destroyStoredFiles(Context context, String id) throws IOException {
        WallpaperStats.forget(context, id);
        deleteFullFiles(context, id);
        try {
            Files.deleteIfExists(getThumbFile(context, id).toPath());
            // 原图跟着条目一起走，否则留下的孤儿文件既占地方（几百 KB～几 MB）又再也认不回来
            Files.deleteIfExists(getOriginalFile(context, id).toPath());
        } catch (Exception | OutOfMemoryError ignored) {
        }
    }

    /** 列出指定壁纸库内的全部壁纸（按该库自己的手动顺序，没排过的排在后面随原数组顺序）。
     *  传「全部壁纸」的 id 走 {@link #loadAllOrdered}。 */
    public static List<Item> loadByLib(Context context, String libId) {
        if (LibraryStore.isAll(libId)) {
            return loadAllOrdered(context);
        }
        if (LibraryStore.isTrash(libId)) {
            // 最近删除：特殊归属 __trash__，文件仍在原目录
            List<Item> result = new ArrayList<>();
            for (Item item : load(context)) {
                if (item.isTrashed()) {
                    result.add(item);
                }
            }
            return result;
        }
        if (LibraryStore.isFavorite(libId)) {
            // 收藏虚拟视图：favorite == true 且不在最近删除，平铺按导入时间倒序（不写入 libIds）
            List<Item> result = new ArrayList<>();
            for (Item item : load(context)) {
                if (item.favorite && !item.isTrashed()) {
                    result.add(item);
                }
            }
            Collections.sort(result, (a, b) -> Long.compare(b.importedAt, a.importedAt));
            return result;
        }
        List<Item> result = new ArrayList<>();
        for (Item item : load(context)) {
            if (item.inLib(libId)) {
                result.add(item);
            }
        }
        sortByLibOrder(result, libId);
        return result;
    }

    /**
     * 按某库的手动顺序排（{@link Item#libOrder}）：有号的按号升序，没号的（新导入/从没整理过）
     * 一律排在后面。Collections.sort 是稳定排序，所以没号的那批之间仍保持 library.json 的原顺序。
     */
    private static void sortByLibOrder(List<Item> items, String libId) {
        Collections.sort(items, (a, b) -> {
            Integer ia = a.libOrder.get(libId);
            Integer ib = b.libOrder.get(libId);
            int va = ia == null ? Integer.MAX_VALUE : ia;
            int vb = ib == null ? Integer.MAX_VALUE : ib;
            return Integer.compare(va, vb);
        });
    }

    /**
     * 写回某个库内的壁纸顺序（图库「整理」拖完保存）：{@code orderedIds} 里出现的按它的下标编号，
     * 这个库里其余没出现在列表里的（理论上不该有）接在后面，保证一张都不丢。
     * 只动这一个库的号，别的库各自的顺序与随机模式都不受影响。
     */
    public static void setLibOrder(Context context, String libId, List<String> orderedIds)
            throws Exception {
        if (libId == null || libId.isEmpty() || orderedIds == null) {
            return;
        }
        List<Item> items = load(context);
        int index = 0;
        for (String id : orderedIds) {
            for (Item item : items) {
                if (item.id.equals(id) && item.inLib(libId)) {
                    item.libOrder.put(libId, index++);
                    break;
                }
            }
        }
        for (Item item : items) {
            if (item.inLib(libId) && !item.libOrder.containsKey(libId)) {
                item.libOrder.put(libId, index++);
            }
        }
        saveLibrary(context, items);
    }

    /**
     * 「全部壁纸」的候选集（v3.184）：按图库里库的排列顺序拼接，库内保持原有顺序；
     * 一张挂在几个库里只在它第一次出现的位置算一次（多归属本来就是同一个 id，天然去重）。
     * 挂在已删库名下的残留归属不算 —— 只认还在 libraries.json 里的库。
     */
    private static List<Item> loadAllOrdered(Context context) {
        List<Item> items = load(context);
        List<Item> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (LibraryStore.Library lib : LibraryStore.load(context)) {
            // 每个库内部按它自己的手动顺序拼接（整理过的顺序在「全部壁纸」里同样生效）
            List<Item> inLib = new ArrayList<>();
            for (Item item : items) {
                if (item.inLib(lib.id)) {
                    inLib.add(item);
                }
            }
            sortByLibOrder(inLib, lib.id);
            for (Item item : inLib) {
                if (seen.add(item.id)) {
                    result.add(item);
                }
            }
        }
        return result;
    }

    /**
     * 各库的张数（一次遍历算完，省得按库循环各解析一遍 library.json）。
     * 共享的那张在它挂着的每个库里各数一次 —— 「这一库里能看到几张」就是用户要的那个数，
     * 不是「手机上有几种不同的图」。
     */
    public static Map<String, Integer> libMemberCounts(Context context) {
        Map<String, Integer> counts = new HashMap<>();
        for (Item item : load(context)) {
            for (String libId : item.libIds) {
                Integer seen = counts.get(libId);
                counts.put(libId, seen == null ? 1 : seen + 1);
            }
            if (item.favorite && !item.isTrashed()) {
                Integer seen = counts.get(LibraryStore.FAVORITE_ID);
                counts.put(LibraryStore.FAVORITE_ID, seen == null ? 1 : seen + 1);
            }
        }
        return counts;
    }

    /**
     * 把若干张壁纸<b>复制</b>到某个库（多归属下这就是「再挂一个归属」，零文件 IO）。
     * 已经在这个库里的跳过。
     *
     * @return 真正新增的张数（调用方拿 ids.size() 减它就是「本来就在」的张数）
     */
    public static int addToLib(Context context, List<String> ids, String libId) throws Exception {
        if (ids == null || ids.isEmpty() || libId == null || libId.isEmpty()) {
            return 0;
        }
        List<Item> items = load(context);
        int added = 0;
        for (Item item : items) {
            if (ids.contains(item.id) && !item.inLib(libId)) {
                item.joinLib(libId);
                added++;
            }
        }
        if (added > 0) {
            saveLibrary(context, items);
        }
        return added;
    }

    /**
     * 把若干张壁纸从 fromLibId <b>移动</b>到 toLibId：摘掉来源的归属、挂上目标的归属。
     * 摘与挂是同一次改写，所以没有任何一张会因为移动而变成孤儿（返回值恒为 0，
     * 留着只是让三条动作共用一个收尾口径）。
     *
     * @return 因本次操作而彻底消失的张数（移动恒为 0）
     */
    public static int moveToLib(Context context, List<String> ids, String fromLibId, String toLibId)
            throws Exception {
        return changeMembership(context, ids, fromLibId, toLibId);
    }

    /**
     * 把若干张壁纸从某个库<b>移除</b>（这一个库不再看得到它们）。
     * 只挂在这一个库的那些会进入「最近删除」（文件保留，可恢复），不再直接删文件。
     *
     * @return 进入最近删除的张数
     */
    public static int removeFromLib(Context context, List<String> ids, String fromLibId)
            throws Exception {
        return changeMembership(context, ids, fromLibId, null);
    }

    /**
     * 摘除前的预演，给确认弹窗算账用。
     *
     * @return {@code {会被彻底删掉的张数, 还挂在别的库、只是这个库不再显示的张数}}
     */
    public static int[] previewRemovalFromLib(Context context, List<String> ids, String fromLibId) {
        int destroyed = 0;
        int shared = 0;
        if (ids == null || fromLibId == null) {
            return new int[]{0, 0};
        }
        for (Item item : load(context)) {
            if (!ids.contains(item.id) || !item.inLib(fromLibId)) {
                continue;
            }
            // 归属多于一个 = 摘掉这一个还有地方看它
            if (item.libIds.size() > 1) {
                shared++;
            } else {
                destroyed++;
            }
        }
        return new int[]{destroyed, shared};
    }

    /**
     * 移动与移除的共同主体：一次读-改-写整份表，只在真改动时落盘。toLibId 传 null = 只摘不挂。
     *
     * <p>移动过去的那几条写回时挪到<b>表尾</b>（只移动做，移除不动原位）：库内的顺序就是它们在
     * library.json 里出现的先后，留在原位等于插进目标库队列的中间，把那个库「顺序模式下次从第几张
     * 接着放」的索引整体后移一位 —— 到点会跳过或重复一张。挪到表尾就和导入那一条链路完全一致。
     */
    private static int changeMembership(Context context, List<String> ids, String fromLibId,
                                        String toLibId) throws Exception {
        if (ids == null || ids.isEmpty() || fromLibId == null || fromLibId.isEmpty()) {
            return 0;
        }
        boolean move = toLibId != null && !toLibId.isEmpty();
        List<Item> items = load(context);
        List<Item> keep = new ArrayList<>();
        List<Item> moved = new ArrayList<>();
        int trashed = 0;
        boolean changed = false;
        for (Item item : items) {
            if (ids.contains(item.id) && item.inLib(fromLibId)) {
                changed = true;
                item.leaveLib(fromLibId);
                if (move) {
                    // 先挂目标库再判归属空不空：移动过去的那张永远不会变成孤儿
                    if (!item.inLib(toLibId)) {
                        item.joinLib(toLibId);
                    }
                    moved.add(item);
                    continue;
                }
                if (item.libIds.isEmpty()) {
                    // 只挂在这一个库里、这回又没别处去：不删文件，移入最近删除（可从回收站恢复）
                    toTrash(item, fromLibId);
                    trashed++;
                    keep.add(item);
                    continue;
                }
            }
            keep.add(item);
        }
        if (!changed) {
            return 0;
        }
        keep.addAll(moved);
        saveLibrary(context, keep);
        return trashed;
    }

    /** 把一条记录切到最近删除（文件、统计都保留）：记录它原来的归属库与删除时刻。 */
    private static void toTrash(Item item, String fallbackLibId) {
        item.trashFrom.clear();
        for (String lid : item.libIds) {
            if (lid != null && !lid.isEmpty() && !lid.equals(LibraryStore.TRASH_ID)
                    && !item.trashFrom.contains(lid)) {
                item.trashFrom.add(lid);
            }
        }
        if (item.trashFrom.isEmpty() && fallbackLibId != null && !fallbackLibId.isEmpty()
                && !fallbackLibId.equals(LibraryStore.TRASH_ID)) {
            item.trashFrom.add(fallbackLibId);
        }
        item.libIds.clear();
        item.libIds.add(LibraryStore.TRASH_ID);
        item.libId = LibraryStore.TRASH_ID;
        item.deletedAt = System.currentTimeMillis();
    }

    /**
     * 删库时清归属：从被删的库里摘掉这些壁纸，<b>还挂在别的库的一张都不动</b>
     * （文件与记录都留着，那个库照常轮播）；只挂在这个库的才连带删三份文件。
     */
    public static void deleteByLib(Context context, String libId) {
        try {
            if (libId == null || LibraryStore.isVirtual(libId)) {
                return;
            }
            List<Item> items = load(context);
            boolean changed = false;
            for (Item item : items) {
                if (!item.inLib(libId)) {
                    continue;
                }
                changed = true;
                item.leaveLib(libId);
                if (item.libIds.isEmpty()) {
                    // 这库是它唯一的归属：不删文件，移入最近删除（trash_from 记下被删的这个库）
                    item.trashFrom.clear();
                    item.trashFrom.add(libId);
                    item.libIds.add(LibraryStore.TRASH_ID);
                    item.libId = LibraryStore.TRASH_ID;
                    item.deletedAt = System.currentTimeMillis();
                }
            }
            if (!changed) {
                return;
            }
            saveLibrary(context, items);
        } catch (Exception ignored) {
        }
    }

    /**
     * 详情页/整理移出等原本会彻底删文件的路径改为「移入最近删除」：
     * 记录 trash_from（原归属集合）与 deleted_at，文件不动、统计保留。
     */
    public static boolean moveToTrash(Context context, String id) {
        if (context == null || id == null || id.isEmpty()) {
            return false;
        }
        try {
            List<Item> items = load(context);
            boolean changed = false;
            for (Item item : items) {
                if (item.id.equals(id)) {
                    if (item.isTrashed()) {
                        return false;
                    }
                    toTrash(item, null);
                    changed = true;
                    break;
                }
            }
            if (changed) {
                saveLibrary(context, items);
            }
            return changed;
        } catch (Exception | OutOfMemoryError e) {
            return false;
        }
    }

    /**
     * 从最近删除恢复：按 trash_from 挂回仍存在的原库（原库已删的跳过）；
     * 全部不存在时落到默认库（现有第一个库，一个都没有则新建默认库）。
     * 恢复的条目清掉 trash_from/deleted_at 并追加到表尾。返回恢复张数。
     */
    public static int restoreFromTrash(Context context, List<String> ids) {
        if (context == null || ids == null || ids.isEmpty()) {
            return 0;
        }
        try {
            List<Item> items = load(context);
            List<String> existingOrder = new ArrayList<>();
            java.util.Set<String> existingLibs = new java.util.HashSet<>();
            String defaultLib = null;
            for (LibraryStore.Library lib : LibraryStore.load(context)) {
                if (lib.id != null && !lib.id.isEmpty()) {
                    existingLibs.add(lib.id);
                    existingOrder.add(lib.id);
                    if (defaultLib == null && "默认库".equals(lib.name)) {
                        defaultLib = lib.id;
                    }
                }
            }
            List<Item> restored = new ArrayList<>();
            for (String id : ids) {
                for (int i = 0; i < items.size(); i++) {
                    Item item = items.get(i);
                    if (item.id.equals(id) && item.isTrashed()) {
                        items.remove(i);
                        restored.add(item);
                        break;
                    }
                }
            }
            if (restored.isEmpty()) {
                return 0;
            }
            String fallback = null;
            for (Item item : restored) {
                List<String> targets = new ArrayList<>();
                for (String lid : item.trashFrom) {
                    if (existingLibs.contains(lid) && !targets.contains(lid)) {
                        targets.add(lid);
                    }
                }
                if (targets.isEmpty()) {
                    if (fallback == null) {
                        if (defaultLib != null) {
                            fallback = defaultLib;
                        } else if (!existingOrder.isEmpty()) {
                            fallback = existingOrder.get(0);
                        } else {
                            LibraryStore.Library created = LibraryStore.create(context, null);
                            fallback = created.id;
                            existingOrder.add(fallback);
                            existingLibs.add(fallback);
                        }
                    }
                    targets.add(fallback);
                }
                item.libIds.clear();
                for (String lid : targets) {
                    item.libIds.add(lid);
                }
                item.libId = item.libIds.get(0);
                item.trashFrom.clear();
                item.deletedAt = 0L;
                // 恢复后按「顺序追加到表尾」：清掉旧库内手动序号，落到该库未排序的尾部
                item.libOrder.clear();
                items.add(item);
            }
            saveLibrary(context, items);
            return restored.size();
        } catch (Exception | OutOfMemoryError e) {
            return 0;
        }
    }

    /** 彻底删除回收站里的若干条目：先写表移除，再删三份文件并清统计。返回删除张数。 */
    public static int purgeTrash(Context context, List<String> ids) {
        if (context == null || ids == null || ids.isEmpty()) {
            return 0;
        }
        try {
            List<Item> items = load(context);
            List<Item> keep = new ArrayList<>();
            List<String> removed = new ArrayList<>();
            for (Item item : items) {
                if (ids.contains(item.id) && item.isTrashed()) {
                    removed.add(item.id);
                } else {
                    keep.add(item);
                }
            }
            if (removed.isEmpty()) {
                return 0;
            }
            saveLibrary(context, keep);
            for (String id : removed) {
                try {
                    destroyStoredFiles(context, id);
                } catch (Exception | OutOfMemoryError ignored) {
                }
            }
            return removed.size();
        } catch (Exception | OutOfMemoryError e) {
            return 0;
        }
    }

    /** 清空最近删除：删掉所有回收站条目的三份文件并清统计。返回删除张数。 */
    public static int emptyTrash(Context context) {
        List<String> ids = new ArrayList<>();
        for (Item item : load(context)) {
            if (item.isTrashed()) {
                ids.add(item.id);
            }
        }
        return purgeTrash(context, ids);
    }

    /**
     * 到期清理：每天一次（{@link TrashCleanupWorker}），删掉 deleted_at 超过保留天数的条目。
     * 保留天数选了「不清理」时什么都不做。返回删除张数。
     */
    public static int purgeExpiredTrash(Context context) {
        if (context == null || trashNeverClean(context)) {
            return 0;
        }
        int days = trashRetentionDays(context);
        long now = System.currentTimeMillis();
        List<String> expired = new ArrayList<>();
        for (Item item : load(context)) {
            if (item.isTrashed() && item.deletedAt > 0L
                    && now - item.deletedAt > days * DAY_MILLIS) {
                expired.add(item.id);
            }
        }
        return purgeTrash(context, expired);
    }

    /** 备份还原后调用：跨设备的 orig_uri 无效，统一清掉（链接项还原为「缺原图」存量壁纸）。 */
    public static void clearOriginalUris(Context context) {
        try {
            List<Item> items = load(context);
            boolean changed = false;
            for (Item item : items) {
                if (item.origUri != null) {
                    item.origUri = null;
                    changed = true;
                }
            }
            if (changed) {
                saveLibrary(context, items);
            }
        } catch (Exception ignored) {
        }
    }

    /** 旧版迁移：把没有归属的历史壁纸全部归入指定库（仅补空值，幂等）。 */
    public static void migrateLegacyToLib(Context context, String libId) {
        try {
            List<Item> items = load(context);
            boolean changed = false;
            for (Item item : items) {
                if (item.libIds.isEmpty()) {
                    item.joinLib(libId);
                    changed = true;
                }
            }
            if (changed) {
                saveLibrary(context, items);
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * 读取某张壁纸的缩略图，读不到返回 null。
     * 缩略图文件缺失或解不开时**就地退回从全图生成**（不写盘，避免在主线程写文件）——
     * 老版本留下的缺图会因此不再显示成占位图标（占位图标只留给「库里确实没有壁纸」这种情况）。
     */
    public static Bitmap getThumb(Context context, String id) {
        Bitmap thumb = BitmapFactory.decodeFile(getThumbFile(context, id).getAbsolutePath());
        if (thumb != null) {
            return thumb;
        }
        File full = getFullFile(context, id);
        if (!full.exists()) {
            return null;
        }
        int side = thumbSide(context);
        Bitmap src = decodeBounded(full, side * 2);
        Bitmap square = centerSquare(src);
        Bitmap scaled = scaleToFit(square, side);
        if (src != null && src != square && !src.isRecycled()) {
            src.recycle();
        }
        if (square != null && square != scaled && square != src && !square.isRecycled()) {
            square.recycle();
        }
        return scaled;
    }

    /**
     * 小组件专用的小缩略图：按 {@code maxSide} 降采样，优先读 thumbs/ 里现成的正方形 JPEG，
     * 缺图时退回全图（同样只解码到 {@code maxSide}，不写盘）。
     *
     * <p>为什么不让小组件直接用 {@link #getThumb}：那份是给两列方格看的 384~768px 正方形，
     * 解码出来是 0.6~2.3MB 的位图，而 RemoteViews 要经 Binder 递交给桌面、单次事务上限约 1MB ——
     * 超了不抛异常，表现是小组件静默不更新。小组件一格最大 84dp（2.75 密度约 231px），
     * 调用方按格子像素要，最多夹到 256px（v3.98 从 192 抬上来，账见
     * {@code WidgetConsoleProvider.THUMB_MAX_PX}）。
     */
    public static Bitmap getWidgetThumb(Context context, String id, int maxSide) {
        Bitmap src = decodeBounded(getThumbFile(context, id), maxSide);
        if (src == null) {
            File full = getFullFile(context, id);
            src = full != null && full.exists() ? decodeBounded(full, maxSide) : null;
        }
        if (src == null) {
            return null;
        }
        // 一律交正方形出去：现成的 thumbs/ 本来就是中心方图，但缺图退回全图时解出来是竖长条，
        // 小组件那一格是正方形 —— 非方图要么被 fitCenter 留出上下白条，要么被 centerCrop 砍头尾
        Bitmap square = centerSquare(src);
        if (square != src && !src.isRecycled()) {
            src.recycle();
        }
        return square;
    }

    /**
     * 缩略图边长：按「两列方格」在屏幕上的实际显示宽度取。
     * 老版本固定长边 256px，在 1080p 屏上单格约 540px —— 放大 2 倍多，肉眼看就是马赛克；
     * 现在跟着屏幕走（方形 JPEG，边长 540 约 40~80KB），给上下限控内存。
     */
    public static int thumbSide(Context context) {
        int cell = context.getResources().getDisplayMetrics().widthPixels / 2;
        return Math.max(THUMB_MIN_SIDE, Math.min(cell, THUMB_MAX_SIDE));
    }

    /** 中心正方形裁剪：库行缩略图与两列方格都是 centerCrop 正方形，存正方形最省内存又不失真。 */
    private static Bitmap centerSquare(Bitmap src) {
        if (src == null) {
            return null;
        }
        int w = src.getWidth();
        int h = src.getHeight();
        int side = Math.min(w, h);
        if (w == side && h == side) {
            return src;
        }
        return Bitmap.createBitmap(src, (w - side) / 2, (h - side) / 2, side, side);
    }

    /**
     * 生成并写入某张壁纸的缩略图（中心正方形 + 按屏幕取的边长），顺手算出它的平均亮度
     * （夜间过滤的分档依据，几百 px 的小图成本可忽略）。
     * 只回收自己新建的中间位图，入参位图归调用方管（scaleToFit 没缩时返回的就是入参本身）。
     *
     * @return 平均亮度（0~255）；只有压缩成功且输出流正常关闭才算成功，失败一律返回 -1。
     *         亮度由调用方落到条目上 —— 这里不写表：confirmImport/forkIntoLib 调用时新条目还没进表。
     */
    private static int writeThumb(Context context, String id, Bitmap bitmap) throws IOException {
        if (bitmap == null) {
            return -1;
        }
        File dir = new File(context.getFilesDir(), DIR_THUMB);
        if (!dir.exists() && !dir.mkdirs()) {
            return -1;
        }
        Bitmap square = centerSquare(bitmap);
        Bitmap thumb = null;
        try {
            thumb = scaleToFit(square, thumbSide(context));
            if (thumb == null) {
                return -1;
            }
            int bright = averageLuminance(thumb);
            boolean written;
            try (FileOutputStream out = new FileOutputStream(getThumbFile(context, id))) {
                written = thumb.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out);
            }
            return written ? bright : -1;
        } finally {
            if (square != null && square != bitmap) {
                square.recycle();
            }
            if (thumb != null && thumb != square && thumb != bitmap) {
                thumb.recycle();
            }
        }
    }

    /** 平均亮度（0~255，Rec.601 加权）：整图一次性读像素求均值，小图专用。 */
    private static int averageLuminance(Bitmap bmp) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int[] px = new int[w * h];
        bmp.getPixels(px, 0, w, 0, 0, w, h);
        long sum = 0;
        for (int c : px) {
            sum += 299 * ((c >>> 16) & 0xFF) + 587 * ((c >>> 8) & 0xFF) + 114 * (c & 0xFF);
        }
        return (int) (sum / (1000L * px.length));
    }

    /**
     * 现场补算存量条目的亮度（只写内存，不落盘）：条目 bright < 0 时解它的缩略图算一次。
     * 缩略图缺失/解不动就保持 -1（过滤按「未知不放行也不拦」处理——见 Switcher 的夜间过滤）。
     * 补算过的条目由调用方攒一批后走 {@link #persistBrightness} 统一落盘，避免逐张写文件。
     */
    public static void probeBrightness(Context context, Item item) {
        if (item.bright >= 0) {
            return;
        }
        Bitmap bmp = null;
        try {
            bmp = decodeBounded(getThumbFile(context, item.id), 64);
            if (bmp != null) {
                item.bright = averageLuminance(bmp);
            }
        } catch (Exception | OutOfMemoryError ignored) {
        } finally {
            if (bmp != null && !bmp.isRecycled()) {
                bmp.recycle();
            }
        }
    }

    /** 把 {@link #probeBrightness} 补算进内存的亮度整表落盘一次；写失败静默（下次切换还会再补）。 */
    public static void persistBrightness(Context context) {
        try {
            saveLibrary(context, load(context));
        } catch (Exception | OutOfMemoryError ignored) {
        }
    }

    /**
     * 一次性把老规格缩略图重做成新规格（v3.15：256px 等比 → 中心正方形 + 按屏幕取边长）。
     * 只挑「缺失 / 不是正方形 / 边长不足」的重做，逐张判断所以中途被杀下次启动接着做；
     * 整轮跑完写标记，之后不再扫描。含解码与编码，调用方必须放后台线程。
     * @return 本轮实际成功重建缩略图的 id；已迁移或没有成功重建时返回空列表。
     */
    public static List<String> regenerateThumbs(Context context) {
        if (context == null) {
            return Collections.emptyList();
        }
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        if (prefs.getBoolean(THUMB_REGEN_KEY, false)) {
            return Collections.emptyList();
        }
        List<String> changedIds = new ArrayList<>();
        int side = thumbSide(context);
        List<Item> items = load(context);
        boolean brightDirty = false;
        for (Item item : items) {
            File thumbFile = getThumbFile(context, item.id);
            if (!needsThumbRegen(thumbFile, side)) {
                continue;
            }
            File full = getFullFile(context, item.id);
            if (!full.exists()) {
                continue;
            }
            Bitmap src = null;
            try {
                src = decodeBounded(full, side * 2);
                int bright = writeThumb(context, item.id, src);
                if (bright >= 0) {
                    changedIds.add(item.id);
                    item.bright = bright;
                    brightDirty = true;
                }
            } catch (Exception | OutOfMemoryError ignored) {
            } finally {
                if (src != null && !src.isRecycled()) {
                    src.recycle();
                }
            }
        }
        // 重做过的缩略图亮度一并落盘（同一份表，一次写）
        if (brightDirty) {
            try {
                saveLibrary(context, items);
            } catch (Exception ignored) {
            }
        }
        prefs.edit().putBoolean(THUMB_REGEN_KEY, true).apply();
        return changedIds;
    }

    /** 缩略图要不要重做：文件不存在、解不出尺寸、不是正方形、或边长明显不足。 */
    private static boolean needsThumbRegen(File thumbFile, int side) {
        if (!thumbFile.exists()) {
            return true;
        }
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(thumbFile.getAbsolutePath(), bounds);
        return bounds.outWidth <= 0 || bounds.outHeight <= 0
                || bounds.outWidth != bounds.outHeight
                || bounds.outWidth < side;
    }

    /** 按 id 查壁纸元数据，查不到返回 null。 */
    public static Item get(Context context, String id) {
        for (Item item : load(context)) {
            if (item.id.equals(id)) {
                return item;
            }
        }
        return null;
    }

    /** 把用户调的显示亮度夹到 [20%, 100%] 并按 1% 取整（与面板滑杆一致，避免 JSON 里出现 0.73000001）。 */
    public static float normalizeBrightness(float value) {
        if (Float.isNaN(value)) {
            return 1f;
        }
        float clamped = Math.max(MIN_BRIGHTNESS, Math.min(1f, value));
        return Math.round(clamped * 100f) / 100f;
    }

    /** 某张壁纸保存的显示亮度（默认 1.0 全亮度）。 */
    public static float brightnessOf(Context context, String id) {
        Item item = id == null ? null : get(context, id);
        return item == null ? 1f : normalizeBrightness(item.brightness);
    }

    /**
     * 把某张壁纸的显示亮度写进 library.json（默认 1.0 时不写该键）。
     * 走 {@link #saveLibrary} 保持解析缓存与文件一致；找不到条目/写盘失败返回 false。
     * 调用方（亮度面板松手/关闭、切换前兜底）通常在主线程或切换线程上，library.json 只有几 KB，
     * 同步写一次与收藏/夜间禁用那类写入同价；本方法串行化，避免并发保存互相覆盖。
     */
    public static synchronized boolean setBrightness(Context context, String id, float value) {
        if (context == null || id == null || id.isEmpty()) {
            return false;
        }
        float target = normalizeBrightness(value);
        Item changedItem = null;
        float previous = 1f;
        try {
            List<Item> items = load(context);
            boolean found = false;
            for (Item item : items) {
                if (item.id.equals(id)) {
                    found = true;
                    if (Math.abs(normalizeBrightness(item.brightness) - target) > 0.0001f) {
                        previous = item.brightness;
                        item.brightness = target;
                        changedItem = item;
                    }
                    break;
                }
            }
            if (!found) {
                return false;
            }
            if (changedItem != null) {
                saveLibrary(context, items);
            }
            return true;
        } catch (Exception | OutOfMemoryError e) {
            // 解析缓存里的条目对象是共享的：写盘失败要把内存值改回去，别让界面/引擎读到没落盘的新值
            if (changedItem != null) {
                changedItem.brightness = previous;
            }
            return false;
        }
    }

    /** 获取某张壁纸的全图文件（新数据是无损 PNG，历史数据是 JPEG，都兼容）。 */
    public static File getFullFile(Context context, String id) {
        File dir = new File(context.getFilesDir(), DIR_FULL);
        File current = new File(dir, id + FULL_EXT);
        if (current.exists()) {
            return current;
        }
        File legacy = new File(dir, id + LEGACY_FULL_EXT);
        return legacy.exists() ? legacy : current;
    }

    /** 删除某张壁纸的全图（PNG 与历史 JPEG 都要删，避免切到无损后留下孤儿文件）。 */
    private static void deleteFullFiles(Context context, String id) throws IOException {
        File dir = new File(context.getFilesDir(), DIR_FULL);
        Files.deleteIfExists(new File(dir, id + FULL_EXT).toPath());
        Files.deleteIfExists(new File(dir, id + LEGACY_FULL_EXT).toPath());
        invalidateImageMarks(id);
    }

    /** 获取收件箱中的待编辑文件。 */
    public static File getInboxFile(Context context, String inboxId) {
        File dir = new File(context.getFilesDir(), DIR_INBOX);
        return new File(dir, inboxId);
    }

    /** 某张壁纸的原图文件（可能不存在：历史数据没留存，或 confirmImport 那一步移动失败）。 */
    public static File getOriginalFile(Context context, String id) {
        return new File(new File(context.getFilesDir(), DIR_ORIGINAL), id);
    }

    /** 原图在不在。空文件按「没有」算 —— 那是复制中断的半截文件，解不开也裁不了。 */
    public static boolean hasOriginal(Context context, String id) {
        if (id == null || id.isEmpty()) {
            return false;
        }
        File f = getOriginalFile(context, id);
        return f.isFile() && f.length() > 0L;
    }

    /** 冗余文件的扫描结果：文件清单 + 分类计数（文案按三类分开报）。 */
    public static final class RedundantScan {
        public final List<File> files = new ArrayList<>();
        // 双格式被删掉 PNG 的 id：留下的从 PNG 换成 JPEG，格式标记要作废重算
        final List<String> dupeIds = new ArrayList<>();
        public int fullDupes;      // 同 id 双格式并存时删掉的 PNG 那份（留 JPEG，见 scanRedundant）
        public int fullOrphans;    // 没有对应条目的成品图
        public int originals;      // 没有对应条目的原图
        public int thumbs;         // 没有对应条目的缩略图

        public int count() {
            return files.size();
        }

        public long bytes() {
            long total = 0;
            for (File f : files) {
                total += f.length();
            }
            return total;
        }
    }

    /**
     * 按 library.json 对账 wallpapers/ originals/ thumbs/ 三个目录，列出该删的冗余文件：
     * <ul>
     *   <li>id 不在元数据里的：孤儿（老版本删除没连带清文件、还原只覆盖不清理，都是这么攒下的）；</li>
     *   <li>同 id 两种成品图格式并存：留 JPEG 删 PNG —— 同一张图 JPEG 占地方小得多；
     *       两份本是同一张位图编码了两次，删掉 PNG 后读侧 {@link #getFullFile} 自然落到
     *       留下的 JPEG 上，屏上零变化。</li>
     * </ul>
     * inbox/ 是待编辑暂存，不归这里管，不碰。纯扫描不删，调用方必须放后台线程。
     */
    public static RedundantScan scanRedundant(Context context) {
        List<Item> items = load(context);
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (Item item : items) {
            ids.add(item.id);
        }
        RedundantScan scan = new RedundantScan();
        File[] fulls = new File(context.getFilesDir(), DIR_FULL).listFiles();
        if (fulls != null) {
            Map<String, List<File>> byId = new HashMap<>();
            for (File f : fulls) {
                String name = f.getName();
                String id = name.endsWith(FULL_EXT)
                        ? name.substring(0, name.length() - FULL_EXT.length())
                        : name.endsWith(LEGACY_FULL_EXT)
                        ? name.substring(0, name.length() - LEGACY_FULL_EXT.length())
                        : null;
                // 不是 <id>.png/.jpg 的文件不归这里管，不碰
                if (id == null) {
                    continue;
                }
                List<File> group = byId.get(id);
                if (group == null) {
                    group = new ArrayList<>();
                    byId.put(id, group);
                }
                group.add(f);
            }
            for (Map.Entry<String, List<File>> e : byId.entrySet()) {
                List<File> group = e.getValue();
                if (!ids.contains(e.getKey())) {
                    scan.fullOrphans += group.size();
                    scan.files.addAll(group);
                } else if (group.size() > 1) {
                    // 双格式只有 PNG + JPEG 各一份这一种可能（扩展名就两种）：留 JPEG 删 PNG
                    scan.dupeIds.add(e.getKey());
                    for (File f : group) {
                        if (!f.getName().endsWith(LEGACY_FULL_EXT)) {
                            scan.fullDupes++;
                            scan.files.add(f);
                        }
                    }
                }
            }
        }
        File[] originals = new File(context.getFilesDir(), DIR_ORIGINAL).listFiles();
        if (originals != null) {
            for (File f : originals) {
                if (!ids.contains(f.getName())) {
                    scan.originals++;
                    scan.files.add(f);
                }
            }
        }
        File[] thumbs = new File(context.getFilesDir(), DIR_THUMB).listFiles();
        if (thumbs != null) {
            for (File f : thumbs) {
                String name = f.getName();
                if (name.endsWith(".jpg")
                        && !ids.contains(name.substring(0, name.length() - ".jpg".length()))) {
                    scan.thumbs++;
                    scan.files.add(f);
                }
            }
        }
        return scan;
    }

    /**
     * 删掉 {@link #scanRedundant} 扫出来的文件，返回实际删掉的个数。
     * 双格式删 PNG 的那批 id 要作废格式标记：留下的从 PNG 换成 JPEG，
     * 不作废的话网格角标会继续报删之前那一档。孤儿文件本来就没有在读侧的缓存里，不用管。
     */
    public static int deleteRedundant(RedundantScan scan) {
        int deleted = 0;
        for (File f : scan.files) {
            if (f.delete()) {
                deleted++;
            }
        }
        for (String id : scan.dupeIds) {
            invalidateImageMarks(id);
        }
        return deleted;
    }

    /** 获取某张壁纸的缩略图文件。 */
    private static File getThumbFile(Context context, String id) {
        File dir = new File(context.getFilesDir(), DIR_THUMB);
        return new File(dir, id + ".jpg");
    }

    /** 按最长边上限解码文件位图，超大图自动降采样防 OOM；解码失败返回 null。 */
    static Bitmap decodeBounded(File file, int maxDim) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = calcSampleSize(bounds.outWidth, bounds.outHeight, maxDim);
        Bitmap bitmap = BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
        Bitmap scaled = scaleToFit(bitmap, maxDim);
        // 缩放会产生第二份位图，原始那份要立刻回收，否则大图会瞬时占两份内存
        if (scaled != bitmap && bitmap != null && !bitmap.isRecycled()) {
            bitmap.recycle();
        }
        return scaled;
    }

    /** 计算 inSampleSize（2 的幂），保证解码后最长边不超过 maxDim。 */
    private static int calcSampleSize(int width, int height, int maxDim) {
        long longest = Math.max(width, height);
        int sample = 1;
        // 只要「再放粗一倍后最长边仍不低于 maxDim」就继续放粗，保证解码结果不小于目标分辨率。
        // 老逻辑是「一旦低于 maxDim 就停」，会把 8981 的源图解成 2245（2 的幂只能取 1/2/4…，
        // 4 就掉到 2245、2 又太大），于是裁剪取景框被放大、导出连屏幕分辨率都达不到。
        while (sample * 2L * maxDim <= longest) {
            sample *= 2;
        }
        // 像素预算兜底：超过堆预算就继续放粗，宁可略糊也不能 OOM
        long budget = decodePixelBudget();
        while ((long) (width / sample) * (height / sample) > budget) {
            sample *= 2;
        }
        return sample;
    }

    /** 解码像素预算：应用堆上限的 1/4 再按 4 字节/像素折算，下限 4MP、上限 24MP。 */
    private static long decodePixelBudget() {
        long pixels = Runtime.getRuntime().maxMemory() / 16;
        if (pixels < 4L * 1024 * 1024) {
            return 4L * 1024 * 1024;
        }
        return Math.min(pixels, 24L * 1024 * 1024);
    }

    /**
     * 解码裁剪页源图：在<b>预览</b>预算内取最小的 2 的幂采样（采样越小越清晰），解码后不再二次缩小。
     *
     * <p>预算为什么不再是"堆的 1/16、封顶 24MP"：v3.9 起导出走 {@link #decodeRegion} 回原图取那块
     * 原生像素，这张预览位图只剩下两件事——在屏上显示、算取景框矩形，它的像素数<b>不进成品图</b>。
     * 按老预算，README 里那张 6736×8981 的原图会以 sample=2 解成 15MP（约 60MB）常驻编辑页，
     * 连导几张就是几次几十兆的分配与回收；换成 {@link #cropSourceBudget} 后同一张走 sample=4，
     * 约 3.8MP（15MB）。留 2 倍屏幕的余量，为的是铺满那一档之后稍微捏一点还有真实像素。
     *
     * <p>区域解码拿不到的格式（HEIF）需要更多像素，那一路由 {@link #decodeRegion} 内部的整图兜底
     * 自己按区域算采样，不再依赖这张预览图的大小。
     */
    public static Bitmap decodeCropSource(Context context, File file) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null;
        }
        long budget = cropSourceBudget(context);
        int sample = 1;
        while (pixelsAt(bounds.outWidth, bounds.outHeight, sample) > budget) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        return BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
    }

    /** 仅链接相册：按 content URI 读原图边界（解不开/无权限返回 {0,0}）。 */
    public static int[] decodeBounds(Context context, Uri uri) {
        if (context == null || uri == null) {
            return new int[]{0, 0};
        }
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in != null) {
                BitmapFactory.decodeStream(in, null, bounds);
            }
        } catch (Exception | OutOfMemoryError ignored) {
        }
        return new int[]{Math.max(0, bounds.outWidth), Math.max(0, bounds.outHeight)};
    }

    /** 仅链接相册：与 {@link #decodeCropSource(Context, File)} 同口径，从 URI 解码取景源图。 */
    public static Bitmap decodeCropSource(Context context, Uri uri) {
        if (context == null || uri == null) {
            return null;
        }
        int[] bounds = decodeBounds(context, uri);
        if (bounds[0] <= 0 || bounds[1] <= 0) {
            return null;
        }
        long budget = cropSourceBudget(context);
        int sample = 1;
        while (pixelsAt(bounds[0], bounds[1], sample) > budget) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in == null) {
                return null;
            }
            return BitmapFactory.decodeStream(in, null, opts);
        } catch (Exception | OutOfMemoryError e) {
            return null;
        }
    }

    /** 仅链接相册：与 {@link #decodeRegion(File, Rect, int)} 同口径，从 URI 区域解码。 */
    public static Bitmap decodeRegion(Context context, Uri uri, Rect region, int maxDim) {
        if (context == null || uri == null || region == null
                || region.width() <= 0 || region.height() <= 0) {
            return null;
        }
        BitmapRegionDecoder decoder = null;
        ParcelFileDescriptor pfd = null;
        try {
            pfd = context.getContentResolver().openFileDescriptor(uri, "r");
            if (pfd != null) {
                decoder = BitmapRegionDecoder.newInstance(pfd.getFileDescriptor(), false);
            }
            if (decoder == null) {
                return decodeRegionFromWholeUri(context, uri, region, maxDim);
            }
            int longest = Math.max(region.width(), region.height());
            int sample = 1;
            while (sample * 2L * maxDim <= longest) {
                sample *= 2;
            }
            long budget = decodePixelBudget();
            while (pixelsAt(region.width(), region.height(), sample) > budget) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            Bitmap regionBitmap = decoder.decodeRegion(region, opts);
            if (regionBitmap == null) {
                return null;
            }
            Bitmap scaled = scaleToFit(regionBitmap, maxDim);
            if (scaled != regionBitmap && !regionBitmap.isRecycled()) {
                regionBitmap.recycle();
            }
            return scaled;
        } catch (Exception | OutOfMemoryError e) {
            return decodeRegionFromWholeUri(context, uri, region, maxDim);
        } finally {
            if (decoder != null) {
                decoder.recycle();
            }
            if (pfd != null) {
                try {
                    pfd.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    /** URI 源的区域解码兜底（提供方不支持区域解码时整图解码再映射）。 */
    private static Bitmap decodeRegionFromWholeUri(Context context, Uri uri, Rect region, int maxDim) {
        int[] bounds = decodeBounds(context, uri);
        int fullW = bounds[0];
        int fullH = bounds[1];
        if (fullW <= 0 || fullH <= 0) {
            return null;
        }
        int longest = Math.max(region.width(), region.height());
        int sample = 1;
        while (sample * 2L * maxDim <= longest) {
            sample *= 2;
        }
        long budget = decodePixelBudget();
        while (pixelsAt(fullW, fullH, sample) > budget) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        Bitmap full = null;
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in != null) {
                full = BitmapFactory.decodeStream(in, null, opts);
            }
        } catch (Exception | OutOfMemoryError ignored) {
        }
        if (full == null) {
            return null;
        }
        Bitmap scaled = null;
        try {
            float kx = full.getWidth() / (float) fullW;
            float ky = full.getHeight() / (float) fullH;
            Rect src = new Rect(
                    Math.max(0, Math.round(region.left * kx)),
                    Math.max(0, Math.round(region.top * ky)),
                    Math.min(full.getWidth(), Math.round(region.right * kx)),
                    Math.min(full.getHeight(), Math.round(region.bottom * ky)));
            if (src.width() <= 0 || src.height() <= 0) {
                return null;
            }
            Bitmap sub = Bitmap.createBitmap(full, src.left, src.top, src.width(), src.height());
            scaled = scaleToFit(sub, maxDim);
            if (sub != full && sub != scaled && !sub.isRecycled()) {
                sub.recycle();
            }
            return scaled;
        } catch (Exception | OutOfMemoryError e) {
            return null;
        } finally {
            if (scaled != full && !full.isRecycled()) {
                full.recycle();
            }
        }
    }

    /**
     * 裁剪页预览的像素预算：屏幕像素的 2 倍，但仍不超过 {@link #decodePixelBudget()}，
     * 免得在小屏机上把这条链的 OOM 保险一并削掉。
     */
    private static long cropSourceBudget(Context context) {
        DisplayMetrics dm = context.getResources().getDisplayMetrics();
        return Math.min(decodePixelBudget(), 2L * dm.widthPixels * dm.heightPixels);
    }

    /**
     * 区域解码拿不到 {@code BitmapRegionDecoder} 时的第二条（HEIF 首当其冲——整图能解能显示，
     * 区域解码器却不认）：整图按「区域缩到 maxDim 后仍有足够真实像素」的 2 的幂采样解一张，
     * 再把区域映射到那张图上裁下来。
     *
     * <p>为什么在存储层单开一条、而不是让调用方退回"从预览图裁"：预览图现在只有屏幕 2 倍像素，
     * 捏着放大过就撑不起 maxDim，成品图会跟着掉分辨率。坐标换算跟 {@link #decodeRegion} 同一套口径
     * （两轴各按「解码图 / 原图」比例），两条并排放着，不在调用方另立第二套换算。
     */
    private static Bitmap decodeRegionFromWhole(File file, Rect region, int maxDim) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
        int fullW = bounds.outWidth;
        int fullH = bounds.outHeight;
        if (fullW <= 0 || fullH <= 0) {
            return null;
        }
        int longest = Math.max(region.width(), region.height());
        int sample = 1;
        // 放粗条件与 decodeRegion 一致：再粗一倍后区域仍不低于 maxDim 就继续放粗
        while (sample * 2L * maxDim <= longest) {
            sample *= 2;
        }
        // 第二条上限按「整图」算，跟 decodeRegion 按「区域」算不一样：这条兜底解码的是整张图而不是那一块。
        // 少了它，一张 6736×8981 的 HEIF 在铺满那一档会按 sample=1 解出 60MP（约 240MB）——直接 OOM
        long budget = decodePixelBudget();
        while (pixelsAt(fullW, fullH, sample) > budget) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        Bitmap full = BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
        if (full == null) {
            return null;
        }
        Bitmap scaled = null;
        try {
            float kx = full.getWidth() / (float) fullW;
            float ky = full.getHeight() / (float) fullH;
            Rect src = new Rect(
                    Math.max(0, Math.round(region.left * kx)),
                    Math.max(0, Math.round(region.top * ky)),
                    Math.min(full.getWidth(), Math.round(region.right * kx)),
                    Math.min(full.getHeight(), Math.round(region.bottom * ky)));
            if (src.width() <= 0 || src.height() <= 0) {
                return null;
            }
            // 矩形正好等于整张图时 createBitmap 直接返回同一实例（省一次几十 MB 的拷贝），
            // 所以回收要按身份判：这份像素是不是归 full 管、是不是就是最终要交出去的那份
            Bitmap sub = Bitmap.createBitmap(full, src.left, src.top, src.width(), src.height());
            scaled = scaleToFit(sub, maxDim);
            if (sub != full && sub != scaled && !sub.isRecycled()) {
                sub.recycle();
            }
            return scaled;
        } catch (Exception | OutOfMemoryError e) {
            return null;
        } finally {
            // scaled 就是 full 时（小图、没采样也没缩放）不能回收，否则交出的是废位图
            if (scaled != full && !full.isRecycled()) {
                full.recycle();
            }
        }
    }

    /**
     * 只解码原图里的某个区域：导出时按实际取景框回原图取那一块，
     * 这样「放大多少倍」都能拿到原图分辨率，不再依赖事先猜测的放大余量。
     *
     * 采样取「该区域最长边不低于 maxDim」的最小 2 的幂（越小越清晰），解完再精确缩到 maxDim。
     * 区域解码器不认的格式（HEIF）改走 {@link #decodeRegionFromWhole}，不再向调用方报缺；
     * 只有区域越界、文件读不动这类情况才返回 null，调用方回退到「从内存位图裁」。
     */
    public static Bitmap decodeRegion(File file, Rect region, int maxDim) {
        if (file == null || region == null || region.width() <= 0 || region.height() <= 0) {
            return null;
        }
        BitmapRegionDecoder decoder = null;
        try {
            decoder = BitmapRegionDecoder.newInstance(file.getAbsolutePath(), false);
            if (decoder == null) {
                return decodeRegionFromWhole(file, region, maxDim);
            }
            int longest = Math.max(region.width(), region.height());
            int sample = 1;
            while (sample * 2L * maxDim <= longest) {
                sample *= 2;
            }
            long budget = decodePixelBudget();
            while (pixelsAt(region.width(), region.height(), sample) > budget) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            Bitmap regionBitmap = decoder.decodeRegion(region, opts);
            if (regionBitmap == null) {
                return null;
            }
            Bitmap scaled = scaleToFit(regionBitmap, maxDim);
            if (scaled != regionBitmap && !regionBitmap.isRecycled()) {
                regionBitmap.recycle();
            }
            return scaled;
        } catch (Exception | OutOfMemoryError e) {
            return null;
        } finally {
            if (decoder != null) {
                decoder.recycle();
            }
        }
    }

    /** 按采样倍数估算解码后的像素数（向上取整，宁可保守）。 */
    private static long pixelsAt(int width, int height, int sample) {
        return (long) Math.ceil(width / (double) sample) * (long) Math.ceil(height / (double) sample);
    }

    /** 等比缩放位图使最长边不超过 maxDim；位图为空或无需缩放时原样返回。 */
    private static Bitmap scaleToFit(Bitmap src, int maxDim) {
        if (src == null) {
            return null;
        }
        int longest = Math.max(src.getWidth(), src.getHeight());
        if (longest <= maxDim) {
            return src;
        }
        float scale = (float) maxDim / longest;
        int newW = Math.round(src.getWidth() * scale);
        int newH = Math.round(src.getHeight() * scale);
        return Bitmap.createScaledBitmap(src, newW, newH, true);
    }

    /** 整表写回 library.json。BackupStore 还原时也走这里，保证字段序列化只有一处定义。 */
    public static void saveItems(Context context, List<Item> items) throws Exception {
        saveLibrary(context, items);
    }

    /** 读一个字符串键，缺省或空串都当没有（返回 null）。 */
    private static String optNonEmpty(JSONObject obj, String key) {
        String v = obj.optString(key, "");
        return v.isEmpty() ? null : v;
    }

    /**
     * 与裁剪页 fit-cover 默认构图同一几何：原图居中、按窗口比例取一块。
     * 原图更宽就左右裁，更高就上下裁；返回原图像素坐标，尺寸无效返回 null。
     */
    public static Rect centerCoverRect(int srcW, int srcH, int viewW, int viewH) {
        if (srcW <= 0 || srcH <= 0 || viewW <= 0 || viewH <= 0) {
            return null;
        }
        if ((long) srcW * viewH > (long) viewW * srcH) {
            int w = Math.min(srcW, Math.max(1, Math.round(srcH * (float) viewW / viewH)));
            int left = (srcW - w) / 2;
            return new Rect(left, 0, left + w, srcH);
        }
        int h = Math.min(srcH, Math.max(1, Math.round(srcW * (float) viewH / viewW)));
        int top = (srcH - h) / 2;
        return new Rect(0, top, srcW, top + h);
    }

    /** 矩形坐标保留两位小数：0.01 像素的精度对复原取景框足够，又不至于让 library.json 啰嗦。 */
    private static double round2(float v) {
        return Math.round(v * 100d) / 100d;
    }

    /** 把列表写回 library.json（原子写：临时文件刷盘后 rename，不再有半截状态）。 */
    private static void saveLibrary(Context context, List<Item> items) throws Exception {
        MetaFiles.writeJson(context, LIB_FILE, toJson(items).toString());
        // 落盘成功才回填缓存（写失败抛出去，走不到这两行）：交出去的字节就是这份表，
        // 所以缓存与文件此刻必然一致，不用等下一次指纹比对再重读
        File libFile = new File(context.getFilesDir(), LIB_FILE);
        cachedItems = new ArrayList<>(items);
        cachedStamp = fileStamp(libFile);
        metaItems = items.size();
        metaBytes = libFile.length();
    }

    /** 条目 → library.json 的 JSON 数组（字段序列化唯一的定义处）。 */
    private static JSONArray toJson(List<Item> items) throws Exception {
        JSONArray arr = new JSONArray();
        for (Item item : items) {
            JSONObject obj = new JSONObject();
            obj.put("id", item.id);
            obj.put("lib_id", item.libId == null ? "" : item.libId);
            // 归属多于一个才写这份集合：单归属的文件字节跟老版本一模一样，
            // 老版本读到不认识的 lib_ids 会直接忽略、只看 lib_id（= 第一个归属），降级回滚不丢图
            if (item.libIds.size() > 1) {
                obj.put("lib_ids", new JSONArray(item.libIds));
            }
            // 标题已整体下线：不再写 title 键；读侧仍兼容老文件里的存量（见 Item.title）
            // 有参数才写这六个键：老条目读出来 srcWidth=0，写回时不带，文件不虚胖；
            // 旧版本读到不认识的键会直接忽略，所以降级回滚不会崩
            if (item.hasCropRect()) {
                obj.put("src_w", item.srcWidth);
                obj.put("src_h", item.srcHeight);
                obj.put("crop_l", round2(item.cropLeft));
                obj.put("crop_t", round2(item.cropTop));
                obj.put("crop_r", round2(item.cropRight));
                obj.put("crop_b", round2(item.cropBottom));
            }
            // 与 lib_ids 同一原则：只在非默认时写，单张老文件一个字节不多；旧版本读到不认识的键直接忽略
            if (item.bright >= 0) {
                obj.put("bright", item.bright);
            }
            // 用户调的显示亮度：默认全亮度不写，老文件/默认壁纸一个字节不多；
            // 与 bright（平均亮度）分开一个键，旧版本读到不认识的键直接忽略
            if (item.brightness < 0.999f) {
                obj.put("brightness", round2(item.brightness));
            }
            if (item.nightOff) {
                obj.put("night_off", true);
            }
            if (item.favorite) {
                obj.put("fav", true);
            }
            if (item.rankExclude) {
                obj.put("rank_off", true);
            }
            if (item.importedAt > 0L) {
                obj.put("imported_at", item.importedAt);
            }
            if (item.credit != null) {
                obj.put("credit", item.credit);
            }
            if (item.link != null) {
                obj.put("link", item.link);
            }
            if (item.hasOriginalUri()) {
                obj.put("orig_uri", item.origUri);
            }
            if (!item.trashFrom.isEmpty()) {
                obj.put("trash_from", new JSONArray(item.trashFrom));
            }
            if (item.deletedAt > 0L) {
                obj.put("deleted_at", item.deletedAt);
            }
            // 各库内的手动顺序：没排过的图不写，老文件字节不变；旧版本读到不认识的键直接忽略
            if (!item.libOrder.isEmpty()) {
                obj.put("lib_order", new JSONObject(item.libOrder));
            }
            arr.put(obj);
        }
        return arr;
    }
}
