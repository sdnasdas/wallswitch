package io.github.sdnasdas.wallswitch;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 切换日志（桌面、锁屏各一份文件，各记各的账）。
 *
 * 三个数各管一件事，别再互相顶包：
 * <ul>
 *   <li><b>间隔</b> = 距上一条「重置过计时」的记录过了多少分钟。重置计时的有：任何一次上屏
 *       （自动/手动/换库）、改间隔那一次重排、钉住；不重置的有：改模式（格子没动）、清空（那是终止）。
 *       倒计时被按住过一下再接着走的（暂停 → 继续、钉住 → 撤回）有个例外：那一行「继续」把起算点挪到
 *       「此刻 − 按住前已经走过的那段」（见 {@link #recordResumed}），所以之后第一条自动切换的「间隔」
 *       仍等于这张实际停留的时长，被按住的那段时间不算在内。</li>
 *   <li><b>误差</b> = 实际执行时刻 − 当时排定的下次触发时刻（就是小组件上那个「预计」）。只有自动那条算。</li>
 *   <li><b>下次约</b> = 这次操作重排之后的下次触发时刻。手动、换库、改间隔、改模式、继续这几类行带。</li>
 * </ul>
 * 以前两个范围共用一个「上一条时间」，于是桌面刚记一条、锁屏紧接着记一条时，锁屏那行会被算成
 * 「间隔 1 分钟」——看着像 1 分钟切了一张，其实只是日志串了范围（v3.10 起就是这样，不是调度问题）。
 *
 * 格式：一条一行，段头讲清版本/范围/设置/模式，换天时插一行日期，配置变更当场插一行标记：
 * <pre>
 * === v3.67 · 桌面 · 每 60 分钟 · 随机切换 ===
 *
 * 2026-09-30
 *   01:35  雪山  （间隔 16分 · 手动 · 下次约 02:35）
 *   02:38  海岸  （间隔 63分，误差 3分）
 *   03:00  —— 间隔 60→90 分钟 · 距上张走了 22 分 · 下次约 04:30 ——
 *   04:33  林间  （间隔 93分，误差 3分）
 *   05:40  —— 换库「自然」· 距上张走了 67 分 · 下次约 07:10 ——
 *   05:52  —— 改为顺序切换 · 下次约 07:10 不变 ——
 *   07:14  溪谷  （间隔 94分，误差 4分）
 *   07:44  —— 钉住「精选」的一张壁纸 · 距上张走了 30 分 · 这一面停住，不再自动换 ——
 *   08:04  —— 继续 · 下次约 09:04 ——
 *   09:06  月夜  （间隔 92分，误差 2分）
 *   09:20  —— 停：桌面槽位已清空 ——
 * </pre>
 * 每个版本段的第一条不带括号（那会儿没有可比的上一条）。
 * 07:44 到 08:04 那 20 分钟被按住不算：溪谷这一轮走了 30 + 62 = 92 分钟，与下一行的「间隔」对得上。
 *
 * 记录行行尾还藏着一段 {@code [w:<壁纸id> l:<库id>]}：点日志看缩略图时按 id 反查，
 * 壁纸/库改名都不影响（「钉住」那一行也带，点得进去）。日志窗显示、复制和手动导出前由 {@link #stripRefs} 剥掉，
 * 私有文件里留着。
 *
 * 文件写在应用私有目录 {@code files/switch_log_home.txt} / {@code switch_log_lock.txt}；
 * 需要给用户看时从设置页手动导出，不再自动镜像公共目录。
 */
public final class SwitchLog {

    private static final String PREFS_NAME = "settings";
    // 以下三套键都按范围加 _h/_l 后缀（与调度侧 last_run_/next_trigger_ 的后缀口径一致）
    private static final String KEY_VERSION_PREFIX = "switch_log_version_";
    // 上一条正文记录的时间：管空行与日期行，也是标记行里「距上张走了多少分」的基准
    private static final String KEY_TIME_PREFIX = "switch_log_time_";
    // 本轮计时的起算点：只有上屏和改间隔重排会推进它
    private static final String KEY_ANCHOR_PREFIX = "switch_log_anchor_";
    // 弹窗的展示顺序（最新在前 / 按写入顺序），与文件内容无关，只影响显示
    private static final String KEY_ORDER_DESC = "switch_log_order_desc";
    // v3.67 及以前两个范围共用的一套，拆开后没人读，只在清空时一并处理
    private static final String LEGACY_VERSION = "switch_log_version";
    private static final String LEGACY_TIME = "switch_log_time";

    private static final String FILE_HOME = "switch_log_home.txt";
    private static final String FILE_LOCK = "switch_log_lock.txt";
    private static final String FILE_LEGACY = "switch_log.txt";

    /** 主线程也能调的那几个写入（手动/换库/配置标记）都排到这里，界面不等文件 IO。 */
    private static final Executor EXECUTOR = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "switch-log");
        thread.setDaemon(true);
        return thread;
    });

    private SwitchLog() {
    }

    private static String suffix(boolean forHome) {
        return forHome ? "_h" : "_l";
    }

    /** 某范围的日志文件名（打包/还原按这个名字取）。 */
    public static String fileName(boolean forHome) {
        return forHome ? FILE_HOME : FILE_LOCK;
    }

    /** 某范围的日志文件（应用私有目录）。 */
    public static File logFile(Context ctx, boolean forHome) {
        return new File(ctx.getFilesDir(), fileName(forHome));
    }

    /**
     * 记一次「定时自动切换」成功。同步写文件：调用方本来就在 Worker/补切的后台线程里，
     * 排队写会在进程被回收时丢掉刚发生的这一条。
     *
     * @param detail          这次切到哪张的可读描述（见 TimerScheduler.switchDetail）
     * @param plannedMillis   这次切换之前排定的触发时刻（覆盖 next_trigger 前先读出来），无记录传 -1
     * @param wallpaperId     这次上屏那张的 id；写进行尾的隐藏段，供点日志反查
     * @param libId           这次切换所在库的 id；同上
     */
    public static void recordAuto(Context ctx, boolean forHome, String detail, long plannedMillis,
                                  String wallpaperId, String libId) {
        if (ctx == null) {
            return;
        }
        long now = System.currentTimeMillis();
        String parens = "";
        if (!firstEntry(ctx, forHome)) {
            long gap = minutesBetween(anchor(ctx, forHome), now);
            if (plannedMillis > 0L) {
                long drift = Math.round((now - plannedMillis) / 60000.0);
                parens = ctx.getString(R.string.log_suffix_auto, gap, drift);
            } else {
                parens = ctx.getString(R.string.log_suffix_gap_only, gap);
            }
        }
        write(ctx, forHome, now, entryLine(ctx, now, detail, parens), now, wallpaperId, libId);
    }

    /**
     * 记一次「用户主动把一张新图弄上了屏」：卡片双击、通知的上一张/下一张、小组件点按、
     * 长按设为主页、删掉屏上那张后自动推进的那一次（都收口在 TimerScheduler.restartScope）。
     * 异步写，主线程调用安全。
     *
     * @param tag             这一条是什么（「手动」），已由调用方取好文案
     * @param nextTriggerMillis 重排后的下次触发时刻，用于「下次约」
     */
    public static void recordManual(Context ctx, boolean forHome, String detail,
                                    String tag, long nextTriggerMillis,
                                    String wallpaperId, String libId) {
        if (ctx == null) {
            return;
        }
        final long now = System.currentTimeMillis();
        final Context app = ctx.getApplicationContext();
        EXECUTOR.execute(() -> {
            String gapPart = firstEntry(app, forHome)
                    ? "" : app.getString(R.string.log_gap_part, minutesBetween(anchor(app, forHome), now));
            String parens;
            if (nextTriggerMillis > 0L) {
                parens = app.getString(R.string.log_suffix_manual,
                        gapPart, tag, TimerScheduler.clockText(app, nextTriggerMillis));
            } else if (LibraryStore.isEventTrigger(app, forHome)) {
                // 事件档：没有「下次约几点」，只有「下次回桌面时 / 下次灭屏时」
                parens = app.getString(forHome ? R.string.log_suffix_manual_return
                        : R.string.log_suffix_manual_screen_off, gapPart, tag);
            } else {
                // 暂停中手动切一张：没有「下次」可承诺（任务已撤），只标这一张停在这儿
                parens = app.getString(R.string.log_suffix_manual_paused, gapPart, tag);
            }
            write(app, forHome, now, entryLine(app, now, detail, parens), now, wallpaperId, libId);
        });
    }

    /** 记一行「改了切换间隔」：它重排了定时，所以本轮起算点挪到此刻。异步写。 */
    public static void recordIntervalChange(Context ctx, boolean forHome,
                                            int oldSeconds, int newSeconds, long nextTriggerMillis) {
        recordConfig(ctx, forHome, true, (c, prevTime, now) ->
                c.getString(R.string.log_config_interval, oldSeconds / 60, newSeconds / 60,
                        walkedPart(c, prevTime, now), TimerScheduler.clockText(c, nextTriggerMillis)));
    }

    /** 记一行「改了切换模式」：格子没动，所以不重排、起算点也不挪。异步写。 */
    public static void recordModeChange(Context ctx, boolean forHome, String modeText,
                                        long nextTriggerMillis) {
        recordConfig(ctx, forHome, false, (c, prevTime, now) ->
                nextTriggerMillis > 0L
                        ? c.getString(R.string.log_config_mode, modeText,
                                TimerScheduler.clockText(c, nextTriggerMillis))
                        : c.getString(R.string.log_config_mode_no_next, modeText));
    }

    /** 记一行「改了触发方式」（定时 / 回桌面 / 灭屏，v3.152 / v3.170）。异步写。 */
    public static void recordTriggerChange(Context ctx, boolean forHome, String modeText) {
        recordConfig(ctx, forHome, false, (c, prevTime, now) ->
                c.getString(R.string.log_config_trigger, modeText));
    }

    /** 记一行「夜间无可切，本轮跳过」：不算失败、不挪起算点（下一轮照原节奏来）。异步写。 */
    public static void recordNightSkipped(Context ctx, boolean forHome) {
        recordConfig(ctx, forHome, false, (c, prevTime, now) ->
                c.getString(R.string.log_config_night_skipped));
    }

    /**
     * 记一行「该范围换了库」。它和手动切换一样把计时重新起算（所以 reanchor），但这一刻新库
     * 还没真的上屏（接管同步在另一个线程里跑），所以只写库名、不写壁纸标题。异步写。
     */
    public static void recordSwitchLib(Context ctx, boolean forHome, String libName,
                                       long nextTriggerMillis) {
        recordConfig(ctx, forHome, true, (c, prevTime, now) ->
                c.getString(R.string.log_config_switch_lib, libName,
                        walkedPart(c, prevTime, now),
                        TimerScheduler.clockText(c, nextTriggerMillis)));
    }

    /** 记一行「该范围停了」（槽位被清空）。异步写。 */
    public static void recordStopped(Context ctx, boolean forHome) {
        recordConfig(ctx, forHome, false, (c, prevTime, now) ->
                c.getString(R.string.log_config_stopped,
                        c.getString(forHome ? R.string.scope_home : R.string.scope_lock)));
    }

    /** 记一行「这一面暂停了」：任务撤掉、屏上这张停住，所以不挪计时起点。异步写。 */
    public static void recordPaused(Context ctx, boolean forHome) {
        recordConfig(ctx, forHome, false, (c, prevTime, now) ->
                c.getString(R.string.log_config_paused,
                        c.getString(forHome ? R.string.scope_home : R.string.scope_lock)));
    }

    /**
     * 记一行「一键设置钉住了某张」：这一面的倒计时从此刻被按住（恢复时接着走剩下的那段，见
     * {@link TimerScheduler#resumeCountdown}），所以本轮起算点挪到此刻 —— 之后第一条自动切换写的「间隔」
     * 正好等于被它顶下去的那张实际停留的时长。异步写。
     *
     * @param wallpaperId 钉住的那张；写进行尾的隐藏段，点这一行能定位、长按能看缩略图
     * @param libId       钉住的那张所在的库的 id；同上
     */
    public static void recordPinned(Context ctx, boolean forHome, String libName,
                                    String wallpaperId, String libId) {
        recordConfig(ctx, forHome, System.currentTimeMillis(), (c, prevTime, now) ->
                c.getString(R.string.log_config_pinned, libName, walkedPart(c, prevTime, now)),
                wallpaperId, libId);
    }

    /**
     * 记一行「继续自动切换」。倒计时是接着走的（暂停 → 继续、钉住 → 撤回都接着走剩下的那段），
     * 所以本轮起算点挪到 {@code anchorMillis} —— 那是调度侧记下的虚拟上屏时刻（此刻 − 按住前已经走过的那段），
     * 不是此刻；从此刻重新起算一整轮的调用方传此刻。异步写。
     *
     * @param anchorMillis 本轮计时起点；不大于 0 表示不挪
     */
    public static void recordResumed(Context ctx, boolean forHome, long nextTriggerMillis, long anchorMillis) {
        recordConfig(ctx, forHome, anchorMillis, (c, prevTime, now) ->
                c.getString(R.string.log_config_resumed,
                        TimerScheduler.clockText(c, nextTriggerMillis)), null, null);
    }

    /** 标记行里的「距上张走了多少分」；这一面还没有过记录（刚清空/刚装）时整段不写，免得冒 0 分。 */
    private static String walkedPart(Context ctx, long prevTime, long now) {
        return prevTime <= 0L
                ? "" : ctx.getString(R.string.log_gap_walked, minutesBetween(prevTime, now));
    }

    /** 配置标记行的公共流程：拼文案 → 落文件；起算点怎么挪见下面带 anchorMillis 的那一版。 */
    private interface ConfigText {
        String build(Context ctx, long prevTime, long now);
    }

    /** reanchor = true 把起算点挪到这一行的时刻（与落盘同一笔写入，不给别的行插进来的机会）。 */
    private static void recordConfig(Context ctx, boolean forHome, boolean reanchor, ConfigText text) {
        recordConfig(ctx, forHome, reanchor ? System.currentTimeMillis() : 0L, text, null, null);
    }

    /**
     * @param anchorMillis 本轮计时起点，见 {@link #write}；不大于 0 不挪
     * @param wallpaperId 这一行提到的那张（只有「钉住」带），写进行尾隐藏段
     */
    private static void recordConfig(Context ctx, boolean forHome, long anchorMillis, ConfigText text,
                                     String wallpaperId, String libId) {
        if (ctx == null) {
            return;
        }
        final long now = System.currentTimeMillis();
        final Context app = ctx.getApplicationContext();
        EXECUTOR.execute(() -> {
            long prevTime = prefs(app).getLong(KEY_TIME_PREFIX + suffix(forHome), 0L);
            String body = app.getString(R.string.log_config_line, timeOf(now), text.build(app, prevTime, now));
            write(app, forHome, now, body, anchorMillis, wallpaperId, libId);
        });
    }

    /** 该范围还有没有可比的前一条：版本段第一条、或清空过（起算点被抹掉）都没有。 */
    private static boolean firstEntry(Context ctx, boolean forHome) {
        SharedPreferences prefs = prefs(ctx);
        String suffix = suffix(forHome);
        return !appVersion(ctx).equals(prefs.getString(KEY_VERSION_PREFIX + suffix, null))
                || prefs.getLong(KEY_ANCHOR_PREFIX + suffix, 0L) <= 0L;
    }

    private static long anchor(Context ctx, boolean forHome) {
        return prefs(ctx).getLong(KEY_ANCHOR_PREFIX + suffix(forHome), 0L);
    }

    /**
     * 抹掉某范围的计时起点：该范围停了（槽位清空），下次再上屏时不该跟几天前那条比间隔。
     * 纯 prefs 写，任何线程可调。
     */
    public static void resetAnchor(Context ctx, boolean forHome) {
        if (ctx == null) {
            return;
        }
        prefs(ctx).edit().remove(KEY_ANCHOR_PREFIX + suffix(forHome)).apply();
    }

    /**
     * 落一行正文：需要时补空行 + 版本段头 + 日期行，写完推进记账时间并按需同步导出目录。
     *
     * @param anchorMillis 本轮计时起点：大于 0 才挪。上屏与「钉住」传这一行的时刻；倒计时接着走的
     *                    「继续」传调度侧算出的虚拟上屏时刻（此刻 − 按住前已经走过的那段），
     *                    不是这一行的时刻；不重置计时的行传 0
     * @param wallpaperId 记录行带上「这一行切到的是哪张」的 id（行尾隐藏段，显示前会剥掉）；
     *                    配置行里只有「钉住」带，其余传 null
     * @param libId       同上，切换所在库的 id
     */
    private static void write(Context ctx, boolean forHome, long now, String body, long anchorMillis,
                              String wallpaperId, String libId) {
        SharedPreferences prefs = prefs(ctx);
        String suffix = suffix(forHome);
        String version = appVersion(ctx);
        boolean newBlock = !version.equals(prefs.getString(KEY_VERSION_PREFIX + suffix, null));
        long lastTime = prefs.getLong(KEY_TIME_PREFIX + suffix, 0L);
        File file = logFile(ctx, forHome);

        StringBuilder sb = new StringBuilder();
        if (newBlock) {
            if (file.exists() && file.length() > 0) {
                sb.append('\n');
            }
            String modeText = ctx.getString(
                    LibraryStore.MODE_RANDOM.equals(LibraryStore.scopeMode(ctx, forHome))
                            ? R.string.mode_random : R.string.mode_order);
            if (LibraryStore.scopeDaily(ctx, forHome)) {
                // 「每日一切」：段头写每天几点，而不是 1440 分钟这种没意义的「间隔」
                int minute = LibraryStore.scopeDailyMinute(ctx, forHome);
                sb.append(ctx.getString(R.string.log_block_header_daily, version,
                        ctx.getString(forHome ? R.string.scope_home : R.string.scope_lock),
                        String.format(Locale.getDefault(), "%02d:%02d", minute / 60, minute % 60),
                        modeText)).append('\n');
            } else {
                sb.append(ctx.getString(R.string.log_block_header, version,
                        ctx.getString(forHome ? R.string.scope_home : R.string.scope_lock),
                        Math.max(1, LibraryStore.scopeIntervalSeconds(ctx, forHome) / 60),
                        modeText)).append('\n');
            }
            sb.append('\n').append(dateOf(now)).append('\n');
        } else if (lastTime <= 0L || !sameDay(lastTime, now)) {
            sb.append('\n').append(dateOf(now)).append('\n');
        }
        sb.append(withRef(body, wallpaperId, libId)).append('\n');

        append(file, sb.toString());
        SharedPreferences.Editor editor = prefs.edit()
                .putString(KEY_VERSION_PREFIX + suffix, version)
                .putLong(KEY_TIME_PREFIX + suffix, now);
        if (anchorMillis > 0L) {
            editor.putLong(KEY_ANCHOR_PREFIX + suffix, anchorMillis);
        }
        editor.apply();
        // 私有文件就是唯一真源；需要给用户看时由「导出日志」统一打包，不再镜像公共目录。
    }

    private static String entryLine(Context ctx, long now, String detail, String parens) {
        return ctx.getString(R.string.log_entry_line, timeOf(now), detail, parens);
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static long minutesBetween(long from, long to) {
        return from <= 0L ? 0L : Math.max(0L, Math.round((to - from) / 60000.0));
    }

    private static boolean sameDay(long a, long b) {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(new Date(a))
                .equals(new SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(new Date(b)));
    }

    private static String dateOf(long millis) {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(new Date(millis));
    }

    private static String timeOf(long millis) {
        return new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(millis));
    }

    /** 某范围日志全文（没有或读不到返回空串）。纯 IO，调用方放后台线程。 */
    public static String readAllText(Context ctx, boolean forHome) {
        try {
            return new String(Files.readAllBytes(logFile(ctx, forHome).toPath()), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    /** 日志弹窗的展示顺序：true = 最新在前（默认），false = 按写入顺序。 */
    public static boolean newestFirst(Context ctx) {
        return ctx == null || prefs(ctx).getBoolean(KEY_ORDER_DESC, true);
    }

    /** 保存展示顺序（弹窗里那颗开关拨一下就落盘，下次点开照旧）。 */
    public static void setNewestFirst(Context ctx, boolean newestFirst) {
        if (ctx == null) {
            return;
        }
        prefs(ctx).edit().putBoolean(KEY_ORDER_DESC, newestFirst).apply();
    }

    /**
     * 按展示顺序重排日志正文——只服务显示，文件永远按时间顺序追加。
     *
     * 按「版本段 → 日期组 → 记录行」三层各自反转，段头与日期行仍领着它们自己的记录，
     * 所以倒过来读不会出现「记录在上、它的日期在下」。空行按原格式重新补：段前一行、
     * 每个日期行前一行。{@code newestFirst=false} 时原样返回（文件本来就是这个顺序）。
     */
    public static String reorder(String content, boolean newestFirst) {
        if (content == null || content.isEmpty()) {
            return content == null ? "" : content;
        }
        if (!newestFirst) {
            return content;
        }
        List<Segment> segments = parseSegments(content);
        StringBuilder sb = new StringBuilder();
        for (int i = segments.size() - 1; i >= 0; i--) {
            Segment segment = segments.get(i);
            if (segment.header != null) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(segment.header).append('\n');
            }
            for (int g = segment.groups.size() - 1; g >= 0; g--) {
                DayGroup group = segment.groups.get(g);
                if (group.date != null) {
                    if (sb.length() > 0) {
                        sb.append('\n');
                    }
                    sb.append(group.date).append('\n');
                }
                for (int l = group.lines.size() - 1; l >= 0; l--) {
                    sb.append(group.lines.get(l)).append('\n');
                }
            }
        }
        return sb.toString();
    }

    /** 记录行的时间前缀（{@code log_entry_line} 的形状：两空格缩进 + HH:mm + 两空格）。 */
    private static final Pattern ENTRY_TIME = Pattern.compile("^\\d{1,2}:\\d{2}\\s{2}");

    /** 记录行行尾的 id 段：{@code [w:<壁纸id> l:<库id>]}；显示、复制、导出前都会剥掉。 */
    private static final Pattern REF_SUFFIX =
            Pattern.compile("\\s*\\[w:([^\\]\\s]*)\\s+l:([^\\]\\s]*)\\]\\s*$");

    /** 记录行行尾藏着的两把 id：这一行上屏的那张、当时所在的库。 */
    public static final class EntryRef {
        public final String wallpaperId;
        public final String libId;

        private EntryRef(String wallpaperId, String libId) {
            this.wallpaperId = wallpaperId;
            this.libId = libId;
        }
    }

    /** 一条能点开的记录行拆出来的东西。 */
    public static final class RecordLine {
        /** 去掉行尾 id 段后的整行原文（反查 id 索引的键）。 */
        public final String line;
        /** 切换所在库的名字；老格式（库名缺失、第一对引号直接是壁纸标题）为 null。 */
        public final String libName;
        /** 壁纸标题：只有 v3.138 之前落盘的老格式行才有；新格式恒为 null。 */
        public final String title;

        private RecordLine(String line, String libName, String title) {
            this.line = line;
            this.libName = libName;
            this.title = title;
        }
    }

    /**
     * 拆一条记录行，给「点记录行看缩略图」用。只认记录行（新格式 {@code 桌面「库名」（…）}）。
     *
     * <p>段头、日期行、配置行一律返回 null：配置行以 {@code ——} 开头或不含范围词。
     *
     * <p>老格式是 {@code 桌面「库名」「标题」}（更老的没有库名：{@code 桌面「标题」}）：
     * 紧跟着第一对引号又来一个「，那第一对就是库名、第二对是标题；新格式只有一对，就是库名
     * （标题功能已下线）。老行没有库名时它会按新格式被当成库名读——只影响显示，反查走行尾 id。
     */
    public static RecordLine parseRecordLine(Context ctx, String line) {
        if (ctx == null || line == null) {
            return null;
        }
        String text = line.trim();
        int open = text.indexOf('「');
        if (open <= 0) {
            return null;
        }
        String head = text.substring(0, open);
        if (!ENTRY_TIME.matcher(head).lookingAt()
                || !(head.endsWith(ctx.getString(R.string.scope_home))
                || head.endsWith(ctx.getString(R.string.scope_lock)))) {
            return null;
        }
        int firstClose = text.indexOf('」', open + 1);
        if (firstClose < 0) {
            return null;
        }
        String libName = text.substring(open + 1, firstClose);
        String title = null;
        if (firstClose + 1 < text.length() && text.charAt(firstClose + 1) == '「') {
            int titleOpen = firstClose + 1;
            int close = text.lastIndexOf('」');
            title = close > titleOpen + 1 ? text.substring(titleOpen + 1, close) : null;
        }
        return new RecordLine(text, libName, title);
    }

    /** 给记录行追加行尾 id 段；两把 id 都没有（配置行）时原样返回。 */
    private static String withRef(String body, String wallpaperId, String libId) {
        if ((wallpaperId == null || wallpaperId.isEmpty())
                && (libId == null || libId.isEmpty())) {
            return body;
        }
        return body + " [w:" + (wallpaperId == null ? "" : wallpaperId)
                + " l:" + (libId == null ? "" : libId) + "]";
    }

    /**
     * 剥掉每行行尾的 id 段——日志窗显示、复制、导出目录镜像都用这份，用户看不到 id。
     * 只剥行尾：标题正文里碰巧写了同样的字样不归它管。
     */
    public static String stripRefs(String content) {
        if (content == null || content.isEmpty()) {
            return content;
        }
        StringBuilder sb = new StringBuilder(content.length());
        String[] lines = content.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            boolean cr = line.endsWith("\r");
            if (cr) {
                line = line.substring(0, line.length() - 1);
            }
            sb.append(REF_SUFFIX.matcher(line).replaceFirst(""));
            if (cr) {
                sb.append('\r');
            }
            if (i < lines.length - 1) {
                sb.append('\n');
            }
        }
        return sb.toString();
    }

    /** 一条物理日志行：显示文字与它自己的 id 段始终绑在一起，不用显示文字反查。 */
    public static final class DisplayLine {
        public final String text;
        public final EntryRef ref;

        private DisplayLine(String text, EntryRef ref) {
            this.text = text;
            this.ref = ref;
        }
    }

    /**
     * 把已经排好序的日志正文拆成物理行，并逐行取下自己的 id 段。
     *
     * <p>必须先 {@link #reorder} 再拆：倒序时整行（包括隐藏 id）一起移动，同文字记录也不会串图。
     * 不再用「显示行 → id 列表」索引——时间只有分钟、标题又已下线，同文字是连续切换的正常结果。
     */
    public static List<DisplayLine> parseDisplayLines(String content) {
        List<DisplayLine> out = new ArrayList<>();
        if (content == null || content.trim().isEmpty()) {
            return out;
        }
        for (String raw : content.split("\n", -1)) {
            String line = raw.endsWith("\r") ? raw.substring(0, raw.length() - 1) : raw;
            Matcher matcher = REF_SUFFIX.matcher(line);
            if (matcher.find()) {
                out.add(new DisplayLine(line.substring(0, matcher.start()),
                        new EntryRef(matcher.group(1), matcher.group(2))));
            } else {
                out.add(new DisplayLine(line, null));
            }
        }
        return out;
    }

    /** 把正文拆成「版本段 → 日期组 → 记录行」；没有段头/日期行的记录归进对应字段为 null 的那一层。 */
    private static List<Segment> parseSegments(String content) {
        List<Segment> segments = new ArrayList<>();
        Segment segment = null;
        DayGroup group = null;
        for (String raw : content.split("\n")) {
            String line = raw.endsWith("\r") ? raw.substring(0, raw.length() - 1) : raw;
            if (line.trim().isEmpty()) {
                continue;
            }
            if (line.startsWith("=== ")) {
                segment = new Segment();
                segment.header = line;
                segments.add(segment);
                group = null;
            } else if (isDateLine(line)) {
                segment = ensureSegment(segments, segment);
                group = new DayGroup();
                group.date = line;
                segment.groups.add(group);
            } else {
                segment = ensureSegment(segments, segment);
                if (group == null) {
                    group = new DayGroup();
                    segment.groups.add(group);
                }
                group.lines.add(line);
            }
        }
        return segments;
    }

    private static Segment ensureSegment(List<Segment> segments, Segment current) {
        if (current != null) {
            return current;
        }
        Segment created = new Segment();
        segments.add(created);
        return created;
    }

    /** 日期行就是正文里独占一行的 {@code yyyy-MM-dd}（与 {@link #dateOf} 同一形状）。 */
    private static boolean isDateLine(String line) {
        if (line.length() != 10 || line.charAt(4) != '-' || line.charAt(7) != '-') {
            return false;
        }
        for (int i = 0; i < 10; i++) {
            if (i != 4 && i != 7 && !Character.isDigit(line.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    /** 一个版本段：段头 + 它下面的若干日期组。 */
    private static final class Segment {
        String header;
        final List<DayGroup> groups = new ArrayList<>();
    }

    /** 一个日期组：日期行 + 它下面的记录行。 */
    private static final class DayGroup {
        String date;
        final List<String> lines = new ArrayList<>();
    }

    /**
     * 某范围最近一条记录的时间（MM-dd HH:mm），没有则 null。取记账偏好值，不去正文里截字符串。
     * 纯读，调用方放后台线程。
     */
    public static String latestTimeLabel(Context ctx, boolean forHome) {
        if (ctx == null) {
            return null;
        }
        long last = prefs(ctx).getLong(KEY_TIME_PREFIX + suffix(forHome), 0L);
        return last > 0L
                ? new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(new Date(last))
                : null;
    }

    /**
     * 清空两个范围的日志：私有目录两份文件、三套按范围键，外加 v3.67 及以前那份共用的
     * {@code switch_log.txt} 和它的两个键（拆开后没人再读写，留着只会让人以为还有记录）。
     * 纯 IO。
     */
    public static void clear(Context ctx) {
        if (ctx == null) {
            return;
        }
        for (String name : new String[]{FILE_HOME, FILE_LOCK, FILE_LEGACY}) {
            try {
                Files.deleteIfExists(new File(ctx.getFilesDir(), name).toPath());
            } catch (Exception ignored) {
            }
        }
        SharedPreferences.Editor editor = prefs(ctx).edit();
        for (boolean forHome : new boolean[]{true, false}) {
            String suffix = suffix(forHome);
            editor.remove(KEY_VERSION_PREFIX + suffix)
                    .remove(KEY_TIME_PREFIX + suffix)
                    .remove(KEY_ANCHOR_PREFIX + suffix);
        }
        editor.remove(LEGACY_VERSION).remove(LEGACY_TIME).apply();
    }

    private static void append(File file, String text) {
        try (OutputStream out = new FileOutputStream(file, true)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    /** 当前安装包的版本名（日志分段用）。 */
    private static String appVersion(Context ctx) {
        try {
            String version = ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0).versionName;
            return version == null || version.isEmpty() ? "unknown" : version;
        } catch (Exception e) {
            return "unknown";
        }
    }
}
