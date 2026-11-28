package com.shotzok.freekeys;

import com.shotzok.core.ui.PlayerHeads;
import com.shotzok.core.sound.ConfiguredSoundAdapter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

final class FreeKeysAdminMenu implements Listener {
    private static final List<Integer> HISTORY_SLOTS =
            List.of(10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25, 28, 29, 30, 31, 32, 33, 34);
    private static final List<Integer> CLAIM_SLOTS = HISTORY_SLOTS;

    private final ShotzokFreeKeysPlugin plugin;

    FreeKeysAdminMenu(ShotzokFreeKeysPlugin plugin) {
        this.plugin = plugin;
    }

    void openOverview(Player player) {
        if (!requireAccess(player)) {
            return;
        }
        FreeKeysAdminHolder holder = FreeKeysAdminHolder.overview();
        Inventory inventory = inventory(holder, "menus.overview", "&8Free Keys Campaigns", 27);
        FreeKeysCampaign current = plugin.manager().currentCampaign();
        if (current == null) {
            setControl(inventory, "menus.overview.no-campaign", Map.of());
        } else {
            inventory.setItem(slot("menus.overview.current-campaign.slot", 13),
                    configuredItem("menus.overview.current-campaign", plugin.replacements(current)));
        }
        setControl(inventory, "menus.overview.create", Map.of());
        setControl(inventory, "menus.overview.history", Map.of(
                "campaign_count", String.valueOf(plugin.manager().campaigns().size())));
        if (current != null && current.status(System.currentTimeMillis()) != FreeKeysCampaign.Status.ENDED) {
            setControl(inventory, "menus.overview.extend", plugin.replacements(current));
            setControl(inventory, "menus.overview.stop", plugin.replacements(current));
        }
        setControl(inventory, "menus.overview.back", Map.of());
        player.openInventory(inventory);
    }

    void openCreate(Player player) {
        if (!requireAccess(player)) {
            return;
        }
        FreeKeysDraft draft = plugin.draft(player);
        FreeKeysAdminHolder holder = FreeKeysAdminHolder.create();
        Inventory inventory = inventory(holder, "menus.create", "&8Create Free Keys Campaign", 54);
        Map<String, String> values = plugin.replacements(draft);
        setControl(inventory, "menus.create.internal-name", values);
        setControl(inventory, "menus.create.eligibility", values);
        String eligibilityPath = switch (draft.eligibility) {
            case ALL_PLAYERS -> "menus.create.eligibility-all";
            case NEW_PLAYERS -> "menus.create.new-player-window";
            case MAX_PLAYTIME -> "menus.create.maximum-playtime";
        };
        setControl(inventory, eligibilityPath, values);
        setControl(inventory, "menus.create.reward", values);
        setControl(inventory, "menus.create.duration", values);
        setControl(inventory, "menus.create.maximum-claims", values);
        setControl(inventory, "menus.create.claim-frequency", values);
        setControl(inventory, "menus.create.start", values);
        setControl(inventory, "menus.create.preview", values);
        setControl(inventory, "menus.create.create", values);
        setControl(inventory, "menus.create.back", values);
        player.openInventory(inventory);
    }

    void openHistory(Player player, int page) {
        if (!requireAccess(player)) {
            return;
        }
        List<FreeKeysCampaign> campaigns = plugin.manager().campaigns();
        int maxPage = campaigns.isEmpty() ? 0 : (campaigns.size() - 1) / HISTORY_SLOTS.size();
        int safePage = Math.max(0, Math.min(page, maxPage));
        FreeKeysAdminHolder holder = FreeKeysAdminHolder.history(safePage);
        Inventory inventory = inventory(holder, "menus.history", "&8Free Keys History", 54,
                Map.of("page", String.valueOf(safePage + 1), "max_page", String.valueOf(maxPage + 1)));
        int offset = safePage * HISTORY_SLOTS.size();
        for (int index = 0; index < HISTORY_SLOTS.size(); index++) {
            int campaignIndex = offset + index;
            if (campaignIndex >= campaigns.size()) {
                break;
            }
            FreeKeysCampaign campaign = campaigns.get(campaignIndex);
            inventory.setItem(HISTORY_SLOTS.get(index),
                    configuredItem("menus.history.campaign-item", plugin.replacements(campaign)));
        }
        if (safePage > 0) {
            setControl(inventory, "menus.history.previous", Map.of());
        }
        if (safePage < maxPage) {
            setControl(inventory, "menus.history.next", Map.of());
        }
        setControl(inventory, "menus.history.back", Map.of());
        player.openInventory(inventory);
    }

    void openDetails(Player player, UUID campaignId) {
        if (!requireAccess(player)) {
            return;
        }
        FreeKeysCampaign campaign = plugin.manager().campaign(campaignId);
        if (campaign == null) {
            openHistory(player, 0);
            return;
        }
        Map<String, String> values = plugin.replacements(campaign);
        FreeKeysAdminHolder holder = FreeKeysAdminHolder.details(campaignId);
        Inventory inventory = inventory(holder, "menus.details", "&8Campaign Details", 27, values);
        inventory.setItem(slot("menus.details.info.slot", 13),
                configuredItem("menus.details.info", values));
        setControl(inventory, "menus.details.claims", values);
        if (campaign.id().equals(currentId())
                && campaign.status(System.currentTimeMillis()) != FreeKeysCampaign.Status.ENDED) {
            setControl(inventory, "menus.details.extend", values);
            setControl(inventory, "menus.details.stop", values);
        }
        setControl(inventory, "menus.details.back", values);
        player.openInventory(inventory);
    }

    void openClaims(Player player, UUID campaignId, int page) {
        if (!requireAccess(player)) {
            return;
        }
        FreeKeysCampaign campaign = plugin.manager().campaign(campaignId);
        if (campaign == null) {
            openHistory(player, 0);
            return;
        }
        List<FreeKeysClaim> claims = plugin.manager().claims(campaignId);
        int maxPage = claims.isEmpty() ? 0 : (claims.size() - 1) / CLAIM_SLOTS.size();
        int safePage = Math.max(0, Math.min(page, maxPage));
        FreeKeysAdminHolder holder = FreeKeysAdminHolder.claims(campaignId, safePage);
        Inventory inventory = inventory(holder, "menus.claims", "&8Campaign Claims", 54,
                Map.of(
                        "campaign", campaign.internalName(),
                        "page", String.valueOf(safePage + 1),
                        "max_page", String.valueOf(maxPage + 1)));
        int offset = safePage * CLAIM_SLOTS.size();
        for (int index = 0; index < CLAIM_SLOTS.size(); index++) {
            int claimIndex = offset + index;
            if (claimIndex >= claims.size()) {
                break;
            }
            inventory.setItem(CLAIM_SLOTS.get(index), claimItem(claims.get(claimIndex)));
        }
        if (safePage > 0) {
            setControl(inventory, "menus.claims.previous", Map.of());
        }
        if (safePage < maxPage) {
            setControl(inventory, "menus.claims.next", Map.of());
        }
        setControl(inventory, "menus.claims.back", Map.of("campaign", campaign.internalName()));
        player.openInventory(inventory);
    }

    private void openConfirmStop(Player player, UUID campaignId) {
        FreeKeysCampaign campaign = plugin.manager().campaign(campaignId);
        if (campaign == null) {
            openOverview(player);
            return;
        }
        FreeKeysAdminHolder holder = FreeKeysAdminHolder.confirmStop(campaignId);
        Inventory inventory = inventory(holder, "menus.confirm-stop", "&8Stop Free Keys Campaign", 27);
        Map<String, String> values = plugin.replacements(campaign);
        setControl(inventory, "menus.confirm-stop.confirm", values);
        setControl(inventory, "menus.confirm-stop.cancel", values);
        inventory.setItem(slot("menus.confirm-stop.info.slot", 13),
                configuredItem("menus.confirm-stop.info", values));
        player.openInventory(inventory);
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)
                || !(event.getView().getTopInventory().getHolder() instanceof FreeKeysAdminHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!requireAccess(player)) {
            return;
        }
        int clicked = event.getRawSlot();
        if (clicked < 0 || clicked >= event.getView().getTopInventory().getSize()) {
            return;
        }
        click(player);
        switch (holder.screen()) {
            case OVERVIEW -> clickOverview(player, clicked);
            case CREATE -> clickCreate(player, clicked);
            case HISTORY -> clickHistory(player, holder.page(), clicked);
            case DETAILS -> clickDetails(player, holder.campaignId(), clicked);
            case CLAIMS -> clickClaims(player, holder.campaignId(), holder.page(), clicked);
            case CONFIRM_STOP -> clickConfirmStop(player, holder.campaignId(), clicked);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof FreeKeysAdminHolder) {
            event.setCancelled(true);
        }
    }

    private void clickOverview(Player player, int clicked) {
        FreeKeysCampaign current = plugin.manager().currentCampaign();
        if (clicked == slot("menus.overview.current-campaign.slot", 13) && current != null) {
            openDetails(player, current.id());
            return;
        }
        if (clicked == slot("menus.overview.create.slot", 10)) {
            if (current != null
                    && current.status(System.currentTimeMillis()) != FreeKeysCampaign.Status.ENDED) {
                plugin.message(player, "campaign-already-running", Map.of());
                return;
            }
            openCreate(player);
            return;
        }
        if (clicked == slot("menus.overview.history.slot", 16)) {
            openHistory(player, 0);
            return;
        }
        if (current != null && clicked == slot("menus.overview.extend.slot", 21)) {
            plugin.beginInput(player, ShotzokFreeKeysPlugin.InputType.EXTEND, current.id());
            return;
        }
        if (current != null && clicked == slot("menus.overview.stop.slot", 23)) {
            openConfirmStop(player, current.id());
            return;
        }
        if (clicked == slot("menus.overview.back.slot", 26)) {
            plugin.backToAdminPanel(player);
        }
    }

    private void clickCreate(Player player, int clicked) {
        FreeKeysDraft draft = plugin.draft(player);
        if (clicked == slot("menus.create.internal-name.slot", 10)) {
            plugin.beginInput(player, ShotzokFreeKeysPlugin.InputType.INTERNAL_NAME, null);
            return;
        }
        if (clicked == slot("menus.create.eligibility.slot", 12)) {
            draft.eligibility = draft.eligibility.next();
            openCreate(player);
            return;
        }
        if (clicked == slot("menus.create.eligibility-setting-slot", 14)) {
            if (draft.eligibility == FreeKeysEligibility.NEW_PLAYERS) {
                plugin.beginInput(player, ShotzokFreeKeysPlugin.InputType.NEW_PLAYER_WINDOW, null);
            } else if (draft.eligibility == FreeKeysEligibility.MAX_PLAYTIME) {
                plugin.beginInput(player, ShotzokFreeKeysPlugin.InputType.MAXIMUM_PLAYTIME, null);
            }
            return;
        }
        if (clicked == slot("menus.create.reward.slot", 19)) {
            plugin.beginInput(player, ShotzokFreeKeysPlugin.InputType.REWARD, null);
            return;
        }
        if (clicked == slot("menus.create.duration.slot", 21)) {
            plugin.beginInput(player, ShotzokFreeKeysPlugin.InputType.DURATION, null);
            return;
        }
        if (clicked == slot("menus.create.maximum-claims.slot", 23)) {
            plugin.beginInput(player, ShotzokFreeKeysPlugin.InputType.MAXIMUM_CLAIMS, null);
            return;
        }
        if (clicked == slot("menus.create.claim-frequency.slot", 25)) {
            draft.claimFrequency = draft.claimFrequency.next();
            openCreate(player);
            return;
        }
        if (clicked == slot("menus.create.start.slot", 30)) {
            plugin.beginInput(player, ShotzokFreeKeysPlugin.InputType.START, null);
            return;
        }
        if (clicked == slot("menus.create.create.slot", 43)) {
            if (plugin.create(player) == FreeKeysCampaignManager.CreateResult.CREATED) {
                openOverview(player);
            } else {
                openCreate(player);
            }
            return;
        }
        if (clicked == slot("menus.create.back.slot", 49)) {
            plugin.discardDraft(player);
            openOverview(player);
        }
    }

    private void clickHistory(Player player, int page, int clicked) {
        if (clicked == slot("menus.history.previous.slot", 45)) {
            openHistory(player, page - 1);
            return;
        }
        if (clicked == slot("menus.history.back.slot", 49)) {
            openOverview(player);
            return;
        }
        if (clicked == slot("menus.history.next.slot", 53)) {
            openHistory(player, page + 1);
            return;
        }
        int index = HISTORY_SLOTS.indexOf(clicked);
        List<FreeKeysCampaign> campaigns = plugin.manager().campaigns();
        int campaignIndex = page * HISTORY_SLOTS.size() + index;
        if (index >= 0 && campaignIndex < campaigns.size()) {
            openDetails(player, campaigns.get(campaignIndex).id());
        }
    }

    private void clickDetails(Player player, UUID campaignId, int clicked) {
        if (clicked == slot("menus.details.claims.slot", 11)) {
            openClaims(player, campaignId, 0);
            return;
        }
        if (clicked == slot("menus.details.extend.slot", 21)
                && campaignId.equals(currentId())) {
            plugin.beginInput(player, ShotzokFreeKeysPlugin.InputType.EXTEND, campaignId);
            return;
        }
        if (clicked == slot("menus.details.stop.slot", 23)
                && campaignId.equals(currentId())) {
            openConfirmStop(player, campaignId);
            return;
        }
        if (clicked == slot("menus.details.back.slot", 26)) {
            openHistory(player, 0);
        }
    }

    private void clickClaims(Player player, UUID campaignId, int page, int clicked) {
        if (clicked == slot("menus.claims.previous.slot", 45)) {
            openClaims(player, campaignId, page - 1);
            return;
        }
        if (clicked == slot("menus.claims.next.slot", 53)) {
            openClaims(player, campaignId, page + 1);
            return;
        }
        if (clicked == slot("menus.claims.back.slot", 49)) {
            openDetails(player, campaignId);
        }
    }

    private void clickConfirmStop(Player player, UUID campaignId, int clicked) {
        if (clicked == slot("menus.confirm-stop.confirm.slot", 11)) {
            plugin.stop(player);
            openOverview(player);
            return;
        }
        if (clicked == slot("menus.confirm-stop.cancel.slot", 15)) {
            openDetails(player, campaignId);
        }
    }

    private Inventory inventory(
            FreeKeysAdminHolder holder,
            String path,
            String fallbackTitle,
            int fallbackSize
    ) {
        return inventory(holder, path, fallbackTitle, fallbackSize, Map.of());
    }

    private Inventory inventory(
            FreeKeysAdminHolder holder,
            String path,
            String fallbackTitle,
            int fallbackSize,
            Map<String, String> replacements
    ) {
        int size = Math.max(9, Math.min(54, ((config().getInt(path + ".size", fallbackSize) + 8) / 9) * 9));
        Inventory inventory = Bukkit.createInventory(
                holder,
                size,
                plugin.component(
                        config().getString(path + ".title", fallbackTitle),
                        replacements));
        holder.inventory(inventory);
        fill(inventory, path + ".filler");
        return inventory;
    }

    private void setControl(Inventory inventory, String path, Map<String, String> replacements) {
        if (config().getBoolean(path + ".enabled", true)) {
            inventory.setItem(slot(path + ".slot", 0), configuredItem(path, replacements));
        }
    }

    private ItemStack configuredItem(String path, Map<String, String> replacements) {
        Material material = Material.matchMaterial(config().getString(path + ".material", "STONE"));
        if (material == null || material.isAir()) {
            material = Material.STONE;
        }
        return item(
                material,
                config().getString(path + ".name", "&fButton"),
                config().getStringList(path + ".lore"),
                replacements);
    }

    private ItemStack claimItem(FreeKeysClaim claim) {
        ItemStack stack = new ItemStack(Material.PLAYER_HEAD);
        ItemMeta meta = stack.getItemMeta();
        if (meta instanceof SkullMeta skull) {
            OfflinePlayer offline = Bukkit.getOfflinePlayer(claim.playerId());
            PlayerHeads.applyCachedSkin(skull, offline);
        }
        Map<String, String> replacements = Map.ofEntries(
                Map.entry("player", claim.playerName()),
                Map.entry("uuid", claim.playerId().toString()),
                Map.entry("status", claim.status().name()),
                Map.entry("keys", String.valueOf(claim.rewardKeys())),
                Map.entry("claimed", plugin.date(claim.claimedAtMillis())),
                Map.entry("first_join", claim.firstPlayedMillis() <= 0L ? plugin.unknownLabel() : plugin.date(claim.firstPlayedMillis())),
                Map.entry("playtime", FreeKeysDuration.formatElapsedSeconds(claim.playtimeSeconds())));
        meta.displayName(plugin.component(
                config().getString("menus.claims.claim-item.name", "&e%player%"),
                replacements));
        List<net.kyori.adventure.text.Component> lines = new ArrayList<>();
        for (String line : config().getStringList("menus.claims.claim-item.lore")) {
            if (!line.isEmpty()) {
                lines.add(plugin.component(line, replacements));
            }
        }
        meta.lore(lines);
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack item(
            Material material,
            String name,
            List<String> lore,
            Map<String, String> replacements
    ) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(plugin.component(name, replacements));
        meta.lore(lore.stream()
                .filter(line -> !line.isEmpty())
                .map(line -> plugin.component(line, replacements))
                .toList());
        stack.setItemMeta(meta);
        return stack;
    }

    private void fill(Inventory inventory, String path) {
        if (!config().getBoolean(path + ".enabled", false)) {
            return;
        }
        ItemStack filler = configuredItem(path, Map.of());
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            inventory.setItem(slot, filler);
        }
    }

    private boolean requireAccess(Player player) {
        if (plugin.canAdmin(player)) {
            return true;
        }
        player.closeInventory();
        plugin.message(player, "admin-session-required", Map.of());
        return false;
    }

    private UUID currentId() {
        FreeKeysCampaign current = plugin.manager().currentCampaign();
        return current == null ? null : current.id();
    }

    private int slot(String path, int fallback) {
        return config().getInt(path, fallback);
    }

    private YamlConfiguration config() {
        return plugin.config();
    }

    private void click(Player player) {
        try {
            ConfiguredSoundAdapter.read(config(), "sounds.click").play(player);
        } catch (java.io.IOException ignored) {
            // The active candidate was already validated; retain safe silence.
        }
    }
}
