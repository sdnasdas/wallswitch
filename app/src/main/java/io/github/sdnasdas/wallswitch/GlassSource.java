package io.github.sdnasdas.wallswitch;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.RecordingCanvas;
import android.graphics.RenderNode;
import android.os.Build;
import android.util.AttributeSet;
import android.view.View;
import android.widget.FrameLayout;

import java.util.ArrayList;
import java.util.List;

/** 把内容录进一份 RenderNode，供 {@link LiquidGlassView} / {@link StageGlassView} 在自己身上折射重绘。 */
public class GlassSource extends FrameLayout {

    private RenderNode node;
    private final List<View> listeners = new ArrayList<>();

    public GlassSource(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    RenderNode node() {
        return node;
    }

    void setListener(View glass) {
        if (!listeners.contains(glass)) {
            listeners.add(glass);
        }
    }

    void removeListener(View glass) {
        listeners.remove(glass);
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        if (Build.VERSION.SDK_INT < 33 || !canvas.isHardwareAccelerated()) {
            super.dispatchDraw(canvas);
            return;
        }
        if (node == null) {
            node = new RenderNode("glass-source");
        }
        node.setPosition(0, 0, getWidth(), getHeight());
        RecordingCanvas recording = node.beginRecording();
        super.dispatchDraw(recording);
        node.endRecording();
        canvas.drawRenderNode(node);
        notifyGlass();
    }

    // 子页只重录自己的显示列表时本层 dispatchDraw 不会跑，玻璃得在这里跟着重画。
    @Override
    public void onDescendantInvalidated(View child, View target) {
        super.onDescendantInvalidated(child, target);
        notifyGlass();
    }

    private void notifyGlass() {
        for (View glass : listeners) {
            if (glass.getVisibility() == VISIBLE) {
                glass.invalidate();
            }
        }
    }
}
