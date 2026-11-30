// Copyright (c) 2026 gortex — https://gortex.xyz — https://gortex.xyz/gmcplugins
// SPDX-License-Identifier: GPL-3.0-only
// gortex | https://g-world.fun

package xyz.gortex.gmcplugins.scarcity.common;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReservedQuotaTest {
    @Test
    void blocksFurtherIssuanceWhenTheOfflineBudgetIsExhausted() {
        ReservedQuota quota = new ReservedQuota(10, 6);
        assertFalse(quota.consume(5));
        assertEquals(4, quota.remaining());
        assertTrue(quota.consume(4));
        assertEquals(0, quota.remaining());
        assertFalse(quota.consume(1));
    }

    @Test
    void appliesOnlyTheIncreaseInTheConfirmedCumulativeGrant() {
        ReservedQuota quota = new ReservedQuota(5, 5);
        quota.confirm(12);
        assertTrue(quota.consume(5));
        quota.confirm(12);
        quota.confirm(9);
        assertEquals(2, quota.remaining());
        assertFalse(quota.consume(3));
    }

    @Test
    void rejectsInvalidRecoveredStateAndInvalidAmounts() {
        assertThrows(IllegalArgumentException.class, () -> new ReservedQuota(2, 3));
        assertThrows(IllegalArgumentException.class, () -> new ReservedQuota(2, -1));
        ReservedQuota quota = new ReservedQuota(Long.MAX_VALUE, Long.MAX_VALUE - 1);
        assertThrows(IllegalArgumentException.class, () -> quota.confirm(-1));
        assertThrows(IllegalArgumentException.class, () -> quota.consume(0));
        assertTrue(quota.consume(1));
        assertFalse(quota.consume(1));
    }
}
