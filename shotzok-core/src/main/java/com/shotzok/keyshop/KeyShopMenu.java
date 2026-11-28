package com.shotzok.keyshop;

import com.shotzok.core.text.ConfigText;
import com.shotzok.core.text.ConfiguredLore;
import com.shotzok.core.ui.EconomyUiNavigation;
import com.shotzok.core.ui.EconomyUiOrigin;
import com.shotzok.keyshop.KeyShopHolder.Screen;
import com.shotzok.keyshop.KeyShopService.PurchaseResult;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

public final class KeyShopMenu implements Listener {
    private final ShotzokKeyShopPlugin plugin;
    private final KeyShopService service;
    private final Set<String> duplicateSlotWarnings = new HashSet<>();
    private final KeyShopPurchaseDebounce purchaseDebounce = new KeyShopPurchaseDebounce();
    private boolean active = true;
    private KeyShopConfig config;

    public KeyShopMenu(ShotzokKeyShopPlugin plugin, KeyShopConfig config, KeyShopService service) {
        this.plugin = plugin;
        this.config = config;
        this.service = service;
    }

    public void setConfig(KeyShopConfig config) {
        this.config = config;
        duplicateSlotWarnings.clear();
    }

    public void openMain(Player player, boolean returnToMenu) {
        openMain(player, returnToMenu ? EconomyUiOrigin.MAIN_MENU : EconomyUiOrigin.DIRECT);
    }

    public void disable() {
        active = false;
    }

    public void openMain(Player player, EconomyUiOrigin origin) {
        if (!active) return;
        play(player, "sounds.open");
        KeyShopHolder holder = new KeyShopHolder(Screen.MAIN, origin);
        Inventory inventory = Bukkit.createInventory(holder, size("main-menu.size", 27), Text.legacy(config.string("main-menu.title", "&8Key Shop")));
        holder.setInventory(inventory);
        fill(inventory, "main-menu.filler");
        inventory.setItem(config.integer("main-menu.balance-slot", 4), balanceItem(player));
        inventory.setItem(config.integer("main-menu.colors-slot", 10), item(
                config.material("main-menu.colors-item.material", Material.PINK_DYE),
                config.string("main-menu.colors-item.name", "&dTag Colors"),
                config.stringList("main-menu.colors-item.lore"),
                Map.of("balance", balance(player)),
                false));
        inventory.setItem(config.integer("main-menu.featured-slot", 13), item(
                config.material("main-menu.featured-item.material", Material.NETHER_STAR),
                config.string("main-menu.featured-item.name", "&6Featured Cosmetics"),
                config.stringList("main-menu.featured-item.lore"),
                Map.of("balance", balance(player)),
                false));
        inventory.setItem(config.integer("main-menu.suffixes-slot", 15), item(
                config.material("main-menu.suffixes-item.material", Material.NAME_TAG),
                config.string("main-menu.suffixes-item.name", "&eSuffixes"),
                config.stringList("main-menu.suffixes-item.lore"),
                Map.of("balance", balance(player)),
                false));
        inventory.setItem(config.integer("main-menu.gear-slot", 16), item(
                config.material("main-menu.gear-item.material", Material.DIAMOND_CHESTPLATE),
                config.string("main-menu.gear-item.name", "&bGear"),
                config.stringList("main-menu.gear-item.lore"),
                Map.of("balance", balance(player)),
                false));
        if (holder.returnToMenu()) {
            inventory.setItem(config.integer("main-menu.back-slot", 22), backItem());
        }
        player.openInventory(inventory);
    }

    public void openCategory(Player player, KeyShopCategory category, boolean returnToMenu) {
        openCategory(player, category, returnToMenu ? EconomyUiOrigin.MAIN_MENU : EconomyUiOrigin.DIRECT);
    }

    private void openCategory(Player player, KeyShopCategory category, EconomyUiOrigin origin) {
        Screen screen = screenFor(category);
        KeyShopHolder holder = new KeyShopHolder(screen, origin);
        String titlePath = titlePath(category);
        Inventory inventory = Bukkit.createInventory(holder, size("category-menu.size", 54), Text.legacy(config.string(titlePath, "&8Key Shop")));
        holder.setInventory(inventory);
        fill(inventory, "category-menu.filler");
        inventory.setItem(config.integer("category-menu.balance-slot", 4), balanceItem(player));

        for (KeyShopItem shopItem : visibleItems(category)) {
            if (shopItem.slot() >= 0 && shopItem.slot() < inventory.getSize()) {
                inventory.setItem(shopItem.slot(), shopItem(player, shopItem));
            }
        }
        inventory.setItem(config.integer("category-menu.back-slot", 49), item(
                config.material("category-menu.back-item.material", Material.ARROW),
                config.string("category-menu.back-item.name", "&eBack"),
                config.stringList("category-menu.back-item.lore"),
                Map.of("balance", balance(player)),
                false));
        player.openInventory(inventory);
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!(event.getView().getTopInventory().getHolder() instanceof KeyShopHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!active) return;
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= event.getView().getTopInventory().getSize()) {
            return;
        }
        if (!actionable(event.getClick())) {
            return;
        }

        switch (holder.screen()) {
            case MAIN -> handleMainClick(player, holder, slot);
            case FEATURED -> handleFeaturedClick(player, holder, slot, event.isRightClick());
            case COLORS -> handleItemClick(player, holder, KeyShopCategory.COLOR, slot, event.isRightClick());
            case SUFFIXES -> handleItemClick(player, holder, KeyShopCategory.SUFFIX, slot, event.isRightClick());
            case GEAR -> handleItemClick(player, holder, KeyShopCategory.GEAR, slot, event.isRightClick());
            case CONFIRM -> handleConfirmClick(player, holder, slot, event.getClick());
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        if (!(event.getView().getTopInventory().getHolder() instanceof KeyShopHolder holder)) {
            return;
        }
        if (!holder.returnToMenu()) {
            return;
        }
        KeyShopConfig closedConfig = config;
        EconomyUiNavigation.returnAfterPlayerClose(plugin.bukkitPlugin(), event,
                () -> active && config == closedConfig, () -> true, () -> returnToOrigin(player, holder));
    }

    /**
     * The clicks the shop acts on: a plain or shift left/right click. Bedrock
     * taps reach the server as LEFT through Geyser. Everything else is
     * ignored - above all DOUBLE_CLICK, which arrives straight after the LEFT
     * of the same double-click and would otherwise run the action twice, and
     * number-key, drop, middle and offhand-swap clicks, which are never a
     * deliberate "buy" or "equip". The confirm screen narrows this further to
     * plain LEFT/RIGHT.
     */
    static boolean actionable(ClickType click) {
        return click == ClickType.LEFT
                || click == ClickType.RIGHT
                || click == ClickType.SHIFT_LEFT
                || click == ClickType.SHIFT_RIGHT;
    }

    private void returnToOrigin(Player player, KeyShopHolder holder) {
        if (holder.origin() == EconomyUiOrigin.SHOP_HUB) plugin.bukkitPlugin().openShopHub(player);
        else if (holder.origin() == EconomyUiOrigin.MAIN_MENU) plugin.openMainMenu(player);
    }

    private void handleMainClick(Player player, KeyShopHolder holder, int slot) {
        if (slot == config.integer("main-menu.colors-slot", 10)) {
            play(player, "sounds.click");
            openCategory(player, KeyShopCategory.COLOR, holder.origin());
            return;
        }
        if (slot == config.integer("main-menu.featured-slot", 13)) {
            play(player, "sounds.click");
            openFeatured(player, holder.origin());
            return;
        }
        if (slot == config.integer("main-menu.suffixes-slot", 15)) {
            play(player, "sounds.click");
            openCategory(player, KeyShopCategory.SUFFIX, holder.origin());
            return;
        }
        if (slot == config.integer("main-menu.gear-slot", 16)) {
            play(player, "sounds.click");
            openCategory(player, KeyShopCategory.GEAR, holder.origin());
            return;
        }
        if (slot == config.integer("main-menu.back-slot", 22) && holder.returnToMenu()) {
            play(player, "sounds.click");
            returnToOrigin(player, holder);
        }
    }

    private void openFeatured(Player player, EconomyUiOrigin origin) {
        KeyShopHolder holder = new KeyShopHolder(Screen.FEATURED, origin);
        Inventory inventory = Bukkit.createInventory(holder, size("category-menu.size", 54), Text.legacy(config.string("category-menu.featured-title", "&8Featured Cosmetics")));
        holder.setInventory(inventory);
        fill(inventory, "category-menu.filler");
        inventory.setItem(config.integer("category-menu.balance-slot", 4), balanceItem(player));
        List<Integer> slots = configIntegerSlots();
        List<KeyShopItem> featured = config.featured();
        for (int index = 0; index < featured.size() && index < slots.size(); index++) {
            inventory.setItem(slots.get(index), shopItem(player, featured.get(index)));
        }
        inventory.setItem(config.integer("category-menu.back-slot", 49), backItem());
        player.openInventory(inventory);
    }

    private List<Integer> configIntegerSlots() {
        List<Integer> slots = plugin.rawConfig().getIntegerList("category-menu.item-slots");
        return slots.isEmpty() ? List.of(10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25, 28, 29, 30, 31, 32, 33, 34) : slots;
    }

    private void handleItemClick(Player player, KeyShopHolder holder, KeyShopCategory category, int slot, boolean preview) {
        visibleItems(category).stream()
                .filter(item -> item.slot() == slot)
                .findFirst()
                .ifPresent(item -> {
                    if (preview && item.category() != KeyShopCategory.GEAR) {
                        preview(player, item);
                        return;
                    }
                    purchase(player, holder, item);
                });
        if (slot == config.integer("category-menu.back-slot", 49)) {
            play(player, "sounds.click");
            openMain(player, holder.origin());
        }
    }

    private void handleFeaturedClick(Player player, KeyShopHolder holder, int slot, boolean preview) {
        List<Integer> slots = configIntegerSlots();
        List<KeyShopItem> featured = config.featured();
        for (int index = 0; index < featured.size() && index < slots.size(); index++) {
            if (slots.get(index) == slot) {
                if (preview && featured.get(index).category() != KeyShopCategory.GEAR) {
                    preview(player, featured.get(index));
                    return;
                }
                purchase(player, holder, featured.get(index));
                return;
            }
        }
        if (slot == config.integer("category-menu.back-slot", 49)) {
            play(player, "sounds.click");
            openMain(player, holder.origin());
        }
    }

    private void purchase(Player player, KeyShopHolder holder, KeyShopItem item) {
        if (requiresConfirmation(player, item, holder.screen())) {
            play(player, "sounds.click");
            openConfirm(player, holder, item);
            return;
        }
        // No confirm screen stands between this click and the purchase, so a
        // second click before the next-tick refresh must not act again.
        if (!purchaseDebounce.tryAcquire(player.getUniqueId())) {
            return;
        }
        completePurchase(player, holder, item);
    }

    private void completePurchase(Player player, KeyShopHolder holder, KeyShopItem item) {
        boolean ownedBefore = service.hasUnlock(player, item);
        PurchaseResult result = service.buyOrEquip(player, item);
        switch (result) {
            case EQUIPPED -> {
                play(player, ownedBefore ? "sounds.equip" : "sounds.buy");
                plugin.message(player, "equipped", Map.of("item", ConfigText.plain(item.name())));
            }
            case UNEQUIPPED -> {
                play(player, "sounds.unequip");
                plugin.message(player, "unequipped", Map.of("item", ConfigText.plain(item.name())));
            }
            case PURCHASED -> {
                play(player, "sounds.buy");
                plugin.message(player, "purchased", Map.of("item", ConfigText.plain(item.name())));
            }
            case UNAVAILABLE -> {
                play(player, "sounds.failed");
                plugin.message(player, "unavailable", Map.of("item", ConfigText.plain(item.name())));
            }
            case NOT_ENOUGH -> {
                play(player, "sounds.failed");
                plugin.message(player, "not-enough", Map.of("item", ConfigText.plain(item.name()), "price", format(item.price()), "balance", balance(player)));
            }
            case ECONOMY_UNAVAILABLE -> {
                play(player, "sounds.failed");
                plugin.message(player, "economy-unavailable", Map.of("currency", config.currency()));
            }
            case LUCKPERMS_UNAVAILABLE -> {
                play(player, "sounds.failed");
                plugin.message(player, "luckperms-unavailable", Map.of());
            }
            case INVENTORY_FULL -> {
                play(player, "sounds.failed");
                plugin.message(player, "inventory-full", Map.of());
            }
            case DELIVERY_FAILED -> {
                play(player, "sounds.failed");
                plugin.message(player, "delivery-failed", Map.of());
            }
        }
        Bukkit.getScheduler().runTask(plugin.bukkitPlugin(), () -> {
            // A refresh must not undo Escape or replace a newer menu/command.
            if (!active || !plugin.bukkitPlugin().isEnabled() || !player.isOnline() || player.isDead()
                    || player.getOpenInventory().getTopInventory().getHolder() != holder) return;
            if (holder.screen() == Screen.FEATURED) {
                openFeatured(player, holder.origin());
            } else if (holder.screen() == Screen.COLORS) {
                openCategory(player, KeyShopCategory.COLOR, holder.origin());
            } else if (holder.screen() == Screen.SUFFIXES) {
                openCategory(player, KeyShopCategory.SUFFIX, holder.origin());
            } else if (holder.screen() == Screen.GEAR) {
                openCategory(player, KeyShopCategory.GEAR, holder.origin());
            } else {
                reopenPrevious(player, holder);
            }
        });
    }

    private List<KeyShopItem> items(KeyShopCategory category) {
        return switch (category) {
            case COLOR -> config.colors();
            case SUFFIX -> config.suffixes();
            case GEAR -> config.gear();
        };
    }

    private List<KeyShopItem> visibleItems(KeyShopCategory category) {
        Map<Integer, KeyShopItem> bySlot = new LinkedHashMap<>();
        for (KeyShopItem item : items(category)) {
            KeyShopItem existing = bySlot.putIfAbsent(item.slot(), item);
            if (existing != null && duplicateSlotWarnings.add(category.name() + ":" + item.slot())) {
                plugin.getLogger().warning("Duplicate keyshop " + category.name().toLowerCase(Locale.ROOT)
                        + " slot " + item.slot() + ": keeping '" + existing.id()
                        + "' and hiding '" + item.id() + "'.");
            }
        }
        return List.copyOf(bySlot.values());
    }

    private ItemStack shopItem(Player player, KeyShopItem shopItem) {
        boolean unlocked = service.hasUnlock(player, shopItem);
        boolean equipped = service.isEquipped(player, shopItem);
        double balance = service.balance(player);
        String status = equipped
                ? config.string("status.equipped", "&bEquipped")
                : unlocked ? config.string("status.unlocked", "&aUnlocked")
                : !shopItem.stillBuyable() ? config.string("status.unavailable", "&cNo longer available")
                : shopItem.category() == KeyShopCategory.GEAR && balance >= shopItem.price() ? config.string("status.buyable-gear", "&aBuyable")
                : balance >= shopItem.price() ? config.string("status.buyable", "&cLocked")
                : config.string("status.not-enough", "&cNeed %missing% more keys");
        Map<String, String> replacements = Map.of(
                "price", format(shopItem.price()),
                "cost", cost(shopItem),
                "balance", format(balance),
                "missing", format(Math.max(0D, shopItem.price() - balance)),
                "status", status.replace("%missing%", format(Math.max(0D, shopItem.price() - balance))),
                "amount", String.valueOf(shopItem.amount()),
                "value", shopItem.value()
        );
        ItemStack stack = item(
                shopItem.material(),
                shopItem.name(),
                lore(shopItem, unlocked, equipped, balance >= shopItem.price()),
                replacements,
                ownerFormattedValues(replacements),
                equipped || !shopItem.enchantments().isEmpty());
        if (shopItem.category() == KeyShopCategory.GEAR) {
            // Show the purchase amount as the visual stack size instead of a lore line.
            stack.setAmount(Math.max(1, Math.min(shopItem.amount(), shopItem.material().getMaxStackSize())));
            if (shopItem.hideEnchantments()) {
                // The vanilla "When in Main Hand" damage block is the same kind
                // of raw stat this gear is choosing not to lead with.
                stack.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            }
            try {
                KeyShopArmorTrims.apply(stack, shopItem.armorTrim());
            } catch (IllegalArgumentException | IllegalStateException ignored) {
                // The service logs malformed templates once while rebuilding
                // provenance and rejects the purchase before charging Keys.
            }
        }
        return stack;
    }

    private void preview(Player player, KeyShopItem item) {
        play(player, "sounds.preview");
        String color = item.category() == KeyShopCategory.COLOR ? item.value() : service.activeTagColor(player);
        String suffix = item.category() == KeyShopCategory.SUFFIX ? item.value() : service.activeSuffix(player);
        if (suffix.isBlank() && item.category() == KeyShopCategory.COLOR) {
            suffix = config.string("preview.sample-tag", " [Tag]");
        }
        // The name is inserted literally so a player can never inject
        // formatting, while the configured tag itself is parsed so its colors
        // actually render in the preview.
        Component previewName = Component.text(player.getName())
                .append(ConfigText.parse(service.coloredSuffix(color, suffix)));
        Map<String, Component> formatted = Map.of(
                "item", ConfigText.parse(item.name()),
                "preview", previewName);
        String chat = config.string(
                "preview.chat",
                "&8[&6KeyShop&8] &7Preview: &r%preview%");
        if (!chat.isBlank()) {
            player.sendMessage(ConfigText.parse(chat, Map.of(), formatted));
        }
        String actionbar = config.string(
                "preview.actionbar",
                "&7Preview: &r%preview%");
        if (!actionbar.isBlank()) {
            player.sendActionBar(
                    ConfigText.parse(actionbar, Map.of(), formatted));
        }
    }

    private List<String> lore(KeyShopItem item, boolean unlocked, boolean equipped, boolean buyable) {
        String path;
        if (item.category() == KeyShopCategory.GEAR && item.stillBuyable() && buyable) {
            path = "category-menu.lore.gear";
        } else if (equipped) {
            path = "category-menu.lore.equipped";
        } else if (unlocked) {
            path = "category-menu.lore.unlocked";
        } else if (!item.stillBuyable()) {
            path = "category-menu.lore.unavailable";
        } else if (buyable) {
            path = "category-menu.lore.locked";
        } else {
            path = "category-menu.lore.not-enough";
        }
        List<String> lore = new ArrayList<>(config.stringList(path));
        if (!lore.isEmpty()) {
            appendPreview(lore, item);
            appendEnchantments(lore, item);
            appendExpiryNotice(lore, item);
            return lore;
        }
        lore.addAll(fallbackLore());
        appendPreview(lore, item);
        appendEnchantments(lore, item);
        appendExpiryNotice(lore, item);
        return lore;
    }

    static final String DEFAULT_COST_FORMAT = "%price% keys";
    static final List<String> DEFAULT_FALLBACK_LORE = List.of(
            "&7Cost: &e%price% keys",
            "&7Status: %status%");

    /**
     * The {@code %cost%} value: the free label, or the price in the owner's
     * {@code status.cost-format} (default {@value #DEFAULT_COST_FORMAT}).
     * Shop icons only - never the issued item.
     */
    private String cost(KeyShopItem shopItem) {
        if (shopItem.price() <= 0D) {
            return config.string("status.free-cost", "Free");
        }
        return config.string("status.cost-format", DEFAULT_COST_FORMAT)
                .replace("%price%", format(shopItem.price()));
    }

    /**
     * Lore for a shop icon whose state-specific lore list is empty or absent.
     * Shop presentation only: issued-item lore is part of the signed
     * provenance fingerprint and is never built from this.
     */
    private List<String> fallbackLore() {
        List<String> configured = config.stringList("category-menu.lore.fallback");
        return configured.isEmpty() ? DEFAULT_FALLBACK_LORE : configured;
    }

    private void appendPreview(List<String> lore, KeyShopItem item) {
        if (item.category() == KeyShopCategory.GEAR || !config.bool("preview.enabled", true)) {
            return;
        }
        String line = config.string("preview.lore-line", "&bRight-click to preview.");
        if (!line.isBlank()) {
            lore.add(line);
        }
    }

    /**
     * Tells the player a product is timed before they pay for it.
     *
     * <p>Added to the shop icon and the confirmation screen only, never to
     * {@code item-lore}. The issued item's lore is hashed into the provenance
     * template fingerprint, so writing this into the real item would change
     * that fingerprint and make every mythic tool already in a player's hands
     * fail {@code verifyCurrent} - permanently unsellable and unlistable. Same
     * reason the live countdown is packet-only.
     *
     * <p>Last line of the icon, so it sits directly under the flavour text and
     * immediately above the purchase prompt. The shipped gear says "ɴᴇᴠᴇʀ
     * ᴅᴜʟʟꜱ", which reads as a promise of permanence on its own; this is the
     * line that corrects it.
     */
    private void appendExpiryNotice(List<String> lore, KeyShopItem item) {
        if (!config.bool("timed-gear.shop-notice.enabled", true)) {
            return;
        }
        if (item.expiresAfterHours() > 0) {
            String line = config.string(
                    "timed-gear.shop-notice.format",
                    "&c⚠ Expires %hours% hours after purchase");
            if (!line.isBlank()) {
                lore.add(line.replace(
                        "%hours%", String.valueOf(item.expiresAfterHours())));
            }
        }
        // A product may carry both limits, in which case both are disclosed:
        // whichever runs out first ends it, and hiding either one would make
        // the other look like the only thing that can.
        if (item.expiresAfterBlocks() > 0) {
            String line = config.string(
                    "timed-gear.shop-notice.block-format",
                    "&c⚠ Breaks after %blocks% blocks mined");
            if (!line.isBlank()) {
                lore.add(line.replace(
                        "%blocks%", String.valueOf(item.expiresAfterBlocks())));
            }
        }
    }

    private void appendEnchantments(List<String> lore, KeyShopItem item) {
        if (item.category() != KeyShopCategory.GEAR) {
            return;
        }
        /*
         * Gear that hides its enchantments describes itself instead, in the
         * shop as well as in hand. Showing the level list here and the custom
         * wording on the issued item would advertise one thing and deliver
         * another.
         */
        if (item.hideEnchantments()) {
            if (!item.itemLore().isEmpty()) {
                lore.add("");
                lore.addAll(item.itemLore());
            }
            return;
        }
        if (item.enchantments().isEmpty()) {
            return;
        }
        lore.add("");
        String header = config.string("category-menu.enchantments.header", "");
        if (!header.isBlank()) {
            lore.add(header);
        }
        for (Map.Entry<String, Integer> entry : item.enchantments().entrySet()) {
            lore.add(config.string("category-menu.enchantments.line", "&7- &f%enchantment% %level%")
                    .replace("%enchantment%", enchantmentName(entry.getKey()))
                    .replace("%level%", roman(entry.getValue())));
        }
    }

    private String enchantmentName(String raw) {
        return EnchantmentResolver.displayName(raw);
    }

    private String roman(int value) {
        return switch (value) {
            case 1 -> "I";
            case 2 -> "II";
            case 3 -> "III";
            case 4 -> "IV";
            case 5 -> "V";
            default -> String.valueOf(value);
        };
    }

    private boolean requiresConfirmation(Player player, KeyShopItem item, Screen screen) {
        if (!config.bool("confirm.enabled", true) || screen == Screen.CONFIRM) {
            return false;
        }
        if (!item.stillBuyable() || service.balance(player) < item.price()) {
            return false;
        }
        return item.category() == KeyShopCategory.GEAR || !service.hasUnlock(player, item);
    }

    private void openConfirm(Player player, KeyShopHolder previous, KeyShopItem shopItem) {
        KeyShopHolder holder = new KeyShopHolder(Screen.CONFIRM, previous.origin(), previous.screen(), shopItem.category(), shopItem.id());
        Inventory inventory = Bukkit.createInventory(holder, size("confirm.size", 27), Text.legacy(config.string("confirm.title", "&8Confirm Purchase")));
        holder.setInventory(inventory);
        fill(inventory, "confirm.filler");
        inventory.setItem(config.integer("confirm.item-slot", 13), shopItem(player, shopItem));
        inventory.setItem(config.integer("confirm.confirm-slot", 11), item(
                config.material("confirm.confirm-item.material", Material.LIME_CONCRETE),
                config.string("confirm.confirm-item.name", "&aConfirm"),
                config.stringList("confirm.confirm-item.lore"),
                Map.of("item", shopItem.name(), "cost", cost(shopItem), "balance", balance(player), "amount", String.valueOf(shopItem.amount())),
                false));
        inventory.setItem(config.integer("confirm.cancel-slot", 15), item(
                config.material("confirm.cancel-item.material", Material.RED_CONCRETE),
                config.string("confirm.cancel-item.name", "&cCancel"),
                config.stringList("confirm.cancel-item.lore"),
                Map.of("item", shopItem.name(), "cost", cost(shopItem), "balance", balance(player), "amount", String.valueOf(shopItem.amount())),
                false));
        player.openInventory(inventory);
    }

    private void handleConfirmClick(Player player, KeyShopHolder holder, int slot, ClickType click) {
        /*
         * Only a plain left or right click spends Keys. A double-click arrives
         * as LEFT followed by DOUBLE_CLICK in the same moment, and shift,
         * number-key and drop clicks are not a deliberate "yes". Bedrock taps
         * reach the server as LEFT through Geyser, so they still confirm.
         */
        if (click != ClickType.LEFT && click != ClickType.RIGHT) {
            return;
        }
        if (holder.purchaseConsumed()) {
            // The screen is replaced a tick after a purchase; a second click
            // landing before that must not buy the product again.
            return;
        }
        KeyShopItem item = findItem(holder.category(), holder.itemId());
        if (item == null) {
            play(player, "sounds.failed");
            reopenPrevious(player, holder);
            return;
        }
        if (slot == config.integer("confirm.confirm-slot", 11)) {
            holder.consumePurchase();
            completePurchase(player, holder, item);
            return;
        }
        if (slot == config.integer("confirm.cancel-slot", 15)) {
            play(player, "sounds.click");
            reopenPrevious(player, holder);
        }
    }

    private KeyShopItem findItem(KeyShopCategory category, String id) {
        if (category == null || id == null || id.isBlank()) {
            return null;
        }
        return items(category).stream()
                .filter(item -> item.id().equalsIgnoreCase(id))
                .findFirst()
                .orElse(null);
    }

    private void reopenPrevious(Player player, KeyShopHolder holder) {
        if (holder.previousScreen() == Screen.FEATURED) {
            openFeatured(player, holder.origin());
            return;
        }
        if (holder.category() != null) {
            openCategory(player, holder.category(), holder.origin());
            return;
        }
        openMain(player, holder.origin());
    }

    private Screen screenFor(KeyShopCategory category) {
        return switch (category) {
            case COLOR -> Screen.COLORS;
            case SUFFIX -> Screen.SUFFIXES;
            case GEAR -> Screen.GEAR;
        };
    }

    private String titlePath(KeyShopCategory category) {
        return switch (category) {
            case COLOR -> "category-menu.colors-title";
            case SUFFIX -> "category-menu.suffixes-title";
            case GEAR -> "category-menu.gear-title";
        };
    }

    private ItemStack balanceItem(Player player) {
        return item(
                config.material("balance-item.material", Material.TRIPWIRE_HOOK),
                config.string("balance-item.name", "&6Your Keys"),
                config.stringList("balance-item.lore"),
                Map.of("balance", balance(player), "currency", config.currency()),
                false);
    }

    private ItemStack backItem() {
        return item(
                config.material("back-item.material", Material.ARROW),
                config.string("back-item.name", "&eBack"),
                config.stringList("back-item.lore"),
                Map.of(),
                false);
    }

    private void fill(Inventory inventory, String path) {
        if (!config.bool(path + ".enabled", true)) {
            return;
        }
        ItemStack filler = item(config.material(path + ".material", Material.GRAY_STAINED_GLASS_PANE), config.string(path + ".name", " "), List.of(), Map.of(), false);
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            inventory.setItem(slot, filler);
        }
    }

    private ItemStack item(Material material, String name, List<String> lore, Map<String, String> replacements, boolean glow) {
        return item(material, name, lore, replacements, Map.of(), glow);
    }

    /**
     * Values in {@code formatted} are owner-configured text such as the status
     * line or a tag value, so they are parsed before insertion and keep their
     * colors. Everything left in {@code replacements} is inserted literally.
     * The legacy presentation path already replaced into the line before
     * parsing it, so it renders those colors without any of this and is left
     * untouched.
     */
    private ItemStack item(
            Material material,
            String name,
            List<String> lore,
            Map<String, String> replacements,
            Map<String, Component> formatted,
            boolean glow
    ) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        Map<String, String> literals = literalsExcluding(replacements, formatted);
        meta.displayName(ConfigText.item(
                name == null ? "" : name, literals, formatted));
        meta.lore(config.canonicalPresentation()
                ? ConfiguredLore.renderItems(lore, literals, formatted)
                : lore.stream()
                        .map(line -> replace(line, replacements))
                        .filter(line -> !line.isBlank())
                        .map(Text::legacy)
                        .toList());
        if (glow) {
            meta.addEnchant(Enchantment.UNBREAKING, 1, true);
            meta.addItemFlags(ItemFlag.HIDE_ENCHANTS);
        }
        stack.setItemMeta(meta);
        return stack;
    }

    /**
     * The placeholder values that are themselves owner-configured text rather
     * than plain data. These carry color codes from keyshop.yml, so they must be
     * parsed instead of inserted literally. Numeric values such as price,
     * balance, missing and amount stay literal.
     */
    private static final List<String> OWNER_FORMATTED_PLACEHOLDERS =
            List.of("status", "cost", "value");

    private Map<String, Component> ownerFormattedValues(
            Map<String, String> replacements) {
        Map<String, Component> formatted = new LinkedHashMap<>();
        for (String key : OWNER_FORMATTED_PLACEHOLDERS) {
            String value = replacements.get(key);
            if (value != null && !value.isEmpty()) {
                formatted.put(key, ConfigText.parse(value));
            }
        }
        return formatted;
    }

    private static Map<String, String> literalsExcluding(
            Map<String, String> replacements,
            Map<String, Component> formatted) {
        if (formatted.isEmpty()) {
            return replacements;
        }
        Map<String, String> literals = new LinkedHashMap<>(replacements);
        literals.keySet().removeAll(formatted.keySet());
        return literals;
    }

    private int size(String path, int fallback) {
        int size = config.integer(path, fallback);
        return Math.max(9, Math.min(54, ((size + 8) / 9) * 9));
    }

    private String balance(Player player) {
        return format(service.balance(player));
    }

    private String format(double value) {
        if (Math.floor(value) == value) {
            return String.valueOf((long) value);
        }
        return String.format(java.util.Locale.US, "%.2f", value);
    }

    private String replace(String input, Map<String, String> replacements) {
        String output = input == null ? "" : input;
        for (Map.Entry<String, String> entry : replacements.entrySet()) {
            output = output.replace("%" + entry.getKey() + "%", entry.getValue());
        }
        return output;
    }

    private void play(Player player, String path) {
        plugin.play(player, path);
    }
}
