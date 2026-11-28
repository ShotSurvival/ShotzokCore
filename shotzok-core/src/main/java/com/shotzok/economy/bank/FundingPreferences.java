package com.shotzok.economy.bank;

import java.util.Locale;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;

/** One persisted choice shared by Bank, Settings and both checkout paths. */
public final class FundingPreferences {
    public enum Mode { BANK, CASH, BOTH }
    private FundingPreferences() { }
    public static CashCheckout.Kind kind(String setting) {
        return switch (setting) {
            case "shop-funding" -> CashCheckout.Kind.SHOP;
            case "auction-funding" -> CashCheckout.Kind.AUCTION;
            default -> null;
        };
    }
    private static NamespacedKey key(CashCheckout.Kind kind) {
        return NamespacedKey.fromString("shotzokcore:funding_" + kind.name().toLowerCase(Locale.ROOT));
    }
    public static Mode get(Player player, CashCheckout.Kind kind) {
        String value = player.getPersistentDataContainer().get(key(kind), PersistentDataType.STRING);
        try { return value == null ? Mode.BANK : Mode.valueOf(value); }
        catch (IllegalArgumentException invalid) { return Mode.BANK; }
    }
    public static Mode cycle(Player player, CashCheckout.Kind kind) {
        Mode previous = get(player, kind), next = Mode.values()[(previous.ordinal() + 1) % Mode.values().length];
        var data = player.getPersistentDataContainer();
        data.set(key(kind), PersistentDataType.STRING, next.name());
        try { player.saveData(); }
        catch (RuntimeException failure) { data.set(key(kind), PersistentDataType.STRING, previous.name()); throw failure; }
        return next;
    }
}
