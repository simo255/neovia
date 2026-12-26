package com.gathin.tvhome;

import org.junit.Test;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class CatalogEndpointTest {
    @Test public void officialPublicCatalogAndItsRedirectAreAllowed() {
        assertTrue(CatalogEndpoint.publicCinemeta(URI.create("https://v3-cinemeta.strem.io/catalog/movie/top.json")));
        assertTrue(CatalogEndpoint.publicCinemeta(URI.create("https://cinemeta-catalogs.strem.io/top/catalog/series/top.json")));
    }

    @Test public void privateAndUntrustedRedirectTargetsAreRejected() {
        for (String address : new String[]{"https://www.strem.io/trakt/addon/private/", "https://example.test/catalog.json",
                "https://cinemeta-catalogs.strem.io.evil.test/", "http://cinemeta-catalogs.strem.io/",
                "https://user@cinemeta-catalogs.strem.io/", "https://cinemeta-catalogs.strem.io:443/",
                "https://cinemeta-catalogs.strem.io/?token=private", "https://cinemeta-catalogs.strem.io/#private"}) {
            assertFalse(address, CatalogEndpoint.publicCinemeta(URI.create(address)));
        }
    }

    @Test public void officialPosterAndItsLiveServiceRedirectAreAllowed() {
        assertTrue(CatalogEndpoint.publicPoster(URI.create("https://images.metahub.space/poster/small/tt123/img")));
        assertTrue(CatalogEndpoint.publicPoster(URI.create("https://live.metahub.space/poster/small/tt123/img")));
        assertFalse(CatalogEndpoint.publicCinemeta(URI.create("https://live.metahub.space/poster/small/tt123/img")));
    }

    @Test public void artworkRedirectsCannotReachPrivateCatalogsOrUntrustedHosts() {
        for (String address : new String[]{"https://www.strem.io/trakt/addon/private/", "https://v3-cinemeta.strem.io/",
                "https://live.metahub.space.evil.test/", "http://live.metahub.space/", "https://user@live.metahub.space/",
                "https://live.metahub.space:443/", "https://live.metahub.space/?token=private", "https://live.metahub.space/#private"}) {
            assertFalse(address, CatalogEndpoint.publicPoster(URI.create(address)));
        }
    }

    @Test public void addonHttpsAllowsPublicHostsAndStandardPort443() {
        for (String address : new String[]{
                "https://example.com/addon/manifest.json",
                "https://example.com:443/addon/manifest.json",
                "https://cdn.example.org/poster.jpg?w=300",
                "https://93.184.216.34/manifest.json",
                "https://1.1.1.1:443/manifest.json",
                "https://[2606:4700:4700::1111]/manifest.json"}) {
            assertTrue(address, CatalogEndpoint.addonHttps(URI.create(address)));
        }
    }

    @Test public void addonHttpsRejectsNonPublicAddressesAndNon443Ports() {
        for (String address : new String[]{
                "https://127.0.0.1:8443/manifest.json",
                "https://127.0.0.1/manifest.json",
                "https://[::1]:8443/manifest.json",
                "https://[::1]/manifest.json",
                "https://169.254.169.254/latest/meta-data/",
                "https://192.168.1.1:8443/manifest.json",
                "https://192.168.1.1/manifest.json",
                "https://10.0.0.1/manifest.json",
                "https://172.16.0.1/manifest.json",
                "https://100.64.0.1/manifest.json",
                "https://0.0.0.0/manifest.json",
                "https://0.1.2.3/manifest.json",
                "https://224.0.0.1/manifest.json",
                "https://255.255.255.255/manifest.json",
                "https://[fc00::1]/manifest.json",
                "https://[fd12:3456:789a::1]/manifest.json",
                "https://[fe80::1]/manifest.json",
                "https://[ff02::1]/manifest.json",
                "https://[::ffff:127.0.0.1]/manifest.json",
                "https://[::ffff:192.168.1.1]/manifest.json",
                "https://example.com:8443/manifest.json",
                "https://localhost/manifest.json",
                "https://api.localhost/manifest.json",
                "https://printer.local/manifest.json",
                "https://metadata.internal/manifest.json",
                "https://2130706433/manifest.json",
                "https://127.1/manifest.json",
                "https://0177.0.0.1/manifest.json",
                "https://0x7f000001/manifest.json",
                "http://example.com/manifest.json",
                "https://user@example.com/manifest.json",
                "https://example.com/manifest.json#frag"}) {
            assertFalse(address, CatalogEndpoint.addonHttps(URI.create(address)));
        }
    }

    @Test public void publicAddonHttpsValidatesEveryResolvedAddressAndRedirectTarget() throws Exception {
        URI publicAddon = URI.create("https://addon.example/manifest.json");
        InetAddress publicV4 = InetAddress.getByAddress(new byte[]{93, (byte) 184, (byte) 216, 34});
        InetAddress publicV6 = InetAddress.getByName("2606:4700:4700::1111");
        assertTrue(CatalogEndpoint.publicAddonHttps(publicAddon, host -> new InetAddress[]{publicV4, publicV6}));

        String[] nonPublicIps = {"127.0.0.1", "::1", "169.254.169.254", "10.0.0.1", "172.16.0.1",
                "192.168.1.1", "100.64.0.1", "0.0.0.0", "224.0.0.1", "fc00::1", "fd00::1", "fe80::1", "ff02::1"};
        for (String ip : nonPublicIps) {
            InetAddress bad = InetAddress.getByName(ip);
            assertFalse("Single non-public IP " + ip, CatalogEndpoint.publicAddonHttps(publicAddon, host -> new InetAddress[]{bad}));
            assertFalse("Multi-homed with " + ip, CatalogEndpoint.publicAddonHttps(publicAddon, host -> new InetAddress[]{publicV4, bad}));
        }

        assertFalse(CatalogEndpoint.publicAddonHttps(publicAddon, host -> { throw new UnknownHostException(host); }));

        for (String redirectLocation : new String[]{
                "https://127.0.0.1:8443/secret",
                "https://[::1]:8443/secret",
                "https://169.254.169.254/latest/meta-data/",
                "https://192.168.1.1/secret",
                "https://addon.example:8443/secret",
                "http://addon.example/secret"}) {
            URI resolved = publicAddon.resolve(redirectLocation);
            assertFalse(redirectLocation, CatalogEndpoint.publicAddonHttps(resolved, host -> new InetAddress[]{publicV4}));
        }
    }

    @Test public void addonJsonAndPosterDownloadRejectLoopbackWithoutConnecting() throws Exception {
        AtomicInteger hits = new AtomicInteger();
        try (ServerSocket listener = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            int port = listener.getLocalPort();
            Thread acceptThread = new Thread(() -> {
                while (!listener.isClosed()) {
                    try {
                        listener.accept().close();
                        hits.incrementAndGet();
                    } catch (Exception ignored) {
                        break;
                    }
                }
            });
            acceptThread.setDaemon(true);
            acceptThread.start();

            try {
                NuvioApi.addonJson("https://127.0.0.1:" + port + "/manifest.json", 65536);
                fail("Expected NuvioApi.Failure for loopback addon URL");
            } catch (NuvioApi.Failure expected) {
                assertEquals(-1, expected.code);
            }

            Method download = RecommendationRepository.class.getDeclaredMethod("download", String.class, int.class, int.class);
            download.setAccessible(true);
            try {
                download.invoke(null, "https://127.0.0.1:" + port + "/internal-canary", 65536, 0);
                fail("Expected exception for loopback poster download");
            } catch (InvocationTargetException expected) {
                assertNotNull(expected.getCause());
            }

            assertEquals("Loopback listener must receive zero connections", 0, hits.get());
        }
    }
}
