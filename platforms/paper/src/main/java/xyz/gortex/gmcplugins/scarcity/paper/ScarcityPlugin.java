// Copyright (c) 2026 gortex — https://gortex.xyz — https://gortex.xyz/gmcplugins
// SPDX-License-Identifier: GPL-3.0-only
// gortex | https://g-world.fun

package xyz.gortex.gmcplugins.scarcity.paper;

import java.time.Clock;
import org.bukkit.plugin.java.JavaPlugin;

public final class ScarcityPlugin extends JavaPlugin {
    @Override
    public void onEnable() {
        VolatileQuotas quotas = VolatileQuotas.enable(this, Clock.systemUTC());
        if (quotas != null) {
            getCommand("gscarcity").setExecutor(quotas::command);
        }
    }
}
