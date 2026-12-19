package app.lite.container

import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Keeps 2FA keys unreadable outside this install.
 *
 * A key is sealed with AES-GCM under a key that lives in the Android Keystore and cannot be
 * taken out of the phone. The database, a copy of it in a backup, or the app's files read by
 * someone else therefore hold nothing that makes a code. The profile's number is part of what
 * is sealed, so a row moved to another profile does not open there.
 */
object Vault {
    private const val ALIAS = "prisma-2fa"
    private const val IV = 12
    private const val TAG = 16

    /** Gives the sealing key. Replaced in tests, where there is no Android Keystore. */
    @Volatile var keys: () -> SecretKey = { deviceKey() }

    @Synchronized
    private fun deviceKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val made = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        made.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return made.generateKey()
    }

    private fun owner(pid: Long) = ByteBuffer.allocate(8).putLong(pid).array()

    /** Seals [plain] for profile [pid]. Throws when the phone's key store cannot be used; nothing is stored then. */
    fun seal(plain: ByteArray, pid: Long): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, keys())
        c.updateAAD(owner(pid))
        val body = c.doFinal(plain)
        val iv = c.iv
        check(iv.size == IV) { "unexpected nonce" }
        return iv + body
    }

    /** What [seal] was given, or null when this phone cannot open it: another phone's key, another profile, or a changed row. */
    fun open(sealed: ByteArray, pid: Long): ByteArray? = try {
        if (sealed.size < IV + TAG) null else {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, keys(), GCMParameterSpec(TAG * 8, sealed, 0, IV))
            c.updateAAD(owner(pid))
            c.doFinal(sealed, IV, sealed.size - IV)
        }
    } catch (_: Exception) {
        null
    }
}

/** Time-based one-time codes (RFC 6238), the kind authenticator apps make. */
object Totp {
    const val MAX_PER_PROFILE = 50
    const val MAX_LABEL = 60
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    private val ALGOS = setOf("SHA1", "SHA256", "SHA512")

    /** A key as the user or a backup gave it, checked and ready to store. */
    class Parsed(val label: String, val secret: ByteArray, val digits: Int, val period: Int, val algo: String)

    /** The bytes of a Base32 key as sites show it: any case, with or without spaces, dashes and padding. Null when it is not one. */
    fun decode32(text: String): ByteArray? {
        val s = text.filterNot { it.isWhitespace() || it == '-' }.trimEnd('=').uppercase()
        if (s.isEmpty()) return null
        val out = ByteArrayOutputStream()
        var buf = 0
        var bits = 0
        for (ch in s) {
            val v = ALPHABET.indexOf(ch)
            if (v < 0) return null
            buf = (buf shl 5) or v
            bits += 5
            if (bits >= 8) {
                bits -= 8
                out.write((buf shr bits) and 0xff)
                buf = buf and ((1 shl bits) - 1)
            }
        }
        return out.toByteArray()
    }

    fun encode32(bytes: ByteArray): String {
        val out = StringBuilder()
        var buf = 0
        var bits = 0
        for (b in bytes) {
            buf = (buf shl 8) or (b.toInt() and 0xff)
            bits += 8
            while (bits >= 5) {
                bits -= 5
                out.append(ALPHABET[(buf shr bits) and 31])
                buf = buf and ((1 shl bits) - 1)
            }
        }
        if (bits > 0) out.append(ALPHABET[(buf shl (5 - bits)) and 31])
        return out.toString()
    }

    /**
     * Reads what the user pasted: the key a site shows when 2FA is switched on, or the
     * `otpauth://` link behind its QR code. [label] is the name the user gave; without one the
     * link's own name is used. Throws IllegalArgumentException with a message for the user.
     */
    fun parse(input: String, label: String, digits: Int = 6, period: Int = 30, algo: String = "SHA1"): Parsed {
        val raw = input.trim()
        var name = label
        var key = raw
        var d = digits
        var p = period
        var a = algo
        if (raw.startsWith("otpauth://", ignoreCase = true)) {
            try {
                val u = Uri.parse(raw)
                require(u.host.equals("totp", ignoreCase = true)) { "Hanya kode berbasis waktu (TOTP) yang didukung." }
                key = u.getQueryParameter("secret").orEmpty()
                u.getQueryParameter("digits")?.let { d = it.toIntOrNull() ?: 0 }
                u.getQueryParameter("period")?.let { p = it.toIntOrNull() ?: 0 }
                u.getQueryParameter("algorithm")?.let { a = it }
                if (name.isBlank()) name = u.path.orEmpty().trim('/').ifBlank { u.getQueryParameter("issuer").orEmpty() }
            } catch (_: UnsupportedOperationException) {
                throw IllegalArgumentException("Tautan otpauth ini tidak bisa dibaca.")
            }
        }
        require(key.isNotBlank()) { "Tempel kunci rahasia dari situsnya." }
        val secret = decode32(key)
        require(secret != null) { "Kunci berisi karakter yang tidak sah. Kunci 2FA hanya memakai huruf A sampai Z dan angka 2 sampai 7." }
        require(secret.size in 8..128) { "Kunci terlalu pendek atau terlalu panjang. Periksa lagi salinannya." }
        a = a.uppercase().replace("-", "").removePrefix("HMAC")
        require(a in ALGOS) { "Jenis kode ini tidak didukung." }
        require(d in 6..8) { "Jumlah digit kode ini tidak didukung." }
        require(p in 15..300) { "Masa berlaku kode ini tidak didukung." }
        val shown = name.replace(Regex("\\p{Cntrl}"), " ").trim().take(MAX_LABEL).ifEmpty { "Kode 2FA" }
        return Parsed(shown, secret, d, p, a)
    }

    /** The code for the moment [timeMs]. */
    fun code(secret: ByteArray, timeMs: Long, digits: Int = 6, period: Int = 30, algo: String = "SHA1"): String {
        val counter = Math.floorDiv(Math.floorDiv(timeMs, 1000L), period.toLong())
        val mac = Mac.getInstance("Hmac$algo").apply { init(SecretKeySpec(secret, "Hmac$algo")) }
        val h = mac.doFinal(ByteBuffer.allocate(8).putLong(counter).array())
        val o = h[h.size - 1].toInt() and 0x0f
        val bin = ((h[o].toInt() and 0x7f) shl 24) or ((h[o + 1].toInt() and 0xff) shl 16) or ((h[o + 2].toInt() and 0xff) shl 8) or (h[o + 3].toInt() and 0xff)
        var mod = 1
        repeat(digits) { mod *= 10 }
        return (bin % mod).toString().padStart(digits, '0')
    }

    /** Seconds until the code for [timeMs] is replaced by the next one. */
    fun left(timeMs: Long, period: Int): Int = (period - Math.floorMod(Math.floorDiv(timeMs, 1000L), period.toLong())).toInt()

    /**
     * One key as a line of an export: `name|KEY`. A key with unusual settings is written as its
     * otpauth link, which carries them; every authenticator app reads either form.
     */
    fun line(label: String, secret: ByteArray, digits: Int, period: Int, algo: String): String {
        val name = label.replace(Regex("\\p{Cntrl}"), " ")
        val key = encode32(secret)
        return "$name|" + if (digits == 6 && period == 30 && algo == "SHA1") key
        else "otpauth://totp/${Uri.encode(name)}?secret=$key&digits=$digits&period=$period&algorithm=$algo"
    }

    /** The keys in [rows] as text, one `name|KEY` line each. A key this phone cannot open is left out. Empty when there is none. */
    fun export(rows: List<TotpRow>): String {
        val out = StringBuilder()
        for (r in rows) {
            val s = secret(r) ?: continue
            out.append(line(r.label, s, r.digits, r.period, r.algo)).append('\n')
            s.fill(0)
        }
        return out.toString()
    }

    /**
     * Reads `name|KEY` lines. The key is what follows the last `|`, so a name may contain one; a
     * line without `|` is a key without a name. Returns the keys and how many lines were not one.
     */
    fun parseLines(text: String): Pair<List<Parsed>, Int> {
        val good = ArrayList<Parsed>()
        var bad = 0
        for (raw in text.removePrefix("\uFEFF").lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val bar = line.lastIndexOf('|')
            try {
                good.add(parse(line.substring(bar + 1), if (bar >= 0) line.substring(0, bar) else ""))
            } catch (_: IllegalArgumentException) {
                bad++
            }
        }
        return good to bad
    }

    /** Stores [p] for profile [pid], sealed. Throws when it cannot be sealed; nothing is stored then. */
    fun add(db: Db, pid: Long, p: Parsed): Long = db.addTotp(pid, p.label, Vault.seal(p.secret, pid), p.digits, p.period, p.algo)

    /** The key of [row], or null when this phone cannot open it. */
    fun secret(row: TotpRow): ByteArray? = Vault.open(row.sealed, row.pid)
}
