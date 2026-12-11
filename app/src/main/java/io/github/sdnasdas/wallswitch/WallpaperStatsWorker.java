package io.github.sdnasdas.wallswitch;

import android.content.Context;

import androidx.work.Worker;
import androidx.work.WorkerParameters;

/**
 * 旧版（v3.201）遗留的「5 分钟后结算」任务空壳：v3.202 起统计改为在切图与回到应用前台的
 * 瞬间现算停留结算（见 {@link WallpaperStats}），不再往 WorkManager 排本任务。
 * 这里什么都不做，只让覆盖安装前已经排进 WorkManager 的旧任务派发时能正常实例化、
 * 空跑一次自然消失 —— 把类删掉的话派发会报实例化失败，日志里留一堆看不懂的错。
 */
public class WallpaperStatsWorker extends Worker {

    public WallpaperStatsWorker(Context context, WorkerParameters params) {
        super(context, params);
    }

    @Override
    public Result doWork() {
        return Result.success();
    }
}
