package io.github.maxhayim.tvhub

import io.github.maxhayim.tvhub.data.Http
import io.github.maxhayim.tvhub.data.Repository
import io.github.maxhayim.tvhub.model.RawChannel
import io.github.maxhayim.tvhub.model.SourceConfig
import io.github.maxhayim.tvhub.model.SourceType
import io.github.maxhayim.tvhub.parse.ChannelMerger
import io.github.maxhayim.tvhub.source.HdHomeRun
import io.github.maxhayim.tvhub.source.Providers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class HttpSecurityTest {
    private data class Req(val path: String, val headers: Map<String, String>)
    private data class Resp(val status: Int, val body: String = "", val headers: Map<String, String> = emptyMap())

    private class TestHttpServer(private val handler: (Req) -> Resp) {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        private val running = AtomicBoolean(true)
        val port: Int get() = socket.localPort

        private val thread = Thread {
            while (running.get()) {
                val client = try { socket.accept() } catch (_: Exception) { break }
                try {
                    client.soTimeout = 5000
                    val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.ISO_8859_1))
                    val reqLine = reader.readLine() ?: continue
                    val path = reqLine.split(' ').getOrNull(1) ?: "/"
                    val headers = HashMap<String, String>()
                    while (true) {
                        val line = reader.readLine()
                        if (line.isNullOrEmpty()) break
                        val idx = line.indexOf(':')
                        if (idx > 0) {
                            headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                        }
                    }
                    val resp = handler(Req(path, headers))
                    val bodyBytes = resp.body.toByteArray(Charsets.UTF_8)
                    val sb = StringBuilder()
                    sb.append("HTTP/1.1 ").append(resp.status).append(" OK\r\n")
                    sb.append("Content-Length: ").append(bodyBytes.size).append("\r\n")
                    sb.append("Connection: close\r\n")
                    resp.headers.forEach { (k, v) -> sb.append(k).append(": ").append(v).append("\r\n") }
                    sb.append("\r\n")
                    val out = client.getOutputStream()
                    out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
                    out.write(bodyBytes)
                    out.flush()
                } catch (_: Exception) {
                } finally {
                    runCatching { client.close() }
                }
            }
        }.apply { isDaemon = true; start() }

        fun stop() {
            running.set(false)
            runCatching { socket.close() }
            thread.join(1000)
        }
    }

    private val servers = ArrayList<TestHttpServer>()

    @After
    fun tearDown() {
        Http.resolveHost = { InetAddress.getAllByName(it) }
        Http.connectionFactory = { it.openConnection() as HttpURLConnection }
        servers.forEach { it.stop() }
        servers.clear()
    }

    private fun startServer(handler: (Req) -> Resp): TestHttpServer =
        TestHttpServer(handler).also { servers += it }

    private fun assertHttpError(block: () -> Unit): Http.HttpError {
        try {
            block()
            fail("Expected Http.HttpError to be thrown")
        } catch (e: Http.HttpError) {
            return e
        }
        throw AssertionError("Unreachable")
    }

    @Test
    fun blocksLoopbackLinkLocalUnspecifiedAndMulticastTargets() {
        val targetHits = AtomicInteger(0)
        val target = startServer {
            targetHits.incrementAndGet()
            Resp(200, "canary")
        }
        val targetPort = target.port

        val blockedUrls = listOf(
            "http://127.0.0.1:$targetPort/epg-ssrf-canary.xml",
            "http://127.0.0.1:$targetPort/logo-ssrf-canary.png",
            "http://[::1]:$targetPort/canary",
            "http://169.254.169.254/latest/meta-data/",
            "http://0.0.0.0:$targetPort/canary",
            "http://[::]:$targetPort/canary",
            "http://224.0.0.1/canary",
        )
        for (u in blockedUrls) {
            assertHttpError { Http.open(u, 65536) }
        }
        assertEquals(0, targetHits.get())
    }

    @Test
    fun blocksLoopbackM3uRedirectAndHdHomeRunCanaries() {
        val targetHits = AtomicInteger(0)
        val target = startServer {
            targetHits.incrementAndGet()
            Resp(200, "canary")
        }
        val targetPort = target.port

        val m3uCfg = SourceConfig(id = 1, type = SourceType.M3U, name = "Canary", url = "http://127.0.0.1:$targetPort/list.m3u")
        assertHttpError { Providers.forType(SourceType.M3U).load(m3uCfg) }

        val headers = mapOf("X-Test-Token" to "inert-canary-token")
        assertHttpError { Http.open("http://127.0.0.1:$targetPort/redirect-to-internal", 65536, headers) }

        val hdhCfg = SourceConfig(id = 2, type = SourceType.HDHOMERUN, name = "Rogue", url = "127.0.0.1:$targetPort")
        assertHttpError { HdHomeRun.load(hdhCfg) }

        assertEquals(0, targetHits.get())
    }

    @Test
    fun rejectsHttpsToHttpDowngradeRedirect() {
        val downgradedRequested = AtomicInteger(0)
        Http.resolveHost = { arrayOf(InetAddress.getByName("93.184.216.34")) }
        Http.connectionFactory = { url ->
            if (url.protocol == "http") {
                downgradedRequested.incrementAndGet()
            }
            object : HttpURLConnection(url) {
                override fun connect() = Unit
                override fun disconnect() = Unit
                override fun usingProxy() = false
                override fun getResponseCode() = 302
                override fun getHeaderField(name: String?): String? =
                    if (name.equals("Location", ignoreCase = true)) "http://secure.example/downgraded" else null
                override fun getInputStream(): InputStream = ByteArrayInputStream(ByteArray(0))
            }
        }

        val err = assertHttpError { Http.open("https://secure.example/start", 65536) }
        assertTrue(err.message!!.contains("HTTPS", ignoreCase = true))
        assertEquals(0, downgradedRequested.get())
    }

    @Test
    fun stripsCustomHeadersOnCrossOriginRedirectsAndPreservesOnSameOrigin() {
        val originAuth = AtomicReference<String?>()
        val destAuth = AtomicReference<String?>()
        val destCookie = AtomicReference<String?>()
        val destToken = AtomicReference<String?>()

        val otherServer = startServer { req ->
            destAuth.set(req.headers["authorization"])
            destCookie.set(req.headers["cookie"])
            destToken.set(req.headers["x-test-token"])
            Resp(200, "ok-other")
        }
        val originServer = startServer { req ->
            when (req.path) {
                "/redirect-host" -> {
                    originAuth.set(req.headers["authorization"])
                    Resp(302, headers = mapOf("Location" to "http://other.example:${otherServer.port}/dest"))
                }
                "/redirect-port" -> Resp(302, headers = mapOf("Location" to "http://origin.example:${otherServer.port}/dest"))
                "/redirect-same" -> Resp(302, headers = mapOf("Location" to "/same-dest"))
                "/same-dest" -> {
                    destToken.set(req.headers["x-test-token"])
                    Resp(200, "ok-same")
                }
                else -> Resp(404)
            }
        }

        val hostToIp = mapOf(
            "origin.example" to InetAddress.getByName("93.184.216.34"),
            "other.example" to InetAddress.getByName("93.184.216.35"),
        )
        Http.resolveHost = { host -> arrayOf(hostToIp[host] ?: InetAddress.getByName(host)) }
        Http.connectionFactory = { url ->
            URL("http", "127.0.0.1", url.port, url.file).openConnection() as HttpURLConnection
        }

        val headers = mapOf(
            "Authorization" to "Bearer secret",
            "Cookie" to "sid=123",
            "X-Test-Token" to "inert-canary-token",
        )

        // Cross-host redirect strips all caller-supplied headers.
        val body1 = Http.open("http://origin.example:${originServer.port}/redirect-host", 65536, headers)
            .use { it.readBytes().toString(Charsets.UTF_8) }
        assertEquals("ok-other", body1)
        assertEquals("Bearer secret", originAuth.get())
        assertNull(destAuth.get())
        assertNull(destCookie.get())
        assertNull(destToken.get())

        // Cross-port redirect also strips all caller-supplied headers.
        val body2 = Http.open("http://origin.example:${originServer.port}/redirect-port", 65536, headers)
            .use { it.readBytes().toString(Charsets.UTF_8) }
        assertEquals("ok-other", body2)
        assertNull(destAuth.get())
        assertNull(destCookie.get())
        assertNull(destToken.get())

        // Same-origin redirect preserves caller-supplied headers.
        val body3 = Http.open("http://origin.example:${originServer.port}/redirect-same", 65536, headers)
            .use { it.readBytes().toString(Charsets.UTF_8) }
        assertEquals("ok-same", body3)
        assertEquals("inert-canary-token", destToken.get())
    }

    @Test
    fun blocksPublicOriginRedirectToPrivateRfc1918AndUlaWhileAllowingLanToLan() {
        val privateHits = AtomicInteger(0)
        val privateServer = startServer {
            privateHits.incrementAndGet()
            Resp(200, "lan-ok")
        }
        val originServer = startServer { req ->
            when (req.path) {
                "/to-rfc1918" -> Resp(302, headers = mapOf("Location" to "http://nas.lan:${privateServer.port}/lan"))
                "/to-ula" -> Resp(302, headers = mapOf("Location" to "http://[fd00::1]:${privateServer.port}/lan"))
                else -> Resp(404)
            }
        }

        val hostToIp = mapOf(
            "public.example" to InetAddress.getByName("93.184.216.34"),
            "nas.lan" to InetAddress.getByName("192.168.1.10"),
            "dispatcharr.lan" to InetAddress.getByName("192.168.1.20"),
        )
        Http.resolveHost = { host -> arrayOf(hostToIp[host] ?: InetAddress.getByName(host)) }
        Http.connectionFactory = { url ->
            URL("http", "127.0.0.1", url.port, url.file).openConnection() as HttpURLConnection
        }

        // Public -> RFC 1918 redirect blocked.
        assertHttpError { Http.open("http://public.example:${originServer.port}/to-rfc1918", 65536) }
        // Public -> IPv6 ULA redirect blocked.
        assertHttpError { Http.open("http://public.example:${originServer.port}/to-ula", 65536) }
        assertEquals(0, privateHits.get())

        // Explicit LAN -> LAN redirect succeeds.
        val lanBody = Http.open("http://dispatcharr.lan:${originServer.port}/to-rfc1918", 65536)
            .use { it.readBytes().toString(Charsets.UTF_8) }
        assertEquals("lan-ok", lanBody)
        assertEquals(1, privateHits.get())
    }

    @Test
    fun publicM3uPlaylistCannotFetchPrivateOrLoopbackEpgOrLogos() {
        val targetHits = AtomicInteger(0)
        val target = startServer {
            targetHits.incrementAndGet()
            Resp(200, "canary")
        }
        val targetPort = target.port

        val playlist = """
            #EXTM3U x-tvg-url="http://192.168.1.10:$targetPort/epg.xml,http://127.0.0.1:$targetPort/epg-ssrf-canary.xml"
            #EXTINF:-1 tvg-id="c1" tvg-logo="http://192.168.1.10:$targetPort/logo.png",Private Logo
            http://public.example/stream1.m3u8
            #EXTINF:-1 tvg-id="c2" tvg-logo="http://127.0.0.1:$targetPort/logo-ssrf-canary.png",Loopback Logo
            http://public.example/stream2.m3u8
        """.trimIndent()

        val originServer = startServer { Resp(200, playlist) }

        val hostToIp = mapOf(
            "public.example" to InetAddress.getByName("93.184.216.34"),
            "nas.lan" to InetAddress.getByName("192.168.1.10"),
        )
        Http.resolveHost = { host -> arrayOf(hostToIp[host] ?: InetAddress.getByName(host)) }
        Http.connectionFactory = { url ->
            URL("http", "127.0.0.1", url.port, url.file).openConnection() as HttpURLConnection
        }

        val publicCfg = SourceConfig(
            id = 10,
            type = SourceType.M3U,
            name = "Public IPTV",
            url = "http://public.example:${originServer.port}/list.m3u",
        )
        val res = Providers.forType(SourceType.M3U).load(publicCfg)
        assertEquals(2, res.epgUrls.size)
        assertEquals(2, res.channels.size)

        // Derived x-tvg-url from a public M3U source must have allowPrivate = false and be blocked.
        for (epgUrl in res.epgUrls) {
            val allowPrivate = Repository.allowPrivateForEpg(publicCfg, epgUrl)
            assertFalse("Public M3U derived EPG must not allow private targets: $epgUrl", allowPrivate)
            assertHttpError { Http.open(epgUrl, 65536, allowPrivate = allowPrivate) }
        }

        // Derived tvg-logo from a public M3U source has allowPrivateLogo = false and is blocked.
        val merged = ChannelMerger.merge(res.channels, mergeDuplicates = false)
        for (ch in merged) {
            assertFalse(ch.allowPrivateLogo)
            assertHttpError { Http.open(ch.logo!!, 65536, allowPrivate = ch.allowPrivateLogo) }
        }
        assertEquals(0, targetHits.get())

        // Contrast: a LAN M3U source allows private EPG/logos, and an explicit XMLTV/epgUrl allows private EPG.
        val lanCfg = SourceConfig(id = 11, type = SourceType.M3U, name = "LAN", url = "http://nas.lan:8000/list.m3u")
        assertTrue(Repository.allowPrivateForEpg(lanCfg, "http://192.168.1.10:8000/guide.xml"))
        val explicitEpgCfg = publicCfg.copy(epgUrl = "http://192.168.1.10:8000/my-epg.xml")
        assertTrue(Repository.allowPrivateForEpg(explicitEpgCfg, "http://192.168.1.10:8000/my-epg.xml"))
        val lanMerged = ChannelMerger.merge(
            listOf(RawChannel(11, "LAN", "Ch1", logo = "http://192.168.1.10/l.png", url = "http://192.168.1.10/s", allowPrivateLogo = true)),
            mergeDuplicates = false,
        )
        assertTrue(lanMerged.single().allowPrivateLogo)
    }

    @Test
    fun hdHomeRunRejectsUnpinnedLineupUrlAndAllowsSameOrigin() {
        val targetHits = AtomicInteger(0)
        val targetServer = startServer {
            targetHits.incrementAndGet()
            Resp(200, """[{"GuideNumber":"1.1","GuideName":"Canary","URL":"http://192.168.1.50/v1"}]""")
        }
        val targetPort = targetServer.port

        val lineupUrlResponse = AtomicReference("")
        val tunerServer = startServer { req ->
            when (req.path) {
                "/discover.json" -> {
                    val url = lineupUrlResponse.get()
                    val json = if (url.isEmpty()) """{"FriendlyName":"Tuner"}"""
                    else """{"FriendlyName":"Tuner","LineupURL":"$url"}"""
                    Resp(200, json)
                }
                "/lineup.json" -> Resp(200, """[{"GuideNumber":"2.1","GuideName":"KABC","URL":"http://192.168.1.50:5004/auto/v2.1"}]""")
                else -> Resp(404)
            }
        }
        val tunerPort = tunerServer.port

        val hostToIp = mapOf(
            "tuner.lan" to InetAddress.getByName("192.168.1.50"),
            "rogue.lan" to InetAddress.getByName("192.168.1.99"),
        )
        Http.resolveHost = { host -> arrayOf(hostToIp[host] ?: InetAddress.getByName(host)) }
        Http.connectionFactory = { url ->
            URL("http", "127.0.0.1", url.port, url.file).openConnection() as HttpURLConnection
        }

        val cfg = SourceConfig(id = 3, type = SourceType.HDHOMERUN, name = "Antenna", url = "tuner.lan:$tunerPort")

        // 1. Different host -> rejected with zero hits on targetServer.
        lineupUrlResponse.set("http://rogue.lan:$targetPort/lineup-ssrf-canary.json")
        assertHttpError { HdHomeRun.load(cfg) }

        // 2. Same host, different port -> rejected with zero hits on targetServer.
        lineupUrlResponse.set("http://tuner.lan:$targetPort/lineup-ssrf-canary.json")
        assertHttpError { HdHomeRun.load(cfg) }

        // 3. Wrong scheme (https) -> rejected with zero hits on targetServer.
        lineupUrlResponse.set("https://tuner.lan:$tunerPort/lineup.json")
        assertHttpError { HdHomeRun.load(cfg) }

        assertEquals(0, targetHits.get())

        // 4. Matching scheme, host, and port -> allowed.
        lineupUrlResponse.set("http://tuner.lan:$tunerPort/lineup.json")
        val ok = HdHomeRun.load(cfg)
        assertEquals(listOf("KABC"), ok.channels.map { it.name })

        // 5. Missing LineupURL -> falls back to http://$host/lineup.json.
        lineupUrlResponse.set("")
        val fallback = HdHomeRun.load(cfg)
        assertEquals(listOf("KABC"), fallback.channels.map { it.name })
    }
}
