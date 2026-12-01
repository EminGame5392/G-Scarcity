// Copyright (c) 2026 gortex — https://gortex.xyz — https://gortex.xyz/gmcplugins
// SPDX-License-Identifier: GPL-3.0-only
// gortex | https://g-world.fun

package xyz.gortex.gmcplugins.scarcity.paper;

import java.time.Clock;
import org.bukkit.plugin.java.JavaPlugin;

public final class ScarcityPlugin extends JavaPlugin {
    private VolatileQuotas quotas;

    @Override
    public void onEnable() {
        quotas = VolatileQuotas.enable(this, Clock.systemUTC());
        if (quotas != null) {
            getCommand("gscarcity").setExecutor(quotas::command);
        }
    }

    @Override
    public void onDisable() {
        if (quotas != null) {
            quotas.close();
            quotas = null;
        }
    }
}
