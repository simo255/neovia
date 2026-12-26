package com.gathin.tvhome;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.json.JSONArray;
import org.json.JSONObject;

/** Private, account-bound choices. Does not write to Nuvio unless choice sync is enabled. */
final class RecommendationFeedback {
    private static final int MAX_BYTES = 256_000;
    private static final int MAX_ENTRIES = 300;

    private static final class PendingChoice {
        final CatalogItem item;
        final String decision;
        final JSONArray seasons;
        PendingChoice(CatalogItem item, String decision, JSONArray seasons) {
            this.item = item;
            this.decision = decision;
            this.seasons = seasons;
        }
    }

    private final Supplier<File> pathSupplier;
    private final NuvioSession.FileStore store;
    private final String account;
    private File path;
    private JSONArray entries = new JSONArray();
    private boolean loaded;
    private boolean resetBeforeLoad;
    private final List<PendingChoice> pending = new ArrayList<>();

    RecommendationFeedback(File path, String account) {
        this(() -> path, account, NuvioSession.ATOMIC_STORE, false);
    }

    RecommendationFeedback(Supplier<File> pathSupplier, String account, NuvioSession.FileStore store, boolean deferLoad) {
        this.pathSupplier = pathSupplier;
        this.store = store == null ? NuvioSession.ATOMIC_STORE : store;
        this.account = account.isEmpty() ? "public" : account;
        if (!deferLoad) load();
    }

    private File file() {
        if (path == null) path = pathSupplier.get();
        return path;
    }

    synchronized void load() {
        if (loaded) return;
        JSONArray base = new JSONArray();
        if (!resetBeforeLoad) {
            try {
                byte[] raw = store.read(file(), MAX_BYTES);
                JSONObject stored = new JSONObject(new String(raw, StandardCharsets.UTF_8));
                if (this.account.equals(stored.optString("account")) && stored.getJSONArray("entries").length() <= MAX_ENTRIES) {
                    base = stored.getJSONArray("entries");
                }
            } catch (Exception ignored) { }
        }
        for (PendingChoice op : pending) {
            JSONArray updated = apply(base, op.item, op.decision, op.seasons);
            if (updated != null) base = updated;
        }
        entries = base;
        pending.clear();
        resetBeforeLoad = false;
        loaded = true;
    }

    RecommendationFeedback(JSONArray initial) {
        pathSupplier = null; store = null; loaded = true; account = "test";
        if (initial != null) {
            JSONArray copy = new JSONArray();
            for (int i = 0; i < Math.min(300, initial.length()); i++) copy.put(initial.opt(i));
            entries = copy;
        }
    }
    synchronized JSONArray entries() {
        JSONArray copy = new JSONArray();
        for (int i = 0; i < entries.length(); i++) copy.put(entries.opt(i));
        return copy;
    }

    synchronized boolean choose(CatalogItem item, String decision) {
        return choose(item, decision, null);
    }

    synchronized boolean choose(CatalogItem item, String decision, JSONArray seasons) {
        if (!validDecision(decision)) return false;
        if (!loaded) load();
        JSONArray next = apply(entries, item, decision, seasons);
        return next != null && save(next);
    }

    synchronized boolean chooseInMemory(CatalogItem item, String decision, JSONArray seasons) {
        if (!validDecision(decision)) return false;
        JSONArray next = apply(entries, item, decision, seasons);
        if (next == null || !fits(next)) return false;
        entries = next;
        if (!loaded) pending.add(new PendingChoice(item, decision, seasons));
        return true;
    }

    synchronized boolean reset() {
        if (!loaded) load();
        return save(new JSONArray());
    }

    synchronized boolean resetInMemory() {
        entries = new JSONArray();
        if (!loaded) {
            pending.clear();
            resetBeforeLoad = true;
        }
        return true;
    }

    synchronized boolean persist() {
        if (!loaded) load();
        return save(entries);
    }

    private static boolean validDecision(String decision) {
        return decision.isEmpty() || RecommendationTaste.MORE.equals(decision)
                || RecommendationTaste.HIDE.equals(decision) || RecommendationTaste.SEEN.equals(decision)
                || RecommendationTaste.COMPLETED.equals(decision) || RecommendationTaste.SEEN_LIKED.equals(decision);
    }

    private static JSONArray apply(JSONArray current, CatalogItem item, String decision, JSONArray seasons) {
        try {
            JSONArray next = new JSONArray();
            for (int i = 0; i < current.length(); i++) {
                JSONObject previous = current.optJSONObject(i);
                if (previous != null && !(item.id.equals(previous.optString("id")) && item.type.equals(previous.optString("type")))) next.put(previous);
            }
            if (!decision.isEmpty()) next.put(new JSONObject().put("id", item.id).put("type", item.type)
                    .put("name", item.name.substring(0, Math.min(120, item.name.length())))
                    .put("genre", item.genres.substring(0, Math.min(500, item.genres.length())))
                    .put("genres", new JSONArray(item.allGenres)).put("cast", new JSONArray(item.cast))
                    .put("directors", new JSONArray(item.directors)).put("decision", decision).put("seasons", seasons));
            while (next.length() > MAX_ENTRIES) next.remove(0);
            return next;
        } catch (Exception ignored) { return null; }
    }

    private boolean fits(JSONArray next) {
        try {
            byte[] data = new JSONObject().put("account", account).put("entries", next).toString().getBytes(StandardCharsets.UTF_8);
            return data.length <= MAX_BYTES;
        } catch (Exception ignored) { return false; }
    }

    private boolean save(JSONArray next) {
        if (store == null) { entries = next; return true; }
        try {
            byte[] data = new JSONObject().put("account", account).put("entries", next).toString().getBytes(StandardCharsets.UTF_8);
            if (data.length > MAX_BYTES) return false;
            store.write(file(), data, MAX_BYTES);
            entries = next;
            return true;
        } catch (Exception ignored) { return false; }
    }
}
