package com.shotzok.economy.sell;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.PacketEventsAPI;
import com.github.retrooper.packetevents.manager.server.ServerManager;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.settings.PacketEventsSettings;
import io.github.retrooper.packetevents.impl.netty.NettyManagerImpl;
import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemContainerContents;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemLore;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.nbt.NBTCompound;
import com.github.retrooper.packetevents.protocol.nbt.NBTString;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.sell.projection.ItemWorthProjector;
import com.shotzok.economy.sell.projection.WorthProjectionContext;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

class ItemWorthProjectorTest {
    @BeforeAll
    static void installPaperRegistry() {
        PaperRegistryTestBootstrap.install();
        PacketEventsAPI<?> api = mock(PacketEventsAPI.class);
        ServerManager serverManager = mock(ServerManager.class);
        PacketEventsSettings settings = new PacketEventsSettings()
                .customResourceProvider(path -> PacketEventsAPI.class.getResourceAsStream(
                        path.startsWith("/") ? path : "/" + path));
        when(api.getServerManager()).thenReturn(serverManager);
        when(api.getSettings()).thenReturn(settings);
        when(api.getNettyManager()).thenReturn(new NettyManagerImpl());
        when(serverManager.getVersion()).thenReturn(ServerVersion.V_1_21_11);
        PacketEvents.setAPI(api);
    }

    @AfterAll
    static void clearPacketEvents() {
        PacketEvents.setAPI(null);
    }

    @Test
    void projectionUsesExactStackTotalOnceAndNeverMutatesTheSource() {
        ItemWorthProjector projector = projector(MoneyAmount.ofCents(41_625));
        Component genuineLore = Component.text("Genuine lore");
        ItemStack source = ItemStack.builder()
                .type(ItemTypes.STONE)
                .amount(64)
                .component(ComponentTypes.LORE, new ItemLore(List.of(genuineLore)))
                .build();

        ItemStack projected = projector.project(
                source,
                WorthProjectionContext.sellWorth());
        ItemStack projectedAgain = projector.project(
                projected,
                WorthProjectionContext.sellWorth());

        Component worth = Component.text("$26.6K", NamedTextColor.GREEN)
                .decoration(TextDecoration.ITALIC, false);
        assertNotSame(source, projected);
        assertEquals(List.of(genuineLore), lore(source));
        assertEquals(List.of(genuineLore, worth), lore(projected));
        assertEquals(List.of(genuineLore, worth), lore(projectedAgain));
        assertSame(projected, projectedAgain);
        assertFalse(customData(source).contains("shotzokcore:sell_worth_projection"));
        assertTrue(customData(projected).contains("shotzokcore:sell_worth_projection"));
    }

    @Test
    void suppressionAndUnknownItemsDoNotCloneOrChangeTheSource() {
        ItemWorthProjector projector = projector(MoneyAmount.ofCents(1));
        ItemStack stone = ItemStack.builder().type(ItemTypes.STONE).amount(1).build();
        ItemStack dirt = ItemStack.builder().type(ItemTypes.DIRT).amount(1).build();

        assertSame(stone, projector.project(
                stone,
                WorthProjectionContext.suppressed()));
        assertSame(dirt, projector.project(
                dirt,
                WorthProjectionContext.sellWorth()));
        assertSame(ItemStack.EMPTY, projector.project(
                ItemStack.EMPTY,
                WorthProjectionContext.sellWorth()));
    }

    @Test
    void listingContextReplacesValuationWithoutImplementingAuctionBehavior() {
        ItemWorthProjector projector = projector(MoneyAmount.ofCents(1));
        ItemStack source = ItemStack.builder().type(ItemTypes.STONE).amount(64).build();

        ItemStack projected = projector.project(
                source,
                WorthProjectionContext.listingPrice(MoneyAmount.ofCents(41_400_000)));

        assertEquals(
                List.of(Component.text("$414K", NamedTextColor.GREEN)
                        .decoration(TextDecoration.ITALIC, false)),
                lore(projected));
        assertEquals(List.of(), lore(source));
    }

    @Test
    void inboundSanitationRemovesOnlyThePacketProjectionFromAClone() {
        ItemWorthProjector projector = projector(MoneyAmount.ofCents(100));
        Component genuineLore = Component.text("Keep me");
        Component worth = Component.text("$999", NamedTextColor.GREEN)
                .decoration(TextDecoration.ITALIC, false);
        NBTCompound projection = new NBTCompound();
        projection.setTag(
                "shotzokcore:sell_worth_projection",
                new com.github.retrooper.packetevents.protocol.nbt.NBTByte(true));
        ItemStack inbound = ItemStack.builder()
                .type(ItemTypes.STONE)
                .amount(1)
                .component(ComponentTypes.LORE, new ItemLore(List.of(genuineLore, worth)))
                .component(ComponentTypes.CUSTOM_DATA, projection)
                .build();

        ItemStack sanitized = projector.sanitizeCreativeInbound(inbound);

        assertNotSame(inbound, sanitized);
        assertEquals(List.of(genuineLore, worth), lore(inbound));
        assertEquals(List.of(genuineLore), lore(sanitized));
    }

    @Test
    void genuinePriceShapedLoreWithoutProjectionMarkerIsPreserved() {
        ItemWorthProjector projector = projector(MoneyAmount.ofCents(100));
        Component genuine = Component.text("$999", NamedTextColor.GREEN)
                .decoration(TextDecoration.ITALIC, false);
        ItemStack inbound = ItemStack.builder()
                .type(ItemTypes.STONE)
                .amount(1)
                .component(ComponentTypes.LORE, new ItemLore(List.of(genuine)))
                .build();

        assertSame(inbound, projector.sanitizeCreativeInbound(inbound));
        assertEquals(List.of(genuine), lore(inbound));
    }

    @Test
    void creativeEchoStripsThePacketOnlyMarkerWithoutTouchingUnrelatedCustomData() {
        ItemWorthProjector projector = projector(MoneyAmount.ofCents(100));
        NBTCompound customData = new NBTCompound();
        customData.setTag("another-plugin:data", new NBTString("keep"));
        ItemStack source = ItemStack.builder()
                .type(ItemTypes.STONE)
                .amount(1)
                .component(ComponentTypes.CUSTOM_DATA, customData)
                .build();

        ItemStack projected = projector.project(
                source,
                WorthProjectionContext.sellWorth());
        ItemStack sanitized = projector.sanitizeCreativeInbound(projected);

        assertTrue(customData(projected).contains("shotzokcore:sell_worth_projection"));
        assertFalse(customData(sanitized).contains("shotzokcore:sell_worth_projection"));
        assertTrue(customData(sanitized).contains("another-plugin:data"));
        assertFalse(customData(source).contains("shotzokcore:sell_worth_projection"));
    }

    @Test
    void anOrdinaryCursorItemIsPassedThroughUntouched() {
        // Nothing to sanitize and no worth line, so the client receives exactly
        // what the server holds. That identity is what the client's inventory
        // prediction reconciles against.
        ItemWorthProjector projector = projector(MoneyAmount.ofCents(100));
        ItemStack plain = ItemStack.builder()
                .type(ItemTypes.STONE)
                .amount(1)
                .build();

        assertSame(plain, projector.projectSellCursor(plain));
        assertEquals(List.of(), lore(projector.projectSellCursor(plain)));
    }

    @Test
    void protectedSellControlDataSuppressesDisplayAndIsRejectedInbound() {
        ItemWorthProjector projector = projector(MoneyAmount.ofCents(100));
        NBTCompound pdc = new NBTCompound();
        pdc.setTag("shotzokcore:sell_ui_control", new NBTString("1"));
        pdc.setTag("another-plugin:data", new NBTString("keep"));
        NBTCompound customData = new NBTCompound();
        customData.setTag("PublicBukkitValues", pdc);
        ItemStack protectedItem = ItemStack.builder()
                .type(ItemTypes.STONE)
                .amount(1)
                .component(ComponentTypes.CUSTOM_DATA, customData)
                .build();

        assertSame(protectedItem, projector.project(
                protectedItem,
                WorthProjectionContext.sellWorth()));
        assertTrue(projector.containsProtectedServerMarker(protectedItem));

        ItemStack visibleCursor = projector.projectSellCursor(protectedItem);
        NBTCompound visiblePdc = (NBTCompound) customData(visibleCursor)
                .getTagOrNull("PublicBukkitValues");

        assertNotSame(protectedItem, visibleCursor);
        assertTrue(projector.containsProtectedServerMarker(protectedItem));
        assertFalse(projector.containsProtectedServerMarker(visibleCursor));
        assertFalse(visiblePdc.contains("shotzokcore:sell_ui_control"));
        assertTrue(visiblePdc.contains("another-plugin:data"));
        // The cursor is sanitized but never given a worth line. A carried item
        // shows no tooltip, and projecting it made the client's predicted item
        // disagree with the server's, leaving a phantom stack on the pointer
        // while spam-clicking.
        assertEquals(List.of(), lore(visibleCursor));

        NBTCompound ordinaryPdc = new NBTCompound();
        ordinaryPdc.setTag("another-plugin:data", new NBTString("keep"));
        NBTCompound ordinaryData = new NBTCompound();
        ordinaryData.setTag("PublicBukkitValues", ordinaryPdc);
        ItemStack ordinaryStack = ItemStack.builder()
                .type(ItemTypes.STONE)
                .amount(1)
                .component(ComponentTypes.CUSTOM_DATA, ordinaryData)
                .build();
        // Compared against the unprojected stack: once the private marker is
        // stripped, a cursor item is indistinguishable from an ordinary one,
        // because the cursor never receives a worth line.
        assertEquals(ordinaryStack.getComponents(), visibleCursor.getComponents());
    }

    @Test
    void clearlyIneligibleNamedAndNonEmptyContainerItemsHaveNoSellProjection() {
        ItemWorthProjector projector = projector(MoneyAmount.ofCents(100));
        ItemStack renamed = ItemStack.builder()
                .type(ItemTypes.STONE)
                .amount(1)
                .component(ComponentTypes.CUSTOM_NAME, Component.text("Renamed"))
                .build();
        ItemStack nested = ItemStack.builder()
                .type(ItemTypes.STONE)
                .amount(1)
                .build();
        ItemStack nonEmptyContainer = ItemStack.builder()
                .type(ItemTypes.STONE)
                .amount(1)
                .component(
                        ComponentTypes.CONTAINER,
                        new ItemContainerContents(List.of(nested)))
                .build();

        assertSame(renamed, projector.project(
                renamed,
                WorthProjectionContext.sellWorth()));
        assertSame(nonEmptyContainer, projector.project(
                nonEmptyContainer,
                WorthProjectionContext.sellWorth()));
    }

    @Test
    void namedItemWithKeyshopProvenanceShapeCanReceiveAdvisoryProjection() {
        ItemWorthProjector projector = projector(MoneyAmount.ofCents(100));
        NBTCompound pdc = new NBTCompound();
        pdc.setTag(
                "shotzokcore:keyshop_provenance_version",
                new NBTString("1"));
        NBTCompound customData = new NBTCompound();
        customData.setTag("PublicBukkitValues", pdc);
        ItemStack keyshopShape = ItemStack.builder()
                .type(ItemTypes.STONE)
                .amount(1)
                .component(ComponentTypes.CUSTOM_NAME, Component.text("Keyshop"))
                .component(ComponentTypes.CUSTOM_DATA, customData)
                .build();

        assertNotSame(keyshopShape, projector.project(
                keyshopShape,
                WorthProjectionContext.sellWorth()));
    }

    @Test
    void oversizedUntrustedCustomDataFailsClosedWithinTheTraversalBudget() {
        ItemWorthProjector projector = projector(MoneyAmount.ofCents(100));
        NBTCompound oversized = new NBTCompound();
        for (int index = 0; index <= 256; index++) {
            oversized.setTag("entry_" + index, new NBTString("value"));
        }
        ItemStack incoming = ItemStack.builder()
                .type(ItemTypes.STONE)
                .amount(1)
                .component(ComponentTypes.CUSTOM_DATA, oversized)
                .build();

        assertTrue(projector.containsProtectedServerMarker(incoming));
        assertSame(incoming, projector.project(
                incoming,
                WorthProjectionContext.sellWorth()));
    }

    @Test
    void anItemItLeavesAloneComesBackAsTheVerySameInstance() {
        /*
         * PacketItemWorthModule decides whether to re-encode an outbound
         * inventory packet by comparing identity against what it sent in. If
         * this ever starts returning a copy, every window refresh would be
         * re-serialized on the player's connection thread again - correct, but
         * the single-player lag this identity check removed would come back.
         */
        ItemWorthProjector projector = projector(MoneyAmount.ofCents(100));
        ItemStack unpriced = ItemStack.builder()
                .type(ItemTypes.DIAMOND)
                .amount(1)
                .build();

        assertSame(unpriced, projector.project(
                unpriced,
                WorthProjectionContext.sellWorth()));
        assertSame(unpriced, projector.projectSellCursor(unpriced));
        assertSame(unpriced, projector.sanitizeCreativeInbound(unpriced));
    }

    @Test
    void withoutSellTheSecurityCheckStillWorksButNoWorthLineIsDrawn() {
        /*
         * The shape packet projection runs in when Sell is unavailable and the
         * listener exists only for the timed-gear countdown. Two things must
         * hold: no worth line anywhere, and the creative-inventory check must
         * still reject authenticated item data. Losing the second one while
         * Sell happens to be down would open a creative dupe.
         */
        ItemWorthProjector withoutSell = new ItemWorthProjector(
                SellPriceSnapshot.empty(),
                "",
                new SellWorthProjectionConfig(
                        false, SellWorthProjectionConfig.WORTH_PLACEHOLDER));

        NBTCompound pdc = new NBTCompound();
        pdc.setTag("shotzokcore:sell_ui_control", new NBTString("control"));
        NBTCompound customData = new NBTCompound();
        customData.setTag("PublicBukkitValues", pdc);
        ItemStack protectedItem = ItemStack.builder()
                .type(ItemTypes.STONE)
                .amount(1)
                .component(ComponentTypes.CUSTOM_DATA, customData)
                .build();
        ItemStack ordinary = ItemStack.builder()
                .type(ItemTypes.STONE)
                .amount(64)
                .build();

        assertTrue(withoutSell.containsProtectedServerMarker(protectedItem));
        // Priced elsewhere, but this catalogue has no prices at all.
        assertSame(ordinary, withoutSell.project(
                ordinary, WorthProjectionContext.sellWorth()));
        assertEquals(List.of(), lore(withoutSell.project(
                ordinary, WorthProjectionContext.sellWorth())));
    }

    @Test
    void anEmptyCatalogueRefusesEveryMaterialRatherThanPricingItAtZero() {
        SellPriceSnapshot empty = SellPriceSnapshot.empty();

        assertEquals(Map.of(), empty.unitPrices());
        assertThrows(
                IllegalArgumentException.class,
                () -> empty.unitPrice(Material.STONE));
    }

    private ItemWorthProjector projector(MoneyAmount stoneUnitPrice) {
        EnumMap<Material, MoneyAmount> prices = new EnumMap<>(Material.class);
        prices.put(Material.STONE, stoneUnitPrice);
        return new ItemWorthProjector(
                new SellPriceSnapshot(prices, "0".repeat(64)),
                "$");
    }

    private List<Component> lore(ItemStack stack) {
        return stack.getComponent(ComponentTypes.LORE)
                .map(ItemLore::getLines)
                .orElse(List.of());
    }

    private NBTCompound customData(ItemStack stack) {
        return stack.getComponent(ComponentTypes.CUSTOM_DATA)
                .orElseGet(NBTCompound::new);
    }
}
