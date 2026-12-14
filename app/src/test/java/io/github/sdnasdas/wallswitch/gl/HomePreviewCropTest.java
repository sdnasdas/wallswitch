package io.github.sdnasdas.wallswitch.gl;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class HomePreviewCropTest {
    private static final float EPSILON = 0.00001f;

    @Test
    public void matchingViewportKeepsOffCenterFrame() {
        float[] frame = {0.125f, 0.25f, 0.625f, 0.75f};
        assertArrayEquals(new float[]{0.375f, 0.5f, 0.5f, 0.5f},
                MotionSource.cropForViewport(frame, 1080, 2400, 1080f / 2400f), EPSILON);
        assertArrayEquals(new float[]{0.125f, 0.25f, 0.625f, 0.75f}, frame, 0f);
    }

    @Test
    public void topAndBottomNeverSwap() {
        assertArrayEquals(new float[]{0.25f, 0.75f, 0.5f, 0.5f},
                MotionSource.cropForViewport(new float[]{0f, 0f, 0.5f, 0.5f},
                        1080, 2400, 1080f / 2400f), EPSILON);
        assertArrayEquals(new float[]{0.75f, 0.25f, 0.5f, 0.5f},
                MotionSource.cropForViewport(new float[]{0.5f, 0.5f, 1f, 1f},
                        1080, 2400, 1080f / 2400f), EPSILON);
    }

    @Test
    public void landscapeSourceFitsPortraitViewportWithoutStretching() {
        float[] crop = MotionSource.cropForViewport(null, 4000, 2000, 0.5f);
        assertArrayEquals(new float[]{0.5f, 0.5f, 0.25f, 1f}, crop, EPSILON);
        assertEquals(0.5f, crop[2] * 4000 / (crop[3] * 2000), EPSILON);
    }

    @Test
    public void widerSurfaceNarrowsHeightAboutOriginalCenter() {
        float[] crop = MotionSource.cropForViewport(new float[]{0.1f, 0.2f, 0.3f, 0.6f},
                1000, 2000, 1f);
        assertArrayEquals(new float[]{0.2f, 0.6f, 0.2f, 0.1f}, crop, EPSILON);
    }

    @Test
    public void textureDownsamplingDoesNotMoveFrame() {
        float[] frame = {0.08f, 0.41f, 0.7f, 0.9f};
        assertArrayEquals(MotionSource.cropForViewport(frame, 8000, 4000, 0.45f),
                MotionSource.cropForViewport(frame, 2000, 1000, 0.45f), EPSILON);
    }

    @Test
    public void eightTimesZoomStaysInsideSourceAtEveryCorner() {
        float span = 1f / 8f;
        for (float left : new float[]{0f, 1f - span}) {
            for (float top : new float[]{0f, 1f - span}) {
                float[] crop = MotionSource.cropForViewport(
                        new float[]{left, top, left + span, top + span},
                        1080, 2400, 1080f / 2400f);
                assertEquals(span, crop[2], EPSILON);
                assertEquals(span, crop[3], EPSILON);
                assertTrue(crop[0] - crop[2] / 2f >= -EPSILON);
                assertTrue(crop[0] + crop[2] / 2f <= 1f + EPSILON);
                assertTrue(crop[1] - crop[3] / 2f >= -EPSILON);
                assertTrue(crop[1] + crop[3] / 2f <= 1f + EPSILON);
            }
        }
    }
}
