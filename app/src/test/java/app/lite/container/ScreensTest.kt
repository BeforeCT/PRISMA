package app.lite.container

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import android.widget.TextView
import org.json.JSONArray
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.io.FileOutputStream

/**
 * Drives the real activities on the host and renders them to PNG files in
 * `build/shots`, in light and dark mode. The cookie screen runs against an
 * in-memory cookie jar, because Robolectric has no multi-profile WebView.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-420dpi")
class ScreensTest {
    private lateinit var ctx: Context
    private val jar = ArrayList<Ck>()
    private var snapshots = 0

    private val fake = object : CookieSource {
        override fun list(extraUrl: String?): List<Ck> = jar.sortedWith(compareBy({ it.site }, { it.host }, { it.name }))
        override fun delete(ck: Ck) { jar.removeAll { it.key == ck.key } }
        override fun setAll(list: List<Ck>) { list.forEach { n -> jar.removeAll { it.key == n.key }; jar.add(n) } }
        override fun deleteAll(done: () -> Unit) { jar.clear(); done() }
        override fun applyPending() {}
        override fun snapshot(extraUrl: String?) { snapshots++ }
        override fun flush() {}
    }

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        reset()
        CookieSources.open = { _, _ -> fake }
        val db = Db.get(ctx)
        val names = listOf("Toko Utama", "Akun Iklan 02", "X · pribadi", "Marketplace ID", "Riset pasar", "Cadangan", "Klien Surabaya", "Uji coba")
        names.forEachIndexed { i, n ->
            val proxy = when (i % 4) {
                0 -> "socks5://user$i:secret@id-jkt-${i + 1}.proxy.example:1080"
                1 -> "http://gw$i:pw@res.proxy.example:8000"
                2 -> ""
                else -> "socks5://45.77.10.$i:1080"
            }
            db.insert(n, proxy, proxyOn = i != 1)
        }
        // What the list says under each profile: tabs left open and when it was last opened.
        val day = 86_400_000L
        val at = System.currentTimeMillis()
        db.touch(4, at - 3 * day)
        db.saveTabs(4, (1..12).map { SavedTab("https://shop$it.example/", "Toko $it") }, 0)
        db.touch(2, at - day)
        db.saveTabs(2, listOf(SavedTab("https://ads.example.com/", "Iklan")), 0)
        db.touch(3, at - 5 * 60_000L - 900)
        db.saveTabs(3, listOf(SavedTab("https://x.com/home", "X"), SavedTab("https://x.com/messages", "Pesan")), 1)
        // Groups, and what a proxy check found.
        db.setGroup(listOf(1L, 4L), db.addGroup("Toko", 3))
        db.setGroup(listOf(2L), db.addGroup("Iklan", 4))
        db.setGroup(listOf(7L), db.addGroup("Klien Surabaya Timur", 2))
        db.setCheck(db.profile(1)!!.proxy, ProxyCheck.OK, 320, "ID")
        db.setCheck(db.profile(4)!!.proxy, ProxyCheck.SLOW, 4200, "US")
        db.setCheck(db.profile(6)!!.proxy, ProxyCheck.DEAD, 0, "")
        db.addBookmark(0, "X", "https://x.com/home")
        db.addBookmark(0, "Gmail", "https://mail.google.com/mail/u/0/")
        db.addBookmark(0, "Tokopedia Seller", "https://seller.tokopedia.com/")
        db.addBookmark(1, "Dasbor iklan", "https://ads.example.com/dashboard")
        db.addBookmark(2, "Hanya profil dua", "https://only-two.example/")
        jar += listOf(
            Ck("auth_token", "9f2c1e7ab04d55c0a1b7e3", ".x.com", expires = 1_900_000_000, secure = true, httpOnly = true, sameSite = "no_restriction"),
            Ck("ct0", "b1946ac92492d2347c6235b4d2611184", ".x.com", expires = 1_900_000_000, secure = true, sameSite = "lax"),
            Ck("twid", "u%3D1580000000000000000", ".x.com", expires = 1_900_000_000, secure = true),
            Ck("guest_id", "v1%3A170000000000000000", ".x.com", expires = 1_900_000_000, secure = true),
            Ck("lang", "id", "x.com", hostOnly = true),
            Ck("att", "1-AbCdEf", "api.x.com", secure = true, httpOnly = true, hostOnly = true),
            Ck("SID", "g.a000aBcD", ".google.com", expires = 1_900_000_000, secure = true),
            Ck("HSID", "AbCdEfGh", ".google.com", expires = 1_900_000_000, httpOnly = true),
            Ck("NID", "511=xyz", "accounts.google.com", secure = true, hostOnly = true),
            Ck("_SID_Tokopedia_", "tkp-session", ".tokopedia.com", secure = true, httpOnly = true),
            Ck("sess", "should-never-mix", "notx.com", hostOnly = true),
        )
    }

    @After
    fun reset() {
        Db.get(ctx).close()
        ctx.deleteDatabase("lite.db")
        Db::class.java.getDeclaredField("inst").apply { isAccessible = true }.set(null, null)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun shot(view: View, name: String) {
        idle()
        assertTrue("$name has no size", view.width > 0 && view.height > 0)
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        val dir = File("build/shots").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun texts(v: View, out: ArrayList<String> = ArrayList()): List<String> {
        if (v.visibility != View.VISIBLE) return out
        if (v is TextView && v.text.isNotEmpty()) out.add(v.text.toString())
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
        return out
    }

    private fun byDescription(root: View, d: String): View {
        val found = ArrayList<View>()
        root.findViewsWithText(found, d, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        return found.first { it.contentDescription == d }
    }

    private fun tapText(root: View, label: String) {
        fun find(v: View): View? {
            if (v is TextView && v.text.toString() == label) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))?.let { return it }
            return null
        }
        val v = find(root) ?: error("no view with text '$label' in ${texts(root)}")
        var target: View? = v
        while (target != null && !target.hasOnClickListeners()) target = target.parent as? View
        (target ?: error("'$label' is not clickable")).performClick()
        idle()
    }

    private fun sheet(): View = ShadowDialog.getLatestDialog().window!!.decorView
    private fun content(a: Activity): View = a.findViewById(android.R.id.content)
    private fun list(a: Activity): ListView {
        fun find(v: View): ListView? {
            if (v is ListView) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))?.let { return it }
            return null
        }
        return find(content(a))!!
    }

    private fun cookiesOn(url: String?): CookiesActivity {
        val intent = Intent(ctx, CookiesActivity::class.java).putExtra("id", 3L)
        if (url != null) intent.putExtra("url", url)
        return Robolectric.buildActivity(CookiesActivity::class.java, intent).setup().get().also { idle() }
    }

    private fun renderAll(mode: String) {
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shot(content(main), "$mode-1-profiles")
        tapText(content(main), "Baru")
        shot(sheet(), "$mode-2-new-profile")
        ShadowDialog.getLatestDialog().dismiss()
        list(main).onItemLongClickListener!!.onItemLongClick(list(main), null, 0, 1L)
        shot(sheet(), "$mode-3-profile-menu")
        ShadowDialog.getLatestDialog().dismiss()
        menus(main, mode)
        tapText(content(main), "Massal")
        shot(sheet(), "$mode-17-bulk-menu")
        tapText(sheet(), "Atur proxy")
        assertTrue(texts(sheet()).containsAll(listOf("Tanpa proxy", "Ber-proxy", "Semua", "Pilih profil sendiri", "Pasang proxy", "Hapus proxy")))
        shot(sheet(), "$mode-18-bulk-proxy")
        tapText(sheet(), "Pilih profil sendiri")
        assertTrue(texts(content(main)).containsAll(listOf("0 dipilih", "Pilih semua", "Atur proxy", "Batal")))
        shot(content(main), "$mode-19-pick-for-proxy")
        tapText(content(main), "Batal")
        tapText(content(main), "Massal")
        tapText(sheet(), "Ubah halaman awal")
        assertTrue(texts(sheet()).containsAll(listOf("Ubah halaman awal", "Pilih profil sendiri", "Terapkan")))
        shot(sheet(), "$mode-20-bulk-home")
        ShadowDialog.getLatestDialog().dismiss()
        tapText(content(main), "Massal")
        tapText(sheet(), "Buat banyak profil")
        assertTrue(texts(sheet()).containsAll(listOf("JUMLAH PROFIL", "DAFTAR PROXY", "HALAMAN AWAL")))
        shot(sheet(), "$mode-11-bulk")
        ShadowDialog.getLatestDialog().dismiss()

        val cookies = cookiesOn("https://x.com/home")
        shot(content(cookies), "$mode-4-cookies-site")
        list(cookies).performItemClick(null, 0, 0)
        shot(sheet(), "$mode-5-cookie-edit")
        ShadowDialog.getLatestDialog().dismiss()
        tapText(content(cookies), "Semua situs")
        shot(content(cookies), "$mode-6-cookies-all-sites")

        val browser = Robolectric.buildActivity(BrowserActivity::class.java, Intent(ctx, BrowserActivity::class.java).putExtra("id", 1L)).setup().get()
        shot(content(browser), "$mode-7-browser-chrome")
        // The 2FA codes of this profile. The phone's key store does not exist here; a key in memory stands in for it.
        Vault.keys = { javax.crypto.spec.SecretKeySpec(ByteArray(32) { 7 }, "AES") }
        TwoFactor.now = { 1_700_000_048_000L }
        Db.get(browser).let { d ->
            Totp.add(d, 1, Totp.parse("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", "GitHub"))
            Totp.add(d, 1, Totp.parse("ABCDEFGHIJKLMNOPQRSTUVWX", "Surel kerja"))
        }
        byDescription(content(browser), "Kode 2FA").performClick()
        assertTrue(texts(sheet()).containsAll(listOf("Kode 2FA", "GitHub", "Surel kerja", "Tambah kode 2FA")))
        shot(sheet(), "$mode-21-2fa")
        tapText(sheet(), "Tambah kode 2FA")
        shot(sheet(), "$mode-22-2fa-add")
        ShadowDialog.getLatestDialog().dismiss()
        ShadowDialog.getLatestDialog()?.dismiss()
        TwoFactor.now = { System.currentTimeMillis() }
        // Where a new tab starts: the start page or a saved page.
        Db.get(browser).let { d ->
            d.addBookmark(1, "Toko daring", "https://toko.example")
            d.addBookmark(1, "Surel kerja", "https://surel.example")
        }
        byDescription(content(browser), "Lainnya").performClick()
        tapText(sheet(), "Tab baru")
        assertTrue(texts(sheet()).containsAll(listOf("Tab baru", "Halaman awal", "Toko daring", "Surel kerja")))
        shot(sheet(), "$mode-23-tab-baru")
        ShadowDialog.getLatestDialog().dismiss()
        byDescription(content(browser), "Bookmark").performClick()
        shot(sheet(), "$mode-8-bookmarks")
        Downloads.items.clear()
        Downloads.items.add(Download(3, 1, "proxies-http.txt").apply { total = 48_211; done = 48_211; state = Download.State.Done })
        Downloads.items.add(Download(2, 1, "laporan-iklan-november.xlsx").apply { total = 5_242_880; done = 1_887_436 })
        Downloads.items.add(Download(1, 1, "installer.apk").apply { state = Download.State.Failed; error = "server menjawab 403" })
        Downloads.items.add(Download(4, 2, "milik-profil-lain.zip").apply { state = Download.State.Done })
        byDescription(content(browser), "Lainnya").performClick()
        shot(sheet(), "$mode-9-browser-menu")
        tapText(sheet(), "Unduhan")
        val listed = texts(sheet())
        assertTrue(listed.toString(), listed.containsAll(listOf("proxies-http.txt", "laporan-iklan-november.xlsx", "installer.apk", "Gagal: server menjawab 403")))
        assertFalse("another profile's download is listed", listed.contains("milik-profil-lain.zip"))
        shot(sheet(), "$mode-10-downloads")
        Downloads.items.clear()
    }

    /** The drop-down menus of the list, the list narrowed, and the storage sheet. */
    private fun menus(main: MainActivity, mode: String) {
        fun open(what: String): View {
            byDescription(content(main), what).performClick()
            idle()
            return Dropdown.current!!.view.parent as View
        }
        shot(open("Urut dan saring"), "$mode-12-view-menu")
        tapText(Dropdown.current!!.view, "Punya tab")
        open("Urut dan saring")
        tapText(Dropdown.current!!.view, "Toko (2)")
        shot(content(main), "$mode-14-profiles-narrowed")
        byDescription(content(main), "Hapus saringan: Punya tab").performClick()
        byDescription(content(main), "Hapus saringan: Grup: Toko").performClick()
        idle()
        tapText(content(main), "Pengaturan")
        shot(sheet(), "$mode-16-settings")
        tapText(sheet(), "Penyimpanan")
        var waited = 0
        while (texts(sheet()).contains("…") && waited++ < 500) {
            Thread.sleep(10)
            idle()
        }
        shot(sheet(), "$mode-15-storage")
        ShadowDialog.getLatestDialog().dismiss()
    }

    /** A small phone: nothing may be cut off or pushed off the screen. */
    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
    fun narrowPhone() {
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shot(content(main), "narrow-1-profiles")
        byDescription(content(main), "Urut dan saring").performClick()
        idle()
        tapText(Dropdown.current!!.view, "Belum pernah dibuka")
        byDescription(content(main), "Urut dan saring").performClick()
        idle()
        shot(Dropdown.current!!.view.parent as View, "narrow-3-filter-menu")
        tapText(Dropdown.current!!.view, "Tanpa grup")
        shot(content(main), "narrow-2-narrowed")
        // Every control of the top row is on the screen, whole.
        val width = content(main).width
        for (what in listOf("Pilih banyak", "Urut dan saring")) {
            val v = byDescription(content(main), what)
            val at = IntArray(2).also { v.getLocationInWindow(it) }
            assertTrue("$what is cut off: ${at[0]}..${at[0] + v.width} of $width", at[0] >= 0 && at[0] + v.width <= width && v.width > 0)
        }
        byDescription(content(main), "Pilih banyak").performClick()
        idle()
        shot(content(main), "narrow-4-picking")
    }

    /** Draws the launcher icon as launchers show it: full adaptive icon, circle, squircle, and the themed (monochrome) layer. */
    @Test
    fun renderLauncherIcon() {
        val icon = ctx.getDrawable(R.mipmap.ic_launcher) as android.graphics.drawable.AdaptiveIconDrawable
        val size = 432
        val gap = 24
        val bmp = Bitmap.createBitmap(size * 3 + gap * 4, size + gap * 2, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(0xFFF2F2F7.toInt())
        // Layers are 108dp for a 72dp visible icon, so draw them 1.5x the mask and centred.
        fun layers(left: Int, mask: android.graphics.Path, mono: Boolean) {
            c.save()
            c.translate(left.toFloat(), gap.toFloat())
            c.clipPath(mask)
            val o = -size / 4
            if (mono) {
                c.drawColor(0xFF1C1C1E.toInt())
                icon.monochrome!!.apply { setBounds(o, o, size - o, size - o); setTint(0xFFFFFFFF.toInt()); draw(c) }
            } else {
                icon.background.apply { setBounds(o, o, size - o, size - o); draw(c) }
                icon.foreground.apply { setBounds(o, o, size - o, size - o); draw(c) }
            }
            c.restore()
        }
        val s = size.toFloat()
        val circle = android.graphics.Path().apply { addCircle(s / 2, s / 2, s / 2, android.graphics.Path.Direction.CW) }
        val squircle = android.graphics.Path().apply { addRoundRect(0f, 0f, s, s, s * 0.225f, s * 0.225f, android.graphics.Path.Direction.CW) }
        layers(gap, squircle, false)
        layers(gap * 2 + size, circle, false)
        layers(gap * 3 + size * 2, squircle, true)
        val dir = File("build/shots").apply { mkdirs() }
        FileOutputStream(File(dir, "icon.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertEquals("Prisma", ctx.applicationInfo.loadLabel(ctx.packageManager).toString())
    }

    @Test
    fun renderLight() = renderAll("light")

    @Test
    @Config(qualifiers = "w411dp-h891dp-night-420dpi")
    fun renderDark() = renderAll("dark")

    @Test
    fun cookieScreenShowsOnlyTheOpenSite() {
        val a = cookiesOn("https://x.com/home")
        val shown = texts(content(a))
        assertTrue(shown.toString(), shown.contains("x.com"))
        assertTrue(shown.any { it.startsWith("6 cookie") })
        for (name in listOf("auth_token", "ct0", "twid", "guest_id", "lang", "att")) assertTrue("$name missing", shown.contains(name))
        for (other in listOf("SID", "HSID", "NID", "_SID_Tokopedia_", "sess")) assertFalse("$other leaked into x.com", shown.contains(other))
        assertEquals(6, list(a).adapter.count)

        // Copying takes this site's cookies and nothing else.
        tapText(content(a), "Salin")
        tapText(sheet(), "JSON (Cookie-Editor)")
        val clip = (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip!!.getItemAt(0).text.toString()
        val arr = JSONArray(clip)
        val copied = (0 until arr.length()).map { arr.getJSONObject(it) }
        assertEquals(setOf("auth_token", "ct0", "twid", "guest_id", "lang", "att"), copied.map { it.getString("name") }.toSet())
        assertTrue(copied.all { Sites.of(it.getString("domain")) == "x.com" })
        assertEquals(true, copied.first { it.getString("name") == "auth_token" }.getBoolean("httpOnly"))

        tapText(content(a), "Salin")
        tapText(sheet(), "Header: nama=nilai; …")
        val header = (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip!!.getItemAt(0).text.toString()
        assertTrue(header, header.contains("auth_token=9f2c1e7ab04d55c0a1b7e3") && header.contains("ct0="))
        assertFalse(header, header.contains("SID=") || header.contains("should-never-mix"))
    }

    @Test
    fun allSitesListsEachSiteAndDrillsIn() {
        val a = cookiesOn(null)
        assertEquals(4, list(a).adapter.count)
        val shown = texts(content(a))
        assertTrue(shown.toString(), shown.containsAll(listOf("google.com", "notx.com", "tokopedia.com", "x.com")))
        assertTrue(shown.any { it.startsWith("4 situs") })
        // Open google.com: three cookies, including the accounts subdomain's.
        list(a).performItemClick(null, 0, 0)
        idle()
        assertEquals(3, list(a).adapter.count)
        assertTrue(texts(content(a)).containsAll(listOf("google.com", "SID", "HSID", "NID")))
        assertFalse(texts(content(a)).contains("auth_token"))
    }

    @Test
    fun deletingASiteKeepsOtherSites() {
        val a = cookiesOn("https://x.com/home")
        tapText(content(a), "Lainnya")
        tapText(sheet(), "Hapus cookie situs ini")
        tapText(sheet(), "Hapus")
        assertEquals("only the other sites' cookies remain", setOf("SID", "HSID", "NID", "_SID_Tokopedia_", "sess"), jar.map { it.name }.toSet())
        assertEquals(0, list(a).adapter.count)
        assertTrue("backup snapshot must be refreshed after a change", snapshots > 0)
    }

    @Test
    fun bookmarkSheetListsSharedAndOwnBookmarksAndDeletes() {
        val db = Db.get(ctx)
        val browser = Robolectric.buildActivity(BrowserActivity::class.java, Intent(ctx, BrowserActivity::class.java).putExtra("id", 1L)).setup().get()
        idle()
        byDescription(content(browser), "Bookmark").performClick()
        idle()
        val shown = texts(sheet())
        assertTrue(shown.toString(), shown.containsAll(listOf("X", "Gmail", "Tokopedia Seller", "Dasbor iklan")))
        assertFalse("another profile's bookmark is shown", shown.contains("Hanya profil dua"))
        assertTrue(shown.any { it.contains("profil ini saja") })
        // Bookmarks are sorted by title; delete the first one ("Dasbor iklan").
        byDescription(sheet(), "Hapus bookmark").performClick()
        idle()
        assertEquals(listOf("Gmail", "Tokopedia Seller", "X"), db.bookmarks(1).map { it.title })
        assertFalse(texts(sheet()).contains("Dasbor iklan"))
        assertEquals("other profiles are untouched", listOf("Gmail", "Hanya profil dua", "Tokopedia Seller", "X"), db.bookmarks(2).map { it.title })
    }

    @Test
    fun proxySwitchInListIsStoredAndShown() {
        val db = Db.get(ctx)
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle()
        assertTrue(db.profile(1)!!.proxyOn)
        val row = list(main).getChildAt(0)
        fun toggle(v: View): Toggle? {
            if (v is Toggle) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) toggle(v.getChildAt(i))?.let { return it }
            return null
        }
        val t = toggle(row)!!
        assertTrue(t.isOn)
        t.performClick()
        idle()
        assertFalse(db.profile(1)!!.proxyOn)
        assertEquals("", db.profile(1)!!.activeProxy)
        assertTrue(texts(row).any { it.startsWith("Proxy mati") })
        t.performClick()
        idle()
        assertTrue(db.profile(1)!!.proxyOn)
        // Profile 2 was seeded with its proxy switched off; profile 3 has no proxy and so no switch.
        assertFalse(toggle(list(main).getChildAt(1))!!.isOn)
        assertEquals(View.GONE, toggle(list(main).getChildAt(2))!!.visibility)
    }
}
