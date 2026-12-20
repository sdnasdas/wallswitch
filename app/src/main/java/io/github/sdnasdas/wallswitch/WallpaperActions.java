package io.github.sdnasdas.wallswitch;

import android.content.Context;
import android.content.res.ColorStateList;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;

import com.google.android.material.materialswitch.MaterialSwitch;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 设为壁纸 / 删除 / 一键设置（pin）那一簇，含此刻页一键设置卡的两态与两级选图弹窗。
 * 上屏与当值核对走 Switcher/PinnedWallpaper；缩略图绑定沿用 Activity 的图片管线。
 */
final class WallpaperActions {

    private final MainActivity a;
    /** 程序化拨一键设置开关时置真，别把刷新当成用户拨动又去钉/退一遍。 */
    private boolean pinnedCardRefresh;
    /** 「⋯ → 一键设置」面板开着时的内容根；没开着就没有要刷的控件。 */
    private View pinnedRoot;

    WallpaperActions(MainActivity a) {
        this.a = a;
    }

    void setPinnedRoot(View root) {
        this.pinnedRoot = root;
    }

    void showSetWallpaperDialog(WallpaperStore.Item item) {
        showSetWallpaperDialog(item, a.itemActionLibId());
    }

    /** 共用弹窗：快捷设置卡 / 排行榜「立即应用」等入口传入各自所属的库。 */
    void showSetWallpaperDialog(WallpaperStore.Item item, String libId) {
        showSetWallpaperDialog(item, libId, true, R.string.design_set_wallpaper);
    }

    /**
     * 「设为壁纸」弹窗：上面是作用面单选列表（桌面 / 锁屏 / 均应用），底部是可选择的
     * 「立即应用」开关（默认选中）；关掉后所选那张不进立即上屏，而是排到这一面的下一张。
     */
    private void showSetWallpaperDialog(WallpaperStore.Item item, String libId,
                                        boolean defaultApplyNow, int titleRes) {
        LibraryStore.Library lib = libId == null ? null : LibraryStore.get(a, libId);
        if (lib == null) {
            return;
        }
        CharSequence[] allOptions = a.getResources().getTextArray(R.array.design_apply_targets);
        boolean pro = ProGate.isPro(a);
        CharSequence[] options = pro ? allOptions : new CharSequence[]{allOptions[2]};
        View footer = LayoutInflater.from(a).inflate(R.layout.dialog_apply_timing, null, false);
        MaterialSwitch applyNow = footer.findViewById(R.id.switch_apply_now);
        applyNow.setChecked(defaultApplyNow);
        new AppAlertDialogBuilder(a)
                .setTitle(titleRes)
                .setItems(options, (dialog, which) -> {
                    boolean home = !pro || which != 1;
                    boolean lock = !pro || which != 0;
                    if (!a.ensureTakeoverForScope(home)) {
                        return;
                    }
                    CharSequence scope = home && lock
                            ? a.getString(R.string.design_scope_both) : options[which];
                    if (applyNow.isChecked()) {
                        confirmApplyScope(item, lib.id, home, lock, scope);
                    } else {
                        confirmQueueScope(item, lib.id, home, lock, scope);
                    }
                })
                .setView(footer)
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /**
     * 应用前的换库确认，详情页与快捷设置共用：作用面不在所选库时先问一句；
     * 若其中一面正用「全部壁纸」，多给一档「保持全部壁纸」。
     */
    void confirmApplyScope(WallpaperStore.Item item, String libId, boolean home, boolean lock,
                           CharSequence scope) {
        confirmScope(item, libId, home, lock, scope, false);
    }

    /** 到期后切换前的换库确认：与立即应用共用同一套判断，只是文案说明「到期后」。 */
    void confirmQueueScope(WallpaperStore.Item item, String libId, boolean home, boolean lock,
                           CharSequence scope) {
        confirmScope(item, libId, home, lock, scope, true);
    }

    private void confirmScope(WallpaperStore.Item item, String libId, boolean home, boolean lock,
                              CharSequence scope, boolean queue) {
        // 锁屏跟随桌面时只有一个「到期」：排到下一张统一按桌面（连带锁屏）处理
        final boolean queueAllFaces = queue && Switcher.lockFollowsHome(a);
        final boolean scopeHome = queueAllFaces || home;
        final boolean scopeLock = !queueAllFaces && lock;
        final CharSequence scopeLabel = queueAllFaces
                ? a.getString(R.string.design_scope_both) : scope;
        LibraryStore.Library lib = LibraryStore.get(a, libId);
        if (lib == null) {
            return;
        }
        boolean switchNeeded = (scopeHome && !LibraryStore.ownsScope(a, lib.id, true))
                || (scopeLock && !LibraryStore.ownsScope(a, lib.id, false));
        if (!switchNeeded) {
            if (queue) {
                queueWallpaper(item, lib.id, scopeHome, scopeLock);
            } else {
                applyWallpaper(item, lib.id, scopeHome, scopeLock);
            }
            return;
        }
        boolean fromAll = (scopeHome && LibraryStore.ownsScope(a, LibraryStore.ALL_ID, true))
                || (scopeLock && LibraryStore.ownsScope(a, LibraryStore.ALL_ID, false));
        if (fromAll) {
            View view = LayoutInflater.from(a).inflate(R.layout.dialog_change_library, null, false);
            ((TextView) view.findViewById(R.id.tv_change_library_message)).setText(
                    a.getString(queue ? R.string.design_queue_change_library_all_message
                            : R.string.design_change_library_all_message, scopeLabel, lib.name));
            AlertDialog dialog = new AppAlertDialogBuilder(a)
                    .setTitle(queue ? R.string.design_queue_change_library
                            : R.string.design_change_library)
                    .setView(view)
                    .show();
            view.findViewById(R.id.btn_change_library_switch).setOnClickListener(v -> {
                dialog.dismiss();
                if (queue) {
                    queueWallpaper(item, lib.id, scopeHome, scopeLock);
                } else {
                    applyWallpaper(item, lib.id, scopeHome, scopeLock);
                }
            });
            view.findViewById(R.id.btn_change_library_keep).setOnClickListener(v -> {
                dialog.dismiss();
                if (queue) {
                    queueWallpaper(item, lib.id, scopeHome, scopeLock, true);
                } else {
                    applyWallpaper(item, lib.id, scopeHome, scopeLock, true);
                }
            });
            view.findViewById(R.id.btn_change_library_cancel).setOnClickListener(v -> dialog.dismiss());
            return;
        }
        new AppAlertDialogBuilder(a)
                .setTitle(queue ? R.string.design_queue_change_library
                        : R.string.design_change_library)
                .setMessage(a.getString(queue ? R.string.design_queue_change_library_message
                        : R.string.design_change_library_message, scopeLabel, lib.name))
                .setPositiveButton(R.string.confirm, (d, w) -> {
                    if (queue) {
                        queueWallpaper(item, lib.id, scopeHome, scopeLock);
                    } else {
                        applyWallpaper(item, lib.id, scopeHome, scopeLock);
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** 把这张排到所选范围的「下一张」：不立即上屏，只记预约；重复预约直接覆盖。 */
    void queueWallpaper(WallpaperStore.Item item, String libId, boolean home, boolean lock) {
        queueWallpaper(item, libId, home, lock, false);
    }

    void queueWallpaper(WallpaperStore.Item item, String libId, boolean home, boolean lock,
                        boolean keepAllScopes) {
        if (a.settingWallpaper) {
            return;
        }
        Context app = a.getApplicationContext();
        boolean followHome = Switcher.lockFollowsHome(app);
        if (followHome) {
            home = true;
            lock = false;
        }
        boolean[] faces = followHome ? new boolean[]{true} : new boolean[]{true, false};
        StringBuilder result = new StringBuilder();
        for (boolean forHome : faces) {
            if (forHome ? !home : !lock) {
                continue;
            }
            String scope = a.getString(followHome ? R.string.design_scope_both
                    : forHome ? R.string.now_scope_home : R.string.now_scope_lock);
            String effectiveLibId = keepAllScopes
                    && LibraryStore.isAll(LibraryStore.slotLibId(app, forHome))
                    ? LibraryStore.ALL_ID : libId;
            WallpaperStore.Item live = WallpaperStore.get(app, item.id);
            boolean valid = LibraryStore.get(app, effectiveLibId) != null && live != null
                    && (LibraryStore.isAll(effectiveLibId)
                    || (LibraryStore.isFavorite(effectiveLibId)
                            ? live.favorite && !live.isTrashed()
                            : live.inLib(effectiveLibId)));
            if (!valid) {
                result.append(scope).append(a.getString(R.string.design_apply_missing)).append('\n');
                continue;
            }
            NextSwitchQueue.Entry previous = NextSwitchQueue.get(app, forHome);
            boolean replaced = previous != null
                    && !(previous.libId.equals(effectiveLibId)
                    && previous.wallpaperId.equals(item.id));
            NextSwitchQueue.put(app, forHome, effectiveLibId, item.id);
            result.append(scope).append("：").append(a.getString(replaced
                    ? R.string.design_queue_replaced : R.string.design_queue_done)).append('\n');
        }
        String message = result.toString().trim();
        if (!message.isEmpty()) {
            Toast.makeText(a, message, Toast.LENGTH_LONG).show();
        }
        a.refreshSlotCards();
    }

    void applyWallpaper(WallpaperStore.Item item, String libId, boolean home, boolean lock) {
        applyWallpaper(item, libId, home, lock, false);
    }

    /**
     * @param keepAllScopes 原本占着「全部壁纸」的作用面保持该槽位，只在全局指针里把这张设为当前；
     *                      其余参与应用的作用面照旧切到 libId。
     */
    void applyWallpaper(WallpaperStore.Item item, String libId, boolean home, boolean lock,
                        boolean keepAllScopes) {
        if (a.settingWallpaper) {
            return;
        }
        a.settingWallpaper = true;
        a.findViewById(R.id.btn_detail_home).setEnabled(false);
        Context app = a.getApplicationContext();
        boolean followHome = Switcher.lockFollowsHome(app);
        if (followHome) {
            home = true;
            lock = false;
        }
        final boolean applyHome = home;
        final boolean applyLock = lock;
        new Thread(() -> {
            StringBuilder result = new StringBuilder();
            boolean[] faces = followHome ? new boolean[]{true} : new boolean[]{true, false};
            for (boolean forHome : faces) {
                if (forHome ? !applyHome : !applyLock) {
                    continue;
                }
                String scope = a.getString(followHome ? R.string.design_scope_both
                        : forHome ? R.string.now_scope_home : R.string.now_scope_lock);
                String effectiveLibId = keepAllScopes
                        && LibraryStore.isAll(LibraryStore.slotLibId(app, forHome))
                        ? LibraryStore.ALL_ID : libId;
                if (LibraryStore.get(app, effectiveLibId) == null
                        || WallpaperStore.get(app, item.id) == null) {
                    result.append(scope).append(a.getString(R.string.design_apply_missing)).append('\n');
                    continue;
                }
                if (!LibraryStore.ownsScope(app, effectiveLibId, forHome)) {
                    LibraryStore.setSlotLib(app, forHome, effectiveLibId);
                }
                boolean ok = Switcher.setCurrent(app, effectiveLibId, item.id, forHome);
                if (ok) {
                    TimerScheduler.restartScope(app, forHome);
                }
                result.append(scope).append("：").append(ok ? a.getString(R.string.design_apply_done)
                        : Switcher.errorText(app, Switcher.lastError())).append('\n');
            }
            a.runOnUiThread(() -> {
                a.settingWallpaper = false;
                if (a.isFinishing() || a.isDestroyed()) {
                    return;
                }
                a.findViewById(R.id.btn_detail_home).setEnabled(true);
                Toast.makeText(a, result.toString().trim(), Toast.LENGTH_LONG).show();
                a.refreshTakeoverStatus();
                a.refreshDetail();
            });
        }, "set-wallpaper").start();
    }

    /**
     * 详情页/长按的删除入口：
     * - 在最近删除里：永久删除（二次确认，删三份文件并清统计）；
     * - 其它：移入最近删除（文件与统计保留，可从「最近删除」恢复或彻底删除）。
     */
    void handleTrashClick(final WallpaperStore.Item item) {
        if (a.blockWhileInUse(item)) {
            return;
        }
        final String src = a.itemActionLibId();
        if (src == null) {
            return;
        }
        if (LibraryStore.isTrash(src)) {
            confirmPurgeTrashItem(item);
            return;
        }
        StringBuilder others = new StringBuilder();
        int otherCount = 0;
        for (String libId : item.libIds) {
            if (libId.equals(src)) {
                continue;
            }
            LibraryStore.Library lib = LibraryStore.get(a, libId);
            if (lib == null || LibraryStore.isVirtual(libId)) {
                // 归属指向一个已经不在了的库 / 虚拟库：不数进「还挂在哪儿」里
                continue;
            }
            if (others.length() > 0) {
                others.append("、");
            }
            others.append("「").append(lib.name).append("」");
            otherCount++;
        }
        if (LibraryStore.isAll(src) || LibraryStore.isFavorite(src)) {
            if (otherCount <= 1) {
                confirmMoveToTrash(item, a.getString(R.string.delete_all_single_msg));
                return;
            }
            AlertDialog dialog = new AppAlertDialogBuilder(a)
                    .setTitle(R.string.delete_confirm_title)
                    .setMessage(a.getString(R.string.delete_confirm_all_msg,
                            others.toString(), otherCount))
                    .setPositiveButton(R.string.delete_to_trash,
                            (d, which) -> moveWallpaperToTrash(item))
                    .setNegativeButton(R.string.cancel, null)
                    .show();
            Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            positive.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_delete, 0, 0, 0);
            positive.setTextColor(a.getColor(R.color.danger));
            return;
        }
        if (others.length() == 0) {
            LibraryStore.Library own = LibraryStore.get(a, src);
            confirmMoveToTrash(item, own == null || LibraryStore.isAll(src)
                    ? a.getString(R.string.delete_all_single_msg)
                    : a.getString(R.string.delete_single_msg, own.name));
            return;
        }
        AlertDialog dialog = new AppAlertDialogBuilder(a)
                .setTitle(R.string.delete_confirm_title)
                .setMessage(a.getString(R.string.delete_confirm_msg,
                        others.toString(), otherCount + 1))
                .setPositiveButton(R.string.delete_to_trash,
                        (d, which) -> moveWallpaperToTrash(item))
                .setNegativeButton(R.string.delete_unlink,
                        (d, which) -> a.applyOrganizeChange(MainActivity.ORGANIZE_REMOVE,
                                java.util.Collections.singletonList(item.id), src, null, null))
                .setNeutralButton(R.string.cancel, null)
                .show();
        Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        positive.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_delete, 0, 0, 0);
        positive.setTextColor(a.getColor(R.color.danger));
    }

    /** 普通删除前确认：移入最近删除（可恢复），不是永久删除。 */
    private void confirmMoveToTrash(final WallpaperStore.Item item, String message) {
        AlertDialog dialog = new AppAlertDialogBuilder(a)
                .setTitle(R.string.delete_single_title)
                .setMessage(message)
                .setPositiveButton(R.string.delete_to_trash,
                        (d, which) -> moveWallpaperToTrash(item))
                .setNegativeButton(R.string.cancel, null)
                .show();
        Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        positive.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_delete, 0, 0, 0);
        positive.setTextColor(a.getColor(R.color.danger));
    }

    /** 回收站内永久删除前确认。 */
    private void confirmPurgeTrashItem(final WallpaperStore.Item item) {
        AlertDialog dialog = new AppAlertDialogBuilder(a)
                .setTitle(R.string.trash_purge_title)
                .setMessage(a.getString(R.string.trash_purge_msg, 1))
                .setPositiveButton(R.string.delete_purge,
                        (d, which) -> deleteWallpaperEverywhere(item))
                .setNegativeButton(R.string.cancel, null)
                .show();
        Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        positive.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_delete, 0, 0, 0);
        positive.setTextColor(a.getColor(R.color.danger));
    }

    /** 普通删除：不删文件，移入最近删除；屏上正在用它的话按不在库处理并推进下一张。 */
    void moveWallpaperToTrash(WallpaperStore.Item item) {
        final List<String> owners = new ArrayList<>(item.libIds);
        final boolean wasFavorite = item.favorite;
        WallpaperStore.moveToTrash(a, item.id);
        a.refreshList();
        new Thread(() -> {
            for (String owner : owners) {
                if (!LibraryStore.isVirtual(owner)) {
                    Switcher.reapplyIfRemoved(a.getApplicationContext(), owner, item.id);
                }
            }
            if (wasFavorite) {
                Switcher.reapplyIfRemoved(a.getApplicationContext(),
                        LibraryStore.FAVORITE_ID, item.id);
            } else {
                Switcher.reapplyIfRemoved(a.getApplicationContext(),
                        LibraryStore.ALL_ID, item.id);
            }
        }, "reapply-wallpaper").start();
    }

    /**
     * 彻底删除一张：所有库的记录连同三份文件一起没（成品图 / 缩略图 / 原图）。
     * 它挂在几个库里，那几个库的「屏上这张」指针就得各自核对一遍 —— 一张同时占着桌面和锁屏两面时，
     * 只按主归属清会漏掉另一面。锁屏那一路是阻塞的系统调用，放后台线程、用 Application 上下文。
     */
    void deleteWallpaperEverywhere(WallpaperStore.Item item) {
        final List<String> owners = new ArrayList<>(item.libIds);
        owners.addAll(item.trashFrom);
        WallpaperStore.delete(a, item.id);
        a.evictImages(item.id);
        a.refreshList();
        new Thread(() -> {
            for (String owner : owners) {
                if (!LibraryStore.isVirtual(owner)) {
                    Switcher.reapplyIfRemoved(a.getApplicationContext(), owner, item.id);
                }
            }
            Switcher.reapplyIfRemoved(a.getApplicationContext(),
                    LibraryStore.ALL_ID, item.id);
            Switcher.reapplyIfRemoved(a.getApplicationContext(),
                    LibraryStore.FAVORITE_ID, item.id);
        }, "reapply-wallpaper").start();
    }

    /**
     * 清除一键设置的设定：只让通知上那颗开关不再画，<b>不还原壁纸</b>；撤回快照也一并丢掉
     * （入口没了就退不回去了，所以这句要说清）。想让轮播回来是按那颗暂停键，不是清这里。
     */
    void clearPinned() {
        PinnedWallpaper.clear(a);
        a.refreshSettings();
        refreshPinnedCard();
        StatusNotifier.update(a);
        Toast.makeText(a, R.string.pinned_cleared, Toast.LENGTH_SHORT).show();
    }

    /** 两级选图的第一级：这张在哪个库里。选完直接进第二级。 */
    void showPinnedPicker() {
        final List<LibraryStore.Library> libs = LibraryStore.load(a);
        if (libs.isEmpty()) {
            Toast.makeText(a, R.string.pinned_no_lib, Toast.LENGTH_SHORT).show();
            return;
        }
        new AppAlertDialogBuilder(a)
                .setTitle(R.string.pinned_lib_title)
                .setAdapter(new PinLibPickerAdapter(libs, PinnedWallpaper.libId(a)),
                        (dialog, which) -> showPinnedWallpaperPicker(libs.get(which).id))
                .setNegativeButton(R.string.close, null)
                .show();
    }

    /**
     * 两级选图的第二级：这个库里的哪一张。点一行就落 prefs，<b>不在这里上屏</b> ——
     * 上屏归通知上那颗开关，一次点按办一件事；选完顺手切一张等于替他做了一个他没按的动作。
     */
    void showPinnedWallpaperPicker(final String libId) {
        final List<WallpaperStore.Item> items = WallpaperStore.loadByLib(a, libId);
        if (items.isEmpty()) {
            Toast.makeText(a, R.string.pinned_lib_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        // 勾只画在「pin 正指向这个库」时的那一张上；指向别的库时整列都不打勾
        String pinnedLibId = PinnedWallpaper.libId(a);
        final String liveId = libId.equals(pinnedLibId) ? PinnedWallpaper.wallpaperId(a) : null;
        new AppAlertDialogBuilder(a)
                .setTitle(R.string.pinned_pic_title)
                .setAdapter(new PinWallpaperAdapter(items, liveId), (dialog, which) -> {
                    PinnedWallpaper.set(a, libId, items.get(which).id);
                    a.refreshSettings();
                    refreshPinnedCard();
                    // 那颗开关要当场跟上（没配→画出来、已钉↔没钉都靠这次重发），别等下次切图才画
                    StatusNotifier.update(a);
                    Toast.makeText(a, R.string.pinned_saved, Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(R.string.close, null)
                .show();
    }

    /** 一键设置两级列表共用的一行（现成的 {@code item_slot_lib}：缩略图 + 主标题 + 副标题 + 选中勾）。 */
    private View newPinRow(View convertView, ViewGroup parent) {
        return convertView != null ? convertView
                : LayoutInflater.from(a).inflate(R.layout.item_slot_lib, parent, false);
    }

    /** 一键设置面板的状态刷新：开关是否钉着、状态行三态（未设置 / 已配未钉 / 已钉住）。 */
    void refreshPinnedCard() {
        final View root = pinnedRoot;
        if (root == null) {
            return;
        }
        final Context app = a.getApplicationContext();
        new Thread(() -> {
            final boolean configured = PinnedWallpaper.isConfigured(app);
            final boolean pinned = configured && PinnedWallpaper.canUndo(app);
            final String lib = configured ? PinnedWallpaper.label(app) : null;
            a.runOnUiThread(() -> {
                if (a.isFinishing() || a.isDestroyed() || pinnedRoot != root) {
                    return;
                }
                pinnedCardRefresh = true;
                MaterialSwitch sw = root.findViewById(R.id.switch_pinned);
                sw.setChecked(pinned);
                sw.setEnabled(configured);
                pinnedCardRefresh = false;
                TextView tv = root.findViewById(R.id.tv_pinned);
                if (!configured || lib == null) {
                    tv.setText(R.string.pinned_unset);
                } else if (pinned) {
                    tv.setText(R.string.now_pinned_on);
                } else {
                    tv.setText(a.getString(R.string.now_pinned_ready, lib));
                }
            });
        }, "pinned-card").start();
    }

    /** 卡身点按 = 配置入口：没配直接选图；配过了给「挑一张 / 清除」，与设置页那行同款。 */
    void onPinnedCardTapped() {
        if (!PinnedWallpaper.isConfigured(a)) {
            showPinnedPicker();
            return;
        }
        new AppAlertDialogBuilder(a)
                .setTitle(R.string.pinned_title)
                .setItems(new CharSequence[]{a.getString(R.string.pinned_pick), a.getString(R.string.pinned_clear)},
                        (d, which) -> {
                            if (which == 0) {
                                showPinnedPicker();
                            } else {
                                clearPinned();
                            }
                        })
                .show();
    }

    /** 右侧开关 = 执行键，与通知栏那颗同一件事：拨上去钉（apply），拨回去退（undo）。 */
    void onPinnedSwitchToggled(boolean on) {
        if (pinnedCardRefresh) {
            return;
        }
        if (!PinnedWallpaper.isConfigured(a)) {
            showPinnedPicker();
            refreshPinnedCard();
            return;
        }
        if (on == PinnedWallpaper.canUndo(a)) {
            refreshPinnedCard();
            return;
        }
        if (!PinnedWallpaper.tryStartAction()) {
            refreshPinnedCard();
            return;
        }
        // 派发前就占住闸门，不能等后台线程实际启动时才判断连点。
        // 钉/退都会写锁屏静态存档，是阻塞系统调用；与通知那颗一样放后台跑，落定后再刷两态
        final Context app = a.getApplicationContext();
        Thread worker = new Thread(() -> {
            final String error;
            try {
                error = PinnedWallpaper.setApplied(app, on);
            } finally {
                PinnedWallpaper.finishAction();
            }
            if (error == null) {
                StatusNotifier.update(app);
            }
            a.runOnUiThread(() -> {
                if (a.isFinishing() || a.isDestroyed()) {
                    return;
                }
                if (error != null) {
                    Toast.makeText(a, PinnedWallpaper.errorText(a, error), Toast.LENGTH_LONG).show();
                }
                // 钉/退都会改两面槽位，预览卡、定时状态要当场跟上，别等切 tab 或重进才刷
                a.refreshNowPage();
            });
        }, "pinned-card");
        try {
            worker.start();
        } catch (RuntimeException e) {
            PinnedWallpaper.finishAction();
            refreshPinnedCard();
        }
    }

    /**
     * 第一级：一行一个库，pin 现在指向的那个打勾。
     * 张数在构造时一次遍历算完（{@code loadByLib} 内部是「整份 library.json 读一遍再筛」，
     * 按行调用就是库数 × 整份解析），与 {@code LibPickerActivity} 同一笔账。
     */
    private class PinLibPickerAdapter extends BaseAdapter {

        private final List<LibraryStore.Library> libs;
        private final String liveLibId;
        private final Map<String, Integer> counts = new HashMap<>();

        PinLibPickerAdapter(List<LibraryStore.Library> libs, String liveLibId) {
            this.libs = libs;
            this.liveLibId = liveLibId;
            counts.putAll(WallpaperStore.libMemberCounts(a));
        }

        @Override
        public int getCount() {
            return libs.size();
        }

        @Override
        public Object getItem(int position) {
            return libs.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @NonNull
        @Override
        public View getView(int position, View convertView, @NonNull ViewGroup parent) {
            View row = newPinRow(convertView, parent);
            LibraryStore.Library lib = libs.get(position);
            Integer count = counts.get(lib.id);
            ((TextView) row.findViewById(R.id.tv_pick_name)).setText(lib.name);
            ((TextView) row.findViewById(R.id.tv_pick_sub))
                    .setText(a.getString(R.string.lib_count, count == null ? 0 : count));
            // 代表图沿用库卡与选库弹窗那套（这一面在屏的那张优先、其次另一面、再次库内第一张），
            // 不再立第三种取法
            a.bindThumb((ImageView) row.findViewById(R.id.img_pick_thumb),
                    a.libCoverId(lib), R.drawable.ic_tab_wallpaper, 10);
            row.findViewById(R.id.iv_pick_check).setVisibility(
                    lib.id.equals(liveLibId) ? View.VISIBLE : View.INVISIBLE);
            return row;
        }
    }

    /**
     * 第二级：这一库里的每一张。副标题是<b>原图</b>尺寸（{@code library.json} 里现成的字段，
     * 不必再读一次文件头）；没记过参数的留空。
     * 缩略图<b>不预解全部</b> —— 一个库可能上千张，开弹窗时一次解完等于自己把自己卡住；
     * 沿用首页网格那套 LruCache 现解（同一个缓存，多半滚动时已经热了）。
     */
    private class PinWallpaperAdapter extends BaseAdapter {

        private final List<WallpaperStore.Item> items;
        private final String liveId;

        PinWallpaperAdapter(List<WallpaperStore.Item> items, String liveId) {
            this.items = items;
            this.liveId = liveId;
        }

        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public Object getItem(int position) {
            return items.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @NonNull
        @Override
        public View getView(int position, View convertView, @NonNull ViewGroup parent) {
            View row = newPinRow(convertView, parent);
            WallpaperStore.Item item = items.get(position);
            // 标题已下线：这行只剩缩略图 + 原图尺寸，名字那格藏掉
            row.findViewById(R.id.tv_pick_name).setVisibility(View.GONE);
            ((TextView) row.findViewById(R.id.tv_pick_sub)).setText(item.srcWidth > 0 && item.srcHeight > 0
                    ? a.getString(R.string.pinned_pic_sub, item.srcWidth, item.srcHeight)
                    : "");
            a.bindThumb((ImageView) row.findViewById(R.id.img_pick_thumb),
                    item.id, R.drawable.ic_tab_wallpaper, 10);
            row.findViewById(R.id.iv_pick_check).setVisibility(
                    item.id.equals(liveId) ? View.VISIBLE : View.INVISIBLE);
            return row;
        }
    }
}