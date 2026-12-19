package io.github.sdnasdas.wallswitch;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.work.Data;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;

import com.google.common.util.concurrent.ListenableFuture;

import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 定时切换调度（WorkManager 周期任务，参照 Muzei 等成熟应用的做法）：
 * 系统强制最小间隔 15 分钟；任务批量合并执行、Doze 中自动推迟、重启/覆盖安装后自动恢复，省电且可靠。
 *
 * v3.60 起调度单位从「库」改成「范围槽位」：桌面、锁屏各一条周期任务（任务名 switch_h / switch_l），
 * 间隔取该槽位自己的设置（LibraryStore.scopeIntervalSeconds），槽位没库就取消该任务。
 *
 * 倒计时数据来源：WorkManager 公开 API {@link WorkInfo#getNextScheduleTimeMillis()}——注意它只表示
 * 「最早具备运行条件的时刻」（受系统调度/Doze 影响，真实执行几乎不会恰好在这一刻，也可能已是过去时间），
 * 因此小组件显示的是「预计」倒计时，并在等待系统调度时改显示“待切换”。
 */
public class TimerScheduler {

    // WorkManager 任务名前缀 + 范围后缀（h/l），每个范围至多一条任务
    private static final String WORK_PREFIX = "switch_";
    // SharedPreferences 文件名
    private static final String PREFS_NAME = "settings";
    // 下次触发时间（wall clock 毫秒）的 key 前缀，供小组件倒计时显示（按范围记录，+h/l 后缀）
    private static final String KEY_NEXT_TRIGGER_PREFIX = "next_trigger_";
    // 每范围「上次自动切换时间」（毫秒）与「上次结果」的 key 前缀
    private static final String KEY_LAST_RUN_PREFIX = "last_run_";
    private static final String KEY_LAST_RESULT_PREFIX = "last_result_";
    // 每范围「上次排定时的指纹」（库id|间隔秒），决定重排该用 KEEP 还是 UPDATE
    private static final String KEY_SPEC_PREFIX = "slot_spec_";
    // 每范围「倒计时被按住的那一刻」（毫秒）：暂停时记下，恢复时据此算出这一轮还剩多少
    private static final String KEY_PAUSED_AT_PREFIX = "paused_at_";
    // 「每日一切」每范围「今天这一张已经换过」的日期（yyyyMMdd）：当天自动/手动切过就不再重复，
    // 次日日期一变自然恢复（去重与「当天手动换过图不被覆盖」靠同一本账）
    private static final String KEY_DAILY_DATE_PREFIX = "last_daily_date_";
    // 「每日一切」的周期任务按 24 小时一格排，首次醒点由 dailyTime 算出的延迟对齐
    private static final int DAILY_PERIOD_SECONDS = 24 * 60 * 60;
    // Worker 的防重复窗口：同一轮被两条路径（补切 / 重排后立刻醒）连着唤起时，只认第一次
    private static final long REPEAT_GUARD_MILLIS = 60 * 1000L;
    // 上次执行结果：成功
    public static final String RESULT_OK = "ok";
    // 查询 WorkManager 任务状态的单线程执行器（ListenableFuture 回调，避免占用主线程）
    private static final Executor EXECUTOR = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "timer-sync");
        thread.setDaemon(true);
        return thread;
    });

    /** 范围的记录/任务名后缀（与 Switcher 进度键的 h/l 约定一致）。 */
    private static String suffix(boolean forHome) {
        return forHome ? "_h" : "_l";
    }

    /**
     * 定时切换是否生效。v3.14 起恒为 true：不再有全局总开关，
     * 行为 = 槽位有库 ⇒ 到点自动切；槽位清空即停。
     */
    public static boolean isTimerEnabled(Context ctx) {
        return true;
    }

    /** 触发时刻的时钟文案（如 15:42），跟随系统的 12/24 小时制设置。 */
    public static String clockText(Context ctx, long millis) {
        return android.text.format.DateFormat.getTimeFormat(ctx).format(new java.util.Date(millis));
    }

    // 「走秒倒计时」开关：界面、常驻通知、小组件三处都读这一个存取器，保证显示与实际一致
    // （历史坑：开关显示关、功能却在跑，多因各处默认值/来源不一致）。默认关：
    // 静态时间已经够用，而走秒会每秒唤醒一次 SystemUI/桌面重绘。
    private static final String KEY_TICKING = "ticking_countdown";

    /** 是否使用走秒倒计时（false = 静态「预计下次切换时间」）。 */
    public static boolean tickingCountdown(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_TICKING, false);
    }

    /** 设置倒计时样式：true = 走秒，false = 静态。 */
    public static void setTickingCountdown(Context ctx, boolean ticking) {
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_TICKING, ticking).apply();
    }

    /** 该范围的定时间隔（秒）：取系统下限（15 分钟）与槽位设置的较大值。
     *  「每日一切」这一档不按间隔走，周期格子按 24 小时一格排（首次醒点另行对齐到 dailyTime）。 */
    private static int intervalSeconds(Context ctx, boolean forHome) {
        if (LibraryStore.scopeDaily(ctx, forHome)) {
            return DAILY_PERIOD_SECONDS;
        }
        return Math.max(LibraryStore.MIN_INTERVAL_SECONDS,
                LibraryStore.scopeIntervalSeconds(ctx, forHome));
    }

    /** 该范围下一次「每日一切」的时刻（毫秒）：今天的 dailyTime 已过就算明天那一刻。 */
    private static long nextDailyMillis(Context ctx, boolean forHome, long now) {
        return nextDailyMillis(LibraryStore.scopeDailyMinute(ctx, forHome), now);
    }

    /** {@link #nextDailyMillis(Context, boolean, long)} 的纯算术版（单测与锁屏跟随判断都走它）。 */
    static long nextDailyMillis(int minuteOfDay, long now) {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.setTimeInMillis(now);
        cal.set(java.util.Calendar.HOUR_OF_DAY, minuteOfDay / 60);
        cal.set(java.util.Calendar.MINUTE, minuteOfDay % 60);
        cal.set(java.util.Calendar.SECOND, 0);
        cal.set(java.util.Calendar.MILLISECOND, 0);
        long today = cal.getTimeInMillis();
        if (today <= now) {
            cal.add(java.util.Calendar.DAY_OF_YEAR, 1);
            return cal.getTimeInMillis();
        }
        return today;
    }

    /** 本地日期键（yyyyMMdd）：「每日一切」的当日去重口径。 */
    static String dayKey(long millis) {
        return new java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US)
                .format(new java.util.Date(millis));
    }

    /** 为指定范围安排（或取消）定时切换，并用 WorkManager 的真实调度时间校准倒计时。 */
    public static void scheduleScope(Context ctx, boolean forHome) {
        scheduleInternal(ctx, forHome);
        syncFromWorkManager(ctx);
    }

    /** 只负责把该范围的周期任务交给 WorkManager（槽位没库则取消任务；不再写估算值）。
     *  排定策略按「库id|间隔」指纹决定：指纹没变用 KEEP —— 不碰系统里那张格子的起算时刻；
     *  指纹变了才 UPDATE。此前每次回到应用都 UPDATE，而 UPDATE 等于「从现在重新起算」，
     *  于是每打开一次 App，自动切换就被推后一整轮（间隔内开得越勤越不来）。 */
    private static void scheduleInternal(Context ctx, boolean forHome) {
        scheduleInternal(ctx, forHome, false);
    }

    /** force = true 时无视指纹用 REPLACE 重排 —— 把周期格子的起算时刻挪到「此刻」。
     *  真机实测 UPDATE 不平移格子（12:41 手动 force UPDATE 之后，格子仍在 13:19 醒），
     *  只有 REPLACE（新建 WorkSpec、新 jobId）才重新起算。 */
    private static void scheduleInternal(Context ctx, boolean forHome, boolean force) {
        scheduleInternal(ctx, forHome, force, -1L);
    }

    /**
     * firstDelayMillis &gt; 0 时，格子的**第一次**醒点 = 排定时刻 + 该延迟而不是 + 一整轮
     * （第二次起仍是醒点 + 间隔，见下面那段 initialDelay 的账）。倒计时被按住过一下再接着走的
     * （暂停 → 继续、钉住 → 撤回，见 {@link #resumeCountdown}）用得上：把还剩的那半截接回来，而不是白送一整轮。
     */
    private static void scheduleInternal(Context ctx, boolean forHome, boolean force, long firstDelayMillis) {
        if (!forHome && Switcher.lockFollowsHome(ctx)) {
            cancelScope(ctx, forHome);
            return;
        }
        String libId = LibraryStore.slotLibId(ctx, forHome);
        // 暂停的那一面一律撤任务：不撤的话，每次回应用的 scheduleAll 会把刚撤掉的定时又排回来，
        // 暂停等于没生效（比"到点跳过"更省 —— 暂停期间连一次唤醒都没有）
        // 触发方式是事件档（桌面回桌面 / 锁屏灭屏）同理：定时格子整个撤掉，切换由事件驱动（v3.152 / v3.170）
        if (libId == null || libId.isEmpty() || LibraryStore.slotPaused(ctx, forHome)
                || LibraryStore.isEventTrigger(ctx, forHome)) {
            cancelScope(ctx, forHome);
            return;
        }
        int seconds = intervalSeconds(ctx, forHome);
        // 指纹带上「每日一切」的档位与时刻：改时间、切档都算变了，要重新对齐首次醒点
        boolean daily = LibraryStore.scopeDaily(ctx, forHome);
        String spec = libId + "|" + seconds + (daily
                ? "|daily:" + LibraryStore.scopeDailyMinute(ctx, forHome) : "|every");
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        ExistingPeriodicWorkPolicy policy;
        if (force) {
            policy = ExistingPeriodicWorkPolicy.REPLACE;
        } else if (!spec.equals(prefs.getString(KEY_SPEC_PREFIX + suffix(forHome), null))) {
            policy = ExistingPeriodicWorkPolicy.UPDATE;
        } else {
            policy = ExistingPeriodicWorkPolicy.KEEP;
        }
        try {
            Data data = new Data.Builder()
                    .putBoolean(SwitchWorker.EXTRA_FOR_HOME, forHome).build();
            // initialDelay = 一整轮：WorkManager 2.9.1 的 WorkSpec.calculateNextRunTime 里，
            // 周期任务的**第一次**（periodCount==0，即刚排定/刚 REPLACE 之后）算的是
            // lastEnqueueTime + initialDelay，而不是 + 间隔 —— 不设它就等于 0，任务会立刻醒一次。
            // 不设 flex（三参构造器里 flex 恒等于 interval，flex 分支不生效），所以第二次起都是准点 + 间隔。
            // 「每日一切」这一档把首次醒点对齐到下一个 dailyTime（其余轮次由每次跑完的 REPLACE 重新对齐，
            // 所以 24 小时一格也不会漂）。
            long delay = firstDelayMillis > 0 ? firstDelayMillis
                    : daily ? Math.max(0L, nextDailyMillis(ctx, forHome,
                            System.currentTimeMillis()) - System.currentTimeMillis())
                    : seconds * 1000L;
            PeriodicWorkRequest request = new PeriodicWorkRequest.Builder(
                    SwitchWorker.class, seconds, TimeUnit.SECONDS)
                    .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                    .setInputData(data)
                    .build();
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
                    WORK_PREFIX + suffix(forHome), policy, request);
            // KEEP 那条分支在任务已被系统清理时等于重新排一个，两种情况下这份指纹都该记下
            prefs.edit().putString(KEY_SPEC_PREFIX + suffix(forHome), spec).apply();
        } catch (Exception ignored) {
        }
    }

    /**
     * 「屏上换了一张图」之后调用，该范围的下一轮从此刻重新起算（免得刚切完紧接着又被定时切一张）。
     * 五个用户直接动手的入口走这条：卡片双击、通知的上一张/下一张、小组件点按、
     * 网格长按设为桌面壁纸、删掉正在屏上的那张。
     * 只写这本账 + 用 REPLACE 把周期格子挪到「此刻重新起算」，不做 WorkManager 状态查询
     * （刚算出来的值查回来还是它，白跑一次异步往返）。
     * 注意这本账（next_trigger）现在只用于显示：切不切由 isDue 看「距上次上屏够不够一整轮」决定，
     * 格子早醒几步会被它挡掉、晚醒则照切 —— 宁可晚，绝不早。
     */
    public static void restartScope(Context ctx, boolean forHome) {
        // 手动换过一张 = 「每日一切」这一档今天已经换过了：当天不再被自动覆盖，次日日期一变自然恢复
        markDailyApplied(ctx, forHome);
        restartScope(ctx, forHome, ctx.getString(R.string.log_tag_manual));
    }

    /**
     * 同上，但由调用方决定日志上怎么写这一笔：上面那五个入口走一参版（标「手动」）；
     * 换库、改间隔、恢复暂停、引擎自愈推进、接管同步首次上图传 null —— 前两样另有自己的标记行
     * （SwitchLog.recordSwitchLib / recordIntervalChange），不该再冒一条正文行；后三样不是用户动作。
     *
     * @return 重排后的下次触发时刻（毫秒），该范围没库可重排时 -1
     */
    public static long restartScope(Context ctx, boolean forHome, String logTag) {
        if (!forHome && Switcher.lockFollowsHome(ctx)) {
            cancelScope(ctx, forHome);
            return -1L;
        }
        String libId = LibraryStore.slotLibId(ctx, forHome);
        if (libId == null || libId.isEmpty()) {
            // 这个范围本来就没排定，没什么可重排的
            return -1L;
        }
        boolean paused = LibraryStore.slotPaused(ctx, forHome);
        // 事件档（回桌面 / 灭屏）没有「下一轮定时」：手动切一张只把 last_run 推到此刻，不排格子、不承诺下次
        boolean returnMode = LibraryStore.isEventTrigger(ctx, forHome);
        long now = System.currentTimeMillis();
        boolean daily = LibraryStore.scopeDaily(ctx, forHome);
        long next = (paused || returnMode) ? -1L
                : daily ? nextDailyMillis(ctx, forHome, now)
                : now + intervalSeconds(ctx, forHome) * 1000L;
        SharedPreferences.Editor editor = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putLong(KEY_LAST_RUN_PREFIX + suffix(forHome), now);
        if (paused || returnMode) {
            // 暂停中没有「下次」可言：手动切一张只把 last_run 推到此刻 —— 这张在计时里还一眼没走过，
            // 恢复时从恢复那一刻起算一整轮（见 resumeCountdown）
            editor.remove(KEY_NEXT_TRIGGER_PREFIX + suffix(forHome));
        } else {
            editor.putLong(KEY_NEXT_TRIGGER_PREFIX + suffix(forHome), next);
        }
        editor.apply();
        if (!returnMode) {
            scheduleInternal(ctx, forHome, true);
        }
        if (logTag != null) {
            String currentId = Switcher.getCurrent(ctx, libId, forHome);
            SwitchLog.recordManual(ctx, forHome, switchDetail(ctx, libId, forHome),
                    logTag, next, currentId, libId);
        }
        WidgetProvider.updateWidget(ctx);
        StatusNotifier.update(ctx);
        return next;
    }

    /**
     * 暂停 / 继续某一面的自动切换（卡片右侧那个键）。
     * 暂停 = 撤掉该范围的周期任务，屏上这张原样停着（引擎与锁屏都不动），这一轮的倒计时也停在这一刻；
     * 继续 = 接着走完这一轮剩下的时间（见 {@link #resumeCountdown}），被暂停的那段时间不算在内。
     * 两面的暂停各管各的。
     */
    public static void setPaused(Context ctx, boolean forHome, boolean paused) {
        setPaused(ctx, forHome, paused, true);
    }

    /**
     * 同上，但不记「暂停 / 继续」日志行 —— 「一键设置」钉住时用：换库与暂停都只是钉住的必经步骤，
     * 日志由 {@link PinnedWallpaper} 一面记一行「钉住」。
     */
    public static void setPaused(Context ctx, boolean forHome, boolean paused, boolean log) {
        if (!forHome && Switcher.lockFollowsHome(ctx)) {
            cancelScope(ctx, forHome);
            return;
        }
        boolean wasPaused = LibraryStore.slotPaused(ctx, forHome);
        LibraryStore.setSlotPaused(ctx, forHome, paused);
        if (paused) {
            if (!wasPaused) {
                // 只在「在跑 → 停住」时记。本来就停着的（比如钉住之前已经暂停）不改写：
                // 否则停着的那段时间会被当成「这一轮已经走过的」
                ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                        .putLong(KEY_PAUSED_AT_PREFIX + suffix(forHome), System.currentTimeMillis())
                        .apply();
            }
            cancelScope(ctx, forHome);
            // 时段换库的边界任务同步撤掉：暂停期间连一次唤醒都没有（恢复时按需续上）
            LibScheduler.cancel(ctx, forHome);
            if (log) {
                SwitchLog.recordPaused(ctx, forHome);
            }
        } else {
            long lastRun = lastRun(ctx, forHome);
            long pausedAt = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .getLong(KEY_PAUSED_AT_PREFIX + suffix(forHome), -1L);
            resumeCountdown(ctx, forHome, lastRun, pausedAt, log);
            // 恢复：时段配置还在的话边界任务也续回来（LibScheduler.reschedule 自查闸门）
            LibScheduler.reschedule(ctx, forHome);
        }
        WidgetProvider.updateWidget(ctx);
        StatusNotifier.update(ctx);
    }

    /**
     * 倒计时被按住过一下之后接着走：暂停 → 继续、钉住 → 撤回都走这里。
     *
     * <p>被按住的那段时间不计入这一轮。按住之前屏上这张已经走了 {@code frozenAtMillis - lastRunMillis}，
     * 剩下的 {@code 间隔 - 已走} 从此刻起排。{@code last_run} 写成「此刻 − 已走」（一个虚拟的上屏时刻）、
     * {@code next_trigger} 写成「此刻 + 剩余」，两者始终差一个间隔 —— 补切闸门 {@code isDue}、小组件倒计时和
     * WorkManager 那一格认的因此是同一个切换点。例：9:00 切换、间隔 90 分钟、9:30 被按住、10:00 接着走，
     * 下一次切换是 11:00（剩下 60 分钟），不是 10:30、也不是 11:30。
     *
     * <p>接不了就落回 {@link #restartScope}，从此刻重新起算一整轮 —— 不当场补切，刚回到屏上的那张至少停满一轮。
     * 接不了的三种：没有可接的记录（这一面从没切过、老版本暂停时没记下按住的时刻）、事件档（没有倒计时）、
     * 按住时这一轮已经走满（切换晚点的那一会儿正好被按住）。
     *
     * @param lastRunMillis  按住之前这一面的「上次上屏」（见 {@link #lastRun}）
     * @param frozenAtMillis 倒计时被按住的那一刻；没有记录传负数
     * @param log            要不要记一行「继续 · 下次约」
     */
    public static void resumeCountdown(Context ctx, boolean forHome, long lastRunMillis,
                                       long frozenAtMillis, boolean log) {
        if (!forHome && Switcher.lockFollowsHome(ctx)) {
            cancelScope(ctx, forHome);
            return;
        }
        long now = System.currentTimeMillis();
        long intervalMillis = intervalSeconds(ctx, forHome) * 1000L;
        // 事件档没有倒计时可接；「每日一切」也不接半截（它的下一次是固定时刻，不是「剩下多少」）；
        // 槽位没库时交给 restartScope（它返回 -1，不排程）
        long[] window = LibraryStore.isEventTrigger(ctx, forHome)
                || LibraryStore.scopeDaily(ctx, forHome)
                || LibraryStore.slotLibId(ctx, forHome) == null
                ? null : resumeWindow(now, intervalMillis, lastRunMillis, frozenAtMillis);
        long since = now;
        long next;
        if (window == null) {
            next = restartScope(ctx, forHome, null);
        } else {
            since = window[0];
            next = window[1];
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                    .putLong(KEY_LAST_RUN_PREFIX + suffix(forHome), since)
                    .putLong(KEY_NEXT_TRIGGER_PREFIX + suffix(forHome), next)
                    .apply();
            scheduleInternal(ctx, forHome, true, next - now);
            WidgetProvider.updateWidget(ctx);
            StatusNotifier.update(ctx);
        }
        if (log) {
            // 计时起点跟着 since 走（不是此刻）：之后第一条自动切换的「间隔」正好等于这张实际停留的时长
            SwitchLog.recordResumed(ctx, forHome, next, since);
        }
    }

    /**
     * {@link #resumeCountdown} 的账，纯算术（单测落在这里）。
     *
     * @param now             接着走的此刻
     * @param intervalMillis  这一面的间隔
     * @param lastRunMillis   按住之前的「上次上屏」
     * @param frozenAtMillis  倒计时被按住的那一刻
     * @return {@code {本轮计时起点, 下次触发时刻}}，两者恒差一个间隔；没有可接的记录（这一面从没切过、
     *         没记下按住的时刻、按住前在暂停里手动换过一张），或按住时这一轮已经走满时返回 null
     */
    static long[] resumeWindow(long now, long intervalMillis, long lastRunMillis, long frozenAtMillis) {
        if (lastRunMillis <= 0L || frozenAtMillis <= lastRunMillis) {
            return null;
        }
        long elapsed = frozenAtMillis - lastRunMillis;
        if (elapsed >= intervalMillis) {
            return null;
        }
        return new long[]{now - elapsed, now + (intervalMillis - elapsed)};
    }

    /**
     * 「一键设置」撤回专用：这一面钉住之前本来就是暂停的。退回「停住」，并把计时起点放回钉住之前 ——
     * 钉住时换库会把它推到钉住那一刻，照这么留着，之后按「继续」会把停着的这段时间算成已经走过的。
     * 按住的时刻（{@code paused_at}）不用动：钉住时那一面本来就停着，它没有被改写，仍是钉住之前那次暂停。
     */
    public static void restorePaused(Context ctx, boolean forHome, long lastRunMillis) {
        if (!forHome && Switcher.lockFollowsHome(ctx)) {
            cancelScope(ctx, forHome);
            return;
        }
        cancelScope(ctx, forHome);
        if (lastRunMillis > 0L) {
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                    .putLong(KEY_LAST_RUN_PREFIX + suffix(forHome), lastRunMillis)
                    .apply();
        }
        // 撤回后这一面仍停着：记回一行「暂停」，免得日志停在「钉住」上，看着像还钉着
        SwitchLog.recordPaused(ctx, forHome);
    }

    /** 取消指定范围的定时任务，并清除该范围的倒计时记录。 */
    public static void cancelScope(Context ctx, boolean forHome) {
        try {
            WorkManager.getInstance(ctx).cancelUniqueWork(WORK_PREFIX + suffix(forHome));
        } catch (Exception ignored) {
        }
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .remove(KEY_NEXT_TRIGGER_PREFIX + suffix(forHome))
                // 指纹一起清掉：以后重新占上同一个库要当作"变了"，强制重新起算
                .remove(KEY_SPEC_PREFIX + suffix(forHome))
                .apply();
        // 计时起点不在这里抹：暂停也走这条路，而暂停中屏上那张还在、日志仍要数得出间隔；
        // 只有槽位真的清空（不再接管这面）时才由 setSlotLib 去抹
        WidgetProvider.updateWidget(ctx);
        StatusNotifier.update(ctx);
    }

    /** 取消某个库 id 名下的旧版周期任务（按库排任务时代遗留的 switch_&lt;libId&gt;）。 */
    public static void cancelLegacyLibWork(Context ctx, String libId) {
        try {
            WorkManager.getInstance(ctx).cancelUniqueWork(WORK_PREFIX + libId);
        } catch (Exception ignored) {
        }
    }

    static void cancelRetiredOnlineWork(Context ctx) {
        WorkManager manager = WorkManager.getInstance(ctx);
        manager.cancelUniqueWork("online_libs_daily");
        manager.cancelUniqueWork("online_libs_now");
    }

    /** 按当前槽位设置重排两个范围的定时，并用 WorkManager 的真实调度时间校准倒计时（回到应用时自愈调用）。 */
    public static void scheduleAll(Context ctx) {
        cancelRetiredOnlineWork(ctx);
        if (!isTimerEnabled(ctx)) {
            return;
        }
        for (boolean forHome : new boolean[]{true, false}) {
            // 只排定，最后统一查一次，避免两个任务各触发一轮查询
            scheduleInternal(ctx, forHome);
        }
        syncFromWorkManager(ctx);
    }

    /** 取消两个范围的定时任务（清空所有槽位时用）。 */
    public static void cancelAll(Context ctx) {
        for (boolean forHome : new boolean[]{true, false}) {
            cancelScope(ctx, forHome);
        }
    }

    /**
     * 到点后由 Worker/补切调用：执行该范围的一次切换并记账
     * （下次触发时间、结果、小组件刷新）。返回是否成功上屏。
     */
    public static boolean runNow(Context ctx, boolean forHome) {
        if (!forHome && Switcher.lockFollowsHome(ctx)) {
            return false;
        }
        String libId = LibraryStore.slotLibId(ctx, forHome);
        if (libId == null || libId.isEmpty()) {
            return false;
        }
        LibraryStore.Library lib = LibraryStore.get(ctx, libId);
        if (lib == null) {
            return false;
        }
        if (LibraryStore.slotPaused(ctx, forHome)) {
            // 暂停中不切、不记账、不记日志：正常情况下任务早被撤掉了，这里只给排队中的那一次兜底
            return false;
        }
        // 事件档下这一面的定时任务已撤，这里只兜「撤之前已排队的那一次」
        if (LibraryStore.isEventTrigger(ctx, forHome)) {
            return false;
        }
        // 「开启接管」关着 = 本 App 不接管系统壁纸：定时任务完全不动系统（不发通知、不记日志），
        // 但仍按间隔推进记账，免得每个周期都白跑一次、状态行还停在上次的旧结果
        if (!TakeoverManager.isEnabled(ctx)) {
            long idle = System.currentTimeMillis();
            boolean dailyIdle = LibraryStore.scopeDaily(ctx, forHome);
            SharedPreferences.Editor idleEditor =
                    ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                    .putLong(KEY_LAST_RUN_PREFIX + suffix(forHome), idle)
                    .putString(KEY_LAST_RESULT_PREFIX + suffix(forHome), "takeover_off")
                    .putLong(KEY_NEXT_TRIGGER_PREFIX + suffix(forHome),
                            dailyIdle ? nextDailyMillis(ctx, forHome, idle)
                                    : idle + intervalSeconds(ctx, forHome) * 1000L);
            if (dailyIdle) {
                // 每日档这一顿也算「今天换过了」：否则每次回到应用都会再补一次（接管关着时白记一轮）
                idleEditor.putString(KEY_DAILY_DATE_PREFIX + suffix(forHome), dayKey(idle));
            }
            idleEditor.apply();
            return false;
        }
        // 桌面：引擎未激活时不做任何事 —— 桌面静态兜底已按需求删除。
        // 关键：这不算「失败」，否则每个定时周期都会弹一条失败横幅，纯噪音。
        boolean nothingToDo = forHome && !WallSwitchService.isActive(ctx);
        // 日志里的「误差」要跟这一轮承诺的触发时刻比，所以下面那笔写覆盖 next_trigger 之前先把它读出来
        long planned = recordedTrigger(ctx, forHome);
        boolean ok = !nothingToDo && Switcher.nextAuto(ctx, lib.id, forHome);
        // 「下一张」预约可能把这一面换到了另一个库：通知与日志都要报到期后真正上屏的那个库
        LibraryStore.Library switchedLib = LibraryStore.slotLib(ctx, forHome);
        if (switchedLib != null) {
            lib = switchedLib;
        }
        long now = System.currentTimeMillis();
        String result = nothingToDo ? "engine_inactive" : (ok ? RESULT_OK : Switcher.lastError());
        // 夜间过滤把候选全滤掉不算失败：不弹失败横幅（不然夜里每轮一条噪音），
        // 只记一行「本轮跳过」，账照常推进到下一轮（v3.152）
        boolean nightSkipped = "night_filtered".equals(result);
        // 自动切换提示：用户通常不在场，统一发系统通知（成功静音留痕、失败弹横幅），
        // 手动切换/小组件点击仍由界面侧用 Toast 即时反馈，不走这里
        if (!nothingToDo && !nightSkipped) {
            SwitchNotifier.notifyResult(ctx, forHome, lib, ok, result);
            // 日志只记真的把新图上屏的那一次
            if (ok) {
                String currentId = Switcher.getCurrent(ctx, lib.id, forHome);
                SwitchLog.recordAuto(ctx, forHome,
                        switchDetail(ctx, lib.id, forHome), planned, currentId, lib.id);
            }
        } else if (nightSkipped) {
            SwitchLog.recordNightSkipped(ctx, forHome);
        }
        // 无论成败都把下次触发时间前移：按间隔是「当前+间隔」，每日档是「下一个 dailyTime」；
        // 成功即进入下一轮，失败也避免每次刷新都重试
        boolean daily = LibraryStore.scopeDaily(ctx, forHome);
        SharedPreferences.Editor editor = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_LAST_RUN_PREFIX + suffix(forHome), now)
                .putString(KEY_LAST_RESULT_PREFIX + suffix(forHome), result == null ? "failed" : result)
                .putLong(KEY_NEXT_TRIGGER_PREFIX + suffix(forHome),
                        daily ? nextDailyMillis(ctx, forHome, now)
                                : now + intervalSeconds(ctx, forHome) * 1000L);
        if (daily) {
            // 今天这一顿已经处理过（成功、失败、引擎没开都算）：补切闸门靠它去重，别在一天里反复重试
            editor.putString(KEY_DAILY_DATE_PREFIX + suffix(forHome), dayKey(now));
        }
        editor.apply();
        WidgetProvider.updateWidget(ctx);
        StatusNotifier.update(ctx);
        // 这一轮真的上屏了一张 = 从现在重新起算：把周期格子的起算时刻也挪到此刻，
        // 让「下一次」跟上面写下的承诺时刻对齐（补切尤其要挪，格子原本那一轮根本没跑过）
        scheduleInternal(ctx, forHome, true);
        return ok;
    }

    /**
     * 日志第一行里那段「切到哪」的可读描述：范围 + 库名（标题已下线）。
     * 点日志反查用的是 {@link SwitchLog} 写在行尾的隐藏 id 段，所以库改名也不影响反查。
     */
    private static String switchDetail(Context ctx, String libId, boolean forHome) {
        LibraryStore.Library lib = libId == null ? null : LibraryStore.get(ctx, libId);
        return ctx.getString(R.string.log_detail_scope,
                ctx.getString(forHome ? R.string.scope_home : R.string.scope_lock),
                lib == null || lib.name == null ? "" : lib.name);
    }

    /**
     * 补切专用闸门：系统那一格没跑成（Doze 延后、ROM 冻结后台）时，在设备活跃的时机判断
     * 「距上一次真的上屏够不够一整轮」，够才补一张 —— 否则每次打开应用都会多切一张。
     * 不拿 next_trigger 当判据：那只是显示用的估算值，格子按它自己的节奏醒。
     *
     * <p>「每日一切」这一档换一套闸门：今天的 dailyTime 已经过了、而今天还没换过（自动与手动共用
     * {@link #KEY_DAILY_DATE_PREFIX} 这本账）才补 —— 所以当天手动换过图不会被当天自动覆盖，
     * 次日日期一变又恢复。
     */
    private static boolean isDue(Context ctx, boolean forHome) {
        if (LibraryStore.scopeDaily(ctx, forHome)) {
            return isDailyDue(ctx, forHome);
        }
        long last = lastRun(ctx, forHome);
        if (last == 0) {
            return true;    // 这一面从没切过：第一次不必等满一轮
        }
        return System.currentTimeMillis() - last >= intervalSeconds(ctx, forHome) * 1000L;
    }

    /** 「每日一切」的补切闸门：今天的时刻过了 + 今天还没换过。 */
    private static boolean isDailyDue(Context ctx, boolean forHome) {
        long now = System.currentTimeMillis();
        int minute = LibraryStore.scopeDailyMinute(ctx, forHome);
        // 今天的 dailyTime 还没到：不补（到点由 WorkManager 那一格换）
        if (now < todayDailyMillis(minute, now)) {
            return false;
        }
        String applied = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_DAILY_DATE_PREFIX + suffix(forHome), null);
        return !dayKey(now).equals(applied);
    }

    /** 今天那一刻（可能已过）。 */
    private static long todayDailyMillis(int minuteOfDay, long now) {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.setTimeInMillis(now);
        cal.set(java.util.Calendar.HOUR_OF_DAY, minuteOfDay / 60);
        cal.set(java.util.Calendar.MINUTE, minuteOfDay % 60);
        cal.set(java.util.Calendar.SECOND, 0);
        cal.set(java.util.Calendar.MILLISECOND, 0);
        return cal.getTimeInMillis();
    }

    /** 记下「每日一切」这一面今天已经换过（非每日档什么也不做）。 */
    static void markDailyApplied(Context ctx, boolean forHome) {
        if (!LibraryStore.scopeDaily(ctx, forHome)) {
            return;
        }
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putString(KEY_DAILY_DATE_PREFIX + suffix(forHome),
                        dayKey(System.currentTimeMillis()))
                .apply();
    }

    /**
     * Worker 专用闸门：只挡「刚刚已经切过一张」。周期闹钟完全交给 WorkManager
     * （排定时带 initialDelay = 一整轮，见 scheduleInternal），它醒就该切；这里若再要求等满
     * 一整轮，挡掉的那一格等于白丢一轮，下一次要将近一整轮之后才来。
     * 要挡的只有两种撞车：补切与 Worker 同时跑、以及 REPLACE 之后 periodCount 归零引起的立刻醒。
     */
    public static boolean justSwitched(Context ctx, boolean forHome) {
        long last = lastRun(ctx, forHome);
        return last > 0 && System.currentTimeMillis() - last < REPEAT_GUARD_MILLIS;
    }

    /**
     * 补切：系统没能按时执行 WorkManager 任务时（Doze 延后、ROM 冻结后台），
     * 在“设备活跃”的时机（桌面刷新小组件、开机、打开应用）把漏掉的那一轮补上。
     * 必须在后台线程调用；返回是否执行了补切。
     */
    public static boolean catchUp(Context ctx) {
        if (!isTimerEnabled(ctx)) {
            return false;
        }
        boolean did = false;
        for (boolean forHome : new boolean[]{true, false}) {
            if (!forHome && Switcher.lockFollowsHome(ctx)) {
                continue;
            }
            // 事件档（回桌面 / 灭屏）没有「定时那一轮」可补：它由事件驱动，跳过
            if (LibraryStore.isEventTrigger(ctx, forHome)) {
                continue;
            }
            if (LibraryStore.slotLibId(ctx, forHome) != null && isDue(ctx, forHome)) {
                did |= runNow(ctx, forHome);
            }
        }
        return did;
    }

    /**
     * 只补「每日一切」这一档（亮屏回到桌面这个时机走它）：让每日那顿在深睡/ROM 冻结错过后也能补上，
     * 同时不再把按间隔的那一面也顺手补一张（那一档的补切仍走 {@link #catchUp} 那几个既有入口）。
     * 必须在后台线程调用；返回是否补切了。
     */
    public static boolean catchUpDaily(Context ctx) {
        if (!isTimerEnabled(ctx)) {
            return false;
        }
        boolean did = false;
        for (boolean forHome : new boolean[]{true, false}) {
            if (!LibraryStore.scopeDaily(ctx, forHome)) {
                continue;
            }
            if (!forHome && Switcher.lockFollowsHome(ctx)) {
                continue;
            }
            if (LibraryStore.slotLibId(ctx, forHome) != null && isDailyDue(ctx, forHome)) {
                did |= runNow(ctx, forHome);
            }
        }
        return did;
    }

    /** 上次执行该范围自动切换（含补切）的时间，无记录返回 0。 */
    public static long lastRun(Context ctx, boolean forHome) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getLong(KEY_LAST_RUN_PREFIX + suffix(forHome), 0L);
    }

    /** 上次执行结果："ok"、失败原因（异常/解码失败），从未执行返回 null。 */
    public static String lastResult(Context ctx, boolean forHome) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_LAST_RESULT_PREFIX + suffix(forHome), null);
    }

    /**
     * 向 WorkManager 查询两个范围周期任务的状态与「最早可运行时间」，写入本地记录并刷新小组件。
     * 顺带自愈：任务不在排队（被系统/厂商清理、被取消）时自动重新排定。
     */
    public static void syncFromWorkManager(Context ctx) {
        if (!isTimerEnabled(ctx)) {
            return;
        }
        WorkManager workManager;
        try {
            workManager = WorkManager.getInstance(ctx);
        } catch (Exception e) {
            return;
        }
        // 回调在后台线程执行，统一改用 Application Context，避免长期持有 Activity
        final Context app = ctx.getApplicationContext();
        for (boolean forHome : new boolean[]{true, false}) {
            if (!forHome && Switcher.lockFollowsHome(ctx)) {
                continue;
            }
            if (LibraryStore.slotLibId(app, forHome) == null) {
                continue;
            }
            try {
                ListenableFuture<List<WorkInfo>> future =
                        workManager.getWorkInfosForUniqueWork(WORK_PREFIX + suffix(forHome));
                future.addListener(() -> onQueried(app, forHome, future), EXECUTOR);
            } catch (Exception ignored) {
            }
        }
    }

    /** WorkManager 查询回调（后台线程）：ENQUEUED/RUNNING 时取其最早可运行时间，否则重新排定。 */
    private static void onQueried(Context ctx, boolean forHome, ListenableFuture<List<WorkInfo>> future) {
        if (!forHome && Switcher.lockFollowsHome(ctx)) {
            return;
        }
        boolean enqueued = false;
        long trigger = -1L;
        try {
            List<WorkInfo> infos = future.get();
            if (infos != null) {
                for (WorkInfo info : infos) {
                    WorkInfo.State state = info.getState();
                    if (state != WorkInfo.State.ENQUEUED && state != WorkInfo.State.RUNNING) {
                        continue;
                    }
                    enqueued = true;
                    long t = info.getNextScheduleTimeMillis();
                    // 合法值才采纳（可能为 Long.MAX_VALUE 表示未排定，也可能已是过去时间）
                    if (t > 0 && t < Long.MAX_VALUE && (trigger <= 0 || t < trigger)) {
                        trigger = t;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        if (!enqueued) {
            // 任务被系统或厂商清理：重新排定（走 scheduleInternal，不回调查询，无循环风险）
            scheduleInternal(ctx, forHome);
            return;
        }
        // next_trigger 现在只是「显示用的下一次预计时刻」，不再参与该不该切的判定（判定见 isDue，
        // 只认「距上次上屏够不够一个整间隔」），所以这里可以放心以系统的真值为准：它说几点就是几点，
        // 比它早的估算没有意义。仍要求晚于上次执行，避免把已经跑掉的那一轮的时间摆回屏上。
        if (trigger > 0 && trigger > lastRun(ctx, forHome)) {
            applyTrigger(ctx, forHome, trigger);
        }
    }

    /** 写入某范围的下次触发时间并刷新小组件（值未变化时不动，避免无意义的刷新）。 */
    private static void applyTrigger(Context ctx, boolean forHome, long triggerMillis) {
        if (recordedTrigger(ctx, forHome) == triggerMillis) {
            return;
        }
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putLong(KEY_NEXT_TRIGGER_PREFIX + suffix(forHome), triggerMillis)
                .apply();
        WidgetProvider.updateWidget(ctx);
        StatusNotifier.update(ctx);
    }

    /** 已记录的某范围下次触发时间（毫秒），无记录返回 -1。 */
    private static long recordedTrigger(Context ctx, boolean forHome) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getLong(KEY_NEXT_TRIGGER_PREFIX + suffix(forHome), -1L);
    }

    /** 常驻通知用：某范围已记录的下次触发时间（毫秒），无记录返回 -1。 */
    public static long scopeTrigger(Context ctx, boolean forHome) {
        return recordedTrigger(ctx, forHome);
    }

    /** 小组件用：两个范围中最近的下次触发时间（毫秒），无则 null。 */
    public static Long nextTrigger(Context ctx) {
        if (!isTimerEnabled(ctx)) {
            return null;
        }
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        Long best = null;
        for (boolean forHome : new boolean[]{true, false}) {
            long t = prefs.getLong(KEY_NEXT_TRIGGER_PREFIX + suffix(forHome), -1L);
            if (t >= 0 && (best == null || t < best)) {
                best = t;
            }
        }
        return best;
    }
}
