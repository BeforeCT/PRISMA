package app.lite.container

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Calendar
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * A ZIP file whose entries are encrypted with a password the way WinZip, 7-Zip and ZArchiver
 * do it (AES-256, the "AE-2" layout). Java's own ZIP classes cannot write or read these, and the
 * app takes no library for it, so the format is written out here.
 *
 * It exists so that an export of 2FA keys can be opened with an ordinary archive app and the
 * password, without this app. Everything is held in memory: the files are a few kilobytes.
 */
object ZipAes {
    class WrongPassword : Exception("Sandi salah.")
    class Entry(val name: String, val data: ByteArray)

    const val MIN_PASSWORD = 8
    private const val MAX_FILE = 8 * 1024 * 1024
    private const val MAX_ENTRY = 4 * 1024 * 1024
    private const val MAX_ENTRIES = 20_000
    private const val ROUNDS = 1000
    private const val VERIFY = 2
    private const val MAC = 10
    private const val AES_METHOD = 99
    private const val AES_EXTRA = 0x9901
    private const val LOCAL = 0x04034b50
    private const val CENTRAL = 0x02014b50
    private const val END = 0x06054b50

    fun isZip(b: ByteArray) = b.size >= 4 && b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte() && b[2].toInt() == 3 && b[3].toInt() == 4

    /**
     * Why [password] cannot be used for a new file, or null when it can. Only plain letters, digits
     * and signs are taken: archive apps do not agree on how other characters become bytes, and a
     * file that only this app can open would defeat its purpose.
     */
    fun passwordProblem(password: String): String? = when {
        password.length < MIN_PASSWORD -> "Sandi minimal $MIN_PASSWORD karakter."
        password.any { it.code !in 0x20..0x7e } -> "Pakai huruf A sampai Z, angka, dan tanda baca biasa saja, supaya berkasnya bisa dibuka di aplikasi lain."
        else -> null
    }

    /** PBKDF2 with HMAC-SHA1 (RFC 2898). */
    internal fun pbkdf2(password: ByteArray, salt: ByteArray, rounds: Int, length: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(password, "HmacSHA1")) }
        val out = ByteArray(length)
        var block = 1
        var at = 0
        while (at < length) {
            mac.update(salt)
            var u = mac.doFinal(ByteBuffer.allocate(4).putInt(block).array())
            val t = u.copyOf()
            repeat(rounds - 1) {
                u = mac.doFinal(u)
                for (i in t.indices) t[i] = (t[i].toInt() xor u[i].toInt()).toByte()
            }
            val n = minOf(t.size, length - at)
            System.arraycopy(t, 0, out, at, n)
            at += n
            block++
        }
        return out
    }

    private class Keys(val enc: ByteArray, val mac: ByteArray, val verify: ByteArray)

    private fun keys(password: String, salt: ByteArray, size: Int): Keys {
        val all = pbkdf2(password.toByteArray(Charsets.UTF_8), salt, ROUNDS, size * 2 + VERIFY)
        return Keys(all.copyOfRange(0, size), all.copyOfRange(size, size * 2), all.copyOfRange(size * 2, size * 2 + VERIFY))
    }

    /** AES in counter mode as this format has it: the counter starts at 1 and is little-endian. The same call encrypts and decrypts. */
    private fun ctr(key: ByteArray, data: ByteArray): ByteArray {
        val aes = Cipher.getInstance("AES/ECB/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES")) }
        val out = ByteArray(data.size)
        val counter = ByteArray(16)
        var n = 0L
        var at = 0
        while (at < data.size) {
            n++
            for (i in 0 until 8) counter[i] = (n ushr (8 * i)).toByte()
            val pad = aes.doFinal(counter)
            val len = minOf(16, data.size - at)
            for (i in 0 until len) out[at + i] = (data[at + i].toInt() xor pad[i].toInt()).toByte()
            at += len
        }
        return out
    }

    private fun mac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(key, "HmacSHA1")) }.doFinal(data).copyOf(MAC)

    private fun le(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    /** Writes [entries] as one ZIP, each encrypted with [password]. */
    fun write(entries: List<Entry>, password: String, random: SecureRandom = SecureRandom(), now: Calendar = Calendar.getInstance()): ByteArray {
        require(entries.isNotEmpty() && entries.size <= 0xffff) { "Tidak ada yang bisa ditulis." }
        val time = (now.get(Calendar.HOUR_OF_DAY) shl 11) or (now.get(Calendar.MINUTE) shl 5) or (now.get(Calendar.SECOND) / 2)
        val date = ((now.get(Calendar.YEAR) - 1980).coerceIn(0, 127) shl 9) or ((now.get(Calendar.MONTH) + 1) shl 5) or now.get(Calendar.DAY_OF_MONTH)
        // What says "AES-256, contents not compressed" in both headers of an entry.
        val extra = le(11).putShort(AES_EXTRA.toShort()).putShort(7).putShort(2).put('A'.code.toByte()).put('E'.code.toByte()).put(3.toByte()).putShort(0).array()
        val flags = 0x0801 // encrypted, and names are UTF-8
        val out = ByteArrayOutputStream()
        val central = ByteArrayOutputStream()
        for (e in entries) {
            val name = e.name.toByteArray(Charsets.UTF_8)
            val salt = ByteArray(16).also { random.nextBytes(it) }
            val k = keys(password, salt, 32)
            val body = ctr(k.enc, e.data)
            val packed = salt.size + VERIFY + body.size + MAC
            val offset = out.size()
            fun common(b: ByteBuffer) = b.putShort(51).putShort(flags.toShort()).putShort(AES_METHOD.toShort())
                .putShort(time.toShort()).putShort(date.toShort()).putInt(0).putInt(packed).putInt(e.data.size)
                .putShort(name.size.toShort()).putShort(extra.size.toShort())
            out.write(common(le(30).putInt(LOCAL)).array())
            out.write(name)
            out.write(extra)
            out.write(salt)
            out.write(k.verify)
            out.write(body)
            out.write(mac(k.mac, body))
            central.write(common(le(46).putInt(CENTRAL).putShort(51)).putShort(0).putShort(0).putShort(0).putInt(0).putInt(offset).array())
            central.write(name)
            central.write(extra)
            k.enc.fill(0)
            k.mac.fill(0)
        }
        val start = out.size()
        out.write(central.toByteArray())
        out.write(le(22).putInt(END).putShort(0).putShort(0).putShort(entries.size.toShort()).putShort(entries.size.toShort())
            .putInt(central.size()).putInt(start).putShort(0).array())
        return out.toByteArray()
    }

    private fun inflate(data: ByteArray): ByteArray {
        val inf = Inflater(true)
        try {
            inf.setInput(data)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
                out.write(buf, 0, n)
                require(out.size() <= MAX_ENTRY) { "Berkas di dalam ZIP terlalu besar." }
            }
            return out.toByteArray()
        } catch (_: java.util.zip.DataFormatException) {
            throw IllegalArgumentException("Berkas ZIP rusak.")
        } finally {
            inf.end()
        }
    }

    /**
     * The files in [zip], decrypted with [password]. Reads what [write] makes and what archive
     * apps make with AES, as well as entries that are not encrypted at all. Throws [WrongPassword]
     * for a wrong password, IllegalArgumentException with a message for anything else.
     */
    fun read(zip: ByteArray, password: String): List<Entry> {
        val bad = "Berkas ZIP rusak atau tidak didukung."
        require(zip.size in 22..MAX_FILE) { if (zip.size > MAX_FILE) "Berkas terlalu besar." else bad }
        val b = ByteBuffer.wrap(zip).order(ByteOrder.LITTLE_ENDIAN)
        // The list of entries sits at the end of the file, after an optional comment.
        var end = zip.size - 22
        while (end >= 0 && b.getInt(end) != END) end--
        require(end >= 0) { bad }
        val count = b.getShort(end + 10).toInt() and 0xffff
        var at = b.getInt(end + 16)
        require(count <= MAX_ENTRIES) { bad }
        val found = ArrayList<Entry>()
        try {
            repeat(count) {
                require(at >= 0 && at + 46 <= zip.size && b.getInt(at) == CENTRAL) { bad }
                val flags = b.getShort(at + 8).toInt() and 0xffff
                var method = b.getShort(at + 10).toInt() and 0xffff
                val packed = b.getInt(at + 20)
                val nameLen = b.getShort(at + 28).toInt() and 0xffff
                val extraLen = b.getShort(at + 30).toInt() and 0xffff
                val commentLen = b.getShort(at + 32).toInt() and 0xffff
                val local = b.getInt(at + 42)
                val name = String(zip, at + 46, nameLen, if (flags and 0x0800 != 0) Charsets.UTF_8 else Charsets.ISO_8859_1)
                var strength = 0
                var x = at + 46 + nameLen
                val extraEnd = x + extraLen
                while (x + 4 <= extraEnd) {
                    val id = b.getShort(x).toInt() and 0xffff
                    val size = b.getShort(x + 2).toInt() and 0xffff
                    if (id == AES_EXTRA && size >= 7) {
                        strength = zip[x + 8].toInt()
                        method = b.getShort(x + 9).toInt() and 0xffff
                    }
                    x += 4 + size
                }
                at = extraEnd + commentLen
                if (name.endsWith("/")) return@repeat
                require(packed in 0..MAX_ENTRY && local >= 0 && local + 30 <= zip.size && b.getInt(local) == LOCAL) { bad }
                val from = local + 30 + (b.getShort(local + 26).toInt() and 0xffff) + (b.getShort(local + 28).toInt() and 0xffff)
                require(from + packed <= zip.size) { bad }
                var data = zip.copyOfRange(from, from + packed)
                if (flags and 1 != 0) {
                    require(strength in 1..3) { "ZIP ini memakai enkripsi lama (ZipCrypto) yang tidak didukung. Buat ulang dengan enkripsi AES." }
                    // No password given yet: the caller asks for one and comes back.
                    if (password.isEmpty()) throw WrongPassword()
                    val key = 8 + 8 * strength
                    val salt = key / 2
                    require(data.size >= salt + VERIFY + MAC) { bad }
                    val k = keys(password, data.copyOfRange(0, salt), key)
                    val body = data.copyOfRange(salt + VERIFY, data.size - MAC)
                    // The two bytes catch a mistyped password; the checksum makes sure, and catches a changed file.
                    val ok = MessageDigest.isEqual(k.verify, data.copyOfRange(salt, salt + VERIFY)) &&
                        MessageDigest.isEqual(mac(k.mac, body), data.copyOfRange(data.size - MAC, data.size))
                    if (!ok) throw WrongPassword()
                    data = ctr(k.enc, body)
                    k.enc.fill(0)
                    k.mac.fill(0)
                }
                found.add(Entry(name, when (method) {
                    0 -> data
                    8 -> inflate(data)
                    else -> throw IllegalArgumentException(bad)
                }))
            }
        } catch (_: IndexOutOfBoundsException) {
            throw IllegalArgumentException(bad)
        }
        return found
    }
}
