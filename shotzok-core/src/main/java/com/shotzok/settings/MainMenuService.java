package com.shotzok.settings;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

public final class MainMenuService {
    private static final Set<String> MENU_CONTEXT_ROOTS = Set.of(
            "settings", "profile", "rules", "home", "spawn",
            "leaderboards", "leaderboard",
            "challenges", "challenge", "keyshop", "tpa", "guide", "rank",
            "ranks", "creator", "ah", "sell", "bank");
    private final ShotzokSettingsPlugin plugin;

    public MainMenuService(ShotzokSettingsPlugin plugin) {
        this.plugin = plugin;
    }

    public List<MainMenuButton> buttons() {
        ConfigurationSection section = plugin.getConfig().getConfigurationSection("main-menu.buttons");
        if (section == null) {
            return List.of();
        }

        List<MainMenuButton> buttons = new ArrayList<>();
        for (String key : section.getKeys(false)) {
            String path = "main-menu.buttons." + key;
            String command = cleanCommand(plugin.getConfig().getString(path + ".command", ""));
            if (isRetiredMenuCommand(command)) {
                continue;
            }
            buttons.add(new MainMenuButton(
                    key,
                    plugin.getConfig().getString(path + ".label", key),
                    command,
                    material(path + ".material", Material.STONE_BUTTON),
                    plugin.getConfig().getInt(path + ".slot", 10 + buttons.size())
            ));
        }
        return buttons;
    }

    public void execute(Player player, MainMenuButton button) {
        if (button.command().isBlank() || isRetiredMenuCommand(button.command())) {
            return;
        }
        Bukkit.getScheduler().runTask(plugin.bukkitPlugin(), () -> {
            player.performCommand(menuAwareCommand(button.command()));
            // Commands without their own GUI (e.g. /spawn, /store) leave the chest menu open;
            // close it for those so the old click-to-close behavior is preserved.
            if (player.getOpenInventory().getTopInventory().getHolder() instanceof MainMenuHolder) {
                player.closeInventory();
            }
        });
    }

    public static String menuAwareCommand(String command) {
        String cleaned = command == null ? "" : command.trim();
        if (cleaned.isBlank()) {
            return cleaned;
        }
        String[] tokens = cleaned.split("\\s+");
        String root = tokens[0].toLowerCase(Locale.ROOT);
        boolean alreadyMarked = java.util.Arrays.stream(tokens)
                .anyMatch(token -> token.equalsIgnoreCase("__menu"));
        if (root.equals("ah") && !alreadyMarked) {
            return tokens.length == 1
                    ? "ah __menu"
                    : "ah __menu " + cleaned.substring(tokens[0].length()).trim();
        }
        if (MENU_CONTEXT_ROOTS.contains(root) && !alreadyMarked) {
            return cleaned + " __menu";
        }
        return cleaned;
    }

    /**
     * The one filter for main-menu buttons whose feature has been retired.
     * {@code /menu}, its chest fallback and the pause-screen dialog (built in
     * the bootstrapper) all use this, so a retirement cannot reach one surface
     * and miss another.
     */
    public static boolean isRetiredMenuCommand(String command) {
        return isArchivedQuestCommand(command)
                || isRetiredProgressionCommand(command)
                || isRetiredAltCommand(command);
    }

    static boolean isArchivedQuestCommand(String command) {
        String cleaned = command == null ? "" : command.trim();
        while (cleaned.startsWith("/")) {
            cleaned = cleaned.substring(1);
        }
        if (cleaned.isBlank()) {
            return false;
        }
        String root = cleaned.split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        return root.equals("quest") || root.equals("quests");
    }

    static boolean isRetiredProgressionCommand(String command) {
        String cleaned = command == null ? "" : command.trim();
        while (cleaned.startsWith("/")) {
            cleaned = cleaned.substring(1);
        }
        if (cleaned.isBlank()) {
            return false;
        }
        String root = cleaned.split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        return root.equals("level") || root.equals("axp")
                || root.equals("advancementxp") || root.equals("rebirth");
    }

    static boolean isRetiredAltCommand(String command) {
        String cleaned = command == null ? "" : command.trim().replaceFirst("^/+", "");
        String root = cleaned.split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        if (root.startsWith("shotzokcore:")) root = root.substring("shotzokcore:".length());
        return root.equals("alt") || root.equals("alts");
    }

    private String cleanCommand(String command) {
        String cleaned = command == null ? "" : command.trim();
        while (cleaned.startsWith("/")) {
            cleaned = cleaned.substring(1);
        }
        return cleaned;
    }

    private Material material(String path, Material fallback) {
        String value = plugin.getConfig().getString(path, fallback.name());
        try {
            return Material.valueOf(value);
        } catch (IllegalArgumentException exception) {
            plugin.getLogger().warning("Invalid material in config at " + path + ": " + value);
            return fallback;
        }
    }
}
