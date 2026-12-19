package io.github.sdnasdas.wallswitch;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.provider.Settings;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

/**
 * 桌面实景取景模式的悬浮层，四扇窗：
 *
 * <ul>
 *   <li>整屏拦截层：只在「编辑」打开时接收触摸，单指拖动平移、双指捏合缩放；关掉后不接收触摸，
 *       桌面恢复原样——翻页、点应用、后台界面都能正常用。</li>
 *   <li>左下控件窗：铅笔开关（打开 / 关闭编辑）+ 撤销并返回。</li>
 *   <li>右下控件窗：应用。</li>
 *   <li>顶部亮度条：太阳图标 + 滑杆 + 百分比，拖动实时改实景预览的壁纸亮度（只改取景页会话，返回后确认保存）。</li>
 * </ul>
 *
 * <p>控件窗始终能点，所以即使编辑开着、后台界面被拦截层盖住，把铅笔关掉就能正常操作。
 */
final class HomePreviewRemote {
    /** 两个胶囊整体往上抬 1cm（约 63dp），给桌面底部的图标和手势区让位。 */
    private static final int LIFT_DP = 63;

    private final Context context;
    private final HomePreview.Host host;
    private final WindowManager windows;
    private final FrameLayout surface;
    private final WindowManager.LayoutParams surfaceParams;
    private final LinearLayout left;
    private final WindowManager.LayoutParams leftParams;
    private final TextView right;
    private final WindowManager.LayoutParams rightParams;
    private final ImageView pencil;
    private final LinearLayout brightnessBar;
    private final WindowManager.LayoutParams brightnessParams;
    private final TextView brightnessValue;
    private int insetLeft;
    private int insetRight;
    private int insetBottom;
    private int insetTop;
    private boolean attached;
    private boolean editing;

    HomePreviewRemote(Context context, HomePreview.Host host) {
        this.context = new ContextThemeWrapper(context, R.style.AppTheme);
        this.host = host;
        windows = context.getSystemService(WindowManager.class);
        surface = new FrameLayout(this.context);
        TextView mode = label(R.string.home_preview_mode, 13);
        mode.setBackground(background(0xB3202020, 14));
        mode.setPadding(dp(14), dp(6), dp(14), dp(6));
        surface.addView(mode, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        bindSurface(surface);
        surfaceParams = overlay(WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT, Gravity.TOP | Gravity.LEFT);
        surfaceParams.flags = surfaceFlags(false);
        pencil = new ImageView(this.context);
        pencil.setImageResource(R.drawable.ic_edit);
        pencil.setScaleType(ImageView.ScaleType.FIT_CENTER);
        pencil.setPadding(dp(10), dp(10), dp(10), dp(10));
        pencil.setContentDescription(this.context.getString(R.string.home_preview_edit));
        pencil.setOnClickListener(v -> setEditing(!editing));
        TextView cancel = action(R.string.home_preview_cancel, () -> {
            host.restoreEntryFrame();
            host.returnToEditor();
        });
        cancel.setBackground(background(0xCCE53935, 24));
        left = new LinearLayout(this.context);
        left.setOrientation(LinearLayout.VERTICAL);
        left.addView(pencil, new LinearLayout.LayoutParams(dp(40), dp(40)));
        LinearLayout.LayoutParams cancelParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(40));
        cancelParams.topMargin = dp(10);
        left.addView(cancel, cancelParams);
        leftParams = overlay(WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START);
        right = action(R.string.home_preview_apply, host::returnToEditor);
        right.setBackground(background(this.context.getColor(R.color.nav_selected_icon), 24));
        right.setTextColor(0xFFF5F5F5);
        rightParams = overlay(WindowManager.LayoutParams.WRAP_CONTENT, dp(40), Gravity.BOTTOM | Gravity.END);
        brightnessBar = new LinearLayout(this.context);
        brightnessBar.setOrientation(LinearLayout.HORIZONTAL);
        brightnessBar.setGravity(Gravity.CENTER_VERTICAL);
        brightnessBar.setBackground(background(0xCC2B2B2B, 22));
        brightnessBar.setPadding(dp(12), 0, dp(10), 0);
        ImageView sun = new ImageView(this.context);
        sun.setImageResource(R.drawable.ic_notif_brightness);
        sun.setColorFilter(0xFFF5F5F5);
        sun.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        brightnessBar.addView(sun, new LinearLayout.LayoutParams(dp(20), dp(20)));
        SeekBar slider = new SeekBar(this.context);
        slider.setMax(80);
        slider.setSplitTrack(false);
        slider.setProgressTintList(ColorStateList.valueOf(0xFFFFFFFF));
        slider.setProgressBackgroundTintList(ColorStateList.valueOf(0x4DFFFFFF));
        slider.setThumbTintList(ColorStateList.valueOf(0xFFFFFFFF));
        slider.setContentDescription(this.context.getString(R.string.brightness_title));
        int initialPct = Math.round(WallpaperStore.normalizeBrightness(host.brightness()) * 100f);
        slider.setProgress(Math.max(0, Math.min(80, initialPct - 20)));
        LinearLayout.LayoutParams sliderLp = new LinearLayout.LayoutParams(dp(110), dp(36));
        sliderLp.leftMargin = dp(4);
        brightnessBar.addView(slider, sliderLp);
        brightnessValue = new TextView(this.context);
        brightnessValue.setTextColor(0xFFF5F5F5);
        brightnessValue.setTextSize(12);
        brightnessValue.setGravity(Gravity.CENTER);
        brightnessValue.setMaxLines(1);
        brightnessValue.setText(this.context.getString(R.string.brightness_percent, initialPct));
        LinearLayout.LayoutParams valueLp = new LinearLayout.LayoutParams(dp(42),
                LinearLayout.LayoutParams.WRAP_CONTENT);
        valueLp.leftMargin = dp(2);
        brightnessBar.addView(brightnessValue, valueLp);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int pct = 20 + progress;
                brightnessValue.setText(context.getString(R.string.brightness_percent, pct));
                if (fromUser) {
                    host.setBrightness(pct / 100f);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
        brightnessParams = overlay(WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        stylePencil();
        ViewCompat.setOnApplyWindowInsetsListener(surface, (v, insets) -> {
            androidx.core.graphics.Insets safe = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            insetLeft = safe.left;
            insetRight = safe.right;
            insetTop = safe.top;
            insetBottom = safe.bottom;
            layoutControls();
            return insets;
        });
    }

    void setShown(boolean shown) {
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        shown = shown && (keyguard == null || !keyguard.isKeyguardLocked());
        if (!shown) {
            dismiss();
            return;
        }
        if (attached) {
            return;
        }
        if (!Settings.canDrawOverlays(context)) {
            HomePreview.fail();
            return;
        }
        attached = true;
        try {
            // 整屏层先加，控件窗后加：控件始终压在整屏层上面，编辑开着也点得到
            windows.addView(surface, surfaceParams);
            windows.addView(left, leftParams);
            windows.addView(right, rightParams);
            windows.addView(brightnessBar, brightnessParams);
            layoutControls();
        } catch (WindowManager.BadTokenException | SecurityException e) {
            dismiss();
            HomePreview.fail();
        }
    }

    void dismiss() {
        if (!attached) {
            return;
        }
        attached = false;
        removeQuietly(surface);
        removeQuietly(left);
        removeQuietly(right);
        removeQuietly(brightnessBar);
    }

    private void removeQuietly(View view) {
        try {
            windows.removeViewImmediate(view);
        } catch (IllegalArgumentException ignored) {
            // 这一扇没加上来（或已经掉了），不用管
        }
    }

    private void setEditing(boolean value) {
        editing = value;
        surfaceParams.flags = surfaceFlags(value);
        if (attached) {
            windows.updateViewLayout(surface, surfaceParams);
        }
        stylePencil();
    }

    private void stylePencil() {
        pencil.setBackground(circle(editing ? 0xFFF0F0F0 : 0xCC2B2B2B));
        pencil.setColorFilter(editing ? 0xFF202020 : 0xFFF5F5F5);
    }

    private void layoutControls() {
        leftParams.x = insetLeft + dp(12);
        leftParams.y = insetBottom + dp(12) + dp(LIFT_DP);
        rightParams.x = insetRight + dp(12);
        rightParams.y = insetBottom + dp(12) + dp(LIFT_DP);
        brightnessParams.y = insetTop + dp(10);
        if (attached) {
            windows.updateViewLayout(left, leftParams);
            windows.updateViewLayout(right, rightParams);
            windows.updateViewLayout(brightnessBar, brightnessParams);
        }
    }

    private static int surfaceFlags(boolean editing) {
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        // 编辑关掉时整屏层不接收触摸，也不拦窗口外的触摸，桌面完全恢复原样
        return editing ? flags
                : flags | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
    }

    private WindowManager.LayoutParams overlay(int width, int height, int gravity) {
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(width, height,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        params.gravity = gravity;
        return params;
    }

    /** 整屏都是取景面：单指拖动平移，双指捏合缩放。 */
    private void bindSurface(View view) {
        ScaleGestureDetector detector = new ScaleGestureDetector(context,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(ScaleGestureDetector d) {
                        host.zoomBy(d.getScaleFactor());
                        return true;
                    }
                });
        view.setOnTouchListener(new View.OnTouchListener() {
            float x;
            float y;
            float downX;
            float downY;
            boolean dragging;
            final int slop = ViewConfiguration.get(context).getScaledTouchSlop();

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                detector.onTouchEvent(event);
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    downX = x = event.getX();
                    downY = y = event.getY();
                    dragging = false;
                } else if (action == MotionEvent.ACTION_MOVE) {
                    if (!dragging && (Math.abs(event.getX() - downX) > slop
                            || Math.abs(event.getY() - downY) > slop)) {
                        dragging = true;
                    }
                    if (dragging && event.getPointerCount() == 1 && !detector.isInProgress()) {
                        host.panBy(event.getX() - x, event.getY() - y);
                    }
                    x = event.getX();
                    y = event.getY();
                } else if (action == MotionEvent.ACTION_POINTER_UP) {
                    int keep = event.getActionIndex() == 0 ? 1 : 0;
                    x = event.getX(keep);
                    y = event.getY(keep);
                    dragging = true;
                } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
                    x = event.getX();
                    y = event.getY();
                    dragging = true;
                } else if (action == MotionEvent.ACTION_UP) {
                    v.performClick();
                }
                return true;
            }
        });
    }

    private TextView label(int text, int size) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextColor(0xFFF5F5F5);
        view.setTextSize(size);
        view.setGravity(Gravity.CENTER);
        return view;
    }

    private TextView action(int text, Runnable click) {
        TextView view = label(text, 13);
        view.setMaxLines(1);
        view.setFocusable(true);
        view.setPadding(dp(16), 0, dp(16), 0);
        view.setBackgroundResource(R.drawable.edit_tool_bg);
        view.setOnClickListener(v -> click.run());
        return view;
    }

    private GradientDrawable background(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private GradientDrawable circle(int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setShape(GradientDrawable.OVAL);
        shape.setColor(color);
        return shape;
    }

    private int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
