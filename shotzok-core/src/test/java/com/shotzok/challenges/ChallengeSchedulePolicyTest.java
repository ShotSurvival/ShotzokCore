package com.shotzok.challenges;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.shotzok.challenges.sell.SellChallengeConfig;
import java.time.LocalTime;
import java.time.ZoneId;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

final class ChallengeSchedulePolicyTest {
    @Test
    void futurePoolMutationRejectsChangedOrMalformedDiskSchedule() {
        SellChallengeConfig runtime = mock(SellChallengeConfig.class);
        when(runtime.zone()).thenReturn(ZoneId.of("Europe/Brussels"));
        when(runtime.resetTime()).thenReturn(LocalTime.of(6, 0));
        YamlConfiguration disk = new YamlConfiguration();
        disk.set("schedule.timezone", "Europe/Brussels");
        disk.set("schedule.reset-time", "06:00");

        assertTrue(ShotzokChallengesPlugin.sameSchedule(runtime, disk));

        disk.set("schedule.reset-time", "07:00");
        assertFalse(ShotzokChallengesPlugin.sameSchedule(runtime, disk));
        disk.set("schedule.reset-time", "not-a-time");
        assertFalse(ShotzokChallengesPlugin.sameSchedule(runtime, disk));
        disk.set("schedule.reset-time", "06:00");
        disk.set("schedule.timezone", "Invalid/Zone");
        assertFalse(ShotzokChallengesPlugin.sameSchedule(runtime, disk));
    }
}
