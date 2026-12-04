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
    private var pendingPassword = ""
    private val ui = Handler(Looper.getMainLooper())
    /** Proxy switches flipped since the cursor was last loaded. */
    private val toggled = HashMap<Long, Boolean>()

    private class Row(val avatar: TextView, val name: TextView, val detail: TextView, val dot: View, val toggle: Toggle)

    private inner class ProfileAdapter(ctx: Context) : CursorAdapter(ctx, null, 0) {
        override fun newView(ctx: Context, c: Cursor, parent: ViewGroup): View {
            val (frame, card) = ctx.cardRow()
            val avatar = ctx.avatar("", 0)
            val name = ctx.text("", Type.Headline, lines = 1)
            val detail = ctx.text("", Type.Footnote, ctx.pal.label2, 1)
            val dot = View(ctx)
            val toggle = Toggle(ctx)
            card.addView(avatar)
            card.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(ctx.dp(12), 0, ctx.dp(8), 0)
                addView(name)
                addView(LinearLayout(ctx).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, ctx.dp(5), 0, 0)
                    addView(dot, LinearLayout.LayoutParams(ctx.dp(7), ctx.dp(7)).apply { marginEnd = ctx.dp(6) })
                    addView(detail)
                })
            }, LinearLayout.LayoutParams(0, -2, 1f))
            card.addView(toggle)
            card.addView(ImageView(ctx).apply { setImageDrawable(Icon(Glyph.Chevron, ctx.pal.label3, 2.2f)) },
                LinearLayout.LayoutParams(ctx.dp(20), ctx.dp(20)).apply { marginStart = ctx.dp(4) })
            frame.tag = Row(avatar, name, detail, dot, toggle)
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
            fun status(on: Boolean) {
                row.detail.text = if (!has) "Tanpa proxy" else if (on) maskProxy(proxy) else "Proxy mati · ${maskProxy(proxy)}"
                row.dot.background = rounded(if (has && on) p.green else if (has) p.orange else p.label3, ctx.dpf(4f))
            }
            status(on)
            row.toggle.visibility = if (has) View.VISIBLE else View.GONE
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
        header.actions.addView(iconButton(Glyph.Plus, description = "Profil baru") { edit(null) })

        val list = ListView(this).apply {
            adapter = this@MainActivity.adapter
            divider = null
            dividerHeight = 0
            selector = android.graphics.drawable.ColorDrawable(0)
            clipToPadding = false
            isVerticalScrollBarEnabled = false
            setPadding(0, dp(6), 0, dp(104))
            setOnItemClickListener { _, _, _, id -> open(id) }
            setOnItemLongClickListener { _, _, _, id -> rowMenu(id); true }
        }
        empty = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(40), 0, dp(40), dp(120))
            addView(ImageView(context).apply { setImageDrawable(Icon(Glyph.Grid, pal.label3, 1.5f)) }, LinearLayout.LayoutParams(dp(56), dp(56)))
            addView(text("Belum ada profil", Type.Title).apply { setPadding(0, dp(16), 0, dp(6)) })
            addView(text("Ketuk + untuk membuat profil pertama, atau Massal untuk membuat banyak sekaligus.", Type.Callout, pal.label2).apply {
                gravity = Gravity.CENTER
                setLineSpacing(dpf(3f), 1f)
            })
        }
        val bar = glassBar(
            barItem(Glyph.Plus, "Baru") { edit(null) },
            barItem(Glyph.List, "Massal") { bulkAdd() },
            barItem(Glyph.Upload, "Ekspor") { exportBackup() },
            barItem(Glyph.Download, "Impor") { pickImport() },
        )
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // Takes the initial focus so the search field does not open the keyboard.
            isFocusableInTouchMode = true
            addView(header)
            addView(searchField("Cari nama atau proxy") {
                filter = it
                reload()
            }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(16), dp(4), dp(16), dp(6)) })
            addView(FrameLayout(context).apply {
                addView(list, FrameLayout.LayoutParams(-1, -1))
                addView(empty, FrameLayout.LayoutParams(-1, -1))
            }, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(pal.bg)
            addView(content, FrameLayout.LayoutParams(-1, -1))
            addView(bar, FrameLayout.LayoutParams(-1, dp(64), Gravity.BOTTOM).apply { setMargins(dp(20), 0, dp(20), dp(18)) })
        })
        emptyTrash()
        CrashLog.take(this)?.let { report ->
            Sheet(this, "Aplikasi sempat tertutup sendiri", "Ada laporan galat dari sesi sebelumnya. Salin dan kirim ke pengembang supaya penyebabnya bisa diperbaiki. Laporan hanya disimpan di ponsel ini; baca dulu isinya sebelum dikirim.")
                .action("Salin laporan") {
                    (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                        .setPrimaryClip(android.content.ClipData.newPlainText("Prisma", report))
                    toast("Laporan disalin")
                }.cancel("Tutup").show()
        }
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    override fun onDestroy() {
        adapter.changeCursor(null)
        super.onDestroy()
    }

    private fun reload() {
        toggled.clear()
        adapter.changeCursor(db.query(filter))
        val total = db.count()
        header.subtitleView.text = when {
            total == 0L -> "Tiap profil punya cookie dan proxy sendiri"
            filter.isBlank() -> "$total profil"
            else -> "${adapter.count} dari $total profil"
        }
        empty.visibility = if (total == 0L) View.VISIBLE else View.GONE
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
        val names = db.trash()
        if (names.isEmpty()) return
        ui.post {
            try {
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return@post
                for (n in names) {
                    try {
                        ProfileStore.getInstance().deleteProfile(n)
                        db.untrash(n)
                    } catch (_: IllegalStateException) {
                    }
                }
            } catch (_: RuntimeException) {
                // No usable WebView right now; the queue is retried on the next start.
            }
        }
    }

    private fun rowMenu(id: Long) {
        val p = db.profile(id) ?: return
        actionSheet(p.name, maskProxy(p.proxy), listOf(
            Choice("Buka") { open(id) },
            Choice("Edit") { edit(id) },
            Choice("Cookie") { startActivity(Intent(this, CookiesActivity::class.java).putExtra("id", id)) },
            Choice("Duplikat beserta cookie") {
                // If the profile was closed a moment ago its cookie snapshot may still be on its way; copy it once it is whole.
                CookieStore.whenIdle {
                    val copy = db.insert(p.name + " (salinan)", p.proxy, p.ua, p.home, p.proxyOn)
                    db.setDesktop(copy, p.desktop)
                    db.jar(id)?.let { j -> db.setJar(copy, j.first, true) }
                    db.ownBookmarks(id).forEach { db.addBookmark(copy, it.title, it.url) }
                    if (!isDestroyed) reload()
                }
            },
            Choice("Hapus profil", destructive = true) {
                confirm("Hapus ${p.name}?", "Cookie dan data situs profil ini ikut terhapus dan tidak bisa dikembalikan.", "Hapus", destructive = true) {
                    db.delete(id)
                    emptyTrash()
                    reload()
                }
            },
        ))
    }

    private fun edit(id: Long?) {
        val p = id?.let { db.profile(it) }
        val name = field("Nama profil", p?.name ?: "Profil ${db.count() + 1}")
        val proxy = field("socks5://user:pass@host:port", p?.proxy ?: "")
        val (proxyRow, proxyOn) = toggleRow("Gunakan proxy", p?.proxyOn ?: true)
        val ua = field("Bawaan perangkat", p?.ua ?: "")
        val (desktopRow, desktop) = toggleRow("Mode desktop", p?.desktop ?: false)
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
                    val r = Core.check(input, 15000).split('\n', limit = 4)
                    ui.post {
                        if (!sheet.dialog.isShowing) return@post
                        if (r[0] == "OK" && r.size == 4) {
                            if (r[2].isNotEmpty()) proxy.setText(r[2])
                            val o = try { JSONObject(r[3]) } catch (_: Exception) { JSONObject() }
                            result.setTextColor(pal.green)
                            result.text = "Berhasil dalam ${r[1]} ms · IP ${o.optString("query", "?")}\n" +
                                listOf(o.optString("city"), o.optString("country"), o.optString("isp")).filter { it.isNotEmpty() }.joinToString(" · ")
                        } else {
                            result.setTextColor(pal.red)
                            result.text = "Gagal: ${r.getOrElse(1) { "?" }}"
                        }
                    }
                }
            })
            .add(caption("Tampilan situs"), 0).add(desktopRow, 0)
            .add(caption("User agent"), 0).add(ua, 0)
            .add(caption("Halaman awal"), 0).add(home, 0)
            .action("Simpan", keepOpen = true) {
                val canon = Core.normalize(proxy.text.toString())
                if (canon.startsWith("ERR ") || canon.length > Db.MAX_PROXY) {
                    result.setTextColor(pal.red)
                    result.text = "Proxy tidak valid: ${canon.removePrefix("ERR ").take(120)}"
                    return@action
                }
                val n = name.text.toString().trim().ifEmpty { "Profil" }
                val start = Bulk.home(home.text.toString())
                val saved = if (p == null) db.insert(n, canon, ua.text.toString().trim(), start)
                else p.id.also { db.update(it, n, canon, ua.text.toString().trim(), start) }
                db.setProxyOn(saved, proxyOn.isOn)
                db.setDesktop(saved, desktop.isOn)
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
        val error = text("", Type.Footnote, pal.red).apply { setPadding(dp(4), dp(8), dp(4), 0) }
        fun note(s: String) = text(s, Type.Footnote, pal.label2).apply { setPadding(dp(4), dp(2), dp(4), 0); setLineSpacing(dpf(2f), 1f) }
        val sheet = Sheet(this, "Buat massal")
        sheet.add(caption("Awalan nama"), 0).add(prefix, 0)
            .add(caption("Jumlah profil"), 0).add(count, 0)
            .add(caption("Daftar proxy"), 0).add(lines, 0)
            .add(note("Tanpa proxy: kosongkan daftar dan isi jumlah. Kalau profil lebih banyak dari proxy, proxy dipakai bergiliran."))
            .add(caption("Halaman awal"), 0).add(home, 0)
            .add(note("Dibuka setiap profil pertama kali dibuka, misalnya x.com. Kosongkan untuk Google."))
            .add(error, 0)
            .action("Buat profil", keepOpen = true) {
                val plan = Bulk.plan(prefix.text.toString(), count.text.toString(), lines.text.toString(), db.count()) { Core.normalize(it) }
                if (plan.error != null) {
                    error.text = plan.error
                    return@action
                }
                val start = Bulk.home(home.text.toString())
                val sql = db.writableDatabase
                sql.beginTransaction()
                try {
                    for ((name, proxy) in plan.profiles) db.insert(name, proxy, home = start)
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

    private fun askPassword(title: String, hint: String, action: String, then: (String) -> Unit) {
        val pw = field(hint).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        Sheet(this, title, "Cadangan berisi sandi proxy dan cookie login semua profil. Siapa pun yang memegang file ini bisa masuk ke akun-akun tersebut.")
            .add(caption("Sandi"), 0).add(pw, 0)
            .action(action) { then(pw.text.toString()) }.cancel().show()
    }

    private fun exportBackup() = askPassword("Ekspor cadangan", "Kosongkan untuk tanpa enkripsi", "Pilih lokasi simpan") { pw ->
        pendingPassword = pw
        @Suppress("DEPRECATION")
        startActivityForResult(
            Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, "prisma-backup.lcb"),
            REQ_EXPORT
        )
    }

    private fun pickImport() {
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_IMPORT)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        val uri = data?.data
        if (res != RESULT_OK || uri == null) return
        when (req) {
            REQ_EXPORT -> runJob("Mengekspor") { progress ->
                val s = contentResolver.openOutputStream(uri, "wt")!!.use { Backup.export(this, it, pendingPassword, progress) }
                "Ekspor selesai" to "${s.profiles} profil · ${s.cookies} cookie · ${s.files} berkas data situs (${mb(s.bytes)}).\n\n" +
                    if (s.cookies == 0 && s.files == 0) "Belum ada data sesi yang tersimpan. Buka dan tutup profil yang sudah login, lalu ekspor lagi."
                    else "Di perangkat baru pilih Impor, lalu “Pulihkan semuanya”."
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
            }
            ui.post {
                if (kind == Backup.Kind.JSON_ONLY) {
                    importMerge(uri, password)
                } else actionSheet(
                    "Impor cadangan",
                    "“Pulihkan semuanya” mengganti seluruh profil di perangkat ini dengan isi cadangan, lengkap dengan sesi login. “Tambahkan” hanya membawa cookie.",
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
        Runtime.getRuntime().exit(0)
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
        private const val REQ_EXPORT = 10
        private const val REQ_IMPORT = 11
    }
}
