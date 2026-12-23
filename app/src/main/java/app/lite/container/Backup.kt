package app.lite.container

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Whole-app backup for moving to another device.
 *
 * The file is a ZIP with three parts:
 * - `backup.json`: every profile with its proxy, user agent, start page,
 *   bookmarks and cookies, plus the shared bookmarks
 *   (`{"format":"prisma-backup","version":2,"bookmarks":[...],"profiles":[...]}`).
 * - `db/lite.db`: the app database.
 * - `webview/...`: the WebView data of every profile as stored on disk:
 *   cookies, localStorage, IndexedDB. Caches are left out.
 *
 * Two ways to import:
 * - **Full restore** ([stageRestore] + [applyStaged]) replaces this device's
 *   data with the backup, files included, so sessions that live outside
 *   cookies come along too. The files are unpacked to a staging folder and
 *   swapped in at the next process start, before WebView opens anything.
 * - **Merge** ([importMerge]) appends the profiles from `backup.json`;
 *   only cookies travel, and they are written into a WebView profile the first
 *   time that profile is opened.
 *
 * One profile can also travel on its own ([exportProfile]): a gzip of the same
 * JSON with a single profile in it, which [importMerge] adds like any other.
 * It carries what `backup.json` carries: settings, cookies, bookmarks, open
 * tabs and the fingerprint number, not the site data files.
 *
 * With a password the ZIP is wrapped as `LCB3 | salt(16) | nonce(8) | frames`
 * (`LCB2`, read but no longer written, is the same with a faster and so weaker key derivation),
 * each frame AES-256-GCM encrypted on its own so large backups stream in
 * constant memory. Version 0.1 files (`gzip` JSON, optionally `LCB1`) can
 * still be merged.
 */
object Backup {
    private val MAGIC1 = "LCB1".toByteArray()
    private val MAGIC2 = "LCB2".toByteArray()
    private val MAGIC3 = "LCB3".toByteArray()
    /** Rounds of key derivation: what a guess at the password costs. */
    private const val ROUNDS = 600_000
    private const val ROUNDS_OLD = 120_000
    /** Writes the format of 0.13 and earlier. Only for checking that such files are still read. */
    internal var writeOldFormat = false
    /** Most text unpacked from a profile list, most bytes of a file in the one-piece format of 0.1, most profiles in one file. */
    private const val MAX_JSON = 1L shl 30
    private const val MAX_ONE_PIECE = 64 * 1024 * 1024
    private const val MAX_PROFILES = Bulk.MAX * 4
    /** Space left free on the device by a restore. */
    private const val RESERVE = 200L * 1024 * 1024
    private const val MAX_FILES = 500_000
    private const val TOO_BIG = "File cadangan terlalu besar."
    /** The most a backup's list of 2FA keys may take. */
    private const val MAX_CODES = 8L * 1024 * 1024
    private const val BAD_DB = "Basis data di dalam cadangan rusak atau bukan buatan Prisma."

    /** Stops reading a file made to unpack without end. */
    private class Capped(input: InputStream, private var left: Long, private val message: String = TOO_BIG) : java.io.FilterInputStream(input) {
        private fun took(n: Int): Int {
            if (n > 0) {
                left -= n
                if (left < 0) throw IllegalArgumentException(message)
            }
            return n
        }

        override fun read(): Int = super.read().also { if (it >= 0) took(1) }

        override fun read(b: ByteArray, off: Int, len: Int): Int = took(super.read(b, off, len))
    }

    /**
     * A proxy as written in someone's file, in the form the app stores. Text that means "no proxy"
     * ("direct", "none") becomes no proxy, so the profile is shown as what it is. Text that is not a
     * proxy at all is kept for the owner to see and fix; such a profile does not open.
     */
    internal fun importedProxy(raw: String): String {
        if (raw.isBlank()) return ""
        val canon = Native.normalize(raw)
        return if (canon.startsWith("ERR ")) raw else canon
    }
    private const val FORMAT = "prisma-backup"
    /** Backups written before the app was renamed carry the old format name and are still read. */
    private val FORMATS = setOf(FORMAT, "litecontainer-backup")
    private const val FRAME = 64 * 1024
    private const val STAGING = "restore"
    private const val READY = "READY"

    /** Thrown for a wrong password and for an encrypted file that was altered or cut off. */
    class WrongPassword : IOException("wrong password or damaged file")

    /** Thrown by [export] when its caller asked it to stop. What was written so far is not a backup. */
    class Interrupted : IOException("backup interrupted")

    /** Deepest nesting read from a backup's JSON. Real backups use four levels. */
    private const val MAX_DEPTH = 32
    /** Most open tabs taken from one profile in a backup. */
    private const val MAX_TABS = 100
    private const val COLUMNS = "_id, name, proxy, ua, home, proxy_on, desktop, tz_on, tz, fp_on, fp_seed, last_used, grp, ua_rand"

    class Summary(val profiles: Int, val cookies: Int, val files: Int, val bytes: Long)

    enum class Kind { JSON_ONLY, FULL }

    private fun key(password: String, salt: ByteArray, rounds: Int = ROUNDS_OLD): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, rounds, 256)
        return SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, "AES")
    }

    private fun frameCipher(mode: Int, key: SecretKeySpec, nonce: ByteArray, counter: Int, last: Boolean): Cipher {
        val iv = ByteArray(12)
        System.arraycopy(nonce, 0, iv, 0, 8)
        iv[8] = (counter ushr 24).toByte(); iv[9] = (counter ushr 16).toByte(); iv[10] = (counter ushr 8).toByte(); iv[11] = counter.toByte()
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, key, GCMParameterSpec(128, iv))
            // The last-frame flag is authenticated, so a truncated file cannot pass as complete.
            updateAAD(byteArrayOf(if (last) 1 else 0))
        }
    }

    /** Encrypts in independent frames: `[flag:1][length:4][ciphertext+tag]`. */
    private class FrameOut(private val out: OutputStream, private val key: SecretKeySpec, private val nonce: ByteArray) : OutputStream() {
        private val buf = ByteArray(FRAME)
        private var n = 0
        private var counter = 0
        private var closed = false

        private fun emit(last: Boolean) {
            val ct = frameCipher(Cipher.ENCRYPT_MODE, key, nonce, counter++, last).doFinal(buf, 0, n)
            out.write(if (last) 1 else 0)
            out.write(byteArrayOf((ct.size ushr 24).toByte(), (ct.size ushr 16).toByte(), (ct.size ushr 8).toByte(), ct.size.toByte()))
            out.write(ct)
            n = 0
        }

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            var o = off
            var left = len
            while (left > 0) {
                if (n == FRAME) emit(false)
                val k = minOf(left, FRAME - n)
                System.arraycopy(b, o, buf, n, k)
                n += k; o += k; left -= k
            }
        }

        override fun close() {
            if (closed) return
            closed = true
            emit(true)
            out.close()
        }
    }

    private class FrameIn(private val input: InputStream, private val key: SecretKeySpec, private val nonce: ByteArray) : InputStream() {
        private var plain = ByteArray(0)
        private var pos = 0
        private var counter = 0
        private var done = false

        private fun readFully(b: ByteArray): Boolean {
            var off = 0
            while (off < b.size) {
                val k = input.read(b, off, b.size - off)
                if (k < 0) return false
                off += k
            }
            return true
        }

        private fun fill(): Boolean {
            while (pos >= plain.size) {
                if (done) return false
                val head = ByteArray(5)
                // A file that ends before its last frame is damaged, not complete.
                if (!readFully(head)) throw WrongPassword()
                val len = (head[1].toInt() and 0xFF shl 24) or (head[2].toInt() and 0xFF shl 16) or (head[3].toInt() and 0xFF shl 8) or (head[4].toInt() and 0xFF)
                if (head[0].toInt() !in 0..1 || len < 16 || len > FRAME + 16) throw WrongPassword()
                val ct = ByteArray(len)
                if (!readFully(ct)) throw WrongPassword()
                val last = head[0].toInt() == 1
                plain = try {
                    frameCipher(Cipher.DECRYPT_MODE, key, nonce, counter++, last).doFinal(ct)
                } catch (_: GeneralSecurityException) {
                    throw WrongPassword()
                }
                pos = 0
                done = last
            }
            return true
        }

        override fun read(): Int = if (fill()) plain[pos++].toInt() and 0xFF else -1

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (!fill()) return -1
            val k = minOf(len, plain.size - pos)
            System.arraycopy(plain, pos, b, off, k)
            pos += k
            return k
        }

        override fun close() = input.close()
    }

    private fun readHead(input: InputStream, n: Int): ByteArray {
        val head = ByteArray(n)
        var off = 0
        while (off < n) {
            val k = input.read(head, off, n - off)
            if (k <= 0) throw WrongPassword()
            off += k
        }
        return head
    }

    private fun magic(input: BufferedInputStream): ByteArray {
        input.mark(8)
        val head = ByteArray(4)
        val got = input.read(head)
        input.reset()
        return if (got == 4) head else ByteArray(0)
    }

    fun isEncrypted(input: BufferedInputStream): Boolean = magic(input).let { it.contentEquals(MAGIC1) || it.contentEquals(MAGIC2) || it.contentEquals(MAGIC3) }

    /** Decrypts if needed and tells which kind of backup follows. */
    private fun open(input: BufferedInputStream, password: String): Pair<Kind, BufferedInputStream> {
        val m = magic(input)
        val plain: InputStream = when {
            m.contentEquals(MAGIC2) || m.contentEquals(MAGIC3) -> {
                val head = readHead(input, 28)
                FrameIn(input, key(password, head.copyOfRange(4, 20), if (m.contentEquals(MAGIC3)) ROUNDS else ROUNDS_OLD), head.copyOfRange(20, 28))
            }
            m.contentEquals(MAGIC1) -> {
                val head = readHead(input, 32)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key(password, head.copyOfRange(4, 20)), GCMParameterSpec(128, head.copyOfRange(20, 32)))
                // This format is decrypted in one piece, all of it held in memory. Its files were
                // cookie lists of a few megabytes; a huge one is not a backup.
                val body = java.io.ByteArrayOutputStream()
                val piece = ByteArray(64 * 1024)
                while (true) {
                    val k = input.read(piece)
                    if (k < 0) break
                    require(body.size() + k <= MAX_ONE_PIECE) { TOO_BIG }
                    body.write(piece, 0, k)
                }
                CipherInputStream(java.io.ByteArrayInputStream(body.toByteArray()), cipher)
            }
            else -> input
        }
        val buffered = BufferedInputStream(plain)
        buffered.mark(4)
        val sig = ByteArray(2)
        val got = try {
            buffered.read(sig)
        } catch (e: IOException) {
            // The old single-shot GCM stream reports a bad password as a plain IOException.
            if (plain !== input) throw WrongPassword() else throw e
        }
        buffered.reset()
        val kind = when {
            got == 2 && sig[0] == 'P'.code.toByte() && sig[1] == 'K'.code.toByte() -> Kind.FULL
            got == 2 && sig[0] == 0x1f.toByte() && sig[1] == 0x8b.toByte() -> Kind.JSON_ONLY
            plain !== input && m.contentEquals(MAGIC1) -> throw WrongPassword()
            else -> throw IllegalArgumentException("Bukan file cadangan Prisma.")
        }
        return kind to buffered
    }

    /** Which kind of backup the file is. Needs the password for encrypted files. */
    fun kind(input: BufferedInputStream, password: String): Kind = open(input, password).first

    // WebView's own caches: large, rebuilt on demand, and useless on another device.
    private val SKIP_DIRS = setOf(
        "cache", "code cache", "gpucache", "grshadercache", "shadercache", "dawncache", "dawngraphitecache", "dawnwebgpucache",
        "graphitedawncache", "cachestorage", "scriptcache", "component_crx_cache", "crashpad", "browsermetrics", "optimization_guide_model_store",
    )
    private val SKIP_FILES = setOf("lock", "singletonlock", "webview_data.lock", "browsermetrics-spare.pma")

    private fun webDir(ctx: Context): File = ctx.getDir("webview", Context.MODE_PRIVATE)

    private fun walk(dir: File, prefix: String, visit: (File, String) -> Unit) {
        val children = dir.listFiles() ?: return
        for (f in children.sortedBy { it.name }) {
            val lower = f.name.lowercase()
            if (f.isDirectory) {
                if (lower !in SKIP_DIRS) walk(f, "$prefix${f.name}/", visit)
            } else if (f.isFile && lower !in SKIP_FILES && !lower.endsWith(".tmp")) {
                visit(f, prefix + f.name)
            }
        }
    }

    private fun copy(from: InputStream, to: OutputStream): Long {
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val k = from.read(buf)
            if (k < 0) return total
            to.write(buf, 0, k)
            total += k
        }
    }

    /** Wraps [out] in the encryption layer when there is a password. */
    private fun sealed(out: OutputStream, password: String): OutputStream {
        val stream = BufferedOutputStream(out)
        if (password.isEmpty()) return stream
        val rnd = SecureRandom()
        val salt = ByteArray(16).also { rnd.nextBytes(it) }
        val nonce = ByteArray(8).also { rnd.nextBytes(it) }
        val old = writeOldFormat
        stream.write(if (old) MAGIC2 else MAGIC3)
        stream.write(salt)
        stream.write(nonce)
        return BufferedOutputStream(FrameOut(stream, key(password, salt, if (old) ROUNDS_OLD else ROUNDS), nonce), FRAME)
    }

    private fun marks(db: Db, pid: Long) = JSONArray().apply {
        db.ownBookmarks(pid).forEach { put(JSONObject().put("title", it.title).put("url", it.url)) }
    }

    /** One profile as it is written into `backup.json`, from a row of [COLUMNS]. */
    /**
     * The 2FA keys in [rows] as they are written into a backup. This is the one place where a key
     * leaves its seal, and it is only called for a backup that is encrypted with a password.
     * A key this phone cannot open is left out.
     */
    private fun codes(rows: List<TotpRow>, withProfile: Boolean) = JSONArray().apply {
        for (r in rows) {
            val secret = Totp.secret(r) ?: continue
            val o = JSONObject()
            if (withProfile) o.put("profile", r.pid)
            put(o.put("label", r.label).put("secret", Totp.encode32(secret)).put("digits", r.digits).put("period", r.period).put("algo", r.algo))
            secret.fill(0)
        }
    }

    /** One 2FA key from a backup, checked like one the user typed. Null when it is not usable. */
    private fun code(o: JSONObject): Totp.Parsed? = try {
        Totp.parse(o.optString("secret"), o.optString("label"), o.optInt("digits", 6), o.optInt("period", 30), o.optString("algo", "SHA1"))
    } catch (_: IllegalArgumentException) {
        null
    }

    /** Gives profile [pid] the 2FA keys a backup carries for it, sealed for this phone. */
    private fun addCodes(db: Db, pid: Long, list: JSONArray?) {
        if (list == null) return
        for (i in 0 until minOf(list.length(), Totp.MAX_PER_PROFILE)) {
            val parsed = code(list.optJSONObject(i) ?: continue) ?: continue
            try {
                Totp.add(db, pid, parsed)
            } catch (_: Exception) {
                // This phone cannot seal keys. The profile still arrives; a key is never stored unsealed.
            } finally {
                parsed.secret.fill(0)
            }
        }
    }

    /**
     * Settles the 2FA keys of a database that is about to become the app's. The rows in it were
     * sealed by the phone the backup was made on. When the backup carries the keys (it had a
     * password), the rows are replaced by those keys sealed for this phone. When it does not, the
     * rows are left as they are: they open if this is the phone that sealed them, and are shown
     * as locked otherwise. A failure here never stops the restore.
     */
    private fun settleCodes(file: File, json: ByteArray?) {
        if (json == null) return
        try {
            android.database.sqlite.SQLiteDatabase.openDatabase(file.path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use { d ->
                val list = JSONArray(String(json, Charsets.UTF_8))
                d.beginTransaction()
                try {
                    Db.TOTP_SCHEMA.forEach { d.execSQL(it) }
                    d.execSQL("DELETE FROM totp")
                    for (i in 0 until minOf(list.length(), MAX_PROFILES * 4)) {
                        val o = list.optJSONObject(i) ?: continue
                        val pid = o.optLong("profile")
                        val parsed = code(o) ?: continue
                        try {
                            if (pid > 0) d.insertOrThrow("totp", null, android.content.ContentValues().apply {
                                put("pid", pid)
                                put("label", parsed.label)
                                put("sealed", Vault.seal(parsed.secret, pid))
                                put("digits", parsed.digits)
                                put("period", parsed.period)
                                put("algo", parsed.algo)
                            })
                        } finally {
                            parsed.secret.fill(0)
                        }
                    }
                    d.setTransactionSuccessful()
                } finally {
                    d.endTransaction()
                }
                // Whatever way this connection kept its changes, they are in the one file before it closes.
                d.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
            }
        } catch (_: Exception) {
            // The keys could not be sealed here, or the list is damaged: the rows stay as the backup had them.
        }
        for (part in listOf("-wal", "-shm")) File(file.path + part).delete()
    }

    private fun profileJson(db: Db, c: android.database.Cursor, secrets: Boolean): JSONObject {
        val id = c.getLong(0)
        val o = JSONObject()
        o.put("name", c.getString(1))
        o.put("proxy", c.getString(2))
        o.put("ua", c.getString(3))
        o.put("home", c.getString(4))
        o.put("proxyOn", c.getInt(5) != 0)
        o.put("desktop", c.getInt(6) != 0)
        o.put("tzOn", c.getInt(7) != 0)
        o.put("tz", c.getString(8))
        o.put("fpOn", c.getInt(9) != 0)
        o.put("fpSeed", c.getLong(10).toString())
        o.put("lastUsed", c.getLong(11))
        o.put("uaRandom", c.getInt(13) != 0)
        db.group(c.getLong(12))?.let { o.put("group", it.name).put("groupColor", it.color) }
        o.put("bookmarks", marks(db, id))
        val (tabs, active) = db.tabs(id)
        if (tabs.isNotEmpty()) o.put("tabs", JSONArray().apply {
            tabs.forEachIndexed { i, t -> put(JSONObject().put("url", t.url).put("title", t.title).put("desktop", t.desktop).put("active", i == active)) }
        })
        o.put("cookies", try {
            JSONArray(db.jar(id)?.first ?: "[]")
        } catch (_: org.json.JSONException) {
            // A stored jar that cannot be read must not stand in the way of backing up everything else.
            JSONArray()
        })
        if (secrets) codes(db.totps(id), false).takeIf { it.length() > 0 }?.let { o.put("totp", it) }
        return o
    }

    /**
     * Writes one profile as a file of its own: settings, cookies, bookmarks, open tabs and its
     * fingerprint number. Importing the file adds the profile to whatever is on that device.
     */
    fun exportProfile(ctx: Context, id: Long, out: OutputStream, password: String): Summary {
        val db = Db.get(ctx)
        val o = db.readableDatabase.rawQuery("SELECT $COLUMNS FROM profiles WHERE _id = ?", arrayOf(id.toString())).use { c ->
            require(c.moveToFirst()) { "Profil ini sudah tidak ada." }
            profileJson(db, c, password.isNotEmpty())
        }
        GZIPOutputStream(sealed(out, password)).use { gz ->
            val w = gz.writer(Charsets.UTF_8)
            w.write("{\"format\":\"$FORMAT\",\"version\":2,\"exported\":${System.currentTimeMillis()},\"single\":true,\"profiles\":[")
            w.write(o.toString())
            w.write("]}")
            w.flush()
        }
        return Summary(1, o.getJSONArray("cookies").length(), 0, 0)
    }

    /**
     * Copies the database file into [zip] as one consistent whole.
     *
     * Other threads may be writing (a scheduled backup runs while the app is in use), and a
     * file copied in the middle of that is a damaged database. The copy is taken while this
     * thread holds the write lock and the write-ahead log is empty: nothing can commit, so
     * nothing can move pages into the file while it is read, and nothing is missing from it.
     */
    private fun copyDatabase(ctx: Context, db: Db, zip: OutputStream) {
        val sql = db.writableDatabase
        val file = ctx.getDatabasePath("lite.db")
        val wal = File(file.path + "-wal")
        var tries = 0
        while (true) {
            // Fold the write-ahead log into the main file so one file holds the whole database.
            sql.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
            sql.beginTransaction()
            try {
                // Something committed between the two steps, or a reader kept the log alive: go round again.
                // After a few rounds the copy is taken anyway; nothing can change it while the lock is held.
                if (wal.length() == 0L || ++tries >= 8) {
                    FileInputStream(file).use { copy(it, zip) }
                    return
                }
            } finally {
                sql.endTransaction()
            }
        }
    }

    /** Writes the backup. Close every profile first so WebView has written its data to disk. */
    fun export(ctx: Context, out: OutputStream, password: String, progress: (String) -> Unit): Summary = export(ctx, out, password, { false }, progress)

    /**
     * Writes the backup, stopping with [Interrupted] as soon as [abort] says yes. It is asked
     * between profiles and between files.
     */
    fun export(ctx: Context, out: OutputStream, password: String, abort: () -> Boolean, progress: (String) -> Unit): Summary {
        val db = Db.get(ctx)
        val stream = sealed(out, password)
        var profiles = 0
        var cookies = 0
        var files = 0
        var bytes = 0L
        ZipOutputStream(stream).use { zip ->
            zip.putNextEntry(ZipEntry("backup.json"))
            val w = zip.writer(Charsets.UTF_8)
            w.write("{\"format\":\"$FORMAT\",\"version\":2,\"exported\":${System.currentTimeMillis()},\"bookmarks\":${marks(db, 0)},\"profiles\":[")
            // The list is fixed first and each profile is then read on its own, so profiles made or
            // removed while the backup runs cannot make another one appear twice or not at all.
            val ids = db.readableDatabase.rawQuery("SELECT _id FROM profiles ORDER BY _id", null).use { c ->
                LongArray(c.count).also { a -> var i = 0; while (c.moveToNext()) a[i++] = c.getLong(0) }
            }
            for (id in ids) {
                if (abort()) throw Interrupted()
                val o = db.readableDatabase.rawQuery("SELECT $COLUMNS FROM profiles WHERE _id = ?", arrayOf(id.toString())).use { c ->
                    if (c.moveToFirst()) profileJson(db, c, password.isNotEmpty()) else null
                } ?: continue
                if (profiles > 0) w.write(",")
                w.write(o.toString())
                profiles++
                cookies += o.getJSONArray("cookies").length()
                if (profiles % 25 == 0) progress("$profiles profil")
            }
            w.write("]}")
            w.flush()
            zip.closeEntry()

            // 2FA keys, by profile number, for a full restore. Only in a file that needs a password to read:
            // the database below has them too, but sealed so that only this phone can open them.
            if (password.isNotEmpty()) codes(db.allTotps(), true).takeIf { it.length() > 0 }?.let {
                zip.putNextEntry(ZipEntry("totp.json"))
                zip.write(it.toString().toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }

            zip.putNextEntry(ZipEntry("db/lite.db"))
            copyDatabase(ctx, db, zip)
            zip.closeEntry()

            walk(webDir(ctx), "webview/") { f, name ->
                if (abort()) throw Interrupted()
                try {
                    FileInputStream(f).use { input ->
                        zip.putNextEntry(ZipEntry(name))
                        bytes += copy(input, zip)
                        zip.closeEntry()
                    }
                    files++
                    if (files % 50 == 0) progress("$files berkas data situs")
                } catch (_: java.io.FileNotFoundException) {
                    // Removed by WebView while we were walking; nothing to save.
                }
            }
        }
        return Summary(profiles, cookies, files, bytes)
    }

    private fun readValue(r: JsonReader, depth: Int = 0): Any? = when (r.peek()) {
        JsonToken.BEGIN_ARRAY -> JSONArray().also { a ->
            // A file made to nest without end would otherwise run this thread out of stack.
            require(depth < MAX_DEPTH) { "File cadangan rusak." }
            r.beginArray()
            while (r.hasNext()) a.put(readValue(r, depth + 1) ?: JSONObject.NULL)
            r.endArray()
        }
        JsonToken.BEGIN_OBJECT -> JSONObject().also { o ->
            require(depth < MAX_DEPTH) { "File cadangan rusak." }
            r.beginObject()
            while (r.hasNext()) o.put(r.nextName(), readValue(r, depth + 1) ?: JSONObject.NULL)
            r.endObject()
        }
        JsonToken.STRING -> r.nextString()
        JsonToken.NUMBER -> r.nextString().let { it.toLongOrNull() ?: it.toDouble() }
        JsonToken.BOOLEAN -> r.nextBoolean()
        else -> {
            r.skipValue()
            null
        }
    }

    /** Inserts the profiles of a `backup.json` stream. Runs inside the caller's transaction. */
    private fun readProfiles(db: Db, json: InputStream, progress: (String) -> Unit): Summary {
        var n = 0
        var cookieCount = 0
        val r = JsonReader(InputStreamReader(json, Charsets.UTF_8))
        var formatOk = false
        // Shared bookmarks already on this device keep their own title.
        val sharedHere by lazy { db.ownBookmarks(0).mapTo(HashSet()) { it.url } }
        fun addMarks(pid: Long, list: JSONArray?) {
            if (list == null) return
            for (i in 0 until list.length()) {
                val b = list.optJSONObject(i) ?: continue
                val url = b.optString("url")
                if (url.isNotEmpty() && (pid != 0L || sharedHere.add(url))) db.addBookmark(pid, b.optString("title"), url)
            }
        }
        r.beginObject()
        while (r.hasNext()) {
            when (r.nextName()) {
                "format" -> formatOk = r.nextString() in FORMATS
                "bookmarks" -> addMarks(0, readValue(r) as? JSONArray)
                "profiles" -> {
                    require(formatOk) { "Bukan file cadangan Prisma." }
                    r.beginArray()
                    while (r.hasNext()) {
                        val o = readValue(r) as? JSONObject ?: continue
                        require(n < MAX_PROFILES) { TOO_BIG }
                        val id = db.insert(o.optString("name", "Profil"), importedProxy(o.optString("proxy")), o.optString("ua"), o.optString("home"), o.optBoolean("proxyOn", true))
                        if (o.optBoolean("desktop")) db.setDesktop(id, true)
                        if (o.optBoolean("tzOn")) db.setTzOn(id, true)
                        Web.zone(o.optString("tz")).takeIf { it.isNotEmpty() }?.let { db.setTz(id, it) }
                        if (o.optBoolean("fpOn")) db.setFpOn(id, true)
                        if (o.optBoolean("uaRandom")) db.setUaRandom(id, true)
                        // The same fingerprint as on the device the backup came from.
                        o.optString("fpSeed").toLongOrNull()?.takeIf { it != 0L }?.let { db.setFpSeed(id, it) }
                        // When it was last opened where it came from. A time that has not come yet is not believed.
                        o.optLong("lastUsed").coerceAtMost(System.currentTimeMillis()).takeIf { it > 0L }?.let { db.setLastUsed(id, it) }
                        // Its group, by name: joined if this device has one called that, made otherwise.
                        (o.opt("group") as? String)?.takeIf { it.isNotBlank() }?.let { g -> db.addGroup(g, o.optInt("groupColor")).takeIf { it != 0L }?.let { db.setGroup(listOf(id), it) } }
                        val cookies = o.optJSONArray("cookies")
                        if (cookies != null && cookies.length() > 0) {
                            db.setJar(id, cookies.toString(), true)
                            cookieCount += cookies.length()
                        }
                        addMarks(id, o.optJSONArray("bookmarks"))
                        o.optJSONArray("tabs")?.let { list ->
                            val tabs = ArrayList<SavedTab>()
                            var active = 0
                            for (i in 0 until minOf(list.length(), MAX_TABS)) {
                                val t = list.optJSONObject(i) ?: continue
                                val url = t.optString("url")
                                // The file is not trusted: only web pages are reopened.
                                if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) continue
                                if (t.optBoolean("active")) active = tabs.size
                                tabs.add(SavedTab(url, t.optString("title"), t.optBoolean("desktop")))
                            }
                            if (tabs.isNotEmpty()) db.saveTabs(id, tabs, active)
                        }
                        addCodes(db, id, o.optJSONArray("totp"))
                        n++
                        if (n % 25 == 0) progress("$n profil")
                    }
                    r.endArray()
                }
                else -> r.skipValue()
            }
        }
        r.endObject()
        return Summary(n, cookieCount, 0, 0)
    }

    /**
     * Appends every profile in the backup as a new profile, with its cookies
     * waiting to be written into WebView on first open. Works for all backup versions.
     */
    fun importMerge(ctx: Context, input: BufferedInputStream, password: String, progress: (String) -> Unit): Summary {
        val db = Db.get(ctx)
        val oldEncrypted = magic(input).contentEquals(MAGIC1)
        val (kind, plain) = open(input, password)
        val sql = db.writableDatabase
        sql.beginTransaction()
        try {
            val sink = ByteArray(64 * 1024)
            val result = when (kind) {
                Kind.JSON_ONLY -> {
                    val gz = Capped(GZIPInputStream(plain), MAX_JSON)
                    val found = readProfiles(db, gz, progress)
                    // Read to the end so a damaged or cut-off file is noticed before committing.
                    while (gz.read(sink) >= 0) Unit
                    found
                }
                Kind.FULL -> {
                    val zip = ZipInputStream(plain)
                    var found: Summary? = null
                    while (found == null) {
                        val e = zip.nextEntry ?: break
                        if (e.name == "backup.json") found = readProfiles(db, Capped(zip, MAX_JSON), progress)
                    }
                    // Read to the end so a damaged or truncated file is noticed before committing.
                    if (found != null) while (zip.nextEntry != null) Unit
                    while (plain.read(sink) >= 0) Unit
                    found ?: throw IllegalArgumentException("Cadangan tidak berisi daftar profil.")
                }
            }
            sql.setTransactionSuccessful()
            return result
        } catch (e: IOException) {
            // The old single-shot GCM stream reports a bad password as a plain IOException.
            if (e !is WrongPassword && oldEncrypted) throw WrongPassword() else throw e
        } finally {
            sql.endTransaction()
        }
    }

    /**
     * Reads a backup to its end without changing anything and returns how many profiles it holds.
     * Throws when the file is damaged, cut off, or (for a whole-app backup) lacks its database.
     */
    fun verify(input: BufferedInputStream, password: String): Int {
        val (kind, plain) = open(input, password)
        fun count(json: InputStream): Int {
            val r = JsonReader(InputStreamReader(json, Charsets.UTF_8))
            var n = -1
            r.beginObject()
            while (r.hasNext()) {
                if (r.nextName() == "profiles") {
                    n = 0
                    r.beginArray()
                    while (r.hasNext()) {
                        r.skipValue()
                        n++
                    }
                    r.endArray()
                } else r.skipValue()
            }
            r.endObject()
            return n
        }
        val sink = ByteArray(64 * 1024)
        var found = -1
        when (kind) {
            Kind.JSON_ONLY -> {
                val gz = GZIPInputStream(plain)
                found = count(gz)
                while (gz.read(sink) >= 0) Unit
            }
            Kind.FULL -> {
                val zip = ZipInputStream(plain)
                var haveDb = false
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (e.name == "backup.json") found = count(zip)
                    if (e.name == "db/lite.db") haveDb = true
                    // Reading an entry to its end checks it against its checksum.
                    while (zip.read(sink) >= 0) Unit
                }
                while (plain.read(sink) >= 0) Unit
                if (!haveDb) throw IOException("Cadangan tidak lengkap: basis data profil tidak ada.")
            }
        }
        if (found < 0) throw IOException("Cadangan tidak berisi daftar profil.")
        return found
    }

    private fun staging(ctx: Context) = File(ctx.filesDir, STAGING)

    /**
     * Unpacks a full backup into the staging folder. Nothing live is touched;
     * the swap happens in [applyStaged] at the next process start. The caller
     * must restart the app afterwards.
     */
    fun stageRestore(ctx: Context, input: BufferedInputStream, password: String, progress: (String) -> Unit): Summary {
        val (kind, plain) = open(input, password)
        require(kind == Kind.FULL) { "Cadangan versi lama hanya berisi cookie dan tidak bisa dipulihkan penuh. Pilih “Tambahkan sebagai profil baru”." }
        val root = staging(ctx)
        root.deleteRecursively()
        root.mkdirs()
        val base = root.canonicalPath + File.separator
        var files = 0
        var bytes = 0L
        var haveDb = false
        var codes: ByteArray? = null
        try {
            val zip = ZipInputStream(plain)
            // A file made to unpack without end must not fill the phone.
            val unpacked = Capped(zip, (ctx.filesDir.usableSpace - RESERVE).coerceAtLeast(0), "Penyimpanan perangkat tidak cukup untuk memulihkan cadangan ini.")
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.isDirectory) continue
                if (e.name == "totp.json") {
                    codes = java.io.ByteArrayOutputStream().also { copy(Capped(zip, MAX_CODES), it) }.toByteArray()
                    continue
                }
                // Service workers are programs a site left behind to run on its later visits. They are
                // not taken from a file; each site installs its own again when it is next opened.
                val wanted = e.name == "db/lite.db" || (e.name.startsWith("webview/") && "/service worker/" !in e.name.lowercase())
                if (!wanted) continue
                require(files < MAX_FILES) { TOO_BIG }
                val target = File(root, e.name)
                // Entry names come from the file; never let one climb out of the staging folder.
                if (!target.canonicalPath.startsWith(base)) throw IllegalArgumentException("Cadangan berisi nama berkas yang tidak sah.")
                target.parentFile?.mkdirs()
                FileOutputStream(target).use { bytes += copy(unpacked, it) }
                if (e.name == "db/lite.db") haveDb = true else files++
                if (files % 50 == 0 && files > 0) progress("$files berkas data situs")
            }
            val sink = ByteArray(64 * 1024)
            while (plain.read(sink) >= 0) Unit
            require(haveDb) { "Cadangan tidak lengkap: basis data profil tidak ada." }
            val profiles = try {
                android.database.sqlite.SQLiteDatabase.openDatabase(File(root, "db/lite.db").path, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use { d ->
                    // A database from a newer app cannot be opened by this one; restoring it would stop the app from starting.
                    require(d.version <= Db.VERSION) { "Cadangan ini dibuat oleh versi aplikasi yang lebih baru. Perbarui aplikasinya dulu, lalu pulihkan lagi." }
                    // Once swapped in, this file is the app's database. One that is damaged, or that carries
                    // statements of its own to run on the app's writes, would fail on every start from then on.
                    require(d.rawQuery("PRAGMA quick_check(1)", null).use { c -> c.moveToFirst() && c.getString(0) == "ok" }) { BAD_DB }
                    require(android.database.DatabaseUtils.longForQuery(d, "SELECT COUNT(*) FROM sqlite_master WHERE type IN ('trigger', 'view')", null) == 0L) { BAD_DB }
                    d.rawQuery("SELECT _id, name, proxy FROM profiles LIMIT 1", null).use { it.moveToFirst() }
                    d.rawQuery("SELECT COUNT(*) FROM profiles", null).use { c -> c.moveToFirst(); c.getInt(0) }
                }
            } catch (_: android.database.sqlite.SQLiteException) {
                throw IllegalArgumentException(BAD_DB)
            }
            settleCodes(File(root, "db/lite.db"), codes)
            File(root, "db/lite.db-journal").delete()
            File(root, READY).writeText("1")
            return Summary(profiles, 0, files, bytes)
        } catch (e: Exception) {
            root.deleteRecursively()
            throw e
        }
    }

    fun hasStaged(ctx: Context) = File(staging(ctx), READY).exists()

    /**
     * Swaps a staged restore into place. Must run before the database or
     * WebView is opened in this process (see [App]). Returns true if a restore was applied.
     */
    fun applyStaged(ctx: Context): Boolean {
        val root = staging(ctx)
        if (!root.exists()) return false
        val stagedDb = File(root, "db/lite.db")
        if (!File(root, READY).exists() || !stagedDb.isFile) {
            // An unpack that never finished, or one without a database: nothing on the device is touched.
            root.deleteRecursively()
            return false
        }
        val web = webDir(ctx)
        val oldWeb = File(web.path + ".old")
        val dbFile = ctx.getDatabasePath("lite.db")
        val dbParts = listOf("", "-wal", "-shm", "-journal")
        oldWeb.deleteRecursively()
        dbParts.forEach { File(dbFile.path + it + ".old").delete() }
        try {
            // The current data is moved aside, not deleted, until the new data is in place.
            if (web.exists() && !web.renameTo(oldWeb)) throw java.io.IOException("cannot move the current site data aside")
            for (part in dbParts) {
                val f = File(dbFile.path + part)
                if (f.exists() && !f.renameTo(File(f.path + ".old"))) throw java.io.IOException("cannot move the current database aside")
            }
            val stagedWeb = File(root, "webview")
            if (stagedWeb.exists()) {
                if (!stagedWeb.renameTo(web)) stagedWeb.copyRecursively(web, overwrite = true)
            }
            dbFile.parentFile?.mkdirs()
            if (!stagedDb.renameTo(dbFile)) stagedDb.copyTo(dbFile, overwrite = true)
        } catch (e: Exception) {
            // Put everything back the way it was, and drop the staged copy so the next start is clean.
            web.deleteRecursively()
            if (oldWeb.exists()) oldWeb.renameTo(web)
            for (part in dbParts) {
                val f = File(dbFile.path + part)
                val old = File(f.path + ".old")
                if (old.exists()) {
                    f.delete()
                    old.renameTo(f)
                }
            }
            root.deleteRecursively()
            return false
        }
        oldWeb.deleteRecursively()
        dbParts.forEach { File(dbFile.path + it + ".old").delete() }
        File(ctx.cacheDir, "WebView").deleteRecursively()
        root.deleteRecursively()
        return true
    }
}
