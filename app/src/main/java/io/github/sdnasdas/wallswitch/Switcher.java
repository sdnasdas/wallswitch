package io.github.sdnasdas.wallswitch;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * 切换逻辑核心：按「壁纸库 + 范围（桌面/锁屏）」切换，进度按库隔离。
 * 进度键（SharedPreferences "settings"）由 progressBase 生成：
 * - p_&lt;libId&gt;_h_seq/_hist/_current：该库桌面范围的顺序索引/最近播放链路/当前壁纸
 * - p_&lt;libId&gt;_l_seq/_hist/_current：该库锁屏范围
 * （_pool 是 v3.188 之前「洗牌一轮」随机留下的旧键：现在随机每次现抽，不再读写它，只在清进度时一并删掉）
 *
 * <h3>两条上屏链路（v3.9 起）</h3>
 * <ul>
 *   <li><b>桌面</b>：只走动态壁纸引擎（{@link WallSwitchService}）。切图 = 推进指针 +
 *       通知引擎重绘，不经系统静态壁纸链路 —— 从架构上根治 MagicOS 的"幽灵图"。
 *       引擎未激活时<b>不做任何切换</b>，只把 {@code engine_inactive} 交给界面提示去开开关
 *       （按需求删除了原来的静态 setBitmap 兜底：那条链路只保证"系统服务存好了图"，
 *       最终显示依赖 Launcher 二次加载，正是幽灵图的来源）。</li>
 *   <li><b>锁屏</b>：引擎只有一块画布，画不出与桌面不同的第二张；所以锁屏要独立就得把那张写进
 *       系统静态存档（{@code setStream(..., FLAG_LOCK)}）。桌面与锁屏因此可以各自独立设置。</li>
 * </ul>
 */
public class Switcher {

    // SharedPreferences 文件名
    private static final String PREFS_NAME = "settings";
    // 「上一张」链路上限：超出从头丢弃（先进先出）
    private static final int MAX_HISTORY = 20;
    /** 随机切换时收藏的权重（普通图为 1）：用户 2026-11-19 选「每次现抽、收藏 2 倍」。 */
    static final int FAVORITE_WEIGHT = 2;
    private static final Random RANDOM = new Random();

    // ==================== 夜间过滤与回桌面切换（v3.152） ====================

    // 夜间过滤开关：开着才有时段判定，关掉 = 全天候不区分亮暗
    private static final String KEY_NIGHT_ENABLED = "night_filter_enabled";
    // 夜间时段起止（一天内的分钟数，0~1439；跨午夜合法，如 22:00~07:00）
    private static final String KEY_NIGHT_START = "night_start_minutes";
    private static final String KEY_NIGHT_END = "night_end_minutes";
    private static final int DEFAULT_NIGHT_START = 22 * 60;
    private static final int DEFAULT_NIGHT_END = 7 * 60;
    // 亮/暗分界（平均亮度 0~255）：经验值，亮色系壁纸普遍在 140 以上，暗色系多在 110 以下。
    // 详细信息里的「浅色 / 深色」用的也是这一条线，与夜间过滤永远同一个答案
    static final int NIGHT_BRIGHT_THRESHOLD = 128;
    // 回桌面切换的节流：上次回桌面切换时刻与最小间隔（分钟，默认 2）
    private static final String KEY_LAST_RETURN_SWITCH = "last_return_switch";
    private static final String KEY_RETURN_MIN_GAP = "return_min_gap_minutes";
    private static final int DEFAULT_RETURN_MIN_GAP = 2;
    // 灭屏切换锁屏（v3.170）：上次灭屏切换时刻与最小间隔（分钟，默认 0 = 每次灭屏都换）
    private static final String KEY_LAST_SCREEN_OFF_SWITCH = "last_screen_off_switch";
    private static final String KEY_SCREEN_OFF_MIN_GAP = "screen_off_min_gap_minutes";
    private static final int DEFAULT_SCREEN_OFF_MIN_GAP = 0;
    // 最近一次解码结果缓存：小图库高频切换时避免反复解码同一张图（上限 1 张，控制内存）
    private static String cachedName;
    private static Bitmap cachedBitmap;

    // 最近一次设置壁纸的失败原因（供界面/日志显示，用于区分"没执行"和"执行了但失败"）
    private static volatile String lastError;

    /** 最近一次设置壁纸的失败原因，null 表示最近一次没有失败。 */
    public static String lastError() {
        return lastError;
    }

    /** 免费态只允许桌面驱动：锁屏配置保留，但不再单独读取或调度。 */
    public static boolean lockFollowsHome(Context ctx) {
        return LibraryStore.isLockFollowingHome(ctx);
    }

    /**
     * 把桌面当前成品图同步写进锁屏。只碰系统锁屏存档，不改锁屏槽位、进度或定时配置。
     * 桌面切图、免费态开关与重启自愈都走这里，保证两面用的是同一个图片 id。
     */
    public static synchronized boolean syncLockToHome(Context ctx) {
        if (!lockFollowsHome(ctx)) {
            return true;
        }
        String libId = LibraryStore.slotLibId(ctx, true);
        if (libId == null || libId.isEmpty()) {
            lastError = "lock_sync_failed";
            return false;
        }
        String wallpaperId = getCurrent(ctx, libId, true);
        File file = wallpaperId == null ? null : WallpaperStore.getFullFile(ctx, wallpaperId);
        if (file == null || !file.exists()) {
            List<WallpaperStore.Item> items = WallpaperStore.loadByLib(ctx, libId);
            if (!items.isEmpty()) {
                wallpaperId = items.get(0).id;
                file = WallpaperStore.getFullFile(ctx, wallpaperId);
            }
        }
        boolean applied = file != null && file.exists()
                && TakeoverManager.setLockFromFile(ctx, file, wallpaperId) != 0;
        lastError = applied ? null : "lock_sync_failed";
        return applied;
    }

    /** 开发用 PRO 开关切换后立即落实作用域策略；锁屏原配置始终保留。 */
    public static void applyScopePolicy(Context ctx) {
        if (lockFollowsHome(ctx)) {
            TimerScheduler.cancelScope(ctx, false);
            LibScheduler.cancel(ctx, false);
            syncLockToHome(ctx);
        } else {
            TimerScheduler.scheduleAll(ctx);
            LibScheduler.rescheduleAll(ctx);
            TakeoverManager.applyLockOnly(ctx);
        }
        WidgetProvider.updateWidget(ctx);
        StatusNotifier.update(ctx);
    }

    /** 生成某库某范围的进度键前缀（LibraryStore 迁移也使用）。 */
    public static String progressBase(String libId, boolean forHome) {
        return "p_" + libId + (forHome ? "_h" : "_l");
    }

    /**
     * 切换指定库的下一张壁纸：forHome 为 true 表示桌面，false 表示锁屏。
     * 库未启用或未覆盖对应范围时不切换。返回是否成功上屏。
     */
    public static boolean next(Context ctx, String libId, boolean forHome) {
        if (!forHome && lockFollowsHome(ctx)) {
            lastError = "lock_follows_home";
            return false;
        }
        // 「开启接管」关着 = 本 App 不接管系统壁纸：手动切换、定时切换、小组件点按一律不写系统。
        // 这里是所有上屏路径的唯一收口（桌面引擎与锁屏静态存档都在下面），拦一道即可全覆盖。
        if (!TakeoverManager.isEnabled(ctx)) {
            lastError = "takeover_off";
            return false;
        }
        LibraryStore.Library lib = LibraryStore.get(ctx, libId);
        if (lib == null) {
            return false;
        }
        // v3.60 起：库不再有启用/范围属性，改由「范围槽位」指向该库才切
        if (!LibraryStore.ownsScope(ctx, libId, forHome)) {
            return false;
        }
        // 候选集 = 该库内的全部壁纸
        List<WallpaperStore.Item> candidates = WallpaperStore.loadByLib(ctx, libId);
        if (candidates.isEmpty()) {
            return false;
        }
        // 夜间过滤：时段内只放暗色图（手动标了「夜间禁用」的一律跳过）；
        // 全被滤掉就本轮不切，错误码留给调用方区分「没有图」与「图都在禁切名单里」
        if (isNightNow(ctx)) {
            candidates = nightFilter(ctx, candidates);
            if (candidates.isEmpty()) {
                lastError = "night_filtered";
                return false;
            }
        }
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String base = progressBase(libId, forHome);
        // 「上一张」链路要记切换前的当前图，先留住
        String oldCurrent = getCurrent(ctx, libId, forHome);
        String nextId;
        if (LibraryStore.MODE_RANDOM.equals(LibraryStore.scopeMode(ctx, forHome))) {
            // 每次现抽（v3.188 口径）。随机预告缓存（_peek）已随预告 UI 一并废弃，顺手清掉存量键
            nextId = pickRandom(candidates, oldCurrent, RANDOM);
            prefs.edit().remove(base + "_peek").apply();
        } else {
            nextId = pickOrder(prefs, base, candidates);
        }
        if (nextId == null) {
            return false;
        }
        boolean applied = applyById(ctx, libId, nextId, forHome);
        // 成功上屏才把切换前的图记进「最近播放」链路（prev 的回溯依据），
        // 避免 engine_inactive 时把没上屏的图当成旧壁纸
        if (applied) {
            historyPush(prefs, base, oldCurrent);
        }
        return applied;
    }

    /**
     * 自动切换的统一入口：这一面有「下一张」预约且仍有效时优先消费它，否则回退常规 {@link #next}。
     * 只在定时 / 每日一切 / 事件触发的自动切换链路调用；手动切图（此刻页、通知、小组件、引擎自愈）
     * 仍走 {@link #next}，不消费预约。
     *
     * <p>预约失效（库没了、图被删/移出库、文件丢失、夜间被过滤）时清掉预约并回退正常选图；
     * 换库冲突延迟到期这一刻才切换槽位库（预约时不立刻换库，免得提前改变屏上显示）。
     */
    public static boolean nextAuto(Context ctx, String libId, boolean forHome) {
        if (!forHome && lockFollowsHome(ctx)) {
            lastError = "lock_follows_home";
            return false;
        }
        if (!TakeoverManager.isEnabled(ctx)) {
            lastError = "takeover_off";
            return false;
        }
        NextSwitchQueue.Entry queued = NextSwitchQueue.get(ctx, forHome);
        if (queued == null) {
            return next(ctx, libId, forHome);
        }
        LibraryStore.Library queuedLib = LibraryStore.get(ctx, queued.libId);
        WallpaperStore.Item queuedItem = null;
        if (queuedLib != null) {
            for (WallpaperStore.Item item : WallpaperStore.loadByLib(ctx, queued.libId)) {
                if (item.id.equals(queued.wallpaperId)) {
                    queuedItem = item;
                    break;
                }
            }
        }
        File queuedFile = queuedItem == null ? null : WallpaperStore.getFullFile(ctx, queued.wallpaperId);
        if (queuedItem == null || queuedFile == null || !queuedFile.exists()
                || !queuedAllowedAtNight(ctx, queuedItem)) {
            NextSwitchQueue.clear(ctx, forHome);
            return next(ctx, libId, forHome);
        }
        if (!queued.libId.equals(LibraryStore.slotLibId(ctx, forHome))) {
            LibraryStore.setSlotLib(ctx, forHome, queued.libId, false);
        }
        boolean applied = setCurrent(ctx, queued.libId, queued.wallpaperId, forHome);
        if (applied) {
            NextSwitchQueue.clear(ctx, forHome);
        }
        return applied;
    }

    /** 预约图在夜间时段是否允许上屏：与 {@link #nightFilter} 同一套口径。 */
    private static boolean queuedAllowedAtNight(Context ctx, WallpaperStore.Item item) {
        if (!isNightNow(ctx)) {
            return true;
        }
        if (item.nightOff) {
            return false;
        }
        if (item.bright < 0) {
            WallpaperStore.probeBrightness(ctx, item);
            WallpaperStore.persistBrightness(ctx);
        }
        return item.bright < NIGHT_BRIGHT_THRESHOLD;
    }

    /**
     * 回退到「最近播放」链路的上一张（常驻通知的「上一张」按钮用）：每按一次往回走一张
     * （从链路尾部弹出），走空后静默不动；回退本身不往链路追加，否则会在最后两张之间
     * 来回打转。顺序模式把 seq 对齐到回退到的这张（之后的「下一张」从它后面继续）；
     * 随机模式每次现抽、没有「本轮池」，回退只动链路与指针。
     * 守卫与 {@link #next} 一致；返回是否成功上屏。
     */
    public static boolean prev(Context ctx, String libId, boolean forHome) {
        if (!forHome && lockFollowsHome(ctx)) {
            lastError = "lock_follows_home";
            return false;
        }
        if (!TakeoverManager.isEnabled(ctx)) {
            lastError = "takeover_off";
            return false;
        }
        LibraryStore.Library lib = LibraryStore.get(ctx, libId);
        if (lib == null || !LibraryStore.ownsScope(ctx, libId, forHome)) {
            return false;
        }
        List<WallpaperStore.Item> candidates = WallpaperStore.loadByLib(ctx, libId);
        if (candidates.isEmpty()) {
            return false;
        }
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String base = progressBase(libId, forHome);
        // 从链路尾部找最近一张还在库里的：已被删的记录直接丢弃
        List<String> hist = historyLoad(prefs, base);
        String prevId = null;
        while (!hist.isEmpty()) {
            String candidate = hist.remove(hist.size() - 1);
            if (findByIndex(candidates, candidate) >= 0) {
                prevId = candidate;
                break;
            }
        }
        historySave(prefs, base, hist);
        if (prevId == null) {
            // 链路空（都回放完/从没切过第二张）：没有可回退的目标，静默不动（不算失败）
            lastError = null;
            return false;
        }
        // 顺序进度对齐到回退到的这张：之后的「下一张」从它后面继续（随机模式每次现抽，不用 seq，无妨）
        int idx = findByIndex(candidates, prevId);
        if (idx >= 0) {
            prefs.edit().putInt(base + "_seq", idx).apply();
        }
        return applyById(ctx, libId, prevId, forHome);
    }

    /** 「最近播放」链路追加：切换前的图进尾部（去重），超过 {@link #MAX_HISTORY} 从头丢（先进先出）。 */
    private static void historyPush(SharedPreferences prefs, String base, String id) {
        if (id == null || id.isEmpty()) {
            return;
        }
        List<String> hist = historyLoad(prefs, base);
        hist.remove(id);
        hist.add(id);
        while (hist.size() > MAX_HISTORY) {
            hist.remove(0);
        }
        historySave(prefs, base, hist);
    }

    /** 读「最近播放」链路（尾部最新），解析容错与 pickRandom 相同。 */
    private static List<String> historyLoad(SharedPreferences prefs, String base) {
        List<String> hist = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(prefs.getString(base + "_hist", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                hist.add(arr.getString(i));
            }
        } catch (Exception ignored) {
        }
        return hist;
    }

    private static void historySave(SharedPreferences prefs, String base, List<String> hist) {
        prefs.edit().putString(base + "_hist", new JSONArray(hist).toString()).apply();
    }

    /**
     * 把库里指定的一张设为该范围当前壁纸（库内长按浮出的「设为首页」用）：
     * 指针移过去并立刻上屏，同时把顺序进度拨到它 —— 之后自动切换就从这张往下走。
     * 校验与 {@link #next} 相同（接管开关 / 库启用 / 覆盖该范围 / 这张确实在这个库里），
     * 失败原因写进 {@link #lastError()} 供界面提示。
     */
    public static boolean setCurrent(Context ctx, String libId, String wallpaperId, boolean forHome) {
        if (!forHome && lockFollowsHome(ctx)) {
            lastError = "lock_follows_home";
            return false;
        }
        if (!TakeoverManager.isEnabled(ctx)) {
            lastError = "takeover_off";
            return false;
        }
        LibraryStore.Library lib = LibraryStore.get(ctx, libId);
        if (lib == null || !LibraryStore.ownsScope(ctx, libId, forHome)) {
            return false;
        }
        List<WallpaperStore.Item> candidates = WallpaperStore.loadByLib(ctx, libId);
        int index = findByIndex(candidates, wallpaperId);
        if (index < 0) {
            return false;
        }
        String base = progressBase(libId, forHome);
        // 「上一张」链路要记切换前的当前图（applyById 会覆盖 _current，必须先取）
        String oldCurrent = getCurrent(ctx, libId, forHome);
        // 进度对齐到这张：顺序模式下次从它后面继续；_pool 是 v3.188 之前洗牌随机留下的旧键，顺手清掉
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putInt(base + "_seq", index)
                .remove(base + "_pool")
                .apply();
        boolean applied = applyById(ctx, libId, wallpaperId, forHome);
        // 手动指定也是一次切换：同样记进「最近播放」链路，供常驻通知回退；
        // 手动把预约的那张设成当前 = 预约提前兑现，顺手收掉这一面的预约
        if (applied) {
            historyPush(ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE), base, oldCurrent);
            NextSwitchQueue.clearIfMatches(ctx, forHome, wallpaperId);
        }
        return applied;
    }

    /**
     * 指针落定 + 上屏（{@link #next} 与 {@link #setCurrent} 共用）：
     * 写 _current、按范围上屏、记下这次切到的标题、刷新小组件。
     * 桌面走引擎（未激活时如实报 engine_inactive）；锁屏走一次静态存档写入。
     */
    private static boolean applyById(Context ctx, String libId, String wallpaperId, boolean forHome) {
        return applyById(ctx, libId, wallpaperId, forHome, true);
    }

    /** @param countShown 要不要记一次上屏统计（重编分叉换指针时传 false：屏上还是同一张图） */
    private static boolean applyById(Context ctx, String libId, String wallpaperId, boolean forHome,
                                     boolean countShown) {
        // 结算被切走的那张要先留住指针：下一行马上把它覆盖成新图
        String outgoing = getCurrent(ctx, libId, forHome);
        // 桌面切走前：亮度面板里还有没落盘的值就先写回「面板打开时记下的那张」并收掉面板，
        // 不能等指针覆盖后再存（那样会把旧图的亮度记到新图上）。没有打开面板时是空操作
        if (forHome) {
            WallpaperBrightness.beforeHomeSwitch(ctx);
        }
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putString(progressBase(libId, forHome) + "_current", wallpaperId).apply();
        boolean applied;
        if (forHome) {
            // 桌面只走引擎：没激活就没法切，如实报错让界面提示去开开关
            if (!WallSwitchService.isActive(ctx)) {
                lastError = "engine_inactive";
                return false;
            }
            // 切图 = 推进指针 + 通知引擎重绘（引擎在后台线程解码并直接画上 Surface）
            WallSwitchService.notifyWallpaperChanged();
            applied = true;
            if (lockFollowsHome(ctx)) {
                applied = syncLockToHome(ctx);
            }
        } else {
            // 锁屏：引擎管不到，只能走这一条静态调用（由 TakeoverManager 统一设置并记下 id）
            applied = TakeoverManager.setLockFromFile(ctx,
                    WallpaperStore.getFullFile(ctx, wallpaperId), wallpaperId) != 0;
            lastError = applied ? null : "not_applied";
        }
        // 成功后刷新小组件缩略图与常驻通知。v3.81 起只有一条通知，但桌面与锁屏切完都得刷它
        //（以前只在 forHome 时刷，那时锁屏根本没有对应的状态可显示）
        if (applied) {
            // 详细信息里的「上屏次数 / 最近一次上屏」：v3.202 起切图当场现算停留 ——
            // 被切走的那张满 5 分钟就立刻记一笔（时间戳写它的上屏时刻），新图从现在起算；
            // 分叉不是一次新的上屏（屏上还是同一张），只把在屏 id 换成新条目，停留连续
            if (countShown) {
                WallpaperStats.settleShown(ctx, forHome, outgoing);
                WallpaperStats.noteShownStart(ctx, wallpaperId, forHome);
            } else {
                WallpaperStats.continueShown(ctx, wallpaperId, forHome);
            }
            WidgetProvider.updateWidget(ctx);
            StatusNotifier.update(ctx);
        }
        return applied;
    }

    /** 读取某库某范围的当前壁纸 id：无记录返回 null。 */
    public static String getCurrent(Context ctx, String libId, boolean forHome) {
        String base = progressBase(libId, forHome);
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(base + "_current", null);
    }

    /**
     * 这张成品图正被哪几处用着（重编与彻底删除那道闸门的判据），返回「桌面、锁屏、一键设置」
     * 这样的命中清单；没被用着返回 null。
     *
     * <p><b>上界是三张</b>：一面只有一个当值的库，所以「桌面」一张、「锁屏」一张、「一键设置」一张，
     * 三者可以是同一张。判据只看<b>占着那面的那个库</b>（{@code slotLibId}）的当前指针 ——
     * 不能扫所有库：每个库都留着自己的 {@code _current}（换库时刻意不清，为的是切回去能接着放），
     * 扫全部就等于把「早就下屏的旧账」也算成在用，拦住的张数会变成 2×库数 + 1 且只增不减。
     *
     * <p>仍按<b>账上</b>当值判，不按「此刻屏上是不是它」：接管关着时槽位库照样有值、照样拦。
     * 按屏判会放行，改完下次开接管就冒出一张被悄悄动过的图，那种现场比多拦一次难查得多。
     *
     * <p>「一键设置」钉着的那张也算在用：它此刻不一定在屏上，但通知上那颗开关按下去上屏的就是它。
     *
     * <p>清单只报面、不报库名 —— 这条只是告知拦住的原因，不替他做决定，写长了反而读不动。
     */
    public static String inUseWhere(Context ctx, String wallpaperId) {
        if (wallpaperId == null || wallpaperId.isEmpty()) {
            return null;
        }
        boolean home = isSlotCurrent(ctx, true, wallpaperId);
        boolean lock = lockFollowsHome(ctx) ? home : isSlotCurrent(ctx, false, wallpaperId);
        boolean pinned = wallpaperId.equals(PinnedWallpaper.wallpaperId(ctx));
        if (!home && !lock && !pinned) {
            return null;
        }
        StringBuilder where = new StringBuilder();
        if (home) {
            where.append(ctx.getString(R.string.in_use_home));
        }
        if (lock) {
            if (where.length() > 0) {
                where.append("、");
            }
            where.append(ctx.getString(R.string.in_use_lock));
        }
        if (pinned) {
            if (where.length() > 0) {
                where.append("、");
            }
            where.append(ctx.getString(R.string.in_use_pinned));
        }
        return where.toString();
    }

    /**
     * 这一面<b>当值的库</b>（槽位库）的当前指针是不是这张。槽是空的、或槽指向的库已经被删，
     * 都不算 —— 那一面根本没在用任何一张成品图，拦不住也不该拦。
     */
    private static boolean isSlotCurrent(Context ctx, boolean forHome, String wallpaperId) {
        String slotLib = LibraryStore.slotLibId(ctx, forHome);
        // 这一面没排库：根本没在显示谁的成品图
        if (slotLib == null || slotLib.isEmpty()) {
            return false;
        }
        // 先比指针（读一个 prefs 键），命中才去核库还在不在（那要整份 libraries.json 过一遍）
        if (!wallpaperId.equals(getCurrent(ctx, slotLib, forHome))) {
            return false;
        }
        // 库已经不在时它的 _current 还是旧值（删库清的是归属与文件，不是库级进度那套账）
        return LibraryStore.get(ctx, slotLib) != null;
    }

    /**
     * 重编分叉（一张挂几个库时走「只改这个库」）之后，把<b>这个库</b>里指向原来那张的当前指针
     * 换成新造的那条，并按新那条的文件重新上屏。逐范围各判一次：一张可以同时占着桌面和锁屏两面。
     *
     * <p>为什么不能借 {@link #reapplyIfCurrent}：它按「文件还在不在」判删除，而原来那张的文件还在盘上
     * （别的库还在用），于是它只会拿旧字节再上屏一次，指针也仍停在旧条目上；
     * 也不能用 {@code next}：那等于替他换了一张他没选的图。
     */
    public static void retargetCurrent(Context ctx, String libId, String fromId, String toId) {
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        for (boolean forHome : new boolean[]{true, false}) {
            if (!forHome && lockFollowsHome(ctx)) {
                continue;
            }
            String base = progressBase(libId, forHome);
            String current = prefs.getString(base + "_current", null);
            if (current == null || !current.equals(fromId)) {
                continue;
            }
            if (LibraryStore.ownsScope(ctx, libId, forHome) && TakeoverManager.isEnabled(ctx)) {
                // 这一面正显示着它：换指针 + 按新那条上图（applyById 里带着刷小组件与通知）。
                // 分叉不是一次新的上屏（屏上还是同一张，只换了取景），不计入上屏次数
                applyById(ctx, libId, toId, forHome, false);
            } else {
                // 这一面本来没在它上面（没占槽位或接管关着）：只把账改对，不上屏
                prefs.edit().putString(base + "_current", toId).apply();
            }
        }
    }

    /**
     * 覆盖/删除某张壁纸后，把改动推上屏（v3.14）：该图若是某范围（桌面/锁屏）的当前壁纸——
     * 覆盖：指针不变，按新文件内容重新上屏（桌面通知引擎重绘，锁屏重新写一次静态存档）；
     * 删除：清掉指向它的指针，再推进到库里下一张。
     * 该库未启用 / 不覆盖该范围 / 接管总开关关着时只清指针、不上屏（那时它本来也不在屏上）。
     * 锁屏路径涉及解码与系统调用，调用方放后台线程。
     *
     * <p>v3.184：「全部壁纸」也有自己的一套指针（{@code p___all___*}），而调用方只知道这张属于哪个真库；
     * 所以这里顺带把「全部壁纸」那套也查一遍 —— 否则一面挂着全局播放时，重编/删掉当前这张不会跟着上屏。
     */
    public static void reapplyIfCurrent(Context ctx, String libId, String wallpaperId) {
        reapplyOne(ctx, libId, wallpaperId, false);
        if (!LibraryStore.isAll(libId)) {
            reapplyOne(ctx, LibraryStore.ALL_ID, wallpaperId, false);
        }
        // 覆盖路径不走 applyById（指针没动），通知里的大图标/标题要单独刷一次；
        // 小组件同样要跟一遍 —— 控制台小组件会显示当前这张，覆盖后指针没动、原先没人叫它刷新，
        // 格子里就会停在覆盖前的旧图（1×1 那格只有个固定图标，所以这条缺口一直没显形）
        StatusNotifier.update(ctx);
        WidgetProvider.updateWidget(ctx);
    }

    /**
     * 条目被移入最近删除 / 移出库后，明知道它已不在该库（文件还在盘上）：
     * 按「已删除」处理 —— 清指针并在屏时推进到下一张。同时核对「全部壁纸」与「收藏」虚拟库的指针。
     */
    public static void reapplyIfRemoved(Context ctx, String libId, String wallpaperId) {
        // 调用方指定的库确定已移除这张：强制按删除处理该库指针
        reapplyOne(ctx, libId, wallpaperId, true);
        if (!LibraryStore.isAll(libId)) {
            WallpaperStore.Item item = WallpaperStore.get(ctx, wallpaperId);
            boolean inAll = false;
            if (item != null && !item.isTrashed()) {
                for (String owner : item.libIds) {
                    if (!LibraryStore.isVirtual(owner) && LibraryStore.get(ctx, owner) != null) {
                        inAll = true;
                        break;
                    }
                }
            }
            if (!inAll) {
                reapplyOne(ctx, LibraryStore.ALL_ID, wallpaperId, true);
            }
            boolean inFav = item != null && item.favorite && !item.isTrashed();
            if (!inFav) {
                reapplyOne(ctx, LibraryStore.FAVORITE_ID, wallpaperId, true);
            }
        }
        StatusNotifier.update(ctx);
        WidgetProvider.updateWidget(ctx);
    }

    /**
     * 删库（或在线壁纸库淘汰旧图）之后，「全部壁纸」的当前指针可能指着一张已经彻底没了的图：
     * 真库删掉时它自己的指针随库一起清，但全局那套不归任何一个真库管。逐面查一遍，文件没了就按删除处理
     * （清指针 + 在屏的推进到下一张）。有系统调用，调用方放后台线程。
     */
    public static void repairAllPointers(Context ctx) {
        for (boolean forHome : new boolean[]{true, false}) {
            for (String libId : new String[]{LibraryStore.ALL_ID, LibraryStore.FAVORITE_ID}) {
                String current = getCurrent(ctx, libId, forHome);
                if (current == null) {
                    continue;
                }
                File full = WallpaperStore.getFullFile(ctx, current);
                boolean present = false;
                if (full != null && full.exists()) {
                    for (WallpaperStore.Item item : WallpaperStore.loadByLib(ctx, libId)) {
                        if (item.id.equals(current)) {
                            present = true;
                            break;
                        }
                    }
                }
                if (!present) {
                    reapplyOne(ctx, libId, current, true);
                }
            }
        }
    }

    private static void reapplyOne(Context ctx, String libId, String wallpaperId, boolean forceRemoved) {
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        for (boolean forHome : new boolean[]{true, false}) {
            if (!forHome && lockFollowsHome(ctx)) {
                continue;
            }
            String current = getCurrent(ctx, libId, forHome);
            if (current == null || !current.equals(wallpaperId)) {
                continue;
            }
            File full = WallpaperStore.getFullFile(ctx, wallpaperId);
            boolean deleted = forceRemoved || full == null || !full.exists();
            boolean onScreen = TakeoverManager.isEnabled(ctx)
                    && LibraryStore.ownsScope(ctx, libId, forHome);
            if (deleted) {
                // 指针不能指向已删的图；还在屏上则推进到下一张（候选集已不含它）
                prefs.edit().remove(progressBase(libId, forHome) + "_current").apply();
                // 真的推进上屏了一张，就等于替用户切了一次：这一轮的定时从此刻重新起算
                if (onScreen && next(ctx, libId, forHome)) {
                    TimerScheduler.restartScope(ctx, forHome);
                }
            } else if (onScreen) {
                // 覆盖：指针不变，按新文件内容重新上屏
                if (forHome) {
                    if (WallSwitchService.isActive(ctx)) {
                        // 引擎每次绘制都重新解码文件，通知即可
                        WallSwitchService.notifyWallpaperChanged();
                        if (lockFollowsHome(ctx)) {
                            syncLockToHome(ctx);
                        }
                    }
                } else {
                    // 系统里存的是那次写进去的字节副本，改文件不会自己跟上，必须重设一次
                    TakeoverManager.setLockFromFile(ctx, full, wallpaperId);
                }
            }
        }
    }

    /** 清除某库的切换进度（删除库时调用）。 */
    public static void clearProgress(Context ctx, String libId) {
        SharedPreferences.Editor editor = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit();
        for (boolean forHome : new boolean[]{true, false}) {
            String base = progressBase(libId, forHome);
            editor.remove(base + "_seq");
            editor.remove(base + "_pool");
            editor.remove(base + "_hist");
            editor.remove(base + "_current");
        }
        editor.apply();
    }

    /**
     * 读某库某范围的进度四件套（「一键设置」的撤回用）。键名与类型只有这里认，
     * 快照的存放与序列化在 {@link PinnedWallpaper}，两边不重复定义同一套键。
     *
     * <p>没记录的键交回 {@link JSONObject#NULL} 而不是省略：撤回要分得清「这面本来没指针」和
     * 「这面本来有、现在该把指针抹掉」，两种都得原样退回去。
     */
    public static JSONObject captureProgress(Context ctx, String libId, boolean forHome) {
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String base = progressBase(libId, forHome);
        JSONObject state = new JSONObject();
        try {
            state.put("current", progressValue(prefs, base + "_current"));
            state.put("seq", progressValue(prefs, base + "_seq"));
            state.put("pool", progressValue(prefs, base + "_pool"));
            state.put("hist", progressValue(prefs, base + "_hist"));
        } catch (JSONException ignored) {
        }
        return state;
    }

    /** 把 {@link #captureProgress} 那四样按原样写回；缺键（或值为 NULL）一律删键，不留空串。 */
    public static void restoreProgress(Context ctx, String libId, boolean forHome, JSONObject state) {
        if (state == null) {
            return;
        }
        String base = progressBase(libId, forHome);
        SharedPreferences.Editor editor =
                ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit();
        restoreString(editor, base + "_current", state, "current");
        restoreString(editor, base + "_pool", state, "pool");
        restoreString(editor, base + "_hist", state, "hist");
        // seq 是 int 键：按字符串回写会把它变成 getInt 读不出来的类型，所以单独一支
        if (state.isNull("seq")) {
            editor.remove(base + "_seq");
        } else {
            try {
                editor.putInt(base + "_seq", Integer.parseInt(state.getString("seq")));
            } catch (Exception ignored) {
                editor.remove(base + "_seq");
            }
        }
        editor.apply();
    }

    /** 某个进度键的现值字符串；没记录返回 {@link JSONObject#NULL}。 */
    private static Object progressValue(SharedPreferences prefs, String key) {
        Object raw = prefs.getAll().get(key);
        return raw == null ? JSONObject.NULL : raw.toString();
    }

    private static void restoreString(SharedPreferences.Editor editor, String prefKey,
                                      JSONObject state, String jsonKey) {
        if (state.isNull(jsonKey)) {
            editor.remove(prefKey);
        } else {
            editor.putString(prefKey, state.optString(jsonKey));
        }
    }

    /** 在候选集里找 id 的下标，找不到返回 -1。 */
    private static int findByIndex(List<WallpaperStore.Item> candidates, String id) {
        for (int i = 0; i < candidates.size(); i++) {
            if (candidates.get(i).id.equals(id)) {
                return i;
            }
        }
        return -1;
    }

    /** 顺序模式：取 (seq+1) % size 的图并写回 seq，返回下一张 id。 */
    private static String pickOrder(SharedPreferences prefs, String base,
                                    List<WallpaperStore.Item> candidates) {
        int seq = prefs.getInt(base + "_seq", -1);
        int nextIndex = (seq + 1) % candidates.size();
        prefs.edit().putInt(base + "_seq", nextIndex).apply();
        return candidates.get(nextIndex).id;
    }

    /**
     * 随机模式（v3.188 起每次现抽，不再洗牌一轮）：按权重从候选里抽一张，收藏的权重是
     * {@link #FAVORITE_WEIGHT}、普通的是 1；只排除正在显示的那张（候选只剩它一张时照样返回它）。
     * 不保证一轮内每张都轮到 —— 这是用户选的取舍，换来的是收藏能明显多出现。
     * 纯函数，不读写任何进度，单测直接喂 {@link Random}。
     */
    static String pickRandom(List<WallpaperStore.Item> candidates, String currentId, Random random) {
        if (candidates.isEmpty()) {
            return null;
        }
        int total = 0;
        for (WallpaperStore.Item item : candidates) {
            if (candidates.size() > 1 && item.id.equals(currentId)) {
                continue;
            }
            total += weightOf(item);
        }
        if (total <= 0) {
            return candidates.get(0).id;
        }
        int roll = random.nextInt(total);
        for (WallpaperStore.Item item : candidates) {
            if (candidates.size() > 1 && item.id.equals(currentId)) {
                continue;
            }
            roll -= weightOf(item);
            if (roll < 0) {
                return item.id;
            }
        }
        return candidates.get(candidates.size() - 1).id;
    }

    static int weightOf(WallpaperStore.Item item) {
        return item.favorite ? FAVORITE_WEIGHT : 1;
    }


    /** 把内部错误码转成可读文案（定时状态行与手动/小组件切换失败提示共用）。 */
    public static String errorText(Context ctx, String code) {
        if (code == null || "failed".equals(code)) {
            return ctx.getString(R.string.status_failed_unknown);
        }
        if ("engine_inactive".equals(code)) {
            return ctx.getString(R.string.status_engine_inactive);
        }
        if ("decode_failed".equals(code)) {
            return ctx.getString(R.string.status_decode_failed);
        }
        if ("not_applied".equals(code)) {
            return ctx.getString(R.string.status_not_applied);
        }
        if ("lock_sync_failed".equals(code)) {
            return ctx.getString(R.string.status_lock_sync_failed);
        }
        if ("lock_follows_home".equals(code)) {
            return ctx.getString(R.string.status_lock_follows_home);
        }
        if ("takeover_off".equals(code)) {
            return ctx.getString(R.string.status_takeover_off);
        }
        if ("night_filtered".equals(code)) {
            return ctx.getString(R.string.status_night_filtered);
        }
        // 异常类名等原始信息直接透出，便于定位
        return code;
    }

    /** 解码壁纸并做单张缓存（超采样防 OOM，复用存储层实现）。 */
    private static Bitmap loadBitmap(Context context, File file) {
        String name = file.getName();
        if (name.equals(cachedName) && cachedBitmap != null && !cachedBitmap.isRecycled()) {
            return cachedBitmap;
        }
        Bitmap bitmap = WallpaperStore.decodeBounded(file, WallpaperStore.maxWallpaperDim(context));
        if (bitmap != null) {
            cachedName = name;
            cachedBitmap = bitmap;
        }
        return bitmap;
    }

    // ==================== 夜间过滤（v3.152） ====================

    /** 夜间过滤开关（默认关）。 */
    public static boolean nightFilterEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_NIGHT_ENABLED, false);
    }

    public static void setNightFilterEnabled(Context ctx, boolean enabled) {
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_NIGHT_ENABLED, enabled).apply();
    }

    /** 夜间时段起点（一天内分钟数，默认 22:00）。 */
    public static int nightStartMinutes(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(KEY_NIGHT_START, DEFAULT_NIGHT_START);
    }

    /** 夜间时段终点（一天内分钟数，默认 07:00）。 */
    public static int nightEndMinutes(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(KEY_NIGHT_END, DEFAULT_NIGHT_END);
    }

    public static void setNightPeriod(Context ctx, int startMinutes, int endMinutes) {
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putInt(KEY_NIGHT_START, startMinutes)
                .putInt(KEY_NIGHT_END, endMinutes)
                .apply();
    }

    /** 现在是否处于夜间过滤时段（开关关着恒为 false；起=止视为关闭，免得误配成全天过滤）。 */
    public static boolean isNightNow(Context ctx) {
        if (!nightFilterEnabled(ctx)) {
            return false;
        }
        int start = nightStartMinutes(ctx);
        int end = nightEndMinutes(ctx);
        if (start == end) {
            return false;
        }
        java.util.Calendar c = java.util.Calendar.getInstance();
        int now = c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE);
        // 起 < 止：白天内的区间（如 12:00~14:00）；起 > 止：跨午夜（如 22:00~07:00）
        return start < end ? (now >= start && now < end) : (now >= start || now < end);
    }

    /**
     * 夜间候选过滤：手动「夜间禁用」的一律跳过；亮度未知的现场补算（解缩略图，只在第一次发生），
     * 补出来是亮图（≥阈值）的跳过，未知的放行（宁可显示一张偏亮的，也不能因为缺缩略图整库停摆）。
     */
    private static List<WallpaperStore.Item> nightFilter(Context ctx,
                                                         List<WallpaperStore.Item> candidates) {
        boolean probed = false;
        List<WallpaperStore.Item> kept = new ArrayList<>();
        for (WallpaperStore.Item item : candidates) {
            if (item.nightOff) {
                continue;
            }
            if (item.bright < 0) {
                WallpaperStore.probeBrightness(ctx, item);
                probed = true;
            }
            if (item.bright >= NIGHT_BRIGHT_THRESHOLD) {
                continue;
            }
            kept.add(item);
        }
        if (probed) {
            WallpaperStore.persistBrightness(ctx);
        }
        return kept;
    }

    // ==================== 回桌面切换（v3.152） ====================

    /** 回桌面切换的最小间隔（分钟，默认 2）：防连着进出桌面狂切。 */
    public static int returnMinGapMinutes(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(KEY_RETURN_MIN_GAP, DEFAULT_RETURN_MIN_GAP);
    }

    public static void setReturnMinGapMinutes(Context ctx, int minutes) {
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putInt(KEY_RETURN_MIN_GAP, Math.max(0, minutes)).apply();
    }

    /** 上次回桌面切换的时刻（状态行显示用），没有过返回 0。 */
    public static long lastReturnSwitch(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getLong(KEY_LAST_RETURN_SWITCH, 0L);
    }

    /**
     * 「回桌面时切换」的唯一入口（引擎 onVisibilityChanged(true) 调来，后台线程）。
     * 节流两道：最小间隔（默认 2 分钟）+ 进程起来后的第一次可见只落账不切
     * （激活壁纸/进程重建后的那次可见不该当场换图，之后每次回桌面才算数）。
     * 夜间过滤在 {@link #next} 内部同样生效；被滤空时静默不切、不记日志（回桌面太频繁，记了是噪音）。
     */
    public static boolean switchOnHomeReturn(Context ctx) {
        String libId = LibraryStore.slotLibId(ctx, true);
        if (libId == null || libId.isEmpty() || LibraryStore.slotPaused(ctx, true)
                || !TakeoverManager.isEnabled(ctx)) {
            return false;
        }
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        long last = prefs.getLong(KEY_LAST_RETURN_SWITCH, 0L);
        if (last == 0L) {
            prefs.edit().putLong(KEY_LAST_RETURN_SWITCH, now).apply();
            return false;
        }
        if (now - last < returnMinGapMinutes(ctx) * 60_000L) {
            return false;
        }
        // 先落账再切：引擎可见回调可能连着来，挡住并发的第二次
        prefs.edit().putLong(KEY_LAST_RETURN_SWITCH, now).apply();
        boolean ok = nextAuto(ctx, libId, true);
        if (ok) {
            // 与定时切换同一口径记日志（无承诺触发时刻，传 -1 只写「距上张走了多少分」）
            LibraryStore.Library lib = LibraryStore.slotLib(ctx, true);
            String logLibId = lib == null ? libId : lib.id;
            String detail = ctx.getString(R.string.log_detail_scope,
                    ctx.getString(R.string.scope_home), lib == null || lib.name == null ? "" : lib.name);
            SwitchLog.recordAuto(ctx, true, detail, -1L, getCurrent(ctx, logLibId, true), logLibId);
        }
        return ok;
    }

    // ==================== 事件档的最小间隔（两面各一份） ====================

    /** 该面事件档的最小间隔（分钟）：桌面 = 回桌面间隔（默认 2），锁屏 = 灭屏间隔（默认 0）。 */
    public static int eventMinGapMinutes(Context ctx, boolean forHome) {
        return forHome ? returnMinGapMinutes(ctx)
                : ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .getInt(KEY_SCREEN_OFF_MIN_GAP, DEFAULT_SCREEN_OFF_MIN_GAP);
    }

    public static void setEventMinGapMinutes(Context ctx, boolean forHome, int minutes) {
        if (forHome) {
            setReturnMinGapMinutes(ctx, minutes);
            return;
        }
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putInt(KEY_SCREEN_OFF_MIN_GAP, Math.max(0, minutes)).apply();
    }

    /** 该面上次由事件档换图的时刻（状态行显示用），没有过返回 0。 */
    public static long lastEventSwitch(Context ctx, boolean forHome) {
        return forHome ? lastReturnSwitch(ctx)
                : ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .getLong(KEY_LAST_SCREEN_OFF_SWITCH, 0L);
    }

    // ==================== 灭屏切换锁屏（v3.170） ====================

    /**
     * 「灭屏时给锁屏换一张」的唯一入口（{@link ScreenOffTrigger} 收到灭屏广播后调来，后台线程）。
     * 灭屏那一刻写进系统锁屏存档，下次亮屏看到的就是新图（真机探针：写入 70~330ms，亮屏前全部写完）。
     * 节流只有最小间隔一道（从上一次灭屏换图起算，默认 0 = 每次都换）；
     * 通话中的熄屏（贴脸）由调用方先挡掉。夜间过滤在 {@link #next} 内部同样生效，被滤空时静默不切。
     */
    public static boolean switchOnScreenOff(Context ctx) {
        if (lockFollowsHome(ctx)) {
            return false;
        }
        String libId = LibraryStore.slotLibId(ctx, false);
        if (libId == null || libId.isEmpty() || LibraryStore.slotPaused(ctx, false)
                || !TakeoverManager.isEnabled(ctx)) {
            return false;
        }
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        long last = prefs.getLong(KEY_LAST_SCREEN_OFF_SWITCH, 0L);
        if (last > 0L && now - last < eventMinGapMinutes(ctx, false) * 60_000L) {
            return false;
        }
        boolean ok = nextAuto(ctx, libId, false);
        if (ok) {
            prefs.edit().putLong(KEY_LAST_SCREEN_OFF_SWITCH, now).apply();
            LibraryStore.Library lib = LibraryStore.slotLib(ctx, false);
            String logLibId = lib == null ? libId : lib.id;
            String detail = ctx.getString(R.string.log_detail_scope,
                    ctx.getString(R.string.scope_lock), lib == null || lib.name == null ? "" : lib.name);
            SwitchLog.recordAuto(ctx, false, detail, -1L, getCurrent(ctx, logLibId, false), logLibId);
        }
        return ok;
    }
}
