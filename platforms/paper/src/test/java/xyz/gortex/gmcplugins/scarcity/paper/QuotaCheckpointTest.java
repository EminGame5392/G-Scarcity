// Copyright (c) 2026 gortex — https://gortex.xyz — https://gortex.xyz/gmcplugins
// SPDX-License-Identifier: GPL-3.0-only
// gortex | https://g-world.fun

package xyz.gortex.gmcplugins.scarcity.paper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.Arrays;
import java.util.Collections;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import xyz.gortex.gmcplugins.scarcity.common.QuotaLedger;
import xyz.gortex.gmcplugins.scarcity.common.QuotaWindow;

class QuotaCheckpointTest {
    @TempDir Path home;

    @Test
    void refusesToReplaceReadableCheckpointWithTooManyRows() throws Exception {
        UUID player = UUID.randomUUID();
        Path file = home.resolve("local-quotas.tsv");
        varLikeSource(player, file);
        QuotaLedger.Entry<String> entry = new QuotaLedger.Entry<>(player, Collections.singletonMap("ore", 1), null);
        assertThrows(IOException.class, () -> QuotaCheckpoint.write(
                file, "permanent", Collections.nCopies(65_537, entry), Function.identity()));
        assertEquals(2, QuotaCheckpoint.read(file, "permanent", Function.identity()).get(0).amounts.get("ore"));
    }

    @Test
    void incompatibleRowDoesNotLeavePartialRestoredUsage() {
        UUID player = UUID.randomUUID();
        QuotaLedger<String> ledger = new QuotaLedger<>(1);
        QuotaLedger.Entry<String> valid = new QuotaLedger.Entry<>(player, Collections.singletonMap("ore", 1), null);
        QuotaLedger.Entry<String> invalid = new QuotaLedger.Entry<>(
                player, Collections.singletonMap("ore", 1), Instant.EPOCH);
        assertThrows(IllegalArgumentException.class, () -> ledger.restore(Arrays.asList(valid, invalid)));
        assertEquals(3, ledger.remaining(player, "ore", 3));
        ledger.restore(Collections.singletonList(valid));
        assertEquals(2, ledger.remaining(player, "ore", 3));
    }

    @Test
    void persistsPermanentQuotaAndRejectsAnIncompatibleWindow() throws Exception {
        UUID player = UUID.randomUUID();
        Path file = home.resolve("local-quotas.tsv");
        varLikeSource(player, file);
        QuotaLedger<String> restarted = new QuotaLedger<>(2);
        restarted.restore(QuotaCheckpoint.read(file, "permanent", Function.identity()));
        assertEquals(1, restarted.remaining(player, "ore", 3));
        assertThrows(IllegalStateException.class, () -> restarted.restore(
                QuotaCheckpoint.read(file, "permanent", Function.identity())));
        assertThrows(IOException.class, () -> QuotaCheckpoint.read(file, "rolling:2000", Function.identity()));
        Files.write(file, "gscarcity-quota-v1\tpermanent\ninvalid\t-\tore=3\n".getBytes(StandardCharsets.UTF_8));
        assertThrows(IOException.class, () -> QuotaCheckpoint.read(file, "permanent", Function.identity()));
    }

    private static void varLikeSource(UUID player, Path file) throws IOException {
        QuotaLedger<String> ledger = new QuotaLedger<>(2);
        assertTrue(ledger.record(player, "ore", 3, 2));
        QuotaCheckpoint.write(file, "permanent", ledger.checkpoint(), Function.identity());
    }

    @Test
    void reconstructsCalendarAndRollingExpirationsAfterRestart() throws Exception {
        UUID player = UUID.randomUUID();
        Path file = home.resolve("quota.tsv");
        Instant first = Instant.parse("2026-12-01T23:59:55Z");
        for (QuotaWindow window : new QuotaWindow[] {
                QuotaWindow.calendar(QuotaWindow.Period.DAY, ZoneOffset.UTC),
                QuotaWindow.rolling(Duration.ofSeconds(5), 10)}) {
            QuotaLedger<String> ledger = new QuotaLedger<>(2, Clock.fixed(first, ZoneOffset.UTC), window);
            assertTrue(ledger.record(player, "ore", 1));
            QuotaCheckpoint.write(file, "example", ledger.checkpoint(), Function.identity());
            QuotaLedger<String> sameWindow = new QuotaLedger<>(2, Clock.fixed(first.plusSeconds(4), ZoneOffset.UTC), window);
            sameWindow.restore(QuotaCheckpoint.read(file, "example", Function.identity()));
            assertFalse(sameWindow.available(player, "ore", 1));
            QuotaLedger<String> nextWindow = new QuotaLedger<>(2, Clock.fixed(first.plusSeconds(5), ZoneOffset.UTC), window);
            nextWindow.restore(QuotaCheckpoint.read(file, "example", Function.identity()));
            assertTrue(nextWindow.available(player, "ore", 1));
        }
    }
}
