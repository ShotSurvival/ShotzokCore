package com.shotzok.broadcast;

import com.shotzok.core.CommunicationConfigValidation;
import com.shotzok.core.OwnerConfigLoader;
import com.shotzok.core.OwnerConfigProfile;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.text.ConfigText;
import com.shotzok.core.text.ConfiguredLore;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

public final class ShotzokBroadcastPlugin implements Listener {
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();
    private static final Pattern URL_PATTERN = Pattern.compile("https?://\\S+");
    /** How long the custom-broadcast chat prompt waits before it stops capturing chat. */
    static final long INPUT_TIMEOUT_TICKS = 20L * 60L;

    private final ShotzokCorePlugin plugin;
    private final File auditFile;
    private final OwnerConfigLoader configLoader;
    /** A fresh token per prompt, so an old prompt's expiry task cannot cancel a newer prompt. */
    private final Map<UUID, Object> pendingInputs = new ConcurrentHashMap<>();
    private YamlConfiguration config;

    public ShotzokBroadcastPlugin(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
        this.auditFile = new File(new File(plugin.getDataFolder(), "logs"), "broadcast.log");
        this.configLoader = new OwnerConfigLoader(
                plugin,
                OwnerConfigProfile.BROADCAST);
    }

    public void onEnable() {
        initializeConfig();
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    public void onDisable() {
        pendingInputs.clear();
    }

    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("shotzokcore.broadcast.reload")) {
                message(sender, "no-permission");
                return true;
            }
            if (!reloadConfigSafely()) {
                return true;
            }
            message(sender, "reloaded");
            return true;
        }
        if (!canBroadcast(sender)) {
            message(sender, "no-permission");
            return true;
        }
        if (args.length == 0 || args[0].equalsIgnoreCase("gui")) {
            if (sender instanceof Player player) {
                openMenu(player);
            } else {
                message(sender, "usage");
            }
            return true;
        }
        broadcast(sender, String.join(" ", args), "custom-command", false);
        return true;
    }

    public List<String> onTabComplete(CommandSender sender, String[] args) {
        if (args.length != 1) {
            return List.of();
        }
        List<String> options = new ArrayList<>();
        if (canBroadcast(sender)) {
            options.add("gui");
        }
        if (sender.hasPermission("shotzokcore.broadcast.reload")) {
            options.add("reload");
        }
        String prefix = args[0].toLowerCase(Locale.ROOT);
        return options.stream().filter(value -> value.startsWith(prefix)).toList();
    }

    @EventHandler
    public void onMenuClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof BroadcastMenuHolder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!canBroadcast(player)) {
            player.closeInventory();
            message(player, "no-permission");
            return;
        }
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= event.getView().getTopInventory().getSize()) {
            return;
        }
        if (slot == config.getInt("menu.custom.slot", 10)) {
            play(player, "sounds.click");
            startInput(player);
            player.closeInventory();
            message(player, "custom-prompt");
            return;
        }
        ConfigurationSection presets = config.getConfigurationSection("menu.presets");
        if (presets != null) {
            for (String id : presets.getKeys(false)) {
                String path = "menu.presets." + id;
                if (config.getBoolean(path + ".enabled", true) && slot == config.getInt(path + ".slot", -1)) {
                    play(player, "sounds.confirm");
                    broadcast(player, config.getString(path + ".message", ""), "preset:" + id, true);
                    openMenu(player);
                    return;
                }
            }
        }
        if (slot == config.getInt("menu.close.slot", 26)) {
            play(player, "sounds.click");
            player.closeInventory();
        }
    }

    private void startInput(Player player) {
        Object token = new Object();
        pendingInputs.put(player.getUniqueId(), token);
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (pendingInputs.remove(player.getUniqueId(), token) && player.isOnline()) {
                message(player, "input-expired", "&cBroadcast input expired.");
            }
        }, INPUT_TIMEOUT_TICKS);
    }

    /**
     * Runs after the Admin Panel key prompt (LOWEST). A chat line another
     * prompt already consumed - above all an admin key - is never broadcast or
     * written to the broadcast log; the pending broadcast prompt is dropped
     * instead, so it cannot capture the player's next ordinary chat line.
     */
    @EventHandler(priority = EventPriority.LOW)
    public void onChat(AsyncChatEvent event) {
        Player player = event.getPlayer();
        if (pendingInputs.remove(player.getUniqueId()) == null) {
            return;
        }
        if (event.isCancelled()) {
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (player.isOnline()) {
                    message(player, "input-cancelled");
                }
            });
            return;
        }
        event.setCancelled(true);
        String input = PLAIN.serialize(event.message()).trim();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (input.equalsIgnoreCase("cancel")) {
                message(player, "input-cancelled");
                return;
            }
            if (!canBroadcast(player)) {
                message(player, "no-permission");
                return;
            }
            broadcast(player, input, "custom-gui", false);
            if (player.isOnline()) {
                openMenu(player);
            }
        });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        pendingInputs.remove(event.getPlayer().getUniqueId());
    }

    private void openMenu(Player player) {
        BroadcastMenuHolder holder = new BroadcastMenuHolder();
        int size = validSize(config.getInt("menu.size", 27));
        Inventory inventory = Bukkit.createInventory(holder, size, legacy(config.getString("menu.title", "&8Broadcasts")));
        holder.setInventory(inventory);
        fill(inventory);
        setItem(inventory, "menu.custom");
        ConfigurationSection presets = config.getConfigurationSection("menu.presets");
        if (presets != null) {
            for (String id : presets.getKeys(false)) {
                setItem(inventory, "menu.presets." + id);
            }
        }
        setItem(inventory, "menu.close");
        player.openInventory(inventory);
    }

    /**
     * @param configured true for owner-written presets, which keep the full
     *                   config text syntax; typed text only gets visual
     *                   formatting (see {@link ConfigText#userFormatted}).
     */
    private void broadcast(CommandSender sender, String text, String type, boolean configured) {
        if (text == null || text.isBlank()) {
            message(sender, "empty-message");
            return;
        }
        Bukkit.broadcast(linkedComponent(text, configured));
        audit(sender, type, text);
    }

    static Component linkedComponent(String input, boolean configured) {
        Matcher matcher = URL_PATTERN.matcher(input);
        Component result = Component.empty();
        int last = 0;
        while (matcher.find()) {
            if (matcher.start() > last) {
                result = result.append(segment(input.substring(last, matcher.start()), configured));
            }
            String url = matcher.group();
            result = result.append(Component.text(url)
                    .clickEvent(ClickEvent.openUrl(url)));
            last = matcher.end();
        }
        if (last < input.length()) {
            result = result.append(segment(input.substring(last), configured));
        }
        return result;
    }

    private static Component segment(String text, boolean configured) {
        return configured
                ? ConfigText.item(text, java.util.Map.of())
                : ConfigText.userFormatted(text);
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
        if (!config.getBoolean(path + ".enabled", true)) {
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
        List<Component> lore = ConfiguredLore.renderItems(
                config.getStringList(path + ".lore"),
                java.util.Map.of());
        if (!lore.isEmpty()) {
            meta.lore(lore);
        }
        stack.setItemMeta(meta);
        return stack;
    }

    private void play(Player player, String path) {
        if (!config.getBoolean(path + ".enabled", true)) {
            return;
        }
        String configured = config.getString(path + ".sound", "UI_BUTTON_CLICK");
        NamespacedKey key = NamespacedKey.minecraft(configured.toLowerCase(Locale.ROOT).replace('_', '.'));
        Sound sound = Registry.SOUNDS.get(key);
        if (sound != null) {
            player.playSound(player.getLocation(), sound, (float) config.getDouble(path + ".volume", 1.0D), (float) config.getDouble(path + ".pitch", 1.0D));
        }
    }

    private boolean canBroadcast(CommandSender sender) {
        return sender.hasPermission("shotzokcore.broadcast.use") || sender.hasPermission("shotzokcore.adminpanel.broadcast");
    }

    private void message(CommandSender sender, String key) {
        message(sender, key, key);
    }

    private void message(CommandSender sender, String key, String fallback) {
        String raw = config.getString("messages." + key, fallback);
        if (raw != null && !raw.isBlank()) {
            sender.sendMessage(legacy(config.getString("messages.prefix", "") + raw));
        }
    }

    private Component legacy(String input) {
        return ConfigText.item(input == null ? "" : input, java.util.Map.of());
    }

    private int validSize(int requested) {
        return Math.max(9, Math.min(54, ((requested + 8) / 9) * 9));
    }

    private void audit(CommandSender sender, String type, String message) {
        if (!config.getBoolean("audit.enabled", true)) {
            return;
        }
        String safe = message.replace('\r', ' ').replace('\n', ' ');
        String line = Instant.now() + " actor=" + sender.getName() + " type=" + type + " message=" + safe + System.lineSeparator();
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> appendAudit(line));
    }

    private synchronized void appendAudit(String line) {
        try {
            File parent = auditFile.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                getLogger().warning("Could not create broadcast log folder.");
                return;
            }
            Files.writeString(auditFile.toPath(), line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException exception) {
            getLogger().warning("Could not write broadcast audit log: " + exception.getMessage());
        }
    }

    private void initializeConfig() {
        try {
            this.config = configLoader.loadInitialValidated(
                    CommunicationConfigValidation::broadcast);
            logConfigMutation();
        } catch (IOException exception) {
            getLogger().severe(
                    "Could not initialize broadcast.yml: "
                            + exception.getMessage());
            throw new IllegalStateException(
                    "Could not initialize broadcast.yml.",
                    exception);
        }
    }

    private boolean reloadConfigSafely() {
        OwnerConfigLoader.ReloadResult<YamlConfiguration> result =
                configLoader.reloadValidated(
                        CommunicationConfigValidation::broadcast);
        if (!result.accepted()) {
            return false;
        }
        this.config = result.value();
        logConfigMutation();
        return true;
    }

    private void logConfigMutation() {
        if (configLoader.lastLoadMutated()) {
            getLogger().info(
                    "Updated broadcast.yml with missing default options.");
        }
    }

    private Logger getLogger() {
        return plugin.getLogger();
    }
}
