package com.shotzok.economy.shop;

import com.shotzok.core.PlayerInventoryBarrier;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.StrictYamlConfigLoader;
import com.shotzok.core.message.ConfiguredMessage;
import com.shotzok.core.message.MessageDelivery;
import com.shotzok.core.text.ConfigText;
import com.shotzok.core.ui.EconomyUiNavigation;
import com.shotzok.core.ui.EconomyUiOrigin;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyMetadata;
import com.shotzok.economy.money.MoneyServiceState;
import com.shotzok.economy.money.MoneySystemAccount;
import com.shotzok.economy.money.MoneyTransactionReason;
import com.shotzok.economy.money.MoneyTransactionResult;
import com.shotzok.economy.money.ShotzokMoneyModule;
import com.shotzok.economy.sell.SellValueFormatter;
import com.shotzok.economy.sell.PlayerDataDurabilityVerifier;
import com.shotzok.economy.sell.PlayerDataFileDurabilityVerifier;
import com.shotzok.economy.shop.MoneyShopConfig.Button;
import com.shotzok.economy.shop.MoneyShopConfig.Product;
import com.shotzok.economy.shop.MoneyShopJournal.Purchase;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;

/** Three-row shop hub, commodity catalogue and repeat-purchase screen. */
public final class ShotzokMoneyShopModule implements Listener {
    private final ShotzokCorePlugin plugin;
    private final ShotzokMoneyModule money;
    private final NamespacedKey controlKey;
    private final NamespacedKey receiptKey;
    private final NamespacedKey receiptPhaseKey;
    private final NamespacedKey receiptManifestKey;
    private final Map<UUID, Menu> menus = new HashMap<>();
    private MoneyShopConfig config;
    private MoneyShopPurchases purchases;
    private BukkitTask recoveryTask;
    private PlayerDataDurabilityVerifier verifier;
    private PlayerInventoryBarrier barrier;
    private volatile boolean active;

    public ShotzokMoneyShopModule(ShotzokCorePlugin plugin, ShotzokMoneyModule money) {
        this.plugin = plugin;
        this.money = money;
        controlKey = new NamespacedKey(plugin, "sell_ui_control");
        receiptKey = new NamespacedKey(plugin, "money_shop_delivery");
        receiptPhaseKey = new NamespacedKey(plugin, "money_shop_phase");
        receiptManifestKey = new NamespacedKey(plugin, "money_shop_manifest");
    }

    public void onEnable() {
        try {
            var path = plugin.getDataFolder().toPath().resolve("money-shop.yml");
            if (!Files.exists(path)) plugin.saveResource("money-shop.yml", false);
            config = MoneyShopConfig.read(StrictYamlConfigLoader.load(path).yaml());
            var worlds = plugin.getServer().getWorlds();
            if (worlds.isEmpty() || worlds.getFirst().getEnvironment() != org.bukkit.World.Environment.NORMAL) {
                throw new IOException("Primary playerdata world is unavailable.");
            }
            verifier = new PlayerDataFileDurabilityVerifier(plugin.getServer().getWorldContainer().toPath(),
                    worlds.getFirst().getWorldFolder().toPath().resolve("playerdata"), 1024, plugin.getLogger());
            purchases = new MoneyShopPurchases(new MoneyShopJournal(
                    plugin.getDataFolder().toPath().resolve("data/money-shop")), new PurchasePort(),
                    task -> {
                        if (active && plugin.isEnabled()) {
                            Bukkit.getScheduler().runTask(plugin, task);
                        }
                    });
            active = true;
            barrier = new PlayerInventoryBarrier(purchases::inventoryBlocked);
            Bukkit.getPluginManager().registerEvents(barrier, plugin);
            Bukkit.getPluginManager().registerEvents(this, plugin);
            recoveryTask = Bukkit.getScheduler().runTaskTimer(plugin,
                    () -> Bukkit.getOnlinePlayers().forEach(player -> purchases.resume(player.getUniqueId())), 20L, 100L);
        } catch (IOException | RuntimeException exception) {
            if (verifier != null) verifier.shutdown(1000);
            plugin.getLogger().log(Level.SEVERE, "Money Shop unavailable: config or purchase journal failed validation.", exception);
        }
    }

    public void onDisable() {
        active = false;
        if (purchases != null) purchases.close();
        if (recoveryTask != null) recoveryTask.cancel();
        if (verifier != null) {
            var result = verifier.shutdown(1000);
            if (!result.clean()) plugin.getLogger().warning("Money Shop playerdata verification did not drain; pending journals retained.");
        }
        if (barrier != null) HandlerList.unregisterAll(barrier);
        closeMenus();
        HandlerList.unregisterAll(this);
    }

    public boolean onCommand(CommandSender sender, String command, String[] args) {
        if (sender instanceof Player player && (plugin.hasBankInventoryTransfer(player.getUniqueId())
                || purchases != null && purchases.inventoryBlocked(player.getUniqueId()))) {
            message(player, "busy", Map.of());
            return true;
        }
        if (config == null) {
            // Invalid owner config: use the shipped feedback only, never restore owner data.
            try (var resource = plugin.getResource("money-shop.yml")) {
                if (resource != null) {
                    var defaults = StrictYamlConfigLoader.parse("money-shop.yml defaults",
                            new String(resource.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).yaml();
                    send(sender, com.shotzok.core.message.ConfiguredMessageAdapter.read(
                            defaults, "messages.unavailable", MessageDelivery.ACTION_BAR), Map.of());
                }
            } catch (IOException ignored) { }
            return true;
        }
        if (args.length == 1 && args[0].equalsIgnoreCase("reload") && command.equals("moneyshop")) {
            if (!sender.hasPermission(config.reloadPermission())) {
                message(sender, "no-permission", Map.of());
                return true;
            }
            try {
                if (!active) throw new IOException("Journal startup failed; fix and restart.");
                MoneyShopConfig candidate = MoneyShopConfig.read(StrictYamlConfigLoader.load(
                        plugin.getDataFolder().toPath().resolve("money-shop.yml")).yaml());
                closeMenus();
                config = candidate;
                message(sender, "reloaded", Map.of());
            } catch (IOException | RuntimeException exception) {
                plugin.getLogger().log(Level.WARNING, "Money Shop reload rejected; previous config retained.", exception);
                message(sender, "reload-failed", Map.of());
            }
            return true;
        }
        if (!(sender instanceof Player player)) {
            message(sender, "player-only", Map.of());
        } else if (args.length != 0) {
            message(player, "usage", Map.of());
        } else if (!active) {
            message(player, "unavailable", Map.of());
        } else if (command.equals("shop")) {
            open(player, Screen.HUB, null, EconomyUiOrigin.DIRECT);
            sound(player, "open");
        } else if (canShop(player)) {
            open(player, Screen.CATALOGUE, null, EconomyUiOrigin.DIRECT);
            sound(player, "open");
        }
        return true;
    }

    public List<String> onTabComplete(CommandSender sender, String[] args) {
        return config != null && args.length == 1 && sender.hasPermission(config.reloadPermission())
                && "reload".startsWith(args[0].toLowerCase(java.util.Locale.ROOT)) ? List.of("reload") : List.of();
    }

    private boolean canShop(Player player) {
        if (!active || !config.enabled() || money.service().map(service -> service.state() != MoneyServiceState.READY).orElse(true)) {
            message(player, "unavailable", Map.of());
            return false;
        }
        if (!player.hasPermission(config.permission())) {
            message(player, "no-permission", Map.of());
            return false;
        }
        return true;
    }

    private void open(Player player, Screen screen, Product product, EconomyUiOrigin origin) {
        Menu menu = new Menu(player.getUniqueId(), screen, product, origin);
        String title = switch (screen) {
            case HUB -> config.hubTitle();
            case CATALOGUE -> config.catalogueTitle();
            case PURCHASE -> config.purchaseTitle();
        };
        menu.inventory = Bukkit.createInventory(menu, MoneyShopConfig.SIZE, ConfigText.parse(title));
        render(menu);
        if (player.openInventory(menu.inventory) != null) menus.put(player.getUniqueId(), menu);
    }

    private void render(Menu menu) {
        menu.inventory.clear();
        if (menu.screen == Screen.HUB) {
            set(menu, config.keyShop(), Map.of());
            set(menu, config.moneyShop(), Map.of());
        } else if (menu.screen == Screen.CATALOGUE) {
            for (Product product : config.products()) menu.inventory.setItem(product.slot(), productIcon(product, 1));
            if (menu.origin == EconomyUiOrigin.SHOP_HUB) set(menu, config.back(), Map.of());
        } else {
            menu.inventory.setItem(config.productSlot(), productIcon(menu.product, menu.quantity));
            set(menu, config.cancel(), Map.of());
            set(menu, config.buy(), Map.of("%total%", total(menu.product, menu.quantity), "%quantity%", "" + menu.quantity));
            for (var step : config.steps()) {
                if (ShopQuantity.canAdjust(menu.product.material().name(), menu.quantity, step.amount())) {
                    menu.inventory.setItem(step.plusSlot(), button(config.increase(), Map.of("%amount%", "" + step.amount())));
                }
                if (ShopQuantity.canAdjust(menu.product.material().name(), menu.quantity, -step.amount())) {
                    menu.inventory.setItem(step.minusSlot(), button(config.decrease(), Map.of("%amount%", "" + step.amount())));
                }
            }
        }
    }

    private ItemStack productIcon(Product product, int quantity) {
        ItemStack item = new ItemStack(product.material(), ShopQuantity.requirePurchase(product.material().name(), quantity));
        ItemMeta meta = item.getItemMeta();
        meta.customName(ConfigText.item(product.name(), Map.of()));
        meta.lore(config.priceLore().isEmpty() ? List.of() : List.of(ConfigText.item(config.priceLore(),
                Map.of("%price%", format(product.unitPrice())))));
        markControl(meta);
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack button(Button button, Map<String, String> tokens) {
        ItemStack item = new ItemStack(button.material());
        ItemMeta meta = item.getItemMeta();
        meta.customName(ConfigText.item(button.name(), tokens));
        meta.lore(button.lore().stream().filter(line -> !line.isEmpty()).map(line -> ConfigText.item(line, tokens)).toList());
        markControl(meta);
        item.setItemMeta(meta);
        return item;
    }

    private void markControl(ItemMeta meta) {
        meta.getPersistentDataContainer().set(controlKey, PersistentDataType.BYTE, (byte) 1);
    }

    private void set(Menu menu, Button button, Map<String, String> tokens) {
        menu.inventory.setItem(button.slot(), button(button, tokens));
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void click(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder(false) instanceof Menu menu)) return;
        event.setCancelled(true); // Includes shift, hotbar number keys, double-click and offhand swaps.
        if (!active || !(event.getWhoClicked() instanceof Player player) || !menu.owner.equals(player.getUniqueId())
                || purchases.inventoryBlocked(player.getUniqueId())
                || plugin.hasBankInventoryTransfer(player.getUniqueId())
                || menus.get(player.getUniqueId()) != menu || event.getRawSlot() < 0
                || event.getRawSlot() >= MoneyShopConfig.SIZE || !event.isLeftClick() || event.isShiftClick()) return;
        int slot = event.getRawSlot();
        if (menu.screen == Screen.HUB) {
            if (slot == config.keyShop().slot()) {
                plugin.openKeyShopFromShop(player);
            } else if (slot == config.moneyShop().slot() && canShop(player)) {
                open(player, Screen.CATALOGUE, null, EconomyUiOrigin.SHOP_HUB);
                sound(player, "navigate");
            }
            return;
        }
        if (!canShop(player)) return;
        if (menu.screen == Screen.CATALOGUE) {
            if (slot == config.back().slot() && menu.origin == EconomyUiOrigin.SHOP_HUB) {
                open(player, Screen.HUB, null, EconomyUiOrigin.DIRECT);
                sound(player, "navigate");
                return;
            }
            config.products().stream().filter(product -> product.slot() == slot).findFirst().ifPresent(product -> {
                open(player, Screen.PURCHASE, product, menu.origin);
                sound(player, "navigate");
            });
            return;
        }
        if (slot == config.cancel().slot()) {
            open(player, Screen.CATALOGUE, null, menu.origin);
            sound(player, "navigate");
        } else if (slot == config.buy().slot()) {
            purchases.buy(player.getUniqueId(), menu.product.material().name(), menu.quantity, menu.product.unitPrice());
        } else {
            for (var step : config.steps()) {
                int delta = slot == step.plusSlot() ? step.amount() : slot == step.minusSlot() ? -step.amount() : 0;
                if (ShopQuantity.canAdjust(menu.product.material().name(), menu.quantity, delta)) {
                    menu.quantity = ShopQuantity.adjust(menu.product.material().name(), menu.quantity, delta);
                    render(menu);
                    sound(player, "adjust");
                    break;
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void drag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder(false) instanceof Menu) event.setCancelled(true);
    }

    @EventHandler
    public void close(InventoryCloseEvent event) {
        if (!(event.getInventory().getHolder(false) instanceof Menu menu) || !menus.remove(menu.owner, menu)) return;
        if (menu.origin != EconomyUiOrigin.SHOP_HUB || !(event.getPlayer() instanceof Player player)) return;
        MoneyShopConfig closedConfig = config;
        EconomyUiNavigation.returnAfterPlayerClose(plugin, event,
                () -> active && config == closedConfig && !menus.containsKey(menu.owner),
                () -> !purchases.inventoryBlocked(menu.owner) && !plugin.hasBankInventoryTransfer(menu.owner),
                () -> onCommand(player, "shop", new String[0]));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void quit(org.bukkit.event.player.PlayerQuitEvent event) {
        if (purchases != null) purchases.playerLeft(event.getPlayer().getUniqueId());
    }

    private void closeMenus() {
        for (Menu menu : new ArrayList<>(menus.values())) {
            Player player = Bukkit.getPlayer(menu.owner);
            if (player != null && player.getOpenInventory().getTopInventory() == menu.inventory) player.closeInventory();
        }
        menus.clear();
    }

    private String format(MoneyAmount amount) { return SellValueFormatter.exact(amount, config.currencySymbol()); }

    private String total(Product product, int quantity) {
        return format(MoneyAmount.ofCents(Math.multiplyExact(product.unitPrice().cents(),
                ShopQuantity.requirePurchase(product.material().name(), quantity))));
    }

    private void message(CommandSender sender, String key, Map<String, String> tokens) {
        if (config != null) send(sender, config.messages().get(key), tokens);
    }

    private static void send(CommandSender sender, ConfiguredMessage message, Map<String, String> tokens) {
        if (message == null || !message.sendsPacket()) return;
        if (sender instanceof Player player && message.delivery() == MessageDelivery.ACTION_BAR) player.sendActionBar(message.render(tokens));
        else sender.sendMessage(message.render(tokens));
    }

    private void sound(Player player, String key) { config.sounds().get(key).play(player); }

    public boolean inventoryBlocked(UUID playerId) {
        return purchases != null && purchases.inventoryBlocked(playerId);
    }

    /** Only this player's current, tracked purchase view may remain open during cash removal. */
    public boolean isPurchaseView(UUID playerId) {
        Menu menu = menus.get(playerId);
        Player player = Bukkit.getPlayer(playerId);
        return active && menu != null && menu.screen == Screen.PURCHASE && menu.owner.equals(playerId)
                && player != null && player.isOnline()
                && player.getOpenInventory().getTopInventory() == menu.inventory;
    }

    private final class PurchasePort implements MoneyShopPurchases.Port {
        @Override public boolean online(UUID id) {
            Player player = Bukkit.getPlayer(id);
            if (player == null || !player.isOnline() || player.isDead()) return false;
            if (plugin.hasEventInventory(id) || plugin.hasAuctionInventoryTransfer(id)
                    || plugin.hasSellInventoryTransfer(id) || plugin.hasBankInventoryTransfer(id)) return false;
            Inventory top = player.getOpenInventory().getTopInventory();
            // Do not interfere with other modules' escrow/restore windows or a world container transfer.
            return top.getType() == InventoryType.CRAFTING || top.getHolder(false) instanceof Menu;
        }

        private Player player(UUID id) {
            Player player = Bukkit.getPlayer(id);
            if (player == null) throw new IllegalStateException("Player disconnected.");
            return player;
        }

        private Material material(Purchase purchase) {
            Material material = Material.getMaterial(purchase.material());
            if (material == null || !material.isItem() || material.isAir()) throw new IllegalStateException("Unavailable purchased material.");
            return material;
        }

        @Override public boolean fits(Purchase purchase) {
            var inventory = player(purchase.player()).getInventory();
            return MoneyShopInventory.plan(inventory.getStorageContents(), material(purchase), purchase.quantity(), inventory.getMaxStackSize()).isPresent();
        }

        @Override public String inventoryHash(UUID id) {
            return HexFormat.of().formatHex(MoneyShopJournal.digest(ItemStack.serializeItemsAsBytes(
                    player(id).getInventory().getStorageContents())));
        }

        @Override public boolean hasReceipt(Purchase purchase) {
            var data = player(purchase.player()).getPersistentDataContainer();
            return purchase.operation().toString().equals(data.get(receiptKey, PersistentDataType.STRING))
                    && "MONEY_SHOP_DELIVERED".equals(data.get(receiptPhaseKey, PersistentDataType.STRING))
                    && java.util.Arrays.equals(manifest(purchase), data.get(receiptManifestKey, PersistentDataType.BYTE_ARRAY));
        }

        @Override public void deliverAndSave(Purchase purchase) {
            Player player = player(purchase.player());
            var inventory = player.getInventory();
            ItemStack[] result = MoneyShopInventory.plan(inventory.getStorageContents(), material(purchase),
                    purchase.quantity(), inventory.getMaxStackSize()).orElseThrow();
            inventory.setStorageContents(result);
            player.getPersistentDataContainer().set(receiptKey, PersistentDataType.STRING, purchase.operation().toString());
            player.getPersistentDataContainer().set(receiptPhaseKey, PersistentDataType.STRING, "MONEY_SHOP_DELIVERED");
            player.getPersistentDataContainer().set(receiptManifestKey, PersistentDataType.BYTE_ARRAY, manifest(purchase));
            player.saveData();
        }

        @Override public void savePlayer(UUID player) { player(player).saveData(); }

        private byte[] manifest(Purchase purchase) {
            try {
                return MoneyShopJournal.digest(MoneyShopJournal.encode(purchase));
            } catch (IOException exception) {
                throw new IllegalStateException("Cannot encode purchase proof.", exception);
            }
        }

        @Override public CompletableFuture<Boolean> verifyDelivery(Purchase purchase) {
            return verifier.verify(purchase.player(), new PlayerDataDurabilityVerifier.Marker(
                    purchase.operation(), "MONEY_SHOP_DELIVERED", manifest(purchase),
                    receiptKey.toString(), receiptPhaseKey.toString(), receiptManifestKey.toString()))
                    .thenApply(PlayerDataDurabilityVerifier.Result::verified);
        }

        @Override public CompletableFuture<MoneyTransactionResult> debit(Purchase purchase) {
            var service = money.service().orElse(null);
            if (service == null || service.state() != MoneyServiceState.READY) {
                return CompletableFuture.completedFuture(new MoneyTransactionResult(purchase.operation(),
                        com.shotzok.economy.money.MoneyTransactionStatus.STORAGE_UNAVAILABLE, null,
                        java.time.Instant.now(), "MONEY_NOT_READY"));
            }
            return plugin.prepareCashCheckout(new com.shotzok.economy.bank.CashCheckout(purchase.operation(), purchase.player(),
                    com.shotzok.economy.bank.CashCheckout.Kind.SHOP, purchase.total().cents(), purchase.material(), purchase.quantity(), null, 0))
                    .thenCompose(funded -> funded ? service.debit(purchase.operation(), purchase.player(), MoneySystemAccount.MONEY_SHOP_SINK,
                    purchase.total(), MoneyTransactionReason.MONEY_SHOP_PURCHASE,
                    MoneyMetadata.of(Map.of("module", "money-shop", "material", purchase.material(), "quantity", "" + purchase.quantity())))
                    : CompletableFuture.completedFuture(new MoneyTransactionResult(purchase.operation(),
                            com.shotzok.economy.money.MoneyTransactionStatus.INSUFFICIENT_FUNDS, null, java.time.Instant.now(), "CASH_UNAVAILABLE")));
        }

        @Override public void feedback(UUID id, String key, Purchase purchase) {
            if (key.equals("success")) plugin.refreshMoneyPresentation(id);
            Player player = Bukkit.getPlayer(id);
            if (player == null) return;
            Map<String, String> tokens = purchase == null ? Map.of() : Map.of("%quantity%", "" + purchase.quantity(),
                    "%item%", purchase.material().toLowerCase(java.util.Locale.ROOT).replace('_', ' '), "%total%", format(purchase.total()));
            try {
                message(player, key, tokens);
                if (key.equals("success")) sound(player, "success");
                else if (!key.equals("busy")) sound(player, "failure");
            } catch (RuntimeException exception) {
                // Feedback cannot change the outcome of an already durable purchase.
                plugin.getLogger().log(Level.WARNING, "Money Shop feedback failed.", exception);
            }
        }

        @Override public void failure(UUID player, Exception failure) {
            plugin.getLogger().log(Level.SEVERE, "Money Shop purchase held for " + player + "; preserve data/money-shop and Money ledger for reconciliation.", failure);
        }
    }

    private enum Screen { HUB, CATALOGUE, PURCHASE }

    private static final class Menu implements InventoryHolder {
        private final UUID owner;
        private final Screen screen;
        private final Product product;
        private final EconomyUiOrigin origin;
        private int quantity = ShopQuantity.MIN;
        private Inventory inventory;

        private Menu(UUID owner, Screen screen, Product product, EconomyUiOrigin origin) {
            this.owner = owner;
            this.screen = screen;
            this.product = product;
            this.origin = origin;
        }

        @Override public Inventory getInventory() { return inventory; }
    }
}
