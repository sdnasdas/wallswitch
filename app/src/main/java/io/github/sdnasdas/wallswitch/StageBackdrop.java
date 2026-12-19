package io.github.sdnasdas.wallswitch;

import android.graphics.Bitmap;
import android.view.View;

/**
 * 舞台的预模糊底：整页共用一份，{@link StageGlassView} 按自己在舞台里的位置取对应矩形。
 *
 * <p>{@link #bitmap} 与舞台同尺寸，且里面的成品图按与舞台图片相同的 fitCenter 摆放，
 * 这样玻璃里透出的那一块才和下面那张成品图对得上。
 */
final class StageBackdrop {

    final View stage;
    Bitmap bitmap;
    /** 当前舞台壁纸的显示亮度（Android 12 及以下降级玻璃直接画预模糊位图，要跟着一起压暗）。 */
    float brightness = 1f;

    StageBackdrop(View stage) {
        this.stage = stage;
    }
}
