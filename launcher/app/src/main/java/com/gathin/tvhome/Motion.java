package com.gathin.tvhome;

import android.animation.ValueAnimator;
import android.content.ContentResolver;
import android.content.Context;
import android.provider.Settings;

import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;

/**
 * Central motion policy combining Android TV system animation preferences
 * ({@link ValueAnimator#areAnimatorsEnabled()} and {@link Settings.Global#ANIMATOR_DURATION_SCALE})
 * with launcher configuration ({@link Config#reducedMotion} and {@link Config#animations}).
 */
final class Motion {
    static final int FOCUS_MS = 110;
    static final int PAGE_MS = 140;

    static boolean isReduced(boolean animatorsEnabled, float animatorScale, boolean configReducedMotion) {
        return configReducedMotion || !animatorsEnabled || animatorScale <= 0f;
    }

    static boolean allowsAnimations(boolean animatorsEnabled, float animatorScale,
                                    boolean configAnimations, boolean configReducedMotion) {
        return configAnimations && !isReduced(animatorsEnabled, animatorScale, configReducedMotion);
    }

    static boolean isReduced(Context context, Config config) {
        boolean configReduced = config != null && config.reducedMotion;
        return isReduced(ValueAnimator.areAnimatorsEnabled(), animatorDurationScale(context), configReduced);
    }

    static boolean allowsAnimations(Context context, Config config) {
        boolean configAnimations = config == null || config.animations;
        boolean configReduced = config != null && config.reducedMotion;
        return allowsAnimations(ValueAnimator.areAnimatorsEnabled(), animatorDurationScale(context),
                configAnimations, configReduced);
    }

    private static float animatorDurationScale(Context context) {
        if (context == null) return 1f;
        try {
            ContentResolver resolver = context.getContentResolver();
            if (resolver == null) return 1f;
            return Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        } catch (RuntimeException ignored) {
            return 1f;
        }
    }

    /** Cancel an interrupted entrance without leaving an invisible or displaced page behind. */
    static void reset(android.view.View view) {
        view.animate().withEndAction(null).cancel();
        view.setAlpha(1f);
        view.setTranslationX(0f);
        view.setTranslationY(0f);
    }

    /** Move only the incoming content; the wallpaper and header remain still. */
    static void enter(android.view.View view, float distance, boolean animate) {
        reset(view);
        if (!animate || !view.isShown()) return;
        view.setTranslationY(distance);
        view.animate().translationY(0f).setDuration(PAGE_MS)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(1.5f)).start();
    }

    /** The longest any reduced-motion animation runs, in milliseconds. */
    static final int REDUCED_MS = 90;
    /** Critically damped (no bounce) and stiff enough that any move, even across the screen, settles in 5 frames. */
    static final float REDUCED_STIFFNESS = 15000f;
    /** The spring stops once it is within this many pixels of its target. */
    static final float REDUCED_MIN_CHANGE = 2f;

    private Motion() {
    }

    static void reduce(SpringAnimation spring) {
        spring.setSpring(new SpringForce().setStiffness(REDUCED_STIFFNESS).setDampingRatio(SpringForce.DAMPING_RATIO_NO_BOUNCY));
        spring.setMinimumVisibleChange(REDUCED_MIN_CHANGE);
    }
}
