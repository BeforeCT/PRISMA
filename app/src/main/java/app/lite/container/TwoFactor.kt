package app.lite.container

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The 2FA codes of one profile: shown, copied with one tap, added and removed.
 *
 * Everything here is the app's own screen. Pages never see a key or a code: nothing is handed to
 * WebView. The sheets cannot be captured in a screenshot or shown in the list of recent apps.
 */
object TwoFactor {
    /** The clock, replaced in tests. */
    @Volatile var now: () -> Long = { System.currentTimeMillis() }

    /** The label of what is put on the clipboard, so that only a code of ours is cleared from it later. */
    const val CLIP = "Kode 2FA"
    private const val CLEAR_MS = 60_000L

    /** How a screen saves and opens files for [show]; the screen owns the system's file picker. */
    interface Files {
        /** Asks where to save [bytes], suggesting [name], and writes them there. */
        fun save(name: String, bytes: ByteArray)
        /** Asks for a file and hands its contents to [got]. */
        fun open(got: (ByteArray) -> Unit)
    }

    private const val EXPORT_NOTE = "Berkas ekspor adalah ZIP bersandi berisi teks nama|kunci, satu baris per kode. " +
        "Bisa dibuka dengan aplikasi arsip seperti ZArchiver memakai sandinya, tanpa Prisma."
    private const val MAX_READ = 8 * 1024 * 1024

    private class Live(val row: TotpRow, val secret: ByteArray, val code: TextView, val left: TextView)

    private fun secure(sheet: Sheet) = sheet.dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

    /** "123 456": easier to read; the copied text has no space. */
    private fun pretty(code: String) = code.chunked((code.length + 1) / 2).joinToString(" ")

    /** Shows the codes of profile [pid], and only of that profile. */
    fun show(a: Activity, pid: Long, files: Files? = null) {
        if (a.isFinishing || a.isDestroyed) return
        val db = Db.get(a)
        val p = a.pal
        val rows = db.totps(pid)
        val sheet = Sheet(
            a, "Kode 2FA",
            if (rows.isEmpty()) "Belum ada kode 2FA di profil ini. Yang disimpan di sini hanya terlihat dari profil ini."
            else "Ketuk untuk menyalin. Tahan untuk mengubah nama atau menghapus."
        )
        secure(sheet)
        val live = ArrayList<Live>()
        for (row in rows) {
            val secret = Totp.secret(row)
            val name = a.text(row.label, Type.Footnote, p.label2, 1)
            val code = a.text("", Type.Title, p.label, 1).apply {
                typeface = Typeface.MONOSPACE
                setPadding(0, a.dp(2), 0, 0)
            }
            val left = a.text("", Type.Footnote, p.label2, 1)
            val item = LinearLayout(a).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = rounded(p.sheetField, a.dpf(12f))
                setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10))
                addView(LinearLayout(a).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(name)
                    addView(code)
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(left)
                contentDescription = "Salin kode ${row.label}"
            }
            if (secret == null) {
                // Sealed by another phone's key, for example after a restore from a backup without a password.
                code.typeface = Typeface.DEFAULT
                code.textSize = Type.Footnote.sp
                code.setTextColor(p.red)
                code.text = "Tidak bisa dibuka di perangkat ini"
                item.setOnClickListener { a.toast("Kunci ini disegel oleh perangkat lain. Hapus, lalu tambahkan lagi dari situsnya.") }
            } else {
                live.add(Live(row, secret, code, left))
                item.setOnClickListener { copy(a, row.label, Totp.code(secret, now(), row.digits, row.period, row.algo)) }
            }
            item.setOnLongClickListener {
                manage(a, sheet, row, files)
                true
            }
            sheet.add(item, 8)
        }
        fun tick() {
            val t = now()
            for (l in live) {
                l.code.text = pretty(Totp.code(l.secret, t, l.row.digits, l.row.period, l.row.algo))
                val s = Totp.left(t, l.row.period)
                l.left.text = "$s dtk"
                l.left.setTextColor(if (s <= 5) p.red else p.label2)
            }
        }
        val main = Handler(Looper.getMainLooper())
        val again = object : Runnable {
            override fun run() {
                if (!sheet.dialog.isShowing) return
                tick()
                main.postDelayed(this, 1000)
            }
        }
        sheet.dialog.setOnDismissListener {
            main.removeCallbacks(again)
            // The keys were only needed while the codes were on screen.
            live.forEach { it.secret.fill(0) }
            live.clear()
        }
        // Keys on their own, in a file any archive app opens. Only where the screen can pick files.
        if (files != null) sheet.add(a.text("Ekspor atau impor", Type.Body, p.tint).apply {
            gravity = Gravity.CENTER
            setPadding(a.dp(4), a.dp(12), a.dp(4), a.dp(4))
            setOnClickListener {
                a.actionSheet("Kode 2FA profil ini", EXPORT_NOTE, listOf(
                    Choice("Ekspor ke berkas") { export(a, pid, files) },
                    Choice("Impor dari berkas") {
                        sheet.dismiss()
                        import(a, pid, files)
                    },
                ))
            }
        }, 0)
        sheet.action("Tambah kode 2FA") { add(a, pid, files) }.cancel("Tutup").show()
        tick()
        main.postDelayed(again, 1000)
    }

    private fun add(a: Activity, pid: Long, files: Files?) {
        val db = Db.get(a)
        val p = a.pal
        val name = a.field("Contoh: GitHub akun utama", "")
        val key = a.field("Kunci atau tautan otpauth://", "").apply {
            // Typed keys are not for the keyboard to learn or suggest. That input type also changes the font; it is put back.
            val face = typeface
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            typeface = face
        }
        val error = a.text("", Type.Footnote, p.red).apply { setPadding(a.dp(4), a.dp(8), a.dp(4), 0) }
        val sheet = Sheet(a, "Tambah kode 2FA")
        secure(sheet)
        sheet.add(a.caption("Nama"), 0).add(name, 0)
            .add(a.caption("Kunci rahasia"), 12).add(key, 0)
            .add(a.text(
                "Saat menyalakan 2FA di sebuah situs, pilih memasukkan kunci secara manual (setup key), lalu tempel kuncinya di sini. " +
                    "Kunci disimpan terenkripsi di perangkat ini dan hanya untuk profil ini.",
                Type.Footnote, p.label2
            ).apply { setPadding(a.dp(4), a.dp(8), a.dp(4), 0); setLineSpacing(a.dpf(2f), 1f) }, 0)
            .add(error, 0)
            .action("Simpan", keepOpen = true) {
                val parsed = try {
                    Totp.parse(key.text.toString(), name.text.toString())
                } catch (e: IllegalArgumentException) {
                    error.text = e.message ?: "Kunci tidak bisa dibaca."
                    return@action
                }
                try {
                    if (db.totps(pid).size >= Totp.MAX_PER_PROFILE) {
                        error.text = "Satu profil paling banyak ${Totp.MAX_PER_PROFILE} kode 2FA."
                        return@action
                    }
                    Totp.add(db, pid, parsed)
                } catch (_: Exception) {
                    // The phone's key store or its storage refused. A key that cannot be sealed is not kept at all.
                    error.text = "Tidak bisa menyimpan dengan aman di perangkat ini. Kunci tidak disimpan."
                    return@action
                } finally {
                    parsed.secret.fill(0)
                }
                key.setText("")
                sheet.dismiss()
                show(a, pid, files)
                a.toast("Kode 2FA disimpan")
            }
            .action("Batal", filled = false, color = p.label2) { show(a, pid, files) }
            .show()
    }

    private fun manage(a: Activity, list: Sheet, row: TotpRow, files: Files?) {
        val db = Db.get(a)
        a.actionSheet(row.label, null, listOf(
            Choice("Ubah nama") {
                val name = a.field("Nama", row.label)
                val sheet = Sheet(a, "Ubah nama")
                sheet.add(name, 0).action("Simpan") {
                    val typed = name.text.toString().replace(Regex("\\p{Cntrl}"), " ").trim().take(Totp.MAX_LABEL)
                    if (typed.isNotEmpty()) db.renameTotp(row.pid, row.id, typed)
                    list.dismiss()
                    show(a, row.pid, files)
                }.cancel().show()
            },
            Choice("Hapus", destructive = true) {
                a.confirm(
                    "Hapus kode 2FA ini?",
                    "Tanpa kunci ini, kode untuk ${row.label} tidak bisa dibuat lagi dari profil ini. Pastikan 2FA akun itu sudah dimatikan, atau kuncinya tersimpan di tempat lain.",
                    "Hapus", destructive = true,
                ) {
                    db.deleteTotp(row.pid, row.id)
                    list.dismiss()
                    show(a, row.pid, files)
                }
            },
        ))
    }

    private fun fileName(s: String) = Downloads.clean(s).replace(Regex("\\s+"), " ").take(60).ifEmpty { "profil" }

    /** Asks for a password. [attempt] returns what is wrong with it, or null when it did its work; the sheet then closes. */
    private fun askPassword(a: Activity, title: String, note: String, action: String, attempt: (String) -> String?) {
        val p = a.pal
        val pw = a.field("Sandi", "").apply {
            val face = typeface
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            typeface = face
        }
        val error = a.text("", Type.Footnote, p.red).apply { setPadding(a.dp(4), a.dp(8), a.dp(4), 0) }
        val sheet = Sheet(a, title)
        secure(sheet)
        sheet.add(pw, 0)
            .add(a.text(note, Type.Footnote, p.label2).apply { setPadding(a.dp(4), a.dp(8), a.dp(4), 0); setLineSpacing(a.dpf(2f), 1f) }, 0)
            .add(error, 0)
            .action(action, keepOpen = true) {
                val problem = attempt(pw.text.toString())
                if (problem != null) error.text = problem else {
                    pw.setText("")
                    sheet.dismiss()
                }
            }.cancel().show()
    }

    private const val PASSWORD_NOTE = "Siapa pun yang punya berkas dan sandinya bisa membuat kode 2FA akun-akun ini, jadi pakai sandi yang panjang dan simpan berkasnya di tempat aman. " +
        "Sandi tidak disimpan di aplikasi; kalau lupa, berkasnya tidak bisa dibuka."

    /** The keys of profile [pid] alone, as a password-protected ZIP with one text file of `name|KEY` lines. */
    private fun export(a: Activity, pid: Long, files: Files) {
        val db = Db.get(a)
        val text = Totp.export(db.totps(pid))
        if (text.isEmpty()) {
            a.toast("Belum ada kode 2FA untuk diekspor")
            return
        }
        val name = fileName(db.profile(pid)?.name ?: "profil")
        askPassword(a, "Ekspor kode 2FA", PASSWORD_NOTE, "Ekspor") { pw ->
            ZipAes.passwordProblem(pw) ?: run {
                files.save("2fa-$name.zip", ZipAes.write(listOf(ZipAes.Entry("$name.txt", text.toByteArray(Charsets.UTF_8))), pw))
                null
            }
        }
    }

    /**
     * The keys of every profile, and nothing else, as one password-protected ZIP: a text file per
     * profile that has keys, named after the profile. [save] is given the suggested file name and the file.
     */
    fun exportAll(a: Activity, save: (String, ByteArray) -> Unit) {
        val db = Db.get(a)
        val entries = ArrayList<Pair<String, String>>()
        val used = HashSet<String>()
        for ((pid, rows) in db.allTotps().groupBy { it.pid }.toSortedMap()) {
            val text = Totp.export(rows)
            if (text.isEmpty()) continue
            var name = fileName(db.profile(pid)?.name ?: "profil $pid")
            if (!used.add(name.lowercase())) {
                name = "$name ($pid)"
                used.add(name.lowercase())
            }
            entries.add(name to text)
        }
        if (entries.isEmpty()) {
            a.notice("Belum ada kode 2FA", "Kode 2FA ditambahkan dari dalam profil: buka profilnya, lalu ketuk ikon kunci di bilah bawah.")
            return
        }
        askPassword(a, "Ekspor kode 2FA", "Kode 2FA dari ${entries.size} profil, tanpa cookie dan data lain. $EXPORT_NOTE Nama profil terlihat di daftar isi ZIP tanpa sandi.\n\n$PASSWORD_NOTE", "Ekspor") { pw ->
            ZipAes.passwordProblem(pw) ?: run {
                save("prisma-2fa.zip", ZipAes.write(entries.map { ZipAes.Entry(it.first + ".txt", it.second.toByteArray(Charsets.UTF_8)) }, pw))
                null
            }
        }
    }

    /** Adds the keys in a file to profile [pid]: a ZIP made by an export, or plain text with `name|KEY` lines. */
    private fun import(a: Activity, pid: Long, files: Files) = files.open { bytes ->
        fun mark(p: Totp.Parsed): String {
            val d = java.security.MessageDigest.getInstance("SHA-256")
            d.update(p.label.toByteArray(Charsets.UTF_8))
            d.update(0.toByte())
            return android.util.Base64.encodeToString(d.digest(p.secret), android.util.Base64.NO_WRAP)
        }
        fun take(text: String) {
            val db = Db.get(a)
            val (good, bad) = Totp.parseLines(text)
            val have = db.totps(pid)
            val known = HashSet<String>()
            for (r in have) Totp.secret(r)?.let { s ->
                known.add(mark(Totp.Parsed(r.label, s, r.digits, r.period, r.algo)))
                s.fill(0)
            }
            var room = Totp.MAX_PER_PROFILE - have.size
            var added = 0
            var same = 0
            var full = 0
            var unsafe = false
            for (p in good) {
                when {
                    !known.add(mark(p)) -> same++
                    room <= 0 -> full++
                    else -> try {
                        Totp.add(db, pid, p)
                        added++
                        room--
                    } catch (_: Exception) {
                        unsafe = true
                    }
                }
                p.secret.fill(0)
            }
            show(a, pid, files)
            val parts = ArrayList<String>()
            parts.add(if (good.isEmpty() && bad == 0) "Berkas ini tidak berisi kode 2FA" else "$added kode ditambahkan")
            if (same > 0) parts.add("$same sudah ada")
            if (bad > 0) parts.add("$bad baris tidak terbaca")
            if (full > 0) parts.add("$full tidak muat (maksimal ${Totp.MAX_PER_PROFILE} per profil)")
            if (unsafe) parts.add("sebagian tidak bisa disimpan dengan aman di perangkat ini")
            a.toast(parts.joinToString(", "))
        }
        fun choose(entries: List<ZipAes.Entry>) {
            val texts = entries.filter { it.data.isNotEmpty() }
            when {
                texts.isEmpty() -> take("")
                texts.size == 1 -> take(String(texts[0].data, Charsets.UTF_8))
                else -> a.actionSheet(
                    "Pilih isi berkas",
                    "Berkas ini berisi kode beberapa profil. Pilih yang mau dimasukkan ke profil ini." + if (texts.size > 40) " Hanya 40 pertama yang ditampilkan." else "",
                    texts.take(40).map { e -> Choice(e.name.removeSuffix(".txt")) { take(String(e.data, Charsets.UTF_8)) } },
                )
            }
        }
        if (!ZipAes.isZip(bytes)) take(String(bytes, Charsets.UTF_8))
        else try {
            choose(ZipAes.read(bytes, ""))
        } catch (_: ZipAes.WrongPassword) {
            askPassword(a, "Impor kode 2FA", "Masukkan sandi berkas ini.", "Buka") { pw ->
                try {
                    choose(ZipAes.read(bytes, pw))
                    null
                } catch (_: ZipAes.WrongPassword) {
                    "Sandi salah."
                } catch (e: IllegalArgumentException) {
                    e.message ?: "Berkas tidak bisa dibaca."
                }
            }
        } catch (e: IllegalArgumentException) {
            show(a, pid, files)
            a.notice("Tidak bisa diimpor", e.message ?: "Berkas tidak bisa dibaca.")
        }
    }

    /** Writes an export to the place the user picked. A file that could not be written whole is removed again. */
    fun write(ctx: Context, uri: android.net.Uri, bytes: ByteArray): Boolean = try {
        (ctx.contentResolver.openOutputStream(uri, "wt") ?: throw java.io.IOException()).use { it.write(bytes) }
        true
    } catch (_: Exception) {
        try {
            android.provider.DocumentsContract.deleteDocument(ctx.contentResolver, uri)
        } catch (_: Exception) {
        }
        false
    }

    /** The contents of the file the user picked, or null when it cannot be read or is far too big to be an export. */
    fun read(ctx: Context, uri: android.net.Uri): ByteArray? = try {
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            var whole = true
            while (whole) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > MAX_READ) whole = false
            }
            if (whole) out.toByteArray() else null
        }
    } catch (_: Exception) {
        null
    }

    private fun copy(a: Activity, label: String, code: String) {
        val board = a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        try {
            // Marked as sensitive, so the system does not show it in its clipboard preview.
            board.setPrimaryClip(secretClip(CLIP, code))
        } catch (_: RuntimeException) {
            a.toast("Tidak bisa menyalin")
            return
        }
        a.toast("Kode $label disalin")
        // A code is of no use after a minute. It is taken off the clipboard again unless something else was copied since.
        Handler(Looper.getMainLooper()).postDelayed({
            try {
                if (board.primaryClipDescription?.label?.toString() == CLIP) {
                    if (Build.VERSION.SDK_INT >= 28) board.clearPrimaryClip() else board.setPrimaryClip(ClipData.newPlainText("", ""))
                }
            } catch (_: RuntimeException) {
                // The clipboard cannot be read from the background; the system clears it on its own later.
            }
        }, CLEAR_MS)
    }
}
