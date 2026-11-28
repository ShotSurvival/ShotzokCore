package com.shotzok.advancementxp.gui;

import com.shotzok.core.BedrockClients;
import com.shotzok.advancementxp.config.PluginConfig;
import com.shotzok.advancementxp.data.PlayerData;
import com.shotzok.advancementxp.data.PlayerDataService;
import com.shotzok.advancementxp.reward.ClaimResult;
import com.shotzok.advancementxp.reward.LevelRewardPolicy;
import com.shotzok.advancementxp.reward.RewardService;
import com.shotzok.advancementxp.service.LevelService;
import com.shotzok.advancementxp.service.RebirthService;
import com.shotzok.advancementxp.text.Messages;
import com.shotzok.advancementxp.text.Text;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import net.kyori.adventure.text.event.ClickCallback;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

public final class LevelMenu implements Listener {
    private final JavaPlugin plugin;
    private final PlayerDataService playerDataService;
    private final LevelService levelService;
    private final RewardService rewardService;
    private final RebirthService rebirthService;
    private final Messages messages;
    // Players whose next inventory-close should NOT auto-return to the main menu,
    // because they clicked an explicit "back" button that already opened it.
    private final java.util.Set<UUID> suppressMenuReturn = new java.util.HashSet<>();
    private LeaderboardMenu leaderboardMenu;
    private PluginConfig config;

    public LevelMenu(JavaPlugin plugin, PluginConfig config, Messages messages, PlayerDataService playerDataService,
            LevelService levelService, RewardService rewardService, RebirthService rebirthService) {
        this.plugin = plugin;
        this.config = config;
        this.playerDataService = playerDataService;
        this.levelService = levelService;
        this.rewardService = rewardService;
        this.rebirthService = rebirthService;
        this.messages = messages;
    }

    public void setConfig(PluginConfig config) {
        this.config = config;
    }

    public void setLeaderboardMenu(LeaderboardMenu leaderboardMenu) {
        this.leaderboardMenu = leaderboardMenu;
    }

    public void openLevel(Player player) {
        openLevel(player, 0);
    }

    public void openLevel(Player player, boolean returnToMenu) {
        openLevel(player, 0, returnToMenu);
    }

    public void openLevel(Player player, int page) {
        openLevel(player, page, false);
    }

    public void openLevel(Player player, int page, boolean returnToMenu) {
        List<Integer> slots = rewardSlots();
        if (slots.isEmpty()) {
            return;
        }
        int maxPage = maxLevelPage(slots);
        int safePage = Math.max(0, Math.min(page, maxPage));
        AdvancementMenuHolder holder = new AdvancementMenuHolder(AdvancementMenuHolder.Type.LEVEL, safePage, returnToMenu);
        Inventory inventory = Bukkit.createInventory(holder, menuSize("gui.size"), Text.legacy(replace(config.string("gui.title", "&8Advancement Levels"), pageReplacements(safePage, maxPage))));
        holder.setInventory(inventory);

        fill(inventory, "gui.filler");
        PlayerData data = playerDataService.get(player);
        for (int index = 0; index < slots.size(); index++) {
            int level = safePage * slots.size() + index + 1;
            if (level > config.maxLevel()) {
                continue;
            }
            inventory.setItem(slots.get(index), levelItem(data, level));
        }
        if (safePage > 0) {
            inventory.setItem(config.integer("gui.previous-slot", 18), item(config.material("gui.previous-item.material", Material.ARROW),
                    config.string("gui.previous-item.name", "&ePrevious Page"),
                    config.stringList("gui.previous-item.lore"),
                    Map.of("page", String.valueOf(safePage))));
        }
        if (safePage < maxPage) {
            inventory.setItem(config.integer("gui.next-slot", 26), item(config.material("gui.next-item.material", Material.ARROW),
                    config.string("gui.next-item.name", "&eNext Page"),
                    config.stringList("gui.next-item.lore"),
                    Map.of("page", String.valueOf(safePage + 2))));
        }
        inventory.setItem(config.integer("gui.claim-all-slot", 22), item(config.material("gui.claim-all-item.material", Material.CHEST),
                config.string("gui.claim-all-item.name", "&aClaim All Rewards"),
                config.stringList("gui.claim-all-item.lore"),
                Map.of()));
        if (config.bool("rebirth.gui.enabled", true)) {
            inventory.setItem(config.integer("rebirth.gui.slot", 8), rebirthItem(player, data));
        }
        if (returnToMenu) {
            inventory.setItem(config.integer("gui.back-to-menu-slot", 0), item(config.material("gui.back-to-menu-item.material", Material.ARROW),
                    config.string("gui.back-to-menu-item.name", "&eBack"),
                    config.stringList("gui.back-to-menu-item.lore"),
                    Map.of()));
        }
        player.openInventory(inventory);
    }

    public void openLeaderboards(Player player, boolean returnToMenu) {
        openLeaderboards(player, returnToMenu, false);
    }

    public void openLeaderboardsFromLevel(Player player, boolean returnToMenu) {
        openLeaderboards(player, returnToMenu, true);
    }

    private void openLeaderboards(Player player, boolean returnToMenu, boolean returnToLevel) {
        if (shouldUseLeaderboardsDialog(player)) {
            try {
                openLeaderboardsDialog(player, returnToMenu, returnToLevel);
                return;
            } catch (RuntimeException exception) {
                plugin.getLogger().warning("Could not open leaderboards dialog for " + player.getName() + "; using fallback GUI.");
            }
        }
        openLeaderboardsFallback(player, returnToMenu, returnToLevel);
    }

    private void openLeaderboardsDialog(Player player, boolean returnToMenu, boolean returnToLevel) {
        List<ActionButton> buttons = new ArrayList<>();
        for (String id : leaderboardEntryIds()) {
            String path = "leaderboards-menu.entries." + id;
            buttons.add(dialogButton(config.string(path + ".name", id), p -> {
                p.closeDialog();
                Bukkit.getScheduler().runTask(plugin, () -> openBoardFromOverview(p, id, returnToMenu, returnToLevel));
            }));
        }
        if (buttons.isEmpty()) {
            buttons.add(dialogButton(config.string("leaderboards-menu.level-item.name", "&eLevel Leaderboard"), p -> {
                    p.closeDialog();
                    Bukkit.getScheduler().runTask(plugin, () -> openBoardFromOverview(p, "", returnToMenu, returnToLevel));
                }));
        }

        player.showDialog(Dialog.create(factory -> factory.empty()
                .base(DialogBase.builder(Text.component(config.string("leaderboards-menu.title", "&8Leaderboards")))
                        .canCloseWithEscape(!returnToMenu && !returnToLevel)
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.NONE)
                        .build())
                .type(DialogType.multiAction(buttons, dialogBackButton(returnToMenu, returnToLevel),
                        Math.max(1, config.integer("leaderboards-menu.dialog.columns", 1))))));
    }

    private void openBoardFromOverview(Player player, String boardId, boolean returnToMenu, boolean returnToLevel) {
        if (leaderboardMenu == null) {
            Bukkit.dispatchCommand(player, boardId.isBlank()
                    ? "level leaderboard" + (returnToMenu ? " __menu" : "")
                    : "leaderboards " + boardId + (returnToMenu ? " __menu" : ""));
            return;
        }
        if (boardId.isBlank()) {
            leaderboardMenu.open(player, 0, returnToMenu, returnToLevel, true);
        } else {
            leaderboardMenu.openBoard(player, boardId, 0, returnToMenu, returnToLevel, true);
        }
    }

    private ActionButton dialogBackButton(boolean returnToMenu, boolean returnToLevel) {
        return dialogButton(config.string("leaderboards-menu.back-item.name", "&eBack"), player -> {
            player.closeDialog();
            if (returnToMenu) {
                openMainMenu(player);
                return;
            }
            if (returnToLevel) {
                openLevel(player);
            }
        });
    }

    private ActionButton dialogButton(String label, Consumer<Player> action) {
        return ActionButton.builder(Text.component(label))
                .width(Math.max(1, config.integer("leaderboards-menu.dialog.button-width", 340)))
                .action(DialogAction.customClick((response, audience) -> {
                    if (audience instanceof Player player) {
                        Bukkit.getScheduler().runTask(plugin, () -> action.accept(player));
                    }
                }, ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(5)).build()))
                .build();
    }

    private void openLeaderboardsFallback(Player player, boolean returnToMenu, boolean returnToLevel) {
        AdvancementMenuHolder holder = new AdvancementMenuHolder(AdvancementMenuHolder.Type.LEADERBOARDS, 0, returnToMenu, returnToLevel);
        Inventory inventory = Bukkit.createInventory(holder, menuSize("leaderboards-menu.size"), Text.legacy(config.string("leaderboards-menu.title", "&8Leaderboards")));
        holder.setInventory(inventory);

        fill(inventory, "leaderboards-menu.filler");
        List<String> ids = leaderboardEntryIds();
        if (ids.isEmpty()) {
            inventory.setItem(config.integer("leaderboards-menu.level-slot", 13), item(config.material("leaderboards-menu.level-item.material", Material.EXPERIENCE_BOTTLE),
                    config.string("leaderboards-menu.level-item.name", "&eLevel Leaderboard"),
                    config.stringList("leaderboards-menu.level-item.lore"),
                    Map.of()));
        } else {
            for (int index = 0; index < ids.size(); index++) {
                String id = ids.get(index);
                String path = "leaderboards-menu.entries." + id;
                int slot = config.integer(path + ".slot", fallbackLeaderboardSlot(index));
                inventory.setItem(slot, item(config.material(path + ".material", Material.WRITABLE_BOOK),
                        config.string(path + ".name", id),
                        config.stringList(path + ".lore"),
                        Map.of()));
            }
        }
        inventory.setItem(config.integer("leaderboards-menu.back-slot", 22), item(config.material("leaderboards-menu.back-item.material", Material.ARROW),
                config.string("leaderboards-menu.back-item.name", "&eBack"),
                leaderboardsBackLore(returnToMenu, returnToLevel),
                Map.of()));

        player.openInventory(inventory);
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!(event.getView().getTopInventory().getHolder() instanceof AdvancementMenuHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (event.getRawSlot() < 0 || event.getRawSlot() >= event.getView().getTopInventory().getSize()) {
            return;
        }
        if (holder.type() == AdvancementMenuHolder.Type.LEVEL) {
            handleLevelClick(player, holder, event.getRawSlot());
            return;
        }
        if (holder.type() == AdvancementMenuHolder.Type.REBIRTH) {
            handleRebirthOverviewClick(player, holder, event.getRawSlot());
            return;
        }
        if (holder.type() == AdvancementMenuHolder.Type.REBIRTH_CONFIRM) {
            handleRebirthConfirmClick(player, holder, event.getRawSlot());
            return;
        }
        if (holder.type() == AdvancementMenuHolder.Type.LEADERBOARDS) {
            handleLeaderboardsClick(player, holder, event.getRawSlot());
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        if (!(event.getView().getTopInventory().getHolder() instanceof AdvancementMenuHolder holder)) {
            return;
        }
        if (holder.type() == AdvancementMenuHolder.Type.REBIRTH
                || holder.type() == AdvancementMenuHolder.Type.REBIRTH_CONFIRM) {
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (player.isOnline()
                        && holder.returnToLevel()
                        && !(player.getOpenInventory().getTopInventory().getHolder() instanceof AdvancementMenuHolder)) {
                    openLevel(player, holder.page(), holder.returnToMenu());
                }
            });
            return;
        }
        if (!holder.returnToMenu()) {
            return;
        }
        if (holder.type() != AdvancementMenuHolder.Type.LEVEL && holder.type() != AdvancementMenuHolder.Type.LEADERBOARDS) {
            return;
        }
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (suppressMenuReturn.remove(player.getUniqueId())) {
                return;
            }
            if (player.getOpenInventory().getTopInventory().getHolder() instanceof AdvancementMenuHolder) {
                return;
            }
            openMainMenu(player);
        });
    }

    private void handleLevelClick(Player player, AdvancementMenuHolder holder, int slot) {
        if (!player.hasPermission("advancementxp.level")) {
            player.closeInventory();
            return;
        }
        if (slot == config.integer("gui.previous-slot", 18) && holder.page() > 0) {
            GuiSound.play(plugin, config, player, "gui.sounds.page-change");
            openLevel(player, holder.page() - 1, holder.returnToMenu());
            return;
        }
        List<Integer> slots = rewardSlots();
        if (slot == config.integer("gui.next-slot", 26) && holder.page() < maxLevelPage(slots)) {
            GuiSound.play(plugin, config, player, "gui.sounds.page-change");
            openLevel(player, holder.page() + 1, holder.returnToMenu());
            return;
        }
        if (slot == config.integer("gui.claim-all-slot", 22)) {
            int claimed = rewardService.claimAll(player);
            GuiSound.play(plugin, config, player, claimed > 0 ? "gui.sounds.claim-success" : "gui.sounds.claim-failed");
            Bukkit.getScheduler().runTask(plugin, () -> openLevel(player, holder.page(), holder.returnToMenu()));
            return;
        }
        if (config.bool("rebirth.gui.enabled", true) && slot == config.integer("rebirth.gui.slot", 8)) {
            if (!player.hasPermission("advancementxp.rebirth")) {
                sendRebirthMessage(player, "no-permission", Map.of());
                return;
            }
            GuiSound.play(plugin, config, player, "rebirth.gui.sounds.open");
            openRebirth(player, holder.page(), holder.returnToMenu(), true);
            return;
        }
        if (holder.returnToMenu() && slot == config.integer("gui.back-to-menu-slot", 0)) {
            GuiSound.play(plugin, config, player, "gui.sounds.page-change");
            suppressMenuReturn.add(player.getUniqueId());
            openMainMenu(player);
            return;
        }
        int index = slots.indexOf(slot);
        if (index < 0) {
            return;
        }
        int level = holder.page() * slots.size() + index + 1;
        if (level >= 1 && level <= config.maxLevel()) {
            ClaimResult result = rewardService.claim(player, level);
            GuiSound.play(plugin, config, player, result == ClaimResult.CLAIMED ? "gui.sounds.claim-success" : "gui.sounds.claim-failed");
            Bukkit.getScheduler().runTask(plugin, () -> openLevel(player, holder.page(), holder.returnToMenu()));
        }
    }

    private void handleLeaderboardsClick(Player player, AdvancementMenuHolder holder, int slot) {
        List<String> ids = leaderboardEntryIds();
        if (ids.isEmpty()) {
            if (slot == config.integer("leaderboards-menu.level-slot", 13)) {
                GuiSound.play(plugin, config, player, "gui.sounds.page-change");
                openBoardFromOverview(player, "", holder.returnToMenu(), holder.returnToLevel());
                return;
            }
        } else {
            for (int index = 0; index < ids.size(); index++) {
                String id = ids.get(index);
                if (slot == config.integer("leaderboards-menu.entries." + id + ".slot", fallbackLeaderboardSlot(index))) {
                    GuiSound.play(plugin, config, player, "gui.sounds.page-change");
                    openBoardFromOverview(player, id, holder.returnToMenu(), holder.returnToLevel());
                    return;
                }
            }
        }
        if (slot == config.integer("leaderboards-menu.back-slot", 22)) {
            GuiSound.play(plugin, config, player, "gui.sounds.page-change");
            if (holder.returnToMenu()) {
                suppressMenuReturn.add(player.getUniqueId());
                openMainMenu(player);
                return;
            }
            if (holder.returnToLevel()) {
                openLevel(player);
                return;
            }
            player.closeInventory();
        }
    }

    private List<String> leaderboardEntryIds() {
        List<String> ids = new ArrayList<>();
        for (String id : config.keys("leaderboards-menu.entries")) {
            if (config.bool("leaderboards-menu.entries." + id + ".enabled", true)) {
                ids.add(id);
            }
        }
        return ids;
    }

    private int fallbackLeaderboardSlot(int index) {
        List<Integer> slots = config.integerList("leaderboards-menu.entry-slots");
        if (!slots.isEmpty() && index < slots.size()) {
            return slots.get(index);
        }
        return 10 + index;
    }

    private List<String> leaderboardsBackLore(boolean returnToMenu, boolean returnToLevel) {
        if (!returnToMenu && !returnToLevel) {
            return config.stringList("leaderboards-menu.back-item.lore");
        }
        if (returnToLevel) {
            List<String> lore = config.stringList("leaderboards-menu.back-to-level-lore");
            return lore.isEmpty() ? List.of("&7Return to levels.") : lore;
        }
        List<String> lore = config.stringList("leaderboards-menu.back-to-menu-lore");
        return lore.isEmpty() ? List.of("&7Return to menu.") : lore;
    }

    private ItemStack levelItem(PlayerData data, int level) {
        if (data.claimedRewards().contains(level)) {
            return item(config.material("gui.claimed-item.material", Material.YELLOW_STAINED_GLASS_PANE),
                    config.string("gui.claimed-item.name", "&eLevel %level% Reward"),
                    config.stringList("gui.claimed-item.lore"),
                    levelReplacements(data, level));
        }
        if (LevelRewardPolicy.isUnlocked(data.level(), level, config.maxLevel()) && config.hasReward(level)) {
            return item(config.material("gui.unlocked-item.material", Material.LIME_STAINED_GLASS_PANE),
                    config.string("gui.unlocked-item.name", "&aLevel %level% Reward"),
                    config.stringList("gui.unlocked-item.lore"),
                    levelReplacements(data, level));
        }
        if (data.level() == level) {
            return item(config.material("gui.current-item.material", Material.GOLD_NUGGET),
                    config.string("gui.current-item.name", "&6Current Level: &e%level%"),
                    config.stringList("gui.current-item.lore"),
                    levelReplacements(data, level));
        }
        return item(config.material("gui.locked-item.material", Material.RED_STAINED_GLASS_PANE),
                config.string("gui.locked-item.name", "&cLevel %level% Reward"),
                config.stringList("gui.locked-item.lore"),
                levelReplacements(data, level));
    }

    private ItemStack item(Material material, String name, List<String> lore, Map<String, String> replacements) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Text.component(replace(name, replacements)));
        meta.lore(lore.stream()
                .map(line -> replace(line, replacements))
                .filter(line -> !line.isBlank())
                .map(Text::component)
                .toList());
        stack.setItemMeta(meta);
        return stack;
    }

    private void fill(Inventory inventory, String path) {
        if (!config.bool(path + ".enabled", true)) {
            return;
        }
        ItemStack filler = item(config.material(path + ".material", Material.GRAY_STAINED_GLASS_PANE), config.string(path + ".name", " "), List.of(), Map.of());
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            inventory.setItem(slot, filler);
        }
    }

    private Map<String, String> levelReplacements(PlayerData data, int level) {
        Map<String, String> replacements = new HashMap<>();
        replacements.put("level", String.valueOf(level));
        replacements.put("player_level", String.valueOf(data.level()));
        replacements.put("xp", String.valueOf(data.xp()));
        replacements.put("next_xp", String.valueOf(levelService.xpForNextLevel(data.level())));
        replacements.put("remaining_xp", String.valueOf(levelService.remainingXp(data)));
        replacements.put("progress_percent", String.valueOf(levelService.progressPercent(data)));
        replacements.put("progress_bar", levelService.progressBar(data));
        replacements.put("reward", config.rewardDisplay(level));
        return replacements;
    }

    private Map<String, String> pageReplacements(int page, int maxPage) {
        return Map.of(
                "page", String.valueOf(page + 1),
                "max_page", String.valueOf(maxPage + 1)
        );
    }

    private String replace(String input, Map<String, String> replacements) {
        String output = input == null ? "" : input;
        for (Map.Entry<String, String> entry : replacements.entrySet()) {
            output = output.replace("%" + entry.getKey() + "%", entry.getValue());
        }
        return output;
    }

    private List<Integer> rewardSlots() {
        List<Integer> slots = config.integerList("gui.reward-slots");
        return slots.isEmpty() ? List.of(9, 10, 11, 12, 13, 14, 15, 16, 17) : slots;
    }

    private int maxLevelPage(List<Integer> slots) {
        return Math.max(0, (config.maxLevel() - 1) / Math.max(1, slots.size()));
    }

    private int menuSize(String path) {
        int size = config.integer(path, 27);
        return Math.max(9, Math.min(54, ((size + 8) / 9) * 9));
    }

    private void openMainMenu(Player player) {
        if (plugin instanceof com.shotzok.core.ShotzokCorePlugin core) {
            core.openMainMenu(player);
        }
    }

    public void openRebirth(Player player, int returnPage, boolean returnToMenu) {
        GuiSound.play(plugin, config, player, "rebirth.gui.sounds.open");
        openRebirth(player, returnPage, returnToMenu, false);
    }

    private void openRebirth(Player player, int returnPage, boolean returnToMenu, boolean returnToLevel) {
        PlayerData data = playerDataService.get(player);
        AdvancementMenuHolder holder = new AdvancementMenuHolder(
                AdvancementMenuHolder.Type.REBIRTH, returnPage, returnToMenu, returnToLevel);
        Inventory inventory = Bukkit.createInventory(holder, menuSize("rebirth.gui.overview.size"),
                Text.legacy(config.string("rebirth.gui.overview.title", "&8Rebirth")));
        holder.setInventory(inventory);
        fill(inventory, "rebirth.gui.overview.filler");
        Map<String, String> replacements = rebirthReplacements(player, data);
        inventory.setItem(config.integer("rebirth.gui.overview.info-slot", 4), item(
                config.material("rebirth.gui.overview.info-item.material", Material.ENCHANTED_BOOK),
                config.string("rebirth.gui.overview.info-item.name", "&d&lRebirths"),
                config.stringList("rebirth.gui.overview.info-item.lore"), replacements));

        String actionPath = rebirthOverviewActionPath(data);
        inventory.setItem(config.integer("rebirth.gui.overview.action-slot", 22), item(
                config.material(actionPath + ".material", Material.NETHER_STAR),
                config.string(actionPath + ".name", "&dRebirth"),
                config.stringList(actionPath + ".lore"), replacements));
        player.openInventory(inventory);
    }

    private void openRebirthConfirmation(Player player, AdvancementMenuHolder overview) {
        PlayerData data = playerDataService.get(player);
        AdvancementMenuHolder holder = new AdvancementMenuHolder(
                AdvancementMenuHolder.Type.REBIRTH_CONFIRM,
                overview.page(),
                overview.returnToMenu(),
                overview.returnToLevel());
        Inventory inventory = Bukkit.createInventory(holder, menuSize("rebirth.gui.confirm.size"),
                Text.legacy(config.string("rebirth.gui.confirm.title", "&8Confirm Rebirth")));
        holder.setInventory(inventory);
        fill(inventory, "rebirth.gui.confirm.filler");
        Map<String, String> replacements = rebirthReplacements(player, data);
        inventory.setItem(config.integer("rebirth.gui.confirm.confirm-slot", 11), item(
                config.material("rebirth.gui.confirm.confirm-item.material", Material.LIME_CONCRETE),
                config.string("rebirth.gui.confirm.confirm-item.name", "&aConfirm Rebirth"),
                config.stringList("rebirth.gui.confirm.confirm-item.lore"), replacements));
        inventory.setItem(config.integer("rebirth.gui.confirm.cancel-slot", 15), item(
                config.material("rebirth.gui.confirm.cancel-item.material", Material.RED_CONCRETE),
                config.string("rebirth.gui.confirm.cancel-item.name", "&cCancel"),
                config.stringList("rebirth.gui.confirm.cancel-item.lore"), replacements));
        player.openInventory(inventory);
    }

    private ItemStack rebirthItem(Player player, PlayerData data) {
        String path;
        int maximum = rebirthService.maximumRebirths();
        if (maximum >= 0 && data.rebirths() >= maximum) {
            path = "rebirth.gui.maxed-item";
        } else if (rebirthService.canRebirth(data)) {
            path = "rebirth.gui.available-item";
        } else {
            path = "rebirth.gui.locked-item";
        }
        return item(config.material(path + ".material", Material.NETHER_STAR),
                config.string(path + ".name", "&dRebirth"),
                config.stringList(path + ".lore"), rebirthReplacements(player, data));
    }

    private void handleRebirthOverviewClick(Player player, AdvancementMenuHolder holder, int slot) {
        if (slot != config.integer("rebirth.gui.overview.action-slot", 22)) {
            return;
        }
        PlayerData data = playerDataService.get(player);
        int maximum = rebirthService.maximumRebirths();
        if (maximum >= 0 && data.rebirths() >= maximum) {
            sendRebirthMessage(player, "rebirth-maxed", rebirthReplacements(player, data));
            GuiSound.play(plugin, config, player, "rebirth.gui.sounds.blocked");
            return;
        }
        if (!rebirthService.canRebirth(data)) {
            sendRebirthMessage(player, rebirthService.enabled() ? "rebirth-not-ready" : "rebirth-disabled",
                    rebirthReplacements(player, data));
            GuiSound.play(plugin, config, player, "rebirth.gui.sounds.blocked");
            return;
        }
        GuiSound.play(plugin, config, player, "rebirth.gui.sounds.continue");
        openRebirthConfirmation(player, holder);
    }

    private void handleRebirthConfirmClick(Player player, AdvancementMenuHolder holder, int slot) {
        if (slot == config.integer("rebirth.gui.confirm.cancel-slot", 15)) {
            GuiSound.play(plugin, config, player, "rebirth.gui.sounds.cancel");
            openRebirth(player, holder.page(), holder.returnToMenu(), holder.returnToLevel());
            return;
        }
        if (slot != config.integer("rebirth.gui.confirm.confirm-slot", 11)) {
            return;
        }
        if (!player.hasPermission("advancementxp.rebirth")) {
            sendRebirthMessage(player, "no-permission", Map.of());
            GuiSound.play(plugin, config, player, "rebirth.gui.sounds.blocked");
            openRebirth(player, holder.page(), holder.returnToMenu(), holder.returnToLevel());
            return;
        }
        RebirthService.RebirthResult result = rebirthService.rebirth(player);
        String key = switch (result) {
            case SUCCESS -> "rebirth-success";
            case DISABLED -> "rebirth-disabled";
            case NOT_READY -> "rebirth-not-ready";
            case MAX_REBIRTHS -> "rebirth-maxed";
            case SAVE_FAILED -> "rebirth-save-failed";
        };
        sendRebirthMessage(player, key, rebirthReplacements(player, playerDataService.get(player)));
        GuiSound.play(plugin, config, player, result == RebirthService.RebirthResult.SUCCESS
                ? "rebirth.gui.sounds.success" : "rebirth.gui.sounds.failure");
        openRebirth(player, result == RebirthService.RebirthResult.SUCCESS ? 0 : holder.page(),
                holder.returnToMenu(), holder.returnToLevel());
    }

    private String rebirthOverviewActionPath(PlayerData data) {
        int maximum = rebirthService.maximumRebirths();
        if (maximum >= 0 && data.rebirths() >= maximum) {
            return "rebirth.gui.overview.maxed-action";
        }
        return rebirthService.canRebirth(data)
                ? "rebirth.gui.overview.available-action"
                : "rebirth.gui.overview.locked-action";
    }

    private void sendRebirthMessage(Player player, String key, Map<String, String> replacements) {
        if (config.bool("rebirth.messages.use-actionbar", true)) {
            messages.sendActionBar(player, key, replacements);
            return;
        }
        messages.send(player, key, replacements);
    }

    private Map<String, String> rebirthReplacements(Player player, PlayerData data) {
        Map<String, String> replacements = new HashMap<>();
        replacements.put("rebirths", String.valueOf(data.rebirths()));
        replacements.put("next_rebirths", String.valueOf(data.rebirths() == Integer.MAX_VALUE ? Integer.MAX_VALUE : data.rebirths() + 1));
        replacements.put("player_level", String.valueOf(data.level()));
        replacements.put("required_level", String.valueOf(rebirthService.requiredLevel()));
        replacements.put("multiplier", rebirthService.formatMultiplier(rebirthService.xpMultiplier(data)));
        replacements.put("xp_multiplier", rebirthService.formatMultiplier(rebirthService.xpMultiplier(data)));
        int nextRebirth = data.rebirths() == Integer.MAX_VALUE ? Integer.MAX_VALUE : data.rebirths() + 1;
        PlayerData preview = new PlayerData(data.uuid(), data.name(), data.level(), data.xp(), nextRebirth,
                data.rewardedAdvancements(), data.claimedRewards());
        replacements.put("next_multiplier", rebirthService.formatMultiplier(rebirthService.xpMultiplier(preview)));
        replacements.put("next_xp_multiplier", rebirthService.formatMultiplier(rebirthService.xpMultiplier(preview)));
        replacements.put("max_rebirths", rebirthService.maximumRebirths() < 0 ? "Unlimited" : String.valueOf(rebirthService.maximumRebirths()));
        return replacements;
    }

    private boolean shouldUseLeaderboardsDialog(Player player) {
        if (!config.bool("leaderboards-menu.dialog.enabled", true)) {
            return false;
        }
        if (BedrockClients.isBedrock(player.getUniqueId())) {
            return false;
        }
        Integer protocol = viaProtocol(player.getUniqueId());
        if (protocol == null) {
            return true;
        }
        return protocol >= config.integer("leaderboards-menu.dialog.minimum-protocol", 771);
    }

    private Integer viaProtocol(UUID uuid) {
        return BedrockClients.viaProtocol(uuid);
    }
}
