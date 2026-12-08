# 排行榜功能实现计划

## Context

在底部 Tab 栏第三个位置（此刻 / 图库 / **排行** / 设置）新增「排行榜」页：按**桌面 / 锁屏**两个分类分别统计各壁纸的上屏次数并排行。口径已与用户确认为**上屏次数**——`WallpaperStats`（v3.188 起）已按桌面/锁屏分开记录每张壁纸的上屏次数与最近上屏时刻（prefs 键 `st_<h|l>_n_<id>` / `st_<h|l>_t_<id>`），无需新增埋点，历史数据直接可用。

## 一、数据层：`WallpaperStats.java` 加聚合入口

新增：
- `public record Entry(String id, int count, long lastShown)` — 快照行
- `public static List<Entry> topShown(Context ctx, boolean forHome)` — 扫 `prefs.getAll()` 里 `st_<h|l>_n_` 前缀键，拼出 Entry 列表，按次数降序、次序按 lastShown 降序排列。只收录 count > 0 的条目（被删壁纸 `forget()` 已清键，正常不会有孤儿）。

## 二、新文件

| 文件 | 说明 |
| :- | :--- |
| `RankingController.java` | 照 `SwitchLogController` 模式的包私有 final class，持有 `MainActivity a`。`setupRankingPage()` 绑一次静态控件；`refreshRanking()` 后台线程（`"rank-load"`）取 `topShown` + `WallpaperStore.load` 反查库名，post 回 UI |
| `res/layout/page_ranking.xml` | 照 `page_gallery.xml`（tab 页）骨架：`MaterialToolbar`（title=排行榜）+ `MaterialButtonToggleGroup` 桌面/锁屏分段（复用 `@style/Widget.Ws.SegmentButton` 与 `@string/log_tab_home`/`log_tab_lock`）+ 一行汇总 TextView + `RecyclerView`；空态用居中 TextView（「还没有上屏记录（v3.188 起开始统计）」） |
| `res/layout/item_rank_row.xml` | 描边卡行：名次数字（前 3 名 colorPrimary 高亮）+ 48dp 圆角缩略图 + 中列（库名 + 「上屏 N 次 · 最近 M月d日 HH:mm」）+ 右侧大数字次数 |
| `res/drawable/ic_nav_ranking.xml` | 描边图标，照 `ic_nav_now.xml` 风格（领奖台三柱） |
| `res/drawable/ic_nav_ranking_filled.xml` | 胶囊态填充版，照 `ic_nav_now_filled.xml` 风格 |

列表 Adapter 继承 `ImageAdapter`，缩略图走 `a.images.thumbnail(view, id)`（与日志卡同一管线）；点行调现成的 `a.openLibraryAndLocate(libId, wallpaperId)` 定位进库。

## 三、接线改动

1. **`res/menu/bottom_nav.xml`**：在 `nav_gallery` 与 `nav_settings` 之间插入 `nav_ranking`（icon=`@drawable/ic_nav_ranking`，title=`@string/tab_ranking`）→ 落位第三栏。
2. **`res/values/strings.xml`**：`tab_ranking`=排行、`rank_page_title`=排行榜、`rank_summary`=「%1$d 张上过屏 · 合计 %2$d 次」、`rank_empty`、`rank_last`=「最近 %1$s」，带版本注释块。
3. **`res/layout/activity_main.xml`**：`page_host` 里 `page_gallery` 之后加 `<include android:id="@+id/page_ranking" layout="@layout/page_ranking" android:visibility="gone" />`。
4. **`MainActivity.java`**（共 5 处）：
   - onCreate：`pageRanking = findViewById(R.id.page_ranking);`、`ranking = new RankingController(this); ranking.setupRankingPage();`
   - `showTab()` L643 target 映射加 `nav_ranking ? pageRanking` 分支；L650 prepare 分支加 `ranking.refreshRanking()`
   - `motion.replace` 就绪回调加 `id == R.id.nav_ranking ? ranking.prepareVisible()`
   - `applyBottomNavStyle()` L571-576 图标映射加一行胶囊/经典切换
5. **`app/build.gradle`**：`versionCode` +1，`versionName` 3.195 → 3.196。

## 四、验证

1. 根目录跑 `.\check\check.cmd`，期望输出 `== Java type check PASSED ==`。
2. 改动以 diff 形式展示给用户确认；提交信息拟为 `v3.196 排行榜：桌面/锁屏上屏次数排行`。push 需用户单独确认（触发 CI 打包）。
