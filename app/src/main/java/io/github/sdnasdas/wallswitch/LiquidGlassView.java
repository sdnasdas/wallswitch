package io.github.sdnasdas.wallswitch;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RecordingCanvas;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.util.AttributeSet;
import android.util.Log;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;

import com.google.android.material.navigation.NavigationBarView;

/**
 * 胶囊底栏的液态玻璃：轻模糊 + 边缘透镜折射 + 白色高光边（Android 13+）；
 * 选中项是一块放大下方内容的玻璃，切换时滑动拉伸。低版本退回不透明的纯色胶囊。
 */
public class LiquidGlassView extends FrameLayout {

    private final Paint fallback = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fallbackRim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF pillRect = new RectF();
    private final float[] appliedLens = {Float.NaN, 0f, 0f, 0f, 0f};
    private final int[] here = new int[2];
    private final int[] there = new int[2];
    private GlassSource source;
    private RenderNode glassNode;
    private RuntimeShader shader;
    private int target = -1;
    private float fromX;
    private float shownX = Float.NaN;
    private float progress = 1f;
    private float stretch;
    private ValueAnimator slide;

    public LiquidGlassView(Context context, AttributeSet attrs) {
        super(context, attrs);
        setWillNotDraw(false);
        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), view.getHeight() / 2f);
            }
        });
        setClipToOutline(true);
        fallback.setColor(context.getColor(R.color.nav_glass_fallback));
        fallbackRim.setStyle(Paint.Style.STROKE);
        fallbackRim.setStrokeWidth(dp(1));
        fallbackRim.setColor(context.getColor(R.color.nav_glass_fallback_rim));
        pill.setColor(context.getColor(R.color.nav_glass_pill));
    }

    void setSource(GlassSource source) {
        this.source = source;
        source.setListener(this);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        buildGlass(w, h);
    }

    private void buildGlass(int w, int h) {
        shader = null;
        appliedLens[0] = Float.NaN;
        if (Build.VERSION.SDK_INT < 33 || w == 0 || h == 0) {
            return;
        }
        Context c = getContext();
        shader = LiquidGlass.createShader(c, w, h, h / 2f,
                c.getColor(R.color.nav_glass_tint), false, 0f);
        if (shader == null) {
            return;
        }
        if (glassNode == null) {
            glassNode = new RenderNode("liquid-glass");
        }
        LiquidGlass.applyEffect(glassNode, shader, c);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        boolean hasPill = updatePill(h);
        if (!drawGlass(canvas, w, h, hasPill)) {
            float inset = dp(1) / 2f;
            rect.set(inset, inset, w - inset, h - inset);
            canvas.drawRoundRect(rect, h / 2f, h / 2f, fallback);
            canvas.drawRoundRect(rect, h / 2f, h / 2f, fallbackRim);
        }
        if (hasPill) {
            float r = pillRect.height() / 2f;
            canvas.drawRoundRect(pillRect, r, r, pill);
        }
    }

    private boolean drawGlass(Canvas canvas, int w, int h, boolean hasPill) {
        if (Build.VERSION.SDK_INT < 33 || shader == null || source == null || source.node() == null
                || !canvas.isHardwareAccelerated()) {
            return false;
        }
        float mag = hasPill ? 0.05f + 0.2f * stretch : 0f;
        float l = hasPill ? pillRect.left : 0f;
        float t = hasPill ? pillRect.top : 0f;
        float r = hasPill ? pillRect.right : 0f;
        float b = hasPill ? pillRect.bottom : 0f;
        if (appliedLens[0] != l || appliedLens[1] != t || appliedLens[2] != r
                || appliedLens[3] != b || appliedLens[4] != mag) {
            LiquidGlass.setLens(shader, l, t, r, b, mag);
            LiquidGlass.applyEffect(glassNode, shader, getContext());
            appliedLens[0] = l;
            appliedLens[1] = t;
            appliedLens[2] = r;
            appliedLens[3] = b;
            appliedLens[4] = mag;
        }
        return LiquidGlass.drawGlass(canvas, this, source, glassNode, shader, w, h,
                R.color.page_bg, here, there);
    }

    /** 算出选中玻璃块这一帧的位置，选中项变了就起滑动动画。没有可指的项返回 false。 */
    private boolean updatePill(int h) {
        if (getChildCount() == 0 || !(getChildAt(0) instanceof NavigationBarView nav)
                || !(nav.getChildAt(0) instanceof ViewGroup items)) {
            return false;
        }
        int checked = -1;
        Menu menu = nav.getMenu();
        for (int i = 0; i < menu.size(); i++) {
            if (menu.getItem(i).isChecked()) {
                checked = i;
                break;
            }
        }
        if (checked < 0 || checked >= items.getChildCount()) {
            return false;
        }
        View item = items.getChildAt(checked);
        if (item.getWidth() == 0) {
            return false;
        }
        float center = nav.getLeft() + items.getLeft() + item.getLeft() + item.getWidth() / 2f;
        if (checked != target) {
            target = checked;
            if (Float.isNaN(shownX) || !ValueAnimator.areAnimatorsEnabled()) {
                fromX = center;
                progress = 1f;
            } else {
                fromX = shownX;
                startSlide();
            }
        }
        float x = fromX + (center - fromX) * progress;
        shownX = x;
        float width = (item.getWidth() - dp(12)) * (1f + 0.3f * stretch);
        float height = Math.min(h - dp(2), (h - dp(8)) * (1f + 0.1f * stretch));
        pillRect.set(x - width / 2f, (h - height) / 2f, x + width / 2f, (h + height) / 2f);
        return true;
    }

    private void startSlide() {
        if (slide != null) {
            slide.cancel();
        }
        progress = 0f;
        slide = ValueAnimator.ofFloat(0f, 1f);
        slide.setDuration(380);
        slide.setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f));
        slide.addUpdateListener(a -> {
            progress = (float) a.getAnimatedValue();
            stretch = (float) Math.sin(Math.PI * a.getAnimatedFraction());
            invalidate();
        });
        slide.start();
    }

    // 选中态变化只让底栏子项重录，这里接住后重画指示块。
    @Override
    public void onDescendantInvalidated(View child, View target) {
        super.onDescendantInvalidated(child, target);
        invalidate();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (slide != null) {
            slide.cancel();
            slide = null;
        }
        progress = 1f;
        stretch = 0f;
        super.onDetachedFromWindow();
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
