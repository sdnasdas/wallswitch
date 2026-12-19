package io.github.sdnasdas.wallswitch;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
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
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.LinearLayout;

/**
 * 舞台上的液态玻璃小控件（分面胶囊 / 切换日志圆 / 「⋯」圆 / 沉浸态编辑圆）。
 *
 * <p><b>Android 13+</b>：与底栏胶囊同一套 AGSL 着色器 —— 背景层（{@link GlassSource} 录下的 RenderNode）
 * 先轻模糊，再按边缘法线向内折射；高光沿「法线 · 光源方向」连续变化（顶亮、底暗、两侧平滑过渡，
 * 没有硬切），背光侧再压一道暗边。内容实时取，换图淡入淡出时玻璃里也跟着变。
 *
 * <p><b>Android 12 及以下</b>：没有运行时着色器，退回「预模糊位图取块 + 半透明叠色 + 沿轮廓的渐变描边」。
 */
public class StageGlassView extends LinearLayout {

    private static final String TAG = "StageGlass";
    // 与 LiquidGlassView 同一套边缘折射 + 连续高光，去掉了底栏那颗「选中放大镜」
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
            + "    float2 q = abs(p) - h + r;\n"
            + "    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;\n"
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

    private StageBackdrop backdrop;
    private GlassSource source;
    private RenderNode glassNode;
    private RuntimeShader shader;
    private RenderEffect blur;
    /** 默认 -1：维持圆形 / 胶囊；菜单可指定固定的圆角矩形半径。 */
    private float cornerRadiusPx = -1f;
    private final Paint blurPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint overlay = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bounds = new RectF();
    private final int[] here = new int[2];
    private final int[] there = new int[2];

    public StageGlassView(Context context) {
        this(context, null);
    }

    public StageGlassView(Context context, AttributeSet attrs) {
        super(context, attrs);
        // ViewGroup 默认不画自己；玻璃底要画在子图标下面
        setWillNotDraw(false);
        setOrientation(HORIZONTAL);
        // 着色器在轮廓外直接回落到背景原图，靠轮廓裁掉；降级路径画的本来就是圆角矩形，不受影响
        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), glassRadius());
            }
        });
        setClipToOutline(true);
        overlay.setColor(context.getColor(R.color.image_tool_bg));
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(dp(1));
    }

    void setBackdrop(StageBackdrop backdrop) {
        this.backdrop = backdrop;
        invalidate();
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

    void setCornerRadiusPx(float radiusPx) {
        float radius = Math.max(0f, radiusPx);
        if (cornerRadiusPx == radius) {
            return;
        }
        cornerRadiusPx = radius;
        if (getWidth() > 0 && getHeight() > 0) {
            buildGlass(getWidth(), getHeight());
        }
        invalidateOutline();
        invalidate();
    }

    private float glassRadius() {
        float radius = cornerRadiusPx < 0f ? getHeight() / 2f : cornerRadiusPx;
        return Math.min(radius, Math.min(getWidth(), getHeight()) / 2f);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        buildGlass(w, h);
        buildRim(h);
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
            s.setFloatUniform("radius", glassRadius());
            s.setFloatUniform("band", dp(9));
            s.setFloatUniform("strength", dp(7));
            s.setFloatUniform("tint", Color.red(tint) / 255f, Color.green(tint) / 255f,
                    Color.blue(tint) / 255f, Color.alpha(tint) / 255f);
            s.setFloatUniform("highlight",
                    Color.alpha(c.getColor(R.color.nav_glass_highlight)) / 255f);
            s.setFloatUniform("shade", Color.alpha(c.getColor(R.color.nav_glass_shade)) / 255f);
            float radius = dp(6);
            blur = RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP);
            if (glassNode == null) {
                glassNode = new RenderNode("stage-glass");
            }
            // 先模糊再进着色器：content 拿到的就是模糊后的背景
            glassNode.setRenderEffect(RenderEffect.createChainEffect(
                    RenderEffect.createRuntimeShaderEffect(s, "content"), blur));
            shader = s;
        } catch (IllegalArgumentException e) {
            Log.w(TAG, "glass shader unavailable", e);
        }
    }

    /** 降级路径的描边：从顶到底的渐变（顶亮底暗），不再只画上半圈，中线处没有硬切。 */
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
        float inset = dp(0.5f);
        bounds.set(inset, inset, w - inset, h - inset);
        float radius = glassRadius();
        drawBlurredBackdrop(canvas, w, h, radius);
        canvas.drawRoundRect(bounds, radius, radius, overlay);
        canvas.drawRoundRect(bounds, radius, radius, rim);
    }

    /** Android 13+：把背景层录进自己的 RenderNode，交给着色器折射 + 高光。条件不够返回 false 走降级。 */
    private boolean drawGlass(Canvas canvas, int w, int h) {
        if (Build.VERSION.SDK_INT < 33 || shader == null || source == null || source.node() == null
                || !canvas.isHardwareAccelerated()) {
            return false;
        }
        getLocationInWindow(here);
        source.getLocationInWindow(there);
        glassNode.setPosition(0, 0, w, h);
        RecordingCanvas recording = glassNode.beginRecording();
        recording.drawColor(getContext().getColor(R.color.now_card_bg));
        recording.translate(there[0] - here[0], there[1] - here[1]);
        recording.drawRenderNode(source.node());
        glassNode.endRecording();
        canvas.drawRenderNode(glassNode);
        return true;
    }

    /** 按自己在舞台里的位置，从预模糊位图里取对应那一块（位图与舞台同尺寸，线性换算即可）。 */
    private void drawBlurredBackdrop(Canvas canvas, int w, int h, float radius) {
        Bitmap blur = backdrop == null ? null : backdrop.bitmap;
        View stage = backdrop == null ? null : backdrop.stage;
        if (blur == null || blur.isRecycled() || stage == null) {
            return;
        }
        blurPaint.setColorFilter(BrightnessFilter.colorFilter(backdrop.brightness));
        int stageWidth = stage.getWidth();
        int stageHeight = stage.getHeight();
        if (stageWidth <= 0 || stageHeight <= 0) {
            return;
        }
        stage.getLocationInWindow(there);
        getLocationInWindow(here);
        float kx = blur.getWidth() / (float) stageWidth;
        float ky = blur.getHeight() / (float) stageHeight;
        int left = here[0] - there[0];
        int top = here[1] - there[1];
        int srcWidth = Math.round(w * kx);
        int srcHeight = Math.round(h * ky);
        if (srcWidth <= 0 || srcHeight <= 0) {
            return;
        }
        // 把位图里对应那一块平移缩放到自己身上，用圆角矩形直接画（省掉 clipPath，圆角也更干净）
        BitmapShader shader = new BitmapShader(blur, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        Matrix matrix = new Matrix();
        matrix.setScale(w / (float) srcWidth, h / (float) srcHeight);
        matrix.postTranslate(-Math.round(left * kx) * w / (float) srcWidth,
                -Math.round(top * ky) * h / (float) srcHeight);
        shader.setLocalMatrix(matrix);
        blurPaint.setShader(shader);
        canvas.drawRoundRect(bounds, radius, radius, blurPaint);
        blurPaint.setShader(null);
        blurPaint.setColorFilter(null);
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }
}
