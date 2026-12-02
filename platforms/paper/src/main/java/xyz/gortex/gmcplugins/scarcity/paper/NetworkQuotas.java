// Copyright (c) 2026 gortex — https://gortex.xyz — https://gortex.xyz/gmcplugins
// SPDX-License-Identifier: GPL-3.0-only
// gortex | https://g-world.fun

package xyz.gortex.gmcplugins.scarcity.paper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import xyz.gortex.gmcplugins.core.GCoreApi;
import xyz.gortex.gmcplugins.core.GCoreServiceKeys;
import xyz.gortex.gmcplugins.core.data.DatabaseDefinition;
import xyz.gortex.gmcplugins.core.data.DatabaseRegistration;
import xyz.gortex.gmcplugins.core.data.DatabaseService;

final class NetworkQuotas {
    private static final int OPEN_RETRY_LIMIT = 60;
    private final Plugin plugin;
    private final DatabaseService databases;
    private final DatabaseDefinition definition;
    private final NetworkQuotaWindow window;
    private final Duration lease;
    private final int batch;
    private final BukkitTask ticker;
    private final Map<String, Balance> balances = new HashMap<>();
    private final Map<String, Demand> demands = new LinkedHashMap<>();
    private final Map<Event, List<Charge>> charges = new IdentityHashMap<>();
    private CompletableFuture<DatabaseRegistration> opening;
    private DatabaseRegistration storage;
    private CompletableFuture<NetworkQuotaStorage.Grant> pending;
    private Demand inFlight;
    private boolean warningLogged;
    private int openRetryDelay;
    private int openRetryRemaining;

    NetworkQuotas(Plugin plugin, GCoreApi core, ConfigurationSection config) {
        this.plugin = plugin;
        this.window = NetworkQuotaWindow.read(config);
        this.lease = Duration.ofSeconds(bounded(config, "network.rolling-lease-seconds", 10, 2, 60));
        this.batch = bounded(config, "network.reservation-size", 1, 1, 1_000_000);
        this.definition = NetworkQuotaStorage.definition(config.getString("network.profile", "default"));
        this.databases = core.services().find(GCoreServiceKeys.DATABASE).orElse(null);
        this.ticker = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 1L, 10L);
    }

    boolean claim(Event event, String key, int limit, int amount) {
        long now = System.nanoTime();
        Balance available = balances.get(key);
        if (available != null && available.remaining(now) >= amount) {
            available.units -= amount;
            charges.computeIfAbsent(event, ignored -> new ArrayList<>()).add(new Charge(available, amount));
            return true;
        }
        demands.compute(key, (ignored, prior) -> prior != null && (prior.id != null || prior.minimum >= amount)
                ? prior : new Demand(key, limit, amount));
        return false;
    }

    int remaining(String key) {
        Balance available = balances.get(key);
        return available == null ? 0 : available.remaining(System.nanoTime());
    }

    void finish(Event event) {
        finish(event, !(event instanceof Cancellable) || !((Cancellable) event).isCancelled());
    }

    void finish(Event event, boolean committed) {
        List<Charge> accepted = charges.remove(event);
        if (accepted != null && !committed) {
            accepted.forEach(charge -> charge.balance.units += charge.amount);
        }
    }

    void close() {
        ticker.cancel();
        if (pending != null) {
            pending.cancel(false);
        }
        if (opening != null) {
            opening.thenAccept(DatabaseRegistration::close);
        }
        if (storage != null) {
            storage.close();
        }
        charges.clear();
        demands.clear();
        balances.clear();
    }

    private void tick() {
        charges.clear();
        if (storage == null) {
            openStorage();
            return;
        }
        if (pending != null) {
            if (!pending.isDone()) {
                return;
            }
            try {
                NetworkQuotaStorage.Grant grant = pending.getNow(NetworkQuotaStorage.Grant.EMPTY);
                if (grant.units > 0) {
                    balances.put(inFlight.key, new Balance(grant, inFlight.started));
                }
                warningLogged = false;
            } catch (CompletionException | CancellationException failure) {
                retry(inFlight, failure);
            } finally {
                pending = null;
                inFlight = null;
            }
        }
        Iterator<Demand> waiting = demands.values().iterator();
        if (waiting.hasNext()) {
            inFlight = waiting.next();
            waiting.remove();
            if (remaining(inFlight.key) >= inFlight.minimum) {
                inFlight = null;
                return;
            }
            Demand request = inFlight;
            if (request.id == null) {
                request.id = UUID.randomUUID();
                request.started = System.nanoTime();
            } else if (!request.canRetry()) {
                inFlight = null;
                return;
            }
            try {
                pending = storage.transaction(db -> NetworkQuotaStorage.reserve(db, request.id, request.key,
                        request.limit, Math.max(batch, request.minimum), request.minimum, window, lease))
                        .toCompletableFuture();
            } catch (RuntimeException failure) {
                retry(request, failure);
                inFlight = null;
            }
        }
    }

    private void retry(Demand request, RuntimeException failure) {
        warn("Запрос резерва не подтверждён", failure);
        if (request.canRetry()) {
            demands.remove(request.key);
            demands.put(request.key, request);
        }
    }

    private void openStorage() {
        if (databases == null) {
            warn("G-Core не предоставляет SQL-хранилище", null);
            return;
        }
        if (opening == null) {
            if (openRetryRemaining > 0) {
                openRetryRemaining--;
                return;
            }
            try {
                opening = databases.open(definition).toCompletableFuture();
            } catch (RuntimeException failure) {
                retryOpen(failure);
            }
        } else if (opening.isDone()) {
            try {
                storage = opening.getNow(null);
                warningLogged = false;
                openRetryDelay = 0;
            } catch (CompletionException | CancellationException failure) {
                retryOpen(failure);
            } finally {
                opening = null;
            }
        }
    }

    private void retryOpen(RuntimeException failure) {
        warn("Хранилище сетевой квоты недоступно", failure);
        openRetryDelay = Math.min(OPEN_RETRY_LIMIT, Math.max(2, openRetryDelay * 2));
        openRetryRemaining = openRetryDelay;
    }
    private void warn(String message, RuntimeException failure) {
        if (!warningLogged) {
            Throwable cause = failure instanceof CompletionException ? failure.getCause() : failure;
            String reason = cause == null ? "" : " (" + cause.getClass().getSimpleName() + ")";
            plugin.getLogger().warning(message + reason + ". Доступен только подтверждённый остаток.");
            warningLogged = true;
        }
    }

    private static int bounded(ConfigurationSection config, String key, int fallback, int min, int max) {
        int value = config.getInt(key, fallback);
        if ((config.contains(key) && !config.isInt(key)) || value < min || value > max) {
            throw new IllegalArgumentException(key + ": ожидается целое число " + min + "–" + max);
        }
        return value;
    }

    private static final class Demand {
        final String key;
        final int limit;
        final int minimum;
        UUID id;
        long started;

        Demand(String key, int limit, int minimum) {
            this.key = key;
            this.limit = limit;
            this.minimum = minimum;
        }

        boolean canRetry() {
            return System.nanoTime() - started < NetworkQuotaStorage.REQUEST_RETRY.toNanos();
        }
    }

    private static final class Balance {
        final long started;
        final long lifetime;
        int units;

        Balance(NetworkQuotaStorage.Grant grant, long started) {
            this.started = started;
            this.lifetime = TimeUnit.MILLISECONDS.toNanos(grant.usableMillis);
            this.units = grant.units;
        }

        int remaining(long now) {
            return lifetime == Long.MAX_VALUE || now - started < lifetime ? units : 0;
        }
    }

    private static final class Charge {
        final Balance balance;
        final int amount;

        Charge(Balance balance, int amount) {
            this.balance = balance;
            this.amount = amount;
        }
    }
}
