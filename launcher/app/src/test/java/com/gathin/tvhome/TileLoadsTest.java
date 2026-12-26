package com.gathin.tvhome;

import org.junit.Test;

import static org.junit.Assert.*;

public class TileLoadsTest {

    @Test
    public void supersedingLoadDiscardsEarlierGenerationAndPreservesPendingFlags() {
        TileLoads loads = new TileLoads();
        int coldStart = loads.start(true, true, true);
        int packageUpdate = loads.start(false, false, false);

        assertFalse(loads.isLatest(coldStart));
        assertTrue(loads.isLatest(packageUpdate));
        assertTrue(loads.takeAnimate());
        assertTrue(loads.takeEntrance());
        assertTrue(loads.takeFocus());
        // Consumed once.
        assertFalse(loads.takeAnimate());
        assertFalse(loads.takeEntrance());
        assertFalse(loads.takeFocus());
    }

    @Test
    public void silentLoadOnItsOwnSetsNoPendingFlags() {
        TileLoads loads = new TileLoads();
        int gen = loads.start(false, false, false);

        assertTrue(loads.isLatest(gen));
        assertFalse(loads.takeAnimate());
        assertFalse(loads.takeEntrance());
        assertFalse(loads.takeFocus());
    }

    @Test
    public void invalidateDiscardsInFlightGenerationAndClearsPendingFlags() {
        TileLoads loads = new TileLoads();
        int gen = loads.start(true, true, true);
        loads.invalidate();

        assertFalse(loads.isLatest(gen));
        assertFalse(loads.isLatest(0));
        assertFalse(loads.takeAnimate());
        assertFalse(loads.takeEntrance());
        assertFalse(loads.takeFocus());

        int next = loads.start(false, false, true);
        assertTrue(next > gen);
        assertTrue(loads.isLatest(next));
        assertFalse(loads.takeAnimate());
        assertFalse(loads.takeEntrance());
        assertTrue(loads.takeFocus());
    }
}
