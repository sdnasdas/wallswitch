package io.github.sdnasdas.wallswitch;

import android.os.Bundle;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.slider.Slider;

import java.io.File;

/**
 * 壁纸亮度调节面板（从常驻通知第一行右端的太阳图标拉起）。
 *
 * <p>透明主题 + 底部一条深色滑杆卡片：背景就是桌面正在显示的壁纸，拖动滑杆直接改 GL 渲染器
 * 的亮度 uniform，实时看到画面压暗/恢复；松手即写回当前这张壁纸的 {@code library.json} 属性
 * （见 {@link WallpaperBrightness}），下次上屏沿用；调回 100% 恢复默认全亮度并删掉该字段。
 *
 * <p>只做桌面：桌面由本 App 的动态壁纸引擎绘制，能实时改画面；锁屏静态存档不在本次范围内。
 * 入口在通知里只在通知当前作用面是「桌面」且引擎已激活时显示（见 {@link StatusNotifier}）。
 * 面板不新增权限：用透明 Activity（照 {@link LibPickerActivity} 的做法），点通知时通知栏收起，
 * 离开/返回/点空白即关；离开前最后值还会由 {@code onStop} 兜底保存。
 */
public class BrightnessActivity extends AppCompatActivity {

    private boolean sessionActive;
    /** 滑杆最后显示/预览的整数百分比（20~100）。 */
    private int currentPercent = 100;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String id = currentHomeWallpaperId();
        if (id == null) {
            Toast.makeText(this, R.string.brightness_unavailable, Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        setContentView(R.layout.activity_brightness);
        InsetsHelper.apply(this, R.id.brightness_root);

        View root = findViewById(R.id.brightness_root);
        root.setOnClickListener(v -> finish());
        View panel = findViewById(R.id.brightness_panel);
        panel.setOnClickListener(v -> {
            // 吃掉面板空白处的点击，不要触发根布局的「点空白关闭」
        });

        TextView percent = findViewById(R.id.brightness_percent);
        Slider slider = findViewById(R.id.brightness_slider);

        // 先锁定会话（记住目标 id 与保存值），再初始化滑杆，避免初始化触发预览/保存
        float saved = WallpaperBrightness.begin(this, id, this::finish);
        int initialPercent = Math.round(saved * 100f);
        currentPercent = initialPercent;
        slider.setValue(initialPercent);
        percent.setText(getString(R.string.brightness_percent, initialPercent));
        sessionActive = true;

        slider.addOnChangeListener((s, value, fromUser) -> {
            int shown = Math.round(value);
            percent.setText(getString(R.string.brightness_percent, shown));
            if (!sessionActive) {
                return;
            }
            currentPercent = shown;
            if (fromUser) {
                // 拖动只做实时预览，不落盘；松手/关闭/切换前才写 library.json
                WallpaperBrightness.preview(shown / 100f);
            }
        });
        slider.addOnSliderTouchListener(new Slider.OnSliderTouchListener() {
            @Override
            public void onStartTrackingTouch(@NonNull Slider s) {
            }

            @Override
            public void onStopTrackingTouch(@NonNull Slider s) {
                if (!sessionActive) {
                    return;
                }
                int shown = Math.round(s.getValue());
                currentPercent = shown;
                if (!WallpaperBrightness.saveNow(BrightnessActivity.this, shown / 100f)) {
                    Toast.makeText(BrightnessActivity.this,
                            R.string.brightness_save_failed, Toast.LENGTH_SHORT).show();
                }
            }
        });
    }

    /** 桌面当前上屏的那张壁纸 id；引擎未激活/没库/没当前图返回 null。 */
    private String currentHomeWallpaperId() {
        if (!WallSwitchService.isActive(this)) {
            return null;
        }
        LibraryStore.Library lib = LibraryStore.slotLib(this, true);
        if (lib == null) {
            return null;
        }
        String id = Switcher.getCurrent(this, lib.id, true);
        if (id == null) {
            return null;
        }
        File file = WallpaperStore.getFullFile(this, id);
        return file != null && file.exists() ? id : null;
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (!sessionActive) {
            return;
        }
        sessionActive = false;
        // 返回 / 点空白 / 离开桌面（noHistory 会收尾）都走这里：把尚未落盘的最后值补写一次。
        // 若已经被切换收口（beforeHomeSwitch 已保存并清预览），close 内部是空操作
        if (!WallpaperBrightness.close(this, currentPercent / 100f)) {
            Toast.makeText(getApplicationContext(),
                    R.string.brightness_save_failed, Toast.LENGTH_SHORT).show();
        }
    }
}
