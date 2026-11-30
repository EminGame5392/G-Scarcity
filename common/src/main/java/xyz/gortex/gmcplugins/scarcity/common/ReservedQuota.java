// Copyright (c) 2026 gortex — https://gortex.xyz — https://gortex.xyz/gmcplugins
// SPDX-License-Identifier: GPL-3.0-only
// gortex | https://g-world.fun

package xyz.gortex.gmcplugins.scarcity.common;

/** Остаток одного выделения для сервера, ресурса и окна. Все вызовы выполняет один поток. */
public final class ReservedQuota {
    private long granted;
    private long used;

    public ReservedQuota(long granted, long used) {
        if (used < 0 || granted < used) {
            throw new IllegalArgumentException("Расход должен находиться внутри подтверждённого выделения.");
        }
        this.granted = granted;
        this.used = used;
    }

    /**
     * Применяет подтверждённый накопительный лимит для того же сервера, ресурса и окна.
     * Повтор и запоздалое подтверждение уже учтённого выделения оставляют остаток прежним.
     */
    public void confirm(long cumulativeGrant) {
        if (cumulativeGrant < 0) {
            throw new IllegalArgumentException("Подтверждённое выделение не может быть отрицательным.");
        }
        granted = Math.max(granted, cumulativeGrant);
    }

    /** Выделяет весь запрос или оставляет остаток прежним. */
    public boolean consume(long count) {
        if (count <= 0) {
            throw new IllegalArgumentException("Количество должно быть положительным.");
        }
        if (count > remaining()) {
            return false;
        }
        used += count;
        return true;
    }

    public long remaining() {
        return granted - used;
    }
}
