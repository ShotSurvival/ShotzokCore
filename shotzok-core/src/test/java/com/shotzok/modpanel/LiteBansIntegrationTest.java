package com.shotzok.modpanel;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.modpanel.ModPanelHolder.PunishmentType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.logging.Logger;
import litebans.api.Entry;
import litebans.api.Events;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

class LiteBansIntegrationTest {
    @TempDir Path temp;

    @Test void importsActualReasonsDurationsAndReversedLadderWithoutWritingSource() throws Exception {
        Path path = temp.resolve("templates.yml");
        String yaml = """
                ban-templates:
                  Combat-Cheats:
                    reason: Combat Cheats
                    duration: 30 days
                    permission: litebans.group.combatcheats
                  Repeated:
                    duration: 1d
                    ladder:
                      last: {duration: permanent}
                      middle: {duration: 7d}
                      first: {}
                mute-templates:
                  Swearing: {reason: Extreme Swearing, duration: 2 days}
                """;
        Files.writeString(path, yaml);
        var source = LiteBansTemplates.load(path);
        assertEquals(3, source.presets().size());
        assertEquals("Combat Cheats", source.find(PunishmentType.BAN, "Combat-Cheats").reason());
        assertEquals("30 days", source.find(PunishmentType.BAN, "Combat-Cheats").duration());
        assertEquals(List.of("1d", "7d", "permanent"), source.find(PunishmentType.BAN, "Repeated").ladder());
        assertNull(source.find(PunishmentType.MUTE, "Combat-Cheats"));
        assertEquals(yaml, Files.readString(path));
        assertTrue(source.unchanged());
        Files.writeString(path, yaml.replace("30 days", "60 days"));
        assertFalse(source.unchanged(), "An open confirmation must become stale even if only duration changed");
        Files.delete(path);
        assertFalse(source.unchanged());
    }

    @ParameterizedTest @ValueSource(strings = {"--sender=CONSOLE", "two words", "a.b", "--ipban"})
    void refusesUnsafePresetIdentifiers(String name) throws Exception {
        Path path = temp.resolve("templates.yml");
        Files.writeString(path, "ban-templates:\n  '" + name + "': {duration: 1d}\nmute-templates: {}\n");
        assertThrows(java.io.IOException.class, () -> LiteBansTemplates.load(path));
    }

    @Test void malformedOrDuplicateYamlFailsClosed() throws Exception {
        Path path = temp.resolve("templates.yml");
        Files.writeString(path, "ban-templates: {}\nban-templates: {}\nmute-templates: {}\n");
        assertThrows(java.io.IOException.class, () -> LiteBansTemplates.load(path));
    }

    @ParameterizedTest @ValueSource(strings = {"abuse --sender=CONSOLE", "-s abuse", "abuse\n--ipban", "", "  ", "abuse server:global", "duration:1d"})
    void customReasonsCannotInjectLiteBansFlags(String reason) {
        assertFalse(ShotzokModPanelPlugin.safeCustomReason(reason));
    }

    @Test void normalCustomReasonAndBedrockStyleTextRemainValid() {
        assertTrue(ShotzokModPanelPlugin.safeCustomReason("Repeated chat abuse by .Player"));
    }

    @Test void confirmsOnlyMatchingApiEventAndDispatchesAsActualStaff() throws Exception {
        try (Harness h = new Harness()) {
            assertTrue(h.bridge.submit(h.staff, h.target, "Target", h.choice));
            h.bukkit.verify(() -> Bukkit.dispatchCommand(h.staff, "litebans:ban " + h.target + " Combat-Cheats"));
            verify(h.module, never()).message(any(), eq("punished"), anyMap());
            assertFalse(h.bridge.submit(h.staff, h.target, "Target", h.choice), "Duplicate pending punishment is blocked");
            h.listener().entryAdded(h.entry(UUID.randomUUID(), "Combat-Cheats"));
            h.listener().entryAdded(h.entry(h.staffId, "Different"));
            verify(h.module, never()).message(any(), eq("punished"), anyMap());
            h.listener().entryAdded(h.entry(h.staffId, "Combat-Cheats"));
            h.listener().entryAdded(h.entry(h.staffId, "Combat-Cheats"));
            verify(h.module, times(1)).message(eq(h.staff), eq("punished"), argThat(v -> "Target".equals(v.get("player")) && "30 days".equals(v.get("duration"))));
            verify(h.timeout).cancel();
        }
    }

    @Test void commandRejectionNeverProducesSuccess() throws Exception {
        try (Harness h = new Harness()) {
            h.bukkit.when(() -> Bukkit.dispatchCommand(any(), anyString())).thenReturn(false);
            assertFalse(h.bridge.submit(h.staff, h.target, "Target", h.choice));
            verify(h.module).message(eq(h.staff), eq("punishment-failed"), anyMap());
            verify(h.module, never()).message(any(), eq("punished"), anyMap());
        }
    }

    @Test void customPunishmentUsesExplicitPermanentDurationAndLiteralFlagTerminator() throws Exception {
        try (Harness h = new Harness()) {
            var choice = new ModerationChoice(PunishmentType.MUTE, null, "Chat abuse", "revision");
            h.bridge.submit(h.staff, h.target, "Target", choice);
            h.bukkit.verify(() -> Bukkit.dispatchCommand(h.staff, "litebans:mute " + h.target + " duration:permanent -- Chat abuse"));
        }
    }

    @Test void unconfirmedCommandTimesOutWithoutAutomaticRetryAndIgnoresLateEvent() throws Exception {
        try (Harness h = new Harness()) {
            h.bridge.submit(h.staff, h.target, "Target", h.choice);
            h.timeoutRun.getValue().run();
            verify(h.module).message(eq(h.staff), eq("punishment-unconfirmed"), anyMap());
            h.listener().entryAdded(h.entry(h.staffId, "Combat-Cheats"));
            verify(h.module, never()).message(any(), eq("punished"), anyMap());
            h.bukkit.verify(() -> Bukkit.dispatchCommand(any(), anyString()), times(1));
        }
    }

    @Test void unmuteUsesActualStaffAndConfirmsOnlyMatchingRemoval() throws Exception {
        try (Harness h = new Harness()) {
            h.bridge.unmute(h.staff, h.target, "Target");
            h.bridge.unmute(h.staff, h.target, "Target");
            h.bukkit.verify(() -> Bukkit.dispatchCommand(h.staff, "litebans:unmute " + h.target), times(1));
            verify(h.module, never()).message(any(), eq("unmuted"), anyMap());
            Entry entry = h.entry(h.staffId, "Combat-Cheats");
            when(entry.getType()).thenReturn("mute");
            when(entry.getRemovedByUUID()).thenReturn(UUID.randomUUID().toString());
            h.listener().entryRemoved(entry);
            verify(h.module, never()).message(any(), eq("unmuted"), anyMap());
            when(entry.getRemovedByUUID()).thenReturn(h.staffId.toString());
            h.listener().entryRemoved(entry); h.listener().entryRemoved(entry);
            verify(h.module, times(1)).message(eq(h.staff), eq("unmuted"), argThat(v -> "Target".equals(v.get("player"))));
        }
    }

    @Test void unmuteRejectionOrTimeoutNeverClaimsSuccessOrRetries() throws Exception {
        try (Harness h = new Harness()) {
            h.bukkit.when(() -> Bukkit.dispatchCommand(any(), anyString())).thenReturn(false);
            h.bridge.unmute(h.staff, h.target, "Target");
            verify(h.module).message(eq(h.staff), eq("punishment-failed"), anyMap());
            h.bukkit.when(() -> Bukkit.dispatchCommand(any(), anyString())).thenReturn(true);
            h.bridge.unmute(h.staff, h.target, "Target");
            h.timeoutRun.getValue().run();
            verify(h.module).message(eq(h.staff), eq("unmute-unconfirmed"), anyMap());
            verify(h.module, never()).message(any(), eq("unmuted"), anyMap());
            h.bukkit.verify(() -> Bukkit.dispatchCommand(any(), anyString()), times(2));
        }
    }

    @Test void muteStatusUsesAccountUuidWithoutIpAndIgnoresExpiredEntries() {
        litebans.api.Database db = mock(litebans.api.Database.class);
        UUID target = UUID.randomUUID();
        try (var api = mockStatic(litebans.api.Database.class)) {
            api.when(litebans.api.Database::get).thenReturn(db);
            assertEquals(MuteStatus.State.CLEAR, LiteBansBridge.readMute(target).state());
            Entry entry = mock(Entry.class);
            when(db.getMute(target, null, litebans.api.Database.ANY_SERVER_SCOPE)).thenReturn(entry);
            when(entry.isActive()).thenReturn(true);
            when(entry.getReason()).thenReturn("Spamming"); when(entry.getExecutorName()).thenReturn("HelperName");
            when(entry.getRemainingDurationString(anyLong())).thenReturn("5 hours");
            when(entry.getServerScope()).thenReturn("global");
            MuteStatus status = LiteBansBridge.readMute(target);
            assertEquals(MuteStatus.State.ACTIVE, status.state());
            assertEquals("HelperName", status.staff()); assertEquals("5 hours", status.remaining());
            when(entry.isExpired(anyLong())).thenReturn(true);
            assertEquals(MuteStatus.State.CLEAR, LiteBansBridge.readMute(target).state());
        }
    }

    @Test void statusQueriesAreBoundedAndTimedOutResultsAreNotDeliveredTwice() throws Exception {
        try (Harness h = new Harness()) {
            var workers = new ArrayList<Runnable>();
            var timeouts = new ArrayList<Runnable>();
            var results = new ArrayList<MuteStatus>();
            when(h.scheduler.runTaskAsynchronously(eq(h.plugin), any(Runnable.class))).thenAnswer(c -> { workers.add(c.getArgument(1)); return mock(BukkitTask.class); });
            when(h.scheduler.runTaskLater(eq(h.plugin), any(Runnable.class), anyLong())).thenAnswer(c -> { timeouts.add(c.getArgument(1)); return mock(BukkitTask.class); });
            for (int i = 0; i < 5; i++) h.bridge.loadMuteStatus(h.target, results::add);
            assertEquals(4, workers.size());
            assertEquals(List.of(MuteStatus.of(MuteStatus.State.UNAVAILABLE)), results);
            timeouts.getFirst().run();
            try (var api = mockStatic(litebans.api.Database.class)) {
                api.when(litebans.api.Database::get).thenReturn(mock(litebans.api.Database.class));
                workers.getFirst().run();
            }
            assertEquals(2, results.size(), "Timed-out query must not replace the displayed result later");
            h.bridge.loadMuteStatus(h.target, results::add);
            assertEquals(5, workers.size(), "Finished query releases capacity");
        }
    }

    private static final class Harness implements AutoCloseable {
        final ShotzokModPanelPlugin module = mock(ShotzokModPanelPlugin.class);
        final ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        final Player staff = mock(Player.class);
        final UUID staffId = UUID.randomUUID(), target = UUID.randomUUID();
        final Events events = mock(Events.class);
        final BukkitScheduler scheduler = mock(BukkitScheduler.class);
        final BukkitTask timeout = mock(BukkitTask.class);
        final ArgumentCaptor<Runnable> timeoutRun = ArgumentCaptor.forClass(Runnable.class);
        final org.mockito.MockedStatic<Events> api = mockStatic(Events.class);
        final org.mockito.MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
        final ModerationChoice choice = new ModerationChoice(PunishmentType.BAN, "Combat-Cheats", "Combat Cheats", "revision");
        final LiteBansBridge bridge;
        Harness() {
            when(module.bukkitPlugin()).thenReturn(plugin);
            when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
            when(staff.getUniqueId()).thenReturn(staffId);
            when(staff.isOnline()).thenReturn(true);
            api.when(Events::get).thenReturn(events);
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            bukkit.when(() -> Bukkit.getPlayer(staffId)).thenReturn(staff);
            bukkit.when(() -> Bukkit.dispatchCommand(any(), anyString())).thenReturn(true);
            when(scheduler.runTask(eq(plugin), any(Runnable.class))).thenAnswer(call -> { ((Runnable)call.getArgument(1)).run(); return null; });
            when(scheduler.runTaskLater(eq(plugin), timeoutRun.capture(), anyLong())).thenReturn(timeout);
            bridge = new LiteBansBridge(module);
        }
        Events.Listener listener() {
            var captor = ArgumentCaptor.forClass(Events.Listener.class);
            verify(events).register(captor.capture()); return captor.getValue();
        }
        Entry entry(UUID executor, String template) {
            Entry e = mock(Entry.class);
            when(e.getUuid()).thenReturn(target.toString());
            when(e.getExecutorUUID()).thenReturn(executor.toString().replace("-", ""));
            when(e.getType()).thenReturn("ban"); when(e.getTemplateName()).thenReturn(template);
            when(e.getReason()).thenReturn("Combat Cheats"); when(e.getDurationString()).thenReturn("30 days");
            when(e.getDateStart()).thenReturn(System.currentTimeMillis()); when(e.isActive()).thenReturn(true); when(e.getId()).thenReturn(42L);
            return e;
        }
        @Override public void close() { bridge.close(); bukkit.close(); api.close(); }
    }
}
