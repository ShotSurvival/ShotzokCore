package com.shotzok.discord;

import com.shotzok.core.StrictYamlConfigLoader;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.*;
import net.dv8tion.jda.api.requests.restaction.AuditableRestAction;
import net.luckperms.api.model.user.User;
import net.luckperms.api.query.QueryOptions;
import net.luckperms.api.util.Tristate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DiscordRoleSyncTest {
    static final String ROLE = "123456789012345675";
    static final String DISCORD = DiscordStoreTest.USER;
    @TempDir Path directory;

    @Test void linkedRankIsGrantedThenRemovedAfterExpiryWithoutChangingOtherRoles() throws Exception {
        try (var f = new Fixture(directory)) {
            UUID id = f.link();
            var wanted = new AtomicReference<>(Set.of(ROLE));
            var sync = new DiscordRoleSync(f.module, ignored -> CompletableFuture.completedFuture(wanted.get()));
            sync.reconcile(DISCORD).get();
            verify(f.guild).addRoleToMember(f.member, f.role);
            assertEquals(Set.of(ROLE), f.module.store.managedRoles(f.guild.getId(), DISCORD).get());
            when(f.member.getRoles()).thenReturn(List.of(f.other, f.role));
            wanted.set(Set.of());
            sync.reconcile(DISCORD).get();
            verify(f.guild).removeRoleFromMember(f.member, f.role);
            verify(f.guild, never()).removeRoleFromMember(f.member, f.other);
            assertEquals(Set.of(), f.module.store.managedRoles(f.guild.getId(), DISCORD).get());
            assertEquals(id, f.module.store.minecraft(DISCORD).get());
        }
    }

    @Test void failedGrantKeepsDurableCleanupIntentAcrossUnlinkAndRestart() throws Exception {
        try (var f = new Fixture(directory)) {
            UUID id = f.link();
            when(f.add.submit()).thenReturn(CompletableFuture.failedFuture(new RuntimeException("uncertain response")));
            var sync = new DiscordRoleSync(f.module, ignored -> CompletableFuture.completedFuture(Set.of(ROLE)));
            assertThrows(ExecutionException.class, () -> sync.reconcile(DISCORD).get());
            assertTrue(f.module.store.managedRoles(f.guild.getId(), DISCORD).get().contains(ROLE));
            f.module.store.unlink(id, 300).get();
        }
        try (var f = new Fixture(directory)) {
            when(f.member.getRoles()).thenReturn(List.of(f.role, f.other));
            var sync = new DiscordRoleSync(f.module, ignored -> { throw new AssertionError("Unlinked accounts need no LuckPerms lookup"); });
            assertEquals(List.of(DISCORD), f.module.store.roleMembers(f.guild.getId(), "", 50).get());
            sync.reconcile(DISCORD).get();
            verify(f.guild).removeRoleFromMember(f.member, f.role);
            assertTrue(f.module.store.roleMembers(f.guild.getId(), "", 50).get().isEmpty());
        }
    }

    @Test void permissionServiceFailuresAndRoleHierarchyFailuresNeverRemoveOrGrant() throws Exception {
        try (var f = new Fixture(directory)) {
            f.link(); when(f.member.getRoles()).thenReturn(List.of(f.role));
            var unavailable = new DiscordRoleSync(f.module, ignored -> CompletableFuture.failedFuture(new IllegalStateException("unavailable")));
            assertThrows(ExecutionException.class, () -> unavailable.reconcile(DISCORD).get());
            verify(f.guild, never()).removeRoleFromMember(any(), any());
            when(f.self.canInteract(f.role)).thenReturn(false);
            var denied = new DiscordRoleSync(f.module, ignored -> CompletableFuture.completedFuture(Set.of(ROLE)));
            assertThrows(ExecutionException.class, () -> denied.reconcile(DISCORD).get());
            verify(f.guild, never()).addRoleToMember(any(), any());
        }
    }

    @Test void unlinkDuringLookupPreventsStaleGrant() throws Exception {
        try (var f = new Fixture(directory)) {
            UUID id = f.link();
            var desired = new CompletableFuture<Set<String>>();
            var began = new CountDownLatch(1);
            var sync = new DiscordRoleSync(f.module, ignored -> { began.countDown(); return desired; });
            var work = sync.reconcile(DISCORD);
            assertTrue(began.await(2, TimeUnit.SECONDS));
            f.module.store.unlink(id, 300).get();
            desired.complete(Set.of(ROLE));
            work.get();
            verify(f.guild, never()).addRoleToMember(any(), any());
            assertTrue(sync.requested());
        }
    }

    @Test void removingMappingCleansUpOnlyPreviouslyManagedRole() throws Exception {
        try (var f = new Fixture(directory)) {
            f.link();
            var sync = new DiscordRoleSync(f.module, ignored -> CompletableFuture.completedFuture(Set.of(ROLE)));
            sync.reconcile(DISCORD).get();
            when(f.member.getRoles()).thenReturn(List.of(f.role, f.other));
            f.yaml.set("role-sync.mappings", null); f.module.config = DiscordConfig.read(f.yaml);
            new DiscordRoleSync(f.module, ignored -> CompletableFuture.completedFuture(Set.of())).reconcile(DISCORD).get();
            verify(f.guild).removeRoleFromMember(f.member, f.role);
            verify(f.guild, never()).removeRoleFromMember(f.member, f.other);
        }
    }

    @Test void expiryIsAuditedBeforeReadingTheEffectiveLuckPermsPermission() {
        User user = mock(User.class, RETURNS_DEEP_STUBS);
        QueryOptions options = mock(QueryOptions.class);
        var data = user.getCachedData().getPermissionData(options);
        when(data.checkPermission("group.survival-plus")).thenReturn(Tristate.TRUE);
        doAnswer(call -> { when(data.checkPermission("group.survival-plus")).thenReturn(Tristate.FALSE); return null; }).when(user).auditTemporaryNodes();
        assertTrue(DiscordRoleSync.desired(user, options, List.of(new DiscordConfig.RoleMapping("group.survival-plus", ROLE))).isEmpty());
        var order = inOrder(user, user.getCachedData(), data);
        order.verify(user).auditTemporaryNodes();
        order.verify(user.getCachedData()).invalidate();
        order.verify(data).checkPermission("group.survival-plus");
    }

    static class Fixture extends DiscordDeliveryTest.Fixture {
        final org.bukkit.configuration.file.YamlConfiguration yaml;
        final Member member = mock(Member.class);
        final Role role = mock(Role.class), other = mock(Role.class);
        final AuditableRestAction<Void> add = mock(AuditableRestAction.class, RETURNS_SELF);
        final AuditableRestAction<Void> remove = mock(AuditableRestAction.class, RETURNS_SELF);
        Fixture(Path directory) throws Exception {
            super(directory);
            yaml = StrictYamlConfigLoader.load(Path.of("src/main/resources/discord.yml")).yaml();
            yaml.set("guild-id", guild.getId()); yaml.set("role-sync.mappings.survival-plus.role-id", ROLE);
            module.config = DiscordConfig.read(yaml);
            when(module.jda.getGuildById(guild.getId())).thenReturn(guild);
            var retrieve = mock(net.dv8tion.jda.api.requests.restaction.CacheRestAction.class, RETURNS_SELF);
            when(guild.retrieveMemberById(DISCORD)).thenReturn(retrieve);
            when(retrieve.submit()).thenReturn(CompletableFuture.completedFuture(member));
            when(member.getId()).thenReturn(DISCORD); when(member.getRoles()).thenReturn(List.of(other));
            when(role.getId()).thenReturn(ROLE); when(other.getId()).thenReturn("123456789012345676");
            when(guild.getRoleById(ROLE)).thenReturn(role);
            when(self.hasPermission(Permission.MANAGE_ROLES)).thenReturn(true); when(self.canInteract(role)).thenReturn(true);
            when(guild.addRoleToMember(member, role)).thenReturn(add); when(add.submit()).thenReturn(CompletableFuture.completedFuture(null));
            when(guild.removeRoleFromMember(member, role)).thenReturn(remove); when(remove.submit()).thenReturn(CompletableFuture.completedFuture(null));
        }
        UUID link() throws Exception {
            UUID id = UUID.randomUUID(); module.store.redeem(module.store.begin(id, 300).get(), DISCORD).get(); return id;
        }
    }
}
