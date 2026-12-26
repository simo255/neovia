package com.gathin.tvhome;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Coalesced layout-completed glass refit scheduling and bounds-mismatch predicate. */
public class GlassRefitTest {

    @Test
    public void multipleLayoutPassesInOneFrameCoalesceIntoOneRefit() {
        GlassRefit refit = new GlassRefit();
        assertEquals(GlassRefit.LayoutAction.SCHEDULE, refit.onLayoutCompleted(true, true));
        assertTrue(refit.isPending());

        // Second layout pass and a layout-change callback in the same frame must not schedule duplicates.
        assertEquals(GlassRefit.LayoutAction.NONE, refit.onLayoutCompleted(true, true));
        assertFalse(refit.schedule());
        assertTrue(refit.isPending());

        // Consuming the posted runnable clears pending once and allows the next frame's layout to schedule.
        assertTrue(refit.consume());
        assertFalse(refit.isPending());
        assertFalse(refit.consume());
        assertEquals(GlassRefit.LayoutAction.SCHEDULE, refit.onLayoutCompleted(true, true));
    }

    @Test
    public void layoutChangeCoalescesWithSubsequentLayoutCompleted() {
        GlassRefit refit = new GlassRefit();
        assertTrue(refit.schedule());
        assertEquals(GlassRefit.LayoutAction.NONE, refit.onLayoutCompleted(true, true));
        assertTrue(refit.consume());
        assertFalse(refit.isPending());
    }

    @Test
    public void hiddenOrUnfocusedGridHidesGlassAndCancelsPendingRefit() {
        GlassRefit refit = new GlassRefit();
        assertTrue(refit.schedule());

        assertEquals(GlassRefit.LayoutAction.HIDE, refit.onLayoutCompleted(false, true));
        assertFalse(refit.isPending());
        assertFalse(refit.consume());

        assertTrue(refit.schedule());
        assertEquals(GlassRefit.LayoutAction.HIDE, refit.onLayoutCompleted(true, false));
        assertFalse(refit.isPending());
        assertFalse(refit.consume());

        assertEquals(GlassRefit.LayoutAction.HIDE, refit.onLayoutCompleted(false, false));
        assertFalse(refit.isPending());
    }

    @Test
    public void explicitCancelPreventsQueuedRunnableFromRunning() {
        GlassRefit refit = new GlassRefit();
        assertEquals(GlassRefit.LayoutAction.SCHEDULE, refit.onLayoutCompleted(true, true));
        refit.cancel();
        assertFalse(refit.isPending());
        assertFalse(refit.consume());
    }

    @Test
    public void needsRefitWhenHiddenOrDimensionsDiverge() {
        assertTrue(GlassRefit.needsRefit(false, 200, 200, 224, 136, 224, 136, 100f, 500f, 100f, 500f));
        assertTrue(GlassRefit.needsRefit(true, 204, 200, 224, 136, 224, 136, 100f, 500f, 100f, 500f));
        assertTrue(GlassRefit.needsRefit(true, 200, 200, 220, 136, 224, 136, 100f, 500f, 100f, 500f));
        assertTrue(GlassRefit.needsRefit(true, 200, 200, 224, 132, 224, 136, 100f, 500f, 100f, 500f));
    }

    @Test
    public void needsRefitOnlyWhenTargetShiftsBeyondHalfPixelTolerance() {
        // Exact match and <= 0.5 px sub-pixel jitter do not trigger a refit.
        assertFalse(GlassRefit.needsRefit(true, 200, 200, 224, 136, 224, 136, 100f, 500f, 100f, 500f));
        assertFalse(GlassRefit.needsRefit(true, 200, 200, 224, 136, 224, 136, 100f, 500f, 100.5f, 499.5f));

        // > 0.5 px shift on either axis triggers a refit.
        assertTrue(GlassRefit.needsRefit(true, 200, 200, 224, 136, 224, 136, 100f, 500f, 100.51f, 500f));
        assertTrue(GlassRefit.needsRefit(true, 200, 200, 224, 136, 224, 136, 100f, 500f, 100f, 499.49f));
    }

    @Test
    public void mainActivityDoesNotPollPreDrawOrLookupCardViewInRefitGlass() throws IOException {
        File source = new File("src/main/java/com/gathin/tvhome/MainActivity.java");
        if (!source.isFile()) {
            source = new File("app/src/main/java/com/gathin/tvhome/MainActivity.java");
        }
        assertTrue("Expected MainActivity.java at " + source.getPath(), source.isFile());
        String content = new String(Files.readAllBytes(source.toPath()), StandardCharsets.UTF_8);

        assertFalse("Per-frame grid OnPreDrawListener must not be registered",
                content.contains("grid.getViewTreeObserver().addOnPreDrawListener"));
        assertTrue("GridLayoutManager must override onLayoutCompleted to sync glass",
                content.contains("public void onLayoutCompleted(RecyclerView.State state)"));

        int refitStart = content.indexOf("private void refitGlass()");
        assertTrue("refitGlass() method not found", refitStart >= 0);
        int refitEnd = content.indexOf("\n    // ----", refitStart);
        String refitBody = refitEnd > refitStart ? content.substring(refitStart, refitEnd) : content.substring(refitStart);
        assertFalse("refitGlass() must not traverse view hierarchy with findViewById(R.id.card)",
                refitBody.contains("findViewById(R.id.card)"));
        assertTrue("refitGlass() must read cached AppAdapter.Holder.card",
                refitBody.contains("((AppAdapter.Holder) vh).card"));
    }
}
