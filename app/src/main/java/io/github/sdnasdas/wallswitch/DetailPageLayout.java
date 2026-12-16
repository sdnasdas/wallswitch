package io.github.sdnasdas.wallswitch;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.widget.FrameLayout;

/**
 * 单张详情页的根容器：在抽屉收起时识别「上滑」打开详细信息抽屉。
 * 横向手势照旧交给 ViewPager2；抽屉展开后的横向/竖向手势由 {@link DetailInfoDrawer} 自己分流。
 */
public class DetailPageLayout extends FrameLayout {

    private DetailInfoDrawer drawer;
    private Runnable onOpenDrawer;
    private boolean swipeUpEnabled = true;
    private boolean consuming;
    private float downX;
    private float downY;
    private final float threshold;

    public DetailPageLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
        threshold = 36f * context.getResources().getDisplayMetrics().density;
    }

    void bind(DetailInfoDrawer drawer, Runnable onOpenDrawer) {
        this.drawer = drawer;
        this.onOpenDrawer = onOpenDrawer;
    }

    void setSwipeUpEnabled(boolean enabled) {
        swipeUpEnabled = enabled;
        if (!enabled) {
            consuming = false;
        }
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        if (!swipeUpEnabled || drawer == null || drawer.isOpen() || onOpenDrawer == null) {
            return false;
        }
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            downX = ev.getX();
            downY = ev.getY();
            consuming = false;
            return false;
        }
        if (action == MotionEvent.ACTION_MOVE && !consuming) {
            float dx = ev.getX() - downX;
            float dy = ev.getY() - downY;
            if (dy < -threshold && -dy > Math.abs(dx) * 1.25f) {
                consuming = true;
                onOpenDrawer.run();
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (consuming) {
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                consuming = false;
            }
            return true;
        }
        return super.onTouchEvent(ev);
    }
}
