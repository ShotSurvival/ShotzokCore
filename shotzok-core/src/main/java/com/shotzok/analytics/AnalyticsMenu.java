package com.shotzok.analytics;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.text.ConfigText;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

/** Chest-only analytics works identically on Java and Bedrock; it never contains player items. */
final class AnalyticsMenu implements Listener {
    private final ShotzokCorePlugin plugin;
    private final ShotzokAnalyticsModule analytics;

    AnalyticsMenu(ShotzokCorePlugin plugin, ShotzokAnalyticsModule analytics) { this.plugin = plugin; this.analytics = analytics; }

    void show(Player player, AnalyticsReport report, String page) {
        if (!player.isOnline() || !player.hasPermission(ShotzokAnalyticsModule.VIEW_PERMISSION) || !analytics.available()) return;
        var settings = analytics.settings();
        var cfg = settings.dashboard();
        var selected = cfg.pages().get(page);
        if (selected == null) return;
        String period = report.period().kind().id();
        var values = new HashMap<>(AnalyticsDashboardFormat.values(report, settings));
        values.put("page", selected.label());
        var holder = new Holder(player.getUniqueId(), period, page, report);
        Inventory inventory = plugin.getServer().createInventory(holder, 54, ConfigText.parse(cfg.title(), values));
        holder.inventory = inventory;
        for (String key : AnalyticsDashboardSettings.PAGES) {
            var tab = cfg.pages().get(key);
            inventory.setItem(tab.slot(), item(tab.material(), tab.label(), key.equals(page) ? cfg.text("selected") : "", values, cfg));
            holder.actions.put(tab.slot(), "page:" + key);
        }
        int periodSlot = Integer.parseInt(cfg.text("period-start-slot"));
        for (int i = 0; i < AnalyticsPeriod.CHOICES.size(); i++) {
            String choice = AnalyticsPeriod.CHOICES.get(i);
            inventory.setItem(periodSlot + i, item(cfg.controls().get("period"), settings.period(choice), choice.equals(period) ? cfg.text("selected") : "", values, cfg));
            holder.actions.put(periodSlot + i, "period:" + choice);
        }
        for (int i = 0; i < selected.fields().size(); i++) {
            var field = selected.fields().get(i);
            inventory.setItem(cfg.contentSlots().get(i), item(selected.material(), field.name(), field.value(), values, cfg));
        }
        inventory.setItem(cfg.refreshSlot(), item(cfg.controls().get("refresh"), cfg.text("refresh"), "", values, cfg));
        inventory.setItem(cfg.closeSlot(), item(cfg.controls().get("close"), cfg.text("close"), "", values, cfg));
        holder.actions.put(cfg.refreshSlot(), "refresh"); holder.actions.put(cfg.closeSlot(), "close");
        player.openInventory(inventory);
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder(false) instanceof Holder holder)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (!holder.owner.equals(player.getUniqueId()) || !analytics.available() || !player.hasPermission(ShotzokAnalyticsModule.VIEW_PERMISSION)) {
            player.closeInventory(); return;
        }
        String action = holder.actions.get(event.getRawSlot());
        if (action == null) return;
        // Inventory transitions run after Bukkit finishes processing this click.
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (!player.isOnline() || player.getOpenInventory().getTopInventory().getHolder(false) != holder) return;
            if (action.equals("close")) player.closeInventory();
            else if (action.startsWith("page:")) show(player, holder.report, action.substring(5));
            else analytics.onCommand(player, new String[] {action.startsWith("period:") ? action.substring(7) : holder.period, holder.page});
        });
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder(false) instanceof Holder) event.setCancelled(true);
    }

    void closeAll() {
        for (Player player : plugin.getServer().getOnlinePlayers())
            if (player.getOpenInventory().getTopInventory().getHolder(false) instanceof Holder) player.closeInventory();
    }

    private static ItemStack item(Material material, String name, String description, Map<String, String> values,
                                  AnalyticsDashboardSettings cfg) {
        var item = new ItemStack(material);
        var meta = item.getItemMeta();
        meta.customName(ConfigText.item(name, values));
        List<Component> lore = new ArrayList<>();
        // Shared Discord/dashboard bodies are plain text. Wrap before inserting them as literal
        // values into the owner's GUI style, so player/marker text cannot become formatting.
        for (String line : wrap(AnalyticsFormat.fill(description, values), cfg.loreWidth()))
            lore.add(ConfigText.item(cfg.text("lore-line"), Map.of("line", line)));
        meta.lore(lore); item.setItemMeta(meta); return item;
    }

    static List<String> wrap(String text, int width) {
        if (text.isEmpty()) return List.of();
        var lines = new ArrayList<String>();
        for (String paragraph : text.split("\n", -1)) {
            String remaining = paragraph;
            while (remaining.codePointCount(0, remaining.length()) > width) {
                int end = remaining.offsetByCodePoints(0, width);
                int space = remaining.lastIndexOf(' ', end);
                int cut = space > 0 ? space : end;
                lines.add(remaining.substring(0, cut));
                remaining = remaining.substring(cut).stripLeading();
            }
            lines.add(remaining);
        }
        return List.copyOf(lines);
    }

    static final class Holder implements InventoryHolder {
        final UUID owner;
        final String period;
        final String page;
        final AnalyticsReport report;
        final Map<Integer, String> actions = new HashMap<>();
        private Inventory inventory;
        Holder(UUID owner, String period, String page, AnalyticsReport report) {
            this.owner = owner; this.period = period; this.page = page; this.report = report;
        }
        @Override public Inventory getInventory() { return inventory; }
    }
}
