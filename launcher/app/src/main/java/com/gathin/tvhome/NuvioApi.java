package com.gathin.tvhome;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Nuvio Supabase REST/RPC client using plain HttpURLConnection. No extra dependencies. */
final class NuvioApi {
    static final String BASE_URL = "https://api.nuvio.tv";
    static final String ANON_KEY = "sb_publishable_1Clq8rlTVACkdcZuqr6_AD__xUUC_EN";
    static final String TV_LOGIN_WEB_BASE_URL = "https://nuvio.tv/tv-login";

    static final class Failure extends Exception {
        final int code;
        final String body;
        Failure(int code, String body) {
            super("Nuvio HTTP " + code);
            this.code = code;
            this.body = body == null ? "" : body;
        }
    }

    private NuvioApi() { }

    static JSONObject startTvLogin(String deviceNonce, String deviceName) throws Exception {
        JSONObject params = new JSONObject()
                .put("p_device_nonce", deviceNonce)
                .put("p_redirect_base_url", TV_LOGIN_WEB_BASE_URL);
        if (deviceName != null && !deviceName.trim().isEmpty()) {
            params.put("p_device_name", deviceName.trim());
        }
        String raw;
        try {
            raw = post("/rest/v1/rpc/start_tv_login_session", null, params.toString(), 64_000);
        } catch (Failure failure) {
            String msg = failure.body.toLowerCase(Locale.ROOT);
            if (params.has("p_device_name") && (failure.code == 400 || failure.code == 404)
                    && msg.contains("p_device_name") && msg.contains("could not find")) {
                params.remove("p_device_name");
                raw = post("/rest/v1/rpc/start_tv_login_session", null, params.toString(), 64_000);
            } else {
                throw failure;
            }
        }
        JSONArray rows = new JSONArray(raw);
        if (rows.length() == 0) throw new Failure(-1, "Empty start_tv_login_session");
        return rows.getJSONObject(0);
    }

    static JSONObject pollTvLogin(String code, String deviceNonce) throws Exception {
        JSONObject params = new JSONObject()
                .put("p_code", code)
                .put("p_device_nonce", deviceNonce);
        JSONArray rows = new JSONArray(post("/rest/v1/rpc/poll_tv_login_session", null, params.toString(), 64_000));
        if (rows.length() == 0) throw new Failure(-1, "Empty poll_tv_login_session");
        return rows.getJSONObject(0);
    }

    static JSONObject exchangeTvLogin(String code, String deviceNonce) throws Exception {
        JSONObject params = new JSONObject()
                .put("code", code)
                .put("device_nonce", deviceNonce);
        return new JSONObject(post("/functions/v1/tv-logins-exchange", null, params.toString(), 64_000));
    }

    static JSONObject refreshToken(String refreshToken) throws Exception {
        JSONObject params = new JSONObject().put("refresh_token", refreshToken);
        return new JSONObject(post("/auth/v1/token?grant_type=refresh_token", null, params.toString(), 64_000));
    }

    static String syncOwner(String accessToken) throws Exception {
        String raw = post("/rest/v1/rpc/get_sync_owner", accessToken, "{}", 16_000).trim();
        if (raw.startsWith("\"") && raw.endsWith("\"") && raw.length() >= 2) {
            raw = raw.substring(1, raw.length() - 1);
        }
        if (raw.isEmpty() || "null".equalsIgnoreCase(raw)) throw new Failure(-1, "Empty sync owner");
        return raw;
    }

    static JSONArray watchProgress(String accessToken, int profileId) throws Exception {
        JSONObject params = new JSONObject().put("p_profile_id", profileId);
        return new JSONArray(post("/rest/v1/rpc/sync_pull_watch_progress", accessToken, params.toString(), 4_000_000));
    }

    static JSONArray watchedItems(String accessToken, int profileId) throws Exception {
        JSONArray combined = new JSONArray();
        int pageSize = 500;
        for (int page = 1; page <= 20; page++) {
            JSONObject params = new JSONObject()
                    .put("p_profile_id", profileId)
                    .put("p_page", page)
                    .put("p_page_size", pageSize);
            JSONArray batch = new JSONArray(post("/rest/v1/rpc/sync_pull_watched_items", accessToken, params.toString(), 4_000_000));
            for (int i = 0; i < batch.length(); i++) combined.put(batch.get(i));
            if (batch.length() < pageSize) break;
        }
        return combined;
    }

    static void pushWatchedItems(String accessToken, int profileId, JSONArray items) throws Exception {
        if (items == null || items.length() == 0) return;
        JSONObject params = new JSONObject()
                .put("p_items", items)
                .put("p_profile_id", profileId);
        post("/rest/v1/rpc/sync_push_watched_items", accessToken, params.toString(), 256_000);
    }

    static JSONArray library(String accessToken, int profileId) throws Exception {
        JSONArray combined = new JSONArray();
        int pageSize = 200;
        for (int offset = 0; offset < 1000; offset += pageSize) {
            JSONObject params = new JSONObject()
                    .put("p_profile_id", profileId)
                    .put("p_limit", pageSize)
                    .put("p_offset", offset);
            JSONArray batch = new JSONArray(post("/rest/v1/rpc/sync_pull_library", accessToken, params.toString(), 4_000_000));
            for (int i = 0; i < batch.length(); i++) combined.put(batch.get(i));
            if (batch.length() < pageSize) break;
        }
        return combined;
    }

    static JSONArray addons(String accessToken, String ownerId, int profileId) throws Exception {
        String path = "/rest/v1/addons?user_id=eq." + URLEncoder.encode(ownerId, "UTF-8")
                + "&profile_id=eq." + profileId + "&enabled=eq.true&order=sort_order.asc";
        return new JSONArray(get(BASE_URL + path, accessToken, true, 512_000, 0));
    }

    static JSONObject meta(String type, String id) throws Exception {
        if (id == null || !id.matches("tt[0-9]+")) return null;
        String normalizedType = "series".equals(type) ? "series" : "movie";
        String url = "https://v3-cinemeta.strem.io/meta/" + normalizedType + "/" + id + ".json";
        String raw = get(url, null, false, 2_000_000, 1);
        JSONObject response = new JSONObject(raw);
        return response.optJSONObject("meta");
    }

    static String addonJson(String url, int maxBytes) throws Exception {
        return get(url, null, false, maxBytes, 2);
    }

    static boolean isJwtExpired(Failure failure) {
        if (failure == null) return false;
        String body = failure.body.toLowerCase(Locale.ROOT);
        if (failure.code == 401) return true;
        return body.contains("jwt expired") || body.contains("pgrst301") || body.contains("invalid jwt");
    }

    static boolean isInvalidRefresh(Failure failure) {
        if (failure == null) return false;
        if (failure.code == 400 || failure.code == 401 || failure.code == 403) {
            String body = failure.body.toLowerCase(Locale.ROOT);
            return body.contains("invalid refresh token") || body.contains("refresh_token_not_found")
                    || body.contains("invalid_grant") || body.contains("session not found")
                    || body.contains("session_not_found") || body.contains("invalid token");
        }
        return false;
    }

    private static String post(String path, String accessToken, String body, int limit) throws Exception {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        URI uri = URI.create(BASE_URL + path);
        HttpURLConnection conn = (HttpURLConnection) uri.toURL().openConnection();
        conn.setConnectTimeout(10_000);
        conn.setReadTimeout(14_000);
        conn.setInstanceFollowRedirects(false);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("apikey", ANON_KEY);
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("User-Agent", "Neovia/2.40");
        if (accessToken != null && !accessToken.isEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + accessToken);
        }
        try {
            try (OutputStream out = conn.getOutputStream()) {
                out.write(body.getBytes(StandardCharsets.UTF_8));
            }
            return readResponse(conn, limit);
        } finally {
            conn.disconnect();
        }
    }

    // redirectPolicy: 0=none (Supabase), 1=Cinemeta HTTPS, 2=any valid public HTTPS addon
    private static String get(String address, String accessToken, boolean supabase, int limit, int redirectPolicy) throws Exception {
        String current = address;
        for (int redirects = 0; redirects <= 2; redirects++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            URI uri;
            try {
                uri = URI.create(current);
            } catch (IllegalArgumentException ignored) {
                throw new Failure(-1, "Unsafe URL");
            }
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null) {
                throw new Failure(-1, "Unsafe URL");
            }
            if (redirectPolicy == 1 && !CatalogEndpoint.publicCinemeta(uri)) {
                throw new Failure(-1, "Unexpected redirect host");
            }
            if (redirectPolicy == 2 && !CatalogEndpoint.publicAddonHttps(uri)) {
                throw new Failure(-1, "Unsafe addon URL");
            }
            HttpURLConnection conn = (HttpURLConnection) uri.toURL().openConnection();
            conn.setConnectTimeout(10_000);
            conn.setReadTimeout(14_000);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", "Neovia/2.40");
            if (supabase) {
                conn.setRequestProperty("apikey", ANON_KEY);
                if (accessToken != null && !accessToken.isEmpty()) {
                    conn.setRequestProperty("Authorization", "Bearer " + accessToken);
                }
            }
            try {
                int status = conn.getResponseCode();
                if (redirectPolicy != 0 && redirects < 2
                        && (status == 301 || status == 302 || status == 303 || status == 307 || status == 308)) {
                    String location = conn.getHeaderField("Location");
                    if (location == null || location.isEmpty()) throw new Failure(status, "Missing redirect");
                    try {
                        current = uri.resolve(location).toString();
                    } catch (IllegalArgumentException ignored) {
                        throw new Failure(-1, "Unsafe redirect");
                    }
                    continue;
                }
                return readResponse(conn, limit);
            } finally {
                conn.disconnect();
            }
        }
        throw new Failure(-1, "Too many redirects");
    }

    private static String readResponse(HttpURLConnection conn, int limit) throws Exception {
        int status = conn.getResponseCode();
        InputStream stream = status >= 200 && status < 300 ? conn.getInputStream() : conn.getErrorStream();
        String text = "";
        if (stream != null) {
            try (InputStream in = stream; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n;
                int cap = status >= 200 && status < 300 ? limit : Math.min(limit, 32_000);
                while ((n = in.read(buf)) != -1) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    if (out.size() + n > cap) {
                        if (status >= 200 && status < 300) throw new Failure(-1, "Response too large");
                        break;
                    }
                    out.write(buf, 0, n);
                }
                text = new String(out.toByteArray(), StandardCharsets.UTF_8);
            }
        }
        if (status < 200 || status >= 300) throw new Failure(status, text);
        return text;
    }
}
