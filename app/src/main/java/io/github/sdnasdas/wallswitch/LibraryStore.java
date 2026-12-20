package io.github.sdnasdas.wallswitch;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 壁纸库管理：每个库包含多张壁纸与名称。
 * v3.60 起「谁负责哪个范围」从库属性改为两个**范围槽位**（桌面/锁屏各一）：
 * 槽位记录占位库 id、切换模式与切换间隔，存在 prefs（键见 slotKey），
 * 槽位为空 = 该范围不切换。同一库可同时占两个槽（两范围各自推进进度）。
 * 库对象上的 home/lock/enabled/mode/intervalSeconds 为遗留字段：仅做 JSON 往返
 * 与一次性迁移取值，界面不再提供入口、逻辑不再读取（保证可回滚降级）。
 * 存储：filesDir/libraries.json，元素字段 {"id","name","home","lock","enabled","interval_seconds","mode"}
 * 外加可选的 "cover"（v3.134：用户在单张详情里指定的库封面那张壁纸 id；缺省/空 = 自动挑）。
 * 备份包整份拷 libraries.json 字节，所以封面随备份走，还原不用另做处理。
 * 切换进度按库隔离，键名约定见 Switcher.progressBase。
 */
public class LibraryStore {

    // 库元数据文件名
    private static final String LIBS_FILE = "libraries.json";
    // SharedPreferences 文件名
    private static final String PREFS_NAME = "settings";
    // 旧版数据迁移标记
    private static final String KEY_MIGRATED = "lib_migrated_v2";
    // 范围槽位化迁移标记（老 enabled+范围 → 槽位，一次性）
    private static final String KEY_SCOPE_MIGRATED = "scope_slots_v359";
    // 当前选中库 id 的 key
    public static final String KEY_CURRENT_LIB = "current_lib";
    // 控制台小组件当前操控哪一面（缺省 = 桌面）。纯显示态：翻档不碰槽位、不碰定时、不上屏
    private static final String KEY_WIDGET_SCOPE_HOME = "widget_scope_home";
    // 锁屏是否跟随桌面（PRO 可手动切换；免费态强制为 true，但不改写这份偏好）
    private static final String KEY_LOCK_FOLLOW_HOME = "slot_lock_follow_home";
    // 切换模式取值
    public static final String MODE_ORDER = "order";
    public static final String MODE_RANDOM = "random";
    // 触发方式取值：定时（两面通用）/ 回桌面（桌面专属，v3.152）/ 灭屏（锁屏专属，v3.170）
    public static final String TRIGGER_TIMER = "timer";
    public static final String TRIGGER_RETURN = "return";
    public static final String TRIGGER_SCREEN_OFF = "screen_off";
    // 默认切换间隔（秒）
    public static final int DEFAULT_INTERVAL_SECONDS = 1800;
    // 「每日一切」的默认时刻（当天分钟数，0 = 00:00）
    public static final int DEFAULT_DAILY_MINUTE = 0;
    // 最短切换间隔（秒）：WorkManager 省电方案的系统下限为 15 分钟
    public static final int MIN_INTERVAL_SECONDS = 15 * 60;
    /**
     * 虚拟库「全部壁纸」的 id（v3.184 全局播放）：不进 libraries.json、不在图库里显示，
     * 只出现在两面的选库列表里。{@link #get} 认它并现造一个库对象，
     * {@link WallpaperStore#loadByLib} 认它并返回「按库顺序拼接、去重」的全部壁纸 ——
     * 于是切换 / 上一张 / 设为桌面 / 当值闸门这些按库 id 走的链路一条都不用分叉。
     * 进度照常记在 {@code p___all___h_*} 名下，与各个真库的进度互不影响。
     */
    public static final String ALL_ID = "__all__";
    /** 虚拟库「收藏」的 id：虚拟视图，不写进 libraries.json，也不写进条目的 libIds。 */
    public static final String FAVORITE_ID = "__favorite__";
    /** 虚拟库「最近删除」的特殊归属：条目 libIds 变成它，文件仍在原目录。 */
    public static final String TRASH_ID = "__trash__";
    // 收藏虚拟库的封面 / 在库列表里的位置（虚拟库不写进 libraries.json，偏好放 settings）
    private static final String KEY_FAV_COVER = "favorite_cover";
    private static final String KEY_FAV_POSITION = "favorite_lib_position";

    /** 壁纸库元数据。 */
    public static class Library {
        public String id;
        public String name;
        /** 用户指定的封面壁纸 id；null = 自动（在屏那张优先，其次库内第一张）。读时要验它还在库里。 */
        public String cover;
        // ===== 以下为遗留字段（见类注释），只为 JSON 往返保留 =====
        public boolean home;
        public boolean lock;
        public boolean enabled;
        public int intervalSeconds;
        public String mode;
    }

    /** 读取库列表；文件不存在时创建默认库（双范围、启用），并迁移旧版单库数据。 */
    public static List<Library> load(Context ctx) {
        List<Library> libs = new ArrayList<>();
        File file = new File(ctx.getFilesDir(), LIBS_FILE);
        if (file.exists()) {
            JSONArray arr;
            try {
                arr = MetaFiles.readJson(ctx, LIBS_FILE, Files.readAllBytes(file.toPath()));
            } catch (Exception | OutOfMemoryError ignored) {
                arr = new JSONArray();
            }
            boolean retiredSubscriptions = false;
            for (int i = 0; i < arr.length(); i++) {
                try {
                    JSONObject o = arr.getJSONObject(i);
                    retiredSubscriptions |= o.has("online");
                    Library lib = new Library();
                    lib.id = o.getString("id");
                    lib.name = o.optString("name", "库");
                    lib.home = o.optBoolean("home", true);
                    lib.lock = o.optBoolean("lock", false);
                    lib.enabled = o.optBoolean("enabled", false);
                    lib.intervalSeconds = o.optInt("interval_seconds", DEFAULT_INTERVAL_SECONDS);
                    lib.mode = o.optString("mode", MODE_ORDER);
                    String cover = o.optString("cover", "");
                    lib.cover = cover.isEmpty() ? null : cover;
                    libs.add(lib);
                } catch (Exception ignored) {
                    // 单条缺 id 属于历史脏数据，跳过该条，不影响其余库
                }
            }
            if (retiredSubscriptions) {
                // 只撤订阅标记，库 id、图片归属和切换指针保持原样。
                saveList(ctx, libs);
            }
            migrateSlotsIfNeeded(ctx, libs);
            return libs;
        }
        // 首次运行：创建默认库并迁移旧版数据
        Library def = new Library();
        def.id = UUID.randomUUID().toString();
        def.name = "默认库";
        def.home = true;
        def.lock = true;
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        def.enabled = prefs.getBoolean("home_enabled", true) || prefs.getBoolean("lock_enabled", true);
        def.intervalSeconds = DEFAULT_INTERVAL_SECONDS;
        def.mode = prefs.getString("mode", MODE_ORDER);
        libs.add(def);
        saveList(ctx, libs);
        if (!prefs.getBoolean(KEY_MIGRATED, false)) {
            migrateProgress(prefs, def.id);
            WallpaperStore.migrateLegacyToLib(ctx, def.id);
            prefs.edit().putBoolean(KEY_MIGRATED, true).apply();
        }
        migrateSlotsIfNeeded(ctx, libs);
        return libs;
    }

    /** 把旧版全局进度键（home_seq 等）复制到默认库的按库进度键下。 */
    private static void migrateProgress(SharedPreferences prefs, String libId) {
        SharedPreferences.Editor editor = prefs.edit();
        String homeBase = Switcher.progressBase(libId, true);
        String lockBase = Switcher.progressBase(libId, false);
        if (prefs.contains("home_seq")) {
            editor.putInt(homeBase + "_seq", prefs.getInt("home_seq", -1));
        }
        if (prefs.contains("home_pool")) {
            editor.putString(homeBase + "_pool", prefs.getString("home_pool", "[]"));
        }
        if (prefs.contains("home_current")) {
            editor.putString(homeBase + "_current", prefs.getString("home_current", null));
        }
        if (prefs.contains("lock_seq")) {
            editor.putInt(lockBase + "_seq", prefs.getInt("lock_seq", -1));
        }
        if (prefs.contains("lock_pool")) {
            editor.putString(lockBase + "_pool", prefs.getString("lock_pool", "[]"));
        }
        if (prefs.contains("lock_current")) {
            editor.putString(lockBase + "_current", prefs.getString("lock_current", null));
        }
        editor.apply();
    }

    /**
     * 范围槽位化一次性迁移（v3.60）：槽位为空时按老「启用库 + 覆盖范围」填上，
     * 并把该库的模式/间隔抄进范围配置（体验无缝衔接）；
     * 顺带取消遗留的按库命名周期任务、按范围重新排定。
     */
    private static void migrateSlotsIfNeeded(Context ctx, List<Library> libs) {
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        if (prefs.getBoolean(KEY_SCOPE_MIGRATED, false)) {
            return;
        }
        SharedPreferences.Editor editor = prefs.edit();
        for (boolean forHome : new boolean[]{true, false}) {
            String key = slotKey(forHome);
            if (prefs.getString(key + "_lib", null) != null) {
                continue;
            }
            for (Library lib : libs) {
                if (lib.enabled && (forHome ? lib.home : lib.lock)) {
                    editor.putString(key + "_lib", lib.id);
                    editor.putString(key + "_mode",
                            MODE_RANDOM.equals(lib.mode) ? MODE_RANDOM : MODE_ORDER);
                    editor.putInt(key + "_interval", clampInterval(
                            lib.intervalSeconds > 0 ? lib.intervalSeconds : DEFAULT_INTERVAL_SECONDS));
                    break;
                }
            }
        }
        editor.putBoolean(KEY_SCOPE_MIGRATED, true).apply();
        for (Library lib : libs) {
            TimerScheduler.cancelLegacyLibWork(ctx, lib.id);
        }
        TimerScheduler.scheduleScope(ctx, true);
        TimerScheduler.scheduleScope(ctx, false);
    }

    /** 把库列表写回 libraries.json（原子写：临时文件刷盘后 rename，不再有半截状态）。 */
    public static void saveList(Context ctx, List<Library> libs) {
        try {
            JSONArray arr = new JSONArray();
            for (Library lib : libs) {
                JSONObject o = new JSONObject();
                o.put("id", lib.id);
                o.put("name", lib.name);
                o.put("home", lib.home);
                o.put("lock", lib.lock);
                o.put("enabled", lib.enabled);
                o.put("interval_seconds", lib.intervalSeconds);
                o.put("mode", lib.mode);
                if (lib.cover != null) {
                    o.put("cover", lib.cover);
                }
                arr.put(o);
            }
            MetaFiles.writeJson(ctx, LIBS_FILE, arr.toString());
        } catch (Exception ignored) {
        }
    }

    /** 按 id 顺序重排库列表（首页拖拽排序落位后调用）。从磁盘重读再排，避免用界面上的旧快照覆盖掉新状态。 */
    public static void reorder(Context ctx, List<String> idsInOrder) {
        if (idsInOrder == null) {
            return;
        }
        List<Library> libs = load(ctx);
        List<Library> result = new ArrayList<>();
        for (String id : idsInOrder) {
            for (Library lib : libs) {
                if (lib.id.equals(id) && !result.contains(lib)) {
                    result.add(lib);
                    break;
                }
            }
        }
        // 磁盘上新出现的库（理论上不该有）按原相对顺序排到末尾，保证不丢库
        for (Library lib : libs) {
            if (!result.contains(lib)) {
                result.add(lib);
            }
        }
        saveList(ctx, result);
    }

    /** 是不是虚拟库「全部壁纸」。 */
    public static boolean isAll(String libId) {
        return ALL_ID.equals(libId);
    }

    /** 是不是虚拟库「收藏」。 */
    public static boolean isFavorite(String libId) {
        return FAVORITE_ID.equals(libId);
    }

    /** 是不是虚拟库「最近删除」。 */
    public static boolean isTrash(String libId) {
        return TRASH_ID.equals(libId);
    }

    /** 是不是虚拟库（全部壁纸 / 收藏 / 最近删除）：不可改名、不可删、不写进 libraries.json。 */
    public static boolean isVirtual(String libId) {
        return isAll(libId) || isFavorite(libId) || isTrash(libId);
    }

    /** 收藏虚拟库在库列表里的位置：默认最前面（0 = 第一个真实库之前）。 */
    public static int favoritePosition(Context ctx) {
        return Math.max(0, ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(KEY_FAV_POSITION, 0));
    }

    /** 保存整理模式里拖出来的收藏位置（虚拟库不写 libraries.json）。 */
    public static void setFavoritePosition(Context ctx, int position) {
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putInt(KEY_FAV_POSITION, Math.max(0, position)).apply();
    }

    /** 现造「收藏」虚拟库对象（不落盘；改名、删库够不着它）。 */
    public static Library favoriteLibrary(Context ctx) {
        Library lib = new Library();
        lib.id = FAVORITE_ID;
        lib.name = ctx.getString(R.string.lib_favorite_name);
        lib.home = true;
        lib.intervalSeconds = DEFAULT_INTERVAL_SECONDS;
        lib.mode = MODE_ORDER;
        lib.cover = favoriteCoverId(ctx);
        return lib;
    }

    /** 现造「最近删除」虚拟库对象（不落盘；不需要封面）。 */
    public static Library trashLibrary(Context ctx) {
        Library lib = new Library();
        lib.id = TRASH_ID;
        lib.name = ctx.getString(R.string.lib_trash_name);
        lib.home = false;
        lib.intervalSeconds = DEFAULT_INTERVAL_SECONDS;
        lib.mode = MODE_ORDER;
        lib.cover = null;
        return lib;
    }

    /** 收藏虚拟库生效的指定封面：那张还在收藏里（非回收站、favorite==true）才算。 */
    public static String favoriteCoverId(Context ctx) {
        String id = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_FAV_COVER, "");
        if (id == null || id.isEmpty()) {
            return null;
        }
        WallpaperStore.Item item = WallpaperStore.get(ctx, id);
        return item != null && item.favorite && !item.isTrashed() ? id : null;
    }

    /** 现造「全部壁纸」这个库对象（不落盘；改名、删库、设封面这些入口都够不着它）。 */
    public static Library allLibrary(Context ctx) {
        Library lib = new Library();
        lib.id = ALL_ID;
        lib.name = ctx.getString(R.string.lib_all_name);
        lib.home = true;
        lib.intervalSeconds = DEFAULT_INTERVAL_SECONDS;
        lib.mode = MODE_ORDER;
        return lib;
    }

    /** 选库列表用：最前面是「全部壁纸」，其后「收藏」，其余照图库顺序。一个真库都没有时不放「全部壁纸」（没有可拼的）。 */
    public static List<Library> loadWithAll(Context ctx) {
        List<Library> libs = load(ctx);
        List<Library> result = new ArrayList<>();
        if (!libs.isEmpty()) {
            result.add(allLibrary(ctx));
        }
        result.add(favoriteLibrary(ctx));
        result.addAll(libs);
        return result;
    }

    /** 按 id 查找库，找不到返回 null。虚拟库（全部壁纸 / 收藏 / 最近删除）也认（现造一个）。 */
    public static Library get(Context ctx, String libId) {
        if (isAll(libId)) {
            return allLibrary(ctx);
        }
        if (isFavorite(libId)) {
            return favoriteLibrary(ctx);
        }
        if (isTrash(libId)) {
            return trashLibrary(ctx);
        }
        for (Library lib : load(ctx)) {
            if (lib.id.equals(libId)) {
                return lib;
            }
        }
        return null;
    }

    /** 新建库：名称留空时自动命名；不再带范围/启用属性。 */
    public static Library create(Context ctx, String name) {
        List<Library> libs = load(ctx);
        Library lib = new Library();
        lib.id = UUID.randomUUID().toString();
        lib.name = (name == null || name.trim().isEmpty()) ? ("库" + (libs.size() + 1)) : name.trim();
        lib.home = true;
        lib.lock = false;
        lib.enabled = false;
        lib.intervalSeconds = DEFAULT_INTERVAL_SECONDS;
        lib.mode = MODE_ORDER;
        libs.add(lib);
        saveList(ctx, libs);
        return lib;
    }

    /** 删除库：连同库内壁纸、切换进度一并清除；占了槽位的腾出槽位（内部会重排该范围定时）。 */
    public static void delete(Context ctx, String libId) {
        if (libId == null || isVirtual(libId)) {
            return;
        }
        List<Library> libs = load(ctx);
        List<Library> remain = new ArrayList<>();
        for (Library lib : libs) {
            if (!lib.id.equals(libId)) {
                remain.add(lib);
            }
        }
        saveList(ctx, remain);
        WallpaperStore.deleteByLib(ctx, libId);
        Switcher.clearProgress(ctx, libId);
        // 时段换库配置里引用这个库的条目一并剔除（两面都查），再各续一次边界任务
        LibScheduleStore.removeLib(ctx, libId);
        LibScheduler.reschedule(ctx, true);
        LibScheduler.reschedule(ctx, false);
        for (boolean forHome : new boolean[]{true, false}) {
            if (ownsScope(ctx, libId, forHome)) {
                setSlotLib(ctx, forHome, null);
            }
        }
        TimerScheduler.cancelLegacyLibWork(ctx, libId);
    }

    // ==================== 范围槽位（v3.60） ====================

    /** 槽位 prefs 键前缀：_lib 占位库、_mode 切换模式、_interval 切换间隔（秒）。
     *  包内共用（LibScheduleStore 的时段配置键也挂在同一前缀下，随槽位与备份包走）。 */
    static String slotKey(boolean forHome) {
        return forHome ? "slot_home" : "slot_lock";
    }

    /** 锁屏当前是否跟随桌面：免费态强制开启，PRO 态读取用户选择。 */
    public static boolean isLockFollowingHome(Context ctx) {
        return !ProGate.isPro(ctx)
                || ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .getBoolean(KEY_LOCK_FOLLOW_HOME, false);
    }

    /** 写锁屏跟随开关；免费态不允许关闭。调度与上屏由调用方随后统一应用。 */
    public static void setLockFollowingHome(Context ctx, boolean follow) {
        if (!ProGate.isPro(ctx) && !follow) {
            return;
        }
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_LOCK_FOLLOW_HOME, follow)
                .apply();
        if (follow) {
            // 锁屏跟随桌面后不再独立到期：残留的锁屏预约清掉，免得以后关掉跟随又冒出来
            NextSwitchQueue.clear(ctx, false);
        }
    }

    private static int clampInterval(int seconds) {
        return Math.max(MIN_INTERVAL_SECONDS, seconds);
    }

    /** 该范围槽位占位库 id；未设置返回 null（该范围不切换）。 */
    public static String slotLibId(Context ctx, boolean forHome) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(slotKey(forHome) + "_lib", null);
    }

    /** 该范围槽位的占位库（按 id 现查）；未设置或库已删返回 null。 */
    public static Library slotLib(Context ctx, boolean forHome) {
        String id = slotLibId(ctx, forHome);
        return id == null ? null : get(ctx, id);
    }

    /** 该库是否占着指定范围（所有切换链路的准入判断）。 */
    public static boolean ownsScope(Context ctx, String libId, boolean forHome) {
        String id = slotLibId(ctx, forHome);
        return id != null && id.equals(libId);
    }

    /** 该范围占位库的切换模式（未设置返回顺序）。 */
    public static String scopeMode(Context ctx, boolean forHome) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(slotKey(forHome) + "_mode", MODE_ORDER);
    }

    /**
     * 该面的触发方式：{@link #TRIGGER_TIMER}（默认）或该面专属的事件档
     * （桌面 = {@link #TRIGGER_RETURN}，锁屏 = {@link #TRIGGER_SCREEN_OFF}）。
     * 存的值不属于这一面（比如锁屏里存了 return）一律按定时处理。
     */
    public static String scopeTriggerMode(Context ctx, boolean forHome) {
        String stored = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(slotKey(forHome) + "_trigger", TRIGGER_TIMER);
        return eventTrigger(forHome).equals(stored) ? stored : TRIGGER_TIMER;
    }

    /** 这一面专属的事件触发档：桌面 = 回桌面，锁屏 = 灭屏。 */
    public static String eventTrigger(boolean forHome) {
        return forHome ? TRIGGER_RETURN : TRIGGER_SCREEN_OFF;
    }

    /** 该面是否由事件驱动（回桌面 / 灭屏）而不是定时：是的话没有周期任务、没有「下次几点」。 */
    public static boolean isEventTrigger(Context ctx, boolean forHome) {
        return !TRIGGER_TIMER.equals(scopeTriggerMode(ctx, forHome));
    }

    /** 触发方式的完整文案（卡片摘要、日志用）。 */
    public static int triggerLabelRes(String mode) {
        if (TRIGGER_RETURN.equals(mode)) {
            return R.string.trigger_mode_return;
        }
        if (TRIGGER_SCREEN_OFF.equals(mode)) {
            return R.string.trigger_mode_screen_off;
        }
        return R.string.trigger_mode_timer;
    }

    /**
     * 改该面的触发方式（定时 / 该面的事件档，二选一）：事件档 = 撤掉这一面的定时任务
     * （周期唤醒归零，桌面由引擎可见性回调驱动、锁屏由灭屏广播驱动）；
     * 定时 = 从这一刻重新起算一整轮（restartScope 口径，不写日志正文行）。
     * 槽位没库时只记偏好，不动调度。
     */
    public static void setScopeTriggerMode(Context ctx, boolean forHome, String mode) {
        String event = eventTrigger(forHome);
        String normalized = event.equals(mode) ? event : TRIGGER_TIMER;
        if (normalized.equals(scopeTriggerMode(ctx, forHome))) {
            return;
        }
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putString(slotKey(forHome) + "_trigger", normalized)
                .apply();
        if (slotLibId(ctx, forHome) != null) {
            if (event.equals(normalized)) {
                TimerScheduler.cancelScope(ctx, forHome);
            } else {
                TimerScheduler.restartScope(ctx, forHome, null);
            }
        }
        SwitchLog.recordTriggerChange(ctx, forHome, ctx.getString(triggerLabelRes(normalized)));
        WidgetProvider.updateWidget(ctx);
        StatusNotifier.update(ctx);
    }

    /** 改该范围的切换模式（顺序/随机）。模式不在重排指纹里，所以格子不动、下次触发时刻不变。 */
    public static void setScopeMode(Context ctx, boolean forHome, String mode) {
        String normalized = MODE_RANDOM.equals(mode) ? MODE_RANDOM : MODE_ORDER;
        if (normalized.equals(scopeMode(ctx, forHome))) {
            return;
        }
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putString(slotKey(forHome) + "_mode", normalized)
                .apply();
        SwitchLog.recordModeChange(ctx, forHome,
                ctx.getString(MODE_RANDOM.equals(normalized) ? R.string.mode_random : R.string.mode_order),
                TimerScheduler.scopeTrigger(ctx, forHome));
    }

    /**
     * 「每日一切」：定时档的另一种排法 —— 不按间隔，而是一天里固定一个时刻（分钟数 0~1439）换一张。
     * 与 {@link #scopeIntervalSeconds} 互斥，同一时刻只有一档生效（daily 为真时间隔不参与调度）；
     * 事件档（回桌面 / 灭屏）没有每日一顿，一律按「不是每日」处理。
     */
    public static boolean scopeDaily(Context ctx, boolean forHome) {
        return !isEventTrigger(ctx, forHome)
                && ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .getBoolean(slotKey(forHome) + "_daily", false);
    }

    /** 每日切换时刻（当天分钟数，0 = 00:00，默认 00:00）。 */
    public static int scopeDailyMinute(Context ctx, boolean forHome) {
        return clampMinuteOfDay(ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(slotKey(forHome) + "_daily_minute", DEFAULT_DAILY_MINUTE));
    }

    /** 当天分钟数夹到 0~1439（0 = 00:00，1439 = 23:59）。 */
    public static int clampMinuteOfDay(int minutes) {
        return Math.max(0, Math.min(24 * 60 - 1, minutes));
    }

    /**
     * 改该范围的「每日一切」：daily 决定换不换档，minute 是每天那一刻（当天分钟数）。
     * 有库就按新时刻重排这一面的定时（restartScope 会把下次触发时刻换到下一个 dailyTime）；
     * 没库只记偏好。值没变就什么都不做（不白重排一轮）。
     */
    public static void setScopeDaily(Context ctx, boolean forHome, boolean daily, int minute) {
        int clamped = clampMinuteOfDay(minute);
        boolean wasDaily = scopeDaily(ctx, forHome);
        if (daily == wasDaily && clamped == scopeDailyMinute(ctx, forHome)) {
            return;
        }
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putBoolean(slotKey(forHome) + "_daily", daily)
                .putInt(slotKey(forHome) + "_daily_minute", clamped)
                .apply();
        if (daily && !wasDaily) {
            // 刚切到这一档：今天这一刻可能早就过了，但「下一次」按配置应是下一个 dailyTime，
            // 所以把今天记成已换过 —— 免得一回到应用就被补切闸门当场换一张（与选中后所见不符）
            TimerScheduler.markDailyApplied(ctx, forHome);
        }
        String libId = slotLibId(ctx, forHome);
        if (libId == null || libId.isEmpty()) {
            TimerScheduler.scheduleScope(ctx, forHome);
            return;
        }
        TimerScheduler.restartScope(ctx, forHome, null);
    }

    /** 该范围占位库的切换间隔（秒，下限 15 分钟）。 */
    public static int scopeIntervalSeconds(Context ctx, boolean forHome) {
        return clampInterval(ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(slotKey(forHome) + "_interval", DEFAULT_INTERVAL_SECONDS));
    }

    /**
     * 改该范围的切换间隔（秒，下限 15 分钟），立即重排该范围定时。
     * 有库时按「从现在重新起算」处理：当场写 last_run / next_trigger 再强制 UPDATE。
     * 以前只排任务、把这本账留给随后那次异步的 WorkManager 查询去挪，查询一失败旧时刻就留在
     * 原地，下一次补切会照着它多切一张（刚改完间隔转眼又被切掉）。
     */
    public static void setScopeInterval(Context ctx, boolean forHome, int seconds) {
        int clamped = clampInterval(seconds);
        int oldSeconds = scopeIntervalSeconds(ctx, forHome);
        if (clamped == oldSeconds) {
            // 滚轮点了确定但没动值：不该白重排一轮，也不该在日志里插一条假标记
            return;
        }
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putInt(slotKey(forHome) + "_interval", clamped)
                .apply();
        String libId = slotLibId(ctx, forHome);
        if (libId == null || libId.isEmpty()) {
            TimerScheduler.scheduleScope(ctx, forHome);
            return;
        }
        long next = TimerScheduler.restartScope(ctx, forHome, null);
        SwitchLog.recordIntervalChange(ctx, forHome, oldSeconds, clamped, next);
    }

    /**
     * 该范围是否暂停自动切换：屏上这张停住，周期任务整个撤掉（暂停期间零唤醒）。
     * 只影响定时，不影响手动切换 —— 暂停中手动切一张 = 换一张继续停着。
     */
    public static boolean slotPaused(Context ctx, boolean forHome) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(slotKey(forHome) + "_paused", false);
    }

    /** 写暂停标记。撤任务/重新起算与日志都在 TimerScheduler.setPaused 里收口。 */
    public static void setSlotPaused(Context ctx, boolean forHome, boolean paused) {
        SharedPreferences.Editor editor = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit();
        if (paused) {
            editor.putBoolean(slotKey(forHome) + "_paused", true);
        } else {
            editor.remove(slotKey(forHome) + "_paused");
        }
        editor.apply();
    }

    /**
     * 控制台小组件当前操控哪一面（true = 桌面）。
     * 与槽位是两回事：这里只是那张卡的四格动作和缩略图"对着哪一面"，默认桌面（v3.92 之前只有桌面）。
     * 存在同一份 settings 里，所以它会跟着备份包一起走 —— 是个偏好，跟着回去正合适。
     *
     * <p><b>为什么不照常驻通知那颗角标的规矩</b>（{@code StatusNotifier.currentScope} 会自愈、
     * {@code toggleScope} 在另一面没库时拒绝翻）：通知上没有配库入口，翻不过去是"不做假动作"；
     * 而这一格翻过去正是为了用第三行的选库格给那一面配库 —— 一翻就弹回来，那面就永远配不上库了。
     * 所以这里既不自愈也不设闸：翻到哪面就是哪面，那面没库时上一张/下一张静默不动（与桌面档同口径）。
     *
     * <p>也刻意不与通知共用一个 key：那是两个独立界面，共号会变成"点通知上的角标顺手把小组件四格
     * 也翻了面"这种看不见的联动。两边各自显示自己的范围（通知那颗角标、小组件这一格），
     * 所以状态不一致是摆在明面上的，不是暗地里的。
     */
    public static boolean widgetScopeHome(Context ctx) {
        return Switcher.lockFollowsHome(ctx) || ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_WIDGET_SCOPE_HOME, true);
    }

    /** 翻面（只写这一个 key，刷小组件由调用方做）；免费态固定桌面但保留原偏好。 */
    public static void setWidgetScopeHome(Context ctx, boolean forHome) {
        if (!forHome && Switcher.lockFollowsHome(ctx)) {
            return;
        }
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_WIDGET_SCOPE_HOME, forHome).apply();
    }

    /**
     * 让某库占上该范围（libId 传 null/空 = 清空，该范围停止切换）。
     * 空槽首次占位时沿用该库的库级模式/间隔（老数据体验衔接）；换占时保留该范围已有配置。
     * 变更后重排该范围定时并刷新小组件/常驻通知。
     */
    public static void setSlotLib(Context ctx, boolean forHome, String libId) {
        setSlotLib(ctx, forHome, libId, true);
    }

    /**
     * 同上，logSwitch = false 时不记「换库」那一行日志。「一键设置」钉住时用：换库只是钉住的必经步骤
     * （引擎只画槽位库的那张），钉住自己会一面记一行「钉住」，再冒一行「换库」反而像用户手动换过库。
     */
    public static void setSlotLib(Context ctx, boolean forHome, String libId, boolean logSwitch) {
        String trimmed = libId == null ? "" : libId.trim();
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        // 桌面换库 = 桌面正在显示的那张会被换掉：先把亮度面板里没落盘的值写回原图并收掉面板
        if (forHome) {
            String currentSlot = prefs.getString(slotKey(forHome) + "_lib", "");
            if (!trimmed.equals(currentSlot)) {
                WallpaperBrightness.beforeHomeSwitch(ctx);
            }
        }
        SharedPreferences.Editor editor = prefs.edit();
        if (trimmed.isEmpty()) {
            editor.remove(slotKey(forHome) + "_lib");
        } else {
            boolean wasEmpty = prefs.getString(slotKey(forHome) + "_lib", null) == null;
            editor.putString(slotKey(forHome) + "_lib", trimmed);
            if (wasEmpty) {
                Library lib = get(ctx, trimmed);
                if (lib != null) {
                    editor.putString(slotKey(forHome) + "_mode",
                            MODE_RANDOM.equals(lib.mode) ? MODE_RANDOM : MODE_ORDER);
                    editor.putInt(slotKey(forHome) + "_interval", clampInterval(
                            lib.intervalSeconds > 0 ? lib.intervalSeconds : DEFAULT_INTERVAL_SECONDS));
                }
            }
        }
        editor.apply();
        // 两条分支各自的重排入口（cancelScope / restartScope）内部都会刷小组件与常驻通知，这里不再重复刷
        if (trimmed.isEmpty()) {
            TimerScheduler.cancelScope(ctx, forHome);
            // 这一面停用后没有「到期」可等：残留的下一张预约一并清掉
            NextSwitchQueue.clear(ctx, forHome);
            // 不再使用此面 = 时段换库配置一并清掉、边界任务撤掉（重排后要当新面配）
            editor.remove(slotKey(forHome) + "_lib_sched").apply();
            LibScheduler.cancel(ctx, forHome);
            SwitchLog.recordStopped(ctx, forHome);
            // 停了就没有"本轮计时"：抹掉日志的起算点，免得以后重新占库去跟几天前那条比间隔
            SwitchLog.resetAnchor(ctx, forHome);
        } else {
            // 显式换库后把本时段视为已处理：手动选择优先，下个边界再自动换。
            LibScheduler.markCurrentApplied(ctx, forHome);
            // 换库=该范围换了一张图（上屏由调用方的接管同步去做），所以按「重新起算」同一本账处理；
            // 这一刻新库的指针还没落地，日志里只标库名、不标壁纸标题
            long next = TimerScheduler.restartScope(ctx, forHome, null);
            if (logSwitch) {
                Library target = get(ctx, trimmed);
                SwitchLog.recordSwitchLib(ctx, forHome,
                        target == null ? "" : target.name, next);
            }
            // 首次占位 / 换库后把时段边界任务按新配置续上（没配时段时它自查撤掉）
            LibScheduler.reschedule(ctx, forHome);
        }
    }

    /**
     * 把某一面的槽位原样写回（「一键设置」的撤回用）：只写 prefs，不排程、不记日志、不刷界面。
     *
     * <p>为什么不能用 {@link #setSlotLib}：它末尾带着 restartScope 与一条「换库」标记行，撤回要的是
     * 「先把四样状态抹回原样，排程由调用方按快照自己决定」（暂停的面退回停住、在跑的面接着走剩下的倒计时），
     * 走 setSlotLib 会把刚退回去的图又重起一轮。libId 传 null = 那一面退回「不切换」的空槽。
     *
     * <p>间隔只在快照里存着非正数（老快照/手改过的 prefs）时不动现值，免得把 0 夹成下限 15 分钟。
     */
    public static void restoreSlot(Context ctx, boolean forHome, String libId, String mode,
                                  int intervalSeconds, boolean paused) {
        SharedPreferences.Editor editor =
                ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit();
        String key = slotKey(forHome);
        if (libId == null || libId.isEmpty()) {
            editor.remove(key + "_lib");
        } else {
            editor.putString(key + "_lib", libId);
        }
        editor.putString(key + "_mode", MODE_RANDOM.equals(mode) ? MODE_RANDOM : MODE_ORDER);
        if (intervalSeconds > 0) {
            editor.putInt(key + "_interval", clampInterval(intervalSeconds));
        }
        if (paused) {
            editor.putBoolean(key + "_paused", true);
        } else {
            editor.remove(key + "_paused");
        }
        editor.apply();
        if (libId != null && !libId.isEmpty()) {
            LibScheduler.markCurrentApplied(ctx, forHome);
        }
    }

    /** 重命名库（库行点库名就地改名的写回入口；留空则保留原名）。虚拟库不可改名。 */
    public static void setName(Context ctx, String libId, String name) {
        if (libId == null || isVirtual(libId)) {
            return;
        }
        List<Library> libs = load(ctx);
        for (Library lib : libs) {
            if (lib.id.equals(libId)) {
                String trimmed = name == null ? "" : name.trim();
                if (!trimmed.isEmpty()) {
                    lib.name = trimmed;
                }
            }
        }
        saveList(ctx, libs);
    }

    /** 指定库封面（传 null = 恢复自动挑选）。收藏封面存 settings；最近删除不需要封面。 */
    public static void setCover(Context ctx, String libId, String wallpaperId) {
        if (isTrash(libId)) {
            return;
        }
        if (isFavorite(libId)) {
            SharedPreferences.Editor edit = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit();
            if (wallpaperId == null || wallpaperId.isEmpty()) {
                edit.remove(KEY_FAV_COVER);
            } else {
                edit.putString(KEY_FAV_COVER, wallpaperId);
            }
            edit.apply();
            return;
        }
        if (isAll(libId)) {
            return;
        }
        List<Library> libs = load(ctx);
        for (Library lib : libs) {
            if (lib.id.equals(libId)) {
                lib.cover = wallpaperId;
            }
        }
        saveList(ctx, libs);
    }

    /**
     * 这个库现在生效的「指定封面」：设过、且那张还挂在这个库里才算，否则返回 null（调用方走自动挑选）。
     * 不在删除/移出时去清这个字段 —— 现读时验一下更稳，移出又移回来的那张还能接着当封面。
     */
    public static String coverId(Context ctx, String libId) {
        if (isTrash(libId)) {
            return null;
        }
        if (isFavorite(libId)) {
            return favoriteCoverId(ctx);
        }
        Library lib = get(ctx, libId);
        if (lib == null || lib.cover == null) {
            return null;
        }
        WallpaperStore.Item item = WallpaperStore.get(ctx, lib.cover);
        if (item == null) {
            return null;
        }
        return isAll(libId) ? lib.cover : (item.inLib(libId) ? lib.cover : null);
    }
}
