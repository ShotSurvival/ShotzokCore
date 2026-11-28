package com.shotzok.tpa;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.time.Duration;
import java.util.List;
import net.kyori.adventure.text.event.ClickCallback;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

final class TpaComposerDialog {
    private static final String PLAYER_INPUT = "tpa_player";
    private static final String DIRECTION_INPUT = "tpa_here";

    private final ShotzokTpaPlugin plugin;

    TpaComposerDialog(ShotzokTpaPlugin plugin) {
        this.plugin = plugin;
    }

    void open(Player player, TpaType initialType) {
        ActionButton send = ActionButton.builder(plugin.component(plugin.string("composer-dialog.send-button", "&aSend Request")))
                .width(Math.max(1, plugin.integer("composer-dialog.button-width", 300)))
                .action(DialogAction.customClick((response, audience) -> {
                    if (!(audience instanceof Player clicked)) {
                        return;
                    }
                    String targetName = response.getText(PLAYER_INPUT);
                    TpaType type = TpaType.fromOption(response.getText(DIRECTION_INPUT));
                    Bukkit.getScheduler().runTask(plugin.bukkitPlugin(), () -> plugin.beginRequest(clicked, type, targetName));
                }, ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(5)).build()))
                .build();

        ItemStack icon = new ItemStack(Material.ENDER_PEARL);
        ItemMeta meta = icon.getItemMeta();
        meta.displayName(plugin.component(plugin.string("composer-dialog.icon-name", "&bTeleport Request")));
        icon.setItemMeta(meta);

        player.showDialog(Dialog.create(factory -> factory.empty()
                .base(DialogBase.builder(plugin.component(plugin.string("composer-dialog.title", "&fTeleport Request")))
                        .canCloseWithEscape(true)
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(List.of(DialogBody.item(icon, null, false, true, 32, 32)))
                        .inputs(List.of(
                                DialogInput.text(PLAYER_INPUT, plugin.component(plugin.string("composer-dialog.player-label", "&fPlayer Name")))
                                        .width(Math.max(1, plugin.integer("composer-dialog.input-width", 380)))
                        .maxLength(com.shotzok.core.PlayerNames.MAX_LENGTH)
                                        .build(),
                                DialogInput.singleOption(DIRECTION_INPUT,
                                                plugin.component(plugin.string("composer-dialog.direction-label", "&fDirection")),
                                                List.of(
                                                        SingleOptionDialogInput.OptionEntry.create(
                                                                TpaType.TPA.optionId(),
                                                                plugin.component(plugin.string("composer-dialog.direction-tpa", "&fDirection: Teleport me to player")),
                                                                initialType == TpaType.TPA),
                                                        SingleOptionDialogInput.OptionEntry.create(
                                                                TpaType.TPA_HERE.optionId(),
                                                                plugin.component(plugin.string("composer-dialog.direction-tpahere", "&fDirection: Teleport player to me")),
                                                                initialType == TpaType.TPA_HERE)))
                                        .width(Math.max(1, plugin.integer("composer-dialog.input-width", 380)))
                                        .labelVisible(plugin.bool("composer-dialog.direction-label-visible", false))
                                        .build()))
                        .build())
                .type(DialogType.multiAction(List.of(send), null, 1))));
    }
}
