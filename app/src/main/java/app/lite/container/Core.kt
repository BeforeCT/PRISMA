package app.lite.container

/** JNI bridge to the Rust core (libprismacore.so). */
object Core {
    init {
        System.loadLibrary("prismacore")
    }

    /** Starts a local forwarder for [proxy]; returns its port on 127.0.0.1, or -1 if the string is invalid. */
    @JvmStatic external fun start(proxy: String): Int

    @JvmStatic external fun stop(port: Int)

    /** Canonical proxy URL, "" for direct, or "ERR message". */
    @JvmStatic external fun normalize(proxy: String): String

    /** "OK\nms\ncanonical\njson" or "ERR\nmessage". Blocks; call off the main thread. */
    @JvmStatic external fun check(proxy: String, timeoutMs: Int): String
    /** Like [start], listening on loopback address [host] (127.x.y.z) instead of 127.0.0.1. */
    @JvmStatic external fun startOn(proxy: String, host: String): Int
}

/**
 * The same calls for the screens. If the native library is not in this install
 * (an APK built for another processor, or a broken install), every call says so
 * instead of ending the app with a link error.
 */
object Native {
    const val MISSING = "Pustaka inti aplikasi tidak termuat. Pasang ulang Prisma dengan APK arm64 atau universal."
    /** Returned by [start] when the library is missing. */
    const val NO_LIBRARY = -2

    /**
     * The address of this device the forwarders of this run listen on. Any app on the phone can
     * connect to a loopback port, and one that found a forwarder could send its own traffic through
     * the user's proxy. A random address out of 127.0.0.0/8 cannot be found by scanning ports.
     */
    val host: String by lazy {
        val rnd = java.security.SecureRandom()
        var picked = "127.0.0.1"
        for (attempt in 0 until 4) {
            val h = "127.${1 + rnd.nextInt(254)}.${rnd.nextInt(256)}.${1 + rnd.nextInt(254)}"
            try {
                java.net.ServerSocket(0, 1, java.net.InetAddress.getByAddress(h.split('.').map { it.toInt().toByte() }.toByteArray())).close()
                picked = h
                break
            } catch (_: java.io.IOException) {
                // A system that only answers on 127.0.0.1.
            }
        }
        picked
    }

    /**
     * Starts the forwarder of a profile and returns its port on [host]. Text that means "no proxy"
     * ("direct", "none") is refused: a forwarder without a proxy behind it would send the profile's
     * traffic straight out while the profile is shown as proxied.
     */
    fun start(proxy: String): Int = try {
        val canon = Core.normalize(proxy)
        if (canon.isEmpty() || canon.startsWith("ERR ")) -1 else Core.startOn(proxy, host)
    } catch (_: LinkageError) {
        NO_LIBRARY
    }

    fun stop(port: Int) {
        try {
            Core.stop(port)
        } catch (_: LinkageError) {
        }
    }

    fun normalize(proxy: String): String = try {
        Core.normalize(proxy)
    } catch (_: LinkageError) {
        "ERR $MISSING"
    }

    fun check(proxy: String, timeoutMs: Int): String = try {
        Core.check(proxy, timeoutMs)
    } catch (_: LinkageError) {
        "ERR\n$MISSING"
    }
}
