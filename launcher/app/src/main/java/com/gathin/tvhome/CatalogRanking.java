package com.gathin.tvhome;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Reuse ranked catalogs until the provider, local choices or release date changes. */
final class CatalogRanking {
    private List<CatalogItem> input, ranked, filtered;
    private RecommendationTaste taste;
    private LocalDate date;
    private int source;
    private boolean recentOnly;
    private int observationVersion;
    private boolean hasFiltered;
    int rankCount;
    int filterCount;

    List<CatalogItem> apply(List<CatalogItem> items, int selected, LocalDate today, RecommendationTaste profile) {
        return apply(items, selected, today, profile, true);
    }
    List<CatalogItem> apply(List<CatalogItem> items, int selected, LocalDate today, RecommendationTaste profile, boolean recent) {
        if (input != items || source != selected || taste != profile || !today.equals(date) || recentOnly != recent) {
            ranked = profile.apply(CatalogDiscovery.recommendations(items, selected, today, recent), selected);
            input = items; source = selected; taste = profile; date = today;
            recentOnly = recent;
            hasFiltered = false;
            rankCount++;
        }
        return ranked;
    }
    List<CatalogItem> apply(List<CatalogItem> items, int selected, LocalDate today, RecommendationTaste profile,
                            boolean recent, Set<String> excludedIds, int obsVersion) {
        boolean rankChanged = input != items || source != selected || taste != profile || !today.equals(date) || recentOnly != recent;
        if (rankChanged) {
            ranked = profile.apply(CatalogDiscovery.recommendations(items, selected, today, recent), selected);
            input = items; source = selected; taste = profile; date = today;
            recentOnly = recent;
            rankCount++;
        }
        if (rankChanged || !hasFiltered || observationVersion != obsVersion) {
            if (excludedIds == null || excludedIds.isEmpty()) {
                filtered = ranked;
            } else {
                List<CatalogItem> kept = new ArrayList<>(ranked.size());
                for (CatalogItem item : ranked) {
                    if (!excludedIds.contains(item.id)) kept.add(item);
                }
                filtered = kept;
            }
            observationVersion = obsVersion;
            hasFiltered = true;
            filterCount++;
        }
        return filtered;
    }
}
