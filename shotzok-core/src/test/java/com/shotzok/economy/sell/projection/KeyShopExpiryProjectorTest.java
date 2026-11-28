package com.shotzok.economy.sell.projection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.PacketEventsAPI;
import com.github.retrooper.packetevents.manager.server.ServerManager;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemLore;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.nbt.NBTByte;
import com.github.retrooper.packetevents.protocol.nbt.NBTCompound;
import com.github.retrooper.packetevents.protocol.nbt.NBTInt;
import com.github.retrooper.packetevents.protocol.nbt.NBTLong;
import com.github.retrooper.packetevents.protocol.nbt.NBTString;
import com.github.retrooper.packetevents.settings.PacketEventsSettings;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import com.shotzok.keyshop.expiry.KeyShopExpiryLineConfig;
import io.github.retrooper.packetevents.impl.netty.NettyManagerImpl;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class KeyShopExpiryProjectorTest {
    private static final String EXPIRES_AT_KEY =
            "shotzokcore:keyshop_provenance_expires_at";
    private static final String BLOCK_BUDGET_KEY =
            "shotzokcore:keyshop_provenance_block_budget";
    private static final String BLOCKS_USED_KEY =
            "shotzokcore:keyshop_provenance_blocks_used";
    private static final long NOW = 1_900_000_000_000L;
    private static final long HOUR = 3_600_000L;

    @BeforeAll
    static void installPacketEvents() {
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
    void theCountdownIsAppendedBelowTheItemsOwnLore() {
        Component flavour = Component.text("TREE DESTROYER");
        ItemStack source = timed(NOW + 23 * HOUR + 41 * 60_000L, flavour);

        ItemStack projected = projector().project(source);

        assertNotSame(source, projected);
        assertEquals(List.of(flavour), lore(source));
        assertEquals(2, lore(projected).size());
        assertEquals(flavour, lore(projected).get(0));
        assertEquals("⚠ Expires in 23h 41m", plain(lore(projected).get(1)));
    }

    @Test
    void theRealItemIsNeverMutated() {
        /*
         * The authoritative lore is hashed into the provenance template
         * fingerprint. If this projector ever wrote into its argument, every
         * mythic item would silently stop verifying - and the only symptom is
         * that it quietly becomes unsellable and unlistable.
         */
        ItemStack source = timed(NOW + HOUR, Component.text("MOUNTAIN BREAKER"));
        NBTCompound customDataBefore = customData(source).copy();

        projector().project(source);

        assertEquals(1, lore(source).size());
        assertEquals(customDataBefore.getTags(), customData(source).getTags());
    }

    @Test
    void anItemWithNoExpiryComesBackAsTheVerySameInstance() {
        /*
         * PacketItemWorthModule decides whether to re-encode an outbound packet
         * by comparing identity. Returning a copy for ordinary items would
         * re-serialize every window refresh on the player's connection thread.
         */
        KeyShopExpiryProjector projector = projector();
        ItemStack plain = ItemStack.builder().type(ItemTypes.STONE).amount(64).build();
        ItemStack signedForever = ItemStack.builder()
                .type(ItemTypes.NETHERITE_AXE)
                .amount(1)
                .component(ComponentTypes.CUSTOM_DATA, custom(
                        "shotzokcore:keyshop_provenance_product", new NBTString("axe")))
                .build();

        assertSame(plain, projector.project(plain));
        assertSame(signedForever, projector.project(signedForever));
        assertSame(ItemStack.EMPTY, projector.project(ItemStack.EMPTY));
        assertSame(null, projector.project(null));
    }

    @Test
    void aZeroOrNegativeTagMeansNeverExpiresRatherThanAlreadyExpired() {
        // Absent and zero are the same claim: gear issued before timed gear
        // existed has no tag at all, and must never sprout a countdown.
        KeyShopExpiryProjector projector = projector();

        assertSame(ItemStack.EMPTY, projector.project(ItemStack.EMPTY));
        ItemStack zero = timed(0L, Component.text("flavour"));
        assertSame(zero, projector.project(zero));
        ItemStack negative = timed(-1L, Component.text("flavour"));
        assertSame(negative, projector.project(negative));
    }

    @Test
    void anAlreadyLapsedExpiryCountsDownToZeroInsteadOfUpwards() {
        // Visible only in the gap between the expiry instant and the next time
        // something on the server actually looks at the item.
        ItemStack lapsed = timed(NOW - 5 * HOUR, Component.text("flavour"));

        assertEquals("⚠ Expires in 0s", plain(lore(projector().project(lapsed)).get(1)));
    }

    @Test
    void aDisabledLineLeavesTimedGearCompletelyUntouched() {
        ItemStack source = timed(NOW + HOUR, Component.text("flavour"));

        KeyShopExpiryProjector disabled = new KeyShopExpiryProjector(
                KeyShopExpiryLineConfig.disabled(), () -> NOW);

        assertSame(source, disabled.project(source));
    }

    @Test
    void theCountdownIsAddedToGearThatCarriesNoLoreOfItsOwn() {
        ItemStack bare = ItemStack.builder()
                .type(ItemTypes.NETHERITE_PICKAXE)
                .amount(1)
                .component(ComponentTypes.CUSTOM_DATA, custom(
                        EXPIRES_AT_KEY, new NBTLong(NOW + 2 * HOUR)))
                .build();

        assertEquals(List.of("⚠ Expires in 2h"), lore(projector().project(bare)).stream()
                .map(KeyShopExpiryProjectorTest::plain)
                .toList());
    }

    @Test
    void hostileCustomDataIsSkippedRatherThanThrowingOnTheConnectionThread() {
        // A packet listener that throws would drop the packet. Anything the
        // reader cannot make sense of simply gets no countdown.
        NBTCompound nested = new NBTCompound();
        NBTCompound deep = nested;
        for (int depth = 0; depth < 40; depth++) {
            NBTCompound child = new NBTCompound();
            deep.setTag("nested", child);
            deep = child;
        }
        deep.setTag(EXPIRES_AT_KEY, new NBTLong(NOW + HOUR));
        ItemStack buried = ItemStack.builder()
                .type(ItemTypes.NETHERITE_AXE)
                .amount(1)
                .component(ComponentTypes.CUSTOM_DATA, nested)
                .build();

        assertSame(buried, projector().project(buried));
    }

    @Test
    void aNonNumericExpiryTagIsIgnored() {
        ItemStack bogus = ItemStack.builder()
                .type(ItemTypes.NETHERITE_AXE)
                .amount(1)
                .component(ComponentTypes.CUSTOM_DATA, custom(
                        EXPIRES_AT_KEY, new NBTString("tomorrow")))
                .build();

        assertSame(bogus, projector().project(bogus));
    }

    @Test
    void aByteTaggedExpiryIsStillReadAsANumber() {
        // Paper writes persistent data with the type the caller asked for; the
        // reader accepts any numeric tag rather than assuming exactly a long.
        ItemStack odd = ItemStack.builder()
                .type(ItemTypes.NETHERITE_AXE)
                .amount(1)
                .component(ComponentTypes.CUSTOM_DATA, custom(
                        EXPIRES_AT_KEY, new NBTByte((byte) 100)))
                .build();

        assertEquals("⚠ Expires in 0s", plain(lore(projector().project(odd)).getFirst()));
    }

    @Test
    void theRemainingBlocksAreShownOnBudgetedGear() {
        Component flavour = Component.text("MOUNTAIN BREAKER");
        ItemStack source = budgeted(3500, 1234, flavour);

        ItemStack projected = projector().project(source);

        assertNotSame(source, projected);
        assertEquals(2, lore(projected).size());
        assertEquals(flavour, lore(projected).get(0));
        assertEquals("⚠ 2266 blocks left", plain(lore(projected).get(1)));
    }

    @Test
    void aFreshlyBoughtBudgetShowsItsFullSize() {
        // The tally is written at purchase precisely so the first look reads
        // "3500 blocks left" rather than nothing at all.
        ItemStack source = budgeted(3500, 0, Component.text("MOUNTAIN BREAKER"));

        assertEquals("⚠ 3500 blocks left", plain(lore(projector().project(source)).get(1)));
    }

    @Test
    void aSpentBudgetNeverRendersANegativeCount() {
        // The tally saturates server-side, but a tampered tag can still read
        // past the ceiling and must not produce "-40 blocks left".
        ItemStack source = budgeted(10, 50, Component.text("MOUNTAIN BREAKER"));

        assertEquals("⚠ 0 blocks left", plain(lore(projector().project(source)).get(1)));
    }

    @Test
    void gearCarryingBothLimitsShowsBoth() {
        /*
         * Hiding either one would make the other look like the only thing that
         * can end the item, which is exactly the surprise this line exists to
         * prevent.
         */
        ItemStack source = ItemStack.builder()
                .type(ItemTypes.NETHERITE_PICKAXE)
                .amount(1)
                .component(ComponentTypes.CUSTOM_DATA, limits(
                        NOW + 2 * HOUR, 3500, 500))
                .build();

        List<Component> projected = lore(projector().project(source));

        assertEquals(2, projected.size());
        assertEquals("⚠ Expires in 2h", plain(projected.get(0)));
        assertEquals("⚠ 3000 blocks left", plain(projected.get(1)));
    }

    @Test
    void anItemWithNeitherLimitIsReturnedUntouched() {
        ItemStack plain = ItemStack.builder()
                .type(ItemTypes.NETHERITE_PICKAXE)
                .amount(1)
                .build();

        // Identity is how PacketItemWorthModule decides a packet needs no
        // re-encoding at all, so this has to be the same object.
        assertSame(plain, projector().project(plain));
    }

    private static KeyShopExpiryProjector projector() {
        return new KeyShopExpiryProjector(KeyShopExpiryLineConfig.defaults(), () -> NOW);
    }

    private static ItemStack budgeted(int budget, int used, Component flavour) {
        return ItemStack.builder()
                .type(ItemTypes.NETHERITE_PICKAXE)
                .amount(1)
                .component(ComponentTypes.LORE, new ItemLore(List.of(flavour)))
                .component(ComponentTypes.CUSTOM_DATA, limits(0L, budget, used))
                .build();
    }

    private static NBTCompound limits(long expiresAtMillis, int budget, int used) {
        NBTCompound compound = new NBTCompound();
        if (expiresAtMillis > 0L) {
            compound.setTag(EXPIRES_AT_KEY, new NBTLong(expiresAtMillis));
        }
        if (budget > 0) {
            compound.setTag(BLOCK_BUDGET_KEY, new NBTInt(budget));
            compound.setTag(BLOCKS_USED_KEY, new NBTInt(used));
        }
        return compound;
    }

    private static ItemStack timed(long expiresAtMillis, Component flavour) {
        return ItemStack.builder()
                .type(ItemTypes.NETHERITE_AXE)
                .amount(1)
                .component(ComponentTypes.LORE, new ItemLore(List.of(flavour)))
                .component(ComponentTypes.CUSTOM_DATA, custom(
                        EXPIRES_AT_KEY, new NBTLong(expiresAtMillis)))
                .build();
    }

    private static NBTCompound custom(
            String key,
            com.github.retrooper.packetevents.protocol.nbt.NBT value
    ) {
        NBTCompound compound = new NBTCompound();
        compound.setTag(key, value);
        return compound;
    }

    private static List<Component> lore(ItemStack stack) {
        return stack.getComponent(ComponentTypes.LORE)
                .map(ItemLore::getLines)
                .orElse(List.of());
    }

    private static NBTCompound customData(ItemStack stack) {
        return stack.getComponent(ComponentTypes.CUSTOM_DATA)
                .orElseGet(NBTCompound::new);
    }

    private static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }
}
