package com.shotzok.core;

import static com.shotzok.configdesign.NeutralDefaults.forwardPort;
import static com.shotzok.configdesign.C1ConfigTestSupport.leaves;
import static com.shotzok.configdesign.C1ConfigTestSupport.parse;
import static com.shotzok.configdesign.C1ConfigTestSupport.productionTemplate;
import static com.shotzok.configdesign.C1ConfigTestSupport.resource;
import static com.shotzok.configdesign.C1ConfigTestSupport.sha256;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shotzok.core.sound.ConfiguredSoundAdapter;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Server;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.PluginDescriptionFile;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class C7CommunicationCanonicalConfigTest {
    private static final Map<String, String> SOURCES = Map.of(
            "broadcast.yml", "10CCCC9863F0C7B54E8F936302E7E3A16431A630263A0ABD129F2851455DBDF5",
            "links.yml", "E2BA8B377C9D69B66C75340BA7CF0FA51AFD30E18ADF1C07147BAF8763FBB8E5",
            "free-keys.yml", "2EF4E1FF54A3B5F94ECBDBCADF01FA546B01B2718C65D8DB384B7602E0D67BDA",
            "startup-banner.yml", "7595C9435A6C1D53B4245188A2BD7260CFE83D51E07B23E4B98686ADE6AF55AB");
    private static final List<String> ALL = List.copyOf(SOURCES.keySet());

    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void immutableProductionSourcesRemainSemanticallyEquivalent() throws Exception {
        for (Map.Entry<String, String> entry : SOURCES.entrySet()) {
            String name = entry.getKey();
            byte[] source = source(name);
            assertEquals(entry.getValue(), sha256(source), name);
            YamlConfiguration expected = parse("C7 source " + name, forwardPort(name, source));
            YamlConfiguration actual = parse(
                    "C7 canonical " + name,
                    productionTemplate(name));
            switch (name) {
                case "broadcast.yml" -> {
                    normalizeNullLore(expected);
                    CommunicationConfigValidation.broadcast(actual);
                    assertLeafEquivalent(expected, actual, name);
                }
                case "links.yml" -> {
                    CommunicationConfigValidation.links(actual);
                    assertLeafEquivalent(expected, actual, name);
                }
                case "free-keys.yml" -> {
                    expected.set("sounds.click.enabled", true);
                    CommunicationConfigValidation.freeKeys(expected);
                    CommunicationConfigValidation.freeKeys(actual);
                    assertLeafEquivalent(expected, actual, name);
                }
                case "startup-banner.yml" -> {
                    CommunicationConfigValidation.startupBanner(expected);
                    CommunicationConfigValidation.startupBanner(actual);
                    assertEquals(
                            StartupBanner.decodeLines(expected),
                            StartupBanner.decodeLines(actual),
                            name);
                    assertEquals(expected.getBoolean("enabled"),
                            actual.getBoolean("enabled"), name);
                }
                default -> throw new AssertionError(name);
            }
        }
    }

    @Test
    void bundledAndProductionOutputsAreIdenticalAndStrictlyValidated()
            throws Exception {
        for (String name : ALL) {
            byte[] bundled = resource(name);
            byte[] production = productionTemplate(name);
            assertArrayEquals(bundled, production, name);
            String text = new String(production, StandardCharsets.UTF_8);
            assertTrue(text.startsWith(
                    "# ============================================================\n"
                            + "# SHOTZOKCORE - "), name);
            YamlConfiguration config = parse("C7 " + name, production);
            switch (name) {
                case "broadcast.yml" -> CommunicationConfigValidation.broadcast(config);
                case "links.yml" -> CommunicationConfigValidation.links(config);
                case "free-keys.yml" -> CommunicationConfigValidation.freeKeys(config);
                case "startup-banner.yml" ->
                        CommunicationConfigValidation.startupBanner(config);
                default -> throw new AssertionError(name);
            }
        }
    }

    @Test
    void productionAuthorityValuesRemainExact() throws Exception {
        YamlConfiguration broadcast = parse(
                "broadcast", productionTemplate("broadcast.yml"));
        assertEquals(0.6D, broadcast.getDouble("sounds.click.volume"));
        assertFalse(broadcast.getBoolean("menu.close.enabled"));
        assertEquals(List.of(
                        "restart-soon", "maintenance-soon", "event-starting", "stream-live"),
                List.copyOf(broadcast.getConfigurationSection("menu.presets")
                        .getKeys(false)));

        YamlConfiguration links = parse("links", productionTemplate("links.yml"));
        assertEquals("https://example.com/store", links.getString("links.store.url"));
        assertEquals("https://discord.gg/your-invite", links.getString("links.discord.url"));
        assertEquals("https://example.com", links.getString("links.website.url"));
        assertEquals("&alink sent in chat!", links.getString("links.website.actionbar"));
        assertTrue(new String(productionTemplate("links.yml"), StandardCharsets.UTF_8)
                .contains("Reload with /store reload, /discord reload, or /website reload."));

        YamlConfiguration freeKeys = parse(
                "free keys", productionTemplate("free-keys.yml"));
        assertEquals("keys", freeKeys.getString("campaign.currency"));
        assertEquals(500L, freeKeys.getLong("campaign.defaults.reward-keys"));
        assertEquals(259_200L, freeKeys.getLong("campaign.defaults.duration-seconds"));
        assertEquals("MAX_PLAYTIME", freeKeys.getString("campaign.defaults.eligibility"));
        assertEquals(3_600L,
                freeKeys.getLong("campaign.defaults.maximum-playtime-seconds"));
        assertEquals(List.of("ALL_PLAYERS", "NEW_PLAYERS", "MAX_PLAYTIME"),
                List.copyOf(freeKeys.getConfigurationSection("labels.eligibility")
                        .getKeys(false)));
        assertEquals(54, freeKeys.getInt("menus.create.size"));
        assertTrue(freeKeys.getBoolean("sounds.click.enabled"));

        YamlConfiguration sourceBanner = parse(
                "source banner", forwardPort("startup-banner.yml", source("startup-banner.yml")));
        YamlConfiguration canonicalBanner = parse(
                "canonical banner", productionTemplate("startup-banner.yml"));
        assertEquals(StartupBanner.decodeLines(sourceBanner),
                StartupBanner.decodeLines(canonicalBanner));
        assertEquals("&7 Made by Noah",
                StartupBanner.decodeLines(canonicalBanner).getLast());
    }

    @Test
    void legacyCurrentAndCanonicalSoundAndBannerShapesRemainReadable()
            throws Exception {
        YamlConfiguration currentFreeKeys = parse(
                "current free keys", source("free-keys.yml"));
        assertTrue(ConfiguredSoundAdapter.read(
                currentFreeKeys, "sounds.click").enabled());
        YamlConfiguration canonicalFreeKeys = parse(
                "canonical free keys", productionTemplate("free-keys.yml"));
        assertTrue(ConfiguredSoundAdapter.read(
                canonicalFreeKeys, "sounds.click").enabled());

        YamlConfiguration legacyBanner = new YamlConfiguration();
        legacyBanner.set("enabled", true);
        legacyBanner.set("lines", List.of("", " owner line "));
        CommunicationConfigValidation.startupBanner(legacyBanner);
        assertEquals(List.of("", " owner line "),
                StartupBanner.decodeLines(legacyBanner));
        assertTrue(parse("canonical banner", productionTemplate("startup-banner.yml"))
                .isString("lines"));
    }

    @Test
    void malformedUrlsGuiCampaignSoundsAndDuplicatesFailClosed()
            throws Exception {
        YamlConfiguration links = parse("links", productionTemplate("links.yml"));
        links.set("links.store.url", "file:///server.properties");
        assertThrows(IOException.class,
                () -> CommunicationConfigValidation.links(links));

        YamlConfiguration broadcast = parse(
                "broadcast", productionTemplate("broadcast.yml"));
        broadcast.set("menu.custom.slot", 27);
        assertThrows(IOException.class,
                () -> CommunicationConfigValidation.broadcast(broadcast));

        YamlConfiguration freeKeys = parse(
                "free keys", productionTemplate("free-keys.yml"));
        freeKeys.set("campaign.defaults.eligibility", "EVERYONE");
        YamlConfiguration invalidEligibility = freeKeys;
        assertThrows(IOException.class,
                () -> CommunicationConfigValidation.freeKeys(invalidEligibility));
        freeKeys = parse("free keys", productionTemplate("free-keys.yml"));
        freeKeys.set("menus.create.reward.material", "NOT_A_MATERIAL");
        YamlConfiguration invalidMaterial = freeKeys;
        assertThrows(IOException.class,
                () -> CommunicationConfigValidation.freeKeys(invalidMaterial));
        freeKeys = parse("free keys", productionTemplate("free-keys.yml"));
        freeKeys.set("sounds.click.pitch", Double.NaN);
        YamlConfiguration invalidSound = freeKeys;
        assertThrows(IOException.class,
                () -> CommunicationConfigValidation.freeKeys(invalidSound));

        String duplicate = new String(
                productionTemplate("links.yml"), StandardCharsets.UTF_8)
                + "\nlinks: {}\n";
        assertThrows(IOException.class,
                () -> StrictYamlConfigLoader.parse("duplicate links", duplicate));
    }

    @Test
    void linkPlaceholderCannotInjectFormattingOrClickEvents() {
        Component rendered = ShotzokLinksPlugin.safeText(
                "&aOpen %url%",
                Map.of("url", "<click:run_command:'/op @s'>&cunsafe</click>"));
        assertEquals("Open <click:run_command:'/op @s'>&cunsafe</click>",
                PlainTextComponentSerializer.plainText().serialize(rendered));
        assertNoInteractiveEvents(rendered);
    }

    @Test
    void ownerDeletedDefinitionsRemainProtectedAndDocumentationMatches()
            throws Exception {
        YamlConfiguration broadcast = parse(
                "broadcast", productionTemplate("broadcast.yml"));
        broadcast.set("menu.presets", null);
        CommunicationConfigValidation.broadcast(broadcast);
        assertFalse(broadcast.contains("menu.presets"));
        YamlConfiguration links = parse("links", productionTemplate("links.yml"));
        links.set("links", null);
        CommunicationConfigValidation.links(links);
        assertFalse(links.contains("links"));
        YamlConfiguration banner = parse(
                "banner", productionTemplate("startup-banner.yml"));
        banner.set("lines", null);
        CommunicationConfigValidation.startupBanner(banner);
        assertEquals(List.of(), StartupBanner.decodeLines(banner));

        assertProtected(OwnerConfigProfile.BROADCAST,
                "menu", "menu.presets.owner-removed");
        assertProtected(OwnerConfigProfile.LINKS,
                "links", "links.owner-removed");
        assertProtected(OwnerConfigProfile.FREE_KEYS,
                "menus", "menus.owner-removed");
        assertProtected(OwnerConfigProfile.STARTUP_BANNER,
                "lines", "lines.owner-removed");

        String docs = Files.readString(configDesignDocument(), StandardCharsets.UTF_8);
        for (OwnerConfigProfile profile : List.of(
                OwnerConfigProfile.BROADCAST,
                OwnerConfigProfile.LINKS,
                OwnerConfigProfile.FREE_KEYS,
                OwnerConfigProfile.STARTUP_BANNER)) {
            assertEquals(new LinkedHashSet<>(profile.ownerManagedSections()),
                    documentedRoots(docs, profile.resourceName()),
                    profile.resourceName());
        }
    }

    @Test
    void startupBannerEmitsExactLogicalLinesOnlyOnce(@TempDir Path temporary)
            throws Exception {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        Server server = mock(Server.class);
        ConsoleCommandSender console = mock(ConsoleCommandSender.class);
        PluginDescriptionFile metadata = mock(PluginDescriptionFile.class);
        when(plugin.getDataFolder()).thenReturn(temporary.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(plugin.getResource("startup-banner.yml")).thenAnswer(ignored ->
                new ByteArrayInputStream(resource("startup-banner.yml")));
        when(plugin.getServer()).thenReturn(server);
        when(server.getConsoleSender()).thenReturn(console);
        when(plugin.getPluginMeta()).thenReturn(metadata);
        when(metadata.getVersion()).thenReturn("1.0.0-test");

        StartupBanner banner = StartupBanner.load(plugin);
        banner.show(42L);
        banner.show(84L);

        assertTrue(banner.enabled());
        verify(console, times(banner.lines().size())).sendMessage(any(Component.class));
    }

    @Test
    void strictLfCrLfAndRepeatedReadsNeverRewrite(@TempDir Path temporary)
            throws Exception {
        for (String name : ALL) {
            byte[] canonical = productionTemplate(name);
            String lf = new String(canonical, StandardCharsets.UTF_8)
                    .replace("\r\n", "\n");
            String crlf = lf.replace("\n", "\r\n");
            assertEquals(
                    StrictYamlConfigLoader.parse(name + " LF", lf)
                            .yaml().saveToString(),
                    StrictYamlConfigLoader.parse(name + " CRLF", crlf)
                            .yaml().saveToString(),
                    name);
            Path copy = temporary.resolve(name);
            Files.write(copy, canonical);
            StrictYamlConfigLoader.load(copy);
            StrictYamlConfigLoader.load(copy);
            assertArrayEquals(canonical, Files.readAllBytes(copy), name);
        }
    }

    private static byte[] source(String name) throws Exception {
        return resource("config-design/c7/source/" + name + ".gz");
    }

    private static void normalizeNullLore(YamlConfiguration config) {
        for (String path : List.copyOf(config.getKeys(true))) {
            if (!path.endsWith(".lore")
                    || !(config.get(path) instanceof List<?> raw)) {
                continue;
            }
            List<String> normalized = new ArrayList<>();
            for (Object value : raw) {
                if (value != null) {
                    normalized.add(String.valueOf(value));
                }
            }
            config.set(path, normalized);
        }
    }

    private static void assertLeafEquivalent(
            YamlConfiguration expected,
            YamlConfiguration actual,
            String name
    ) {
        Map<String, Object> expectedLeaves = leaves(expected);
        Map<String, Object> actualLeaves = leaves(actual);
        Map<String, Object> differences = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : expectedLeaves.entrySet()) {
            if (!java.util.Objects.equals(entry.getValue(), actualLeaves.get(entry.getKey()))) {
                differences.put(entry.getKey(), List.of(
                        entry.getValue(), actualLeaves.get(entry.getKey())));
            }
        }
        assertEquals(expectedLeaves.keySet(), actualLeaves.keySet(), name);
        assertTrue(differences.isEmpty(), name + " changed leaves: " + differences);
    }

    private static void assertNoInteractiveEvents(Component component) {
        assertNull(component.clickEvent());
        assertNull(component.hoverEvent());
        assertNull(component.insertion());
        component.children().forEach(
                C7CommunicationCanonicalConfigTest::assertNoInteractiveEvents);
    }

    private static void assertProtected(
            OwnerConfigProfile profile,
            String parent,
            String child
    ) {
        assertFalse(ConfigMergePolicy.mayRestoreMissingChild(
                parent, child, profile.ownerManagedSections()));
    }

    private static Set<String> documentedRoots(String docs, String resourceName) {
        String marker = "| `" + resourceName + "` |";
        String row = docs.lines()
                .filter(line -> line.startsWith(marker))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "Missing documented profile row: " + resourceName));
        String roots = row.substring(marker.length(), row.lastIndexOf('|')).trim();
        Set<String> documented = new LinkedHashSet<>();
        for (String root : roots.split(",")) {
            documented.add(root.trim().replace("`", ""));
        }
        return documented;
    }

    private static Path configDesignDocument() {
        Path current = Path.of("").toAbsolutePath();
        for (Path candidate : List.of(
                current.resolve("docs/CONFIG-DESIGN.md"),
                current.resolve("../docs/CONFIG-DESIGN.md").normalize())) {
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        throw new AssertionError("Could not locate docs/CONFIG-DESIGN.md");
    }
}
