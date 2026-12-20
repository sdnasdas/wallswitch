package io.github.sdnasdas.wallswitch;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.view.View;
import android.view.ViewOutlineProvider;

/**
 * 取景页 / 单张详情页按钮共用的液态玻璃底：
 * Android 13+ 用与舞台同一套 AGSL 边缘折射 + 轻模糊 + 连续高光；低版本退回半透明渐变 + 渐变描边。
 * 在模糊之上统一叠一层较深的着色，保证白色文字/图标压在任意亮暗背景上都清晰可读。
 */
final class LiquidGlassRenderer {

    private final View host;
    private final Paint fallback = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint statePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bounds = new RectF();
    private final int[] here = new int[2];
    private final int[] there = new int[2];

    private GlassSource source;
    private RenderNode glassNode;
    private RuntimeShader shader;
    private float radiusPx;

    LiquidGlassRenderer(View host) {
        this.host = host;
        host.setWillNotDraw(false);
        host.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                if (view.getWidth() > 0 && view.getHeight() > 0) {
                    float r = Math.min(view.getWidth(), view.getHeight()) / 2f;
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), r);
                }
            }
        });
        host.setClipToOutline(true);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(dp(1));
        statePaint.setStyle(Paint.Style.FILL);
    }

    void setSource(GlassSource source) {
        if (this.source == source) {
            return;
        }
        if (this.source != null) {
            this.source.removeListener(host);
        }
        this.source = source;
        if (source != null) {
            source.setListener(host);
        }
        host.invalidate();
    }

    void invalidate() {
        host.invalidate();
    }

    void onSizeChanged(int w, int h, int oldw, int oldh) {
        radiusPx = Math.min(w, h) / 2f;
        buildGlass(w, h);
        buildFallback(w, h);
        host.invalidateOutline();
        host.invalidate();
    }

    private void buildGlass(int w, int h) {
        shader = null;
        if (Build.VERSION.SDK_INT < 33 || w == 0 || h == 0) {
            return;
        }
        Context c = host.getContext();
        shader = LiquidGlass.createShader(c, w, h, Math.min(w, h) / 2f,
                c.getColor(R.color.glass_button_tint), false, 0f);
        if (shader == null) {
            return;
        }
        if (glassNode == null) {
            glassNode = new RenderNode("liquid-glass-button");
        }
        LiquidGlass.applyEffect(glassNode, shader, c);
    }

    private void buildFallback(int w, int h) {
        if (w <= 0 || h <= 0) {
            return;
        }
        Context c = host.getContext();
        fallback.setShader(new LinearGradient(0f, 0f, 0f, h,
                c.getColor(R.color.glass_button_fallback_top),
                c.getColor(R.color.glass_button_fallback_bottom),
                Shader.TileMode.CLAMP));
        LiquidGlass.buildFallbackRim(rim, c, h, 0f);
    }

    /** 画在 host 的 onDraw 最前面（文字/图标在 super.onDraw 里叠在玻璃上）。 */
    void draw(Canvas canvas) {
        int w = host.getWidth();
        int h = host.getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        float radius = Math.min(w, h) / 2f;
        bounds.set(0f, 0f, w, h);
        if (!drawGlass(canvas, w, h)) {
            canvas.drawRoundRect(bounds, radius, radius, fallback);
            float inset = dp(0.5f);
            bounds.inset(inset, inset);
            canvas.drawRoundRect(bounds, Math.max(0f, radius - inset), Math.max(0f, radius - inset), rim);
            bounds.set(0f, 0f, w, h);
        }
        drawStateOverlay(canvas, w, h, radius);
    }

    private boolean drawGlass(Canvas canvas, int w, int h) {
        return LiquidGlass.drawGlass(canvas, host, source, glassNode, shader, w, h,
                R.color.viewer_bg, here, there);
    }

    /** 常态 / 悬停 / 聚焦 / 按下 / 禁用：玻璃不动，只叠一层可读的反馈色，文字与图标始终高对比。 */
    private void drawStateOverlay(Canvas canvas, int w, int h, float radius) {
        int color;
        if (!host.isEnabled()) {
            color = 0x26000000;
        } else if (host.isPressed()) {
            color = 0x30FFFFFF;
        } else if (host.isSelected()) {
            color = 0x24FFFFFF;
        } else if (host.isHovered() || host.isFocused()) {
            color = 0x1CFFFFFF;
        } else {
            color = 0;
        }
        if (color != 0) {
            statePaint.setColor(color);
            canvas.drawRoundRect(bounds, radius, radius, statePaint);
        }
    }

    private float dp(float value) {
        return value * host.getResources().getDisplayMetrics().density;
    }
}
