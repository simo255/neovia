package io.github.nickld.frigateglance;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

public class FrigateApiTest {
    private static final String CONFIG = "{\"cameras\":{"
            + "\"driveway\":{\"detect\":{\"width\":1280,\"height\":720},\"live\":{\"streams\":{\"Main\":\"driveway_1\"}}},"
            + "\"shop\":{\"detect\":{\"width\":640,\"height\":480}}}}";

    private TinyHttp server;

    @After
    public void stop() throws IOException {
        if (server != null) server.close();
    }

    private static TinyHttp.Response loginOk(String token) {
        TinyHttp.Response r = new TinyHttp.Response(200, "{}");
        r.headers.put("Set-Cookie", "frigate_token=" + token + "; Path=/");
        return r;
    }

    @Test
    public void tokenFromSetCookie() {
        assertEquals("abc.def",
                FrigateApi.tokenFromSetCookie(List.of("other=1", "frigate_token=abc.def; Path=/; HttpOnly")));
        assertNull(FrigateApi.tokenFromSetCookie(List.of("other=1")));
    }

    @Test
    public void detectSizesFromConfig() throws Exception {
        assertArrayEquals(new int[] {1280, 720}, FrigateApi.detectSizes(new JSONObject(CONFIG)).get("driveway"));
        assertArrayEquals(new int[] {640, 480}, FrigateApi.detectSizes(new JSONObject(CONFIG)).get("shop"));
    }

    @Test
    public void liveStreamFromConfigOrCameraName() throws Exception {
        assertEquals("driveway_1", FrigateApi.liveStreams(new JSONObject(CONFIG)).get("driveway"));
        assertEquals("shop", FrigateApi.liveStreams(new JSONObject(CONFIG)).get("shop"));
    }

    @Test
    public void reLoginOnceOn401() throws Exception {
        AtomicInteger logins = new AtomicInteger();
        AtomicInteger configCalls = new AtomicInteger();
        server = new TinyHttp()
                .on("/api/login", r -> loginOk("t" + logins.incrementAndGet()))
                .on("/api/config", r -> {
                    configCalls.incrementAndGet();
                    // The first token counts as expired: Frigate answers 401 until the second login.
                    String cookie = r.headers.get("cookie");
                    return cookie != null && cookie.contains("frigate_token=t2")
                            ? new TinyHttp.Response(200, CONFIG) : new TinyHttp.Response(401, "");
                })
                .start();
        FrigateApi api = new FrigateApi(server.url(), "viewer", "pw", "", pin -> {});
        assertTrue(api.config().has("cameras"));
        assertEquals(2, logins.get());
        assertEquals(2, configCalls.get());
    }

    @Test
    public void givesUpAfterSecond401() throws Exception {
        AtomicInteger logins = new AtomicInteger();
        server = new TinyHttp()
                .on("/api/login", r -> loginOk("x" + logins.incrementAndGet()))
                .on("/api/config", r -> new TinyHttp.Response(401, ""))
                .start();
        FrigateApi api = new FrigateApi(server.url(), "viewer", "pw", "", pin -> {});
        try {
            api.config();
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("401"));
        }
        assertEquals(2, logins.get());
    }

    @Test
    public void badPasswordIsNamed() throws Exception {
        server = new TinyHttp().on("/api/login", r -> new TinyHttp.Response(401, "")).start();
        FrigateApi api = new FrigateApi(server.url(), "viewer", "bad", "", pin -> {});
        try {
            api.config();
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("username or password"));
        }
    }

    @Test
    public void noLoginWithoutUser() throws Exception {
        AtomicInteger logins = new AtomicInteger();
        String[] query = new String[1];
        server = new TinyHttp()
                .on("/api/login", r -> { logins.incrementAndGet(); return new TinyHttp.Response(200, "{}"); })
                .on("/api/frontdoooor/latest.jpg", r -> { query[0] = r.query; return new TinyHttp.Response(200, "JPEG"); })
                .start();
        FrigateApi api = new FrigateApi(server.url(), "", "", "", pin -> {});
        assertEquals("JPEG", new String(api.latestJpeg("frontdoooor", 360), StandardCharsets.UTF_8));
        assertEquals("h=360", query[0]);
        assertEquals(0, logins.get());
    }

    @Test
    public void readAllAllowsExactLimitAndRejectsOneByteOver() throws Exception {
        byte[] exact = new byte[1024];
        assertEquals(1024, FrigateApi.readAll(new ByteArrayInputStream(exact), 1024).length);
        try {
            FrigateApi.readAll(new ByteArrayInputStream(new byte[1025]), 1024);
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("exceeded"));
        }
    }

    @Test
    public void rejectsOversizedContentLengthSnapshot() throws Exception {
        long seventyMiB = 70L * 1024 * 1024;
        try (ServerSocket raw = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Thread responder = new Thread(() -> {
                try (Socket s = raw.accept()) {
                    drainRequestHeaders(s);
                    OutputStream out = s.getOutputStream();
                    String header = "HTTP/1.1 200 OK\r\nContent-Length: " + seventyMiB + "\r\nConnection: close\r\n\r\n";
                    out.write(header.getBytes(StandardCharsets.ISO_8859_1));
                    out.flush();
                } catch (IOException ignored) {
                    // client disconnected after rejecting Content-Length
                }
            }, "test-http-cl");
            responder.setDaemon(true);
            responder.start();

            FrigateApi api = new FrigateApi("http://127.0.0.1:" + raw.getLocalPort(), "", "", "", pin -> {});
            try {
                api.latestJpeg("cam", 360);
                fail("expected IOException");
            } catch (IOException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("too large"));
            }
            responder.join(2000);
        }
    }

    @Test
    public void rejectsOversizedStreamingSnapshotWithoutContentLength() throws Exception {
        long seventyMiB = 70L * 1024 * 1024;
        try (ServerSocket raw = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Thread responder = new Thread(() -> {
                try (Socket s = raw.accept()) {
                    drainRequestHeaders(s);
                    OutputStream out = s.getOutputStream();
                    out.write("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                    byte[] chunk = new byte[64 * 1024];
                    for (long sent = 0; sent < seventyMiB; sent += chunk.length) {
                        out.write(chunk);
                    }
                    out.flush();
                } catch (IOException ignored) {
                    // expected once client closes connection after hitting MAX_SNAPSHOT_BYTES
                }
            }, "test-http-stream");
            responder.setDaemon(true);
            responder.start();

            FrigateApi api = new FrigateApi("http://127.0.0.1:" + raw.getLocalPort(), "", "", "", pin -> {});
            try {
                api.latestJpeg("cam", 360);
                fail("expected IOException");
            } catch (IOException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("exceeded"));
            }
            responder.join(2000);
        }
    }

    @Test
    public void rejectsOversizedConfigResponse() throws Exception {
        long overConfigLimit = FrigateApi.MAX_CONFIG_BYTES + 65536L;
        try (ServerSocket raw = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Thread responder = new Thread(() -> {
                try (Socket s = raw.accept()) {
                    drainRequestHeaders(s);
                    OutputStream out = s.getOutputStream();
                    out.write("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                    byte[] chunk = new byte[64 * 1024];
                    for (long sent = 0; sent < overConfigLimit; sent += chunk.length) {
                        out.write(chunk);
                    }
                    out.flush();
                } catch (IOException ignored) {
                    // expected once client closes connection after hitting MAX_CONFIG_BYTES
                }
            }, "test-http-config");
            responder.setDaemon(true);
            responder.start();

            FrigateApi api = new FrigateApi("http://127.0.0.1:" + raw.getLocalPort(), "", "", "", pin -> {});
            try {
                api.config();
                fail("expected IOException");
            } catch (IOException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("exceeded"));
            }
            responder.join(2000);
        }
    }

    private static void drainRequestHeaders(Socket s) throws IOException {
        BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.ISO_8859_1));
        String line;
        while ((line = in.readLine()) != null && !line.isEmpty()) {
            // consume request headers
        }
    }
}
