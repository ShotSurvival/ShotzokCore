package com.shotzok.events;

import com.shotzok.core.text.ConfiguredLore;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

final class EventAdminMenu implements Listener {
    private static final int PAGE_SIZE = 45;
    private final ShotzokEventsPlugin module;
    private final Map<UUID, KitEditorSession> kitEditors = new HashMap<>();

    EventAdminMenu(ShotzokEventsPlugin module) {
        this.module = module;
    }

    void clear() {
        kitEditors.clear();
    }

    void openAdmin(Player player) {
        EventMenuHolder holder = new EventMenuHolder(EventMenuHolder.Type.ADMIN);
        Inventory inventory = inventory(holder, 27, "menus.admin.title", "&8Event Admin");
        fill(inventory);
        if (module.hasActiveEvent()) {
            set(inventory, 4, item("menus.admin.active", Material.BEACON, "&aActive Event: &f%event%",
                    List.of("&7Phase: &f%phase%", "&7Players: &f%players%", "", "&cClick to stop."),
                    Map.of("event", module.activeEventName(), "phase", module.activeEventPhase(),
                            "players", String.valueOf(module.activeParticipantCount()))));
        }
        set(inventory, 11, item("menus.admin.create", Material.LIME_DYE, "&aCreate Event",
                List.of("&7Build a new reusable event preset."), Map.of()));
        set(inventory, 13, item("menus.admin.saved", Material.BOOK, "&eSaved Events",
                List.of("&7Edit and reuse saved presets.", "", "&fSaved: &e%count%"),
                Map.of("count", String.valueOf(module.data().presets().size()))));
        set(inventory, 15, item("menus.admin.kits", Material.CHEST, "&bEvent Kits",
                List.of("&7Create and edit reusable kits.", "", "&fSaved: &b%count%"),
                Map.of("count", String.valueOf(module.data().kits().size()))));
        set(inventory, 17, item(
                module.hasActiveTournament()
                        ? "menus.admin.tournament-active"
                        : "menus.admin.tournament",
                Material.NETHER_STAR,
                module.hasActiveTournament() ? "&6Active Tournament" : "&dCreate Tournament",
                module.hasActiveTournament()
                        ? List.of("&7Stage: &f%stage%&7/3", "&7Current: &f%event%", " ", "&eClick to manage.")
                        : List.of("&7Select three saved events", "&7and run one shared roster.", " ", "&eClick to create."),
                module.tournamentValues()));
        set(inventory, 22, item("menus.common.close", Material.BARRIER, "&cClose", List.of(), Map.of()));
        player.openInventory(inventory);
        module.play(player, "sounds.open");
    }

    void openBuilder(Player player) {
        EventPreset preset = module.draft(player);
        if (preset == null) {
            openAdmin(player);
            return;
        }
        EventMenuHolder holder = new EventMenuHolder(EventMenuHolder.Type.BUILDER);
        Inventory inventory = inventory(holder, 54, "menus.builder.title", "&8Event Builder");
        fill(inventory);
        Map<String, String> values = presetValues(preset);
        set(inventory, 10, item("menus.builder.name", Material.NAME_TAG, "&eEvent Name",
                List.of("&f%name%", "", "&eClick to change."), values));
        set(inventory, 11, item("menus.builder.theme", module.themeMaterial(preset.themeId()), "&eWorld Theme",
                List.of("&f%theme%", "", "&eClick to select."), values));
        set(inventory, 12, item("menus.builder.seed", Material.WHEAT_SEEDS, "&eWorld Seed",
                List.of("&f%seed%", "", "&eLeft-click to change.", "&7Right-click for random."), values));
        set(inventory, 13, item("menus.builder.border", Material.BARRIER, "&eWorld Border",
                List.of("&7Start: &f%start_radius% blocks", "&7Minimum: &f%minimum_radius% blocks",
                        "&7Shrink: &f%shrink_blocks% every %shrink_interval%s", "", "&eClick to configure."), values));
        Material kitIcon = preset.kitId().isBlank() || module.kit(preset.kitId()) == null
                ? Material.CHEST : module.kit(preset.kitId()).iconMaterial();
        set(inventory, 15, item("menus.builder.kit", kitIcon, "&eKit",
                List.of("&f%kit%", "", "&eClick to select or create."), values));
        set(inventory, 19, item("menus.builder.minimum-players", Material.PLAYER_HEAD, "&eMinimum Players",
                List.of("&f%minimum_players%", "", "&eClick to change."), values));
        set(inventory, 20, item("menus.builder.maximum-players", Material.PLAYER_HEAD, "&eMaximum Players",
                List.of("&f%maximum_players%", "", "&eClick to change."), values));
        set(inventory, 21, item("menus.builder.maximum-winners", Material.GOLDEN_HELMET, "&eMaximum Winners",
                List.of("&f%maximum_winners%", "", "&eClick to change."), values));
        set(inventory, 22, item("menus.builder.join-time", Material.CLOCK, "&eJoin Time",
                List.of("&f%join_time%", "", "&eClick to change."), values));
        set(inventory, 23, item("menus.builder.disconnect", Material.REDSTONE_TORCH, "&eDisconnect Policy",
                List.of("&f%disconnect_policy%", "", "&eClick to toggle."), values));
        set(inventory, 24, item("menus.builder.rules", Material.REPEATER, "&eEvent Rules",
                List.of("&7Pearls: %pearls%", "&7Break: %block_break%", "&7Place: %block_place%",
                        "", "&eClick to configure."), values));
        set(inventory, 25, item("menus.builder.rewards", Material.EMERALD, "&eWinner Rewards",
                List.of("&f%reward_count% console command(s)", "", "&eClick to configure."), values));
        set(inventory, 31, item("menus.builder.disconnect-grace", Material.RECOVERY_COMPASS,
                "&eReconnect Grace", List.of("&f%disconnect_grace%", "",
                        "&7Used only when the policy is Grace.", "&eClick to change."), values));
        set(inventory, 45, item("menus.common.back", Material.ARROW, "&eBack", List.of(), Map.of()));
        List<String> errors = EventPresetValidator.validate(preset, module.themeIds(), module.data().kits().stream()
                .map(EventKit::id).collect(java.util.stream.Collectors.toSet()));
        Map<String, String> saveValues = new HashMap<>(values);
        saveValues.put("validation", errors.isEmpty()
                ? config().getString("text.valid", "&aReady to save")
                : config().getString("text.invalid", "&cMissing or invalid settings"));
        set(inventory, 49, item("menus.builder.save", errors.isEmpty() ? Material.LIME_CONCRETE : Material.RED_CONCRETE,
                "&aSave Event", List.of("%validation%", "", "&eClick to save."), saveValues));
        player.openInventory(inventory);
        module.play(player, "sounds.open");
    }

    void openBorder(Player player) {
        EventPreset preset = module.draft(player);
        if (preset == null) {
            openAdmin(player);
            return;
        }
        EventMenuHolder holder = new EventMenuHolder(EventMenuHolder.Type.BORDER);
        Inventory inventory = inventory(holder, 27, "menus.border.title", "&8Border Settings");
        fill(inventory);
        Map<String, String> values = presetValues(preset);
        set(inventory, 10, item("menus.border.start-radius", Material.MAP, "&eStart Radius",
                List.of("&f%start_radius% blocks", "", "&eClick to change."), values));
        set(inventory, 11, item("menus.border.minimum-radius", Material.FILLED_MAP, "&eMinimum Radius",
                List.of("&f%minimum_radius% blocks", "", "&eClick to change."), values));
        set(inventory, 13, item("menus.border.delay", Material.CLOCK, "&eShrink Delay",
                List.of("&f%shrink_delay%", "", "&eClick to change."), values));
        set(inventory, 14, item("menus.border.blocks", Material.PISTON, "&eShrink Amount",
                List.of("&f%shrink_blocks% blocks", "", "&eClick to change."), values));
        set(inventory, 15, item("menus.border.interval", Material.REPEATER, "&eShrink Interval",
                List.of("&f%shrink_interval% seconds", "", "&eClick to change."), values));
        set(inventory, 22, item("menus.common.back", Material.ARROW, "&eBack", List.of(), Map.of()));
        player.openInventory(inventory);
    }

    void openRules(Player player) {
        EventPreset preset = module.draft(player);
        if (preset == null) {
            openAdmin(player);
            return;
        }
        EventMenuHolder holder = new EventMenuHolder(EventMenuHolder.Type.RULES);
        Inventory inventory = inventory(holder, 27, "menus.rules.title", "&8Event Rules");
        fill(inventory);
        Map<String, String> values = presetValues(preset);
        set(inventory, 11, toggle("menus.rules.pearls", "&eEnder Pearls", preset.allowEnderPearls(), values));
        set(inventory, 13, toggle("menus.rules.block-break", "&eBlock Breaking", preset.allowBlockBreak(), values));
        set(inventory, 15, toggle("menus.rules.block-place", "&eBlock Placing", preset.allowBlockPlace(), values));
        set(inventory, 22, item("menus.common.back", Material.ARROW, "&eBack", List.of(), Map.of()));
        player.openInventory(inventory);
    }

    void openThemes(Player player, int requestedPage) {
        List<String> themes = new ArrayList<>(module.themeIds());
        int page = boundedPage(requestedPage, themes.size());
        EventMenuHolder holder = new EventMenuHolder(EventMenuHolder.Type.THEMES, page, "", false);
        Inventory inventory = inventory(holder, 54, "menus.themes.title", "&8Select World Theme");
        fill(inventory);
        int from = page * PAGE_SIZE;
        for (int index = from; index < Math.min(from + PAGE_SIZE, themes.size()); index++) {
            String id = themes.get(index);
            int slot = index - from;
            holder.bind(slot, id);
            List<String> lore = new ArrayList<>(module.themeLore(id));
            lore.add("");
            lore.add(config().getString("text.click-select", "&eClick to select."));
            inventory.setItem(slot, namedItem(module.themeMaterial(id), module.themeName(id), lore, Map.of()));
        }
        pagination(inventory, page, themes.size());
        set(inventory, 49, item("menus.common.back", Material.ARROW, "&eBack", List.of(), Map.of()));
        player.openInventory(inventory);
    }

    void openKits(Player player, int requestedPage, boolean selectKit) {
        List<EventKit> kits = new ArrayList<>(module.data().kits());
        int page = boundedPage(requestedPage, kits.size());
        EventMenuHolder holder = new EventMenuHolder(EventMenuHolder.Type.KITS, page, "", selectKit);
        Inventory inventory = inventory(holder, 54,
                selectKit ? "menus.kits.select-title" : "menus.kits.manage-title",
                selectKit ? "&8Select Event Kit" : "&8Event Kits");
        fill(inventory);
        int from = page * PAGE_SIZE;
        for (int index = from; index < Math.min(from + PAGE_SIZE, kits.size()); index++) {
            EventKit kit = kits.get(index);
            int slot = index - from;
            holder.bind(slot, kit.id());
            inventory.setItem(slot, namedItem(kit.iconMaterial(), "&e" + kit.name(),
                    List.of(selectKit ? "&eClick to select." : "&eClick to edit."), Map.of()));
        }
        pagination(inventory, page, kits.size());
        set(inventory, 48, item("menus.common.back", Material.ARROW, "&eBack", List.of(), Map.of()));
        set(inventory, 49, item("menus.kits.create", Material.LIME_DYE, "&aCreate Kit",
                List.of("&7Captures your current inventory,", "&7armor and offhand.", "", "&eClick to create."), Map.of()));
        player.openInventory(inventory);
    }

    void openKitEditor(Player player, EventKit kit, boolean selectKit) {
        ItemStack cursor = player.getItemOnCursor();
        if (cursor != null && !cursor.getType().isAir()) {
            module.message(player, "cursor-not-empty", Map.of());
            openKits(player, 0, selectKit);
            return;
        }
        EventMenuHolder holder = new EventMenuHolder(EventMenuHolder.Type.KIT_EDITOR, 0, kit.id(), selectKit);
        Inventory inventory = inventory(holder, 54, "menus.kit-editor.title", "&8Kit Editor: %kit%",
                Map.of("kit", kit.name()));
        fillKitEditor(inventory);
        set(inventory, KitSlotLayout.IMPORT_SLOT, item("menus.kit-editor.import", Material.HOPPER,
                "&eImport Current Loadout",
                List.of("&7Copies your current inventory,", "&7armor and offhand into this editor.", "", "&eClick to import."),
                Map.of()));
        set(inventory, KitSlotLayout.RENAME_SLOT, item("menus.kit-editor.rename", Material.NAME_TAG,
                "&eRename Kit", List.of("&f%kit%", "", "&eClick to rename."), Map.of("kit", kit.name())));
        set(inventory, KitSlotLayout.BACK_SLOT, item("menus.common.back", Material.ARROW,
                "&eBack", List.of("&7Discard unsaved editor changes."), Map.of()));
        set(inventory, KitSlotLayout.SAVE_SLOT, item("menus.kit-editor.save", Material.LIME_CONCRETE,
                "&aSave Kit", List.of("&eClick to save."), Map.of()));
        set(inventory, KitSlotLayout.DELETE_SLOT, item("menus.kit-editor.delete", Material.RED_CONCRETE,
                "&cDelete Kit", List.of(kit.id().isBlank() ? "&7This unsaved kit will be discarded." : "&7Delete this saved kit."),
                Map.of()));
        set(inventory, KitSlotLayout.EQUIPMENT_HELP_SLOT, item("menus.kit-editor.equipment-help",
                Material.ARMOR_STAND, "&eEquipment Slots",
                List.of("&7Slots to the right:", "&fHelmet -> Chestplate -> Leggings", "&fBoots -> Offhand"), Map.of()));
        putKit(inventory, kit);
        kitEditors.put(player.getUniqueId(), new KitEditorSession(kit.copy(), selectKit));
        player.openInventory(inventory);
        module.play(player, "sounds.open");
    }

    void openSaved(Player player, int requestedPage) {
        List<EventPreset> presets = new ArrayList<>(module.data().presets());
        int page = boundedPage(requestedPage, presets.size());
        EventMenuHolder holder = new EventMenuHolder(EventMenuHolder.Type.SAVED, page, "", false);
        Inventory inventory = inventory(holder, 54, "menus.saved.title", "&8Saved Events");
        fill(inventory);
        int from = page * PAGE_SIZE;
        for (int index = from; index < Math.min(from + PAGE_SIZE, presets.size()); index++) {
            EventPreset preset = presets.get(index);
            int slot = index - from;
            holder.bind(slot, preset.id());
            inventory.setItem(slot, namedItem(module.themeMaterial(preset.themeId()), "&e" + preset.name(),
                    List.of("&7Theme: &f" + module.themeName(preset.themeId()),
                            "&7Kit: &f" + kitName(preset.kitId()),
                            "&7Players: &f" + preset.minimumPlayers() + "-" + preset.maximumPlayers(),
                            "&7Winners: &f" + preset.maximumWinners(), "", "&eClick to manage."),
                    Map.of()));
        }
        pagination(inventory, page, presets.size());
        set(inventory, 49, item("menus.common.back", Material.ARROW, "&eBack", List.of(), Map.of()));
        player.openInventory(inventory);
    }

    void openPresetActions(Player player, String id) {
        EventPreset preset = module.preset(id);
        if (preset == null) {
            openSaved(player, 0);
            return;
        }
        EventMenuHolder holder = new EventMenuHolder(EventMenuHolder.Type.PRESET_ACTIONS, 0, id, false);
        Inventory inventory = inventory(holder, 27, "menus.preset-actions.title", "&8Manage: %event%",
                Map.of("event", preset.name()));
        fill(inventory);
        set(inventory, 11, item("menus.preset-actions.edit", Material.WRITABLE_BOOK, "&eEdit",
                List.of("&7Change this event preset."), Map.of()));
        set(inventory, 10, item("menus.preset-actions.publish", Material.BEACON, "&aPublish Event",
                List.of("&7Generate the event world and", "&7open the five-minute join phase."), Map.of()));
        set(inventory, 13, item("menus.preset-actions.duplicate", Material.PAPER, "&bDuplicate",
                List.of("&7Create an editable copy."), Map.of()));
        set(inventory, 15, item("menus.preset-actions.delete", Material.RED_DYE, "&cDelete",
                List.of("&7Permanently delete this preset."), Map.of()));
        set(inventory, 22, item("menus.common.back", Material.ARROW, "&eBack", List.of(), Map.of()));
        player.openInventory(inventory);
    }

    void openRewards(Player player) {
        EventPreset preset = module.draft(player);
        if (preset == null) {
            openAdmin(player);
            return;
        }
        EventMenuHolder holder = new EventMenuHolder(EventMenuHolder.Type.REWARDS);
        Inventory inventory = inventory(holder, 54, "menus.rewards.title", "&8Winner Commands");
        fill(inventory);
        List<String> commands = preset.winnerCommands();
        for (int index = 0; index < Math.min(PAGE_SIZE, commands.size()); index++) {
            holder.bind(index, String.valueOf(index));
            inventory.setItem(index, namedItem(Material.COMMAND_BLOCK, "&eWinner Command " + (index + 1),
                    List.of("&f/" + commands.get(index), "", "&cClick to remove."), Map.of()));
        }
        set(inventory, 48, item("menus.common.back", Material.ARROW, "&eBack", List.of(), Map.of()));
        set(inventory, 49, item("menus.rewards.add", Material.LIME_DYE, "&aAdd Command",
                List.of("&7Supports %player% and %place%.", "", "&eClick to add."), Map.of()));
        player.openInventory(inventory);
    }

    private void openDeletePreset(Player player, String id) {
        EventPreset preset = module.preset(id);
        if (preset == null) {
            openSaved(player, 0);
            return;
        }
        EventMenuHolder holder = new EventMenuHolder(EventMenuHolder.Type.DELETE_PRESET, 0, id, false);
        Inventory inventory = inventory(holder, 27, "menus.confirm-delete.title", "&8Confirm Delete");
        fill(inventory);
        set(inventory, 11, item("menus.confirm-delete.confirm", Material.RED_CONCRETE, "&cDelete %name%",
                List.of("&7This cannot be undone."), Map.of("name", preset.name())));
        set(inventory, 15, item("menus.confirm-delete.cancel", Material.LIME_CONCRETE, "&aCancel",
                List.of("&7Keep this preset."), Map.of()));
        player.openInventory(inventory);
    }

    private void openDeleteKit(Player player, EventKit kit, boolean selectKit) {
        if (kit.id().isBlank()) {
            module.message(player, "kit-discarded", Map.of());
            openKits(player, 0, selectKit);
            return;
        }
        EventMenuHolder holder = new EventMenuHolder(EventMenuHolder.Type.DELETE_KIT, 0, kit.id(), selectKit);
        Inventory inventory = inventory(holder, 27, "menus.confirm-delete.title", "&8Confirm Delete");
        fill(inventory);
        set(inventory, 11, item("menus.confirm-delete.confirm", Material.RED_CONCRETE, "&cDelete %name%",
                List.of("&7This cannot be undone."), Map.of("name", kit.name())));
        set(inventory, 15, item("menus.confirm-delete.cancel", Material.LIME_CONCRETE, "&aCancel",
                List.of("&7Keep this kit."), Map.of()));
        player.openInventory(inventory);
    }

    void openStopEvent(Player player) {
        if (!module.hasActiveEvent()) {
            module.message(player, "no-active-event", Map.of());
            openAdmin(player);
            return;
        }
        EventMenuHolder holder = new EventMenuHolder(EventMenuHolder.Type.STOP_EVENT);
        Inventory inventory = inventory(holder, 27, "menus.stop-event.title", "&8Stop Event");
        fill(inventory);
        set(inventory, 11, item("menus.stop-event.confirm", Material.RED_CONCRETE, "&cStop %event%",
                List.of("&7Return all online participants", "&7and remove the temporary world."),
                Map.of("event", module.activeEventName())));
        set(inventory, 15, item("menus.stop-event.cancel", Material.LIME_CONCRETE, "&aKeep Running",
                List.of(), Map.of()));
        player.openInventory(inventory);
    }

    void openTournament(Player player) {
        if (module.hasActiveTournament()) {
            openTournamentControl(player);
            return;
        }
        if (module.tournamentDraft(player) == null) {
            module.createTournamentDraft(player);
            return;
        }
        openTournamentBuilder(player);
    }

    void openTournamentBuilder(Player player) {
        TournamentDraft draft = module.tournamentDraft(player);
        if (draft == null) {
            module.createTournamentDraft(player);
            return;
        }
        EventMenuHolder holder = new EventMenuHolder(
                EventMenuHolder.Type.TOURNAMENT_BUILDER);
        Inventory inventory = inventory(
                holder, 27, "menus.tournament-builder.title",
                "&8Tournament Builder");
        fill(inventory);
        for (int stage = 1; stage <= 3; stage++) {
            String presetId = draft.presetId(stage);
            EventPreset preset = module.preset(presetId);
            Map<String, String> values = Map.of(
                    "stage", String.valueOf(stage),
                    "event", preset == null
                            ? config().getString("text.not-selected", "&cNot selected")
                            : preset.name());
            int slot = switch (stage) {
                case 1 -> 11;
                case 2 -> 13;
                default -> 15;
            };
            set(inventory, slot, item(
                    "menus.tournament-builder.stage-" + stage,
                    stage == 3 ? Material.MACE : Material.TOTEM_OF_UNDYING,
                    "&eStage %stage%",
                    List.of("&f%event%", " ", "&eClick to select an event."),
                    values));
        }
        set(inventory, tournamentFirstToSlot(), item(
                "menus.tournament-builder.first-to",
                Material.TARGET,
                "&dFinal: First to %final_first_to%",
                List.of(
                        "&7The final is replayed in a fresh world",
                        "&7until a finalist reaches this score.",
                        " ",
                        "&eLeft-click: +1",
                        "&eRight-click: -1",
                        "&eShift-click: reset to 1"),
                Map.of("final_first_to", String.valueOf(draft.finalFirstTo()))));
        List<String> errors = module.tournamentDraftErrors(draft);
        set(inventory, 22, item(
                errors.isEmpty()
                        ? "menus.tournament-builder.start"
                        : "menus.tournament-builder.start-invalid",
                errors.isEmpty() ? Material.LIME_CONCRETE : Material.RED_CONCRETE,
                "&aStart Tournament",
                List.of(errors.isEmpty()
                                ? "&aReady to start."
                                : "&cMissing or invalid: %errors%",
                        " ", "&eClick to start stage 1."),
                Map.of("errors", String.join(", ", errors))));
        set(inventory, 18, item(
                "menus.common.back", Material.ARROW, "&eBack", List.of(), Map.of()));
        player.openInventory(inventory);
    }

    void openTournamentPresets(Player player, int stage, int requestedPage) {
        List<EventPreset> presets = new ArrayList<>(module.data().presets());
        int page = boundedPage(requestedPage, presets.size());
        EventMenuHolder holder = new EventMenuHolder(
                EventMenuHolder.Type.TOURNAMENT_PRESETS,
                page,
                String.valueOf(stage),
                false);
        Inventory inventory = inventory(
                holder, 54, "menus.tournament-presets.title",
                "&8Select Stage %stage% Event",
                Map.of("stage", String.valueOf(stage)));
        fill(inventory);
        int from = page * PAGE_SIZE;
        for (int index = from; index < Math.min(from + PAGE_SIZE, presets.size()); index++) {
            EventPreset preset = presets.get(index);
            int slot = index - from;
            holder.bind(slot, preset.id());
            inventory.setItem(slot, namedItem(
                    module.themeMaterial(preset.themeId()),
                    "&e" + preset.name(),
                    List.of(
                            "&7Theme: &f" + module.themeName(preset.themeId()),
                            "&7Kit: &f" + kitName(preset.kitId()),
                            "&7Players: &f" + preset.minimumPlayers()
                                    + "-" + preset.maximumPlayers(),
                            "&7Winners: &f" + preset.maximumWinners(),
                            " ",
                            preset.maximumWinners() == 1
                                    ? "&eClick to use for stage " + stage + "."
                                    : "&cTournament stages require exactly 1 winner."),
                    Map.of()));
        }
        pagination(inventory, page, presets.size());
        set(inventory, 49, item(
                "menus.common.back", Material.ARROW, "&eBack", List.of(), Map.of()));
        player.openInventory(inventory);
    }

    void openTournamentControl(Player player) {
        TournamentSession tournament = module.activeTournament();
        if (tournament == null) {
            openTournament(player);
            return;
        }
        EventMenuHolder holder = new EventMenuHolder(
                EventMenuHolder.Type.TOURNAMENT_CONTROL);
        Inventory inventory = inventory(
                holder, 27, "menus.tournament-control.title",
                "&8Tournament Control");
        fill(inventory);
        Map<String, String> values = module.tournamentValues();
        set(inventory, 4, item(
                "menus.tournament-control.summary", Material.NETHER_STAR,
                "&6Tournament Status",
                List.of(
                        "&7Stage 1: &f%stage_one%",
                        "&7Stage 2: &f%stage_two%",
                        "&7Stage 3: &f%stage_three%",
                        " ",
                        "&7Roster: &f%roster%",
                        "&7Winner 1: &f%stage_one_winner%",
                        "&7Winner 2: &f%stage_two_winner%"),
                values));
        if (!module.hasActiveEvent() && tournament.stage() <= 3) {
            set(inventory, 11, item(
                    "menus.tournament-control.start-stage", Material.LIME_CONCRETE,
                    "&aStart Stage %stage%",
                    List.of("&f%event%", " ", "&eClick to open this stage."),
                    values));
        } else if (module.hasActiveEvent()) {
            set(inventory, 11, item(
                    "menus.tournament-control.running", Material.CLOCK,
                    "&eStage %stage% Running",
                    List.of("&f%event%", " ", "&7Finish or stop the active event first."),
                    values));
        }
        set(inventory, 15, item(
                "menus.tournament-control.cancel", Material.RED_CONCRETE,
                "&cCancel Tournament",
                List.of("&7Stops the active stage and", "&7clears the tournament roster."),
                values));
        set(inventory, 22, item(
                "menus.common.back", Material.ARROW, "&eBack", List.of(), Map.of()));
        player.openInventory(inventory);
    }

    void openCancelTournament(Player player) {
        if (!module.hasActiveTournament()) {
            openAdmin(player);
            return;
        }
        EventMenuHolder holder = new EventMenuHolder(
                EventMenuHolder.Type.CANCEL_TOURNAMENT);
        Inventory inventory = inventory(
                holder, 27, "menus.cancel-tournament.title",
                "&8Cancel Tournament?");
        fill(inventory);
        set(inventory, 11, item(
                "menus.cancel-tournament.confirm", Material.RED_CONCRETE,
                "&cCancel Tournament",
                List.of("&7Stop the current stage and", "&7clear all tournament progress."),
                Map.of()));
        set(inventory, 15, item(
                "menus.cancel-tournament.cancel", Material.LIME_CONCRETE,
                "&aKeep Tournament",
                List.of(), Map.of()));
        player.openInventory(inventory);
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof EventMenuHolder holder)) return;
        if (!(event.getWhoClicked() instanceof Player player)) {
            event.setCancelled(true);
            return;
        }
        if (!player.hasPermission("shotzokcore.event.admin")) {
            event.setCancelled(true);
            player.closeInventory();
            return;
        }
        if (holder.type() == EventMenuHolder.Type.KIT_EDITOR) {
            handleKitEditorClick(event, player, holder);
            return;
        }
        event.setCancelled(true);
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= event.getView().getTopInventory().getSize()) return;
        module.play(player, "sounds.click");
        switch (holder.type()) {
            case ADMIN -> clickAdmin(player, slot);
            case BUILDER -> clickBuilder(player, slot, event.getClick());
            case BORDER -> clickBorder(player, slot);
            case RULES -> clickRules(player, slot);
            case THEMES -> clickThemes(player, holder, slot);
            case KITS -> clickKits(player, holder, slot);
            case SAVED -> clickSaved(player, holder, slot);
            case PRESET_ACTIONS -> clickPresetActions(player, holder.contextId(), slot);
            case REWARDS -> clickRewards(player, holder, slot);
            case DELETE_PRESET -> {
                if (slot == 11) module.deletePreset(player, holder.contextId());
                else if (slot == 15) openPresetActions(player, holder.contextId());
            }
            case DELETE_KIT -> {
                if (slot == 11) module.deleteKit(player, holder.contextId());
                else if (slot == 15) {
                    EventKit kit = module.kit(holder.contextId());
                    if (kit == null) openKits(player, 0, holder.selectKit());
                    else openKitEditor(player, kit, holder.selectKit());
                }
            }
            case STOP_EVENT -> {
                if (slot == 11) module.stopActive(player);
                else if (slot == 15) openAdmin(player);
            }
            case TOURNAMENT_BUILDER -> clickTournamentBuilder(
                    player, slot, event.getClick());
            case TOURNAMENT_PRESETS -> clickTournamentPresets(player, holder, slot);
            case TOURNAMENT_CONTROL -> clickTournamentControl(player, slot);
            case CANCEL_TOURNAMENT -> {
                if (slot == 11) module.cancelTournament(player);
                else if (slot == 15) openTournamentControl(player);
            }
            default -> {
            }
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof EventMenuHolder holder)) return;
        if (!(event.getWhoClicked() instanceof Player player)
                || !player.hasPermission("shotzokcore.event.admin")) {
            event.setCancelled(true);
            if (event.getWhoClicked() instanceof Player clickedPlayer) {
                clickedPlayer.closeInventory();
            }
            return;
        }
        if (holder.type() != EventMenuHolder.Type.KIT_EDITOR) {
            event.setCancelled(true);
            return;
        }
        boolean safe = event.getRawSlots().stream().allMatch(KitSlotLayout::editable);
        event.setCancelled(!safe);
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof EventMenuHolder holder)
                || holder.type() != EventMenuHolder.Type.KIT_EDITOR
                || !(event.getPlayer() instanceof Player player)) {
            return;
        }
        kitEditors.remove(player.getUniqueId());
        player.setItemOnCursor(new ItemStack(Material.AIR));
    }

    private void clickAdmin(Player player, int slot) {
        if (slot == 4 && module.hasActiveEvent()) {
            openStopEvent(player);
        } else if (slot == 11) {
            module.onCommand(player, new String[]{"admin", "create"});
        } else if (slot == 13) {
            openSaved(player, 0);
        } else if (slot == 15) {
            openKits(player, 0, false);
        } else if (slot == 17) {
            openTournament(player);
        } else if (slot == 22) {
            player.closeInventory();
        }
    }

    private void clickTournamentBuilder(
            Player player,
            int slot,
            ClickType click
    ) {
        if (slot == 11) {
            openTournamentPresets(player, 1, 0);
        } else if (slot == 13) {
            openTournamentPresets(player, 2, 0);
        } else if (slot == 15) {
            openTournamentPresets(player, 3, 0);
        } else if (slot == 18) {
            openAdmin(player);
        } else if (slot == tournamentFirstToSlot()) {
            TournamentDraft draft = module.tournamentDraft(player);
            if (draft == null) {
                module.createTournamentDraft(player);
                return;
            }
            if (click.isShiftClick()) {
                draft.resetFinalFirstTo();
            } else if (click.isRightClick()) {
                draft.decreaseFinalFirstTo();
            } else if (click.isLeftClick()) {
                draft.increaseFinalFirstTo();
            }
            openTournamentBuilder(player);
        } else if (slot == 22) {
            module.startTournament(player);
        }
    }

    private int tournamentFirstToSlot() {
        int configured = config().getInt(
                "menus.tournament-builder.first-to.slot", 20);
        if (configured < 0 || configured >= 27
                || configured == 11 || configured == 13
                || configured == 15 || configured == 18
                || configured == 22) {
            return 20;
        }
        return configured;
    }

    private void clickTournamentPresets(
            Player player,
            EventMenuHolder holder,
            int slot
    ) {
        int stage;
        try {
            stage = Integer.parseInt(holder.contextId());
        } catch (NumberFormatException exception) {
            openTournamentBuilder(player);
            return;
        }
        String id = holder.entry(slot);
        if (id != null) {
            EventPreset preset = module.preset(id);
            if (preset != null && preset.maximumWinners() == 1) {
                module.selectTournamentPreset(player, stage, id);
            } else {
                module.message(player, "tournament-one-winner-required", Map.of());
            }
        } else if (slot == 45) {
            openTournamentPresets(player, stage, holder.page() - 1);
        } else if (slot == 53) {
            openTournamentPresets(player, stage, holder.page() + 1);
        } else if (slot == 49) {
            openTournamentBuilder(player);
        }
    }

    private void clickTournamentControl(Player player, int slot) {
        if (slot == 11 && !module.hasActiveEvent()) {
            module.startTournamentStage(player);
        } else if (slot == 15) {
            openCancelTournament(player);
        } else if (slot == 22) {
            openAdmin(player);
        }
    }

    private void clickBuilder(Player player, int slot, ClickType click) {
        EventPreset preset = module.draft(player);
        if (preset == null) return;
        switch (slot) {
            case 10 -> module.requestInput(player, ShotzokEventsPlugin.InputType.PRESET_NAME);
            case 11 -> openThemes(player, 0);
            case 12 -> {
                if (click.isRightClick()) {
                    preset.setSeed(null);
                    openBuilder(player);
                } else {
                    module.requestInput(player, ShotzokEventsPlugin.InputType.SEED);
                }
            }
            case 13 -> openBorder(player);
            case 15 -> openKits(player, 0, true);
            case 19 -> module.requestInput(player, ShotzokEventsPlugin.InputType.MINIMUM_PLAYERS);
            case 20 -> module.requestInput(player, ShotzokEventsPlugin.InputType.MAXIMUM_PLAYERS);
            case 21 -> module.requestInput(player, ShotzokEventsPlugin.InputType.MAXIMUM_WINNERS);
            case 22 -> module.requestInput(player, ShotzokEventsPlugin.InputType.JOIN_SECONDS);
            case 23 -> {
                preset.setDisconnectPolicy(preset.disconnectPolicy() == DisconnectPolicy.ELIMINATE
                        ? DisconnectPolicy.GRACE : DisconnectPolicy.ELIMINATE);
                openBuilder(player);
            }
            case 24 -> openRules(player);
            case 25 -> openRewards(player);
            case 31 -> module.requestInput(player, ShotzokEventsPlugin.InputType.DISCONNECT_GRACE);
            case 45 -> openAdmin(player);
            case 49 -> module.saveDraft(player);
            default -> {
            }
        }
    }

    private void clickBorder(Player player, int slot) {
        switch (slot) {
            case 10 -> module.requestInput(player, ShotzokEventsPlugin.InputType.START_RADIUS);
            case 11 -> module.requestInput(player, ShotzokEventsPlugin.InputType.MINIMUM_RADIUS);
            case 13 -> module.requestInput(player, ShotzokEventsPlugin.InputType.SHRINK_DELAY);
            case 14 -> module.requestInput(player, ShotzokEventsPlugin.InputType.SHRINK_BLOCKS);
            case 15 -> module.requestInput(player, ShotzokEventsPlugin.InputType.SHRINK_INTERVAL);
            case 22 -> openBuilder(player);
            default -> {
            }
        }
    }

    private void clickRules(Player player, int slot) {
        EventPreset preset = module.draft(player);
        if (preset == null) return;
        if (slot == 11) preset.setAllowEnderPearls(!preset.allowEnderPearls());
        else if (slot == 13) preset.setAllowBlockBreak(!preset.allowBlockBreak());
        else if (slot == 15) preset.setAllowBlockPlace(!preset.allowBlockPlace());
        else if (slot == 22) {
            openBuilder(player);
            return;
        } else return;
        openRules(player);
    }

    private void clickThemes(Player player, EventMenuHolder holder, int slot) {
        String id = holder.entry(slot);
        if (id != null) {
            EventPreset preset = module.draft(player);
            if (preset != null) preset.setThemeId(id);
            openBuilder(player);
        } else if (slot == 45) {
            openThemes(player, holder.page() - 1);
        } else if (slot == 53) {
            openThemes(player, holder.page() + 1);
        } else if (slot == 49) {
            openBuilder(player);
        }
    }

    private void clickKits(Player player, EventMenuHolder holder, int slot) {
        String id = holder.entry(slot);
        if (id != null) {
            if (holder.selectKit()) {
                EventPreset preset = module.draft(player);
                if (preset != null) preset.setKitId(id);
                openBuilder(player);
            } else {
                EventKit kit = module.kit(id);
                if (kit != null) openKitEditor(player, kit, false);
            }
        } else if (slot == 45) {
            openKits(player, holder.page() - 1, holder.selectKit());
        } else if (slot == 53) {
            openKits(player, holder.page() + 1, holder.selectKit());
        } else if (slot == 48) {
            if (holder.selectKit()) openBuilder(player);
            else openAdmin(player);
        } else if (slot == 49) {
            module.requestNewKit(player, holder.selectKit());
        }
    }

    private void clickSaved(Player player, EventMenuHolder holder, int slot) {
        String id = holder.entry(slot);
        if (id != null) openPresetActions(player, id);
        else if (slot == 45) openSaved(player, holder.page() - 1);
        else if (slot == 53) openSaved(player, holder.page() + 1);
        else if (slot == 49) openAdmin(player);
    }

    private void clickPresetActions(Player player, String id, int slot) {
        if (slot == 10) module.publish(player, id);
        else if (slot == 11) module.editPreset(player, id);
        else if (slot == 13) module.duplicatePreset(player, id);
        else if (slot == 15) openDeletePreset(player, id);
        else if (slot == 22) openSaved(player, 0);
    }

    private void clickRewards(Player player, EventMenuHolder holder, int slot) {
        String index = holder.entry(slot);
        EventPreset preset = module.draft(player);
        if (preset == null) return;
        if (index != null) {
            preset.removeWinnerCommand(Integer.parseInt(index));
            openRewards(player);
        } else if (slot == 48) {
            openBuilder(player);
        } else if (slot == 49) {
            module.requestInput(player, ShotzokEventsPlugin.InputType.ADD_REWARD);
        }
    }

    private void handleKitEditorClick(InventoryClickEvent event, Player player, EventMenuHolder holder) {
        int slot = event.getRawSlot();
        if (slot >= event.getView().getTopInventory().getSize()
                || event.isShiftClick()
                || event.getClick() != ClickType.LEFT && event.getClick() != ClickType.RIGHT) {
            event.setCancelled(true);
            return;
        }
        if (KitSlotLayout.editable(slot)) {
            event.setCancelled(false);
            return;
        }
        event.setCancelled(true);
        KitEditorSession session = kitEditors.get(player.getUniqueId());
        if (session == null) return;
        module.play(player, "sounds.click");
        if (slot == KitSlotLayout.IMPORT_SLOT) {
            EventKit imported = module.captureKit(player, session.kit().name());
            imported.setId(session.kit().id());
            putKit(event.getView().getTopInventory(), imported);
            kitEditors.put(player.getUniqueId(), new KitEditorSession(imported, session.selectKit()));
        } else if (slot == KitSlotLayout.RENAME_SLOT) {
            EventKit current = kitFromInventory(session.kit(), event.getView().getTopInventory());
            module.requestKitRename(player, current, session.selectKit());
        } else if (slot == KitSlotLayout.SAVE_SLOT) {
            ItemStack cursor = player.getItemOnCursor();
            if (cursor != null && !cursor.getType().isAir()) {
                module.message(player, "cursor-not-empty", Map.of());
                return;
            }
            EventKit saved = module.saveKit(player, kitFromInventory(session.kit(), event.getView().getTopInventory()));
            if (saved == null) return;
            if (session.selectKit()) {
                EventPreset preset = module.draft(player);
                if (preset != null) preset.setKitId(saved.id());
                openBuilder(player);
            } else {
                openKits(player, 0, false);
            }
        } else if (slot == KitSlotLayout.BACK_SLOT) {
            openKits(player, 0, session.selectKit());
        } else if (slot == KitSlotLayout.DELETE_SLOT) {
            openDeleteKit(player, session.kit(), session.selectKit());
        }
    }

    private EventKit kitFromInventory(EventKit original, Inventory inventory) {
        ItemStack[] storage = new ItemStack[36];
        for (int index = 0; index <= 8; index++) storage[index] = cloneItem(inventory.getItem(36 + index));
        for (int index = 9; index <= 35; index++) storage[index] = cloneItem(inventory.getItem(index));
        ItemStack[] armor = new ItemStack[]{
                cloneItem(inventory.getItem(KitSlotLayout.BOOTS_SLOT)),
                cloneItem(inventory.getItem(KitSlotLayout.LEGGINGS_SLOT)),
                cloneItem(inventory.getItem(KitSlotLayout.CHESTPLATE_SLOT)),
                cloneItem(inventory.getItem(KitSlotLayout.HELMET_SLOT))
        };
        return new EventKit(original.id(), original.name(), storage, armor,
                cloneItem(inventory.getItem(KitSlotLayout.OFFHAND_SLOT)));
    }

    private void putKit(Inventory inventory, EventKit kit) {
        for (int slot = 9; slot <= 44; slot++) inventory.setItem(slot, null);
        ItemStack[] storage = kit.storage();
        for (int index = 0; index <= 8; index++) inventory.setItem(36 + index, storage[index]);
        for (int index = 9; index <= 35; index++) inventory.setItem(index, storage[index]);
        ItemStack[] armor = kit.armor();
        inventory.setItem(KitSlotLayout.BOOTS_SLOT, armor[0]);
        inventory.setItem(KitSlotLayout.LEGGINGS_SLOT, armor[1]);
        inventory.setItem(KitSlotLayout.CHESTPLATE_SLOT, armor[2]);
        inventory.setItem(KitSlotLayout.HELMET_SLOT, armor[3]);
        inventory.setItem(KitSlotLayout.OFFHAND_SLOT, kit.offhand());
    }

    private void fillKitEditor(Inventory inventory) {
        ItemStack filler = item("menus.filler", Material.GRAY_STAINED_GLASS_PANE, " ", List.of(), Map.of());
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            if (!KitSlotLayout.editable(slot)) inventory.setItem(slot, filler);
        }
    }

    private ItemStack toggle(String path, String fallbackName, boolean enabled, Map<String, String> values) {
        Map<String, String> replacements = new HashMap<>(values);
        replacements.put("status", status(enabled));
        return item(path, enabled ? Material.LIME_DYE : Material.RED_DYE, fallbackName,
                List.of("&7Status: %status%", "", "&eClick to toggle."), replacements);
    }

    private Map<String, String> presetValues(EventPreset preset) {
        Map<String, String> values = new HashMap<>();
        values.put("name", preset.name());
        values.put("theme", module.themeName(preset.themeId()));
        values.put("seed", preset.seed() == null ? config().getString("text.random", "Random") : String.valueOf(preset.seed()));
        values.put("start_radius", String.valueOf(preset.startRadius()));
        values.put("minimum_radius", String.valueOf(preset.minimumRadius()));
        values.put("shrink_delay", duration(preset.shrinkDelaySeconds()));
        values.put("shrink_blocks", String.valueOf(preset.shrinkBlocks()));
        values.put("shrink_interval", String.valueOf(preset.shrinkIntervalSeconds()));
        values.put("kit", kitName(preset.kitId()));
        values.put("minimum_players", String.valueOf(preset.minimumPlayers()));
        values.put("maximum_players", String.valueOf(preset.maximumPlayers()));
        values.put("maximum_winners", String.valueOf(preset.maximumWinners()));
        values.put("join_time", duration(preset.joinSeconds()));
        values.put("disconnect_policy", config().getString(
                "disconnect-policies." + preset.disconnectPolicy().name().toLowerCase(java.util.Locale.ROOT),
                preset.disconnectPolicy().name()));
        values.put("disconnect_grace", duration(preset.disconnectGraceSeconds()));
        values.put("pearls", status(preset.allowEnderPearls()));
        values.put("block_break", status(preset.allowBlockBreak()));
        values.put("block_place", status(preset.allowBlockPlace()));
        values.put("reward_count", String.valueOf(preset.winnerCommands().size()));
        return values;
    }

    private String kitName(String id) {
        EventKit kit = module.kit(id);
        return kit == null ? config().getString("text.not-selected", "&cNot selected") : kit.name();
    }

    private String status(boolean value) {
        return config().getString(value ? "text.enabled" : "text.disabled", value ? "&aEnabled" : "&cDisabled");
    }

    private String duration(int seconds) {
        if (seconds >= 60 && seconds % 60 == 0) return (seconds / 60) + "m";
        return seconds + "s";
    }

    private Inventory inventory(EventMenuHolder holder, int size, String titlePath, String fallback) {
        return inventory(holder, size, titlePath, fallback, Map.of());
    }

    private Inventory inventory(EventMenuHolder holder, int size, String titlePath, String fallback,
                                Map<String, String> replacements) {
        Inventory inventory = Bukkit.createInventory(
                holder,
                size,
                module.text(config().getString(titlePath, fallback), replacements));
        holder.setInventory(inventory);
        return inventory;
    }

    private void fill(Inventory inventory) {
        if (!config().getBoolean("menus.filler.enabled", true)) return;
        ItemStack filler = item("menus.filler", Material.GRAY_STAINED_GLASS_PANE, " ", List.of(), Map.of());
        for (int slot = 0; slot < inventory.getSize(); slot++) inventory.setItem(slot, filler);
    }

    private void pagination(Inventory inventory, int page, int count) {
        if (page > 0) {
            set(inventory, 45, item("menus.common.previous", Material.ARROW, "&ePrevious Page", List.of(), Map.of()));
        }
        if ((page + 1) * PAGE_SIZE < count) {
            set(inventory, 53, item("menus.common.next", Material.ARROW, "&eNext Page", List.of(), Map.of()));
        }
    }

    private int boundedPage(int requested, int count) {
        int maximum = Math.max(0, (count - 1) / PAGE_SIZE);
        return Math.max(0, Math.min(requested, maximum));
    }

    private void set(Inventory inventory, int slot, ItemStack item) {
        if (slot >= 0 && slot < inventory.getSize()) inventory.setItem(slot, item);
    }

    private ItemStack item(String path, Material fallbackMaterial, String fallbackName, List<String> fallbackLore,
                           Map<String, String> replacements) {
        Material material = module.material(config().getString(path + ".material", fallbackMaterial.name()), fallbackMaterial);
        String name = config().getString(path + ".name", fallbackName);
        List<String> lore = config().contains(path + ".lore") ? config().getStringList(path + ".lore") : fallbackLore;
        return namedItem(material, name, lore, replacements);
    }

    private ItemStack namedItem(Material material, String name, List<String> lore, Map<String, String> replacements) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(module.text(name, replacements));
        List<Component> components = ConfiguredLore.renderItems(
                lore, replacements);
        if (!components.isEmpty()) meta.lore(components);
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack cloneItem(ItemStack item) {
        return item == null || item.getType().isAir() ? null : item.clone();
    }

    private YamlConfiguration config() {
        return module.config();
    }

    private record KitEditorSession(EventKit kit, boolean selectKit) {
    }
}
