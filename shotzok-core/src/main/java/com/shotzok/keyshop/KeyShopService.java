package com.shotzok.keyshop;

import com.shotzok.keyshop.provenance.KeyShopProvenanceService;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.model.user.User;
import net.luckperms.api.node.Node;
import net.luckperms.api.node.NodeEqualityPredicate;
import net.luckperms.api.node.types.MetaNode;
import net.luckperms.api.node.types.PermissionNode;
import net.luckperms.api.node.types.PrefixNode;
import net.luckperms.api.node.types.SuffixNode;
import org.bukkit.entity.Player;
import org.bukkit.enchantments.Enchantment;
import net.kyori.adventure.text.Component;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.Bukkit;

public final class KeyShopService {
    private static final String EXCELLENT_ECONOMY_API = "su.nightexpress.excellenteconomy.api.ExcellentEconomyAPI";
    private static final int MAXIMUM_KEYSHOP_TEMPLATE_BYTES = 1_048_576;

    private final JavaPlugin plugin;
    private final KeyShopProvenanceService provenance;
    private final BiFunction<org.bukkit.Material, Integer, ItemStack>
            vanillaStackFactory;
    private KeyShopConfig config;

    public KeyShopService(
            JavaPlugin plugin,
            KeyShopConfig config,
            KeyShopProvenanceService provenance
    ) {
        this(plugin, config, provenance, ItemStack::new);
    }

    KeyShopService(
            JavaPlugin plugin,
            KeyShopConfig config,
            KeyShopProvenanceService provenance,
            BiFunction<org.bukkit.Material, Integer, ItemStack>
                    vanillaStackFactory
    ) {
        this.plugin = plugin;
        this.provenance = provenance;
        this.vanillaStackFactory = Objects.requireNonNull(
                vanillaStackFactory, "vanillaStackFactory");
        setConfig(config);
    }

    public void setConfig(KeyShopConfig config) {
        this.config = config;
        refreshCurrentProvenanceTemplates();
    }

    public boolean economyReady() {
        return economy().filter(api -> api.hasCurrency(config.currency())).isPresent();
    }

    public double balance(Player player) {
        return economy()
                .filter(api -> api.hasCurrency(config.currency()))
                .map(api -> api.balance(player, config.currency()))
                .orElse(0D);
    }

    public boolean deposit(Player player, double amount) {
        if (amount <= 0D) {
            return false;
        }
        return economy()
                .filter(api -> api.hasCurrency(config.currency()))
                .map(api -> api.deposit(player, config.currency(), amount))
                .orElse(false);
    }

    /**
     * Deposits Keys to an account asynchronously.
     *
     * <p>The result is three-valued on purpose. {@link KeyDepositResult#REJECTED}
     * means nothing was committed; {@link KeyDepositResult#UNKNOWN} means the
     * provider may have committed (its future failed or timed out, or its
     * result could not be read), so a caller must never pay it again
     * automatically. The returned future itself never completes exceptionally.
     */
    public CompletableFuture<KeyDepositResult> deposit(UUID account, double amount) {
        if (account == null || amount <= 0D) {
            return CompletableFuture.completedFuture(KeyDepositResult.REJECTED);
        }
        return economy()
                .filter(api -> api.hasCurrency(config.currency()))
                .map(api -> api.deposit(account, config.currency(), amount))
                .orElseGet(() -> CompletableFuture.completedFuture(KeyDepositResult.REJECTED));
    }

    public boolean withdraw(Player player, double amount) {
        if (amount < 0D) {
            return false;
        }
        if (amount == 0D) {
            return true;
        }
        return economy()
                .filter(api -> api.hasCurrency(config.currency()))
                .filter(api -> api.balance(player, config.currency()) >= amount)
                .map(api -> api.withdraw(player, config.currency(), amount))
                .orElse(false);
    }

    public PurchaseResult buyOrEquip(Player player, KeyShopItem item) {
        if (item.category() == KeyShopCategory.GEAR) {
            return buyGear(player, item);
        }
        if (isEquipped(player, item)) {
            return reset(player, item.category()) ? PurchaseResult.UNEQUIPPED : PurchaseResult.LUCKPERMS_UNAVAILABLE;
        }
        boolean alreadyUnlocked = hasUnlock(player, item);
        Optional<EconomyBridge> api = Optional.empty();
        boolean charged = false;
        if (!alreadyUnlocked) {
            if (!item.stillBuyable()) {
                return PurchaseResult.UNAVAILABLE;
            }
            if (luckPermsUser(player).isEmpty()) {
                return PurchaseResult.LUCKPERMS_UNAVAILABLE;
            }
            if (item.price() > 0D) {
                api = economy();
                if (api.isEmpty() || !api.get().hasCurrency(config.currency())) {
                    return PurchaseResult.ECONOMY_UNAVAILABLE;
                }
                double balance = api.get().balance(player, config.currency());
                if (balance < item.price()) {
                    return PurchaseResult.NOT_ENOUGH;
                }
                if (!api.get().withdraw(player, config.currency(), item.price())) {
                    return PurchaseResult.NOT_ENOUGH;
                }
                charged = true;
            }
            if (!grantUnlockInternal(player, item)) {
                refund(player, api, item.price(), charged);
                return PurchaseResult.LUCKPERMS_UNAVAILABLE;
            }
        }
        if (!equip(player, item)) {
            if (!alreadyUnlocked) {
                revokeUnlock(player, item);
                refund(player, api, item.price(), charged);
            }
            return PurchaseResult.LUCKPERMS_UNAVAILABLE;
        }
        return PurchaseResult.EQUIPPED;
    }

    private void refund(Player player, Optional<EconomyBridge> api, double amount, boolean charged) {
        if (!charged || amount <= 0D) return;
        if (api.isEmpty() || !api.get().deposit(player, config.currency(), amount)) {
            plugin.getLogger().severe("Could not refund " + amount + " " + config.currency()
                    + " to " + player.getName() + " after a failed cosmetic purchase.");
        }
    }

    public boolean hasUnlock(Player player, KeyShopItem item) {
        if (item.category() == KeyShopCategory.GEAR) {
            return false;
        }
        User user = luckPermsUser(player).orElse(null);
        if (user == null) {
            return player.hasPermission(item.permission());
        }
        PermissionNode node = PermissionNode.builder(item.permission()).value(true).build();
        return user.data().contains(node, NodeEqualityPredicate.IGNORE_EXPIRY_TIME).asBoolean();
    }

    public boolean isEquipped(Player player, KeyShopItem item) {
        if (item.category() == KeyShopCategory.GEAR) {
            return false;
        }
        User user = luckPermsUser(player).orElse(null);
        if (user == null) {
            return false;
        }
        if (item.category() == KeyShopCategory.COLOR) {
            migrateLegacyColorPrefix(user);
            return activeNameColorValue(user).equals(item.value());
        }
        return user.data().toCollection().stream()
                .filter(SuffixNode.class::isInstance)
                .map(SuffixNode.class::cast)
                .anyMatch(node -> node.getPriority() == config.metaPriority() && node.getMetaValue().equals(item.value()));
    }

    public String activeNameColor(Player player) {
        return activeTagColor(player);
    }

    public String activeTagColor(Player player) {
        User user = luckPermsUser(player).orElse(null);
        if (user == null) {
            return "";
        }
        migrateLegacyColorPrefix(user);
        return activeNameColorValue(user);
    }

    public String activeSuffix(Player player) {
        User user = luckPermsUser(player).orElse(null);
        if (user == null) {
            return "";
        }
        return user.data().toCollection().stream()
                .filter(SuffixNode.class::isInstance)
                .map(SuffixNode.class::cast)
                .filter(node -> node.getPriority() == config.metaPriority())
                .map(SuffixNode::getMetaValue)
                .findFirst()
                .orElse("");
    }

    public String coloredSuffix(Player player) {
        return coloredSuffix(activeTagColor(player), activeSuffix(player));
    }

    public String coloredSuffix(String color, String suffix) {
        return KeyShopSuffixFormatter.colorize(color, suffix);
    }

    public boolean reset(Player player, KeyShopCategory category) {
        User user = luckPermsUser(player).orElse(null);
        if (user == null) {
            return false;
        }
        clearActive(user, category);
        save(user);
        return true;
    }

    public boolean grantUnlock(Player player, KeyShopItem item) {
        if (item.category() == KeyShopCategory.GEAR) {
            return false;
        }
        return grantUnlockInternal(player, item);
    }

    public boolean revokeUnlock(Player player, KeyShopItem item) {
        if (item.category() == KeyShopCategory.GEAR) {
            return false;
        }
        User user = luckPermsUser(player).orElse(null);
        if (user == null) {
            return false;
        }
        user.data().clear(node -> node instanceof PermissionNode permissionNode && permissionNode.getPermission().equalsIgnoreCase(item.permission()));
        if (isEquipped(player, item)) {
            clearActive(user, item.category());
        }
        save(user);
        return true;
    }

    public boolean equipUnlock(Player player, KeyShopItem item) {
        if (item.category() == KeyShopCategory.GEAR || !hasUnlock(player, item)) {
            return false;
        }
        return equip(player, item);
    }

    private boolean grantUnlockInternal(Player player, KeyShopItem item) {
        User user = luckPermsUser(player).orElse(null);
        if (user == null) {
            return false;
        }
        user.data().add(PermissionNode.builder(item.permission()).value(true).build());
        save(user);
        return true;
    }

    private PurchaseResult buyGear(Player player, KeyShopItem item) {
        if (!item.stillBuyable()) {
            return PurchaseResult.UNAVAILABLE;
        }
        if (!item.commands().isEmpty()) {
            plugin.getLogger().warning(
                    "Keyshop gear item '" + item.id() + "' uses external commands and cannot be "
                            + "issued with authenticated provenance. Migrate it to material/amount/enchantments.");
            return PurchaseResult.UNAVAILABLE;
        }
        ItemStack directReward;
        try {
            directReward = gearStack(item);
        } catch (IllegalArgumentException | IllegalStateException exception) {
            plugin.getLogger().warning(
                    "Could not securely issue direct Keyshop gear item '" + item.id() + "'.");
            return PurchaseResult.UNAVAILABLE;
        }
        PlayerInventory inventory = player.getInventory();
        int deliverySlot = KeyShopDeliveryPlanner.deliverySlot(
                inventory.getStorageContents(),
                inventory.getMaxStackSize(),
                directReward);
        if (deliverySlot < 0) {
            return PurchaseResult.INVENTORY_FULL;
        }
        ItemStack slotBefore = cloneOrNull(inventory.getItem(deliverySlot));
        ItemStack delivered = mergedDelivery(slotBefore, directReward);
        Optional<EconomyBridge> api = Optional.empty();
        boolean charged = false;
        if (item.price() > 0D) {
            api = economy();
            if (api.isEmpty() || !api.get().hasCurrency(config.currency())) {
                return PurchaseResult.ECONOMY_UNAVAILABLE;
            }
            double balance = api.get().balance(player, config.currency());
            if (balance < item.price()) {
                return PurchaseResult.NOT_ENOUGH;
            }
            if (!api.get().withdraw(player, config.currency(), item.price())) {
                return PurchaseResult.NOT_ENOUGH;
            }
            charged = true;
        }
        if (!sameStack(inventory.getItem(deliverySlot), slotBefore)) {
            refund(player, api, item.price(), charged);
            plugin.getLogger().warning(
                    "Keyshop gear delivery slot changed before the item could be inserted for "
                            + player.getUniqueId() + "; the purchase was cancelled.");
            return PurchaseResult.DELIVERY_FAILED;
        }
        try {
            inventory.setItem(deliverySlot, delivered);
        } catch (RuntimeException exception) {
            ItemStack observed = inventory.getItem(deliverySlot);
            if (sameStack(observed, delivered)) {
                plugin.getLogger().warning(
                        "Keyshop gear delivery reported an exception after the exact item was "
                                + "already present for " + player.getUniqueId() + ".");
                return PurchaseResult.PURCHASED;
            }
            if (sameStack(observed, slotBefore)) {
                refund(player, api, item.price(), charged);
            } else {
                plugin.getLogger().severe(
                        "Keyshop gear delivery entered an ambiguous inventory state for "
                                + player.getUniqueId()
                                + "; Keys were not automatically refunded to avoid duplication.");
            }
            plugin.getLogger().log(
                    java.util.logging.Level.SEVERE,
                    "Could not insert an authenticated Keyshop gear item into its reserved slot.",
                    exception);
            return PurchaseResult.DELIVERY_FAILED;
        }
        ItemStack observed = inventory.getItem(deliverySlot);
        if (!sameStack(observed, delivered)) {
            if (sameStack(observed, slotBefore)) {
                refund(player, api, item.price(), charged);
                plugin.getLogger().warning(
                        "Keyshop gear delivery left its reserved slot unchanged for "
                                + player.getUniqueId() + "; the Keys charge was refunded.");
            } else {
                plugin.getLogger().severe(
                        "Keyshop gear delivery could not prove the exact item in the reserved slot for "
                                + player.getUniqueId()
                                + "; manual reconciliation is required and no automatic refund was made.");
            }
            return PurchaseResult.DELIVERY_FAILED;
        }
        return PurchaseResult.PURCHASED;
    }

    private static ItemStack mergedDelivery(ItemStack current, ItemStack reward) {
        ItemStack result = current == null || current.getType().isAir()
                ? reward.clone()
                : current.clone();
        if (current != null && !current.getType().isAir()) {
            result.setAmount(Math.addExact(current.getAmount(), reward.getAmount()));
        }
        return result;
    }

    private static ItemStack cloneOrNull(ItemStack stack) {
        return stack == null || stack.getType().isAir() ? null : stack.clone();
    }

    private static boolean sameStack(ItemStack first, ItemStack second) {
        boolean firstEmpty = first == null || first.getType().isAir();
        boolean secondEmpty = second == null || second.getType().isAir();
        if (firstEmpty || secondEmpty) {
            return firstEmpty == secondEmpty;
        }
        return first.getAmount() == second.getAmount() && first.isSimilar(second);
    }

    ItemStack gearStack(KeyShopItem item) {
        if (item.stackWithVanilla()) {
            return vanillaCommodityStack(item);
        }
        if (provenance == null) {
            throw new IllegalStateException("Keyshop provenance is unavailable.");
        }
        ItemStack stack = canonicalGearTemplate(item);
        /*
         * Stamped as an absolute instant rather than a remaining duration, so
         * it keeps counting down while the owner is offline and wherever the
         * item ends up - an ender chest, an auction listing, someone else's
         * inventory.
         */
        long expiresAtMillis = item.expiresAfterHours() <= 0
                ? 0L
                : System.currentTimeMillis()
                        + item.expiresAfterHours() * 3_600_000L;
        provenance.sign(
                stack, item.id(), expiresAtMillis, item.expiresAfterBlocks());
        ItemStack persistentStack = paperSerializationRoundTrip(stack);
        if (!provenance.verifyCurrent(persistentStack)) {
            throw new IllegalStateException(
                    "Paper item serialization did not preserve current provenance.");
        }
        return persistentStack;
    }

    /**
     * Builds the exact ordinary stack players already obtain from Minecraft.
     * The shop name is intentionally not copied: any meta or provenance would
     * make the purchase a different stack and prevent vanilla merging.
     */
    private ItemStack vanillaCommodityStack(KeyShopItem item) {
        if (!KeyShopConfig.stackableMaterial(item.material(), item.amount())
                || !item.enchantments().isEmpty()
                || item.armorTrim().configured()
                || !item.commands().isEmpty()
                || !item.itemLore().isEmpty()
                || item.hideEnchantments()
                || item.expiresAfterHours() > 0
                || item.expiresAfterBlocks() > 0) {
            throw new IllegalArgumentException(
                    "Only plain stackable Keyshop commodities may stack with vanilla items.");
        }
        String configuredMaterial =
                config.string("gear." + item.id() + ".material", "");
        org.bukkit.Material exactMaterial =
                org.bukkit.Material.matchMaterial(configuredMaterial);
        if (exactMaterial == null || exactMaterial != item.material()) {
            throw new IllegalArgumentException(
                    "The configured Keyshop commodity Material is invalid.");
        }
        int maximum = item.material().getMaxStackSize();
        if (item.amount() < 1
                || (maximum > 0 && item.amount() > maximum)) {
            throw new IllegalArgumentException(
                    "The configured Keyshop commodity amount exceeds its stack limit.");
        }
        return Objects.requireNonNull(
                vanillaStackFactory.apply(item.material(), item.amount()),
                "vanillaStackFactory returned null");
    }

    private ItemStack canonicalGearTemplate(KeyShopItem item) {
        return paperSerializationRoundTrip(unsignedGearTemplate(item));
    }

    private ItemStack unsignedGearTemplate(KeyShopItem item) {
        String configuredMaterial =
                config.string("gear." + item.id() + ".material", "");
        org.bukkit.Material exactMaterial =
                org.bukkit.Material.matchMaterial(configuredMaterial);
        if (exactMaterial == null
                || !exactMaterial.isItem()
                || exactMaterial != item.material()) {
            throw new IllegalArgumentException(
                    "The configured Keyshop gear Material is invalid.");
        }
        if (item.amount() < 1) {
            throw new IllegalArgumentException(
                    "The configured Keyshop gear amount exceeds its Material stack limit.");
        }
        ItemStack stack = new ItemStack(item.material(), item.amount());
        if (item.amount() > stack.getMaxStackSize()) {
            throw new IllegalArgumentException(
                    "The configured Keyshop gear amount exceeds its Material stack limit.");
        }
        stack.editMeta(meta -> meta.displayName(Text.legacy(item.name())));
        for (Map.Entry<String, Integer> entry : item.enchantments().entrySet()) {
            Enchantment enchantment = enchantment(entry.getKey());
            if (enchantment != null) {
                stack.addUnsafeEnchantment(enchantment, entry.getValue());
            } else {
                throw new IllegalArgumentException(
                        "Unknown Keyshop enchantment '" + entry.getKey() + "'.");
            }
        }
        /*
         * Both are applied only when configured, so an item that uses neither
         * still builds byte-identical to before. That matters: the template is
         * fingerprinted into every issued item's provenance claims, and a
         * changed shape would invalidate items already in players' hands.
         */
        if (!item.itemLore().isEmpty()) {
            List<Component> lore = item.itemLore().stream()
                    .map(Text::legacy)
                    .toList();
            stack.editMeta(meta -> meta.lore(lore));
        }
        if (item.hideEnchantments()) {
            // Hides the level list and the raw damage block; the glint stays.
            stack.editMeta(meta -> meta.addItemFlags(
                    ItemFlag.HIDE_ENCHANTS, ItemFlag.HIDE_ATTRIBUTES));
        }
        KeyShopArmorTrims.apply(stack, item.armorTrim());
        return stack;
    }

    private void refreshCurrentProvenanceTemplates() {
        if (provenance == null) {
            return;
        }
        Map<String, ItemStack> current = new LinkedHashMap<>();
        for (KeyShopItem item : config.gear()) {
            if (!item.commands().isEmpty()) {
                continue;
            }
            try {
                /*
                 * Keep the legacy named template even for commodities now
                 * delivered as vanilla stacks. Signed copies already in
                 * circulation must remain verifyCurrent-compatible; only new
                 * purchases take the metadata-free delivery path.
                 */
                ItemStack template = canonicalGearTemplate(item);
                ItemStack signedRoundTrip = template.clone();
                provenance.sign(signedRoundTrip, item.id());
                ItemStack restored = paperSerializationRoundTrip(signedRoundTrip);
                if (!provenance.verify(restored, item.id(), template)) {
                    throw new IllegalStateException(
                            "Paper item serialization did not preserve provenance ("
                                    + provenance.verificationStatus(
                                    restored,
                                    item.id(),
                                    template)
                                    + ").");
                }
                current.put(item.id(), template);
            } catch (IllegalArgumentException | IllegalStateException exception) {
                plugin.getLogger().warning(
                        "Keyshop gear item '" + item.id()
                                + "' is excluded from authenticated issuance/selling: "
                                + exception.getMessage());
            }
        }
        try {
            provenance.replaceCurrentTemplates(current);
        } catch (IllegalArgumentException | IllegalStateException exception) {
            provenance.replaceCurrentTemplates(Map.of());
            plugin.getLogger().severe(
                    "Current Keyshop provenance templates are ambiguous or invalid; "
                            + "the renamed-item sell exception is disabled.");
        }
    }

    private static ItemStack paperSerializationRoundTrip(ItemStack stack) {
        byte[] serialized = stack.serializeAsBytes();
        if (serialized == null
                || serialized.length == 0
                || serialized.length > MAXIMUM_KEYSHOP_TEMPLATE_BYTES) {
            throw new IllegalStateException(
                    "The Paper-serialized Keyshop item is invalid or too large.");
        }
        ItemStack restored;
        try {
            restored = ItemStack.deserializeBytes(serialized);
        } catch (IllegalArgumentException | IllegalStateException exception) {
            throw new IllegalStateException(
                    "Paper could not restore the Keyshop item serialization.",
                    exception);
        }
        if (restored == null
                || restored.getType() != stack.getType()
                || restored.getAmount() != stack.getAmount()
                || !restored.getEnchantments().equals(stack.getEnchantments())
                || !Objects.equals(
                restored.getItemMeta().displayName(),
                stack.getItemMeta().displayName())
                || !sameArmorTrim(restored, stack)) {
            throw new IllegalStateException(
                    "Paper changed a controlled Keyshop item field during serialization.");
        }
        return restored;
    }

    private static boolean sameArmorTrim(ItemStack first, ItemStack second) {
        boolean firstArmor = first.getItemMeta()
                instanceof org.bukkit.inventory.meta.ArmorMeta;
        boolean secondArmor = second.getItemMeta()
                instanceof org.bukkit.inventory.meta.ArmorMeta;
        if (firstArmor != secondArmor) {
            return false;
        }
        if (!firstArmor) {
            return true;
        }
        org.bukkit.inventory.meta.ArmorMeta firstMeta =
                (org.bukkit.inventory.meta.ArmorMeta) first.getItemMeta();
        org.bukkit.inventory.meta.ArmorMeta secondMeta =
                (org.bukkit.inventory.meta.ArmorMeta) second.getItemMeta();
        return Objects.equals(firstMeta.getTrim(), secondMeta.getTrim());
    }

    private Enchantment enchantment(String raw) {
        return EnchantmentResolver.resolve(raw);
    }

    private boolean equip(Player player, KeyShopItem item) {
        User user = luckPermsUser(player).orElse(null);
        if (user == null) {
            return false;
        }
        clearActive(user, item.category());
        if (item.category() == KeyShopCategory.COLOR) {
            user.data().add(MetaNode.builder(config.nameColorMetaKey(), item.value()).build());
            user.data().add(PermissionNode.builder(config.activeColorPermission() + item.id()).value(true).build());
        } else {
            user.data().add(SuffixNode.builder(item.value(), config.metaPriority()).build());
            user.data().add(PermissionNode.builder(config.activeSuffixPermission() + item.id()).value(true).build());
        }
        save(user);
        return true;
    }

    private void clearActive(User user, KeyShopCategory category) {
        int priority = config.metaPriority();
        String activePrefix = category == KeyShopCategory.COLOR ? config.activeColorPermission() : config.activeSuffixPermission();
        user.data().clear(node -> removeActiveNode(node, category, priority, activePrefix));
    }

    private boolean removeActiveNode(Node node, KeyShopCategory category, int priority, String activePermissionPrefix) {
        if (node instanceof PermissionNode permissionNode && permissionNode.getPermission().toLowerCase(Locale.ROOT).startsWith(activePermissionPrefix.toLowerCase(Locale.ROOT))) {
            return true;
        }
        if (category == KeyShopCategory.COLOR && node instanceof MetaNode metaNode) {
            return metaNode.getMetaKey().equalsIgnoreCase(config.nameColorMetaKey());
        }
        if (category == KeyShopCategory.COLOR && node instanceof PrefixNode prefixNode) {
            return prefixNode.getPriority() == priority && configuredColorValue(prefixNode.getMetaValue());
        }
        if (category == KeyShopCategory.SUFFIX && node instanceof SuffixNode suffixNode) {
            return suffixNode.getPriority() == priority;
        }
        return false;
    }

    private String activeNameColorValue(User user) {
        String metaKey = config.nameColorMetaKey();
        return user.data().toCollection().stream()
                .filter(MetaNode.class::isInstance)
                .map(MetaNode.class::cast)
                .filter(node -> node.getMetaKey().equalsIgnoreCase(metaKey))
                .map(MetaNode::getMetaValue)
                .findFirst()
                .orElseGet(() -> legacyNameColorValue(user));
    }

    private String legacyNameColorValue(User user) {
        return user.data().toCollection().stream()
                .filter(PrefixNode.class::isInstance)
                .map(PrefixNode.class::cast)
                .filter(node -> node.getPriority() == config.metaPriority() && configuredColorValue(node.getMetaValue()))
                .map(PrefixNode::getMetaValue)
                .findFirst()
                .orElse("");
    }

    private void migrateLegacyColorPrefix(User user) {
        String legacyValue = legacyNameColorValue(user);
        if (legacyValue.isEmpty()) {
            return;
        }
        String metaKey = config.nameColorMetaKey();
        boolean hasMeta = user.data().toCollection().stream()
                .filter(MetaNode.class::isInstance)
                .map(MetaNode.class::cast)
                .anyMatch(node -> node.getMetaKey().equalsIgnoreCase(metaKey));
        if (!hasMeta) {
            user.data().add(MetaNode.builder(metaKey, legacyValue).build());
        }
        user.data().clear(node -> node instanceof PrefixNode prefixNode
                && prefixNode.getPriority() == config.metaPriority()
                && configuredColorValue(prefixNode.getMetaValue()));
        save(user);
    }

    private boolean configuredColorValue(String value) {
        return config.colors().stream().anyMatch(item -> item.value().equals(value));
    }

    private Optional<User> luckPermsUser(Player player) {
        return luckPerms().map(api -> {
            User loaded = api.getUserManager().getUser(player.getUniqueId());
            if (loaded != null) {
                return loaded;
            }
            api.getUserManager().loadUser(player.getUniqueId(), player.getName())
                    .exceptionally(throwable -> {
                        plugin.getLogger().warning("Could not load LuckPerms user " + player.getName() + ": " + throwable.getMessage());
                        return null;
                    });
            return null;
        });
    }

    private void save(User user) {
        luckPerms().ifPresent(api -> api.getUserManager().saveUser(user));
    }

    private Optional<EconomyBridge> economy() {
        try {
            Class<?> apiClass = Class.forName(EXCELLENT_ECONOMY_API);
            RegisteredServiceProvider<?> provider = plugin.getServer().getServicesManager().getRegistration(apiClass);
            return provider == null ? Optional.empty() : EconomyBridge.create(plugin, provider.getProvider(), apiClass);
        } catch (ClassNotFoundException exception) {
            return Optional.empty();
        }
    }

    private Optional<LuckPerms> luckPerms() {
        RegisteredServiceProvider<LuckPerms> provider = plugin.getServer().getServicesManager().getRegistration(LuckPerms.class);
        return provider == null ? Optional.empty() : Optional.of(provider.getProvider());
    }

    public enum PurchaseResult {
        EQUIPPED,
        UNEQUIPPED,
        PURCHASED,
        UNAVAILABLE,
        NOT_ENOUGH,
        ECONOMY_UNAVAILABLE,
        LUCKPERMS_UNAVAILABLE,
        INVENTORY_FULL,
        DELIVERY_FAILED
    }

    /**
     * Maps a completed ExcellentEconomy deposit future to its outcome. Only an
     * operation that reports {@code success() == false} is a refusal; a failed
     * future, a missing operation or an unreadable result is {@code UNKNOWN},
     * because the provider may already have committed.
     */
    static KeyDepositResult depositOutcome(
            Object operation, Throwable throwable, java.util.logging.Logger logger) {
        if (throwable != null) {
            // A timeout or an error raised after the provider committed
            // looks exactly like this, so it is never reported as a refusal.
            logger.warning("ExcellentEconomy async deposit failed; outcome unknown: "
                    + throwable.getMessage());
            return KeyDepositResult.UNKNOWN;
        }
        if (operation == null) {
            logger.warning("ExcellentEconomy async deposit completed without a result; outcome unknown.");
            return KeyDepositResult.UNKNOWN;
        }
        try {
            Object success = operation.getClass().getMethod("success").invoke(operation);
            if (success instanceof Boolean bool) {
                return bool ? KeyDepositResult.APPLIED : KeyDepositResult.REJECTED;
            }
            logger.warning("ExcellentEconomy deposit result was not a boolean; outcome unknown.");
            return KeyDepositResult.UNKNOWN;
        } catch (ReflectiveOperationException | RuntimeException exception) {
            logger.warning("Could not read ExcellentEconomy deposit result; outcome unknown: "
                    + exception.getMessage());
            return KeyDepositResult.UNKNOWN;
        }
    }

    private record EconomyBridge(
            JavaPlugin plugin,
            Object api,
            Method currencyById,
            Method getBalance,
            Method deposit,
            Method depositAsync,
            Method withdraw
    ) {
        private static Optional<EconomyBridge> create(JavaPlugin plugin, Object api, Class<?> apiClass) {
            try {
                return Optional.of(new EconomyBridge(
                        plugin,
                        api,
                        apiClass.getMethod("currencyById", String.class),
                        apiClass.getMethod("getBalance", Player.class, String.class),
                        apiClass.getMethod("deposit", Player.class, String.class, double.class),
                        apiClass.getMethod("depositAsync", UUID.class, String.class, double.class),
                        apiClass.getMethod("withdraw", Player.class, String.class, double.class)));
            } catch (NoSuchMethodException exception) {
                plugin.getLogger().warning("ExcellentEconomy API changed: " + exception.getMessage());
                return Optional.empty();
            }
        }

        private boolean hasCurrency(String currency) {
            Object result = invoke(currencyById, currency).orElse(Optional.empty());
            return result instanceof Optional<?> optional && optional.isPresent();
        }

        private double balance(Player player, String currency) {
            Object result = invoke(getBalance, player, currency).orElse(0D);
            return result instanceof Number number ? number.doubleValue() : 0D;
        }

        private boolean deposit(Player player, String currency, double amount) {
            Object result = invoke(deposit, player, currency, amount).orElse(false);
            return result instanceof Boolean bool && bool;
        }

        private CompletableFuture<KeyDepositResult> deposit(UUID account, String currency, double amount) {
            Object result;
            try {
                result = depositAsync.invoke(api, account, currency, amount);
            } catch (IllegalAccessException exception) {
                // The provider was never entered, so nothing can have committed.
                plugin.getLogger().warning("ExcellentEconomy async deposit was not callable: "
                        + exception.getMessage());
                return CompletableFuture.completedFuture(KeyDepositResult.REJECTED);
            } catch (InvocationTargetException exception) {
                plugin.getLogger().warning("ExcellentEconomy async deposit threw; outcome unknown: "
                        + exception.getCause());
                return CompletableFuture.completedFuture(KeyDepositResult.UNKNOWN);
            }
            if (!(result instanceof CompletableFuture<?> future)) {
                plugin.getLogger().warning("ExcellentEconomy async deposit returned no future; outcome unknown.");
                return CompletableFuture.completedFuture(KeyDepositResult.UNKNOWN);
            }
            return future.handle((operation, throwable) ->
                    KeyShopService.depositOutcome(operation, throwable, plugin.getLogger()));
        }

        private boolean withdraw(Player player, String currency, double amount) {
            Object result = invoke(withdraw, player, currency, amount).orElse(false);
            return result instanceof Boolean bool && bool;
        }

        private Optional<Object> invoke(Method method, Object... args) {
            try {
                return Optional.ofNullable(method.invoke(api, args));
            } catch (IllegalAccessException | InvocationTargetException exception) {
                plugin.getLogger().warning("ExcellentEconomy call failed: " + exception.getMessage());
                return Optional.empty();
            }
        }
    }
}
