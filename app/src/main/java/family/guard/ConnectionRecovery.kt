package family.guard

/** Retry only the connection. Media consent and sessions are never restored here. */
class ConnectionRecovery {
    private var attempts = 0
    var blocked: Boolean = false
        private set

    fun nextDelay(registered: Boolean, visible: Boolean, enabled: Boolean): Long? {
        if (!registered || !visible || !enabled || blocked) return null
        val seconds = longArrayOf(2, 4, 8, 16, 30)[attempts.coerceAtMost(4)]
        attempts = (attempts + 1).coerceAtMost(5)
        return seconds * 1000
    }

    fun connected() { attempts = 0; blocked = false }
    fun stopRetrying() { blocked = true }
    fun manualRetry() { attempts = 0; blocked = false }
}
