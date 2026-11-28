package com.shotzok.tpa;

import static com.shotzok.configdesign.C1ConfigTestSupport.canonicalizeLore;
import static com.shotzok.configdesign.C1ConfigTestSupport.canonicalizeMessages;
import static com.shotzok.configdesign.C1ConfigTestSupport.leaves;
import static com.shotzok.configdesign.C1ConfigTestSupport.parse;
import static com.shotzok.configdesign.C1ConfigTestSupport.productionTemplate;
import static com.shotzok.configdesign.C1ConfigTestSupport.resource;
import static com.shotzok.configdesign.C1ConfigTestSupport.sha256;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.core.ConfigMergePolicy;
import com.shotzok.core.OwnerConfigProfile;
import com.shotzok.core.StrictYamlConfigLoader;
import com.shotzok.core.message.ConfiguredMessage;
import com.shotzok.core.message.ConfiguredMessageAdapter;
import com.shotzok.core.message.MessageDelivery;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class TpaCanonicalConfigTest {
    private static final String SOURCE = "config-design/c1/source/tpa.yml.gz";

    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void reviewedProductionSnapshotAndCanonicalOutputsAreExact() throws Exception {
        byte[] source = resource(SOURCE);
        byte[] bundled = resource("tpa.yml");
        byte[] production = productionTemplate("tpa.yml");

        assertEquals(
                "00DBF111D79D9122E0F5FB3D551FCA5D13C7BAA612426202AAFB5081488BC29D",
                sha256(source));
        assertArrayEquals(bundled, production);

        YamlConfiguration expected = parse("production source tpa", source);
        YamlConfiguration canonical = parse("canonical tpa", production);
        canonicalizeMessages(expected, true);
        canonicalizeLore(expected, true);
        removeWarmupAdditions(canonical);
        assertEquals(leaves(expected), leaves(canonical));
    }

    @Test
    void legacyCurrentAndCanonicalShapesValidateWithoutMutation() throws Exception {
        YamlConfiguration legacy = parse("legacy tpa", resource(SOURCE));
        String legacyBefore = legacy.saveToString();
        ShotzokTpaPlugin.validateConfig(legacy);
        assertEquals(legacyBefore, legacy.saveToString());
        assertEquals(
                List.of(),
                legacy.getStringList("outgoing-confirm-gui.cancel-item.lore"));
        assertEquals(
                "",
                legacy.getStringList("composer-fallback.direction-item.lore").get(1));

        YamlConfiguration current = parse("current tpa", resource(SOURCE));
        String sent = current.getString("messages.sent-tpa");
        current.set("messages.sent-tpa", null);
        current.set("messages.sent-tpa.text", sent);
        current.set("sounds.request-sent", "UI_BUTTON_CLICK");
        ShotzokTpaPlugin.validateConfig(current);

        YamlConfiguration canonical = parse(
                "canonical tpa", productionTemplate("tpa.yml"));
        String canonicalBefore = canonical.saveToString();
        ShotzokTpaPlugin.validateConfig(canonical);
        assertEquals(canonicalBefore, canonical.saveToString());
        assertEquals(
                " ",
                canonical.getStringList("composer-fallback.direction-item.lore").get(1));
    }

    @Test
    void everyBehaviorGuiSafetyMessageAndSoundValueIsPreserved() throws Exception {
        YamlConfiguration source = parse("production source tpa", resource(SOURCE));
        YamlConfiguration canonical = parse(
                "canonical tpa", productionTemplate("tpa.yml"));
        canonicalizeMessages(source, true);
        canonicalizeLore(source, true);

        YamlConfiguration preserved = parse(
                "canonical tpa without warmup additions",
                productionTemplate("tpa.yml"));
        removeWarmupAdditions(preserved);
        assertEquals(leaves(source), leaves(preserved));
        assertEquals(5, canonical.getInt("teleport.warmup-seconds"));
        assertEquals("ACTION_BAR",
                canonical.getString("messages.warmup.delivery"));
        assertEquals(0D, canonical.getDouble("economy.request-cost"));
        assertEquals(360, canonical.getInt("requests.expire-seconds"));
        assertEquals(
                5,
                ((Number) canonical.getMapList("cooldown.permission-rules")
                        .getFirst().get("seconds")).intValue());
        assertEquals("&c⚠ UNSAFE", canonical.getString("safety.unsafe-accept-lore"));
    }

    private static void removeWarmupAdditions(YamlConfiguration config) {
        config.set("teleport", null);
        for (String key : List.of(
                "warmup",
                "warmup-cancelled-movement",
                "warmup-cancelled-damage",
                "warmup-cancelled-offline",
                "already-teleporting")) {
            config.set("messages." + key, null);
        }
        // The per-second warmup tick, matching homes and spawn.
        config.set("sounds.countdown", null);
        // The immutable source deliberately carried an empty acceptance line.
        config.set("messages.accepted-target.text", "");
    }

    @Test
    void canonicalDeliveriesPreserveClickableChatAndActionBarSafety() throws Exception {
        YamlConfiguration canonical = parse(
                "canonical tpa", productionTemplate("tpa.yml"));
        ConfiguredMessage incoming = ConfiguredMessageAdapter.read(
                canonical, "messages.incoming-tpa", MessageDelivery.ACTION_BAR);
        ConfiguredMessage sent = ConfiguredMessageAdapter.read(
                canonical, "messages.sent-tpa", MessageDelivery.CHAT);
        ConfiguredMessage accepted = ConfiguredMessageAdapter.read(
                canonical, "messages.accepted-target", MessageDelivery.CHAT);

        assertEquals(MessageDelivery.CHAT, incoming.delivery());
        assertEquals(MessageDelivery.ACTION_BAR, sent.delivery());
        assertEquals(MessageDelivery.ACTION_BAR, accepted.delivery());
        assertTrue(accepted.sendsPacket());
        assertEquals("&aTeleport request accepted", accepted.text());
        assertEquals(
                TpaMessagePolicy.Delivery.ACTION_BAR,
                TpaMessagePolicy.playerDelivery(false, true));
    }

    @Test
    void shippedEmptyAcceptFeedbackMigratesWithoutOverwritingOwnerText()
            throws Exception {
        YamlConfiguration canonical = parse(
                "canonical tpa", productionTemplate("tpa.yml"));
        canonical.set("messages.accepted-target.text", "");
        assertTrue(ShotzokTpaPlugin.migrateAcceptedTargetMessage(canonical));
        assertEquals("&aTeleport request accepted",
                canonical.getString("messages.accepted-target.text"));

        canonical.set("messages.accepted-target.text", "&dOwner feedback");
        assertFalse(ShotzokTpaPlugin.migrateAcceptedTargetMessage(canonical));
        assertEquals("&dOwner feedback",
                canonical.getString("messages.accepted-target.text"));

        YamlConfiguration legacy = new YamlConfiguration();
        legacy.set("messages.accepted-target", "");
        assertTrue(ShotzokTpaPlugin.migrateAcceptedTargetMessage(legacy));
        assertEquals("&aTeleport request accepted",
                legacy.getString("messages.accepted-target"));
    }

    @Test
    void ownerSilencedAcceptFeedbackStaysSilentOnEveryLaterLoad() throws Exception {
        YamlConfiguration live = parse("canonical tpa", productionTemplate("tpa.yml"));
        assertTrue(ShotzokTpaPlugin.migrateAcceptedTargetMessage(live));
        assertEquals(1, live.getInt(ShotzokTpaPlugin.ACCEPTED_TARGET_MIGRATION_MARKER));

        live.set("messages.accepted-target.text", "");
        for (int load = 0; load < 3; load++) {
            ShotzokTpaPlugin.migrateConfig(live, new YamlConfiguration());
            assertEquals("", live.getString("messages.accepted-target.text"));
        }
        ShotzokTpaPlugin.validateConfig(live);
    }

    @Test
    void invalidTypedPresentationAndStrictYamlCandidatesFailClosed() throws Exception {
        assertInvalid("messages.sent-tpa.delivery", "TITLE");
        assertInvalid("teleport.warmup-seconds", 301);
        assertInvalid("teleport.warmup-seconds", 1.5D);
        assertInvalid("teleport.cancel-on-damage", "yes");
        assertInvalid("sounds.request-sent.pitch", 2.1D);
        assertInvalid("composer-fallback.send-item.material", "NOT_A_MATERIAL");
        assertInvalid("composer-fallback.send-slot", 54);
        assertInvalid("composer-fallback.send-item.lore", List.of(7));

        String canonical = new String(
                productionTemplate("tpa.yml"), StandardCharsets.UTF_8);
        assertThrows(
                IOException.class,
                () -> StrictYamlConfigLoader.parse(
                        "duplicate tpa", canonical + "\nenabled: false\n"));
    }

    @Test
    void unicodeOwnerDataAndProtectedDeletionRemainExact() throws Exception {
        YamlConfiguration source = parse("production source tpa", resource(SOURCE));
        YamlConfiguration canonical = parse(
                "canonical tpa", productionTemplate("tpa.yml"));
        assertEquals(source.getString("composer-dialog.title"),
                canonical.getString("composer-dialog.title"));
        assertTrue(canonical.getString("composer-dialog.title").contains("ᴛᴇʟᴇᴘᴏʀᴛ"));
        assertTrue(canonical.getString("safety.unsafe-accept-lore").contains("⚠"));
        assertFalse(ConfigMergePolicy.mayRestoreMissingChild(
                "safety.reasons", "safety.reasons.owner-removed",
                OwnerConfigProfile.TPA.ownerManagedSections()));
    }

    @Test
    void canonicalHeaderIsSemanticAcrossLfAndCrLf() throws Exception {
        String lf = new String(productionTemplate("tpa.yml"), StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
        String crlf = lf.replace("\n", "\r\n");
        assertEquals(
                StrictYamlConfigLoader.parse("tpa LF", lf).yaml().saveToString(),
                StrictYamlConfigLoader.parse("tpa CRLF", crlf).yaml().saveToString());
    }

    private static void assertInvalid(String path, Object value) throws Exception {
        YamlConfiguration invalid = parse(
                "invalid tpa", productionTemplate("tpa.yml"));
        invalid.set(path, value);
        assertThrows(IOException.class, () -> ShotzokTpaPlugin.validateConfig(invalid));
    }
}
