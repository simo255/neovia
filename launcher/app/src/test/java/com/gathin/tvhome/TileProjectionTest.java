package com.gathin.tvhome;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.Assert.*;

public class TileProjectionTest {

    private static final class FakeTile {
        final String key;
        final String pkg;
        final String label;
        final boolean card;
        final boolean empty;

        FakeTile(String pkg, String label, boolean card) {
            this(pkg + "/.Main", pkg, label, card, false);
        }

        FakeTile(String key, String pkg, String label, boolean card, boolean empty) {
            this.key = key;
            this.pkg = pkg;
            this.label = label;
            this.card = card;
            this.empty = empty;
        }
    }

    private static FakeTile emptySlot(int i) {
        return new FakeTile("empty-" + i, "empty", "", false, true);
    }

    private static List<String> keysOf(TileProjection.Result<FakeTile> result) {
        return result.items.stream().map(t -> t.key).collect(Collectors.toList());
    }

    @Test
    public void favouriteRanksKeepsFirstOccurrenceIndex() {
        Map<String, Integer> ranks = TileProjection.favouriteRanks(
                Arrays.asList("com.one", "com.two", "com.one", "com.three"));
        assertEquals(Integer.valueOf(0), ranks.get("com.one"));
        assertEquals(Integer.valueOf(1), ranks.get("com.two"));
        assertEquals(Integer.valueOf(3), ranks.get("com.three"));
        assertNull(ranks.get("com.other"));
    }

    @Test
    public void orderingPreservesSavedOrderThenFavouritesThenCardsThenLabelsThenHomeSettings() {
        FakeTile zed = new FakeTile("com.zed", "Zed", false);
        FakeTile alpha = new FakeTile("com.alpha", "Alpha", false);
        FakeTile fav2 = new FakeTile("com.fav2", "Fav Two", false);
        FakeTile fav1 = new FakeTile("com.fav1", "Fav One", false);
        FakeTile cardB = new FakeTile("com.cardb", "Card B", true);
        FakeTile cardA = new FakeTile("com.carda", "Card A", true);
        FakeTile homeSettings = new FakeTile("home-settings", "com.gathin.tvhome", "Default home", false, false);

        Map<String, Integer> savedRanks = new HashMap<>();
        savedRanks.put(zed.key, 0);

        TileProjection.Result<FakeTile> result = TileProjection.project(
                Arrays.asList(alpha, fav2, cardB, zed, cardA, fav1),
                Collections.emptySet(),
                Arrays.asList("com.fav1", "com.fav2"),
                savedRanks,
                -1,
                true,
                false,
                4,
                true,
                homeSettings,
                t -> t.key,
                t -> t.pkg,
                t -> t.card,
                t -> t.label,
                TileProjectionTest::emptySlot);

        assertEquals(
                Arrays.asList(zed.key, fav1.key, fav2.key, cardA.key, cardB.key, alpha.key, homeSettings.key),
                keysOf(result));
        assertEquals(0, result.emptySlots);
    }

    @Test
    public void pureMemoryProjectionStripsAndRestoresEmptyDockSlotsForReorder() {
        FakeTile dock1 = new FakeTile("com.dock1", "Dock 1", false);
        FakeTile dock2 = new FakeTile("com.dock2", "Dock 2", false);
        FakeTile grid1 = new FakeTile("com.grid1", "Grid 1", false);
        FakeTile hidden = new FakeTile("com.hidden", "Hidden", false);
        List<FakeTile> catalog = Arrays.asList(dock1, dock2, grid1, hidden);
        Set<String> userHidden = new HashSet<>(Collections.singletonList("com.hidden"));
        List<String> favs = Arrays.asList("com.dock1", "com.dock2");

        // Normal mode with fillDock = false: 2 docked + 2 empty slots + 1 grid tile.
        TileProjection.Result<FakeTile> normal = TileProjection.project(
                catalog, userHidden, favs, Collections.emptyMap(), -1,
                true, false, 4, false, null,
                t -> t.key, t -> t.pkg, t -> t.card, t -> t.label, TileProjectionTest::emptySlot);
        assertEquals(2, normal.docked);
        assertEquals(2, normal.emptySlots);
        assertEquals(
                Arrays.asList(dock1.key, dock2.key, "empty-0", "empty-1", grid1.key),
                keysOf(normal));

        // Reorder mode: empty slots removed synchronously, every position holds a movable tile.
        TileProjection.Result<FakeTile> reordering = TileProjection.project(
                catalog, userHidden, favs, Collections.emptyMap(), -1,
                true, true, 4, false, null,
                t -> t.key, t -> t.pkg, t -> t.card, t -> t.label, TileProjectionTest::emptySlot);
        assertEquals(2, reordering.docked);
        assertEquals(0, reordering.emptySlots);
        assertEquals(Arrays.asList(dock1.key, dock2.key, grid1.key), keysOf(reordering));
    }

    @Test
    public void savedDockedCountDeterminesDockBoundaryAndEmptySlots() {
        FakeTile a = new FakeTile("com.a", "A", false);
        FakeTile b = new FakeTile("com.b", "B", false);
        FakeTile c = new FakeTile("com.c", "C", false);
        Map<String, Integer> savedRanks = new HashMap<>();
        savedRanks.put(c.key, 0);
        savedRanks.put(a.key, 1);
        savedRanks.put(b.key, 2);

        // User moved com.c into dock (savedDocked = 1) even though favs only lists com.a.
        TileProjection.Result<FakeTile> result = TileProjection.project(
                Arrays.asList(a, b, c), Collections.emptySet(), Collections.singletonList("com.a"),
                savedRanks, 1, true, false, 4, false, null,
                t -> t.key, t -> t.pkg, t -> t.card, t -> t.label, TileProjectionTest::emptySlot);
        assertEquals(1, result.docked);
        assertEquals(3, result.emptySlots);
        assertEquals(Arrays.asList(c.key, "empty-0", "empty-1", "empty-2", a.key, b.key), keysOf(result));
    }
}
