package com.shotzok.discord;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.*;
import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import net.dv8tion.jda.api.requests.ErrorResponse;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.model.user.User;
import net.luckperms.api.query.QueryOptions;
import org.bukkit.Bukkit;

/** One-way, serialized reconciliation. Only explicitly mapped or previously tracked roles are touched. */
final class DiscordRoleSync {
    private final ShotzokDiscordModule bot;
    private final java.util.function.Function<UUID, CompletableFuture<Set<String>>> permissions;
    private final AtomicBoolean syncing = new AtomicBoolean();
    private volatile boolean requested;
    private volatile long lastWarning;

    DiscordRoleSync(ShotzokDiscordModule bot) { this.bot = bot; this.permissions = this::desired; }
    DiscordRoleSync(ShotzokDiscordModule bot, java.util.function.Function<UUID, CompletableFuture<Set<String>>> permissions) {
        this.bot = bot; this.permissions = permissions;
    }
    void request() { requested = true; }
    void tick() {
        if (!bot.usable() || !bot.config.bool("role-sync.enabled") || !syncing.compareAndSet(false, true)) return;
        requested = false;
        page("").whenComplete((ignored, failure) -> {
            syncing.set(false);
            if (failure != null) warn();
        });
    }
    boolean requested() { return requested; }

    private CompletableFuture<Void> page(String after) {
        if (!bot.usable()) return CompletableFuture.completedFuture(null);
        return bot.store.roleMembers(bot.config.guild(), after, 50).thenCompose(members -> {
            CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
            for (String discord : members) chain = chain.thenCompose(ignored -> reconcile(discord).exceptionally(failure -> {
                if (!bot.closing) warn(); return null;
            }));
            return chain.thenCompose(ignored -> members.size() < 50 ? CompletableFuture.completedFuture(null) : page(members.getLast()));
        });
    }

    CompletableFuture<Void> reconcile(String discord) {
        if (!bot.usable()) return CompletableFuture.failedFuture(new IllegalStateException("unavailable"));
        Guild guild = bot.jda.getGuildById(bot.config.guild());
        if (guild == null) return CompletableFuture.failedFuture(new IllegalStateException("unavailable"));
        return bot.store.minecraft(discord).thenCompose(minecraft -> (minecraft == null ? CompletableFuture.<Set<String>>completedFuture(Set.of()) : permissions.apply(minecraft)).thenCompose(desired ->
                bot.store.managedRoles(guild.getId(), discord).thenCompose(tracked -> {
                    Set<String> managed = new TreeSet<>(tracked);
                    if (minecraft != null) bot.config.roleMappings().forEach(mapping -> managed.add(mapping.role()));
                    if (managed.isEmpty()) return CompletableFuture.completedFuture(null);
                    return guild.retrieveMemberById(discord).useCache(false).submit().thenCompose(member -> {
                        return bot.store.minecraft(discord).thenCompose(current -> {
                        if (!Objects.equals(current, minecraft)) { request(); return CompletableFuture.completedFuture(null); }
                        CompletableFuture<Void> sequence = CompletableFuture.completedFuture(null);
                        for (String id : managed) sequence = sequence.thenCompose(ignored -> apply(guild, member, minecraft, id, desired.contains(id)));
                        return sequence;
                        });
                    }).exceptionallyCompose(failure -> {
                        if (ShotzokDiscordModule.unwrap(failure) instanceof ErrorResponseException error
                                && error.getErrorResponse() == ErrorResponse.UNKNOWN_MEMBER) {
                            CompletableFuture<Void> sequence = CompletableFuture.completedFuture(null);
                            for (String id : tracked) sequence = sequence.thenCompose(ignored -> bot.store.forgetRole(guild.getId(), discord, id));
                            return sequence;
                        }
                        return CompletableFuture.failedFuture(failure);
                    });
                })));
    }

    private CompletableFuture<Set<String>> desired(UUID minecraft) {
        if (minecraft == null || bot.config.roleMappings().isEmpty()) return CompletableFuture.completedFuture(Set.of());
        return bot.main(() -> {
            var registration = Bukkit.getServicesManager().getRegistration(LuckPerms.class);
            if (registration == null) throw new IllegalStateException("LuckPerms unavailable");
            return registration.getProvider();
        }).thenCompose(luck -> luck.getUserManager().loadUser(minecraft).thenApplyAsync(user -> {
            try {
                // LuckPerms owns expiry and inheritance; never reconstruct permissions from primary-group names.
                luck.getGroupManager().getLoadedGroups().forEach(group -> group.auditTemporaryNodes());
                return desired(user, luck.getContextManager().getStaticQueryOptions(), bot.config.roleMappings());
            } finally { luck.getUserManager().cleanupUser(user); }
        }, bot.io));
    }

    static Set<String> desired(User user, QueryOptions options, List<DiscordConfig.RoleMapping> mappings) {
        user.auditTemporaryNodes();
        user.getCachedData().invalidate();
        var permissions = user.getCachedData().getPermissionData(options);
        Set<String> desired = new HashSet<>();
        for (var mapping : mappings) if (permissions.checkPermission(mapping.permission()).asBoolean()) desired.add(mapping.role());
        return Set.copyOf(desired);
    }

    private CompletableFuture<Void> apply(Guild guild, Member member, UUID minecraft, String id, boolean wanted) {
        if (!bot.usable()) return CompletableFuture.failedFuture(new IllegalStateException("unavailable"));
        Role role = guild.getRoleById(id);
        if (role == null) {
            if (wanted) return CompletableFuture.failedFuture(new IllegalStateException("Configured role missing"));
            return bot.store.forgetRole(guild.getId(), member.getId(), id);
        }
        if (role.isPublicRole() || role.isManaged() || !guild.getSelfMember().hasPermission(Permission.MANAGE_ROLES)
                || !guild.getSelfMember().canInteract(role))
            return CompletableFuture.failedFuture(new IllegalStateException("Role hierarchy or permissions unavailable"));
        boolean present = member.getRoles().stream().anyMatch(current -> current.getId().equals(id));
        if (wanted) {
            return bot.store.trackRole(guild.getId(), member.getId(), id, minecraft).thenCompose(stillLinked -> {
                if (!stillLinked || !bot.usable()) { request(); return CompletableFuture.completedFuture(null); }
                if (present) return CompletableFuture.completedFuture(null);
                // Atomic individual-role endpoints preserve unrelated concurrent role changes.
                return guild.addRoleToMember(member, role).reason("ShotSurvival LuckPerms role sync").submit();
            });
        }
        CompletableFuture<Void> remove = present ? guild.removeRoleFromMember(member, role)
                .reason("ShotSurvival rank expired, removed or account unlinked").submit() : CompletableFuture.completedFuture(null);
        return remove.thenCompose(ignored -> bot.store.forgetRole(guild.getId(), member.getId(), id));
    }

    private void warn() {
        long now = System.currentTimeMillis();
        if (now - lastWarning < 60_000) return;
        lastWarning = now;
        bot.plugin.getLogger().warning("Discord role sync will retry. Check LuckPerms, mapped role IDs, Manage Roles and the bot role hierarchy.");
    }
}
