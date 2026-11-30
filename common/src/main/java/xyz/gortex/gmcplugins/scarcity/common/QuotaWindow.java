// Copyright (c) 2026 gortex — https://gortex.xyz — https://gortex.xyz/gmcplugins
// SPDX-License-Identifier: GPL-3.0-only
// gortex | https://g-world.fun

package xyz.gortex.gmcplugins.scarcity.common;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/** Одна политика окна для всех квот реестра. */
public final class QuotaWindow {
    public enum Period { DAY, WEEK, MONTH }

    final Period calendarPeriod;
    final ZoneId zone;
    final Duration rollingLength;
    final int maxEvents;

    private QuotaWindow(Period calendarPeriod, ZoneId zone, Duration rollingLength, int maxEvents) {
        this.calendarPeriod = calendarPeriod;
        this.zone = zone;
        this.rollingLength = rollingLength;
        this.maxEvents = maxEvents;
    }

    public static QuotaWindow permanent() {
        return new QuotaWindow(null, null, null, 0);
    }

    public static QuotaWindow calendar(Period period, ZoneId zone) {
        return new QuotaWindow(Objects.requireNonNull(period), Objects.requireNonNull(zone), null, 0);
    }

    public static QuotaWindow rolling(Duration length, int maxEvents) {
        Objects.requireNonNull(length);
        if (length.compareTo(Duration.ofSeconds(1)) < 0 || length.compareTo(Duration.ofDays(30)) > 0) {
            throw new IllegalArgumentException("Длина скользящего окна должна быть от 1 секунды до 30 дней.");
        }
        if (maxEvents < 1 || maxEvents > 65_536) {
            throw new IllegalArgumentException("rolling-max-events должен быть от 1 до 65536.");
        }
        return new QuotaWindow(null, null, length, maxEvents);
    }

    Instant nextCalendarBoundary(Instant now) {
        LocalDate date = now.atZone(zone).toLocalDate();
        LocalDate next;
        switch (calendarPeriod) {
            case DAY: next = date.plusDays(1); break;
            case WEEK: next = date.plusDays(8 - date.getDayOfWeek().getValue()); break;
            case MONTH: next = date.withDayOfMonth(1).plus(1, ChronoUnit.MONTHS); break;
            default: throw new AssertionError(calendarPeriod);
        }
        return next.atStartOfDay(zone).toInstant();
    }
}
