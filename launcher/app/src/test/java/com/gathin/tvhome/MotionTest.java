package com.gathin.tvhome;

import androidx.dynamicanimation.animation.SpringForce;
import androidx.dynamicanimation.animation.SpringFrames;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Reduced motion's spring and centralized motion policy checks. */
public class MotionTest {

    @Test
    public void reducedSpringSettlesWithinFiveFrames() {
        for (float px : new float[]{50, 150, 300, 600, 1000, 1920}) {
            int frames = SpringFrames.toSettle(Motion.REDUCED_STIFFNESS, SpringForce.DAMPING_RATIO_NO_BOUNCY,
                    Motion.REDUCED_MIN_CHANGE, px);
            assertTrue(px + " px took " + frames + " frames", frames <= 5);
        }
    }

    @Test
    public void reducedAnimationsLastAtMost100ms() {
        assertTrue(Motion.REDUCED_MS <= 100);
    }

    @Test
    public void motionPolicyAllowsAnimationsWhenSystemAndConfigEnableThem() {
        assertFalse(Motion.isReduced(true, 1f, false));
        assertTrue(Motion.allowsAnimations(true, 1f, true, false));
        assertTrue(Motion.allowsAnimations(true, 0.5f, true, false));
    }

    @Test
    public void motionPolicyDisablesAnimationsWhenSystemAnimatorsOff() {
        assertTrue(Motion.isReduced(false, 1f, false));
        assertFalse(Motion.allowsAnimations(false, 1f, true, false));
        assertTrue(Motion.isReduced(true, 0f, false));
        assertFalse(Motion.allowsAnimations(true, 0f, true, false));
        assertTrue(Motion.isReduced(true, -1f, false));
        assertFalse(Motion.allowsAnimations(true, -1f, true, false));
    }

    @Test
    public void motionPolicyPreservesConfigReducedMotionOverride() {
        assertTrue(Motion.isReduced(true, 1f, true));
        assertFalse(Motion.allowsAnimations(true, 1f, true, true));
    }

    @Test
    public void motionPolicyRespectsLauncherAnimationsToggle() {
        assertFalse(Motion.isReduced(true, 1f, false));
        assertFalse(Motion.allowsAnimations(true, 1f, false, false));
    }
}
