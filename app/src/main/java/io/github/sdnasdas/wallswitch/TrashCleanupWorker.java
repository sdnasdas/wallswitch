package io.github.sdnasdas.wallswitch;

import android.content.Context;

import androidx.work.Worker;
import androidx.work.WorkerParameters;

/** 每天跑一次：清理最近删除里 deleted_at 超过保留天数的条目（「不清理」时什么都不做）。 */
public class TrashCleanupWorker extends Worker {

    public TrashCleanupWorker(Context context, WorkerParameters params) {
        super(context, params);
    }

    @Override
    public Result doWork() {
        try {
            WallpaperStore.purgeExpiredTrash(getApplicationContext());
        } catch (Exception ignored) {
        }
        return Result.success();
    }
}
