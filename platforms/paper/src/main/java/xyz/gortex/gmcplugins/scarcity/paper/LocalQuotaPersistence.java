// Copyright (c) 2026 gortex — https://gortex.xyz — https://gortex.xyz/gmcplugins
// SPDX-License-Identifier: GPL-3.0-only
// gortex | https://g-world.fun

package xyz.gortex.gmcplugins.scarcity.paper;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Function;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import xyz.gortex.gmcplugins.scarcity.common.QuotaLedger;

final class LocalQuotaPersistence<K> {
    private final Plugin plugin;
    private final QuotaLedger<K> ledger;
    private final Path file;
    private final String window;
    private final Function<K, String> key;
    private final ExecutorService worker;
    private final BukkitTask ticker;
    private final int intervalTicks;
    private CompletableFuture<List<QuotaLedger.Entry<K>>> loading;
    private CompletableFuture<Void> saving;
    private CompletableFuture<Void> resetting;
    private Consumer<Boolean> resetResult;
    private int ticksUntilSave;
    private boolean restored;
    private boolean failed;
    private boolean dirty;

    LocalQuotaPersistence(Plugin plugin, QuotaLedger<K> ledger, String window, int seconds,
                          Function<String, K> resolve, Function<K, String> key) {
        this.plugin = plugin;
        this.ledger = ledger;
        this.file = plugin.getDataFolder().toPath().resolve("local-quotas.tsv");
        this.window = window;
        this.key = key;
        this.worker = Executors.newSingleThreadExecutor(action -> new Thread(action, "G-Scarcity-checkpoint"));
        this.loading = CompletableFuture.supplyAsync(() -> {
            try {
                return QuotaCheckpoint.read(file, window, resolve);
            } catch (IOException failure) {
                throw new CompletionException(failure);
            }
        }, worker);
        this.intervalTicks = seconds * 20;
        this.ticksUntilSave = intervalTicks;
        this.ticker = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 1, 1);
    }

    boolean ready() {
        return restored && !failed && resetting == null;
    }

    void changed() {
        dirty = true;
    }

    void reset(Consumer<Boolean> result) {
        resetResult = result;
        resetting = save(Collections.emptyList());
    }

    void close() {
        ticker.cancel();
        if (restored) {
            if (resetting != null || (!dirty && saving != null)) {
                CompletableFuture<Void> pending = resetting == null ? saving : resetting;
                List<QuotaLedger.Entry<K>> snapshot = ledger.checkpoint();
                CompletableFuture.runAsync(() -> {
                    if (pending.isCompletedExceptionally()) {
                        write(snapshot);
                    }
                }, worker);
            } else if (dirty) {
                save(ledger.checkpoint());
            }
        }
        worker.shutdown();
    }

    private void tick() {
        if (loading != null) {
            if (!loading.isDone()) {
                return;
            }
            try {
                ledger.restore(loading.getNow(null));
                restored = true;
            } catch (RuntimeException failure) {
                plugin.getLogger().warning("Не удалось восстановить локальные квоты. Регулируемая выдача заблокирована.");
            } finally {
                loading = null;
            }
        }
        if (saving != null) {
            if (!saving.isDone()) {
                return;
            }
            try {
                saving.getNow(null);
                failed = false;
            } catch (CompletionException failure) {
                failed = true;
                dirty = true;
            } finally {
                saving = null;
            }
        }
        if (resetting != null) {
            if (!resetting.isDone()) {
                return;
            }
            boolean success = !resetting.isCompletedExceptionally();
            resetting = null;
            Consumer<Boolean> result = resetResult;
            resetResult = null;
            if (success) {
                ledger.reset();
            }
            failed = !success;
            dirty = failed;
            ticksUntilSave = intervalTicks;
            result.accept(success);
        }
        if (restored && --ticksUntilSave == 0) {
            ticksUntilSave = intervalTicks;
            if (dirty) {
                dirty = false;
                saving = save(ledger.checkpoint());
            }
        }
    }

    private CompletableFuture<Void> save(List<QuotaLedger.Entry<K>> snapshot) {
        return CompletableFuture.runAsync(() -> write(snapshot), worker);
    }

    private void write(List<QuotaLedger.Entry<K>> snapshot) {
        try {
            QuotaCheckpoint.write(file, window, snapshot, key);
        } catch (IOException failure) {
            plugin.getLogger().warning("Не удалось записать локальные квоты: " + failure.getClass().getSimpleName());
            throw new CompletionException(failure);
        }
    }
}
