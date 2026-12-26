package com.gathin.tvhome;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * UI-thread cache for sampled tile colours and softened hero artwork, keyed by component key and
 * versioned by package {@code lastUpdateTime} so reloads evict only updated or removed packages.
 */
final class TileArtCache<B> {
    private static final class Cached<B> {
        final long lastUpdateTime;
        int ambient;
        int[] backdrop;
        B heroArt;

        Cached(long lastUpdateTime) {
            this.lastUpdateTime = lastUpdateTime;
        }
    }

    private final Map<String, Cached<B>> entries = new HashMap<>();

    int getAmbient(String key, long lastUpdateTime) {
        Cached<B> c = entryFor(key, lastUpdateTime);
        return c != null ? c.ambient : 0;
    }

    int[] getBackdrop(String key, long lastUpdateTime) {
        Cached<B> c = entryFor(key, lastUpdateTime);
        return c != null ? c.backdrop : null;
    }

    B getHeroArt(String key, long lastUpdateTime) {
        Cached<B> c = entryFor(key, lastUpdateTime);
        return c != null ? c.heroArt : null;
    }

    boolean hasHeroArt(String key) {
        if (key == null) return false;
        Cached<B> c = entries.get(key);
        return c != null && c.heroArt != null;
    }

    void putAmbient(String key, long lastUpdateTime, int ambient) {
        if (key == null || ambient == 0) return;
        ensure(key, lastUpdateTime).ambient = ambient;
    }

    void putBackdrop(String key, long lastUpdateTime, int[] backdrop) {
        if (key == null || backdrop == null) return;
        ensure(key, lastUpdateTime).backdrop = backdrop;
    }

    void putHeroArt(String key, long lastUpdateTime, B heroArt) {
        if (key == null || heroArt == null) return;
        ensure(key, lastUpdateTime).heroArt = heroArt;
    }

    /** Retains entries whose key is present in {@code currentVersions} with an unchanged {@code lastUpdateTime}. */
    void retain(Map<String, Long> currentVersions) {
        Iterator<Map.Entry<String, Cached<B>>> it = entries.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Cached<B>> e = it.next();
            Long version = currentVersions.get(e.getKey());
            if (version == null || version != e.getValue().lastUpdateTime) {
                it.remove();
            }
        }
    }

    void clear() {
        entries.clear();
    }

    int size() {
        return entries.size();
    }

    private Cached<B> entryFor(String key, long lastUpdateTime) {
        if (key == null) return null;
        Cached<B> c = entries.get(key);
        return c != null && c.lastUpdateTime == lastUpdateTime ? c : null;
    }

    private Cached<B> ensure(String key, long lastUpdateTime) {
        Cached<B> c = entries.get(key);
        if (c == null || c.lastUpdateTime != lastUpdateTime) {
            c = new Cached<>(lastUpdateTime);
            entries.put(key, c);
        }
        return c;
    }
}
