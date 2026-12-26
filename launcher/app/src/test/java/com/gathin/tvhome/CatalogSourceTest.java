package com.gathin.tvhome;

import org.junit.Test;
import static org.junit.Assert.*;

public class CatalogSourceTest {
    @Test public void previousSelectionsKeepTheirStoredIdentity() {
        assertEquals(0, CatalogSource.NUVIO_CATALOGS);
        assertEquals(1, CatalogSource.LIBRARY);
        assertEquals(2, CatalogSource.TRENDING);
        assertEquals(3, CatalogSource.TV);
        for (int saved : new int[]{CatalogSource.CONTINUE, CatalogSource.LIBRARY, CatalogSource.NUVIO_CATALOGS, CatalogSource.RECENT, CatalogSource.TRENDING})
            assertEquals(saved, CatalogSource.restore(saved));
    }
    @Test public void activeSourcesExcludeGoogleWithoutChangingStoredIds() {
        assertArrayEquals(new int[]{6, 1, 0, 5, 2}, CatalogSource.displayOrder());
        assertEquals(4, CatalogSource.GOOGLE);
        assertEquals(7, CatalogSource.COUNT);
        assertEquals(CatalogSource.CONTINUE, CatalogSource.restore(6));
    }
    @Test public void removedSectionsFallBackToContinueWhenRestoringSavedPreferences() {
        assertEquals(CatalogSource.CONTINUE, CatalogSource.restore(CatalogSource.TV));
        assertEquals(CatalogSource.CONTINUE, CatalogSource.restore(CatalogSource.GOOGLE));
    }
    @Test public void networkAndPublicFeedsAreClassifiedProperly() {
        assertTrue(CatalogSource.networkFeed(CatalogSource.NUVIO_CATALOGS));
        assertFalse(CatalogSource.networkFeed(CatalogSource.LIBRARY));
        assertTrue(CatalogSource.networkFeed(CatalogSource.TRENDING));
        assertTrue(CatalogSource.networkFeed(CatalogSource.RECENT));
        assertTrue(CatalogSource.publicFeed(CatalogSource.RECENT));
        assertTrue(CatalogSource.publicFeed(CatalogSource.TRENDING));
        assertFalse(CatalogSource.publicFeed(CatalogSource.NUVIO_CATALOGS));
        assertFalse(CatalogSource.networkFeed(CatalogSource.GOOGLE));
        assertFalse(CatalogSource.networkFeed(CatalogSource.TV));
        assertFalse(CatalogSource.networkFeed(CatalogSource.CONTINUE));
        assertEquals(CatalogSource.CONTINUE, CatalogSource.restore(-1));
        assertEquals(CatalogSource.CONTINUE, CatalogSource.restore(99));
    }
}
