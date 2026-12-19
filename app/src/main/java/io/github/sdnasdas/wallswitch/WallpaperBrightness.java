package io.github.sdnasdas.wallswitch;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

/**
 * 桌面壁纸亮度的单次调节会话（{@link BrightnessActivity} 打开到关闭之间）。
 *
 * <p>数据语义：亮度是壁纸属性，存在 {@code library.json} 的 {@code brightness} 键（0.2~1.0，默认 1.0 不写）。
 * 桌面 GL 引擎按它压暗画面 RGB；面板拖动只改渲染器 uniform 做实时预览，不重解码、不烘进成品图。
 *
 * <p>保存时机（三层，互相兜底）：
 * <ol>
 *   <li><b>松手即存</b>：滑杆 {@code onStopTrackingTouch} 调 {@link #saveNow}，一次写入。</li>
 *   <li><b>关闭兜底</b>：面板 {@code onStop} 调 {@link #close}，把最后一次预览值落盘（没改过则不写）。</li>
 *   <li><b>切换前兜底</b>：{@link Switcher#applyById} 在覆盖桌面 {@code _current} 前调
 *       {@link #beforeHomeSwitch}；就算定时切换撞上拖动，也先把值写回<b>打开面板时记下的那张</b>，
 *       不会把旧图的账记到新图上，并顺手收掉面板。</li>
 * </ol>
 *
 * <p>会话状态跨 UI 线程（滑杆、Activity 生命周期）与切换线程（定时/通知切图），所以统一在一把锁里改；
 * 写盘由 {@link WallpaperStore#setBrightness} 串行化。
 */
final class WallpaperBrightness {

    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** 当前打开面板正在调的壁纸 id；null = 没有打开的面板或会话已被切换收掉。 */
    private static String activeId;
    /** 面板打开时（或上次成功保存后）library.json 里的值。 */
    private static float saved = 1f;
    /** 滑杆最后的预览值（可能还没落盘）。 */
    private static float current = 1f;
    /** 切换收口时用来在主线程关掉面板（Activity::finish）。 */
    private static Runnable closeHook;

    private WallpaperBrightness() {
    }

    /** 打开面板：锁定目标壁纸、返回保存值，并把渲染器对齐到保存值。 */
    static float begin(Context ctx, String id, Runnable closeHook) {
        float value = WallpaperStore.brightnessOf(ctx, id);
        synchronized (LOCK) {
            activeId = id;
            saved = value;
            current = value;
            WallpaperBrightness.closeHook = closeHook;
        }
        WallSwitchService.setBrightnessPreview(id, value);
        return value;
    }

    /** 拖动中的实时预览：只更新会话值与渲染器 uniform，不写盘。 */
    static void preview(float value) {
        float normalized = WallpaperStore.normalizeBrightness(value);
        String id;
        synchronized (LOCK) {
            if (activeId == null) {
                return;
            }
            id = activeId;
            current = normalized;
        }
        WallSwitchService.setBrightnessPreview(id, normalized);
    }

    /** 松手即存：把当前值写回打开面板时记下的那张壁纸。返回是否写成功。 */
    static boolean saveNow(Context ctx, float value) {
        float normalized = WallpaperStore.normalizeBrightness(value);
        String id;
        synchronized (LOCK) {
            if (activeId == null) {
                return true;
            }
            id = activeId;
            current = normalized;
        }
        boolean ok = WallpaperStore.setBrightness(ctx, id, normalized);
        if (ok) {
            synchronized (LOCK) {
                if (id.equals(activeId)) {
                    saved = normalized;
                }
            }
        }
        return ok;
    }

    /**
     * 面板关闭（返回 / 点空白 / onStop）：把未落盘的最后值写回，并结束预览。
     * 若会话已被 {@link #beforeHomeSwitch} 收掉则什么都不做（值已经存过且面板正被关掉）。
     *
     * @return false = 写盘失败（调用方提示）
     */
    static boolean close(Context ctx, float value) {
        float normalized = WallpaperStore.normalizeBrightness(value);
        String id;
        boolean dirty;
        synchronized (LOCK) {
            if (activeId == null) {
                return true;
            }
            id = activeId;
            dirty = Math.abs(normalized - saved) > 0.0001f;
            current = normalized;
            activeId = null;
            closeHook = null;
        }
        boolean ok = !dirty || WallpaperStore.setBrightness(ctx, id, normalized);
        WallSwitchService.clearBrightnessPreview();
        return ok;
    }

    /**
     * 桌面切图前（{@link Switcher#applyById}）：有未落盘的预览就先写回<b>打开面板时记下那张</b>，
     * 清掉预览（新图按自己的保存亮度画），再在主线程把还开着的面板收掉。
     */
    static void beforeHomeSwitch(Context ctx) {
        String id;
        float value;
        boolean dirty;
        Runnable hook;
        synchronized (LOCK) {
            if (activeId == null) {
                return;
            }
            id = activeId;
            value = current;
            dirty = Math.abs(current - saved) > 0.0001f;
            activeId = null;
            hook = closeHook;
            closeHook = null;
        }
        if (dirty) {
            WallpaperStore.setBrightness(ctx, id, value);
        }
        WallSwitchService.clearBrightnessPreview();
        if (hook != null) {
            MAIN.post(hook);
        }
    }
}
