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
                        c[rnd.nextInt(c.size)].performClick()
                        presses++
                    }
                }
            }
            idle()
        }
        return presses
    }
}
