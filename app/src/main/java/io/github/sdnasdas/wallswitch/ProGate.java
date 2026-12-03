package io.github.sdnasdas.wallswitch;

import android.content.Context;

/**
 * 开发期的 PRO 权益开关（设置页「关于」里那颗开关）。
 *
 * <p>只为在接入华为 IAP 之前验证「免费态 / PRO 态」两套界面：
 * 关掉即免费态（此刻页只有当前 / 下一张一张卡），打开即 PRO 态（桌面 / 锁屏两面独立）。
 * 默认开，保证现有行为不变。IAP 接好后由 EntitlementManager 取代这个类，届时整份删除。
 */
public final class ProGate {

    private static final String PREFS_NAME = "settings";
    private static final String KEY_PRO = "dev_pro_enabled";

    private ProGate() {
    }

    public static boolean isPro(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_PRO, true);
    }

    public static void setPro(Context ctx, boolean pro) {
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_PRO, pro).apply();
    }
}
