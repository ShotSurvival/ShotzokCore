package com.shotzok.challenges;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.eq;

import com.shotzok.configdesign.C1ConfigTestSupport;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ChallengeAdminDeniedSoundTest {
    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void approvedCanonicalAdminDenialPlaysAndDisabledEventDoesNot()
            throws Exception {
        YamlConfiguration yaml = C1ConfigTestSupport.parse(
                "canonical challenges",
                C1ConfigTestSupport.productionTemplate("challenges.yml"));
        Player enabled = mock(Player.class);
        Location location = mock(Location.class);
        when(enabled.getLocation()).thenReturn(location);

        ChallengeConfigPresentation.play(
                yaml,
                enabled,
                "sounds.admin-denied");

        verify(enabled).playSound(
                eq(location),
                org.mockito.ArgumentMatchers.<Sound>argThat(
                        sound -> "ENTITY_VILLAGER_NO".equals(
                        sound.toString())),
                eq(0.8F),
                eq(1.0F));

        yaml.set("sounds.admin-denied.enabled", false);
        Player disabled = mock(Player.class);
        ChallengeConfigPresentation.play(
                yaml,
                disabled,
                "sounds.admin-denied");
        verifyNoInteractions(disabled);
    }
}
