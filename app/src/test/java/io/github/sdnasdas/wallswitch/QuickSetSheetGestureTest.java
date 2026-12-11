package io.github.sdnasdas.wallswitch;

import org.junit.Test;

import static org.junit.Assert.*;

public class QuickSetSheetGestureTest {
    private final QuickSetSheetDialog.DragGesture gesture =
            new QuickSetSheetDialog.DragGesture(0f, 8f);

    @Test public void tapAndJitterStayWithTheControl() {
        gesture.begin(20f, 200f, true);
        gesture.move(23f, 204f);
        assertFalse(gesture.isPulling());
        assertEquals(0f, gesture.offset(), 0f);
        assertFalse(gesture.shouldDismiss());
    }

    @Test public void downwardSwipeMovesImmediatelyAfterTouchSlop() {
        gesture.begin(20f, 200f, true);
        gesture.move(20f, 208f);
        assertFalse(gesture.isPulling());
        gesture.move(20f, 209f);
        assertTrue(gesture.isPulling());
        assertEquals(9f, gesture.offset(), 0f);
        assertTrue(gesture.shouldDismiss());
    }

    @Test public void retreatingToStartCancelsDismissal() {
        gesture.begin(20f, 200f, true);
        gesture.move(20f, 380f);
        assertEquals(180f, gesture.offset(), 0f);
        assertTrue(gesture.shouldDismiss());
        gesture.move(20f, 200f);
        assertEquals(0f, gesture.offset(), 0f);
        assertFalse(gesture.shouldDismiss());
        gesture.move(20f, 340f);
        assertEquals(140f, gesture.offset(), 0f);
        assertTrue(gesture.shouldDismiss());
    }

    @Test public void scrollingGestureCannotBecomeDismissalOnReachingTheTop() {
        gesture.begin(20f, 200f, false);
        gesture.move(20f, 350f);
        gesture.move(20f, 900f);
        assertFalse(gesture.isPulling());
        assertEquals(0f, gesture.offset(), 0f);
        assertFalse(gesture.shouldDismiss());
    }

    @Test public void aNewGestureAtTheTopCanDismiss() {
        gesture.begin(20f, 200f, false);
        gesture.move(20f, 500f);
        gesture.begin(20f, 200f, true);
        gesture.move(20f, 250f);
        assertEquals(50f, gesture.offset(), 0f);
        assertTrue(gesture.shouldDismiss());
    }

    @Test public void upwardOrHorizontalMovementCannotBecomeDismissal() {
        gesture.begin(20f, 200f, true);
        gesture.move(20f, 150f);
        gesture.move(20f, 500f);
        assertFalse(gesture.isPulling());
        assertFalse(gesture.shouldDismiss());

        gesture.begin(20f, 200f, true);
        gesture.move(60f, 210f);
        gesture.move(60f, 500f);
        assertFalse(gesture.isPulling());
        assertFalse(gesture.shouldDismiss());
    }

    @Test public void tinyUpwardJitterDoesNotBlockADownwardPull() {
        gesture.begin(20f, 200f, true);
        gesture.move(20f, 198f);
        gesture.move(20f, 320f);
        assertTrue(gesture.isPulling());
        assertEquals(120f, gesture.offset(), 0f);
        assertTrue(gesture.shouldDismiss());
    }

    @Test public void cancelledPullCannotResumeUntilNextDown() {
        gesture.begin(20f, 200f, true);
        gesture.move(20f, 380f);
        gesture.cancel();
        gesture.move(20f, 600f);
        assertEquals(0f, gesture.offset(), 0f);
        assertFalse(gesture.shouldDismiss());
        gesture.begin(20f, 200f, true);
        assertFalse(gesture.isPulling());
        gesture.move(20f, 320f);
        assertTrue(gesture.shouldDismiss());
    }

    @Test public void aFreshTapDoesNotInheritThePreviousPull() {
        gesture.begin(20f, 200f, true);
        gesture.move(20f, 380f);
        gesture.begin(50f, 600f, true);
        assertFalse(gesture.isPulling());
        assertEquals(0f, gesture.offset(), 0f);
        assertFalse(gesture.shouldDismiss());
    }
}
