package com.shotzok.core;

import com.shotzok.core.text.ConfigText;
import com.shotzok.core.text.ConfiguredLore;
import com.shotzok.core.ui.EconomyUiNavigation;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

public final class ShotzokRulesPlugin implements Listener {
    private final ShotzokCorePlugin plugin;
    private final OwnerConfigLoader configLoader;
    // Players whose next inventory-close should NOT auto-return to the main menu,
    // because they clicked an explicit "back" button that already opened it.
    private YamlConfiguration config;

    public ShotzokRulesPlugin(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
        this.configLoader = new OwnerConfigLoader(
                plugin,
                OwnerConfigProfile.RULES);
    }

    public void onDisable() {
        // Nothing to clean up yet; kept so ShotzokCorePlugin can disable every module uniformly.
    }

    public void onEnable() {
        initializeConfig();
        getServer().getPluginManager().registerEvents(this, plugin);
    }

    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("shotzokcore.rules.reload")) {
                message(sender, "no-permission");
                return true;
            }
            if (!reloadConfigSafely()) {
                return true;
            }
            message(sender, "reloaded");
            return true;
        }
        if (!(sender instanceof Player player)) {
            message(sender, "player-only");
            return true;
        }
        if (!player.hasPermission("shotzokcore.rules.use")) {
            message(player, "no-permission");
            return true;
        }
        open(player, 0, openedFromMenu(args));
        return true;
    }

    public List<String> onTabComplete(CommandSender sender, String[] args) {
        if (args.length == 1 && sender.hasPermission("shotzokcore.rules.reload") && "reload".startsWith(args[0].toLowerCase())) {
            return List.of("reload");
        }
        return List.of();
    }

    private void open(Player player, int page, boolean returnToMenu) {
        List<Map<?, ?>> categories = config.getMapList("categories");
        if (!categories.isEmpty()) {
            openCategories(player, returnToMenu, categories);
            return;
        }
        List<String> rules = config.getStringList("rules");
        List<Integer> slots = ruleSlots();
        int pageSize = Math.max(1, slots.size());
        int maxPage = rules.isEmpty() ? 0 : Math.max(0, (rules.size() - 1) / pageSize);
        int safePage = Math.max(0, Math.min(page, maxPage));
        RulesHolder holder = new RulesHolder(safePage, returnToMenu);
        Inventory inventory = Bukkit.createInventory(holder, size(), legacy(replace(config.getString("gui.title", "&8Rules &7(%page%/%max_page%)"), pageReplacements(safePage, maxPage))));
        holder.setInventory(inventory);

        int offset = safePage * pageSize;
        for (int index = 0; index < slots.size(); index++) {
            int ruleIndex = offset + index;
            if (ruleIndex >= rules.size()) {
                break;
            }
            Map<String, String> replacements = Map.of(
                    "number", String.valueOf(ruleIndex + 1),
                    "rule", rules.get(ruleIndex)
            );
            inventory.setItem(slots.get(index), item(
                    material("gui.rule-item.material", Material.PAPER),
                    config.getString("gui.rule-item.name", "&eRule #%number%"),
                    config.getStringList("gui.rule-item.lore"),
                    replacements
            ));
        }

        if (safePage > 0) {
            inventory.setItem(config.getInt("gui.previous-slot", 18), item(material("gui.previous-item.material", Material.ARROW), config.getString("gui.previous-item.name", "&ePrevious Page"), config.getStringList("gui.previous-item.lore"), Map.of("page", String.valueOf(safePage))));
        }
        if (safePage < maxPage) {
            inventory.setItem(config.getInt("gui.next-slot", 26), item(material("gui.next-item.material", Material.ARROW), config.getString("gui.next-item.name", "&eNext Page"), config.getStringList("gui.next-item.lore"), Map.of("page", String.valueOf(safePage + 2))));
        }
        if (returnToMenu) {
            inventory.setItem(config.getInt("gui.back-slot", 22), item(material("gui.back-item.material", Material.ARROW), config.getString("gui.back-item.name", "&eBack"), config.getStringList("gui.back-item.lore"), Map.of()));
        }
        player.openInventory(inventory);
    }

    private void openCategories(Player player, boolean returnToMenu, List<Map<?, ?>> categories) {
        RulesHolder holder = new RulesHolder(0, returnToMenu);
        Inventory inventory = Bukkit.createInventory(holder, size(), legacy(replace(config.getString("gui.title", "&8Rules"), pageReplacements(0, 0))));
        holder.setInventory(inventory);

        List<Integer> slots = categorySlots();
        for (int index = 0; index < slots.size() && index < categories.size(); index++) {
            Map<?, ?> category = categories.get(index);
            Object rawName = category.get("name");
            Object rawMaterial = category.get("material");
            String name = rawName == null ? "&eRules" : String.valueOf(rawName);
            Material icon = Material.matchMaterial(rawMaterial == null ? "PAPER" : String.valueOf(rawMaterial));
            List<String> lore = categoryLore(category);
            inventory.setItem(slots.get(index), item(icon == null ? Material.PAPER : icon, name, lore, Map.of()));
        }
        if (returnToMenu) {
            inventory.setItem(config.getInt("gui.back-slot", 22), item(material("gui.back-item.material", Material.ARROW), config.getString("gui.back-item.name", "&eBack"), config.getStringList("gui.back-item.lore"), Map.of()));
        }
        player.openInventory(inventory);
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!(event.getView().getTopInventory().getHolder() instanceof RulesHolder holder)) {
            return;
        }
        event.setCancelled(true);
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= event.getView().getTopInventory().getSize()) {
            return;
        }
        if (slot == config.getInt("gui.previous-slot", 18) && holder.page() > 0) {
            open(player, holder.page() - 1, holder.returnToMenu());
            return;
        }
        if (slot == config.getInt("gui.next-slot", 26) && holder.page() < maxPage()) {
            open(player, holder.page() + 1, holder.returnToMenu());
            return;
        }
        if (holder.returnToMenu() && slot == config.getInt("gui.back-slot", 22)) {
            // Plugin close first, so the Escape-return below never also fires.
            player.closeInventory();
            plugin.openMainMenu(player);
        }
    }

    /**
     * Escape returns to the main menu; page switches, the Back button, death
     * and disconnect do not. See {@link EconomyUiNavigation#returnAfterPlayerClose}.
     */
    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)
                || !(event.getView().getTopInventory().getHolder() instanceof RulesHolder holder)
                || !holder.returnToMenu()) {
            return;
        }
        EconomyUiNavigation.returnAfterPlayerClose(plugin, event,
                () -> true, () -> true, () -> plugin.openMainMenu(player));
    }

    private int maxPage() {
        int pageSize = Math.max(1, ruleSlots().size());
        List<String> rules = config.getStringList("rules");
        return rules.isEmpty() ? 0 : Math.max(0, (rules.size() - 1) / pageSize);
    }

    private ItemStack item(Material material, String name, List<String> lore, Map<String, String> replacements) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(legacy(replace(name, replacements)));
        meta.lore(ConfiguredLore.visibleLines(lore).stream()
                .map(line -> replace(line, replacements))
                .flatMap(line -> wrapLoreLine(line).stream())
                .filter(line -> !line.isEmpty())
                .map(this::legacy)
                .toList());
        stack.setItemMeta(meta);
        return stack;
    }

    private List<Integer> ruleSlots() {
        List<Integer> slots = config.getIntegerList("gui.rule-slots");
        return slots.isEmpty() ? List.of(10, 11, 12, 13, 14, 15, 16) : slots;
    }

    private List<Integer> categorySlots() {
        List<Integer> slots = config.getIntegerList("gui.category-slots");
        return slots.isEmpty() ? List.of(10, 12, 14, 16) : slots;
    }

    private List<String> categoryLore(Map<?, ?> category) {
        Object value = category.get("rules");
        if (!(value instanceof List<?> list)) {
            return List.of("&7No rules configured.");
        }
        List<String> lore = new ArrayList<>();
        for (Object rule : list) {
            lore.addAll(wrapLoreLine("&7- &f" + rule, "&7  &f"));
        }
        return lore;
    }

    private List<String> wrapLoreLine(String line) {
        return wrapLoreLine(line, activeColor(line));
    }

    private List<String> wrapLoreLine(String line, String continuationPrefix) {
        if (line == null || line.isEmpty()) {
            return List.of();
        }
        if (!config.getBoolean("gui.wrap-lore", true)) {
            return List.of(line);
        }
        int width = Math.max(12, config.getInt("gui.wrap-width", 42));
        if (visibleLength(line) <= width) {
            return List.of(line);
        }
        String firstPrefix = prefixBeforeContent(line);
        String text = visibleText(line.substring(firstPrefix.length())).trim();
        if (text.isBlank()) {
            return List.of(line);
        }
        List<String> wrapped = new ArrayList<>();
        String currentPrefix = firstPrefix;
        StringBuilder current = new StringBuilder(currentPrefix);
        int currentLength = visibleLength(currentPrefix);
        for (String word : text.split("\\s+")) {
            int wordLength = visibleLength(word);
            if (currentLength > visibleLength(currentPrefix) && currentLength + 1 + wordLength > width) {
                wrapped.add(current.toString());
                currentPrefix = continuationPrefix == null ? "" : continuationPrefix;
                current = new StringBuilder(currentPrefix);
                currentLength = visibleLength(currentPrefix);
            }
            if (currentLength > visibleLength(currentPrefix)) {
                current.append(' ');
                currentLength++;
            }
            current.append(word);
            currentLength += wordLength;
        }
        if (currentLength > visibleLength(currentPrefix)) {
            wrapped.add(current.toString());
        }
        return wrapped.isEmpty() ? List.of(line) : wrapped;
    }

    private String prefixBeforeContent(String line) {
        int index = 0;
        while (index < line.length()) {
            if (line.charAt(index) == '&' && index + 1 < line.length()) {
                index += 2;
                continue;
            }
            char current = line.charAt(index);
            if (Character.isLetterOrDigit(current)) {
                break;
            }
            index++;
        }
        return line.substring(0, index);
    }

    private String activeColor(String line) {
        String active = "";
        for (int index = 0; index + 1 < line.length(); index++) {
            if (line.charAt(index) == '&') {
                char code = Character.toLowerCase(line.charAt(index + 1));
                if ((code >= '0' && code <= '9') || (code >= 'a' && code <= 'f') || code == 'r') {
                    active = "&" + code;
                }
                index++;
            }
        }
        return active;
    }

    private String visibleText(String input) {
        StringBuilder output = new StringBuilder();
        for (int index = 0; index < input.length(); index++) {
            if (input.charAt(index) == '&' && index + 1 < input.length()) {
                index++;
                continue;
            }
            output.append(input.charAt(index));
        }
        return output.toString();
    }

    private int visibleLength(String input) {
        return visibleText(input).length();
    }

    private int size() {
        int size = config.getInt("gui.size", 27);
        return Math.max(9, Math.min(54, ((size + 8) / 9) * 9));
    }

    private Material material(String path, Material fallback) {
        Material material = Material.matchMaterial(config.getString(path, fallback.name()));
        return material == null ? fallback : material;
    }

    private Map<String, String> pageReplacements(int page, int maxPage) {
        return Map.of("page", String.valueOf(page + 1), "max_page", String.valueOf(maxPage + 1));
    }

    private String replace(String input, Map<String, String> replacements) {
        String output = input == null ? "" : input;
        for (Map.Entry<String, String> entry : replacements.entrySet()) {
            output = output.replace("%" + entry.getKey() + "%", entry.getValue());
        }
        return output;
    }

    private Component legacy(String input) {
        return ConfigText.item(input == null ? "" : input, java.util.Map.of());
    }

    private void message(CommandSender sender, String key) {
        String raw = config.getString("messages." + key, key);
        if (raw == null || raw.isBlank()) {
            return;
        }
        sender.sendMessage(legacy(config.getString("messages.prefix", "") + raw));
    }

    private boolean openedFromMenu(String[] args) {
        for (String arg : args) {
            if (arg.equalsIgnoreCase("__menu")) {
                return true;
            }
        }
        return false;
    }

    private void initializeConfig() {
        try {
            this.config = configLoader.loadInitialValidated(
                    PlayerInterfaceConfigValidation::rules);
            logConfigMutation();
        } catch (IOException exception) {
            getLogger().severe(
                    "Could not initialize rules.yml: "
                            + exception.getMessage());
            throw new IllegalStateException(
                    "Could not initialize rules.yml.",
                    exception);
        }
    }

    private boolean reloadConfigSafely() {
        OwnerConfigLoader.ReloadResult<YamlConfiguration> result =
                configLoader.reloadValidated(
                        PlayerInterfaceConfigValidation::rules);
        if (!result.accepted()) {
            return false;
        }
        this.config = result.value();
        logConfigMutation();
        return true;
    }

    private void logConfigMutation() {
        if (configLoader.lastLoadMutated()) {
            getLogger().info("Updated rules.yml with missing default options.");
        }
    }

    private Server getServer() {
        return plugin.getServer();
    }

    private Logger getLogger() {
        return plugin.getLogger();
    }

    private static final class RulesHolder implements InventoryHolder {
        private final int page;
        private final boolean returnToMenu;
        private Inventory inventory;

        private RulesHolder(int page, boolean returnToMenu) {
            this.page = page;
            this.returnToMenu = returnToMenu;
        }

        private int page() {
            return page;
        }

        private boolean returnToMenu() {
            return returnToMenu;
        }

        private void setInventory(Inventory inventory) {
            this.inventory = inventory;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
