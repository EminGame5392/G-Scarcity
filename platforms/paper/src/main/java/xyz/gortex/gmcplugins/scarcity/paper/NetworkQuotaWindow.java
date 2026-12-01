// Copyright (c) 2026 gortex — https://gortex.xyz — https://gortex.xyz/gmcplugins
// SPDX-License-Identifier: GPL-3.0-only
// gortex | https://g-world.fun

package xyz.gortex.gmcplugins.scarcity.paper;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Locale;
import org.bukkit.configuration.ConfigurationSection;

final class NetworkQuotaWindow {
    private static final long CLOCK_MARGIN_MS = 1_000;
    private final String mode;
    private final String period;
    private final ZoneId zone;
    private final long rollingMillis;

    private NetworkQuotaWindow(String mode, String period, ZoneId zone, long rollingMillis) {
        this.mode = mode;
        this.period = period;
        this.zone = zone;
        this.rollingMillis = rollingMillis;
    }

    static NetworkQuotaWindow read(ConfigurationSection config) {
        return new NetworkQuotaWindow(config.getString("window.mode", "permanent").toLowerCase(Locale.ROOT),
                config.getString("window.calendar-period", "day").toLowerCase(Locale.ROOT),
                ZoneId.of(config.getString("window.calendar-zone", "UTC")),
                config.getInt("window.rolling-seconds", 3600) * 1_000L);
    }

    String id() {
        switch (mode) {
            case "rolling": return mode + ":" + rollingMillis;
            case "calendar": return mode + ":" + period + ":" + zone;
            default: return mode;
        }
    }

    long usableMillis(long now, long leaseMillis) {
        switch (mode) {
            case "rolling": return leaseMillis;
            case "calendar": return Math.max(0, calendarBoundary(now) - now - CLOCK_MARGIN_MS);
            default: return Long.MAX_VALUE;
        }
    }

    long expiresMillis(long now, long usableMillis) {
        switch (mode) {
            case "rolling": return now + usableMillis + rollingMillis + CLOCK_MARGIN_MS;
            case "calendar": return calendarBoundary(now);
            default: return Long.MAX_VALUE;
        }
    }

    private long calendarBoundary(long now) {
        LocalDate date = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
        LocalDate next;
        switch (period) {
            case "week": next = date.plusDays(8 - date.getDayOfWeek().getValue()); break;
            case "month": next = date.withDayOfMonth(1).plusMonths(1); break;
            default: next = date.plusDays(1); break;
        }
        return next.atStartOfDay(zone).toInstant().toEpochMilli();
    }
}
