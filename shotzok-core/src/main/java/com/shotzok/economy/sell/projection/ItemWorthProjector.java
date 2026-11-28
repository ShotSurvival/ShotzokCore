package com.shotzok.economy.sell.projection;

import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemLore;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.nbt.NBT;
import com.github.retrooper.packetevents.protocol.nbt.NBTByte;
import com.github.retrooper.packetevents.protocol.nbt.NBTCompound;
import com.github.retrooper.packetevents.protocol.nbt.NBTList;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.sell.SellPriceSnapshot;
import com.shotzok.economy.sell.SellWorthProjectionConfig;
import com.shotzok.economy.sell.SellValueFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;

/** Pure PacketEvents-stack projection; never receives a Bukkit ItemStack. */
public final class ItemWorthProjector {
    private static final String KEYSHOP_PROVENANCE_FRAGMENT = "keyshop_provenance_";
    private static final String SELL_PRIVATE_FRAGMENT = "sell_escrow_";
    private static final String SELL_CONTROL_FRAGMENT = "sell_ui_control";
    private static final String SELL_CONTROL_KEY = "shotzokcore:sell_ui_control";
    private static final String PROJECTION_MARKER = "shotzokcore:sell_worth_projection";
    private static final int MAXIMUM_NBT_DEPTH = 8;
    private static final int MAXIMUM_NBT_NODES = 1_024;
    private static final int MAXIMUM_COMPOUND_ENTRIES = 256;
    private static final int MAXIMUM_LIST_ENTRIES = 256;
    private static final int MAXIMUM_NBT_KEY_CHARACTERS = 256;

    private final Map<String, MoneyAmount> pricesByKey;
    private final String symbol;
    private final Pattern projectedText;
    private final SellWorthProjectionConfig worthConfig;

    public ItemWorthProjector(SellPriceSnapshot prices, String symbol) {
        this(prices, symbol, new SellWorthProjectionConfig(
                true, "&a" + SellWorthProjectionConfig.WORTH_PLACEHOLDER));
    }

    public ItemWorthProjector(
            SellPriceSnapshot prices,
            String symbol,
            SellWorthProjectionConfig worthConfig
    ) {
        Objects.requireNonNull(prices, "prices");
        this.symbol = Objects.requireNonNull(symbol, "symbol");
        this.worthConfig = Objects.requireNonNull(worthConfig, "worthConfig");
        this.projectedText = worthConfig.linePattern(symbol);
        Map<String, MoneyAmount> converted = new HashMap<>();
        prices.unitPrices().forEach((material, amount) -> {
            if (material.isLegacy()) {
                return;
            }
            try {
                converted.put(material.getKey().toString(), amount);
            } catch (IllegalArgumentException exception) {
                // Fail closed for an invalid/legacy registry entry instead of
                // taking the packet module down during plugin construction.
            }
        });
        this.pricesByKey = Map.copyOf(converted);
    }

    public ItemStack project(ItemStack source, WorthProjectionContext context) {
        Objects.requireNonNull(context, "context");
        if (source == null
                || source.isEmpty()
                || source.getAmount() <= 0
                || context.mode() == WorthProjectionContext.Mode.SUPPRESSED
                || containsDisplaySuppressionMarker(source)
                || clearlyIneligibleForSellDisplay(source)) {
            return source;
        }
        MoneyAmount display = switch (context.mode()) {
            case SUPPRESSED -> null;
            case LISTING_PRICE -> context.listingPrice().orElseThrow();
            case SELL_WORTH -> stackWorth(source);
        };
        if (display == null || !display.isPositive()) {
            return source;
        }

        ItemStack copy = source.copy();
        Component line = worthLine(display);
        List<Component> lines = new ArrayList<>(
                copy.getComponent(ComponentTypes.LORE)
                        .map(ItemLore::getLines)
                        .orElse(List.of()));
        lines.add(line);
        copy.setComponent(ComponentTypes.LORE, new ItemLore(List.copyOf(lines)));
        setProjectionMarker(copy);
        return copy;
    }

    public ItemStack sanitizeCreativeInbound(ItemStack source) {
        if (source == null || source.isEmpty()) {
            return source;
        }
        NBTCompound customData = source.getComponent(ComponentTypes.CUSTOM_DATA)
                .orElse(null);
        if (customData == null || !customData.contains(PROJECTION_MARKER)) {
            return source;
        }
        ItemStack copy = source.copy();
        List<Component> existing = copy.getComponent(ComponentTypes.LORE)
                .map(ItemLore::getLines)
                .orElse(List.of());
        List<Component> cleaned = new ArrayList<>(existing);
        for (int index = cleaned.size() - 1; index >= 0; index--) {
            if (isProjectedLine(cleaned.get(index))) {
                cleaned.remove(index);
                break;
            }
        }
        if (cleaned.size() != existing.size()) {
            if (cleaned.isEmpty()) {
                copy.unsetComponent(ComponentTypes.LORE);
            } else {
                copy.setComponent(
                        ComponentTypes.LORE,
                        new ItemLore(List.copyOf(cleaned)));
            }
        }
        removeProjectionMarker(copy);
        return copy;
    }

    /**
     * Produces the client-only representation of a marked virtual Sell cursor.
     * The authoritative server cursor keeps its control marker; only the
     * outbound clone loses that one private PDC key before receiving the same
     * worth projection as ordinary inventory stacks. This keeps vanilla and
     * Mouse Tweaks component comparisons compatible without weakening cursor
     * ownership checks on the server.
     */
    /**
     * Sanitizes an item bound for the cursor without adding the worth line.
     *
     * <p>The client predicts inventory actions locally and reconciles them
     * against the item the server sends. A projected worth line makes the two
     * disagree on item identity, and on the cursor that surfaces as a phantom
     * stack stuck to the pointer while spam-clicking. Removing the projected
     * line here costs nothing visible - a carried item shows no tooltip - while
     * removing the packet most likely to break that reconciliation.
     *
     * <p>The private Sell control marker is still stripped, because that is a
     * privacy guarantee rather than presentation.
     */
    public ItemStack projectSellCursor(ItemStack source) {
        if (source == null || source.isEmpty()) {
            return source;
        }
        NBTCompound customData = source.getComponent(ComponentTypes.CUSTOM_DATA)
                .orElse(null);
        if (customData == null
                || !containsSellControlKey(
                        customData, 0, new TraversalBudget())) {
            return source;
        }

        ItemStack copy = source.copy();
        NBTCompound cleaned = customData.copy();
        boolean removed = removeSellControlKey(
                cleaned, 0, new TraversalBudget());
        if (!removed) {
            throw new IllegalStateException(
                    "Sell cursor marker disappeared during packet projection.");
        }
        if (cleaned.isEmpty()) {
            copy.unsetComponent(ComponentTypes.CUSTOM_DATA);
        } else {
            copy.setComponent(ComponentTypes.CUSTOM_DATA, cleaned);
        }
        return copy;
    }

    private boolean isProjectedLine(Component component) {
        // Matched by plain text: the owner may colour or nest the template
        // however they like, and none of that survives serialization.
        return component != null
                && projectedText.matcher(
                        SellWorthProjectionConfig.plain(component)).matches();
    }

    public boolean containsProtectedServerMarker(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        NBTCompound customData = stack.getComponent(ComponentTypes.CUSTOM_DATA)
                .orElse(null);
        return customData != null
                && containsProtectedKey(customData, 0, true, new TraversalBudget());
    }

    private boolean containsSellControlKey(
            NBT value,
            int depth,
            TraversalBudget budget
    ) {
        requireTraversalBounds(value, depth, budget);
        if (value instanceof NBTCompound compound) {
            for (Map.Entry<String, NBT> entry : compound.getTags().entrySet()) {
                String rawKey = entry.getKey();
                requireKeyBounds(rawKey);
                if (SELL_CONTROL_KEY.equals(rawKey.toLowerCase(Locale.ROOT))
                        || containsSellControlKey(
                                entry.getValue(), depth + 1, budget)) {
                    return true;
                }
            }
        } else if (value instanceof NBTList<?> list) {
            requireListBounds(list);
            for (NBT child : list.getTags()) {
                if (containsSellControlKey(child, depth + 1, budget)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean removeSellControlKey(
            NBT value,
            int depth,
            TraversalBudget budget
    ) {
        requireTraversalBounds(value, depth, budget);
        boolean removed = false;
        if (value instanceof NBTCompound compound) {
            List<String> keysToRemove = new ArrayList<>();
            for (Map.Entry<String, NBT> entry : compound.getTags().entrySet()) {
                String rawKey = entry.getKey();
                requireKeyBounds(rawKey);
                if (SELL_CONTROL_KEY.equals(rawKey.toLowerCase(Locale.ROOT))) {
                    keysToRemove.add(rawKey);
                } else if (removeSellControlKey(
                        entry.getValue(), depth + 1, budget)) {
                    removed = true;
                }
            }
            for (String key : keysToRemove) {
                compound.removeTag(key);
                removed = true;
            }
        } else if (value instanceof NBTList<?> list) {
            requireListBounds(list);
            for (NBT child : list.getTags()) {
                if (removeSellControlKey(child, depth + 1, budget)) {
                    removed = true;
                }
            }
        }
        return removed;
    }

    private void requireTraversalBounds(
            NBT value,
            int depth,
            TraversalBudget budget
    ) {
        if (value == null || depth > MAXIMUM_NBT_DEPTH || !budget.claimNode()) {
            throw new IllegalArgumentException(
                    "Sell cursor custom data exceeds traversal bounds.");
        }
        if (value instanceof NBTCompound compound
                && compound.size() > MAXIMUM_COMPOUND_ENTRIES) {
            throw new IllegalArgumentException(
                    "Sell cursor custom data has too many compound entries.");
        }
    }

    private void requireListBounds(NBTList<?> list) {
        if (list.size() > MAXIMUM_LIST_ENTRIES) {
            throw new IllegalArgumentException(
                    "Sell cursor custom data has too many list entries.");
        }
    }

    private void requireKeyBounds(String rawKey) {
        if (rawKey == null || rawKey.length() > MAXIMUM_NBT_KEY_CHARACTERS) {
            throw new IllegalArgumentException(
                    "Sell cursor custom data contains an invalid key.");
        }
    }

    private boolean containsDisplaySuppressionMarker(ItemStack stack) {
        NBTCompound customData = stack.getComponent(ComponentTypes.CUSTOM_DATA)
                .orElse(null);
        return customData != null
                && (customData.contains(PROJECTION_MARKER)
                || containsProtectedKey(customData, 0, false, new TraversalBudget()));
    }

    private boolean clearlyIneligibleForSellDisplay(ItemStack stack) {
        if (stack.getComponent(ComponentTypes.CONTAINER)
                .map(contents -> !contents.getItems().isEmpty())
                .orElse(false)
                || stack.getComponent(ComponentTypes.BUNDLE_CONTENTS)
                .map(contents -> !contents.getItems().isEmpty())
                .orElse(false)
                || stack.getComponent(ComponentTypes.CHARGED_PROJECTILES)
                .map(contents -> !contents.getItems().isEmpty())
                .orElse(false)
                || stack.hasComponent(ComponentTypes.CONTAINER_LOOT)) {
            return true;
        }
        if (!hasExplicitComponent(stack, ComponentTypes.CUSTOM_NAME)
                && !hasExplicitComponent(stack, ComponentTypes.ITEM_NAME)) {
            return false;
        }
        NBTCompound customData = stack.getComponent(ComponentTypes.CUSTOM_DATA)
                .orElse(null);
        return customData == null
                || !containsProtectedKey(
                customData,
                0,
                true,
                new TraversalBudget());
    }

    private boolean hasExplicitComponent(
            ItemStack stack,
            com.github.retrooper.packetevents.protocol.component.ComponentType<?> type
    ) {
        java.util.Optional<?> patch = stack.getComponents().getPatches().get(type);
        return patch != null && patch.isPresent();
    }

    private void setProjectionMarker(ItemStack stack) {
        NBTCompound existing = stack.getComponent(ComponentTypes.CUSTOM_DATA)
                .orElse(null);
        NBTCompound marked = existing == null ? new NBTCompound() : existing.copy();
        marked.setTag(PROJECTION_MARKER, new NBTByte(true));
        stack.setComponent(ComponentTypes.CUSTOM_DATA, marked);
    }

    private void removeProjectionMarker(ItemStack stack) {
        NBTCompound existing = stack.getComponent(ComponentTypes.CUSTOM_DATA)
                .orElse(null);
        if (existing == null || !existing.contains(PROJECTION_MARKER)) {
            return;
        }
        NBTCompound cleaned = existing.copy();
        cleaned.removeTag(PROJECTION_MARKER);
        if (cleaned.isEmpty()) {
            stack.unsetComponent(ComponentTypes.CUSTOM_DATA);
        } else {
            stack.setComponent(ComponentTypes.CUSTOM_DATA, cleaned);
        }
    }

    private MoneyAmount stackWorth(ItemStack stack) {
        String key = stack.getType().getName().toString();
        MoneyAmount unit = pricesByKey.get(key);
        if (unit == null) {
            return null;
        }
        try {
            return MoneyAmount.ofCents(Math.multiplyExact(
                    unit.cents(),
                    (long) stack.getAmount()));
        } catch (ArithmeticException | IllegalArgumentException exception) {
            return null;
        }
    }

    private Component worthLine(MoneyAmount amount) {
        return worthConfig.render(SellValueFormatter.compact(amount, symbol));
    }

    private boolean containsProtectedKey(
            NBT value,
            int depth,
            boolean includeKeyshopProvenance,
            TraversalBudget budget
    ) {
        if (value == null) {
            return false;
        }
        if (depth > MAXIMUM_NBT_DEPTH || !budget.claimNode()) {
            return true;
        }
        if (value instanceof NBTCompound compound) {
            if (compound.size() > MAXIMUM_COMPOUND_ENTRIES) {
                return true;
            }
            for (Map.Entry<String, NBT> entry : compound.getTags().entrySet()) {
                String rawKey = entry.getKey();
                if (rawKey == null || rawKey.length() > MAXIMUM_NBT_KEY_CHARACTERS) {
                    return true;
                }
                String key = rawKey.toLowerCase(Locale.ROOT);
                if ((includeKeyshopProvenance && key.contains(KEYSHOP_PROVENANCE_FRAGMENT))
                        || key.contains(SELL_PRIVATE_FRAGMENT)
                        || key.contains(SELL_CONTROL_FRAGMENT)
                        || containsProtectedKey(
                        entry.getValue(),
                        depth + 1,
                        includeKeyshopProvenance,
                        budget)) {
                    return true;
                }
            }
        } else if (value instanceof NBTList<?> list) {
            if (list.size() > MAXIMUM_LIST_ENTRIES) {
                return true;
            }
            for (NBT child : list.getTags()) {
                if (containsProtectedKey(
                        child,
                        depth + 1,
                        includeKeyshopProvenance,
                        budget)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static final class TraversalBudget {
        private int remainingNodes = MAXIMUM_NBT_NODES;

        private boolean claimNode() {
            return remainingNodes-- > 0;
        }
    }
}
