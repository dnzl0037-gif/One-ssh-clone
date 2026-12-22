package hev.htproxy

/**
 * Default JNI wrapper class expected by heiher/hev-socks5-tunnel.
 * Native methods are registered by libhev-socks5-tunnel.so (hev-jni.c).
 */
object TProxyService {
    @Volatile
    var isNativeLoaded: Boolean = false
        private set

    init {
        isNativeLoaded = try {
            System.loadLibrary("hev-socks5-tunnel")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    @JvmStatic
    external fun TProxyStartService(configPath: String, fd: Int)

    @JvmStatic
    external fun TProxyStopService()

    @JvmStatic
    external fun TProxyGetStats(): LongArray

    fun startSafely(configPath: String, fd: Int): Boolean {
        if (!isNativeLoaded) return false
        return try {
            TProxyStartService(configPath, fd)
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    fun stopSafely() {
        if (!isNativeLoaded) return
        try {
            TProxyStopService()
        } catch (_: UnsatisfiedLinkError) {
            // Library missing in non-NDK build
        }
    }

    fun getStatsSafely(): LongArray {
        if (!isNativeLoaded) return longArrayOf(0L, 0L, 0L, 0L)
        return try {
            TProxyGetStats()
        } catch (_: UnsatisfiedLinkError) {
            longArrayOf(0L, 0L, 0L, 0L)
        }
    }
}
