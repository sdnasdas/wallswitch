package io.github.sdnasdas.wallswitch;

import android.content.Context;

import androidx.work.Worker;
import androidx.work.WorkerParameters;

/**
 * 上屏 5 分钟后的统计结算：只给仍在屏上的那张记一次。
 * 换图时用 REPLACE 顶掉旧任务，所以这里不需要处理重复计数。
 */
public class WallpaperStatsWorker extends Worker {

    public WallpaperStatsWorker(Context context, WorkerParameters params) {
        super(context, params);
    }

    @Override
    public Result doWork() {
        String wallpaperId = getInputData().getString(WallpaperStats.KEY_WALLPAPER_ID);
        boolean forHome = getInputData().getBoolean(WallpaperStats.KEY_FOR_HOME, true);
        long since = getInputData().getLong(WallpaperStats.KEY_SINCE, 0L);
        if (wallpaperId == null || wallpaperId.isEmpty()) {
            return Result.success();
        }
        Context ctx = getApplicationContext();
        if (!forHome && Switcher.lockFollowsHome(ctx)) {
            return Result.success();
        }
        if (!TakeoverManager.isEnabled(ctx)) {
            return Result.success();
        }
        String libId = LibraryStore.slotLibId(ctx, forHome);
        if (libId == null || !LibraryStore.ownsScope(ctx, libId, forHome)) {
            return Result.success();
        }
        if (!wallpaperId.equals(Switcher.getCurrent(ctx, libId, forHome))) {
            return Result.success();
        }
        WallpaperStats.recordShown(ctx, wallpaperId, forHome, since);
        return Result.success();
    }
}
