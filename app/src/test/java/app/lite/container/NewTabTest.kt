package app.lite.container

import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.TextView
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
import org.robolectric.annotation.Config
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/** The choice of where a new tab starts, and the per-profile random user agent. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NewTabTest {
    private lateinit var ctx: Context

    /** What a phone's WebView calls itself. */
    private val real = "Mozilla/5.0 (Linux; Android 12; M2101K6G Build/SKQ1.210908.001; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/126.0.6478.134 Mobile Safari/537.36"

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        MainActivity.endProcess = {}
        wipe()
    }

    @After
    fun tearDown() = wipe()

    private fun wipe() {
        Db.get(ctx).close()
        ctx.deleteDatabase("lite.db")
        Db::class.java.getDeclaredField("inst").apply { isAccessible = true }.set(null, null)
        File(ctx.filesDir, "restore").deleteRecursively()
    }

    private fun idle() = Monkey.idle()
    private fun sheet(): View = Monkey.dialog()!!.window!!.decorView
    private fun texts(root: View) = Monkey.texts(root)
    private fun described(root: View, what: String) = Monkey.all(root, View::class.java).first { it.contentDescription?.toString() == what }

    private fun tap(root: View, label: String) {
        val v = Monkey.all(root, TextView::class.java).firstOrNull { it.text.toString() == label } ?: error("no '$label' in ${texts(root)}")
        var target: View? = v
        while (target != null && !target.hasOnClickListeners()) target = target.parent as? View
        (target ?: error("'$label' is not clickable")).performClick()
        idle()
    }

    @Test
    fun aNewTabStartsAtHomeOrAtASavedPage() {
        val home = "https://x.com"
        // Nothing saved: there is nothing to choose from.
        assertTrue(Web.newTabChoices(home, emptyList()).isEmpty())
        val saved = listOf(
            Bookmark(1, 1, "Toko", "https://toko.example/masuk"),
            Bookmark(2, 1, "", "https://tanpa-judul.example/a"),
            Bookmark(3, 1, "Berbahaya", "javascript:alert(1)"),
            Bookmark(4, 1, "Rumah juga", "https://x.com"),
            Bookmark(5, 1, "J".repeat(200), "http://panjang.example"),
        )
        val choices = Web.newTabChoices(home, saved)
        assertEquals(listOf("Halaman awal", "Toko", "tanpa-judul.example", "Rumah juga", "J".repeat(60)), choices.map { it.first })
        assertEquals(listOf(home, "https://toko.example/masuk", "https://tanpa-judul.example/a", "https://x.com", "http://panjang.example"), choices.map { it.second })
        assertTrue("only pages the browser opens are offered", choices.all { Web.loadable(it.second) })
        // A long list is cut, home stays first.
        val many = (1..200).map { Bookmark(it.toLong(), 1, "B$it", "https://b$it.example") }
        Web.newTabChoices(home, many).let {
            assertEquals(1 + Web.MAX_NEW_TAB_CHOICES, it.size)
            assertEquals("Halaman awal", it.first().first)
            assertEquals("B1", it[1].first)
        }

        // On the screen: the menu's "Tab baru" asks, with home first and then the profile's own saved pages.
        val db = Db.get(ctx)
        val one = db.insert("Satu", "", home = "x.com")
        val two = db.insert("Dua", "")
        db.addBookmark(one, "Toko", "https://toko.example/masuk")
        db.addBookmark(one, "Surel", "https://surel.example")
        db.addBookmark(two, "Milik profil dua", "https://dua.example")
        val browser = Robolectric.buildActivity(BrowserActivity::class.java, Intent(ctx, BrowserActivity::class.java).putExtra("id", one)).setup().get()
        idle()
        described(Monkey.content(browser), "Lainnya").performClick()
        idle()
        tap(sheet(), "Tab baru")
        val shown = texts(sheet())
        assertTrue(shown.toString(), shown.containsAll(listOf("Tab baru", "Halaman awal", "Toko", "Surel")))
        assertFalse("another profile's saved page is offered", shown.contains("Milik profil dua"))
        assertTrue(shown.indexOf("Halaman awal") < shown.indexOf("Toko"))
    }

    @Test
    fun aRandomUserAgentIsStablePerProfileAndKeepsTheRealBrowserVersion() {
        val a = RandomUa.of(1234567L, real)
        // The same profile gets the same one every time; it is not drawn again when the profile opens.
        assertEquals(a.ua, RandomUa.of(1234567L, real).ua)
        // The browser version and the shape stay those of the real WebView; only the device changes.
        assertTrue(a.ua, Regex("Mozilla/5\\.0 \\(Linux; Android \\d+; [^;()]+ Build/[A-Z0-9.]+; wv\\) AppleWebKit/537\\.36 \\(KHTML, like Gecko\\) Version/4\\.0 Chrome/126\\.0\\.6478\\.134 Mobile Safari/537\\.36").matches(a.ua))
        assertFalse(a.ua.contains("M2101K6G"))
        assertFalse(a.ua.contains("SKQ1.210908.001"))
        assertTrue(a.ua.contains("Android ${a.android}; ${a.model} Build/"))
        // Profiles differ from each other: many seeds spread over the whole list.
        val seen = (1L..400L).map { RandomUa.of(it * 7919, real).model }.toSet()
        assertEquals(RandomUa.DEVICES.size, seen.size)
        assertTrue(RandomUa.DEVICES.size >= 16)
        assertEquals(RandomUa.DEVICES.size, RandomUa.DEVICES.map { it.model }.toSet().size)
        // A WebView that leaves the "wv" mark out keeps leaving it out.
        val plain = real.replace("; wv)", ")")
        RandomUa.of(5L, plain).ua.let {
            assertFalse(it.contains("wv"))
            assertTrue(it.contains("Chrome/126.0.6478.134"))
        }
        // A user agent of a shape not known is built from scratch, still with the version it names.
        RandomUa.of(5L, "Sesuatu/1.0 Chrome/99.0.1.2").ua.let {
            assertTrue(it, it.startsWith("Mozilla/5.0 (Linux; Android ") && it.endsWith("Chrome/99.0.1.2 Mobile Safari/537.36"))
        }
        assertTrue(RandomUa.of(5L, "").ua.startsWith("Mozilla/5.0 (Linux; Android "))

        // Which user agent a tab sends: desktop mode first, then the random one, then what the user typed.
        assertEquals("", Desktop.effectiveUa("", false, real))
        assertEquals("Ketikan/1", Desktop.effectiveUa("Ketikan/1", false, real))
        assertEquals(a.ua, Desktop.effectiveUa(RandomUa.pick("Ketikan/1", true, 1234567L, real), false, real))
        assertEquals("Ketikan/1", RandomUa.pick("Ketikan/1", false, 1234567L, real))
        assertEquals(Desktop.userAgent(real), Desktop.effectiveUa(RandomUa.pick("", true, 1234567L, real), true, real))
    }

    @Test
    fun theSettingIsStoredCopiedBackedUpAndOfferedOnTheScreens() {
        val db = Db.get(ctx)
        val on = db.insert("Acak", "")
        val off = db.insert("Biasa", "")
        assertFalse("off for a new profile", db.profile(on)!!.uaRandom)
        db.setUaRandom(on, true)
        assertEquals(listOf(true, false), listOf(db.profile(on)!!.uaRandom, db.profile(off)!!.uaRandom))
        val seed = db.profile(on)!!.fpSeed
        val before = RandomUa.of(seed, real).ua

        // A database from the version before gains the column, switched off, and keeps its profiles.
        assertEquals(12, Db.VERSION)
        val oldFile = File(ctx.cacheDir, "lama.db").apply { delete() }
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(oldFile, null).use { old ->
            old.execSQL("CREATE TABLE profiles(_id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, ua TEXT NOT NULL DEFAULT '')")
            old.execSQL("INSERT INTO profiles(name) VALUES('Lama')")
            db.onUpgrade(old, 11, Db.VERSION)
            old.rawQuery("SELECT name, ua_rand FROM profiles", null).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("Lama", c.getString(0))
                assertEquals(0, c.getInt(1))
            }
            // Running the step again changes nothing and does not fail.
            db.onUpgrade(old, 11, Db.VERSION)
        }
        oldFile.delete()
        val sql = db.writableDatabase

        // A backup carries the setting and the number it is drawn from, so the profile looks the same on the next phone.
        val backup = ByteArrayOutputStream().also { Backup.export(ctx, it, "") {} }.toByteArray()
        assertEquals(2, Backup.importMerge(ctx, BufferedInputStream(ByteArrayInputStream(backup)), "") {}.profiles)
        val ids = sql.rawQuery("SELECT _id FROM profiles ORDER BY _id", null).use { c -> ArrayList<Long>().apply { while (c.moveToNext()) add(c.getLong(0)) } }
        assertEquals(4, ids.size)
        val back = ids.drop(2).map { db.profile(it)!! }
        assertEquals(listOf(true, false), back.map { it.uaRandom })
        assertEquals(before, RandomUa.of(back[0].fpSeed, real).ua)

        // The profile sheet and "Buat massal" offer it.
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle()
        tap(Monkey.content(main), "Baru")
        assertTrue(texts(sheet()).toString(), texts(sheet()).contains("User agent acak"))
        Monkey.dialog()!!.dismiss()
        idle()
        tap(Monkey.content(main), "Massal")
        tap(sheet(), "Buat banyak profil")
        assertTrue(texts(sheet()).toString(), texts(sheet()).contains("User agent acak"))
    }
}
