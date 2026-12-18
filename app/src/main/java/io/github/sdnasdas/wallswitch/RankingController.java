package io.github.sdnasdas.wallswitch;

import android.content.Context;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.card.MaterialCardView;
import com.google.android.material.color.MaterialColors;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/**
 * 「排行」页（v3.197 定稿）：领奖台前三 + 紧凑榜，按桌面/锁屏两面分别统计每张壁纸的上屏次数。
 * 数据来自 {@link WallpaperStats}（v3.188 起记录），行主位是库名（壁纸标题已下线）。
 * 长按行/领奖台柱弹小菜单：立即应用（选桌面/锁屏后直接上屏）、排除这张（或恢复）、定位进库；
 * 被排除的图不计名次、不进汇总，灰显沉底、长按可恢复
 * （标记落在 library.json 的 rank_off，走备份还原）；短按一律 {@link MainActivity#openLibraryAndLocate} 定位进库。
 */
final class RankingController {

    private static final int PODIUM = 0;
    private static final int ROW = 1;

    private final MainActivity a;
    private CapsuleTabsView scopeToggle;
    private TextView summary;
    private TextView empty;
    private RecyclerView recycler;
    private RankAdapter adapter;
    /** 当前面：true=桌面。 */
    private boolean forHome = true;
    // 刷新令牌：切面/重进页时把还没回来的旧后台结果整个丢掉
    private int pageToken;

    RankingController(MainActivity a) {
        this.a = a;
    }

    /** 榜单行：领奖台柱与紧凑行共用；已排除的 rank=0、excluded=true。 */
    private static final class RankRow {
        int rank;
        int count;
        String wallpaperId;
        String libId;
        String libName = "";
        String countLine = "";
        boolean excluded;
    }

    /** 静态控件只绑一次；数据每次进页/切面时后台现读。 */
    void setupRankingPage() {
        scopeToggle = a.findViewById(R.id.rank_scope_toggle);
        summary = a.findViewById(R.id.rank_summary);
        empty = a.findViewById(R.id.rank_empty);
        recycler = a.findViewById(R.id.recycler_rank);
        adapter = new RankAdapter();
        recycler.setLayoutManager(new LinearLayoutManager(a));
        recycler.setAdapter(adapter);
        scopeToggle.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (isChecked) {
                forHome = checkedId == R.id.rank_scope_home;
                refreshRanking();
            }
        });
        // 右上角粉笔擦：二次确认后把两面上屏统计整包清零
        a.findViewById(R.id.btn_rank_clear).setOnClickListener(v -> showClearConfirm());
    }

    /** 清空上屏统计的二次确认：文案里写明影响范围（两面全清、从 0 重新算、不可恢复）。 */
    private void showClearConfirm() {
        new AppAlertDialogBuilder(a)
                .setTitle(R.string.rank_clear_title)
                .setMessage(R.string.rank_clear_msg)
                .setPositiveButton(R.string.rank_clear_confirm, (dialog, which) -> clearAllStats())
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** 后台清账、回主线程重刷榜单（与 toggleExclude 同款套路）。 */
    private void clearAllStats() {
        new Thread(() -> {
            WallpaperStats.clearAll(a.getApplicationContext());
            a.runOnUiThread(() -> {
                if (!a.isFinishing() && !a.isDestroyed()) {
                    refreshRanking();
                }
            });
        }, "rank-clear").start();
    }

    /** 悬浮底栏出现时，把最后一名留在胶囊上方。 */
    void setBottomInset(int inset) {
        if (recycler == null) {
            return;
        }
        int bottom = a.dp(16) + inset;
        if (recycler.getPaddingBottom() != bottom) {
            recycler.setPadding(recycler.getPaddingLeft(), recycler.getPaddingTop(),
                    recycler.getPaddingRight(), bottom);
        }
    }

    /** 每次进页/切面都现读：统计键在偏好里，扫描与库名反查都放到后台。 */
    void refreshRanking() {
        int token = ++pageToken;
        new Thread(() -> {
            Context app = a.getApplicationContext();
            List<WallpaperStats.Entry> entries = WallpaperStats.topShown(app, forHome);
            List<RankRow> ranked = new ArrayList<>();
            List<RankRow> excludedRows = new ArrayList<>();
            long total = 0;
            for (WallpaperStats.Entry entry : entries) {
                WallpaperStore.Item item = WallpaperStore.get(app, entry.id());
                if (item == null) {
                    // 统计键还在、图已不在库里（理论上 forget 会跟着删），不占名次
                    continue;
                }
                RankRow row = new RankRow();
                row.wallpaperId = entry.id();
                row.count = entry.count();
                row.libId = firstRealLibId(item);
                LibraryStore.Library lib = LibraryStore.get(app, row.libId);
                row.libName = lib != null && lib.name != null && !lib.name.isEmpty()
                        ? lib.name : app.getString(R.string.now_unset_lib);
                if (item.rankExclude) {
                    row.excluded = true;
                    row.countLine = app.getString(R.string.rank_count, entry.count());
                    excludedRows.add(row);
                } else {
                    row.rank = ranked.size() + 1;
                    String rel = relTime(app, entry.lastShown());
                    row.countLine = rel.isEmpty()
                            ? app.getString(R.string.rank_count, entry.count())
                            : app.getString(R.string.rank_count, entry.count()) + " · " + rel;
                    ranked.add(row);
                    total += entry.count();
                }
            }
            List<RankRow> podiumRows = new ArrayList<>(
                    ranked.subList(0, Math.min(3, ranked.size())));
            List<RankRow> listRows = new ArrayList<>(
                    ranked.subList(Math.min(3, ranked.size()), ranked.size()));
            listRows.addAll(excludedRows);
            String summaryText = app.getString(R.string.rank_summary, ranked.size(), total);
            a.runOnUiThread(() -> {
                if (token != pageToken || a.isFinishing() || a.isDestroyed()) {
                    return;
                }
                adapter.setData(podiumRows, listRows);
                summary.setText(summaryText);
                empty.setVisibility(ranked.isEmpty() ? View.VISIBLE : View.GONE);
            });
        }, "rank-load").start();
    }

    /** 转场就绪判定与图库页同款：可见行都已按当前数据绑完。 */
    boolean prepareVisible() {
        return adapter.prepareVisible();
    }

    /** 定位进库用第一个真实归属库；「全部壁纸」是虚拟库进不去，跳过。 */
    private static String firstRealLibId(WallpaperStore.Item item) {
        for (String owner : item.libIds) {
            if (!LibraryStore.isAll(owner) && !owner.isEmpty()) {
                return owner;
            }
        }
        return null;
    }

    /** 相对天数：今天 / 昨天 / N 天前 / N 周前 / 更早 M月d日（跨年带年份）。 */
    private static String relTime(Context ctx, long millis) {
        if (millis <= 0L) {
            return "";
        }
        Calendar now = Calendar.getInstance();
        now.setTimeInMillis(System.currentTimeMillis());
        Calendar then = Calendar.getInstance();
        then.setTimeInMillis(millis);
        long days = startOfDay(now) > startOfDay(then)
                ? (startOfDay(now) - startOfDay(then)) / 86400000L : 0L;
        if (days == 0L) {
            return ctx.getString(R.string.rank_rel_today);
        }
        if (days == 1L) {
            return ctx.getString(R.string.rank_rel_yesterday);
        }
        if (days < 7L) {
            return ctx.getString(R.string.rank_rel_days, (int) days);
        }
        if (days < 30L) {
            return ctx.getString(R.string.rank_rel_weeks, (int) (days / 7L));
        }
        String pattern = then.get(Calendar.YEAR) == now.get(Calendar.YEAR) ? "M月d日" : "yyyy年M月d日";
        return new SimpleDateFormat(pattern, Locale.CHINA).format(then.getTime());
    }

    private static long startOfDay(Calendar cal) {
        Calendar copy = (Calendar) cal.clone();
        copy.set(Calendar.HOUR_OF_DAY, 0);
        copy.set(Calendar.MINUTE, 0);
        copy.set(Calendar.SECOND, 0);
        copy.set(Calendar.MILLISECOND, 0);
        return copy.getTimeInMillis();
    }

    /** 长按行/领奖台柱：立即应用 + 排除（或恢复）+ 定位进库；弹窗统一走 AppAlertDialogBuilder。 */
    private void showRowSheet(RankRow row) {
        new AppAlertDialogBuilder(a)
                .setTitle(row.libName)
                .setItems(new CharSequence[]{
                        a.getString(R.string.rank_apply_now),
                        a.getString(row.excluded ? R.string.rank_restore : R.string.rank_exclude),
                        a.getString(R.string.rank_locate)
                }, (dialog, which) -> {
                    if (which == 0) {
                        showApplyNow(row);
                    } else if (which == 1) {
                        toggleExclude(row);
                    } else {
                        a.openLibraryAndLocate(row.libId, row.wallpaperId);
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /**
     * 「立即应用」的选面弹窗（单选列表，不配 setMessage）。
     * 选中后不另写一套上屏：接管前置判断走 {@link MainActivity#ensureTakeoverForScope}，
     * 换库确认与上屏走详情页同一个 {@link WallpaperActions#confirmApplyScope}。
     */
    private void showApplyNow(RankRow row) {
        final WallpaperStore.Item item = row.wallpaperId == null
                ? null : WallpaperStore.get(a, row.wallpaperId);
        if (item == null || row.libId == null) {
            Toast.makeText(a, R.string.locate_gone, Toast.LENGTH_SHORT).show();
            return;
        }
        final CharSequence[] faces = {
                a.getString(R.string.design_apply_home),
                a.getString(R.string.design_apply_lock)
        };
        new AppAlertDialogBuilder(a)
                .setTitle(R.string.rank_apply_now)
                .setItems(faces, (dialog, which) -> {
                    boolean home = which == 0;
                    if (a.settingWallpaper || !a.ensureTakeoverForScope(home)) {
                        return;
                    }
                    a.actions.confirmApplyScope(item, row.libId, home, !home, faces[which]);
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** 落 rank_off 到 library.json（与收藏同一套 load→改→saveItems），写完就地重读榜单。 */
    private void toggleExclude(RankRow row) {
        new Thread(() -> {
            Context app = a.getApplicationContext();
            try {
                List<WallpaperStore.Item> items = WallpaperStore.load(app);
                for (WallpaperStore.Item item : items) {
                    if (item.id.equals(row.wallpaperId)) {
                        item.rankExclude = !row.excluded;
                        break;
                    }
                }
                WallpaperStore.saveItems(app, items);
            } catch (Exception ignored) {
                return;
            }
            a.runOnUiThread(() -> {
                if (!a.isFinishing() && !a.isDestroyed()) {
                    refreshRanking();
                }
            });
        }, "rank-exclude").start();
    }

    /** 已排除缩略图的灰度滤镜：整卡降透明 + 图去饱和，与彩色正榜一眼分开。 */
    private static final ColorMatrixColorFilter GRAY_FILTER = grayFilter();

    private static ColorMatrixColorFilter grayFilter() {
        ColorMatrix matrix = new ColorMatrix();
        matrix.setSaturation(0f);
        return new ColorMatrixColorFilter(matrix);
    }

    private final class RankAdapter extends ImageAdapter {
        private List<RankRow> podium = new ArrayList<>();
        private List<RankRow> rows = new ArrayList<>();

        RankAdapter() {
            super(RankingController.this.a);
        }

        void setData(List<RankRow> podiumValue, List<RankRow> rowsValue) {
            List<MainActivity.DisplayRow> before = rankRows();
            podium = podiumValue == null ? new ArrayList<>() : podiumValue;
            rows = rowsValue == null ? new ArrayList<>() : rowsValue;
            List<MainActivity.DisplayRow> after = rankRows();
            if (!before.equals(after)) {
                a.diffRows(before, after).dispatchUpdatesTo(this);
            }
        }

        /** 榜单快照：领奖台占一格（内容是那三根柱），其余一行一格，与 getItemCount/getItemViewType 同构。 */
        private List<MainActivity.DisplayRow> rankRows() {
            List<MainActivity.DisplayRow> out = new ArrayList<>();
            if (hasPodium()) {
                List<Object> columns = new ArrayList<>();
                for (RankRow row : podium) {
                    columns.add(row.wallpaperId);
                    columns.add(row.count);
                    columns.add(row.libId);
                    columns.add(row.libName);
                    columns.add(row.excluded);
                    columns.add(a.imageRevision(row.wallpaperId));
                }
                columns.add(a.imageClearEpoch);
                out.add(a.displayRow("podium", columns));
            }
            for (RankRow row : rows) {
                out.add(a.displayRow(row.wallpaperId, row.rank, row.count, row.libId, row.libName,
                        row.countLine, row.excluded, a.imageRevision(row.wallpaperId), a.imageClearEpoch));
            }
            return out;
        }

        private boolean hasPodium() {
            return !podium.isEmpty();
        }

        @Override
        public int getItemCount() {
            return rows.size() + (hasPodium() ? 1 : 0);
        }

        @Override
        public int getItemViewType(int position) {
            return position == 0 && hasPodium() ? PODIUM : ROW;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            if (viewType == PODIUM) {
                return new PodiumHolder(a.getLayoutInflater()
                        .inflate(R.layout.item_rank_podium, parent, false));
            }
            return new RowHolder(a.getLayoutInflater()
                    .inflate(R.layout.item_rank_row, parent, false));
        }

        @Override
        void bindRow(RecyclerView.ViewHolder holder, int position) {
            if (holder instanceof PodiumHolder) {
                bindPodium((PodiumHolder) holder);
                return;
            }
            bindDense((RowHolder) holder, rows.get(position - (hasPodium() ? 1 : 0)));
        }

        /** 三柱按 2-1-3 摆：第 1 名居中，第 2 名在左、第 3 名在右；缺哪名 hide 哪柱。 */
        private void bindPodium(PodiumHolder h) {
            bindColumn(h.col2, h.label2, h.thumb2, h.count2,
                    podium.size() >= 2 ? podium.get(1) : null, 2);
            bindColumn(h.col1, h.label1, h.thumb1, h.count1,
                    podium.size() >= 1 ? podium.get(0) : null, 1);
            bindColumn(h.col3, h.label3, h.thumb3, h.count3,
                    podium.size() >= 3 ? podium.get(2) : null, 3);
        }

        private void bindColumn(LinearLayout col, TextView label, ImageView thumb,
                                TextView count, RankRow row, int rankNo) {
            if (row == null) {
                col.setVisibility(View.GONE);
                col.setOnClickListener(null);
                col.setOnLongClickListener(null);
                col.setClickable(false);
                col.setLongClickable(false);
                return;
            }
            col.setVisibility(View.VISIBLE);
            label.setText(a.getString(R.string.rank_podium, rankNo));
            a.images.thumbnail(thumb, row.wallpaperId);
            count.setText(a.getString(R.string.rank_count, row.count));
            col.setClickable(true);
            col.setLongClickable(true);
            col.setOnClickListener(v -> a.openLibraryAndLocate(row.libId, row.wallpaperId));
            col.setOnLongClickListener(v -> {
                showRowSheet(row);
                return true;
            });
        }

        /** 紧凑行：名次/灰显、胶囊与提示、右列「N 次 · 相对时间」。 */
        private void bindDense(RowHolder h, RankRow row) {
            h.no.setText(row.excluded ? "–" : String.valueOf(row.rank));
            h.no.setTextColor(MaterialColors.getColor(h.no,
                    com.google.android.material.R.attr.colorOnSurfaceVariant));
            a.images.thumbnail(h.thumb, row.wallpaperId);
            h.thumb.setColorFilter(row.excluded ? GRAY_FILTER : null);
            h.lib.setText(row.libName);
            h.tag.setVisibility(row.excluded ? View.VISIBLE : View.GONE);
            h.meta.setText(R.string.rank_restore_hint);
            h.meta.setVisibility(row.excluded ? View.VISIBLE : View.GONE);
            h.count.setText(row.countLine);
            h.card.setAlpha(row.excluded ? 0.55f : 1f);
            h.card.setClickable(true);
            h.card.setFocusable(true);
            h.card.setRippleColor(android.content.res.ColorStateList.valueOf(
                    MaterialColors.getColor(h.card,
                            com.google.android.material.R.attr.colorSecondaryContainer)));
            h.card.setOnClickListener(v -> a.openLibraryAndLocate(row.libId, row.wallpaperId));
            h.card.setOnLongClickListener(v -> {
                showRowSheet(row);
                return true;
            });
        }
    }

    private static final class PodiumHolder extends RecyclerView.ViewHolder {
        final LinearLayout col1, col2, col3;
        final TextView label1, label2, label3, count1, count2, count3;
        final ImageView thumb1, thumb2, thumb3;

        PodiumHolder(View view) {
            super(view);
            col1 = view.findViewById(R.id.rank_col1);
            col2 = view.findViewById(R.id.rank_col2);
            col3 = view.findViewById(R.id.rank_col3);
            label1 = view.findViewById(R.id.rank_label1);
            label2 = view.findViewById(R.id.rank_label2);
            label3 = view.findViewById(R.id.rank_label3);
            thumb1 = view.findViewById(R.id.rank_thumb1);
            thumb2 = view.findViewById(R.id.rank_thumb2);
            thumb3 = view.findViewById(R.id.rank_thumb3);
            count1 = view.findViewById(R.id.rank_count1);
            count2 = view.findViewById(R.id.rank_count2);
            count3 = view.findViewById(R.id.rank_count3);
        }
    }

    private static final class RowHolder extends RecyclerView.ViewHolder {
        final MaterialCardView card;
        final TextView no, lib, tag, meta, count;
        final ImageView thumb;

        RowHolder(View view) {
            super(view);
            card = (MaterialCardView) view;
            no = view.findViewById(R.id.rank_no);
            thumb = view.findViewById(R.id.rank_thumb);
            lib = view.findViewById(R.id.rank_lib);
            tag = view.findViewById(R.id.rank_tag);
            meta = view.findViewById(R.id.rank_meta);
            count = view.findViewById(R.id.rank_count);
        }
    }
}
