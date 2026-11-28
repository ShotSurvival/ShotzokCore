package com.shotzok.economy.sell.projection;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientCreativeInventoryAction;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetCursorItem;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWindowItems;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.sell.SellClientReservationView;
import com.shotzok.economy.sell.SellPriceSnapshot;
import com.shotzok.economy.sell.SellWorthProjectionConfig;
import com.shotzok.economy.sell.ShotzokSellModule;
import com.shotzok.keyshop.expiry.KeyShopExpiryLineConfig;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;

/**
 * Optional PacketEvents adapter. This class is loaded reflectively only when
 * PacketEvents is installed and initialized.
 */
public final class PacketItemWorthModule implements AutoCloseable {
    private static final int MAXIMUM_DIAGNOSTICS = 10;

    private final ShotzokCorePlugin plugin;
    private final ShotzokSellModule sellModule;
    private final ItemWorthProjector projector;
    private final KeyShopExpiryProjector expiryProjector;
    private final AtomicInteger diagnostics = new AtomicInteger();
    private final Listener listener = new Listener();
    private final boolean projectOutbound;
    private boolean registered;

    /**
     * @param sellModule the Sell module, or null when Sell is unavailable and
     *                   this listener exists only for the timed-gear countdown
     * @param prices     the current catalogue, or null alongside a null
     *                   {@code sellModule}
     */
    public PacketItemWorthModule(
            ShotzokCorePlugin plugin,
            ShotzokSellModule sellModule,
            SellPriceSnapshot prices,
            String symbol,
            KeyShopExpiryLineConfig expiryLine
    ) {
        this(plugin, sellModule, prices, symbol, expiryLine, true);
    }

    /**
     * @param projectOutbound false when neither the worth line nor the
     *                        countdown is wanted: outbound packets then pass
     *                        through untouched, while the inbound creative
     *                        security check stays registered regardless
     */
    public PacketItemWorthModule(
            ShotzokCorePlugin plugin,
            ShotzokSellModule sellModule,
            SellPriceSnapshot prices,
            String symbol,
            KeyShopExpiryLineConfig expiryLine,
            boolean projectOutbound
    ) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.sellModule = sellModule;
        this.projectOutbound = projectOutbound;
        /*
         * Built even with no Sell module behind it. The worth line needs Sell,
         * but the creative-inventory security check on this same listener does
         * not, and it must keep rejecting packets that carry authenticated
         * item data whether or not /sell happens to be up.
         */
        this.projector = sellModule == null
                ? new ItemWorthProjector(
                        SellPriceSnapshot.empty(),
                        "",
                        new SellWorthProjectionConfig(
                                false, SellWorthProjectionConfig.WORTH_PLACEHOLDER))
                : new ItemWorthProjector(prices, symbol, sellModule.worthProjection());
        this.expiryProjector = new KeyShopExpiryProjector(
                Objects.requireNonNull(expiryLine, "expiryLine"));
        if (PacketEvents.getAPI() == null || !PacketEvents.getAPI().isInitialized()) {
            throw new IllegalStateException("PacketEvents is not initialized.");
        }
        PacketEvents.getAPI().getEventManager().registerListener(listener);
        registered = true;
    }

    @Override
    public void close() {
        if (registered && PacketEvents.getAPI() != null) {
            PacketEvents.getAPI().getEventManager().unregisterListener(listener);
            registered = false;
        }
    }

    /**
     * The worth line first, then the countdown, so timed gear reads
     * "&lt;flavour&gt; / worth / expires in". Both projectors return their
     * argument unchanged when they have nothing to add, which keeps
     * {@link #differs} an exact identity test.
     *
     * @param sellActive whether the worth line can be drawn at all; the
     *                   countdown is drawn either way, because gear expires
     *                   and wears out whether or not Sell and Money are up
     */
    private ItemStack project(ItemStack source, boolean sellActive) {
        ItemStack worth = sellActive
                ? projector.project(source, WorthProjectionContext.sellWorth())
                : source;
        return expiryProjector.project(worth);
    }

    /**
     * Whether the Sell worth line can be drawn right now.
     *
     * <p>Deliberately not a gate on the whole listener. Destruction of timed
     * gear is unconditional, so a countdown that disappears whenever Sell or
     * Money is down would let an item run out with no visible warning - and
     * the Auction House no-refund rule is justified by that countdown being
     * on the item.
     */
    private boolean sellActive() {
        return sellModule != null && plugin.moneyReady();
    }

    /**
     * Whether the projection actually rewrote anything.
     *
     * <p>The projector and {@link SellInventoryMask} both return their argument
     * unchanged when they have nothing to do, so identity is an exact test.
     * Re-encoding regardless made every window refresh re-serialize a full
     * inventory on the player's connection thread even when not one stack was
     * worth anything, which showed up as lag for that player alone.
     */
    private static boolean differs(List<ItemStack> before, List<ItemStack> after) {
        if (before.size() != after.size()) {
            return true;
        }
        for (int index = 0; index < before.size(); index++) {
            if (before.get(index) != after.get(index)) {
                return true;
            }
        }
        return false;
    }

    /** The only outbound packets this listener rewrites. */
    static boolean projectable(PacketTypeCommon packetType) {
        return packetType == PacketType.Play.Server.WINDOW_ITEMS
                || packetType == PacketType.Play.Server.SET_SLOT
                || packetType == PacketType.Play.Server.SET_CURSOR_ITEM
                || packetType == PacketType.Play.Server.SET_PLAYER_INVENTORY;
    }

    private void diagnostic(String operation, Throwable failure) {
        if (diagnostics.incrementAndGet() <= MAXIMUM_DIAGNOSTICS) {
            plugin.getLogger().log(
                    Level.WARNING,
                    "Packet-only item worth projection skipped " + operation
                            + " because the protocol stack could not be transformed safely.",
                    failure);
        }
    }

    private final class Listener extends PacketListenerAbstract {
        @Override
        public void onPacketSend(PacketSendEvent event) {
            if (!projectOutbound || !projectable(event.getPacketType())) {
                // Every outbound packet (chunks, light, entities) passes through
                // here on the connection thread: leave before any lookup.
                return;
            }
            boolean sellActive = sellActive();
            try {
                java.util.UUID playerId = event.getUser().getUUID();
                // Geyser compares item components when predicting stack merges.
                // Stack-total worth lore differs with quantity and from the plain
                // cursor. Keep all slots/cursor authoritative while Bedrock Sell
                // is open. This only skips outbound cosmetics; inbound creative
                // validation below remains unconditional.
                if (playerId != null && sellModule != null
                        && sellModule.bedrockSellView(playerId)) {
                    return;
                }
                // Null when Sell is not active, which makes every
                // SellInventoryMask call a pass-through.
                SellClientReservationView sellView =
                        playerId == null || !sellActive
                                ? null
                                : sellModule.clientReservationView(playerId).orElse(null);
                if (event.getPacketType() == PacketType.Play.Server.WINDOW_ITEMS) {
                    WrapperPlayServerWindowItems wrapper =
                            new WrapperPlayServerWindowItems(event);
                    List<ItemStack> original = wrapper.getItems();
                    List<ItemStack> visible = SellInventoryMask.windowItems(
                            original,
                            wrapper.getWindowId(),
                            sellView);
                    List<ItemStack> projected = visible.stream()
                            .map(stack -> project(stack, sellActive))
                            .collect(java.util.stream.Collectors.toCollection(
                                    ArrayList::new));
                    boolean changed = differs(original, projected);
                    ItemStack carried = wrapper.getCarriedItem().orElse(null);
                    if (carried != null) {
                        ItemStack projectedCarried = projectCursor(carried, sellView);
                        if (projectedCarried != carried) {
                            wrapper.setCarriedItem(projectedCarried);
                            changed = true;
                        }
                    }
                    if (changed) {
                        wrapper.setItems(projected);
                        event.markForReEncode(true);
                    }
                } else if (event.getPacketType() == PacketType.Play.Server.SET_SLOT) {
                    WrapperPlayServerSetSlot wrapper = new WrapperPlayServerSetSlot(event);
                    ItemStack original = wrapper.getItem();
                    ItemStack projected = wrapper.getWindowId() == -1 && wrapper.getSlot() == -1
                            ? projectCursor(original, sellView)
                            : project(SellInventoryMask.containerSlot(
                            original,
                            wrapper.getWindowId(),
                            wrapper.getSlot(),
                            sellView), sellActive);
                    if (projected != original) {
                        wrapper.setItem(projected);
                        event.markForReEncode(true);
                    }
                } else if (event.getPacketType() == PacketType.Play.Server.SET_CURSOR_ITEM) {
                    WrapperPlayServerSetCursorItem wrapper =
                            new WrapperPlayServerSetCursorItem(event);
                    ItemStack original = wrapper.getStack();
                    ItemStack projected = projectCursor(original, sellView);
                    if (projected != original) {
                        wrapper.setStack(projected);
                        event.markForReEncode(true);
                    }
                } else if (event.getPacketType()
                        == PacketType.Play.Server.SET_PLAYER_INVENTORY) {
                    WrapperPlayServerSetPlayerInventory wrapper =
                            new WrapperPlayServerSetPlayerInventory(event);
                    ItemStack original = wrapper.getStack();
                    ItemStack projected = project(SellInventoryMask.playerInventorySlot(
                            original,
                            wrapper.getSlot(),
                            sellView), sellActive);
                    if (projected != original) {
                        wrapper.setStack(projected);
                        event.markForReEncode(true);
                    }
                }
            } catch (RuntimeException | LinkageError failure) {
                diagnostic("an outbound inventory packet", failure);
            }
        }

        @Override
        public void onPacketReceive(PacketReceiveEvent event) {
            if (event.getPacketType()
                    != PacketType.Play.Client.CREATIVE_INVENTORY_ACTION) {
                return;
            }
            try {
                WrapperPlayClientCreativeInventoryAction wrapper =
                        new WrapperPlayClientCreativeInventoryAction(event);
                ItemStack incoming = wrapper.getItemStack();
                if (projector.containsProtectedServerMarker(incoming)) {
                    event.setCancelled(true);
                    if (diagnostics.incrementAndGet() <= MAXIMUM_DIAGNOSTICS) {
                        plugin.getLogger().warning(
                                "SECURITY: rejected a creative inventory packet carrying "
                                        + "ShotzokCore server-authenticated/private item data.");
                    }
                    return;
                }
                ItemStack sanitized = projector.sanitizeCreativeInbound(incoming);
                if (sanitized != incoming) {
                    wrapper.setItemStack(sanitized);
                    event.markForReEncode(true);
                }
            } catch (RuntimeException | LinkageError failure) {
                event.setCancelled(true);
                diagnostic("an inbound creative inventory packet", failure);
            }
        }
    }

    /**
     * The cursor is never given a worth line. A carried item shows no tooltip,
     * so the line is invisible there anyway, while the mismatch it creates
     * between the client's predicted item and the server's authoritative one
     * is what leaves a phantom stack on the pointer during rapid clicking.
     * Sanitizing still happens: projectSellCursor strips the private Sell
     * marker, and a non-Sell cursor item is passed through untouched.
     */
    private ItemStack projectCursor(
            ItemStack source,
            SellClientReservationView sellView
    ) {
        return sellView == null
                ? source
                : projector.projectSellCursor(source);
    }
}
