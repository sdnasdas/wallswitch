package io.github.sdnasdas.wallswitch;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 每张壁纸的上屏统计（v3.188，详细信息面板用）：桌面、锁屏各自的上屏次数与最近一次上屏时刻。
 *
 * <p>为什么不写进 library.json：每次切换都要记一笔（灭屏切换可能一天几十次），整份表重写太重，
 * 还会让「改字段必须立刻 saveLibrary」那条缓存不变量多一个高频写手。放在 {@code settings} 偏好里，
 * 备份包本来就带着这份 xml（{@link BackupStore}），还原也一起回来，不新增条目。
 *
 * <p>键：{@code st_<h|l>_n_<id>}（次数）、{@code st_<h|l>_t_<id>}（墙钟毫秒）。
 * v3.202 起不再往后台排结算任务（v3.201 的 WorkManager 方案在灭屏/Doze 里会被推迟，
 * 出现「账迟到好几个小时、时间戳却是早上」的怪象）：每个范围另记一本「当前在屏」的账
 * （{@code st_<h|l>_cur_*}），在切图与回到应用前台的瞬间现算这段的停留，
 * 满 5 分钟当场结算 —— 账只会出现在设备活跃的那一刻，不会迟到也不会漏。
 * 停留按墙钟算，灭屏期间照算；每一段连续在屏单独成段，不满 5 分钟的段翻篇不累计。
 * 图被彻底删除时由 {@link WallpaperStore} 清掉。v3.188 之前的上屏没有记录，老壁纸从 0 开始算。
 */
public final class WallpaperStats {

    private static final String PREFS_NAME = "settings";
    private static final long MIN_SHOWN_MILLIS = 5 * 60 * 1000L;

    /** 上屏成功后登记新的一段：在屏 id、起始时刻、未结算。 */
    public static void noteShownStart(Context ctx, String wallpaperId, boolean forHome) {
        if (wallpaperId == null || wallpaperId.isEmpty()) {
            return;
        }
        prefs(ctx).edit()
                .putString(curIdKey(forHome), wallpaperId)
                .putLong(curSinceKey(forHome), System.currentTimeMillis())
                .putBoolean(curDoneKey(forHome), false)
                .apply();
    }

    /**
     * 重编分叉换指针：屏上还是同一张，这段停留连续 —— 只把在屏 id 换成新条目，
     * 起始时刻与已结算标记原样保留（既不重计也不截断）。
     */
    public static void continueShown(Context ctx, String wallpaperId, boolean forHome) {
        if (wallpaperId == null || wallpaperId.isEmpty()) {
            return;
        }
        SharedPreferences prefs = prefs(ctx);
        if (wallpaperId.equals(prefs.getString(curIdKey(forHome), null))) {
            return;
        }
        prefs.edit().putString(curIdKey(forHome), wallpaperId).apply();
    }

    /**
     * 切图时结算被切走的那张：{@code expectedId} 传切换前的当前指针（调用方必须在覆盖
     * {@code _current} 之前取好）。在屏账与它对得上、这段满 5 分钟且没结算过才记一笔；
     * 对不上（还原备份 / 指针漂移）就不记，下一次 {@link #noteShownStart} 重登记后自愈。
     */
    public static void settleShown(Context ctx, boolean forHome, String expectedId) {
        if (expectedId == null || expectedId.isEmpty()
                || !expectedId.equals(prefs(ctx).getString(curIdKey(forHome), null))) {
            return;
        }
        settle(prefs(ctx), forHome);
    }

    /**
     * 回到应用前台时结算当前这张：在屏 id 必须仍是槽位库当前指针（防还原备份后把旧账
     * 记到没在屏的图上）、满 5 分钟且没结算过才记。锁屏跟随桌面时不单独记锁屏
     * （跟随面永远与桌面同图，桌面的账已经含了它）。
     */
    public static void settleVisible(Context ctx, boolean forHome) {
        if (!forHome && Switcher.lockFollowsHome(ctx)) {
            return;
        }
        if (!TakeoverManager.isEnabled(ctx)) {
            return;
        }
        SharedPreferences prefs = prefs(ctx);
        String curId = prefs.getString(curIdKey(forHome), null);
        if (curId == null || curId.isEmpty()) {
            return;
        }
        String libId = LibraryStore.slotLibId(ctx, forHome);
        if (libId == null || !curId.equals(Switcher.getCurrent(ctx, libId, forHome))) {
            return;
        }
        settle(prefs, forHome);
    }

    /** 共用结算体：这段满 5 分钟且未结算才记一笔（时间戳 = 这段的上屏起始时刻），记完打上已结算标记。 */
    private static void settle(SharedPreferences prefs, boolean forHome) {
        if (prefs.getBoolean(curDoneKey(forHome), false)) {
            return;
        }
        String curId = prefs.getString(curIdKey(forHome), null);
        long since = prefs.getLong(curSinceKey(forHome), 0L);
        if (curId == null || curId.isEmpty() || since <= 0L
                || System.currentTimeMillis() - since < MIN_SHOWN_MILLIS) {
            return;
        }
        String count = countKey(curId, forHome);
        prefs.edit()
                .putInt(count, prefs.getInt(count, 0) + 1)
                .putLong(timeKey(curId, forHome), since)
                .putBoolean(curDoneKey(forHome), true)
                .apply();
    }

    public static int shownCount(Context ctx, String wallpaperId, boolean forHome) {
        return prefs(ctx).getInt(countKey(wallpaperId, forHome), 0);
    }

    /** 这一面最近一次上屏时刻；从没上过返回 0。 */
    public static long lastShown(Context ctx, String wallpaperId, boolean forHome) {
        return prefs(ctx).getLong(timeKey(wallpaperId, forHome), 0L);
    }

    /** 重编分叉：新造的那条接着用原来那张的统计（在用户眼里还是同一张图）。 */
    public static void copy(Context ctx, String fromId, String toId) {
        SharedPreferences prefs = prefs(ctx);
        SharedPreferences.Editor editor = prefs.edit();
        for (boolean forHome : new boolean[]{true, false}) {
            int count = prefs.getInt(countKey(fromId, forHome), 0);
            long time = prefs.getLong(timeKey(fromId, forHome), 0L);
            if (count > 0) {
                editor.putInt(countKey(toId, forHome), count);
            }
            if (time > 0L) {
                editor.putLong(timeKey(toId, forHome), time);
            }
        }
        editor.apply();
    }

    /** 图被彻底删除时清掉它的统计，免得偏好里攒下一堆认不回来的键。 */
    public static void forget(Context ctx, String wallpaperId) {
        SharedPreferences.Editor editor = prefs(ctx).edit();
        for (boolean forHome : new boolean[]{true, false}) {
            editor.remove(countKey(wallpaperId, forHome));
            editor.remove(timeKey(wallpaperId, forHome));
        }
        editor.apply();
    }

    /**
     * 排行页右上角粉笔擦「清空上屏统计」：把两面的次数、最近上屏时间与「当前在屏」账
     * 一次全清（键都以 st_ 开头，扫一遍偏好即可），所有壁纸从 0 重新统计。不可恢复。
     */
    public static void clearAll(Context ctx) {
        SharedPreferences prefs = prefs(ctx);
        SharedPreferences.Editor editor = prefs.edit();
        for (String key : prefs.getAll().keySet()) {
            if (key.startsWith("st_")) {
                editor.remove(key);
            }
        }
        editor.apply();
    }

    /** 排行榜快照行：壁纸 id、上屏次数、最近上屏时刻（v3.197）。 */
    public record Entry(String id, int count, long lastShown) { }

    /**
     * 某一面按上屏次数排好的全表快照（排行榜用）：只收录次数 &gt; 0 的条目，
     * 同次数时最近上屏的在前。被删的图 {@link #forget} 已清键，不会上榜。
     */
    public static List<Entry> topShown(Context ctx, boolean forHome) {
        String prefix = countPrefix(forHome);
        SharedPreferences prefs = prefs(ctx);
        List<Entry> out = new ArrayList<>();
        for (Map.Entry<String, ?> e : prefs.getAll().entrySet()) {
            String key = e.getKey();
            if (!key.startsWith(prefix)) {
                continue;
            }
            Object value = e.getValue();
            int count = value instanceof Integer ? (Integer) value : 0;
            if (count <= 0) {
                continue;
            }
            String id = key.substring(prefix.length());
            out.add(new Entry(id, count, prefs.getLong(timeKey(id, forHome), 0L)));
        }
        out.sort((a, b) -> a.count() != b.count()
                ? Integer.compare(b.count(), a.count())
                : Long.compare(b.lastShown(), a.lastShown()));
        return out;
    }

    static String countPrefix(boolean forHome) {
        return "st_" + (forHome ? "h" : "l") + "_n_";
    }

    static String countKey(String wallpaperId, boolean forHome) {
        return countPrefix(forHome) + wallpaperId;
    }

    static String timeKey(String wallpaperId, boolean forHome) {
        return "st_" + (forHome ? "h" : "l") + "_t_" + wallpaperId;
    }

    /** 「当前在屏」账的三个键：id / 这段起始时刻 / 这段是否已结算。 */
    private static String curIdKey(boolean forHome) {
        return "st_" + (forHome ? "h" : "l") + "_cur_id";
    }

    private static String curSinceKey(boolean forHome) {
        return "st_" + (forHome ? "h" : "l") + "_cur_since";
    }

    private static String curDoneKey(boolean forHome) {
        return "st_" + (forHome ? "h" : "l") + "_cur_done";
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }
}
