package app.lite.container

import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Tries many proxies at once and says which answer. Each proxy is asked for one small page
 * (ip-api.com, the same request as "Tes proxy"), a few at a time, so hundreds of them take
 * minutes instead of an hour and a dead one cannot hold up the rest.
 */
object ProxyCheck {
    const val UNKNOWN = 0
    const val OK = 1
    const val SLOW = 2
    const val DEAD = 3

    /** An answer that took this long or longer counts as slow. */
    const val SLOW_MS = 3000
    const val TIMEOUT_MS = 12000
    const val WORKERS = 8

    /** Asks one proxy; the reply is that of [Core.check]. Replaced in tests, which must not touch the network. */
    @Volatile var probe: (String, Int) -> String = { proxy, timeout -> Native.check(proxy, timeout) }

    class Result(val state: Int, val ms: Int, val country: String)

    /** A two-letter country code, or "" for anything else. */
    fun country(s: String?): String {
        val t = s?.trim().orEmpty()
        return if (t.length == 2 && t.all { it in 'A'..'Z' || it in 'a'..'z' }) t.uppercase() else ""
    }

    /** What a reply of [Core.check] says about the proxy. Anything that is not a clean success is "not connected". */
    fun read(reply: String?): Result {
        val r = reply.orEmpty().split('\n', limit = 4)
        if (r.size != 4 || r[0] != "OK") return Result(DEAD, 0, "")
        val ms = r[1].trim().toLongOrNull()?.coerceIn(0, Int.MAX_VALUE.toLong())?.toInt() ?: return Result(DEAD, 0, "")
        val cc = try {
            country(JSONObject(r[3]).optString("countryCode"))
        } catch (_: Exception) {
            ""
        }
        return Result(if (ms >= SLOW_MS) SLOW else OK, ms, cc)
    }

    /** "320 ms" below a second, "4,2 dtk" from there on. */
    private fun took(ms: Int) = if (ms < 1000) "$ms ms" else "${ms / 1000},${ms % 1000 / 100} dtk"

    /** The few words the profile list shows in front of the proxy; "" when it has not been checked. */
    fun label(state: Int, ms: Int, country: String): String {
        val cc = country(country)
        return when (state) {
            OK -> listOf(cc, took(ms.coerceAtLeast(0))).filter { it.isNotEmpty() }.joinToString(" · ")
            SLOW -> listOf("Lambat", cc, took(ms.coerceAtLeast(0))).filter { it.isNotEmpty() }.joinToString(" · ")
            DEAD -> "Tidak tersambung"
            else -> ""
        }
    }

    /** A check that is under way. */
    class Run internal constructor(private val onDone: () -> Unit) {
        private val stopped = AtomicBoolean(false)
        private val finished = AtomicBoolean(false)
        val cancelled get() = stopped.get()

        /** Stops handing out proxies and reports the end at once; probes already under way are left to time out unreported. */
        fun cancel() {
            stopped.set(true)
            finish()
        }

        internal fun finish() {
            if (finished.compareAndSet(false, true)) onDone()
        }
    }

    /**
     * Checks [proxies], each once. [onEach] is called for every proxy that was checked and [onDone]
     * exactly once at the end, both on a background thread.
     */
    fun start(proxies: List<String>, onEach: (String, Result) -> Unit, onDone: () -> Unit): Run {
        val run = Run(onDone)
        if (proxies.isEmpty()) {
            run.finish()
            return run
        }
        val next = AtomicInteger(0)
        val workers = minOf(WORKERS, proxies.size)
        val left = AtomicInteger(workers)
        repeat(workers) {
            thread(isDaemon = true, name = "proxy-check") {
                try {
                    while (!run.cancelled) {
                        val i = next.getAndIncrement()
                        if (i >= proxies.size) break
                        val result = try {
                            read(probe(proxies[i], TIMEOUT_MS))
                        } catch (_: Throwable) {
                            Result(DEAD, 0, "")
                        }
                        if (run.cancelled) break
                        try {
                            onEach(proxies[i], result)
                        } catch (_: RuntimeException) {
                            // One result that could not be noted must not end the whole check.
                        }
                    }
                } finally {
                    if (left.decrementAndGet() == 0) run.finish()
                }
            }
        }
        return run
    }
}
