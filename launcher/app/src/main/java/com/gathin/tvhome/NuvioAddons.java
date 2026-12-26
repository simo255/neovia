package com.gathin.tvhome;

import org.json.JSONArray;
import org.json.JSONObject;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Helpers for fetching and merging catalogs from synced Nuvio addons. */
final class NuvioAddons {
    static final int MAX_ADDONS = 6;
    static final int MAX_CATALOGS_PER_TYPE = 2;
    static final int MAX_ITEMS_PER_TYPE = 120;

    private NuvioAddons() { }

    static String canonicalBase(String url) {
        if (url == null) return "";
        String trimmed = url.trim();
        if (trimmed.isEmpty()) return "";
        try {
            URI uri = URI.create(trimmed);
            if (!CatalogEndpoint.addonHttps(uri)) return "";
            String path = uri.getRawPath();
            if (path == null) path = "/";
            if (path.toLowerCase(Locale.ROOT).endsWith("/manifest.json")) {
                path = path.substring(0, path.length() - "/manifest.json".length());
            }
            while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
            String query = uri.getRawQuery();
            if (query != null && !query.isEmpty()) return "";
            String host = uri.getRawAuthority();
            if (host == null || host.isEmpty()) return "";
            return "https://" + host + path + "/";
        } catch (Exception ignored) {
            return "";
        }
    }

    static boolean isCinemeta(String baseUrl) {
        if (baseUrl == null || baseUrl.isEmpty()) return false;
        try {
            String host = URI.create(baseUrl).getHost();
            if (host == null) return false;
            host = host.toLowerCase(Locale.ROOT);
            return "v3-cinemeta.strem.io".equals(host) || "cinemeta-catalogs.strem.io".equals(host);
        } catch (Exception ignored) {
            return false;
        }
    }

    static List<String> fromSupabase(JSONArray addonRows) {
        List<String> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (addonRows == null) return result;
        for (int i = 0; i < addonRows.length() && result.size() < MAX_ADDONS; i++) {
            JSONObject row = addonRows.optJSONObject(i);
            if (row == null || !row.optBoolean("enabled", true)) continue;
            String base = canonicalBase(row.optString("url"));
            if (base.isEmpty() || isCinemeta(base)) continue;
            if (seen.add(base)) result.add(base);
        }
        return result;
    }

    static List<String> catalogs(JSONObject manifest, String type) {
        List<String> result = new ArrayList<>();
        if (manifest == null || type == null) return result;
        JSONArray catalogs = manifest.optJSONArray("catalogs");
        if (catalogs == null) return result;
        for (int i = 0; i < catalogs.length() && result.size() < MAX_CATALOGS_PER_TYPE; i++) {
            JSONObject cat = catalogs.optJSONObject(i);
            if (cat == null || !type.equals(cat.optString("type"))) continue;
            String id = cat.optString("id").trim();
            if (id.isEmpty() || !id.matches("[A-Za-z0-9._-]+")) continue;
            if (hasRequiredExtra(cat.optJSONArray("extra"))) continue;
            if (!result.contains(id)) result.add(id);
        }
        return result;
    }

    private static boolean hasRequiredExtra(JSONArray extras) {
        if (extras == null) return false;
        for (int i = 0; i < extras.length(); i++) {
            JSONObject extra = extras.optJSONObject(i);
            if (extra != null && extra.optBoolean("isRequired", false)) return true;
        }
        return false;
    }

    static List<CatalogItem> merge(List<CatalogItem> existing, List<CatalogItem> incoming, int maxItems) {
        List<CatalogItem> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (CatalogItem item : existing) {
            if (result.size() >= maxItems) return result;
            if (seen.add(item.type + ":" + item.id)) result.add(item);
        }
        for (CatalogItem item : incoming) {
            if (result.size() >= maxItems) return result;
            if (seen.add(item.type + ":" + item.id)) result.add(item);
        }
        return result;
    }
}
