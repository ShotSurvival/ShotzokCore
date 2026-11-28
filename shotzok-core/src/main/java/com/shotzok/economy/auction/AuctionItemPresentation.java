package com.shotzok.economy.auction;

import com.shotzok.core.text.ConfigText;

import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.sell.SellValueFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/** Creates GUI-only clones. Escrow bytes and authoritative player items never enter this type. */
public final class AuctionItemPresentation {
    private final NamespacedKey projectionControlKey;
    private final AuctionListingDisplayConfig config;
    private final AuctionUiText uiText;

    public AuctionItemPresentation(
            NamespacedKey projectionControlKey,
            AuctionListingDisplayConfig config
    ) {
        this(projectionControlKey, config, AuctionUiText.DEFAULTS);
    }

    public AuctionItemPresentation(
            NamespacedKey projectionControlKey,
            AuctionListingDisplayConfig config,
            AuctionUiText uiText
    ) {
        this.projectionControlKey =
                Objects.requireNonNull(projectionControlKey, "projectionControlKey");
        this.config = Objects.requireNonNull(config, "config");
        this.uiText = Objects.requireNonNull(uiText, "uiText");
    }

    public ItemStack listing(ItemStack authoritativeClone, ListingDisplay values) {
        Objects.requireNonNull(authoritativeClone, "authoritativeClone");
        Objects.requireNonNull(values, "values");
        ItemStack display = authoritativeClone.clone();
        ItemMeta meta = display.getItemMeta();
        List<Component> lore = new ArrayList<>();
        if (meta.hasLore() && meta.lore() != null) {
            lore.addAll(meta.lore());
        }
        Map<String, String> replacements = Map.of(
                "%price%", compactMoney(values.price()),
                "%seller%", values.seller(),
                "%time_left%", values.timeLeft(),
                "%worth%", values.worth().map(
                        AuctionItemPresentation::compactMoney)
                        .orElse(config.unavailableWorthText()));
        addConfiguredLine(lore, config.priceLine(), replacements);
        addConfiguredLine(lore, config.sellerLine(), replacements);
        addConfiguredLine(lore, config.timeLeftLine(), replacements);
        if (!config.worthLine().isBlank()
                && (values.worth().isPresent()
                || config.unavailableWorthPolicy() == AuctionWorthUnavailablePolicy.N_A)) {
            lore.add(line(config.worthLine(), replacements));
        }
        meta.lore(List.copyOf(lore));
        meta.getPersistentDataContainer().set(
                projectionControlKey, PersistentDataType.BYTE, (byte) 1);
        display.setItemMeta(meta);
        return display;
    }

    public ItemStack suppressed(ItemStack source) {
        ItemStack display = Objects.requireNonNull(source, "source").clone();
        display.editPersistentDataContainer(data -> data.set(
                projectionControlKey, PersistentDataType.BYTE, (byte) 1));
        return display;
    }

    public ItemStack claim(ItemStack source, AuctionDeliveryKind kind) {
        ItemStack display = suppressed(source);
        ItemMeta meta = display.getItemMeta();
        List<Component> lore = new ArrayList<>();
        if (meta.hasLore() && meta.lore() != null) {
            lore.addAll(meta.lore());
        }
        lore.add(line(uiText.claimLabel(kind), Map.of()));
        meta.lore(List.copyOf(lore));
        display.setItemMeta(meta);
        return display;
    }

    private static Component line(String template, Map<String, String> replacements) {
        return ConfigText.parse(template, replacements)
                .decoration(TextDecoration.ITALIC, false);
    }

    private static void addConfiguredLine(
            List<Component> lore,
            String template,
            Map<String, String> replacements
    ) {
        if (!template.isBlank()) {
            lore.add(line(template, replacements));
        }
    }

    public static String compactMoney(MoneyAmount amount) {
        return SellValueFormatter.compact(amount, "$");
    }

    public record ListingDisplay(
            MoneyAmount price,
            String seller,
            String timeLeft,
            Optional<MoneyAmount> worth
    ) {
        public ListingDisplay {
            Objects.requireNonNull(price, "price");
            Objects.requireNonNull(seller, "seller");
            Objects.requireNonNull(timeLeft, "timeLeft");
            worth = Objects.requireNonNull(worth, "worth");
            if (!price.isPositive() || seller.isBlank() || timeLeft.isBlank()) {
                throw new IllegalArgumentException("Invalid Auction listing display values.");
            }
        }
    }
}
