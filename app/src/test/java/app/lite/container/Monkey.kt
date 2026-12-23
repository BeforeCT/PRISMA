package app.lite.container

import android.app.Activity
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog
import java.util.Random

/** Shared pieces of the tests that poke at screens: finding views, random text, random presses. */
object Monkey {
    fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** When [idle] was entered by [run], in real time; 0 while it is not in it. */
    @Volatile private var idling = 0L

    private fun field(o: Any, name: String): Any? {
        var c: Class<*>? = o.javaClass
        while (c != null) {
            try {
                return c.getDeclaredField(name).apply { isAccessible = true }.get(o)
            } catch (_: NoSuchFieldException) {
                c = c.superclass
            }
        }
        return "?"
    }

    private fun describe(o: Any?, depth: Int = 0): String {
        if (o == null) return "null"
        val pad = "  ".repeat(depth + 1)
        val out = StringBuilder(o.javaClass.name)
        if (o is android.animation.Animator) {
            out.append(" duration=${o.duration} delay=${o.startDelay} started=${o.isStarted} running=${o.isRunning} paused=${o.isPaused}")
            if (o is android.animation.ValueAnimator) out.append(" repeat=${o.repeatCount} startTime=${field(o, "mStartTime")} fraction=${o.animatedFraction} values=${o.values?.joinToString { it.propertyName ?: "-" }}")
            if (o is android.animation.ObjectAnimator) out.append(" target=${o.target?.javaClass?.name}")
            out.append(" listeners=${o.listeners?.joinToString { it.javaClass.name }}")
            if (o is android.animation.AnimatorSet) for (child in o.childAnimations) out.append("\n$pad").append(describe(child, depth + 1))
        }
        return out.toString()
    }

    /**
     * Keeps the things being animated alive until [run] is over, and stops a group of animations
     * that has already lost one. Android 8 (API 26) holds what an animation changes only weakly.
     * When a pressed row's highlight is thrown away mid-fade (its dialog was closed) and the
     * garbage collector takes it, the fade stops itself but the group it belongs to never ends,
     * and it asks for a new frame for ever: [idle] then never returns. Whether that happens
     * depends on when the collector runs, which is why such a run hung only now and then.
     */
    private fun settle(handler: Any?, keep: MutableList<Any>) {
        if (handler == null) return
        fun alive(a: Any?): Boolean = when (a) {
            is android.animation.AnimatorSet -> a.childAnimations.map { alive(it) }.all { it }
            is android.animation.ObjectAnimator -> a.target?.also { keep.add(it) } != null
            else -> true
        }
        try {
            for (c in ArrayList(field(handler, "mAnimationCallbacks") as List<*>)) if (!alive(c)) (c as? android.animation.Animator)?.cancel()
        } catch (_: ClassCastException) {
        }
    }

    /**
     * Watches [run] from a second thread. A screen that never stops asking for frames keeps
     * [idle] from returning; when that has lasted a minute this writes what is being animated
     * to build/monkey-anim.log, so a run that never ends says why.
     */
    private fun watch(handler: Any?) = Thread {
        while (true) {
            Thread.sleep(5000)
            val since = idling
            if (since != 0L && System.currentTimeMillis() - since > 60_000 && handler != null) {
                val text = StringBuilder("idle() has not returned for a minute. Clock ${android.os.SystemClock.uptimeMillis()} ms. Animation callbacks:\n")
                try {
                    for (c in ArrayList(field(handler, "mAnimationCallbacks") as List<*>)) text.append("- ").append(describe(c)).append('\n')
                } catch (e: Exception) {
                    text.append("could not read them: $e\n")
                }
                java.io.File("build/monkey-anim.log").writeText(text.toString())
                return@Thread
            }
        }
    }.apply { isDaemon = true; start() }
    fun content(a: Activity): View = a.findViewById(android.R.id.content)
    fun dialog() = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }

    fun <T : View> all(root: View, type: Class<T>, out: ArrayList<T> = ArrayList()): List<T> {
        if (root.visibility != View.VISIBLE) return out
        if (type.isInstance(root)) out.add(type.cast(root)!!)
        if (root is ViewGroup) for (i in 0 until root.childCount) all(root.getChildAt(i), type, out)
        return out
    }

    fun texts(root: View) = all(root, TextView::class.java).map { it.text.toString() }.filter { it.isNotEmpty() }

    fun clickables(root: View, out: ArrayList<View> = ArrayList()): List<View> {
        if (root.visibility != View.VISIBLE) return out
        if (root.hasOnClickListeners() && root.isEnabled) out.add(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) clickables(root.getChildAt(i), out)
        return out
    }

    fun label(v: View): String = (v.contentDescription?.toString() ?: "") + " " + texts(v).joinToString(" ")

    private val atoms = listOf(
        ":", "@", "[", "]", "/", "//", "://", ".", "%", "%zz", "%41", "#", "?", " ", "\t", "\n", "\u0000", "é", "😀", "\uD83D", "\uDE00", "\u202E", "\u00A0",
        "a", "Z", "0", "9", "65535", "65536", "0.0.0.0", "::1", "socks5", "http", "https", "socks4", "direct", "none", "user", "pass", "-", "_", "\\",
        "\"", "'", "{", "}", ",", ";", "=", "&", "\r", "host.example", "127.0.0.1", "8080", "<", ">", "|", "*", "\ud83d\ude00", "name", "value", "Secure",
        "HttpOnly", "Path", "Domain", "expires", "true", "null", "TRUE", "FALSE", "filename", "attachment", "data:", "blob:", "base64", "x.com",
    )

    /** Text built from the pieces parsers care about, plus the characters that usually break them. */
    fun junk(rnd: Random, max: Int = 24) = buildString { repeat(rnd.nextInt(max)) { append(atoms[rnd.nextInt(atoms.size)]) } }

    /** A backup folder that is a plain directory, with switches for the ways a real one lets you down. */
    class DirFolder(val dir: java.io.File) : AutoBackup.Folder {
        /** Bytes that can be written before the "disk" is full; -1 for no limit. */
        var failAfter = -1L
        /** Reading a file back gives it with one byte changed. */
        var corruptRead = false
        var failDelete = false
        var failCreate = false

        override fun list() = (dir.listFiles() ?: emptyArray()).filter { it.isFile }.map { AutoBackup.Entry(it.name, it) }

        override fun create(name: String): AutoBackup.Entry {
            if (failCreate) throw java.io.FileNotFoundException("no such folder")
            val f = java.io.File(dir, name)
            f.createNewFile()
            return AutoBackup.Entry(name, f)
        }

        override fun write(e: AutoBackup.Entry): java.io.OutputStream {
            val out = java.io.FileOutputStream(e.ref as java.io.File)
            val limit = failAfter
            if (limit < 0) return out
            return object : java.io.OutputStream() {
                var n = 0L
                override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
                override fun write(b: ByteArray, off: Int, len: Int) {
                    val room = (limit - n).coerceAtLeast(0).toInt()
                    if (len > room) {
                        out.write(b, off, room)
                        n = limit
                        throw java.io.IOException("No space left on device")
                    }
                    out.write(b, off, len)
                    n += len
                }
                override fun close() = out.close()
            }
        }

        override fun read(e: AutoBackup.Entry): java.io.InputStream {
            val bytes = (e.ref as java.io.File).readBytes()
            if (corruptRead && bytes.size > 100) bytes[bytes.size / 2] = (bytes[bytes.size / 2] + 1).toByte()
            return java.io.ByteArrayInputStream(bytes)
        }

        override fun delete(e: AutoBackup.Entry) {
            if (failDelete || !(e.ref as java.io.File).delete()) throw java.io.IOException("cannot delete")
        }
    }

    val AUTO_NAME = Regex("prisma-otomatis-\\d{8}-\\d{6}(-\\d+)?\\.lcb")

    class FakeCookies(n: Int) : CookieSource {
        val jar = ArrayList<Ck>().apply { repeat(n) { add(Ck("c$it", "value-$it", if (it % 3 == 0) ".x.com" else ".site${it % 50}.example", secure = it % 2 == 0)) } }
        override fun list(extraUrl: String?): List<Ck> = jar.sortedWith(compareBy({ it.site }, { it.host }, { it.name }))
        override fun delete(ck: Ck) { jar.removeAll { it.key == ck.key } }
        override fun setAll(list: List<Ck>) { list.forEach { n -> jar.removeAll { it.key == n.key }; jar.add(n) } }
        override fun deleteAll(done: () -> Unit) { jar.clear(); done() }
        override fun applyPending() {}
        override fun snapshot(extraUrl: String?) {}
        override fun flush() {}
    }

    /**
     * Presses random controls, types random text, taps and long-presses list rows, and closes
     * sheets at random. Controls whose label contains one of [skip] are left alone. Returns the
     * number of presses made.
     */
    fun run(activity: Activity, steps: Int, seed: Long, skip: List<String>): Int {
        val handler = try {
            Class.forName("android.animation.AnimationHandler").getMethod("getInstance").invoke(null)
        } catch (_: Exception) {
            null
        }
        val keep = ArrayList<Any>()
        watch(handler)
        val rnd = Random(seed)
        var presses = 0
        repeat(steps) {
            if (activity.isFinishing) return presses
            val dlg = dialog()
            val root = if (dlg != null && rnd.nextInt(6) != 0) dlg.window!!.decorView else content(activity)
            when (rnd.nextInt(12)) {
                0 -> dlg?.dismiss()
                1, 2 -> all(root, EditText::class.java).let { e -> if (e.isNotEmpty()) e[rnd.nextInt(e.size)].setText(if (rnd.nextBoolean()) junk(rnd) else rnd.nextInt(60).toString()) }
                3 -> all(content(activity), ListView::class.java).firstOrNull()?.let { list ->
                    val n = list.adapter?.count ?: 0
                    if (n > 0 && dlg == null) {
                        val pos = rnd.nextInt(n)
                        if (rnd.nextBoolean()) list.onItemLongClickListener?.onItemLongClick(list, null, pos, list.adapter.getItemId(pos))
                        else list.onItemClickListener?.onItemClick(list, null, pos, list.adapter.getItemId(pos))
                    }
                }
                else -> {
                    val c = clickables(root).filter { v -> skip.none { label(v).contains(it) } }
                    if (c.isNotEmpty()) {
                        val v = c[rnd.nextInt(c.size)]
                        // The last line of this file names the press a run that never came back was on.
                        java.io.File("build/monkey.log").appendText("${activity.javaClass.simpleName} sdk=${android.os.Build.VERSION.SDK_INT} seed=$seed press=$presses dialog=${dlg != null} '${label(v)}'\n")
                        v.performClick()
                        presses++
                    }
                }
            }
            settle(handler, keep)
            idling = System.currentTimeMillis()
            idle()
            idling = 0L
        }
        return presses
    }
}
