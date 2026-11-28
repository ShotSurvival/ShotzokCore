package com.shotzok.settings;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.time.Duration;
import java.util.List;
import net.kyori.adventure.text.event.ClickCallback;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

public final class MainMenuDialog {
    private final ShotzokSettingsPlugin plugin;
    private final MainMenuService menuService;

    public MainMenuDialog(ShotzokSettingsPlugin plugin, MainMenuService menuService) {
        this.plugin = plugin;
        this.menuService = menuService;
    }

    public void open(Player player) {
        player.showDialog(Dialog.create(factory -> factory.empty()
                .base(DialogBase.builder(Text.legacy(plugin.getConfig().getString("main-menu.title", "&6ShotSurvival")))
                        .canCloseWithEscape(true)
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .build())
                .type(DialogType.multiAction(actions(), null, Math.max(1, plugin.getConfig().getInt("main-menu.columns", 1))))));
    }

    private List<ActionButton> actions() {
        int width = Math.max(1, plugin.getConfig().getInt("main-menu.button-width", 340));
        return menuService.buttons().stream()
                .map(button -> ActionButton.builder(Text.legacy(button.label()))
                        .width(width)
                        .action(DialogAction.customClick((response, audience) -> {
                            if (audience instanceof Player player) {
                                audience.closeDialog();
                                // execute() schedules its own task; wrapping it in another one
                                // added an extra tick of empty screen between dialog and GUI.
                                menuService.execute(player, button);
                            }
                        }, ClickCallback.Options.builder()
                                .uses(1)
                                .lifetime(Duration.ofMinutes(5))
                                .build()))
                        .build())
                .toList();
    }
}
