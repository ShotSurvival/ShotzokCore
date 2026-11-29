package com.shotzok.discord;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import net.dv8tion.jda.api.entities.*;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.command.MessageContextInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.*;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.components.label.Label;
import net.dv8tion.jda.api.components.textinput.TextInput;
import net.dv8tion.jda.api.components.textinput.TextInputStyle;
import net.dv8tion.jda.api.modals.Modal;

/** Guild-scoped commands and actor-bound components. Never dispatches console commands. */
final class DiscordCommands extends ListenerAdapter {
    private final ShotzokDiscordModule bot;
    private final DiscordConfig config;
    private final DiscordRenderer render;
    DiscordCommands(ShotzokDiscordModule bot) { this.bot = bot; config = bot.config; render = bot.renderer; }

    void register(Guild guild) {
        var analytics = bot.plugin.discordAnalytics();
        List<CommandData> commands = commandDefinitions(config, analytics == null ? null : analytics.settings());
        for (CommandData command : commands) guild.upsertCommand(command).queue(ignored -> {}, failure -> bot.warn("Discord slash commands could not be registered. Check application command scope and guild permissions."));
    }
    static List<CommandData> commandDefinitions(DiscordConfig config) { return commandDefinitions(config, null); }
    /** {@code analytics} null or disabled leaves out /analytics; its texts come from analytics.yml. */
    static List<CommandData> commandDefinitions(DiscordConfig config, com.shotzok.analytics.AnalyticsSettings analytics) {
        List<CommandData> commands = new ArrayList<>(baseDefinitions(config));
        if (analytics != null && analytics.enabled()) {
            var period = new OptionData(OptionType.STRING, "period", analytics.discord().periodOption(), false);
            for (String choice : com.shotzok.analytics.AnalyticsPeriod.CHOICES)
                period.addChoice(DiscordRenderer.clip(analytics.period(choice), 100), choice);
            var player = new OptionData(OptionType.STRING, "player", analytics.discord().playerOption(), false)
                    .setRequiredLength(1, com.shotzok.core.PlayerNames.MAX_LENGTH);
            commands.add(Commands.slash("analytics", analytics.discord().commandDescription()).addOptions(period, player));
        }
        return List.copyOf(commands);
    }
    private static List<CommandData> baseDefinitions(DiscordConfig config) {
        List<CommandData> commands = new ArrayList<>();
        for (String name : List.of("profile", "balance", "keys", "server", "online", "top", "events", "myreports", "help", "link", "unlink", "case", "auction", "staff", "watch", "notifications")) {
            if (name.equals("watch") && !config.feature("auction-watchlists") || name.equals("notifications") && !config.feature("personal-notifications")) continue;
            String description = config.text("commands." + name, switch (name) {
                case "watch" -> "Manage Auction House watch alerts.";
                case "notifications" -> "Manage private Discord alerts.";
                default -> "";
            });
            if (description.isBlank()) continue;
            SlashCommandData command = Commands.slash(name, description);
            switch (name) {
                case "watch" -> command.addSubcommands(
                        new SubcommandData("add", config.text("commands.watch-add", "Watch new matching auction listings."))
                                .addOption(OptionType.STRING, "search", config.text("options.search", "Auction search query."), true),
                        new SubcommandData("list", config.text("commands.watch-list", "List your watched searches.")),
                        new SubcommandData("remove", config.text("commands.watch-remove", "Remove a watched search."))
                                .addOption(OptionType.INTEGER, "id", config.text("options.watch-id", "Watch ID."), true));
                case "notifications" -> command.addSubcommands(
                        new SubcommandData("show", config.text("commands.notifications-show", "Show your private alert settings.")),
                        new SubcommandData("set", config.text("commands.notifications-set", "Enable or disable an alert."))
                                .addOptions(new OptionData(OptionType.STRING, "category", config.text("options.notification-category", "Alert category."), true)
                                                .addChoice(config.text("labels.notification-watch", "Auction watches"), "watch")
                                                .addChoice(config.text("labels.notification-events", "Events"), "events")
                                                .addChoice(config.text("labels.notification-reports", "Report updates"), "reports"),
                                        new OptionData(OptionType.BOOLEAN, "enabled", config.text("options.enabled", "Whether to receive these alerts."), true)));
                case "profile" -> command.addSubcommands(
                        new SubcommandData("me", config.text("commands.me")),
                        new SubcommandData("player", config.text("commands.player")).addOption(OptionType.STRING, "player", config.text("options.player"), true),
                        new SubcommandData("user", config.text("commands.user")).addOption(OptionType.USER, "user", config.text("options.user"), true));
                case "balance", "keys" -> command.addOption(OptionType.STRING, "player", config.text("options.player"))
                        .addOption(OptionType.USER, "user", config.text("options.user"));
                case "link" -> command.addOptions(new OptionData(OptionType.STRING, "code", config.text("options.code"), true).setRequiredLength(DiscordStore.LINK_CODE_LENGTH, DiscordStore.LINK_CODE_LENGTH));
                case "auction" -> command.addOptions(new OptionData(OptionType.STRING, "search", config.text("options.search"), false).setRequiredLength(1, 120));
                case "top" -> {
                    var option = new OptionData(OptionType.STRING, "category", config.text("options.category"), true);
                    config.keys("boards").forEach(key -> option.addChoice(config.text("boards." + key), key));
                    command.addOptions(option);
                }
                case "case" -> command.addOptions(new OptionData(OptionType.STRING, "type", config.text("options.type"), true)
                        .addChoice(config.text("case-types.report"), "report").addChoice(config.text("case-types.bug"), "bug")
                        .addChoice(config.text("case-types.dupe"), "dupe"),
                        new OptionData(OptionType.STRING, "id", config.text("options.id"), true).setRequiredLength(1, 64));
            }
            commands.add(command);
        }
        if (config.feature("message-reports"))
            commands.add(Commands.message(config.text("commands.report-message", "Report message")));
        return List.copyOf(commands);
    }
    @Override public void onMessageContextInteraction(MessageContextInteractionEvent event) {
        if (!config.feature("message-reports") || !event.getName().equals(config.text("commands.report-message", "Report message"))
                || !guild(event.getGuild()) || !bot.usable()) {
            event.reply(render.message("unavailable")).setEphemeral(true).queue(); return;
        }
        String actor = event.getUser().getId();
        var target = event.getTarget();
        if (target.getAuthor().isBot() || target.getAuthor().getId().equals(actor)
                || !bot.interactions.allow(actor, config.number("interaction-cooldown-seconds") * 1000L)) {
            event.reply(render.message("invalid-action")).setEphemeral(true).queue(); return;
        }
        String excerpt = DiscordRenderer.clip(target.getContentRaw(), 350);
        if (!target.getAttachments().isEmpty()) {
            String attachments = target.getAttachments().stream().limit(3).map(a -> a.getFileName()).reduce((a, b) -> a + ", " + b).orElse("");
            excerpt = excerpt + "\nAttachments: " + DiscordRenderer.clip(attachments, 130);
        }
        String token = bot.interactions.put(actor, new MessageReportDraft(
                target.getAuthor().getId(), target.getAuthor().getName(), event.getGuild().getId(),
                event.getChannelId(), target.getId(), DiscordRenderer.clip(excerpt, 500)), 120);
        var reason = TextInput.create("reason", TextInputStyle.PARAGRAPH).setRequired(true).setRequiredRange(3, 500)
                .setPlaceholder(config.text("labels.report-reason-placeholder", "Describe what happened.")).build();
        event.replyModal(Modal.create("sc:report:" + token, config.text("labels.report-message", "Report message"))
                .addComponents(Label.of(config.text("labels.report-reason", "Reason"), reason)).build()).queue();
    }
    @Override public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
        if (event.getGuild() == null || !event.getGuild().getId().equals(config.guild())) {
            event.reply(render.message("guild-only")).setEphemeral(true).queue(); return;
        }
        String actor = event.getUser().getId();
        if (!bot.usable() || !bot.interactions.allow(actor, config.number("interaction-cooldown-seconds") * 1000L)) {
            event.reply(render.message(bot.usable() ? "rate-limited" : "unavailable")).setEphemeral(true).queue(); return;
        }
        boolean privateReply = Set.of("link", "unlink", "case", "myreports", "staff", "watch", "notifications", "analytics").contains(event.getName());
        event.deferReply(privateReply).queue(hook -> {
            try {
                switch (event.getName()) {
                    case "link" -> link(event, hook);
                    case "unlink" -> message(hook, "unlink-in-game");
                    case "watch" -> watch(event, hook);
                    case "notifications" -> notifications(event, hook);
                    case "staff" -> staffPage(new StaffView("home", 0, List.of(0L)), actor).whenComplete((page, failure) -> respond(hook, page, failure));
                    case "analytics" -> {
                        if (string(event, "player") != null) bot.analyticsPlayerView(actor, string(event, "player"))
                                .whenComplete((embed, failure) -> respond(hook, embed == null ? null : new Page(embed, List.of()), failure));
                        else analyticsPage(actor, Objects.requireNonNullElse(string(event, "period"), com.shotzok.analytics.AnalyticsPeriod.DEFAULT_CHOICE), "overview")
                                .whenComplete((page, failure) -> respond(hook, page, failure));
                    }
                    case "auction" -> view(new View("auction", Objects.requireNonNullElse(string(event, "search"), ""), 0), actor)
                            .whenComplete((page, failure) -> respond(hook, page, failure));
                    case "profile", "balance", "keys" -> {
                        String player = string(event, "player"), discord = event.getOption("user") == null ? null : event.getOption("user").getAsUser().getId();
                        if (player != null && discord != null) { message(hook, "invalid-action"); return; }
                        bot.resolve(player, discord, actor).thenCompose(uuid -> view(new View(event.getName(), uuid.toString(), 0), actor))
                                .whenComplete((page, failure) -> respond(hook, page, failure));
                    }
                    case "case" -> {
                        String type = string(event, "type"), id = string(event, "id");
                        bot.authorize(actor, type, false).thenCompose(ignored -> bot.caseData(type, id))
                                .whenComplete((entry, failure) -> { if (failure != null) error(hook, failure); else caseReply(hook, entry); });
                    }
                    default -> view(new View(event.getName(), Objects.requireNonNullElse(string(event, "category"), ""), 0), actor)
                            .whenComplete((page, failure) -> respond(hook, page, failure));
                }
            } catch (RuntimeException failure) { error(hook, failure); }
        });
    }
    private void link(SlashCommandInteractionEvent event, InteractionHook hook) {
        String actor = event.getUser().getId();
        bot.store.redeem(string(event, "code"), actor).whenComplete((link, failure) -> {
            if (failure != null) { error(hook, failure); return; }
            message(hook, "linked");
            bot.roleSync.request();
            bot.main(() -> {
                var player = org.bukkit.Bukkit.getPlayer(link.minecraft());
                if (player != null) bot.minecraft(player, "linked", Map.of("user", event.getUser().getName()));
                return null;
            });
        });
    }
    private void watch(SlashCommandInteractionEvent event, InteractionHook hook) {
        if (!config.feature("auction-watchlists")) { message(hook, "invalid-action"); return; }
        String actor = event.getUser().getId();
        bot.resolve(null, null, actor).thenCompose(ignored -> switch (event.getSubcommandName()) {
            case "list" -> bot.store.watches(actor).thenApply(watches -> watches.isEmpty()
                    ? config.text("messages.watch-empty", "You have no auction watches. Add one with /watch add.")
                    : config.text("messages.watch-list", "Your auction watches:\n%entries%")
                            .replace("%entries%", String.join("\n", watches.stream().map(w -> DiscordRenderer.render(
                                    config.text("labels.watch-entry", "#%id% • %query%"),
                                    Map.of("id", Long.toString(w.id()), "query", w.query()))).toList())));
            case "add" -> {
                String search = string(event, "search");
                if (search == null || search.isBlank() || search.length() > 120) throw new IllegalArgumentException("invalid-search");
                yield bot.main(() -> bot.plugin.discordAuctions(search, 0, 1)).thenCompose(result -> result)
                        .thenCompose(validated -> bot.main(() -> bot.plugin.discordAuctions("", 0, 1)).thenCompose(result -> result))
                        .thenCompose(page -> bot.store.addWatch(actor, search,
                                page.entries().isEmpty() ? 0 : Long.parseLong(page.entries().getFirst().get("listing"))))
                        .thenApply(w -> DiscordRenderer.render(config.text("messages.watch-added", "Watching %query% as #%id%."),
                                Map.of("id", Long.toString(w.id()), "query", w.query())));
            }
            case "remove" -> {
                long id = event.getOption("id") == null ? -1 : event.getOption("id").getAsLong();
                if (id <= 0) throw new IllegalArgumentException("invalid-action");
                yield bot.store.removeWatch(actor, id).thenApply(removed -> removed
                        ? config.text("messages.watch-removed", "Auction watch removed.")
                        : config.text("messages.watch-missing", "That watch was not found."));
            }
            default -> CompletableFuture.failedFuture(new IllegalArgumentException("invalid-action"));
        }).whenComplete((reply, failure) -> {
            if (failure != null) error(hook, failure);
            else hook.editOriginal(reply).setAllowedMentions(List.of()).queue();
        });
    }
    private void notifications(SlashCommandInteractionEvent event, InteractionHook hook) {
        if (!config.feature("personal-notifications")) { message(hook, "invalid-action"); return; }
        String actor = event.getUser().getId();
        bot.resolve(null, null, actor).thenCompose(ignored -> {
            if ("set".equals(event.getSubcommandName())) {
                String category = string(event, "category");
                if (!Set.of("watch", "events", "reports").contains(category) || event.getOption("enabled") == null)
                    return CompletableFuture.failedFuture(new IllegalArgumentException("invalid-action"));
                boolean enabled = event.getOption("enabled").getAsBoolean();
                return bot.store.setNotifications(actor, category, enabled).thenApply(done -> DiscordRenderer.render(
                        config.text("messages.notifications-updated", "%category% alerts are now %state%."),
                        Map.of("category", config.text("labels.notification-" + category, category),
                                "state", config.text("labels.notification-" + (enabled ? "on" : "off"), enabled ? "on" : "off"))));
            }
            if (!"show".equals(event.getSubcommandName())) return CompletableFuture.failedFuture(new IllegalArgumentException("invalid-action"));
            return bot.store.notifications(actor, "watch", true).thenCompose(watch -> bot.store.notifications(actor, "events", false)
                    .thenCompose(events -> bot.store.notifications(actor, "reports", true)
                            .thenApply(reports -> config.text("messages.notifications-show", "Private alerts: watches %watch%, events %events%, reports %reports%.")
                                    .replace("%watch%", state(watch)).replace("%events%", state(events)).replace("%reports%", state(reports)))));
        }).whenComplete((reply, failure) -> {
            if (failure != null) error(hook, failure);
            else hook.editOriginal(reply).setAllowedMentions(List.of()).queue();
        });
    }
    private String state(boolean enabled) { return config.text("labels.notification-" + (enabled ? "on" : "off"), enabled ? "on" : "off"); }
    @Override public void onButtonInteraction(ButtonInteractionEvent event) {
        if (!event.getComponentId().startsWith("sc:")) return;
        if (!guild(event.getGuild()) || !bot.usable()) { event.reply(render.message("unavailable")).setEphemeral(true).queue(); return; }
        String actor = event.getUser().getId();
        if (!bot.interactions.allow(actor, config.number("interaction-cooldown-seconds") * 1000L)) {
            event.reply(render.message("rate-limited")).setEphemeral(true).queue(); return;
        }
        try {
            String[] parts = event.getComponentId().split(":");
            if (parts.length == 4 && parts[1].equals("analytics")) {
                AnalyticsSession session = bot.interactions.get(parts[2], actor, AnalyticsSession.class, false);
                String action = parts[3];
                if (action.startsWith("page-")) {
                    String page = action.substring(5);
                    if (!com.shotzok.analytics.AnalyticsDashboardSettings.PAGES.contains(page)) throw new IllegalArgumentException("invalid-action");
                    event.deferEdit().queue(hook -> bot.authorizePermission(actor, com.shotzok.analytics.ShotzokAnalyticsModule.VIEW_PERMISSION)
                            .thenApply(ignored -> analyticsPage(actor, session.view, session.choice, page))
                            .whenComplete((result, failure) -> respond(hook, result, failure)));
                } else {
                    String choice = action.equals("refresh") ? session.choice : action.startsWith("period-") ? action.substring(7) : "";
                    if (!com.shotzok.analytics.AnalyticsPeriod.CHOICES.contains(choice)) throw new IllegalArgumentException("invalid-action");
                    event.deferEdit().queue(hook -> analyticsPage(actor, choice, session.page).whenComplete((page, failure) -> respond(hook, page, failure)));
                }
                return;
            }
            if (parts.length == 4 && parts[1].equals("staff")) {
                StaffSession session = bot.interactions.get(parts[2], actor, StaffSession.class, false);
                String action = parts[3];
                if (action.startsWith("case-")) {
                    int index = Integer.parseInt(action.substring(5));
                    if (index < 0 || index >= session.entries.size()) throw new IllegalArgumentException("invalid-action");
                    DiscordCase selected = session.entries.get(index);
                    event.deferEdit().queue(hook -> bot.authorize(actor, selected.type(), false)
                            .thenCompose(ignored -> bot.caseData(selected.type(), selected.id())).whenComplete((entry, failure) -> {
                                if (failure != null) error(hook, failure);
                                else {
                                    List<ActionRow> buttons = new ArrayList<>(render.caseButtons(entry));
                                    buttons.add(ActionRow.of(Button.secondary("sc:staff:" + parts[2] + ":refresh", config.text("labels.staff-back"))));
                                    hook.editOriginalEmbeds(render.caseEmbed(entry)).setComponents(buttons).setAllowedMentions(List.of()).queue();
                                }
                            }));
                } else {
                    StaffView next;
                    if (Set.of("home", "report", "bug", "dupe").contains(action)) next = new StaffView(action, 0, List.of(0L));
                    else {
                        int delta = switch (action) { case "next" -> 1; case "previous" -> -1; case "refresh" -> 0; default -> throw new IllegalArgumentException("invalid-action"); };
                        int page = session.view.page + delta;
                        if (page < 0 || page >= session.view.boundaries.size()) throw new IllegalArgumentException("invalid-action");
                        next = new StaffView(session.view.type, page, session.view.boundaries);
                    }
                    event.deferEdit().queue(hook -> staffPage(next, actor).whenComplete((page, failure) -> respond(hook, page, failure)));
                }
                return;
            }
            if (parts.length == 4 && parts[1].equals("page")) {
                View old = bot.interactions.get(parts[2], actor, View.class, false);
                int delta = switch (parts[3]) { case "next" -> 1; case "previous" -> -1; case "refresh" -> 0; default -> throw new IllegalArgumentException("invalid-action"); };
                View next = new View(old.kind, old.target, Math.max(0, old.page + delta));
                event.deferEdit().queue(hook -> view(next, actor).whenComplete((page, failure) -> respond(hook, page, failure))); return;
            }
            if (parts.length == 4 && parts[1].equals("confirm")) {
                Confirmation confirmation = bot.interactions.get(parts[2], actor, Confirmation.class, true);
                if (parts[3].equals("cancel")) { event.editMessage(render.message("cancelled")).setEmbeds(List.of()).setComponents(List.of()).queue(); return; }
                if (!parts[3].equals("yes")) throw new IllegalArgumentException("invalid-action");
                event.deferEdit().queue(hook -> {
                    hook.editOriginalComponents(List.of()).queue();
                    execute(hook, actor, confirmation.entry, confirmation.action, confirmation.reason, confirmation.recipient, confirmation.operation);
                }); return;
            }
            if (parts.length != 6 || !parts[1].equals("case")) throw new IllegalArgumentException("invalid-action");
            CaseAction action = new CaseAction(parts[2], parts[3], Long.parseLong(parts[4]), parts[5]);
            if (!Set.of("report", "bug", "dupe").contains(action.type)
                    || !Set.of("claim", "investigate", "note", "resolve", "reject", "history", "refresh", "release", "reissue").contains(action.action))
                throw new IllegalArgumentException("invalid-action");
            if (action.action.equals("refresh") || action.action.equals("history")) {
                event.deferReply(true).queue(hook -> bot.authorize(actor, action.type, false).thenCompose(ignored -> bot.caseData(action.type, action.id))
                        .whenComplete((entry, failure) -> {
                            if (failure != null) error(hook, failure);
                            else if (action.action.equals("history")) history(hook, entry, actor);
                            else caseReply(hook, entry);
                        })); return;
            }
            if (event.getMember() == null || event.getMember().getRoles().stream().noneMatch(role -> config.roles().contains(role.getId())))
                throw new IllegalStateException("no-permission");
            if (action.action.equals("claim") || action.action.equals("investigate")) {
                event.deferReply(true).queue(hook -> prepare(hook, actor, action, "", null)); return;
            }
            String token = bot.interactions.put(actor, action, 120);
            var reason = TextInput.create("reason", TextInputStyle.PARAGRAPH).setRequired(true).setRequiredRange(3, 750)
                    .setPlaceholder(config.text("labels.reason-placeholder")).build();
            var modal = Modal.create("sc:modal:" + token, config.text("labels." + action.action))
                    .addComponents(Label.of(config.text("labels.reason"), reason));
            if (action.action.equals("reissue")) modal.addComponents(Label.of(config.text("labels.recipient"),
                    TextInput.create("recipient", TextInputStyle.SHORT).setRequiredRange(1, com.shotzok.core.PlayerNames.MAX_LENGTH).build()));
            event.replyModal(modal.build()).queue();
        } catch (RuntimeException failure) { event.reply(render.message(ShotzokDiscordModule.errorKey(failure))).setEphemeral(true).queue(); }
    }
    @Override public void onModalInteraction(ModalInteractionEvent event) {
        if (event.getModalId().startsWith("sc:report:")) {
            if (!guild(event.getGuild()) || !bot.usable() || !config.feature("message-reports")) {
                event.reply(render.message("unavailable")).setEphemeral(true).queue(); return;
            }
            String actor = event.getUser().getId();
            try {
                MessageReportDraft draft = bot.interactions.get(event.getModalId().substring(10), actor, MessageReportDraft.class, true);
                String reason = event.getValue("reason") == null ? "" : event.getValue("reason").getAsString().trim();
                if (reason.length() < 3 || reason.length() > 500) throw new IllegalArgumentException("details-required");
                event.deferReply(true).queue(hook -> bot.resolve(null, null, actor)
                        .thenCompose(id -> bot.main(() -> Objects.requireNonNullElse(org.bukkit.Bukkit.getOfflinePlayer(id).getName(), config.text("labels.unavailable")))
                                .thenCompose(name -> bot.async(() -> bot.plugin.discordReports().discordSubmitMessage(
                                        id, name, actor, draft.authorId, draft.authorName, draft.guildId,
                                        draft.channelId, draft.messageId, draft.excerpt, reason))))
                        .whenComplete((id, failure) -> {
                            if (failure != null) error(hook, failure);
                            else hook.editOriginal(DiscordRenderer.render(config.text("messages.report-submitted", "Report %id% was sent to staff."), Map.of("id", id)))
                                    .setAllowedMentions(List.of()).queue();
                        }));
            } catch (RuntimeException failure) { event.reply(render.message(ShotzokDiscordModule.errorKey(failure))).setEphemeral(true).queue(); }
            return;
        }
        if (!event.getModalId().startsWith("sc:modal:")) return;
        if (!guild(event.getGuild()) || !bot.usable()) { event.reply(render.message("unavailable")).setEphemeral(true).queue(); return; }
        String actor = event.getUser().getId();
        try {
            CaseAction action = bot.interactions.get(event.getModalId().substring(9), actor, CaseAction.class, true);
            String reason = event.getValue("reason") == null ? "" : event.getValue("reason").getAsString().trim();
            String recipient = event.getValue("recipient") == null ? null : event.getValue("recipient").getAsString().trim();
            if (reason.length() < 3 || reason.length() > 750) throw new IllegalArgumentException("invalid-action");
            event.deferReply(true).queue(hook -> prepare(hook, actor, action, reason, recipient));
        } catch (RuntimeException failure) { event.reply(render.message(ShotzokDiscordModule.errorKey(failure))).setEphemeral(true).queue(); }
    }
    private void prepare(InteractionHook hook, String actor, CaseAction action, String reason, String recipientName) {
        boolean financial = action.action.equals("release") || action.action.equals("reissue");
        if (financial && !action.type.equals("dupe")) { message(hook, "invalid-action"); return; }
        bot.authorize(actor, action.type, resolving(action.action)).thenCompose(ignored -> bot.caseData(action.type, action.id))
                .thenCompose(entry -> {
                    if (entry.revision() != action.revision) throw new IllegalStateException("stale-case");
                    if (entry.closed() && Set.of("claim", "investigate", "resolve", "reject").contains(action.action)) throw new IllegalStateException("invalid-action");
                    if (!financial) { execute(hook, actor, entry, action.action, reason, null, null); return CompletableFuture.completedFuture(null); }
                    CompletableFuture<UUID> recipient = action.action.equals("reissue")
                            ? bot.resolve(recipientName, null, actor) : CompletableFuture.completedFuture(null);
                    return recipient.thenAccept(uuid -> {
                        String token = bot.interactions.put(actor, new Confirmation(entry, action.action, reason, uuid, UUID.randomUUID()), config.number("confirmation-expiry-seconds"));
                        var values = Map.of("action", config.text("labels." + action.action), "id", entry.id(), "reason", reason,
                                "recipient", recipientName == null ? entry.values().getOrDefault("players", "") : recipientName);
                        hook.editOriginalEmbeds(render.embed("confirmation", values)).setComponents(ActionRow.of(
                                Button.danger("sc:confirm:" + token + ":yes", config.text("labels.confirm")),
                                Button.secondary("sc:confirm:" + token + ":cancel", config.text("labels.cancel"))))
                                .setAllowedMentions(List.of()).queue();
                    });
                }).exceptionally(failure -> { error(hook, failure); return null; });
    }
    private void execute(InteractionHook hook, String actor, DiscordCase entry, String action, String reason, UUID recipient, UUID operation) {
        bot.authorize(actor, entry.type(), resolving(action)).thenCompose(authorized -> bot.review(entry, authorized, action, reason, recipient, operation))
                .whenComplete((success, failure) -> {
                    if (failure != null) error(hook, failure);
                    else { message(hook, Boolean.TRUE.equals(success) ? "case-updated" : "stale-case"); bot.sync(); }
                });
    }
    private static boolean resolving(String action) { return Set.of("resolve", "reject", "release", "reissue").contains(action); }
    private CompletableFuture<Page> view(View view, String actor) {
        Map<String, String> values = new HashMap<>(); values.put("id", config.text("server-address"));
        switch (view.kind) {
            case "profile", "balance", "keys" -> { return bot.profile(UUID.fromString(view.target)).thenApply(profile -> page(view, actor, profile, 1)); }
            case "server" -> { return CompletableFuture.completedFuture(page(view, actor, bot.serverValues, 1)); }
            case "help" -> { return CompletableFuture.completedFuture(page(view, actor, values, 1)); }
            case "online" -> { return bot.main(() -> bot.plugin.discordOnlineNames()).thenApply(names -> {
                values.put("total", Integer.toString(names.size())); return listPage(view, actor, values, names);
            }); }
            case "events" -> { return bot.main(() -> bot.plugin.discordEvent()).thenApply(event -> {
                values.putAll(event); if (values.getOrDefault("event", "").isBlank()) values.put("event", config.text("labels.none"));
                String phase = config.text("labels.phases." + values.getOrDefault("phase", "IDLE"));
                if (phase.isBlank()) phase = config.text("labels.unavailable"); values.put("phase", phase);
                return page(view, actor, values, 1);
            }); }
            case "top" -> {
                if (!config.keys("boards").contains(view.target)) return CompletableFuture.failedFuture(new IllegalArgumentException("invalid-action"));
                return bot.main(() -> bot.plugin.discordTop(view.target)).thenApply(entries -> {
                    values.put("category", config.text("boards." + view.target));
                    List<String> lines = new ArrayList<>();
                    for (int i = 0; i < entries.size(); i++) {
                        var entry = entries.get(i);
                        lines.add(plainTemplate(config.text("labels.top-line"), Map.of("position", Integer.toString(i + 1), "player", entry.name(), "value", entry.displayValue())));
                    }
                    return listPage(view, actor, values, lines);
                });
            }
            case "myreports" -> { return bot.resolve(null, null, actor).thenCompose(bot::reports).thenApply(entries -> {
                List<String> lines = entries.stream().map(entry -> plainTemplate(config.text("labels.report-line"), Map.of("id", entry.id(),
                        "category", entry.values().getOrDefault("category", ""), "status", config.text("labels.statuses." + entry.status())))).toList();
                return listPage(view, actor, values, lines);
            }); }
            case "auction" -> { return bot.main(() -> bot.plugin.discordAuctions(view.target, view.page, config.auctionPageSize())).thenCompose(result -> result).thenApply(result -> {
                values.put("query", view.target.isBlank() ? config.text("labels.auction-all") : view.target);
                List<Map<String, String>> listings = result.entries().stream().map(row -> {
                    var details = new HashMap<>(row);
                    details.put("time_left", duration(Long.parseLong(row.get("seconds"))));
                    return Map.copyOf(details);
                }).toList();
                List<String> entries = listings.stream().map(row -> plainTemplate(config.text("labels.auction-line"), row)).toList();
                values.put("entries", entries.isEmpty() ? config.text("labels.empty") : String.join("\n\n", entries));
                values.put("id", plainTemplate(config.text("labels.page"), Map.of("page", Integer.toString(result.page() + 1), "pages", Integer.toString(result.pages()))));
                values.put("page", Integer.toString(result.page() + 1)); values.put("pages", Integer.toString(result.pages()));
                values.put("shown", Integer.toString(listings.size()));
                return page(new View("auction", view.target, result.page()), actor, render.auctionEmbed(values, listings), result.pages());
            }); }
            default -> { return CompletableFuture.failedFuture(new IllegalArgumentException("invalid-action")); }
        }
    }
    private String duration(long seconds) {
        String path = "labels.auction-time-" + (seconds >= 86400 ? "days" : seconds >= 3600 ? "hours" : seconds >= 60 ? "minutes" : "soon");
        return plainTemplate(config.text(path, config.text("labels.auction-time")), Map.of("days", Long.toString(seconds / 86400),
                "hours", Long.toString(seconds / 3600 % 24), "minutes", Long.toString(seconds / 60 % 60)));
    }
    private CompletableFuture<Page> staffPage(StaffView view, String actor) {
        if (view.type.equals("home")) return bot.staffMember(actor).thenApply(ignored -> staffPage(view, actor, new ShotzokDiscordModule.StaffCases(List.of(), false, 0)));
        return bot.staffCases(actor, view.type, view.page, view.boundaries.get(view.page), config.number("page-size"))
                .thenApply(cases -> staffPage(view, actor, cases));
    }
    private Page staffPage(StaffView view, String actor, ShotzokDiscordModule.StaffCases cases) {
        List<Long> boundaries = new ArrayList<>(view.boundaries.subList(0, view.page + 1));
        if (cases.more()) boundaries.add(cases.nextBefore());
        StaffView saved = new StaffView(view.type, view.page, List.copyOf(boundaries));
        String token = bot.interactions.put(actor, new StaffSession(saved, cases.entries()), 300);
        String prefix = "sc:staff:" + token + ":";
        List<Button> navigation = new ArrayList<>();
        for (String type : List.of("report", "bug", "dupe")) navigation.add(Button.secondary(prefix + type, config.text("labels.staff-" + type)).withDisabled(view.type.equals(type)));
        List<ActionRow> rows = new ArrayList<>(); rows.add(ActionRow.of(navigation));
        List<Button> entries = new ArrayList<>();
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < cases.entries().size(); i++) {
            DiscordCase entry = cases.entries().get(i);
            var values = new HashMap<>(entry.values());
            values.put("id", entry.id()); values.put("status", config.text("labels.statuses." + entry.status()));
            lines.add(plainTemplate(config.text("labels.staff-line"), values));
            entries.add(Button.secondary(prefix + "case-" + i, DiscordRenderer.clip(plainTemplate(config.text("labels.staff-open"), values), 80)));
        }
        if (!entries.isEmpty()) rows.addAll(ActionRow.partitionOf(entries));
        if (!view.type.equals("home")) rows.add(ActionRow.of(
                Button.secondary(prefix + "previous", config.text("labels.previous")).withDisabled(view.page == 0),
                Button.secondary(prefix + "next", config.text("labels.next")).withDisabled(!cases.more()),
                Button.secondary(prefix + "refresh", config.text("labels.refresh"))));
        Map<String, String> values = Map.of("id", plainTemplate(config.text("labels.staff-page"), Map.of("page", Integer.toString(view.page + 1))),
                "category", config.text("labels.staff-" + view.type),
                "entries", view.type.equals("home") ? config.text("labels.staff-intro") : lines.isEmpty() ? config.text("labels.empty") : String.join("\n\n", lines));
        return new Page(render.embed("staff", values), rows);
    }
    private Page listPage(View view, String actor, Map<String, String> values, List<String> entries) {
        int size = config.number("page-size"), pages = Math.max(1, (entries.size() + size - 1) / size);
        int index = Math.min(view.page, pages - 1), start = index * size;
        values.put("entries", entries.isEmpty() ? config.text("labels.empty") : String.join("\n", entries.subList(start, Math.min(entries.size(), start + size))));
        values.put("id", plainTemplate(config.text("labels.page"), Map.of("page", Integer.toString(index + 1), "pages", Integer.toString(pages))));
        return page(new View(view.kind, view.target, index), actor, values, pages);
    }
    private Page page(View view, String actor, Map<String, String> values, int pages) {
        return page(view, actor, render.embed(view.kind, values), pages);
    }

    private CompletableFuture<Page> analyticsPage(String actor, String choice, String page) {
        return bot.analyticsDashboard(actor, choice).thenApply(view -> analyticsPage(actor, view, choice, page));
    }

    private Page analyticsPage(String actor, ShotzokDiscordModule.AnalyticsView view, String choice, String page) {
        var module = bot.plugin.discordAnalytics();
        if (module == null || !module.available()) throw new IllegalStateException("unavailable");
        var settings = module.settings();
        var cfg = settings.dashboard();
        if (!cfg.enabled()) return new Page(DiscordAnalyticsRenderer.embed(view.report(), settings, "command"), List.of());
        String token = bot.interactions.put(actor, new AnalyticsSession(view, choice, page), 300);
        var tabs = new ArrayList<Button>();
        for (String key : com.shotzok.analytics.AnalyticsDashboardSettings.PAGES)
            tabs.add(Button.secondary("sc:analytics:" + token + ":page-" + key, cfg.pages().get(key).label()).withDisabled(key.equals(page)));
        var periods = new ArrayList<Button>();
        for (String key : com.shotzok.analytics.AnalyticsPeriod.CHOICES)
            periods.add(Button.secondary("sc:analytics:" + token + ":period-" + key, DiscordRenderer.clip(settings.period(key), 80)).withDisabled(key.equals(choice)));
        periods.add(Button.secondary("sc:analytics:" + token + ":refresh", DiscordRenderer.clip(cfg.text("refresh"), 80)));
        var rows = new ArrayList<>(ActionRow.partitionOf(tabs));
        rows.add(ActionRow.of(periods));
        return new Page(DiscordAnalyticsRenderer.page(view.report(), settings, page, "command"), rows);
    }
    private Page page(View view, String actor, MessageEmbed embed, int pages) {
        String token = bot.interactions.put(actor, view, 300);
        List<Button> buttons = new ArrayList<>();
        if (pages > 1) {
            buttons.add(Button.secondary("sc:page:" + token + ":previous", config.text("labels.previous")).withDisabled(view.page <= 0));
            buttons.add(Button.secondary("sc:page:" + token + ":next", config.text("labels.next")).withDisabled(view.page + 1 >= pages));
        }
        if (!config.text("labels.refresh").isBlank()) buttons.add(Button.secondary("sc:page:" + token + ":refresh", config.text("labels.refresh")));
        return new Page(embed, buttons.isEmpty() ? List.of() : ActionRow.partitionOf(buttons));
    }
    private void history(InteractionHook hook, DiscordCase entry, String actor) {
        List<String> lines = entry.history().stream().limit(10).map(event -> plainTemplate(config.text("labels.history-line"), Map.of(
                "time", event.atMillis() == 0 ? "" : Instant.ofEpochMilli(event.atMillis()).toString(), "actor", event.actor(), "action", event.action(), "detail", event.detail()))).toList();
        hook.editOriginalEmbeds(render.embed("history", Map.of("id", entry.id(), "entries", lines.isEmpty() ? config.text("labels.empty") : String.join("\n\n", lines))))
                .setAllowedMentions(List.of()).queue();
    }
    private void caseReply(InteractionHook hook, DiscordCase entry) {
        hook.editOriginalEmbeds(render.caseEmbed(entry)).setComponents(render.caseButtons(entry)).setAllowedMentions(List.of()).queue();
    }
    private void respond(InteractionHook hook, Page page, Throwable failure) {
        if (failure != null) error(hook, failure);
        else hook.editOriginalEmbeds(page.embed).setComponents(page.buttons).setAllowedMentions(List.of()).queue();
    }
    private void error(InteractionHook hook, Throwable failure) { message(hook, ShotzokDiscordModule.errorKey(failure)); }
    private void message(InteractionHook hook, String key) {
        String message = render.message(key);
        if (key.equals("cash-rejected")) message = plainTemplate(message, Map.of("reason", "UNCONFIRMED"));
        hook.editOriginal(message).setEmbeds(List.of()).setComponents(List.of()).setAllowedMentions(List.of()).queue();
    }
    private boolean guild(Guild guild) { return guild != null && guild.getId().equals(config.guild()); }
    private static String string(SlashCommandInteractionEvent event, String key) { return event.getOption(key) == null ? null : event.getOption(key).getAsString(); }
    /** Compose plain values first; the embed renderer escapes them exactly once. */
    private static String plainTemplate(String text, Map<String, String> values) {
        var matcher = java.util.regex.Pattern.compile("%([a-z_]+)%").matcher(text); var out = new StringBuilder();
        while (matcher.find()) matcher.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(values.getOrDefault(matcher.group(1), "")));
        matcher.appendTail(out); return out.toString();
    }
    private record View(String kind, String target, int page) {}
    private record StaffView(String type, int page, List<Long> boundaries) {}
    private record StaffSession(StaffView view, List<DiscordCase> entries) {}
    private record Page(MessageEmbed embed, List<ActionRow> buttons) {}
    private record AnalyticsSession(ShotzokDiscordModule.AnalyticsView view, String choice, String page) {}
    private record CaseAction(String type, String id, long revision, String action) {}
    private record Confirmation(DiscordCase entry, String action, String reason, UUID recipient, UUID operation) {}
    private record MessageReportDraft(String authorId, String authorName, String guildId,
                                      String channelId, String messageId, String excerpt) {}
}
