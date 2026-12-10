package io.github.sdnasdas.wallswitch;

import org.junit.Test;

import static org.junit.Assert.*;

/** 「倒计时被按住过一下之后接着走」的账（{@link TimerScheduler#resumeWindow}）。 */
public class TimerSchedulerResumeTest {

    private static final long MINUTE = 60_000L;
    private static final long INTERVAL = 90 * MINUTE;
    // 任意取一个时刻当 9:00
    private static final long NINE = 1_700_000_000_000L;

    /** 用户给的例子：9:00 切换、间隔 90 分钟、9:30 钉住、10:00 撤回 —— 还剩 60 分钟，11:00 切换。 */
    @Test public void heldTimeDoesNotCount() {
        long resume = NINE + 60 * MINUTE;
        long[] window = TimerScheduler.resumeWindow(resume, INTERVAL, NINE, NINE + 30 * MINUTE);
        assertNotNull(window);
        assertEquals(60 * MINUTE, window[1] - resume);
        assertEquals(NINE + 120 * MINUTE, window[1]);
        // 计时起点 = 撤回时刻 − 钉住前已经走过的 30 分钟；到点切换时距它正好一个间隔
        assertEquals(NINE + 30 * MINUTE, window[0]);
        assertEquals(INTERVAL, window[1] - window[0]);
    }

    /** 暂停同理：9:00 切换、9:30 暂停、10:00 继续 —— 11:00 切换，不是重新等一轮的 11:30。 */
    @Test public void plainPauseResumesTheSameWay() {
        long resume = NINE + 60 * MINUTE;
        long[] window = TimerScheduler.resumeWindow(resume, INTERVAL, NINE, NINE + 30 * MINUTE);
        assertNotNull(window);
        assertEquals(NINE + 120 * MINUTE, window[1]);
    }

    @Test public void resumingRightAwayOnlyWaitsForWhatIsLeft() {
        long hold = NINE + 30 * MINUTE;
        long[] window = TimerScheduler.resumeWindow(hold, INTERVAL, NINE, hold);
        assertNotNull(window);
        assertEquals(hold + 60 * MINUTE, window[1]);
    }

    /** 停多久都不影响：剩下的那段总是从恢复那一刻起算，起算点与切换点恒差一个间隔。 */
    @Test public void howLongItWasHeldMakesNoDifference() {
        long hold = NINE + 30 * MINUTE;
        for (long resume : new long[]{hold + 5 * MINUTE, hold + 2 * 60 * MINUTE, hold + 26 * 60 * MINUTE}) {
            long[] window = TimerScheduler.resumeWindow(resume, INTERVAL, NINE, hold);
            assertNotNull(window);
            assertEquals(60 * MINUTE, window[1] - resume);
            assertEquals(INTERVAL, window[1] - window[0]);
        }
    }

    /** 钉住时这一轮已经走满（切换晚点的那一会儿被按住）：接不了，调用方重新起算一整轮。 */
    @Test public void roundAlreadyOverWhenHeldIsNotResumable() {
        assertNull(TimerScheduler.resumeWindow(NINE + 2 * 60 * MINUTE, INTERVAL,
                NINE - 60 * MINUTE, NINE + 60 * MINUTE));
        assertNull(TimerScheduler.resumeWindow(NINE + 60 * MINUTE, INTERVAL,
                NINE, NINE + INTERVAL));
    }

    /** 没有可接的记录：这一面从没切过、老版本没记下按住的时刻、按住前在暂停里手动换过一张。 */
    @Test public void missingRecordIsNotResumable() {
        assertNull(TimerScheduler.resumeWindow(NINE + 60 * MINUTE, INTERVAL, 0L, NINE + 30 * MINUTE));
        assertNull(TimerScheduler.resumeWindow(NINE + 60 * MINUTE, INTERVAL, NINE, -1L));
        assertNull(TimerScheduler.resumeWindow(NINE + 60 * MINUTE, INTERVAL, NINE + 40 * MINUTE,
                NINE + 30 * MINUTE));
    }
}
