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
