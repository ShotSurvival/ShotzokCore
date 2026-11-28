package com.shotzok.economy.sell.projection;

import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemLore;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.nbt.NBT;
import com.github.retrooper.packetevents.protocol.nbt.NBTCompound;
import com.github.retrooper.packetevents.protocol.nbt.NBTList;
import com.shotzok.keyshop.expiry.KeyShopExpiryLineConfig;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.function.LongSupplier;
import net.kyori.adventure.text.Component;

/**
 * Adds the live countdown to timed Keyshop gear, in the packet only.
 *
 * <p>Pure PacketEvents stack, exactly like {@link ItemWorthProjector}: it never
 * receives a Bukkit ItemStack and never touches the authoritative item. That is
 * a hard requirement rather than a style choice - the real lore is hashed into
 * the provenance template fingerprint, so writing a countdown into it would
 * invalidate the signature on every tick and silently stop the gear being
 * sellable or listable.
 *
 * <p>The expiry is read straight from the outbound item's custom data without
 * re-checking the HMAC. That is safe here because the bytes being read are the
 * ones the server itself is about to send, so there is nothing for a client to
 * forge, and because the line is presentation only. Every decision that
 * actually destroys or refuses an item goes through the signature-verifying
 * {@code KeyShopProvenanceService} on the server side instead.
 */
public final class KeyShopExpiryProjector {
    /**
     * Paper writes persistent data container entries into the item's custom
     * data under their full {@code namespace:key} name.
     */
    private static final String EXPIRES_AT_KEY =
            "shotzokcore:keyshop_provenance_expires_at";
    private static final String BLOCK_BUDGET_KEY =
            "shotzokcore:keyshop_provenance_block_budget";
    private static final String BLOCKS_USED_KEY =
            "shotzokcore:keyshop_provenance_blocks_used";
    private static final int MAXIMUM_NBT_DEPTH = 4;
    private static final int MAXIMUM_NBT_NODES = 256;
    private static final int MAXIMUM_COMPOUND_ENTRIES = 256;
    private static final int MAXIMUM_LIST_ENTRIES = 256;

    private final KeyShopExpiryLineConfig config;
    private final LongSupplier clock;

    public KeyShopExpiryProjector(KeyShopExpiryLineConfig config) {
        this(config, System::currentTimeMillis);
    }

    KeyShopExpiryProjector(KeyShopExpiryLineConfig config, LongSupplier clock) {
        this.config = Objects.requireNonNull(config, "config");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Appends the countdown when this stack carries a Keyshop expiry.
     *
     * <p>Returns the argument unchanged when there is nothing to add, so
     * {@code PacketItemWorthModule} can keep using identity to decide whether a
     * packet needs re-encoding at all.
     */
    public ItemStack project(ItemStack source) {
        if (!config.enabled()
                || source == null
                || source.isEmpty()
                || source.getAmount() <= 0) {
            return source;
        }
        Claims claims;
        try {
            claims = claims(source);
        } catch (RuntimeException exception) {
            // Unreadable or hostile custom data is simply not annotated. The
            // item is still delivered to the client untouched.
            return source;
        }
        if (claims == null) {
            return source;
        }

        List<Component> added = new ArrayList<>(2);
        if (claims.expiresAtMillis() > 0L) {
            added.add(config.renderRemaining(claims.expiresAtMillis() - clock.getAsLong()));
        }
        if (claims.blockBudget() > 0L) {
            added.add(config.renderBlocks((int) Math.max(
                    0L, claims.blockBudget() - claims.blocksUsed())));
        }
        if (added.isEmpty()) {
            return source;
        }

        ItemStack copy = source.copy();
        List<Component> lines = new ArrayList<>(
                copy.getComponent(ComponentTypes.LORE)
                        .map(ItemLore::getLines)
                        .orElse(List.of()));
        lines.addAll(added);
        copy.setComponent(ComponentTypes.LORE, new ItemLore(List.copyOf(lines)));
        return copy;
    }

    /**
     * Reads the signed expiry instant, if this stack carries one.
     *
     * <p>The lookup walks a bounded depth rather than only the top level so the
     * countdown does not silently disappear if Paper ever nests persistent data
     * differently. Depth, node and width budgets keep a deliberately deep or
     * wide payload from costing anything on the connection thread.
     */
    private Claims claims(ItemStack stack) {
        NBTCompound customData =
                stack.getComponent(ComponentTypes.CUSTOM_DATA).orElse(null);
        if (customData == null) {
            return null;
        }
        Claims found = new Claims();
        collect(customData, 0, new TraversalBudget(), found);
        // A zero or negative tag means "no limit of that kind"; only a real
        // instant or budget is a claim worth rendering.
        return found.expiresAtMillis() > 0L || found.blockBudget() > 0L
                ? found
                : null;
    }

    /**
     * Collects every limit tag in one walk.
     *
     * <p>Walked together rather than once per tag: this runs per item per
     * packet on the connection thread, and three separate traversals of the
     * same tree would cost three times as much for the same answer. Stops
     * early once every tag is accounted for.
     */
    private void collect(NBT value, int depth, TraversalBudget budget, Claims into) {
        if (value == null
                || depth > MAXIMUM_NBT_DEPTH
                || into.complete()
                || !budget.claimNode()) {
            return;
        }
        if (value instanceof NBTCompound compound) {
            if (compound.size() > MAXIMUM_COMPOUND_ENTRIES) {
                return;
            }
            into.accept(compound);
            if (into.complete()) {
                return;
            }
            for (Map.Entry<String, NBT> entry : compound.getTags().entrySet()) {
                collect(entry.getValue(), depth + 1, budget, into);
                if (into.complete()) {
                    return;
                }
            }
        } else if (value instanceof NBTList<?> list) {
            if (list.size() > MAXIMUM_LIST_ENTRIES) {
                return;
            }
            for (NBT child : list.getTags()) {
                collect(child, depth + 1, budget, into);
                if (into.complete()) {
                    return;
                }
            }
        }
    }

    /** The limit tags found on an outbound stack, in packet form. */
    private static final class Claims {
        private long expiresAtMillis;
        private long blockBudget;
        private long blocksUsed;
        private boolean sawExpiry;
        private boolean sawBudget;
        private boolean sawUsed;

        private void accept(NBTCompound compound) {
            if (!sawExpiry) {
                Number value = compound.getNumberTagValueOrNull(EXPIRES_AT_KEY);
                if (value != null) {
                    expiresAtMillis = value.longValue();
                    sawExpiry = true;
                }
            }
            if (!sawBudget) {
                Number value = compound.getNumberTagValueOrNull(BLOCK_BUDGET_KEY);
                if (value != null) {
                    blockBudget = value.longValue();
                    sawBudget = true;
                }
            }
            if (!sawUsed) {
                Number value = compound.getNumberTagValueOrNull(BLOCKS_USED_KEY);
                if (value != null) {
                    blocksUsed = Math.max(0L, value.longValue());
                    sawUsed = true;
                }
            }
        }

        private boolean complete() {
            return sawExpiry && sawBudget && sawUsed;
        }

        private long expiresAtMillis() {
            return expiresAtMillis;
        }

        private long blockBudget() {
            return blockBudget;
        }

        private long blocksUsed() {
            return blocksUsed;
        }
    }

    private static final class TraversalBudget {
        private int remainingNodes = MAXIMUM_NBT_NODES;

        private boolean claimNode() {
            return remainingNodes-- > 0;
        }
    }
}
