// Copyright (c) 2026 gortex — https://gortex.xyz — https://gortex.xyz/gmcplugins
// SPDX-License-Identifier: GPL-3.0-only
// gortex | https://g-world.fun

package xyz.gortex.gmcplugins.scarcity.paper;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.ZoneId;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.bukkit.Material;
import org.bukkit.block.Container;
import org.bukkit.block.DoubleChest;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.entity.minecart.StorageMinecart;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.world.LootGenerateEvent;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import xyz.gortex.gmcplugins.core.GCoreApi;
import xyz.gortex.gmcplugins.scarcity.common.QuotaLedger;
import xyz.gortex.gmcplugins.scarcity.common.QuotaWindow;

final class VolatileQuotas implements Listener {
    private static final int MAX_QUOTA = 1_000_000;
    private static final int STATUS_PAGE_SIZE = 12;
    private final Plugin plugin;
    private final Set<String> worlds = new HashSet<>();
    private final Map<Material, Rule> limits = new EnumMap<>(Material.class);
    private final Map<Material, Rule> blockDrops = new EnumMap<>(Material.class);
    private final Map<Material, Rule> entityDrops = new EnumMap<>(Material.class);
    private final Map<Material, Rule> catches = new EnumMap<>(Material.class);
    private final Map<Material, Rule> containerLoot = new EnumMap<>(Material.class);
    private final Map<Material, Rule> crafting = new EnumMap<>(Material.class);
    private final Map<String, Map<Material, Rule>> configuredRules = new LinkedHashMap<>();
    private QuotaLedger<Rule> ledger;

    private VolatileQuotas(Plugin plugin) {
        this.plugin = plugin;
    }

    static VolatileQuotas enable(Plugin plugin, Clock clock) {
        if (plugin.getServer().getServicesManager().load(GCoreApi.class) == null) {
            plugin.getLogger().severe("Сервис G-Core недоступен.");
            plugin.getServer().getPluginManager().disablePlugin(plugin);
            return null;
        }
        plugin.saveDefaultConfig();
        if (!plugin.getConfig().getBoolean("enable-volatile-quotas")) {
            return null;
        }
        VolatileQuotas quotas = new VolatileQuotas(plugin);
        try {
            quotas.load(clock);
        } catch (IllegalArgumentException | DateTimeException invalid) {
            plugin.getLogger().severe(invalid.getMessage());
            plugin.getServer().getPluginManager().disablePlugin(plugin);
            return null;
        }
        plugin.getServer().getPluginManager().registerEvents(quotas, plugin);
        return quotas;
    }

    private void load(Clock clock) {
        if (!plugin.getConfig().isList("worlds") || !plugin.getConfig().isInt("player-limit")) {
            throw new IllegalArgumentException("Проверьте worlds и player-limit.");
        }
        worlds.addAll(plugin.getConfig().getStringList("worlds"));
        ledger = new QuotaLedger<>(plugin.getConfig().getInt("player-limit"), clock, readWindow(plugin.getConfig()));
        readRules("quotas", limits, true);
        readRules("block-drop-quotas", blockDrops, false);
        readRules("entity-drop-quotas", entityDrops, false);
        readRules("fishing-quotas", catches, false);
        readRules("container-loot-quotas", containerLoot, false);
        readRules("crafting-quotas", crafting, false);
    }

    private void readRules(String path, Map<Material, Rule> rules, boolean blocks) {
        ConfigurationSection quotas = plugin.getConfig().getConfigurationSection(path);
        if (quotas == null && !blocks && !plugin.getConfig().contains(path)) {
            return;
        }
        if (quotas == null || quotas.getKeys(false).size() > 32) {
            throw new IllegalArgumentException("В " + path + " ожидается раздел максимум на 32 материала.");
        }
        for (String type : quotas.getKeys(false)) {
            Material material = Material.matchMaterial(type);
            int limit = quotas.getInt(type);
            if (material == null || !(blocks ? material.isBlock() : material.isItem())
                    || material.isAir() || rules.containsKey(material)
                    || !quotas.isInt(type) || limit < 0 || limit > MAX_QUOTA) {
                throw new IllegalArgumentException("Некорректная квота " + path + "." + type);
            }
            rules.put(material, new Rule(limit));
        }
        if (!rules.isEmpty()) {
            configuredRules.put(path, rules);
        }
    }

    private static QuotaWindow readWindow(ConfigurationSection config) {
        ConfigurationSection window = config.getConfigurationSection("window");
        if (window == null) {
            if (config.contains("window")) {
                throw new IllegalArgumentException("window должен быть разделом настроек.");
            }
            return QuotaWindow.permanent();
        }
        String mode = window.getString("mode", "permanent").toLowerCase(Locale.ROOT);
        switch (mode) {
            case "permanent":
                return QuotaWindow.permanent();
            case "calendar":
                QuotaWindow.Period period = QuotaWindow.Period.valueOf(
                        window.getString("calendar-period", "day").toUpperCase(Locale.ROOT));
                return QuotaWindow.calendar(period, ZoneId.of(window.getString("calendar-zone", "UTC")));
            case "rolling":
                if ((window.contains("rolling-seconds") && !window.isInt("rolling-seconds"))
                        || (window.contains("rolling-max-events") && !window.isInt("rolling-max-events"))) {
                    throw new IllegalArgumentException("Параметры скользящего окна должны быть целыми числами.");
                }
                return QuotaWindow.rolling(Duration.ofSeconds(window.getInt("rolling-seconds", 3600)),
                        window.getInt("rolling-max-events", 16_384));
            default:
                throw new IllegalArgumentException("Выберите window.mode: permanent, calendar или rolling.");
        }
    }

    boolean command(CommandSender sender, Command command, String alias, String[] arguments) {
        if (arguments.length >= 1 && "status".equalsIgnoreCase(arguments[0])) {
            if (arguments.length > 2) {
                return false;
            }
            showStatus(sender, arguments.length == 2 ? arguments[1] : "1");
            return true;
        }
        if (!sender.hasPermission("gscarcity.reset")) {
            sender.sendMessage(plugin.getConfig().getString("messages.no-command-permission", "Нет права на команду."));
            return true;
        }
        if (arguments.length != 2 || !"reset".equalsIgnoreCase(arguments[0])
                || !"confirm".equalsIgnoreCase(arguments[1])) {
            sender.sendMessage(plugin.getConfig().getString("messages.confirm-reset",
                    "Чтобы сбросить локальные квоты, выполните /gscarcity reset confirm."));
            return true;
        }
        ledger.reset();
        plugin.getLogger().info(() -> "Локальные квоты сброшены оператором " + sender.getName());
        sender.sendMessage(plugin.getConfig().getString("messages.reset", "Локальные квоты сброшены."));
        return true;
    }

    private void showStatus(CommandSender sender, String requestedPage) {
        if (!sender.hasPermission("gscarcity.status")) {
            sender.sendMessage(plugin.getConfig().getString("messages.no-command-permission", "Нет права на команду."));
            return;
        }
        if (!(sender instanceof Player)) {
            sender.sendMessage(plugin.getConfig().getString("messages.status-player-only", "Статус доступен игроку."));
            return;
        }
        if (configuredRules.isEmpty()) {
            sender.sendMessage(plugin.getConfig().getString("messages.status-empty", "Квоты не настроены."));
            return;
        }
        int pages = (configuredRules.values().stream().mapToInt(Map::size).sum() + STATUS_PAGE_SIZE - 1)
                / STATUS_PAGE_SIZE;
        int page;
        try {
            page = Integer.parseInt(requestedPage);
        } catch (NumberFormatException invalid) {
            page = 0;
        }
        if (page < 1 || page > pages) {
            sender.sendMessage(plugin.getConfig().getString("messages.status-invalid-page",
                    "Введите /gscarcity status <страница>."));
            return;
        }
        String header = plugin.getConfig().getString("messages.status-page", "Квоты, страница {page}/{pages}.");
        sender.sendMessage(header.replace("{page}", Integer.toString(page)).replace("{pages}", Integer.toString(pages)));
        UUID id = ((Player) sender).getUniqueId();
        String format = plugin.getConfig().getString("messages.status-line", "{source}: {material} — {remaining}/{limit}");
        int skip = (page - 1) * STATUS_PAGE_SIZE;
        int emitted = 0;
        for (Map.Entry<String, Map<Material, Rule>> source : configuredRules.entrySet()) {
            for (Map.Entry<Material, Rule> entry : source.getValue().entrySet()) {
                if (skip > 0) {
                    skip--;
                    continue;
                }
                if (emitted == STATUS_PAGE_SIZE) {
                    return;
                }
                Rule rule = entry.getValue();
                sender.sendMessage(format.replace("{source}", source.getKey())
                        .replace("{material}", entry.getKey().name())
                        .replace("{remaining}", Integer.toString(ledger.remaining(id, rule, rule.limit)))
                        .replace("{limit}", Integer.toString(rule.limit)));
                emitted++;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void enforce(BlockBreakEvent event) {
        Material type = event.getBlock().getType();
        Rule rule = limits.get(type);
        if (rule != null && worlds.contains(event.getBlock().getWorld().getName())
                && !ledger.available(event.getPlayer().getUniqueId(), rule, rule.limit)) {
            event.setCancelled(true);
            notifyDenied(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void count(BlockBreakEvent event) {
        Material type = event.getBlock().getType();
        Rule rule = limits.get(type);
        if (rule != null && worlds.contains(event.getBlock().getWorld().getName())) {
            ledger.record(event.getPlayer().getUniqueId(), rule, rule.limit);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void filterEntityDrops(EntityDeathEvent event) {
        Player killer = creditedKiller(event);
        if (killer != null) {
            filterDrops(killer, event.getDrops(), entityDrops, Function.identity());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void filterBlockDrops(BlockDropItemEvent event) {
        if (trackedBlockDrops(event)) {
            filterDrops(event.getPlayer(), event.getItems(), blockDrops, Item::getItemStack);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void countBlockDrops(BlockDropItemEvent event) {
        if (trackedBlockDrops(event)) {
            ledger.recordBatch(event.getPlayer().getUniqueId(),
                    dropAmounts(event.getItems(), blockDrops, Item::getItemStack), rule -> rule.limit);
        }
    }

    private boolean trackedBlockDrops(BlockDropItemEvent event) {
        return !blockDrops.isEmpty() && worlds.contains(event.getBlock().getWorld().getName());
    }

    private <T> void filterDrops(Player player, List<T> drops, Map<Material, Rule> rules, Function<T, ItemStack> stack) {
        Map<Rule, Integer> amounts = dropAmounts(drops, rules, stack);
        amounts.entrySet().removeIf(entry ->
                ledger.available(player.getUniqueId(), entry.getKey(), entry.getKey().limit, entry.getValue()));
        if (!amounts.isEmpty()) {
            drops.removeIf(drop -> drop != null && amounts.containsKey(ruleFor(stack.apply(drop), rules)));
            notifyDenied(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void countEntityDrops(EntityDeathEvent event) {
        Player killer = creditedKiller(event);
        if (killer != null) {
            ledger.recordBatch(killer.getUniqueId(),
                    dropAmounts(event.getDrops(), entityDrops, Function.identity()), rule -> rule.limit);
        }
    }

    private Player creditedKiller(EntityDeathEvent event) {
        if (entityDrops.isEmpty() || event.getEntity() instanceof Player
                || !worlds.contains(event.getEntity().getWorld().getName())) {
            return null;
        }
        return event.getEntity().getKiller();
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void filterContainerLoot(LootGenerateEvent event) {
        Player player = containerOpener(event);
        if (player != null) {
            filterDrops(player, event.getLoot(), containerLoot, Function.identity());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void countContainerLoot(LootGenerateEvent event) {
        Player player = containerOpener(event);
        if (player != null) {
            ledger.recordBatch(player.getUniqueId(),
                    dropAmounts(event.getLoot(), containerLoot, Function.identity()), rule -> rule.limit);
        }
    }

    private Player containerOpener(LootGenerateEvent event) {
        if (containerLoot.isEmpty() || event.isPlugin() || !(event.getEntity() instanceof Player)
                || !worlds.contains(event.getWorld().getName())) {
            return null;
        }
        InventoryHolder holder = event.getInventoryHolder();
        return holder instanceof Container || holder instanceof DoubleChest || holder instanceof StorageMinecart
                ? (Player) event.getEntity() : null;
    }

    private static <T> Map<Rule, Integer> dropAmounts(List<T> drops, Map<Material, Rule> rules,
                                                      Function<T, ItemStack> stack) {
        Map<Rule, Integer> amounts = new HashMap<>();
        for (T entry : drops) {
            ItemStack drop = entry == null ? null : stack.apply(entry);
            Rule rule = ruleFor(drop, rules);
            if (rule != null && drop.getAmount() > 0) {
                amounts.merge(rule, Math.min(MAX_QUOTA + 1, drop.getAmount()),
                        (first, second) -> Math.min(MAX_QUOTA + 1, first + second));
            }
        }
        return amounts;
    }

    private static Rule ruleFor(ItemStack item, Map<Material, Rule> rules) {
        return item == null ? null : rules.get(item.getType());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void enforceFishing(PlayerFishEvent event) {
        ItemStack caught = fishingCatch(event);
        Rule rule = caught == null ? null : catches.get(caught.getType());
        if (rule != null && !ledger.available(event.getPlayer().getUniqueId(), rule, rule.limit, caught.getAmount())) {
            event.setCancelled(true);
            notifyDenied(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void countFishing(PlayerFishEvent event) {
        ItemStack caught = fishingCatch(event);
        Rule rule = caught == null ? null : catches.get(caught.getType());
        if (rule != null) {
            ledger.record(event.getPlayer().getUniqueId(), rule, rule.limit, caught.getAmount());
        }
    }

    private ItemStack fishingCatch(PlayerFishEvent event) {
        if (catches.isEmpty() || event.getState() != PlayerFishEvent.State.CAUGHT_FISH
                || !(event.getCaught() instanceof Item)
                || !worlds.contains(event.getPlayer().getWorld().getName())) {
            return null;
        }
        return ((Item) event.getCaught()).getItemStack();
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void enforceCrafting(CraftItemEvent event) {
        ItemStack result = craftResult(event);
        Rule rule = ruleFor(result, crafting);
        if (rule == null || event.getAction() == InventoryAction.NOTHING) {
            return;
        }
        Player player = (Player) event.getWhoClicked();
        if (event.getAction() != InventoryAction.PICKUP_ALL) {
            event.setCancelled(true);
            player.sendMessage(plugin.getConfig().getString("messages.craft-single-only",
                    "Заберите весь результат одним обычным кликом."));
        } else if (!ledger.available(player.getUniqueId(), rule, rule.limit, result.getAmount())) {
            event.setCancelled(true);
            notifyDenied(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void countCrafting(CraftItemEvent event) {
        if (event.getAction() == InventoryAction.PICKUP_ALL) {
            ItemStack result = craftResult(event);
            Rule rule = ruleFor(result, crafting);
            if (rule != null) {
                ledger.record(event.getWhoClicked().getUniqueId(), rule, rule.limit, result.getAmount());
            }
        }
    }

    private ItemStack craftResult(CraftItemEvent event) {
        if (crafting.isEmpty() || event.getSlotType() != InventoryType.SlotType.RESULT
                || !(event.getWhoClicked() instanceof Player)
                || !worlds.contains(event.getWhoClicked().getWorld().getName())) {
            return null;
        }
        return event.getCurrentItem();
    }

    private void notifyDenied(Player player) {
        player.sendMessage(plugin.getConfig().getString("messages.denied", "Лимит добычи исчерпан."));
    }

    private static final class Rule {
        final int limit;

        Rule(int limit) {
            this.limit = limit;
        }
    }
}
