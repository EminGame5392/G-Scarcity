// Copyright (c) 2026 gortex — https://gortex.xyz — https://gortex.xyz/gmcplugins
// SPDX-License-Identifier: GPL-3.0-only
// gortex | https://g-world.fun

package xyz.gortex.gmcplugins.scarcity.paper;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.world.LootGenerateEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.loot.LootContext;
import org.bukkit.loot.LootTable;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.ServicesManager;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import xyz.gortex.gmcplugins.core.GCoreApi;
import xyz.gortex.gmcplugins.core.data.DatabaseRegistration;
import xyz.gortex.gmcplugins.core.data.DatabaseService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VolatileQuotasTest {
    private static final String ENABLED = "enable-volatile-quotas: true\nworlds: [mine, mine2]\nplayer-limit: 10\n";

    @Test
    void restoresPersonalQuotaAndSavesResetInBackground(@TempDir Path home) throws Exception {
        UUID player = UUID.randomUUID();
        String config = ENABLED + "quotas: {IRON_ORE: 1}\npersistence: {enabled: true, interval-seconds: 1}";
        Path file = home.resolve("local-quotas.tsv");
        Fixture first = new Fixture(config, true, home);
        assertTrue(first.breakBlock(player, Material.IRON_ORE, "mine", false));
        try {
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
            while (true) {
                first.tick.run();
                if (!first.breakBlock(player, Material.IRON_ORE, "mine", false)) {
                    break;
                }
                assertTrue(System.nanoTime() < deadline);
                Thread.sleep(5);
            }
            while (!Files.exists(file)) {
                first.tick.run();
                assertTrue(System.nanoTime() < deadline);
                Thread.sleep(5);
            }
            assertTrue(first.breakBlock(player, Material.IRON_ORE, "mine", false));
        } finally {
            first.listener.close();
        }
        Fixture restarted = new Fixture(config, true, home);
        try {
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
            UUID other = UUID.randomUUID();
            while (true) {
                restarted.tick.run();
                if (!restarted.breakBlock(other, Material.IRON_ORE, "mine", false)) {
                    break;
                }
                assertTrue(System.nanoTime() < deadline);
                Thread.sleep(5);
            }
            assertTrue(restarted.breakBlock(player, Material.IRON_ORE, "mine", false));
            restarted.listener.command(restarted.player(other, restarted.world("mine")), null,
                    "gscarcity", new String[] {"reset", "confirm"});
            assertTrue(restarted.breakBlock(player, Material.IRON_ORE, "mine", false));
            assertFalse(restarted.messages.contains("Локальные квоты сброшены."));
            while (!restarted.messages.contains("Локальные квоты сброшены.")) {
                restarted.tick.run();
                assertTrue(System.nanoTime() < deadline);
                Thread.sleep(5);
            }
            assertEquals(1, Files.readAllLines(file).size());
            assertFalse(restarted.breakBlock(player, Material.IRON_ORE, "mine", false));
        } finally {
            restarted.listener.close();
        }
    }

    @Test
    void countsSuccessfulBreaksPerPlayerAcrossConfiguredWorlds() throws Exception {
        Fixture state = new Fixture(ENABLED + "quotas: {IRON_ORE: 1}", true);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        assertFalse(state.breakBlock(first, Material.IRON_ORE, "other", false));
        assertFalse(state.breakBlock(first, Material.STONE, "mine", false));
        assertTrue(state.breakBlock(first, Material.IRON_ORE, "mine", true));
        assertFalse(state.breakBlock(first, Material.IRON_ORE, "mine2", false));
        assertTrue(state.breakBlock(first, Material.IRON_ORE, "mine", false));
        assertFalse(state.breakBlock(second, Material.IRON_ORE, "mine", false));
        assertEquals(Collections.singletonList("Лимит добычи исчерпан."), state.messages);

        EventHandler monitor = VolatileQuotas.class.getMethod("count", BlockBreakEvent.class)
                .getAnnotation(EventHandler.class);
        assertEquals(EventPriority.MONITOR, monitor.priority());
        assertFalse(monitor.ignoreCancelled());
    }

    @Test
    void networkQuotaUsesOnlyConfirmedUnitsAfterStorageFailureAndRefundsCancelledBreaks() throws Exception {
        Fixture state = new Fixture(ENABLED + "quotas: {IRON_ORE: 3}\n"
                + "network: {enabled: true, reservation-size: 2}", true);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        assertTrue(state.breakBlock(first, Material.IRON_ORE, "mine", false));
        state.tick.run();
        state.opened.complete(state.database);
        state.tick.run();
        state.tick.run();
        state.reservation.complete(new NetworkQuotaStorage.Grant(2, Long.MAX_VALUE));
        state.tick.run();
        assertTrue(state.breakBlock(first, Material.IRON_ORE, "mine", true));
        assertFalse(state.breakBlock(first, Material.IRON_ORE, "mine", false));
        assertFalse(state.breakBlock(second, Material.IRON_ORE, "mine2", false));
        assertTrue(state.breakBlock(first, Material.IRON_ORE, "mine", false));
        state.tick.run();
        state.reservation.completeExceptionally(new IllegalStateException("Нет соединения"));
        state.tick.run();
        assertTrue(state.breakBlock(second, Material.IRON_ORE, "mine2", false));
        state.listener.close();
        assertTrue(state.taskCancelled);
        assertTrue(state.databaseClosed);
    }

    @Test
    void retriesStorageOpeningWithoutFloodAndKeepsQuotaClosedUntilConfirmed() throws Exception {
        Fixture state = new Fixture(ENABLED + "quotas: {IRON_ORE: 3}\nnetwork: {enabled: true}", true);
        UUID player = UUID.randomUUID();
        try {
            state.rejectOpenSynchronously = true;
            state.tick.run();
            state.rejectOpenSynchronously = false;
            state.tick.run();
            state.tick.run();
            assertEquals(1, state.openCalls);
            assertTrue(state.breakBlock(player, Material.IRON_ORE, "mine", false));

            state.tick.run();
            assertEquals(2, state.openCalls);
            state.opened.completeExceptionally(new IllegalStateException("Нет соединения"));
            state.tick.run();
            state.opened = new CompletableFuture<>();
            for (int tick = 0; tick < 4; tick++) {
                state.tick.run();
            }
            assertEquals(2, state.openCalls);
            state.tick.run();
            assertEquals(3, state.openCalls);
            state.opened.complete(state.database);
            state.tick.run();
            state.rejectReservationSynchronously = true;
            state.tick.run();
            assertTrue(state.breakBlock(player, Material.IRON_ORE, "mine", false));
            state.rejectReservationSynchronously = false;
            state.tick.run();
            state.reservation.complete(new NetworkQuotaStorage.Grant(1, Long.MAX_VALUE));
            state.tick.run();
            assertFalse(state.breakBlock(player, Material.IRON_ORE, "mine", false));
            assertTrue(state.breakBlock(player, Material.IRON_ORE, "mine", false));
        } finally {
            state.listener.close();
        }
    }

    @Test
    void closesRegistrationThatBecomesAvailableAfterDisable() throws Exception {
        Fixture state = new Fixture(ENABLED + "quotas: {}\nnetwork: {enabled: true}", true);
        state.tick.run();
        state.listener.close();
        state.opened.complete(state.database);
        assertTrue(state.databaseClosed);
        assertTrue(state.taskCancelled);
    }

    @Test
    void refusesInvalidConfigurationAndAbsenceOfCoreAndStartsDisabledByDefault() throws Exception {
        Fixture disabled = new Fixture("{}", true);
        assertFalse(disabled.disabled);
        assertNull(disabled.listener);
        assertTrue(disabled.defaultSaved);

        Fixture noCore = new Fixture(ENABLED + "quotas: {}", false);
        assertTrue(noCore.disabled);
        assertFalse(noCore.defaultSaved);
        for (String yaml : new String[] {
                "enable-volatile-quotas: true\nworlds: mine\nplayer-limit: 10",
                ENABLED + "quotas: none",
                ENABLED + "quotas: {STICK: 2}",
                ENABLED + "quotas: {STONE: -1}",
                ENABLED + "window: invalid\nquotas: {}",
                ENABLED + "window: {mode: calendar, calendar-zone: bad/zone}\nquotas: {}",
                ENABLED + "window: {mode: rolling, rolling-seconds: '10'}\nquotas: {}",
                ENABLED + "window: {mode: unknown}\nquotas: {}",
                ENABLED + "entity-drop-quotas: false\nquotas: {}",
                ENABLED + "fishing-quotas: {AIR: 2}\nquotas: {}",
                ENABLED + "quotas: {STONE: 1, stone: 2}"}) {
            Fixture invalid = new Fixture(yaml, true);
            assertTrue(invalid.disabled, yaml);
            assertNull(invalid.listener);
        }
    }

    @Test
    void mobDropQuotaUsesTotalItemsAndLeavesUnregulatedLootAndOtherKillsAlone() throws Exception {
        Fixture state = new Fixture(ENABLED + "quotas: {}\nentity-drop-quotas: {BONE: 3}", true);
        UUID playerId = UUID.randomUUID();
        Player killer = state.player(playerId, state.world("mine"));
        assertEquals(2, state.mobDrops(killer, "other", false, Material.BONE, 2).get(0).getAmount());
        assertEquals(2, state.mobDrops(null, "mine", false, Material.BONE, 2).get(0).getAmount());
        assertEquals(2, state.mobDrops(killer, "mine", true, Material.BONE, 2).get(0).getAmount());
        assertEquals(2, state.mobDrops(killer, "mine", false, Material.BONE, 2).get(0).getAmount());

        List<ItemStack> filtered = state.mobDrops(killer, "mine", false, Material.BONE, 1, 1);
        assertEquals(1, filtered.size());
        assertEquals(Material.STICK, filtered.get(0).getType());
        assertEquals(1, state.mobDrops(killer, "mine", false, Material.BONE, 1).get(0).getAmount());
        assertEquals(Material.STICK, state.mobDrops(killer, "mine", false, Material.BONE, 1).get(0).getType());
    }

    @Test
    void fishingQuotaOnlyCountsAcceptedCaughtItemsAndIsSeparateFromMobLoot() throws Exception {
        Fixture state = new Fixture(ENABLED + "quotas: {}\nentity-drop-quotas: {COD: 2}\nfishing-quotas: {COD: 2}", true);
        UUID playerId = UUID.randomUUID();
        Player angler = state.player(playerId, state.world("mine"));
        assertFalse(state.fish(angler, PlayerFishEvent.State.CAUGHT_ENTITY, false, 2));
        assertTrue(state.fish(angler, PlayerFishEvent.State.CAUGHT_FISH, true, 2));
        assertFalse(state.fish(angler, PlayerFishEvent.State.CAUGHT_FISH, false, 2));
        assertTrue(state.fish(angler, PlayerFishEvent.State.CAUGHT_FISH, false, 1));
        assertEquals(Material.COD, state.mobDrops(angler, "mine", false, Material.COD, 2).get(0).getType());
        assertFalse(state.fish(state.player(playerId, state.world("other")), PlayerFishEvent.State.CAUGHT_FISH, false, 2));
    }

    @Test
    void blockDropQuotaLimitsItemsWithoutBlockingBlockBreakOrUnrelatedDrops() throws Exception {
        Fixture state = new Fixture(ENABLED + "quotas: {}\nblock-drop-quotas: {COBBLESTONE: 2}", true);
        UUID id = UUID.randomUUID();
        assertFalse(state.breakBlock(id, Material.STONE, "mine", false));
        assertEquals(2, state.blockDrops(id, false, 2).get(0).getItemStack().getAmount());
        List<Item> filtered = state.blockDrops(id, false, 1);
        assertEquals(1, filtered.size());
        assertEquals(Material.STICK, filtered.get(0).getItemStack().getType());
        assertFalse(state.breakBlock(id, Material.STONE, "mine", false));

        UUID other = UUID.randomUUID();
        assertEquals(2, state.blockDrops(other, true, 2).get(0).getItemStack().getAmount());
        assertEquals(2, state.blockDrops(other, false, 2).get(0).getItemStack().getAmount());
    }

    @Test
    void tracksNativeLootOnlyWithAnAttributedPlayerAndContainer() throws Exception {
        Fixture state = new Fixture(ENABLED + "quotas: {}\ncontainer-loot-quotas: {IRON_INGOT: 2}", true);
        World world = state.world("mine");
        Player player = state.player(UUID.randomUUID(), world);
        assertEquals(2, state.containerLoot(world, null, false, false, true).size());
        assertEquals(2, state.containerLoot(world, player, false, false, false).size());
        assertEquals(2, state.containerLoot(world, player, true, false, true).size());
        assertEquals(2, state.containerLoot(world, player, false, true, true).size());
        assertEquals(2, state.containerLoot(world, player, false, false, true).size());
        List<ItemStack> filtered = state.containerLoot(world, player, false, false, true);
        assertEquals(1, filtered.size());
        assertEquals(Material.STICK, filtered.get(0).getType());
        assertEquals(2, state.containerLoot(state.world("other"), player, false, false, true).size());
    }

    @Test
    void countsFullCraftingResultsAndRejectsBulkOrOversizedResult() throws Exception {
        Fixture state = new Fixture(ENABLED + "quotas: {}\ncrafting-quotas: {STICK: 4}", true);
        UUID id = UUID.randomUUID();
        Player player = state.player(id, state.world("mine"));
        assertFalse(state.craft(player, InventoryAction.NOTHING, false, Material.STICK, 4));
        assertFalse(state.craft(player, InventoryAction.MOVE_TO_OTHER_INVENTORY, false, Material.PAPER, 2));
        assertTrue(state.craft(player, InventoryAction.MOVE_TO_OTHER_INVENTORY, false, Material.STICK, 4));
        assertTrue(state.craft(player, InventoryAction.HOTBAR_SWAP, false, Material.STICK, 4));
        assertTrue(state.craft(player, InventoryAction.PICKUP_ALL, true, Material.STICK, 4));
        assertFalse(state.craft(player, InventoryAction.PICKUP_ALL, false, Material.STICK, 4));
        assertTrue(state.craft(player, InventoryAction.PICKUP_ALL, false, Material.STICK, 1));
        assertFalse(state.craft(state.player(id, state.world("other")), InventoryAction.PICKUP_ALL,
                false, Material.STICK, 4));
    }

    @Test
    void showsThePlayersOwnRemainingQuotaAndValidatesPages() throws Exception {
        Fixture state = new Fixture(ENABLED + "quotas: {STONE: 2}\ncrafting-quotas: {"
                + "COAL: 4, IRON_INGOT: 1, GOLD_INGOT: 1, PAPER: 1, STICK: 1, IRON_ORE: 1,"
                + " DIAMOND: 1, REDSTONE: 1, BONE: 1, ROTTEN_FLESH: 1, STRING: 1, EMERALD: 1}\n", true);
        UUID id = UUID.randomUUID();
        assertFalse(state.breakBlock(id, Material.STONE, "mine", false));
        Player player = state.player(id, state.world("mine"));
        state.listener.command(player, null, "gscarcity", new String[] {"status"});
        assertEquals(13, state.messages.size());
        assertTrue(state.messages.contains("Квоты, страница 1/2."));
        assertTrue(state.messages.contains("quotas: STONE — 1/2"));

        state.messages.clear();
        state.listener.command(state.player(UUID.randomUUID(), state.world("mine")), null,
                "gscarcity", new String[] {"status"});
        assertTrue(state.messages.contains("quotas: STONE — 2/2"));

        state.messages.clear();
        state.listener.command(player, null, "gscarcity", new String[] {"status", "2"});
        assertEquals(2, state.messages.size());
        assertTrue(state.messages.contains("Квоты, страница 2/2."));
        state.listener.command(player, null, "gscarcity", new String[] {"status", "bad"});
        assertTrue(state.messages.contains("Введите /gscarcity status <страница>."));
    }

    @Test
    void loadsBothTimedPoliciesAndRequiresPermissionAndConfirmationToReset() throws Exception {
        for (String mode : new String[] {"calendar", "rolling"}) {
            Fixture timed = new Fixture(ENABLED + "window: {mode: " + mode + "}\nquotas: {STONE: 1}", true);
            assertNotNull(timed.listener);
        }
        Fixture state = new Fixture(ENABLED + "window: {mode: permanent}\nquotas: {STONE: 1}", true);
        UUID player = UUID.randomUUID();
        assertFalse(state.breakBlock(player, Material.STONE, "mine", false));
        CommandSender denied = fake(CommandSender.class, (proxy, method, args) -> false);
        CommandSender operator = fake(CommandSender.class, (proxy, method, args) -> {
            switch (method.getName()) {
                case "hasPermission": return true;
                case "getName": return "Console";
                case "sendMessage": return null;
                default: throw new AssertionError(method);
            }
        });
        state.listener.command(denied, null, "gscarcity", new String[] {"reset", "confirm"});
        state.listener.command(operator, null, "gscarcity", new String[] {"reset"});
        assertTrue(state.breakBlock(player, Material.STONE, "mine", false));
        state.listener.command(operator, null, "gscarcity", new String[] {"reset", "confirm"});
        assertFalse(state.breakBlock(player, Material.STONE, "mine", false));
    }

    private static final class Fixture {
        final List<String> messages = new ArrayList<>();
        boolean disabled;
        boolean defaultSaved;
        boolean taskCancelled;
        boolean databaseClosed;
        VolatileQuotas listener;
        Runnable tick;
        CompletableFuture<DatabaseRegistration> opened = new CompletableFuture<>();
        CompletableFuture<NetworkQuotaStorage.Grant> reservation;
        int openCalls;
        boolean rejectOpenSynchronously;
        boolean rejectReservationSynchronously;
        final DatabaseRegistration database = fake(DatabaseRegistration.class, (proxy, method, args) -> {
            if (method.getName().equals("close")) {
                databaseClosed = true;
                return null;
            }
            if (rejectReservationSynchronously) {
                throw new IllegalStateException("Очередь резервирования закрыта.");
            }
            reservation = new CompletableFuture<>();
            return reservation;
        });

        Fixture(String yaml, boolean coreAvailable) throws Exception {
            this(yaml, coreAvailable, null);
        }

        Fixture(String yaml, boolean coreAvailable, Path data) throws Exception {
            YamlConfiguration config = new YamlConfiguration();
            config.loadFromString(yaml);
            DatabaseService storage = definition -> {
                openCalls++;
                if (rejectOpenSynchronously) {
                    throw new IllegalStateException("Очередь открытия закрыта.");
                }
                return opened;
            };
            GCoreApi core = fake(GCoreApi.class, (proxy, method, args) ->
                    fake(method.getReturnType(), (services, serviceMethod, keys) -> Optional.of(storage)));
            BukkitTask task = fake(BukkitTask.class, (proxy, method, args) -> {
                taskCancelled = true;
                return null;
            });
            BukkitScheduler scheduler = fake(BukkitScheduler.class, (proxy, method, args) -> {
                tick = (Runnable) args[1];
                return task;
            });
            ServicesManager services = fake(ServicesManager.class, (proxy, method, args) ->
                    coreAvailable ? core : null);
            PluginManager plugins = fake(PluginManager.class, (proxy, method, args) -> {
                switch (method.getName()) {
                    case "disablePlugin":
                        disabled = true;
                        return null;
                    case "registerEvents":
                        listener = (VolatileQuotas) args[0];
                        return null;
                    default: throw new AssertionError(method);
                }
            });
            Server server = fake(Server.class, (proxy, method, args) -> {
                switch (method.getName()) {
                    case "getServicesManager": return services;
                    case "getPluginManager": return plugins;
                    case "getScheduler": return scheduler;
                    default: throw new AssertionError(method);
                }
            });
            Logger logger = new Logger("G-Scarcity-test", null) {
                @Override public void log(java.util.logging.LogRecord record) {}
            };
            Plugin plugin = fake(Plugin.class, (proxy, method, args) -> {
                switch (method.getName()) {
                    case "getConfig": return config;
                    case "getServer": return server;
                    case "getLogger": return logger;
                    case "getDataFolder": return data.toFile();
                    case "saveDefaultConfig":
                        defaultSaved = true;
                        return null;
                    default: throw new AssertionError(method);
                }
            });
            VolatileQuotas.enable(plugin, Clock.systemUTC());
        }

        boolean breakBlock(UUID id, Material material, String name, boolean cancelledBeforeMonitor) {
            assertNotNull(listener);
            World world = world(name);
            Block block = fake(Block.class, (proxy, method, args) -> {
                switch (method.getName()) {
                    case "getType": return material;
                    case "getWorld": return world;
                    default: throw new AssertionError(method);
                }
            });
            Player player = player(id, world);
            BlockBreakEvent event = new BlockBreakEvent(block, player);
            listener.enforce(event);
            if (cancelledBeforeMonitor) {
                event.setCancelled(true);
            }
            listener.count(event);
            return event.isCancelled();
        }

        World world(String name) {
            return fake(World.class, (proxy, method, args) -> {
                assertEquals("getName", method.getName());
                return name;
            });
        }

        Player player(UUID id, World world) {
            return fake(Player.class, (proxy, method, args) -> {
                switch (method.getName()) {
                    case "getWorld": return world;
                    case "getUniqueId": return id;
                    case "getName": return "QuotaProbe";
                    case "hasPermission": return true;
                    case "sendMessage": return messages.add((String) args[0]);
                    default: throw new AssertionError(method);
                }
            });
        }

        List<ItemStack> mobDrops(Player killer, String name, boolean cancelled, Material type, int... quantities) {
            LivingEntity mob = fake(LivingEntity.class, (proxy, method, args) -> {
                switch (method.getName()) {
                    case "getWorld": return world(name);
                    case "getKiller": return killer;
                    default: throw new AssertionError(method);
                }
            });
            List<ItemStack> drops = new ArrayList<>();
            Arrays.stream(quantities).forEach(amount -> drops.add(new ItemStack(type, amount)));
            drops.add(new ItemStack(Material.STICK));
            EntityDeathEvent event = new EntityDeathEvent(mob, drops);
            listener.filterEntityDrops(event);
            event.setCancelled(cancelled);
            if (!event.isCancelled()) {
                listener.countEntityDrops(event);
            }
            return drops;
        }

        boolean fish(Player player, PlayerFishEvent.State state, boolean cancelled, int amount) {
            Item caught = fake(Item.class, (proxy, method, args) -> new ItemStack(Material.COD, amount));
            PlayerFishEvent event = new PlayerFishEvent(player, caught, null, state);
            listener.enforceFishing(event);
            if (cancelled) {
                event.setCancelled(true);
            }
            if (!event.isCancelled()) {
                listener.countFishing(event);
            }
            return event.isCancelled();
        }

        List<Item> blockDrops(UUID playerId, boolean cancelled, int amount) {
            World world = world("mine");
            Block block = fake(Block.class, (proxy, method, args) -> world);
            Item stone = fake(Item.class, (proxy, method, args) -> new ItemStack(Material.COBBLESTONE, amount));
            Item stick = fake(Item.class, (proxy, method, args) -> new ItemStack(Material.STICK));
            List<Item> drops = new ArrayList<>(Arrays.asList(stone, stick));
            BlockDropItemEvent event = new BlockDropItemEvent(block, null, player(playerId, world), drops);
            listener.filterBlockDrops(event);
            event.setCancelled(cancelled);
            if (!event.isCancelled()) {
                listener.countBlockDrops(event);
            }
            return drops;
        }

        List<ItemStack> containerLoot(World world, Player player, boolean byPlugin, boolean cancelled,
                                      boolean knownContainer) {
            Container holder = knownContainer ? fake(Container.class, (proxy, method, args) -> null) : null;
            LootTable table = fake(LootTable.class, (proxy, method, args) -> null);
            LootContext context = new LootContext.Builder(new Location(world, 0, 64, 0)).build();
            LootGenerateEvent event = new LootGenerateEvent(world, player, holder, table, context,
                    new ArrayList<>(Arrays.asList(new ItemStack(Material.IRON_INGOT, 2), new ItemStack(Material.STICK))),
                    byPlugin);
            listener.filterContainerLoot(event);
            event.setCancelled(cancelled);
            if (!event.isCancelled()) {
                listener.countContainerLoot(event);
            }
            return event.getLoot();
        }

        boolean craft(Player player, InventoryAction action, boolean cancelled, Material type, int amount) {
            Inventory inventory = fake(Inventory.class, (proxy, method, args) -> 10);
            InventoryView view = new InventoryView() {
                @Override public Inventory getTopInventory() { return inventory; }
                @Override public Inventory getBottomInventory() { return inventory; }
                @Override public HumanEntity getPlayer() { return player; }
                @Override public InventoryType getType() { return InventoryType.WORKBENCH; }
                @Override public String getTitle() { return "G-Scarcity-test"; }
            };
            ClickType click = action == InventoryAction.MOVE_TO_OTHER_INVENTORY ? ClickType.SHIFT_LEFT : ClickType.LEFT;
            CraftItemEvent event = new CraftItemEvent(null, view, InventoryType.SlotType.RESULT, 0, click, action) {
                @Override public ItemStack getCurrentItem() { return new ItemStack(type, amount); }
            };
            listener.enforceCrafting(event);
            if (cancelled) {
                event.setCancelled(true);
            }
            if (!event.isCancelled()) {
                listener.countCrafting(event);
            }
            return event.isCancelled();
        }
    }

    private static <T> T fake(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }
}
