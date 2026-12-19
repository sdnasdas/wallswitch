package io.github.sdnasdas.wallswitch;

import android.graphics.ColorFilter;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.widget.ImageView;

/**
 * App 内预览（此刻页舞台、单张详情、裁剪页取景框）展示壁纸亮度属性用的显示滤镜。
 *
 * <p>只乘 RGB（保留 alpha），与桌面 GL 引擎的 uBrightness 同一口径；不改位图像素、不烘进成品图。
 * 亮度 100% 返回 null（清除滤镜走原图），与 library.json 的默认值一致。
 */
final class BrightnessFilter {

    private BrightnessFilter() {
    }

    /** 按壁纸亮度生成 ColorFilter；全亮度返回 null（ImageView#setColorFilter(null) 会清掉旧滤镜）。 */
    static ColorFilter colorFilter(float brightness) {
        float b = WallpaperStore.normalizeBrightness(brightness);
        if (b >= 0.999f) {
            return null;
        }
        ColorMatrix matrix = new ColorMatrix();
        matrix.setScale(b, b, b, 1f);
        return new ColorMatrixColorFilter(matrix);
    }

    /** 给 ImageView 套/清亮度滤镜（会覆盖它原来的 ColorFilter；这些预览位不使用其它滤镜）。 */
    static void apply(ImageView view, float brightness) {
        if (view != null) {
            view.setColorFilter(colorFilter(brightness));
        }
    }
}
