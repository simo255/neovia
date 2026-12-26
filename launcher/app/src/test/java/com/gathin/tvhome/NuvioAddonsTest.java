package com.gathin.tvhome;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.util.Arrays;
import java.util.List;
import static org.junit.Assert.*;

public class NuvioAddonsTest {
    @Test public void canonicalizesAndRejectsUnsafeAddonUrls() {
        assertEquals("https://example.com/addon/", NuvioAddons.canonicalBase("https://example.com/addon/manifest.json"));
        assertEquals("https://example.com/addon/", NuvioAddons.canonicalBase("https://example.com:443/addon/manifest.json"));
        assertEquals("https://example.com/", NuvioAddons.canonicalBase("https://example.com"));
        assertEquals("", NuvioAddons.canonicalBase("http://example.com/manifest.json"));
        assertEquals("", NuvioAddons.canonicalBase("https://user:pass@example.com/manifest.json"));
        assertEquals("", NuvioAddons.canonicalBase("https://example.com/manifest.json?token=x"));
        assertEquals("", NuvioAddons.canonicalBase("https://example.com:8443/manifest.json"));
    }

    @Test public void rejectsLoopbackLinkLocalPrivateAndUlaAddonsFromSupabase() throws Exception {
        String[] probes = {
                "https://127.0.0.1:8443/manifest.json",
                "https://[::1]:8443/manifest.json",
                "https://169.254.169.254/latest/meta-data/",
                "https://192.168.1.1:8443/manifest.json",
                "https://10.0.0.1/manifest.json",
                "https://[fc00::1]/manifest.json",
                "https://100.64.0.1/manifest.json",
                "https://localhost/manifest.json",
                "https://example.com:8443/manifest.json"
        };
        JSONArray rows = new JSONArray();
        for (String probe : probes) {
            assertEquals(probe, "", NuvioAddons.canonicalBase(probe));
            rows.put(new JSONObject().put("url", probe).put("enabled", true));
        }
        assertTrue(NuvioAddons.fromSupabase(rows).isEmpty());
    }

    @Test public void skipsCinemetaAndDisabledAddons() throws Exception {
        JSONArray rows = new JSONArray()
                .put(new JSONObject().put("url", "https://v3-cinemeta.strem.io/manifest.json").put("enabled", true))
                .put(new JSONObject().put("url", "https://disabled.example/manifest.json").put("enabled", false))
                .put(new JSONObject().put("url", "https://catalog.example/abc/manifest.json").put("enabled", true))
                .put(new JSONObject().put("url", "https://catalog.example/abc/manifest.json").put("enabled", true));
        assertEquals(Arrays.asList("https://catalog.example/abc/"), NuvioAddons.fromSupabase(rows));
    }

    @Test public void selectsUpToTwoCatalogsWithoutRequiredExtras() throws Exception {
        JSONObject manifest = new JSONObject().put("catalogs", new JSONArray()
                .put(new JSONObject().put("type", "movie").put("id", "search-only")
                        .put("extra", new JSONArray().put(new JSONObject().put("name", "search").put("isRequired", true))))
                .put(new JSONObject().put("type", "movie").put("id", "top"))
                .put(new JSONObject().put("type", "movie").put("id", "recent"))
                .put(new JSONObject().put("type", "movie").put("id", "third"))
                .put(new JSONObject().put("type", "series").put("id", "shows")));
        assertEquals(Arrays.asList("top", "recent"), NuvioAddons.catalogs(manifest, "movie"));
        assertEquals(Arrays.asList("shows"), NuvioAddons.catalogs(manifest, "series"));
    }

    @Test public void mergesDeduplicatingByTypeAndId() throws Exception {
        CatalogItem a = new CatalogItem(new JSONObject().put("id", "tt1").put("type", "movie").put("name", "One"));
        CatalogItem b = new CatalogItem(new JSONObject().put("id", "tt2").put("type", "movie").put("name", "Two"));
        List<CatalogItem> merged = NuvioAddons.merge(Arrays.asList(a), Arrays.asList(a, b), 10);
        assertEquals(2, merged.size());
        assertEquals("tt1", merged.get(0).id);
        assertEquals("tt2", merged.get(1).id);
    }
}
