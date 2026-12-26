package com.gathin.tvhome;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.Base64;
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

    interface FileStore {
        boolean exists(File file);
        long length(File file);
        byte[] read(File file, int limit) throws Exception;
        void write(File file, byte[] bytes, int limit) throws Exception;
        void delete(File file);
    }

    static final FileStore ATOMIC_STORE = new FileStore() {
        @Override public boolean exists(File file) { return file.exists(); }
        @Override public long length(File file) { return file.length(); }
        @Override public byte[] read(File file, int limit) throws Exception {
            AtomicFile atomic = new AtomicFile(file);
            try (InputStream in = atomic.openRead(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[4096];
                int count;
                while ((count = in.read(buffer)) != -1) {
                    if (out.size() + count > limit) throw new Exception("Cache limit");
                    out.write(buffer, 0, count);
                }
                return out.toByteArray();
            }
        }
        @Override public void write(File file, byte[] bytes, int limit) throws Exception {
            if (bytes.length > limit) throw new Exception("Cache limit");
            AtomicFile atomic = new AtomicFile(file);
            FileOutputStream out = null;
            try {
                out = atomic.startWrite();
                out.write(bytes);
                atomic.finishWrite(out);
            } catch (Exception failure) {
                if (out != null) atomic.failWrite(out);
                throw failure;
            }
        }
        @Override public void delete(File file) {
            new AtomicFile(file).delete();
        }
    };

    interface KeySupplier {
        SecretKey get() throws Exception;
    }

    private final Context appContext;
    private final FileStore store;
    private final KeySupplier keySupplier;
    private volatile File noBackupDir;

    NuvioSession(Context context) {
        this.appContext = context.getApplicationContext();
        this.store = ATOMIC_STORE;
        this.keySupplier = NuvioSession::key;
    }

    NuvioSession(File noBackupDir, FileStore store) {
        this(noBackupDir, store, NuvioSession::key);
    }

    NuvioSession(File noBackupDir, FileStore store, KeySupplier keySupplier) {
        this.appContext = null;
        this.noBackupDir = noBackupDir;
        this.store = store == null ? ATOMIC_STORE : store;
        this.keySupplier = keySupplier == null ? NuvioSession::key : keySupplier;
    }

    private File dir() {
        File dir = noBackupDir;
        if (dir == null) {
            dir = appContext.getNoBackupFilesDir();
            noBackupDir = dir;
        }
        return dir;
    }

    private File file(String name) {
        return new File(dir(), name);
    }

    Token load() throws Unavailable {
        File auth = file("nuvio-session.json");
        if (!store.exists(auth)) return null;
        if (store.length(auth) > 32_000) { clear(); return null; }
        try {
            JSONObject stored = read(auth, 32_000);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, keySupplier.get(),
                    new GCMParameterSpec(128, Base64.getDecoder().decode(stored.getString("iv"))));
            String raw = new String(cipher.doFinal(Base64.getDecoder().decode(stored.getString("data"))),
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
        cipher.init(Cipher.ENCRYPT_MODE, keySupplier.get());
        byte[] encrypted = cipher.doFinal(token.toJson().toString().getBytes(StandardCharsets.UTF_8));
        write(file("nuvio-session.json"), new JSONObject()
                .put("iv", Base64.getEncoder().encodeToString(cipher.getIV()))
                .put("data", Base64.getEncoder().encodeToString(encrypted)), 32_000);
        if (clearCaches) {
            store.delete(file("nuvio-resume-cache.json"));
            store.delete(file("nuvio-viewing-cache.json"));
            store.delete(file("nuvio-library-cache.json"));
            store.delete(file("nuvio-addons-cache.json"));
        }
    }

    JSONObject resumeCache(String fingerprint) throws Exception { return readBound(file("nuvio-resume-cache.json"), fingerprint, 512_000); }
    synchronized void resumeCache(String fingerprint, JSONObject data) throws Exception { writeBound(file("nuvio-resume-cache.json"), fingerprint, data, 512_000); }

    JSONObject viewingCache(String fingerprint) throws Exception { return readBound(file("nuvio-viewing-cache.json"), fingerprint, 2_000_000); }
    synchronized void viewingCache(String fingerprint, JSONObject data) throws Exception { writeBound(file("nuvio-viewing-cache.json"), fingerprint, data, 2_000_000); }

    JSONObject libraryCache(String fingerprint) throws Exception { return readBound(file("nuvio-library-cache.json"), fingerprint, 2_000_000); }
    synchronized void libraryCache(String fingerprint, JSONObject data) throws Exception { writeBound(file("nuvio-library-cache.json"), fingerprint, data, 2_000_000); }

    JSONObject addonsCache(String fingerprint) throws Exception { return readBound(file("nuvio-addons-cache.json"), fingerprint, 256_000); }
    synchronized void addonsCache(String fingerprint, JSONObject data) throws Exception { writeBound(file("nuvio-addons-cache.json"), fingerprint, data, 256_000); }

    synchronized void clear() {
        store.delete(file("nuvio-session.json"));
        store.delete(file("nuvio-resume-cache.json"));
        store.delete(file("nuvio-viewing-cache.json"));
        store.delete(file("nuvio-library-cache.json"));
        store.delete(file("nuvio-addons-cache.json"));
        cleanLegacyFiles();
    }

    void cleanLegacyFiles() {
        String[] legacy = {
                "stremio-session.json",
                "stremio-resume-cache.json",
                "stremio-viewing-cache.json",
                "stremio-feedback-outbox.json"
        };
        File base = dir();
        for (String name : legacy) {
            File f = new File(base, name);
            if (store.exists(f)) store.delete(f);
        }
    }

    private JSONObject readBound(File file, String fingerprint, int limit) throws Exception {
        JSONObject stored = read(file, limit);
        if (!fingerprint.equals(stored.optString("account"))) throw new Exception("Different session");
        return stored;
    }

    private void writeBound(File file, String fingerprint, JSONObject data, int limit) throws Exception {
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
        return Base64.getEncoder().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    private JSONObject read(File file, int limit) throws Exception {
        return new JSONObject(new String(store.read(file, limit), StandardCharsets.UTF_8));
    }

    private void write(File file, JSONObject value, int limit) throws Exception {
        store.write(file, value.toString().getBytes(StandardCharsets.UTF_8), limit);
    }
}
