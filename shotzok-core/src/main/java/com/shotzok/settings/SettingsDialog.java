package com.shotzok.settings;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import net.kyori.adventure.text.event.ClickCallback;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

/** Category-first native Settings dialog with generation-bound one-use callbacks. */
public final class SettingsDialog {
    private final ShotzokSettingsPlugin plugin;
    private final SettingsController settingsController;
    private final Map<UUID, Long> generations = new ConcurrentHashMap<>();
    private final AtomicLong sequence = new AtomicLong();

    public SettingsDialog(ShotzokSettingsPlugin plugin, SettingsController settingsController) {
        this.plugin = plugin;
        this.settingsController = settingsController;
    }

    public void open(Player player, boolean returnToMenu) {
        long generation = next(player);
        player.showDialog(dialog(
                plugin.getConfig().getString("dialog.title", "&6Settings"),
                categoryActions(player, returnToMenu, generation),
                closeButton(player, returnToMenu, generation)));
    }

    private void openCategory(
            Player player,
            String category,
            boolean returnToMenu
    ) {
        long generation = next(player);
        String label = plugin.getConfig().getString(
                "settings-categories." + category + ".label", category);
        List<ActionButton> actions = new ArrayList<>();
        PlayerSettings settings = settingsController.settings(player);
        for (String key : categorySettings(category)) {
            if (settingsController.supports(key)) {
                actions.add(toggleButton(
                        player, key, SettingsKeys.value(settings, key),
                        category, returnToMenu, generation));
            }
        }
        player.showDialog(dialog(
                plugin.getConfig().getString(
                                "dialog.category-title", "&6Settings &8- &f%category%")
                        .replace("%category%", label),
                actions,
                backButton(player, returnToMenu, generation)));
    }

    private Dialog dialog(String title, List<ActionButton> actions, ActionButton exit) {
        return Dialog.create(factory -> factory.empty()
                .base(DialogBase.builder(Text.legacy(title))
                        .body(body())
                        .canCloseWithEscape(true)
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.NONE)
                        .build())
                .type(DialogType.multiAction(
                        actions,
                        exit,
                        Math.max(1, plugin.getConfig().getInt("dialog.columns", 1)))));
    }

    private List<DialogBody> body() {
        List<DialogBody> body = new ArrayList<>();
        for (String line : plugin.getConfig().getStringList("dialog.body")) {
            if (line != null && !line.isBlank()) {
                body.add(DialogBody.plainMessage(Text.legacy(line), 340));
            }
        }
        return body;
    }

    private List<ActionButton> categoryActions(
            Player player,
            boolean returnToMenu,
            long generation
    ) {
        List<ActionButton> buttons = new ArrayList<>();
        for (String category : categoryIds()) {
            String path = "settings-categories." + category;
            String label = plugin.getConfig().getString(path + ".label", category);
            buttons.add(ActionButton.builder(Text.legacy(
                            plugin.getConfig().getString(
                                            "dialog.category-format", "&f%label%")
                                    .replace("%label%", label)))
                    .width(width())
                    .action(callback(player, generation,
                            clicked -> openCategory(clicked, category, returnToMenu)))
                    .build());
        }
        return buttons;
    }

    private ActionButton toggleButton(
            Player owner,
            String key,
            boolean enabled,
            String category,
            boolean returnToMenu,
            long generation
    ) {
        String text = plugin.getConfig().getString(
                        "dialog.button-format", "&f%label%: %state%")
                .replace("%label%", settingsController.label(key))
                .replace("%state%", settingsController.state(owner, key, enabled));
        return ActionButton.builder(Text.legacy(text))
                .width(width())
                .action(callback(owner, generation, clicked -> {
                    settingsController.toggle(clicked, key);
                    openCategory(clicked, category, returnToMenu);
                }))
                .build();
    }

    private ActionButton backButton(Player owner, boolean returnToMenu, long generation) {
        return ActionButton.builder(Text.legacy(plugin.getConfig().getString(
                        "dialog.back-button", "&eBack")))
                .width(width())
                .action(callback(owner, generation, clicked -> open(clicked, returnToMenu)))
                .build();
    }

    private ActionButton closeButton(Player owner, boolean returnToMenu, long generation) {
        return ActionButton.builder(Text.legacy(plugin.getConfig().getString(
                        "dialog.close-button", "&cClose")))
                .tooltip(Text.legacy(plugin.getConfig().getString(
                        "dialog.close-tooltip", "&7Close settings.")))
                .width(width())
                .action(callback(owner, generation, clicked -> {
                    if (returnToMenu) {
                        plugin.openMainMenu(clicked);
                    } else {
                        clicked.closeDialog();
                    }
                }))
                .build();
    }

    private DialogAction callback(Player owner, long generation, java.util.function.Consumer<Player> action) {
        UUID ownerId = owner.getUniqueId();
        return DialogAction.customClick((response, audience) -> {
            if (!(audience instanceof Player clicked)
                    || !clicked.getUniqueId().equals(ownerId)) {
                return;
            }
            try {
                Bukkit.getScheduler().runTask(plugin.bukkitPlugin(), () -> {
                    if (!clicked.isOnline()
                            || !Long.valueOf(generation).equals(generations.get(ownerId))) {
                        return;
                    }
                    action.accept(clicked);
                });
            } catch (org.bukkit.plugin.IllegalPluginAccessException ignored) {
                // Plugin shutdown invalidated this client-side callback.
            }
        }, ClickCallback.Options.builder()
                .uses(1)
                .lifetime(Duration.ofMinutes(5))
                .build());
    }

    public void invalidateAll() {
        generations.clear();
    }

    public void invalidate(UUID playerId) {
        generations.remove(playerId);
    }

    private long next(Player player) {
        long generation = sequence.incrementAndGet();
        generations.put(player.getUniqueId(), generation);
        return generation;
    }

    private int width() {
        return Math.max(1, plugin.getConfig().getInt("dialog.button-width", 340));
    }

    private List<String> categoryIds() {
        ConfigurationSection section =
                plugin.getConfig().getConfigurationSection("settings-categories");
        return section == null ? List.of() : new ArrayList<>(section.getKeys(false));
    }

    private List<String> categorySettings(String category) {
        return plugin.getConfig().getStringList(
                "settings-categories." + category + ".settings");
    }
}
