// Copyright (c) 2026 gortex — https://gortex.xyz — https://gortex.xyz/gmcplugins
// SPDX-License-Identifier: GPL-3.0-only
// gortex | https://g-world.fun

package xyz.gortex.gmcplugins.scarcity.common;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class QuotaLedgerTest {
    private static final UUID FIRST = new UUID(0, 1);
    private static final UUID SECOND = new UUID(0, 2);

    @Test
    void restoresAllWindowsWithoutReturningSpentQuota() {
        TestClock clock = new TestClock("2026-12-01T23:59:55Z");
        for (QuotaWindow window : Arrays.asList(QuotaWindow.permanent(),
                QuotaWindow.calendar(QuotaWindow.Period.DAY, ZoneOffset.UTC),
                QuotaWindow.rolling(Duration.ofSeconds(5), 4))) {
            QuotaLedger<String> first = new QuotaLedger<>(2, clock, window);
            assertTrue(first.record(FIRST, "iron", 1));
            QuotaLedger<String> restored = new QuotaLedger<>(2, clock, window);
            restored.restore(first.checkpoint());
            assertFalse(restored.available(FIRST, "iron", 1));
            assertThrows(IllegalStateException.class, () -> restored.restore(first.checkpoint()));
            Instant start = clock.now;
            clock.now = start.plusSeconds(5);
            assertEquals(window.rollingLength != null || window.calendarPeriod != null, restored.available(FIRST, "iron", 1));
            clock.now = start;
        }
    }

    @Test
    void rejectsMalformedCheckpointForCurrentMode() {
        TestClock clock = new TestClock("2026-12-01T00:00:00Z");
        Map<String, Integer> spent = Collections.singletonMap("iron", 1);
        assertThrows(IllegalArgumentException.class, () -> new QuotaLedger<String>(2, clock,
                QuotaWindow.rolling(Duration.ofSeconds(5), 4)).restore(Collections.singletonList(
                        new QuotaLedger.Entry<>(FIRST, spent, null))));
        assertThrows(IllegalArgumentException.class, () ->
                new QuotaLedger.Entry<>(FIRST, Collections.singletonMap("iron", 0), null));
        assertThrows(IllegalArgumentException.class, () -> new QuotaLedger<String>(1).restore(Arrays.asList(
                new QuotaLedger.Entry<>(FIRST, spent, null), new QuotaLedger.Entry<>(SECOND, spent, null))));
    }

    @Test
    void separatesResourcesAndKeepsFullPlayersBounded() {
        QuotaLedger<String> ledger = new QuotaLedger<>(1);
        UUID player = new UUID(0, 1);
        UUID other = new UUID(0, 2);
        assertTrue(ledger.record(player, "iron", 1));
        assertFalse(ledger.record(player, "iron", 1));
        assertTrue(ledger.record(player, "gold", 1));
        assertFalse(ledger.record(other, "iron", 1));
        assertFalse(ledger.available(player, "diamond", 0));
    }

    @Test
    void calendarResetsAtLocalDayWeekAndMonthBoundaries() {
        calendarBoundary(QuotaWindow.Period.DAY, "Europe/Berlin",
                "2026-03-29T21:59:59Z", "2026-03-29T22:00:00Z");
        calendarBoundary(QuotaWindow.Period.WEEK, "Europe/Warsaw",
                "2026-01-04T22:59:59Z", "2026-01-04T23:00:00Z");
        calendarBoundary(QuotaWindow.Period.MONTH, "UTC",
                "2026-01-31T23:59:59Z", "2026-02-01T00:00:00Z");
    }

    private static void calendarBoundary(QuotaWindow.Period period, String zone, String start, String boundary) {
        TestClock clock = new TestClock(start);
        QuotaLedger<String> ledger = new QuotaLedger<>(1, clock, QuotaWindow.calendar(period, ZoneId.of(zone)));
        assertTrue(ledger.record(FIRST, "iron", 1));
        assertFalse(ledger.available(SECOND, "iron", 1));
        clock.now = Instant.parse(boundary);
        assertTrue(ledger.record(SECOND, "iron", 1));
        clock.now = Instant.parse(start);
        assertFalse(ledger.available(SECOND, "iron", 1));
    }

    @Test
    void rollingWindowExpiresEachBreakAndReleasesCapacityAtTheExactBoundary() {
        TestClock clock = new TestClock("2026-12-01T00:00:00Z");
        QuotaLedger<String> ledger = new QuotaLedger<>(1, clock, QuotaWindow.rolling(Duration.ofSeconds(5), 2));
        assertTrue(ledger.record(FIRST, "iron", 2));
        clock.now = clock.now.plusSeconds(1);
        assertTrue(ledger.record(FIRST, "iron", 2));
        assertFalse(ledger.available(FIRST, "gold", 2));
        clock.now = clock.now.plusSeconds(4);
        assertTrue(ledger.available(FIRST, "iron", 2));
        assertFalse(ledger.available(SECOND, "iron", 2));
        clock.now = clock.now.plusSeconds(1);
        assertTrue(ledger.record(SECOND, "iron", 2));
        ledger.reset();
        assertTrue(ledger.record(FIRST, "iron", 1));
    }

    @Test
    void permanentWindowOnlyClearsOnExplicitReset() {
        TestClock clock = new TestClock("2026-12-01T00:00:00Z");
        QuotaLedger<String> ledger = new QuotaLedger<>(1, clock, QuotaWindow.permanent());
        assertTrue(ledger.record(FIRST, "iron", 1));
        clock.now = clock.now.plus(Duration.ofDays(90));
        assertFalse(ledger.available(FIRST, "iron", 1));
        ledger.reset();
        assertTrue(ledger.record(FIRST, "iron", 1));
        assertThrows(IllegalArgumentException.class, () -> QuotaWindow.rolling(Duration.ZERO, 10));
        assertThrows(IllegalArgumentException.class, () -> QuotaWindow.rolling(Duration.ofSeconds(1), 0));
    }

    @Test
    void batchedDropUsesOneRollingRecordAndRejectsAnInvalidBatchWithoutChangingQuota() {
        TestClock clock = new TestClock("2026-12-01T00:00:00Z");
        QuotaLedger<String> ledger = new QuotaLedger<>(1, clock, QuotaWindow.rolling(Duration.ofSeconds(5), 1));
        Map<String, Integer> drops = new HashMap<>();
        drops.put("iron", 200);
        drops.put("gold", 2);
        assertFalse(ledger.recordBatch(FIRST, drops, key -> key.equals("gold") ? 1 : 200));
        assertTrue(ledger.available(FIRST, "iron", 200, 200));
        assertTrue(ledger.recordBatch(FIRST, drops, key -> 200));
        drops.clear();
        assertFalse(ledger.record(FIRST, "silver", 10));
        clock.now = clock.now.plusSeconds(5);
        assertTrue(ledger.record(SECOND, "iron", 200, 200));
        assertFalse(ledger.record(SECOND, "iron", 200, 1));
    }

    private static final class TestClock extends Clock {
        private Instant now;

        TestClock(String initial) {
            now = Instant.parse(initial);
        }

        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { throw new UnsupportedOperationException(); }
    }
}
