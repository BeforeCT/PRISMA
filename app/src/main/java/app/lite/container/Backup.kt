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
 * With a password the ZIP is wrapped as `LCB2 | salt(16) | nonce(8) | frames`,
 * each frame AES-256-GCM encrypted on its own so large backups stream in
 * constant memory. Version 0.1 files (`gzip` JSON, optionally `LCB1`) can
 * still be merged.
 */
object Backup {
    private val MAGIC1 = "LCB1".toByteArray()
    private val MAGIC2 = "LCB2".toByteArray()
    private const val FORMAT = "prisma-backup"
    /** Backups written before the app was renamed carry the old format name and are still read. */
    private val FORMATS = setOf(FORMAT, "litecontainer-backup")
    private const val FRAME = 64 * 1024
    private const val STAGING = "restore"
    private const val READY = "READY"

    /** Thrown for a wrong password and for an encrypted file that was altered or cut off. */
    class WrongPassword : IOException("wrong password or damaged file")

    class Summary(val profiles: Int, val cookies: Int, val files: Int, val bytes: Long)

    enum class Kind { JSON_ONLY, FULL }

    private fun key(password: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, 120_000, 256)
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

    fun isEncrypted(input: BufferedInputStream): Boolean = magic(input).let { it.contentEquals(MAGIC1) || it.contentEquals(MAGIC2) }

    /** Decrypts if needed and tells which kind of backup follows. */
    private fun open(input: BufferedInputStream, password: String): Pair<Kind, BufferedInputStream> {
        val m = magic(input)
        val plain: InputStream = when {
            m.contentEquals(MAGIC2) -> {
                val head = readHead(input, 28)
                FrameIn(input, key(password, head.copyOfRange(4, 20)), head.copyOfRange(20, 28))
            }
            m.contentEquals(MAGIC1) -> {
                val head = readHead(input, 32)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key(password, head.copyOfRange(4, 20)), GCMParameterSpec(128, head.copyOfRange(20, 32)))
                CipherInputStream(input, cipher)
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
            plain !== input && !m.contentEquals(MAGIC2) -> throw WrongPassword()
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

    /** Writes the backup. Close every profile first so WebView has written its data to disk. */
    fun export(ctx: Context, out: OutputStream, password: String, progress: (String) -> Unit): Summary {
        val db = Db.get(ctx)
        var stream: OutputStream = BufferedOutputStream(out)
        if (password.isNotEmpty()) {
            val rnd = SecureRandom()
            val salt = ByteArray(16).also { rnd.nextBytes(it) }
            val nonce = ByteArray(8).also { rnd.nextBytes(it) }
            stream.write(MAGIC2)
            stream.write(salt)
            stream.write(nonce)
            stream = BufferedOutputStream(FrameOut(stream, key(password, salt), nonce), FRAME)
        }
        var profiles = 0
        var cookies = 0
        var files = 0
        var bytes = 0L
        ZipOutputStream(stream).use { zip ->
            zip.putNextEntry(ZipEntry("backup.json"))
            val w = zip.writer(Charsets.UTF_8)
            fun marks(pid: Long) = JSONArray().apply {
                db.ownBookmarks(pid).forEach { put(JSONObject().put("title", it.title).put("url", it.url)) }
            }
            w.write("{\"format\":\"$FORMAT\",\"version\":2,\"exported\":${System.currentTimeMillis()},\"bookmarks\":${marks(0)},\"profiles\":[")
            db.readableDatabase.rawQuery("SELECT _id, name, proxy, ua, home, proxy_on, desktop, tz_on, tz, fp_on, fp_seed FROM profiles ORDER BY _id", null).use { c ->
                while (c.moveToNext()) {
                    val jar = JSONArray(db.jar(c.getLong(0))?.first ?: "[]")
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
                    o.put("bookmarks", marks(c.getLong(0)))
                    o.put("cookies", jar)
                    if (profiles > 0) w.write(",")
                    w.write(o.toString())
                    profiles++
                    cookies += jar.length()
                    if (profiles % 25 == 0) progress("$profiles profil")
                }
            }
            w.write("]}")
            w.flush()
            zip.closeEntry()

            // Fold the write-ahead log into the main file so one file holds the whole database.
            db.writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
            zip.putNextEntry(ZipEntry("db/lite.db"))
            FileInputStream(ctx.getDatabasePath("lite.db")).use { copy(it, zip) }
            zip.closeEntry()

            walk(webDir(ctx), "webview/") { f, name ->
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

    private fun readValue(r: JsonReader): Any? = when (r.peek()) {
        JsonToken.BEGIN_ARRAY -> JSONArray().also { a ->
            r.beginArray()
            while (r.hasNext()) a.put(readValue(r) ?: JSONObject.NULL)
            r.endArray()
        }
        JsonToken.BEGIN_OBJECT -> JSONObject().also { o ->
            r.beginObject()
            while (r.hasNext()) o.put(r.nextName(), readValue(r) ?: JSONObject.NULL)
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
                        val id = db.insert(o.optString("name", "Profil"), o.optString("proxy"), o.optString("ua"), o.optString("home"), o.optBoolean("proxyOn", true))
                        if (o.optBoolean("desktop")) db.setDesktop(id, true)
                        if (o.optBoolean("tzOn")) db.setTzOn(id, true)
                        Web.zone(o.optString("tz")).takeIf { it.isNotEmpty() }?.let { db.setTz(id, it) }
                        if (o.optBoolean("fpOn")) db.setFpOn(id, true)
                        // The same fingerprint as on the device the backup came from.
                        o.optString("fpSeed").toLongOrNull()?.takeIf { it != 0L }?.let { db.setFpSeed(id, it) }
                        val cookies = o.optJSONArray("cookies")
                        if (cookies != null && cookies.length() > 0) {
                            db.setJar(id, cookies.toString(), true)
                            cookieCount += cookies.length()
                        }
                        addMarks(id, o.optJSONArray("bookmarks"))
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
            val result = when (kind) {
                Kind.JSON_ONLY -> readProfiles(db, GZIPInputStream(plain), progress)
                Kind.FULL -> {
                    val zip = ZipInputStream(plain)
                    var found: Summary? = null
                    while (found == null) {
                        val e = zip.nextEntry ?: break
                        if (e.name == "backup.json") found = readProfiles(db, zip, progress)
                    }
                    // Read to the end so a damaged or truncated file is noticed before committing.
                    if (found != null) while (zip.nextEntry != null) Unit
                    val sink = ByteArray(64 * 1024)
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
        try {
            val zip = ZipInputStream(plain)
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.isDirectory) continue
                val wanted = e.name == "db/lite.db" || e.name.startsWith("webview/")
                if (!wanted) continue
                val target = File(root, e.name)
                // Entry names come from the file; never let one climb out of the staging folder.
                if (!target.canonicalPath.startsWith(base)) throw IllegalArgumentException("Cadangan berisi nama berkas yang tidak sah.")
                target.parentFile?.mkdirs()
                FileOutputStream(target).use { bytes += copy(zip, it) }
                if (e.name == "db/lite.db") haveDb = true else files++
                if (files % 50 == 0 && files > 0) progress("$files berkas data situs")
            }
            val sink = ByteArray(64 * 1024)
            while (plain.read(sink) >= 0) Unit
            require(haveDb) { "Cadangan tidak lengkap: basis data profil tidak ada." }
            val profiles = android.database.sqlite.SQLiteDatabase.openDatabase(File(root, "db/lite.db").path, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use { d ->
                // A database from a newer app cannot be opened by this one; restoring it would stop the app from starting.
                require(d.version <= Db.VERSION) { "Cadangan ini dibuat oleh versi aplikasi yang lebih baru. Perbarui aplikasinya dulu, lalu pulihkan lagi." }
                d.rawQuery("SELECT COUNT(*) FROM profiles", null).use { c -> c.moveToFirst(); c.getInt(0) }
            }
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
