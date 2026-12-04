package app.lite.container

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * End-to-end cookie flow on the host: sites set cookies in a stand-in for
 * WebView's cookie store, the app's own retrieval code ([CookieStore]) reads
 * them back the way it does on a device, and the cookie screen exports them.
 * The export of the open site is compared with a Cookie-Editor JSON fixture.
 *
 * The stand-in follows Chromium for the rules that matter here: domain and
 * path matching, host-only vs domain cookies, the `__Host-` / `__Secure-`
 * prefixes, `SameSite=None` needing `Secure`, deletion by expiry, and the line
 * format of `getCookieInfo` (CanonicalCookie::BuildCookieAttributesLine).
 * It is not WebView itself; behaviour on a real device is a separate check.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-420dpi")
class CookieFlowTest {

    private class Stored(
        val name: String, val value: String, val domain: String, val path: String,
        val expires: Long, val secure: Boolean, val httpOnly: Boolean, val sameSite: String,
    ) {
        val hostOnly get() = !domain.startsWith(".")
        fun same(o: Stored) = name == o.name && domain == o.domain && path == o.path
        override fun toString() = "$name=$value|$domain|$path|$expires|secure=$secure|httpOnly=$httpOnly|sameSite=$sameSite"
    }

    private class FakeWebView(var reportsAttributes: Boolean = true) : CookieEngine {
        val cookies = ArrayList<Stored>()
        val rejected = ArrayList<String>()
        private val http = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT") }

        private fun sentTo(url: String): List<Stored> {
            val u = Uri.parse(url)
            val host = u.host!!.lowercase()
            val path = u.path.orEmpty().ifEmpty { "/" }
            return cookies.filter { c ->
                val domainOk = if (c.hostOnly) host == c.domain else host == c.domain.drop(1) || host.endsWith(c.domain)
                val pathOk = c.path == "/" || path == c.path || path.startsWith(c.path.trimEnd('/') + "/")
                domainOk && pathOk && (!c.secure || u.scheme == "https")
            }
        }

        override fun info(url: String): List<String>? = if (!reportsAttributes) null else sentTo(url).map { c ->
            buildString {
                append(c.name).append('=').append(c.value)
                append("; domain=").append(c.domain)
                append("; path=").append(c.path)
                if (c.expires > 0) append("; expires=").append(http.format(Date(c.expires * 1000)))
                if (c.secure) append("; secure")
                if (c.httpOnly) append("; httponly")
                when (c.sameSite) {
                    "none" -> append("; samesite=none")
                    "lax" -> append("; samesite=lax")
                    "strict" -> append("; samesite=strict")
                }
            }
        }

        override fun plain(url: String): String? = sentTo(url).joinToString("; ") { "${it.name}=${it.value}" }.ifEmpty { null }

        override fun set(url: String, setCookie: String) {
            val host = Uri.parse(url).host!!.lowercase()
            val parts = setCookie.split(';').map { it.trim() }
            val eq = parts[0].indexOf('=')
            val name = parts[0].substring(0, eq)
            val value = parts[0].substring(eq + 1)
            var domainAttr: String? = null
            var path = "/"
            var expires: Long? = null
            var secure = false
            var httpOnly = false
            var sameSite = ""
            for (p in parts.drop(1)) {
                val k = p.substringBefore('=').lowercase()
                val v = p.substringAfter('=', "")
                when (k) {
                    "domain" -> domainAttr = v.trimStart('.').lowercase()
                    "path" -> path = v
                    "expires" -> expires = http.parse(v)!!.time / 1000
                    "secure" -> secure = true
                    "httponly" -> httpOnly = true
                    "samesite" -> sameSite = v.lowercase()
                }
            }
            val d = domainAttr
            val problem = when {
                d != null && !(host == d || host.endsWith(".$d")) -> "domain does not match the URL"
                name.startsWith("__Host-") && (d != null || !secure || path != "/") -> "__Host- needs Secure, Path=/ and no Domain"
                name.startsWith("__Secure-") && !secure -> "__Secure- needs Secure"
                sameSite == "none" && !secure -> "SameSite=None needs Secure"
                else -> null
            }
            if (problem != null) {
                rejected.add("$setCookie ($problem)")
                return
            }
            val c = Stored(name, value, if (d != null) ".$d" else host, path, expires ?: 0, secure, httpOnly, sameSite)
            cookies.removeAll { it.same(c) }
            // An expiry in the past deletes the cookie; no expiry makes a session cookie.
            val e = expires
            if (e == null || e > System.currentTimeMillis() / 1000) cookies.add(c)
        }

        override fun removeAll(done: () -> Unit) {
            cookies.clear()
            done()
        }

        override fun flush() {}
    }

    private lateinit var ctx: Context
    private val expiry = "Wed, 01 Jan 2031 00:00:00 GMT" // 1924992000

    /** What Cookie-Editor exports for the x.com cookies below (Chrome's cookie fields). */
    private val cookieEditorFixture = """
        [
          {"domain":".x.com","expirationDate":1924992000,"hostOnly":false,"httpOnly":true,"name":"auth_token","path":"/","sameSite":"no_restriction","secure":true,"session":false,"storeId":null,"value":"A1b2C3"},
          {"domain":".x.com","expirationDate":1924992000,"hostOnly":false,"httpOnly":false,"name":"ct0","path":"/","sameSite":"lax","secure":true,"session":false,"storeId":null,"value":"c0=ffee%3D"},
          {"domain":"x.com","hostOnly":true,"httpOnly":false,"name":"lang","path":"/","sameSite":"unspecified","secure":false,"session":true,"storeId":null,"value":"id"},
          {"domain":"x.com","hostOnly":true,"httpOnly":true,"name":"__Host-sess","path":"/","sameSite":"strict","secure":true,"session":true,"storeId":null,"value":"H1"},
          {"domain":"api.x.com","hostOnly":true,"httpOnly":true,"name":"att","path":"/1.1","sameSite":"unspecified","secure":true,"session":true,"storeId":null,"value":"T-9"}
        ]
    """.trimIndent()

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        reset()
        val db = Db.get(ctx)
        db.insert("Akun X", "")
        db.insert("Perangkat lain", "")
    }

    @After
    fun reset() {
        Db.get(ctx).close()
        ctx.deleteDatabase("lite.db")
        Db::class.java.getDeclaredField("inst").apply { isAccessible = true }.set(null, null)
    }

    /** A profile that browsed x.com (with an API subdomain), Google and a look-alike domain. */
    private fun browsed(web: FakeWebView): CookieStore {
        web.set("https://x.com/home", "auth_token=A1b2C3; Domain=x.com; Path=/; Expires=$expiry; Secure; HttpOnly; SameSite=None")
        web.set("https://x.com/home", "ct0=c0=ffee%3D; Domain=.x.com; Path=/; Expires=$expiry; Secure; SameSite=Lax")
        web.set("https://x.com/home", "lang=id")
        web.set("https://x.com/home", "__Host-sess=H1; Path=/; Secure; HttpOnly; SameSite=Strict")
        web.set("https://api.x.com/1.1/onboarding", "att=T-9; Path=/1.1; Secure; HttpOnly")
        web.set("https://accounts.google.com/signin", "SID=g.a0001; Domain=google.com; Path=/; Expires=$expiry; Secure; HttpOnly")
        web.set("https://accounts.google.com/signin", "__Host-GAPS=1:abc; Path=/; Expires=$expiry; Secure; HttpOnly")
        web.set("https://notx.com/", "sess=belongs-to-notx; Path=/")
        web.set("https://ads.tracker.example/p", "uid=777; Domain=tracker.example; Path=/; Expires=$expiry; Secure; SameSite=None")
        assertEquals(emptyList<String>(), web.rejected)
        assertEquals(9, web.cookies.size)
        // What the browser records while the user moves around: every finished page, and the hosts of other requests.
        val store = CookieStore(ctx, 1, web)
        for (page in listOf("https://x.com/home", "https://api.x.com/1.1/onboarding", "https://accounts.google.com/signin", "https://notx.com/")) store.note(page)
        Db.get(ctx).addHosts(1, listOf("ads.tracker.example", "abs.twimg.com"))
        return store
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun open(pid: Long, web: FakeWebView, url: String?): CookiesActivity {
        CookieSources.open = { c, id -> CookieStore(c, id, web) }
        val intent = Intent(ctx, CookiesActivity::class.java).putExtra("id", pid)
        if (url != null) intent.putExtra("url", url)
        return Robolectric.buildActivity(CookiesActivity::class.java, intent).setup().get().also { idle() }
    }

    private fun find(v: View, test: (View) -> Boolean): View? {
        if (test(v)) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i), test)?.let { return it }
        return null
    }

    private fun tap(root: View, label: String) {
        var target = find(root) { it is TextView && it !is EditText && it.text.toString() == label } ?: error("no '$label'")
        while (!target.hasOnClickListeners()) target = target.parent as View
        target.performClick()
        idle()
    }

    private fun content(a: CookiesActivity): View = a.findViewById(android.R.id.content)
    private fun sheet(): View = ShadowDialog.getLatestDialog().window!!.decorView
    private fun clipboard() = (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip!!.getItemAt(0).text.toString()

    /** Order-independent form of a Cookie-Editor export: one sorted `key=value` line per cookie. */
    private fun canonical(json: String): List<String> {
        val arr = JSONArray(json)
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            o.keys().asSequence().sorted().joinToString(", ") { k -> "$k=${if (o.isNull(k)) "null" else o.get(k)}" }
        }.sorted()
    }

    @Test
    fun exportOfTheOpenSiteEqualsCookieEditorJson() {
        val web = FakeWebView()
        browsed(web)
        val a = open(1, web, "https://x.com/home")

        tap(content(a), "Salin")
        tap(sheet(), "JSON (Cookie-Editor)")
        val exported = clipboard()
        assertEquals(canonical(cookieEditorFixture), canonical(exported))

        // No other site's cookie, not even the look-alike domain's or a third-party tracker's.
        for (foreign in listOf("SID", "__Host-GAPS", "belongs-to-notx", "uid", "google", "tracker")) {
            assertFalse("$foreign leaked into the x.com export", exported.contains(foreign))
        }
        // The same fields Cookie-Editor writes, nothing missing and nothing extra.
        val first = JSONArray(exported).getJSONObject(0)
        assertEquals(
            setOf("domain", "hostOnly", "httpOnly", "name", "path", "sameSite", "secure", "session", "storeId", "value"),
            first.keys().asSequence().toSet() - "expirationDate"
        )

        tap(content(a), "Salin")
        tap(sheet(), "Header: nama=nilai; …")
        assertEquals(
            setOf("att=T-9", "__Host-sess=H1", "auth_token=A1b2C3", "ct0=c0=ffee%3D", "lang=id"),
            clipboard().split("; ").toSet()
        )

        tap(content(a), "Salin")
        tap(sheet(), "Netscape cookies.txt")
        val netscape = clipboard().lines().filter { it.isNotBlank() && !it.startsWith("# ") }
        assertEquals(5, netscape.size)
        assertTrue(netscape.contains("#HttpOnly_.x.com\tTRUE\t/\tTRUE\t1924992000\tauth_token\tA1b2C3"))
        assertTrue(netscape.contains("x.com\tFALSE\t/\tFALSE\t0\tlang\tid"))
        assertTrue(netscape.contains("#HttpOnly_api.x.com\tFALSE\t/1.1\tTRUE\t0\tatt\tT-9"))
    }

    @Test
    fun otherSitesAreListedSeparatelyAndExportOnlyThemselves() {
        val web = FakeWebView()
        browsed(web)
        val a = open(1, web, "https://accounts.google.com/signin")
        tap(content(a), "Salin")
        tap(sheet(), "JSON (Cookie-Editor)")
        val google = JSONArray(clipboard())
        assertEquals(setOf("SID", "__Host-GAPS"), (0 until google.length()).map { google.getJSONObject(it).getString("name") }.toSet())
        val gaps = (0 until google.length()).map { google.getJSONObject(it) }.first { it.getString("name") == "__Host-GAPS" }
        assertEquals("accounts.google.com", gaps.getString("domain"))
        assertTrue(gaps.getBoolean("hostOnly"))

        tap(content(a), "Semua situs")
        val sites = ArrayList<String>()
        find(content(a)) { if (it is TextView) sites.add(it.text.toString()); false }
        assertTrue(sites.toString(), sites.containsAll(listOf("google.com", "notx.com", "tracker.example", "x.com")))
    }

    @Test
    fun importingCookieEditorJsonRecreatesTheSameCookies() {
        val source = FakeWebView()
        browsed(source)
        val wanted = source.cookies.filter { Sites.of(it.domain) == "x.com" }.map { it.toString() }.toSet()
        assertEquals(5, wanted.size)

        // Another profile, as if on another device, with an unrelated cookie already present.
        val target = FakeWebView()
        target.set("https://shop.example/", "cart=keep-me; Path=/")
        val a = open(2, target, "https://x.com/")
        tap(content(a), "Impor")
        tap(sheet(), "Tempel teks")
        (find(sheet()) { it is EditText } as EditText).setText(cookieEditorFixture)
        tap(sheet(), "Impor")

        assertEquals("WebView refused a cookie the app wrote", emptyList<String>(), target.rejected)
        assertEquals(wanted, target.cookies.filter { Sites.of(it.domain) == "x.com" }.map { it.toString() }.toSet())
        assertEquals(listOf("cart=keep-me"), target.cookies.filter { Sites.of(it.domain) != "x.com" }.map { "${it.name}=${it.value}" })

        // Exporting again from the target gives the fixture back.
        tap(content(a), "Salin")
        tap(sheet(), "JSON (Cookie-Editor)")
        assertEquals(canonical(cookieEditorFixture), canonical(clipboard()))

        // Cookie-Editor on Firefox writes sameSite null and fractional expiry; both must import.
        val firefox = """[{"domain":".x.com","expirationDate":1924992000.734,"hostOnly":false,"httpOnly":true,"name":"kdt","path":"/","sameSite":null,"secure":true,"session":false,"storeId":"firefox-default","value":"K"}]"""
        tap(content(a), "Impor")
        tap(sheet(), "Tempel teks")
        (find(sheet()) { it is EditText } as EditText).setText(firefox)
        tap(sheet(), "Impor")
        assertEquals(emptyList<String>(), target.rejected)
        assertEquals("kdt=K|.x.com|/|1924992000|secure=true|httpOnly=true|sameSite=", target.cookies.single { it.name == "kdt" }.toString())
    }

    @Test
    fun deletingTheOpenSiteRemovesOnlyItsCookiesFromWebView() {
        val web = FakeWebView()
        browsed(web)
        val a = open(1, web, "https://x.com/home")
        tap(content(a), "Lainnya")
        tap(sheet(), "Hapus cookie situs ini")
        tap(sheet(), "Hapus")
        assertEquals(emptyList<String>(), web.rejected)
        assertEquals(setOf("SID", "__Host-GAPS", "sess", "uid"), web.cookies.map { it.name }.toSet())
    }

    @Test
    fun editingOneCookieChangesOnlyThatCookie() {
        val web = FakeWebView()
        val store = browsed(web)
        val before = web.cookies.map { it.toString() }.toSet()
        val ct0 = store.list("https://x.com/home").single { it.name == "ct0" }
        ct0.value = "rotated"
        store.setAll(listOf(ct0))
        val after = web.cookies.map { it.toString() }.toSet()
        assertEquals(setOf("ct0=rotated|.x.com|/|1924992000|secure=true|httpOnly=false|sameSite=lax"), after - before)
        assertEquals(1, (before - after).size)
        assertEquals(emptyList<String>(), web.rejected)
    }

    @Test
    fun backupSnapshotCarriesEverySiteWithCorrectScope() {
        val web = FakeWebView()
        val store = browsed(web)
        store.snapshot("https://x.com/home")
        val jar = CookieText.fromJson(Db.get(ctx).jar(1)!!.first)
        assertEquals("every cookie of the profile is in the backup snapshot", 9, jar.size)
        // Writing the snapshot into a fresh WebView profile gives back identical cookies.
        val fresh = FakeWebView()
        Db.get(ctx).setJar(2, CookieText.toJson(jar), true)
        CookieStore(ctx, 2, fresh).applyPending()
        assertEquals(emptyList<String>(), fresh.rejected)
        assertEquals(web.cookies.map { it.toString() }.toSet(), fresh.cookies.map { it.toString() }.toSet())
        assertFalse("applied cookies are no longer pending", Db.get(ctx).jar(2)!!.second)
    }

    @Test
    fun oldWebViewWithoutAttributesStillSeparatesSites() {
        val web = FakeWebView(reportsAttributes = false)
        browsed(web)
        val a = open(1, web, "https://x.com/home")
        tap(content(a), "Salin")
        tap(sheet(), "Header: nama=nilai; …")
        val names = clipboard().split("; ").map { it.substringBefore('=') }.toSet()
        assertEquals(setOf("att", "__Host-sess", "auth_token", "ct0", "lang"), names)
    }

    /** A cookie jar where every lookup takes one millisecond of the test clock. */
    private class SlowJar(val now: LongArray) : CookieEngine {
        var lookups = 0
        override fun info(url: String): List<String> {
            lookups++
            now[0]++
            val host = Uri.parse(url).host!!
            return listOf("sid=v-$host; domain=$host; path=/; secure")
        }
        override fun plain(url: String): String? = null
        override fun set(url: String, setCookie: String) {}
        override fun removeAll(done: () -> Unit) = done()
        override fun flush() {}
    }

    @Test
    fun snapshotOfAProfileWithThousandsOfHostsNeverHoldsTheScreen() {
        val db = Db.get(ctx)
        val now = longArrayOf(0)
        val queue = ArrayDeque<() -> Unit>()
        val (oldClock, oldLater) = CookieStore.clock to CookieStore.later
        CookieStore.clock = { now[0] }
        CookieStore.later = { queue.add(it) }
        try {
            // An everyday profile: finished before snapshotSoon returns, as before.
            val small = db.insert("Kecil", "")
            db.addHosts(small, (0 until 20).map { "s$it.example" })
            val smallJar = SlowJar(now)
            CookieStore(ctx, small, smallJar).snapshotSoon("https://now.example/page")
            assertEquals(0, CookieStore.pending)
            assertTrue(queue.isEmpty())
            assertEquals(21, CookieText.fromJson(db.jar(small)!!.first).size)

            // Months of use: every host a page ever loaded from.
            val big = db.insert("Besar", "")
            db.addHosts(big, (0 until 5000).map { "h$it.example" })
            db.setJar(big, "[]", false)
            val jar = SlowJar(now)
            val store = CookieStore(ctx, big, jar)
            store.snapshotSoon()
            assertTrue("the first slice made ${jar.lookups} lookups", jar.lookups <= CookieStore.FIRST_SLICE_MS)
            assertEquals(1, CookieStore.pending)
            assertEquals("the previous snapshot stays until the new one is whole", "[]", db.jar(big)!!.first)
            var slices = 0
            while (queue.isNotEmpty()) {
                val before = jar.lookups
                queue.removeFirst()()
                slices++
                assertTrue("one slice made ${jar.lookups - before} lookups", jar.lookups - before <= CookieStore.SLICE_MS)
            }
            assertTrue("slices: $slices", slices > 500)
            assertEquals(0, CookieStore.pending)
            val sliced = db.jar(big)!!.first
            assertEquals(5000, CookieText.fromJson(sliced).size)
            // Exactly what the all-at-once snapshot writes.
            store.snapshot()
            assertEquals(sliced, db.jar(big)!!.first)

            // A backup or a duplicate started right after closing the profile gets the whole jar.
            db.setJar(big, "[]", false)
            store.snapshotSoon()
            assertEquals(1, CookieStore.pending)
            CookieStore.finishPending()
            assertEquals(0, CookieStore.pending)
            assertEquals(sliced, db.jar(big)!!.first)
            // Slices of the completed job that were still waiting change nothing.
            val lookups = jar.lookups
            while (queue.isNotEmpty()) queue.removeFirst()()
            assertEquals(lookups, jar.lookups)

            // Pausing twice in a row: the newer snapshot replaces the older one.
            store.snapshotSoon()
            store.snapshotSoon()
            assertEquals(1, CookieStore.pending)
            while (queue.isNotEmpty()) queue.removeFirst()()
            assertEquals(sliced, db.jar(big)!!.first)

            // The cookie screen of the same profile opens at once, says it is loading, and fills in when the read is done.
            val oldOpen = CookieSources.open
            CookieSources.open = { c, id -> CookieStore(c, id, jar) }
            try {
                val before = jar.lookups
                val screen = org.robolectric.Robolectric.buildActivity(CookiesActivity::class.java, android.content.Intent(ctx, CookiesActivity::class.java).putExtra("id", big)).setup().get()
                assertTrue("opening the screen made ${jar.lookups - before} lookups", jar.lookups - before <= CookieStore.FIRST_SLICE_MS)
                val rows = Monkey.all(Monkey.content(screen), android.widget.ListView::class.java).single()
                assertEquals(0, rows.adapter.count)
                assertTrue(Monkey.texts(Monkey.content(screen)).contains("Memuat cookie…"))
                // Pressing things meanwhile does nothing harmful.
                Monkey.run(screen, 60, 9, listOf("Kembali"))
                Monkey.dialog()?.dismiss()
                while (queue.isNotEmpty()) queue.removeFirst()()
                // The monkey may have typed into the search box; clear it to see everything.
                Monkey.all(Monkey.content(screen), android.widget.EditText::class.java).forEach { it.setText("") }
                Monkey.idle()
                assertEquals(5000, rows.adapter.count)
                assertTrue(Monkey.texts(Monkey.content(screen)).any { it.startsWith("5000 situs") })
                assertEquals(sliced, db.jar(big)!!.first)
                // The screen is closed while a reload is still running: the read finishes quietly.
                screen.recreate()
                screen.finish()
                org.robolectric.Robolectric.buildActivity(CookiesActivity::class.java, android.content.Intent(ctx, CookiesActivity::class.java).putExtra("id", big)).setup().destroy()
                while (queue.isNotEmpty()) queue.removeFirst()()
                assertEquals(0, CookieStore.pending)
            } finally {
                CookieSources.open = oldOpen
            }

            // "Duplicate" pressed right after the profile was closed: the tap itself reads nothing,
            // and the copy is made once the snapshot is whole, with all of it.
            fun drain() {
                while (queue.isNotEmpty()) {
                    val before = jar.lookups
                    queue.removeFirst()()
                    assertTrue("one slice made ${jar.lookups - before} lookups", jar.lookups - before <= CookieStore.SLICE_MS)
                }
            }
            fun maxId() = db.readableDatabase.compileStatement("SELECT MAX(_id) FROM profiles").simpleQueryForLong()
            db.setJar(big, "[]", false)
            val main = org.robolectric.Robolectric.buildActivity(MainActivity::class.java).setup().get()
            Monkey.idle()
            val profiles = Monkey.all(Monkey.content(main), android.widget.ListView::class.java).single()
            val row = (0 until profiles.adapter.count).first { profiles.adapter.getItemId(it) == big }
            val shown = profiles.adapter.count
            store.snapshotSoon()
            val atTap = jar.lookups
            val last = maxId()
            profiles.onItemLongClickListener!!.onItemLongClick(profiles, null, row, big)
            Monkey.idle()
            val menu = Monkey.dialog()!!.window!!.decorView
            var target: android.view.View? = Monkey.all(menu, android.widget.TextView::class.java).first { it.text.toString() == "Duplikat beserta cookie" }
            while (target != null && !target.hasOnClickListeners()) target = target.parent as? android.view.View
            target!!.performClick()
            Monkey.idle()
            assertEquals("the tap read cookies on the screen thread", atTap, jar.lookups)
            assertEquals("the copy was made from a snapshot that is not whole yet", last, maxId())
            drain()
            val copy = maxId()
            assertTrue(copy > last)
            assertEquals("Besar (salinan)", db.profile(copy)!!.name)
            assertEquals(sliced to true, db.jar(copy))
            assertEquals(shown + 1, profiles.adapter.count)

            // A backup started the same way waits too, and then carries every cookie; importing it brings them back.
            db.setJar(big, "[]", false)
            store.snapshotSoon()
            var backup: ByteArray? = null
            CookieStore.whenIdle {
                val out = java.io.ByteArrayOutputStream()
                Backup.export(ctx, out, "") {}
                backup = out.toByteArray()
            }
            var imported = false
            CookieStore.whenIdle {
                Backup.importMerge(ctx, java.io.BufferedInputStream(java.io.ByteArrayInputStream(backup!!)), "") {}
                imported = true
            }
            assertEquals(null, backup)
            val held = db.count()
            drain()
            assertTrue(imported)
            val restored = (copy + 1..maxId()).map { db.profile(it)!! }
            assertEquals(held, restored.size.toLong())
            assertEquals(sliced, db.jar(restored.single { it.name == "Besar" }.id)!!.first)
            assertEquals(sliced, db.jar(restored.single { it.name == "Besar (salinan)" }.id)!!.first)
            // With nothing in progress the continuation runs at once.
            var ran = false
            CookieStore.whenIdle { ran = true }
            assertTrue(ran)
            main.finish()

            // The profile is deleted while its snapshot is still being read: nothing is left behind.
            store.snapshotSoon()
            db.delete(big)
            while (queue.isNotEmpty()) queue.removeFirst()()
            assertEquals(0, CookieStore.pending)
            assertEquals(null, db.jar(big))
        } finally {
            CookieStore.finishPending()
            CookieStore.clock = oldClock
            CookieStore.later = oldLater
        }
    }
}
