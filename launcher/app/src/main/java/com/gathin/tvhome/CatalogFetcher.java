package com.gathin.tvhome;

import org.json.JSONArray;
import org.json.JSONObject;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Bounded parallel catalog fetching with strict deterministic merge ordering and deadline enforcement. */
final class CatalogFetcher {
    static final int COORDINATOR_POOL_SIZE = 3;
    static final int FETCH_POOL_SIZE = 6;
    static final long DEADLINE_MS = 60_000L;

    interface AddonJsonClient {
        String get(String url, int maxBytes) throws Exception;
    }

    interface CatalogClient {
        JSONArray metas(String type, String path) throws Exception;
    }

    interface CancelCheck {
        boolean cancelled();
    }

    interface Clock {
        long nowMs();
    }

    private CatalogFetcher() { }

    @SuppressWarnings("unchecked")
    static List<CatalogItem>[] fetchNuvioAddons(
            List<String> bases,
            ExecutorService fetchPool,
            AddonJsonClient client,
            CancelCheck cancelCheck,
            Clock clock,
            long timeoutMs) throws Exception {
        if (cancelCheck.cancelled()) throw new InterruptedException();
        if (bases == null || bases.isEmpty()) {
            return new List[]{new ArrayList<>(), new ArrayList<>()};
        }
        long deadline = clock.nowMs() + timeoutMs;
        AddonSlot[] slots = new AddonSlot[bases.size()];
        CompletionService<AddonTaskResult> completion = new ExecutorCompletionService<>(fetchPool);
        List<Future<AddonTaskResult>> futures = new ArrayList<>();
        int pending = 0;
        int succeeded = 0;
        Exception lastError = null;
        try {
            for (int i = 0; i < bases.size(); i++) {
                if (cancelCheck.cancelled()) throw new InterruptedException();
                if (clock.nowMs() >= deadline) break;
                final int addonIndex = i;
                final String base = bases.get(i);
                futures.add(completion.submit(() -> fetchManifest(addonIndex, base, client, cancelCheck)));
                pending++;
            }
            while (pending > 0) {
                if (cancelCheck.cancelled()) throw new InterruptedException();
                long remaining = deadline - clock.nowMs();
                if (remaining <= 0) break;
                Future<AddonTaskResult> done = completion.poll(remaining, TimeUnit.MILLISECONDS);
                if (done == null) break;
                pending--;
                AddonTaskResult result;
                try {
                    result = done.get();
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause();
                    if (cause instanceof InterruptedException && cancelCheck.cancelled()) throw (InterruptedException) cause;
                    if (cause instanceof Exception) lastError = (Exception) cause;
                    else if (cause instanceof Error) throw (Error) cause;
                    continue;
                }
                if (result.error != null) {
                    if (result.error instanceof InterruptedException && cancelCheck.cancelled()) {
                        throw (InterruptedException) result.error;
                    }
                    lastError = result.error;
                    continue;
                }
                if (result.isManifest) {
                    AddonSlot slot = new AddonSlot(result.movieCatalogIds.size(), result.seriesCatalogIds.size());
                    slots[result.addonIndex] = slot;
                    if (cancelCheck.cancelled()) throw new InterruptedException();
                    if (clock.nowMs() >= deadline) continue;
                    String base = bases.get(result.addonIndex);
                    for (int c = 0; c < result.movieCatalogIds.size(); c++) {
                        if (clock.nowMs() >= deadline) break;
                        final int catIndex = c;
                        final String catalogId = result.movieCatalogIds.get(c);
                        final String addonName = result.addonName;
                        futures.add(completion.submit(() ->
                                fetchAddonCatalog(result.addonIndex, "movie", catIndex, base, catalogId, addonName, client, cancelCheck)));
                        pending++;
                    }
                    for (int c = 0; c < result.seriesCatalogIds.size(); c++) {
                        if (clock.nowMs() >= deadline) break;
                        final int catIndex = c;
                        final String catalogId = result.seriesCatalogIds.get(c);
                        final String addonName = result.addonName;
                        futures.add(completion.submit(() ->
                                fetchAddonCatalog(result.addonIndex, "series", catIndex, base, catalogId, addonName, client, cancelCheck)));
                        pending++;
                    }
                } else {
                    AddonSlot slot = slots[result.addonIndex];
                    if (slot != null) {
                        if ("movie".equals(result.type)) slot.movieCatalogs[result.catalogIndex] = result.items;
                        else slot.seriesCatalogs[result.catalogIndex] = result.items;
                    }
                    succeeded++;
                }
            }
        } finally {
            cancelAll(futures);
        }
        if (cancelCheck.cancelled()) throw new InterruptedException();
        if (succeeded == 0 && lastError != null) throw lastError;
        List<CatalogItem> movies = new ArrayList<>();
        List<CatalogItem> shows = new ArrayList<>();
        for (AddonSlot slot : slots) {
            if (slot == null) continue;
            for (List<CatalogItem> parsed : slot.movieCatalogs) {
                if (parsed != null) movies = NuvioAddons.merge(movies, parsed, NuvioAddons.MAX_ITEMS_PER_TYPE);
            }
            for (List<CatalogItem> parsed : slot.seriesCatalogs) {
                if (parsed != null) shows = NuvioAddons.merge(shows, parsed, NuvioAddons.MAX_ITEMS_PER_TYPE);
            }
        }
        return new List[]{movies, shows};
    }

    @SuppressWarnings("unchecked")
    static List<CatalogItem>[] fetchTrending(
            ExecutorService fetchPool,
            CatalogClient client,
            CancelCheck cancelCheck) throws Exception {
        if (cancelCheck.cancelled()) throw new InterruptedException();
        return fetchTrending(fetchPool, client, cancelCheck, DEADLINE_MS);
    }

    @SuppressWarnings("unchecked")
    static List<CatalogItem>[] fetchTrending(ExecutorService fetchPool, CatalogClient client,
            CancelCheck cancelCheck, long timeoutMs) throws Exception {
        final long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        Future<List<CatalogItem>> moviesFuture = fetchPool.submit(() -> {
            if (cancelCheck.cancelled()) throw new InterruptedException();
            return CatalogItem.parse(client.metas("movie", "top"), "movie", false, Collections.emptySet());
        });
        Future<List<CatalogItem>> showsFuture = fetchPool.submit(() -> {
            if (cancelCheck.cancelled()) throw new InterruptedException();
            return CatalogItem.parse(client.metas("series", "top"), "series", false, Collections.emptySet());
        });
        try {
            List<CatalogItem> movies = getUnwrapped(moviesFuture, deadline);
            List<CatalogItem> shows = getUnwrapped(showsFuture, deadline);
            if (cancelCheck.cancelled()) throw new InterruptedException();
            return new List[]{movies, shows};
        } finally {
            if (!moviesFuture.isDone()) moviesFuture.cancel(true);
            if (!showsFuture.isDone()) showsFuture.cancel(true);
        }
    }

    @SuppressWarnings("unchecked")
    static List<CatalogItem>[] fetchEnhancedRecent(
            List<String> moviePaths,
            List<CatalogItem> previousMovies,
            List<String> seriesPaths,
            List<CatalogItem> previousSeries,
            ExecutorService fetchPool,
            CatalogClient client,
            CancelCheck cancelCheck,
            Clock clock,
            long timeoutMs) throws Exception {
        if (cancelCheck.cancelled()) throw new InterruptedException();
        long deadline = clock.nowMs() + timeoutMs;
        List<CatalogItem>[] moviePages = new List[moviePaths.size()];
        List<CatalogItem>[] seriesPages = new List[seriesPaths.size()];
        CompletionService<PageResult> completion = new ExecutorCompletionService<>(fetchPool);
        List<Future<PageResult>> futures = new ArrayList<>(moviePaths.size() + seriesPaths.size());
        int pending = 0;
        Exception movieFailure = null;
        Exception seriesFailure = null;
        try {
            for (int i = 0; i < moviePaths.size(); i++) {
                if (cancelCheck.cancelled()) throw new InterruptedException();
                final int index = i;
                final String path = moviePaths.get(i);
                futures.add(completion.submit(() -> fetchPage("movie", index, path, client, cancelCheck)));
                pending++;
            }
            for (int i = 0; i < seriesPaths.size(); i++) {
                if (cancelCheck.cancelled()) throw new InterruptedException();
                final int index = i;
                final String path = seriesPaths.get(i);
                futures.add(completion.submit(() -> fetchPage("series", index, path, client, cancelCheck)));
                pending++;
            }
            while (pending > 0) {
                if (cancelCheck.cancelled()) throw new InterruptedException();
                long remaining = deadline - clock.nowMs();
                if (remaining <= 0) break;
                Future<PageResult> done = completion.poll(remaining, TimeUnit.MILLISECONDS);
                if (done == null) break;
                pending--;
                PageResult result;
                try {
                    result = done.get();
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause();
                    if (cause instanceof InterruptedException && cancelCheck.cancelled()) throw (InterruptedException) cause;
                    if (cause instanceof Error) throw (Error) cause;
                    continue;
                }
                if (result.error != null) {
                    if (result.error instanceof InterruptedException && cancelCheck.cancelled()) {
                        throw (InterruptedException) result.error;
                    }
                    if ("movie".equals(result.type)) movieFailure = result.error;
                    else seriesFailure = result.error;
                } else {
                    if ("movie".equals(result.type)) moviePages[result.index] = result.items;
                    else seriesPages[result.index] = result.items;
                }
            }
        } finally {
            cancelAll(futures);
        }
        if (cancelCheck.cancelled()) throw new InterruptedException();
        List<List<CatalogItem>> orderedMovies = collectNonNull(moviePages);
        if (orderedMovies.isEmpty()) throw movieFailure == null ? new Exception() : movieFailure;
        List<List<CatalogItem>> orderedSeries = collectNonNull(seriesPages);
        if (orderedSeries.isEmpty()) throw seriesFailure == null ? new Exception() : seriesFailure;
        return new List[]{
                CinemetaDiscovery.retain(CinemetaDiscovery.merge(orderedMovies), previousMovies),
                CinemetaDiscovery.retain(CinemetaDiscovery.merge(orderedSeries), previousSeries)
        };
    }

    @SuppressWarnings("unchecked")
    static List<CatalogItem>[] fetchBasicRecent(
            LocalDate today,
            ExecutorService fetchPool,
            CatalogClient client,
            TmdbCatalog tmdb,
            CancelCheck cancelCheck,
            Clock clock) throws Exception {
        if (cancelCheck.cancelled()) throw new InterruptedException();
        int currentYear = today.getYear();
        int[] years = new int[]{currentYear, currentYear - 1, currentYear - 2};
        String language = TmdbCatalog.requestLanguage();
        boolean useTmdb = tmdb != null && tmdb.configured();
        long tmdbDeadline = clock.nowMs() + TmdbCatalog.DEADLINE_MS;

        List<CatalogItem>[] movieYears = new List[years.length];
        List<CatalogItem>[] seriesYears = new List[years.length];
        CatalogItem[] movieTmdb = new CatalogItem[0];
        CatalogItem[] seriesTmdb = new CatalogItem[0];

        CompletionService<BasicRecentTaskResult> completion = new ExecutorCompletionService<>(fetchPool);
        List<Future<BasicRecentTaskResult>> futures = new ArrayList<>();
        int pendingCinemeta = 0;
        int pendingTmdb = 0;
        boolean tmdbTouched = false;

        try {
            for (int i = 0; i < years.length; i++) {
                final int index = i;
                final String path = "year/genre=" + years[i];
                futures.add(completion.submit(() -> fetchYearCatalog("movie", index, path, client, cancelCheck)));
                pendingCinemeta++;
                futures.add(completion.submit(() -> fetchYearCatalog("series", index, path, client, cancelCheck)));
                pendingCinemeta++;
            }
            if (useTmdb) {
                futures.add(completion.submit(() -> fetchTmdbDiscover("movie", today, language, tmdb, cancelCheck)));
                pendingTmdb++;
                futures.add(completion.submit(() -> fetchTmdbDiscover("series", today, language, tmdb, cancelCheck)));
                pendingTmdb++;
            }

            while (pendingCinemeta > 0 || pendingTmdb > 0) {
                if (cancelCheck.cancelled()) throw new InterruptedException();
                Future<BasicRecentTaskResult> done;
                if (pendingCinemeta > 0) {
                    done = completion.take();
                } else {
                    long remaining = tmdbDeadline - clock.nowMs();
                    if (remaining <= 0) break;
                    done = completion.poll(remaining, TimeUnit.MILLISECONDS);
                    if (done == null) break;
                }
                BasicRecentTaskResult result = getUnwrapped(done);
                if (result.kind == BasicRecentTaskResult.CINEMETA_YEAR) {
                    pendingCinemeta--;
                    if (result.error != null) throw result.error;
                    if ("movie".equals(result.type)) movieYears[result.index] = result.items;
                    else seriesYears[result.index] = result.items;
                } else if (result.kind == BasicRecentTaskResult.TMDB_DISCOVER) {
                    pendingTmdb--;
                    if (result.error != null || result.entries == null) continue;
                    tmdbTouched = true;
                    String media = TmdbCatalog.mediaType(result.type);
                    int count = Math.min(TmdbCatalog.MAX_DETAILS, result.entries.length());
                    CatalogItem[] target = new CatalogItem[count];
                    if ("movie".equals(result.type)) movieTmdb = target;
                    else seriesTmdb = target;
                    for (int i = 0; i < count; i++) {
                        JSONObject entry = result.entries.optJSONObject(i);
                        long id = entry == null ? 0 : entry.optLong("id");
                        if (id <= 0) continue;
                        CatalogItem cached = tmdb.readCached(media, id, language);
                        if (cached != null) {
                            target[i] = cached;
                        } else if (clock.nowMs() < tmdbDeadline) {
                            final int detailIndex = i;
                            final String detailType = result.type;
                            final long tmdbId = id;
                            futures.add(completion.submit(() ->
                                    fetchTmdbDetail(detailType, media, detailIndex, tmdbId, language, tmdb, cancelCheck)));
                            pendingTmdb++;
                        }
                    }
                } else if (result.kind == BasicRecentTaskResult.TMDB_DETAIL) {
                    pendingTmdb--;
                    if (result.error == null && result.item != null) {
                        CatalogItem[] target = "movie".equals(result.type) ? movieTmdb : seriesTmdb;
                        if (result.index < target.length) target[result.index] = result.item;
                    }
                }
            }
        } finally {
            cancelAll(futures);
        }

        if (cancelCheck.cancelled()) throw new InterruptedException();
        if (useTmdb && tmdbTouched) {
            tmdb.trimCache();
        }

        List<CatalogItem> movieItems = new ArrayList<>();
        for (List<CatalogItem> batch : movieYears) if (batch != null) movieItems.addAll(batch);
        for (CatalogItem item : movieTmdb) if (item != null && item.id.matches("tt[0-9]+")) movieItems.add(item);

        List<CatalogItem> seriesItems = new ArrayList<>();
        for (List<CatalogItem> batch : seriesYears) if (batch != null) seriesItems.addAll(batch);
        for (CatalogItem item : seriesTmdb) if (item != null && item.id.matches("tt[0-9]+")) seriesItems.add(item);

        return new List[]{
                CatalogDiscovery.recent(movieItems, today),
                CatalogDiscovery.recent(seriesItems, today)
        };
    }

    private static AddonTaskResult fetchManifest(int addonIndex, String base, AddonJsonClient client, CancelCheck cancelCheck) {
        try {
            if (cancelCheck.cancelled()) throw new InterruptedException();
            JSONObject manifest = new JSONObject(client.get(base + "manifest.json", 512_000));
            String addonName = manifest.optString("name", "").trim();
            List<String> movieIds = NuvioAddons.catalogs(manifest, "movie");
            List<String> seriesIds = NuvioAddons.catalogs(manifest, "series");
            return AddonTaskResult.manifest(addonIndex, addonName, movieIds, seriesIds);
        } catch (Exception e) {
            return AddonTaskResult.error(addonIndex, true, e);
        }
    }

    private static AddonTaskResult fetchAddonCatalog(
            int addonIndex,
            String type,
            int catalogIndex,
            String base,
            String catalogId,
            String addonName,
            AddonJsonClient client,
            CancelCheck cancelCheck) {
        try {
            if (cancelCheck.cancelled()) throw new InterruptedException();
            JSONObject response = new JSONObject(client.get(base + "catalog/" + type + "/" + catalogId + ".json", 2_000_000));
            List<CatalogItem> parsed = CatalogItem.parse(CatalogItem.metas(response), type, false, Collections.emptySet());
            if (!addonName.isEmpty()) {
                List<CatalogItem> labeled = new ArrayList<>(parsed.size());
                for (CatalogItem item : parsed) {
                    if (item.provider.isEmpty()) {
                        labeled.add(new CatalogItem(item.json().put("provider", addonName)));
                    } else {
                        labeled.add(item);
                    }
                }
                parsed = labeled;
            }
            return AddonTaskResult.catalog(addonIndex, type, catalogIndex, parsed);
        } catch (Exception e) {
            return AddonTaskResult.error(addonIndex, false, e);
        }
    }

    private static PageResult fetchPage(String type, int index, String path, CatalogClient client, CancelCheck cancelCheck) {
        try {
            if (cancelCheck.cancelled()) throw new InterruptedException();
            List<CatalogItem> items = CatalogItem.parse(client.metas(type, path), type, false, Collections.emptySet());
            return new PageResult(type, index, items, null);
        } catch (Exception e) {
            return new PageResult(type, index, null, e);
        }
    }

    private static BasicRecentTaskResult fetchYearCatalog(
            String type, int index, String path, CatalogClient client, CancelCheck cancelCheck) {
        try {
            if (cancelCheck.cancelled()) throw new InterruptedException();
            List<CatalogItem> items = CatalogItem.parse(client.metas(type, path), type, false, Collections.emptySet());
            return BasicRecentTaskResult.year(type, index, items, null);
        } catch (Exception e) {
            return BasicRecentTaskResult.year(type, index, null, e);
        }
    }

    private static BasicRecentTaskResult fetchTmdbDiscover(
            String type, LocalDate today, String language, TmdbCatalog tmdb, CancelCheck cancelCheck) {
        try {
            if (cancelCheck.cancelled()) throw new InterruptedException();
            JSONArray entries = tmdb.discoverEntries(type, today, language);
            return BasicRecentTaskResult.discover(type, entries, null);
        } catch (Exception e) {
            return BasicRecentTaskResult.discover(type, null, e);
        }
    }

    private static BasicRecentTaskResult fetchTmdbDetail(
            String type, String media, int index, long id, String language, TmdbCatalog tmdb, CancelCheck cancelCheck) {
        try {
            if (cancelCheck.cancelled()) throw new InterruptedException();
            CatalogItem item = tmdb.fetchAndCacheDetail(type, media, id, language);
            return BasicRecentTaskResult.detail(type, index, item, null);
        } catch (Exception e) {
            return BasicRecentTaskResult.detail(type, index, null, e);
        }
    }

    private static List<List<CatalogItem>> collectNonNull(List<CatalogItem>[] pages) {
        List<List<CatalogItem>> ordered = new ArrayList<>(pages.length);
        for (List<CatalogItem> page : pages) {
            if (page != null) ordered.add(page);
        }
        return ordered;
    }

    private static <T> T getUnwrapped(Future<T> future) throws Exception {
        // Called only on a completed result taken from the completion queue.
        return getUnwrapped(future, System.nanoTime());
    }

    private static <T> T getUnwrapped(Future<T> future, long deadline) throws Exception {
        try {
            return future.get(Math.max(0L, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw e;
        }
    }

    private static <T> void cancelAll(List<Future<T>> futures) {
        for (Future<T> future : futures) {
            if (!future.isDone()) future.cancel(true);
        }
    }

    private static final class AddonSlot {
        final List<CatalogItem>[] movieCatalogs;
        final List<CatalogItem>[] seriesCatalogs;

        @SuppressWarnings("unchecked")
        AddonSlot(int movieCount, int seriesCount) {
            this.movieCatalogs = new List[movieCount];
            this.seriesCatalogs = new List[seriesCount];
        }
    }

    private static final class AddonTaskResult {
        final int addonIndex;
        final boolean isManifest;
        final String addonName;
        final List<String> movieCatalogIds;
        final List<String> seriesCatalogIds;
        final String type;
        final int catalogIndex;
        final List<CatalogItem> items;
        final Exception error;

        private AddonTaskResult(
                int addonIndex,
                boolean isManifest,
                String addonName,
                List<String> movieCatalogIds,
                List<String> seriesCatalogIds,
                String type,
                int catalogIndex,
                List<CatalogItem> items,
                Exception error) {
            this.addonIndex = addonIndex;
            this.isManifest = isManifest;
            this.addonName = addonName;
            this.movieCatalogIds = movieCatalogIds;
            this.seriesCatalogIds = seriesCatalogIds;
            this.type = type;
            this.catalogIndex = catalogIndex;
            this.items = items;
            this.error = error;
        }

        static AddonTaskResult manifest(int addonIndex, String addonName, List<String> movieIds, List<String> seriesIds) {
            return new AddonTaskResult(addonIndex, true, addonName, movieIds, seriesIds, null, -1, null, null);
        }

        static AddonTaskResult catalog(int addonIndex, String type, int catalogIndex, List<CatalogItem> items) {
            return new AddonTaskResult(addonIndex, false, null, null, null, type, catalogIndex, items, null);
        }

        static AddonTaskResult error(int addonIndex, boolean isManifest, Exception error) {
            return new AddonTaskResult(addonIndex, isManifest, null, null, null, null, -1, null, error);
        }
    }

    private static final class PageResult {
        final String type;
        final int index;
        final List<CatalogItem> items;
        final Exception error;

        PageResult(String type, int index, List<CatalogItem> items, Exception error) {
            this.type = type;
            this.index = index;
            this.items = items;
            this.error = error;
        }
    }

    private static final class BasicRecentTaskResult {
        static final int CINEMETA_YEAR = 1;
        static final int TMDB_DISCOVER = 2;
        static final int TMDB_DETAIL = 3;

        final int kind;
        final String type;
        final int index;
        final List<CatalogItem> items;
        final JSONArray entries;
        final CatalogItem item;
        final Exception error;

        private BasicRecentTaskResult(
                int kind, String type, int index, List<CatalogItem> items, JSONArray entries, CatalogItem item, Exception error) {
            this.kind = kind;
            this.type = type;
            this.index = index;
            this.items = items;
            this.entries = entries;
            this.item = item;
            this.error = error;
        }

        static BasicRecentTaskResult year(String type, int index, List<CatalogItem> items, Exception error) {
            return new BasicRecentTaskResult(CINEMETA_YEAR, type, index, items, null, null, error);
        }

        static BasicRecentTaskResult discover(String type, JSONArray entries, Exception error) {
            return new BasicRecentTaskResult(TMDB_DISCOVER, type, -1, null, entries, null, error);
        }

        static BasicRecentTaskResult detail(String type, int index, CatalogItem item, Exception error) {
            return new BasicRecentTaskResult(TMDB_DETAIL, type, index, null, null, item, error);
        }
    }
}
