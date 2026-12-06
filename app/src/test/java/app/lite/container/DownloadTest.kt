package app.lite.container

import android.content.Context
import android.net.Uri
import android.util.Base64
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.Random
import kotlin.concurrent.thread

/**
 * Downloads against real sockets on the host: a small web server stands in for
 * the site and a small HTTP proxy stands in for the profile's forwarder. The
 * point is to see which connections a download makes, and that it makes none
 * when its proxy is unreachable.
 *
 * Saving into Android's shared Downloads folder is not covered here; files go
 * to memory instead.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DownloadTest {

    private class Request(val line: String, val headers: Map<String, String>) {
        val path get() = line.split(' ')[1]
    }

    private fun readHead(input: InputStream): Request? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return null
            buf.write(b)
            val s = buf.toByteArray()
            val n = s.size
            if (n >= 4 && s[n - 4] == '\r'.code.toByte() && s[n - 3] == '\n'.code.toByte() && s[n - 2] == '\r'.code.toByte() && s[n - 1] == '\n'.code.toByte()) break
        }
        val lines = buf.toString("ISO-8859-1").trim().split("\r\n")
        return Request(lines[0], lines.drop(1).associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() })
    }

    /** The site. */
    private inner class Origin {
        val server = ServerSocket(0)
        val port get() = server.localPort
        val requests: MutableList<Request> = Collections.synchronizedList(ArrayList())
        val file = ByteArray(200_000).also { Random(7).nextBytes(it) }

        init {
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val s = try { server.accept() } catch (_: Exception) { break }
                    thread(isDaemon = true) { s.use { serve(it) } }
                }
            }
        }

        private fun serve(s: Socket) {
            val r = readHead(s.getInputStream()) ?: return
            requests.add(r)
            val out = s.getOutputStream()
            fun head(status: String, vararg h: String) = out.write(("HTTP/1.1 $status\r\n" + h.joinToString("") { "$it\r\n" } + "Connection: close\r\n\r\n").toByteArray())
            when (r.path.substringBefore('?')) {
                "/start" -> head("302 Found", "Location: /files/real?x=1", "Set-Cookie: hop=1; Path=/", "Content-Length: 0")
                "/files/real" -> {
                    head("200 OK", "Content-Type: text/plain", "Content-Disposition: attachment; filename=\"daftar proxy.txt\"", "Content-Length: ${file.size}")
                    out.write(file)
                }
                "/export.csv" -> {
                    // No length and no name: the link and the type have to do.
                    head("200 OK", "Content-Type: text/csv")
                    out.write("a,b\n1,2\n".toByteArray())
                }
                "/short" -> {
                    head("200 OK", "Content-Type: application/zip", "Content-Length: 1000")
                    out.write(ByteArray(10))
                }
                "/loop" -> head("302 Found", "Location: /loop", "Content-Length: 0")
                else -> head("404 Not Found", "Content-Length: 0")
            }
            out.flush()
        }
    }

    /** The profile's forwarder: an HTTP proxy that notes every address it is asked for. */
    private inner class Forwarder {
        val server = ServerSocket(0)
        val port get() = server.localPort
        val asked: MutableList<String> = Collections.synchronizedList(ArrayList())

        init {
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val s = try { server.accept() } catch (_: Exception) { break }
                    thread(isDaemon = true) { s.use { relay(it) } }
                }
            }
        }

        private fun relay(client: Socket) {
            val r = readHead(client.getInputStream()) ?: return
            val target = java.net.URL(r.path)
            asked.add(r.path)
            Socket(target.host, target.port).use { up ->
                val head = StringBuilder("GET ${target.file} HTTP/1.1\r\n")
                r.headers.filterKeys { it != "proxy-connection" }.forEach { (k, v) -> head.append("$k: $v\r\n") }
                up.getOutputStream().write(head.append("\r\n").toString().toByteArray())
                up.getInputStream().copyTo(client.getOutputStream())
            }
        }
    }

    private class Jar : CookieEngine {
        val cookies = LinkedHashMap<String, String>()
        val received = ArrayList<String>()
        override fun info(url: String): List<String>? = null
        override fun plain(url: String): String? = synchronized(this) { cookies.entries.joinToString("; ") { "${it.key}=${it.value}" } }
        override fun set(url: String, setCookie: String) = synchronized(this) {
            received.add(setCookie)
            val pair = setCookie.substringBefore(';')
            cookies[pair.substringBefore('=')] = pair.substringAfter('=')
            Unit
        }
        override fun removeAll(done: () -> Unit) = done()
        override fun flush() {}
    }

    private class Saved(val name: String) {
        val bytes = ByteArrayOutputStream()
        var committed = false
        var dropped = false
    }

    private lateinit var ctx: Context
    private lateinit var origin: Origin
    private lateinit var forwarder: Forwarder
    private val saved = ArrayList<Saved>()

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        origin = Origin()
        forwarder = Forwarder()
        Downloads.items.clear()
        Downloads.targets = { _, name ->
            val s = Saved(name)
            saved.add(s)
            DownloadTarget(s.bytes, { s.committed = true; Uri.parse("content://test/${saved.size}") }, { s.dropped = true })
        }
    }

    @After
    fun tearDown() {
        origin.server.close()
        forwarder.server.close()
    }

    private fun url(path: String) = "http://127.0.0.1:${origin.port}$path"

    private fun fetch(path: String, proxyPort: Int, jar: Jar? = null, disposition: String? = null, mime: String? = null): Download {
        val d = Download(1, 1, Downloads.fileName(url(path), disposition, mime))
        Downloads.fetch(ctx, d, url(path), proxyPort, "TestUA/1.0", "https://dashboard.example/list", disposition, mime, jar)
        return d
    }

    @Test
    fun downloadGoesThroughTheProfileProxyWithItsCookies() {
        val jar = Jar().apply { cookies["sid"] = "abc" }
        val d = fetch("/start", forwarder.port, jar)

        assertEquals(Download.State.Done, d.state)
        assertEquals("", d.error)
        // Every request, including the redirect target, was asked of the proxy.
        assertEquals(listOf(url("/start"), url("/files/real?x=1")), forwarder.asked.toList())
        assertEquals(2, origin.requests.size)

        val first = origin.requests[0].headers
        assertEquals("sid=abc", first["cookie"])
        assertEquals("TestUA/1.0", first["user-agent"])
        assertEquals("https://dashboard.example/list", first["referer"])
        // The cookie set by the redirect was stored in the profile and sent on the next hop.
        assertEquals(listOf("hop=1; Path=/"), jar.received)
        assertEquals("sid=abc; hop=1", origin.requests[1].headers["cookie"])

        assertEquals(1, saved.size)
        assertEquals("daftar proxy.txt", saved[0].name)
        assertEquals("daftar proxy.txt", d.name)
        assertArrayEquals(origin.file, saved[0].bytes.toByteArray())
        assertTrue(saved[0].committed)
        assertFalse(saved[0].dropped)
        assertEquals(200_000L, d.done)
        assertEquals(200_000L, d.total)
        assertEquals("content", d.uri!!.scheme)
    }

    @Test
    fun unreachableProxyFailsWithoutContactingTheSiteDirectly() {
        // A port nothing listens on, as when the forwarder has stopped.
        val dead = ServerSocket(0).use { it.localPort }
        val d = fetch("/files/real", dead, Jar().apply { cookies["sid"] = "abc" })

        assertEquals(Download.State.Failed, d.state)
        assertTrue(d.error, d.error.isNotEmpty())
        assertEquals("the site was contacted without the proxy", 0, origin.requests.size)
        assertEquals("a file was created", 0, saved.size)
        assertNull(d.uri)
    }

    @Test
    fun profileWithoutProxyDownloadsDirectly() {
        val d = fetch("/export.csv", -1)
        assertEquals(Download.State.Done, d.state)
        assertEquals(0, forwarder.asked.size)
        assertEquals("export.csv", saved[0].name)
        assertEquals("a,b\n1,2\n", saved[0].bytes.toString("UTF-8"))
        assertEquals(8L, d.done)
    }

    @Test
    fun failedDownloadsLeaveNoFileBehind() {
        val missing = fetch("/nothing-here", forwarder.port)
        assertEquals(Download.State.Failed, missing.state)
        assertEquals("server menjawab 404", missing.error)
        assertEquals(0, saved.size)

        val cut = fetch("/short", forwarder.port)
        assertEquals(Download.State.Failed, cut.state)
        assertEquals(1, saved.size)
        assertTrue("the partial file was kept", saved[0].dropped)
        assertFalse(saved[0].committed)

        val loop = fetch("/loop", forwarder.port)
        assertEquals(Download.State.Failed, loop.state)
        assertEquals("terlalu banyak pengalihan", loop.error)

        val cancelled = Download(9, 1, "x").apply { cancelled = true }
        Downloads.fetch(ctx, cancelled, url("/files/real"), forwarder.port, null, null, null, null, null)
        assertEquals(Download.State.Cancelled, cancelled.state)
    }

    @Test
    fun aRefusedDownloadIsHandedToThePage() {
        fun settle() = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        val bridge = Downloads.Bridge(ctx)
        val body = "kode-1\nkode-2\n".toByteArray()
        // The site answers 404 to the app's own request. The page is asked, and feeds the file in.
        var offered = ""
        val d = Download(1, 1, "github-recovery-codes.txt")
        Downloads.fetch(ctx, d, url("/nothing-here"), 0, null, null, null, null, null, onRefused = { _, token -> offered = token; true })
        settle()
        assertTrue(offered.isNotEmpty())
        assertEquals(Download.State.Running, d.state)
        bridge.begin(offered, "text/plain", body.size.toString(), "lain.apk")
        bridge.chunk(offered, Base64.encodeToString(body, Base64.NO_WRAP))
        bridge.end(offered, "")
        assertEquals(Download.State.Done, d.state)
        assertEquals("github-recovery-codes.txt", saved.single().name)
        assertArrayEquals(body, saved.single().bytes.toByteArray())
        // A page that cannot get it either reports the site's answer.
        var second = ""
        val d2 = Download(2, 1, "x.txt")
        Downloads.fetch(ctx, d2, url("/nothing-here"), 0, null, null, null, null, null, onRefused = { _, token -> second = token; true })
        settle()
        bridge.end(second, "server menjawab 404")
        assertEquals(Download.State.Failed, d2.state)
        assertEquals("server menjawab 404", d2.error)
        // No page to ask (the tab is gone): the download fails as before.
        val d3 = Download(3, 1, "x.txt")
        Downloads.fetch(ctx, d3, url("/nothing-here"), 0, null, null, null, null, null, onRefused = { _, _ -> false })
        settle()
        assertEquals(Download.State.Failed, d3.state)
        assertEquals("server menjawab 404", d3.error)
        // A cancelled one is not offered, and a failure that is not a refusal is not either.
        val d4 = Download(4, 1, "x.txt").apply { cancelled = true }
        Downloads.fetch(ctx, d4, url("/nothing-here"), 0, null, null, null, null, null, onRefused = { _, _ -> throw AssertionError("offered") })
        val d5 = Download(5, 1, "x.txt")
        Downloads.fetch(ctx, d5, url("/short"), 0, null, null, null, null, null, onRefused = { _, _ -> throw AssertionError("offered") })
        settle()
        assertEquals(listOf(Download.State.Cancelled, Download.State.Failed), listOf(d4.state, d5.state))

        // The scripts given to pages, written out for tools/download_js_test.js to run in a JavaScript engine.
        val out = java.io.File("build/js").apply { mkdirs() }
        java.io.File(out, "hook.js").writeText(Downloads.HOOK_JS)
        java.io.File(out, "page.js").writeText(Downloads.pageScript("https://site.example/export", "TOKEN"))
        java.io.File(out, "posted.js").writeText(Downloads.postedScript("https://site.example/export"))
        java.io.File(out, "blob.js").writeText(Downloads.blobScript("blob:https://site.example/1", "TOKEN"))
        assertTrue(Downloads.pageScript("https://a.example/\"+alert(1)+\"", "t").contains("\\\"+alert(1)+\\\""))
    }

    @Test
    fun fileNames() {
        assertEquals("proxies.txt", Downloads.fileName("https://a.example/x", "attachment; filename=\"proxies.txt\"", "text/plain"))
        assertEquals("laporan akhir.pdf", Downloads.fileName("https://a.example/x", "attachment; filename*=UTF-8''laporan%20akhir.pdf; filename=\"fallback.pdf\"", null))
        assertEquals("data.csv", Downloads.fileName("https://a.example/x", "attachment; filename=data.csv", null))
        assertEquals("photo.jpg", Downloads.fileName("https://cdn.example/img/photo.jpg?w=200&h=100", null, "image/jpeg"))
        assertEquals("export.json", Downloads.fileName("https://api.example/v1/export", "", "application/json; charset=utf-8"))
        assertEquals("unduhan.txt", Downloads.fileName("blob:https://a.example/0f3c-22", null, "text/plain"))
        assertEquals("unduhan", Downloads.fileName("https://a.example/", null, null))
        // A name may not escape the download folder or hide itself.
        val escaped = Downloads.fileName("https://a.example/x", "attachment; filename=\"../../etc/passwd\"", null)
        assertFalse(escaped, escaped.contains('/') || escaped.contains('\\') || escaped.startsWith("."))
        assertEquals("a_b_c.txt", Downloads.clean("a:b|c.txt"))
        val long = Downloads.clean("x".repeat(300) + ".tar")
        assertEquals(120, long.length)
        assertTrue(long.endsWith(".tar"))
        assertEquals("1,5 MB", Downloads.size(1572864))
        assertEquals("512 B", Downloads.size(512))
    }

    @Test
    fun dataLinksAreDecoded() {
        val text = "ip,port\n1.2.3.4,8080\n"
        val b64 = Downloads.saveData(ctx, 1, "data:text/csv;base64," + Base64.encodeToString(text.toByteArray(), Base64.NO_WRAP), null)
        assertEquals(Download.State.Done, b64.state)
        assertEquals("unduhan.csv", saved[0].name)
        assertEquals(text, saved[0].bytes.toString("UTF-8"))

        val plain = Downloads.saveData(ctx, 1, "data:text/plain,a%20b+c%0A", "catatan.txt")
        assertEquals(Download.State.Done, plain.state)
        assertEquals("catatan.txt", saved[1].name)
        assertEquals("a b+c\n", saved[1].bytes.toString("UTF-8"))

        val bad = Downloads.saveData(ctx, 1, "data:nothing", null)
        assertEquals(Download.State.Failed, bad.state)
        assertEquals(2, saved.size)
    }

    @Test
    fun pageFedDownloadNeedsTheSecretToken() {
        val bridge = Downloads.Bridge(ctx)
        val payload = ByteArray(1_000_000).also { Random(3).nextBytes(it) }
        fun piece(from: Int, to: Int) = Base64.encodeToString(payload.copyOfRange(from, to), Base64.NO_WRAP)

        // A page that guesses cannot create or write a file.
        bridge.begin("guess", "text/plain", "10", "evil.txt")
        bridge.chunk("guess", piece(0, 10))
        bridge.end("guess", "")
        assertEquals(0, saved.size)

        // The name is the one the user was asked about; one the page sends afterwards is not used.
        val (token, d) = Downloads.expect(1, "proxies.txt")
        bridge.begin(token, "text/plain", payload.size.toString(), "Pembaruan.apk")
        bridge.chunk("guess", piece(0, 10))
        var at = 0
        while (at < payload.size) {
            val next = minOf(at + 393216, payload.size)
            bridge.chunk(token, piece(at, next))
            at = next
        }
        assertEquals(Download.State.Running, d.state)
        bridge.end(token, "")
        assertEquals(Download.State.Done, d.state)
        assertEquals("proxies.txt", saved[0].name)
        assertArrayEquals(payload, saved[0].bytes.toByteArray())
        assertTrue(saved[0].committed)

        // The token is single-use.
        bridge.chunk(token, piece(0, 10))
        assertEquals(payload.size, saved[0].bytes.size())

        // A page that reports an error leaves no file; a nameless blob gets its extension from its type.
        val (t2, d2) = Downloads.expect(1, "unduhan")
        bridge.begin(t2, "application/json", "4", "")
        bridge.chunk(t2, piece(0, 4))
        bridge.end(t2, "TypeError: Failed to fetch")
        assertEquals(Download.State.Failed, d2.state)
        assertEquals("unduhan.json", saved[1].name)
        assertTrue(saved[1].dropped)

        // Cancelling a page-fed download drops it at once.
        val (t3, d3) = Downloads.expect(1, "unduhan")
        bridge.begin(t3, "", "100", "a.bin")
        Downloads.cancel(d3)
        assertEquals(Download.State.Cancelled, d3.state)
        assertTrue(saved[2].dropped)
        bridge.chunk(t3, piece(0, 10))
        assertEquals(0, saved[2].bytes.size())

        // A page that sends more than the size it stated is cut off, and the file is dropped.
        val (t4, d4) = Downloads.expect(1, "kecil.bin")
        bridge.begin(t4, "", "4", "")
        bridge.chunk(t4, piece(0, 4))
        assertEquals(Download.State.Running, d4.state)
        bridge.chunk(t4, piece(4, 5))
        assertEquals(Download.State.Failed, d4.state)
        assertTrue(saved[3].dropped)
        assertTrue(Downloads.blobNameScript("blob:x\"+alert(1)+\"").contains("\\\"+alert(1)+\\\""))
        // The script handed to the page carries the link and token as quoted strings.
        val js = Downloads.blobScript("blob:https://a.example/1\"+alert(1)+\"", token)
        assertTrue(js, js.contains("\\\"+alert(1)+\\\""))
        assertFalse("the link can break out of its string", js.contains("1\"+alert(1)"))
        assertTrue(js.contains("window.${Downloads.BRIDGE}"))
    }
}
