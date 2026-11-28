package com.shotzok.core;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * The single source of every command ShotzokCore registers with Paper.
 *
 * <p>{@link ShotzokCorePlugin} registers exactly these entries, and the
 * case-insensitive command router ({@code ROUTED_COMMANDS}) is derived from
 * them. The router used to be a second, hand-maintained list; it silently fell
 * behind the registrations and {@code /BAL}, {@code /Auction},
 * {@code /TPADENY} and {@code /TpCancel} failed because their aliases were
 * never added to it. Adding a command or alias here now covers both.
 */
public final class CoreCommands {
    /**
     * One registered command.
     *
     * @param name        the Paper command label
     * @param description the Brigadier description
     * @param aliases     extra labels registered for the same command
     * @param route       the internal command name {@code onCommand} dispatches on
     */
    public record Spec(String name, String description, List<String> aliases, String route) {
        public Spec {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(description, "description");
            aliases = List.copyOf(aliases);
            Objects.requireNonNull(route, "route");
        }
    }

    private static final List<Spec> COMMANDS = List.of(
            command("settings", "Open your player settings."),
            command("menu", "Open the ShotSurvival menu."),
            command("nightvision", "Toggle your Night Vision setting.", "nv"),
            command("home", "Open and manage your homes."),
            command("leaderboards", "Open server leaderboards.", "leaderboard", "lbs"),
            command("keyshop", "Open the key cosmetics shop.", "keys"),
            command("shop", "Choose the Key Shop or Money Shop."),
            command("moneyshop", "Buy vanilla items with Money."),
            command("modpanel", "Open the Shotzok moderation panel.", "mod"),
            command("helperpanel", "Open the Shotzok helper panel."),
            command("invsee", "View an online player's inventory."),
            command("ecsee", "View an online player's ender chest."),
            command("ecclear", "Clear an online player's ender chest."),
            command("invclear", "Clear an online player's inventory."),
            command("spawn", "Teleport to spawn."),
            command("profile", "Open your profile."),
            command("ignore", "Ignore a player's social interactions."),
            command("unignore", "Allow an ignored player's social interactions."),
            command("rules", "View server rules."),
            command("store", "Get the ShotSurvival store link."),
            command("discord", "Get the ShotSurvival Discord link."),
            command("website", "Get the official ShotSurvival website link."),
            command("guide", "Show the ShotSurvival getting-started guide."),
            routed("help", "Show the ShotSurvival getting-started guide.", "guide"),
            command("whatsnew", "Read the latest ShotSurvival update notes.", "updates", "changelog"),
            command("analytics", "Show staff server analytics."),
            command("ranks", "Show the available ShotSurvival ranks and perks.", "rank"),
            command("creator", "Show the ShotSurvival Creator rank requirements."),
            command("checkrank", "Show your current rank and its remaining duration."),
            command("challenges", "Open the repeatable daily challenges.", "challenge", "challanges", "challange"),
            command("maintenance", "Manage ShotSurvival maintenance mode.", "maint", "maintenice"),
            command("adminpanel", "Open the Shotzok admin panel.", "apanel"),
            command("broadcast", "Broadcast a server message or open the broadcast GUI.", "bcast"),
            command("adminwipe", "Run a guarded full player data wipe."),
            command("rankpurchased", "Show a rank purchase actionbar notification."),
            command("keyspurchased", "Show a keys purchase actionbar notification."),
            command("rtpportal", "Manage RTP portal regions.", "rtpportals"),
            command("rtp", "Teleport to a safe random location."),
            command("tpa", "Request to teleport to another player."),
            command("tpahere", "Request that another player teleports to you."),
            command("tpaccept", "Accept a pending teleport request."),
            // tpadeny reads as the natural partner to tpaccept, and players
            // reach for it before tpdeny.
            command("tpdeny", "Deny a pending teleport request.", "tpadeny"),
            command("tpacancel", "Withdraw the teleport request you sent.", "tpcancel"),
            command("afkarea", "Manage ShotSurvival AFK reward regions.", "afkareas"),
            command("freekeys", "Claim the active Free Keys promotion."),
            command("report", "Report a player to the staff team."),
            command("bug", "Report a server bug."),
            command("reports", "Review player reports and bug reports."),
            command("vanish", "Toggle persistent staff vanish."),
            command("doublejump", "Manage WorldEdit double-jump regions.", "djump"),
            command("event", "Join events or manage reusable event presets."),
            command("sell", "Open the secure item Sell menu."),
            command("worth", "Browse the server Sell price catalogue.", "prices"),
            command("ah", "Browse, search, buy, sell and recover Auction House listings.", "auction"),
            command("bounty", "Browse player bounties, or place one with /bounty add.", "bounties", "bountis"),
            command("balance", "Show a ShotzokCore Money balance.", "bal"),
            command("money", "Show a ShotzokCore Money balance."),
            command("bank", "Manage your Money balance and physical cash."),
            command("deposit", "Deposit held cash into your Money balance."),
            command("withdraw", "Withdraw Money as physical cash."),
            command("dupe", "Review flagged cash duplication cases."),
            command("pay", "Transfer ShotzokCore Money to a player."),
            command("paytoggle", "Toggle incoming player Money payments."));

    private static final Set<String> ROUTED_ROOTS = deriveRoutedRoots(COMMANDS);

    private CoreCommands() {
    }

    /** Every registered command, in registration order. */
    public static List<Spec> all() {
        return COMMANDS;
    }

    /** Every registered label and alias, lower-case: the case-insensitive router's set. */
    public static Set<String> routedRoots() {
        return ROUTED_ROOTS;
    }

    static Set<String> deriveRoutedRoots(List<Spec> commands) {
        Set<String> roots = new LinkedHashSet<>();
        for (Spec spec : commands) {
            roots.add(spec.name().toLowerCase(Locale.ROOT));
            for (String alias : spec.aliases()) {
                roots.add(alias.toLowerCase(Locale.ROOT));
            }
        }
        return Set.copyOf(roots);
    }

    private static Spec command(String name, String description, String... aliases) {
        return new Spec(name, description, List.of(aliases), name);
    }

    private static Spec routed(String name, String description, String route) {
        return new Spec(name, description, List.of(), route);
    }
}
