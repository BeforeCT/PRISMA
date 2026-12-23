package app.lite.container

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CursorAdapter
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.io.BufferedInputStream
import kotlin.concurrent.thread

/** Profile list. Rows are recycled over a lazily loaded cursor, so only visible profiles have views. */
class MainActivity : Activity() {
    private lateinit var db: Db
    private lateinit var header: Header
    private lateinit var adapter: ProfileAdapter
    private lateinit var empty: View
    private var filter = ""
    /** Order, narrowing and group of the list. The order is remembered between starts. */
    private var show = Show()
    private lateinit var viewButton: ImageView
    /** What the list is narrowed to, each with a cross to undo it. Hidden while nothing is. */
    private lateinit var pills: LinearLayout
    private lateinit var pillRow: View
    /** The proxy check that is under way, if any. */
    private var checking: ProxyCheck.Run? = null
    private var pendingPassword = ""
    private var lastEmptied = 0L
    /** The profile being exported on its own while the file picker is open. */
    private var pendingProfile = 0L
    private var autoSheet: Sheet? = null
    private val ui = Handler(Looper.getMainLooper())
    /** Proxy switches flipped since the cursor was last loaded. */
    private val toggled = HashMap<Long, Boolean>()
    /** True while rows are being ticked for deletion instead of opened. */
    private var picking = false
    /** What picking was started for from a bulk sheet; null for the ordinary "Pilih banyak". */
    private var pickFor: PickFor? = null
    private enum class PickFor { Proxy, Home }
    private val picked = HashSet<Long>()
    private lateinit var bar: View
    private lateinit var pickBar: View
    private lateinit var proxyPickBar: View
    private lateinit var homePickBar: View

    /** The profile opened most recently, marked in the list; 0 when none has been opened. */
    private var latest = 0L

    private class Row(val avatar: TextView, val name: TextView, val tag: TextView, val detail: TextView, val info: TextView, val dot: View, val toggle: Toggle, val more: View, val check: ImageView)

    private inner class ProfileAdapter(ctx: Context) : CursorAdapter(ctx, null, 0) {
        override fun newView(ctx: Context, c: Cursor, parent: ViewGroup): View {
            val (frame, card) = ctx.cardRow()
            val avatar = ctx.avatar("", 0)
            val name = ctx.text("", Type.Headline, lines = 1)
            val detail = ctx.text("", Type.Footnote, ctx.pal.label2, 1)
            // How many tabs the profile holds and when it was last opened.
            val info = ctx.text("", Type.Footnote, ctx.pal.label2, 1).apply { setPadding(0, ctx.dp(3), 0, 0) }
            // The group the profile is in.
            val tag = ctx.text("", Type.Caption, ctx.pal.label2, 1).apply {
                setPadding(ctx.dp(7), ctx.dp(2), ctx.dp(7), ctx.dp(2))
                maxWidth = ctx.dp(96)
                visibility = View.GONE
            }
            val dot = View(ctx)
            val toggle = Toggle(ctx)
            card.addView(avatar)
            card.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(ctx.dp(12), 0, ctx.dp(8), 0)
                addView(LinearLayout(ctx).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(name, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(tag, LinearLayout.LayoutParams(-2, -2).apply { marginStart = ctx.dp(6) })
                })
                addView(LinearLayout(ctx).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, ctx.dp(5), 0, 0)
                    addView(dot, LinearLayout.LayoutParams(ctx.dp(7), ctx.dp(7)).apply { marginEnd = ctx.dp(6) })
                    addView(detail)
                })
                addView(info)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            card.addView(toggle)
            // Three dots that open the profile's menu, so it does not take a long press to find it.
            val more = ImageView(ctx).apply {
                setImageDrawable(Icon(Glyph.More, ctx.pal.label2))
                val pad = ctx.dp(7)
                setPadding(pad, pad, pad, pad)
                background = ctx.pressable(null, ctx.dpf(19f))
                contentDescription = "Pengaturan profil"
            }
            card.addView(more, LinearLayout.LayoutParams(ctx.dp(38), ctx.dp(38)).apply { marginStart = ctx.dp(2) })
            // The tick shown in place of the switch and the arrow while picking.
            val check = ImageView(ctx).apply {
                val pad = ctx.dp(4)
                setPadding(pad, pad, pad, pad)
                visibility = View.GONE
            }
            card.addView(check, LinearLayout.LayoutParams(ctx.dp(26), ctx.dp(26)).apply { marginStart = ctx.dp(4) })
            frame.tag = Row(avatar, name, tag, detail, info, dot, toggle, more, check)
            return frame
        }

        override fun bindView(view: View, ctx: Context, c: Cursor) {
            val row = view.tag as Row
            val p = ctx.pal
            val id = c.getLong(0)
            val name = c.getString(1)
            val proxy = c.getString(2)
            // The cursor is not re-queried on a toggle, so the switch can finish its animation.
            val on = toggled[id] ?: (c.getInt(3) != 0)
            row.name.text = name
            row.avatar.text = name.trim().take(1).uppercase().ifEmpty { "#" }
            row.avatar.background = rounded(p.avatars[(id % p.avatars.size).toInt()], ctx.dpf(20f))
            val has = proxy.isNotBlank()
            val group = c.getString(6)
            row.tag.visibility = if (group.isEmpty()) View.GONE else View.VISIBLE
            if (group.isNotEmpty()) {
                val colour = p.avatars[((c.getInt(7) % p.avatars.size) + p.avatars.size) % p.avatars.size]
                row.tag.text = group
                row.tag.setTextColor(colour)
                row.tag.background = rounded(colour and 0x00FFFFFF or 0x26000000, ctx.dpf(8f))
            }
            // What the last check of this proxy found, in front of the proxy itself.
            val state = c.getInt(8)
            val checked = ProxyCheck.label(state, c.getInt(9), c.getString(10)).let { if (it.isEmpty()) "" else "$it · " }
            fun status(on: Boolean) {
                row.detail.text = if (!has) "Tanpa proxy" else (if (on) "" else "Proxy mati · ") + checked + maskProxy(proxy)
                row.dot.background = rounded(if (!has) p.label3 else if (!on) p.orange else if (state == ProxyCheck.DEAD) p.red else p.green, ctx.dpf(4f))
            }
            status(on)
            val isLatest = id == latest
            row.info.text = Ago.line(c.getInt(5), c.getLong(4), isLatest, System.currentTimeMillis())
            // The one opened last stands out, so it is found at a glance.
            row.info.setTextColor(if (isLatest) p.tint else p.label2)
            row.more.visibility = if (picking) View.GONE else View.VISIBLE
            row.more.setOnClickListener { rowMenu(id) }
            row.check.visibility = if (picking) View.VISIBLE else View.GONE
            if (picking) {
                val ticked = id in picked
                row.check.setImageDrawable(Icon(Glyph.Check, if (ticked) android.graphics.Color.WHITE else 0, 2.6f))
                row.check.background = if (ticked) rounded(p.tint, ctx.dpf(13f)) else rounded(0, ctx.dpf(13f), p.label3, ctx.dp(2))
                row.check.contentDescription = if (ticked) "Dipilih" else "Belum dipilih"
            }
            row.toggle.visibility = if (has && !picking) View.VISIBLE else View.GONE
            row.toggle.onChange = null
            row.toggle.set(on)
            row.toggle.onChange = { now ->
                db.setProxyOn(id, now)
                toggled[id] = now
                status(now)
            }
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        styleWindow()
        db = Db.get(this)
        adapter = ProfileAdapter(this)
        header = Header(this, "Profil")
        header.actions.addView(iconButton(Glyph.Check, description = "Pilih banyak") { if (picking) stopPicking() else startPicking(null) })
        // The password typed for an export is needed again when the file picker returns, even if
        // Android closed this screen in between. Without it the backup would be written unencrypted.
        pendingPassword = state?.getString(STATE_PASSWORD).orEmpty()
        pendingProfile = state?.getLong(STATE_PROFILE) ?: 0L

        val list = ListView(this).apply {
            adapter = this@MainActivity.adapter
            divider = null
            dividerHeight = 0
            selector = android.graphics.drawable.ColorDrawable(0)
            clipToPadding = false
            isVerticalScrollBarEnabled = false
            setPadding(0, dp(6), 0, dp(104))
            setOnItemClickListener { _, _, _, id -> if (picking) togglePick(id) else open(id) }
            setOnItemLongClickListener { _, _, _, id -> if (picking) togglePick(id) else rowMenu(id); true }
        }
        empty = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(40), 0, dp(40), dp(120))
            addView(ImageView(context).apply { setImageDrawable(Icon(Glyph.Grid, pal.label3, 1.5f)) }, LinearLayout.LayoutParams(dp(56), dp(56)))
            addView(text("Belum ada profil", Type.Title).apply { setPadding(0, dp(16), 0, dp(6)) })
            addView(text("Ketuk Baru untuk membuat profil pertama, atau Massal untuk membuat banyak sekaligus.", Type.Callout, pal.label2).apply {
                gravity = Gravity.CENTER
                setLineSpacing(dpf(3f), 1f)
            })
        }
        bar = glassBar(
            barItem(Glyph.Plus, "Baru") { edit(null) },
            barItem(Glyph.List, "Massal") { bulkMenu() },
            barItem(Glyph.Shield, "Cek proxy") { askCheck() },
            barItem(Glyph.Gear, "Pengaturan") { settings() },
        )
        show = Show(sort = Show.Sort.values().firstOrNull { it.name == getSharedPreferences(PREFS, MODE_PRIVATE).getString("sort", null) } ?: Show.Sort.Created)
        viewButton = iconButton(Glyph.Filter, pal.label2, "Urut dan saring") { viewMenu(it) }
        pills = LinearLayout(this)
        pillRow = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            setPadding(dp(16), 0, dp(16), dp(6))
            visibility = View.GONE
            addView(pills)
        }
        pickBar = glassBar(
            barItem(Glyph.List, "Pilih semua") { pickAll() },
            barItem(Glyph.More, "Aksi") { pickedMenu() },
            barItem(Glyph.Close, "Hapus", pal.red) { deletePicked() },
            barItem(Glyph.Back, "Batal", pal.label2) { stopPicking() },
        ).apply { visibility = View.GONE }
        proxyPickBar = glassBar(
            barItem(Glyph.List, "Pilih semua") { pickAll() },
            barItem(Glyph.Shield, "Atur proxy") { pickedProxies() },
            barItem(Glyph.Back, "Batal", pal.label2) { stopPicking() },
        ).apply { visibility = View.GONE }
        homePickBar = glassBar(
            barItem(Glyph.List, "Pilih semua") { pickAll() },
            barItem(Glyph.Globe, "Halaman awal") { pickedHomes() },
            barItem(Glyph.Back, "Batal", pal.label2) { stopPicking() },
        ).apply { visibility = View.GONE }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // Takes the initial focus so the search field does not open the keyboard.
            isFocusableInTouchMode = true
            addView(header)
            // Search, with the order and the narrowing of the list beside it.
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(4), dp(6), dp(6))
                addView(searchField("Cari nama atau proxy") {
                    filter = it
                    reload()
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(viewButton)
            })
            addView(pillRow)
            addView(FrameLayout(context).apply {
                addView(list, FrameLayout.LayoutParams(-1, -1))
                addView(empty, FrameLayout.LayoutParams(-1, -1))
            }, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(pal.bg)
            addView(content, FrameLayout.LayoutParams(-1, -1))
            addView(bar, FrameLayout.LayoutParams(-1, dp(64), Gravity.BOTTOM).apply { setMargins(dp(20), 0, dp(20), dp(18)) })
            addView(pickBar, FrameLayout.LayoutParams(-1, dp(64), Gravity.BOTTOM).apply { setMargins(dp(20), 0, dp(20), dp(18)) })
            addView(proxyPickBar, FrameLayout.LayoutParams(-1, dp(64), Gravity.BOTTOM).apply { setMargins(dp(20), 0, dp(20), dp(18)) })
            addView(homePickBar, FrameLayout.LayoutParams(-1, dp(64), Gravity.BOTTOM).apply { setMargins(dp(20), 0, dp(20), dp(18)) })
        })
        emptyTrash()
        CrashLog.take(this)?.let { report ->
            Sheet(this, "Aplikasi sempat tertutup sendiri", "Ada laporan galat dari sesi sebelumnya. Salin dan kirim ke pengembang supaya penyebabnya bisa diperbaiki. Laporan hanya disimpan di ponsel ini; baca dulu isinya sebelum dikirim.")
                .action("Salin laporan") {
                    (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                        .setPrimaryClip(secretClip("Prisma", report))
                    toast("Laporan disalin")
                }.cancel("Tutup").show()
        }
        AutoBackup.warning(this)?.let { notice("Cadangan otomatis tidak berjalan", it) }
    }

    override fun onResume() {
        super.onResume()
        reload()
        // A profile deleted while WebView still had it loaded is tried again now and then; the app can stay alive for days.
        if (android.os.SystemClock.elapsedRealtime() - lastEmptied > 60_000) emptyTrash()
        // Phones that never run background jobs still get their backup when the app is opened.
        AutoBackup.kick(this)
    }

    override fun onPause() {
        Dropdown.close()
        super.onPause()
    }

    override fun onDestroy() {
        checking?.cancel()
        adapter.changeCursor(null)
        super.onDestroy()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString(STATE_PASSWORD, pendingPassword)
        out.putLong(STATE_PROFILE, pendingProfile)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        @Suppress("DEPRECATION")
        if (picking) stopPicking() else super.onBackPressed()
    }

    private fun reload() {
        toggled.clear()
        latest = db.latestOpened()
        // The group being shown may have been deleted, or replaced by a restore.
        val group = if (show.group > 0) db.group(show.group) else null
        if (show.group > 0 && group == null) show = show.copy(group = Show.ALL)
        paintFilters(group)
        adapter.changeCursor(db.query(filter, show))
        val total = db.count()
        header.titleView.text = if (picking) "${picked.size} dipilih" else "Profil"
        header.subtitleView.text = when {
            picking && pickFor == PickFor.Proxy -> "Ketuk profil yang proxynya mau diatur, lalu Atur proxy."
            picking && pickFor == PickFor.Home -> "Ketuk profil yang halaman awalnya mau diubah, lalu Halaman awal."
            picking -> "Ketuk profil untuk memilih. Pilih semua mengikuti pencarian."
            total == 0L -> "Tiap profil punya cookie dan proxy sendiri"
            filter.isBlank() && show.only == Show.Only.All && show.group == Show.ALL -> "$total profil"
            else -> "${adapter.count} dari $total profil"
        }
        empty.visibility = if (total == 0L) View.VISIBLE else View.GONE
    }

    // ---- picking many profiles to delete -------------------------------------------------------

    private fun startPicking(first: Long?) {
        if (db.count() == 0L) {
            toast("Belum ada profil")
            return
        }
        picking = true
        picked.clear()
        first?.let { picked.add(it) }
        showPicking()
    }

    private fun stopPicking() {
        picking = false
        pickFor = null
        picked.clear()
        showPicking()
    }

    private fun showPicking() {
        bar.visibility = if (picking) View.GONE else View.VISIBLE
        pickBar.visibility = if (picking && pickFor == null) View.VISIBLE else View.GONE
        proxyPickBar.visibility = if (picking && pickFor == PickFor.Proxy) View.VISIBLE else View.GONE
        homePickBar.visibility = if (picking && pickFor == PickFor.Home) View.VISIBLE else View.GONE
        reload()
    }

    private fun togglePick(id: Long) {
        if (!picked.remove(id)) picked.add(id)
        header.titleView.text = "${picked.size} dipilih"
        adapter.notifyDataSetChanged()
    }

    /** Ticks every profile the search currently shows; a second press unticks them. */
    private fun pickAll() {
        val shown = db.ids(filter, show)
        if (shown.isNotEmpty() && picked.containsAll(shown)) picked.removeAll(shown.toSet()) else picked.addAll(shown)
        header.titleView.text = "${picked.size} dipilih"
        adapter.notifyDataSetChanged()
    }

    private fun deletePicked() {
        val ids = picked.toList()
        if (ids.isEmpty()) {
            toast("Belum ada profil yang dipilih")
            return
        }
        val n = ids.size
        confirm("Hapus $n profil?", "Cookie, tab, bookmark, dan data situs $n profil ini ikut terhapus dan tidak bisa dikembalikan.", "Hapus $n profil", destructive = true) {
            try {
                db.deleteMany(ids)
            } catch (_: android.database.sqlite.SQLiteException) {
                notice("Tidak bisa menghapus", "Penyimpanan perangkat bermasalah atau penuh. Tidak ada profil yang dihapus.")
                return@confirm
            }
            ids.forEach { CookieStore.cancel(it) }
            stopPicking()
            emptyTrash()
            toast("$n profil dihapus")
        }
    }

    // ---- order, narrowing and groups ------------------------------------------------------------

    /** The two buttons are tinted while the list is not in its usual order or is narrowed, and each narrowing gets a pill that undoes it. */
    private fun paintFilters(group: Group?) {
        val narrowed = show.only != Show.Only.All || show.group != Show.ALL
        viewButton.setImageDrawable(Icon(Glyph.Filter, if (narrowed || show.sort != Show.Sort.Created) pal.tint else pal.label2))
        pills.removeAllViews()
        fun pill(label: String, undo: () -> Unit) {
            pills.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(6), dp(9), dp(6))
                background = pressable(rounded(pal.tint and 0x00FFFFFF or 0x26000000, dpf(15f)), dpf(15f))
                contentDescription = "Hapus saringan: $label"
                addView(text(label, Type.Footnote, pal.tint, 1))
                addView(ImageView(context).apply { setImageDrawable(Icon(Glyph.Close, pal.tint, 2.6f)) }, LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginStart = dp(6) })
                setOnClickListener { undo() }
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        }
        if (show.only != Show.Only.All) pill(show.only.label) {
            show = show.copy(only = Show.Only.All)
            reload()
        }
        if (show.group != Show.ALL) pill(if (show.group == 0L) "Tanpa grup" else "Grup: ${group?.name.orEmpty()}") {
            show = show.copy(group = Show.ALL)
            reload()
        }
        pillRow.visibility = if (narrowed) View.VISIBLE else View.GONE
    }

    /** One menu for how the list is ordered and what of it is shown. */
    private fun viewMenu(anchor: View) {
        val menu = Dropdown(this).header("Urutkan")
        for (s in Show.Sort.values()) menu.item(s.label, s == show.sort) {
            show = show.copy(sort = s)
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("sort", s.name).apply()
            reload()
        }
        menu.divider().header("Tampilkan")
        for (o in Show.Only.values()) menu.item(o.label, o == show.only) {
            show = show.copy(only = o)
            reload()
        }
        menu.divider().header("Grup")
        menu.item("Semua grup", show.group == Show.ALL) { show = show.copy(group = Show.ALL); reload() }
        for (g in db.groups()) menu.item("${g.name} (${g.size})", show.group == g.id) { show = show.copy(group = g.id); reload() }
        menu.item("Tanpa grup", show.group == 0L) { show = show.copy(group = 0); reload() }
        menu.divider().item("Kelola grup…") { manageGroups() }
        menu.show(anchor)
    }

    private fun manageGroups() {
        val choices = ArrayList<Choice>()
        choices.add(Choice("Grup baru…") { editGroup(null) { reload() } })
        for (g in db.groups()) choices.add(Choice("${g.name} (${g.size})") { editGroup(g) { reload() } })
        actionSheet("Kelola grup", "Profil dimasukkan ke grup lewat titik tiga di kanannya, atau lewat Pilih banyak. Ketuk grup untuk mengubah nama, warna, atau menghapusnya.", choices)
    }

    /** Everything that is not done to profiles day to day: backups, storage, groups. */
    /** An export of 2FA keys waiting for the user to say where it goes. */
    private var pendingCodes: ByteArray? = null

    private fun settings() = actionSheet("Pengaturan", null, listOf(
        Choice("Ekspor cadangan") { exportBackup() },
        Choice("Impor cadangan") { pickImport() },
        Choice("Cadangan otomatis") { autoBackup() },
        Choice("Ekspor kode 2FA") {
            TwoFactor.exportAll(this) { name, bytes ->
                pendingCodes = bytes
                pick(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip").putExtra(Intent.EXTRA_TITLE, name), REQ_CODES)
            }
        },
        Choice("Penyimpanan") { storage() },
        Choice("Kelola grup") { manageGroups() },
    ))

    /** What the app keeps on the device, the ceiling on page caches, and a way to empty them now. */
    private fun storage() {
        fun row(label: String, bold: Boolean = false): Pair<View, TextView> {
            val value = text("…", Type.Body, if (bold) pal.label else pal.label2, 1)
            return LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(12), dp(16), dp(12))
                addView(text(label, Type.Body, pal.label, 1), LinearLayout.LayoutParams(0, -2, 1f))
                addView(value)
            } to value
        }
        val rows = listOf(row("Data situs dan login"), row("Cache halaman"), row("Basis data profil"), row("Lainnya"), row("Total", bold = true))
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(pal.sheetField, dpf(14f))
            rows.forEachIndexed { i, r ->
                if (i > 0) addView(hairline())
                addView(r.first)
            }
        }
        val sheet = Sheet(this, "Penyimpanan")
        sheet.add(card, 12)
            .add(caption("Batas cache halaman"), 0)
            .add(segmented(Storage.LIMITS.map { if (it == 0) "Tanpa batas" else if (it >= 1000) "${it / 1000} GB" else "$it MB" }, Storage.LIMITS.indexOf(Storage.limit(this))) {
                Storage.setLimit(this, Storage.LIMITS[it])
            }, 0)
            .add(text("Tiap profil punya cache halaman sendiri. Kalau jumlah semuanya melewati batas, cache profil yang paling lama tidak dibuka dihapus saat aplikasi dibuka. Login, cookie, tab, dan data situs tidak pernah ikut terhapus; halamannya hanya diunduh lagi dari internet.", Type.Footnote, pal.label2).apply {
                setPadding(dp(4), dp(2), dp(4), 0); setLineSpacing(dpf(2f), 1f)
            })
            .action("Bersihkan cache sekarang", filled = false) {
                confirm("Bersihkan semua cache?", "Aplikasi akan dibuka ulang supaya tidak ada cache yang sedang dipakai. Login, cookie, tab, dan data situs tetap ada.", "Bersihkan dan buka ulang") {
                    Storage.askClear(this)
                    restart()
                }
            }
            .cancel("Tutup").show()
        thread {
            val u = try {
                Storage.usage(applicationContext)
            } catch (_: Exception) {
                null
            }
            ui.post {
                if (!sheet.dialog.isShowing) return@post
                val values = if (u == null) List(5) { "?" } else listOf(u.site, u.cache, u.database, u.other, u.total).map { Storage.size(it) }
                rows.forEachIndexed { i, r -> r.second.text = values[i] }
            }
        }
    }

    /** Makes a group or changes one. [then] gets the group's id, or 0 after it was deleted. */
    private fun editGroup(g: Group?, then: (Long) -> Unit) {
        val name = field("Nama grup", g?.name ?: "")
        var colour = g?.color ?: (db.groups().size % pal.avatars.size)
        val dots = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(0, dp(6), 0, dp(2)) }
        fun paintDots() {
            for (i in 0 until dots.childCount) dots.getChildAt(i).background = rounded(pal.avatars[i], dpf(14f), if (i == colour) pal.label else 0, dp(3))
        }
        pal.avatars.forEachIndexed { i, _ ->
            dots.addView(View(this).apply {
                contentDescription = "Warna ${i + 1}"
                setOnClickListener { colour = i; paintDots() }
            }, LinearLayout.LayoutParams(dp(28), dp(28)).apply { setMargins(dp(4), 0, dp(4), 0) })
        }
        paintDots()
        val error = text("", Type.Footnote, pal.red).apply { setPadding(dp(4), dp(8), dp(4), 0) }
        val sheet = Sheet(this, if (g == null) "Grup baru" else "Ubah grup")
        sheet.add(caption("Nama"), 0).add(name, 0).add(caption("Warna"), 0).add(dots, 0).add(error, 0)
            .action("Simpan", keepOpen = true) {
                val n = name.text.toString().trim()
                if (n.isEmpty()) {
                    error.text = "Isi nama grup."
                    return@action
                }
                val same = db.groupNamed(n)
                if (same != 0L && same != g?.id) {
                    error.text = "Sudah ada grup dengan nama itu."
                    return@action
                }
                val id = try {
                    if (g == null) db.addGroup(n, colour) else g.id.also { db.updateGroup(it, n, colour) }
                } catch (_: android.database.sqlite.SQLiteException) {
                    0L
                }
                if (id == 0L) {
                    error.text = "Tidak bisa menyimpan grup. Paling banyak ${Db.MAX_GROUPS} grup."
                    return@action
                }
                sheet.dismiss()
                then(id)
            }
        if (g != null) sheet.action("Hapus grup", filled = false, color = pal.red) {
            confirm("Hapus grup ${g.name}?", "Profil di dalamnya tidak dihapus, hanya tidak lagi berada di grup ini.", "Hapus grup", destructive = true) {
                db.deleteGroup(g.id)
                then(0)
            }
        }
        sheet.cancel().show()
    }

    /** After something was done to many profiles: back to the plain list. */
    private fun done(message: String) {
        if (picking) stopPicking() else reload()
        toast(message)
    }

    private fun assignGroup(ids: List<Long>) {
        fun put(group: Long, name: String) {
            db.setGroup(ids, group)
            done(if (group == 0L) "${ids.size} profil dikeluarkan dari grup" else "${ids.size} profil masuk grup $name")
        }
        val choices = ArrayList<Choice>()
        for (g in db.groups()) choices.add(Choice(g.name) { put(g.id, g.name) })
        choices.add(Choice("Tanpa grup") { put(0, "") })
        choices.add(Choice("Grup baru…") { editGroup(null) { id -> db.group(id)?.let { put(it.id, it.name) } } })
        actionSheet("Pindahkan ke grup", "${ids.size} profil", choices)
    }

    // ---- things done to the ticked profiles ------------------------------------------------------

    /** "Atur proxy" on the bar while profiles are being picked for it. */
    private fun pickedProxies() {
        val ids = pickedInOrder()
        if (ids.isEmpty()) toast("Belum ada profil yang dipilih") else proxySheet(ids)
    }

    /** The ticked profiles in the order the list shows them. */
    private fun pickedInOrder(): List<Long> {
        val shown = db.ids(filter, show)
        val there = shown.toHashSet()
        return shown.filter { it in picked } + picked.filter { it !in there }.sorted()
    }

    private fun pickedMenu() {
        val ids = pickedInOrder()
        if (ids.isEmpty()) {
            toast("Belum ada profil yang dipilih")
            return
        }
        actionSheet("${ids.size} profil dipilih", null, listOf(
            Choice("Cek proxy") { checkProxies(ids) },
            Choice("Atur proxy") { proxySheet(ids) },
            Choice("Ubah halaman awal") { homeSheet(ids) },
            Choice("Pindahkan ke grup") { assignGroup(ids) },
            Choice("Tutup semua tab") { closeTabs(ids) },
        ))
    }

    private fun closeTabs(ids: List<Long>) {
        val n = ids.size
        confirm(
            if (n == 1) "Tutup semua tab profil ini?" else "Tutup semua tab $n profil?",
            "Tab yang tersimpan dihapus, dan profil mulai lagi dari halaman awalnya. Cookie dan login tidak berubah.", "Tutup semua tab", destructive = true,
        ) {
            try {
                db.clearTabs(ids)
            } catch (_: android.database.sqlite.SQLiteException) {
                notice("Tidak bisa menutup tab", "Penyimpanan perangkat bermasalah atau penuh. Tidak ada yang diubah.")
                return@confirm
            }
            done(if (n == 1) "Tab ditutup" else "Tab $n profil ditutup")
        }
    }

    /** "Massal" on the bar: many new profiles, or the proxies of the profiles the list shows. */
    private fun bulkMenu() = actionSheet("Massal", null, listOf(
        Choice("Buat banyak profil") { bulkAdd() },
        Choice("Atur proxy") { proxySheet(db.ids(filter, show)) },
        Choice("Ubah halaman awal") { homeSheet(db.ids(filter, show)) },
    ))

    /** "Halaman awal" on the bar while profiles are being picked for it. */
    private fun pickedHomes() {
        val ids = pickedInOrder()
        if (ids.isEmpty()) toast("Belum ada profil yang dipilih") else homeSheet(ids)
    }

    /** One start page for many profiles that already exist. */
    private fun homeSheet(ids: List<Long>) {
        if (ids.isEmpty()) {
            toast("Tidak ada profil di daftar")
            return
        }
        val n = ids.size
        val url = field("Contoh: google.com", "")
        val error = text("", Type.Footnote, pal.red).apply { setPadding(dp(4), dp(8), dp(4), 0) }
        val sheet = Sheet(this, if (picking) "Halaman awal $n profil" else "Ubah halaman awal")
        sheet.add(url, 0)
            .add(text("$n profil akan memakai halaman awal ini. Kosongkan untuk kembali ke halaman awal bawaan. Tab yang sudah tersimpan tidak berubah.", Type.Footnote, pal.label2).apply {
                setPadding(dp(4), dp(8), dp(4), 0); setLineSpacing(dpf(2f), 1f)
            }, 0)
            .add(error, 0)
        if (!picking) sheet.add(text("Pilih profil sendiri", Type.Body, pal.tint).apply {
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(12), dp(4), dp(4))
            setOnClickListener {
                sheet.dismiss()
                pickFor = PickFor.Home
                startPicking(null)
            }
        }, 0)
        fun save(home: String) {
            try {
                db.setHomes(ids, home)
            } catch (_: android.database.sqlite.SQLiteException) {
                error.text = "Tidak bisa menyimpan. Periksa sisa penyimpanan perangkat. Tidak ada yang diubah."
                return
            }
            sheet.dismiss()
            if (picking) stopPicking() else reload()
            toast(if (home.isEmpty()) "Halaman awal $n profil kembali ke bawaan" else "Halaman awal $n profil diubah")
        }
        sheet.action("Terapkan", keepOpen = true) {
            val typed = url.text.toString().trim()
            val home = Bulk.home(typed)
            when {
                typed.any { it.isWhitespace() } -> error.text = "Alamat tidak boleh berisi spasi."
                // An empty field is easy to send by accident, and it would wipe every start page chosen.
                home.isEmpty() -> confirm("Kembalikan halaman awal $n profil ke bawaan?", "Halaman awal yang sekarang dipakai profil itu dihapus.", "Kembalikan", destructive = true) { save("") }
                else -> save(home)
            }
        }.cancel().show()
    }

    /**
     * One sheet for the proxies of profiles that already exist: give them to those without one,
     * replace them on those that have one, or take them away. [ids] are in the order of the list.
     */
    private fun proxySheet(ids: List<Long>) {
        if (ids.isEmpty()) {
            toast("Tidak ada profil di daftar")
            return
        }
        val proxied = db.proxied()
        val groups = listOf(ids.filter { it !in proxied }, ids.filter { it in proxied }, ids)
        var target = if (groups[0].isNotEmpty()) 0 else 1
        val lines = field("Satu proxy per baris", "", multiline = true).apply { minLines = 3 }
        val note = text("", Type.Footnote, pal.label2).apply { setPadding(dp(4), dp(8), dp(4), 0); setLineSpacing(dpf(2f), 1f) }
        val error = text("", Type.Footnote, pal.red).apply { setPadding(dp(4), dp(8), dp(4), 0) }
        fun describe() {
            val n = groups[target].size
            note.text = when (target) {
                0 -> "$n profil tanpa proxy akan diberi proxy."
                1 -> "$n profil ber-proxy akan diganti proxynya."
                else -> "$n profil, dengan atau tanpa proxy, akan diberi proxy baru."
            } + " Proxy dibagikan berurutan mengikuti urutan daftar; kalau kurang, dipakai bergiliran. Cookie dan login tidak berubah."
            error.text = ""
        }
        describe()
        fun finished() = if (picking) stopPicking() else reload()
        val sheet = Sheet(this, if (picking) "Atur proxy ${ids.size} profil" else "Atur proxy")
        sheet.add(segmented(listOf("Tanpa proxy", "Ber-proxy", "Semua"), target) { target = it; describe() }, 0)
            .add(lines).add(note, 0).add(error, 0)
        // Without ticked profiles the sheet works on everything the list shows; this narrows it to chosen ones.
        if (!picking) sheet.add(text("Pilih profil sendiri", Type.Body, pal.tint).apply {
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(12), dp(4), dp(4))
            setOnClickListener {
                sheet.dismiss()
                pickFor = PickFor.Proxy
                startPicking(null)
            }
        }, 0)
        sheet
            .action("Pasang proxy", keepOpen = true) {
                val chosen = groups[target]
                val n = chosen.size
                if (n == 0) {
                    error.text = if (target == 0) "Semua profil di daftar ini sudah punya proxy." else "Tidak ada profil ber-proxy di daftar ini."
                    return@action
                }
                val plan = Bulk.spread(n, lines.text.toString()) { Native.normalize(it) }
                if (plan.error != null) {
                    error.text = plan.error
                    return@action
                }
                try {
                    db.setProxies(chosen.zip(plan.proxies))
                } catch (_: android.database.sqlite.SQLiteException) {
                    error.text = "Tidak bisa menyimpan. Periksa sisa penyimpanan perangkat. Tidak ada proxy yang diubah."
                    return@action
                }
                sheet.dismiss()
                finished()
                val notes = ArrayList<String>()
                if (plan.given < n) notes.add("${plan.given} proxy dipakai bergiliran oleh $n profil, jadi beberapa profil berbagi IP.")
                else if (plan.given > n) notes.add("Hanya $n proxy pertama yang dipakai dari ${plan.given}.")
                if (plan.bad.isNotEmpty()) notes.add("${plan.bad.size} baris tidak valid dan dilewati:\n${plan.bad.take(5).joinToString("\n")}")
                if (notes.isEmpty()) toast("Proxy $n profil dipasang") else notice("Proxy $n profil dipasang", notes.joinToString("\n\n"))
            }
            .action("Hapus proxy", filled = false, color = pal.red, keepOpen = true) {
                val those = groups[target].filter { it in proxied }
                val n = those.size
                if (n == 0) {
                    error.text = "Tidak ada proxy untuk dihapus di pilihan ini."
                    return@action
                }
                confirm(
                    "Hapus proxy $n profil?",
                    "Profil itu akan tersambung langsung memakai IP ponsel ini, atau IP VPN kalau VPN menyala. Alamat proxynya dihapus dari profil. Cookie dan login tidak berubah.",
                    "Hapus proxy", destructive = true,
                ) {
                    try {
                        db.setProxies(those.map { it to "" })
                    } catch (_: android.database.sqlite.SQLiteException) {
                        error.text = "Tidak bisa menyimpan. Periksa sisa penyimpanan perangkat. Tidak ada proxy yang dihapus."
                        return@confirm
                    }
                    sheet.dismiss()
                    finished()
                    toast("Proxy $n profil dihapus")
                }
            }.cancel().show()
    }

    // ---- checking many proxies -------------------------------------------------------------------

    /** Asks before checking the proxies of every profile the list shows. */
    private fun askCheck() {
        val ids = db.ids(filter, show)
        val proxies = db.proxiesOf(ids).size
        if (proxies == 0) {
            toast("Tidak ada proxy untuk dicek")
            return
        }
        confirm("Cek $proxies proxy?", "Proxy dari ${ids.size} profil yang sedang tampil dicoba satu per satu lewat ip-api.com. Hasilnya muncul di bawah nama tiap profil.", "Mulai cek") { checkProxies(ids) }
    }

    private fun checkProxies(ids: List<Long>) {
        if (checking != null) return
        val proxies = db.proxiesOf(ids)
        if (proxies.isEmpty()) {
            toast("Tidak ada proxy untuk dicek")
            return
        }
        val total = proxies.size
        var ok = 0
        var slow = 0
        var dead = 0
        val progress = text("0 dari $total", Type.Body).apply { gravity = Gravity.CENTER; setPadding(0, dp(10), 0, dp(4)) }
        val sheet = Sheet(this, "Mengecek proxy", "Biarkan layar ini terbuka sampai selesai. Proxy yang tidak menjawab dalam ${ProxyCheck.TIMEOUT_MS / 1000} detik dianggap tidak tersambung.")
        var run: ProxyCheck.Run? = null
        sheet.add(progress).action("Berhenti", filled = false, color = pal.red) { run?.cancel() }
        sheet.dialog.setCanceledOnTouchOutside(false)
        sheet.dialog.setOnCancelListener { run?.cancel() }
        sheet.show()
        run = ProxyCheck.start(proxies, { proxy, r ->
            try {
                db.setCheck(proxy, r.state, r.ms, r.country)
            } catch (_: android.database.sqlite.SQLiteException) {
                // The result is lost; the proxy can be checked again.
            }
            ui.post {
                when (r.state) { ProxyCheck.OK -> ok++; ProxyCheck.SLOW -> slow++; else -> dead++ }
                progress.text = "${ok + slow + dead} dari $total · $dead tidak tersambung"
            }
        }) {
            ui.post {
                checking = null
                if (isDestroyed) return@post
                sheet.dismiss()
                if (picking) stopPicking() else reload()
                val tried = ok + slow + dead
                val summary = Sheet(
                    this, "Cek proxy selesai",
                    "$ok tersambung · $slow lambat · $dead tidak tersambung" + if (tried < total) "\n\nDihentikan setelah $tried dari $total proxy." else "",
                )
                if (dead > 0) summary.action("Tampilkan yang tidak tersambung") {
                    show = show.copy(only = Show.Only.Dead, group = Show.ALL)
                    reload()
                }
                summary.cancel("Tutup").show()
            }
        }
        checking = run
    }

    private var lastOpen = 0L

    private fun open(id: Long) {
        // A double tap must not start the profile twice: two live profiles would fight over the one proxy route.
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastOpen < 800) return
        lastOpen = now
        startActivity(Intent(this, BrowserActivity::class.java).putExtra("id", id))
    }

    /**
     * Deletes the stored data of removed profiles. A profile that was opened in
     * this process cannot be deleted yet, so it stays queued until the next start.
     */
    private fun emptyTrash() {
        lastEmptied = android.os.SystemClock.elapsedRealtime()
        val names = db.trash()
        if (names.isEmpty()) return
        // Deleting a profile loads WebView, which must wait until the cache clean-up at the start is over.
        Storage.afterTrim { ui.post { emptyStored(names) } }
    }

    private fun emptyStored(names: List<String>) {
        if (isDestroyed) return
        run {
            try {
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return@run
                // A profile that was never opened has nothing stored in WebView. After a mass delete
                // that is nearly all of them, and they are struck off the queue in one go.
                val stored = ProfileStore.getInstance().allProfileNames.toSet()
                db.untrashMany(names.filter { it !in stored })
                deleteStored(names.filter { it in stored }, 0)
            } catch (_: RuntimeException) {
                // No usable WebView right now; the queue is retried on the next start.
            }
        }
    }

    /** Deletes stored WebView profiles a few at a time, so thousands of them never hold up the screen. */
    private fun deleteStored(names: List<String>, from: Int) {
        if (isDestroyed) return
        val end = minOf(from + TRASH_SLICE, names.size)
        try {
            for (i in from until end) {
                try {
                    ProfileStore.getInstance().deleteProfile(names[i])
                    db.untrash(names[i])
                } catch (_: IllegalStateException) {
                    // In use in this process; it stays queued until the next start. What it holds is
                    // emptied now, so that a backup written before then does not carry it.
                    scrub(names[i])
                } catch (_: IllegalArgumentException) {
                    // A name WebView does not accept can never be deleted. It must not hold up the rest.
                    db.untrash(names[i])
                }
            }
        } catch (_: RuntimeException) {
            return
        }
        if (end < names.size) ui.post { deleteStored(names, end) }
    }

    /** Empties the cookies and site data of a deleted profile that WebView still has loaded. */
    private fun scrub(name: String) {
        try {
            val p = ProfileStore.getInstance().getProfile(name) ?: return
            p.cookieManager.removeAllCookies(null)
            p.webStorage.deleteAllData()
        } catch (_: RuntimeException) {
            // WebView is being updated; the data goes at the next start.
        }
    }

    private fun rowMenu(id: Long) {
        val p = db.profile(id) ?: return
        actionSheet(p.name, maskProxy(p.proxy), listOf(
            Choice("Buka") { open(id) },
            Choice("Edit") { edit(id) },
            Choice("Cookie") { startActivity(Intent(this, CookiesActivity::class.java).putExtra("id", id)) },
            Choice("Pindahkan ke grup") { assignGroup(listOf(id)) },
            Choice("Cek proxy") { checkProxies(listOf(id)) },
            Choice("Tutup semua tab") { closeTabs(listOf(id)) },
            Choice("Ekspor profil ini") { exportOne(id) },
            Choice("Pilih banyak") { startPicking(id) },
            Choice("Duplikat beserta cookie") {
                // If the profile was closed a moment ago its cookie snapshot may still be on its way; copy it once it is whole.
                CookieStore.whenIdle {
                    val copy = db.insert(p.name + " (salinan)", p.proxy, p.ua, p.home, p.proxyOn)
                    db.setDesktop(copy, p.desktop)
                    db.setTzOn(copy, p.tzOn)
                    db.setTz(copy, p.tz)
                    // The copy keeps the setting but gets a fingerprint of its own, like any new profile.
                    db.setFpOn(copy, p.fpOn)
                    db.setUaRandom(copy, p.uaRandom)
                    db.setGroup(listOf(copy), db.groupOf(id))
                    db.jar(id)?.let { j -> db.setJar(copy, j.first, true) }
                    db.ownBookmarks(id).forEach { db.addBookmark(copy, it.title, it.url) }
                    if (!isDestroyed) reload()
                }
            },
            Choice("Hapus profil", destructive = true) {
                confirm("Hapus ${p.name}?", "Cookie dan data situs profil ini ikut terhapus dan tidak bisa dikembalikan.", "Hapus", destructive = true) {
                    db.delete(id)
                    CookieStore.cancel(id)
                    emptyTrash()
                    reload()
                }
            },
        ))
    }

    private fun edit(id: Long?) {
        val p = id?.let { db.profile(it) }
        val name = field("Nama profil", p?.name ?: "Profil ${db.highestNumber("Profil") + 1}")
        val proxy = field("socks5://user:pass@host:port", p?.proxy ?: "")
        val (proxyRow, proxyOn) = toggleRow("Gunakan proxy", p?.proxyOn ?: true)
        val ua = field("Bawaan perangkat", p?.ua ?: "")
        val (uaRow, uaRandom) = toggleRow("User agent acak", p?.uaRandom ?: false)
        val (tzRow, tzOn) = toggleRow("Zona waktu ikut IP", p?.tzOn ?: false)
        val (fpRow, fpOn) = toggleRow("Sidik jari acak", p?.fpOn ?: false)
        // The zone found by "Tes proxy" in this sheet, stored with the profile when it is saved.
        var testedZone = ""
        val (desktopRow, desktop) = toggleRow("Tab baru dalam mode desktop", p?.desktop ?: false)
        val home = field(Db.DEFAULT_HOME, p?.home ?: "")
        val result = text("", Type.Footnote, pal.label2).apply { setPadding(dp(4), dp(8), dp(4), 0); setLineSpacing(dpf(2f), 1f) }
        val sheet = Sheet(this, if (p == null) "Profil baru" else "Edit profil")
        sheet.add(caption("Nama"), 0).add(name, 0)
            .add(caption("Proxy"), 0).add(proxy, 0).add(proxyRow)
            .add(text("Jenis: http, https, socks4, socks5. Format host:port:user:pass dan user:pass@host:port juga diterima. Kosongkan untuk tanpa proxy.", Type.Footnote, pal.label2).apply {
                setPadding(dp(4), dp(2), dp(4), 0); setLineSpacing(dpf(2f), 1f)
            })
            .add(result, 0)
            .add(button("Tes proxy", filled = false) {
                result.setTextColor(pal.label2)
                result.text = "Mengetes…"
                val input = proxy.text.toString()
                thread {
                    val r = Native.check(input, 15000).split('\n', limit = 4)
                    ui.post {
                        if (!sheet.dialog.isShowing) return@post
                        if (r[0] == "OK" && r.size == 4) {
                            if (r[2].isNotEmpty()) proxy.setText(r[2])
                            val o = try { JSONObject(r[3]) } catch (_: Exception) { JSONObject() }
                            result.setTextColor(pal.green)
                            testedZone = Web.zone(o.optString("timezone"))
                            result.text = "Berhasil dalam ${r[1]} ms · IP ${o.optString("query", "?")}\n" +
                                listOf(o.optString("city"), o.optString("country"), o.optString("isp"), testedZone).filter { it.isNotEmpty() }.joinToString(" · ")
                        } else {
                            result.setTextColor(pal.red)
                            result.text = "Gagal: ${r.getOrElse(1) { "?" }}"
                        }
                    }
                }
            })
            .add(tzRow)
            .add(text("Situs melihat jam di lokasi IP yang dipakai profil ini, bukan jam ponsel: IP proxy, atau IP VPN kalau profil tanpa proxy. Lokasinya dibaca setiap profil dibuka.", Type.Footnote, pal.label2).apply {
                setPadding(dp(4), dp(2), dp(4), 0); setLineSpacing(dpf(2f), 1f)
            })
            .add(caption("Sidik jari"), 0).add(fpRow, 0)
            .add(text("Gambar canvas, WebGL, dan audio yang dibaca situs diberi derau kecil khas profil ini, jadi tiap profil terlihat seperti perangkat berbeda. Tetap sama setiap profil dibuka.", Type.Footnote, pal.label2).apply {
                setPadding(dp(4), dp(2), dp(4), 0); setLineSpacing(dpf(2f), 1f)
            })
            .add(caption("Tampilan situs"), 0).add(desktopRow, 0)
            .add(caption("User agent"), 0).add(uaRow, 0)
            .add(text("Situs melihat model ponsel dan versi Android lain yang diundi untuk profil ini, tetap sama setiap profil dibuka. Versi browser tidak diubah. Saat menyala, user agent di bawah tidak dipakai.", Type.Footnote, pal.label2).apply {
                setPadding(dp(4), dp(2), dp(4), dp(6)); setLineSpacing(dpf(2f), 1f)
            })
            .add(ua, 0)
            .add(caption("Halaman awal"), 0).add(home, 0)
            .action("Simpan", keepOpen = true) {
                val canon = Native.normalize(proxy.text.toString())
                if (canon.startsWith("ERR ") || canon.length > Db.MAX_PROXY) {
                    result.setTextColor(pal.red)
                    result.text = "Proxy tidak valid: ${canon.removePrefix("ERR ").take(160)}"
                    return@action
                }
                val n = name.text.toString().trim().ifEmpty { "Profil" }
                val start = Bulk.home(home.text.toString())
                try {
                    val saved = if (p == null) db.insert(n, canon, ua.text.toString().trim(), start)
                    else p.id.also { db.update(it, n, canon, ua.text.toString().trim(), start) }
                    db.setProxyOn(saved, proxyOn.isOn)
                    db.setDesktop(saved, desktop.isOn)
                    db.setTzOn(saved, tzOn.isOn)
                    db.setFpOn(saved, fpOn.isOn)
                    db.setUaRandom(saved, uaRandom.isOn)
                    // A changed proxy may be somewhere else; its zone is read again when the profile opens.
                    if (testedZone.isNotEmpty()) db.setTz(saved, testedZone) else if (p != null && p.proxy != canon) db.setTz(saved, "")
                } catch (_: android.database.sqlite.SQLiteException) {
                    result.setTextColor(pal.red)
                    result.text = "Tidak bisa menyimpan profil. Periksa sisa penyimpanan perangkat."
                    return@action
                }
                sheet.dismiss()
                reload()
            }
            .cancel().show()
    }

    private fun bulkAdd() {
        val prefix = field("Awalan nama", "Profil")
        val count = field("Sama dengan jumlah proxy").apply { inputType = InputType.TYPE_CLASS_NUMBER }
        val lines = field("Satu proxy per baris\nKosongkan untuk profil tanpa proxy", "", multiline = true).apply { minLines = 4 }
        val home = field(Db.DEFAULT_HOME.removePrefix("https://"))
        val (tzRow, tzOn) = toggleRow("Zona waktu ikut IP", false)
        val (fpRow, fpOn) = toggleRow("Sidik jari acak", false)
        val (uaRow, uaRandom) = toggleRow("User agent acak", false)
        val error = text("", Type.Footnote, pal.red).apply { setPadding(dp(4), dp(8), dp(4), 0) }
        fun note(s: String) = text(s, Type.Footnote, pal.label2).apply { setPadding(dp(4), dp(2), dp(4), 0); setLineSpacing(dpf(2f), 1f) }
        val sheet = Sheet(this, "Buat massal")
        sheet.add(caption("Awalan nama"), 0).add(prefix, 0)
            .add(caption("Jumlah profil"), 0).add(count, 0)
            .add(caption("Daftar proxy"), 0).add(lines, 0)
            .add(note("Tanpa proxy: kosongkan daftar dan isi jumlah. Kalau profil lebih banyak dari proxy, proxy dipakai bergiliran."))
            .add(tzRow)
            .add(note("Situs melihat jam di lokasi IP profil (proxy, atau VPN kalau tanpa proxy), bukan jam ponsel."))
            .add(fpRow)
            .add(note("Tiap profil mendapat sidik jari canvas, WebGL, dan audio sendiri."))
            .add(uaRow)
            .add(note("Tiap profil mengaku sebagai model ponsel yang berbeda. Versi browser tidak diubah."))
            .add(caption("Halaman awal"), 0).add(home, 0)
            .add(note("Dibuka setiap profil pertama kali dibuka, misalnya x.com. Kosongkan untuk Google."))
            .add(error, 0)
            .action("Buat profil", keepOpen = true) {
                val plan = Bulk.plan(prefix.text.toString(), count.text.toString(), lines.text.toString(), db.highestNumber(Bulk.name(prefix.text.toString()))) { Native.normalize(it) }
                if (plan.error != null) {
                    error.text = plan.error
                    return@action
                }
                val start = Bulk.home(home.text.toString())
                val sql = db.writableDatabase
                sql.beginTransaction()
                try {
                    for ((name, proxy) in plan.profiles) {
                        val made = db.insert(name, proxy, home = start)
                        if (tzOn.isOn) db.setTzOn(made, true)
                        if (fpOn.isOn) db.setFpOn(made, true)
                        if (uaRandom.isOn) db.setUaRandom(made, true)
                    }
                    sql.setTransactionSuccessful()
                } catch (e: android.database.sqlite.SQLiteException) {
                    // Nothing is kept from a failed batch; the usual cause is a full disk.
                    error.text = "Tidak bisa menyimpan profil. Periksa sisa penyimpanan perangkat."
                    return@action
                } finally {
                    sql.endTransaction()
                }
                sheet.dismiss()
                reload()
                val made = plan.profiles.size
                val notes = ArrayList<String>()
                if (plan.proxies == 0) notes.add("Semua profil tanpa proxy.")
                else if (plan.proxies < made) notes.add("${plan.proxies} proxy dipakai bergiliran oleh $made profil, jadi beberapa profil berbagi IP.")
                else if (plan.proxies > made) notes.add("Hanya $made proxy pertama yang dipakai dari ${plan.proxies}.")
                if (plan.bad.isNotEmpty()) notes.add("${plan.bad.size} baris tidak valid dan dilewati:\n${plan.bad.take(5).joinToString("\n")}")
                if (notes.isEmpty()) toast("$made profil dibuat") else notice("$made profil dibuat", notes.joinToString("\n\n"))
            }.cancel().show()
    }

    private fun askPassword(
        title: String, hint: String, action: String,
        message: String = "Cadangan berisi sandi proxy dan cookie login semua profil. Siapa pun yang memegang file ini bisa masuk ke akun-akun tersebut. Kunci 2FA hanya ikut kalau cadangan diberi sandi.",
        then: (String) -> Unit,
    ) {
        val pw = field(hint).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        Sheet(this, title, message)
            .add(caption("Sandi"), 0).add(pw, 0)
            .action(action) { then(pw.text.toString()) }.cancel().show()
    }

    /** One profile as a file of its own, to hand an account to another phone or person. */
    private fun exportOne(id: Long) {
        val p = db.profile(id) ?: return
        askPassword(
            "Ekspor ${p.name}", "Kosongkan untuk tanpa enkripsi", "Pilih lokasi simpan",
            "Berkas ini berisi proxy, cookie login, bookmark, tab, dan sidik jari profil ini. Siapa pun yang memegangnya bisa masuk ke akun tersebut.",
        ) { pw ->
            pendingPassword = pw
            pendingProfile = id
            val safe = p.name.replace(Regex("[^A-Za-z0-9 _-]"), "_").trim().take(40).ifEmpty { "profil" }
            pick(
                Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, "prisma-profil-$safe.lcb"),
                REQ_EXPORT_ONE
            )
        }
    }

    /** Settings of the scheduled backup. Every change is stored at once, so nothing is lost when the folder picker takes over the screen. */
    private fun autoBackup() {
        val s = AutoBackup.settings(this)
        var days = s.days
        var keep = s.keep
        val (onRow, on) = toggleRow("Cadangkan otomatis", s.on)
        val pw = field("Kosongkan untuk tanpa enkripsi", s.password).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        fun note(t: String) = text(t, Type.Footnote, pal.label2).apply { setPadding(dp(4), dp(2), dp(4), 0); setLineSpacing(dpf(2f), 1f) }
        /** Stores the sheet; a schedule without a folder stays off. Returns whether it is on. */
        fun store(): Boolean {
            val want = on.isOn && AutoBackup.settings(this).tree.isNotEmpty()
            AutoBackup.save(this, want, days, keep, pw.text.toString())
            return want
        }
        val status = when {
            s.tree.isEmpty() -> "Belum ada folder. Pilih folder dulu, misalnya di kartu SD atau folder yang disinkronkan ke awan."
            s.lastError.isNotEmpty() -> "Percobaan terakhir gagal (${AutoBackup.date(s.lastErrorAt)}): ${s.lastError}"
            s.lastOk != 0L -> "Cadangan terakhir: ${AutoBackup.date(s.lastOk)}."
            else -> "Belum ada cadangan otomatis."
        }
        val sheet = Sheet(this, "Cadangan otomatis", "Seluruh profil dicadangkan ke folder pilihan Anda tanpa perlu diingat. Dijalankan saat tidak ada profil yang terbuka.")
            .add(onRow)
            .add(caption("Folder"), 12)
            .add(text(if (s.tree.isEmpty()) "Belum dipilih" else AutoBackup.folderLabel(s.tree), Type.Body).apply { setPadding(dp(4), dp(2), dp(4), dp(2)) }, 0)
            .add(button("Pilih folder", filled = false) {
                store()
                pick(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(TREE_FLAGS), REQ_TREE)
            }, 4)
            .add(caption("Seberapa sering"), 12)
            .add(segmented(listOf("Tiap hari", "Tiap 3 hari", "Tiap minggu"), AutoBackup.DAYS.indexOf(days).coerceAtLeast(0)) { days = AutoBackup.DAYS[it] }, 0)
            .add(caption("Cadangan yang disimpan"), 12)
            .add(segmented(AutoBackup.KEEP.map { "$it terakhir" }, AutoBackup.KEEP.indexOf(keep).coerceAtLeast(0)) { keep = AutoBackup.KEEP[it] }, 0)
            .add(caption("Sandi"), 12).add(pw, 0)
            .add(note("Sandi disimpan di aplikasi ini supaya cadangan bisa dibuat tanpa bertanya. Tanpa sandi, siapa pun yang bisa membuka folder itu bisa masuk ke semua akun, dan kunci 2FA tidak ikut dicadangkan."))
            .add(note(status), 10)
        sheet.action("Simpan") {
            val wanted = on.isOn
            if (wanted && !store()) notice("Pilih folder dulu", "Cadangan otomatis belum dinyalakan karena belum ada folder tujuannya.")
            else if (!wanted) store()
        }.action("Cadangkan sekarang", filled = false) {
            store()
            runJob("Mencadangkan") {
                when (val r = AutoBackup.run(this, force = true)) {
                    is AutoBackup.Result.Done -> "Cadangan tersimpan" to "${r.summary.profiles} profil · ${r.summary.cookies} cookie · ${r.summary.files} berkas data situs (${mb(r.summary.bytes)}).\n\n${r.file}"
                    is AutoBackup.Result.Failed -> "Gagal" to r.message
                    AutoBackup.Result.Busy -> "Sedang berjalan" to "Cadangan lain sedang ditulis. Coba lagi sebentar lagi."
                    else -> "Belum dicadangkan" to "Tutup profil yang masih terbuka, lalu coba lagi."
                }
            }
        }.cancel().show()
        autoSheet = sheet
    }

    private fun exportBackup() = askPassword("Ekspor cadangan", "Kosongkan untuk tanpa enkripsi", "Pilih lokasi simpan") { pw ->
        pendingPassword = pw
        pick(
            Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, "prisma-backup.lcb"),
            REQ_EXPORT
        )
    }

    private fun pickImport() = pick(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_IMPORT)

    /** Opens the system file picker; a device without one gets a message instead of a crash. */
    private fun pick(intent: Intent, request: Int) {
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, request)
        } catch (_: android.content.ActivityNotFoundException) {
            notice("Tidak ada pemilih berkas", "Perangkat ini tidak punya aplikasi Files untuk memilih lokasi berkas, jadi ekspor dan impor tidak bisa dipakai.")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        val uri = data?.data
        if (req == REQ_CODES) {
            val bytes = pendingCodes
            pendingCodes = null
            if (bytes != null && res == RESULT_OK && uri != null) {
                if (TwoFactor.write(this, uri, bytes)) notice("Kode 2FA diekspor", "Berkasnya ZIP bersandi. Buka dengan aplikasi arsip seperti ZArchiver dan sandi tadi; di dalamnya ada satu berkas teks per profil berisi nama|kunci.")
                else notice("Gagal", "Berkasnya tidak bisa ditulis. Coba simpan ke folder lain.")
            }
            bytes?.fill(0)
            return
        }
        if (res != RESULT_OK || uri == null) return
        when (req) {
            REQ_EXPORT -> runJob("Mengekspor") { progress ->
                // The password is kept no longer than the one export it was typed for.
                val password = pendingPassword
                pendingPassword = ""
                val s = try {
                    contentResolver.openOutputStream(uri, "wt")!!.use { Backup.export(this, it, password, progress) }
                } catch (e: Exception) {
                    // Half a backup looks like a backup. Remove it so it is never relied on.
                    try {
                        android.provider.DocumentsContract.deleteDocument(contentResolver, uri)
                    } catch (_: Exception) {
                    }
                    throw e
                }
                "Ekspor selesai" to "${s.profiles} profil · ${s.cookies} cookie · ${s.files} berkas data situs (${mb(s.bytes)}).\n\n" +
                    if (s.cookies == 0 && s.files == 0) "Belum ada data sesi yang tersimpan. Buka dan tutup profil yang sudah login, lalu ekspor lagi."
                    else "Di perangkat baru pilih Impor, lalu “Pulihkan semuanya”."
            }
            REQ_EXPORT_ONE -> {
                val id = pendingProfile
                runJob("Mengekspor") { _ ->
                    val password = pendingPassword
                    pendingPassword = ""
                    val s = try {
                        contentResolver.openOutputStream(uri, "wt")!!.use { Backup.exportProfile(this, id, it, password) }
                    } catch (e: Exception) {
                        try {
                            android.provider.DocumentsContract.deleteDocument(contentResolver, uri)
                        } catch (_: Exception) {
                        }
                        throw e
                    }
                    "Ekspor selesai" to "Profil ini dengan ${s.cookies} cookie sudah disimpan.\n\nDi ponsel tujuan pilih Impor. Data situs selain cookie (misalnya localStorage) tidak ikut; untuk itu pakai cadangan penuh." +
                        if (s.cookies == 0) "\n\nBelum ada cookie yang tersimpan untuk profil ini. Buka dan tutup profilnya setelah login, lalu ekspor lagi." else ""
                }
            }
            REQ_TREE -> {
                try {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                } catch (_: SecurityException) {
                    notice("Folder tidak bisa dipakai", "Aplikasi Files di perangkat ini tidak memberi izin tetap ke folder itu. Pilih folder lain.")
                    return
                }
                AutoBackup.setTree(this, uri.toString())
                AutoBackup.schedule(this)
                // Show the sheet again with the folder in it.
                autoSheet?.dismiss()
                autoBackup()
            }
            REQ_IMPORT -> {
                val encrypted = try {
                    contentResolver.openInputStream(uri)!!.use { Backup.isEncrypted(BufferedInputStream(it)) }
                } catch (e: Exception) {
                    notice("Tidak bisa membaca file", e.message ?: "")
                    return
                }
                if (encrypted) askPassword("Impor cadangan", "Sandi cadangan", "Lanjut") { chooseImport(uri, it) } else chooseImport(uri, "")
            }
        }
    }

    private fun mb(bytes: Long) = if (bytes < 1024 * 1024) "${bytes / 1024} KB" else "%.1f MB".format(bytes / 1048576.0)

    /** Full backups can replace everything (sessions included) or be added as new profiles. */
    private fun chooseImport(uri: Uri, password: String) {
        thread {
            val kind = try {
                contentResolver.openInputStream(uri)!!.use { Backup.kind(BufferedInputStream(it), password) }
            } catch (_: Backup.WrongPassword) {
                ui.post { notice("Gagal", "Sandi salah atau file rusak.") }
                return@thread
            } catch (e: Exception) {
                ui.post { notice("Gagal", e.message ?: e.javaClass.simpleName) }
                return@thread
            } catch (_: OutOfMemoryError) {
                ui.post { notice("Gagal", "Memori perangkat tidak cukup untuk file ini.") }
                return@thread
            }
            ui.post {
                if (kind == Backup.Kind.JSON_ONLY) {
                    importMerge(uri, password)
                } else actionSheet(
                    "Impor cadangan",
                    "“Pulihkan semuanya” mengganti seluruh profil di perangkat ini dengan isi cadangan, lengkap dengan sesi login. “Tambahkan” hanya membawa cookie.\n\nPulihkan semuanya hanya dari cadangan buatan Anda sendiri: isi berkasnya menjadi data aplikasi apa adanya.",
                    listOf(
                        Choice("Pulihkan semuanya", destructive = db.count() > 0) {
                            if (db.count() == 0L) restoreAll(uri, password)
                            else confirm("Ganti semua profil?", "${db.count()} profil yang ada di perangkat ini akan dihapus dan diganti isi cadangan.", "Ganti semuanya", destructive = true) {
                                restoreAll(uri, password)
                            }
                        },
                        Choice("Tambahkan sebagai profil baru") { importMerge(uri, password) },
                    )
                )
            }
        }
    }

    private fun importMerge(uri: Uri, password: String) = runJob("Mengimpor") { progress ->
        val s = contentResolver.openInputStream(uri)!!.use { Backup.importMerge(this, BufferedInputStream(it), password, progress) }
        "Impor selesai" to "${s.profiles} profil dengan ${s.cookies} cookie ditambahkan. Cookie dipasang saat tiap profil pertama dibuka."
    }

    private fun restoreAll(uri: Uri, password: String) = runJob("Memulihkan", onDone = { ok -> if (ok) restart() }) { progress ->
        val s = contentResolver.openInputStream(uri)!!.use { Backup.stageRestore(this, BufferedInputStream(it), password, progress) }
        "Siap dipulihkan" to "${s.profiles} profil dan ${s.files} berkas data situs (${mb(s.bytes)}) sudah dibaca. Aplikasi akan dibuka ulang untuk menyelesaikan pemulihan."
    }

    /** Ends the process so the staged restore is swapped in before anything opens the data. */
    private fun restart() {
        val launch = packageManager.getLaunchIntentForPackage(packageName)
        if (launch != null) startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        finishAffinity()
        endProcess()
    }

    private fun runJob(label: String, onDone: (Boolean) -> Unit = {}, job: ((String) -> Unit) -> Pair<String, String>) {
        val status = text("$label…", Type.Body, pal.label2).apply { gravity = Gravity.CENTER; setPadding(0, dp(12), 0, dp(20)) }
        val sheet = Sheet(this, label).add(status)
        sheet.dialog.setCancelable(false)
        sheet.show()
        // A profile closed a moment ago may still be writing its cookie snapshot; a backup must not miss it.
        CookieStore.whenIdle { work(label, status, sheet, onDone, job) }
    }

    private fun work(label: String, status: TextView, sheet: Sheet, onDone: (Boolean) -> Unit, job: ((String) -> Unit) -> Pair<String, String>) {
        thread {
            var ok = true
            val msg = try {
                job { step -> ui.post { status.text = "$label… $step" } }
            } catch (_: Backup.WrongPassword) {
                ok = false
                "Gagal" to "Sandi salah atau file rusak."
            } catch (e: Exception) {
                ok = false
                "Gagal" to (e.message ?: e.javaClass.simpleName)
            } catch (_: OutOfMemoryError) {
                ok = false
                "Gagal" to "Memori perangkat tidak cukup untuk file ini."
            } catch (_: StackOverflowError) {
                ok = false
                "Gagal" to "File rusak."
            }
            ui.post {
                sheet.dismiss()
                // The screen may have been closed while the job ran; there is nothing left to update.
                if (isDestroyed) return@post
                reload()
                notice(msg.first, msg.second) { onDone(ok) }
            }
        }
    }

    companion object {
        /** Ends the app's process. Replaced where the process is not the app's own to end (host tests). */
        internal var endProcess: () -> Unit = { Runtime.getRuntime().exit(0) }
        private const val PREFS = "list"
        private const val REQ_EXPORT = 10
        private const val REQ_IMPORT = 11
        private const val REQ_EXPORT_ONE = 12
        private const val REQ_TREE = 13
        private const val REQ_CODES = 14
        private const val TREE_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        private const val STATE_PASSWORD = "export-password"
        private const val STATE_PROFILE = "export-profile"
        /** Stored WebView profiles deleted per pass of the main thread. */
        private const val TRASH_SLICE = 8
    }
}
