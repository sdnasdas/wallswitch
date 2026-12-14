package io.github.sdnasdas.wallswitch;

import android.app.KeyguardManager;
import android.content.Context;
import android.graphics.Outline;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.provider.Settings;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

final class HomePreviewRemote {
    private final Context context;
    private final HomePreview.Host host;
    private final WindowManager windows;
    private final WindowManager.LayoutParams params;
    private final RemoteGlassPanel panel;
    private final int panelWidth;
    private final View top;
    private final View pad;
    private final View actions;
    private final ImageView toggle;
    private final ImageView bubble;
    private int screenWidth;
    private int screenHeight;
    private int insetTop;
    private int insetBottom;
    private boolean attached;
    private boolean collapsed;

    HomePreviewRemote(Context context, HomePreview.Host host) {
        this.context = new ContextThemeWrapper(context, R.style.AppTheme);
        this.host = host;
        windows = context.getSystemService(WindowManager.class);
        screenWidth = context.getResources().getDisplayMetrics().widthPixels;
        screenHeight = context.getResources().getDisplayMetrics().heightPixels;
        panelWidth = Math.min(dp(256), screenWidth - dp(24));
        params = new WindowManager.LayoutParams(panelWidth,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        params.x = Math.max(dp(12), screenWidth - panelWidth - dp(12));
        params.y = Math.max(dp(32), screenHeight - dp(330));
        panel = new RemoteGlassPanel(this.context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(8), dp(4), dp(8), dp(8));
        panel.setCornerRadiusPx(dp(20));
        panel.setElevation(dp(8));
        FrameLayout topBar = new FrameLayout(this.context);
        topBar.setContentDescription(this.context.getString(R.string.home_preview_handle_accessibility));
        View grabber = new View(this.context);
        grabber.setBackground(background(0x66FFFFFF, 2));
        topBar.addView(grabber, new FrameLayout.LayoutParams(dp(36), dp(4), Gravity.CENTER));
        toggle = new ImageView(this.context);
        toggle.setImageResource(R.drawable.ic_preview_minimize);
        toggle.setColorFilter(0xB3FFFFFF);
        toggle.setScaleType(ImageView.ScaleType.FIT_CENTER);
        toggle.setPadding(dp(6), dp(6), dp(6), dp(6));
        toggle.setContentDescription(this.context.getString(R.string.home_preview_minimize));
        toggle.setBackground(circle(0x66000000));
        toggle.setOnClickListener(v -> setCollapsed(true));
        bindDragTap(toggle);
        topBar.addView(toggle, new FrameLayout.LayoutParams(dp(32), dp(32),
                Gravity.START | Gravity.CENTER_VERTICAL));
        panel.addView(topBar, new LinearLayout.LayoutParams(-1, dp(32)));
        bindHandle(topBar);
        top = topBar;
        // 收起后的样子：一颗圆形图标，和桌面的方形图标区分得开
        bubble = new ImageView(this.context);
        bubble.setImageResource(R.mipmap.ic_launcher);
        bubble.setScaleType(ImageView.ScaleType.FIT_CENTER);
        bubble.setContentDescription(this.context.getString(R.string.home_preview_expand));
        bubble.setVisibility(View.GONE);
        bubble.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setOval(0, 0, view.getWidth(), view.getHeight());
            }
        });
        bubble.setClipToOutline(true);
        bubble.setOnClickListener(v -> setCollapsed(false));
        bindDragTap(bubble);
        panel.addView(bubble, new LinearLayout.LayoutParams(dp(48), dp(48)));
        TextView padView = label(R.string.home_preview_pad, 13);
        padView.setBackground(background(0x1FFFFFFF, 12));
        panel.addView(padView, new LinearLayout.LayoutParams(-1, dp(176)));
        bindPad(padView);
        pad = padView;
        LinearLayout actionRow = new LinearLayout(this.context);
        TextView cancel = action(R.string.home_preview_cancel, () -> {
            host.restoreEntryFrame();
            host.returnToEditor();
        });
        cancel.setBackground(background(0x40F44336, 24));
        actionRow.addView(cancel, cell());
        TextView accept = action(R.string.home_preview_accept, host::returnToEditor);
        accept.setBackground(background(0xFFF0F0F0, 24));
        accept.setTextColor(0xFF202020);
        actionRow.addView(accept, cell());
        panel.addView(actionRow);
        actions = actionRow;
        ViewCompat.setOnApplyWindowInsetsListener(panel, (v, insets) -> {
            androidx.core.graphics.Insets safe = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            insetTop = safe.top;
            insetBottom = safe.bottom;
            clampPosition();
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
        try {
            windows.addView(panel, params);
            attached = true;
            onPreviewChanged();
            panel.post(this::clampPosition);
        } catch (WindowManager.BadTokenException | SecurityException e) {
            HomePreview.fail();
        }
    }

    /** 取景框每变一次（拖动 / 缩放壁纸）都要重画玻璃底，玻璃里那块壁纸才跟得上桌面。 */
    void onPreviewChanged() {
        panel.updateBackdrop(HomePreview.bitmap(), HomePreview.rect());
    }

    void dismiss() {
        if (attached) {
            windows.removeViewImmediate(panel);
            attached = false;
        }
    }

    /** 收起成一颗圆形图标，实景预览会话不受影响，点一下再展开。 */
    private void setCollapsed(boolean value) {
        collapsed = value;
        top.setVisibility(value ? View.GONE : View.VISIBLE);
        pad.setVisibility(value ? View.GONE : View.VISIBLE);
        actions.setVisibility(value ? View.GONE : View.VISIBLE);
        bubble.setVisibility(value ? View.VISIBLE : View.GONE);
        panel.setGlassEnabled(!value);
        panel.setCircular(value);
        panel.setCornerRadiusPx(dp(20));
        panel.setPadding(value ? 0 : dp(8), value ? 0 : dp(4), value ? 0 : dp(8), value ? 0 : dp(8));
        params.width = value ? WindowManager.LayoutParams.WRAP_CONTENT : panelWidth;
        if (attached) {
            windows.updateViewLayout(panel, params);
            panel.post(this::clampPosition);
        }
    }

    /** 拖动和点击合成一个监听：超过滑动阈值算拖动，没动过才算点击。 */
    private void bindDragTap(View view) {
        view.setOnTouchListener(new View.OnTouchListener() {
            float downX;
            float downY;
            int originX;
            int originY;
            boolean dragging;
            final int slop = ViewConfiguration.get(context).getScaledTouchSlop();

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    downX = event.getRawX();
                    downY = event.getRawY();
                    originX = params.x;
                    originY = params.y;
                    dragging = false;
                    return true;
                }
                if (action == MotionEvent.ACTION_MOVE) {
                    float dx = event.getRawX() - downX;
                    float dy = event.getRawY() - downY;
                    if (!dragging && (Math.abs(dx) > slop || Math.abs(dy) > slop)) {
                        dragging = true;
                    }
                    if (dragging) {
                        params.x = originX + Math.round(dx);
                        params.y = originY + Math.round(dy);
                        clampPosition();
                    }
                    return true;
                }
                if (action == MotionEvent.ACTION_UP && !dragging) {
                    v.performClick();
                }
                return true;
            }
        });
    }

    private void bindHandle(View handle) {
        handle.setOnTouchListener(new View.OnTouchListener() {
            float x;
            float y;
            int originX;
            int originY;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    x = event.getRawX();
                    y = event.getRawY();
                    originX = params.x;
                    originY = params.y;
                } else if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
                    params.x = originX + Math.round(event.getRawX() - x);
                    params.y = originY + Math.round(event.getRawY() - y);
                    clampPosition();
                } else if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                    v.performClick();
                }
                return true;
            }
        });
    }

    private void bindPad(View pad) {
        ScaleGestureDetector detector = new ScaleGestureDetector(context,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(ScaleGestureDetector d) {
                        host.zoomBy(d.getScaleFactor());
                        return true;
                    }
                });
        pad.setOnTouchListener(new View.OnTouchListener() {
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

    private void clampPosition() {
        if (!attached || panel.getHeight() == 0) {
            return;
        }
        screenWidth = context.getResources().getDisplayMetrics().widthPixels;
        screenHeight = context.getResources().getDisplayMetrics().heightPixels;
        params.x = Math.max(0, Math.min(params.x, screenWidth - panel.getWidth()));
        params.y = Math.max(insetTop,
                Math.min(params.y, screenHeight - insetBottom - panel.getHeight()));
        windows.updateViewLayout(panel, params);
        // 玻璃底按视图在屏幕上的真实位置取壁纸，挪动后要重画
        panel.invalidate();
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
        view.setBackgroundResource(R.drawable.edit_tool_bg);
        view.setOnClickListener(v -> click.run());
        return view;
    }

    private LinearLayout.LayoutParams cell() {
        LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, dp(48), 1f);
        cell.setMargins(dp(2), dp(4), dp(2), 0);
        return cell;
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
