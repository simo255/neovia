package com.gathin.tvhome;

import org.junit.Test;

import java.util.Collections;

import static org.junit.Assert.*;

public class TileCacheTest {

    @Test
    public void hitsWhenStampMatchesAndMissesWhenLastUpdateTimeChanges() {
        TileCache<String> cache = new TileCache<>();
        int epoch = cache.epoch();
        TileCache.Stamp v1 = new TileCache.Stamp(1000L, null, null, null, false);
        cache.put("com.example/.Main", v1, "tile-v1", epoch);

        assertEquals("tile-v1", cache.get("com.example/.Main",
                new TileCache.Stamp(1000L, null, null, null, false)));
        assertNull(cache.get("com.example/.Main",
                new TileCache.Stamp(2000L, null, null, null, false)));
    }

    @Test
    public void invalidatesOnBannerLabelCardOrUniformChanges() {
        TileCache<String> cache = new TileCache<>();
        int epoch = cache.epoch();
        String cardSig = TileCache.cardSignature("com.example/.Main", "Card", "Cap", 0xFF112233);
        TileCache.Stamp base = new TileCache.Stamp(1000L, "banner_a", "LabelA", cardSig, false);
        cache.put("com.example/.Main", base, "cached", epoch);

        assertEquals("cached", cache.get("com.example/.Main", base));
        assertNull(cache.get("com.example/.Main",
                new TileCache.Stamp(1000L, "banner_b", "LabelA", cardSig, false)));
        assertNull(cache.get("com.example/.Main",
                new TileCache.Stamp(1000L, "banner_a", "LabelB", cardSig, false)));
        assertNull(cache.get("com.example/.Main",
                new TileCache.Stamp(1000L, "banner_a", "LabelA",
                        TileCache.cardSignature("com.example/.Main", "Card", "NewCap", 0xFF112233), false)));
        assertNull(cache.get("com.example/.Main",
                new TileCache.Stamp(1000L, "banner_a", "LabelA", null, false)));
        assertNull(cache.get("com.example/.Main",
                new TileCache.Stamp(1000L, "banner_a", "LabelA", cardSig, true)));
    }

    @Test
    public void clearBumpsEpochAndRejectsStaleBackgroundWrites() {
        TileCache<String> cache = new TileCache<>();
        int beforeTrim = cache.epoch();
        TileCache.Stamp stamp = new TileCache.Stamp(500L, null, null, null, false);
        cache.put("com.a/.Main", stamp, "a", beforeTrim);
        assertEquals(1, cache.size());

        cache.clear();
        assertEquals(0, cache.size());
        assertNotEquals(beforeTrim, cache.epoch());

        // Stale background worker using pre-trim epoch must not re-populate the cleared cache.
        cache.put("com.b/.Main", stamp, "b", beforeTrim);
        assertEquals(0, cache.size());
        assertNull(cache.get("com.b/.Main", stamp));

        // Fresh load with new epoch succeeds.
        int afterTrim = cache.epoch();
        cache.put("com.b/.Main", stamp, "b", afterTrim);
        assertEquals("b", cache.get("com.b/.Main", stamp));
    }

    @Test
    public void retainAllPrunesRemovedPackagesOnlyForCurrentEpoch() {
        TileCache<String> cache = new TileCache<>();
        int epoch = cache.epoch();
        TileCache.Stamp s = new TileCache.Stamp(1L, null, null, null, false);
        cache.put("com.keep/.Main", s, "keep", epoch);
        cache.put("com.drop/.Main", s, "drop", epoch);
        assertEquals(2, cache.size());

        cache.retainAll(Collections.singleton("com.keep/.Main"), epoch);
        assertEquals(1, cache.size());
        assertEquals("keep", cache.get("com.keep/.Main", s));
        assertNull(cache.get("com.drop/.Main", s));
    }
}
