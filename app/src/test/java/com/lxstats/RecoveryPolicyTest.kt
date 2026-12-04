package com.lxstats

import org.junit.Assert.*
import org.junit.Test

class RecoveryPolicyTest {
    @Test fun freshNeedsBothClocks() {
        assertTrue(RecoveryPolicy.fresh(10_000L, 100_000L, 11_000L, 101_000L))
        assertFalse(RecoveryPolicy.fresh(10_000L, 0L, 11_000L, 101_000L))
    }
    @Test fun persistedHeartbeatFromRebootIsNotFresh() {
        assertFalse(RecoveryPolicy.fresh(10_000L, 100_000L, 1000L, 101_000L))
        // 重新开机后 uptime 恰好超过旧值，也不能拿昨天的数据库当在线。
        assertFalse(RecoveryPolicy.fresh(10_000L, 100_000L, 11_000L, 86_500_000L))
    }
    @Test fun staleAndFutureHeartbeatAreRejected() {
        assertFalse(RecoveryPolicy.fresh(10_000L, 100_000L, 31_000L, 121_000L))
        assertFalse(RecoveryPolicy.fresh(10_000L, 100_000L, 11_000L, 99_000L))
    }
    @Test fun retryDelayKeepsShortRecoveryOpportunity() {
        assertEquals(0L, RecoveryPolicy.retryDelay(0L, 100_000L))
        assertEquals(30_000L, RecoveryPolicy.retryDelay(100_000L, 130_000L))
        assertEquals(1L, RecoveryPolicy.retryDelay(100_000L, 159_999L))
        assertEquals(0L, RecoveryPolicy.retryDelay(100_000L, 160_000L))
        assertEquals(0L, RecoveryPolicy.retryDelay(100_000L, 99_000L))
    }

    @Test fun attemptsAreThrottledAndClockRollbackCanRecover() {
        assertTrue(RecoveryPolicy.retryAllowed(0L, 100_000L))
        assertFalse(RecoveryPolicy.retryAllowed(100_000L, 159_999L))
        assertTrue(RecoveryPolicy.retryAllowed(100_000L, 160_000L))
        assertTrue(RecoveryPolicy.retryAllowed(100_000L, 99_000L))
    }
}
