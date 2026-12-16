package io.github.sdnasdas.wallswitch;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RecordingCanvas;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.util.AttributeSet;
import android.util.Log;
import android.view.ContextThemeWrapper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.widget.NestedScrollView;

/**
 * 单张详情页上滑打开的「详细信息」抽屉。
 *
 * <p>高度固定为父容器（整屏）的一半，只靠 translationY 显隐；内容区是独立的竖向滚动，
 * 不会把抽屉拉高。背景走与舞台同一套 AGSL 液态玻璃着色器（只圆上方两角），
 * 直接采样 {@link GlassSource} 录下的下方整层详情内容；Android 13 以下退回暗底 + 渐变描边。
 *
 * <p>抽屉展开时：内容区只做竖向滚动；滚动到顶后继续下滑（或拖顶部把手行）跟随手指下移收起。
 * 横向翻页不经过抽屉区域，只在上方露出的图片区域交给 ViewPager2。
 */
public class DetailInfoDrawer extends LinearLayout {

    private static final String TAG = "DetailInfoDrawer";
    /** 抽屉占父容器（整屏）高度的比例；先暂定一半，之后要调只改这里。 */
    private static final float HEIGHT_FRACTION = 0.5f;

    private static final String SHADER =
            "uniform shader content;\n"
            + "uniform float2 size;\n"
            + "uniform float radius;\n"
            + "uniform float band;\n"
            + "uniform float strength;\n"
            + "uniform float4 tint;\n"
            + "uniform float highlight;\n"
            + "uniform float shade;\n"
            + "float roundRect(float2 p, float2 h, float r) {\n"
            + "    float rr = p.y > 0.0 ? 0.0 : r;\n"
            + "    float2 q = abs(p) - h + rr;\n"
            + "    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - rr;\n"
            + "}\n"
            + "half4 main(float2 coord) {\n"
            + "    float2 h = size * 0.5;\n"
            + "    float2 p = coord - h;\n"
            + "    float d = roundRect(p, h, radius);\n"
            + "    if (d > 0.0) {\n"
            + "        return content.eval(coord);\n"
            + "    }\n"
            + "    float2 n = float2(\n"
            + "        roundRect(p + float2(1.0, 0.0), h, radius) - roundRect(p - float2(1.0, 0.0), h, radius),\n"
            + "        roundRect(p + float2(0.0, 1.0), h, radius) - roundRect(p - float2(0.0, 1.0), h, radius));\n"
            + "    n = n / max(length(n), 0.0001);\n"
            + "    float edge = 1.0 - clamp(-d / band, 0.0, 1.0);\n"
            + "    edge = edge * edge;\n"
            + "    float2 src = coord - n * edge * strength;\n"
            + "    src = clamp(src, float2(0.5), size - 0.5);\n"
            + "    float4 c = float4(content.eval(src));\n"
            + "    c.rgb = mix(c.rgb, tint.rgb, tint.a);\n"
            + "    float line = 1.0 - smoothstep(0.0, 1.6, -d);\n"
            + "    float lit = clamp(dot(n, float2(-0.35, -0.94)), 0.0, 1.0);\n"
            + "    float back = clamp(dot(n, float2(0.35, 0.94)), 0.0, 1.0);\n"
            + "    c.rgb += highlight * (line * (0.55 + 0.45 * lit) + 0.15 * edge * lit);\n"
            + "    c.rgb -= shade * edge * back;\n"
            + "    return half4(half3(clamp(c.rgb, 0.0, 1.0)), 1.0);\n"
            + "}\n";

    private final Paint fallback = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path outlinePath = new Path();
    private final int[] here = new int[2];
    private final int[] there = new int[2];
    private final float cornerRadiusPx;
    private final int touchSlop;
    private final Context contentContext;

    private GlassSource source;
    private RenderNode glassNode;
    private RuntimeShader shader;
    private RenderEffect blur;

    private View handleRow;
    private View closeButton;
    private NestedScrollView scroll;
    private View content;

    private boolean open;
    private int infoRequest;
    private ValueAnimator slide;

    private float touchDownX;
    private float touchDownY;
    private boolean downInHandle;
    private boolean contentDragging;

    private boolean draggingHandle;
    private float dragStartY;
    private float dragStartTranslation;

    public DetailInfoDrawer(Context context, AttributeSet attrs) {
        super(context, attrs);
        setWillNotDraw(false);
        setOrientation(VERTICAL);
        // 抽屉区域自己消费点击/手势，不让横向触摸漏到下层 ViewPager2
        setClickable(true);
        cornerRadiusPx = dp(28);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        contentContext = new ContextThemeWrapper(context, R.style.ThemeOverlay_Ws_DetailDrawer);
        fallback.setColor(context.getColor(R.color.now_card_bg));
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(dp(1));
        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                if (view.getWidth() > 0 && view.getHeight() > 0) {
                    outline.setPath(outlinePath);
                }
            }
        });
        setClipToOutline(true);
    }

    @Override
    protected void onFinishInflate() {
        super.onFinishInflate();
        handleRow = findViewById(R.id.detail_info_handle);
        closeButton = findViewById(R.id.detail_info_close);
        scroll = findViewById(R.id.detail_info_scroll);
        content = findViewById(R.id.info_content);
        bindHandle();
        if (closeButton != null) {
            closeButton.setOnClickListener(v -> close(true));
        }
        styleStaticContent();
    }

    private void styleStaticContent() {
        if (content == null) {
            return;
        }
        Context c = getContext();
        ((TextView) content.findViewById(R.id.info_title)).setTextColor(c.getColor(R.color.image_ink));
        ((TextView) content.findViewById(R.id.info_summary))
                .setTextColor(c.getColor(R.color.image_ink_dim));
        ((TextView) content.findViewById(R.id.info_note)).setTextColor(c.getColor(R.color.image_ink_dim));
        content.findViewById(R.id.info_thumb).setBackgroundColor(0x1FFFFFFF);
    }

    void setSource(GlassSource source) {
        if (this.source == source) {
            return;
        }
        if (this.source != null) {
            this.source.removeListener(this);
        }
        this.source = source;
        if (source != null) {
            source.setListener(this);
        }
        invalidate();
    }

    boolean isOpen() {
        return open;
    }

    void open() {
        if (open) {
            return;
        }
        open = true;
        boolean wasHidden = getVisibility() != VISIBLE;
        cancelSlide();
        if (wasHidden) {
            setVisibility(VISIBLE);
            setTranslationY(hiddenY());
        }
        animateTo(0f, 280, false);
    }

    void close(boolean animated) {
        if (!open && getVisibility() != VISIBLE) {
            return;
        }
        open = false;
        contentDragging = false;
        draggingHandle = false;
        cancelSlide();
        float hidden = hiddenY();
        if (!animated) {
            setTranslationY(hidden);
            setVisibility(GONE);
            return;
        }
        animateTo(hidden, 220, true);
    }

    /** 逐帧改 translationY 并主动重绘：玻璃底按视图当前在屏位置取背景，不能只靠属性动画的合成位移。 */
    private void animateTo(float target, long duration, boolean hideAtEnd) {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            setTranslationY(target);
            invalidate();
            if (hideAtEnd && !open) {
                setVisibility(GONE);
            }
            return;
        }
        ValueAnimator anim = ValueAnimator.ofFloat(getTranslationY(), target);
        anim.setDuration(duration);
        anim.setInterpolator(new DecelerateInterpolator(2f));
        anim.addUpdateListener(a -> {
            setTranslationY((float) a.getAnimatedValue());
            invalidate();
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (slide == animation) {
                    slide = null;
                    if (hideAtEnd && !open) {
                        setVisibility(GONE);
                    }
                }
            }
        });
        slide = anim;
        anim.start();
    }

    private void cancelSlide() {
        if (slide != null) {
            ValueAnimator old = slide;
            slide = null;
            old.cancel();
        }
    }

    /** 给当前这张拉详细信息：立即先清成「读取中」，后台读完再填。 */
    void showInfo(WallpaperStore.Item item) {
        if (item == null || content == null || scroll == null) {
            return;
        }
        final int request = ++infoRequest;
        final Context app = getContext().getApplicationContext();
        showLoading();
        new Thread(() -> {
            final WallpaperInfo info = WallpaperInfo.collect(app, item);
            final Bitmap thumb = WallpaperStore.getThumb(app, item.id);
            post(() -> {
                if (request != infoRequest || !open || !isAttachedToWindow()) {
                    return;
                }
                WallpaperInfoSheet.bind(contentContext, content, info, thumb);
                scroll.scrollTo(0, 0);
            });
        }, "detail-info").start();
    }

    private void showLoading() {
        ((ImageView) content.findViewById(R.id.info_thumb)).setImageBitmap(null);
        ((TextView) content.findViewById(R.id.info_summary)).setText(R.string.detail_info_loading);
        ((android.view.ViewGroup) content.findViewById(R.id.info_groups)).removeAllViews();
        scroll.scrollTo(0, 0);
    }

    private void bindHandle() {
        if (handleRow == null) {
            return;
        }
        handleRow.setOnTouchListener((v, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (!open) {
                        return false;
                    }
                    cancelSlide();
                    dragStartY = ev.getRawY();
                    dragStartTranslation = getTranslationY();
                    draggingHandle = true;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (!draggingHandle) {
                        return false;
                    }
                    float dy = ev.getRawY() - dragStartY;
                    setTranslationY(Math.max(0f, Math.min(hiddenY(), dragStartTranslation + dy)));
                    invalidate();
                    return true;
                case MotionEvent.ACTION_UP:
                    if (!draggingHandle) {
                        return false;
                    }
                    draggingHandle = false;
                    if (getTranslationY() > hiddenY() * 0.22f) {
                        close(true);
                    } else {
                        settleBack();
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    if (!draggingHandle) {
                        return false;
                    }
                    draggingHandle = false;
                    if (open) {
                        settleBack();
                    }
                    return true;
            }
            return false;
        });
    }

    private void settleBack() {
        if (!open) {
            return;
        }
        animateTo(0f, 180, false);
    }

    private float hiddenY() {
        View parent = (View) getParent();
        if (parent != null && parent.getHeight() > 0) {
            return parent.getHeight() * HEIGHT_FRACTION;
        }
        if (getHeight() > 0) {
            return getHeight();
        }
        return getResources().getDisplayMetrics().heightPixels * HEIGHT_FRACTION;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int parentHeight = MeasureSpec.getSize(heightMeasureSpec);
        int height = Math.round(parentHeight * HEIGHT_FRACTION);
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        buildOutlinePath(w, h);
        buildGlass(w, h);
        buildRim(h);
        invalidateOutline();
    }

    private void buildOutlinePath(int w, int h) {
        float r = Math.min(cornerRadiusPx, Math.min(w, h) / 2f);
        outlinePath.reset();
        outlinePath.moveTo(0f, r);
        outlinePath.quadTo(0f, 0f, r, 0f);
        outlinePath.lineTo(w - r, 0f);
        outlinePath.quadTo(w, 0f, w, r);
        outlinePath.lineTo(w, h);
        outlinePath.lineTo(0f, h);
        outlinePath.close();
    }

    private void buildGlass(int w, int h) {
        shader = null;
        if (Build.VERSION.SDK_INT < 33 || w == 0 || h == 0) {
            return;
        }
        Context c = getContext();
        int tint = c.getColor(R.color.image_tool_bg);
        try {
            RuntimeShader s = new RuntimeShader(SHADER);
            s.setFloatUniform("size", w, h);
            s.setFloatUniform("radius", cornerRadiusPx);
            s.setFloatUniform("band", dp(10));
            s.setFloatUniform("strength", dp(8));
            s.setFloatUniform("tint", Color.red(tint) / 255f, Color.green(tint) / 255f,
                    Color.blue(tint) / 255f, Color.alpha(tint) / 255f);
            s.setFloatUniform("highlight",
                    Color.alpha(c.getColor(R.color.nav_glass_highlight)) / 255f);
            s.setFloatUniform("shade", Color.alpha(c.getColor(R.color.nav_glass_shade)) / 255f);
            float radius = dp(8);
            blur = RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP);
            if (glassNode == null) {
                glassNode = new RenderNode("detail-info-glass");
            }
            glassNode.setRenderEffect(RenderEffect.createChainEffect(
                    RenderEffect.createRuntimeShaderEffect(s, "content"), blur));
            shader = s;
        } catch (IllegalArgumentException e) {
            Log.w(TAG, "glass shader unavailable", e);
        }
    }

    /** 降级路径的描边：从顶到底的渐变（顶亮底暗）。 */
    private void buildRim(int h) {
        if (h <= 0) {
            return;
        }
        int strong = getContext().getColor(R.color.image_control_bg);
        int weak = Color.argb(Color.alpha(strong) / 3, Color.red(strong), Color.green(strong),
                Color.blue(strong));
        rim.setShader(new LinearGradient(0f, 0f, 0f, h, strong, weak, Shader.TileMode.CLAMP));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        if (drawGlass(canvas, w, h)) {
            return;
        }
        canvas.drawPath(outlinePath, fallback);
        canvas.drawPath(outlinePath, rim);
    }

    private boolean drawGlass(Canvas canvas, int w, int h) {
        if (Build.VERSION.SDK_INT < 33 || shader == null || source == null || source.node() == null
                || !canvas.isHardwareAccelerated()) {
            return false;
        }
        getLocationInWindow(here);
        source.getLocationInWindow(there);
        glassNode.setPosition(0, 0, w, h);
        RecordingCanvas recording = glassNode.beginRecording();
        recording.drawColor(getContext().getColor(R.color.viewer_bg));
        recording.translate(there[0] - here[0], there[1] - here[1]);
        recording.drawRenderNode(source.node());
        glassNode.endRecording();
        canvas.drawRenderNode(glassNode);
        return true;
    }

    // ---- 抽屉内只做竖向滚动；滚动到顶后继续下滑即跟手收起（顶部把手行仍可拖） ----

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            touchDownX = ev.getX();
            touchDownY = ev.getY();
            downInHandle = inHandle(ev.getX(), ev.getY());
            contentDragging = false;
            return false;
        }
        if (!open) {
            return false;
        }
        if (contentDragging) {
            return true;
        }
        if (downInHandle) {
            return false;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            float dx = ev.getX() - touchDownX;
            float dy = ev.getY() - touchDownY;
            if (dy > touchSlop && dy > Math.abs(dx) * 0.5f
                    && (scroll == null || !scroll.canScrollVertically(-1))) {
                contentDragging = true;
                cancelSlide();
                setTranslationY(Math.min(hiddenY(), dy - touchSlop));
                invalidate();
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (!contentDragging) {
            return super.onTouchEvent(ev);
        }
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_MOVE) {
            float dy = ev.getY() - touchDownY;
            setTranslationY(Math.max(0f, Math.min(hiddenY(), dy - touchSlop)));
            invalidate();
            return true;
        }
        if (action == MotionEvent.ACTION_UP) {
            contentDragging = false;
            if (getTranslationY() > hiddenY() * 0.22f) {
                close(true);
            } else {
                settleBack();
            }
            return true;
        }
        if (action == MotionEvent.ACTION_CANCEL) {
            contentDragging = false;
            if (open) {
                settleBack();
            }
            return true;
        }
        return true;
    }

    private boolean inHandle(float x, float y) {
        return handleRow != null
                && x >= handleRow.getLeft() && x < handleRow.getRight()
                && y >= handleRow.getTop() && y < handleRow.getBottom();
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelSlide();
        contentDragging = false;
        draggingHandle = false;
        super.onDetachedFromWindow();
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
