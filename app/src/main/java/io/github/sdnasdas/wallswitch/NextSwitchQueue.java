package io.github.sdnasdas.wallswitch;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 「下一张」预约槽（到期后切换）：桌面 / 锁屏各一个，只存「哪个库的哪张」。
 * 到期由自动切换链路消费（定时 / 每日一切 / 回桌面 / 灭屏），手动切换不消费；
 * 再次预约直接覆盖；手动把预约那张设为当前时由 {@link Switcher#setCurrent} 顺手清掉。
 */
final class NextSwitchQueue {

    private static final String PREFS_NAME = "settings";
    private static final String KEY_LIB = "_queue_lib";
    private static final String KEY_WP = "_queue_wp";

    static final class Entry {
        final String libId;
        final String wallpaperId;

        Entry(String libId, String wallpaperId) {
            this.libId = libId;
            this.wallpaperId = wallpaperId;
        }
    }

    private NextSwitchQueue() {
    }

    private static String prefix(boolean forHome) {
        return forHome ? "next_home" : "next_lock";
    }

    /** 读某一面的预约；没预约（或键不完整）返回 null。 */
    static Entry get(Context ctx, boolean forHome) {
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String prefix = prefix(forHome);
        String libId = prefs.getString(prefix + KEY_LIB, null);
        String wallpaperId = prefs.getString(prefix + KEY_WP, null);
        if (libId == null || libId.isEmpty() || wallpaperId == null || wallpaperId.isEmpty()) {
            return null;
        }
        return new Entry(libId, wallpaperId);
    }

    static void put(Context ctx, boolean forHome, String libId, String wallpaperId) {
        if (libId == null || libId.isEmpty() || wallpaperId == null || wallpaperId.isEmpty()) {
            return;
        }
        String prefix = prefix(forHome);
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putString(prefix + KEY_LIB, libId)
                .putString(prefix + KEY_WP, wallpaperId)
                .apply();
    }

    static void clear(Context ctx, boolean forHome) {
        String prefix = prefix(forHome);
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .remove(prefix + KEY_LIB)
                .remove(prefix + KEY_WP)
                .apply();
    }

    /** 上屏的就是预约的那张：把该面的预约收掉（手动设为当前 / 到期消费都走这里）。 */
    static void clearIfMatches(Context ctx, boolean forHome, String wallpaperId) {
        Entry entry = get(ctx, forHome);
        if (entry != null && entry.wallpaperId.equals(wallpaperId)) {
            clear(ctx, forHome);
        }
    }
}
