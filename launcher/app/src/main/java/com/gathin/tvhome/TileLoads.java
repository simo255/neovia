package com.gathin.tvhome;

/**
 * Tracks generations of asynchronous Home tile reloads so superseded or cancelled background results never
 * overwrite newer grid state. Mirrors {@link LibraryLoads}: if a silent reload (such as a package broadcast)
 * supersedes an animated or focus-restoring reload, the pending animation/entrance/focus intent carries over
 * to whichever load finishes as the latest.
 */
final class TileLoads {
    private int latest;
    private boolean animatePending;
    private boolean entrancePending;
    private boolean focusPending;

    /** Starts a new load generation and records any UI actions requested by this trigger. */
    int start(boolean animate, boolean entrance, boolean focus) {
        if (animate) animatePending = true;
        if (entrance) entrancePending = true;
        if (focus) focusPending = true;
        return ++latest;
    }

    /** True only when {@code generation} is the latest started load and has not been invalidated. */
    boolean isLatest(int generation) {
        return generation > 0 && generation == latest;
    }

    /** Consumes whether the latest completed load should trigger the animated reload path. */
    boolean takeAnimate() {
        boolean value = animatePending;
        animatePending = false;
        return value;
    }

    /** Consumes whether the latest completed load should play the grid entrance animation. */
    boolean takeEntrance() {
        boolean value = entrancePending;
        entrancePending = false;
        return value;
    }

    /** Consumes whether the latest completed load should restore focus onto the grid. */
    boolean takeFocus() {
        boolean value = focusPending;
        focusPending = false;
        return value;
    }

    /**
     * Bumps the generation and clears pending UI flags so any in-flight background load is discarded
     * (used on memory trim and activity destruction).
     */
    void invalidate() {
        latest++;
        animatePending = false;
        entrancePending = false;
        focusPending = false;
    }
}
