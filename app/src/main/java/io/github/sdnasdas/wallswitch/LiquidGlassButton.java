package io.github.sdnasdas.wallswitch;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;

import androidx.appcompat.widget.AppCompatButton;

/** 取景页 / 详情页统一使用的液态玻璃文字按钮：玻璃底 + 白字阴影，各状态保持清晰可读。 */
public class LiquidGlassButton extends AppCompatButton {

    private LiquidGlassRenderer glass;
    private Drawable centeredIcon;
    private int centeredIconSizePx;

    public LiquidGlassButton(Context context) {
        super(context);
        init();
    }

    public LiquidGlassButton(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public LiquidGlassButton(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        glass = new LiquidGlassRenderer(this);
        setBackgroundColor(Color.TRANSPARENT);
        setStateListAnimator(null);
        setAllCaps(false);
        setGravity(android.view.Gravity.CENTER);
        float density = getResources().getDisplayMetrics().density;
        getPaint().setShadowLayer(3f * density, 0f, density, 0xB3000000);
        refreshContentColor();
    }

    void setGlassSource(GlassSource source) {
        glass.setSource(source);
    }

    /** 图标 + 文字整体居中的按钮（单张详情页「调整取景 / 设为壁纸」）：图标不靠 Gravity 偏到左边。 */
    void setCenteredIcon(int resId) {
        centeredIcon = getResources().getDrawable(resId, getContext().getTheme()).mutate();
        centeredIconSizePx = Math.round(18f * getResources().getDisplayMetrics().density);
        refreshContentColor();
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        glass.onSizeChanged(w, h, oldw, oldh);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        glass.draw(canvas);
        // 自己画文字与图标并显式指定高对比度颜色：不依赖 AppCompat 的主题文字状态色，
        // 避免在液态玻璃深底上退回成深色/透明导致看不见。
        int contentColor = isEnabled() ? Color.WHITE : 0xE6FFFFFF;
        Paint paint = getPaint();
        paint.setColor(contentColor);
        paint.setAlpha(Color.alpha(contentColor));
        float density = getResources().getDisplayMetrics().density;
        paint.setShadowLayer(3f * density, 0f, density, 0xB3000000);
        CharSequence text = getText();
        if (text == null) {
            text = "";
        }
        float textWidth = paint.measureText(text, 0, text.length());
        float gap = 6f * density;
        float iconWidth = centeredIcon == null ? 0f : centeredIconSizePx + gap;
        float total = iconWidth + textWidth;
        float startX = Math.max(getPaddingLeft(), (getWidth() - total) / 2f);
        if (centeredIcon != null) {
            centeredIcon.setTint(contentColor);
            int top = Math.round((getHeight() - centeredIconSizePx) / 2f);
            centeredIcon.setBounds(Math.round(startX), top,
                    Math.round(startX) + centeredIconSizePx, top + centeredIconSizePx);
            centeredIcon.draw(canvas);
        }
        Paint.FontMetrics fm = paint.getFontMetrics();
        float baseline = getHeight() / 2f - (fm.ascent + fm.descent) / 2f;
        canvas.drawText(text, 0, text.length(), startX + iconWidth, baseline, paint);
    }

    @Override
    public void drawableStateChanged() {
        super.drawableStateChanged();
        refreshContentColor();
        glass.invalidate();
    }

    private void refreshContentColor() {
        int color = isEnabled() ? Color.WHITE : 0xE6FFFFFF;
        setTextColor(color);
        setCompoundDrawableTintList(ColorStateList.valueOf(color));
        if (centeredIcon != null) {
            centeredIcon.setTint(color);
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        refreshContentColor();
    }
}
