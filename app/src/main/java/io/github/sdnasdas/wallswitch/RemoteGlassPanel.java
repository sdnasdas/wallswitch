package io.github.sdnasdas.wallswitch;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RecordingCanvas;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.util.Log;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.LinearLayout;

/**
 * 实景预览遥控器的液态玻璃底。
 *
 * <p>遥控器是独立悬浮窗，录不到桌面那一层，所以背景不走 {@link GlassSource}：预览期间桌面画的就是
 * 取景页那张位图（取景框铺满整屏），这里按遥控器在屏幕上的位置取那块壁纸的预模糊副本，
 * 交给与 {@link StageGlassView} 同一套 AGSL 着色器做边缘折射与高光。玻璃里只透出壁纸，
 * 桌面图标与小组件不会出现在里面。
 *
 * <p>Android 12 及以下退回「预模糊位图 + 半透明叠色 + 沿轮廓的渐变描边」。
 */
final class RemoteGlassPanel extends LinearLayout {

    private static final String TAG = "RemoteGlass";
    /** 预模糊底的缩小倍数：整屏壁纸缩到 1/8，拉伸回来本身就是模糊，零实时模糊开销。 */
    private static final int DOWNSCALE = 8;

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

    private final Paint backdropPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint overlay = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bounds = new RectF();
    private final int[] here = new int[2];
    private Bitmap backdrop;
    private RenderNode glassNode;
    private RuntimeShader shader;
    private RenderEffect blur;
    /** 展开态的固定圆角矩形半径；收起态改由 {@link #circular} 决定。 */
    private float cornerRadiusPx;
    private boolean circular;
    private boolean glassEnabled = true;
    private int screenWidth;
    private int screenHeight;

    RemoteGlassPanel(Context context) {
        super(context);
        // ViewGroup 默认不画自己；玻璃底要画在子控件下面
        setWillNotDraw(false);
        screenWidth = getResources().getDisplayMetrics().widthPixels;
        screenHeight = getResources().getDisplayMetrics().heightPixels;
        overlay.setColor(context.getColor(R.color.image_tool_bg));
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(dp(1));
        // 着色器在轮廓外直接回落到背景原图，靠轮廓裁掉；降级路径本来也画圆角矩形
        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), glassRadius());
            }
        });
        setClipToOutline(true);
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

    /** 收起态整块面板是圆的：轮廓（连同投影）跟着变圆，不留方形边。 */
    void setCircular(boolean value) {
        if (circular == value) {
            return;
        }
        circular = value;
        if (getWidth() > 0 && getHeight() > 0) {
            buildGlass(getWidth(), getHeight());
        }
        invalidateOutline();
        invalidate();
    }

    /** 收起成贴边图标时整块面板不画玻璃，只留图标自己。 */
    void setGlassEnabled(boolean enabled) {
        if (glassEnabled == enabled) {
            return;
        }
        glassEnabled = enabled;
        invalidate();
    }

    /** 按 GL 那套映射（取景框铺满整屏）把当前预览重画进预模糊底；拖动缩放时每次调整都会走到。 */
    void updateBackdrop(Bitmap src, float[] rect) {
        if (src == null || src.isRecycled() || rect == null || rect.length < 4
                || rect[2] <= rect[0] || rect[3] <= rect[1]) {
            return;
        }
        screenWidth = getResources().getDisplayMetrics().widthPixels;
        screenHeight = getResources().getDisplayMetrics().heightPixels;
        int w = Math.max(1, screenWidth / DOWNSCALE);
        int h = Math.max(1, screenHeight / DOWNSCALE);
        if (backdrop == null || backdrop.getWidth() != w || backdrop.getHeight() != h) {
            backdrop = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565);
        }
        Canvas canvas = new Canvas(backdrop);
        canvas.drawColor(Color.BLACK);
        Rect source = new Rect(Math.round(rect[0] * src.getWidth()),
                Math.round(rect[1] * src.getHeight()),
                Math.round(rect[2] * src.getWidth()),
                Math.round(rect[3] * src.getHeight()));
        canvas.drawBitmap(src, source, new RectF(0f, 0f, w, h), backdropPaint);
        invalidate();
    }

    private float glassRadius() {
        float half = Math.min(getWidth(), getHeight()) / 2f;
        return circular ? half : Math.min(cornerRadiusPx, half);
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
                glassNode = new RenderNode("remote-glass");
            }
            // 先模糊再进着色器：content 拿到的就是模糊后的背景
            glassNode.setRenderEffect(RenderEffect.createChainEffect(
                    RenderEffect.createRuntimeShaderEffect(s, "content"), blur));
            shader = s;
        } catch (IllegalArgumentException e) {
            Log.w(TAG, "glass shader unavailable", e);
        }
    }

    /** 降级路径的描边：从顶到底的渐变（顶亮底暗），中线处没有硬切。 */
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
        if (w <= 0 || h <= 0 || !glassEnabled) {
            return;
        }
        // 悬浮窗的 x/y 是在「避开状态栏」那套坐标系里算的，和真实屏幕坐标差一个状态栏高度，
        // 直接拿它去取壁纸会整体错位，所以按视图在屏幕上的真实位置取
        getLocationOnScreen(here);
        if (drawGlass(canvas, w, h)) {
            return;
        }
        float radius = glassRadius();
        float inset = dp(0.5f);
        bounds.set(inset, inset, w - inset, h - inset);
        drawBackdrop(canvas);
        canvas.drawRoundRect(bounds, radius, radius, overlay);
        canvas.drawRoundRect(bounds, radius, radius, rim);
    }

    /** Android 13+：把壁纸那一块录进自己的 RenderNode，交给着色器折射 + 高光。条件不够返回 false 走降级。 */
    private boolean drawGlass(Canvas canvas, int w, int h) {
        if (Build.VERSION.SDK_INT < 33 || shader == null || backdrop == null || glassNode == null
                || !canvas.isHardwareAccelerated()) {
            return false;
        }
        glassNode.setPosition(0, 0, w, h);
        RecordingCanvas recording = glassNode.beginRecording();
        recording.drawColor(getContext().getColor(R.color.now_card_bg));
        recording.translate(-here[0], -here[1]);
        recording.scale(screenWidth / (float) backdrop.getWidth(),
                screenHeight / (float) backdrop.getHeight());
        recording.drawBitmap(backdrop, 0f, 0f, backdropPaint);
        glassNode.endRecording();
        canvas.drawRenderNode(glassNode);
        return true;
    }

    /** 降级路径：直接画壁纸那一块（轮廓裁剪由 setClipToOutline 负责）。 */
    private void drawBackdrop(Canvas canvas) {
        if (backdrop == null) {
            return;
        }
        canvas.save();
        canvas.translate(-here[0], -here[1]);
        canvas.scale(screenWidth / (float) backdrop.getWidth(),
                screenHeight / (float) backdrop.getHeight());
        canvas.drawBitmap(backdrop, 0f, 0f, backdropPaint);
        canvas.restore();
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }
}
