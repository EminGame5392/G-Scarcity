// Copyright (c) 2026 gortex — https://gortex.xyz — https://gortex.xyz/gmcplugins
// SPDX-License-Identifier: GPL-3.0-only
// gortex | https://g-world.fun

package xyz.gortex.gmcplugins.scarcity.common;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.ToIntFunction;

public final class QuotaLedger<K> {
    private final Map<UUID, Map<K, Integer>> usage = new HashMap<>();
    private final ArrayDeque<Expiry<K>> rollingEvents = new ArrayDeque<>();
    private final int maxPlayers;
    private final Clock clock;
    private final QuotaWindow window;
    private Instant observedTime = Instant.MIN;
    private Instant nextCalendarBoundary;

    public QuotaLedger(int maxPlayers) {
        this(maxPlayers, Clock.systemUTC(), QuotaWindow.permanent());
    }

    public QuotaLedger(int maxPlayers, Clock clock, QuotaWindow window) {
        if (maxPlayers < 1 || maxPlayers > 10_000) {
            throw new IllegalArgumentException("player-limit должен быть в диапазоне 1–10000.");
        }
        this.maxPlayers = maxPlayers;
        this.clock = Objects.requireNonNull(clock);
        this.window = Objects.requireNonNull(window);
    }

    public boolean available(UUID player, K key, int limit) {
        return available(player, key, limit, 1);
    }

    public boolean available(UUID player, K key, int limit, int amount) {
        advanceWindow();
        return hasCapacity(player, key, limit, amount);
    }

    private boolean hasCapacity(UUID player, K key, int limit, int amount) {
        return amount > 0 && amount <= remainingCapacity(player, key, limit);
    }

    public int remaining(UUID player, K key, int limit) {
        advanceWindow();
        return remainingCapacity(player, key, limit);
    }

    private int remainingCapacity(UUID player, K key, int limit) {
        Map<K, Integer> playerUsage = usage.get(player);
        if (limit <= 0 || (window.rollingLength != null && rollingEvents.size() >= window.maxEvents)
                || (playerUsage == null && usage.size() >= maxPlayers)) {
            return 0;
        }
        return playerUsage == null ? limit : Math.max(0, limit - playerUsage.getOrDefault(key, 0));
    }

    public boolean record(UUID player, K key, int limit) {
        return record(player, key, limit, 1);
    }

    public boolean record(UUID player, K key, int limit, int amount) {
        return recordBatch(player, Collections.singletonMap(key, amount), ignored -> limit);
    }

    public boolean recordBatch(UUID player, Map<K, Integer> amounts, ToIntFunction<K> limit) {
        if (amounts.isEmpty()) {
            return false;
        }
        advanceWindow();
        for (Map.Entry<K, Integer> entry : amounts.entrySet()) {
            if (!hasCapacity(player, entry.getKey(), limit.applyAsInt(entry.getKey()), entry.getValue())) {
                return false;
            }
        }
        Map<K, Integer> counts = usage.computeIfAbsent(player, ignored -> new HashMap<>());
        amounts.forEach((key, amount) -> counts.merge(key, amount, Integer::sum));
        if (window.rollingLength != null) {
            rollingEvents.addLast(new Expiry<>(player, new HashMap<>(amounts), observedTime.plus(window.rollingLength)));
        }
        return true;
    }

    public void reset() {
        usage.clear();
        rollingEvents.clear();
    }

    public List<Entry<K>> checkpoint() {
        advanceWindow();
        List<Entry<K>> entries = new ArrayList<>();
        if (window.rollingLength != null) {
            for (Expiry<K> event : rollingEvents) {
                entries.add(new Entry<>(event.player, event.amounts, event.at));
            }
        } else {
            usage.forEach((player, counts) -> entries.add(new Entry<>(player, counts, nextCalendarBoundary)));
        }
        return entries;
    }

    /** Restores into an unused ledger before accepting gameplay events. */
    public void restore(List<Entry<K>> entries) {
        if (!usage.isEmpty() || !rollingEvents.isEmpty()) {
            throw new IllegalStateException("Нельзя заменять уже используемый журнал квот.");
        }
        advanceWindow();
        Map<UUID, Map<K, Integer>> restoredUsage = new HashMap<>();
        ArrayDeque<Expiry<K>> restoredEvents = new ArrayDeque<>();
        Instant previousExpiry = observedTime;
        for (Entry<K> entry : entries) {
            if (window.rollingLength != null) {
                if (entry.expiresAt == null) {
                    throw new IllegalArgumentException("Для скользящей квоты нужен срок записи.");
                }
                if (!entry.expiresAt.isAfter(observedTime)) {
                    continue;
                }
                if (entry.expiresAt.isBefore(previousExpiry) || restoredEvents.size() >= window.maxEvents) {
                    throw new IllegalArgumentException("Неверный порядок или число событий скользящей квоты.");
                }
                previousExpiry = entry.expiresAt;
                restoredEvents.addLast(new Expiry<>(entry.player, entry.amounts, entry.expiresAt));
            } else if (!Objects.equals(nextCalendarBoundary, entry.expiresAt)) {
                if (window.calendarPeriod != null && entry.expiresAt != null
                        && !entry.expiresAt.isAfter(observedTime)) {
                    continue;
                }
                throw new IllegalArgumentException("Запись квоты относится к другому окну.");
            }
            if (!restoredUsage.containsKey(entry.player) && restoredUsage.size() == maxPlayers) {
                throw new IllegalArgumentException("В сохранённых квотах превышен player-limit.");
            }
            Map<K, Integer> counts = restoredUsage.computeIfAbsent(entry.player, ignored -> new HashMap<>());
            entry.amounts.forEach((key, amount) -> counts.merge(key, amount, Math::addExact));
        }
        usage.putAll(restoredUsage);
        rollingEvents.addAll(restoredEvents);
    }

    public static final class Entry<K> {
        public final UUID player;
        public final Map<K, Integer> amounts;
        public final Instant expiresAt;

        public Entry(UUID player, Map<K, Integer> amounts, Instant expiresAt) {
            this.player = Objects.requireNonNull(player);
            if (amounts.isEmpty() || amounts.values().stream().anyMatch(amount -> amount == null || amount <= 0)) {
                throw new IllegalArgumentException("Снимок квоты должен содержать положительные количества.");
            }
            this.amounts = Collections.unmodifiableMap(new HashMap<>(amounts));
            this.expiresAt = expiresAt;
        }
    }

    private void advanceWindow() {
        if (window.calendarPeriod == null && window.rollingLength == null) {
            return;
        }
        Instant now = clock.instant();
        if (now.isAfter(observedTime)) {
            observedTime = now;
        }
        if (window.calendarPeriod != null) {
            if (nextCalendarBoundary == null || !observedTime.isBefore(nextCalendarBoundary)) {
                reset();
                nextCalendarBoundary = window.nextCalendarBoundary(observedTime);
            }
            return;
        }
        while (!rollingEvents.isEmpty() && !observedTime.isBefore(rollingEvents.getFirst().at)) {
            Expiry<K> expired = rollingEvents.removeFirst();
            Map<K, Integer> counts = usage.get(expired.player);
            expired.amounts.forEach((key, amount) -> counts.computeIfPresent(key, (ignored, count) -> {
                int remaining = count - amount;
                return remaining == 0 ? null : remaining;
            }));
            if (counts.isEmpty()) {
                usage.remove(expired.player);
            }
        }
    }

    private static final class Expiry<K> {
        final UUID player;
        final Map<K, Integer> amounts;
        final Instant at;

        Expiry(UUID player, Map<K, Integer> amounts, Instant at) {
            this.player = player;
            this.amounts = amounts;
            this.at = at;
        }
    }
}
