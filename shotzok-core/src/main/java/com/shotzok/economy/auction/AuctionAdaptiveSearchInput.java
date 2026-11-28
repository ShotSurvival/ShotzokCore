package com.shotzok.economy.auction;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.text.ConfigText;
import com.shotzok.settings.ClientSupport;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.logging.Level;
import net.kyori.adventure.text.event.ClickCallback;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

/**
 * Owns single-use external search input sessions. Search text is handed directly
 * to the existing bounded parser/controller and is never dispatched as a command.
 */
public final class AuctionAdaptiveSearchInput<C> implements AutoCloseable {
    private static final String INPUT_KEY = "shotzok_auction_query";

    private final ShotzokCorePlugin plugin;
    private final ClientSupport clientSupport;
    private final AuctionSearchInputConfig config;
    private final int maximumQueryLength;
    private final Function<C, String> currentQuery;
    private final Consumer<SearchResult<C>> submit;
    private final BiConsumer<Player, C> cancel;
    private final BiConsumer<Player, C> anvil;
    private final BedrockFormBackend bedrockForms;
    private final AuctionSignInputBridge sign;
    private final Map<UUID, Session> sessions = new HashMap<>();
    private boolean closing;

    public AuctionAdaptiveSearchInput(
            ShotzokCorePlugin plugin,
            ClientSupport clientSupport,
            AuctionSearchInputConfig config,
            int maximumQueryLength,
            Function<C, String> currentQuery,
            Consumer<SearchResult<C>> submit,
            BiConsumer<Player, C> cancel,
            BiConsumer<Player, C> anvil
    ) {
        this(plugin, clientSupport, config, maximumQueryLength, currentQuery,
                submit, cancel, anvil,
                new ReflectiveBedrockFormBackend(),
                createSignBridge(plugin));
    }

    AuctionAdaptiveSearchInput(
            ShotzokCorePlugin plugin,
            ClientSupport clientSupport,
            AuctionSearchInputConfig config,
            int maximumQueryLength,
            Function<C, String> currentQuery,
            Consumer<SearchResult<C>> submit,
            BiConsumer<Player, C> cancel,
            BiConsumer<Player, C> anvil,
            BedrockFormBackend bedrockForms,
            AuctionSignInputBridge sign
    ) {
        this.plugin = plugin;
        this.clientSupport = clientSupport;
        this.config = config;
        this.maximumQueryLength = maximumQueryLength;
        this.currentQuery = currentQuery;
        this.submit = submit;
        this.cancel = cancel;
        this.anvil = anvil;
        this.bedrockForms = bedrockForms;
        this.sign = sign;
    }

    public void open(Player player, C context) {
        requireMain();
        cancelExisting(player.getUniqueId());
        ClientSupport.ClientCapabilities capabilities = clientSupport.capabilities(player);
        List<AuctionSearchInputMode> route = AuctionSearchInputRouter.route(
                capabilities, clientSupport.shouldUseDialog(player), config);
        for (AuctionSearchInputMode mode : route) {
            if (open(player, context, mode)) {
                return;
            }
        }
        anvil.accept(player, context);
    }

    private boolean open(
            Player player,
            C context,
            AuctionSearchInputMode mode
    ) {
        if (mode == AuctionSearchInputMode.ANVIL) {
            anvil.accept(player, context);
            return true;
        }
        UUID nonce = UUID.randomUUID();
        Session session = new Session(
                player.getUniqueId(), nonce, context, mode,
                System.nanoTime() + config.timeout().toNanos());
        sessions.put(player.getUniqueId(), session);
        session.timeout = plugin.getServer().getScheduler().runTaskLater(
                plugin,
                () -> timeout(player.getUniqueId(), nonce),
                Math.max(1L, config.timeout().toSeconds() * 20L));
        boolean opened;
        try {
            opened = switch (mode) {
                case DIALOG -> openDialog(player, session);
                case FORM -> openBedrockForm(player, session);
                case SIGN -> sign != null && sign.open(
                        player, nonce, initial(context), config.signPrompt(),
                        (signedPlayer, value) -> acceptSign(signedPlayer, nonce, value));
                case ANVIL -> true;
            };
        } catch (UnsupportedOperationException | IllegalStateException exception) {
            plugin.getLogger().log(
                    Level.WARNING,
                    "Auction search provider " + mode + " is unavailable; trying fallback.",
                    exception);
            opened = false;
        } catch (LinkageError error) {
            plugin.getLogger().warning(
                    "Auction search provider " + mode
                            + " is not linked on this server; trying fallback: "
                            + error.getClass().getSimpleName());
            opened = false;
        }
        if (!opened) {
            discard(session);
        }
        return opened;
    }

    private boolean openDialog(Player player, Session session) {
        C context = session.context;
        var input = DialogInput.text(INPUT_KEY, ConfigText.parse(config.dialogLabel()))
                .width(config.dialogWidth())
                .initial(initial(context))
                .maxLength(maximumQueryLength)
                .build();
        ClickCallback.Options options = ClickCallback.Options.builder()
                .uses(1)
                .lifetime(config.timeout())
                .build();
        ActionButton searchButton = ActionButton.builder(ConfigText.parse(config.dialogSearch()))
                .action(DialogAction.customClick((response, audience) -> {
                    if (audience instanceof Player clicked) {
                        String value = response.getText(INPUT_KEY);
                        onMain(() -> accept(clicked, session.nonce, value));
                    }
                }, options))
                .build();
        ActionButton cancelButton = ActionButton.builder(ConfigText.parse(config.dialogCancel()))
                .action(DialogAction.customClick((response, audience) -> {
                    if (audience instanceof Player clicked) {
                        onMain(() -> cancel(clicked, session.nonce));
                    }
                }, options))
                .build();
        player.showDialog(Dialog.create(factory -> factory.empty()
                .base(DialogBase.builder(ConfigText.parse(config.dialogTitle()))
                        .canCloseWithEscape(false)
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .inputs(List.of(input))
                        .build())
                .type(DialogType.confirmation(searchButton, cancelButton))));
        return true;
    }

    private boolean openBedrockForm(Player player, Session session) {
        return bedrockForms.send(
                player.getUniqueId(),
                config,
                initial(session.context),
                value -> onMain(() -> accept(player, session.nonce, value)),
                () -> onMain(() -> cancel(player, session.nonce)));
    }

    void acceptSign(Player player, UUID nonce, String value) {
        onMain(() -> accept(player, nonce, value));
    }

    private void accept(Player player, UUID nonce, String value) {
        requireMain();
        Session session = claim(player, nonce);
        if (session == null) {
            return;
        }
        submit.accept(new SearchResult(player, session.context, value == null ? "" : value));
    }

    private void cancel(Player player, UUID nonce) {
        requireMain();
        Session session = claim(player, nonce);
        if (session != null) {
            cancel.accept(player, session.context);
        }
    }

    private Session claim(Player player, UUID nonce) {
        Session session = sessions.get(player.getUniqueId());
        if (closing || session == null || !session.nonce.equals(nonce)
                || session.deadlineNanos < System.nanoTime()
                || !player.isOnline()) {
            return null;
        }
        sessions.remove(player.getUniqueId(), session);
        cleanup(session);
        return session;
    }

    public void cancelPlayer(Player player, boolean restoreContext) {
        requireMain();
        Session session = cancelExisting(player.getUniqueId());
        if (session != null && session.mode == AuctionSearchInputMode.DIALOG) {
            player.closeDialog();
        }
        if (restoreContext && session != null && player.isOnline()) {
            cancel.accept(player, session.context);
        }
    }

    public boolean isUsing(Player player, AuctionSearchInputMode mode) {
        Session session = sessions.get(player.getUniqueId());
        return session != null && session.mode == mode;
    }

    private Session cancelExisting(UUID playerId) {
        Session session = sessions.remove(playerId);
        if (session != null) {
            discard(session);
        }
        return session;
    }

    private void timeout(UUID playerId, UUID nonce) {
        Session session = sessions.get(playerId);
        if (session == null || !session.nonce.equals(nonce)) {
            return;
        }
        sessions.remove(playerId, session);
        cleanup(session);
        Player player = Bukkit.getPlayer(playerId);
        if (player != null && player.isOnline() && !closing) {
            if (session.mode == AuctionSearchInputMode.DIALOG) {
                player.closeDialog();
            }
            cancel.accept(player, session.context);
        }
    }

    private void discard(Session session) {
        cleanup(session);
    }

    private void cleanup(Session session) {
        if (session.timeout != null) {
            session.timeout.cancel();
        }
        if (session.mode == AuctionSearchInputMode.SIGN && sign != null) {
            sign.cancel(session.playerId, session.nonce);
        }
    }

    private String initial(C context) {
        String current = currentQuery.apply(context);
        if (!current.isBlank()) {
            return current;
        }
        return config.signDefault();
    }

    private void onMain(Runnable task) {
        if (closing || !plugin.isEnabled()) {
            return;
        }
        if (Bukkit.isPrimaryThread()) {
            task.run();
        } else {
            plugin.getServer().getScheduler().runTask(plugin, task);
        }
    }

    @Override
    public void close() {
        requireMain();
        closing = true;
        for (Session session : List.copyOf(sessions.values())) {
            discard(session);
            Player player = Bukkit.getPlayer(session.playerId);
            if (player != null && session.mode == AuctionSearchInputMode.DIALOG) {
                player.closeDialog();
            }
        }
        sessions.clear();
        if (sign != null) {
            sign.close();
        }
    }

    private static AuctionSignInputBridge createSignBridge(ShotzokCorePlugin plugin) {
        return AuctionSignInputBridges.create(plugin);
    }

    private static void requireMain() {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Auction search input must run on the Paper main thread.");
        }
    }

    public record SearchResult<C>(
            Player player,
            C context,
            String query
    ) {
    }

    interface BedrockFormBackend {
        boolean send(
                UUID playerId,
                AuctionSearchInputConfig config,
                String initial,
                Consumer<String> submit,
                Runnable cancel);
    }

    static final class ReflectiveBedrockFormBackend implements BedrockFormBackend {
        @Override
        public boolean send(
                UUID playerId,
                AuctionSearchInputConfig config,
                String initial,
                Consumer<String> submit,
                Runnable cancel
        ) {
            try {
                Class<?> customForm = Class.forName(
                        "org.geysermc.cumulus.form.CustomForm");
                Object builder = customForm.getMethod("builder").invoke(null);
                invoke(builder, "title", config.bedrockTitle());
                invoke(builder, "label", config.bedrockLabel());
                if (!invokeOptional(
                        builder, "input", config.bedrockLabel(),
                        config.bedrockPlaceholder(), initial)) {
                    invoke(builder, "input", config.bedrockLabel(), config.bedrockPlaceholder());
                }
                invoke(builder, "validResultHandler", (Consumer<Object>) result -> {
                    try {
                        Object value = result.getClass().getMethod("next").invoke(result);
                        submit.accept(value == null ? "" : value.toString());
                    } catch (ReflectiveOperationException exception) {
                        cancel.run();
                    }
                });
                invoke(builder, "closedOrInvalidResultHandler", cancel);
                Object form = builder.getClass().getMethod("build").invoke(builder);
                return sendVia("org.geysermc.floodgate.api.FloodgateApi", "getInstance",
                        playerId, form)
                        || sendVia("org.geysermc.geyser.api.GeyserApi", "api",
                        playerId, form);
            } catch (ReflectiveOperationException | LinkageError exception) {
                return false;
            }
        }

        private static boolean sendVia(
                String className,
                String accessor,
                UUID playerId,
                Object form
        ) {
            try {
                Class<?> apiClass = Class.forName(className);
                Object api = apiClass.getMethod(accessor).invoke(null);
                for (Method method : api.getClass().getMethods()) {
                    if (method.getName().equals("sendForm")
                            && method.getParameterCount() == 2
                            && method.getParameterTypes()[0] == UUID.class
                            && method.getParameterTypes()[1].isInstance(form)) {
                        Object result = method.invoke(api, playerId, form);
                        return !(result instanceof Boolean value) || value;
                    }
                }
            } catch (ReflectiveOperationException | LinkageError ignored) {
            }
            return false;
        }

        private static void invoke(Object target, String name, Object... arguments)
                throws ReflectiveOperationException {
            if (!invokeOptional(target, name, arguments)) {
                throw new NoSuchMethodException(name);
            }
        }

        private static boolean invokeOptional(Object target, String name, Object... arguments)
                throws ReflectiveOperationException {
            for (Method method : target.getClass().getMethods()) {
                if (!method.getName().equals(name)
                        || method.getParameterCount() != arguments.length) {
                    continue;
                }
                boolean compatible = true;
                Class<?>[] parameters = method.getParameterTypes();
                for (int index = 0; index < parameters.length; index++) {
                    if (arguments[index] != null
                            && !parameters[index].isAssignableFrom(
                            arguments[index].getClass())) {
                        compatible = false;
                        break;
                    }
                }
                if (compatible) {
                    method.invoke(target, arguments);
                    return true;
                }
            }
            return false;
        }
    }

    private final class Session {
        private final UUID playerId;
        private final UUID nonce;
        private final C context;
        private final AuctionSearchInputMode mode;
        private final long deadlineNanos;
        private BukkitTask timeout;

        private Session(
                UUID playerId,
                UUID nonce,
                C context,
                AuctionSearchInputMode mode,
                long deadlineNanos
        ) {
            this.playerId = playerId;
            this.nonce = nonce;
            this.context = context;
            this.mode = mode;
            this.deadlineNanos = deadlineNanos;
        }
    }
}
