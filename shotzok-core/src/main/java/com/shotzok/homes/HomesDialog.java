package com.shotzok.homes;

import com.shotzok.core.text.ConfigText;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

public final class HomesDialog {
    private static final String RENAME_INPUT = "name";
    private static final LegacyComponentSerializer LEGACY_SECTION =
            LegacyComponentSerializer.legacySection();

    private final ShotzokHomesPlugin plugin;
    private final HomesService homesService;

    public HomesDialog(ShotzokHomesPlugin plugin, HomesService homesService) {
        this.plugin = plugin;
        this.homesService = homesService;
    }

    public void openList(Player player) {
        openList(player, false);
    }

    public void openList(Player player, boolean returnToMenu) {
        int limit = plugin.homeLimit(player);
        int displayLimit = plugin.displayHomeLimit(player);
        Map<Integer, HomeData> homes = homesService.homes(player.getUniqueId());
        List<ActionButton> buttons = new ArrayList<>();
        for (int slot = 1; slot <= displayLimit; slot++) {
            HomeData home = homes.get(slot);
            if (!HomeSlotPolicy.isUnlocked(slot, limit, home != null)) {
                buttons.add(button(config("locked-homes.dialog-label", "&cLOCKED"), p -> {
                    p.closeDialog();
                    plugin.sendLockedHomeUpsell(p);
                }));
                continue;
            }
            if (home == null) {
                int homeSlot = slot;
                buttons.add(button(config("dialog.empty-home-label", "New Home"), p -> {
                    if (!plugin.entitledSlot(p, homeSlot)
                            && homesService.home(p.getUniqueId(), homeSlot).isEmpty()) {
                        p.closeDialog();
                        plugin.sendLockedHomeUpsell(p);
                        return;
                    }
                    HomeData created;
                    try {
                        created = homesService.setHome(p, homeSlot);
                    } catch (HomesStorageException exception) {
                        p.closeDialog();
                        plugin.storageUnavailable(p);
                        return;
                    }
                    plugin.message(p, "home-created", Map.of("home", created.name()));
                    openDetail(p, homeSlot, returnToMenu);
                }));
                continue;
            }
            int homeSlot = slot;
            buttons.add(button(replace(config("dialog.existing-home-label", "%home%"), Map.of("home", home.name(), "slot", String.valueOf(homeSlot))), p -> openDetail(p, homeSlot, returnToMenu)));
        }

        player.showDialog(Dialog.create(factory -> factory.empty()
                .base(base(config("dialog.title", "&6Homes"), List.of(bedBody()), List.of(), returnToMenu))
                .type(DialogType.multiAction(buttons, menuBackButton(returnToMenu), Math.max(1, plugin.getConfig().getInt("dialog.columns", 5))))));
    }

    public void openDetail(Player player, int slot) {
        openDetail(player, slot, false);
    }

    private void openDetail(Player player, int slot, boolean returnToMenu) {
        HomeData home = homesService.home(player.getUniqueId(), slot).orElse(null);
        if (home == null) {
            plugin.message(player, "home-missing");
            openList(player, returnToMenu);
            return;
        }

        List<ActionButton> buttons = List.of(
                button(config("dialog.buttons.teleport", "Teleport"), p -> {
                    p.closeDialog();
                    Bukkit.getScheduler().runTask(plugin.bukkitPlugin(), () -> plugin.teleportToHome(p, slot));
                }),
                button(config("dialog.buttons.rename", "Rename"), p -> openRename(p, slot, returnToMenu)),
                button(config("dialog.buttons.delete", "&cDelete"), p -> openDeleteConfirm(p, slot, returnToMenu)),
                button(config("dialog.buttons.back", "Back"), p -> openList(p, returnToMenu))
        );

        player.showDialog(Dialog.create(factory -> factory.empty()
                .base(base(replace(config("dialog.home-title", "&6%home%"), Map.of("home", home.name(), "slot", String.valueOf(slot))), List.of(bedBody()), List.of(), returnToMenu))
                .type(DialogType.multiAction(buttons, null, 2))));
    }

    public void openAdminList(Player admin, UUID targetUuid, String targetName) {
        List<HomeData> homes = homesService.homes(targetUuid).values().stream()
                .sorted(Comparator.comparingInt(HomeData::slot))
                .toList();
        if (homes.isEmpty()) {
            plugin.message(admin, "admin-no-homes", Map.of("player", targetName));
            return;
        }

        List<ActionButton> buttons = new ArrayList<>();
        for (HomeData home : homes) {
            buttons.add(button(
                    ConfigText.legacySection(
                            "%home%", Map.of("home", home.name())),
                    player -> plugin.teleportAdminToHome(
                            player, targetUuid, targetName, home.slot())));
        }

        playerShow(admin, replace(config("dialog.admin-title", "&6%player%'s Homes"), Map.of("player", targetName)), buttons);
    }

    private void openRename(Player player, int slot, boolean returnToMenu) {
        HomeData home = homesService.home(player.getUniqueId(), slot).orElse(null);
        if (home == null) {
            plugin.message(player, "home-missing");
            openList(player, returnToMenu);
            return;
        }

        ActionButton save = ActionButton.builder(legacy(config("dialog.buttons.save", "Save")))
                .width(buttonWidth())
                .action(DialogAction.customClick((response, audience) -> {
                    if (!(audience instanceof Player clicked)) {
                        return;
                    }
                    String name = plugin.sanitizeHomeName(response.getText(RENAME_INPUT));
                    Bukkit.getScheduler().runTask(plugin.bukkitPlugin(), () -> {
                        if (name.isBlank()) {
                            plugin.message(clicked, "invalid-name", Map.of("max", String.valueOf(plugin.maxHomeNameLength())));
                            openRename(clicked, slot, returnToMenu);
                            return;
                        }
                        Optional<HomeData> result;
                        try {
                            result = homesService.rename(clicked.getUniqueId(), slot, name);
                        } catch (HomesStorageException exception) {
                            clicked.closeDialog();
                            plugin.storageUnavailable(clicked);
                            return;
                        }
                        result.ifPresentOrElse(renamed -> {
                            plugin.message(clicked, "home-renamed", Map.of("home", renamed.name()));
                            openDetail(clicked, slot, returnToMenu);
                        }, () -> {
                            plugin.message(clicked, "home-missing");
                            openList(clicked, returnToMenu);
                        });
                    });
                }, ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(5)).build()))
                .build();

        player.showDialog(Dialog.create(factory -> factory.empty()
                .base(base(replace(config("dialog.rename-title", "&6Rename %home%"), Map.of("home", home.name(), "slot", String.valueOf(slot))),
                        List.of(bedBody()),
                        List.of(DialogInput.text(RENAME_INPUT, legacy(config("dialog.rename-input-label", "Home name")))
                                .width(340)
                                .initial(home.name())
                                .maxLength(plugin.maxHomeNameLength())
                                .build()), returnToMenu))
                .type(DialogType.multiAction(List.of(save, button(config("dialog.buttons.back", "Back"), p -> openDetail(p, slot, returnToMenu))), null, 1))));
    }

    private void openDeleteConfirm(Player player, int slot, boolean returnToMenu) {
        HomeData home = homesService.home(player.getUniqueId(), slot).orElse(null);
        if (home == null) {
            plugin.message(player, "home-missing");
            openList(player, returnToMenu);
            return;
        }

        List<DialogBody> body = new ArrayList<>();
        body.add(bedBody());
        for (String line : plugin.getConfig().getStringList("dialog.delete-body")) {
            body.add(DialogBody.plainMessage(legacy(replace(line, Map.of("home", home.name(), "slot", String.valueOf(slot)))), 340));
        }

        player.showDialog(Dialog.create(factory -> factory.empty()
                .base(base(replace(config("dialog.delete-title", "&cDelete %home%"), Map.of("home", home.name(), "slot", String.valueOf(slot))), body, List.of(), returnToMenu))
                .type(DialogType.multiAction(List.of(
                        button(config("dialog.buttons.confirm-delete", "&cDelete"), p -> {
                            try {
                                homesService.delete(p.getUniqueId(), slot).ifPresentOrElse(deleted -> plugin.message(p, "home-deleted", Map.of("home", deleted.name())), () -> plugin.message(p, "home-missing"));
                            } catch (HomesStorageException exception) {
                                p.closeDialog();
                                plugin.storageUnavailable(p);
                                return;
                            }
                            openList(p, returnToMenu);
                        }),
                        button(config("dialog.buttons.cancel", "Cancel"), p -> openDetail(p, slot, returnToMenu))
                ), null, 2))));
    }

    private ActionButton button(String label, Consumer<Player> action) {
        return ActionButton.builder(legacy(label))
                .width(buttonWidth())
                .action(DialogAction.customClick((response, audience) -> {
                    if (audience instanceof Player player) {
                        Bukkit.getScheduler().runTask(plugin.bukkitPlugin(), () -> action.accept(player));
                    }
                }, ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(5)).build()))
                .build();
    }

    private void playerShow(Player player, String title, List<ActionButton> buttons) {
        player.showDialog(Dialog.create(factory -> factory.empty()
                .base(base(title, List.of(bedBody()), List.of(), false))
                .type(DialogType.multiAction(buttons, null, Math.max(1, plugin.getConfig().getInt("dialog.columns", 3))))));
    }

    private DialogBase base(String title, List<DialogBody> body, List<? extends DialogInput> inputs, boolean returnToMenu) {
        return DialogBase.builder(legacy(title))
                .canCloseWithEscape(!returnToMenu)
                .pause(false)
                .afterAction(DialogBase.DialogAfterAction.NONE)
                .body(body)
                .inputs(inputs)
                .build();
    }

    private ActionButton menuBackButton(boolean returnToMenu) {
        if (!returnToMenu) {
            return null;
        }
        return button(config("dialog.buttons.back", "Back"), plugin::openMainMenu);
    }

    private DialogBody bedBody() {
        ItemStack stack = new ItemStack(Material.WHITE_BED);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(legacy("&fHome"));
        stack.setItemMeta(meta);
        return DialogBody.item(stack, null, false, true, 32, 32);
    }

    private int buttonWidth() {
        return Math.max(1, plugin.getConfig().getInt("dialog.button-width", 170));
    }

    private String config(String path, String fallback) {
        return plugin.getConfig().getString(path, fallback);
    }

    private String replace(String input, Map<String, String> replacements) {
        return ConfigText.legacySection(input == null ? "" : input, replacements);
    }

    private Component legacy(String input) {
        String value = input == null ? "" : input;
        Component parsed = value.indexOf('§') >= 0
                ? LEGACY_SECTION.deserialize(value)
                : ConfigText.item(value, Map.of());
        return parsed.decoration(TextDecoration.ITALIC, false);
    }
}
