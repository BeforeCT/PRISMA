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

    fun start(proxy: String): Int = try {
        Core.start(proxy)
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
