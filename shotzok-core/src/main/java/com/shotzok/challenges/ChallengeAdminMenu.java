package com.shotzok.challenges;

import com.shotzok.challenges.sell.SellChallengeDefinition;
import com.shotzok.economy.sell.SellValueFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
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
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

final class ChallengeAdminMenu implements Listener {
    private static final LegacyComponentSerializer LEGACY =
            LegacyComponentSerializer.legacyAmpersand();
    private static final List<Integer> ENTRY_SLOTS = List.of(
            10, 11, 12, 13, 14, 15, 16,
            19, 20, 21, 22, 23, 24, 25,
            28, 29, 30, 31, 32, 33, 34,
            37, 38, 39, 40, 41, 42, 43);

    private final ShotzokChallengesPlugin module;

    ChallengeAdminMenu(ShotzokChallengesPlugin module) {
        this.module = module;
    }

    void open(Player player) {
        open(player, 0);
    }

    void open(Player player, int requestedPage) {
        YamlConfiguration config = module.configView();
        List<SellChallengeDefinition> definitions =
                new java.util.ArrayList<>(module.configuredDefinitions());
        Set<String> activeIds = module.activeDefinitionIds();
        definitions.sort(
                Comparator.comparing(
                                (SellChallengeDefinition definition) ->
                                        !activeIds.contains(definition.id()))
                        .thenComparing(SellChallengeDefinition::id));
        int maximumPage = Math.max(
                0,
                (definitions.size() - 1) / ENTRY_SLOTS.size());
        int page = Math.max(0, Math.min(requestedPage, maximumPage));
        ChallengeAdminMenuHolder holder =
                new ChallengeAdminMenuHolder(page);
        Inventory inventory = Bukkit.createInventory(
                holder,
                54,
                component(replace(
                        config.getString(
                                "admin-menu.title",
                                "&8Challenge Selection &7(%page%/%pages%)"),
                        Map.of(
                                "page", Integer.toString(page + 1),
                                "pages", Integer.toString(maximumPage + 1),
                                "reset", module.remaining()))));
        holder.setInventory(inventory);
        fill(inventory, config);

        int offset = page * ENTRY_SLOTS.size();
        for (int index = 0;
                index < ENTRY_SLOTS.size()
                        && offset + index < definitions.size();
                index++) {
            SellChallengeDefinition definition =
                    definitions.get(offset + index);
            int slot = ENTRY_SLOTS.get(index);
            inventory.setItem(
                    slot,
                    definitionItem(
                            definition,
                            activeIds.contains(definition.id()),
                            config));
            holder.bind(slot, definition.id());
        }

        if (page > 0) {
            inventory.setItem(
                    45,
                    configuredItem(
                            config,
                            "admin-menu.previous-item",
                            Material.ARROW,
                            "&ePrevious Page",
                            List.of()));
        }
        inventory.setItem(48, infoItem(definitions, activeIds, config));
        inventory.setItem(
                49,
                configuredItem(
                        config,
                        "admin-menu.close-item",
                        Material.BARRIER,
                        "&cClose",
                        List.of("&7Close the selection menu.")));
        if (page < maximumPage) {
            inventory.setItem(
                    53,
                    configuredItem(
                            config,
                            "admin-menu.next-item",
                            Material.ARROW,
                            "&eNext Page",
                            List.of()));
        }
        player.openInventory(inventory);
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder()
                instanceof ChallengeAdminMenuHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)
                || !player.hasPermission("shotzokcore.challenges.admin")) {
            return;
        }
        int slot = event.getRawSlot();
        if (slot < 0
                || slot >= event.getView().getTopInventory().getSize()) {
            return;
        }
        String definitionId = holder.entry(slot);
        if (definitionId != null) {
            if (event.isRightClick()) {
                module.toggleFuturePool(player, definitionId, holder.page());
            } else if (event.isLeftClick()) {
                module.toggleActiveNow(player, definitionId, holder.page());
            }
            return;
        }
        if (slot == 45 && holder.page() > 0) {
            open(player, holder.page() - 1);
        } else if (slot == 49) {
            player.closeInventory();
        } else if (slot == 53) {
            open(player, holder.page() + 1);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder()
                instanceof ChallengeAdminMenuHolder) {
            event.setCancelled(true);
        }
    }

    private ItemStack definitionItem(
            SellChallengeDefinition definition,
            boolean active,
            YamlConfiguration config
    ) {
        String status = config.getString(
                definition.enabled()
                        ? "admin-menu.status-enabled"
                        : "admin-menu.status-disabled",
                definition.enabled() ? "&aEnabled" : "&cDisabled");
        String activeText = config.getString(
                active
                        ? "admin-menu.active-today"
                        : "admin-menu.not-active-today",
                active ? "&aYes" : "&7No");
        return item(
                definition.icon(),
                config.getString(
                        "admin-menu.entry-name",
                        "%challenge%"),
                config.getStringList("admin-menu.entry-lore"),
                Map.of(
                        "challenge", definition.name(),
                        "category", categoryName(
                                definition.category(),
                                config),
                        "status", status,
                        "active", activeText,
                        "target", SellValueFormatter.compact(
                                definition.target(),
                                module.currencySymbol()),
                        "reset", module.remaining()));
    }

    private ItemStack infoItem(
            List<SellChallengeDefinition> definitions,
            Set<String> activeIds,
            YamlConfiguration config
    ) {
        long enabled = definitions.stream()
                .filter(SellChallengeDefinition::enabled)
                .count();
        return item(
                material(
                        config,
                        "admin-menu.info-item.material",
                        Material.CLOCK),
                config.getString(
                        "admin-menu.info-item.name",
                        "&eDaily Recycle"),
                config.getStringList("admin-menu.info-item.lore"),
                Map.of(
                        "enabled", Long.toString(enabled),
                        "total", Integer.toString(definitions.size()),
                        "active_count", Integer.toString(activeIds.size()),
                        "farming_count", Integer.toString(
                                module.selectionCount(
                                        ChallengeCategory.FARMING)),
                        "mob_count", Integer.toString(
                                module.selectionCount(ChallengeCategory.MOB)),
                        "mining_count", Integer.toString(
                                module.selectionCount(
                                        ChallengeCategory.MINING)),
                        "reset", module.remaining()));
    }

    private static ItemStack configuredItem(
            YamlConfiguration config,
            String path,
            Material fallbackMaterial,
            String fallbackName,
            List<String> fallbackLore
    ) {
        List<String> lore = config.contains(path + ".lore")
                ? config.getStringList(path + ".lore")
                : fallbackLore;
        return item(
                material(
                        config,
                        path + ".material",
                        fallbackMaterial),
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
        if (!config.getBoolean("admin-menu.filler.enabled", true)) {
            return;
        }
        ItemStack filler = configuredItem(
                config,
                "admin-menu.filler",
                Material.GRAY_STAINED_GLASS_PANE,
                " ",
                List.of());
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            inventory.setItem(slot, filler);
        }
    }

    private static String categoryName(
            ChallengeCategory category,
            YamlConfiguration config
    ) {
        return config.getString(
                "admin-menu.categories."
                        + category.name().toLowerCase(Locale.ROOT),
                switch (category) {
                    case FARMING -> "Farming";
                    case MOB -> "Mobs";
                    case MINING -> "Mining";
                });
    }

    static String definitionRoot(ChallengeCategory category) {
        return "definitions." + switch (category) {
            case FARMING -> "farming";
            case MOB -> "mobs";
            case MINING -> "mining";
        };
    }

    static String selectionPath(ChallengeCategory category) {
        return "selection." + switch (category) {
            case FARMING -> "farming-count";
            case MOB -> "mob-count";
            case MINING -> "mining-count";
        };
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

    private static Material material(
            YamlConfiguration config,
            String path,
            Material fallback
    ) {
        Material configured = Material.matchMaterial(
                config.getString(path, fallback.name()));
        return configured == null ? fallback : configured;
    }
}
