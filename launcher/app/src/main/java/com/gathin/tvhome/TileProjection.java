package com.gathin.tvhome;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.Predicate;

/**
 * Pure-memory tile ordering, hidden-app filtering, and {@link DockSlots} empty-slot projection.
 * Separated from PackageManager discovery so reorder transitions and dock/hide edits update the grid
 * synchronously without Binder IPC or drawable decoding.
 */
final class TileProjection {

    static final class Result<T> {
        final List<T> items;
        final int docked;
        final int emptySlots;

        Result(List<T> items, int docked, int emptySlots) {
            this.items = items;
            this.docked = docked;
            this.emptySlots = emptySlots;
        }
    }

    private TileProjection() {
    }

    /**
     * Precomputes package -> dock rank using first-occurrence semantics (matching {@link List#indexOf}),
     * turning sort comparisons from O(F) per comparison into O(1).
     */
    static Map<String, Integer> favouriteRanks(List<String> favourites) {
        if (favourites == null || favourites.isEmpty()) return Collections.emptyMap();
        Map<String, Integer> ranks = new HashMap<>(favourites.size() * 2);
        for (int i = 0; i < favourites.size(); i++) {
            String pkg = favourites.get(i);
            if (pkg != null) ranks.putIfAbsent(pkg, i);
        }
        return ranks;
    }

    /**
     * Tile ordering rules:
     * 1. Saved {@link Order} ranks first.
     * 2. Configured {@code favourites} dock order via precomputed O(1) rank lookup.
     * 3. Shown module {@link Cards} before ordinary apps.
     * 4. Case-insensitive alphabetical label order.
     */
    static <T> Comparator<T> comparator(Map<String, Integer> savedRanks,
                                        Map<String, Integer> favRanks,
                                        Function<T, String> keyOf,
                                        Function<T, String> pkgOf,
                                        Predicate<T> isCard,
                                        Function<T, String> labelOf) {
        return (a, b) -> {
            int saved = Order.compare(savedRanks, keyOf.apply(a), keyOf.apply(b));
            if (saved != 0) return saved;
            Integer fa = favRanks.get(pkgOf.apply(a));
            Integer fb = favRanks.get(pkgOf.apply(b));
            if (fa != null || fb != null) {
                if (fa == null) return 1;
                if (fb == null) return -1;
                return Integer.compare(fa, fb);
            }
            boolean ca = isCard.test(a);
            boolean cb = isCard.test(b);
            if (ca != cb) return ca ? -1 : 1;
            return labelOf.apply(a).compareToIgnoreCase(labelOf.apply(b));
        };
    }

    /**
     * Projects an in-memory catalog into the displayed tile list: removes user-hidden packages, sorts by
     * saved order / favourites / cards / label, appends the optional Home Settings tile, counts docked tiles,
     * and inserts {@link DockSlots} empty slots when {@code dockRow && !reordering}.
     */
    static <T> Result<T> project(List<T> catalog,
                                 Set<String> userHidden,
                                 List<String> favourites,
                                 Map<String, Integer> savedRanks,
                                 int savedDocked,
                                 boolean dockRow,
                                 boolean reordering,
                                 int dockSize,
                                 boolean fillDock,
                                 T homeSettingsTile,
                                 Function<T, String> keyOf,
                                 Function<T, String> pkgOf,
                                 Predicate<T> isCard,
                                 Function<T, String> labelOf,
                                 IntFunction<T> emptySlotFactory) {
        List<T> fresh = new ArrayList<>(catalog.size() + (homeSettingsTile != null ? 1 : 0));
        for (T entry : catalog) {
            if (userHidden == null || !userHidden.contains(pkgOf.apply(entry))) {
                fresh.add(entry);
            }
        }
        Map<String, Integer> favRanks = favouriteRanks(favourites);
        fresh.sort(comparator(savedRanks, favRanks, keyOf, pkgOf, isCard, labelOf));
        if (homeSettingsTile != null) {
            fresh.add(homeSettingsTile);
        }
        int docked = 0;
        while (docked < fresh.size() && isDocked(fresh.get(docked), savedRanks, savedDocked, favRanks, keyOf, pkgOf)) {
            docked++;
        }
        int emptySlots = dockRow && !reordering ? DockSlots.empty(docked, dockSize, fresh.size(), fillDock) : 0;
        for (int i = 0; i < emptySlots; i++) {
            fresh.add(docked + i, emptySlotFactory.apply(i));
        }
        return new Result<>(fresh, docked, emptySlots);
    }

    private static <T> boolean isDocked(T entry,
                                        Map<String, Integer> savedRanks,
                                        int savedDocked,
                                        Map<String, Integer> favRanks,
                                        Function<T, String> keyOf,
                                        Function<T, String> pkgOf) {
        if (savedDocked < 0) return favRanks.containsKey(pkgOf.apply(entry));
        Integer rank = savedRanks.get(keyOf.apply(entry));
        return rank != null && rank < savedDocked;
    }
}
