package com.shotzok.advancementxp.command;

import com.shotzok.advancementxp.AdvancementXpPlugin;
import com.shotzok.advancementxp.config.PluginConfig;
import com.shotzok.advancementxp.data.PlayerData;
import com.shotzok.advancementxp.data.PlayerDataService;
import com.shotzok.advancementxp.data.TopCache;
import com.shotzok.advancementxp.feedback.FeedbackService;
import com.shotzok.advancementxp.gui.LeaderboardMenu;
import com.shotzok.advancementxp.gui.LevelMenu;
import com.shotzok.advancementxp.reward.RewardService;
import com.shotzok.advancementxp.service.LevelChangeResult;
import com.shotzok.advancementxp.service.LevelService;
import com.shotzok.advancementxp.text.Messages;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

public final class LevelCommand implements CommandExecutor, TabCompleter {
    private final AdvancementXpPlugin plugin;
    private final PlayerDataService playerDataService;
    private final LevelService levelService;
    private final RewardService rewardService;
    private final FeedbackService feedbackService;
    private final LevelMenu levelMenu;
    private final LeaderboardMenu leaderboardMenu;
    private final TopCache topCache;

    public LevelCommand(AdvancementXpPlugin plugin, PluginConfig ignoredConfig, Messages ignoredMessages, PlayerDataService playerDataService, LevelService levelService, RewardService rewardService, FeedbackService feedbackService, LevelMenu levelMenu, LeaderboardMenu leaderboardMenu, TopCache topCache) {
        this.plugin = plugin;
        this.playerDataService = playerDataService;
        this.levelService = levelService;
        this.rewardService = rewardService;
        this.feedbackService = feedbackService;
        this.levelMenu = levelMenu;
        this.leaderboardMenu = leaderboardMenu;
        this.topCache = topCache;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equalsIgnoreCase("rebirth")) {
            if (!(sender instanceof Player player)) {
                messages().send(sender, "player-only");
                return true;
            }
            if (!has(sender, "advancementxp.rebirth")) {
                messages().send(sender, "no-permission");
                return true;
            }
            levelMenu.openRebirth(player, 0, false);
            return true;
        }
        if (command.getName().equalsIgnoreCase("leaderboards")) {
            return leaderboardsRoot(sender, args);
        }
        if (args.length == 0 || (args.length == 1 && openedFromMenu(args))) {
            if (!(sender instanceof Player player)) {
                help(sender);
                return true;
            }
            if (!has(sender, "advancementxp.level")) {
                messages().send(sender, "no-permission");
                return true;
            }
            levelMenu.openLevel(player, openedFromMenu(args));
            return true;
        }

        String sub = args[0].toLowerCase();
        return switch (sub) {
            case "leaderboards" -> leaderboards(sender, openedFromMenu(args), true);
            case "leaderboard", "top" -> leaderboard(sender, openedFromMenu(args));
            case "claim" -> claim(sender, args);
            case "claimall" -> claimAll(sender);
            case "set" -> set(sender, args);
            case "addxp" -> addXp(sender, args);
            case "removexp" -> removeXp(sender, args);
            case "reload" -> reload(sender);
            case "help" -> help(sender);
            default -> {
                messages().send(sender, "unknown-command");
                yield true;
            }
        };
    }

    private boolean leaderboard(CommandSender sender, boolean returnToMenu) {
        if (!has(sender, "advancementxp.top")) {
            messages().send(sender, "no-permission");
            return true;
        }
        if (sender instanceof Player player) {
            leaderboardMenu.open(player, returnToMenu);
            return true;
        }
        List<PlayerData> top = topCache.top(10);
        if (top.isEmpty()) {
            messages().send(sender, "top-empty");
            return true;
        }
        messages().send(sender, "top-header");
        for (int index = 0; index < top.size(); index++) {
            PlayerData data = top.get(index);
            messages().send(sender, "top-line", Map.of(
                    "position", String.valueOf(index + 1),
                    "player", data.name().isBlank() ? data.uuid().toString() : data.name(),
                    "rebirths", String.valueOf(data.rebirths()),
                    "level", String.valueOf(data.level()),
                    "xp", String.valueOf(data.xp())
            ));
        }
        return true;
    }

    private boolean leaderboardsRoot(CommandSender sender, String[] args) {
        if (!has(sender, "advancementxp.top")) {
            messages().send(sender, "no-permission");
            return true;
        }
        if (!(sender instanceof Player player)) {
            return leaderboard(sender, openedFromMenu(args));
        }
        if (args.length == 0 || (args.length == 1 && openedFromMenu(args))) {
            levelMenu.openLeaderboards(player, openedFromMenu(args));
            return true;
        }
        leaderboardMenu.openBoard(player, args[0], openedFromMenu(args));
        return true;
    }

    private boolean leaderboards(CommandSender sender, boolean returnToMenu) {
        return leaderboards(sender, returnToMenu, false);
    }

    private boolean leaderboards(CommandSender sender, boolean returnToMenu, boolean fromLevel) {
        if (!has(sender, "advancementxp.top")) {
            messages().send(sender, "no-permission");
            return true;
        }
        if (!(sender instanceof Player player)) {
            return leaderboard(sender, returnToMenu);
        }
        if (fromLevel) {
            levelMenu.openLeaderboardsFromLevel(player, returnToMenu);
            return true;
        }
        levelMenu.openLeaderboards(player, returnToMenu);
        return true;
    }

    private boolean claim(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            messages().send(sender, "player-only");
            return true;
        }
        if (!has(sender, "advancementxp.level")) {
            messages().send(sender, "no-permission");
            return true;
        }
        if (args.length < 2) {
            help(sender);
            return true;
        }
        Integer level = integer(args[1]);
        if (level == null) {
            messages().send(sender, "invalid-number");
            return true;
        }
        if (level < 1 || level > config().maxLevel()) {
            messages().send(sender, "invalid-level", Map.of("max_level", String.valueOf(config().maxLevel())));
            return true;
        }
        rewardService.claim(player, level);
        return true;
    }

    private boolean claimAll(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            messages().send(sender, "player-only");
            return true;
        }
        if (!has(sender, "advancementxp.level")) {
            messages().send(sender, "no-permission");
            return true;
        }
        rewardService.claimAll(player);
        return true;
    }

    private boolean set(CommandSender sender, String[] args) {
        if (!has(sender, "advancementxp.admin.set")) {
            messages().send(sender, "no-permission");
            return true;
        }
        if (args.length < 3) {
            help(sender);
            return true;
        }
        Optional<PlayerData> target = target(args[1]);
        if (target.isEmpty()) {
            messages().send(sender, "player-not-found");
            return true;
        }
        Integer level = integer(args[2]);
        if (level == null) {
            messages().send(sender, "invalid-number");
            return true;
        }
        if (level < 1 || level > config().maxLevel()) {
            messages().send(sender, "invalid-level", Map.of("max_level", String.valueOf(config().maxLevel())));
            return true;
        }
        PlayerData data = target.get();
        data.setLevel(level);
        data.setXp(0L);
        playerDataService.save(data);
        messages().send(sender, "admin-set", Map.of("player", data.name(), "level", String.valueOf(level)));
        Player online = Bukkit.getPlayer(data.uuid());
        if (online != null) {
            messages().send(online, "target-level-set", Map.of("level", String.valueOf(level)));
        }
        plugin.getLogger().info(sender.getName() + " set " + data.name() + " to AdvancementXP level " + level + ".");
        return true;
    }

    private boolean addXp(CommandSender sender, String[] args) {
        if (!has(sender, "advancementxp.admin.addxp")) {
            messages().send(sender, "no-permission");
            return true;
        }
        if (args.length < 3) {
            help(sender);
            return true;
        }
        Optional<PlayerData> target = target(args[1]);
        if (target.isEmpty()) {
            messages().send(sender, "player-not-found");
            return true;
        }
        Long amount = positiveLong(args[2]);
        if (amount == null) {
            messages().send(sender, "invalid-amount");
            return true;
        }
        PlayerData data = target.get();
        LevelChangeResult result = levelService.addXp(data, amount);
        playerDataService.save(data);
        messages().send(sender, "admin-addxp", Map.of("player", data.name(), "xp", String.valueOf(amount)));
        Player online = Bukkit.getPlayer(data.uuid());
        if (online != null) {
            messages().send(online, "target-xp-added", Map.of("xp", String.valueOf(amount)));
            feedbackService.sendXpFeedback(online, amount, result);
        }
        plugin.getLogger().info(sender.getName() + " added " + amount + " AdvancementXP to " + data.name() + ". Levels gained: " + result.gainedLevels());
        return true;
    }

    private boolean removeXp(CommandSender sender, String[] args) {
        if (!has(sender, "advancementxp.admin.removexp")) {
            messages().send(sender, "no-permission");
            return true;
        }
        if (args.length < 3) {
            help(sender);
            return true;
        }
        Optional<PlayerData> target = target(args[1]);
        if (target.isEmpty()) {
            messages().send(sender, "player-not-found");
            return true;
        }
        Long amount = positiveLong(args[2]);
        if (amount == null) {
            messages().send(sender, "invalid-amount");
            return true;
        }
        PlayerData data = target.get();
        levelService.removeXp(data, amount);
        playerDataService.save(data);
        messages().send(sender, "admin-removexp", Map.of("player", data.name(), "xp", String.valueOf(amount)));
        Player online = Bukkit.getPlayer(data.uuid());
        if (online != null) {
            messages().send(online, "target-xp-removed", Map.of("xp", String.valueOf(amount)));
        }
        plugin.getLogger().info(sender.getName() + " removed " + amount + " AdvancementXP from " + data.name() + ".");
        return true;
    }

    private boolean reload(CommandSender sender) {
        if (!has(sender, "advancementxp.admin.reload")) {
            messages().send(sender, "no-permission");
            return true;
        }
        if (plugin.reloadPluginConfig()) {
            messages().send(sender, "reload");
        }
        return true;
    }

    private boolean help(CommandSender sender) {
        messages().send(sender, "help");
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equalsIgnoreCase("rebirth")) {
            return List.of();
        }
        if (args.length == 1) {
            if (command.getName().equalsIgnoreCase("leaderboards")) {
                List<String> values = new ArrayList<>();
                if (has(sender, "advancementxp.top")) {
                    values.addAll(leaderboardMenu.boards().stream().map(com.shotzok.advancementxp.gui.LeaderboardDefinition::id).toList());
                }
                return filter(values, args[0]);
            }
            List<String> values = new ArrayList<>();
            if (has(sender, "advancementxp.top")) values.add("leaderboard");
            if (has(sender, "advancementxp.top")) values.add("leaderboards");
            if (has(sender, "advancementxp.level")) values.add("claim");
            if (has(sender, "advancementxp.level")) values.add("claimall");
            if (has(sender, "advancementxp.admin.set")) values.add("set");
            if (has(sender, "advancementxp.admin.addxp")) values.add("addxp");
            if (has(sender, "advancementxp.admin.removexp")) values.add("removexp");
            if (has(sender, "advancementxp.admin.reload")) values.add("reload");
            values.add("help");
            return filter(values, args[0]);
        }
        if (args.length == 2 && List.of("set", "addxp", "removexp").contains(args[0].toLowerCase())) {
            return filter(Bukkit.getOnlinePlayers().stream().map(Player::getName).toList(), args[1]);
        }
        return List.of();
    }

    private Optional<PlayerData> target(String name) {
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) {
            return Optional.of(playerDataService.get(online));
        }
        return playerDataService.findByName(name);
    }

    private boolean has(CommandSender sender, String permission) {
        return sender.hasPermission(permission);
    }

    private Integer integer(String raw) {
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private Long positiveLong(String raw) {
        try {
            long value = Long.parseLong(raw);
            return value > 0 ? value : null;
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private List<String> filter(List<String> values, String prefix) {
        return values.stream().filter(value -> value.toLowerCase().startsWith(prefix.toLowerCase())).toList();
    }

    private PluginConfig config() {
        return plugin.pluginConfig();
    }

    private Messages messages() {
        return plugin.messages();
    }

    private boolean openedFromMenu(String[] args) {
        for (String arg : args) {
            if (arg.equalsIgnoreCase("__menu")) {
                return true;
            }
        }
        return false;
    }

}
