// Copyright (c) 2026 gortex — https://gortex.xyz — https://gortex.xyz/gmcplugins
// SPDX-License-Identifier: GPL-3.0-only
// gortex | https://g-world.fun

package xyz.gortex.gmcplugins.scarcity.paper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.lang.reflect.Proxy;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.CraftingInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.ShapedRecipe;
import org.junit.jupiter.api.Test;

class BulkCraftTest {
    @Test
    void capsWholeCraftsByQuotaAndAvailableInventoryWithoutChangingSourceArrays() {
        Fixture state = new Fixture();
        state.storage[0] = new PlainStack(Material.STICK, 60);
        BulkCraft result = BulkCraft.plan(state.event, state.player, state.output, 8);
        assertNotNull(result);
        assertEquals(8, result.amount);
        assertEquals(64, result.storage[0].getAmount());
        assertEquals(4, result.storage[1].getAmount());
        assertEquals(2, result.ingredients[0].getAmount());
        assertEquals(4, state.matrix[0].getAmount());
        assertEquals(60, state.storage[0].getAmount());
        state.storage[1] = new PlainStack(Material.STONE, 64);
        assertEquals(4, BulkCraft.plan(state.event, state.player, state.output, 8).amount);
        assertNull(BulkCraft.plan(state.event, state.player, state.output, 3));
    }

    @Test
    void refusesRecipesWithContainerRemainders() {
        Fixture state = new Fixture();
        state.matrix[1] = new PlainStack(Material.WATER_BUCKET, 1);
        assertNull(BulkCraft.plan(state.event, state.player, state.output, 8));
    }

    private static final class Fixture {
        final ItemStack output = new PlainStack(Material.STICK, 4);
        final ItemStack[] matrix = { new PlainStack(Material.OAK_PLANKS, 4),
                new PlainStack(Material.OAK_PLANKS, 4), null, null };
        final ItemStack[] storage = new ItemStack[2];
        final PlayerInventory personal = proxy(PlayerInventory.class, (unused, method, args) -> {
            if ("getMaxStackSize".equals(method.getName())) {
                return 64;
            }
            return storage;
        });
        final Player player = proxy(Player.class, (unused, method, args) ->
                "getInventory".equals(method.getName()) ? personal : GameMode.SURVIVAL);
        final CraftingInventory crafting = proxy(CraftingInventory.class, (unused, method, args) ->
                "getSize".equals(method.getName()) ? 5 : matrix);
        final InventoryView view = new InventoryView() {
            @Override public Inventory getTopInventory() { return crafting; }
            @Override public Inventory getBottomInventory() { return personal; }
            @Override public HumanEntity getPlayer() { return player; }
            @Override public InventoryType getType() { return InventoryType.CRAFTING; }
            @Override public String getTitle() { return "G-Scarcity-test"; }
        };
        final CraftItemEvent event = new CraftItemEvent(new ShapedRecipe(NamespacedKey.minecraft("stick"), output),
                view, InventoryType.SlotType.RESULT, 0, ClickType.SHIFT_LEFT,
                InventoryAction.MOVE_TO_OTHER_INVENTORY) {
            @Override public ItemStack getCursor() { return null; }
        };
    }

    private static final class PlainStack extends ItemStack {
        PlainStack(Material material, int count) {
            super(material, count);
        }

        @Override public boolean isSimilar(ItemStack candidate) {
            return candidate != null && getType() == candidate.getType();
        }

        @Override public boolean hasItemMeta() { return false; }

        @Override public ItemStack clone() {
            return new PlainStack(getType(), getAmount());
        }
    }

    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler));
    }
}
