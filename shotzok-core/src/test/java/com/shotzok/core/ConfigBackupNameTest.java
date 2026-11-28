package com.shotzok.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.File;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConfigBackupNameTest {
    @TempDir
    File temporaryFolder;

    @Test
    void duplicateNamesReceiveIncreasingSuffixes() throws Exception {
        java.nio.file.Files.createFile(
                new File(temporaryFolder, "20260724-185252-challenges.yml").toPath());
        java.nio.file.Files.createFile(
                new File(temporaryFolder, "20260724-185252-2-challenges.yml").toPath());

        assertEquals(
                "20260724-185252-3-challenges.yml",
                ConfigBackups.availableName(
                        temporaryFolder,
                        "20260724-185252",
                        "challenges.yml").getName());
    }
}
