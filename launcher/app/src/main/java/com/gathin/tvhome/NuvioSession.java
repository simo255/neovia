package com.gathin.tvhome;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import android.util.Base64;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.Iterator;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Encrypted Nuvio Supabase session and account-bound local caches (Android Keystore AES/GCM). */
final class NuvioSession {
    private static final String ALIAS = "nuvio-session-v1";

    static final class Token {
        final String accessToken, refreshToken, userId;
        final long expiresAt;

        Token(String accessToken, String refreshToken, long expiresAt, String userId) {
            this.accessToken = accessToken == null ? "" : accessToken;
            this.refreshToken = refreshToken == null ? "" : refreshToken;
            this.expiresAt = expiresAt;
            this.userId = userId == null ? "" : userId;
        }

        boolean valid() {
            return !accessToken.isEmpty() && !refreshToken.isEmpty() && accessToken.length() <= 16_000;
        }

        boolean expiredSoon(long nowMs) {
            return expiresAt > 0 && nowMs >= expiresAt - 60_000L;
        }

        String fingerprint() throws Exception {
            String seed = !userId.isEmpty() ? userId : refreshToken;
            return hash(seed);
        }

        JSONObject toJson() throws Exception {
            return new JSONObject()
                    .put("access_token", accessToken)
                    .put("refresh_token", refreshToken)
                    .put("expires_at", expiresAt)
                    .put("user_id", userId);
        }

        static Token fromExchange(JSONObject json, String fallbackUserId, long nowMs) {
            String access = json.optString("access_token", "");
            String refresh = json.optString("refresh_token", "");
            long expiresIn = json.optLong("expires_in", 3600L);
            long expiresAt = json.has("expires_at")
                    ? json.optLong("expires_at", nowMs + expiresIn * 1000L)
                    : nowMs + Math.max(60L, expiresIn) * 1000L;
            String userId = json.optString("user_id", "");
            JSONObject user = json.optJSONObject("user");
            if (userId.isEmpty() && user != null) userId = user.optString("id", "");
            if (userId.isEmpty() && fallbackUserId != null) userId = fallbackUserId;
            return new Token(access, refresh, expiresAt, userId);
        }
    }

    static final class Unavailable extends Exception {
        Unavailable(Throwable cause) { super(cause); }
    }

    private final File noBackupDir;
    private final AtomicFile auth, resumeCache, viewingCache, libraryCache, addonsCache;

    NuvioSession(Context context) {
        noBackupDir = context.getNoBackupFilesDir();
        auth = new AtomicFile(new File(noBackupDir, "nuvio-session.json"));
        resumeCache = new AtomicFile(new File(noBackupDir, "nuvio-resume-cache.json"));
        viewingCache = new AtomicFile(new File(noBackupDir, "nuvio-viewing-cache.json"));
        libraryCache = new AtomicFile(new File(noBackupDir, "nuvio-library-cache.json"));
        addonsCache = new AtomicFile(new File(noBackupDir, "nuvio-addons-cache.json"));
        cleanLegacyFiles();
    }

    Token load() throws Unavailable {
        File file = auth.getBaseFile();
        if (!file.exists()) return null;
        if (file.length() > 32_000) { clear(); return null; }
        try {
            JSONObject stored = read(auth, 32_000);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(),
                    new GCMParameterSpec(128, Base64.decode(stored.getString("iv"), Base64.NO_WRAP)));
            String raw = new String(cipher.doFinal(Base64.decode(stored.getString("data"), Base64.NO_WRAP)),
                    StandardCharsets.UTF_8);
            JSONObject payload = new JSONObject(raw);
            Token token = new Token(
                    payload.optString("access_token"),
                    payload.optString("refresh_token"),
                    payload.optLong("expires_at"),
                    payload.optString("user_id"));
            if (!token.valid()) { clear(); return null; }
            return token;
        } catch (Exception failure) {
            if (SessionLoadFailure.definitive(failure)) { clear(); return null; }
            throw new Unavailable(failure);
        }
    }

    synchronized void save(Token token, boolean clearCaches) throws Exception {
        if (token == null || !token.valid()) throw new IllegalArgumentException("Invalid Nuvio session");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        byte[] encrypted = cipher.doFinal(token.toJson().toString().getBytes(StandardCharsets.UTF_8));
        write(auth, new JSONObject()
                .put("iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP))
                .put("data", Base64.encodeToString(encrypted, Base64.NO_WRAP)), 32_000);
        if (clearCaches) {
            resumeCache.delete();
            viewingCache.delete();
            libraryCache.delete();
            addonsCache.delete();
        }
    }

    JSONObject resumeCache(String fingerprint) throws Exception { return readBound(resumeCache, fingerprint, 512_000); }
    synchronized void resumeCache(String fingerprint, JSONObject data) throws Exception { writeBound(resumeCache, fingerprint, data, 512_000); }

    JSONObject viewingCache(String fingerprint) throws Exception { return readBound(viewingCache, fingerprint, 2_000_000); }
    synchronized void viewingCache(String fingerprint, JSONObject data) throws Exception { writeBound(viewingCache, fingerprint, data, 2_000_000); }

    JSONObject libraryCache(String fingerprint) throws Exception { return readBound(libraryCache, fingerprint, 2_000_000); }
    synchronized void libraryCache(String fingerprint, JSONObject data) throws Exception { writeBound(libraryCache, fingerprint, data, 2_000_000); }

    JSONObject addonsCache(String fingerprint) throws Exception { return readBound(addonsCache, fingerprint, 256_000); }
    synchronized void addonsCache(String fingerprint, JSONObject data) throws Exception { writeBound(addonsCache, fingerprint, data, 256_000); }

    synchronized void clear() {
        auth.delete();
        resumeCache.delete();
        viewingCache.delete();
        libraryCache.delete();
        addonsCache.delete();
        cleanLegacyFiles();
    }

    private void cleanLegacyFiles() {
        String[] legacy = {
                "stremio-session.json",
                "stremio-resume-cache.json",
                "stremio-viewing-cache.json",
                "stremio-feedback-outbox.json"
        };
        for (String name : legacy) {
            File f = new File(noBackupDir, name);
            if (f.exists()) f.delete();
        }
    }

    private static JSONObject readBound(AtomicFile file, String fingerprint, int limit) throws Exception {
        JSONObject stored = read(file, limit);
        if (!fingerprint.equals(stored.optString("account"))) throw new Exception("Different session");
        return stored;
    }

    private static void writeBound(AtomicFile file, String fingerprint, JSONObject data, int limit) throws Exception {
        JSONObject copy = new JSONObject();
        for (Iterator<String> keys = data.keys(); keys.hasNext(); ) {
            String key = keys.next();
            copy.put(key, data.opt(key));
        }
        write(file, copy.put("account", fingerprint), limit);
    }

    private static SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(ALIAS)) return (SecretKey) store.getKey(ALIAS, null);
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return generator.generateKey();
    }

    static String hash(String value) throws Exception {
        return Base64.encodeToString(
                MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)),
                Base64.NO_WRAP);
    }

    private static JSONObject read(AtomicFile file, int limit) throws Exception {
        try (InputStream in = file.openRead(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = in.read(buffer)) != -1) {
                if (out.size() + count > limit) throw new Exception("Cache limit");
                out.write(buffer, 0, count);
            }
            return new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
        }
    }

    private static void write(AtomicFile file, JSONObject value, int limit) throws Exception {
        byte[] bytes = value.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > limit) throw new Exception("Cache limit");
        FileOutputStream out = null;
        try {
            out = file.startWrite();
            out.write(bytes);
            file.finishWrite(out);
        } catch (Exception failure) {
            if (out != null) file.failWrite(out);
            throw failure;
        }
    }
}
