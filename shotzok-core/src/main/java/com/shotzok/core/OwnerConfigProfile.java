package com.shotzok.core;

import java.util.List;

/** Reviewed owner-managed boundaries for the bounded config cohorts. */
public record OwnerConfigProfile(
        String resourceName,
        List<String> ownerManagedSections
) {
    public static final OwnerConfigProfile BROADCAST = profile(
            "broadcast.yml",
            "menu.presets");
    public static final OwnerConfigProfile RULES = profile(
            "rules.yml",
            "rules",
            "categories",
            "gui.rule-slots",
            "gui.category-slots");
    public static final OwnerConfigProfile LINKS = profile(
            "links.yml",
            "links");
    public static final OwnerConfigProfile STARTUP_BANNER = profile(
            "startup-banner.yml",
            "enabled",
            "lines");
    public static final OwnerConfigProfile GUIDE = profile(
            "guide.yml",
            "menu.buttons");
    public static final OwnerConfigProfile PROFILE = profile(
            "profile.yml",
            "gui.items",
            "gui.slots");
    public static final OwnerConfigProfile KILL_REWARDS = profile(
            "kill-rewards.yml",
            "rewards.rank-permissions");
    public static final OwnerConfigProfile HOMES = profile(
            "homes.yml",
            "limits.permission-limits",
            "teleport.cooldown-permissions",
            "fallback-gui.home-slots",
            "messages.help");
    public static final OwnerConfigProfile REPORTS = profile(
            "reports.yml",
            "categories.report",
            "categories.bug");
    public static final OwnerConfigProfile MOD_PANEL = profile(
            "mod-panel.yml",
            "freeze.allowed-commands",
            "litebans.ban-reasons",
            "litebans.mute-reasons",
            "sign-moderation",
            "menus.players.player-slots",
            "menus.reasons.reason-slots",
            "helper-panel");

    public static final OwnerConfigProfile ADMIN_PANEL = profile(
            "admin-panel.yml",
            "security.dialog",
            "security.allowed-staff-uuids",
            "security.allowed-staff",
            "security.reset-keys",
            "staff",
            "messages",
            "sounds",
            "menus");
    public static final OwnerConfigProfile VANISH = profile(
            "vanish.yml",
            "feedback",
            "menu",
            "container-view",
            "messages",
            "sounds");
    public static final OwnerConfigProfile EVENTS = profile(
            "events.yml",
            "combat",
            "ground-removal",
            "celebration",
            "phases",
            "join.countdown-broadcast-seconds",
            "pre-game.allowed-commands",
            "live.countdown-sound-seconds",
            "live.allowed-commands",
            "text",
            "disconnect-policies",
            "validation-labels",
            "defaults.winner-commands",
            "world-themes",
            "messages",
            "menus",
            "sounds");
    public static final OwnerConfigProfile TPA = profile(
            "tpa.yml",
            "economy",
            "requests",
            "safety",
            "cooldown",
            "composer-dialog",
            "composer-fallback",
            "outgoing-confirm-gui",
            "incoming-confirm-gui",
            "chat-buttons",
            "messages",
            "sounds");
    public static final OwnerConfigProfile DOUBLE_JUMP = profile(
            "double-jump.yml",
            "use-permission",
            "regions",
            "tiers",
            "effects",
            "messages");
    public static final OwnerConfigProfile MAINTENANCE = profile(
            "maintenance.yml",
            "enabled",
            "bypass-op",
            "allowed-players",
            "allowed-player-names",
            "motd.line-1",
            "motd.line-2",
            "messages");
    public static final OwnerConfigProfile SPAWN = profile(
            "spawn.yml",
            "spawn",
            "end-entity-exit",
            "teleport.bypass-warmup-permission",
            "teleport.cooldown-permissions",
            "teleport.sounds",
            "messages");
    public static final OwnerConfigProfile RANKS = profile(
            "ranks.yml",
            "menu.ranks",
            "creator-menu.items",
            "check-rank",
            "messages");

    public static final OwnerConfigProfile BOUNTIES = profile(
            "bounties.yml",
            "enabled",
            "permissions",
            "limits",
            "policy",
            "head-opens-add-flow",
            "notifications",
            "currency-symbol",
            "gui",
            "search-input",
            "add-input",
            "sounds",
            "messages");
    public static final OwnerConfigProfile CHALLENGES = profile(
            "challenges.yml",
            "enabled",
            "database",
            "consumer",
            "schedule",
            "selection",
            "pinning",
            "definitions",
            "gui",
            "admin-menu",
            "messages",
            "sounds");
    public static final OwnerConfigProfile RTP = profile(
            "rtp-portals.yml",
            "rank-benefits",
            "anti-esp",
            "enabled",
            "defaults",
            "command",
            "engine",
            "cooldown-store",
            "safety",
            "messages",
            "sounds",
            "portals");
    public static final OwnerConfigProfile AUCTION = profile(
            "auction-house.yml",
            "rank-benefits",
            "enabled",
            "listing-duration-seconds",
            "limits",
            "worker",
            "permissions",
            "confirmation",
            "browse",
            "search",
            "search-input",
            "purchase",
            "shulker-preview",
            "yours",
            "messages",
            "sounds");
    public static final OwnerConfigProfile ECONOMY_OPERATIONS = profile(
            "economy-operations.yml",
            "enabled",
            "permissions",
            "confirmation",
            "pagination",
            "reason",
            "rate-limit",
            "messages");
    public static final OwnerConfigProfile WORTH = profile(
            "worth.yml",
            "enabled",
            "permission",
            "gui",
            "search",
            "search-input",
            "messages",
            "sounds");
    public static final OwnerConfigProfile FREE_KEYS = profile(
            "free-keys.yml",
            "campaign",
            "labels",
            "messages",
            "sounds",
            "menus");
    public static final OwnerConfigProfile KEYSHOP = profile(
            "keyshop.yml",
            "currency",
            "luckperms",
            "timed-key-reward",
            "timed-gear",
            "sounds",
            "preview",
            "balance-item",
            "back-item",
            "status",
            "main-menu",
            "category-menu",
            "confirm",
            "colors",
            "suffixes",
            "gear",
            "messages");
    public static final OwnerConfigProfile AFK_REWARDS = profile(
            "afk-rewards.yml", "enabled", "areas", "rewards", "messages");
    /** The owner's own notes: a deleted title, author or page list is never restored. */
    public static final OwnerConfigProfile UPDATE_BOOK = profile(
            "update-book.yml", "book");
    /** The owner's tracked-command list: a deleted feature is never restored. */
    public static final OwnerConfigProfile ANALYTICS = profile(
            "analytics.yml", "feature-usage.features");

    public static final List<OwnerConfigProfile> A4_1_COHORT = List.of(
            BROADCAST,
            RULES,
            LINKS,
            GUIDE,
            PROFILE,
            KILL_REWARDS,
            HOMES,
            REPORTS,
            MOD_PANEL);

    public static final List<OwnerConfigProfile> A4_2_COHORT = List.of(
            ADMIN_PANEL,
            VANISH,
            EVENTS,
            TPA,
            DOUBLE_JUMP,
            MAINTENANCE,
            SPAWN,
            RANKS);

    public static final List<OwnerConfigProfile> A4_3_COHORT = List.of(
            BOUNTIES,
            CHALLENGES,
            RTP,
            AUCTION,
            ECONOMY_OPERATIONS,
            WORTH,
            FREE_KEYS,
            KEYSHOP);

    public static final List<OwnerConfigProfile> A4_4_COHORT = List.of(
            AFK_REWARDS,
            UPDATE_BOOK,
            ANALYTICS);

    public OwnerConfigProfile {
        if (resourceName == null || resourceName.isBlank()) {
            throw new IllegalArgumentException("resourceName must not be blank");
        }
        ownerManagedSections = List.copyOf(ownerManagedSections);
        if (ownerManagedSections.stream().anyMatch(
                path -> path == null || path.isBlank())) {
            throw new IllegalArgumentException(
                    "owner-managed config paths must not be null or blank");
        }
    }

    private static OwnerConfigProfile profile(
            String resourceName,
            String... ownerManagedSections
    ) {
        return new OwnerConfigProfile(
                resourceName,
                List.of(ownerManagedSections));
    }
}
