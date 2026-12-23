package app.lite.container

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class Profile(
    val id: Long,
    val name: String,
    val proxy: String,
    val ua: String,
    val home: String,
    /** False when the user switched the proxy off; the proxy string is kept. */
    val proxyOn: Boolean = true,
    /** New tabs of this profile start in desktop mode. Each tab can then be switched on its own. */
    val desktop: Boolean = false,
    /** Show pages the clock of the place the proxy is in, not the device's. */
    val tzOn: Boolean = false,
    /** The proxy's time zone as last detected, for example "America/Sao_Paulo"; "" when not known yet. */
    val tz: String = "",
    /** Give pages a fingerprint (canvas, WebGL, audio read-outs) of this profile's own. */
    val fpOn: Boolean = false,
    /** Random number, made with the profile, from which its fingerprint noise is derived. */
    val fpSeed: Long = 0,
    /** Send the user agent of a phone drawn for this profile ([RandomUa]) instead of this device's. */
    val uaRandom: Boolean = false,
) {
    /** The proxy this profile actually uses right now ("" = direct). */
    val activeProxy get() = if (proxyOn) proxy else ""

    /** Name of the WebView profile that holds this profile's cookies and storage. */
    val webName get() = webName(id)
}

fun webName(id: Long) = "p$id"

/**
 * A user agent of this profile's own: the device's WebView user agent with the phone model,
 * Android version and build number of another common phone. Which phone is drawn from the
 * profile's random number, so it is the same every time the profile opens and differs between
 * profiles. The Chrome version is left as it is: a page can measure what the browser really
 * supports, and a version that does not match stands out more than a shared one.
 */
object RandomUa {
    class Device(val model: String, val android: Int, val build: String)
    class Result(val ua: String, val model: String, val android: Int)

    val DEVICES = listOf(
        Device("SM-S918B", 14, "UP1A.231005.007"), Device("SM-S911B", 14, "UP1A.231005.007"),
        Device("SM-A546E", 14, "UP1A.231005.007"), Device("SM-A346E", 14, "UP1A.231005.007"),
        Device("SM-A155F", 14, "UP1A.231005.007"), Device("SM-A057F", 14, "UP1A.231005.007"),
        Device("SM-A536E", 13, "TP1A.220624.014"), Device("SM-G991B", 13, "TP1A.220624.014"),
        Device("SM-A135F", 13, "TP1A.220624.014"), Device("SM-M146B", 13, "TP1A.220624.014"),
        Device("Pixel 8", 14, "UQ1A.240205.004"), Device("Pixel 7", 14, "UQ1A.240205.002"),
        Device("Pixel 7a", 14, "UQ1A.240105.004"), Device("Pixel 6a", 13, "TQ3A.230805.001"),
        Device("2201117TG", 13, "TKQ1.221114.001"), Device("23021RAAEG", 13, "TKQ1.221114.001"),
        Device("22101316G", 13, "TKQ1.221114.001"), Device("2312DRA50G", 14, "UKQ1.230917.001"),
        Device("CPH2437", 13, "TP1A.220905.001"), Device("RMX3760", 13, "TP1A.220624.014"),
    )

    private val SHAPE = Regex("\\(Linux; Android [^;)]+; [^)]*?(; wv)?\\)")

    fun of(seed: Long, webViewUa: String): Result {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest("prisma:ua:$seed".toByteArray())
        val d = DEVICES[((digest[0].toInt() and 0xff) * 256 + (digest[1].toInt() and 0xff)) % DEVICES.size]
        val device = "(Linux; Android ${d.android}; ${d.model} Build/${d.build}"
        val shape = SHAPE.find(webViewUa)
        val ua = if (shape != null) webViewUa.replaceRange(shape.range, device + shape.groupValues[1] + ")") else {
            val version = Regex("Chrome/([0-9.]+)").find(webViewUa)?.groupValues?.get(1) ?: "124.0.0.0"
            "Mozilla/5.0 $device; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/$version Mobile Safari/537.36"
        }
        return Result(ua, d.model, d.android)
    }

    /** The user agent a profile asks for: its random one when [random] is on, else what the user typed ("" = the device's). */
    fun pick(custom: String, random: Boolean, seed: Long, webViewUa: String): String = if (random) of(seed, webViewUa).ua else custom
}

/** User-agent handling for desktop mode. */
object Desktop {
    /** Layout width, in CSS pixels, that pages are given in desktop mode. */
    const val VIEWPORT = 1280

    /**
     * Desktop Chrome user agent with the same Chrome version as this device's
     * WebView, so the profile does not claim a browser version it is not.
     */
    fun userAgent(webViewUa: String): String {
        val version = Regex("Chrome/([0-9.]+)").find(webViewUa)?.groupValues?.get(1) ?: "124.0.0.0"
        return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$version Safari/537.36"
    }

    /** A user agent the user typed that already describes a desktop browser is kept as it is. */
    fun isDesktopUa(ua: String) = ua.isNotBlank() && !ua.contains("Mobile") && !ua.contains("Android")

    /** The user agent a profile sends, or "" for the WebView default. */
    fun effectiveUa(custom: String, desktop: Boolean, webViewUa: String): String = when {
        !desktop -> custom.trim()
        isDesktopUa(custom) -> custom.trim()
        else -> userAgent(webViewUa)
    }

    /** Makes a page lay itself out at desktop width even if it asks for the device width. */
    val VIEWPORT_JS = "(function(){var m=document.querySelector('meta[name=viewport]');" +
        "if(!m){m=document.createElement('meta');m.name='viewport';(document.head||document.documentElement).appendChild(m);}" +
        "m.setAttribute('content','width=$VIEWPORT');})()"
}

/** What the browser will and will not load, and what it injects into pages. */
object Web {
    /**
     * Only web pages are opened. A link on a page can point anywhere, and "open in
     * new tab" must not turn `file:`, `content:`, `intent:` or `javascript:` addresses
     * into a way of reading this app's own files or running script in a blank tab.
     */
    /** The most saved pages offered for a new tab. */
    const val MAX_NEW_TAB_CHOICES = 40

    /**
     * Where a new tab may start, as label and address: the profile's start page, then its saved
     * pages. Empty when nothing is saved, since there is then nothing to choose.
     */
    fun newTabChoices(home: String, saved: List<Bookmark>): List<Pair<String, String>> {
        val pages = saved.filter { loadable(it.url) }.take(MAX_NEW_TAB_CHOICES)
        if (pages.isEmpty()) return emptyList()
        return listOf("Halaman awal" to home) + pages.map { b ->
            (b.title.trim().ifEmpty { CookieStore.hostOf(b.url) ?: b.url }).take(60) to b.url
        }
    }

    fun loadable(url: String): Boolean =
        url.startsWith("http://", true) || url.startsWith("https://", true) || url.equals("about:blank", true)

    /**
     * A time zone name safe to put into a script: an IANA name such as "America/Sao_Paulo"
     * or "UTC". Anything else gives "".
     */
    fun zone(s: String?): String {
        val z = s?.trim().orEmpty()
        return if (z.length <= 64 && Regex("[A-Za-z][A-Za-z0-9_+-]*(/[A-Za-z0-9_+-]+){0,2}").matches(z)) z else ""
    }

    /** The time zone in a reply of the proxy test ("OK\nms\ncanonical\njson"), or "". */
    fun zoneOf(checkReply: String): String {
        val r = checkReply.split('\n', limit = 4)
        if (r.size < 4 || r[0] != "OK") return ""
        return try {
            zone(org.json.JSONObject(r[3]).optString("timezone"))
        } catch (_: org.json.JSONException) {
            ""
        }
    }

    @Volatile private var guardSource: String? = null

    /** Sixteen hex digits that follow from [seed] and [purpose] and say nothing about either. */
    private fun derive(seed: Long, purpose: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest("prisma:$purpose:$seed".toByteArray()).take(8).joinToString("") { "%02x".format(it) }

    /**
     * The script run in every page of a profile before the page's own scripts (assets/guard.js
     * with its settings), or null when the profile needs none of it.
     *
     * [rtc] removes WebRTC, which sends UDP straight from the device and would show its real IP
     * past the proxy. [zone] is the time zone pages are shown. [fp] adds the profile's own noise
     * to canvas, WebGL and audio read-outs. The script also covers the blank frames a page makes,
     * where WebView itself does not run it. It closes the usual routes; a page written to detect
     * or get around it can, and web workers are not covered.
     */
    fun guardScript(ctx: android.content.Context, seed: Long, rtc: Boolean, zone: String, fp: Boolean): String? {
        val z = zone(zone)
        if (!rtc && z.isEmpty() && !fp) return null
        val source = guardSource ?: try {
            ctx.assets.open("guard.js").use { it.readBytes().toString(Charsets.UTF_8) }.trim().also { guardSource = it }
        } catch (_: java.io.IOException) {
            return null
        }
        val cfg = org.json.JSONObject().put("key", derive(seed, "key")).put("rtc", rtc).put("tz", z).put("fp", fp).put("seed", derive(seed, "noise"))
        return "$source($cfg);"
    }
}

/** Plans the profiles that "Buat massal" creates. */
object Bulk {
    const val MAX = 5000

    class Plan(val profiles: List<Pair<String, String>>, val bad: List<String>, val proxies: Int, val error: String? = null)

    /**
     * A start page as typed: "x.com" means "https://x.com". Blank stays blank
     * (the default start page).
     */
    fun home(input: String): String {
        val t = input.trim()
        return when {
            t.isEmpty() -> ""
            t.startsWith("http://", true) || t.startsWith("https://", true) -> t
            else -> "https://$t"
        }
    }

    /** The name profiles are numbered under: what was typed, or "Profil". */
    fun name(prefix: String) = prefix.trim().ifEmpty { "Profil" }

    /**
     * Names and proxies of the profiles to create.
     *
     * - No proxies: [count] profiles without a proxy.
     * - Proxies and no count: one profile per proxy.
     * - Both: [count] profiles; proxies are handed out in order and start over
     *   when there are more profiles than proxies, never leaving one without.
     *
     * [normalize] turns a proxy line into its canonical form, "" for "direct",
     * or "ERR ..." when it is not a proxy. [existing] is the highest number already
     * used by a profile named with this prefix ([Db.highestNumber]), so the numbering
     * continues from there.
     */
    fun plan(prefix: String, count: String, proxyLines: String, existing: Long, normalize: (String) -> String): Plan {
        val name = name(prefix)
        val good = ArrayList<String>()
        val bad = ArrayList<String>()
        for (raw in proxyLines.lines()) {
            if (raw.isBlank()) continue
            val canon = normalize(raw.trim())
            // A line that means "no proxy" ("direct", "none") is not a proxy either: profiles asked for
            // with a proxy list must not come out without one.
            if (canon.isEmpty() || canon.startsWith("ERR ") || canon.length > Db.MAX_PROXY) bad.add(raw.trim().take(80)) else good.add(canon)
        }
        val wanted = count.trim()
        val n = when {
            wanted.isEmpty() -> good.size
            else -> wanted.toIntOrNull() ?: return Plan(emptyList(), bad, good.size, "Jumlah profil harus berupa angka.")
        }
        if (wanted.isEmpty() && good.isEmpty()) {
            return Plan(emptyList(), bad, 0, if (bad.isEmpty()) "Isi jumlah profil, atau tempel daftar proxy." else "Tidak ada baris proxy yang valid.")
        }
        if (n < 1) return Plan(emptyList(), bad, good.size, "Jumlah profil minimal 1.")
        if (n > MAX) return Plan(emptyList(), bad, good.size, "Paling banyak $MAX profil sekali buat.")
        // Typed proxies that all failed must not silently become profiles without a proxy.
        if (good.isEmpty() && bad.isNotEmpty()) return Plan(emptyList(), bad, 0, "Tidak ada baris proxy yang valid.")
        val profiles = (0 until n).map { i -> "$name ${existing + i + 1}" to if (good.isEmpty()) "" else good[i % good.size] }
        return Plan(profiles, bad, good.size)
    }

    /**
     * One proxy for each of [n] profiles from the lines typed: handed out in order, starting over
     * when there are fewer proxies than profiles. Without a single valid line nothing is handed out,
     * so a slip cannot strip the proxies off many profiles.
     */
    fun spread(n: Int, proxyLines: String, normalize: (String) -> String): Spread {
        val good = ArrayList<String>()
        val bad = ArrayList<String>()
        for (raw in proxyLines.lines()) {
            if (raw.isBlank()) continue
            val canon = normalize(raw.trim())
            if (canon.isEmpty() || canon.startsWith("ERR ") || canon.length > Db.MAX_PROXY) bad.add(raw.trim().take(80)) else good.add(canon)
        }
        if (good.isEmpty()) return Spread(emptyList(), bad, 0, if (bad.isEmpty()) "Tempel minimal satu proxy." else "Tidak ada baris proxy yang valid.")
        return Spread((0 until n.coerceAtLeast(0)).map { good[it % good.size] }, bad, good.size)
    }
}

/** One stored 2FA key of profile [pid]. [sealed] opens only on this phone and only for that profile (see [Vault]). */
class TotpRow(val id: Long, val pid: Long, val label: String, val sealed: ByteArray, val digits: Int, val period: Int, val algo: String)

/** New proxies for profiles that already exist ("Atur proxy"). */
class Spread(val proxies: List<String>, val bad: List<String>, val given: Int, val error: String? = null)

/** Says how long ago something happened, the way the profile list shows it. */
object Ago {
    private val MONTHS = arrayOf("Jan", "Feb", "Mar", "Apr", "Mei", "Jun", "Jul", "Agu", "Sep", "Okt", "Nov", "Des")
    private const val MINUTE = 60_000L
    private const val HOUR = 60 * MINUTE
    private const val DAY = 24 * HOUR

    /** The day a moment falls on where the user is, counted from 1970. */
    private fun day(at: Long, zone: java.util.TimeZone) = Math.floorDiv(at + zone.getOffset(at), DAY)

    /**
     * "baru saja", "5 menit lalu", "3 jam lalu", "kemarin 14.30", "4 hari lalu", "12 Nov", "12 Nov 2025".
     * A moment the clock says is still to come (the clock was set back since) is given as a date and
     * time, because nothing can be said about how long ago it was.
     */
    fun phrase(thenAt: Long, nowAt: Long, zone: java.util.TimeZone = java.util.TimeZone.getDefault()): String {
        // Kept within a range where two moments can be subtracted without overflowing.
        val then = thenAt.coerceIn(-Db.MAX_TIME, Db.MAX_TIME)
        val now = nowAt.coerceIn(-Db.MAX_TIME, Db.MAX_TIME)
        val c = java.util.Calendar.getInstance(zone).apply { timeInMillis = then }
        fun two(n: Int) = n.toString().padStart(2, '0')
        val clock = "${two(c.get(java.util.Calendar.HOUR_OF_DAY))}.${two(c.get(java.util.Calendar.MINUTE))}"
        val date = "${c.get(java.util.Calendar.DAY_OF_MONTH)} ${MONTHS[c.get(java.util.Calendar.MONTH).coerceIn(0, 11)]}"
        val year = c.get(java.util.Calendar.YEAR)
        if (then - now > MINUTE) return "$date $year $clock"
        val gone = maxOf(0L, now - then)
        if (gone < MINUTE) return "baru saja"
        if (gone < HOUR) return "${gone / MINUTE} menit lalu"
        val days = day(now, zone) - day(then, zone)
        return when {
            days <= 0L -> "${gone / HOUR} jam lalu"
            days == 1L -> "kemarin $clock"
            days < 7L -> "$days hari lalu"
            year == java.util.Calendar.getInstance(zone).apply { timeInMillis = now }.get(java.util.Calendar.YEAR) -> date
            else -> "$date $year"
        }
    }

    /** The line under a profile: how many tabs it holds and when it was last opened. */
    fun line(tabs: Int, lastUsed: Long, latest: Boolean, now: Long, zone: java.util.TimeZone = java.util.TimeZone.getDefault()): String {
        val opened = when {
            lastUsed <= 0L -> "Belum pernah dibuka"
            latest -> "Terakhir dibuka ${phrase(lastUsed, now, zone)}"
            else -> "Dibuka ${phrase(lastUsed, now, zone)}"
        }
        return "$tabs tab · $opened"
    }
}

/** A named, coloured set of profiles. [size] is how many profiles are in it. */
class Group(val id: Long, val name: String, /** Index into the palette's avatar colours. */ val color: Int, val size: Int = 0)

/** Which profiles the list shows, and in which order. */
data class Show(val sort: Sort = Sort.Created, val only: Only = Only.All, /** [ALL], 0 for profiles in no group, or the id of one group. */ val group: Long = ALL) {
    enum class Sort(val label: String, internal val sql: String) {
        Created("Dibuat (terlama dulu)", "p._id"),
        Newest("Dibuat (terbaru dulu)", "p._id DESC"),
        Opened("Terakhir dibuka", "p.opened DESC, p._id"),
        /** By name, with a number at the end counted as a number: "Akun 2" comes before "Akun 10". */
        Name("Nama (A → Z)", "RTRIM(p.name, '0123456789') COLLATE NOCASE, CAST(SUBSTR(p.name, LENGTH(RTRIM(p.name, '0123456789')) + 1) AS INTEGER), p.name, p._id"),
        Tabs("Tab terbanyak", "(SELECT COUNT(*) FROM tabs WHERE tabs.pid = p._id) DESC, p._id"),
        /** Checked and connected first, fastest on top; then slow, unchecked, and not connected. */
        Speed("Proxy tercepat", "CASE p.px_state WHEN 1 THEN 0 WHEN 2 THEN 1 WHEN 0 THEN 2 ELSE 3 END, CASE WHEN p.px_state IN (1, 2) THEN p.px_ms ELSE 0 END, p._id"),
    }

    enum class Only(val label: String, internal val sql: String?) {
        All("Semua profil", null),
        Never("Belum pernah dibuka", "p.last_used <= 0"),
        Tabs("Punya tab", "EXISTS(SELECT 1 FROM tabs WHERE tabs.pid = p._id)"),
        ProxyOff("Proxy dimatikan", "p.proxy <> '' AND p.proxy_on = 0"),
        NoProxy("Tanpa proxy", "p.proxy = ''"),
        Dead("Proxy tidak tersambung", "p.proxy <> '' AND p.px_state = 3"),
        Slow("Proxy lambat", "p.proxy <> '' AND p.px_state = 2"),
    }

    companion object {
        const val ALL = -1L
    }
}

class SavedTab(val url: String, val title: String, /** Shown as a desktop site. */ val desktop: Boolean = false)

class Bookmark(val id: Long, val pid: Long, val title: String, val url: String) {
    /** Shown in every profile. */
    val shared get() = pid == 0L
}

/**
 * App database. Everything the profile list and the backup need lives here, so
 * neither of them has to load a WebView profile.
 *
 * - `profiles`: one row per profile. `last_used` is the clock time it was last opened, for
 *   showing; `opened` puts the profiles in the order they were opened and never goes
 *   backwards, whatever the clock does.
 *   `grp` is the group it is in (0 for none). `px_state`, `px_ms`, `px_cc` and `px_at` are
 *   what the last proxy check found for the proxy the row holds now; they are cleared
 *   whenever the proxy changes.
 * - `groups`: the groups profiles can be put in.
 * - `hosts`: hosts a profile has talked to (used to enumerate its cookies).
 * - `jar`: the profile's cookies as Cookie-Editor JSON. `pending = 1` means the
 *   cookies were imported and still have to be written into the WebView
 *   profile the next time it is opened; `pending = 0` is a snapshot taken when
 *   the profile was last closed.
 * - `trash`: WebView profiles whose data still has to be deleted.
 * - `tabs`: the tabs a profile had open when it was last closed.
 * - `bookmarks`: saved pages. `pid = 0` is shown in every profile, any other
 *   value only in that profile.
 */
class Db private constructor(ctx: Context) : SQLiteOpenHelper(ctx, "lite.db", null, VERSION) {

    companion object {
        @Volatile private var inst: Db? = null
        fun get(ctx: Context): Db = inst ?: synchronized(this) {
            inst ?: Db(ctx.applicationContext).also { inst = it }
        }
        const val DEFAULT_HOME = "https://www.google.com"
        private val seeds = java.security.SecureRandom()

        /** Schema version. Raise it together with a step in [onUpgrade]. */
        const val VERSION = 12
        const val MAX_GROUPS = 200
        private const val GROUPS = "CREATE TABLE IF NOT EXISTS groups(_id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, color INTEGER NOT NULL DEFAULT 0)"
        /** 2FA keys, one row each. `sealed` is the key as [Vault] sealed it; the key itself is never stored. */
        internal val TOTP_SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS totp(_id INTEGER PRIMARY KEY AUTOINCREMENT, pid INTEGER NOT NULL, label TEXT NOT NULL, sealed BLOB NOT NULL, " +
                "digits INTEGER NOT NULL DEFAULT 6, period INTEGER NOT NULL DEFAULT 30, algo TEXT NOT NULL DEFAULT 'SHA1')",
            "CREATE INDEX IF NOT EXISTS totp_pid ON totp(pid)",
        )
        /** The columns that say a proxy has not been checked. */
        private const val UNCHECKED = "px_state = 0, px_ms = 0, px_cc = '', px_at = 0"
        private val CHECK_COLUMNS = listOf("grp INTEGER NOT NULL DEFAULT 0", "px_state INTEGER NOT NULL DEFAULT 0", "px_ms INTEGER NOT NULL DEFAULT 0", "px_cc TEXT NOT NULL DEFAULT ''", "px_at INTEGER NOT NULL DEFAULT 0")
        /** The last moment of the year 9999. Times are kept below it so that adding to them cannot overflow. */
        const val MAX_TIME = 253_402_300_799_999L
        private const val JAR_CHUNK = 200_000
        /**
         * Longest address kept as a bookmark or remembered tab. One row read back
         * from the database cannot exceed about 2 MB, and a `data:` page can be
         * larger than that on its own.
         */
        const val MAX_URL = 8000
        /** Most hosts remembered for one profile. */
        const val MAX_HOSTS = 20_000L
        const val MAX_PROXY = 2000
        private const val TABS =
            "CREATE TABLE IF NOT EXISTS tabs(pid INTEGER NOT NULL, pos INTEGER NOT NULL, url TEXT NOT NULL, title TEXT NOT NULL, " +
                "active INTEGER NOT NULL DEFAULT 0, desktop INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(pid, pos)) WITHOUT ROWID"
        private const val BOOKMARKS =
            "CREATE TABLE IF NOT EXISTS bookmarks(_id INTEGER PRIMARY KEY AUTOINCREMENT, pid INTEGER NOT NULL, title TEXT NOT NULL, url TEXT NOT NULL, UNIQUE(pid, url))"
    }

    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
        try {
            // The write-ahead file is cut back to 1 MB after a burst of writing instead of staying at its largest.
            db.rawQuery("PRAGMA journal_size_limit = 1048576", null).use { it.moveToFirst() }
        } catch (_: android.database.sqlite.SQLiteException) {
            // Only space is lost.
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE profiles(_id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, " +
                "proxy TEXT NOT NULL DEFAULT '', ua TEXT NOT NULL DEFAULT '', home TEXT NOT NULL DEFAULT '', " +
                "last_used INTEGER NOT NULL DEFAULT 0, proxy_on INTEGER NOT NULL DEFAULT 1, desktop INTEGER NOT NULL DEFAULT 0, " +
                "tz_on INTEGER NOT NULL DEFAULT 0, tz TEXT NOT NULL DEFAULT '', fp_on INTEGER NOT NULL DEFAULT 0, fp_seed INTEGER NOT NULL DEFAULT 0, " +
                "opened INTEGER NOT NULL DEFAULT 0, ua_rand INTEGER NOT NULL DEFAULT 0, " + CHECK_COLUMNS.joinToString(", ") + ")"
        )
        db.execSQL(GROUPS)
        db.execSQL("CREATE TABLE hosts(pid INTEGER NOT NULL, host TEXT NOT NULL, PRIMARY KEY(pid, host)) WITHOUT ROWID")
        db.execSQL("CREATE TABLE jar(pid INTEGER PRIMARY KEY, json TEXT NOT NULL, pending INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE trash(name TEXT PRIMARY KEY)")
        db.execSQL(BOOKMARKS)
        db.execSQL(TABS)
        TOTP_SCHEMA.forEach { db.execSQL(it) }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) db.execSQL("ALTER TABLE profiles ADD COLUMN proxy_on INTEGER NOT NULL DEFAULT 1")
        if (oldVersion < 3) db.execSQL(BOOKMARKS)
        if (oldVersion < 4) db.execSQL("ALTER TABLE profiles ADD COLUMN desktop INTEGER NOT NULL DEFAULT 0")
        if (oldVersion < 5) db.execSQL(TABS)
        if (oldVersion < 6) {
            db.execSQL("ALTER TABLE profiles ADD COLUMN tz_on INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE profiles ADD COLUMN tz TEXT NOT NULL DEFAULT ''")
        }
        if (oldVersion < 7) {
            db.execSQL("ALTER TABLE profiles ADD COLUMN fp_on INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE profiles ADD COLUMN fp_seed INTEGER NOT NULL DEFAULT 0")
            // Every existing profile gets a number of its own.
            db.execSQL("UPDATE profiles SET fp_seed = random()")
        }
        // Desktop mode moved from the profile to each tab. Tabs already open keep what their profile had.
        // (A database older than 5 has just been given the tabs table in its new form.)
        if (oldVersion in 5..7) {
            db.execSQL("ALTER TABLE tabs ADD COLUMN desktop INTEGER NOT NULL DEFAULT 0")
            db.execSQL("UPDATE tabs SET desktop = IFNULL((SELECT desktop FROM profiles WHERE profiles._id = tabs.pid), 0)")
        }
        if (oldVersion < 9) {
            db.execSQL("ALTER TABLE profiles ADD COLUMN opened INTEGER NOT NULL DEFAULT 0")
            // Until now the clock time was all there was to order profiles by.
            db.execSQL("UPDATE profiles SET opened = MAX(0, MIN(last_used, $MAX_TIME))")
        }
        if (oldVersion < 10) {
            for (column in CHECK_COLUMNS) db.execSQL("ALTER TABLE profiles ADD COLUMN $column")
            db.execSQL(GROUPS)
        }
        if (oldVersion < 11) TOTP_SCHEMA.forEach { db.execSQL(it) }
        // Added only if it is not there: a second "ADD COLUMN" would fail and leave the app unable to open its data.
        if (oldVersion < 12 && !db.rawQuery("PRAGMA table_info(profiles)", null).use { c ->
                var found = false
                while (c.moveToNext()) if (c.getString(1) == "ua_rand") found = true
                found
            }
        ) db.execSQL("ALTER TABLE profiles ADD COLUMN ua_rand INTEGER NOT NULL DEFAULT 0")
    }

    /** The WHERE and ORDER BY of the list (profiles are `p`) and their arguments: a search of name and proxy, narrowed and ordered by [show]. */
    private fun shown(filter: String, show: Show): Pair<String, Array<String>?> {
        val parts = ArrayList<String>()
        val args = ArrayList<String>()
        if (filter.isNotBlank()) {
            val like = "%" + filter.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
            parts.add("(p.name LIKE ? ESCAPE '\\' OR p.proxy LIKE ? ESCAPE '\\')")
            args.add(like)
            args.add(like)
        }
        show.only.sql?.let { parts.add("($it)") }
        if (show.group != Show.ALL) {
            parts.add("p.grp = ?")
            args.add(show.group.toString())
        }
        val where = if (parts.isEmpty()) "" else " WHERE " + parts.joinToString(" AND ")
        return "$where ORDER BY ${show.sort.sql}" to args.takeIf { it.isNotEmpty() }?.toTypedArray()
    }

    /**
     * Cursor for the list: _id, name, proxy, proxy_on, last_used, number of saved tabs, group name
     * ("" for none), group colour, and the proxy check's state, milliseconds and country.
     * The window loads rows lazily.
     */
    fun query(filter: String, show: Show = Show()): Cursor {
        val (rest, args) = shown(filter, show)
        return readableDatabase.rawQuery(
            "SELECT p._id, p.name, p.proxy, p.proxy_on, p.last_used, (SELECT COUNT(*) FROM tabs WHERE tabs.pid = p._id), " +
                "IFNULL(g.name, ''), IFNULL(g.color, 0), p.px_state, p.px_ms, p.px_cc FROM profiles p LEFT JOIN groups g ON g._id = p.grp$rest", args
        )
    }

    // ---- groups ----

    private fun colour(c: Int) = ((c % 8) + 8) % 8
    private fun groupName(name: String) = name.trim().take(40)

    /** Every group with the number of profiles in it, by name. */
    fun groups(): List<Group> = readableDatabase.rawQuery(
        "SELECT g._id, g.name, g.color, (SELECT COUNT(*) FROM profiles WHERE grp = g._id) FROM groups g ORDER BY g.name COLLATE NOCASE, g._id", null
    ).use { c -> ArrayList<Group>(c.count).apply { while (c.moveToNext()) add(Group(c.getLong(0), c.getString(1), c.getInt(2), c.getInt(3))) } }

    fun group(id: Long): Group? = if (id <= 0) null else readableDatabase.rawQuery("SELECT _id, name, color FROM groups WHERE _id = ?", arrayOf(id.toString())).use {
        if (it.moveToFirst()) Group(it.getLong(0), it.getString(1), it.getInt(2)) else null
    }

    /** The id of the group with this name, whatever its capitals; 0 when there is none. */
    fun groupNamed(name: String): Long =
        readableDatabase.rawQuery("SELECT _id FROM groups WHERE name = ? COLLATE NOCASE ORDER BY _id LIMIT 1", arrayOf(groupName(name))).use { if (it.moveToFirst()) it.getLong(0) else 0L }

    /**
     * Makes a group, or finds the one already called that. Returns 0 when the name is empty
     * or there are already [MAX_GROUPS] of them.
     */
    fun addGroup(name: String, color: Int): Long {
        val n = groupName(name)
        if (n.isEmpty()) return 0
        groupNamed(n).let { if (it != 0L) return it }
        if (readableDatabase.compileStatement("SELECT COUNT(*) FROM groups").simpleQueryForLong() >= MAX_GROUPS) return 0
        return writableDatabase.insertOrThrow("groups", null, ContentValues().apply { put("name", n); put("color", colour(color)) })
    }

    fun updateGroup(id: Long, name: String, color: Int) {
        val n = groupName(name)
        if (n.isEmpty()) return
        writableDatabase.execSQL("UPDATE groups SET name = ?, color = ? WHERE _id = ?", arrayOf<Any>(n, colour(color), id))
    }

    /** Removes a group. Its profiles stay and are in no group afterwards. */
    fun deleteGroup(id: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("UPDATE profiles SET grp = 0 WHERE grp = ?", arrayOf<Any>(id))
            db.execSQL("DELETE FROM groups WHERE _id = ?", arrayOf<Any>(id))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** The group a profile is in, 0 for none. */
    fun groupOf(id: Long): Long =
        readableDatabase.rawQuery("SELECT grp FROM profiles WHERE _id = ?", arrayOf(id.toString())).use { if (it.moveToFirst()) it.getLong(0) else 0L }

    /** Runs [sql], which ends in "IN (", once for every piece of [ids] small enough for one statement. */
    private fun inPieces(ids: Collection<Long>, sql: String, first: List<Any> = emptyList()) {
        if (ids.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (part in ids.chunked(500)) db.execSQL(sql + part.joinToString(",") { "?" } + ")", (first + part).toTypedArray())
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Puts profiles in a group; 0 takes them out of theirs. A group that does not exist counts as none. */
    fun setGroup(ids: Collection<Long>, group: Long) =
        inPieces(ids, "UPDATE profiles SET grp = ? WHERE _id IN (", listOf(if (group(group) == null) 0L else group))

    /** Forgets the tabs of these profiles; each starts from its start page the next time. */
    fun clearTabs(ids: Collection<Long>) = inPieces(ids, "DELETE FROM tabs WHERE pid IN (")

    // ---- proxies of many profiles ----

    /** The different proxies these profiles have, in the order given, without the profiles that have none. */
    fun proxiesOf(ids: Collection<Long>): List<String> {
        val out = LinkedHashSet<String>()
        for (part in ids.chunked(500)) {
            val found = HashMap<Long, String>()
            readableDatabase.rawQuery("SELECT _id, proxy FROM profiles WHERE proxy <> '' AND _id IN (" + part.joinToString(",") { "?" } + ")", part.map { it.toString() }.toTypedArray()).use { c ->
                while (c.moveToNext()) found[c.getLong(0)] = c.getString(1)
            }
            for (id in part) found[id]?.let { out.add(it) }
        }
        return ArrayList(out)
    }

    /** Notes what a check found, on every profile that has this proxy now. */
    fun setCheck(proxy: String, state: Int, ms: Int, country: String, at: Long = System.currentTimeMillis()) {
        if (proxy.isEmpty()) return
        writableDatabase.execSQL(
            "UPDATE profiles SET px_state = ?, px_ms = ?, px_cc = ?, px_at = ? WHERE proxy = ?",
            arrayOf<Any>(state.coerceIn(0, 3), ms.coerceAtLeast(0), ProxyCheck.country(country), at.coerceIn(0, MAX_TIME), proxy)
        )
    }

    /**
     * Gives profiles new proxies, all or none. A profile whose proxy really changes loses the
     * time zone and the check result that belonged to the old one.
     */
    fun setProxies(pairs: List<Pair<Long, String>>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val st = db.compileStatement("UPDATE profiles SET proxy = ?1, tz = '', $UNCHECKED WHERE _id = ?2 AND proxy <> ?1")
            for ((id, proxy) in pairs) {
                st.bindString(1, proxy.take(MAX_PROXY))
                st.bindLong(2, id)
                st.executeUpdateDelete()
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    // ---- 2FA keys -------------------------------------------------------------------------------

    private fun totpRows(where: String, args: Array<String>?): List<TotpRow> =
        readableDatabase.rawQuery("SELECT _id, pid, label, sealed, digits, period, algo FROM totp$where ORDER BY _id", args).use { c ->
            ArrayList<TotpRow>(c.count).apply {
                while (c.moveToNext()) add(TotpRow(c.getLong(0), c.getLong(1), c.getString(2), c.getBlob(3), c.getInt(4), c.getInt(5), c.getString(6)))
            }
        }

    /** The 2FA keys of profile [pid], and of no other. */
    fun totps(pid: Long): List<TotpRow> = totpRows(" WHERE pid = ?", arrayOf(pid.toString()))

    /** Every profile's, for the backup. */
    fun allTotps(): List<TotpRow> = totpRows("", null)

    fun addTotp(pid: Long, label: String, sealed: ByteArray, digits: Int, period: Int, algo: String): Long =
        writableDatabase.insertOrThrow("totp", null, ContentValues().apply {
            put("pid", pid)
            put("label", label.take(Totp.MAX_LABEL))
            put("sealed", sealed)
            put("digits", digits)
            put("period", period)
            put("algo", algo)
        })

    fun renameTotp(pid: Long, id: Long, label: String) {
        writableDatabase.execSQL("UPDATE totp SET label = ? WHERE _id = ? AND pid = ?", arrayOf<Any>(label.take(Totp.MAX_LABEL), id, pid))
    }

    fun deleteTotp(pid: Long, id: Long) {
        writableDatabase.execSQL("DELETE FROM totp WHERE _id = ? AND pid = ?", arrayOf<Any>(id, pid))
    }

    /** Gives profiles the start page [home], "" for the default one; all or none. */
    fun setHomes(ids: List<Long>, home: String) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val st = db.compileStatement("UPDATE profiles SET home = ?1 WHERE _id = ?2")
            for (id in ids) {
                st.bindString(1, home.take(MAX_URL))
                st.bindLong(2, id)
                st.executeUpdateDelete()
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** The profiles that have a proxy, switched on or not. */
    fun proxied(): HashSet<Long> = readableDatabase.rawQuery("SELECT _id FROM profiles WHERE proxy <> ''", null).use { c ->
        HashSet<Long>(c.count * 2).apply { while (c.moveToNext()) add(c.getLong(0)) }
    }

    /** The profile that was opened most recently, or 0 when none has been opened. */
    fun latestOpened(): Long =
        readableDatabase.rawQuery("SELECT _id FROM profiles WHERE opened > 0 ORDER BY opened DESC, _id DESC LIMIT 1", null).use { if (it.moveToFirst()) it.getLong(0) else 0L }

    /** When a profile was last opened, as the clock had it; 0 for never. */
    fun lastUsed(id: Long): Long =
        readableDatabase.rawQuery("SELECT last_used FROM profiles WHERE _id = ?", arrayOf(id.toString())).use { if (it.moveToFirst()) it.getLong(0) else 0L }

    /** Gives a profile that came from a backup the time it was last opened where it came from. */
    fun setLastUsed(id: Long, at: Long) {
        val t = at.coerceIn(0, MAX_TIME)
        writableDatabase.execSQL("UPDATE profiles SET last_used = ?, opened = ? WHERE _id = ?", arrayOf<Any>(t, t, id))
    }

    /** Ids of the profiles the list shows, in list order. */
    fun ids(filter: String, show: Show = Show()): List<Long> {
        val (rest, args) = shown(filter, show)
        return readableDatabase.rawQuery("SELECT p._id FROM profiles p$rest", args).use { c ->
            ArrayList<Long>(c.count).apply { while (c.moveToNext()) add(c.getLong(0)) }
        }
    }

    fun count(): Long = readableDatabase.compileStatement("SELECT COUNT(*) FROM profiles").simpleQueryForLong()

    /**
     * The highest profile number handed out so far. New default names continue from
     * here; counting the profiles instead would repeat a name after one was deleted.
     */
    fun lastId(): Long = readableDatabase.compileStatement("SELECT IFNULL(MAX(_id), 0) FROM profiles").simpleQueryForLong()

    /**
     * The highest N among the profiles named "[prefix] N" that exist now, or 0.
     *
     * New profiles are numbered after this, not after the last row id: ids are never used
     * twice, so after deleting profiles they run ahead of what the list shows, and profiles
     * that came from a backup have ids that say nothing about their names.
     */
    fun highestNumber(prefix: String): Long {
        val start = "$prefix "
        var top = 0L
        readableDatabase.rawQuery("SELECT name FROM profiles WHERE substr(name, 1, ?) = ?", arrayOf(start.length.toString(), start)).use { c ->
            while (c.moveToNext()) {
                val rest = c.getString(0).substring(start.length)
                // Plain digits only, and few enough that adding to them cannot overflow.
                if (rest.isEmpty() || rest.length > 12 || !rest.all { it in '0'..'9' }) continue
                top = maxOf(top, rest.toLong())
            }
        }
        return top
    }

    fun profile(id: Long): Profile? =
        readableDatabase.rawQuery("SELECT _id, name, proxy, ua, home, proxy_on, desktop, tz_on, tz, fp_on, fp_seed, ua_rand FROM profiles WHERE _id = ?", arrayOf(id.toString())).use {
            if (it.moveToFirst()) Profile(
                it.getLong(0), it.getString(1), it.getString(2), it.getString(3), it.getString(4), it.getInt(5) != 0, it.getInt(6) != 0, it.getInt(7) != 0, it.getString(8),
                it.getInt(9) != 0, it.getLong(10), it.getInt(11) != 0
            ) else null
        }

    fun insert(name: String, proxy: String, ua: String = "", home: String = "", proxyOn: Boolean = true): Long =
        // Throws when the row cannot be written (full disk), instead of quietly returning -1.
        writableDatabase.insertOrThrow("profiles", null, values(name, proxy, ua, home).apply {
            put("proxy_on", if (proxyOn) 1 else 0)
            put("fp_seed", seeds.nextLong())
        })

    fun setProxyOn(id: Long, on: Boolean) {
        writableDatabase.execSQL("UPDATE profiles SET proxy_on = ? WHERE _id = ?", arrayOf<Any>(if (on) 1 else 0, id))
    }

    fun setUaRandom(id: Long, on: Boolean) {
        writableDatabase.execSQL("UPDATE profiles SET ua_rand = ? WHERE _id = ?", arrayOf<Any>(if (on) 1 else 0, id))
    }

    fun setFpOn(id: Long, on: Boolean) {
        writableDatabase.execSQL("UPDATE profiles SET fp_on = ? WHERE _id = ?", arrayOf<Any>(if (on) 1 else 0, id))
    }

    /** Gives the profile the fingerprint number it had on the device a backup came from. */
    fun setFpSeed(id: Long, seed: Long) {
        writableDatabase.execSQL("UPDATE profiles SET fp_seed = ? WHERE _id = ?", arrayOf<Any>(seed, id))
    }

    fun setTzOn(id: Long, on: Boolean) {
        writableDatabase.execSQL("UPDATE profiles SET tz_on = ? WHERE _id = ?", arrayOf<Any>(if (on) 1 else 0, id))
    }

    /** Remembers the time zone detected for the profile's proxy. */
    fun setTz(id: Long, zone: String) {
        writableDatabase.execSQL("UPDATE profiles SET tz = ? WHERE _id = ?", arrayOf<Any>(Web.zone(zone), id))
    }

    fun setDesktop(id: Long, on: Boolean) {
        writableDatabase.execSQL("UPDATE profiles SET desktop = ? WHERE _id = ?", arrayOf<Any>(if (on) 1 else 0, id))
    }

    fun update(id: Long, name: String, proxy: String, ua: String, home: String) {
        // What a check found belongs to the proxy it tried.
        writableDatabase.execSQL("UPDATE profiles SET $UNCHECKED WHERE _id = ? AND proxy <> ?", arrayOf<Any>(id, proxy.take(MAX_PROXY)))
        writableDatabase.update("profiles", values(name, proxy, ua, home), "_id = ?", arrayOf(id.toString()))
    }

    // Lengths are bounded so that no profile row can outgrow what a cursor can read back.
    private fun values(name: String, proxy: String, ua: String, home: String) = ContentValues().apply {
        put("name", name.take(200))
        put("proxy", proxy.take(MAX_PROXY))
        put("ua", ua.take(1000))
        put("home", home.take(MAX_URL))
    }

    /**
     * Notes that a profile is being opened. It becomes the most recently opened one even when
     * the clock has been set back since another profile was opened.
     */
    fun touch(id: Long, now: Long = System.currentTimeMillis()) {
        val t = now.coerceIn(1, MAX_TIME)
        writableDatabase.execSQL(
            "UPDATE profiles SET last_used = ?1, opened = MAX(?1, (SELECT IFNULL(MAX(opened), 0) FROM profiles) + 1) WHERE _id = ?2",
            arrayOf<Any>(t, id)
        )
    }

    /** Removes the rows and queues the WebView profile's data for deletion. */
    fun delete(id: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val arg = arrayOf(id.toString())
            db.delete("profiles", "_id = ?", arg)
            db.delete("hosts", "pid = ?", arg)
            db.delete("jar", "pid = ?", arg)
            db.delete("bookmarks", "pid = ?", arg)
            db.delete("tabs", "pid = ?", arg)
            db.delete("totp", "pid = ?", arg)
            db.execSQL("INSERT OR IGNORE INTO trash(name) VALUES(?)", arrayOf(webName(id)))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Removes many profiles at once, all or none, and queues their WebView data for deletion. */
    fun deleteMany(ids: Collection<Long>) {
        if (ids.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            val trash = db.compileStatement("INSERT OR IGNORE INTO trash(name) VALUES(?)")
            // SQLite accepts a limited number of values per statement, so the ids go in pieces.
            for (part in ids.chunked(500)) {
                val marks = part.joinToString(",") { "?" }
                val args = part.map { it as Any }.toTypedArray()
                db.execSQL("DELETE FROM profiles WHERE _id IN ($marks)", args)
                for (table in listOf("hosts", "jar", "bookmarks", "tabs", "totp")) db.execSQL("DELETE FROM $table WHERE pid IN ($marks)", args)
                for (id in part) {
                    trash.bindString(1, webName(id))
                    trash.executeInsert()
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Replaces the remembered tabs of [pid]; [active] is the index of the tab on screen. */
    fun saveTabs(pid: Long, list: List<SavedTab>, active: Int) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("tabs", "pid = ?", arrayOf(pid.toString()))
            val current = list.getOrNull(active)
            list.filter { it.url.length <= MAX_URL }.forEachIndexed { i, t ->
                db.execSQL(
                    "INSERT INTO tabs(pid, pos, url, title, active, desktop) VALUES(?, ?, ?, ?, ?, ?)",
                    arrayOf<Any>(pid, i, t.url, t.title.take(300), if (t === current) 1 else 0, if (t.desktop) 1 else 0)
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** The remembered tabs of [pid], in order, and the index of the one that was on screen. */
    fun tabs(pid: Long): Pair<List<SavedTab>, Int> =
        readableDatabase.rawQuery("SELECT url, title, active, desktop FROM tabs WHERE pid = ? ORDER BY pos", arrayOf(pid.toString())).use { c ->
            val list = ArrayList<SavedTab>()
            var active = 0
            while (c.moveToNext()) {
                if (c.getInt(2) != 0) active = list.size
                list.add(SavedTab(c.getString(0), c.getString(1), c.getInt(3) != 0))
            }
            list to active
        }

    /** Bookmarks visible in profile [pid]: its own and the shared ones, by title. */
    fun bookmarks(pid: Long): List<Bookmark> = readableDatabase.rawQuery(
        "SELECT _id, pid, title, url FROM bookmarks WHERE pid = 0 OR pid = ? ORDER BY title COLLATE NOCASE, _id", arrayOf(pid.toString())
    ).use { c ->
        ArrayList<Bookmark>().apply { while (c.moveToNext()) add(Bookmark(c.getLong(0), c.getLong(1), c.getString(2), c.getString(3))) }
    }

    /** Bookmarks stored for exactly [pid] (0 = the shared list). */
    fun ownBookmarks(pid: Long): List<Bookmark> = readableDatabase.rawQuery(
        "SELECT _id, pid, title, url FROM bookmarks WHERE pid = ? ORDER BY _id", arrayOf(pid.toString())
    ).use { c ->
        ArrayList<Bookmark>().apply { while (c.moveToNext()) add(Bookmark(c.getLong(0), c.getLong(1), c.getString(2), c.getString(3))) }
    }

    fun findBookmark(pid: Long, url: String): Bookmark? = bookmarks(pid).firstOrNull { it.url == url }

    /** Saves a page; [pid] 0 shares it with every profile. Saving the same page again updates its title. */
    fun addBookmark(pid: Long, title: String, url: String) {
        if (url.isEmpty() || url.length > MAX_URL) return
        val name = title.trim().take(300).ifEmpty { url }
        val db = writableDatabase
        // Two statements instead of an upsert, which SQLite on Android 8-10 does not have.
        db.execSQL("UPDATE bookmarks SET title = ? WHERE pid = ? AND url = ?", arrayOf<Any>(name, pid, url))
        db.execSQL("INSERT OR IGNORE INTO bookmarks(pid, title, url) VALUES(?, ?, ?)", arrayOf<Any>(pid, name, url))
    }

    fun deleteBookmark(id: Long) {
        writableDatabase.delete("bookmarks", "_id = ?", arrayOf(id.toString()))
    }

    fun trash(): List<String> = readableDatabase.rawQuery("SELECT name FROM trash", null).use { c ->
        ArrayList<String>().apply { while (c.moveToNext()) add(c.getString(0)) }
    }

    fun untrash(name: String) {
        writableDatabase.delete("trash", "name = ?", arrayOf(name))
    }

    fun untrashMany(names: Collection<String>) {
        if (names.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            val st = db.compileStatement("DELETE FROM trash WHERE name = ?")
            for (n in names) {
                st.bindString(1, n)
                st.executeUpdateDelete()
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun hosts(pid: Long): List<String> =
        readableDatabase.rawQuery("SELECT host FROM hosts WHERE pid = ?", arrayOf(pid.toString())).use { c ->
            ArrayList<String>().apply { while (c.moveToNext()) add(c.getString(0)) }
        }

    fun addHosts(pid: Long, hosts: Collection<String>) {
        if (hosts.isEmpty()) return
        val db = writableDatabase
        // Every remembered host costs a cookie lookup at each snapshot, and a page can make up any number of them.
        val room = MAX_HOSTS - android.database.DatabaseUtils.longForQuery(db, "SELECT COUNT(*) FROM hosts WHERE pid = ?", arrayOf(pid.toString()))
        if (room <= 0) return
        @Suppress("NAME_SHADOWING") val hosts = if (hosts.size > room) hosts.take(room.toInt()) else hosts
        db.beginTransaction()
        try {
            val st = db.compileStatement("INSERT OR IGNORE INTO hosts(pid, host) VALUES(?, ?)")
            for (h in hosts) {
                st.bindLong(1, pid)
                st.bindString(2, h)
                st.executeInsert()
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun clearHosts(pid: Long) {
        writableDatabase.delete("hosts", "pid = ?", arrayOf(pid.toString()))
    }

    /** Returns (json, pending) or null. */
    /**
     * The profile's cookies as JSON, and whether they still have to be written into WebView.
     * Read in pieces: a single cursor row cannot hold more than about 2 MB, and a
     * profile with thousands of cookies can exceed that.
     */
    fun jar(pid: Long): Pair<String, Boolean>? {
        val arg = arrayOf(pid.toString())
        // The text is read in pieces. They must all come from the same version of the row: another
        // thread replacing or deleting it in between (a backup runs while the app is in use) would
        // otherwise give half of one jar and half of another.
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            val (length, pending) = db.rawQuery("SELECT length(json), pending FROM jar WHERE pid = ?", arg).use {
                if (!it.moveToFirst()) return null
                it.getLong(0) to (it.getInt(1) != 0)
            }
            val json = StringBuilder(minOf(length, Int.MAX_VALUE.toLong()).toInt())
            var at = 1L
            while (at <= length) {
                db.rawQuery("SELECT substr(json, $at, $JAR_CHUNK) FROM jar WHERE pid = ?", arg).use {
                    if (it.moveToFirst()) json.append(it.getString(0))
                }
                at += JAR_CHUNK
            }
            db.setTransactionSuccessful()
            return json.toString() to pending
        } finally {
            db.endTransaction()
        }
    }

    fun setJar(pid: Long, json: String, pending: Boolean) {
        writableDatabase.execSQL(
            "INSERT OR REPLACE INTO jar(pid, json, pending) VALUES(?, ?, ?)",
            arrayOf<Any>(pid, json, if (pending) 1 else 0)
        )
    }
}
