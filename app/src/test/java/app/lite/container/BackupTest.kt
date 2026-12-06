package app.lite.container

import android.view.View
import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Host tests for the device-migration backup: what is exported from one
 * database must come back, profile by profile and cookie by cookie, in an
 * empty one. The WebView side (writing pending cookies into a profile) is not
 * covered here; it needs a device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupTest {
    private lateinit var ctx: Context

    private val profiles = 8
    private val cookiesPerProfile = 300

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        wipe()
    }

    @After
    fun tearDown() = wipe()

    /** Simulates a fresh install on the new device. */
    private fun wipe() {
        Db.get(ctx).close()
        ctx.deleteDatabase("lite.db")
        // Robolectric gives every test a new Application; drop the cached helper bound to the old one.
        Db::class.java.getDeclaredField("inst").apply { isAccessible = true }.set(null, null)
        File(ctx.filesDir, "restore").deleteRecursively()
    }

    /** Session and persistent cookies with every attribute combination, unique per profile. */
    private fun cookiesFor(p: Int): List<Ck> = (0 until cookiesPerProfile).map { i ->
        Ck(
            name = if (i % 50 == 0) "__Host-sid$i" else "c$i",
            value = "p$p-v$i-" + "x=\"é ✓,%20\\".repeat(1 + i % 3) + if (i % 7 == 0) ";z" else "",
            domain = if (i % 2 == 0) ".site${i % 17}.example" else "login.site${i % 17}.example",
            path = if (i % 5 == 0) "/app/$i" else "/",
            expires = if (i % 3 == 0) 0 else 1_900_000_000L + p * 1000 + i,
            secure = i % 2 == 1,
            httpOnly = i % 4 == 0,
            sameSite = listOf("", "lax", "strict", "no_restriction")[i % 4],
            hostOnly = i % 2 == 1,
        )
    }

    private fun describe(c: Ck) =
        listOf(c.name, c.value, c.domain, c.path, c.expires, c.secure, c.httpOnly, c.sameSite, c.hostOnly).joinToString("|")

    private fun seed(): List<Long> {
        val db = Db.get(ctx)
        return (1..profiles).map { p ->
            val proxy = if (p == profiles) "" else "socks5://user$p:p%40ss$p@10.0.0.$p:1080"
            val id = db.insert("Akun $p é", proxy, if (p % 2 == 0) "UA/$p" else "", "https://home$p.example/", proxyOn = p % 3 != 0)
            db.setDesktop(id, p % 4 == 0)
            // The last profile has no cookies; one profile's jar is still pending from an earlier import.
            if (p != profiles) db.setJar(id, CookieText.toJson(cookiesFor(p)), pending = p == 3)
            id
        }
    }

    private fun export(password: String): ByteArray {
        val out = ByteArrayOutputStream()
        val s = Backup.export(ctx, out, password) {}
        assertEquals(profiles, s.profiles)
        assertEquals((profiles - 1) * cookiesPerProfile, s.cookies)
        return out.toByteArray()
    }

    private fun stream(bytes: ByteArray) = BufferedInputStream(ByteArrayInputStream(bytes))

    /** Merge import: adds the backup's profiles; returns how many. */
    private fun import(bytes: ByteArray, password: String): Int = Backup.importMerge(ctx, stream(bytes), password) {}.profiles

    /** What the next process start does after a full restore was staged. */
    private fun restartApp(): Boolean {
        Db.get(ctx).close()
        Db::class.java.getDeclaredField("inst").apply { isAccessible = true }.set(null, null)
        return Backup.applyStaged(ctx)
    }

    private fun webDir() = ctx.getDir("webview", Context.MODE_PRIVATE)

    private fun tree(root: File): Map<String, String> = root.walkTopDown().filter { it.isFile }
        .associate { it.relativeTo(root).invariantSeparatorsPath to java.util.Base64.getEncoder().encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(it.readBytes())) }

    private fun put(root: File, path: String, bytes: ByteArray) = File(root, path).apply { parentFile!!.mkdirs(); writeBytes(bytes) }

    /** Site data as WebView lays it out, plus caches and lock files that must not travel. */
    private fun seedSiteData(): Map<String, String> {
        val web = webDir()
        web.deleteRecursively()
        val rnd = java.util.Random(7)
        fun blob(n: Int) = ByteArray(n).also { rnd.nextBytes(it) }
        put(web, "pref_store", "{\"android_webview\":{\"profiles\":{}}}".toByteArray())
        put(web, "Default/Cookies", blob(300_000))
        put(web, "Profile 1/Cookies", blob(200_001))
        put(web, "Profile 1/Local Storage/leveldb/000003.log", blob(70_000))
        put(web, "Profile 1/IndexedDB/https_x.com_0.indexeddb.leveldb/MANIFEST-000001", blob(512))
        put(web, "Profile 2/Cookies", ByteArray(0))
        val keep = tree(web)
        put(web, "Profile 1/Cache/data_0", blob(50_000))
        put(web, "Default/GPUCache/index", blob(1000))
        put(web, "Profile 1/Service Worker/CacheStorage/abc/1", blob(1000))
        put(web, "webview_data.lock", blob(8))
        put(web, "Profile 1/Local Storage/leveldb/LOCK", ByteArray(0))
        return keep
    }

    /** Checks that the database holds exactly the seeded profiles, each with its own cookies. */
    private fun assertRestored() {
        val db = Db.get(ctx)
        assertEquals(profiles.toLong(), db.count())
        val ids = db.readableDatabase.rawQuery("SELECT _id FROM profiles ORDER BY _id", null).use { c ->
            ArrayList<Long>().apply { while (c.moveToNext()) add(c.getLong(0)) }
        }
        for ((idx, id) in ids.withIndex()) {
            val p = idx + 1
            val row = db.profile(id)!!
            assertEquals("Akun $p é", row.name)
            assertEquals(if (p == profiles) "" else "socks5://user$p:p%40ss$p@10.0.0.$p:1080", row.proxy)
            assertEquals(if (p % 2 == 0) "UA/$p" else "", row.ua)
            assertEquals("https://home$p.example/", row.home)
            assertEquals("proxy switch of profile $p", p % 3 != 0, row.proxyOn)
            assertEquals("desktop mode of profile $p", p % 4 == 0, row.desktop)
            assertEquals(if (p % 3 != 0) row.proxy else "", row.activeProxy)
            val jar = db.jar(id)
            if (p == profiles) {
                assertNull("profile without cookies must not get a jar", jar)
                continue
            }
            assertTrue("imported cookies must be pending so they get written into the WebView profile", jar!!.second)
            val got = CookieText.fromJson(jar.first)
            val want = cookiesFor(p)
            assertEquals("cookie count of profile $p", want.size, got.size)
            assertEquals("cookies of profile $p", want.map(::describe), got.map(::describe))
            assertTrue("profile $p holds another profile's cookie", got.all { it.value.startsWith("p$p-") })
        }
    }

    @Test
    fun plainBackupRestoresEveryProfileAndCookie() {
        seed()
        val bytes = export("")
        assertFalse(Backup.isEncrypted(BufferedInputStream(ByteArrayInputStream(bytes))))
        wipe()
        assertEquals(0, Db.get(ctx).count())
        assertEquals(profiles, import(bytes, ""))
        assertRestored()
    }

    @Test
    fun encryptedBackupRestoresWithRightPassword() {
        seed()
        val bytes = export("rahasia 123")
        assertTrue(Backup.isEncrypted(BufferedInputStream(ByteArrayInputStream(bytes))))
        // Nothing readable may leak into the encrypted file.
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains("user1"))
        wipe()
        assertEquals(profiles, import(bytes, "rahasia 123"))
        assertRestored()
    }

    @Test
    fun wrongPasswordImportsNothing() {
        seed()
        val bytes = export("rahasia 123")
        wipe()
        for (pw in listOf("salah", "", "rahasia 124")) {
            try {
                import(bytes, pw)
                fail("import with password '$pw' should fail")
            } catch (_: Backup.WrongPassword) {
            }
            assertEquals("a failed import must not leave profiles behind", 0, Db.get(ctx).count())
        }
    }

    @Test
    fun corruptedOrForeignFilesAreRejectedCleanly() {
        seed()
        val good = export("pw")
        val plain = export("")
        wipe()
        val flipped = good.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
        val truncated = good.copyOf(good.size - 40)
        for (bytes in listOf(flipped, truncated)) {
            try {
                import(bytes, "pw")
                fail("damaged backup should fail")
            } catch (_: Backup.WrongPassword) {
            }
            assertEquals(0, Db.get(ctx).count())
        }
        for (bytes in listOf("hello, not a backup".toByteArray(), plain.copyOf(plain.size / 2), ByteArray(0))) {
            try {
                import(bytes, "")
                fail("foreign or cut-off file should fail")
            } catch (_: Backup.WrongPassword) {
                fail("an unencrypted file must not ask for a password")
            } catch (_: Exception) {
            }
            assertEquals(0, Db.get(ctx).count())
        }
    }

    @Test
    fun importAppendsToExistingProfiles() {
        seed()
        val bytes = export("")
        // Importing on a device that already has profiles keeps them and adds the backup's.
        assertEquals(profiles, import(bytes, ""))
        val db = Db.get(ctx)
        assertEquals(2L * profiles, db.count())
        val first = db.jar(1)!!
        assertFalse("existing snapshot must stay untouched", first.second)
        assertEquals(cookiesFor(1).map(::describe), CookieText.fromJson(first.first).map(::describe))
        assertEquals(cookiesFor(1).map(::describe), CookieText.fromJson(db.jar(profiles + 1L)!!.first).map(::describe))
    }

    @Test
    fun thousandProfilesRoundTrip() {
        val db = Db.get(ctx)
        val jar = CookieText.toJson(cookiesFor(1).take(40))
        db.writableDatabase.beginTransaction()
        for (i in 1..1000) db.setJar(db.insert("P$i", "http://u$i:p$i@10.1.${i / 250}.${i % 250}:8080"), jar, false)
        db.writableDatabase.setTransactionSuccessful()
        db.writableDatabase.endTransaction()
        val out = ByteArrayOutputStream()
        assertEquals(1000, Backup.export(ctx, out, "pw") {}.profiles)
        wipe()
        assertEquals(1000, import(out.toByteArray(), "pw"))
        val fresh = Db.get(ctx)
        assertEquals(1000L, fresh.count())
        assertEquals("P1000", fresh.profile(1000)!!.name)
        assertEquals("http://u777:p777@10.1.3.27:8080", fresh.profile(777)!!.proxy)
        assertEquals(40, CookieText.fromJson(fresh.jar(1000)!!.first).size)
    }

    @Test
    fun oldDatabaseGainsProxySwitchAndOldBackupDefaultsToOn() {
        // A database written by version 0.1.0 (schema 1, no proxy_on column).
        Db.get(ctx).close()
        ctx.deleteDatabase("lite.db")
        Db::class.java.getDeclaredField("inst").apply { isAccessible = true }.set(null, null)
        val old = ctx.openOrCreateDatabase("lite.db", Context.MODE_PRIVATE, null)
        old.execSQL("CREATE TABLE profiles(_id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, proxy TEXT NOT NULL DEFAULT '', ua TEXT NOT NULL DEFAULT '', home TEXT NOT NULL DEFAULT '', last_used INTEGER NOT NULL DEFAULT 0)")
        old.execSQL("CREATE TABLE hosts(pid INTEGER NOT NULL, host TEXT NOT NULL, PRIMARY KEY(pid, host)) WITHOUT ROWID")
        old.execSQL("CREATE TABLE jar(pid INTEGER PRIMARY KEY, json TEXT NOT NULL, pending INTEGER NOT NULL DEFAULT 0)")
        old.execSQL("CREATE TABLE trash(name TEXT PRIMARY KEY)")
        old.execSQL("INSERT INTO profiles(name, proxy) VALUES('Lama', 'http://1.2.3.4:8080')")
        old.version = 1
        old.close()

        val db = Db.get(ctx)
        val p = db.profile(1)!!
        assertEquals("Lama", p.name)
        assertTrue("existing profiles keep their proxy on after the upgrade", p.proxyOn)
        assertFalse("existing profiles stay in mobile view after the upgrade", p.desktop)
        db.setDesktop(1, true)
        assertTrue(db.profile(1)!!.desktop)
        db.saveTabs(1, listOf(SavedTab("https://x.com/", "X")), 0)
        assertEquals("tabs table is created by the upgrade", 1, db.tabs(1).first.size)
        db.addBookmark(0, "X", "https://x.com/")
        assertEquals("bookmarks table is created by the upgrade", listOf("X"), db.bookmarks(1).map { it.title })
        db.setProxyOn(1, false)
        assertFalse(db.profile(1)!!.proxyOn)
        assertEquals("", db.profile(1)!!.activeProxy)
        assertEquals("http://1.2.3.4:8080", db.profile(1)!!.proxy)

        // A 0.1.0 backup has no proxyOn field.
        val out = ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(out).use {
            it.write("""{"format":"litecontainer-backup","version":1,"profiles":[{"name":"A","proxy":"socks5://h:1","ua":"","home":"","cookies":[]}]}""".toByteArray())
        }
        assertEquals(1, import(out.toByteArray(), ""))
        assertTrue(db.profile(2)!!.proxyOn)
    }

    /** Mirrors Chromium's CanonicalCookie::BuildCookieAttributesLine, the source of getCookieInfo. */
    private fun webViewLine(c: Ck): String {
        val f = java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("GMT") }
        return buildString {
            append(c.name).append('=').append(c.value)
            append("; domain=").append(c.domain)
            append("; path=").append(c.path)
            if (c.expires > 0) append("; expires=").append(f.format(java.util.Date(c.expires * 1000)))
            if (c.secure) append("; secure")
            if (c.httpOnly) append("; httponly")
            if (c.partitioned) append("; partitioned")
            when (c.sameSite) {
                "no_restriction" -> append("; samesite=none")
                "lax" -> append("; samesite=lax")
                "strict" -> append("; samesite=strict")
            }
        }
    }

    @Test
    fun hostOnlyAndPrefixedCookiesKeepTheirScope() {
        // The 0.1 bug: WebView writes "domain=" for every cookie, and all of them were read as domain cookies.
        val host = CookieText.fromSetCookie("__Host-sid=abc; domain=accounts.example.com; path=/; expires=Wed, 01 Jan 2031 00:00:00 GMT; secure; httponly; samesite=lax", "x")!!
        assertTrue(host.hostOnly)
        assertEquals("accounts.example.com", host.domain)
        assertEquals(1924992000L, host.expires)
        val set = CookieText.toSetCookie(host)
        assertFalse("a __Host- cookie must be written without Domain: $set", set.contains("Domain", ignoreCase = true))
        assertTrue(set, set.contains("; Path=/") && set.contains("; Secure") && set.contains("; HttpOnly") && set.contains("; SameSite=Lax"))

        val wide = CookieText.fromSetCookie("auth_token=T; domain=.x.com; path=/; secure; httponly; samesite=none", "x")!!
        assertFalse(wide.hostOnly)
        assertEquals(".x.com", wide.domain)
        assertEquals(0L, wide.expires)
        assertTrue(CookieText.toSetCookie(wide).contains("; Domain=x.com"))
        assertTrue(CookieText.toSetCookie(wide).contains("; SameSite=None"))

        val chips = CookieText.fromSetCookie("__Secure-p=1; domain=.cdn.example; path=/; secure; partitioned; samesite=none", "x")!!
        assertTrue(chips.partitioned)
        assertTrue(CookieText.toSetCookie(chips).endsWith("; Partitioned"))
        assertTrue(CookieText.fromJson(CookieText.toJson(listOf(chips))).single().partitioned)

        // A host cookie and a domain cookie of the same name are two cookies; both must survive a JSON round trip.
        val both = listOf(Ck("s", "host", "x.com", hostOnly = true), Ck("s", "domain", ".x.com"))
        assertEquals(listOf("host|true", "domain|false"), CookieText.fromJson(CookieText.toJson(both)).map { "${it.value}|${it.hostOnly}" })
    }

    @Test
    fun fullRestoreBringsBackDatabaseAndSiteData() {
        seed()
        Db.get(ctx).addHosts(1, listOf("x.com", "api.x.com\t/1.1"))
        val siteData = seedSiteData()
        val out = ByteArrayOutputStream()
        val s = Backup.export(ctx, out, "pindah hp") {}
        assertEquals("caches and lock files must stay behind", siteData.size, s.files)
        assertEquals(300_000L + 200_001 + 70_000 + 512 + siteData.keys.first { it == "pref_store" }.let { File(webDir(), it).length() }, s.bytes)
        val bytes = out.toByteArray()
        assertEquals(Backup.Kind.FULL, Backup.kind(stream(bytes), "pindah hp"))

        // The other device: different profiles and different site data.
        wipe()
        webDir().deleteRecursively()
        put(webDir(), "Default/Cookies", "old device".toByteArray())
        put(webDir(), "Profile 9/Cookies", "old device".toByteArray())
        Db.get(ctx).insert("Profil lama", "")

        val staged = Backup.stageRestore(ctx, stream(bytes), "pindah hp") {}
        assertEquals(profiles, staged.profiles)
        assertEquals(siteData.size, staged.files)
        assertTrue(Backup.hasStaged(ctx))
        assertEquals("nothing live changes before the restart", 1L, Db.get(ctx).count())
        assertEquals("old device", File(webDir(), "Default/Cookies").readText())

        assertTrue(restartApp())
        assertEquals("site data must match the source device byte for byte", siteData, tree(webDir()))
        val db = Db.get(ctx)
        assertEquals(profiles.toLong(), db.count())
        for (p in 1..profiles) {
            val row = db.profile(p.toLong())!!
            assertEquals("Akun $p é", row.name)
            assertEquals(p % 3 != 0, row.proxyOn)
            assertEquals(p % 4 == 0, row.desktop)
            val jar = db.jar(p.toLong())
            if (p == profiles) assertNull(jar) else {
                assertEquals("pending flag of profile $p is carried over as it was", p == 3, jar!!.second)
                assertEquals(cookiesFor(p).map(::describe), CookieText.fromJson(jar.first).map(::describe))
            }
        }
        assertEquals(setOf("x.com", "api.x.com\t/1.1"), db.hosts(1).toSet())
        assertFalse(Backup.hasStaged(ctx))
        assertFalse(File(ctx.filesDir, "restore").exists())
        assertFalse("a second start must not restore again", restartApp())
    }

    @Test
    fun failedFullRestoreLeavesTheDeviceUntouched() {
        seed()
        seedSiteData()
        val out = ByteArrayOutputStream()
        Backup.export(ctx, out, "pw") {}
        val good = out.toByteArray()
        wipe()
        webDir().deleteRecursively()
        put(webDir(), "Default/Cookies", "mine".toByteArray())
        Db.get(ctx).insert("Tetap ada", "")
        val damaged = listOf(
            good to "salah",
            good.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() } to "pw",
            good.copyOf(good.size - 100) to "pw",
            good.copyOf(good.size / 3) to "pw",
        )
        for ((bytes, pw) in damaged) {
            try {
                Backup.stageRestore(ctx, stream(bytes), pw) {}
                fail("damaged backup must not be staged")
            } catch (_: Backup.WrongPassword) {
            }
            assertFalse(Backup.hasStaged(ctx))
            assertFalse(restartApp())
            assertEquals("Tetap ada", Db.get(ctx).profile(1)!!.name)
            assertEquals("mine", File(webDir(), "Default/Cookies").readText())
        }
        // An unpack that died halfway (no READY marker) is discarded at the next start.
        put(File(ctx.filesDir, "restore"), "webview/Default/Cookies", "half".toByteArray())
        assertFalse(restartApp())
        assertEquals("mine", File(webDir(), "Default/Cookies").readText())
        assertFalse(File(ctx.filesDir, "restore").exists())
    }

    @Test
    fun fullRestoreRefusesEntriesThatEscapeTheStagingFolder() {
        seed()
        val dbBytes = ByteArrayOutputStream().also { Backup.export(ctx, it, "") {} }.toByteArray()
        // Re-pack the genuine database next to a hostile entry name.
        var realDb = ByteArray(0)
        java.util.zip.ZipInputStream(ByteArrayInputStream(dbBytes)).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (e.name == "db/lite.db") realDb = z.readBytes()
            }
        }
        val evil = ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(evil).use { z ->
            z.putNextEntry(java.util.zip.ZipEntry("db/lite.db")); z.write(realDb); z.closeEntry()
            z.putNextEntry(java.util.zip.ZipEntry("webview/../../../escaped.txt")); z.write("x".toByteArray()); z.closeEntry()
        }
        try {
            Backup.stageRestore(ctx, stream(evil.toByteArray()), "") {}
            fail("path traversal must be rejected")
        } catch (_: IllegalArgumentException) {
        }
        assertFalse(File(ctx.filesDir.parentFile, "escaped.txt").exists())
        assertFalse(File(ctx.filesDir, "escaped.txt").exists())
        assertFalse(Backup.hasStaged(ctx))
    }

    @Test
    fun fullRestoreRefusesADatabaseThatWouldBreakTheAppAndLeavesServiceWorkersOut() {
        seed()
        var realDb = ByteArray(0)
        java.util.zip.ZipInputStream(ByteArrayInputStream(export(""))).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (e.name == "db/lite.db") realDb = z.readBytes()
            }
        }
        fun pack(dbBytes: ByteArray, vararg extra: String) = ByteArrayOutputStream().also { o ->
            java.util.zip.ZipOutputStream(o).use { z ->
                z.putNextEntry(java.util.zip.ZipEntry("db/lite.db")); z.write(dbBytes); z.closeEntry()
                for (name in extra) { z.putNextEntry(java.util.zip.ZipEntry(name)); z.write("x".toByteArray()); z.closeEntry() }
            }
        }.toByteArray()
        fun altered(change: (android.database.sqlite.SQLiteDatabase) -> Unit): ByteArray {
            val f = File(ctx.cacheDir, "altered.db").apply { writeBytes(realDb) }
            android.database.sqlite.SQLiteDatabase.openDatabase(f.path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use(change)
            return f.readBytes().also { f.delete(); File(f.path + "-journal").delete() }
        }
        val hostile = mapOf(
            "a trigger" to altered { it.execSQL("CREATE TRIGGER boom AFTER UPDATE ON profiles BEGIN DELETE FROM profiles; END") },
            "a view" to altered { it.execSQL("CREATE VIEW v AS SELECT * FROM profiles") },
            "no profile table" to altered { it.execSQL("DROP TABLE profiles") },
            "a profile table of another shape" to altered { it.execSQL("DROP TABLE profiles"); it.execSQL("CREATE TABLE profiles(x)") },
            "not a database" to ByteArray(8192) { (it * 31).toByte() },
            "a damaged page" to realDb.copyOf().also { b -> for (i in 4096 until minOf(b.size, 12288)) b[i] = 0x5a },
        )
        for ((what, bytes) in hostile) {
            try {
                Backup.stageRestore(ctx, stream(pack(bytes)), "") {}
                fail("a database with $what must not be staged")
            } catch (_: IllegalArgumentException) {
            }
            assertFalse(what, Backup.hasStaged(ctx))
        }
        // The genuine database is taken. Service workers in the file are not.
        val s = Backup.stageRestore(ctx, stream(pack(realDb, "webview/Default/Cookies", "webview/Default/Service Worker/Database/000003.log", "webview/p3/service worker/x")), "") {}
        assertEquals(1, s.files)
        assertTrue(Backup.hasStaged(ctx))
        assertTrue(File(ctx.filesDir, "restore/webview/Default/Cookies").isFile)
        assertFalse(File(ctx.filesDir, "restore/webview/Default/Service Worker").exists())
        File(ctx.filesDir, "restore").deleteRecursively()

        // A file in the one-piece format of 0.1 that is far larger than any such backup is refused before it is held in memory.
        try {
            Backup.kind(stream("LCB1".toByteArray() + ByteArray(65 * 1024 * 1024)), "x")
            fail("an oversized old-format file must be refused")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun backupsOfEarlierVersionsAreStillReadAndSecretsAreNotShown() {
        seed()
        val db = Db.get(ctx)
        Backup.writeOldFormat = true
        val old = try { export("pw") } finally { Backup.writeOldFormat = false }
        assertEquals("LCB2", String(old, 0, 4))
        val now = export("pw")
        assertEquals("LCB3", String(now, 0, 4))
        for (bytes in listOf(old, now)) {
            assertEquals(Backup.Kind.FULL, Backup.kind(stream(bytes), "pw"))
            assertEquals(db.count().toInt(), Backup.verify(stream(bytes), "pw"))
            try {
                Backup.kind(stream(bytes), "salah")
                fail("wrong password accepted")
            } catch (_: Backup.WrongPassword) {
            }
        }
        // A password is not shown in the list, in whatever form the proxy was stored.
        assertEquals("socks5://h.example:1080", maskProxy("socks5://user:rahasia@h.example:1080"))
        assertEquals("h.example:1080", maskProxy("user:rahasia@h.example:1080"))
        assertEquals("h.example:1080", maskProxy("h.example:1080:user:rahasia"))
        assertEquals("http://h.example:1080", maskProxy("http://h.example:1080:user:rahasia"))
        assertEquals("h.example:1080", maskProxy("h.example:1080"))
        assertEquals("socks5://[::1]:1080", maskProxy("socks5://[::1]:1080"))
        assertEquals("Tanpa proxy", maskProxy(""))
        // What is copied with cookies in it is marked as a secret for the system's clipboard preview.
        assertTrue(secretClip("cookie", "auth_token=abc").description.extras.getBoolean("android.content.extra.IS_SENSITIVE"))
        // A page cannot make a profile remember hosts without end.
        val id = db.ids("")[0]
        db.addHosts(id, (0 until 12_000).map { "a$it.wild.example" })
        db.addHosts(id, (0 until 12_000).map { "b$it.wild.example" })
        assertTrue(db.hosts(id).size.toLong() <= Db.MAX_HOSTS)
        db.addHosts(id, listOf("late.example"))
        assertFalse(db.hosts(id).contains("late.example"))
        // A list of proxies that only says "no proxy" does not make profiles without one.
        val plan = Bulk.plan("Akun", "3", "direct\nnone", 0) { if (it == "direct" || it == "none") "" else "http://$it" }
        assertEquals(0, plan.profiles.size)
        assertEquals(listOf("direct", "none"), plan.bad)
    }

    @Test
    fun version01BackupsStillMergeButCannotFullRestore() {
        val json = """{"format":"litecontainer-backup","version":1,"profiles":[{"name":"A","proxy":"socks5://h:1","ua":"","home":"","cookies":[{"domain":".x.com","name":"auth_token","value":"T","path":"/","secure":true,"httpOnly":true,"hostOnly":false,"session":true}]}]}"""
        val gz = ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { it.write(json.toByteArray()) } }.toByteArray()
        // 0.1 encryption: LCB1 | salt | iv | one AES-GCM stream over the gzip.
        val salt = ByteArray(16) { it.toByte() }
        val iv = ByteArray(12) { (it + 1).toByte() }
        val key = javax.crypto.spec.SecretKeySpec(
            javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(javax.crypto.spec.PBEKeySpec("lama".toCharArray(), salt, 120_000, 256)).encoded, "AES")
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding").apply { init(javax.crypto.Cipher.ENCRYPT_MODE, key, javax.crypto.spec.GCMParameterSpec(128, iv)) }
        val enc = "LCB1".toByteArray() + salt + iv + cipher.doFinal(gz)

        assertEquals(Backup.Kind.JSON_ONLY, Backup.kind(stream(gz), ""))
        assertEquals(1, import(gz, ""))
        assertTrue(Backup.isEncrypted(stream(enc)))
        assertEquals(1, import(enc, "lama"))
        assertEquals(2L, Db.get(ctx).count())
        assertEquals("auth_token", CookieText.fromJson(Db.get(ctx).jar(2)!!.first).single().name)
        try {
            import(enc, "bukan")
            fail("wrong password on a 0.1 backup")
        } catch (_: Backup.WrongPassword) {
        }
        assertEquals(2L, Db.get(ctx).count())
        try {
            Backup.stageRestore(ctx, stream(gz), "") {}
            fail("a cookie-only backup has no site data to restore")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun bookmarksAreScopedAndTravelWithBackups() {
        val db = Db.get(ctx)
        val a = db.insert("A", "")
        val b = db.insert("B", "")
        db.addBookmark(0, "X", "https://x.com/home")
        db.addBookmark(0, "Gmail", "https://mail.google.com/")
        db.addBookmark(a, "Toko A", "https://seller.example/a")
        db.addBookmark(b, "Toko B", "https://seller.example/b")
        db.addBookmark(a, "x pribadi", "https://x.com/home")

        // Each profile sees the shared ones plus its own, never another profile's.
        assertEquals(listOf("Gmail", "Toko A", "X", "x pribadi"), db.bookmarks(a).map { it.title })
        assertEquals(listOf("Gmail", "Toko B", "X"), db.bookmarks(b).map { it.title })
        assertTrue(db.findBookmark(b, "https://seller.example/a") == null)
        assertTrue(db.findBookmark(b, "https://x.com/home")!!.shared)

        // Saving the same page again renames it instead of duplicating.
        db.addBookmark(0, "X (Twitter)", "https://x.com/home")
        assertEquals(2, db.ownBookmarks(0).size)
        assertEquals("X (Twitter)", db.findBookmark(b, "https://x.com/home")!!.title)
        db.addBookmark(a, "", "https://no-title.example/")
        assertEquals("https://no-title.example/", db.findBookmark(a, "https://no-title.example/")!!.title)

        val out = ByteArrayOutputStream()
        Backup.export(ctx, out, "pw") {}
        val bytes = out.toByteArray()

        // Deleting a profile removes its bookmarks and leaves the shared ones.
        db.delete(a)
        assertEquals(0, db.ownBookmarks(a).size)
        assertEquals(listOf("Gmail", "Toko B", "X (Twitter)"), db.bookmarks(b).map { it.title })

        // Merge import on a device that already has one of the shared bookmarks under its own title.
        wipe()
        val fresh = Db.get(ctx)
        fresh.addBookmark(0, "Judul saya", "https://x.com/home")
        assertEquals(2, import(bytes, "pw"))
        assertEquals(listOf("Gmail", "Judul saya"), fresh.ownBookmarks(0).map { it.title }.sorted())
        assertEquals(setOf("Toko A", "x pribadi", "https://no-title.example/"), fresh.ownBookmarks(1).map { it.title }.toSet())
        assertEquals(listOf("Toko B"), fresh.ownBookmarks(2).map { it.title })

        // Full restore brings the bookmarks back exactly.
        wipe()
        Backup.stageRestore(ctx, stream(bytes), "pw") {}
        assertTrue(restartApp())
        val restored = Db.get(ctx)
        assertEquals(listOf("Gmail", "https://no-title.example/", "Toko A", "X (Twitter)", "x pribadi"), restored.bookmarks(a).map { it.title })
        assertEquals(listOf("Gmail", "Toko B", "X (Twitter)"), restored.bookmarks(b).map { it.title })
    }

    @Test
    fun backupFromANewerAppIsRefusedInsteadOfBreakingStartup() {
        val db = Db.get(ctx)
        db.insert("Lama", "")
        val out = ByteArrayOutputStream()
        Backup.export(ctx, out, "pw") {}
        // The same backup, as a later app version with a newer database would have written it.
        val dbFile = ctx.getDatabasePath("lite.db")
        db.close()
        android.database.sqlite.SQLiteDatabase.openDatabase(dbFile.path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use { it.version = Db.VERSION + 1 }
        Db::class.java.getDeclaredField("inst").apply { isAccessible = true }.set(null, null)
        val newer = ByteArrayOutputStream()
        // Export copies the file as it is; opening it through Db would fail, so build the archive from the raw file.
        java.util.zip.ZipOutputStream(newer).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("backup.json"))
            zip.write("{\"format\":\"litecontainer-backup\",\"version\":2,\"profiles\":[]}".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(java.util.zip.ZipEntry("db/lite.db"))
            zip.write(dbFile.readBytes())
            zip.closeEntry()
        }
        android.database.sqlite.SQLiteDatabase.openDatabase(dbFile.path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use { it.version = Db.VERSION }
        try {
            Backup.stageRestore(ctx, stream(newer.toByteArray()), "") {}
            fail("a backup with a newer database was accepted")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!, e.message!!.contains("versi aplikasi yang lebih baru"))
        }
        assertFalse(Backup.hasStaged(ctx))
        assertFalse(Backup.applyStaged(ctx))
        assertEquals(1L, Db.get(ctx).count())
        // The untouched backup of the same data still restores.
        Backup.stageRestore(ctx, stream(out.toByteArray()), "pw") {}
        assertTrue(restartApp())
        assertEquals("Lama", Db.get(ctx).profile(1)!!.name)
    }

    @Test
    fun bulkCreationPlan() {
        // Stand-in for the Rust parser: "direct" is no proxy, anything without a port is an error.
        val normalize = { s: String -> if (s == "direct") "" else if (s.contains(':')) "http://$s" else "ERR bad proxy" }
        fun plan(count: String, proxies: String, existing: Long = 0, prefix: String = "Akun") = Bulk.plan(prefix, count, proxies, existing, normalize)

        // A number and no proxies: that many profiles without a proxy.
        val plain = plan("25", "")
        assertNull(plain.error)
        assertEquals(25, plain.profiles.size)
        assertTrue(plain.profiles.all { it.second == "" })
        assertEquals("Akun 1", plain.profiles.first().first)
        assertEquals("Akun 25", plain.profiles.last().first)
        assertEquals(0, plain.proxies)

        // Proxies and no number: one profile per proxy, numbering continues after existing profiles.
        val perProxy = plan("", "1.1.1.1:80\n\n  2.2.2.2:81  \n", existing = 40)
        assertEquals(listOf("Akun 41" to "http://1.1.1.1:80", "Akun 42" to "http://2.2.2.2:81"), perProxy.profiles)

        // More profiles than proxies: proxies take turns; no profile is left without one.
        val shared = plan("5", "1.1.1.1:80\n2.2.2.2:81")
        assertEquals(listOf("http://1.1.1.1:80", "http://2.2.2.2:81", "http://1.1.1.1:80", "http://2.2.2.2:81", "http://1.1.1.1:80"), shared.profiles.map { it.second })
        assertEquals(2, shared.proxies)
        // Fewer profiles than proxies: the first ones are used.
        assertEquals(listOf("http://1.1.1.1:80"), plan("1", "1.1.1.1:80\n2.2.2.2:81").profiles.map { it.second })

        // Bad lines are reported and skipped.
        val mixed = plan("", "1.1.1.1:80\nnot a proxy\ndirect")
        // "direct" among proxies is a line that is not a proxy; it does not make a profile without one.
        assertEquals(listOf("http://1.1.1.1:80"), mixed.profiles.map { it.second })
        assertEquals(listOf("not a proxy", "direct"), mixed.bad)
        // If every typed proxy is bad, nothing is created rather than profiles on the real IP.
        val allBad = plan("10", "oops\nnope")
        assertEquals(0, allBad.profiles.size)
        assertEquals("Tidak ada baris proxy yang valid.", allBad.error)

        // Input errors.
        assertEquals("Isi jumlah profil, atau tempel daftar proxy.", plan("", "").error)
        assertEquals("Jumlah profil minimal 1.", plan("0", "").error)
        assertEquals("Paling banyak 5000 profil sekali buat.", plan("5001", "").error)
        assertEquals("Jumlah profil harus berupa angka.", plan("12a", "").error)
        assertEquals(5000, plan("5000", "").profiles.size)
        assertEquals("Profil 1", plan("1", "", prefix = "  ").profiles[0].first)

        // Start pages as people type them.
        assertEquals("https://x.com", Bulk.home(" x.com "))
        assertEquals("https://www.google.com/search?q=a", Bulk.home("www.google.com/search?q=a"))
        assertEquals("http://192.168.1.1/admin", Bulk.home("http://192.168.1.1/admin"))
        assertEquals("HTTPS://X.com", Bulk.home("HTTPS://X.com"))
        assertEquals("", Bulk.home("   "))

        // Stored as planned, each with the start page.
        val db = Db.get(ctx)
        for ((name, proxy) in shared.profiles) db.insert(name, proxy, home = Bulk.home("x.com"))
        assertEquals(5L, db.count())
        val third = db.profile(3)!!
        assertEquals("Akun 3", third.name)
        assertEquals("http://1.1.1.1:80", third.proxy)
        assertEquals("https://x.com", third.home)
    }

    @Test
    fun openTabsAreRememberedPerProfile() {
        val db = Db.get(ctx)
        val a = db.insert("A", "")
        val b = db.insert("B", "")
        assertEquals(0, db.tabs(a).first.size)
        db.saveTabs(a, listOf(SavedTab("https://x.com/home", "Home / X"), SavedTab("https://mail.google.com/", "Gmail"), SavedTab("https://x.com/messages", "")), 1)
        db.saveTabs(b, listOf(SavedTab("https://shop.example/", "Toko")), 0)

        val (tabsA, activeA) = db.tabs(a)
        assertEquals(listOf("https://x.com/home", "https://mail.google.com/", "https://x.com/messages"), tabsA.map { it.url })
        assertEquals(listOf("Home / X", "Gmail", ""), tabsA.map { it.title })
        assertEquals(1, activeA)
        assertEquals(listOf("https://shop.example/"), db.tabs(b).first.map { it.url })

        // Saving again replaces the list; a closed tab does not come back.
        db.saveTabs(a, listOf(SavedTab("https://x.com/messages", "Pesan")), -1)
        assertEquals(listOf("Pesan"), db.tabs(a).first.map { it.title })
        assertEquals(0, db.tabs(a).second)

        // Tabs go with their profile and survive a full restore.
        val out = ByteArrayOutputStream()
        Backup.export(ctx, out, "pw") {}
        db.delete(a)
        assertEquals(0, db.tabs(a).first.size)
        assertEquals(1, db.tabs(b).first.size)
        wipe()
        Backup.stageRestore(ctx, stream(out.toByteArray()), "pw") {}
        assertTrue(restartApp())
        assertEquals(listOf("https://x.com/messages"), Db.get(ctx).tabs(a).first.map { it.url })
    }

    @Test
    fun desktopModeUserAgent() {
        val webView = "Mozilla/5.0 (Linux; Android 14; Pixel 7 Build/UQ1A.240205.002; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.6778.135 Mobile Safari/537.36"
        val desktop = Desktop.userAgent(webView)
        assertEquals("Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.6778.135 Safari/537.36", desktop)
        for (mobileMark in listOf("Mobile", "Android", "wv", "Version/4.0", "Pixel")) assertFalse("$mobileMark left in $desktop", desktop.contains(mobileMark))
        assertTrue(Desktop.userAgent("garbage").contains("Chrome/124.0.0.0"))

        // Mobile mode: the custom user agent or the WebView default ("").
        assertEquals("", Desktop.effectiveUa("", false, webView))
        assertEquals("MyUA/1", Desktop.effectiveUa(" MyUA/1 ", false, webView))
        // Desktop mode: a mobile custom user agent gives way, a desktop one is kept.
        assertEquals(desktop, Desktop.effectiveUa("", true, webView))
        assertEquals(desktop, Desktop.effectiveUa("Mozilla/5.0 (Linux; Android 13) Mobile Safari/537.36", true, webView))
        val mac = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Safari/605.1.15"
        assertEquals(mac, Desktop.effectiveUa(mac, true, webView))
        assertTrue(Desktop.VIEWPORT_JS.contains("width=1280"))
    }

    @Test
    fun sitesGroupHostsIntoWebsites() {
        assertEquals("x.com", Sites.of("x.com"))
        assertEquals("x.com", Sites.of(".api.x.com"))
        assertEquals("x.com", Sites.of("WWW.X.COM"))
        assertEquals("tokopedia.co.id", Sites.of("accounts.tokopedia.co.id"))
        assertEquals("bbc.co.uk", Sites.of("www.bbc.co.uk"))
        assertEquals("example.com.au", Sites.of("shop.example.com.au"))
        assertEquals("google.com", Sites.of("accounts.google.com"))
        assertEquals("192.168.1.10", Sites.of("192.168.1.10"))
        assertEquals("localhost", Sites.of("localhost"))
        assertTrue(Sites.contains("x.com", ".api.x.com"))
        assertTrue(Sites.contains("x.com", "x.com"))
        assertFalse("a look-alike host must not count as the site", Sites.contains("x.com", "notx.com"))
        assertFalse(Sites.contains("x.com", "x.com.evil.example"))
        // Cookies of one site never include another site's.
        val jar = listOf(
            Ck("auth_token", "A", ".x.com"), Ck("ct0", "B", "api.x.com", hostOnly = true),
            Ck("SID", "C", ".google.com"), Ck("sess", "D", "notx.com", hostOnly = true), Ck("t", "E", ".twitter.com"),
        )
        assertEquals(listOf("auth_token", "ct0"), jar.filter { it.site == "x.com" }.map { it.name })
    }

    @Test
    fun cookieTextFormatsRoundTrip() {
        val all = cookiesFor(2)
        // Cookie-Editor JSON keeps everything.
        assertEquals(all.map(::describe), CookieText.parseAny(CookieText.toJson(all), "").map(::describe))
        // Netscape cookies.txt has no SameSite column and cannot hold tabs/newlines; the rest must survive.
        val ns = CookieText.parseAny(CookieText.toNetscape(all), "")
        assertEquals(all.map { describe(Ck(it.name, it.value, it.domain, it.path, it.expires, it.secure, it.httpOnly, "", it.hostOnly)) }, ns.map(::describe))
        // Reading the lines WebView's getCookieInfo returns must give back the same cookie.
        for (c in all.filter { !it.value.contains(';') }) {
            assertEquals(describe(c), describe(CookieText.fromSetCookie(webViewLine(c), "other.example")!!))
        }
        // Bare header string takes the current site's host.
        val header = CookieText.parseAny("Cookie: a=1; b=x=y; c=", "shop.example")
        assertEquals(listOf("a|1", "b|x=y", "c|"), header.map { "${it.name}|${it.value}" })
        assertTrue(header.all { it.domain == "shop.example" && it.hostOnly })
    }

    @Test
    fun timeZoneSettingSurvivesBackupAndOldDatabasesGainIt() {
        wipe()
        var db = Db.get(ctx)
        val a = db.insert("Brasil", "socks5://u:p@br.example:1080")
        db.setTzOn(a, true)
        db.setTz(a, "America/Sao_Paulo")
        val b = db.insert("Biasa", "")
        assertEquals(false, db.profile(b)!!.tzOn)
        assertEquals("", db.profile(b)!!.tz)
        val bytes = ByteArrayOutputStream().also { Backup.export(ctx, it, "") {} }.toByteArray()
        wipe()
        db = Db.get(ctx)
        assertEquals(2, import(bytes, ""))
        val restored = db.ids("").map { db.profile(it)!! }
        assertEquals(listOf(true, false), restored.map { it.tzOn })
        assertEquals(listOf("America/Sao_Paulo", ""), restored.map { it.tz })

        // A zone name goes into a script, so only real-looking names are kept.
        for (ok in listOf("UTC", "Asia/Jakarta", "America/Argentina/Buenos_Aires", "Etc/GMT+7", "America/Port-au-Prince")) assertEquals(ok, Web.zone(ok))
        for (bad in listOf("", " ", "\");alert(1);//", "Asia/Jakarta\"", "a/b/c/d", "Asia/Ja karta", "Asia/\n", "x".repeat(65), "/Asia", "Asia/", "<script>")) assertEquals(bad, "", Web.zone(bad))
        db.setTz(db.ids("")[0], "\");alert(1);//")
        assertEquals("", db.profile(db.ids("")[0])!!.tz)
        assertEquals("Europe/Berlin", Web.zoneOf("OK\n120\nsocks5://h:1\n{\"status\":\"success\",\"timezone\":\"Europe/Berlin\"}"))
        for (reply in listOf("ERR\ntimed out", "OK\n1\n\nnot json", "OK\n1\n\n{\"timezone\":\"\\\");x\"}", "OK\n1\n\n{}", "")) assertEquals(reply, "", Web.zoneOf(reply))

        // The script shipped in the APK is found and gets the zone as its only argument.
        fun settings(script: String) = org.json.JSONObject(script.substring(script.lastIndexOf("})(") + 3, script.length - 2))
        val script = Web.guardScript(ctx, 7L, false, "America/Sao_Paulo", false)!!
        assertTrue(script.startsWith("(function prismaGuard(CFG) {") && script.endsWith(");"))
        assertEquals("America/Sao_Paulo", settings(script).getString("tz"))
        assertEquals(null, Web.guardScript(ctx, 7L, false, "\");alert(1);//", false))
        assertEquals(null, Web.guardScript(ctx, 7L, false, "", false))
        // A zone that is not a zone name never reaches the script, even when something else switches the script on.
        assertEquals("", settings(Web.guardScript(ctx, 7L, true, "\");alert(1);//", true)!!).getString("tz"))

        // Fingerprint: every profile has a number of its own, a copy of the database row keeps it through a
        // backup, and the script is told a value derived from it, never the number itself.
        wipe()
        db = Db.get(ctx)
        val one = db.insert("Satu", "")
        val two = db.insert("Dua", "")
        db.setFpOn(one, true)
        val seedOne = db.profile(one)!!.fpSeed
        assertTrue(seedOne != 0L && seedOne != db.profile(two)!!.fpSeed)
        assertEquals(listOf(true, false), listOf(db.profile(one)!!.fpOn, db.profile(two)!!.fpOn))
        val fp = settings(Web.guardScript(ctx, seedOne, false, "", true)!!)
        assertTrue(fp.getBoolean("fp") && !fp.getBoolean("rtc"))
        assertFalse(fp.toString().contains(seedOne.toString()))
        assertEquals(fp.getString("seed"), settings(Web.guardScript(ctx, seedOne, true, "UTC", true)!!).getString("seed"))
        assertTrue(fp.getString("seed") != settings(Web.guardScript(ctx, db.profile(two)!!.fpSeed, false, "", true)!!).getString("seed"))
        assertTrue(fp.getString("key") != fp.getString("seed") && fp.getString("key").length == 16)
        // Each tab remembers its own mode.
        db.saveTabs(one, listOf(SavedTab("https://d.example/", "D", true), SavedTab("https://m.example/", "M"), SavedTab("https://d2.example/", "D2", true)), 1)
        assertEquals(listOf(true, false, true), db.tabs(one).first.map { it.desktop })
        assertEquals(1, db.tabs(one).second)
        val kept = ByteArrayOutputStream().also { Backup.export(ctx, it, "") {} }.toByteArray()
        wipe()
        db = Db.get(ctx)
        assertEquals(2, import(kept, ""))
        val back = db.ids("").map { db.profile(it)!! }
        assertEquals(listOf(true, false), back.map { it.fpOn })
        assertEquals("the fingerprint must survive moving to another phone", seedOne, back[0].fpSeed)

        // A database made by 0.8.0 (schema 5) gains the two columns and keeps its rows.
        val old = android.database.sqlite.SQLiteDatabase.create(null)
        old.execSQL(
            "CREATE TABLE profiles(_id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, proxy TEXT NOT NULL DEFAULT '', ua TEXT NOT NULL DEFAULT '', " +
                "home TEXT NOT NULL DEFAULT '', last_used INTEGER NOT NULL DEFAULT 0, proxy_on INTEGER NOT NULL DEFAULT 1, desktop INTEGER NOT NULL DEFAULT 0)"
        )
        old.execSQL("INSERT INTO profiles(name, proxy) VALUES('Lama', 'http://h:1')")
        old.execSQL("INSERT INTO profiles(name, proxy, desktop) VALUES('Lama 2', '', 1)")
        old.execSQL("CREATE TABLE tabs(pid INTEGER NOT NULL, pos INTEGER NOT NULL, url TEXT NOT NULL, title TEXT NOT NULL, active INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(pid, pos)) WITHOUT ROWID")
        old.execSQL("INSERT INTO tabs(pid, pos, url, title) VALUES(1, 0, 'https://a.example/', 'a'), (2, 0, 'https://b.example/', 'b'), (2, 1, 'https://c.example/', 'c')")
        db.onUpgrade(old, 5, Db.VERSION)
        // Desktop mode used to belong to the profile; its open tabs take it over.
        old.rawQuery("SELECT pid, desktop FROM tabs ORDER BY pid, pos", null).use {
            val seen = ArrayList<String>()
            while (it.moveToNext()) seen.add("${it.getInt(0)}:${it.getInt(1)}")
            assertEquals(listOf("1:0", "2:1", "2:1"), seen)
        }
        old.rawQuery("SELECT name, tz_on, tz, fp_on, fp_seed FROM profiles ORDER BY _id", null).use {
            assertTrue(it.moveToFirst())
            assertEquals("Lama", it.getString(0))
            assertEquals(0, it.getInt(1))
            assertEquals("", it.getString(2))
            assertEquals(0, it.getInt(3))
            val first = it.getLong(4)
            assertTrue(it.moveToNext())
            assertTrue("old profiles each get a fingerprint number", first != 0L && it.getLong(4) != 0L && first != it.getLong(4))
        }
        old.close()
    }

    private fun gz(text: String) = ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { it.write(text.toByteArray()) } }.toByteArray()

    private fun clearAuto() {
        ctx.getSharedPreferences("auto-backup", Context.MODE_PRIVATE).edit().clear().commit()
        BrowserActivity.open.set(0)
    }

    @Test
    fun oneProfileTravelsAsOneFile() {
        val ids = seed()
        var db = Db.get(ctx)
        val id = ids[2]
        db.setTzOn(id, true)
        db.setTz(id, "Asia/Tokyo")
        db.setFpOn(id, true)
        db.setDesktop(id, true)
        val seedNo = db.profile(id)!!.fpSeed
        db.addBookmark(id, "Kotak masuk", "https://mail.example/")
        db.addBookmark(0, "Bersama", "https://shared.example/")
        db.saveTabs(id, listOf(SavedTab("https://a.example/", "A", true), SavedTab("https://b.example/x", "B")), 1)

        val files = listOf("", "s3cret").associateWith { pw ->
            val out = ByteArrayOutputStream()
            val s = Backup.exportProfile(ctx, id, out, pw)
            assertEquals(1, s.profiles)
            assertEquals(cookiesPerProfile, s.cookies)
            out.toByteArray()
        }
        try {
            Backup.exportProfile(ctx, 987654L, ByteArrayOutputStream(), "")
            fail("a profile that is gone cannot be exported")
        } catch (_: IllegalArgumentException) {
        }
        // Nothing of the other profiles, and none of the shared bookmarks, is in the file.
        val text = java.util.zip.GZIPInputStream(ByteArrayInputStream(files[""]!!)).readBytes().toString(Charsets.UTF_8)
        for (other in listOf("Akun 2", "user2", "p2-v", "shared.example", "home4.example")) assertFalse("the file carries '$other'", text.contains(other))
        assertTrue(text.contains("Akun 3") && text.contains("p3-v"))
        assertEquals("LCB3", String(files["s3cret"]!!, 0, 4))

        for ((pw, bytes) in files) {
            assertEquals(Backup.Kind.JSON_ONLY, Backup.kind(stream(bytes), pw))
            assertEquals(1, Backup.verify(stream(bytes), pw))
            wipe()
            db = Db.get(ctx)
            // The phone it goes to has profiles of its own, which stay as they are.
            val mine = db.insert("Sudah ada", "socks5://me:pw@1.2.3.4:1")
            if (pw.isNotEmpty()) {
                try {
                    import(bytes, "S3cret")
                    fail("wrong password")
                } catch (_: Backup.WrongPassword) {
                }
            }
            // A file cut off anywhere is refused whole.
            for (cut in 0 until bytes.size step maxOf(1, bytes.size / 80)) {
                try {
                    import(bytes.copyOf(cut), pw)
                    fail("a file cut at $cut of ${bytes.size} was accepted")
                } catch (_: Exception) {
                }
                assertEquals(1L, db.count())
            }
            assertEquals(1, import(bytes, pw))
            assertEquals(2L, db.count())
            assertEquals("Sudah ada", db.profile(mine)!!.name)
            val got = db.profile(db.lastId())!!
            assertEquals("Akun 3 é", got.name)
            assertEquals("socks5://user3:p%40ss3@10.0.0.3:1080", got.proxy)
            assertFalse(got.proxyOn)
            assertTrue(got.tzOn && got.fpOn && got.desktop)
            assertEquals("Asia/Tokyo", got.tz)
            assertEquals("the profile must look like the same device on the other phone", seedNo, got.fpSeed)
            assertEquals("https://home3.example/", got.home)
            val jar = db.jar(got.id)!!
            assertTrue("cookies wait to be written into WebView", jar.second)
            assertEquals(cookiesFor(3).map(::describe), CookieText.fromJson(jar.first).map(::describe))
            assertEquals(listOf("https://mail.example/"), db.ownBookmarks(got.id).map { it.url })
            assertTrue(db.ownBookmarks(0).isEmpty())
            val (tabs, active) = db.tabs(got.id)
            assertEquals(listOf("https://a.example/|A|true", "https://b.example/x|B|false"), tabs.map { "${it.url}|${it.title}|${it.desktop}" })
            assertEquals(1, active)
        }

        // A file is not trusted: only web pages come back as tabs, their number is capped, and
        // a file built to nest without end is refused instead of exhausting the stack.
        wipe()
        db = Db.get(ctx)
        val hostile = gz("""{"format":"prisma-backup","version":2,"profiles":[{"name":"X","proxy":"","tabs":[{"url":"javascript:alert(1)"},
            {"url":"file:///data/data/app.lite.container/databases/lite.db"},{"url":"intent://x#Intent;end"},{"url":"content://app.lite.container.files/x"},
            7,null,{"url":12},{"url":"HTTPS://ok.example/","active":true,"desktop":"yes"}]}]}""")
        assertEquals(1, import(hostile, ""))
        assertEquals(listOf("HTTPS://ok.example/"), db.tabs(db.lastId()).first.map { it.url })
        val many = gz("""{"format":"prisma-backup","profiles":[{"name":"Y","tabs":[""" + (0 until 5000).joinToString(",") { """{"url":"https://t$it.example/"}""" } + "]}]}")
        assertEquals(1, import(many, ""))
        assertEquals(100, db.tabs(db.lastId()).first.size)
        val before = db.count()
        for (deep in listOf("[".repeat(200_000), "{\"a\":".repeat(200_000), "[".repeat(40) + "]".repeat(40))) {
            try {
                import(gz("""{"format":"prisma-backup","profiles":[$deep"""), "")
                fail("endless nesting was accepted")
            } catch (_: Exception) {
            }
            assertEquals(before, db.count())
        }
        // Whole-app backups carry the tabs too.
        val tabbed = db.insert("Tab", "")
        db.saveTabs(tabbed, listOf(SavedTab("https://one.example/", "1"), SavedTab("https://two.example/", "2", true)), 0)
        val whole = ByteArrayOutputStream().also { Backup.export(ctx, it, "") {} }.toByteArray()
        assertEquals(db.count().toInt(), Backup.verify(stream(whole), ""))
        wipe()
        db = Db.get(ctx)
        import(whole, "")
        assertEquals(listOf("https://one.example/|false", "https://two.example/|true"), db.tabs(db.lastId()).first.map { "${it.url}|${it.desktop}" })
    }

    @Test
    fun scheduledBackupsRotateAndNeverLeaveHalfAFile() {
        clearAuto()
        val hour = 3_600_000L
        val day = 24 * hour
        val dir = File(ctx.cacheDir, "auto").apply { deleteRecursively(); mkdirs() }
        val folder = Monkey.DirFolder(dir)
        // Things already in the folder that are not this install's to remove.
        val foreign = mapOf("catatan.txt" to "x", "prisma-backup.lcb" to "manual", "prisma-otomatis-20200101-000000.lcb" to "from before a reinstall")
        foreign.forEach { (n, c) -> File(dir, n).writeText(c) }
        fun ours() = dir.list()!!.filter { Monkey.AUTO_NAME.matches(it) && it !in foreign }.sorted()
        fun untouched() = foreign.forEach { (n, c) -> assertEquals("$n was touched", c, File(dir, n).readText()) }
        fun check(n: Int) {
            for (f in ours()) assertEquals("$f is not a whole backup", n, Backup.verify(stream(File(dir, f).readBytes()), "pw"))
            untouched()
        }
        var now = 1_800_000_000_000L
        fun run(force: Boolean = false, abort: () -> Boolean = { false }) = AutoBackup.run(ctx, force, folder, now, abort)

        assertTrue("switched off", run() is AutoBackup.Result.NotDue)
        AutoBackup.setTree(ctx, "content://com.android.externalstorage.documents/tree/primary%3ADownload%2FPrisma")
        assertEquals("Download/Prisma", AutoBackup.folderLabel(AutoBackup.settings(ctx).tree))
        AutoBackup.folderLabel("not a folder")
        AutoBackup.save(ctx, true, 1, 3, "pw", now)
        assertTrue("an empty app must not write backups", run() is AutoBackup.Result.NotDue)
        assertTrue(ours().isEmpty())
        seed()
        val first = run()
        assertTrue(first.toString(), first is AutoBackup.Result.Done)
        assertEquals(1, ours().size)
        check(profiles)
        now += hour
        assertTrue("an hour later nothing is due", run() is AutoBackup.Result.NotDue)
        repeat(10) {
            now += day
            assertTrue(run() is AutoBackup.Result.Done)
            assertTrue("kept ${ours().size}", ours().size <= 3)
        }
        assertEquals(3, ours().size)
        check(profiles)
        val kept = ours()

        // A profile is open: wait.
        now += day
        BrowserActivity.open.set(1)
        assertTrue(run() is AutoBackup.Result.Later)
        BrowserActivity.open.set(0)
        assertEquals(kept, ours())

        // The disk fills up at any point of the file: no half file, the good ones stay.
        val size = File(dir, kept.last()).length()
        for (limit in listOf(0L, 1L, 27L, 28L, 100L, 5000L, size / 2, size * 9 / 10)) {
            folder.failAfter = limit
            val r = run()
            assertTrue("disk full after $limit bytes: $r", r is AutoBackup.Result.Failed)
            assertEquals(kept, ours())
            assertTrue(AutoBackup.settings(ctx).lastError.isNotEmpty())
            assertTrue("a failure is not retried at once", run() is AutoBackup.Result.NotDue)
            now += 2 * hour
        }
        folder.failAfter = -1
        // The file reads back damaged, or the folder is gone.
        folder.corruptRead = true
        assertTrue(run() is AutoBackup.Result.Failed)
        assertEquals(kept, ours())
        folder.corruptRead = false
        now += 2 * hour
        folder.failCreate = true
        assertTrue(run() is AutoBackup.Result.Failed)
        folder.failCreate = false
        now += 2 * hour
        // Told to stop halfway (the system took the time back).
        var asked = 0
        assertTrue(run(abort = { ++asked > 3 }) is AutoBackup.Result.Later)
        assertEquals(kept, ours())
        // The half file could not even be removed: it is noted and removed by the next run.
        folder.failAfter = 100
        folder.failDelete = true
        assertTrue(run() is AutoBackup.Result.Failed)
        assertEquals(4, ours().size)
        folder.failAfter = -1
        folder.failDelete = false
        now += 2 * hour
        val after = run()
        assertTrue(after.toString(), after is AutoBackup.Result.Done)
        assertEquals("", AutoBackup.settings(ctx).lastError)
        assertEquals(3, ours().size)
        check(profiles)
        // The app was killed while writing.
        File(dir, "prisma-otomatis-20991231-235959.lcb").writeText("half")
        ctx.getSharedPreferences("auto-backup", Context.MODE_PRIVATE).edit().putString("pending", "prisma-otomatis-20991231-235959.lcb").commit()
        now += day
        assertTrue(run() is AutoBackup.Result.Done)
        assertFalse(File(dir, "prisma-otomatis-20991231-235959.lcb").exists())
        check(profiles)
        // Old backups cannot be removed for a while: nothing is lost, and they go once they can.
        folder.failDelete = true
        repeat(2) {
            now += day
            assertTrue(run() is AutoBackup.Result.Done)
        }
        assertEquals(5, ours().size)
        folder.failDelete = false
        now += day
        assertTrue(run() is AutoBackup.Result.Done)
        assertEquals(3, ours().size)
        // The clock is set back a year: a backup is still made, and it is not the one thrown away.
        now -= 400 * day
        val back = run() as AutoBackup.Result.Done
        assertTrue(File(dir, back.file).exists())
        assertEquals(3, ours().size)
        check(profiles)
        // The user deletes backups by hand: the next run carries on.
        ours().forEach { File(dir, it).delete() }
        now += day
        assertTrue(run() is AutoBackup.Result.Done)
        assertEquals(1, ours().size)
        // Two at the same moment: never two writers, never a failure.
        val results = java.util.Collections.synchronizedList(ArrayList<AutoBackup.Result>())
        val go = java.util.concurrent.CountDownLatch(1)
        val both = (0 until 2).map { kotlin.concurrent.thread { go.await(); results.add(AutoBackup.run(ctx, true, folder, now + 5000)) } }
        go.countDown()
        both.forEach { it.join() }
        assertTrue(results.toString(), results.any { it is AutoBackup.Result.Done } && results.none { it is AutoBackup.Result.Failed })
        check(profiles)
        // The same second twice gives two names.
        assertEquals("prisma-otomatis-x", AutoBackup.freeName(emptyList(), now).take(16) + "x")
        val n1 = AutoBackup.freeName(emptyList(), now)
        val n2 = AutoBackup.freeName(listOf(n1), now)
        val n3 = AutoBackup.freeName(listOf(n1, n2), now)
        assertTrue(setOf(n1, n2, n3).size == 3 && listOf(n1, n2, n3).all { Monkey.AUTO_NAME.matches(it) })

        // The system job follows the switch.
        val jobs = ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as android.app.job.JobScheduler
        assertEquals(1, jobs.allPendingJobs.size)
        assertTrue(jobs.allPendingJobs[0].isPeriodic && jobs.allPendingJobs[0].isPersisted)
        AutoBackup.save(ctx, false, 7, 14, "", now)
        assertEquals(0, jobs.allPendingJobs.size)
        assertTrue(run() is AutoBackup.Result.NotDue)
        assertEquals(listOf(7, 14), AutoBackup.settings(ctx).let { listOf(it.days, it.keep) })

        // A warning once backups have been failing for longer than they should take, at most once a day.
        clearAuto()
        AutoBackup.setTree(ctx, "content://x/tree/primary%3AP")
        AutoBackup.save(ctx, true, 1, 3, "", now)
        assertNull(AutoBackup.warning(ctx, now + 10 * day))
        folder.failCreate = true
        now += day
        assertTrue(run() is AutoBackup.Result.Failed)
        assertNull("too early to worry", AutoBackup.warning(ctx, now))
        now += 2 * day
        assertTrue(AutoBackup.warning(ctx, now)!!.contains("Belum ada cadangan"))
        assertNull(AutoBackup.warning(ctx, now + hour))
        assertTrue(AutoBackup.warning(ctx, now + day + hour) != null)
        dir.deleteRecursively()
        clearAuto()
    }

    @Test
    fun newProfilesAreNumberedAfterTheNamesThatExist() {
        var db = Db.get(ctx)
        fun plan(prefix: String, count: String) = Bulk.plan(prefix, count, "", db.highestNumber(Bulk.name(prefix))) { it }.profiles.map { it.first }
        assertEquals(0L, db.highestNumber("Profil"))
        val five = (1..5).map { db.insert("Profil $it", "") }
        assertEquals(listOf("Profil 6", "Profil 7"), plan("", "2"))
        // Everything is deleted: numbering starts over, although the ids have moved on.
        db.deleteMany(five)
        assertEquals(0L, db.highestNumber("Profil"))
        assertEquals(listOf("Profil 1", "Profil 2", "Profil 3"), plan(" ", "3"))
        val one = db.insert("Profil 1", "")
        assertTrue("ids are not reused", one > five.last())
        assertEquals("the next one is 2, not the id after the last one", 1L, db.highestNumber("Profil"))
        // Only the last ones deleted: their numbers are free again. A gap in the middle is not filled.
        val more = (2..6).map { db.insert("Profil $it", "") }
        db.delete(more[4])
        db.delete(more[3])
        db.delete(more[0])
        assertEquals(listOf("Profil 5"), plan("Profil", "1"))
        // Each prefix counts on its own, and names that only look alike do not count.
        for (n in listOf("Akun 40", "Profil 9 lama", "Profil x", "Profilku 99", "profil 50", "Profil -3", "Profil 1.5", "Profil ", "Profil", "Profil 9999999999999999999999", "Profil  77")) db.insert(n, "")
        assertEquals(4L, db.highestNumber("Profil"))
        assertEquals(40L, db.highestNumber("Akun"))
        assertEquals(listOf("Akun 41", "Akun 42"), plan("Akun", "2"))
        assertEquals(listOf("Toko 1"), plan("Toko", "1"))
        db.insert("Profil 08", "")
        assertEquals(8L, db.highestNumber("Profil"))
        // The prefix is text, not a pattern.
        db.insert("100% 3", "")
        db.insert("Pro_il 12", "")
        assertEquals(0L, db.highestNumber("%"))
        assertEquals(3L, db.highestNumber("100%"))
        assertEquals(12L, db.highestNumber("Pro_il"))
        assertEquals(8L, db.highestNumber("Profil"))
        assertEquals(0L, db.highestNumber("Pro'fil\" --"))

        // Profiles that came from a backup count by their names too.
        wipe()
        db = Db.get(ctx)
        (1..3).map { db.insert("lama $it", "") }.also { db.deleteMany(it) }
        (1..4).forEach { db.insert("Profil $it", "") }
        val file = ByteArrayOutputStream().also { Backup.export(ctx, it, "") {} }.toByteArray()
        db.deleteMany(db.ids(""))
        import(file, "")
        assertEquals(4L, db.count())
        assertEquals(listOf("Profil 5"), plan("", "1"))

        // The "new profile" sheet proposes the same number.
        val main = org.robolectric.Robolectric.buildActivity(MainActivity::class.java).setup().get()
        Monkey.idle()
        Monkey.clickables(Monkey.content(main)).first { Monkey.label(it).contains("Baru") }.performClick()
        Monkey.idle()
        assertEquals("Profil 5", Monkey.all(Monkey.dialog()!!.window!!.decorView, android.widget.EditText::class.java).first().text.toString())
        Monkey.dialog()!!.dismiss()
        main.finish()
    }

    @Test
    fun tabCountAndLastOpenedAreShownAndTravel() {
        // ---- the wording ----
        val jakarta = java.util.TimeZone.getTimeZone("Asia/Jakarta")
        fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int) = java.util.Calendar.getInstance(jakarta).apply { clear(); set(y, mo - 1, d, h, mi, 0) }.timeInMillis
        val now = at(2026, 12, 5, 10, 0)
        fun ago(then: Long) = Ago.phrase(then, now, jakarta)
        assertEquals("baru saja", ago(now))
        assertEquals("baru saja", ago(now - 59_999))
        assertEquals("a clock that is a little ahead", "baru saja", ago(now + 30_000))
        assertEquals("1 menit lalu", ago(now - 60_000))
        assertEquals("59 menit lalu", ago(now - 3_599_999))
        assertEquals("1 jam lalu", ago(now - 3_600_000))
        assertEquals("9 jam lalu", ago(at(2026, 12, 5, 0, 30)))
        assertEquals("kemarin 23.59", ago(at(2026, 12, 4, 23, 59)))
        assertEquals("kemarin 00.05", ago(at(2026, 12, 4, 0, 5)))
        assertEquals("2 hari lalu", ago(at(2026, 12, 3, 23, 0)))
        assertEquals("6 hari lalu", ago(at(2026, 11, 29, 12, 0)))
        assertEquals("28 Nov", ago(at(2026, 11, 28, 12, 0)))
        assertEquals("1 Jan", ago(at(2026, 1, 1, 0, 0)))
        assertEquals("31 Des 2025", ago(at(2025, 12, 31, 23, 59)))
        assertEquals("a time that has not come yet is given as it is", "17 Agu 2027 08.05", ago(at(2027, 8, 17, 8, 5)))
        val night = at(2026, 12, 5, 0, 10)
        assertEquals("20 menit lalu", Ago.phrase(at(2026, 12, 4, 23, 50), night, jakarta))
        assertEquals("kemarin 22.00", Ago.phrase(at(2026, 12, 4, 22, 0), night, jakarta))
        assertEquals("the day is the user's day, not UTC's", "kemarin 16.59", Ago.phrase(at(2026, 12, 4, 23, 59), now, java.util.TimeZone.getTimeZone("UTC")))
        assertEquals("0 tab · Belum pernah dibuka", Ago.line(0, 0, false, now, jakarta))
        assertEquals("0 tab · Belum pernah dibuka", Ago.line(0, 0, true, now, jakarta))
        assertEquals("2 tab · Belum pernah dibuka", Ago.line(2, -7, false, now, jakarta))
        assertEquals("3 tab · Dibuka 1 jam lalu", Ago.line(3, now - 3_600_000, false, now, jakarta))
        assertEquals("100 tab · Terakhir dibuka baru saja", Ago.line(100, now, true, now, jakarta))
        assertEquals("1 tab · Terakhir dibuka kemarin 23.59", Ago.line(1, at(2026, 12, 4, 23, 59), true, now, jakarta))
        // Any two moments in any zone give some wording, and a past moment never reads as negative.
        val rnd = java.util.Random(3)
        val zones = listOf("Asia/Jakarta", "UTC", "America/Sao_Paulo", "Australia/Lord_Howe", "Pacific/Kiritimati", "Asia/Kathmandu", "America/St_Johns").map { java.util.TimeZone.getTimeZone(it) }
        val edge = longArrayOf(0, 1, -1, Long.MAX_VALUE, Long.MIN_VALUE, Db.MAX_TIME, -Db.MAX_TIME, now, 86_400_000L * 365 * 50)
        repeat(60_000) {
            fun moment() = when (rnd.nextInt(4)) { 0 -> edge[rnd.nextInt(edge.size)]; 1 -> rnd.nextLong(); 2 -> now - (rnd.nextLong() ushr rnd.nextInt(40)) % (86_400_000L * 800); else -> now + rnd.nextInt(200_000) - 100_000 }
            val then = moment()
            val current = moment()
            val text = Ago.phrase(then, current, zones[rnd.nextInt(zones.size)])
            assertTrue("empty for $then at $current", text.isNotBlank())
            if (then <= current) assertFalse("'$text' for $then at $current", text.contains("-") && text.contains("lalu"))
        }

        // ---- what is kept ----
        var db = Db.get(ctx)
        val a = db.insert("A", "")
        val b = db.insert("B", "socks5://h.example:1")
        val c = db.insert("C", "")
        fun rows(filter: String = ""): Map<Long, Pair<Int, Long>> = db.query(filter).use { cur ->
            LinkedHashMap<Long, Pair<Int, Long>>().apply { while (cur.moveToNext()) put(cur.getLong(0), cur.getInt(5) to cur.getLong(4)) }
        }
        assertEquals("nothing opened yet", 0L, db.latestOpened())
        assertEquals(mapOf(a to (0 to 0L), b to (0 to 0L), c to (0 to 0L)), rows())
        val two = listOf(SavedTab("https://www.google.com/", "Google"), SavedTab("https://www.facebook.com/", "Facebook", true))
        db.touch(a, 5_000)
        db.saveTabs(a, two, 1)
        assertEquals(mapOf(a to (2 to 5_000L), b to (0 to 0L), c to (0 to 0L)), rows())
        assertEquals(a, db.latestOpened())
        // The clock was set back before the next profile was opened: it is still the latest.
        db.touch(b, 1_000)
        assertEquals(b, db.latestOpened())
        assertEquals(1_000L, db.lastUsed(b))
        db.touch(c, 1_000)
        assertEquals(c, db.latestOpened())
        db.touch(a, 999)
        assertEquals(a, db.latestOpened())
        assertEquals(999L, db.lastUsed(a))
        // The count follows what was open when the profile was last left.
        db.saveTabs(a, two.take(1), 0)
        assertEquals(1, rows()[a]!!.first)
        db.saveTabs(a, emptyList(), -1)
        assertEquals(0, rows()[a]!!.first)
        db.saveTabs(b, (0 until 100).map { SavedTab("https://t$it.example/", "t") }, 7)
        db.saveTabs(a, two, 0)
        assertEquals(listOf(2, 100, 0), rows().values.map { it.first })
        assertEquals("a search shows the same numbers", mapOf(b to (100 to 1_000L)), rows("h.example"))
        // Clock values that make no sense still leave an order.
        db.touch(b, Long.MAX_VALUE)
        db.touch(c, Long.MAX_VALUE)
        assertEquals(c, db.latestOpened())
        db.touch(a, -5)
        assertEquals(a, db.latestOpened())
        assertEquals(1L, db.lastUsed(a))
        assertEquals(Db.MAX_TIME, db.lastUsed(b))
        db.touch(987_654L, 5)
        assertEquals(a, db.latestOpened())
        // The latest one is deleted: the one before it takes over, and its tabs are gone with it.
        db.delete(a)
        assertEquals(c, db.latestOpened())
        db.deleteMany(listOf(c))
        assertEquals(b, db.latestOpened())
        assertEquals(mapOf(b to (100 to Db.MAX_TIME)), rows())
        db.delete(b)
        assertEquals(0L, db.latestOpened())
        val fresh = db.insert("Baru", "")
        assertEquals("a new profile starts with nothing", mapOf(fresh to (0 to 0L)), rows())

        // ---- backups ----
        wipe()
        db = Db.get(ctx)
        val x = db.insert("X", "")
        val y = db.insert("Y", "")
        db.insert("Z", "")
        val t0 = System.currentTimeMillis()
        db.touch(x, t0 - 3 * 86_400_000L)
        db.touch(y, t0 - 3_600_000L)
        db.saveTabs(y, two, 1)
        val whole = ByteArrayOutputStream().also { Backup.export(ctx, it, "") {} }.toByteArray()
        val single = ByteArrayOutputStream().also { Backup.exportProfile(ctx, y, it, "pw") }.toByteArray()
        // Added to another phone that has a profile of its own.
        wipe()
        db = Db.get(ctx)
        val local = db.insert("Lokal", "")
        db.touch(local, t0 - 7_200_000L)
        assertEquals(3, import(whole, ""))
        val got = db.ids("").map { db.profile(it)!! }
        assertEquals(listOf("Lokal", "X", "Y", "Z"), got.map { it.name })
        assertEquals(listOf(t0 - 7_200_000L, t0 - 3 * 86_400_000L, t0 - 3_600_000L, 0L), got.map { db.lastUsed(it.id) })
        assertEquals(listOf(0, 0, 2, 0), rows().values.map { it.first })
        assertEquals("the one opened last, wherever that was", got[2].id, db.latestOpened())
        db.touch(local)
        assertEquals(local, db.latestOpened())
        assertEquals(1, import(single, "pw"))
        assertEquals(2 to (t0 - 3_600_000L), rows()[db.lastId()])
        assertEquals("an imported profile does not pass one opened here later", local, db.latestOpened())
        // A file is not trusted with the time either.
        for (v in listOf("9223372036854775807", "1e30", "-5", "\"abc\"", "null", "[1]", "{}", "true", "253402300800000", "0", "\"99999999999999999999\"", "1.5")) {
            assertEquals(1, import(gz("""{"format":"prisma-backup","profiles":[{"name":"H","lastUsed":$v}]}"""), ""))
            val u = db.lastUsed(db.lastId())
            assertTrue("lastUsed $v became $u", u in 0..System.currentTimeMillis())
        }
        db.touch(local)
        assertEquals(local, db.latestOpened())
        // A full restore brings everything back as it was.
        Backup.stageRestore(ctx, stream(whole), "") {}
        assertTrue(restartApp())
        db = Db.get(ctx)
        assertEquals(y, db.latestOpened())
        assertEquals(mapOf(x to (0 to t0 - 3 * 86_400_000L), y to (2 to t0 - 3_600_000L), y + 1 to (0 to 0L)), rows())

        // ---- a database from 0.11 (schema 8) ----
        val old = android.database.sqlite.SQLiteDatabase.create(null)
        old.execSQL(
            "CREATE TABLE profiles(_id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, proxy TEXT NOT NULL DEFAULT '', ua TEXT NOT NULL DEFAULT '', " +
                "home TEXT NOT NULL DEFAULT '', last_used INTEGER NOT NULL DEFAULT 0, proxy_on INTEGER NOT NULL DEFAULT 1, desktop INTEGER NOT NULL DEFAULT 0, " +
                "tz_on INTEGER NOT NULL DEFAULT 0, tz TEXT NOT NULL DEFAULT '', fp_on INTEGER NOT NULL DEFAULT 0, fp_seed INTEGER NOT NULL DEFAULT 0)"
        )
        for (used in listOf("0", "500", "300", "-7", "9223372036854775807")) old.execSQL("INSERT INTO profiles(name, last_used) VALUES('p', $used)")
        db.onUpgrade(old, 8, Db.VERSION)
        old.rawQuery("SELECT opened, last_used FROM profiles ORDER BY _id", null).use { cur ->
            val seen = ArrayList<String>()
            while (cur.moveToNext()) seen.add("${cur.getLong(0)}/${cur.getLong(1)}")
            assertEquals(listOf("0/0", "500/500", "300/300", "0/-7", "${Db.MAX_TIME}/9223372036854775807"), seen)
        }
        old.close()

        // ---- on the screen ----
        wipe()
        db = Db.get(ctx)
        val p1 = db.insert("Satu", "")
        val p2 = db.insert("Dua", "")
        val p3 = db.insert("Tiga", "")
        db.touch(p2, System.currentTimeMillis() - 3 * 86_400_000L)
        db.touch(p1, System.currentTimeMillis() - 5 * 60_000L - 500)
        db.saveTabs(p1, two, 0)
        val screen = org.robolectric.Robolectric.buildActivity(MainActivity::class.java).setup()
        Monkey.idle()
        fun shown(): List<List<String>> {
            val list = Monkey.all(Monkey.content(screen.get()), android.widget.ListView::class.java).single()
            return (0 until list.adapter.count).map { Monkey.texts(list.adapter.getView(it, null, list)) }
        }
        fun colour(text: String): Int {
            val list = Monkey.all(Monkey.content(screen.get()), android.widget.ListView::class.java).single()
            return (0 until list.adapter.count).firstNotNullOf { i ->
                Monkey.all(list.adapter.getView(i, null, list), android.widget.TextView::class.java).firstOrNull { it.text.toString() == text }?.currentTextColor
            }
        }
        assertTrue(shown().toString(), shown()[0].contains("2 tab · Terakhir dibuka 5 menit lalu"))
        assertTrue(shown().toString(), shown()[1].contains("0 tab · Dibuka 3 hari lalu"))
        assertTrue(shown().toString(), shown()[2].contains("0 tab · Belum pernah dibuka"))
        assertEquals("the latest one stands out", screen.get().pal.tint, colour("2 tab · Terakhir dibuka 5 menit lalu"))
        assertEquals(screen.get().pal.label2, colour("0 tab · Dibuka 3 hari lalu"))
        // The user opens the third profile, has three tabs open, and comes back to the list.
        db.touch(p3)
        db.saveTabs(p3, two + SavedTab("https://x.com/", "X"), 2)
        screen.pause().resume()
        Monkey.idle()
        assertTrue(shown().toString(), shown()[2].contains("3 tab · Terakhir dibuka baru saja"))
        assertTrue(shown().toString(), shown()[0].contains("2 tab · Dibuka 5 menit lalu"))
        assertEquals(1, shown().count { row -> row.any { it.contains("Terakhir dibuka") } })
        screen.get().finish()
    }

    @Test
    fun orderNarrowingGroupsAndProxyActions() {
        var db = Db.get(ctx)
        fun ids(show: Show = Show(), filter: String = "") = db.ids(filter, show)
        fun row(id: Long): List<String> {
            db.query("").use { c -> while (c.moveToNext()) if (c.getLong(0) == id) return (0..10).map { c.getString(it) ?: "" } }
            return emptyList()
        }
        val h1 = "socks5://h1.example:1"
        val h2 = "http://h2.example:2"
        val a = db.insert("Akun 2", h1)
        val b = db.insert("Akun 10", "")
        val c = db.insert("akun 1", h2)
        val d = db.insert("Beta", h1)
        val e = db.insert("Akun 007", "")

        // ---- order ----
        assertEquals(listOf(a, b, c, d, e), ids())
        assertEquals("a number at the end counts as a number", listOf(c, a, e, b, d), ids(Show(Show.Sort.Name)))
        db.touch(b, 100)
        db.touch(d, 50)
        assertEquals("opened last comes first, never opened keep their order", listOf(d, b, a, c, e), ids(Show(Show.Sort.Opened)))
        val tab = SavedTab("https://t.example/", "t")
        db.saveTabs(c, listOf(tab, tab, tab), 0)
        db.saveTabs(a, listOf(tab), 0)
        assertEquals(listOf(c, a, b, d, e), ids(Show(Show.Sort.Tabs)))
        // The cursor of the list is in the same order as the ids.
        for (sort in Show.Sort.values()) for (only in Show.Only.values()) {
            val show = Show(sort, only)
            assertEquals("$sort $only", ids(show), db.query("", show).use { cur -> ArrayList<Long>().apply { while (cur.moveToNext()) add(cur.getLong(0)) } })
        }

        // ---- narrowing ----
        assertEquals(listOf(a, c, e), ids(Show(only = Show.Only.Never)))
        assertEquals(listOf(a, c), ids(Show(only = Show.Only.Tabs)))
        assertEquals(listOf(b, e), ids(Show(only = Show.Only.NoProxy)))
        db.setProxyOn(d, false)
        assertEquals(listOf(d), ids(Show(only = Show.Only.ProxyOff)))
        assertTrue(ids(Show(only = Show.Only.Dead)).isEmpty() && ids(Show(only = Show.Only.Slow)).isEmpty())

        // ---- what a check found ----
        db.setCheck(h1, ProxyCheck.DEAD, 0, "")
        assertEquals("every profile with that proxy", listOf(a, d), ids(Show(only = Show.Only.Dead)))
        db.setCheck(h2, ProxyCheck.SLOW, 4200, "us")
        assertEquals(listOf(c), ids(Show(only = Show.Only.Slow)))
        assertEquals(listOf("2", "4200", "US"), row(c).subList(8, 11))
        db.setCheck("", ProxyCheck.OK, 5, "ID")
        assertEquals("a profile without a proxy is never marked", listOf("0", "0", ""), row(b).subList(8, 11))
        db.setCheck(h1, ProxyCheck.OK, 300, "id")
        assertEquals("connected and fast, slow, unchecked", listOf(a, d, c, b, e), ids(Show(Show.Sort.Speed)))
        db.setCheck(h1, 99, -4, "Indonesia", Long.MAX_VALUE)
        assertEquals("nonsense is kept within bounds", listOf("3", "0", ""), row(a).subList(8, 11))
        db.setCheck(h1, ProxyCheck.OK, 300, "ID")
        // The result belongs to the proxy that was tried.
        db.update(a, "Akun 2", h1, "", "")
        assertEquals("1", row(a)[8])
        db.update(a, "Akun 2", "socks5://lain.example:9", "", "")
        assertEquals(listOf("0", "0", ""), row(a).subList(8, 11))
        assertEquals("1", row(d)[8])
        db.setTz(d, "Asia/Jakarta")
        db.setProxies(listOf(d to h1))
        assertEquals("the same proxy again changes nothing", "Asia/Jakarta" to "1", db.profile(d)!!.tz to row(d)[8])
        db.setProxies(listOf(d to "http://baru.example:8", 987_654L to "http://x.example:1", b to "http://b.example:3"))
        assertEquals(listOf("http://baru.example:8", "", "0"), listOf(db.profile(d)!!.proxy, db.profile(d)!!.tz, row(d)[8]))
        assertFalse("the switch is left as the user had it", db.profile(d)!!.proxyOn)
        assertEquals("http://b.example:3", db.profile(b)!!.proxy)
        assertEquals("in the order asked, each once, none for a profile without one", listOf("http://baru.example:8", "socks5://lain.example:9", h2), db.proxiesOf(listOf(d, a, e, c, a, 424_242L)))
        assertTrue(db.proxiesOf(emptyList()).isEmpty())

        // ---- groups ----
        val g1 = db.addGroup("  Toko  ", 3)
        assertTrue(g1 > 0)
        assertEquals("the same name in other capitals is the same group", g1, db.addGroup("toko", 5))
        assertEquals(0L, db.addGroup("   ", 1))
        db.setGroup(listOf(a, b), g1)
        assertEquals(listOf(a, b), ids(Show(group = g1)))
        assertEquals(listOf(c, d, e), ids(Show(group = 0)))
        assertEquals(listOf("Toko", "3"), row(a).subList(6, 8))
        assertEquals(listOf("", "0"), row(c).subList(6, 8))
        assertEquals(listOf("Toko" to 2), db.groups().map { it.name to it.size })
        db.setGroup(listOf(c), 9_999)
        assertEquals("a group that does not exist is no group", 0L, db.groupOf(c))
        db.updateGroup(g1, "Toko A", -1)
        assertEquals("Toko A" to 7, db.group(g1)!!.let { it.name to it.color })
        db.updateGroup(g1, "   ", 2)
        assertEquals("Toko A", db.group(g1)!!.name)
        assertEquals("search, narrowing, group and order together", listOf(b), ids(Show(Show.Sort.Name, Show.Only.NoProxy.takeIf { false } ?: Show.Only.All, g1), "akun 10"))
        assertEquals(listOf(a), ids(Show(Show.Sort.Name, Show.Only.Tabs, g1), "AKUN"))
        val g2 = db.addGroup("x".repeat(500), 1)
        assertEquals(40, db.group(g2)!!.name.length)
        db.deleteGroup(g1)
        assertEquals(listOf(0L, 0L), listOf(db.groupOf(a), db.groupOf(b)))
        assertEquals(null, db.group(g1))
        assertEquals(5L, db.count())
        db.deleteGroup(g2)
        repeat(Db.MAX_GROUPS + 20) { db.addGroup("G$it", it) }
        assertEquals(Db.MAX_GROUPS, db.groups().size)
        assertEquals(0L, db.addGroup("Satu lagi", 0))
        assertTrue("one that exists is still found when the table is full", db.addGroup("g5", 0) > 0)
        assertTrue(db.groups().all { it.color in 0..7 })

        // ---- tabs of many ----
        db.clearTabs(listOf(c, 12_345L))
        assertTrue(db.tabs(c).first.isEmpty())
        assertEquals(1, db.tabs(a).first.size)
        db.clearTabs(emptyList())

        // ---- new proxies for many ----
        val norm = { s: String -> if (s.startsWith("bad")) "ERR x" else if (s == "direct") "" else s }
        Bulk.spread(5, "p1\n\nbad1\n  p2  \ndirect\n", norm).let {
            assertEquals(listOf("p1", "p2", "p1", "p2", "p1"), it.proxies)
            assertEquals(listOf("bad1", "direct") to 2, it.bad to it.given)
            assertEquals(null, it.error)
        }
        assertEquals(listOf("p1") to 3, Bulk.spread(1, "p1\np2\np3", norm).let { it.proxies to it.given })
        assertEquals("Tempel minimal satu proxy.", Bulk.spread(3, " \n\n", norm).error)
        assertEquals("a list with nothing usable must not strip the proxies", "Tidak ada baris proxy yang valid.", Bulk.spread(3, "bad\ndirect", norm).error)
        assertTrue(Bulk.spread(0, "p1", norm).let { it.proxies.isEmpty() && it.error == null })
        assertTrue(Bulk.spread(-9, "p1", norm).proxies.isEmpty())
        assertEquals(1, Bulk.spread(2, "y".repeat(Db.MAX_PROXY + 1) + "\nok", norm).bad.size)

        // ---- reading a reply ----
        fun read(s: String?) = ProxyCheck.read(s).let { Triple(it.state, it.ms, it.country) }
        assertEquals(Triple(ProxyCheck.OK, 320, "ID"), read("OK\n320\nsocks5://h:1\n{\"countryCode\":\"id\"}"))
        assertEquals(Triple(ProxyCheck.OK, 2999, ""), read("OK\n2999\nx\n{}"))
        assertEquals(Triple(ProxyCheck.SLOW, 3000, ""), read("OK\n3000\nx\n{\"countryCode\":\"IDN\"}"))
        assertEquals(Triple(ProxyCheck.OK, 12, ""), read("OK\n12\nx\nnot json"))
        assertEquals(Triple(ProxyCheck.OK, 0, ""), read("OK\n-5\nx\n{}"))
        for (bad in listOf(null, "", "OK", "OK\n12", "OK\n12\nx", "ERR\ntimeout", "ERR\na\nb\nc", "OK\nabc\nx\n{}", "OK\n99999999999999999999\nx\n{}", "ok\n1\nx\n{}", "\u0000", "OK\n\n\n")) {
            assertEquals("reply $bad", Triple(ProxyCheck.DEAD, 0, ""), read(bad))
        }
        assertEquals("ID · 320 ms", ProxyCheck.label(ProxyCheck.OK, 320, "ID"))
        assertEquals("999 ms", ProxyCheck.label(ProxyCheck.OK, 999, ""))
        assertEquals("1,0 dtk", ProxyCheck.label(ProxyCheck.OK, 1000, "??"))
        assertEquals("Lambat · US · 4,2 dtk", ProxyCheck.label(ProxyCheck.SLOW, 4250, "us"))
        assertEquals("Tidak tersambung", ProxyCheck.label(ProxyCheck.DEAD, 77, "ID"))
        assertEquals(listOf("", "", ""), listOf(ProxyCheck.label(0, 5, "ID"), ProxyCheck.label(7, 5, "ID"), ProxyCheck.label(-1, 5, "ID")))
        assertEquals("0 ms", ProxyCheck.label(ProxyCheck.OK, -5, ""))

        // ---- many at once ----
        val live = java.util.concurrent.atomic.AtomicInteger()
        val peak = java.util.concurrent.atomic.AtomicInteger()
        ProxyCheck.probe = { p, _ ->
            val n = live.incrementAndGet()
            peak.accumulateAndGet(n) { x, y -> maxOf(x, y) }
            Thread.sleep(2)
            live.decrementAndGet()
            when {
                p.endsWith("7:1") -> throw IllegalStateException("boom")
                p.endsWith("3:1") -> "ERR\nrefused"
                else -> "OK\n40\n$p\n{\"countryCode\":\"sg\"}"
            }
        }
        val many = (0 until 300).map { "socks5://h$it:1" }
        val seen = java.util.concurrent.ConcurrentHashMap<String, Int>()
        val states = java.util.concurrent.ConcurrentHashMap<String, Int>()
        val ends = java.util.concurrent.atomic.AtomicInteger()
        var latch = java.util.concurrent.CountDownLatch(1)
        ProxyCheck.start(many, { p, r ->
            seen.merge(p, 1) { x, y -> x + y }
            states[p] = r.state
            if (p.endsWith("9:1")) throw IllegalStateException("the listener fails")
        }) { ends.incrementAndGet(); latch.countDown() }
        assertTrue(latch.await(60, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(many.toSet(), seen.keys.toSet())
        assertTrue("each exactly once", seen.values.all { it == 1 })
        assertTrue("at most ${ProxyCheck.WORKERS} at a time, was ${peak.get()}", peak.get() in 2..ProxyCheck.WORKERS)
        assertEquals(60, states.values.count { it == ProxyCheck.DEAD })
        assertEquals(240, states.values.count { it == ProxyCheck.OK })
        Thread.sleep(100)
        assertEquals("the end is reported once", 1, ends.get())
        // Nothing to check ends at once.
        ends.set(0)
        ProxyCheck.start(emptyList(), { _, _ -> error("nothing to report") }) { ends.incrementAndGet() }
        assertEquals(1, ends.get())
        // Stopping reports the end without waiting for the probes under way.
        ProxyCheck.probe = { _, _ -> Thread.sleep(300); "ERR\nslow" }
        seen.clear()
        ends.set(0)
        latch = java.util.concurrent.CountDownLatch(1)
        val t0 = System.nanoTime()
        val run = ProxyCheck.start((0 until 1000).map { "http://s$it:1" }, { p, _ -> seen[p] = 1 }) { ends.incrementAndGet(); latch.countDown() }
        Thread.sleep(50)
        run.cancel()
        run.cancel()
        assertTrue(latch.await(5, java.util.concurrent.TimeUnit.SECONDS))
        assertTrue("stopping took ${(System.nanoTime() - t0) / 1_000_000} ms", System.nanoTime() - t0 < 250_000_000L)
        Thread.sleep(700)
        assertEquals(1, ends.get())
        assertTrue("nothing is reported after stopping: ${seen.size}", seen.isEmpty())

        // ---- backups ----
        wipe()
        db = Db.get(ctx)
        val x = db.insert("X", h1)
        db.insert("Y", "")
        val klien = db.addGroup("Klien A", 5)
        db.setGroup(listOf(x), klien)
        db.setCheck(h1, ProxyCheck.OK, 200, "ID")
        val whole = ByteArrayOutputStream().also { Backup.export(ctx, it, "") {} }.toByteArray()
        val single = ByteArrayOutputStream().also { Backup.exportProfile(ctx, x, it, "pw") }.toByteArray()
        wipe()
        db = Db.get(ctx)
        val local = db.addGroup("klien a", 2)
        assertEquals(2, import(whole, ""))
        assertEquals(1, import(single, "pw"))
        assertEquals("joined to the group of that name here, which keeps its colour", listOf("klien a" to 2), db.groups().map { it.name to it.color })
        assertEquals(listOf(local, 0L, local), db.ids("").map { db.groupOf(it) })
        assertEquals("a check made on another phone says nothing about this one", listOf("0", "0", ""), row(db.ids("")[0]).subList(8, 11))
        // A group is made when this device has none of that name.
        wipe()
        db = Db.get(ctx)
        assertEquals(1, import(single, "pw"))
        assertEquals(listOf("Klien A" to 5), db.groups().map { it.name to it.color })
        // A file is not trusted with the group either.
        for (v in listOf("123", "\"\"", "\"   \"", "null", "[\"a\"]", "{}", "true", "\"" + "z".repeat(5000) + "\"")) {
            for (colour in listOf("\"zz\"", "1e30", "-9", "null", "99")) {
                assertEquals(1, import(gz("""{"format":"prisma-backup","profiles":[{"name":"H","group":$v,"groupColor":$colour}]}"""), ""))
            }
        }
        assertEquals(listOf("Klien A", "z".repeat(40)), db.groups().map { it.name })
        assertTrue(db.groups().all { it.color in 0..7 })
        // A full restore brings groups back as they were.
        Backup.stageRestore(ctx, stream(whole), "") {}
        assertTrue(restartApp())
        db = Db.get(ctx)
        assertEquals(listOf("Klien A" to 1), db.groups().map { it.name to it.size })
        assertEquals(listOf("Klien A", "5"), row(1).subList(6, 8))

        // ---- a database from 0.12 (schema 9) ----
        val old = android.database.sqlite.SQLiteDatabase.create(null)
        old.execSQL(
            "CREATE TABLE profiles(_id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, proxy TEXT NOT NULL DEFAULT '', ua TEXT NOT NULL DEFAULT '', " +
                "home TEXT NOT NULL DEFAULT '', last_used INTEGER NOT NULL DEFAULT 0, proxy_on INTEGER NOT NULL DEFAULT 1, desktop INTEGER NOT NULL DEFAULT 0, " +
                "tz_on INTEGER NOT NULL DEFAULT 0, tz TEXT NOT NULL DEFAULT '', fp_on INTEGER NOT NULL DEFAULT 0, fp_seed INTEGER NOT NULL DEFAULT 0, opened INTEGER NOT NULL DEFAULT 0)"
        )
        old.execSQL("INSERT INTO profiles(name, proxy, last_used, opened) VALUES('Lama', 'http://h:1', 77, 77)")
        db.onUpgrade(old, 9, Db.VERSION)
        old.rawQuery("SELECT name, last_used, opened, grp, px_state, px_ms, px_cc, px_at, (SELECT COUNT(*) FROM groups) FROM profiles", null).use { cur ->
            assertTrue(cur.moveToFirst())
            assertEquals(listOf("Lama", "77", "77", "0", "0", "0", "", "0", "0"), (0..8).map { cur.getString(it) })
        }
        old.close()

        // ---- on the screen ----
        wipe()
        db = Db.get(ctx)
        val p1 = db.insert("Satu", h1)
        db.insert("Dua", "")
        val p3 = db.insert("Tiga", h2)
        db.setGroup(listOf(p1), db.addGroup("Toko", 2))
        db.setCheck(h1, ProxyCheck.OK, 320, "ID")
        db.setCheck(h2, ProxyCheck.DEAD, 0, "")
        val calls = java.util.concurrent.ConcurrentLinkedQueue<String>()
        ProxyCheck.probe = { p, _ -> calls.add(p); "OK\n150\n$p\n{\"countryCode\":\"sg\"}" }
        val screen = org.robolectric.Robolectric.buildActivity(MainActivity::class.java).setup()
        Monkey.idle()
        fun list() = Monkey.all(Monkey.content(screen.get()), android.widget.ListView::class.java).single()
        fun rows() = (0 until list().adapter.count).map { Monkey.texts(list().adapter.getView(it, null, list())) }
        fun sheet() = Monkey.dialog()!!.window!!.decorView
        fun tap(root: View, label: String) {
            val v = Monkey.all(root, android.widget.TextView::class.java).firstOrNull { it.text.toString() == label } ?: error("no '$label' in ${Monkey.texts(root)}")
            var target: View? = v
            while (target != null && !target.hasOnClickListeners()) target = target.parent as? View
            (target ?: error("'$label' is not clickable")).performClick()
            Monkey.idle()
        }
        fun described(root: View, what: String) = Monkey.all(root, View::class.java).first { it.contentDescription?.toString() == what }
        assertEquals(listOf("Satu", "Toko"), rows()[0].subList(1, 3))
        assertTrue(rows().toString(), rows()[0].any { it.startsWith("ID · 320 ms · ") })
        assertTrue(rows().toString(), rows()[1].contains("Tanpa proxy"))
        assertTrue(rows().toString(), rows()[2].any { it.startsWith("Tidak tersambung · ") })
        // The three dots open the menu a long press opens.
        described(list().adapter.getView(1, null, list()), "Pengaturan profil").performClick()
        Monkey.idle()
        assertTrue(Monkey.texts(sheet()).toString(), Monkey.texts(sheet()).containsAll(listOf("Dua", "Buka", "Edit", "Cookie", "Pindahkan ke grup", "Tutup semua tab", "Hapus profil")))
        tap(sheet(), "Pindahkan ke grup")
        tap(sheet(), "Toko")
        assertEquals(listOf("Dua", "Toko"), rows()[1].subList(1, 3))
        // Order: a menu that drops down from the button, with a tick on the one in use.
        fun menu() = Dropdown.current!!.view
        fun ticked() = Monkey.all(menu(), View::class.java).mapNotNull { it.contentDescription?.toString() }.filter { it.endsWith(", dipilih") }
        assertFalse("nothing is narrowed, so no pill is shown", Monkey.all(Monkey.content(screen.get()), View::class.java).any { it.contentDescription?.startsWith("Hapus saringan") == true })
        described(Monkey.content(screen.get()), "Urut dan saring").performClick()
        Monkey.idle()
        assertTrue(Monkey.texts(menu()).toString(), Monkey.texts(menu()).containsAll(listOf("URUTKAN") + Show.Sort.values().map { it.label } + listOf("TAMPILKAN", "GRUP")))
        assertEquals(listOf("Dibuat (terlama dulu), dipilih", "Semua profil, dipilih", "Semua grup, dipilih"), ticked())
        tap(menu(), "Nama (A → Z)")
        assertEquals("the menu closes when something is chosen", null, Dropdown.current)
        assertEquals(listOf("Dua", "Satu", "Tiga"), rows().map { it[1] })
        described(Monkey.content(screen.get()), "Urut dan saring").performClick()
        Monkey.idle()
        assertEquals("Nama (A → Z), dipilih", ticked().first())
        tap(menu(), "Dibuat (terbaru dulu)")
        assertEquals(listOf("Tiga", "Dua", "Satu"), rows().map { it[1] })
        described(Monkey.content(screen.get()), "Urut dan saring").performClick()
        Monkey.idle()
        tap(menu(), "Nama (A → Z)")
        // Group, from the same menu. What narrows the list is shown as a pill that undoes it.
        described(Monkey.content(screen.get()), "Urut dan saring").performClick()
        Monkey.idle()
        assertTrue(Monkey.texts(menu()).toString(), Monkey.texts(menu()).containsAll(listOf("TAMPILKAN", "Semua profil", "GRUP", "Semua grup", "Toko (2)", "Tanpa grup", "Kelola grup…")))
        assertEquals(listOf("Nama (A → Z), dipilih", "Semua profil, dipilih", "Semua grup, dipilih"), ticked())
        tap(menu(), "Toko (2)")
        assertEquals(listOf("Dua", "Satu"), rows().map { it[1] })
        assertTrue(Monkey.texts(Monkey.content(screen.get())).containsAll(listOf("Grup: Toko", "2 dari 3 profil")))
        described(Monkey.content(screen.get()), "Hapus saringan: Grup: Toko").performClick()
        Monkey.idle()
        assertEquals(3, rows().size)
        assertFalse(Monkey.texts(Monkey.content(screen.get())).contains("Grup: Toko"))
        // Opening the menu again replaces the one that is open; leaving the screen closes it.
        described(Monkey.content(screen.get()), "Urut dan saring").performClick()
        described(Monkey.content(screen.get()), "Urut dan saring").performClick()
        Monkey.idle()
        assertTrue(Dropdown.current != null)
        screen.pause()
        assertEquals(null, Dropdown.current)
        screen.resume()
        Monkey.idle()
        // Narrowing, then a check of what is shown.
        described(Monkey.content(screen.get()), "Urut dan saring").performClick()
        Monkey.idle()
        tap(menu(), "Proxy tidak tersambung")
        assertEquals(listOf("Tiga"), rows().map { it[1] })
        assertTrue(Monkey.texts(Monkey.content(screen.get())).containsAll(listOf("Proxy tidak tersambung", "1 dari 3 profil")))
        described(Monkey.content(screen.get()), "Cek proxy").performClick()
        Monkey.idle()
        assertTrue(Monkey.texts(sheet()).toString(), Monkey.texts(sheet()).contains("Cek 1 proxy?"))
        tap(sheet(), "Mulai cek")
        var waited = 0
        while (!Monkey.texts(sheet()).contains("Cek proxy selesai") && waited++ < 500) {
            Thread.sleep(10)
            Monkey.idle()
        }
        assertTrue(Monkey.texts(sheet()).toString(), Monkey.texts(sheet()).contains("1 tersambung · 0 lambat · 0 tidak tersambung"))
        assertEquals("only the proxy of the profile shown was tried", listOf(h2), calls.toList())
        assertEquals(listOf("1", "150", "SG"), row(p3).subList(8, 11))
        tap(sheet(), "Tutup")
        assertTrue("it is no longer among the unconnected", rows().isEmpty())
        // The order is remembered the next time the list is opened; the narrowing is not.
        screen.get().finish()
        val again = org.robolectric.Robolectric.buildActivity(MainActivity::class.java).setup()
        Monkey.idle()
        assertTrue(Monkey.texts(Monkey.content(again.get())).contains("3 profil"))
        assertFalse(Monkey.all(Monkey.content(again.get()), View::class.java).any { it.contentDescription?.startsWith("Hapus saringan") == true })
        described(Monkey.content(again.get()), "Urut dan saring").performClick()
        Monkey.idle()
        assertEquals("Nama (A → Z), dipilih", ticked().first())
        Dropdown.close()
        again.get().finish()
        ProxyCheck.probe = { _, _ -> "ERR\nuji" }
    }

    @Test
    fun storageIsMeasuredAndKeptUnderACeiling() {
        val cache = File(ctx.cacheDir, "WebView")
        val data = ctx.getDir("webview", Context.MODE_PRIVATE)
        cache.deleteRecursively()
        data.deleteRecursively()
        fun make(root: File, path: String, kb: Int, age: Long): File = File(root, path).apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(kb * 1024))
            setLastModified(System.currentTimeMillis() - age * 86_400_000L)
        }
        fun seed() {
            cache.deleteRecursively()
            data.deleteRecursively()
            // Page caches: one folder per profile, last used 9, 5 and 1 days ago.
            make(cache, "Profile 1/HTTP Cache/Cache_Data/a", 400, 9)
            make(cache, "Profile 1/HTTP Cache/Cache_Data/b", 100, 30)
            make(cache, "Profile 2/HTTP Cache/Cache_Data/a", 300, 5)
            make(cache, "Profile 3/HTTP Cache/Cache_Data/a", 200, 1)
            // What sites keep, with rebuilt folders in between.
            make(data, "Profile 1/Cookies", 20, 9)
            make(data, "Profile 1/Local Storage/leveldb/000003.log", 30, 9)
            make(data, "Profile 1/IndexedDB/https_x.com_0.indexeddb.leveldb/1.ldb", 40, 9)
            make(data, "Profile 1/Service Worker/CacheStorage/abc/index", 50, 9)
            make(data, "Profile 1/Service Worker/ScriptCache/index", 10, 9)
            make(data, "Profile 1/GPUCache/data_1", 60, 20)
            make(data, "Profile 1/Code Cache/js/index", 70, 3)
            make(data, "Profile 2/Cookies", 20, 5)
            make(data, "Profile 2/cache/x", 80, 40)
            make(data, "Local State", 5, 1)
        }
        val kept = listOf("Profile 1/Cookies", "Profile 1/Local Storage/leveldb/000003.log", "Profile 1/IndexedDB/https_x.com_0.indexeddb.leveldb/1.ldb", "Profile 1/Service Worker/CacheStorage/abc/index", "Profile 1/Service Worker/ScriptCache/index", "Profile 2/Cookies", "Local State")
        fun siteDataWhole() = kept.all { File(data, it).isFile }
        val kb = 1024L

        seed()
        val u = Storage.usage(ctx)
        assertEquals("page caches and rebuilt folders", (400 + 100 + 300 + 200 + 60 + 70 + 80) * kb, u.cache)
        assertEquals("logins and site storage", (20 + 30 + 40 + 50 + 10 + 20 + 5) * kb, u.site)
        assertEquals(u.site + u.cache + u.database + u.other, u.total)

        // Under the ceiling: nothing is touched.
        assertEquals(0L, Storage.trim(ctx, 2000 * kb))
        assertEquals((1210) * kb, Storage.usage(ctx).cache)
        // Over it: the least recently used go first, and only as many as needed.
        // By newest file: data/Profile 2/cache (40 d), GPUCache (20), cache/Profile 1 (9), cache/Profile 2 (5), Code Cache (3), cache/Profile 3 (1).
        assertEquals((80 + 60 + 500) * kb, Storage.trim(ctx, 600 * kb))
        assertFalse(File(data, "Profile 2/cache").exists() || File(data, "Profile 1/GPUCache").exists() || File(cache, "Profile 1").exists())
        assertTrue(File(cache, "Profile 2/HTTP Cache/Cache_Data/a").isFile && File(data, "Profile 1/Code Cache/js/index").isFile && File(cache, "Profile 3/HTTP Cache/Cache_Data/a").isFile)
        assertTrue("logins and site data are never deleted", siteDataWhole())
        assertEquals(570 * kb, Storage.usage(ctx).cache)
        // A ceiling of nothing empties every cache and still leaves the site data.
        assertEquals(570 * kb, Storage.trim(ctx, 0))
        assertEquals(0L, Storage.usage(ctx).cache)
        assertTrue(siteDataWhole())
        assertEquals((20 + 30 + 40 + 50 + 10 + 20 + 5) * kb, Storage.usage(ctx).site)
        // Nothing there at all.
        cache.deleteRecursively()
        data.deleteRecursively()
        assertEquals(0L, Storage.trim(ctx, 0))
        assertEquals(0L, Storage.usage(ctx).cache)

        // Told to stop before it starts: nothing is deleted.
        seed()
        assertEquals(0L, Storage.trim(ctx, 0) { true })
        assertEquals(1210 * kb, Storage.usage(ctx).cache)
        // Stopped part of the way: whatever it had not reached is whole, and the site data always is.
        var asked = 0
        Storage.trim(ctx, 0) { ++asked > 60 }
        assertTrue(siteDataWhole())

        // A link out of the cache is removed as a link; what it points at is not followed.
        seed()
        val precious = make(ctx.filesDir, "precious/keep.txt", 1, 0)
        java.nio.file.Files.createSymbolicLink(File(cache, "Profile 1/out").toPath(), precious.parentFile!!.toPath())
        java.nio.file.Files.createSymbolicLink(File(data, "Profile 1/GPUCache/out").toPath(), File(data, "Profile 1/Cookies").toPath())
        assertEquals("a link adds nothing to the count", 1210 * kb, Storage.usage(ctx).cache)
        Storage.trim(ctx, 0)
        assertTrue(precious.isFile && siteDataWhole())
        assertFalse(File(cache, "Profile 1").exists())
        precious.parentFile!!.deleteRecursively()

        // The ceiling the user chose.
        assertEquals(Storage.DEFAULT_LIMIT, Storage.limit(ctx))
        for (mb in Storage.LIMITS) {
            Storage.setLimit(ctx, mb)
            assertEquals(mb, Storage.limit(ctx))
        }
        Storage.setLimit(ctx, 7)
        assertEquals(Storage.DEFAULT_LIMIT, Storage.limit(ctx))
        ctx.getSharedPreferences("storage", Context.MODE_PRIVATE).edit().putInt("limit", -5).commit()
        assertEquals(Storage.DEFAULT_LIMIT, Storage.limit(ctx))

        // At the start of the app. Asked to clear: done there and then, once.
        seed()
        Storage.askClear(ctx)
        Storage.atStart(ctx)
        assertEquals(0L, Storage.usage(ctx).cache)
        assertTrue(siteDataWhole())
        seed()
        Storage.setLimit(ctx, 0)
        Storage.atStart(ctx)
        Storage.settle()
        assertEquals("no ceiling, and the request to clear was used up", 1210 * kb, Storage.usage(ctx).cache)
        // With a ceiling the work is done on its own thread; whoever needs WebView waits for it.
        make(cache, "Profile 9/HTTP Cache/big", 150 * 1024, 60)
        Storage.setLimit(ctx, 100)
        val ran = java.util.concurrent.CountDownLatch(1)
        Storage.atStart(ctx)
        Storage.afterTrim { ran.countDown() }
        assertTrue(ran.await(20, java.util.concurrent.TimeUnit.SECONDS))
        Storage.settle()
        assertFalse("the oldest and largest went", File(cache, "Profile 9").exists())
        assertEquals(1210 * kb, Storage.usage(ctx).cache)
        var later = false
        Storage.afterTrim { later = true }
        assertTrue("with nothing under way it runs at once", later)
        // Stopped while under way: settle returns, and nothing but caches was touched.
        repeat(40) { p -> repeat(40) { f -> make(cache, "Profile ${100 + p}/HTTP Cache/f$f", 1, 60) } }
        make(cache, "Profile 9/HTTP Cache/big", 150 * 1024, 90)
        Storage.atStart(ctx)
        Storage.settle()
        Storage.settle()
        assertTrue(siteDataWhole())
        Storage.setLimit(ctx, Storage.DEFAULT_LIMIT)
        cache.deleteRecursively()
        data.deleteRecursively()

        // Sizes as they are shown.
        assertEquals(listOf("0 KB", "1 KB", "1 KB", "2 KB", "1024 KB", "1,0 MB", "1,5 MB", "300,0 MB", "1,0 GB", "2,5 GB", "0 KB"),
            listOf(0L, 1L, 1024L, 1025L, 1024 * 1024L - 1, 1024 * 1024L, 1536 * 1024L, 300 * 1024 * 1024L, 1024L * 1024 * 1024, 2560L * 1024 * 1024, -5L).map { Storage.size(it) })

        // The database gives back the space of deleted profiles.
        wipe()
        var db = Db.get(ctx)
        val file = ctx.getDatabasePath("lite.db")
        fun onDisk(): Long {
            db.readableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
            return file.length()
        }
        val jar = CookieText.toJson((0 until 40).map { Ck("c$it", "v".repeat(60) + it, ".s$it.example", expires = 1_900_000_000, secure = true) })
        db.writableDatabase.beginTransaction()
        val made = (1..1500).map { n -> db.insert("Akun $n", "socks5://u$n:p@h$n.example:1080").also { db.setJar(it, jar, false); db.saveTabs(it, listOf(SavedTab("https://x.com/$n", "X")), 0) } }
        db.writableDatabase.setTransactionSuccessful()
        db.writableDatabase.endTransaction()
        val full = onDisk()
        db.deleteMany(made.drop(20))
        val afterDelete = onDisk()
        // The file gives the room back by itself; nothing has to be run for it.
        assertTrue("deleting most profiles shrinks the file: $full -> $afterDelete", afterDelete < full / 5)
        assertEquals(20L, db.count())
        assertEquals(jar, db.jar(made[7])!!.first)
        assertEquals(1, db.tabs(made[19]).first.size)
        println("STORAGE db_1500_profiles_bytes=$full after_deleting_1480=$afterDelete")

        // On the screen.
        db.insert("Satu", "")
        make(cache, "Profile 1/HTTP Cache/a", 2048, 1)
        make(data, "Profile 1/Cookies", 512, 1)
        val screen = org.robolectric.Robolectric.buildActivity(MainActivity::class.java).setup()
        Monkey.idle()
        // The bar at the bottom holds the four everyday actions; the rest is behind "Pengaturan".
        val barLabels = listOf("Baru", "Massal", "Cek proxy", "Pengaturan")
        assertTrue(Monkey.texts(Monkey.content(screen.get())).toString(), Monkey.texts(Monkey.content(screen.get())).containsAll(barLabels))
        for (gone in listOf("Ekspor", "Impor")) assertFalse(gone, Monkey.texts(Monkey.content(screen.get())).contains(gone))
        fun press(root: View, label: String) {
            var v: View? = Monkey.all(root, android.widget.TextView::class.java).first { it.text.toString() == label }
            while (v != null && !v.hasOnClickListeners()) v = v.parent as? View
            v!!.performClick()
            Monkey.idle()
        }
        press(Monkey.content(screen.get()), "Pengaturan")
        Monkey.idle()
        val settings = Monkey.dialog()!!.window!!.decorView
        assertTrue(Monkey.texts(settings).toString(), Monkey.texts(settings).containsAll(listOf("Pengaturan", "Ekspor cadangan", "Impor cadangan", "Cadangan otomatis", "Penyimpanan", "Kelola grup")))
        press(settings, "Penyimpanan")
        Monkey.idle()
        fun sheetTexts() = Monkey.texts(Monkey.dialog()!!.window!!.decorView)
        var waited = 0
        while (sheetTexts().contains("…") && waited++ < 500) {
            Thread.sleep(10)
            Monkey.idle()
        }
        val shown = sheetTexts()
        assertTrue(shown.toString(), shown.containsAll(listOf("Penyimpanan", "Data situs dan login", "512 KB", "Cache halaman", "2,0 MB", "Basis data profil", "Total", "100 MB", "300 MB", "1 GB", "Tanpa batas", "Bersihkan cache sekarang")))
        Monkey.all(Monkey.dialog()!!.window!!.decorView, android.widget.TextView::class.java).first { it.text.toString() == "1 GB" }.performClick()
        assertEquals(1000, Storage.limit(ctx))
        Monkey.dialog()!!.dismiss()
        screen.get().finish()
        Storage.setLimit(ctx, Storage.DEFAULT_LIMIT)
        cache.deleteRecursively()
        data.deleteRecursively()
    }
}
