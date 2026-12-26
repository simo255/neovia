package com.gathin.tvhome;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Thread-safe versioned cache of decoded Home tiles keyed by component key ({@code ComponentName.flattenToShortString()}).
 * An entry is reused across reloads only when its {@link Stamp} matches (same {@code PackageInfo.lastUpdateTime},
 * bundled banner override, label override, card signature, and uniform-tile mode). Calling {@link #clear()}
 * releases every reference immediately and bumps the epoch so in-flight background loads started before a
 * memory trim cannot re-populate the cache.
 */
final class TileCache<V> {

    static final class Stamp {
        final long lastUpdateTime;
        final String bundledBanner;
        final String labelOverride;
        final String cardSignature;
        final boolean uniformTiles;

        Stamp(long lastUpdateTime, String bundledBanner, String labelOverride,
              String cardSignature, boolean uniformTiles) {
            this.lastUpdateTime = lastUpdateTime;
            this.bundledBanner = bundledBanner;
            this.labelOverride = labelOverride;
            this.cardSignature = cardSignature;
            this.uniformTiles = uniformTiles;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Stamp)) return false;
            Stamp other = (Stamp) o;
            return lastUpdateTime == other.lastUpdateTime
                    && uniformTiles == other.uniformTiles
                    && Objects.equals(bundledBanner, other.bundledBanner)
                    && Objects.equals(labelOverride, other.labelOverride)
                    && Objects.equals(cardSignature, other.cardSignature);
        }

        @Override
        public int hashCode() {
            return Objects.hash(lastUpdateTime, bundledBanner, labelOverride, cardSignature, uniformTiles);
        }
    }

    private static final class Entry<V> {
        final Stamp stamp;
        final V value;

        Entry(Stamp stamp, V value) {
            this.stamp = stamp;
            this.value = value;
        }
    }

    private final Map<String, Entry<V>> entries = new HashMap<>();
    private int epoch;

    /** Builds a stable signature for a module card's visual/label properties, or null when there is no card. */
    static String cardSignature(String componentKey, String label, String caption, int accent) {
        if (componentKey == null) return null;
        return componentKey + '\n' + (label == null ? "" : label) + '\n'
                + (caption == null ? "" : caption) + '\n' + accent;
    }

    synchronized int epoch() {
        return epoch;
    }

    synchronized V get(String componentKey, Stamp stamp) {
        Entry<V> cached = entries.get(componentKey);
        if (cached != null && cached.stamp.equals(stamp)) {
            return cached.value;
        }
        return null;
    }

    synchronized void put(String componentKey, Stamp stamp, V value, int expectedEpoch) {
        if (epoch != expectedEpoch || componentKey == null || stamp == null || value == null) return;
        entries.put(componentKey, new Entry<>(stamp, value));
    }

    /** Drops entries for components no longer present (e.g. uninstalled or hidden from the catalog). */
    synchronized void retainAll(Set<String> activeKeys, int expectedEpoch) {
        if (epoch != expectedEpoch) return;
        entries.keySet().retainAll(activeKeys);
    }

    /** Releases every cached tile immediately and invalidates writes from earlier epochs. */
    synchronized void clear() {
        entries.clear();
        epoch++;
    }

    synchronized int size() {
        return entries.size();
    }
}
