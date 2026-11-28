package com.shotzok.afk;

import static org.junit.jupiter.api.Assertions.*;
import com.shotzok.core.StrictYamlConfigLoader;
import com.shotzok.core.StaffSecurityConfigValidation;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AfkConfigMigrationTest {
    @TempDir Path directory;

    @Test void importsCustomValuesAndPreservesLegacyBytesWithoutLoadingAccountData() throws Exception {
        String legacy = "enabled: true\nrewards:\n  interval-seconds: 90\n  afk-normal-amount: 4\n"
                + "areas: {}\ngroups: {max-accounts: 4}\nmessages:\n  area-created: Custom text\n  help: [link]\n";
        Files.writeString(directory.resolve("alt-manager.yml"), legacy);
        Files.createDirectories(directory.resolve("data"));
        Files.writeString(directory.resolve("data/alt-groups.yml"), "invalid retired data");
        AfkConfigMigration.importLegacy(directory);
        var yaml = StrictYamlConfigLoader.load(directory.resolve("afk-rewards.yml")).yaml();
        assertEquals(90, yaml.getInt("rewards.interval-seconds"));
        assertEquals(4, yaml.getInt("rewards.afk-normal-amount"));
        assertEquals("Custom text", yaml.getString("messages.area-created"));
        assertFalse(yaml.contains("groups"));
        assertFalse(yaml.contains("messages.help"));
        assertTrue(yaml.getConfigurationSection("areas").getKeys(false).isEmpty());
        assertEquals(legacy, Files.readString(directory.resolve("alt-manager.yml")));
        assertEquals("invalid retired data", Files.readString(directory.resolve("data/alt-groups.yml")));
        assertFalse(Files.exists(directory.resolve("data/alt-ip.key")));
    }

    @Test void existingNewFileWinsAndDeletedSectionsAreNeverReimported() throws Exception {
        Files.writeString(directory.resolve("alt-manager.yml"), "rewards: {interval-seconds: 5}\n");
        String owner = "# removed all regions and reward settings\nenabled: false\n";
        Files.writeString(directory.resolve("afk-rewards.yml"), owner);
        AfkConfigMigration.importLegacy(directory);
        assertEquals(owner, Files.readString(directory.resolve("afk-rewards.yml")));
    }

    @Test void absentOwnerSectionsStayAbsentInImportedConfig() throws Exception {
        Files.writeString(directory.resolve("alt-manager.yml"), "enabled: false\n");
        AfkConfigMigration.importLegacy(directory);
        var yaml = StrictYamlConfigLoader.load(directory.resolve("afk-rewards.yml")).yaml();
        assertFalse(yaml.contains("rewards"));
        assertFalse(yaml.contains("areas"));
        assertFalse(yaml.contains("messages"));
    }

    @Test void invalidRewardOrAreaSettingsDoNotCreateANewFile() throws Exception {
        for (String raw : java.util.List.of("rewards: {currency: money}\n", "rewards: {interval-seconds: 0}\n",
                "rewards: {afk-normal-amount: .NaN}\n", "rewards: invalid\n", "areas: {broken: {world: world}}\n")) {
            Files.writeString(directory.resolve("alt-manager.yml"), raw);
            assertThrows(IOException.class, () -> AfkConfigMigration.importLegacy(directory));
            assertFalse(Files.exists(directory.resolve("afk-rewards.yml")));
            assertEquals(raw, Files.readString(directory.resolve("alt-manager.yml")));
        }
    }
}
