package com.shotzok.core.configdesign;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.core.ConfigMergePolicy;
import com.shotzok.core.OwnerConfigProfile;
import com.shotzok.core.StrictYamlConfigLoader;
import com.shotzok.core.gui.ConfiguredGuiItem;
import com.shotzok.core.gui.ConfiguredGuiItemAdapter;
import com.shotzok.core.message.ConfiguredMessage;
import com.shotzok.core.message.ConfiguredMessageAdapter;
import com.shotzok.core.message.MessageDelivery;
import com.shotzok.core.sound.ConfiguredSound;
import com.shotzok.core.sound.ConfiguredSoundAdapter;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConfigLanguageRepresentativeTest {
    @TempDir
    Path temporaryDirectory;

    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void keyshopFragmentProvesCommonGuiAndProtectedCatalogueWithoutRewrite()
            throws Exception {
        byte[] source = resource("config-language/keyshop-fragment.yml");
        Path fixture = temporaryDirectory.resolve("keyshop-fragment.yml");
        Files.write(fixture, source);

        YamlConfiguration yaml = StrictYamlConfigLoader.load(fixture).yaml();
        ConfiguredGuiItem item = ConfiguredGuiItemAdapter.read(
                yaml, "back-item", 54, false);

        assertEquals(Material.ARROW, item.material());
        assertEquals(List.of("", " ", "&7Return to the previous menu."), item.lore());
        assertEquals("/keyshop __menu", yaml.getString("back-item.command"));
        assertFalse(ConfigMergePolicy.mayRestoreMissingChild(
                "colors", "colors.deleted-owner-entry",
                OwnerConfigProfile.KEYSHOP.ownerManagedSections()));
        assertArrayEquals(source, Files.readAllBytes(fixture));
    }

    @Test
    void tpaFragmentProvesTypedMessagesSoundsAndChatSafetyWithoutRewrite()
            throws Exception {
        byte[] source = resource("config-language/tpa-fragment.yml");
        Path fixture = temporaryDirectory.resolve("tpa-fragment.yml");
        Files.write(fixture, source);

        YamlConfiguration yaml = StrictYamlConfigLoader.load(fixture).yaml();
        ConfiguredMessage chat = ConfiguredMessageAdapter.read(
                yaml, "messages.request-sent", MessageDelivery.CHAT);
        ConfiguredMessage safety = ConfiguredMessageAdapter.read(
                yaml, "messages.safety-status", MessageDelivery.CHAT);
        ConfiguredMessage hidden = ConfiguredMessageAdapter.read(
                yaml, "messages.hidden", MessageDelivery.CHAT);
        ConfiguredSound sound = ConfiguredSoundAdapter.read(yaml, "sounds.request");

        assertEquals(MessageDelivery.CHAT, chat.delivery());
        assertEquals(MessageDelivery.ACTION_BAR, safety.delivery());
        assertEquals(MessageDelivery.DISABLED, hidden.delivery());
        assertFalse(hidden.sendsPacket());
        assertEquals(0.8F, sound.volume());
        assertEquals(1.0F, sound.pitch());
        assertFalse(ConfigMergePolicy.mayRestoreMissingChild(
                "safety", "safety.reasons.owner-deleted",
                OwnerConfigProfile.TPA.ownerManagedSections()));
        assertArrayEquals(source, Files.readAllBytes(fixture));
    }

    @Test
    void representativeFragmentsAreSemanticAcrossLfAndCrLf() throws Exception {
        for (String name : List.of(
                "config-language/keyshop-fragment.yml",
                "config-language/tpa-fragment.yml")) {
            String lf = new String(resource(name), StandardCharsets.UTF_8)
                    .replace("\r\n", "\n");
            String crlf = lf.replace("\n", "\r\n");
            assertEquals(
                    StrictYamlConfigLoader.parse(name + " LF", lf)
                            .yaml().saveToString(),
                    StrictYamlConfigLoader.parse(name + " CRLF", crlf)
                            .yaml().saveToString());
        }
    }

    @Test
    void documentedRepresentativeProtectionExactlyMatchesReviewedProfiles()
            throws Exception {
        String docs = Files.readString(configDesignDocument(), StandardCharsets.UTF_8);

        assertEquals(
                new LinkedHashSet<>(OwnerConfigProfile.KEYSHOP.ownerManagedSections()),
                documentedRoots(docs, "keyshop.yml"));
        assertEquals(
                new LinkedHashSet<>(OwnerConfigProfile.TPA.ownerManagedSections()),
                documentedRoots(docs, "tpa.yml"));
    }

    @Test
    void adaptersNeverExposeWriteOrMigrationMethods() {
        for (Class<?> adapter : List.of(
                ConfiguredMessageAdapter.class,
                ConfiguredSoundAdapter.class,
                ConfiguredGuiItemAdapter.class)) {
            Set<String> methods = Arrays.stream(adapter.getDeclaredMethods())
                    .map(method -> method.getName().toLowerCase())
                    .collect(java.util.stream.Collectors.toSet());
            assertTrue(methods.contains("read"));
            assertFalse(methods.contains("write"));
            assertFalse(methods.contains("save"));
            assertFalse(methods.contains("migrate"));
        }
    }

    private static Set<String> documentedRoots(String docs, String resourceName) {
        String marker = "| `" + resourceName + "` |";
        String row = docs.lines()
                .filter(line -> line.startsWith(marker))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "Missing owner-managed documentation row for " + resourceName));
        String values = row.substring(marker.length(), row.lastIndexOf('|'));
        LinkedHashSet<String> roots = new LinkedHashSet<>();
        for (String configured : values.split(",")) {
            String value = configured.trim();
            if (value.startsWith("`") && value.endsWith("`")) {
                value = value.substring(1, value.length() - 1);
            }
            roots.add(value);
        }
        return roots;
    }

    private static Path configDesignDocument() {
        Path working = Path.of("").toAbsolutePath().normalize();
        for (Path candidate : List.of(
                working.resolve("docs/CONFIG-DESIGN.md"),
                working.resolve("../docs/CONFIG-DESIGN.md").normalize())) {
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        throw new AssertionError("docs/CONFIG-DESIGN.md is missing");
    }

    private static byte[] resource(String name) throws Exception {
        try (var input = ConfigLanguageRepresentativeTest.class
                .getClassLoader().getResourceAsStream(name)) {
            if (input == null) {
                throw new AssertionError("Missing test resource: " + name);
            }
            return input.readAllBytes();
        }
    }
}
