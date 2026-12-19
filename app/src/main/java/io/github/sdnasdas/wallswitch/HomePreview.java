package io.github.sdnasdas.wallswitch;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import androidx.core.content.ContextCompat;

import java.util.HashSet;
import java.util.Set;

final class HomePreview {
    interface Host {
        void panBy(float dx, float dy);
        void zoomBy(float factor);
        void restoreEntryFrame();
        void returnToEditor();
        /** 裁剪页本次编辑的亮度（20%~100%），进实景预览时一起带过来。 */
        float brightness();
        /** 实景预览悬浮控件上调了亮度：写回裁剪页会话（不直接落盘，等确认保存）。 */
        void setBrightness(float value);
    }

    private static final int NOTIFY_ID = 1700;
    private static final String CHANNEL = "crop_preview";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Set<Object> VISIBLE_ENGINES = new HashSet<>();
    private static volatile Bitmap bitmap;
    private static volatile float[] rect;
    private static volatile float brightness = 1f;
    private static Host owner;
    private static HomePreviewRemote remote;
    private static Context context;
    private static BroadcastReceiver screenOff;

    private HomePreview() {
    }

    static boolean isActive() {
        return bitmap != null;
    }

    static Bitmap bitmap() {
        return bitmap;
    }

    static float[] rect() {
        return rect;
    }

    static float brightness() {
        return brightness;
    }

    static boolean isOwnedBy(Host host) {
        return host != null && owner == host;
    }

    static void start(Context ctx, Host host, Bitmap bmp, float[] normRect, float brightnessValue,
                      boolean withRemote, Intent returnIntent) {
        stop();
        context = ctx.getApplicationContext();
        owner = host;
        rect = normRect;
        brightness = WallpaperStore.normalizeBrightness(brightnessValue);
        // 会话独享位图，不借 CropView 那张；GL 线程读完后由 GC 回收，不跨线程 recycle。
        bitmap = bmp;
        if (withRemote) {
            remote = new HomePreviewRemote(context, host);
        }
        screenOff = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent intent) {
                stop();
            }
        };
        ContextCompat.registerReceiver(context, screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED);
        showReturnNotification(returnIntent);
        WallSwitchService.notifyPreviewChanged();
    }

    static void update(float[] normRect) {
        if (bitmap == null || normRect == null) {
            return;
        }
        rect = normRect;
        WallSwitchService.notifyPreviewChanged();
    }

    /** 实景预览里调亮度：只改引擎预览着色器的 uniform 并重绘，不重解码。 */
    static void updateBrightness(float value) {
        if (bitmap == null) {
            return;
        }
        float normalized = WallpaperStore.normalizeBrightness(value);
        if (brightness == normalized) {
            return;
        }
        brightness = normalized;
        WallSwitchService.notifyPreviewChanged();
    }

    static void stop() {
        if (remote != null) {
            remote.dismiss();
            remote = null;
        }
        if (context != null) {
            if (screenOff != null) {
                context.unregisterReceiver(screenOff);
                screenOff = null;
            }
            context.getSystemService(NotificationManager.class).cancel(NOTIFY_ID);
            context = null;
        }
        boolean wasActive = bitmap != null;
        owner = null;
        bitmap = null;
        rect = null;
        brightness = 1f;
        if (wasActive) {
            WallSwitchService.notifyPreviewChanged();
        }
    }

    static void fail() {
        MAIN.post(() -> {
            if (owner == null) {
                return;
            }
            Host host = owner;
            Toast.makeText(context, R.string.home_preview_failed, Toast.LENGTH_LONG).show();
            host.returnToEditor();
        });
    }

    static void onHomeVisibilityChanged(Object engine, boolean visible) {
        if (visible) {
            VISIBLE_ENGINES.add(engine);
        } else {
            VISIBLE_ENGINES.remove(engine);
        }
        if (remote != null) {
            // 桌面不可见（切到别的应用、灭屏）只是收起悬浮层，会话留着；回来还能接着调
            remote.setShown(!VISIBLE_ENGINES.isEmpty());
        }
    }

    private static void showReturnNotification(Intent intent) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL,
                context.getString(R.string.home_preview_title), NotificationManager.IMPORTANCE_LOW));
        PendingIntent back = PendingIntent.getActivity(context, NOTIFY_ID, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        try {
            manager.notify(NOTIFY_ID, new Notification.Builder(context, CHANNEL)
                    .setSmallIcon(R.drawable.ic_crop)
                    .setContentTitle(context.getString(R.string.home_preview_title))
                    .setContentText(context.getString(R.string.home_preview_notification))
                    .setContentIntent(back)
                    .setOngoing(true)
                    .setVisibility(Notification.VISIBILITY_SECRET)
                    .addAction(new Notification.Action.Builder(null,
                            context.getString(R.string.home_preview_accept), back).build())
                    .build());
        } catch (SecurityException ignored) {
            // 未授权通知时仍可从最近任务回到取景页，不为可选通知再打断授权。
        }
    }
}
