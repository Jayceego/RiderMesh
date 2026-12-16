package com.ridermesh.lab

import com.ridermesh.lab.transport.StartRecovery
import org.junit.Assert.*
import org.junit.Test

class StartRecoveryTest {
    @Test fun radioErrorGetsBoundedRetries() {
        assertEquals(1, StartRecovery.nextAttempt(0, 8007))
        assertEquals(2, StartRecovery.nextAttempt(1, 8007))
        assertNull(StartRecovery.nextAttempt(2, 8007))
        assertFalse(StartRecovery.lowPower(0))
        assertFalse(StartRecovery.lowPower(1))
        assertTrue(StartRecovery.lowPower(2))
    }
    @Test fun permissionAndRejectionNeverRetry() {
        for (status in listOf(8033, 8029, 8032, 8004, 13)) {
            assertNull(StartRecovery.nextAttempt(0, status))
        }
    }
    @Test fun staleSessionAndTimeoutAreBounded() {
        assertEquals(1, StartRecovery.nextAttempt(0, 8009))
        assertNull(StartRecovery.nextAttempt(1, 8009))
        assertEquals(1, StartRecovery.nextAttempt(0, null, timedOut = true))
        assertNull(StartRecovery.nextAttempt(1, null, timedOut = true))
    }
}
