package app.lite.container

import android.content.Context
import android.content.Intent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * The same screens and storage on the oldest Android the app accepts (8.0) and
 * two versions in between. A call that only exists on newer Android compiles
 * fine and then crashes on an old phone; running the code there is how it shows.
 *
 * The Rust core is not loaded here (a native library can live in one test
 * environment only), so the two buttons that call it are not pressed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 28, 30], qualifiers = "w360dp-h640dp-320dpi")
class OldAndroidTest {
    private lateinit var ctx: Context

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        // Random presses can reach "clear the cache and restart"; the process here is the test's, not the app's.
        MainActivity.endProcess = {}
        reset()
        Downloads.items.clear()
    }

    @After
    fun reset() {
        Db.get(ctx).close()
        ctx.deleteDatabase("lite.db")
        Db::class.java.getDeclaredField("inst").apply { isAccessible = true }.set(null, null)
        File(ctx.filesDir, "restore").deleteRecursively()
    }

    @Test
    fun storageAndBackupWork() {
        val db = Db.get(ctx)
        for ((name, proxy) in Bulk.plan("Akun", "300", "", 0) { it }.profiles) db.insert(name, proxy, home = Bulk.home("x.com"))
        assertEquals(300L, db.count())
        db.setJar(1, CookieText.toJson((0 until 500).map { Ck("c$it", "v$it", ".s$it.example", expires = 1_900_000_000, secure = true) }), false)
        assertEquals(500, CookieText.fromJson(db.jar(1)!!.first).size)
        db.addBookmark(0, "X", "https://x.com/")
        db.addBookmark(0, "X lagi", "https://x.com/")
        db.addBookmark(1, "Milik 1", "https://one.example/")
        assertEquals(listOf("Milik 1", "X lagi"), db.bookmarks(1).map { it.title })
        db.saveTabs(1, listOf(SavedTab("https://x.com/", "X"), SavedTab("https://y.example/", "Y")), 1)
        assertEquals(1, db.tabs(1).second)
        db.setProxyOn(2, false)
        db.setDesktop(2, true)
        db.delete(3)
        assertEquals(299L, db.count())

        for (password in listOf("", "sandi")) {
            val out = ByteArrayOutputStream()
            Backup.export(ctx, out, password, {})
            reset()
            Backup.stageRestore(ctx, BufferedInputStream(ByteArrayInputStream(out.toByteArray())), password, {})
            assertTrue(Backup.applyStaged(ctx))
            val back = Db.get(ctx)
            assertEquals(299L, back.count())
            assertEquals(listOf("Milik 1", "X lagi"), back.bookmarks(1).map { it.title })
            assertTrue(back.profile(2)!!.desktop && !back.profile(2)!!.proxyOn)
            assertEquals("https://x.com", back.profile(299)!!.home)
            assertEquals(500, CookieText.fromJson(back.jar(1)!!.first).size)
        }
        // Deleting many at once, on this Android version's SQLite.
        val extra = (1..1200).map { back().insert("Buang $it", "") }
        back().setJar(extra[0], "[]", false)
        back().addBookmark(extra[0], "b", "https://b.example/")
        back().saveTabs(extra[0], listOf(SavedTab("https://t.example/", "t")), 0)
        back().deleteMany(extra)
        assertEquals(299L, back().count())
        assertEquals(null, back().jar(extra[0]))
        assertTrue(back().ownBookmarks(extra[0]).isEmpty() && back().tabs(extra[0]).first.isEmpty())
        assertTrue(back().trash().containsAll(extra.map { webName(it) }))
        assertEquals("numbering continues after the highest profile that still exists", 300L, back().lastId())
        // Searching for the characters SQL treats specially finds them literally and never fails.
        back().insert("100% _asli_ \\ 'kutip'", "")
        for (q in listOf("%", "_", "\\", "'", "100% _asli_ \\ 'kutip'", "\\\\", "%%__")) back().query(q).use { it.count }
        assertEquals(1, back().ids("100% _asli_ \\ 'k").size)
        assertEquals(1, back().ids("\\").size)
        // Where downloads are said to be: the shared folder only exists for apps from Android 10 on.
        assertEquals(android.os.Build.VERSION.SDK_INT >= 29, Downloads.where == Downloads.FOLDER)
        assertEquals("unduhan.csv", Downloads.fileName("blob:x", null, "text/csv"))
        assertEquals("1,5 MB", Downloads.size(1572864))
    }

    private fun back() = Db.get(ctx)

    @Test
    fun randomPressesOnEveryScreen() {
        val db = Db.get(ctx)
        repeat(30) { db.insert("Profil ${it + 1}", if (it % 3 == 0) "" else "socks5://u$it:p@h$it.proxy.example:1080", home = if (it % 2 == 0) "https://x.com" else "") }
        repeat(20) { db.addBookmark(if (it % 2 == 0) 0 else 1, "B$it", "https://b$it.example/") }
        repeat(12) { Downloads.items.add(Download(it, 1, "file$it.bin").apply { state = Download.State.values()[it % 4]; total = 1000; done = it * 40L }) }
        CookieSources.open = { _, _ -> Monkey.FakeCookies(300) }
        // These three reach the Rust core. It can be loaded into one test environment only, and that
        // one is StressTest's; pressing them here would take it away from there.
        val skip = listOf("Tes proxy", "Simpan", "Buat profil", "Pasang proxy")
        ProxyCheck.probe = { _, _ -> "ERR\nuji" }
        var presses = 0
        for (seed in 1L..3L) {
            if (db.count() < 5) repeat(10) { db.insert("Lagi $it", "") }
            val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
            Monkey.idle()
            presses += Monkey.run(main, 350, seed, skip)
            Monkey.dialog()?.dismiss()
            main.finish()

            if (db.count() == 0L) db.insert("Sisa", "")
            val pid = db.readableDatabase.compileStatement("SELECT MIN(_id) FROM profiles").simpleQueryForLong()
            val browser = Robolectric.buildActivity(BrowserActivity::class.java, Intent(ctx, BrowserActivity::class.java).putExtra("id", pid)).setup().get()
            Monkey.idle()
            Monkey.dialog()?.dismiss()
            browser.onTrimMemory(80)
            presses += Monkey.run(browser, 300, seed * 31, skip + listOf("Matikan proxy", "Nyalakan proxy", "Tutup profil"))
            Monkey.dialog()?.dismiss()
            browser.finish()

            val cookies = Robolectric.buildActivity(CookiesActivity::class.java, Intent(ctx, CookiesActivity::class.java).putExtra("id", pid).putExtra("url", if (seed % 2 == 0L) "https://x.com/home" else "")).setup().get()
            Monkey.idle()
            presses += Monkey.run(cookies, 300, seed * 77, skip)
            Monkey.dialog()?.dismiss()
            cookies.finish()
            Monkey.idle()
        }
        Downloads.items.clear()
        println("STRESS android_api=${android.os.Build.VERSION.SDK_INT} monkey_presses=$presses")
        assertTrue("the monkey pressed almost nothing ($presses)", presses > 800)
    }
}
