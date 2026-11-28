package com.shotzok.economy.bank;

import com.shotzok.core.text.ConfigText;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.BundleContents;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.util.*;
import java.io.*;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

/** Shared cash recognition for Bank, Sell, Auction, storage and dropped entities. */
public final class CashItems {
    private static final NamespacedKey SERIAL = Objects.requireNonNull(NamespacedKey.fromString("shotzokcore:cash_serial"));
    private static final NamespacedKey DENOMINATION = Objects.requireNonNull(NamespacedKey.fromString("shotzokcore:cash_denomination"));
    private static final NamespacedKey BILLS = Objects.requireNonNull(NamespacedKey.fromString("shotzokcore:cash_bills"));
    private static final NamespacedKey AUTH = Objects.requireNonNull(NamespacedKey.fromString("shotzokcore:cash_authentication"));
    private static final NamespacedKey STACK = Objects.requireNonNull(NamespacedKey.fromString("shotzokcore:cash_stack"));
    private CashItems() { }

    /** Each physical bill has its own one-time bearer claim; splitting only partitions this list. */
    public static ItemStack stack(List<CashToken> tokens, Material material, String name, List<String> lore,
                                  String unitValue, String totalValue, boolean glint) {
        byte[] encoded = encodeStack(tokens);
        ItemStack item = new ItemStack(material, tokens.size());
        var meta = item.getItemMeta();
        var values = Map.of("bills", "" + tokens.size(), "value", totalValue, "denomination", unitValue);
        meta.displayName(ConfigText.item(name, values));
        meta.lore(lore.stream().filter(line -> !line.isEmpty()).map(line -> ConfigText.item(line, values)).toList());
        meta.setMaxStackSize(64);
        meta.setEnchantmentGlintOverride(glint);
        meta.getPersistentDataContainer().set(STACK, PersistentDataType.BYTE_ARRAY, encoded);
        item.setItemMeta(meta);
        return item;
    }

    static byte[] encodeStack(List<CashToken> tokens) {
        if (tokens.isEmpty() || tokens.size() > 64) throw new IllegalArgumentException("Invalid stack size");
        Set<UUID> serials = new HashSet<>();
        try {
            var bytes = new ByteArrayOutputStream(); var out = new DataOutputStream(bytes);
            out.writeInt(1); out.writeInt(tokens.size()); out.writeLong(tokens.getFirst().denominationCents());
            for (var token : tokens) {
                if (token.bills() != 1 || token.denominationCents() != tokens.getFirst().denominationCents()
                        || !serials.add(token.serial())) throw new IllegalArgumentException("Invalid stack claims");
                out.writeLong(token.serial().getMostSignificantBits()); out.writeLong(token.serial().getLeastSignificantBits());
                out.write(HexFormat.of().parseHex(token.authentication()));
            }
            return bytes.toByteArray();
        } catch (IOException impossible) { throw new UncheckedIOException(impossible); }
    }

    static List<CashToken> decodeStack(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length > 16 + 64 * 48) throw new IOException("Invalid stack length");
        try (var in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (in.readInt() != 1) throw new IOException("Invalid stack version");
            int count = in.readInt(); long denomination = in.readLong();
            if (count < 1 || count > 64 || bytes.length != 16 + count * 48) throw new IOException("Invalid stack count");
            List<CashToken> result = new ArrayList<>(); Set<UUID> serials = new HashSet<>();
            for (int i = 0; i < count; i++) {
                UUID serial = new UUID(in.readLong(), in.readLong());
                if (!serials.add(serial)) throw new IOException("Duplicate stack identity");
                result.add(new CashToken(serial, denomination, 1, HexFormat.of().formatHex(in.readNBytes(32))));
            }
            return List.copyOf(result);
        } catch (RuntimeException invalid) { throw new IOException("Invalid stack claims", invalid); }
    }

    public static boolean physical(ItemStack item) {
        var data = tags(item);
        return data != null && data.has(STACK);
    }

    /** Returns authenticated fields, including malformed amount evidence; the database verifies secrets. */
    public static Optional<List<CashToken>> claims(ItemStack item) {
        var data = tags(item);
        if (data == null) return Optional.empty();
        if (!data.has(STACK)) return read(data).map(List::of);
        try { return Optional.of(decodeStack(data.get(STACK, PersistentDataType.BYTE_ARRAY))); }
        catch (IOException invalid) { return Optional.empty(); }
    }

    public static boolean validAmount(ItemStack item, List<CashToken> tokens) {
        return item != null && item.getAmount() == (physical(item) ? tokens.size() : 1);
    }

    public static ItemStack create(CashToken token, Material material, String name, List<String> lore, String value) {
        ItemStack item = new ItemStack(material);
        var meta = item.getItemMeta();
        var placeholders = Map.of("bills", "" + token.bills(), "value", value);
        meta.displayName(ConfigText.item(name, placeholders));
        meta.lore(lore.stream().filter(line -> !line.isEmpty()).map(line -> ConfigText.item(line, placeholders)).toList());
        meta.setEnchantmentGlintOverride(true);
        // A bundle is one item. Its bill count is authenticated independently of vanilla stack amounts.
        meta.setMaxStackSize(1);
        var data = meta.getPersistentDataContainer();
        data.set(SERIAL, PersistentDataType.STRING, token.serial().toString());
        data.set(DENOMINATION, PersistentDataType.LONG, token.denominationCents());
        data.set(BILLS, PersistentDataType.INTEGER, token.bills());
        data.set(AUTH, PersistentDataType.STRING, token.authentication());
        item.setItemMeta(meta);
        return item;
    }

    /** Change only the visual glint; keep the item's claims, count and other presentation intact. */
    static ItemStack withGlint(ItemStack item, boolean glint) {
        if (!marked(item)) return item;
        var tokens = claims(item);
        if (tokens.isEmpty() || !validAmount(item, tokens.get())) return item;
        var meta = item.getItemMeta();
        if (meta == null || meta.hasEnchantmentGlintOverride()
                && meta.getEnchantmentGlintOverride() == glint) return item;
        ItemStack copy = item.clone();
        var updated = copy.getItemMeta();
        if (updated == null) return item;
        updated.setEnchantmentGlintOverride(glint);
        copy.setItemMeta(updated);
        return copy;
    }

    /*
     * Recognition reads the stack's tags through the read-only view rather than
     * getItemMeta(), which clones the whole meta (name, lore, every tag) on each
     * call. These checks run for every hopper move, item merge, item spawn and
     * cash-scan slot, where that clone was the dominant cost. Both read the same
     * custom-data tags. The view is never null on a real stack; a null is treated
     * as untagged, as KeyShopProvenanceService.carriesProvenanceTags does.
     */
    private static PersistentDataContainerView tags(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) return null;
        return item.getPersistentDataContainer();
    }

    private static boolean marked(PersistentDataContainerView data) {
        return data.has(STACK) || data.has(SERIAL) || data.has(DENOMINATION) || data.has(BILLS) || data.has(AUTH);
    }

    public static boolean marked(ItemStack item) {
        var data = tags(item);
        return data != null && marked(data);
    }

    public static Optional<CashToken> read(ItemStack item) {
        var data = tags(item);
        return data == null ? Optional.empty() : read(data);
    }

    private static Optional<CashToken> read(PersistentDataContainerView data) {
        if (!marked(data)) return Optional.empty();
        try {
            return Optional.of(new CashToken(UUID.fromString(data.get(SERIAL, PersistentDataType.STRING)),
                    data.get(DENOMINATION, PersistentDataType.LONG), data.get(BILLS, PersistentDataType.INTEGER),
                    data.get(AUTH, PersistentDataType.STRING)));
        } catch (RuntimeException invalid) { return Optional.empty(); }
    }

    /**
     * The one rule for what an item stores inside itself: its bundle contents, or
     * the container contents a container block item carries (a shulker box, or a
     * chest picked up with its contents). Read from the data components, so no
     * ItemMeta clone and no block state is built. Index {@code i} is slot
     * {@code i}; the list may stop before trailing empty slots and may hold empty
     * stacks. Empty when the item stores nothing.
     */
    static List<ItemStack> contents(ItemStack item) {
        if (item == null || item.getType().isAir()) return List.of();
        BundleContents bundle = item.getData(DataComponentTypes.BUNDLE_CONTENTS);
        // Paper converts each element on access, so the list is materialised once.
        if (bundle != null) return new ArrayList<>(bundle.contents());
        ItemContainerContents container = item.getData(DataComponentTypes.CONTAINER);
        if (container != null) return new ArrayList<>(container.contents());
        return List.of();
    }

    /** Whether the item can store other items at all, even while it is empty. */
    private static boolean storage(ItemStack item) {
        return item.hasData(DataComponentTypes.BUNDLE_CONTENTS) || item.hasData(DataComponentTypes.CONTAINER);
    }

    public static boolean contains(ItemStack item) { return contains(item, 0); }
    private static boolean contains(ItemStack item, int depth) {
        if (item == null || item.getType().isAir()) return false;
        if (marked(item)) return true;
        // Storage nested deeper than this is refused rather than trusted.
        if (depth >= 4) return storage(item);
        for (ItemStack child : contents(item)) if (contains(child, depth + 1)) return true;
        return false;
    }

    public static long value(ItemStack item) { return value(item, 0); }
    private static long value(ItemStack item, int depth) {
        if (item == null || item.getType().isAir()) return 0;
        if (physical(item)) return claims(item).filter(tokens -> validAmount(item, tokens))
                .map(tokens -> tokens.stream().mapToLong(CashToken::valueCents).reduce(0L, Math::addExact)).orElse(Long.MAX_VALUE);
        if (marked(item)) return read(item).map(token -> {
            try { return Math.multiplyExact(token.valueCents(), item.getAmount()); }
            catch (ArithmeticException overflow) { return Long.MAX_VALUE; }
        }).orElse(Long.MAX_VALUE);
        if (depth >= 4) return storage(item) ? Long.MAX_VALUE : 0;
        long total = 0;
        for (ItemStack child : contents(item)) {
            try { total = Math.addExact(total, value(child, depth + 1)); }
            catch (ArithmeticException overflow) { return Long.MAX_VALUE; }
        }
        try { return Math.multiplyExact(total, item.getAmount()); }
        catch (ArithmeticException overflow) { return Long.MAX_VALUE; }
    }
}
