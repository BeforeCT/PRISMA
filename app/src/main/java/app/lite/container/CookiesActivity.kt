package app.lite.container

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView

/**
 * Cookie editor for one profile.
 *
 * Cookies are handled one website at a time: opened from the browser it shows
 * the cookies of the site on screen (for example `x.com` and its subdomains)
 * and nothing else, so copying or saving takes exactly that site's session.
 * "Semua situs" lists the other sites of the profile.
 */
class CookiesActivity : Activity() {
    private lateinit var store: CookieSource
    private lateinit var header: Header
    private lateinit var allSitesChip: View
    private lateinit var emptyView: TextView
    private var pageUrl = ""
    private var all: List<Ck> = emptyList()
    /** The website being shown, or null for the list of sites. */
    private var site: String? = null
    private var cookies: List<Ck> = emptyList()
    private var sites: List<Pair<String, Int>> = emptyList()
    private var filter = ""
    private var pendingExport = ""

    private class Row(val avatar: TextView, val title: TextView, val detail: TextView, val badges: TextView)

    private val adapter = object : BaseAdapter() {
        override fun getCount() = if (site == null) sites.size else cookies.size
        override fun getItem(i: Int): Any = if (site == null) sites[i] else cookies[i]
        override fun getItemId(i: Int) = i.toLong()

        override fun getView(i: Int, convert: View?, parent: ViewGroup): View {
            val ctx = this@CookiesActivity
            val p = pal
            val view = convert ?: run {
                val (frame, card) = cardRow()
                val avatar = avatar("", 0)
                val title = text("", Type.Headline, lines = 1)
                val detail = text("", Type.Footnote, p.label2, 1)
                val badges = text("", Type.Caption, p.label2, 1)
                card.addView(avatar)
                card.addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), 0, dp(8), 0)
                    addView(title)
                    addView(detail.apply { setPadding(0, dp(4), 0, 0) })
                    addView(badges.apply { setPadding(0, dp(4), 0, 0) })
                }, LinearLayout.LayoutParams(0, -2, 1f))
                card.addView(ImageView(ctx).apply { setImageDrawable(Icon(Glyph.Chevron, p.label3, 2.2f)) }, LinearLayout.LayoutParams(dp(20), dp(20)))
                frame.tag = Row(avatar, title, detail, badges)
                frame
            }
            val row = view.tag as Row
            if (site == null) {
                val (name, count) = sites[i]
                row.title.text = name
                row.detail.text = "$count cookie"
                row.badges.visibility = View.GONE
                row.avatar.text = name.take(1).uppercase()
                row.avatar.background = rounded(p.avatars[(name.hashCode() and 0x7fffffff) % p.avatars.size], dpf(20f))
            } else {
                val c = cookies[i]
                row.title.text = c.name
                row.detail.text = c.value.ifEmpty { "(kosong)" }.take(80)
                row.badges.visibility = View.VISIBLE
                row.badges.text = listOfNotNull(
                    c.domain,
                    if (c.expires <= 0) "Sesi" else null,
                    if (c.secure) "Secure" else null,
                    if (c.httpOnly) "HttpOnly" else null,
                ).joinToString("  ·  ")
                row.avatar.text = c.name.trimStart('_').take(1).uppercase().ifEmpty { "#" }
                row.avatar.background = rounded(if (c.httpOnly) p.orange else p.tint, dpf(20f))
            }
            return view
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        // The cookie screen writes into a profile's WebView data, like a browser does.
        BrowserActivity.open.incrementAndGet()
        styleWindow()
        val id = intent.getLongExtra("id", -1)
        val profile = Db.get(this).profile(id)
        val source = if (profile == null) null else CookieSources.open(this, id)
        if (profile == null || source == null) {
            toast("Cookie profil ini belum bisa dibuka.")
            finish()
            return
        }
        pageUrl = intent.getStringExtra("url") ?: ""
        site = CookieStore.hostOf(pageUrl)?.let { Sites.of(it) }
        store = source
        store.applyPending()

        header = Header(this, "Cookie") { back() }
        header.actions.addView(iconButton(Glyph.Plus, description = "Tambah cookie") { edit(null) })
        allSitesChip = text("Semua situs", Type.Footnote, pal.tint).apply {
            background = pressable(rounded(pal.fill, dpf(14f)), dpf(14f))
            setPadding(dp(12), dp(7), dp(12), dp(7))
            setOnClickListener { show(null) }
        }
        val list = ListView(this).apply {
            adapter = this@CookiesActivity.adapter
            divider = null
            dividerHeight = 0
            selector = android.graphics.drawable.ColorDrawable(0)
            clipToPadding = false
            isVerticalScrollBarEnabled = false
            setPadding(0, dp(6), 0, dp(104))
            setOnItemClickListener { _, _, i, _ -> if (site == null) show(sites[i].first) else edit(cookies[i]) }
        }
        emptyView = text("", Type.Callout, pal.label2).apply {
            gravity = Gravity.CENTER
            setLineSpacing(dpf(3f), 1f)
            setPadding(dp(40), 0, dp(40), dp(120))
        }
        val bar = glassBar(
            barItem(Glyph.Copy, "Salin") { copyMenu() },
            barItem(Glyph.Upload, "Simpan") { saveFile() },
            barItem(Glyph.Download, "Impor") { importMenu() },
            barItem(Glyph.More, "Lainnya") { moreMenu() },
        )
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusableInTouchMode = true
            addView(header)
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(searchField("Saring") {
                    filter = it.trim()
                    refresh()
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(allSitesChip, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
            }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(16), dp(4), dp(16), dp(6)) })
            addView(FrameLayout(context).apply {
                addView(list, FrameLayout.LayoutParams(-1, -1))
                addView(emptyView, FrameLayout.LayoutParams(-1, -1))
            }, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(pal.bg)
            addView(content, FrameLayout.LayoutParams(-1, -1))
            addView(bar, FrameLayout.LayoutParams(-1, dp(64), Gravity.BOTTOM).apply { setMargins(dp(20), 0, dp(20), dp(18)) })
        })
        reload()
    }

    /** From a site, Back returns to the list of sites unless that site is the page the browser is on. */
    private fun back() {
        val pageSite = CookieStore.hostOf(pageUrl)?.let { Sites.of(it) }
        if (site != null && site != pageSite) show(null) else finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = back()

    private fun show(newSite: String?) {
        site = newSite
        refresh()
    }

    /** True while a large cookie jar is still being read; the list and every action wait for it. */
    private var loading = false

    private fun reload() {
        loading = true
        store.load(pageUrl) { list ->
            loading = false
            if (!isDestroyed) {
                all = list
                refresh()
            }
        }
        // Still reading: say so instead of showing a list that is not complete.
        if (loading) refresh()
    }

    /** The cookies the current view stands for: one site's, or every site's in the site list. */
    private fun scope(): List<Ck> = site?.let { s -> all.filter { it.site == s } } ?: all

    private fun refresh() {
        if (loading) {
            sites = emptyList()
            cookies = emptyList()
            header.subtitleView.text = "Memuat cookie…"
            emptyView.text = "Memuat cookie…"
            emptyView.visibility = View.VISIBLE
            adapter.notifyDataSetChanged()
            return
        }
        val s = site
        if (s == null) {
            sites = all.groupingBy { it.site }.eachCount().toList()
                .filter { filter.isEmpty() || it.first.contains(filter, true) }
                .sortedBy { it.first }
            header.titleView.text = "Semua situs"
            header.subtitleView.text = "${sites.size} situs · ${all.size} cookie"
            emptyView.text = "Profil ini belum punya cookie.\nBuka situs dan login dulu, atau impor cookie."
            emptyView.visibility = if (sites.isEmpty()) View.VISIBLE else View.GONE
        } else {
            val mine = scope()
            cookies = if (filter.isEmpty()) mine else mine.filter { it.name.contains(filter, true) || it.domain.contains(filter, true) }
            header.titleView.text = s
            header.subtitleView.text = "${mine.size} cookie · hanya situs ini"
            emptyView.text = "Belum ada cookie untuk $s."
            emptyView.visibility = if (mine.isEmpty()) View.VISIBLE else View.GONE
        }
        allSitesChip.visibility = if (s == null) View.GONE else View.VISIBLE
        adapter.notifyDataSetChanged()
    }

    /** Re-reads the cookies and refreshes the backup snapshot after any change. */
    private fun changed() {
        store.flush()
        reload()
    }

    private fun scopeLabel() = site ?: "semua situs"

    /** Puts [text] on the clipboard. Android cannot pass more than about a megabyte between apps, and trying ends the app. */
    private fun toClipboard(label: String, text: String): Boolean {
        if (text.length > MAX_CLIP) {
            notice("Terlalu besar untuk disalin", "Teks ini melebihi batas papan klip Android. Pakai Simpan untuk menulisnya ke file, atau salin per situs.")
            return false
        }
        return try {
            (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(label, text))
            true
        } catch (_: RuntimeException) {
            notice("Tidak bisa menyalin", "Papan klip menolak teks ini. Pakai Simpan untuk menulisnya ke file.")
            false
        }
    }

    private fun copy(text: String, count: Int) {
        if (toClipboard("cookies", text)) toast("$count cookie ${scopeLabel()} disalin")
    }

    /** Opens the system file picker; a device without one gets a message instead of a crash. */
    private fun pick(intent: Intent, request: Int) {
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, request)
        } catch (_: android.content.ActivityNotFoundException) {
            notice("Tidak ada pemilih berkas", "Perangkat ini tidak punya aplikasi Files untuk memilih lokasi. Pakai Salin atau Tempel teks.")
        }
    }

    private fun copyMenu() {
        if (loading) return
        val list = scope()
        if (list.isEmpty()) {
            toast("Tidak ada cookie untuk disalin")
            return
        }
        actionSheet("Salin cookie", "${list.size} cookie dari ${scopeLabel()}", listOf(
            Choice("JSON (Cookie-Editor)") { copy(CookieText.toJson(list), list.size) },
            Choice("Netscape cookies.txt") { copy(CookieText.toNetscape(list), list.size) },
            Choice("Header: nama=nilai; …") { copy(list.joinToString("; ") { "${it.name}=${it.value}" }, list.size) },
        ))
    }

    private fun saveFile() {
        if (loading) return
        val list = scope()
        if (list.isEmpty()) {
            toast("Tidak ada cookie untuk disimpan")
            return
        }
        pendingExport = CookieText.toJson(list)
        pick(
            Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json")
                .putExtra(Intent.EXTRA_TITLE, "cookies-${site ?: "semua"}.json"), REQ_SAVE
        )
    }

    private fun importMenu() = actionSheet("Impor cookie", "JSON Cookie-Editor, cookies.txt Netscape, atau teks nama=nilai; …", listOf(
        Choice("Tempel teks") {
            val input = field("Tempel cookie di sini", "", multiline = true).apply { minLines = 6 }
            Sheet(this, "Tempel cookie").add(input).action("Impor") { importText(input.text.toString()) }.cancel().show()
        },
        Choice("Pilih file") { pick(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_OPEN) },
    ))

    private fun moreMenu() {
        if (loading) return
        val list = scope()
        actionSheet(site ?: "Semua situs", null, listOfNotNull(
            Choice("Tambah cookie") { edit(null) },
            if (site != null) Choice("Lihat semua situs") { show(null) } else null,
            Choice(if (site != null) "Hapus cookie situs ini" else "Hapus semua cookie", destructive = true) {
                confirm("Hapus ${list.size} cookie?", "Cookie ${scopeLabel()} di profil ini dihapus. Anda akan keluar dari akun terkait.", "Hapus", destructive = true) {
                    if (site == null) store.deleteAll { changed() } else {
                        list.forEach { store.delete(it) }
                        changed()
                    }
                }
            },
        ))
    }

    private fun importText(text: String) {
        try {
            val list = CookieText.parseAny(text, site ?: CookieStore.hostOf(pageUrl) ?: "")
            store.setAll(list)
            changed()
            val foreign = site?.let { s -> list.count { it.site != s } } ?: 0
            toast("${list.size} cookie diimpor" + if (foreign > 0) " ($foreign milik situs lain)" else "")
        } catch (e: Exception) {
            notice("Impor gagal", e.message ?: "Format tidak dikenali.")
        } catch (_: StackOverflowError) {
            // Text nested thousands of levels deep; no cookie export looks like that.
            notice("Impor gagal", "Format tidak dikenali.")
        } catch (_: OutOfMemoryError) {
            notice("Impor gagal", "Teks terlalu besar.")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        val uri = data?.data
        if (res != RESULT_OK || uri == null) return
        try {
            when (req) {
                REQ_OPEN -> {
                    // A cookie file is small; refusing a huge pick avoids running out of memory.
                    val bytes = contentResolver.openInputStream(uri)!!.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(64 * 1024)
                        while (out.size() <= MAX_IMPORT) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                        }
                        out.toByteArray()
                    }
                    if (bytes.size > MAX_IMPORT) notice("File terlalu besar", "File cookie paling besar ${MAX_IMPORT / (1024 * 1024)} MB.")
                    else importText(bytes.toString(Charsets.UTF_8))
                }
                REQ_SAVE -> {
                    val text = pendingExport
                    pendingExport = ""
                    if (text.isEmpty()) {
                        // Android closed this screen while the picker was open, and the text went with it.
                        // An empty file must not be left behind looking like a saved session.
                        try {
                            android.provider.DocumentsContract.deleteDocument(contentResolver, uri)
                        } catch (_: Exception) {
                        }
                        notice("Belum tersimpan", "Layar ini sempat ditutup sistem sebelum file ditulis. Ketuk Simpan sekali lagi.")
                    } else {
                        contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) }
                        toast("Tersimpan")
                    }
                }
            }
        } catch (e: Exception) {
            notice("Gagal", e.message ?: "")
        }
    }

    private fun edit(old: Ck?) {
        if (loading) return
        val host = site ?: CookieStore.hostOf(pageUrl) ?: ""
        val c = old ?: Ck("", "", host, hostOnly = true)
        val name = field("Nama", c.name)
        val value = field("Nilai", c.value, multiline = true)
        val domain = field("contoh.com", c.domain)
        val path = field("/", c.path)
        val expires = field("Kosong = cookie sesi", if (c.expires > 0) c.expires.toString() else "")
        val (hostRow, hostOnly) = toggleRow("Host-only (tanpa subdomain)", c.hostOnly)
        val (secureRow, secure) = toggleRow("Secure", c.secure)
        val (httpRow, httpOnly) = toggleRow("HttpOnly", c.httpOnly)
        val sameValues = listOf("", "lax", "strict", "no_restriction")
        var same = sameValues.indexOf(c.sameSite).coerceAtLeast(0)
        val sheet = Sheet(this, if (old == null) "Tambah cookie" else "Edit cookie")
        sheet.add(caption("Nama"), 0).add(name, 0)
            .add(caption("Nilai"), 0).add(value, 0)
            .add(caption("Domain"), 0).add(domain, 0)
            .add(caption("Path"), 0).add(path, 0)
            .add(caption("Kedaluwarsa (detik Unix)"), 0).add(expires, 0)
            .add(caption("SameSite"), 0).add(segmented(listOf("Bawaan", "Lax", "Strict", "None"), same) { same = it }, 0)
            .add(hostRow, 14).add(secureRow).add(httpRow)
            .action("Simpan", keepOpen = true) {
                val fresh = Ck(
                    name.text.toString().trim(), value.text.toString(), domain.text.toString().trim(),
                    path.text.toString().trim().ifEmpty { "/" }, expires.text.toString().trim().toLongOrNull() ?: 0,
                    secure.isOn, httpOnly.isOn, sameValues[same], hostOnly.isOn
                )
                if (fresh.name.isEmpty() || fresh.host.isEmpty()) {
                    toast("Nama dan domain wajib diisi")
                    return@action
                }
                if (old != null && (old.key != fresh.key || old.hostOnly != fresh.hostOnly)) store.delete(old)
                store.setAll(listOf(fresh))
                sheet.dismiss()
                changed()
            }
        if (old != null) {
            sheet.action("Salin nilai", filled = false) {
                if (toClipboard(old.name, old.value)) toast("Nilai ${old.name} disalin")
            }
            sheet.action("Hapus cookie", filled = false, color = pal.red) {
                store.delete(old)
                changed()
            }
        }
        sheet.cancel().show()
    }

    override fun onDestroy() {
        if (BrowserActivity.open.decrementAndGet() == 0) AutoBackup.kick(this)
        super.onDestroy()
    }

    companion object {
        private const val MAX_IMPORT = 8 * 1024 * 1024
        /** Longest text handed to the clipboard, in characters. A character can take two bytes in transit. */
        private const val MAX_CLIP = 400_000
        private const val REQ_OPEN = 30
        private const val REQ_SAVE = 31
    }
}
