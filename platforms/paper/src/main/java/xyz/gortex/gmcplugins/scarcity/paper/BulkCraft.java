// Copyright (c) 2026 gortex — https://gortex.xyz — https://gortex.xyz/gmcplugins
// SPDX-License-Identifier: GPL-3.0-only
// gortex | https://g-world.fun

package xyz.gortex.gmcplugins.scarcity.paper;

import org.bukkit.GameMode;
import org.bukkit.Keyed;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.ShapelessRecipe;

final class BulkCraft {
    final ItemStack[] ingredients;
    final ItemStack[] storage;
    final int amount;

    private BulkCraft(ItemStack[] ingredients, ItemStack[] storage, int amount) {
        this.ingredients = ingredients;
        this.storage = storage;
        this.amount = amount;
    }

    static BulkCraft plan(CraftItemEvent event, Player player, ItemStack result, int available) {
        if (!(event.getRecipe() instanceof ShapedRecipe || event.getRecipe() instanceof ShapelessRecipe)
                || !((Keyed) event.getRecipe()).getKey().getNamespace().equals("minecraft")
                || player.getGameMode() == GameMode.CREATIVE || present(event.getCursor())
                || !result.isSimilar(event.getRecipe().getResult())
                || result.getAmount() != event.getRecipe().getResult().getAmount()
                || result.getAmount() <= 0) {
            return null;
        }
        ItemStack[] matrix = event.getInventory().getMatrix().clone();
        int repetitions = available / result.getAmount();
        boolean any = false;
        for (ItemStack item : matrix) {
            if (present(item)) {
                Material leftover = item.getType().getCraftingRemainingItem();
                if (leftover != null && !leftover.isAir()) {
                    return null;
                }
                any = true;
                repetitions = Math.min(repetitions, item.getAmount());
            }
        }
        if (!any || repetitions < 1) {
            return null;
        }
        ItemStack[] storage = player.getInventory().getStorageContents().clone();
        int maxStack = Math.min(result.getMaxStackSize(), player.getInventory().getMaxStackSize());
        int capacity = 0;
        for (ItemStack item : storage) {
            if (!present(item)) {
                capacity += maxStack;
            } else if (item.isSimilar(result)) {
                capacity += Math.max(0, maxStack - item.getAmount());
            }
        }
        repetitions = Math.min(repetitions, capacity / result.getAmount());
        if (repetitions == 0) {
            return null;
        }
        int produced = repetitions * result.getAmount();
        for (int i = 0; i < matrix.length; i++) {
            if (present(matrix[i])) {
                matrix[i] = matrix[i].getAmount() == repetitions ? null : stack(matrix[i], matrix[i].getAmount() - repetitions);
            }
        }
        int left = produced;
        for (int i = 0; left > 0 && i < storage.length; i++) {
            ItemStack item = storage[i];
            if (present(item) && item.isSimilar(result)) {
                int added = Math.min(left, Math.max(0, maxStack - item.getAmount()));
                storage[i] = stack(item, item.getAmount() + added);
                left -= added;
            }
        }
        for (int i = 0; left > 0 && i < storage.length; i++) {
            if (!present(storage[i])) {
                int added = Math.min(left, maxStack);
                storage[i] = stack(result, added);
                left -= added;
            }
        }
        return new BulkCraft(matrix, storage, produced);
    }

    private static boolean present(ItemStack item) {
        return item != null && !item.getType().isAir() && item.getAmount() > 0;
    }

    private static ItemStack stack(ItemStack model, int amount) {
        ItemStack copy = model.clone();
        copy.setAmount(amount);
        return copy;
    }
}
