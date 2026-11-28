package com.shotzok.modpanel;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.StaffSecurityConfigValidation;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import com.shotzok.modpanel.ModPanelHolder.PunishmentType;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class HelperPanelPermissionTest {
    @BeforeAll static void bootstrap() { PaperRegistryTestBootstrap.install(); }
    @TempDir Path temp;

    @Test void nativePermissionsAndTemplateRightsAreRecheckedWithoutGrantingModAccess() throws Exception {
        try (Harness h = new Harness(temp)) {
            assertTrue(h.module.canOpenHelper(h.staff));
            assertFalse(h.staff.hasPermission("shotzokcore.modpanel.use"));
            h.module.punishHelper(h.staff, h.targetId, h.choice);
            verify(h.bridge).submit(h.staff, h.targetId, ".Target", h.choice);
            clearInvocations(h.bridge);
            when(h.staff.hasPermission("litebans.group.spamming")).thenReturn(false);
            h.module.punishHelper(h.staff, h.targetId, h.choice);
            verifyNoInteractions(h.bridge);
            when(h.staff.hasPermission("litebans.group.spamming")).thenReturn(true);
            when(h.staff.hasPermission("litebans.mute")).thenReturn(false);
            h.module.punishHelper(h.staff, h.targetId, h.choice);
            verifyNoInteractions(h.bridge);
        }
    }

    @Test void helperCannotBanUseCustomReasonOrSubmitStalePreset() throws Exception {
        try (Harness h = new Harness(temp)) {
            when(h.staff.hasPermission(anyString())).thenReturn(true);
            h.module.punishHelper(h.staff, h.targetId, new ModerationChoice(PunishmentType.BAN, "Spamming", "Spamming", h.choice.revision()));
            h.module.punishHelper(h.staff, h.targetId, new ModerationChoice(PunishmentType.MUTE, null, "Custom", h.choice.revision()));
            h.module.punishHelper(h.staff, h.targetId, new ModerationChoice(PunishmentType.MUTE, "Spamming", "Spamming", "old"));
            assertFalse(h.module.canUseHelperPreset(h.staff, new LiteBansTemplates.Preset(PunishmentType.BAN, "Test", "Test", "1d", List.of(), "")));
            verifyNoInteractions(h.bridge);
        }
    }

    @Test void selfExemptionAndRevokedPanelAccessBlockBothPunishmentsAndUnmute() throws Exception {
        try (Harness h = new Harness(temp)) {
            when(h.staff.hasPermission("litebans.unmute")).thenReturn(true);
            when(h.target.hasPermission("shotzokcore.modpanel.exempt")).thenReturn(true);
            h.module.punishHelper(h.staff, h.targetId, h.choice);
            h.module.unmuteHelper(h.staff, h.targetId);
            verifyNoInteractions(h.bridge);
            when(h.target.hasPermission("shotzokcore.modpanel.exempt")).thenReturn(false);
            when(h.staff.getUniqueId()).thenReturn(h.targetId);
            h.module.punishHelper(h.staff, h.targetId, h.choice);
            h.module.unmuteHelper(h.staff, h.targetId);
            verifyNoInteractions(h.bridge);
            when(h.staff.getUniqueId()).thenReturn(UUID.randomUUID());
            when(h.staff.hasPermission("shotzokcore.reports.staff")).thenReturn(false);
            h.module.punishHelper(h.staff, h.targetId, h.choice);
            h.module.unmuteHelper(h.staff, h.targetId);
            verifyNoInteractions(h.bridge);
        }
    }

    @Test void ownOnlyUnmuteStillDelegatesToNativeLiteBansAndRequiresAccess() throws Exception {
        try (Harness h = new Harness(temp)) {
            when(h.staff.hasPermission("litebans.unmute.own")).thenReturn(true);
            assertTrue(h.module.canUnmute(h.staff));
            h.module.unmuteHelper(h.staff, h.targetId);
            verify(h.bridge).unmute(h.staff, h.targetId, ".Target");
            when(h.staff.hasPermission("litebans.unmute.own")).thenReturn(false);
            assertFalse(h.module.canUnmute(h.staff));
        }
    }

    @Test void absentHelperSectionAndDeletedChildrenStayDeleted() throws Exception {
        try (Harness h = new Harness(temp)) {
            h.config.set("helper-panel", null);
            assertFalse(h.module.canOpenHelper(h.staff));
            h.config.createSection("helper-panel");
            assertNull(h.module.helperConfig().get("menus.players"));
            h.config.set("helper-panel.enabled", false);
            assertFalse(h.module.canOpenHelper(h.staff));
        }
    }

    @Test void rejectsInvalidHelperPermissionAndOutOfBoundsSlot() throws Exception {
        try (Harness h = new Harness(temp)) {
            h.config.set("helper-panel.access-permission", "");
            assertThrows(java.io.IOException.class, () -> StaffSecurityConfigValidation.modPanel(h.config));
            h.config.set("helper-panel.access-permission", "shotzokcore.reports.staff");
            h.config.set("helper-panel.menus.actions.unmute.slot", 50);
            assertThrows(java.io.IOException.class, () -> StaffSecurityConfigValidation.modPanel(h.config));
        }
    }

    @Test void chatSearchReturnsToHelperViewWithoutModAccessAndStopsAfterRevocation() throws Exception {
        try (Harness h = new Harness(temp)) {
            ModPanelMenu helper = mock(ModPanelMenu.class), mod = mock(ModPanelMenu.class);
            field(h.module, "helperMenu", helper); field(h.module, "menu", mod);
            var scheduler = mock(org.bukkit.scheduler.BukkitScheduler.class);
            h.bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            when(scheduler.runTask(eq(h.plugin), any(Runnable.class))).thenAnswer(c -> { ((Runnable)c.getArgument(1)).run(); return null; });
            when(h.staff.isOnline()).thenReturn(true);
            var event = mock(io.papermc.paper.event.player.AsyncChatEvent.class);
            when(event.getPlayer()).thenReturn(h.staff);
            when(event.message()).thenReturn(net.kyori.adventure.text.Component.text(".Target"));
            h.module.beginSearch(h.staff, true);
            h.module.onChat(event);
            verify(event).setCancelled(true);
            verify(helper).openPlayers(h.staff, 0, ".Target");
            verifyNoInteractions(mod);
            clearInvocations(helper);
            h.module.beginSearch(h.staff, true);
            when(h.staff.hasPermission("shotzokcore.reports.staff")).thenReturn(false);
            h.module.onChat(event);
            verifyNoInteractions(helper);
        }
    }

    private static void field(Object target, String name, Object value) throws Exception {
        var f = target.getClass().getDeclaredField(name); f.setAccessible(true); f.set(target, value);
    }

    private static class Harness implements AutoCloseable {
        final ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        final Player staff = mock(Player.class), target = mock(Player.class);
        final UUID targetId = UUID.randomUUID();
        final LiteBansBridge bridge = mock(LiteBansBridge.class);
        final PluginManager manager = mock(PluginManager.class);
        final org.mockito.MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
        final ShotzokModPanelPlugin module;
        final YamlConfiguration config;
        final ModerationChoice choice;
        Harness(Path temp) throws Exception {
            when(plugin.getDataFolder()).thenReturn(temp.toFile());
            module = new ShotzokModPanelPlugin(plugin);
            try (var r = new InputStreamReader(getClass().getResourceAsStream("/mod-panel.yml"), StandardCharsets.UTF_8)) {
                config = YamlConfiguration.loadConfiguration(r);
            }
            Path file = temp.resolve("templates.yml");
            Files.writeString(file, "ban-templates: {}\nmute-templates:\n  Spamming: {reason: Spamming, duration: 6h, permission: litebans.group.spamming}\n");
            var templates = LiteBansTemplates.load(file);
            choice = new ModerationChoice(PunishmentType.MUTE, "Spamming", "Spamming", templates.fingerprint());
            field(module, "config", config); field(module, "liteBans", bridge); field(module, "templates", templates);
            when(staff.getUniqueId()).thenReturn(UUID.randomUUID());
            when(staff.hasPermission(anyString())).thenAnswer(c -> Set.of("shotzokcore.reports.staff", "litebans.mute", "litebans.group.spamming").contains(c.getArgument(0)));
            when(target.getUniqueId()).thenReturn(targetId); when(target.getName()).thenReturn(".Target"); when(target.getPlayer()).thenReturn(target);
            when(manager.isPluginEnabled("LiteBans")).thenReturn(true);
            bukkit.when(Bukkit::getPluginManager).thenReturn(manager);
            bukkit.when(() -> Bukkit.getOfflinePlayer(targetId)).thenReturn(target);
        }
        @Override public void close() { bukkit.close(); }
    }
}
