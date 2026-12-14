package app.lite.container

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.Random
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Tries to break the app on purpose: thousands of profiles made through the
 * real screen, hostile text for every parser, hostile clients for the Rust
 * forwarder, damaged backups, and a "monkey" that presses whatever is on screen.
 *
 * The Rust core used here is the real one, built for this machine and loaded
 * through JNI (`test.sh` builds it). It is compiled like the Android build, so
 * a panic in it ends the test run the same way it would end the app.
 *
 * What this cannot see: WebView itself, memory limits of a phone, and vendor
 * differences between Android versions. Those need a device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-420dpi")
class StressTest {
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
    fun proxiesOfExistingProfilesAreGivenReplacedAndRemoved() {
        val db = Db.get(ctx)
        val bare = (1..5).map { db.insert("Kosong $it", "") }
        val old = (1..4).map { db.insert("Lama $it", "http://lama$it.example:80") }
        val before = old.map { db.profile(it)!!.proxy }
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle()
        fun proxies(ids: List<Long>) = ids.map { db.profile(it)!!.proxy }
        fun open() {
            tap(content(main), "Massal")
            tap(sheet(), "Atur proxy")
        }
        fun note(start: String) = assertTrue(texts(sheet()).toString(), texts(sheet()).any { it.startsWith(start) })
        fun paste(lines: String) = all(sheet(), EditText::class.java).single().setText(lines)

        // Profiles without a proxy are the ones offered first. Nothing pasted, or nothing usable: nothing changes.
        open()
        note("5 profil tanpa proxy akan diberi proxy.")
        tap(sheet(), "Pasang proxy")
        assertTrue(texts(sheet()).contains("Tempel minimal satu proxy."))
        paste("ini bukan proxy\ndirect")
        tap(sheet(), "Pasang proxy")
        assertTrue(texts(sheet()).contains("Tidak ada baris proxy yang valid."))
        tap(sheet(), "Hapus proxy")
        assertTrue(texts(sheet()).contains("Tidak ada proxy untuk dihapus di pilihan ini."))
        assertEquals(List(5) { "" } + before, proxies(bare + old))
        // Two proxies for five profiles: handed out in list order, in turns. Profiles that had one keep it.
        paste("1.1.1.1:80\nini bukan proxy\n2.2.2.2:81")
        tap(sheet(), "Pasang proxy")
        assertTrue(texts(sheet()).toString(), texts(sheet()).contains("Proxy 5 profil dipasang"))
        dialog()!!.dismiss()
        idle()
        val order = db.ids("").filter { it in bare }
        val given = proxies(order)
        assertEquals(2, given.toSet().size)
        assertTrue(given.none { it.isEmpty() })
        assertEquals(listOf(given[0], given[1], given[0], given[1], given[0]), given)
        assertEquals(before, proxies(old))

        // Now none is without a proxy, so replacing is offered. One proxy for all nine.
        open()
        note("9 profil ber-proxy akan diganti proxynya.")
        tap(sheet(), "Tanpa proxy")
        note("0 profil tanpa proxy")
        paste("socks5://baru.example:1080")
        tap(sheet(), "Pasang proxy")
        assertTrue(texts(sheet()).contains("Semua profil di daftar ini sudah punya proxy."))
        tap(sheet(), "Semua")
        note("9 profil, dengan atau tanpa proxy")
        tap(sheet(), "Pasang proxy")
        idle()
        assertEquals(setOf("socks5://baru.example:1080"), proxies(bare + old).toSet())
        dialog()?.dismiss()
        idle()

        // Taking proxies away asks first, and touches only the profiles the list shows.
        all(content(main), EditText::class.java).first().setText("Kosong")
        idle()
        open()
        note("5 profil ber-proxy")
        tap(sheet(), "Hapus proxy")
        assertTrue(texts(sheet()).contains("Hapus proxy 5 profil?"))
        dialog()!!.dismiss()
        idle()
        assertEquals("backing out of the question removes nothing", 9, db.proxied().size)
        // The sheet under the question is still there, but the test can only reach the newest window; open a fresh one.
        open()
        tap(sheet(), "Hapus proxy")
        tap(sheet(), "Hapus proxy")
        idle()
        assertEquals(List(5) { "" }, proxies(bare))
        assertEquals(List(4) { "socks5://baru.example:1080" }, proxies(old))
        assertEquals(old.toSet(), db.proxied())
        assertTrue(bare.all { db.profile(it)!!.tz.isEmpty() })

        // The same sheet from the ticked profiles.
        all(content(main), EditText::class.java).first().setText("")
        idle()
        all(content(main), View::class.java).first { it.contentDescription?.toString() == "Pilih banyak" }.performClick()
        idle()
        tap(content(main), "Pilih semua")
        tap(content(main), "Aksi")
        tap(sheet(), "Atur proxy")
        note("5 profil tanpa proxy")
        tap(sheet(), "Ber-proxy")
        note("4 profil ber-proxy")
        tap(sheet(), "Hapus proxy")
        tap(sheet(), "Hapus proxy")
        idle()
        assertTrue(db.proxied().isEmpty())
        assertTrue("picking ends when the work is done", texts(content(main)).none { it.endsWith("dipilih") })

        // Choosing the profiles from the sheet itself: tick two, and only those two change.
        open()
        tap(sheet(), "Pilih profil sendiri")
        assertTrue(texts(content(main)).toString(), texts(content(main)).contains("0 dipilih"))
        assertTrue("the other actions stay out of the way", texts(content(main)).none { it == "Aksi" || it == "Hapus" })
        tap(content(main), "Atur proxy")
        assertEquals("nothing ticked, nothing to open", null, dialog())
        val rows = all(content(main), android.widget.ListView::class.java).single()
        val two = listOf(1, 3).map { rows.adapter.getItemId(it) }
        listOf(1, 3).forEach { rows.onItemClickListener!!.onItemClick(rows, null, it, rows.adapter.getItemId(it)) }
        idle()
        assertTrue(texts(content(main)).contains("2 dipilih"))
        tap(content(main), "Atur proxy")
        assertTrue(texts(sheet()).toString(), texts(sheet()).contains("Atur proxy 2 profil"))
        assertTrue("already choosing, so no second way in", texts(sheet()).none { it == "Pilih profil sendiri" })
        note("2 profil tanpa proxy")
        paste("http://pilihan.example:3128")
        tap(sheet(), "Pasang proxy")
        idle()
        assertEquals(two.toSet(), db.proxied())
        assertEquals(setOf("http://pilihan.example:3128"), proxies(two).toSet())
        assertTrue(texts(content(main)).none { it.endsWith("dipilih") })
        // Leaving with Batal puts the usual bar back, and the next "Pilih banyak" is the ordinary one.
        open()
        tap(sheet(), "Pilih profil sendiri")
        tap(content(main), "Batal")
        assertTrue(texts(content(main)).containsAll(listOf("Baru", "Massal")))
        all(content(main), View::class.java).first { it.contentDescription?.toString() == "Pilih banyak" }.performClick()
        idle()
        assertTrue(texts(content(main)).containsAll(listOf("Aksi", "Hapus")))
    }

    @Test
    fun startPagesOfManyProfilesAreChanged() {
        val db = Db.get(ctx)
        val toko = (1..3).map { db.insert("Toko $it", "", home = "https://lama$it.example") }
        val lain = (1..2).map { db.insert("Lain $it", "") }
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle()
        fun homes(ids: List<Long>) = ids.map { db.profile(it)!!.home }
        fun open() {
            tap(content(main), "Massal")
            tap(sheet(), "Ubah halaman awal")
        }
        fun type(s: String) = all(sheet(), EditText::class.java).single().setText(s)

        // Every profile the list shows.
        open()
        assertTrue(texts(sheet()).toString(), texts(sheet()).any { it.startsWith("5 profil akan memakai halaman awal ini.") })
        type("contoh .com")
        tap(sheet(), "Terapkan")
        assertTrue(texts(sheet()).contains("Alamat tidak boleh berisi spasi."))
        assertEquals(listOf("https://lama1.example", "https://lama2.example", "https://lama3.example", "", ""), homes(toko + lain))
        type("  contoh.com/masuk ")
        tap(sheet(), "Terapkan")
        idle()
        assertEquals(List(5) { "https://contoh.com/masuk" }, homes(toko + lain))
        assertEquals(null, dialog())

        // Only what the search shows; an address with its own scheme is kept as typed.
        all(content(main), EditText::class.java).first().setText("Toko")
        idle()
        open()
        assertTrue(texts(sheet()).any { it.startsWith("3 profil akan") })
        type("http://toko.example:8080/a?b=1")
        tap(sheet(), "Terapkan")
        idle()
        assertEquals(List(3) { "http://toko.example:8080/a?b=1" } + List(2) { "https://contoh.com/masuk" }, homes(toko + lain))
        // An empty field asks first; backing out changes nothing.
        open()
        tap(sheet(), "Terapkan")
        assertTrue(texts(sheet()).contains("Kembalikan halaman awal 3 profil ke bawaan?"))
        dialog()!!.dismiss()
        idle()
        assertEquals(List(3) { "http://toko.example:8080/a?b=1" }, homes(toko))
        open()
        tap(sheet(), "Terapkan")
        tap(sheet(), "Kembalikan")
        idle()
        assertEquals(List(3) { "" } + List(2) { "https://contoh.com/masuk" }, homes(toko + lain))

        // Chosen profiles: from the sheet, tick one, and only that one changes.
        all(content(main), EditText::class.java).first().setText("")
        idle()
        open()
        tap(sheet(), "Pilih profil sendiri")
        assertTrue("the other actions stay out of the way", texts(content(main)).none { it == "Aksi" || it == "Hapus" || it == "Atur proxy" })
        tap(content(main), "Halaman awal")
        assertEquals("nothing ticked, nothing to open", null, dialog())
        val rows = all(content(main), android.widget.ListView::class.java).single()
        val one = rows.adapter.getItemId(2)
        rows.onItemClickListener!!.onItemClick(rows, null, 2, one)
        idle()
        tap(content(main), "Halaman awal")
        assertTrue(texts(sheet()).toString(), texts(sheet()).contains("Halaman awal 1 profil"))
        assertTrue(texts(sheet()).none { it == "Pilih profil sendiri" })
        type("satu.example")
        tap(sheet(), "Terapkan")
        idle()
        assertEquals("https://satu.example", db.profile(one)!!.home)
        assertEquals(4, homes(toko + lain).count { it != "https://satu.example" })
        assertTrue("picking ends when the work is done", texts(content(main)).containsAll(listOf("Baru", "Massal")))

        // And from the ordinary "Pilih banyak".
        all(content(main), View::class.java).first { it.contentDescription?.toString() == "Pilih banyak" }.performClick()
        idle()
        tap(content(main), "Pilih semua")
        tap(content(main), "Aksi")
        tap(sheet(), "Ubah halaman awal")
        assertTrue(texts(sheet()).contains("Halaman awal 5 profil"))
        type("semua.example")
        tap(sheet(), "Terapkan")
        idle()
        assertEquals(List(5) { "https://semua.example" }, homes(toko + lain))
    }

    // ---- helpers ------------------------------------------------------------------------------

    private fun idle() = Monkey.idle()
    private fun content(a: Activity) = Monkey.content(a)
    private fun dialog() = Monkey.dialog()
    private fun sheet(): View = dialog()!!.window!!.decorView
    private fun <T : View> all(root: View, type: Class<T>) = Monkey.all(root, type)
    private fun texts(root: View) = Monkey.texts(root)
    private fun junk(rnd: Random, max: Int = 24) = Monkey.junk(rnd, max)

    private fun tap(root: View, label: String) {
        val v = all(root, TextView::class.java).firstOrNull { it !is EditText && it.text.toString() == label } ?: error("no '$label' in ${texts(root)}")
        var target: View? = v
        while (target != null && !target.hasOnClickListeners()) target = target.parent as? View
        (target ?: error("'$label' is not clickable")).performClick()
        idle()
    }

    private fun time(block: () -> Unit): Long {
        val t = System.nanoTime()
        block()
        return (System.nanoTime() - t) / 1_000_000
    }

    /** Printed into the test report; `test.sh` shows these lines. */
    private fun report(what: String) = println("STRESS $what")

    // ---- thousands of profiles ------------------------------------------------------------------

    private fun bulk(main: MainActivity, count: String, proxies: String, home: String) {
        tap(content(main), "Massal")
        tap(sheet(), "Buat banyak profil")
        val fields = all(sheet(), EditText::class.java)
        assertEquals("prefix, count, proxies, start page", 4, fields.size)
        fields[1].setText(count)
        fields[2].setText(proxies)
        fields[3].setText(home)
        tap(sheet(), "Buat profil")
    }

    private fun profileList(a: Activity) = all(content(a), ListView::class.java).single()

    @Test
    fun thousandsOfProfilesThroughTheRealScreen() {
        val db = Db.get(ctx)
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle()

        // 1000 profiles without a proxy, opening x.com.
        val first = time { bulk(main, "1000", "", "x.com") }
        assertEquals(1000L, db.count())
        db.profile(1000)!!.let {
            assertEquals("Profil 1000", it.name)
            assertEquals("", it.proxy)
            assertEquals("https://x.com", it.home)
        }
        dialog()?.dismiss()
        idle()

        // 4000 more, sharing 300 proxies written in every accepted format.
        val formats = listOf<(Int) -> String>(
            { "10.0.${it / 250}.${it % 250 + 1}:8080" },
            { "socks5://user$it:p%40ss$it@gw$it.proxy.example:1080" },
            { "gw$it.proxy.example:3128:user$it:secret$it" },
            { "user$it:secret$it@gw$it.proxy.example:8000" },
            { "http://[2001:db8::${it.toString(16)}]:8080" },
            { "socks4://10.1.${it / 250}.${it % 250 + 1}:1080" },
        )
        val lines = (0 until 300).map { formats[it % formats.size](it) }
        val second = time { bulk(main, "4000", lines.joinToString("\n"), "") }
        assertEquals(5000L, db.count())
        val canon = lines.map { Core.normalize(it) }
        assertTrue("a proxy line was rejected by the real parser: ${canon.filter { it.startsWith("ERR") }}", canon.none { it.startsWith("ERR") || it.isEmpty() })
        for (i in listOf(0, 1, 299, 300, 301, 3999)) assertEquals(canon[i % 300], db.profile(1001L + i)!!.proxy)
        assertTrue("the result notice mentions shared proxies", texts(sheet()).any { it.contains("bergiliran") })
        dialog()?.dismiss()
        idle()

        // Over the limit, or with only unusable proxies, nothing is created.
        bulk(main, "5001", "", "")
        assertTrue(texts(sheet()).any { it.contains("Paling banyak") })
        dialog()?.dismiss()
        bulk(main, "50", "this is not a proxy\nneither is this", "")
        assertTrue(texts(sheet()).any { it.contains("Tidak ada baris proxy yang valid") })
        dialog()?.dismiss()
        bulk(main, "99999999999999999999", "", "")
        assertTrue(texts(sheet()).any { it.contains("angka") })
        dialog()?.dismiss()
        idle()
        assertEquals(5000L, db.count())

        // The list shows all of them; every row can be drawn.
        val list = profileList(main)
        assertEquals(5000, list.adapter.count)
        var row: View? = null
        val draw = time { for (i in 0 until 5000) row = list.adapter.getView(i, row, list) }

        // Search narrows it down, and clearing it brings everything back.
        val search = all(content(main), EditText::class.java).single()
        val find = time {
            search.setText("Profil 4999")
            idle()
        }
        assertEquals(1, list.adapter.count)
        search.setText("gw7.proxy.example")
        idle()
        assertTrue(list.adapter.count in 1..200)
        search.setText("100% _weird_ 'input' \\ \"")
        idle()
        assertEquals(0, list.adapter.count)
        search.setText("")
        idle()
        assertEquals(5000, list.adapter.count)

        // Duplicate and delete in the middle of a large list.
        list.onItemLongClickListener!!.onItemLongClick(list, null, 2500, list.adapter.getItemId(2500))
        idle()
        tap(sheet(), "Duplikat beserta cookie")
        assertEquals(5001L, db.count())
        list.onItemLongClickListener!!.onItemLongClick(list, null, 0, list.adapter.getItemId(0))
        idle()
        tap(sheet(), "Hapus profil")
        tap(sheet(), "Hapus")
        assertEquals(5000L, db.count())
        assertEquals(5000, list.adapter.count)

        // The whole set survives a backup round trip.
        val out = ByteArrayOutputStream()
        val export = time { Backup.export(ctx, out, "", {}) }
        reset()
        val import = time { Backup.importMerge(ctx, BufferedInputStream(ByteArrayInputStream(out.toByteArray())), "", {}) }
        assertEquals(5000L, Db.get(ctx).count())

        report("bulk_1000_ms=$first bulk_4000_with_300_proxies_ms=$second draw_5000_rows_ms=$draw search_ms=$find export_5000_ms=$export import_5000_ms=$import backup_bytes=${out.size()}")
        assertTrue("creating 1000 profiles took $first ms", first < 10_000)
        assertTrue("creating 4000 profiles took $second ms", second < 30_000)
    }

    private fun byDescription(root: View, d: String): View =
        Monkey.clickables(root).firstOrNull { it.contentDescription?.toString() == d } ?: error("no control described '$d'")

    @Test
    fun manyProfilesAreDeletedInOneGo() {
        val db = Db.get(ctx)
        val sql = db.writableDatabase
        sql.beginTransaction()
        repeat(3000) { db.insert("Akun ${it + 1}", if (it % 2 == 0) "" else "http://10.0.${it / 250}.${it % 250 + 1}:8080") }
        sql.setTransactionSuccessful()
        sql.endTransaction()
        // Data that must go with its profile, and data that must stay.
        db.setJar(7, "[{\"name\":\"a\",\"value\":\"b\",\"domain\":\".x.com\"}]", false)
        db.addHosts(7, listOf("x.com"))
        db.addBookmark(7, "milik 7", "https://seven.example/")
        db.addBookmark(0, "bersama", "https://shared.example/")
        db.saveTabs(7, listOf(SavedTab("https://x.com/", "X")), 0)
        db.setJar(2999, "[]", false)

        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle()
        val list = profileList(main)
        val search = all(content(main), EditText::class.java).single()

        // Pick mode from the header; rows are ticked instead of opened.
        byDescription(content(main), "Pilih banyak").performClick()
        idle()
        assertTrue(texts(content(main)).contains("0 dipilih"))
        list.onItemClickListener!!.onItemClick(list, null, 0, list.adapter.getItemId(0))
        list.onItemClickListener!!.onItemClick(list, null, 1, list.adapter.getItemId(1))
        list.onItemLongClickListener!!.onItemLongClick(list, null, 1, list.adapter.getItemId(1))
        idle()
        assertTrue(texts(content(main)).contains("1 dipilih"))
        assertEquals("ticking a row must not open the profile", null, org.robolectric.Shadows.shadowOf(main).nextStartedActivity)

        // "Pilih semua" follows the search: every profile on the 10.0.3.x proxies, plus the one ticked by hand.
        search.setText("10.0.3.")
        idle()
        val shown = list.adapter.count
        assertEquals(125, shown)
        tap(content(main), "Pilih semua")
        assertTrue(texts(content(main)).contains("126 dipilih"))
        val each = time { var row: View? = null; for (i in 0 until shown) row = list.adapter.getView(i, row, list) }
        tap(content(main), "Hapus")
        assertTrue(texts(sheet()).contains("Hapus 126 profil?"))
        tap(sheet(), "Hapus 126 profil")
        assertEquals(2874L, db.count())
        assertEquals(126, db.trash().size)
        assertTrue("pick mode ends after deleting", texts(content(main)).contains("Profil"))
        assertEquals(0, list.adapter.count)
        search.setText("")
        idle()
        assertEquals(2874, list.adapter.count)

        // Backing out of pick mode deletes nothing.
        byDescription(content(main), "Pilih banyak").performClick()
        tap(content(main), "Pilih semua")
        assertTrue(texts(content(main)).contains("2874 dipilih"))
        @Suppress("DEPRECATION")
        main.onBackPressed()
        idle()
        assertTrue(texts(content(main)).contains("2874 profil"))
        tap(content(main), "Massal")
        tap(sheet(), "Buat banyak profil")
        dialog()!!.dismiss()

        // Everything at once, from a row's menu this time.
        list.onItemLongClickListener!!.onItemLongClick(list, null, 5, list.adapter.getItemId(5))
        idle()
        tap(sheet(), "Pilih banyak")
        assertTrue(texts(content(main)).contains("1 dipilih"))
        tap(content(main), "Pilih semua")
        tap(content(main), "Pilih semua")
        assertTrue("a second press unticks", texts(content(main)).contains("0 dipilih"))
        tap(content(main), "Hapus")
        assertEquals("nothing ticked, nothing asked", null, dialog())
        tap(content(main), "Pilih semua")
        val wipe = time {
            tap(content(main), "Hapus")
            tap(sheet(), "Hapus 2874 profil")
        }
        assertEquals(0L, db.count())
        assertEquals(3000, db.trash().size)
        assertEquals(null, db.jar(7))
        assertEquals(null, db.jar(2999))
        assertTrue(db.hosts(7).isEmpty() && db.tabs(7).first.isEmpty() && db.ownBookmarks(7).isEmpty())
        assertEquals("shared bookmarks are nobody's to lose", listOf("bersama"), db.bookmarks(1).map { it.title })
        assertTrue(texts(content(main)).contains("Belum ada profil"))
        // With nothing left there is nothing to pick.
        byDescription(content(main), "Pilih banyak").performClick()
        assertTrue(texts(content(main)).contains("Profil"))

        // Names made afterwards do not repeat one that still exists.
        bulk(main, "3", "", "")
        dialog()?.dismiss()
        val names = db.ids("").map { db.profile(it)!!.name }
        db.delete(db.ids("")[0])
        bulk(main, "2", "", "")
        dialog()?.dismiss()
        val after = db.ids("").map { db.profile(it)!!.name }
        assertEquals("names repeat: $names then $after", after.size, after.toSet().size)
        report("delete_126_filtered_draw_ms=$each delete_2874_ms=$wipe")
        assertTrue("deleting 2874 profiles took $wipe ms", wipe < 10_000)
    }

    @Test
    fun exportPasswordAndCookieFileSurviveTheScreenBeingClosed() {
        val db = Db.get(ctx)
        db.insert("A", "socks5://u:p@h.example:1080")
        fun result(a: Activity, request: Int, uri: android.net.Uri) {
            Activity::class.java.getDeclaredMethod("onActivityResult", Int::class.java, Int::class.java, Intent::class.java)
                .apply { isAccessible = true }.invoke(a, request, Activity.RESULT_OK, Intent().setData(uri))
        }

        // The user types a password and the file picker opens. Android then destroys the screen
        // behind the picker and recreates it from its saved state when the picker returns.
        val first = Robolectric.buildActivity(MainActivity::class.java).setup()
        idle()
        tap(content(first.get()), "Pengaturan")
        tap(sheet(), "Ekspor cadangan")
        all(sheet(), EditText::class.java).single().setText("rahasia")
        tap(sheet(), "Pilih lokasi simpan")
        val state = android.os.Bundle()
        first.saveInstanceState(state).pause().stop().destroy()
        val second = Robolectric.buildActivity(MainActivity::class.java).create(state).start().resume().visible().get()
        val uri = android.net.Uri.parse("content://prisma.test/backup.lcb")
        val file = ByteArrayOutputStream()
        org.robolectric.Shadows.shadowOf(ctx.contentResolver).registerOutputStream(uri, file)
        result(second, 10, uri)
        val deadline = System.currentTimeMillis() + 60_000
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (dialog()?.let { texts(it.window!!.decorView).any { t -> t == "Ekspor selesai" || t == "Gagal" } } == true) break
            Thread.sleep(20)
        }
        assertTrue(texts(sheet()).toString(), texts(sheet()).contains("Ekspor selesai"))
        val bytes = file.toByteArray()
        assertEquals("the backup was written without the password", "LCB3", String(bytes, 0, 4))
        assertEquals(Backup.Kind.FULL, Backup.kind(BufferedInputStream(ByteArrayInputStream(bytes)), "rahasia"))
        dialog()!!.dismiss()
        second.finish()

        // The cookie screen in the same situation has lost the text it was going to write.
        // It must say so, not leave an empty file and report success.
        CookieSources.open = { _, _ -> Monkey.FakeCookies(30) }
        val cookies = Robolectric.buildActivity(CookiesActivity::class.java, Intent(ctx, CookiesActivity::class.java).putExtra("id", 1L)).setup().get()
        idle()
        val empty = ByteArrayOutputStream()
        val cookieUri = android.net.Uri.parse("content://prisma.test/cookies.json")
        org.robolectric.Shadows.shadowOf(ctx.contentResolver).registerOutputStream(cookieUri, empty)
        result(cookies, 31, cookieUri)
        idle()
        assertTrue(texts(sheet()).contains("Belum tersimpan"))
        assertEquals(0, empty.size())
        dialog()!!.dismiss()
        // The ordinary case still writes the file.
        tap(content(cookies), "Simpan")
        result(cookies, 31, cookieUri)
        idle()
        assertEquals(30, CookieText.fromJson(empty.toString("UTF-8")).size)
        cookies.finish()
    }

    @Test
    fun copyingMoreThanTheClipboardHoldsIsRefusedNotFatal() {
        val db = Db.get(ctx)
        val pid = db.insert("A", "")
        val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("x", "sebelumnya"))
        CookieSources.open = { _, _ -> Monkey.FakeCookies(20_000) }
        val cookies = Robolectric.buildActivity(CookiesActivity::class.java, Intent(ctx, CookiesActivity::class.java).putExtra("id", pid)).setup().get()
        idle()
        // Every site of the profile: several megabytes of JSON.
        tap(content(cookies), "Salin")
        tap(sheet(), "JSON (Cookie-Editor)")
        assertTrue(texts(sheet()).contains("Terlalu besar untuk disalin"))
        assertEquals("sebelumnya", clipboard.primaryClip!!.getItemAt(0).text.toString())
        dialog()!!.dismiss()
        // One site still copies.
        val list = all(content(cookies), ListView::class.java).single()
        list.onItemClickListener!!.onItemClick(list, null, 0, 0)
        idle()
        tap(content(cookies), "Salin")
        tap(sheet(), "JSON (Cookie-Editor)")
        assertTrue(clipboard.primaryClip!!.getItemAt(0).text.toString().startsWith("["))
        cookies.finish()
    }

    @Test
    fun onlyWebAddressesAreOpened() {
        for (ok in listOf("http://x.com", "https://x.com/a?b#c", "HTTPS://X.COM", "about:blank")) assertTrue(ok, Web.loadable(ok))
        for (bad in listOf(
            "", "file:///data/data/app.lite.container/databases/lite.db", "content://media/external/file/1", "javascript:alert(1)",
            "intent://x#Intent;scheme=http;end", "data:text/html,<script>1</script>", "blob:https://x.com/1", "ftp://x.com/", " https://x.com",
            "about:config", "chrome://version", "view-source:https://x.com", "httpx://x.com", "x.com",
        )) assertFalse(bad, Web.loadable(bad))
        // A profile behind a proxy gets the page script with WebRTC removal on; a plain one gets no script.
        val script = Web.guardScript(ctx, 42L, true, "", false)!!
        assertTrue(script.startsWith("(function prismaGuard(CFG) {") && script.endsWith(");"))
        assertTrue(script.contains("'RTCPeerConnection'") && script.contains("'webkitRTCPeerConnection'"))
        assertTrue(org.json.JSONObject(script.substring(script.lastIndexOf("})(") + 3, script.length - 2)).getBoolean("rtc"))
        assertEquals(null, Web.guardScript(ctx, 42L, false, "", false))
    }

    // ---- the Rust core through JNI ----------------------------------------------------------------

    /** A proxy in one of the accepted shapes, sometimes with a junk piece spliced in. */
    private fun shapedProxy(rnd: Random): String {
        fun <T> pick(vararg v: T) = v[rnd.nextInt(v.size)]
        val scheme = pick("", "http://", "https://", "socks4://", "socks5://", "socks5h://", "SOCKS5://", "ftp://")
        val host = pick("1.2.3.4", "gw.proxy.example", "a-b_c.example", "[2001:db8::1]", "[::1]", "localhost")
        val port = pick("80", "1080", "65535", "1", "0", "65536", "8080")
        val user = pick("user", "u%40x", "üser", "user-1_2", "")
        val pass = pick("pass", "p:a:s:s", "p%3Aw", "😀", "")
        var s = when (rnd.nextInt(6)) {
            0 -> "$scheme$host:$port"
            1 -> "$scheme$user:$pass@$host:$port"
            2 -> "$scheme$host:$port:$user:$pass"
            3 -> "$scheme$user:$pass:$host:$port"
            4 -> "$scheme$host:$port@$user:$pass"
            else -> "  $scheme$user@$host:$port/path?x=1  "
        }
        if (rnd.nextInt(4) == 0) {
            val at = rnd.nextInt(s.length + 1)
            s = s.substring(0, at) + junk(rnd, 3) + s.substring(at)
        }
        return s
    }

    @Test
    fun nativeCoreSurvivesHostileProxyText() {
        val rnd = Random(20261204)
        var ok = 0
        var bad = 0
        var direct = 0
        val n = 60_000
        val took = time {
            for (i in 0 until n) {
                val s = when {
                    i % 2000 == 0 -> junk(rnd, 20_000)
                    i % 2 == 0 -> shapedProxy(rnd)
                    else -> junk(rnd)
                }
                val r = Core.normalize(s)
                assertNotNull("normalize returned null for ${s.take(80)}", r)
                when {
                    r.startsWith("ERR") -> bad++
                    r.isEmpty() -> {
                        direct++
                        // Text must never be read as "no proxy" unless it is blank or says so.
                        val t = s.trim { it.isWhitespace() }
                        assertTrue("'${s.take(80)}' was read as no proxy", t.isEmpty() || t.equals("direct", true) || t.equals("none", true))
                    }
                    else -> {
                        ok++
                        assertEquals("canonical form is not stable for ${s.take(80)}", r, Core.normalize(r))
                    }
                }
                if (i % 50 == 0) assertEquals(-1, Core.start(if (r.startsWith("ERR")) s else "definitely not a proxy $i"))
            }
        }
        assertTrue("generator reached every outcome: ok=$ok bad=$bad direct=$direct", ok > 3000 && bad > 3000 && direct > 20)

        // Stopping what is not running, and odd arguments, do nothing.
        for (p in listOf(-5, 0, 1, 80, 65535, 65536, 70000, Int.MAX_VALUE, Int.MIN_VALUE)) Core.stop(p)
        assertTrue(Core.check("not a proxy at all", 1).startsWith("ERR"))
        assertTrue(Core.check("ftp://1.2.3.4:21", -100).startsWith("ERR"))

        // Opening and closing many profiles in one session: every forwarder starts, and its port is free again afterwards.
        val ports = HashSet<Int>()
        val cycle = time {
            repeat(400) { i ->
                val port = Core.start(if (i % 2 == 0) "" else "socks5://user:pass@127.0.0.1:9")
                assertTrue("forwarder $i did not start", port in 1..65535)
                ports.add(port)
                Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 2000) }
                Core.stop(port)
                Core.stop(port)
                val refused = try {
                    Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 500) }
                    false
                } catch (_: Exception) {
                    true
                }
                assertTrue("port $port still open after stop", refused)
            }
        }
        // Several profiles' forwarders alive at once.
        val many = (0 until 64).map { Core.start("") }
        assertTrue(many.all { it > 0 } && many.toSet().size == 64)
        many.forEach { Core.stop(it) }
        report("normalize_${n}_inputs_ms=$took ok=$ok rejected=$bad direct=$direct start_stop_400_ms=$cycle")
    }

    private fun readHead(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = try { input.read() } catch (_: Exception) { -1 }
            if (b < 0) return if (buf.size() == 0) null else buf.toString("ISO-8859-1")
            buf.write(b)
            val s = buf.toByteArray()
            val n = s.size
            if (n >= 4 && s[n - 4].toInt() == 13 && s[n - 3].toInt() == 10 && s[n - 2].toInt() == 13 && s[n - 1].toInt() == 10) return buf.toString("ISO-8859-1")
        }
    }

    /** A site: `/big` is a 300 KB file, anything else answers "ok". */
    private inner class Origin {
        val server = ServerSocket(0, 512)
        val port get() = server.localPort
        val hits = AtomicInteger()
        val big = ByteArray(300_000).also { Random(11).nextBytes(it) }

        init {
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val s = try { server.accept() } catch (_: Exception) { break }
                    thread(isDaemon = true) {
                        try {
                            s.use {
                                it.soTimeout = 15_000
                                val head = readHead(it.getInputStream()) ?: return@use
                                hits.incrementAndGet()
                                val body = if (head.startsWith("GET /big")) big else "ok".toByteArray()
                                it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                it.getOutputStream().write(body)
                                it.getOutputStream().flush()
                            }
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        }
    }

    /** An upstream HTTP proxy that notes what it is asked for and with which credentials. */
    private inner class Upstream {
        val server = ServerSocket(0, 512)
        val port get() = server.localPort
        val asked: MutableList<String> = Collections.synchronizedList(ArrayList())

        init {
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val c = try { server.accept() } catch (_: Exception) { break }
                    thread(isDaemon = true) {
                        try {
                            c.use { client ->
                                val head = readHead(client.getInputStream()) ?: return@use
                                val lines = head.trim().split("\r\n")
                                val target = java.net.URL(lines[0].split(' ')[1])
                                asked.add(lines[0].split(' ')[1] + " " + (lines.firstOrNull { it.startsWith("Proxy-Authorization", true) } ?: "no-auth"))
                                Socket(target.host, target.port).use { up ->
                                    up.getOutputStream().write("GET ${target.file} HTTP/1.1\r\nHost: ${target.host}\r\nConnection: close\r\n\r\n".toByteArray())
                                    up.getInputStream().copyTo(client.getOutputStream())
                                }
                            }
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        }
    }

    private fun raw(port: Int, request: ByteArray, read: Boolean = true): String = try {
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", port), 5000)
            s.soTimeout = 3000
            try {
                s.getOutputStream().write(request)
                s.getOutputStream().flush()
                // Tell the forwarder nothing more is coming, so it does not wait for the rest of a request.
                s.shutdownOutput()
            } catch (_: Exception) {
                // The forwarder may hang up on nonsense before all of it is written.
            }
            if (read) try { s.getInputStream().readBytes().toString(Charsets.ISO_8859_1) } catch (_: Exception) { "" } else ""
        }
    } catch (e: Exception) {
        "connect failed: $e"
    }

    private fun get(forwarder: Int, origin: Int, path: String) =
        raw(forwarder, "GET http://127.0.0.1:$origin$path HTTP/1.1\r\nHost: 127.0.0.1:$origin\r\nConnection: close\r\n\r\n".toByteArray())

    @Test
    fun aProfileNeverGetsAForwarderWithoutAProxyBehindIt() {
        // "direct" and "none" are ways to write "no proxy". Opening a profile with one of them must fail,
        // not start a forwarder that sends its traffic straight out.
        for (text in listOf("direct", "none", "DIRECT", " none ", "", "   ", "not a proxy at all", "http://")) {
            assertTrue("a forwarder was started for '$text'", Native.start(text) <= 0)
        }
        // A real proxy gets one, on the address of this run and on no other.
        val host = Native.host
        assertTrue(host, host.startsWith("127.") && host != "127.0.0.1")
        val port = Native.start("socks5://user:pw@127.0.0.1:9")
        assertTrue(port > 0)
        Socket().use { it.connect(InetSocketAddress(host, port), 3000) }
        try {
            Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 1000) }
            org.junit.Assert.fail("the forwarder also answers on 127.0.0.1")
        } catch (_: java.io.IOException) {
        }
        // The proxy behind it is unreachable: the request fails there and is not sent directly.
        val origin = Origin()
        val got = Socket().use { s ->
            s.connect(InetSocketAddress(host, port), 3000)
            s.soTimeout = 40_000
            s.getOutputStream().write("GET http://127.0.0.1:${origin.port}/ping HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray())
            readHead(s.getInputStream()) ?: ""
        }
        assertTrue(got, got.startsWith("HTTP/1.1 502"))
        assertEquals(0, origin.hits.get())
        Native.stop(port)

        // Profiles from someone's file: "no proxy" in words becomes no proxy, so the list shows it as such.
        assertEquals("", Backup.importedProxy("direct"))
        assertEquals("", Backup.importedProxy("none"))
        assertEquals("", Backup.importedProxy(""))
        assertEquals("http://u:p@1.2.3.4:80", Backup.importedProxy("1.2.3.4:80:u:p"))
        assertEquals("socks5://h.example:1080", Backup.importedProxy("socks5://h.example:1080"))
        assertEquals("%%%", Backup.importedProxy("%%%"))
        val file = java.io.ByteArrayOutputStream().also { o ->
            java.util.zip.GZIPOutputStream(o).use {
                it.write("""{"format":"prisma-backup","version":2,"profiles":[{"name":"Titipan","proxy":"direct"},{"name":"Asli","proxy":"9.9.9.9:3128:u:p"}]}""".toByteArray())
            }
        }.toByteArray()
        assertEquals(2, Backup.importMerge(ctx, java.io.BufferedInputStream(java.io.ByteArrayInputStream(file)), "") {}.profiles)
        val db = Db.get(ctx)
        val byName = db.ids("").map { db.profile(it)!! }.associateBy { it.name }
        assertEquals("", byName["Titipan"]!!.proxy)
        assertEquals("", byName["Titipan"]!!.activeProxy)
        assertEquals("http://u:p@9.9.9.9:3128", byName["Asli"]!!.proxy)
    }

    @Test
    fun forwarderSurvivesHostileClientsAndStillFailsClosed() {
        val origin = Origin()
        val port = Core.start("")
        assertTrue(port > 0)
        assertTrue(get(port, origin.port, "/ping").endsWith("ok"))

        val rnd = Random(77)
        val hostile = time {
            // Connect and leave.
            repeat(400) { raw(port, ByteArray(0), read = false) }
            // Random bytes.
            repeat(300) { raw(port, ByteArray(1 + rnd.nextInt(4000)).also { b -> rnd.nextBytes(b) }) }
            // A request head that never ends.
            repeat(5) { assertFalse(raw(port, ByteArray(200_000) { 'A'.code.toByte() }).contains("200 OK")) }
            // Requests that look almost right.
            val almost = listOf(
                "CONNECT \r\n\r\n", "CONNECT host:99999 HTTP/1.1\r\n\r\n", "CONNECT :443 HTTP/1.1\r\n\r\n", "CONNECT [::1 HTTP/1.1\r\n\r\n",
                "CONNECT [] HTTP/1.1\r\n\r\n", "CONNECT [::1]:x HTTP/1.1\r\n\r\n", "GET / HTTP/1.1\r\n\r\n", "GET http:// HTTP/1.1\r\n\r\n",
                "GET http://@:80/ HTTP/1.1\r\n\r\n", "GET http://[::1/ HTTP/1.1\r\n\r\n", "GET http://é😀:80/ HTTP/1.1\r\n\r\n", "\r\n\r\n", " \r\n\r\n",
                "GET\r\n\r\n", "GET http://127.0.0.1:0/ HTTP/1.1\r\n\r\n", "GET http://127.0.0.1:${origin.port}?x HTTP/1.1\r\n\r\n", "POST http://h:1/ HTTP/9.9\r\nContent-Length: -5\r\n\r\n",
                "GET http://user:pa@ss@127.0.0.1:1/ HTTP/1.1\r\n\r\n", "OPTIONS * HTTP/1.1\r\n\r\n", "GET HTTP://127.0.0.1:1/ HTTP/1.1\r\n\r\n",
            )
            repeat(3) { for (a in almost) raw(port, a.toByteArray()) }
            // Structured nonsense.
            repeat(500) { raw(port, (junk(rnd, 12) + " " + junk(rnd, 12) + " " + junk(rnd, 6) + "\r\n" + junk(rnd, 30) + "\r\n\r\n").toByteArray()) }
        }

        // It still works: plain request, tunnel, and a large body.
        assertTrue("forwarder stopped serving after hostile input", get(port, origin.port, "/ping").endsWith("ok"))
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", port), 5000)
            s.soTimeout = 8000
            s.getOutputStream().write("CONNECT 127.0.0.1:${origin.port} HTTP/1.1\r\nHost: 127.0.0.1:${origin.port}\r\n\r\n".toByteArray())
            assertTrue(readHead(s.getInputStream())!!.startsWith("HTTP/1.1 200"))
            s.getOutputStream().write("GET /ping HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n".toByteArray())
            assertTrue(s.getInputStream().readBytes().toString(Charsets.ISO_8859_1).endsWith("ok"))
        }

        // Many downloads at once through the real forwarder.
        val saved = ConcurrentHashMap<Int, ByteArrayOutputStream>()
        val seq = AtomicInteger()
        Downloads.targets = { _, _ ->
            val b = ByteArrayOutputStream()
            DownloadTarget(b, { saved[seq.incrementAndGet()] = b; null }, {})
        }
        val threads = 16
        val each = 6
        val done = CountDownLatch(threads)
        val states = Collections.synchronizedList(ArrayList<Download>())
        val parallel = time {
            repeat(threads) { t ->
                thread {
                    repeat(each) { i ->
                        val d = Download(t * 100 + i, 1, "f")
                        Downloads.fetch(ctx, d, "http://127.0.0.1:${origin.port}/big", port, "UA", null, null, null, null)
                        states.add(d)
                    }
                    done.countDown()
                }
            }
            assertTrue("parallel downloads did not finish", done.await(120, TimeUnit.SECONDS))
        }
        assertEquals(threads * each, states.size)
        assertTrue("failed downloads: ${states.filter { it.state != Download.State.Done }.map { it.error }}", states.all { it.state == Download.State.Done })
        assertEquals(threads * each, saved.size)
        for (b in saved.values) assertArrayEquals(origin.big, b.toByteArray())

        // Idle half-open clients do not keep the forwarder from stopping.
        val idleSockets = (0 until 80).map { Socket("127.0.0.1", port).also { s -> s.getOutputStream().write("GET http://".toByteArray()) } }
        val stop = time { Core.stop(port) }
        idleSockets.forEach { try { it.close() } catch (_: Exception) {} }
        assertTrue("stopping took $stop ms", stop < 5000)
        assertTrue(get(port, origin.port, "/ping").startsWith("connect failed"))

        // Through an upstream proxy with a password, as a profile would.
        val up = Upstream()
        val chained = Core.start("http://user:p%40ss@127.0.0.1:${up.port}")
        val viaUp = Download(900, 1, "f")
        Downloads.fetch(ctx, viaUp, "http://127.0.0.1:${origin.port}/big", chained, "UA", null, null, null, null)
        assertEquals(viaUp.error, Download.State.Done, viaUp.state)
        assertEquals(1, up.asked.size)
        assertTrue(up.asked[0], up.asked[0].startsWith("http://127.0.0.1:${origin.port}/big ") && up.asked[0].endsWith("Basic dXNlcjpwQHNz"))
        Core.stop(chained)

        // The profile's proxy is down: the download fails and the site is never contacted directly.
        val dead = ServerSocket(0).use { it.localPort }
        for (proxy in listOf("socks5://127.0.0.1:$dead", "http://127.0.0.1:$dead", "socks4://127.0.0.1:$dead", "https://user:pw@127.0.0.1:$dead")) {
            val closed = Core.start(proxy)
            assertTrue(closed > 0)
            val before = origin.hits.get()
            val d = Download(901, 1, "f")
            Downloads.fetch(ctx, d, "http://127.0.0.1:${origin.port}/big", closed, "UA", null, null, null, null)
            assertEquals("download through dead $proxy", Download.State.Failed, d.state)
            assertEquals("the site was reached although $proxy is down", before, origin.hits.get())
            Core.stop(closed)
        }
        report("hostile_clients_ms=$hostile parallel_${threads * each}_downloads_ms=$parallel stop_with_80_idle_clients_ms=$stop origin_hits=${origin.hits.get()}")
        origin.server.close()
        up.server.close()
    }

    // ---- parsers ----------------------------------------------------------------------------------

    @Test
    fun parsersTakeAnyText() {
        val rnd = Random(4242)
        val failures = ArrayList<String>()
        fun must(what: String, input: String, block: () -> Unit) {
            try {
                block()
            } catch (t: Throwable) {
                if (failures.size < 20) failures.add("$what(${input.take(60)}): $t")
            }
        }
        /** Importers may refuse text, but only in the ways their callers handle. */
        fun mayRefuse(what: String, input: String, block: () -> Unit) {
            try {
                block()
            } catch (_: Exception) {
            } catch (_: StackOverflowError) {
            } catch (t: Throwable) {
                if (failures.size < 20) failures.add("$what(${input.take(60)}): $t")
            }
        }
        val sink = ArrayList<ByteArrayOutputStream>()
        Downloads.targets = { _, _ -> ByteArrayOutputStream().let { b -> sink.add(b); DownloadTarget(b, { null }, {}) } }
        val n = 25_000
        val took = time {
            for (i in 0 until n) {
                val s = if (i % 1000 == 0) junk(rnd, 5000) else junk(rnd)
                val t = junk(rnd, 8)
                must("Sites.of", s) { Sites.of(s) }
                must("hostOf", s) { CookieStore.hostOf(s) }
                must("Bulk.home", s) { Bulk.home(s) }
                must("Bulk.plan", s) { Bulk.plan(t, s, s, 3) { if (it.contains(':')) it else "ERR x" } }
                must("fileName", s) {
                    val name = Downloads.fileName(s, t, s)
                    check(name.isNotEmpty() && !name.contains('/') && !name.contains('\\') && !name.startsWith(".") && name.length <= 130) { "unsafe name '$name'" }
                }
                must("clean", s) { Downloads.clean(s) }
                must("maskProxy", s) { maskProxy(s) }
                must("userAgent", s) { Desktop.effectiveUa(s, i % 2 == 0, t) }
                must("fromSetCookie", s) { CookieText.fromSetCookie(s, t) }
                must("size", s) { Downloads.size(rnd.nextLong()) }
                mayRefuse("parseAny", s) { CookieText.parseAny(s, t) }
                mayRefuse("fromJson", s) { CookieText.fromJson(s) }
                if (i % 25 == 0) must("saveData", s) { Downloads.saveData(ctx, 1, "data:$s", t) }
                if (i % 200 == 0) sink.clear()
            }
        }
        // Shapes a cookie importer meets in practice, and some it should not.
        val shaped = listOf(
            "[1, null, true, \"x\", [], {}]", "[{\"name\":5,\"value\":{},\"domain\":null}]", "[{\"name\":\"a\"}]", "{\"cookies\":7}", "{\"name\":\"a\",\"value\":\"b\"}",
            "[{\"name\":\"a\",\"value\":\"b\",\"domain\":\".x.com\",\"expirationDate\":\"soon\",\"sameSite\":7,\"secure\":\"yes\"}]",
            "[{\"name\":\"a\",\"value\":\"b\",\"domain\":\".x.com\",\"expirationDate\":1e999}]", "# Netscape HTTP Cookie File\n.x.com\tTRUE\t/\tTRUE", "\t\t\t\t\t\t\t\t\t\t",
            ".x.com\tTRUE\t/\tTRUE\tnot-a-number\tname\tvalue", "a=b; c; =d; e=; ;;;", "=", ";", "\u0000", "[".repeat(200_000), "{\"a\":".repeat(100_000), "[" + "{},".repeat(200_000) + "{}]",
            "a=" + "x".repeat(2_000_000),
        )
        for (s in shaped) mayRefuse("parseAny", s) { CookieText.parseAny(s, "x.com") }
        Downloads.items.clear()
        assertEquals("parsers threw on text input", emptyList<String>(), failures)
        report("parser_fuzz_inputs=$n ms=$took shaped_cookie_inputs=${shaped.size}")
    }

    // ---- storage and backups ---------------------------------------------------------------------

    @Test
    fun largeAndDamagedDataDoNotBreakStorage() {
        val db = Db.get(ctx)
        val a = db.insert("A", "")

        // A cookie jar far larger than one cursor row can hold.
        val jar = (0 until 30_000).map { Ck("name$it", "v".repeat(150) + it + "é😀", ".site${it % 400}.example", expires = 1_900_000_000, secure = true) }
        val json = CookieText.toJson(jar)
        assertTrue("the jar should exceed 2 MB, is ${json.length}", json.length > 6_000_000)
        val store = time { db.setJar(a, json, true) }
        var back: Pair<String, Boolean>? = null
        val load = time { back = db.jar(a) }
        assertEquals(json.length, back!!.first.length)
        assertEquals(json, back!!.first)
        assertTrue(back!!.second)
        db.setJar(a, "[]", false)
        assertEquals("[]" to false, db.jar(a))
        assertEquals(null, db.jar(999))

        // Thousands of bookmarks and tabs.
        val marks = time {
            db.writableDatabase.beginTransaction()
            for (i in 0 until 5000) db.addBookmark(if (i % 2 == 0) 0 else a, "Bookmark $i é😀", "https://site$i.example/path?q=$i")
            db.writableDatabase.setTransactionSuccessful()
            db.writableDatabase.endTransaction()
            assertEquals(5000, db.bookmarks(a).size)
        }
        val tabs = (0 until 2000).map { SavedTab("https://site$it.example/" + "p".repeat(it % 300), "Tab $it") }
        db.saveTabs(a, tabs, 1999)
        assertEquals(2000, db.tabs(a).first.size)
        assertEquals(1999, db.tabs(a).second)
        // A page address of several megabytes is not stored at all: one row that size could not be read back.
        val huge = "data:text/html;base64," + "z".repeat(3_000_000)
        db.addBookmark(a, "huge", huge)
        assertEquals(5000, db.bookmarks(a).size)
        db.saveTabs(a, listOf(SavedTab("https://ok.example/", "ok"), SavedTab(huge, "huge"), SavedTab("https://shown.example/", "shown")), 2)
        assertEquals(listOf("https://ok.example/", "https://shown.example/"), db.tabs(a).first.map { it.url })
        assertEquals(1, db.tabs(a).second)
        // Oversized profile fields are cut, so the profile list can always be read.
        val fat = db.insert("n".repeat(5_000_000), "", "u".repeat(5_000_000), "h".repeat(5_000_000))
        db.profile(fat)!!.let { assertTrue(it.name.length == 200 && it.ua.length == 1000 && it.home.length == Db.MAX_URL) }
        db.query("").use { c -> var n = 0; while (c.moveToNext()) n++; assertEquals(2, n) }
        assertEquals("a proxy longer than a row can hold counts as invalid", 1, Bulk.plan("p", "", "1.2.3.4:80\n" + "x".repeat(5000) + ":80", 0) { "http://$it" }.bad.size)

        // A backup cut short or altered anywhere is refused or read, never fatal.
        reset()
        val small = Db.get(ctx)
        repeat(30) { p ->
            val id = small.insert("Akun $p", if (p % 2 == 0) "socks5://u:p@h$p.example:1080" else "")
            small.setJar(id, CookieText.toJson((0 until 20).map { Ck("c$it", "v$p-$it", ".s$it.example", secure = true) }), false)
            small.addBookmark(id, "B$p", "https://b$p.example/")
        }
        val rnd = Random(5)
        var refused = 0
        var read = 0
        var tried = 0
        for (password in listOf("", "s3cret")) {
            val out = ByteArrayOutputStream()
            Backup.export(ctx, out, password, {})
            val good = out.toByteArray()
            val variants = ArrayList<ByteArray>()
            // Encrypted files cost a key derivation per attempt, so fewer of them are tried.
            val scale = if (password.isEmpty()) 120 else 25
            for (cut in 0 until good.size step maxOf(1, good.size / scale)) variants.add(good.copyOf(cut))
            repeat(scale) { variants.add(good.clone().also { b -> val i = rnd.nextInt(b.size); b[i] = (b[i].toInt() xor (1 shl rnd.nextInt(8))).toByte() }) }
            repeat(scale / 3) { variants.add(ByteArray(rnd.nextInt(5000)).also { b -> rnd.nextBytes(b) }) }
            variants.add(good + good)
            for (v in variants) {
                tried++
                for (attempt in listOf<(BufferedInputStream) -> Unit>(
                    { Backup.kind(it, password) },
                    { Backup.importMerge(ctx, it, password, {}) },
                    { Backup.stageRestore(ctx, it, password, {}) },
                )) {
                    try {
                        attempt(BufferedInputStream(ByteArrayInputStream(v)))
                        read++
                    } catch (_: Exception) {
                        refused++
                    }
                }
                File(ctx.filesDir, "restore").deleteRecursively()
            }
        }
        assertTrue("damaged backups: refused=$refused read=$read", refused > 200)

        // A staged restore without a database is discarded at start-up and leaves the device as it was.
        val before = Db.get(ctx).count()
        val staging = File(ctx.filesDir, "restore").apply { mkdirs() }
        File(staging, "READY").writeText("1")
        File(staging, "webview/Default").mkdirs()
        Db.get(ctx).close()
        Db::class.java.getDeclaredField("inst").apply { isAccessible = true }.set(null, null)
        assertFalse(Backup.applyStaged(ctx))
        assertFalse("the broken staged restore is still there", staging.exists())
        assertEquals(before, Db.get(ctx).count())

        // A crash report is kept once and then gone.
        CrashLog.write(ctx, IllegalStateException("boom"), "main")
        val crash = CrashLog.take(ctx)!!
        assertTrue(crash, crash.startsWith("Prisma ") && crash.contains("IllegalStateException: boom"))
        assertEquals(null, CrashLog.take(ctx))
        report("jar_chars=${json.length} jar_store_ms=$store jar_load_ms=$load bookmarks_5000_ms=$marks damaged_backups_tried=$tried refused=$refused read=$read")
    }

    // ---- lifecycle races and random presses ---------------------------------------------------------

    @Test
    fun windowsThatOutliveTheirScreenDoNotCrash() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val main = controller.get()
        val open = Sheet(main, "Masih terbuka", "x").show()
        controller.pause().stop().destroy()
        // What a background job does when it finishes after the screen is gone.
        open.dismiss()
        open.dismiss()
        main.notice("Selesai", "x")
        main.confirm("a", "b", "c") {}
        main.actionSheet("a", "b", listOf(Choice("x") {}))
        Sheet(main, "x").action("y") {}.cancel().show().dismiss()
        idle()

        // The crash report prompt appears on the next start and offers to copy it.
        CrashLog.write(ctx, RuntimeException("previous run"), "main")
        val again = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle()
        assertTrue(texts(sheet()).contains("Aplikasi sempat tertutup sendiri"))
        tap(sheet(), "Salin laporan")
        val clip = (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).primaryClip!!.getItemAt(0).text.toString()
        assertTrue(clip.contains("previous run"))
        again.finish()
    }

    @Test
    fun randomPressesOnEveryScreen() {
        val db = Db.get(ctx)
        repeat(40) { db.insert("Profil ${it + 1}", if (it % 3 == 0) "" else "socks5://u$it:p@h$it.proxy.example:1080", home = if (it % 2 == 0) "https://x.com" else "") }
        repeat(30) { db.addBookmark(if (it % 2 == 0) 0 else 1, "B$it", "https://b$it.example/") }
        repeat(25) { Downloads.items.add(Download(it, 1, "file$it.bin").apply { state = Download.State.values()[it % 4]; total = 1000; done = it * 40L }) }
        CookieSources.open = { _, _ -> Monkey.FakeCookies(400) }
        // "Tes proxy" starts a real network probe; everything else is fair game.
        val skip = listOf("Tes proxy")
        // The bulk check gets answers made up here, some of them late, instead of a network.
        ProxyCheck.probe = { proxy, _ -> if (proxy.hashCode() % 3 == 0) "ERR\nuji" else "OK\n${(proxy.hashCode() and 0xFFF)}\n$proxy\n{\"countryCode\":\"ID\"}" }
        var presses = 0
        val took = time {
            for (seed in 1L..6L) {
                if (db.count() < 5) repeat(10) { db.insert("Lagi $it", if (it % 2 == 0) "" else "http://10.0.0.$it:8080") }
                val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
                idle()
                presses += Monkey.run(main, 500, seed, skip)
                dialog()?.dismiss()
                main.finish()

                if (db.count() == 0L) db.insert("Sisa", "")
                val browser = Robolectric.buildActivity(BrowserActivity::class.java, Intent(ctx, BrowserActivity::class.java).putExtra("id", db.readableDatabase.compileStatement("SELECT MIN(_id) FROM profiles").simpleQueryForLong())).setup().get()
                idle()
                // Robolectric has no multi-profile WebView, so the browser shows its "update WebView" sheet. Close it and press on.
                dialog()?.dismiss()
                browser.onTrimMemory(80)
                presses += Monkey.run(browser, 400, seed * 31, skip + listOf("Matikan proxy", "Nyalakan proxy", "Tutup profil"))
                dialog()?.dismiss()
                browser.finish()

                if (db.count() == 0L) db.insert("Sisa", "")
                val pid = db.readableDatabase.compileStatement("SELECT MIN(_id) FROM profiles").simpleQueryForLong()
                val cookies = Robolectric.buildActivity(CookiesActivity::class.java, Intent(ctx, CookiesActivity::class.java).putExtra("id", pid).putExtra("url", if (seed % 2 == 0L) "https://x.com/home" else "")).setup().get()
                idle()
                presses += Monkey.run(cookies, 400, seed * 77, skip)
                dialog()?.dismiss()
                cookies.finish()
                idle()
            }
        }
        // A browser opened for a profile that no longer exists just closes.
        if (db.count() == 0L) db.insert("Sisa", "")
        val gone = Robolectric.buildActivity(BrowserActivity::class.java, Intent(ctx, BrowserActivity::class.java).putExtra("id", 987654L)).setup().get()
        assertTrue(gone.isFinishing)
        val none = Robolectric.buildActivity(CookiesActivity::class.java, Intent(ctx, CookiesActivity::class.java)).setup().get()
        assertTrue(none.isFinishing)

        // The cookie screen with a very large jar.
        CookieSources.open = { _, _ -> Monkey.FakeCookies(20_000) }
        val pid = db.readableDatabase.compileStatement("SELECT MIN(_id) FROM profiles").simpleQueryForLong()
        var rows = 0
        val big = time {
            val cookies = Robolectric.buildActivity(CookiesActivity::class.java, Intent(ctx, CookiesActivity::class.java).putExtra("id", pid)).setup().get()
            idle()
            val list = all(content(cookies), ListView::class.java).single()
            rows = list.adapter.count
            var row: View? = null
            for (i in 0 until rows) row = list.adapter.getView(i, row, list)
            cookies.finish()
        }
        assertTrue("rows listed for 20000 cookies: $rows", rows > 0)
        Downloads.items.clear()
        report("monkey_presses=$presses monkey_ms=$took profiles_left=${db.count()} cookie_screen_20000_cookies_rows=$rows ms=$big")
        assertTrue("the monkey pressed almost nothing ($presses)", presses > 2000)
    }

    // ---- backups under load ---------------------------------------------------------------------

    @Test
    fun backupsStayWholeWhileEverythingElseIsGoingOn() {
        ctx.getSharedPreferences("auto-backup", Context.MODE_PRIVATE).edit().clear().commit()
        BrowserActivity.open.set(0)
        val db = Db.get(ctx)
        val rnd = Random(11)
        val jar = CookieText.toJson((0 until 40).map { Ck("c$it", "v".repeat(1 + it), ".site$it.example") })
        db.writableDatabase.beginTransaction()
        repeat(3000) {
            val id = db.insert("P$it", if (it % 3 == 0) "" else "socks5://u$it:p@10.0.${it / 250}.${it % 250}:1080")
            if (it % 4 == 0) db.setJar(id, jar, false)
            if (it % 50 == 0) db.saveTabs(id, listOf(SavedTab("https://t$it.example/", "t", it % 100 == 0)), 0)
        }
        db.writableDatabase.setTransactionSuccessful()
        db.writableDatabase.endTransaction()

        // 1. A whole-app export while another thread keeps changing the database. Every database
        //    file that ends up in a backup must be a sound database, not one caught mid-write.
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        val writes = AtomicInteger()
        val writerError = java.util.concurrent.atomic.AtomicReference<Throwable>()
        val writer = thread {
            val r = Random(5)
            try {
                while (!stop.get()) {
                    val id = db.insert("W${writes.incrementAndGet()}", "http://h${r.nextInt(999)}.example:8080")
                    db.setJar(id, jar, r.nextBoolean())
                    db.saveTabs(id, (0 until r.nextInt(6)).map { SavedTab("https://w$it.example/", "w") }, 0)
                    db.addBookmark(id, "b", "https://b${r.nextInt(99)}.example/")
                    if (r.nextInt(3) == 0) db.delete(id)
                    if (r.nextInt(40) == 0) db.deleteMany(db.ids("W").take(20))
                }
            } catch (t: Throwable) {
                writerError.set(t)
            }
        }
        var exports = 0
        val exportMs = time {
            repeat(14) { round ->
                val pw = if (round % 2 == 0) "" else "pw"
                val out = ByteArrayOutputStream()
                val s = Backup.export(ctx, out, pw) {}
                val bytes = out.toByteArray()
                assertEquals(s.profiles, Backup.verify(BufferedInputStream(ByteArrayInputStream(bytes)), pw))
                if (round % 2 == 0) {
                    val copy = File(ctx.cacheDir, "copy-$round.db")
                    java.util.zip.ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                        while (true) {
                            val e = zip.nextEntry ?: break
                            if (e.name == "db/lite.db") copy.writeBytes(zip.readBytes())
                        }
                    }
                    android.database.sqlite.SQLiteDatabase.openDatabase(copy.path, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use { d ->
                        d.rawQuery("PRAGMA integrity_check", null).use { c ->
                            assertTrue(c.moveToFirst())
                            assertEquals("the database inside backup $round", "ok", c.getString(0))
                        }
                        d.rawQuery("SELECT COUNT(*) FROM profiles", null).use { c -> c.moveToFirst(); assertTrue(c.getInt(0) >= 3000 - 0) }
                    }
                    copy.delete()
                }
                exports++
            }
        }
        stop.set(true)
        writer.join()
        writerError.get()?.let { throw AssertionError("the writer was broken by the export", it) }
        assertTrue("the writer barely ran (${writes.get()})", writes.get() > 50)

        // 2. Scheduled backups with a folder that fails in a different way every time.
        val dir = File(ctx.cacheDir, "auto-stress").apply { deleteRecursively(); mkdirs() }
        File(dir, "prisma-otomatis-20190101-000000.lcb").writeText("someone else's")
        val folder = Monkey.DirFolder(dir)
        AutoBackup.setTree(ctx, "content://x/tree/primary%3AP")
        var now = 1_800_000_000_000L
        AutoBackup.save(ctx, true, 1, 3, "", now)
        fun ours() = dir.list()!!.filter { Monkey.AUTO_NAME.matches(it) && !it.contains("20190101") }
        var done = 0
        var failed = 0
        var later = 0
        val chaosMs = time {
            repeat(60) { i ->
                now += 26 * 3_600_000L
                folder.failAfter = -1; folder.corruptRead = false; folder.failDelete = false; folder.failCreate = false
                BrowserActivity.open.set(0)
                var asks = 0
                var abortAt = Int.MAX_VALUE
                val clean = i % 5 == 4
                if (!clean) when (rnd.nextInt(7)) {
                    0 -> folder.failAfter = rnd.nextInt(400_000).toLong()
                    1 -> folder.corruptRead = true
                    2 -> folder.failDelete = true
                    3 -> folder.failCreate = true
                    4 -> abortAt = rnd.nextInt(4000)
                    5 -> BrowserActivity.open.set(1)
                    else -> { folder.failAfter = rnd.nextInt(2000).toLong(); folder.failDelete = true }
                }
                when (val r = AutoBackup.run(ctx, false, folder, now) { ++asks > abortAt }) {
                    is AutoBackup.Result.Done -> done++
                    is AutoBackup.Result.Failed -> failed++
                    AutoBackup.Result.Later -> later++
                    else -> if (clean) error("a clean run did nothing: $r")
                }
                // Whatever went wrong, the other install's file is never touched.
                assertEquals("someone else's", File(dir, "prisma-otomatis-20190101-000000.lcb").readText())
                if (clean) {
                    val files = ours()
                    assertTrue("after a clean run there are ${files.size} files", files.size in 1..3)
                    val n = db.count().toInt()
                    for (f in files) assertEquals("$f is not a whole backup", n, Backup.verify(BufferedInputStream(java.io.FileInputStream(File(dir, f))), ""))
                }
            }
        }
        BrowserActivity.open.set(0)
        assertTrue("chaos never produced each outcome: done=$done failed=$failed later=$later", done >= 12 && failed >= 5 && later >= 2)
        dir.deleteRecursively()

        // 3. Single-profile files with random damage: either refused whole or taken whole, never a crash.
        val one = db.readableDatabase.compileStatement("SELECT MIN(_id) FROM profiles").simpleQueryForLong()
        val original = db.profile(one)!!
        val originalJar = db.jar(one)!!.first
        var refused = 0
        var taken = 0
        val fuzzMs = time {
            for (pw in listOf("", "pw")) {
                val good = ByteArrayOutputStream().also { Backup.exportProfile(ctx, one, it, pw) }.toByteArray()
                repeat(if (pw.isEmpty()) 500 else 120) {
                    val bad = when (rnd.nextInt(5)) {
                        0 -> good.copyOf(rnd.nextInt(good.size))
                        1 -> good.copyOf().also { b -> repeat(1 + rnd.nextInt(4)) { b[rnd.nextInt(b.size)] = rnd.nextInt(256).toByte() } }
                        2 -> good + ByteArray(1 + rnd.nextInt(300)).also(rnd::nextBytes)
                        3 -> ByteArray(rnd.nextInt(600)).also(rnd::nextBytes)
                        else -> good.copyOfRange(rnd.nextInt(good.size), good.size)
                    }
                    val before = db.count()
                    try {
                        Backup.importMerge(ctx, BufferedInputStream(ByteArrayInputStream(bad)), pw) {}
                        taken++
                        assertEquals(before + 1, db.count())
                        // A file that is taken (bytes added after its end, say) must give the profile exactly as it was.
                        val got = db.profile(db.lastId())!!
                        assertEquals(listOf(original.name, original.proxy, original.fpSeed.toString()), listOf(got.name, got.proxy, got.fpSeed.toString()))
                        assertEquals(originalJar, db.jar(got.id)!!.first)
                    } catch (_: Exception) {
                        refused++
                        assertEquals("a refused file left something behind", before, db.count())
                    }
                }
            }
        }
        assertTrue("almost nothing was refused: taken=$taken refused=$refused", refused > 350)
        report("export_under_writes=$exports in ${exportMs}ms writes=${writes.get()} auto_chaos_60_runs_ms=$chaosMs done=$done failed=$failed later=$later fuzz_one_profile_files=${taken + refused} refused=$refused ms=$fuzzMs")
    }

    @Test
    fun oneProfileExportAndBackupSettingsThroughTheScreen() {
        ctx.getSharedPreferences("auto-backup", Context.MODE_PRIVATE).edit().clear().commit()
        BrowserActivity.open.set(0)
        val db = Db.get(ctx)
        db.insert("Lain", "socks5://u:p@other.example:1080")
        val id = db.insert("Akun / Toko: é", "socks5://u:p@h.example:1080")
        db.setJar(id, CookieText.toJson(listOf(Ck("sid", "abc", ".x.com"))), false)
        fun result(a: Activity, request: Int, uri: android.net.Uri) {
            Activity::class.java.getDeclaredMethod("onActivityResult", Int::class.java, Int::class.java, Intent::class.java)
                .apply { isAccessible = true }.invoke(a, request, Activity.RESULT_OK, Intent().setData(uri))
        }
        fun waitFor(vararg titles: String): List<String> {
            val deadline = System.currentTimeMillis() + 60_000
            while (System.currentTimeMillis() < deadline) {
                idle()
                val t = dialog()?.let { texts(it.window!!.decorView) }
                if (t != null && titles.any { it in t }) return t
                Thread.sleep(20)
            }
            error("none of ${titles.toList()} appeared: ${dialog()?.let { texts(it.window!!.decorView) }}")
        }

        // Long-press a profile, export it with a password, and have Android recreate the screen behind the file picker.
        val first = Robolectric.buildActivity(MainActivity::class.java).setup()
        idle()
        val list = profileList(first.get())
        val pos = (0 until list.adapter.count).first { list.adapter.getItemId(it) == id }
        list.onItemLongClickListener!!.onItemLongClick(list, null, pos, id)
        idle()
        tap(sheet(), "Ekspor profil ini")
        all(sheet(), EditText::class.java).single().setText("rahasia")
        tap(sheet(), "Pilih lokasi simpan")
        val started = org.robolectric.Shadows.shadowOf(first.get()).nextStartedActivity
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, started.action)
        val title = started.getStringExtra(Intent.EXTRA_TITLE)!!
        assertTrue("file name '$title'", Regex("prisma-profil-[A-Za-z0-9 _-]+\\.lcb").matches(title))
        val state = android.os.Bundle()
        first.saveInstanceState(state).pause().stop().destroy()
        val second = Robolectric.buildActivity(MainActivity::class.java).create(state).start().resume().visible().get()
        val uri = android.net.Uri.parse("content://prisma.test/one.lcb")
        val file = ByteArrayOutputStream()
        org.robolectric.Shadows.shadowOf(ctx.contentResolver).registerOutputStream(uri, file)
        result(second, 12, uri)
        assertTrue(waitFor("Ekspor selesai", "Gagal").contains("Ekspor selesai"))
        dialog()!!.dismiss()
        val bytes = file.toByteArray()
        assertEquals("the file was written without the password", "LCB3", String(bytes, 0, 4))
        assertEquals(1, Backup.verify(BufferedInputStream(ByteArrayInputStream(bytes)), "rahasia"))
        Backup.importMerge(ctx, BufferedInputStream(ByteArrayInputStream(bytes)), "rahasia") {}
        assertEquals("the right profile, not the first one", "Akun / Toko: é", db.profile(db.lastId())!!.name)
        // The profile was deleted while the file picker was open: a message, not a crash, and no file left.
        db.delete(id)
        val gone = ByteArrayOutputStream()
        val goneUri = android.net.Uri.parse("content://prisma.test/gone.lcb")
        org.robolectric.Shadows.shadowOf(ctx.contentResolver).registerOutputStream(goneUri, gone)
        result(second, 12, goneUri)
        assertTrue(waitFor("Ekspor selesai", "Gagal").contains("Gagal"))
        dialog()!!.dismiss()

        // Backup settings: the schedule cannot be switched on without a folder.
        tap(content(second), "Pengaturan")
        tap(sheet(), "Cadangan otomatis")
        assertTrue(texts(sheet()).contains("Belum dipilih"))
        all(sheet(), Toggle::class.java).single().performClick()
        idle()
        tap(sheet(), "Simpan")
        assertTrue(texts(sheet()).contains("Pilih folder dulu"))
        assertFalse(AutoBackup.settings(ctx).on)
        dialog()!!.dismiss()
        // A folder is picked: it is shown, remembered, and the switch works.
        tap(content(second), "Pengaturan")
        tap(sheet(), "Cadangan otomatis")
        all(sheet(), EditText::class.java).single().setText("kunci")
        tap(sheet(), "Tiap minggu")
        tap(sheet(), "Pilih folder")
        result(second, 13, android.net.Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ADownload%2FPrisma"))
        idle()
        assertTrue(texts(sheet()).toString(), texts(sheet()).contains("Download/Prisma"))
        assertEquals("what was typed before picking the folder is kept", "kunci", all(sheet(), EditText::class.java).single().text.toString())
        all(sheet(), Toggle::class.java).single().performClick()
        idle()
        tap(sheet(), "Simpan")
        val saved = AutoBackup.settings(ctx)
        assertTrue(saved.on)
        assertEquals(listOf<Any>(7, "kunci"), listOf(saved.days, saved.password))
        assertEquals(1, (ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as android.app.job.JobScheduler).allPendingJobs.size)
        // The folder cannot be reached (here: no such provider). "Back up now" says so.
        tap(content(second), "Pengaturan")
        tap(sheet(), "Cadangan otomatis")
        tap(sheet(), "Cadangkan sekarang")
        assertTrue(waitFor("Gagal", "Cadangan tersimpan").contains("Gagal"))
        dialog()!!.dismiss()
        assertTrue(AutoBackup.settings(ctx).lastError.isNotEmpty())
        // Opening the app with a due backup and an unreachable folder must not disturb anything.
        second.finish()
        val third = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle()
        Thread.sleep(300)
        idle()
        third.finish()
        ctx.getSharedPreferences("auto-backup", Context.MODE_PRIVATE).edit().clear().commit()
    }

    // ---- tab counts and "last opened" -------------------------------------------------------------

    @Test
    fun tabCountsAndLastOpenedHoldUpUnderLoad() {
        val db = Db.get(ctx)
        val rnd = Random(23)
        fun someTabs(k: Int) = (0 until k).map { SavedTab("https://s$it.example/p", "t$it", it % 2 == 0) }
        val tabs = HashMap<Long, Int>()
        val alive = ArrayList<Long>()
        db.writableDatabase.beginTransaction()
        repeat(5000) {
            val id = db.insert("P$it", if (it % 2 == 0) "" else "socks5://u:p@10.0.${it / 250}.${it % 250}:1080")
            val k = when (rnd.nextInt(10)) { 0, 1, 2 -> 0; 9 -> 100; else -> 1 + rnd.nextInt(12) }
            if (k > 0) db.saveTabs(id, someTabs(k), rnd.nextInt(k))
            tabs[id] = k
            alive.add(id)
        }
        db.writableDatabase.setTransactionSuccessful()
        db.writableDatabase.endTransaction()

        // 1. Twenty thousand random actions with a clock that jumps back, forward and to nonsense,
        //    checked against a plain model of what should be kept.
        val lastUsed = HashMap<Long, Long>()
        val order = ArrayList<Long>()
        fun forget(id: Long) { tabs.remove(id); lastUsed.remove(id); order.remove(id) }
        fun pick() = alive[rnd.nextInt(alive.size)]
        var clock = 1_700_000_000_000L
        var opens = 0
        var jumps = 0
        val opsMs = time {
            repeat(20_000) { step ->
                when (rnd.nextInt(20)) {
                    0 -> { clock -= rnd.nextInt(1_700_000_000); jumps++ }
                    1 -> { clock = longArrayOf(0L, -1L, Long.MAX_VALUE, 1L, Db.MAX_TIME, 946_684_800_000L, Long.MIN_VALUE)[rnd.nextInt(7)]; jumps++ }
                    2 -> clock = 1_700_000_000_000L + rnd.nextInt(1_000_000_000)
                    3 -> if (alive.size > 4000) { val id = alive.removeAt(rnd.nextInt(alive.size)); db.delete(id); forget(id) }
                    4 -> if (alive.size > 4000 && rnd.nextInt(4) == 0) {
                        val gone = (0 until 1 + rnd.nextInt(30)).map { alive.removeAt(rnd.nextInt(alive.size)) }
                        db.deleteMany(gone)
                        gone.forEach(::forget)
                    }
                    5, 6 -> { val id = pick(); val k = if (rnd.nextInt(6) == 0) 100 else rnd.nextInt(9); db.saveTabs(id, someTabs(k), if (k == 0) -1 else rnd.nextInt(k)); tabs[id] = k }
                    else -> {
                        val id = pick()
                        db.touch(id, clock)
                        order.remove(id)
                        order.add(id)
                        lastUsed[id] = clock.coerceIn(1, Db.MAX_TIME)
                        opens++
                        if (clock in 0 until Db.MAX_TIME) clock += rnd.nextInt(600_000)
                    }
                }
                if (step % 250 == 0) assertEquals("the latest after $step actions", order.lastOrNull() ?: 0L, db.latestOpened())
            }
        }
        val seen = HashMap<Long, Pair<Int, Long>>()
        val scanMs = time { db.query("").use { c -> while (c.moveToNext()) seen[c.getLong(0)] = c.getInt(5) to c.getLong(4) } }
        assertEquals(alive.size, seen.size)
        for (id in alive) {
            assertEquals("tabs of $id", tabs[id], seen[id]!!.first)
            assertEquals("last opened of $id", lastUsed[id] ?: 0L, seen[id]!!.second)
        }
        assertEquals(order.last(), db.latestOpened())
        val kept = db.readableDatabase.rawQuery("SELECT _id FROM profiles WHERE opened > 0 ORDER BY opened", null).use { c -> ArrayList<Long>().apply { while (c.moveToNext()) add(c.getLong(0)) } }
        assertEquals("the whole order of opening survived the clock", order, kept)

        // 2. Every row of the real screen shows what the model says, and exactly one is marked.
        val screen = Robolectric.buildActivity(MainActivity::class.java).setup()
        idle()
        val list = profileList(screen.get())
        assertEquals(alive.size, list.adapter.count)
        var marked = 0
        val drawMs = time {
            var row: View? = null
            val now = System.currentTimeMillis()
            for (i in 0 until list.adapter.count) {
                row = list.adapter.getView(i, row, list)
                val id = list.adapter.getItemId(i)
                val want = Ago.line(tabs[id]!!, lastUsed[id] ?: 0L, id == order.last(), now)
                val shown = texts(row!!)
                if (!shown.contains(want)) error("row of profile $id shows $shown, expected '$want'")
                if (shown.any { it.contains("Terakhir dibuka") }) marked++
            }
        }
        assertEquals(1, marked)

        // 3. The list is reloaded and drawn again and again while another thread opens profiles,
        //    saves tabs, and makes and deletes profiles underneath it.
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        val failure = java.util.concurrent.atomic.AtomicReference<Throwable>()
        val writes = AtomicInteger()
        val scratch = Collections.synchronizedList(ArrayList<Long>())
        val writer = thread {
            val r = Random(9)
            try {
                while (!stop.get()) {
                    val id = alive[r.nextInt(alive.size)]
                    when (r.nextInt(6)) {
                        0 -> db.saveTabs(id, someTabs(r.nextInt(40)), 0)
                        1 -> scratch.add(db.insert("Sementara", ""))
                        2 -> if (scratch.isNotEmpty()) db.delete(scratch.removeAt(0))
                        else -> db.touch(id, if (r.nextInt(5) == 0) r.nextLong() else System.currentTimeMillis())
                    }
                    writes.incrementAndGet()
                }
            } catch (t: Throwable) {
                failure.set(t)
            }
        }
        var reloads = 0
        val raceMs = time {
            val until = System.currentTimeMillis() + 6000
            while (System.currentTimeMillis() < until) {
                screen.pause().resume()
                idle()
                val l = profileList(screen.get())
                var row: View? = null
                repeat(40) {
                    val n = l.adapter.count
                    if (n > 0) row = l.adapter.getView(rnd.nextInt(n), row, l)
                }
                reloads++
            }
        }
        stop.set(true)
        writer.join()
        failure.get()?.let { throw AssertionError("the writer was broken", it) }
        assertTrue("the race barely ran: reloads=$reloads writes=${writes.get()}", reloads > 20 && writes.get() > 500)
        db.deleteMany(ArrayList(scratch))
        // Afterwards the list still agrees with the tables, row by row.
        db.query("").use { c ->
            assertEquals(alive.size, c.count)
            while (c.moveToNext()) assertEquals("tabs of ${c.getLong(0)}", db.tabs(c.getLong(0)).first.size, c.getInt(5))
        }
        assertEquals(1, db.readableDatabase.compileStatement("SELECT COUNT(*) FROM profiles WHERE opened = (SELECT MAX(opened) FROM profiles)").simpleQueryForLong())
        screen.get().finish()

        // 4. All of it through a backup into an empty app.
        val counts = db.query("").use { c -> ArrayList<Pair<Int, Long>>().apply { while (c.moveToNext()) add(c.getInt(5) to c.getLong(4)) } }
        val file = ByteArrayOutputStream()
        val exportMs = time { Backup.export(ctx, file, "") {} }
        reset()
        val back = Db.get(ctx)
        val importMs = time { Backup.importMerge(ctx, BufferedInputStream(ByteArrayInputStream(file.toByteArray())), "") {} }
        val now = System.currentTimeMillis()
        back.query("").use { c ->
            assertEquals(counts.size, c.count)
            var i = 0
            while (c.moveToNext()) {
                val (k, used) = counts[i++]
                assertEquals("tabs of imported profile $i", k, c.getInt(5))
                // The time comes back as it was. Only a time that had not come yet when the file was read
                // is pulled back to that moment (the test's clock and the app's are not the same clock here).
                val got = c.getLong(4)
                val want = used.coerceAtLeast(0)
                if (got != want) assertTrue("last opened of imported profile $i: $got, was $want", want > now - 600_000 && got in (now - 600_000)..want)
            }
        }
        report("tabs_last_opened profiles=${alive.size} actions=20000 opens=$opens clock_jumps=$jumps ms=$opsMs scan_ms=$scanMs draw_all_rows_ms=$drawMs race_reloads=$reloads race_writes=${writes.get()} race_ms=$raceMs export_ms=$exportMs import_ms=$importMs")
    }

    @Test
    fun aProfileThatCouldNotBeOpenedIsNotMarkedAsOpened() {
        // This machine has no WebView that supports separate profiles, which is exactly the case of a
        // phone whose WebView is too old: the browser screen shows a message and opens nothing.
        // Such a visit must not count as "opened", and must not invent tabs.
        val db = Db.get(ctx)
        val a = db.insert("A", "")
        val b = db.insert("B", "")
        val browser = Robolectric.buildActivity(BrowserActivity::class.java, Intent(ctx, BrowserActivity::class.java).putExtra("id", b)).setup()
        idle()
        browser.pause()
        idle()
        val tabs = db.query("").use { c -> HashMap<Long, Int>().apply { while (c.moveToNext()) put(c.getLong(0), c.getInt(5)) } }
        assertEquals(mapOf(a to 0, b to 0), tabs)
        assertEquals(listOf(0L, 0L, 0L), listOf(db.lastUsed(a), db.lastUsed(b), db.latestOpened()))
        browser.stop().destroy()
    }

    // ---- order, narrowing, groups, and things done to many profiles --------------------------------

    @Test
    fun listViewsAndBulkActionsHoldUpUnderLoad() {
        val db = Db.get(ctx)
        val rnd = Random(41)
        class M(val id: Long, var name: String, var proxy: String, var on: Boolean = true, var group: Long = 0, var tabs: Int = 0, var opened: Long = 0, var state: Int = 0, var ms: Int = 0)
        val model = LinkedHashMap<Long, M>()
        val pool = (0 until 300).map { "socks5://u$it:p@10.1.${it / 250}.${it % 250}:1080" }
        db.writableDatabase.beginTransaction()
        repeat(5000) {
            val name = when (it % 5) { 0 -> "Akun ${it / 5 + 1}"; 1 -> "akun ${it / 5 + 1}"; 2 -> "Toko ${rnd.nextInt(50)}"; 3 -> "Z%_'\\ $it"; else -> "Profil ${it + 1}" }
            val proxy = if (it % 4 == 0) "" else pool[rnd.nextInt(pool.size)]
            val id = db.insert(name, proxy)
            model[id] = M(id, name, proxy)
        }
        db.writableDatabase.setTransactionSuccessful()
        db.writableDatabase.endTransaction()
        val groups = (0 until 12).map { db.addGroup("Grup $it", it) }
        val tab = SavedTab("https://t.example/", "t")
        var clock = 0L

        fun expected(show: Show, filter: String): List<Long> {
            val rows = model.values.filter { m ->
                (filter.isBlank() || m.name.lowercase().contains(filter.trim().lowercase()) || m.proxy.lowercase().contains(filter.trim().lowercase())) &&
                    (show.group == Show.ALL || m.group == show.group) &&
                    when (show.only) {
                        Show.Only.All -> true
                        Show.Only.Never -> m.opened == 0L
                        Show.Only.Tabs -> m.tabs > 0
                        Show.Only.ProxyOff -> m.proxy.isNotEmpty() && !m.on
                        Show.Only.NoProxy -> m.proxy.isEmpty()
                        Show.Only.Dead -> m.proxy.isNotEmpty() && m.state == ProxyCheck.DEAD
                        Show.Only.Slow -> m.proxy.isNotEmpty() && m.state == ProxyCheck.SLOW
                    }
            }
            return when (show.sort) {
                Show.Sort.Created -> rows.sortedBy { it.id }
                Show.Sort.Newest -> rows.sortedByDescending { it.id }
                Show.Sort.Opened -> rows.sortedWith(compareByDescending<M> { it.opened }.thenBy { it.id })
                Show.Sort.Tabs -> rows.sortedWith(compareByDescending<M> { it.tabs }.thenBy { it.id })
                Show.Sort.Speed -> rows.sortedWith(compareBy<M> { when (it.state) { 1 -> 0; 2 -> 1; 0 -> 2; else -> 3 } }.thenBy { if (it.state == 1 || it.state == 2) it.ms else 0 }.thenBy { it.id })
                Show.Sort.Name -> rows.sortedWith(
                    compareBy<M> { it.name.trimEnd { ch -> ch in '0'..'9' }.lowercase() }.thenBy { it.name.takeLastWhile { ch -> ch in '0'..'9' }.toLongOrNull() ?: 0L }.thenBy { it.name }.thenBy { it.id }
                )
            }.map { it.id }
        }

        // 1. Six thousand random changes, with every way of showing the list checked against a plain model along the way.
        var views = 0
        val searches = listOf("", "", "akun", "AKUN 1", "10.1.0", "%", "_", "'", "\\", "toko 4", "zzz-tidak-ada", "  profil 12 ")
        val changeMs = time {
            repeat(6000) { step ->
                val m = model.values.elementAt(rnd.nextInt(model.size))
                when (rnd.nextInt(12)) {
                    0, 1 -> { clock += 1 + rnd.nextInt(5); db.touch(m.id, clock); m.opened = maxOf(clock, (model.values.maxOf { it.opened }) + 1); clock = m.opened }
                    2, 3 -> { val k = rnd.nextInt(6); db.saveTabs(m.id, List(k) { tab }, 0); m.tabs = k }
                    4 -> { m.on = !m.on; db.setProxyOn(m.id, m.on) }
                    5 -> {
                        val some = List(1 + rnd.nextInt(40)) { model.values.elementAt(rnd.nextInt(model.size)) }
                        val g = if (rnd.nextInt(4) == 0) 0L else groups[rnd.nextInt(groups.size)]
                        db.setGroup(some.map { it.id }, g)
                        some.forEach { it.group = g }
                    }
                    6, 7 -> {
                        val proxy = pool[rnd.nextInt(pool.size)]
                        val state = 1 + rnd.nextInt(3)
                        val ms = if (state == ProxyCheck.DEAD) 0 else rnd.nextInt(9000)
                        db.setCheck(proxy, state, ms, "ID")
                        model.values.filter { it.proxy == proxy }.forEach { it.state = state; it.ms = ms }
                    }
                    8 -> {
                        val some = List(1 + rnd.nextInt(30)) { model.values.elementAt(rnd.nextInt(model.size)) }.distinctBy { it.id }
                        val plan = Bulk.spread(some.size, (0 until 1 + rnd.nextInt(5)).joinToString("\n") { pool[rnd.nextInt(pool.size)] } + "\nbukan proxy\n") { Core.normalize(it) }
                        assertEquals(null, plan.error)
                        db.setProxies(some.map { it.id }.zip(plan.proxies))
                        some.zip(plan.proxies).forEach { (p, proxy) -> if (p.proxy != proxy) { p.proxy = proxy; p.state = 0; p.ms = 0 } }
                    }
                    9 -> {
                        val some = List(1 + rnd.nextInt(60)) { model.values.elementAt(rnd.nextInt(model.size)) }
                        db.clearTabs(some.map { it.id })
                        some.forEach { it.tabs = 0 }
                    }
                    10 -> if (model.size > 4200) {
                        val gone = List(1 + rnd.nextInt(8)) { model.values.elementAt(rnd.nextInt(model.size)).id }.distinct()
                        db.deleteMany(gone)
                        gone.forEach { model.remove(it) }
                    }
                    else -> {
                        val name = if (rnd.nextBoolean()) "Akun ${rnd.nextInt(2000)}" else junk(rnd, 6).take(30).replace("\u0000", "")
                        val proxy = if (rnd.nextInt(3) == 0) m.proxy else if (rnd.nextInt(4) == 0) "" else pool[rnd.nextInt(pool.size)]
                        db.update(m.id, name.ifBlank { "x" }, proxy, "", "")
                        // What the row holds is what the list sorts by.
                        m.name = db.profile(m.id)!!.name
                        if (m.proxy != proxy) { m.proxy = proxy; m.state = 0; m.ms = 0 }
                    }
                }
                if (step % 40 == 0) {
                    val sort = Show.Sort.values()[rnd.nextInt(Show.Sort.values().size)]
                    val show = Show(
                        // Names typed by the monkey hold characters whose order SQLite and Kotlin need not agree on.
                        if (sort == Show.Sort.Name) Show.Sort.Created else sort,
                        Show.Only.values()[rnd.nextInt(Show.Only.values().size)],
                        when (rnd.nextInt(4)) { 0 -> 0L; 1 -> groups[rnd.nextInt(groups.size)]; else -> Show.ALL },
                    )
                    val filter = searches[rnd.nextInt(searches.size)]
                    val want = expected(show, filter)
                    assertEquals("after $step changes: $show '$filter'", want, db.ids(filter, show))
                    views++
                }
            }
        }
        // Ordering by name on its own, with names the two sides agree on.
        db.writableDatabase.execSQL("DELETE FROM profiles WHERE name NOT GLOB 'Akun [0-9]*' AND name NOT GLOB 'akun [0-9]*' AND name NOT GLOB 'Toko [0-9]*' AND name NOT GLOB 'Profil [0-9]*'")
        model.values.removeAll { m -> !Regex("(Akun|akun|Toko|Profil) [0-9]+").matches(m.name) }
        // The rows were removed behind the app's back, so their tabs are cleared the same way.
        db.writableDatabase.execSQL("DELETE FROM tabs WHERE pid NOT IN (SELECT _id FROM profiles)")
        assertEquals(model.size.toLong(), db.count())
        assertTrue("too few left to mean anything: ${model.size}", model.size > 1500)
        val nameMs = time { for (only in Show.Only.values()) assertEquals("by name, $only", expected(Show(Show.Sort.Name, only), ""), db.ids("", Show(Show.Sort.Name, only))) }
        val slowest = Show.Sort.values().maxOf { sort -> time { db.query("", Show(sort, Show.Only.All)).use { c -> while (c.moveToNext()) c.getString(6) } } }

        // 2. The same things through the real screen: tick everything, new proxies, a group, a check, tabs.
        ProxyCheck.probe = { proxy, _ ->
            when (proxy.hashCode().mod(5)) {
                0 -> "ERR\nrefused"
                1 -> throw IllegalStateException("boom")
                2 -> "OK\n${3000 + proxy.hashCode().mod(4000)}\n$proxy\n{\"countryCode\":\"US\"}"
                else -> "OK\n${proxy.hashCode().mod(900)}\n$proxy\n{\"countryCode\":\"id\"}"
            }
        }
        val screen = Robolectric.buildActivity(MainActivity::class.java).setup()
        idle()
        val main = screen.get()
        fun described(what: String) = all(content(main), View::class.java).first { it.contentDescription?.toString() == what }
        val total = model.size
        described("Pilih banyak").performClick()
        idle()
        tap(content(main), "Pilih semua")
        assertTrue(texts(content(main)).contains("$total dipilih"))
        // New proxies for all of them: 120 lines, a few of them rubbish.
        val fresh = (0 until 120).map { "http://baru$it.example:${8000 + it}" }
        tap(content(main), "Aksi")
        tap(sheet(), "Atur proxy")
        tap(sheet(), "Semua")
        all(sheet(), EditText::class.java).single().setText((fresh + listOf("ini bukan proxy", "ftp://x:1", "")).shuffled(rnd).joinToString("\n"))
        val replaceMs = time { tap(sheet(), "Pasang proxy") }
        assertTrue(texts(sheet()).toString(), texts(sheet()).contains("Proxy $total profil dipasang"))
        dialog()!!.dismiss()
        idle()
        val now = db.ids("").map { db.profile(it)!!.proxy }
        assertEquals("every profile has one of the new proxies", fresh.toSet(), now.toSet())
        assertTrue("handed out evenly", now.groupingBy { it }.eachCount().values.let { it.max() - it.min() <= 1 })
        assertEquals("the old check results went with the old proxies", 0L, db.readableDatabase.compileStatement("SELECT COUNT(*) FROM profiles WHERE px_state <> 0 OR px_ms <> 0 OR px_cc <> ''").simpleQueryForLong())
        assertFalse("ticking ends when the work is done", texts(content(main)).any { it.endsWith("dipilih") })
        // All of them into a new group.
        described("Pilih banyak").performClick()
        idle()
        tap(content(main), "Pilih semua")
        tap(content(main), "Aksi")
        tap(sheet(), "Pindahkan ke grup")
        tap(sheet(), "Grup baru…")
        all(sheet(), EditText::class.java).single().setText("Semua akun")
        tap(sheet(), "Simpan")
        val made = db.groupNamed("semua AKUN")
        assertTrue(made > 0)
        assertEquals(total, db.ids("", Show(group = made)).size)
        // A check of everything shown.
        described("Cek proxy").performClick()
        idle()
        assertTrue(texts(sheet()).toString(), texts(sheet()).contains("Cek 120 proxy?"))
        val checkMs = time {
            tap(sheet(), "Mulai cek")
            var waited = 0
            while (!texts(sheet()).contains("Cek proxy selesai") && waited++ < 3000) {
                Thread.sleep(5)
                idle()
            }
        }
        val wantStates = fresh.associateWith { p -> when (p.hashCode().mod(5)) { 0, 1 -> ProxyCheck.DEAD; 2 -> ProxyCheck.SLOW; else -> ProxyCheck.OK } }
        val summary = "${wantStates.values.count { it == ProxyCheck.OK }} tersambung · ${wantStates.values.count { it == ProxyCheck.SLOW }} lambat · ${wantStates.values.count { it == ProxyCheck.DEAD }} tidak tersambung"
        assertTrue(texts(sheet()).toString(), texts(sheet()).contains(summary))
        db.readableDatabase.rawQuery("SELECT proxy, px_state, px_cc FROM profiles", null).use { c ->
            while (c.moveToNext()) {
                assertEquals("state of ${c.getString(0)}", wantStates[c.getString(0)], c.getInt(1))
                assertEquals(when (c.getInt(1)) { ProxyCheck.OK -> "ID"; ProxyCheck.SLOW -> "US"; else -> "" }, c.getString(2))
            }
        }
        tap(sheet(), "Tampilkan yang tidak tersambung")
        val deadProfiles = db.ids("", Show(only = Show.Only.Dead)).size
        assertTrue(deadProfiles > 0)
        assertEquals(deadProfiles, profileList(main).adapter.count)
        assertTrue(texts(content(main)).containsAll(listOf("Proxy tidak tersambung", "$deadProfiles dari $total profil")))
        var row: View? = null
        for (i in 0 until minOf(200, deadProfiles)) {
            row = profileList(main).adapter.getView(i, row, profileList(main))
            assertTrue(texts(row!!).toString(), texts(row).any { it.contains("Tidak tersambung · ") })
        }
        // Tabs of the ones shown are closed; the others keep theirs.
        db.writableDatabase.beginTransaction()
        for (id in db.ids("")) db.saveTabs(id, listOf(tab, tab), 0)
        db.writableDatabase.setTransactionSuccessful()
        db.writableDatabase.endTransaction()
        described("Pilih banyak").performClick()
        idle()
        tap(content(main), "Pilih semua")
        assertTrue(texts(content(main)).contains("$deadProfiles dipilih"))
        tap(content(main), "Aksi")
        tap(sheet(), "Tutup semua tab")
        tap(sheet(), "Tutup semua tab")
        assertEquals((total - deadProfiles) * 2L, db.readableDatabase.compileStatement("SELECT COUNT(*) FROM tabs").simpleQueryForLong())
        assertEquals(0, db.ids("", Show(only = Show.Only.Dead)).count { db.tabs(it).first.isNotEmpty() })

        // 3. A check is stopped half way, and another is under way when the screen is closed.
        ProxyCheck.probe = { proxy, _ -> Thread.sleep(40); "OK\n10\n$proxy\n{}" }
        // The pill undoes the narrowing.
        tap(content(main), "Proxy tidak tersambung")
        assertEquals(total, profileList(main).adapter.count)
        described("Cek proxy").performClick()
        idle()
        tap(sheet(), "Mulai cek")
        Thread.sleep(120)
        idle()
        tap(sheet(), "Berhenti")
        var waited = 0
        while (!texts(sheet()).contains("Cek proxy selesai") && waited++ < 400) {
            Thread.sleep(5)
            idle()
        }
        assertTrue(texts(sheet()).toString(), texts(sheet()).any { it.contains("Dihentikan setelah") })
        tap(sheet(), "Tutup")
        described("Cek proxy").performClick()
        idle()
        tap(sheet(), "Mulai cek")
        Thread.sleep(60)
        screen.pause().stop().destroy()
        Thread.sleep(300)
        idle()
        assertEquals("the database is whole afterwards", total.toLong(), db.count())
        ProxyCheck.probe = { _, _ -> "ERR\nuji" }
        report("list_views profiles=5000 changes=6000 views_checked=$views changes_ms=$changeMs by_name_ms=$nameMs slowest_full_scan_ms=$slowest replace_proxies_${total}_ms=$replaceMs check_120_proxies_ms=$checkMs dead_profiles=$deadProfiles")
    }
}
