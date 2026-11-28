package com.shotzok.core;

import com.shotzok.core.text.ConfigText;
import com.shotzok.core.text.ConfiguredLore;
import com.shotzok.core.ui.EconomyUiNavigation;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

public final class ShotzokGuidePlugin implements Listener {
    private final ShotzokCorePlugin plugin;
    private final OwnerConfigLoader configLoader;
    private YamlConfiguration config;

    public ShotzokGuidePlugin(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
        this.configLoader = new OwnerConfigLoader(
                plugin,
                OwnerConfigProfile.GUIDE,
                ShotzokGuidePlugin::migrateGuideConfig);
    }

    public void onEnable() {
        initializeConfig();
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    public void onDisable() {
        // No scheduled repeating tasks or persistent resources to clean up.
    }

    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("shotzokcore.guide.reload")) {
                message(sender, "no-permission");
                return true;
            }
            if (!reloadConfigSafely()) {
                return true;
            }
            message(sender, "reloaded");
            return true;
        }
        if (!sender.hasPermission("shotzokcore.guide.use")) {
            message(sender, "no-permission");
            return true;
        }
        if (!(sender instanceof Player player)) {
            message(sender, "player-only");
            return true;
        }
        openMenu(player, openedFromMenu(args));
        return true;
    }

    public List<String> onTabComplete(CommandSender sender, String[] args) {
        if (args.length == 1
                && sender.hasPermission("shotzokcore.guide.reload")
                && "reload".startsWith(args[0].toLowerCase(Locale.ROOT))) {
            return List.of("reload");
        }
        return List.of();
    }

    @EventHandler
    public void onFirstJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (!GuideFirstJoinReminder.shouldStart(
                player,
                config.getBoolean("first-join.enabled", true))) {
            return;
        }
        String actionbar = config.getString("first-join.actionbar", "");
        if (actionbar == null || actionbar.isBlank()) {
            List<String> legacyLines = config.getStringList("first-join.lines");
            actionbar = legacyLines.isEmpty() ? "" : legacyLines.getFirst();
        }
        if (actionbar.isBlank()) {
            return;
        }
        long delay = Math.max(0L, config.getLong("first-join.delay-ticks", 40L));
        long duration = Math.max(
                1L,
                Math.min(3_600L, config.getLong("first-join.duration-seconds", 60L))) * 20L;
        long interval = Math.max(
                1L,
                config.getLong("first-join.repeat-interval-ticks", 40L));
        GuideFirstJoinReminder.schedule(
                plugin,
                plugin.getServer().getScheduler(),
                player,
                legacy(actionbar),
                delay,
                duration,
                interval);
    }

    @EventHandler
    public void onMenuClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof GuideMenuHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= event.getView().getTopInventory().getSize()) {
            return;
        }
        ConfigurationSection buttons = config.getConfigurationSection("menu.buttons");
        if (buttons != null) {
            for (String id : buttons.getKeys(false)) {
                String path = "menu.buttons." + id;
                if (!config.getBoolean(path + ".enabled", true) || slot != config.getInt(path + ".slot", -1)) {
                    continue;
                }
                String command = cleanCommand(config.getString(path + ".command", ""));
                if (!command.isBlank() && !isArchivedQuestCommand(command)) {
                    // A plugin close never triggers the Escape-return below.
                    player.closeInventory();
                    player.performCommand(command);
                }
                return;
            }
        }
        if (slot == config.getInt("menu.close.slot", 26)) {
            player.closeInventory();
            if (holder.returnToMenu()) {
                plugin.openMainMenu(player);
            }
        }
    }

    /**
     * Escape from a guide opened through the main menu returns there. The
     * shared helper ignores plugin closes, inventory switches, death and
     * disconnect, so no per-player suppression flag is needed or left behind.
     */
    @EventHandler
    public void onMenuClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)
                || !(event.getView().getTopInventory().getHolder() instanceof GuideMenuHolder holder)
                || !holder.returnToMenu()) {
            return;
        }
        EconomyUiNavigation.returnAfterPlayerClose(plugin, event,
                () -> true, () -> true, () -> plugin.openMainMenu(player));
    }

    private void openMenu(Player player, boolean returnToMenu) {
        GuideMenuHolder holder = new GuideMenuHolder(returnToMenu);
        Inventory inventory = Bukkit.createInventory(holder, menuSize(), legacy(config.getString("menu.title", "&8ShotSurvival Guide")));
        holder.setInventory(inventory);
        fill(inventory);
        ConfigurationSection buttons = config.getConfigurationSection("menu.buttons");
        if (buttons != null) {
            for (String id : buttons.getKeys(false)) {
                setItem(inventory, "menu.buttons." + id);
            }
        }
        setItem(inventory, "menu.close");
        player.openInventory(inventory);
    }

    private void fill(Inventory inventory) {
        if (!config.getBoolean("menu.filler.enabled", false)) {
            return;
        }
        ItemStack filler = item("menu.filler");
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            inventory.setItem(slot, filler);
        }
    }

    private void setItem(Inventory inventory, String path) {
        if (!config.getBoolean(path + ".enabled", true)
                || isArchivedQuestCommand(config.getString(path + ".command", ""))) {
            return;
        }
        int slot = config.getInt(path + ".slot", -1);
        if (slot >= 0 && slot < inventory.getSize()) {
            inventory.setItem(slot, item(path));
        }
    }

    private ItemStack item(String path) {
        Material material = Material.matchMaterial(config.getString(path + ".material", "PAPER"));
        ItemStack stack = new ItemStack(material == null ? Material.PAPER : material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(legacy(config.getString(path + ".name", " ")));
        List<Component> lore = ConfiguredLore.visibleLines(
                        config.getStringList(path + ".lore")).stream()
                .map(this::legacy)
                .toList();
        if (!lore.isEmpty()) {
            meta.lore(lore);
        }
        stack.setItemMeta(meta);
        return stack;
    }

    private int menuSize() {
        int requested = config.getInt("menu.size", 27);
        return Math.max(9, Math.min(54, ((requested + 8) / 9) * 9));
    }

    private String cleanCommand(String input) {
        String command = input == null ? "" : input.trim();
        while (command.startsWith("/")) {
            command = command.substring(1);
        }
        return command;
    }

    static boolean isArchivedQuestCommand(String input) {
        String command = input == null ? "" : input.trim();
        while (command.startsWith("/")) {
            command = command.substring(1);
        }
        if (command.isBlank()) {
            return false;
        }
        String root = command.split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        return root.equals("quest") || root.equals("quests");
    }

    private boolean openedFromMenu(String[] args) {
        for (String arg : args) {
            if (arg.equalsIgnoreCase("__menu")) {
                return true;
            }
        }
        return false;
    }

    private void message(CommandSender sender, String key) {
        String raw = config.getString("messages." + key, key);
        if (raw != null && !raw.isBlank()) {
            sender.sendMessage(legacy(config.getString("messages.prefix", "") + raw));
        }
    }

    private Component legacy(String input) {
        return ConfigText.item(input == null ? "" : input, java.util.Map.of());
    }

    private void initializeConfig() {
        try {
            this.config = configLoader.loadInitialValidated(
                    PlayerInterfaceConfigValidation::guide);
            logConfigMutation();
        } catch (IOException exception) {
            getLogger().severe(
                    "Could not initialize guide.yml: "
                            + exception.getMessage());
            throw new IllegalStateException(
                    "Could not initialize guide.yml.",
                    exception);
        }
    }

    private boolean reloadConfigSafely() {
        OwnerConfigLoader.ReloadResult<YamlConfiguration> result =
                configLoader.reloadValidated(
                        PlayerInterfaceConfigValidation::guide);
        if (!result.accepted()) {
            return false;
        }
        this.config = result.value();
        logConfigMutation();
        return true;
    }

    private void logConfigMutation() {
        if (configLoader.lastLoadMutated()) {
            getLogger().info("Updated guide.yml with missing default options.");
        }
    }

    static void migrateGuideConfig(
            YamlConfiguration current,
            YamlConfiguration defaults
    ) {
        removeArchivedQuestConfig(current);
        if (current.contains("menu.buttons.levels")) {
            current.set("menu.buttons.levels", null);
        }
    }

    static boolean removeArchivedQuestConfig(YamlConfiguration current) {
        ConfigurationSection buttons = current.getConfigurationSection("menu.buttons");
        if (buttons == null) {
            return false;
        }
        boolean changed = false;
        for (String key : List.copyOf(buttons.getKeys(false))) {
            String path = "menu.buttons." + key;
            if (isArchivedQuestCommand(current.getString(path + ".command", ""))) {
                current.set(path, null);
                changed = true;
            }
        }
        return changed;
    }

    private Logger getLogger() {
        return plugin.getLogger();
    }
}
