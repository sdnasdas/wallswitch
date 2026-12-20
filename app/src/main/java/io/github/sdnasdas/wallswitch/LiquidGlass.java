package io.github.sdnasdas.wallswitch;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RecordingCanvas;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.util.Log;
import android.view.View;

/**
 * 全应用液态玻璃的唯一公共实现：统一的 AGSL 着色器、默认模糊/折射/高光参数、
 * RenderNode 取样和低版本降级描边。各玻璃控件只按自身风格传 tint、圆角/形状参数，
 * 后续视觉调优与性能优化都在这里改一次，新加控件也直接用同一套逻辑。
 */
final class LiquidGlass {

    private static final String TAG = "LiquidGlass";

    // 统一默认参数（dp / 强度）：所有玻璃控件共用
    static final float BLUR_DP = 6f;
    static final float BAND_DP = 9f;
    static final float STRENGTH_DP = 7f;

    private static final String SHADER =
            "uniform shader content;\n"
            + "uniform float2 size;\n"
            + "uniform float radius;\n"
            + "uniform float band;\n"
            + "uniform float strength;\n"
            + "uniform float4 tint;\n"
            + "uniform float highlight;\n"
            + "uniform float shade;\n"
            + "uniform float4 lens;\n"
            + "uniform float lensMag;\n"
            + "uniform float bottomSquare;\n"
            + "float roundRect(float2 p, float2 h, float r) {\n"
            + "    float rr = (bottomSquare > 0.5 && p.y > 0.0) ? 0.0 : r;\n"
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
            + "    float2 lh = (lens.zw - lens.xy) * 0.5;\n"
            + "    float2 lc = lens.xy + lh;\n"
            + "    float lr = max(min(lh.x, lh.y), 1.0);\n"
            + "    float ld = roundRect(coord - lc, lh, min(lh.x, lh.y));\n"
            + "    if (lensMag > 0.0001 && ld < 0.0) {\n"
            + "        float k = clamp(-ld / lr, 0.0, 1.0);\n"
            + "        src = lc + (src - lc) * (1.0 - lensMag * (0.4 + 0.6 * k));\n"
            + "    }\n"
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

    private LiquidGlass() {
    }

    static float dp(Context context, float value) {
        return value * context.getResources().getDisplayMetrics().density;
    }

    /**
     * 创建统一着色器并填入默认参数。
     *
     * @param tintColor     各控件自己的玻璃着色（舞台/抽屉/底栏/按钮各有风格色）
     * @param squareBottom  true 时底边两角为直角（详情抽屉只圆上方两角）
     */
    static RuntimeShader createShader(Context context, int width, int height, float radius,
                                      int tintColor, boolean squareBottom) {
        return createShader(context, width, height, radius, tintColor, squareBottom, 1f);
    }

    /**
     * 同上；highlightScale 控制边缘高光强度（1 = 默认玻璃；0 = 关闭亮边）。
     * 按钮等深色玻璃可用 0 保留模糊/折射/着色但不再出现白边。
     */
    static RuntimeShader createShader(Context context, int width, int height, float radius,
                                      int tintColor, boolean squareBottom, float highlightScale) {
        if (Build.VERSION.SDK_INT < 33) {
            return null;
        }
        try {
            RuntimeShader shader = new RuntimeShader(SHADER);
            shader.setFloatUniform("size", width, height);
            shader.setFloatUniform("radius", radius);
            shader.setFloatUniform("band", dp(context, BAND_DP));
            shader.setFloatUniform("strength", dp(context, STRENGTH_DP));
            shader.setFloatUniform("tint",
                    Color.red(tintColor) / 255f, Color.green(tintColor) / 255f,
                    Color.blue(tintColor) / 255f, Color.alpha(tintColor) / 255f);
            // 高光强度沿用主题资源：白天是明显的玻璃高光，深色模式只有很淡的一道
            // （之前写死固定值会把深色模式首页原本很淡的边缘高亮成白边）
            shader.setFloatUniform("highlight",
                    Color.alpha(context.getColor(R.color.nav_glass_highlight)) / 255f
                            * Math.max(0f, highlightScale));
            shader.setFloatUniform("shade",
                    Color.alpha(context.getColor(R.color.nav_glass_shade)) / 255f);
            shader.setFloatUniform("lens", 0f, 0f, 0f, 0f);
            shader.setFloatUniform("lensMag", 0f);
            shader.setFloatUniform("bottomSquare", squareBottom ? 1f : 0f);
            return shader;
        } catch (IllegalArgumentException e) {
            Log.w(TAG, "glass shader unavailable", e);
            return null;
        }
    }

    /** 底栏选中放大镜参数（其余控件保持默认全 0，不产生额外效果）。 */
    static void setLens(RuntimeShader shader, float left, float top, float right, float bottom,
                        float magnitude) {
        if (shader == null) {
            return;
        }
        shader.setFloatUniform("lens", left, top, right, bottom);
        shader.setFloatUniform("lensMag", magnitude);
    }

    /** 把着色器 + 统一模糊半径挂到 RenderNode 上。 */
    static void applyEffect(RenderNode node, RuntimeShader shader, Context context) {
        if (node == null || shader == null || Build.VERSION.SDK_INT < 33) {
            return;
        }
        float blurRadius = dp(context, BLUR_DP);
        RenderEffect blur = RenderEffect.createBlurEffect(blurRadius, blurRadius,
                Shader.TileMode.CLAMP);
        node.setRenderEffect(RenderEffect.createChainEffect(
                RenderEffect.createRuntimeShaderEffect(shader, "content"), blur));
    }

    /** 把 {@link GlassSource} 录下的背景实时采样进 RenderNode 并画到 canvas。 */
    static boolean drawGlass(Canvas canvas, View host, GlassSource source, RenderNode node,
                             RuntimeShader shader, int w, int h, int baseColorRes,
                             int[] here, int[] there) {
        if (Build.VERSION.SDK_INT < 33 || shader == null || source == null || source.node() == null
                || node == null || !canvas.isHardwareAccelerated()) {
            return false;
        }
        host.getLocationInWindow(here);
        source.getLocationInWindow(there);
        node.setPosition(0, 0, w, h);
        RecordingCanvas recording = node.beginRecording();
        recording.drawColor(host.getContext().getColor(baseColorRes));
        recording.translate(there[0] - here[0], there[1] - here[1]);
        recording.drawRenderNode(source.node());
        node.endRecording();
        canvas.drawRenderNode(node);
        return true;
    }

    /** 低版本降级路径的统一描边：顶亮底暗的细渐变，不再有突兀白边。 */
    static void buildFallbackRim(Paint rim, Context context, int height) {
        buildFallbackRim(rim, context, height, 1f);
    }

    static void buildFallbackRim(Paint rim, Context context, int height, float alphaScale) {
        if (rim == null || height <= 0) {
            return;
        }
        if (alphaScale <= 0f) {
            rim.setShader(null);
            rim.setColor(Color.TRANSPARENT);
            return;
        }
        int strong = context.getColor(R.color.image_control_bg);
        int a = Math.round(Color.alpha(strong) * alphaScale);
        int b = Math.round(a / 3f);
        int top = Color.argb(a, Color.red(strong), Color.green(strong), Color.blue(strong));
        int bottom = Color.argb(b, Color.red(strong), Color.green(strong), Color.blue(strong));
        rim.setShader(new LinearGradient(0f, 0f, 0f, height, top, bottom, Shader.TileMode.CLAMP));
    }
}
