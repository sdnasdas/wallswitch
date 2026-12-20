package io.github.sdnasdas.wallswitch;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.util.AttributeSet;

import androidx.appcompat.widget.AppCompatImageButton;

/** 取景页的圆形图标键：与 LiquidGlassButton 同一套液态玻璃底，图标在各状态下保持白色高对比。 */
public class LiquidGlassImageButton extends AppCompatImageButton {

    private LiquidGlassRenderer glass;

    public LiquidGlassImageButton(Context context) {
        super(context);
        init();
    }

    public LiquidGlassImageButton(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public LiquidGlassImageButton(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        glass = new LiquidGlassRenderer(this);
        setBackgroundColor(Color.TRANSPARENT);
        setStateListAnimator(null);
        refreshContentColor();
    }

    void setGlassSource(GlassSource source) {
        glass.setSource(source);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        glass.onSizeChanged(w, h, oldw, oldh);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        glass.draw(canvas);
        super.onDraw(canvas);
    }

    @Override
    public void drawableStateChanged() {
        super.drawableStateChanged();
        refreshContentColor();
        glass.invalidate();
    }

    private void refreshContentColor() {
        int color = isEnabled() ? Color.WHITE : 0xE6FFFFFF;
        setImageTintList(ColorStateList.valueOf(color));
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        refreshContentColor();
    }
}
