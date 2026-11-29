package com.shotzok.advancementxp.quest;

import com.shotzok.advancementxp.config.PluginConfig;
import com.shotzok.advancementxp.text.Text;
import com.shotzok.advancementxp.quest.DailyQuestHolder.ReturnTarget;
import com.shotzok.core.ShotzokCorePlugin;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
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

public final class DailyQuestMenu implements Listener {
    private final JavaPlugin plugin;
    private final DailyQuestService questService;
    private final Set<UUID> suppressCloseReturn = new HashSet<>();
    private PluginConfig config;

    public DailyQuestMenu(JavaPlugin plugin, PluginConfig config, DailyQuestService questService) {
        this.plugin = plugin;
        this.config = config;
        this.questService = questService;
    }

    public void setConfig(PluginConfig config) {
        this.config = config;
    }

    public void open(Player player, boolean returnToMenu) {
        open(player, returnToMenu ? ReturnTarget.MENU : ReturnTarget.NONE);
    }

    public void open(Player player, ReturnTarget returnTarget) {
        DailyQuestHolder holder = new DailyQuestHolder(returnTarget);
        String title = replace(config.string("daily-quests.gui.title", "&8Quests &7- Recycle in %reset%"),
                Map.of("reset", questService.remaining()));
        Inventory inventory = Bukkit.createInventory(holder, menuSize("daily-quests.gui.size"), Text.legacy(title));
        holder.setInventory(inventory);

        fill(inventory, "daily-quests.gui.filler");
        List<Integer> slots = questSlots();
        List<DailyQuestDefinition> quests = questService.activeQuests();
        for (int index = 0; index < quests.size() && index < slots.size(); index++) {
            DailyQuestDefinition quest = quests.get(index);
            inventory.setItem(slots.get(index), questItem(player, quest));
        }
        int challengesSlot = config.integer("daily-quests.gui.challenges-slot", 18);
        if (challengesSlot >= 0 && challengesSlot < inventory.getSize()) {
            inventory.setItem(challengesSlot, item(
                    config.material("daily-quests.gui.challenges-item.material", Material.TARGET),
                    config.string("daily-quests.gui.challenges-item.name", "&6Daily Challenges"),
                    config.stringList("daily-quests.gui.challenges-item.lore"),
                    Map.of()
            ));
        }
        if (returnTarget != ReturnTarget.NONE) {
            inventory.setItem(config.integer("daily-quests.gui.back-slot", 22), item(
                    config.material("daily-quests.gui.back-item.material", Material.ARROW),
                    config.string("daily-quests.gui.back-item.name", "&eBack"),
                    isLevelTarget(returnTarget) ? backToLevelLore() : config.stringList("daily-quests.gui.back-item.lore"),
                    Map.of()
            ));
        }
        player.openInventory(inventory);
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!(event.getView().getTopInventory().getHolder() instanceof DailyQuestHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!player.hasPermission("advancementxp.quests")) {
            player.closeInventory();
            return;
        }
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= event.getView().getTopInventory().getSize()) {
            return;
        }
        if (holder.returnTarget() != ReturnTarget.NONE && slot == config.integer("daily-quests.gui.back-slot", 22)) {
            play(player, "daily-quests.sounds.click");
            suppressCloseReturn.add(player.getUniqueId());
            openBackTarget(player, holder.returnTarget());
            return;
        }
        if (slot == config.integer("daily-quests.gui.challenges-slot", 18)) {
            // Archived compatibility source only; Quest runtime is not wired.
            player.closeInventory();
            return;
        }

        List<Integer> slots = questSlots();
        int index = slots.indexOf(slot);
        List<DailyQuestDefinition> quests = questService.activeQuests();
        if (index < 0 || index >= quests.size()) {
            return;
        }
        boolean claimed = questService.claim(player, quests.get(index));
        if (!claimed) {
            play(player, "daily-quests.sounds.claim-failed");
        }
        suppressCloseReturn.add(player.getUniqueId());
        Bukkit.getScheduler().runTask(plugin, () -> open(player, holder.returnTarget()));
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        if (!(event.getView().getTopInventory().getHolder() instanceof DailyQuestHolder holder) || holder.returnTarget() == ReturnTarget.NONE) {
            return;
        }
        if (suppressCloseReturn.remove(player.getUniqueId())) {
            return;
        }
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (player.isOnline()) {
                openBackTarget(player, holder.returnTarget());
            }
        });
    }

    private ItemStack questItem(Player player, DailyQuestDefinition quest) {
        int progress = questService.progress(player, quest);
        boolean complete = progress >= quest.target();
        boolean claimed = questService.claimed(player, quest);
        String status = claimed
                ? config.string("daily-quests.status.claimed", "&aClaimed")
                : complete ? config.string("daily-quests.status.complete", "&eClick to claim")
                : config.string("daily-quests.status.progress", "&7In progress");
        List<String> lore = new java.util.ArrayList<>(quest.lore());
        lore.addAll(config.stringList("daily-quests.gui.auto-claim-lore"));
        return item(quest.icon(), quest.name(), lore, Map.of(
                "progress", String.valueOf(progress),
                "target", String.valueOf(quest.target()),
                "xp", String.valueOf(questService.effectiveXp(player, quest)),
                "base_xp", String.valueOf(quest.xp()),
                "xp_multiplier", questService.xpMultiplier(player),
                "status", status,
                "auto_claim", !questService.autoClaimAvailable(player)
                        ? config.string("daily-quests.gui.auto-claim-locked", "&cLOCKED")
                        : questService.autoClaimEnabled(player)
                                ? config.string("daily-quests.gui.auto-claim-on", "&aON")
                                : config.string("daily-quests.gui.auto-claim-off", "&cOFF")
        ));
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

    private String replace(String input, Map<String, String> replacements) {
        String output = input == null ? "" : input;
        for (Map.Entry<String, String> entry : replacements.entrySet()) {
            output = output.replace("%" + entry.getKey() + "%", entry.getValue());
        }
        return output;
    }

    private List<Integer> questSlots() {
        List<Integer> slots = config.integerList("daily-quests.gui.quest-slots");
        return slots.isEmpty() ? List.of(11, 13, 15) : slots;
    }

    private int menuSize(String path) {
        int size = config.integer(path, 27);
        return Math.max(9, Math.min(54, ((size + 8) / 9) * 9));
    }

    private void openMainMenu(Player player) {
        if (plugin instanceof ShotzokCorePlugin core) {
            core.openMainMenu(player);
        }
    }

    private void openBackTarget(Player player, ReturnTarget returnTarget) {
        if (returnTarget == ReturnTarget.MENU) {
            openMainMenu(player);
            return;
        }
        if (returnTarget == ReturnTarget.LEVEL) {
            Bukkit.dispatchCommand(player, "level");
            return;
        }
        if (returnTarget == ReturnTarget.LEVEL_MENU) {
            Bukkit.dispatchCommand(player, "level __menu");
        }
    }

    private boolean isLevelTarget(ReturnTarget returnTarget) {
        return returnTarget == ReturnTarget.LEVEL || returnTarget == ReturnTarget.LEVEL_MENU;
    }

    private List<String> backToLevelLore() {
        List<String> lore = config.stringList("daily-quests.gui.back-to-level-lore");
        return lore.isEmpty() ? List.of("&7Return to levels.") : lore;
    }

    private void play(Player player, String path) {
        if (!config.bool(path + ".enabled", true)) {
            return;
        }
        try {
            org.bukkit.Sound sound = com.shotzok.core.sound.ConfiguredSoundAdapter.byName(config.string(path + ".sound", "UI_BUTTON_CLICK"));
            player.playSound(player.getLocation(), sound, (float) config.decimal(path + ".volume", 1.0D), (float) config.decimal(path + ".pitch", 1.0D));
        } catch (IllegalArgumentException exception) {
            plugin.getLogger().warning("Invalid daily quest sound at " + path + ".");
        }
    }
}
