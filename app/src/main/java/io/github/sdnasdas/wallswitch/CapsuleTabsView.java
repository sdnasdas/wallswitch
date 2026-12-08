package io.github.sdnasdas.wallswitch;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * 胶囊分段菜单的容器：整条圆角轨道 + 每格一块内缩的圆角滑块，两项 / 三项同一套观感。
 *
 * <p>每一格是普通 {@link TextView}（背景是 {@code segment_pill_bg} 这份圆角 selector）。
 * 刻意不用 MaterialButton：它的背景是一个 RippleDrawable，Android 12+ 的涟漪着色器自带
 * noise / sparkle 噪点，按下切选项时蓝色滑块会先「雪花」一下再变成实心；普通 TextView 没有这个噪点源。
 *
 * <p>也不用 {@code MaterialButtonToggleGroup}：它每次 onMeasure 都按位置重写子项圆角
 * （首尾削掉内侧、中间整颗削成直角），还会给相邻子项压负边距，做不出「每格都是完整胶囊」。
 * 这里只管单选：选中必选一个——点已选中的那颗不取消。
 */
public class CapsuleTabsView extends LinearLayout {

    /** 与 MaterialButtonToggleGroup 的回调同形：checkedId 那颗刚变成 isChecked。 */
    public interface OnTabCheckedListener {
        void onTabChecked(CapsuleTabsView group, int checkedId, boolean isChecked);
    }

    private final List<OnTabCheckedListener> listeners = new ArrayList<>();
    private int checkedId = NO_ID;

    public CapsuleTabsView(Context context) {
        this(context, null);
    }

    public CapsuleTabsView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        setOrientation(HORIZONTAL);
    }

    @Override
    public void addView(View child, int index, ViewGroup.LayoutParams params) {
        super.addView(child, index, params);
        if (child instanceof TextView) {
            child.setOnClickListener(v -> check(child.getId()));
        }
    }

    /** 布局里没写死默认选中谁时选第一颗；此时监听还没挂，不会误触发。 */
    @Override
    protected void onFinishInflate() {
        super.onFinishInflate();
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child instanceof TextView && child.getId() != NO_ID) {
                check(child.getId());
                break;
            }
        }
    }

    /** 选中 checkedId：其余全部取消，并按「先旧后新」派发回调。 */
    public void check(int id) {
        if (id == checkedId) {
            return;
        }
        int previous = checkedId;
        checkedId = id;
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child instanceof TextView) {
                child.setSelected(child.getId() == id);
            }
        }
        if (previous != NO_ID) {
            dispatch(previous, false);
        }
        dispatch(id, true);
    }

    public int getCheckedButtonId() {
        return checkedId;
    }

    public void addOnButtonCheckedListener(OnTabCheckedListener listener) {
        listeners.add(listener);
    }

    public void clearOnButtonCheckedListeners() {
        listeners.clear();
    }

    private void dispatch(int id, boolean isChecked) {
        for (int i = 0; i < listeners.size(); i++) {
            listeners.get(i).onTabChecked(this, id, isChecked);
        }
    }
}
