package app.lite.container

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Duration
import java.util.zip.ZipInputStream
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/**
 * 2FA codes: the arithmetic against the published test values, the sealing of keys, the screen,
 * the separation between profiles, and what a backup carries.
 *
 * The phone's key store does not exist here; a key held in memory stands in for it. A second and
 * a third such key stand in for other phones.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TwoFactorTest {
    private lateinit var ctx: Context
    private val phoneA: SecretKey = SecretKeySpec(ByteArray(32) { 1 }, "AES")
    private val phoneB: SecretKey = SecretKeySpec(ByteArray(32) { 2 }, "AES")
    private val phoneC: SecretKey = SecretKeySpec(ByteArray(32) { 3 }, "AES")

    /** The key of the RFC 6238 examples, as bytes and as a site would show it. */
    private val rfc = "12345678901234567890"
    private val rfc32 = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
    private val bank = "ABCDEFGHIJKLMNOPQRSTUVWX"

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        MainActivity.endProcess = {}
        Vault.keys = { phoneA }
        wipe()
    }

    @After
    fun tearDown() {
        TwoFactor.now = { System.currentTimeMillis() }
        wipe()
    }

    private fun wipe() {
        Db.get(ctx).close()
        ctx.deleteDatabase("lite.db")
        Db::class.java.getDeclaredField("inst").apply { isAccessible = true }.set(null, null)
        File(ctx.filesDir, "restore").deleteRecursively()
    }

    private fun idle() = Monkey.idle()
    private fun dialog() = Monkey.dialog()
    private fun sheet(): View = dialog()!!.window!!.decorView
    private fun texts(root: View) = Monkey.texts(root)
    private fun <T : View> all(root: View, type: Class<T>) = Monkey.all(root, type)
    private fun described(root: View, what: String) = all(root, View::class.java).first { it.contentDescription?.toString() == what }

    private fun tap(root: View, label: String) {
        val v = all(root, TextView::class.java).firstOrNull { it.text.toString() == label } ?: error("no '$label' in ${texts(root)}")
        var target: View? = v
        while (target != null && !target.hasOnClickListeners()) target = target.parent as? View
        (target ?: error("'$label' is not clickable")).performClick()
        idle()
    }

    private fun clipboard() = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private fun copied(): String? = clipboard().primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()

    @Test
    fun codesMatchThePublishedTestValues() {
        val sha1 = rfc.toByteArray()
        val sha256 = "12345678901234567890123456789012".toByteArray()
        val sha512 = "1234567890123456789012345678901234567890123456789012345678901234".toByteArray()
        // RFC 6238, appendix B: time in seconds, then the 8-digit code for each kind of key.
        val table = listOf(
            59L to listOf("94287082", "46119246", "90693936"),
            1111111109L to listOf("07081804", "68084774", "25091201"),
            1111111111L to listOf("14050471", "67062674", "99943326"),
            1234567890L to listOf("89005924", "91819424", "93441116"),
            2000000000L to listOf("69279037", "90698825", "38618901"),
            20000000000L to listOf("65353130", "77737706", "47863826"),
        )
        for ((t, want) in table) {
            assertEquals("SHA1 at $t", want[0], Totp.code(sha1, t * 1000, 8, 30, "SHA1"))
            assertEquals("SHA256 at $t", want[1], Totp.code(sha256, t * 1000, 8, 30, "SHA256"))
            assertEquals("SHA512 at $t", want[2], Totp.code(sha512, t * 1000 + 999, 8, 30, "SHA512"))
        }
        // The usual six digits are the last six of those, zeros kept.
        assertEquals("287082", Totp.code(sha1, 59_000))
        assertEquals("081804", Totp.code(sha1, 1111111109_000))
        // A code lasts a whole period and changes exactly at its end.
        assertEquals(Totp.code(sha1, 30_000), Totp.code(sha1, 59_999))
        assertTrue(Totp.code(sha1, 59_999) != Totp.code(sha1, 60_000))
        assertEquals(listOf(30, 1, 30, 16), listOf(0L, 29_999L, 30_000L, 1_700_000_054_000L).map { Totp.left(it, 30) })

        // Keys as sites show them.
        assertArrayEquals("foobar".toByteArray(), Totp.decode32("MZXW6YTBOI======"))
        assertArrayEquals("foobar".toByteArray(), Totp.decode32(" mzxw-6ytb oi "))
        assertArrayEquals(sha1, Totp.decode32(rfc32))
        assertEquals(rfc32, Totp.encode32(sha1))
        for (n in 0..40) ByteArray(n) { (it * 37 + n).toByte() }.let { if (n > 0) assertArrayEquals(it, Totp.decode32(Totp.encode32(it))) }
        assertNull(Totp.decode32("ini bukan kunci 1"))
        assertNull(Totp.decode32("   "))
    }

    @Test
    fun whatTheUserPastesIsChecked() {
        val plain = Totp.parse("  gezd gnbv gy3t qojq gezd gnbv gy3t qojq ", "  GitHub utama ")
        assertEquals("GitHub utama", plain.label)
        assertArrayEquals(rfc.toByteArray(), plain.secret)
        assertEquals(listOf<Any>(6, 30, "SHA1"), listOf<Any>(plain.digits, plain.period, plain.algo))
        val link = Totp.parse("otpauth://totp/Contoh%20Bank:dimas%40surel.id?secret=$rfc32&issuer=Contoh&digits=8&period=60&algorithm=sha256", "")
        assertEquals("Contoh Bank:dimas@surel.id", link.label)
        assertEquals(listOf<Any>(8, 60, "SHA256"), listOf<Any>(link.digits, link.period, link.algo))
        assertEquals("a name the user typed wins over the link's", "Punya saya", Totp.parse("otpauth://totp/X?secret=$rfc32", "Punya saya").label)
        assertEquals("Kode 2FA", Totp.parse(rfc32, "  ").label)
        assertEquals(Totp.MAX_LABEL, Totp.parse(rfc32, "n".repeat(500)).label.length)
        fun refused(input: String, label: String = "x"): String = try {
            Totp.parse(input, label)
            "accepted"
        } catch (e: IllegalArgumentException) {
            e.message.orEmpty()
        }
        assertEquals("Tempel kunci rahasia dari situsnya.", refused("   "))
        assertTrue(refused("kunci saya 123!").startsWith("Kunci berisi karakter yang tidak sah"))
        assertTrue(refused("MZXW6").startsWith("Kunci terlalu pendek"))
        assertEquals("Hanya kode berbasis waktu (TOTP) yang didukung.", refused("otpauth://hotp/X?secret=$rfc32&counter=1"))
        assertEquals("Tempel kunci rahasia dari situsnya.", refused("otpauth://totp/X?issuer=Y"))
        assertEquals("Jumlah digit kode ini tidak didukung.", refused("otpauth://totp/X?secret=$rfc32&digits=12"))
        assertEquals("Masa berlaku kode ini tidak didukung.", refused("otpauth://totp/X?secret=$rfc32&period=0"))
        assertEquals("Jenis kode ini tidak didukung.", refused("otpauth://totp/X?secret=$rfc32&algorithm=MD5"))
    }

    @Test
    fun keysAreSealedForOnePhoneAndOneProfile() {
        val secret = rfc.toByteArray()
        val a = Vault.seal(secret, 7)
        val b = Vault.seal(secret, 7)
        assertFalse("the same key sealed twice looks different", a.contentEquals(b))
        assertArrayEquals(secret, Vault.open(a, 7))
        assertNull("another profile cannot open it", Vault.open(a, 8))
        assertNull("a changed row does not open", Vault.open(a.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }, 7))
        assertNull(Vault.open(ByteArray(5), 7))
        Vault.keys = { phoneB }
        assertNull("another phone cannot open it", Vault.open(a, 7))
        // A phone whose key store does not answer: nothing is stored, and nothing opens.
        Vault.keys = { throw java.security.ProviderException("key store is gone") }
        assertNull(Vault.open(a, 7))
        val db = Db.get(ctx)
        val p = db.insert("P", "")
        try {
            Totp.add(db, p, Totp.parse(rfc32, "x"))
            throw AssertionError("stored without sealing")
        } catch (_: java.security.ProviderException) {
        }
        assertTrue(db.totps(p).isEmpty())
    }

    @Test
    fun eachProfileHasItsOwnCodesOnItsOwnScreen() {
        val db = Db.get(ctx)
        val one = db.insert("Satu", "")
        val two = db.insert("Dua", "")
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle()
        TwoFactor.now = { 59_000L }

        // Nothing yet. The sheet cannot be captured.
        TwoFactor.show(main, one)
        idle()
        assertTrue(texts(sheet()).toString(), texts(sheet()).any { it.startsWith("Belum ada kode 2FA di profil ini.") })
        assertTrue(dialog()!!.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        // Adding: what cannot be a key is refused and nothing is stored.
        tap(sheet(), "Tambah kode 2FA")
        assertTrue("the sheet that takes the key cannot be captured either", dialog()!!.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        var fields = all(sheet(), EditText::class.java)
        fields[0].setText("GitHub")
        fields[1].setText("ini bukan kunci!")
        tap(sheet(), "Simpan")
        assertTrue(texts(sheet()).any { it.startsWith("Kunci berisi karakter yang tidak sah") })
        assertTrue(db.totps(one).isEmpty())
        fields[1].setText("gezd gnbv gy3t qojq gezd gnbv gy3t qojq")
        tap(sheet(), "Simpan")
        // The list is back, with the code for this moment and the seconds it has left.
        assertTrue(texts(sheet()).toString(), texts(sheet()).containsAll(listOf("Kode 2FA", "GitHub", "287 082", "1 dtk")))
        // One tap copies it, without the space, marked as not to be shown in previews.
        described(sheet(), "Salin kode GitHub").performClick()
        idle()
        assertEquals("287082", copied())
        assertTrue(clipboard().primaryClipDescription!!.extras!!.getBoolean("android.content.extra.IS_SENSITIVE"))
        // The code on screen follows the clock.
        TwoFactor.now = { 1111111109_000L }
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertTrue(texts(sheet()).toString(), texts(sheet()).containsAll(listOf("081 804", "1 dtk")))
        // A minute later the code is off the clipboard again.
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(61))
        assertTrue("still on the clipboard: ${copied()}", copied().isNullOrEmpty())
        // Something else copied in the meantime is left alone.
        described(sheet(), "Salin kode GitHub").performClick()
        clipboard().setPrimaryClip(android.content.ClipData.newPlainText("url", "https://contoh.id"))
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(61))
        assertEquals("https://contoh.id", copied())
        dialog()!!.dismiss()
        idle()

        // A second one, from a link; the other profile sees neither.
        TwoFactor.show(main, one)
        tap(sheet(), "Tambah kode 2FA")
        fields = all(sheet(), EditText::class.java)
        fields[1].setText("otpauth://totp/Bank:dimas?secret=$bank&digits=8")
        tap(sheet(), "Simpan")
        assertEquals(listOf("GitHub", "Bank:dimas"), db.totps(one).map { it.label })
        dialog()!!.dismiss()
        idle()
        TwoFactor.show(main, two)
        idle()
        assertTrue(texts(sheet()).any { it.startsWith("Belum ada kode 2FA di profil ini.") })
        assertTrue(texts(sheet()).toString(), texts(sheet()).none { it.contains("GitHub") || it.contains("Bank") || it.contains("081") })
        assertTrue(db.totps(two).isEmpty())
        dialog()!!.dismiss()
        idle()

        // What is on disk: no key, neither as the site showed it nor as bytes.
        db.readableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        val onDisk = listOf("", "-wal", "-journal").map { File(ctx.getDatabasePath("lite.db").path + it) }.filter { it.exists() }
            .joinToString("") { String(it.readBytes(), Charsets.ISO_8859_1) }
        assertTrue(onDisk.contains("GitHub"))
        for (leak in listOf(rfc, rfc32, bank, rfc32.lowercase())) assertFalse("'$leak' is readable in the database file", onDisk.contains(leak))
        // A row moved to the other profile by hand does not open there.
        val row = db.totps(one).first()
        assertNull(Vault.open(row.sealed, two))

        // Sealed by another phone: said so, not shown as a wrong code.
        Vault.keys = { phoneB }
        TwoFactor.show(main, one)
        idle()
        assertEquals(2, texts(sheet()).count { it == "Tidak bisa dibuka di perangkat ini" })
        dialog()!!.dismiss()
        idle()
        Vault.keys = { phoneA }

        // A new name, then removal, both from a long press.
        TwoFactor.show(main, one)
        idle()
        described(sheet(), "Salin kode GitHub").performLongClick()
        idle()
        tap(sheet(), "Ubah nama")
        all(sheet(), EditText::class.java).single().setText("  GitHub kerja ")
        tap(sheet(), "Simpan")
        assertEquals(listOf("GitHub kerja", "Bank:dimas"), db.totps(one).map { it.label })
        assertTrue(texts(sheet()).contains("GitHub kerja"))
        described(sheet(), "Salin kode GitHub kerja").performLongClick()
        idle()
        tap(sheet(), "Hapus")
        assertTrue(texts(sheet()).contains("Hapus kode 2FA ini?"))
        tap(sheet(), "Hapus")
        assertEquals(listOf("Bank:dimas"), db.totps(one).map { it.label })
        dialog()?.dismiss()
        idle()

        // Codes go with their profile when it is deleted, one at a time or many.
        Totp.add(db, two, Totp.parse(rfc32, "Lain"))
        val three = db.insert("Tiga", "")
        Totp.add(db, three, Totp.parse(rfc32, "Tiga"))
        db.delete(one)
        assertEquals(listOf("Lain", "Tiga"), db.allTotps().map { it.label })
        db.deleteMany(listOf(two, three))
        assertTrue(db.allTotps().isEmpty())
    }

    @Test
    fun theBrowserBarOpensTheCodesAndTheMenuKeepsTheProxy() {
        val db = Db.get(ctx)
        val id = db.insert("Toko", "")
        Totp.add(db, id, Totp.parse(rfc32, "GitHub"))
        TwoFactor.now = { 59_000L }
        val browser = Robolectric.buildActivity(BrowserActivity::class.java, Intent(ctx, BrowserActivity::class.java).putExtra("id", id)).setup().get()
        idle()
        val content = Monkey.content(browser)
        assertTrue("the proxy button is still on the bar", all(content, View::class.java).none { it.contentDescription?.toString() == "Proxy" })
        described(content, "Kode 2FA").performClick()
        idle()
        assertTrue(texts(sheet()).toString(), texts(sheet()).containsAll(listOf("Kode 2FA", "GitHub", "287 082")))
        dialog()!!.dismiss()
        idle()
        described(content, "Lainnya").performClick()
        idle()
        assertTrue(texts(sheet()).toString(), texts(sheet()).contains("Proxy: tidak ada"))
        tap(sheet(), "Proxy: tidak ada")
        assertTrue(texts(sheet()).contains("Tanpa proxy"))
        dialog()!!.dismiss()
        idle()

        // The address bar has a button that empties it, there only while an address is being edited.
        val bar = all(content, EditText::class.java).first { it.hint == "Cari atau ketik alamat" }
        fun clear() = all(content, android.widget.ImageView::class.java).filter { it.contentDescription == "Hapus alamat" && it.visibility == View.VISIBLE }
        assertTrue(clear().isEmpty())
        bar.setText("https://ur.io/ip")
        assertTrue("not shown while the address is not being edited", clear().isEmpty())
        bar.requestFocus()
        idle()
        assertTrue(bar.hasFocus())
        clear().single().performClick()
        assertEquals("", bar.text.toString())
        assertTrue(bar.hasFocus())
        assertTrue(clear().isEmpty())
        bar.setText("a")
        assertEquals(1, clear().size)
    }

    private fun export(password: String) = ByteArrayOutputStream().also { Backup.export(ctx, it, password) {} }.toByteArray()
    private fun stream(bytes: ByteArray) = BufferedInputStream(ByteArrayInputStream(bytes))
    private fun restartApp(): Boolean {
        Db.get(ctx).close()
        Db::class.java.getDeclaredField("inst").apply { isAccessible = true }.set(null, null)
        return Backup.applyStaged(ctx)
    }

    /** The codes of every profile at one moment, by profile name. */
    private fun codes(): Map<String, List<String>> {
        val db = Db.get(ctx)
        return db.ids("").associate { id ->
            db.profile(id)!!.name to db.totps(id).map { r -> r.label + "=" + (Totp.secret(r)?.let { Totp.code(it, 59_000, r.digits, r.period, r.algo) } ?: "locked") }
        }
    }

    @Test
    fun codesTravelOnlyInBackupsWithAPassword() {
        var db = Db.get(ctx)
        val a = db.insert("A", "")
        val b = db.insert("B", "")
        db.insert("C", "")
        Totp.add(db, a, Totp.parse(rfc32, "GitHub"))
        Totp.add(db, a, Totp.parse("otpauth://totp/Bank?secret=$bank&digits=8&period=60&algorithm=SHA256", ""))
        Totp.add(db, b, Totp.parse(bank, "Surel"))
        val before = codes()
        assertEquals(listOf("GitHub=287082"), before["A"]!!.take(1))
        assertEquals(mapOf("A" to 2, "B" to 1, "C" to 0), before.mapValues { it.value.size })
        val withPassword = export("sandi panjang")
        val without = export("")

        // Without a password the file carries no key in any form, although it carries the database.
        val entries = HashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(without)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                entries[e.name] = String(zip.readBytes(), Charsets.ISO_8859_1)
            }
        }
        assertTrue(entries.keys.toString(), entries.keys.containsAll(listOf("backup.json", "db/lite.db")))
        assertFalse(entries.containsKey("totp.json"))
        for ((name, body) in entries) for (leak in listOf(rfc, rfc32, bank)) assertFalse("'$leak' is readable in $name", body.contains(leak))
        assertFalse(entries["backup.json"]!!.contains("\"totp\""))
        // With one, nothing is readable without it.
        String(withPassword, Charsets.ISO_8859_1).let { sealed -> for (leak in listOf(rfc, rfc32, bank, "GitHub")) assertFalse(sealed.contains(leak)) }

        // Added to another phone as new profiles: the codes come along, sealed again for that phone.
        wipe()
        Vault.keys = { phoneB }
        assertEquals(3, Backup.importMerge(ctx, stream(withPassword), "sandi panjang") {}.profiles)
        assertEquals(before, codes())
        db = Db.get(ctx)
        assertNotNull(Totp.secret(db.allTotps().first()))
        Vault.keys = { phoneA }
        assertEquals("the old phone's key no longer opens them", "GitHub=locked", codes()["A"]!![0])
        // The file without a password brings the profiles and no codes.
        wipe()
        Vault.keys = { phoneB }
        assertEquals(3, Backup.importMerge(ctx, stream(without), "") {}.profiles)
        assertEquals(mapOf("A" to 0, "B" to 0, "C" to 0), codes().mapValues { it.value.size })

        // A full restore on a third phone.
        wipe()
        Vault.keys = { phoneC }
        Backup.stageRestore(ctx, stream(withPassword), "sandi panjang") {}
        assertTrue(restartApp())
        assertEquals(before, codes())
        assertEquals(3, Db.get(ctx).allTotps().size)
        // The same without a password: the rows come back with the database, but only the phone that sealed them opens them.
        wipe()
        Vault.keys = { phoneC }
        Backup.stageRestore(ctx, stream(without), "") {}
        assertTrue(restartApp())
        assertEquals(listOf("GitHub=locked", "Bank=locked"), codes()["A"])
        wipe()
        Vault.keys = { phoneA }
        Backup.stageRestore(ctx, stream(without), "") {}
        assertTrue(restartApp())
        assertEquals(before, codes())

        // One profile as a file of its own follows the same rule.
        db = Db.get(ctx)
        val first = db.ids("").first { db.profile(it)!!.name == "A" }
        val oneSealed = ByteArrayOutputStream().also { Backup.exportProfile(ctx, first, it, "pw") }.toByteArray()
        val onePlain = ByteArrayOutputStream().also { Backup.exportProfile(ctx, first, it, "") }.toByteArray()
        val unpacked = String(java.util.zip.GZIPInputStream(ByteArrayInputStream(onePlain)).readBytes(), Charsets.ISO_8859_1)
        for (leak in listOf(rfc, rfc32, bank, "\"totp\"")) assertFalse("'$leak' is readable in a profile file without a password", unpacked.contains(leak))
        wipe()
        Vault.keys = { phoneB }
        assertEquals(1, Backup.importMerge(ctx, stream(oneSealed), "pw") {}.profiles)
        assertEquals(mapOf("A" to before["A"]), codes())
        assertEquals(1, Backup.importMerge(ctx, stream(onePlain), "") {}.profiles)
        assertEquals(listOf(2, 0), Db.get(ctx).let { d -> d.ids("").map { d.totps(it).size } }.sortedDescending())
    }

    private class FakeFiles : TwoFactor.Files {
        var saved: Pair<String, ByteArray>? = null
        var toOpen = ByteArray(0)
        override fun save(name: String, bytes: ByteArray) {
            saved = name to bytes.copyOf()
        }
        override fun open(got: (ByteArray) -> Unit) = got(toOpen)
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    @Test
    fun codesAloneGoIntoAZipThatOpensWithItsPassword() {
        // The key derivation against its published test values (RFC 6070).
        assertEquals("0c60c80f961f0e71f3a9b524af6012062fe037a6", hex(ZipAes.pbkdf2("password".toByteArray(), "salt".toByteArray(), 1, 20)))
        assertEquals("ea6c014dc72d6f8ccd1ed92ace1d41f0d8de8957", hex(ZipAes.pbkdf2("password".toByteArray(), "salt".toByteArray(), 2, 20)))
        assertEquals("4b007901b765489abead49d926f721d065a429c1", hex(ZipAes.pbkdf2("password".toByteArray(), "salt".toByteArray(), 4096, 20)))
        assertEquals(
            "3d2eec4fe41c849b80c8d83662c0e44a8b291a964cf2f07038",
            hex(ZipAes.pbkdf2("passwordPASSWORDpassword".toByteArray(), "saltSALTsaltSALTsaltSALTsaltSALTsalt".toByteArray(), 4096, 25)),
        )
        assertEquals("Sandi minimal 8 karakter.", ZipAes.passwordProblem("pendek"))
        assertTrue(ZipAes.passwordProblem("sandi-\u00e9-panjang")!!.startsWith("Pakai huruf"))
        assertNull(ZipAes.passwordProblem("Sandi panjang, 123!"))

        // The lines of the text file.
        assertEquals("GitHub|$rfc32", Totp.line("GitHub", rfc.toByteArray(), 6, 30, "SHA1"))
        val (read, unread) = Totp.parseLines("\uFEFFGitHub|$rfc32\r\n\r\n  Toko | cabang|gezd gnbv gy3t qojq gezd gnbv gy3t qojq \nbukan kunci|!!!\n$bank\nBank|otpauth://totp/x?secret=$bank&digits=8&period=60&algorithm=SHA256\n")
        assertEquals(listOf("GitHub", "Toko | cabang", "Kode 2FA", "Bank"), read.map { it.label })
        assertEquals(1, unread)
        assertArrayEquals(rfc.toByteArray(), read[1].secret)
        assertEquals(listOf<Any>(8, 60, "SHA256"), listOf<Any>(read[3].digits, read[3].period, read[3].algo))

        val db = Db.get(ctx)
        val one = db.insert("Toko: Utama", "")
        val two = db.insert("Dua", "")
        val three = db.insert("Tiga", "")
        Totp.add(db, one, Totp.parse(rfc32, "GitHub"))
        Totp.add(db, one, Totp.parse("otpauth://totp/x?secret=$bank&digits=8&period=60&algorithm=SHA256", "Bank|utama"))
        Totp.add(db, three, Totp.parse(bank, "Surel"))
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle()
        val files = FakeFiles()
        val password = "sandi panjang 1"
        fun codesOf(pid: Long) = db.totps(pid).map { r -> r.label + "=" + Totp.code(Totp.secret(r)!!, 59_000, r.digits, r.period, r.algo) }

        // Without a way to pick files the sheet does not offer it.
        TwoFactor.show(main, one)
        idle()
        assertTrue(texts(sheet()).none { it == "Ekspor atau impor" })
        dialog()!!.dismiss()

        // Export of one profile: a weak password is refused and nothing is written.
        TwoFactor.show(main, one, files)
        idle()
        tap(sheet(), "Ekspor atau impor")
        tap(sheet(), "Ekspor ke berkas")
        assertTrue("the sheet that takes the password cannot be captured", dialog()!!.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        all(sheet(), EditText::class.java).single().setText("pendek")
        tap(sheet(), "Ekspor")
        assertTrue(texts(sheet()).contains("Sandi minimal 8 karakter."))
        assertNull(files.saved)
        all(sheet(), EditText::class.java).single().setText(password)
        tap(sheet(), "Ekspor")
        val (name, zip) = files.saved!!
        assertEquals("2fa-Toko_ Utama.zip", name)
        // What is in it: one text file, name|key per line, readable with the password and nothing else.
        val want = "GitHub|$rfc32\nBank|utama|otpauth://totp/Bank%7Cutama?secret=$bank&digits=8&period=60&algorithm=SHA256\n"
        val entries = ZipAes.read(zip, password)
        assertEquals(listOf("Toko_ Utama.txt"), entries.map { it.name })
        assertEquals(want, String(entries[0].data))
        val raw = String(zip, Charsets.ISO_8859_1)
        for (leak in listOf(rfc32, bank, "GitHub", "otpauth")) assertFalse("'$leak' is readable without the password", raw.contains(leak))
        assertFalse("two exports of the same keys look the same", zip.contentEquals(ZipAes.write(listOf(ZipAes.Entry("Toko_ Utama.txt", want.toByteArray())), password)))
        try {
            ZipAes.read(zip, "sandi panjang 2")
            throw AssertionError("opened with a wrong password")
        } catch (_: ZipAes.WrongPassword) {
        }
        // A file changed on the way does not open as if nothing happened.
        try {
            ZipAes.read(zip.copyOf().also { it[80] = (it[80] + 1).toByte() }, password)
            throw AssertionError("a changed file was accepted")
        } catch (_: ZipAes.WrongPassword) {
        }
        for (cut in listOf(0, 10, 21, zip.size / 2, zip.size - 1)) try {
            ZipAes.read(zip.copyOf(cut), password)
            throw AssertionError("a file cut at $cut was accepted")
        } catch (_: IllegalArgumentException) {
        }
        // Files made by 7-Zip itself with a password, one stored and one compressed, are read the same way.
        val stored = "UEsDBDMAAQBjAOC1k10AAAAAZgAAAEoAAAAKAAsAYnVhdGFuLnR4dAGZBwACAEFFAwAAyOH4sMTD1iAqQ6r6kGMhTEopAyo10TUGkyCIJLWewZRsD6iLa4Orbs/sDlVq3ypM9yN7zbS6J6Hgy+bhJ4oKEdjuFfwndnHkV8D7OvGa4bqFSx8R6kZ2drfgwkjUyM/l008URD9jUEsBAj8DMwABAGMA4LWTXQAAAABmAAAASgAAAAoALwAAAAAAAAAggLaBAAAAAGJ1YXRhbi50eHQKACAAAAAAAAEAGAAAyqPbCpDdAQAAAAAAAAAAAAAAAAAAAAABmQcAAgBBRQMAAFBLBQYAAAAAAQABAGcAAACZAAAAAAA="
        val packed = "UEsDBDMAAQBjAOa1k10AAAAAXwAAAOMBAAAJAAsAcmFwYXQudHh0AZkHAAIAQUUDCAD8eFsJ9FDqE1TZCeer3rDWv+YoUYDRLpd0yrTAnAlI5QNE4UA/XipwKHnSuE9q01qiUe1t3O4s1lum12Uh1RWHokbxYXIOasOCCCLDEeY+MU+uvu5976nfWSdILc2Mj1BLAQI/AzMAAQBjAOa1k10AAAAAXwAAAOMBAAAJAC8AAAAAAAAAIIC2gQAAAAByYXBhdC50eHQKACAAAAAAAAEAGACAQTLiCpDdAQAAAAAAAAAAAAAAAAAAAAABmQcAAgBBRQMIAFBLBQYAAAAAAQABAGYAAACRAAAAAAA="
        ZipAes.read(android.util.Base64.decode(stored, android.util.Base64.DEFAULT), "sandi dari 7zip").single().let {
            assertEquals("buatan.txt", it.name)
            assertEquals("Dari 7zip|$rfc32\nKedua|$bank\n", String(it.data))
        }
        ZipAes.read(android.util.Base64.decode(packed, android.util.Base64.DEFAULT), "sandi dari 7zip").single().let {
            assertEquals((1..12).joinToString("") { n -> "Akun $n|$rfc32\n" }, String(it.data))
            assertEquals(12, Totp.parseLines(String(it.data)).first.size)
        }
        try {
            ZipAes.read(android.util.Base64.decode(packed, android.util.Base64.DEFAULT), "sandi dari 7zap")
            throw AssertionError("opened with a wrong password")
        } catch (_: ZipAes.WrongPassword) {
        }
        // The same file for tools/zip_check.sh, which opens it with a real archive program.
        File("build/2fa").apply { mkdirs() }.let { dir ->
            File(dir, "contoh.zip").writeBytes(zip)
            File(dir, "contoh.txt").writeText(want)
            File(dir, "sandi.txt").writeText(password)
        }

        // Import into another profile: the password is asked for, and a wrong one adds nothing.
        files.toOpen = zip
        TwoFactor.show(main, two, files)
        idle()
        tap(sheet(), "Ekspor atau impor")
        tap(sheet(), "Impor dari berkas")
        all(sheet(), EditText::class.java).single().setText("sandi yang salah")
        tap(sheet(), "Buka")
        assertTrue(texts(sheet()).contains("Sandi salah."))
        assertTrue(db.totps(two).isEmpty())
        all(sheet(), EditText::class.java).single().setText(password)
        tap(sheet(), "Buka")
        assertEquals(codesOf(one), codesOf(two))
        assertEquals(listOf("GitHub=287082"), codesOf(two).take(1))
        assertTrue(texts(sheet()).toString(), texts(sheet()).containsAll(listOf("Kode 2FA", "GitHub", "Bank|utama")))
        // The same file again adds nothing twice.
        tap(sheet(), "Ekspor atau impor")
        tap(sheet(), "Impor dari berkas")
        all(sheet(), EditText::class.java).single().setText(password)
        tap(sheet(), "Buka")
        assertEquals(2, db.totps(two).size)
        // A plain text file with the same lines, as someone might write by hand.
        files.toOpen = "Surel baru|$rfc32\n\nrusak|!!!\nGitHub|$rfc32\n".toByteArray()
        tap(sheet(), "Ekspor atau impor")
        tap(sheet(), "Impor dari berkas")
        assertEquals(listOf("GitHub", "Bank|utama", "Surel baru"), db.totps(two).map { it.label })
        // Something that is not an export at all.
        files.toOpen = byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4) + ByteArray(40)
        tap(sheet(), "Ekspor atau impor")
        tap(sheet(), "Impor dari berkas")
        assertTrue(texts(sheet()).toString(), texts(sheet()).contains("Tidak bisa diimpor"))
        assertEquals(3, db.totps(two).size)
        dialog()!!.dismiss()
        idle()

        // Every profile's codes in one file, from Pengaturan: a text file per profile, nothing else.
        db.deleteTotp(two, db.totps(two).last().id)
        tap(Monkey.content(main), "Pengaturan")
        assertTrue(texts(sheet()).contains("Ekspor kode 2FA"))
        dialog()!!.dismiss()
        var whole: Pair<String, ByteArray>? = null
        TwoFactor.exportAll(main) { n, b -> whole = n to b }
        idle()
        assertTrue(texts(sheet()).toString(), texts(sheet()).any { it.startsWith("Kode 2FA dari 3 profil, tanpa cookie dan data lain.") })
        all(sheet(), EditText::class.java).single().setText(password)
        tap(sheet(), "Ekspor")
        assertEquals("prisma-2fa.zip", whole!!.first)
        val everything = ZipAes.read(whole!!.second, password)
        assertEquals(listOf("Toko_ Utama.txt", "Dua.txt", "Tiga.txt"), everything.map { it.name })
        assertEquals(want, String(everything[0].data))
        assertEquals("Surel|$bank\n", String(everything[2].data))
        File("build/2fa/semua.zip").writeBytes(whole!!.second)
        // Picking one profile's part of that file while importing.
        val four = db.insert("Empat", "")
        files.toOpen = whole!!.second
        TwoFactor.show(main, four, files)
        idle()
        tap(sheet(), "Ekspor atau impor")
        tap(sheet(), "Impor dari berkas")
        all(sheet(), EditText::class.java).single().setText(password)
        tap(sheet(), "Buka")
        assertTrue(texts(sheet()).toString(), texts(sheet()).containsAll(listOf("Pilih isi berkas", "Toko_ Utama", "Dua", "Tiga")))
        tap(sheet(), "Tiga")
        assertEquals(codesOf(three), codesOf(four))
        // Nothing to export yet says so instead of asking for a password.
        db.allTotps().forEach { db.deleteTotp(it.pid, it.id) }
        dialog()?.dismiss()
        TwoFactor.exportAll(main) { _, _ -> throw AssertionError("wrote an empty export") }
        idle()
        assertTrue(texts(sheet()).contains("Belum ada kode 2FA"))
    }

    @Test
    fun aDatabaseFromBeforeCodesIsUpgraded() {
        val db = Db.get(ctx)
        val id = db.insert("Lama", "")
        val sql = db.writableDatabase
        sql.execSQL("DROP TABLE totp")
        db.onUpgrade(sql, 10, Db.VERSION)
        assertEquals(11, Db.VERSION)
        assertTrue(db.totps(id).isEmpty())
        Totp.add(db, id, Totp.parse(rfc32, "Baru"))
        assertEquals("287082", Totp.code(Totp.secret(db.totps(id).single())!!, 59_000))
    }
}
