package io.github.sdnasdas.wallswitch;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.widget.RemoteViews;
import android.widget.Toast;

/**
 * 桌面小组件：1x1 显示切换图标与「预计下次切换时间」，点击直接切换（无确认弹窗）。
 * 点击会切换桌面与锁屏各自的启用库（每个范围至多一个启用库）。
 * 时间用静态文案（不走秒）：走秒 Chronometer 会每秒驱动桌面重绘，真机实测是发热来源之一。
 */
public class WidgetProvider extends AppWidgetProvider {

    // 点击小组件触发的切换 action
    public static final String ACTION_SWITCH = "io.github.sdnasdas.wallswitch.WIDGET_SWITCH";

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        // 所有小组件共用同一份视图内容，构建一次逐个渲染
        RemoteViews views = buildViews(context);
        for (int appWidgetId : appWidgetIds) {
            appWidgetManager.updateAppWidget(appWidgetId, views);
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (ACTION_SWITCH.equals(action)) {
            // 切换含大图解码、系统调用与失败时的延迟重试（Switcher 内部），不能放主线程
            final PendingResult pending = goAsync();
            final Context app = context.getApplicationContext();
            new Thread(() -> {
                try {
                    switchNow(app);
                } catch (Exception ignored) {
                } finally {
                    pending.finish();
                }
            }, "widget-switch").start();
            return;
        }
        if (AppWidgetManager.ACTION_APPWIDGET_UPDATE.equals(action)) {
            // 桌面每 ≥30 分钟刷新一次小组件（updatePeriodMillis，只在设备活跃时送达、不唤醒设备）：
            // 借这个“设备活跃”时机补上被 Doze/ROM 冻结而漏跑的定时切换，避免必须手动打开应用才能切
            final PendingResult pending = goAsync();
            catchUpAsync(context.getApplicationContext(), pending);
        }
        super.onReceive(context, intent);
    }

    /** 后台执行补切（解码大图 + 系统调用不能放主线程），执行完结束广播。 */
    private static void catchUpAsync(final Context app, final PendingResult pending) {
        new Thread(() -> {
            try {
                TimerScheduler.catchUp(app);
                // 时段换库也借这个「设备活跃」时机补换（当前时段尚未执行才动，手动换库后不覆盖）
                LibScheduler.catchUp(app);
            } catch (Exception ignored) {
            } finally {
                if (pending != null) {
                    pending.finish();
                }
            }
        }, "widget-catchup").start();
    }

    /** 点按小组件（后台线程执行）：切换桌面与锁屏各自的启用库（没有则跳过），全部失败时提示具体原因。 */
    private static void switchNow(final Context app) {
        boolean attempted = false;
        boolean ok = false;
        LibraryStore.Library home = LibraryStore.slotLib(app, true);
        if (home != null) {
            attempted = true;
            boolean switched = Switcher.next(app, home.id, true);
            ok |= switched;
            if (switched) {
                TimerScheduler.restartScope(app, true);
            }
        }
        LibraryStore.Library lock = Switcher.lockFollowsHome(app) ? null : LibraryStore.slotLib(app, false);
        if (lock != null) {
            attempted = true;
            boolean switched = Switcher.next(app, lock.id, false);
            ok |= switched;
            if (switched) {
                TimerScheduler.restartScope(app, false);
            }
        }
        // 全部失败时提示具体原因（此前静默失败，用户会误以为已切换）；Toast 必须回到主线程弹
        if (attempted && !ok) {
            final String reason = Switcher.errorText(app, Switcher.lastError());
            new Handler(Looper.getMainLooper()).post(() ->
                    Toast.makeText(app, reason, Toast.LENGTH_LONG).show());
        }
        // 切换成功时 restartScope 已经刷过小组件（顺手把新倒计时带上去）；
        // 这里只补一次「谁都没切成」的情形，避免点一下重绘两遍
        if (!ok) {
            updateWidget(app);
        }
    }

    /** 渲染所有已放置的小组件（切换完成后由 Switcher 调用刷新缩略图）。 */
    public static void updateWidget(Context ctx) {
        // 控制台小组件先排上（它自己会判断桌面上有没有摆）：下面 1×1 一个没摆时要提前 return，
        // 不能连带把控制台的刷新饿掉。控制台带解码，交给自己的后台线程，别把解码拽到调用方（可能是主线程）
        WidgetConsoleProvider.scheduleUpdate(ctx);
        AppWidgetManager manager = AppWidgetManager.getInstance(ctx);
        ComponentName component = new ComponentName(ctx, WidgetProvider.class);
        int[] ids = manager.getAppWidgetIds(component);
        if (ids == null || ids.length == 0) {
            return;
        }
        RemoteViews views = buildViews(ctx);
        manager.updateAppWidget(component, views);
    }

    /** 构建小组件视图：1x1 切换图标卡片 + 下次切换倒计时，点按切换（未启用桌面库时点按打开应用）。 */
    private static RemoteViews buildViews(Context ctx) {
        RemoteViews views = new RemoteViews(ctx.getPackageName(), R.layout.widget_layout);
        // 深浅色两档显式挑（与 控制台小组件同一口径，原因见 colors.xml）：卡片底换 drawable、
        // 两行文字换墨色。布局里那两处仍指向浅色档，只兜住首帧与小组件列表里的预览图。
        boolean night = WidgetConsoleProvider.isNight(ctx);
        views.setInt(R.id.widget_root, "setBackgroundResource",
                night ? R.drawable.widget_bg_night : R.drawable.widget_bg);
        int ink = ctx.getColor(night ? R.color.widget_ink_night : R.color.widget_ink);
        views.setTextColor(R.id.widget_timer, ink);
        views.setTextColor(R.id.widget_waiting, ink);
        // 切换图标跟文字同色：浅色黑、深色白
        views.setInt(R.id.widget_icon, "setColorFilter", ink);
        // 倒计时：取 WorkManager 给出的「最早可运行时间」（定时关闭或未排定则隐藏）；
        // 该时间已过但任务仍在排队（Doze/省电延后）时，倒计时会变负数，改显示「待切换」
        Long trigger = TimerScheduler.nextTrigger(ctx);
        long now = System.currentTimeMillis();
        if (trigger == null) {
            views.setViewVisibility(R.id.widget_timer, View.GONE);
            // 两面都暂停时任务已被撤掉（没有排定值），这里说清是"停了"而不是"没排上"
            boolean paused = LibraryStore.slotPaused(ctx, true) && LibraryStore.slotPaused(ctx, false);
            views.setViewVisibility(R.id.widget_waiting, paused ? View.VISIBLE : View.GONE);
            if (paused) {
                views.setTextViewText(R.id.widget_waiting, ctx.getString(R.string.slot_paused_label));
            }
        } else if (trigger > now) {
            // 走秒模式用 Chronometer 倒计时，静态模式填「预计下次切换时间」；与常驻通知同一开关
            views.setViewVisibility(R.id.widget_waiting, View.GONE);
            views.setViewVisibility(R.id.widget_timer, View.VISIBLE);
            if (TimerScheduler.tickingCountdown(ctx)) {
                long base = SystemClock.elapsedRealtime() + (trigger - now);
                views.setChronometer(R.id.widget_timer, base, null, true);
                views.setChronometerCountDown(R.id.widget_timer, true);
            } else {
                views.setTextViewText(R.id.widget_timer,
                        ctx.getString(R.string.next_switch_at, TimerScheduler.clockText(ctx, trigger)));
            }
        } else {
            views.setViewVisibility(R.id.widget_timer, View.GONE);
            views.setViewVisibility(R.id.widget_waiting, View.VISIBLE);
        }
        LibraryStore.Library home = LibraryStore.slotLib(ctx, true);
        if (home == null) {
            // 没有启用中的桌面库：点按打开应用去配置
            Intent openApp = new Intent(ctx, MainActivity.class);
            PendingIntent pi = PendingIntent.getActivity(ctx, 0, openApp,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            views.setOnClickPendingIntent(R.id.widget_root, pi);
        } else {
            // 点按图标直接切换（桌面/锁屏各自的启用库）
            Intent intent = new Intent(ctx, WidgetProvider.class);
            intent.setAction(ACTION_SWITCH);
            PendingIntent pi = PendingIntent.getBroadcast(ctx, 0, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            views.setOnClickPendingIntent(R.id.widget_root, pi);
        }
        return views;
    }
}
