package com.shotzok.challenges;

import com.shotzok.challenges.ChallengeMenuHolder.BackTarget;
import com.shotzok.challenges.phase3.ChallengeProgressSnapshot;
import com.shotzok.challenges.sell.SellChallengeDefinition;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.sell.SellValueFormatter;
import java.math.BigInteger;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

final class ChallengeMenu implements Listener {
    private static final LegacyComponentSerializer LEGACY =
            LegacyComponentSerializer.legacyAmpersand();

    private final ShotzokChallengesPlugin module;

    ChallengeMenu(ShotzokChallengesPlugin module) {
        this.module = module;
    }

    void open(
            Player player,
            BackTarget backTarget,
            ChallengeRuntimeView view
    ) {
        YamlConfiguration config = module.configView();
        ChallengeMenuHolder holder =
                new ChallengeMenuHolder(backTarget, view.cycleId());
        Inventory inventory = Bukkit.createInventory(
                holder,
                menuSize(config),
                component(replace(
                        config.getString(
                                "gui.title",
                                "&8Daily Challenges &7- %reset%"),
                        Map.of("reset", view.remaining()))));
        holder.setInventory(inventory);
        fill(inventory, config);

        List<Integer> slots = challengeSlots(config);
        ChallengeViewLayout.Split split =
                ChallengeViewLayout.split(view.entries(), slots.size());
        for (int index = 0; index < split.displayed().size(); index++) {
            int slot = slots.get(index);
            if (slot < 0 || slot >= inventory.getSize()) {
                continue;
            }
            ChallengeRuntimeView.Entry entry = split.displayed().get(index);
            inventory.setItem(slot, challengeItem(player, entry, config));
            holder.bind(
                    slot,
                    entry.progress().cycleId(),
                    entry.definition().id());
        }

        ChallengeNavigationButton navigation = navigation(backTarget, config);
        if (!split.overflowClaimable().isEmpty()) {
            int unclaimedSlot = config.getInt("gui.unclaimed-slot", 4);
            if (unclaimedSlot >= 0
                    && unclaimedSlot < inventory.getSize()
                    && holder.entry(unclaimedSlot) == null
                    && !(navigation.enabled()
                    && navigation.slot() == unclaimedSlot)) {
                ChallengeRuntimeView.Entry next =
                        split.overflowClaimable().getFirst();
                inventory.setItem(
                        unclaimedSlot,
                        unclaimedItem(
                                player,
                                next,
                                split.overflowClaimable().size(),
                                config));
                holder.bindClaim(
                        unclaimedSlot,
                        next.progress().cycleId(),
                        next.definition().id());
            }
        }
        if (navigation.enabled()
                && navigation.slot() >= 0
                && navigation.slot() < inventory.getSize()) {
            inventory.setItem(
                    navigation.slot(),
                    configuredItem(
                            config,
                            navigation.itemPath(),
                            navigation.itemPath().equals("gui.back-item")
                                    ? Material.ARROW
                                    : Material.BARRIER,
                            navigation.itemPath().equals("gui.back-item")
                                    ? "&eBack"
                                    : "&cClose",
                            List.of()));
        }
        player.openInventory(inventory);
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder()
                instanceof ChallengeMenuHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)
                || !player.hasPermission("shotzokcore.challenges.use")) {
            return;
        }
        int rawSlot = event.getRawSlot();
        if (rawSlot < 0
                || rawSlot >= event.getView().getTopInventory().getSize()) {
            return;
        }
        ChallengeMenuHolder.Entry entry = holder.entry(rawSlot);
        if (entry != null) {
            if (entry.claimOnly()) {
                if (event.isLeftClick() || event.isRightClick()) {
                    module.claim(
                            player,
                            entry.cycleId(),
                            entry.definitionId());
                }
            } else if (event.isRightClick()) {
                module.togglePin(
                        player,
                        entry.cycleId(),
                        entry.definitionId(),
                        holder.backTarget());
            } else if (event.isLeftClick()) {
                module.claim(
                        player,
                        entry.cycleId(),
                        entry.definitionId());
            }
            return;
        }

        ChallengeNavigationButton navigation =
                navigation(holder.backTarget(), module.configView());
        if (rawSlot != navigation.slot()) {
            return;
        }
        if (holder.backTarget() == BackTarget.MENU) {
            player.closeInventory();
        } else {
            player.closeInventory();
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)
                || !(event.getView().getTopInventory().getHolder()
                instanceof ChallengeMenuHolder holder)
                || holder.backTarget() != BackTarget.MENU) {
            return;
        }
        module.runNextTick(() -> {
            if (!player.isOnline()
                    || player.getOpenInventory().getTopInventory().getHolder()
                    instanceof ChallengeMenuHolder) {
                return;
            }
            module.openMainMenu(player);
        });
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder()
                instanceof ChallengeMenuHolder) {
            event.setCancelled(true);
        }
    }

    private ItemStack challengeItem(
            Player player,
            ChallengeRuntimeView.Entry entry,
            YamlConfiguration config
    ) {
        SellChallengeDefinition definition = entry.definition();
        ChallengeProgressSnapshot progress = entry.progress();
        String symbol = module.currencySymbol();
        MoneyAmount progressMoney =
                MoneyAmount.ofCents(progress.progressCents());
        MoneyAmount target = MoneyAmount.ofCents(progress.targetCents());
        MoneyAmount remaining = target.minus(progressMoney);
        long adjustedXp = module.effectiveChallengeXp(
                player,
                definition.baseXp());
        String status = config.getString(
                entry.claimPending()
                        ? "gui.pending-status"
                        : progress.ready()
                        ? "gui.ready-status"
                        : "gui.in-progress-status",
                entry.claimPending()
                        ? "&eKey award pending"
                        : progress.ready()
                        ? "&aReady to claim"
                        : "&cIncomplete");
        Map<String, String> replacements = new java.util.HashMap<>();
        replacements.put("challenge", definition.name());
        replacements.put(
                "target",
                SellValueFormatter.compact(target, symbol));
        replacements.put(
                "progress",
                SellValueFormatter.compact(progressMoney, symbol));
        replacements.put(
                "remaining",
                SellValueFormatter.compact(remaining, symbol));
        replacements.put(
                "percent",
                Integer.toString(percent(
                        progress.progressCents(),
                        progress.targetCents())));
        replacements.put("xp", Long.toString(adjustedXp));
        replacements.put("keys", Long.toString(adjustedXp));
        replacements.put("material", definition.materialDisplay());
        replacements.put(
                "completions",
                Long.toString(progress.claimedRuns()));
        replacements.put("status", status);
        replacements.put(
                "objective",
                replace(definition.objective(), replacements));

        List<String> lore = new java.util.ArrayList<>(
                config.getStringList("gui.challenge-lore"));
        lore.addAll(config.getStringList(
                !module.isCurrentCycle(progress.cycleId())
                        ? "gui.previous-cycle-lore"
                        : !entry.active()
                        // Deactivated mid-cycle: still claimable, not pinnable.
                        ? "gui.inactive-lore"
                        : progress.pinned()
                        ? "gui.pinned-lore"
                        : "gui.pin-lore"));
        return item(
                definition.icon(),
                definition.name(),
                lore,
                replacements);
    }

    /**
     * The button for claimable runs that do not fit in the Challenge slots.
     * Clicking it claims the oldest one through the normal claim path; the
     * next click claims the next.
     */
    private ItemStack unclaimedItem(
            Player player,
            ChallengeRuntimeView.Entry next,
            int count,
            YamlConfiguration config
    ) {
        long keys = module.effectiveChallengeXp(
                player,
                next.definition().baseXp());
        Map<String, String> replacements = new java.util.HashMap<>();
        replacements.put("count", Integer.toString(count));
        replacements.put("challenge", next.definition().name());
        replacements.put("keys", Long.toString(keys));
        replacements.put("xp", Long.toString(keys));
        replacements.put("cycle", next.progress().cycleId());
        Material configured = Material.matchMaterial(config.getString(
                "gui.unclaimed-item.material", "CHEST"));
        List<String> lore = config.contains("gui.unclaimed-item.lore")
                ? config.getStringList("gui.unclaimed-item.lore")
                : List.of(
                        "&7%count% earlier reward(s) waiting",
                        "&7Next: &f%challenge% &6+%keys% Keys",
                        "",
                        "&eClick to claim");
        return item(
                configured == null || !configured.isItem()
                        ? Material.CHEST
                        : configured,
                config.getString(
                        "gui.unclaimed-item.name",
                        "&6Unclaimed rewards"),
                lore,
                replacements);
    }

    private static int percent(long progress, long target) {
        if (progress >= target) {
            return 100;
        }
        return BigInteger.valueOf(progress)
                .multiply(BigInteger.valueOf(100L))
                .divide(BigInteger.valueOf(target))
                .intValue();
    }

    private static ItemStack configuredItem(
            YamlConfiguration config,
            String path,
            Material fallbackMaterial,
            String fallbackName,
            List<String> fallbackLore
    ) {
        Material configured = Material.matchMaterial(
                config.getString(path + ".material", fallbackMaterial.name()));
        List<String> lore = config.contains(path + ".lore")
                ? config.getStringList(path + ".lore")
                : fallbackLore;
        return item(
                configured == null ? fallbackMaterial : configured,
                config.getString(path + ".name", fallbackName),
                lore,
                Map.of());
    }

    private static ItemStack item(
            Material material,
            String name,
            List<String> lore,
            Map<String, String> replacements
    ) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(component(replace(name, replacements)));
        List<Component> renderedLore = lore.stream()
                .map(line -> replace(line, replacements))
                .map(line -> line.isBlank()
                        ? Component.empty()
                        : component(line))
                .toList();
        if (!renderedLore.isEmpty()) {
            meta.lore(renderedLore);
        }
        stack.setItemMeta(meta);
        return stack;
    }

    private static void fill(
            Inventory inventory,
            YamlConfiguration config
    ) {
        if (!config.getBoolean("gui.filler.enabled", false)) {
            return;
        }
        ItemStack filler = configuredItem(
                config,
                "gui.filler",
                Material.GRAY_STAINED_GLASS_PANE,
                " ",
                List.of());
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            inventory.setItem(slot, filler);
        }
    }

    private static List<Integer> challengeSlots(YamlConfiguration config) {
        List<Integer> slots = config.getIntegerList("gui.challenge-slots");
        return slots.isEmpty()
                ? List.of(11, 12, 13, 14, 15)
                : slots;
    }

    private static int menuSize(YamlConfiguration config) {
        int requested = config.getInt("gui.size", 27);
        return Math.max(9, Math.min(54, ((requested + 8) / 9) * 9));
    }

    private static ChallengeNavigationButton navigation(
            BackTarget target,
            YamlConfiguration config
    ) {
        return ChallengeNavigationButton.resolve(
                target,
                config.getInt("gui.back-slot", 23),
                config.getInt(
                        "gui.close-slot",
                        config.getInt("gui.back-slot", 23)),
                config.getBoolean("gui.close-item.enabled", true));
    }

    private static String replace(
            String input,
            Map<String, String> replacements
    ) {
        String output = input == null ? "" : input;
        for (Map.Entry<String, String> replacement
                : replacements.entrySet()) {
            output = output.replace(
                    "%" + replacement.getKey() + "%",
                    replacement.getValue());
        }
        return output;
    }

    private static Component component(String input) {
        return LEGACY.deserialize(input == null ? "" : input)
                .decoration(TextDecoration.ITALIC, false);
    }
}
