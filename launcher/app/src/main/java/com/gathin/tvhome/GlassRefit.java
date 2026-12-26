package com.gathin.tvhome;

/**
 * Coalesces post-layout glass highlight refits so multiple RecyclerView layout passes in one frame
 * schedule a single refit outside layout/pre-draw, and decides whether the focused tile's bounds
 * or target coordinates actually diverged from the glass destination.
 */
final class GlassRefit {

    enum LayoutAction { HIDE, SCHEDULE, NONE }

    /** Sub-pixel threshold below which a tile coordinate shift does not retarget the glass. */
    static final float POSITION_TOLERANCE_PX = 0.5f;

    private boolean pending;

    /**
     * Decides how to sync the glass after RecyclerView finishes laying out its children.
     * Hides the glass immediately if the grid is hidden or unfocused; otherwise schedules at most
     * one posted refit until {@link #consume()} or {@link #cancel()} runs.
     */
    LayoutAction onLayoutCompleted(boolean gridVisible, boolean gridHasFocus) {
        if (!gridVisible || !gridHasFocus) {
            pending = false;
            return LayoutAction.HIDE;
        }
        return schedule() ? LayoutAction.SCHEDULE : LayoutAction.NONE;
    }

    /** Requests a coalesced refit pass; returns true only when no refit is already pending. */
    boolean schedule() {
        if (pending) return false;
        pending = true;
        return true;
    }

    /** Marks the posted refit as executing; returns false if it was cancelled beforehand. */
    boolean consume() {
        if (!pending) return false;
        pending = false;
        return true;
    }

    /** Cancels any pending refit (for example when the glass is hidden). */
    void cancel() {
        pending = false;
    }

    boolean isPending() {
        return pending;
    }

    /**
     * Whether the glass needs to be refitted to match the focused tile's current bounds and
     * destination coordinates (comparing destinations rather than in-flight spring positions).
     */
    static boolean needsRefit(boolean glassShown, int cardW, int glassCardW,
                              int glassW, int glassH, int wantW, int wantH,
                              float targetX, float targetY, float wantX, float wantY) {
        if (!glassShown || cardW != glassCardW || glassW != wantW || glassH != wantH) {
            return true;
        }
        return Math.abs(wantX - targetX) > POSITION_TOLERANCE_PX
                || Math.abs(wantY - targetY) > POSITION_TOLERANCE_PX;
    }
}
