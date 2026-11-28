package com.shotzok.modpanel;

import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.modpanel.ModPanelHolder.PunishmentType;
import java.nio.file.*;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModPanelPunishmentTest {
    @TempDir Path temp;

    @Test void confirmationRechecksPermissionsRevisionBackendAndSourceBeforeDispatch() throws Exception {
        Path file = temp.resolve("templates.yml");
        String original = "ban-templates:\n  Test: {reason: Test reason, duration: 30 days, permission: litebans.group.test}\nmute-templates: {}\n";
        Files.writeString(file, original);
        var templates = LiteBansTemplates.load(file);
        var choice = new ModerationChoice(PunishmentType.BAN, "Test", "Test reason", templates.fingerprint());
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getDataFolder()).thenReturn(temp.toFile());
        var module = new ShotzokModPanelPlugin(plugin);
        var bridge = mock(LiteBansBridge.class);
        var config = new YamlConfiguration();
        field(module,"config",config); field(module,"liteBans",bridge); field(module,"templates",templates);
        var staff = mock(Player.class); var target = mock(Player.class);
        UUID staffId = UUID.randomUUID(), targetId = UUID.randomUUID();
        when(staff.getUniqueId()).thenReturn(staffId); when(staff.hasPermission(anyString())).thenReturn(true);
        when(target.getUniqueId()).thenReturn(targetId); when(target.getName()).thenReturn("Target"); when(target.getPlayer()).thenReturn(target);
        PluginManager manager = mock(PluginManager.class); when(manager.isPluginEnabled("LiteBans")).thenReturn(true);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getPluginManager).thenReturn(manager);
            bukkit.when(() -> Bukkit.getOfflinePlayer(targetId)).thenReturn(target);
            when(staff.hasPermission("litebans.group.test")).thenReturn(false);
            module.punish(staff,targetId,choice);
            verifyNoInteractions(bridge);
            when(staff.hasPermission("litebans.group.test")).thenReturn(true);
            module.punish(staff,targetId,new ModerationChoice(PunishmentType.BAN,"Test","Test reason","old-revision"));
            verifyNoInteractions(bridge);
            when(manager.isPluginEnabled("LiteBans")).thenReturn(false);
            module.punish(staff,targetId,choice); verifyNoInteractions(bridge);
            when(manager.isPluginEnabled("LiteBans")).thenReturn(true);
            Files.writeString(file,original.replace("30 days","60 days"));
            module.punish(staff,targetId,choice); verifyNoInteractions(bridge);
            Files.writeString(file,original);
            module.punish(staff,targetId,choice);
            verify(bridge).submit(staff,targetId,"Target",choice);
        }
    }

    private static void field(Object target,String name,Object value) throws Exception {
        var field=target.getClass().getDeclaredField(name); field.setAccessible(true); field.set(target,value);
    }
}
