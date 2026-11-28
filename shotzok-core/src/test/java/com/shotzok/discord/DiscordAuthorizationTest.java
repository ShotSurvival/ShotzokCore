package com.shotzok.discord;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.StrictYamlConfigLoader;
import com.shotzok.economy.bank.ShotzokBankModule;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.*;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.util.Tristate;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.ServicesManager;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class DiscordAuthorizationTest {
    @Test void everyAttemptNeedsCurrentDiscordRoleLinkAndBothMinecraftCashPermissions() throws Exception {
        var plugin = mock(ShotzokCorePlugin.class); var module = new ShotzokDiscordModule(plugin);
        var yaml = StrictYamlConfigLoader.load(Path.of("src/main/resources/discord.yml")).yaml();
        yaml.set("guild-id", "123456789012345670"); yaml.set("staff-role-ids", List.of("123456789012345671"));
        module.config = DiscordConfig.read(yaml); module.available = true;
        module.jda = mock(JDA.class); when(module.jda.getStatus()).thenReturn(JDA.Status.CONNECTED);
        var guild = mock(Guild.class, RETURNS_DEEP_STUBS); when(module.jda.getGuildById(module.config.guild())).thenReturn(guild);
        var member = mock(Member.class); var role = mock(Role.class); when(role.getId()).thenReturn("123456789012345671");
        when(guild.retrieveMemberById(DiscordStoreTest.USER).useCache(false).submit()).thenReturn(CompletableFuture.completedFuture(member));
        var storage = mock(DiscordStore.class);
        var field = ShotzokDiscordModule.class.getDeclaredField("store"); field.setAccessible(true); field.set(module, storage);
        var bank = mock(ShotzokBankModule.class); when(plugin.discordBank()).thenReturn(bank);
        when(bank.discordPermission(false)).thenReturn("shotzokcore.dupe.review"); when(bank.discordPermission(true)).thenReturn("shotzokcore.dupe.resolve");
        UUID staff = UUID.randomUUID(); var offline = mock(OfflinePlayer.class); when(offline.getName()).thenReturn("StaffName");
        var manager = mock(ServicesManager.class);
        @SuppressWarnings("unchecked") RegisteredServiceProvider<LuckPerms> registration = mock(RegisteredServiceProvider.class);
        var luck = mock(LuckPerms.class, RETURNS_DEEP_STUBS); var user = mock(net.luckperms.api.model.user.User.class, RETURNS_DEEP_STUBS);
        when(manager.getRegistration(LuckPerms.class)).thenReturn(registration); when(registration.getProvider()).thenReturn(luck);
        when(luck.getUserManager().loadUser(staff)).thenReturn(CompletableFuture.completedFuture(user));
        var permissions = user.getCachedData().getPermissionData(luck.getContextManager().getStaticQueryOptions());
        when(permissions.checkPermission(anyString())).thenReturn(Tristate.FALSE);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true); bukkit.when(Bukkit::getServicesManager).thenReturn(manager);
            bukkit.when(() -> Bukkit.getOfflinePlayer(staff)).thenReturn(offline);
            when(member.getRoles()).thenReturn(List.of());
            assertDenied(module); verifyNoInteractions(storage);
            when(member.getRoles()).thenReturn(List.of(role));
            when(storage.minecraft(DiscordStoreTest.USER)).thenReturn(CompletableFuture.completedFuture(null)); assertDenied(module);
            when(storage.minecraft(DiscordStoreTest.USER)).thenReturn(CompletableFuture.completedFuture(staff)); assertDenied(module);
            when(permissions.checkPermission("shotzokcore.dupe.resolve")).thenReturn(Tristate.TRUE); assertDenied(module);
            when(permissions.checkPermission("shotzokcore.dupe.review")).thenReturn(Tristate.TRUE);
            assertEquals(staff, module.authorize(DiscordStoreTest.USER, "dupe", true).get().minecraft());
            when(permissions.checkPermission("shotzokcore.dupe.resolve")).thenReturn(Tristate.FALSE); assertDenied(module);
            when(permissions.checkPermission("shotzokcore.dupe.resolve")).thenReturn(Tristate.TRUE);
            when(member.getRoles()).thenReturn(List.of()); assertDenied(module);
        } finally { module.onDisable(); }
    }
    private static void assertDenied(ShotzokDiscordModule module) {
        assertThrows(ExecutionException.class, () -> module.authorize(DiscordStoreTest.USER, "dupe", true).get());
    }
}
