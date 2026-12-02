package family.guard

import org.junit.Assert.*
import org.junit.Test

class ConnectionRecoveryTest {
    @Test fun repeatedNetworkLossUsesBoundedBackoff() {
        val policy = ConnectionRecovery()
        val delays = (1..9).map { policy.nextDelay(registered = true, visible = true, enabled = true) }
        assertEquals(listOf(2000L, 4000L, 8000L, 16000L, 30000L, 30000L, 30000L, 30000L, 30000L), delays)
    }
    @Test fun pausedBackgroundAndUnregisteredAppsDoNotRetryOrConsumeAttempts() {
        val policy = ConnectionRecovery()
        assertNull(policy.nextDelay(registered = true, visible = false, enabled = true))
        assertNull(policy.nextDelay(registered = false, visible = true, enabled = true))
        assertNull(policy.nextDelay(registered = true, visible = true, enabled = false))
        assertEquals(2000L, policy.nextDelay(registered = true, visible = true, enabled = true))
    }
    @Test fun revokedRegistrationDoesNotCauseAnAutomaticRetryLoop() {
        val policy = ConnectionRecovery()
        policy.stopRetrying()
        repeat(10) { assertNull(policy.nextDelay(registered = true, visible = true, enabled = true)) }
        policy.manualRetry()
        assertEquals(2000L, policy.nextDelay(registered = true, visible = true, enabled = true))
    }
    @Test fun successfulConnectionResetsTheRetryDelay() {
        val policy = ConnectionRecovery()
        repeat(5) { policy.nextDelay(registered = true, visible = true, enabled = true) }
        policy.connected()
        assertEquals(2000L, policy.nextDelay(registered = true, visible = true, enabled = true))
    }
}
