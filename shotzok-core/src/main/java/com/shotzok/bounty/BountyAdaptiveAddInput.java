package com.shotzok.bounty;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.text.ConfigText;
import com.shotzok.economy.auction.AuctionSearchInputMode;
import com.shotzok.economy.auction.AuctionSignInputBridge;
import com.shotzok.economy.auction.AuctionSignInputBridges;
import com.shotzok.settings.ClientSupport;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.logging.Level;
import net.kyori.adventure.text.event.ClickCallback;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

/**
 * Owns the single-use Add Bounty input session for each player.
 *
 * <p>A modern Java client gets one native dialog carrying both fields and a Confirm/Cancel
 * pair. Bedrock gets an equivalent custom form. A legacy Java client is walked through sign
 * or anvil prompts one field at a time and then shown a chest confirmation, because no
 * native dialog confirmation exists there.</p>
 *
 * <p>Every session is bound to one actor, carries a random nonce, is consumed on first
 * claim, and expires on a deadline that is re-checked independently of its Bukkit task. A
 * replayed dialog, form or sign callback therefore does nothing. No Money moves anywhere in
 * this class; it only produces text for the owning controller to validate and charge.</p>
 */
public final class BountyAdaptiveAddInput implements AutoCloseable {
    private static final String PLAYER_KEY = "shotzok_bounty_player";
    private static final String AMOUNT_KEY = "shotzok_bounty_amount";
    private static final int MAXIMUM_NAME_LENGTH = 16;
    private static final int MAXIMUM_AMOUNT_LENGTH = 32;

    private final ShotzokCorePlugin plugin;
    private final ClientSupport clientSupport;
    private final BountyAddInputConfig config;
    private final Consumer<AddResult> submit;
    private final BiConsumer<Player, BountyBrowseContext> cancel;
    private final BiConsumer<Player, BountyAddDraft> sequentialFallback;
    private final BedrockFormBackend bedrockForms;
    private final AuctionSignInputBridge sign;
    private final Map<UUID, Session> sessions = new HashMap<>();
    private boolean closing;

    public BountyAdaptiveAddInput(
            ShotzokCorePlugin plugin,
            ClientSupport clientSupport,
            BountyAddInputConfig config,
            Consumer<AddResult> submit,
            BiConsumer<Player, BountyBrowseContext> cancel,
            BiConsumer<Player, BountyAddDraft> sequentialFallback
    ) {
        this(plugin, clientSupport, config, submit, cancel, sequentialFallback,
                new ReflectiveBedrockFormBackend(),
                AuctionSignInputBridges.create(plugin));
    }

    BountyAdaptiveAddInput(
            ShotzokCorePlugin plugin,
            ClientSupport clientSupport,
            BountyAddInputConfig config,
            Consumer<AddResult> submit,
            BiConsumer<Player, BountyBrowseContext> cancel,
            BiConsumer<Player, BountyAddDraft> sequentialFallback,
            BedrockFormBackend bedrockForms,
            AuctionSignInputBridge sign
    ) {
        this.plugin = plugin;
        this.clientSupport = clientSupport;
        this.config = config;
        this.submit = submit;
        this.cancel = cancel;
        this.sequentialFallback = sequentialFallback;
        this.bedrockForms = bedrockForms;
        this.sign = sign;
    }

    /** Opens the best available provider, falling forward on any provider failure. */
    public void open(Player player, BountyAddDraft draft) {
        requireMain();
        cancelExisting(player.getUniqueId());
        ClientSupport.ClientCapabilities capabilities = clientSupport.capabilities(player);
        List<AuctionSearchInputMode> route = BountyInputRouter.route(
                capabilities, clientSupport.shouldUseDialog(player), config);
        for (AuctionSearchInputMode mode : route) {
            if (open(player, draft, mode)) {
                return;
            }
        }
        sequentialFallback.accept(player, draft);
    }

    private boolean open(Player player, BountyAddDraft draft, AuctionSearchInputMode mode) {
        if (mode == AuctionSearchInputMode.ANVIL) {
            sequentialFallback.accept(player, draft);
            return true;
        }
        UUID nonce = UUID.randomUUID();
        Session session = new Session(
                player.getUniqueId(),
                nonce,
                draft,
                mode,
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
                case SIGN -> openSignSequence(player, session);
                case ANVIL -> true;
            };
        } catch (UnsupportedOperationException | IllegalStateException exception) {
            plugin.getLogger().log(
                    Level.WARNING,
                    "Bounty add provider " + mode + " is unavailable; trying fallback.",
                    exception);
            opened = false;
        } catch (LinkageError error) {
            plugin.getLogger().warning(
                    "Bounty add provider " + mode + " is not linked on this server; "
                            + "trying fallback: " + error.getClass().getSimpleName());
            opened = false;
        }
        if (!opened) {
            cleanup(session);
            sessions.remove(player.getUniqueId(), session);
        }
        return opened;
    }

    private boolean openDialog(Player player, Session session) {
        BountyAddDraft draft = session.draft;
        var playerInput = DialogInput
                .text(PLAYER_KEY, ConfigText.parse(config.dialogPlayerLabel()))
                .width(config.dialogWidth())
                .initial(draft.targetName())
                .maxLength(MAXIMUM_NAME_LENGTH)
                .build();
        var amountInput = DialogInput
                .text(AMOUNT_KEY, ConfigText.parse(config.dialogAmountLabel()))
                .width(config.dialogWidth())
                .initial(draft.amountText())
                .maxLength(MAXIMUM_AMOUNT_LENGTH)
                .build();

        ClickCallback.Options options = ClickCallback.Options.builder()
                .uses(1)
                .lifetime(config.timeout())
                .build();
        ActionButton confirm = ActionButton.builder(ConfigText.parse(config.dialogConfirm()))
                .action(DialogAction.customClick((response, audience) -> {
                    if (audience instanceof Player clicked) {
                        String target = response.getText(PLAYER_KEY);
                        String amount = response.getText(AMOUNT_KEY);
                        onMain(() -> accept(clicked, session.nonce, target, amount));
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
                        .inputs(List.of(playerInput, amountInput))
                        .build())
                .type(DialogType.confirmation(confirm, cancelButton))));
        return true;
    }

    private boolean openBedrockForm(Player player, Session session) {
        return bedrockForms.send(
                player.getUniqueId(),
                config,
                session.draft,
                (target, amount) -> onMain(() -> accept(player, session.nonce, target, amount)),
                () -> onMain(() -> cancel(player, session.nonce)));
    }

    /**
     * Collects the player name, then the amount, then hands the completed draft back to the
     * controller so it can show a chest confirmation.
     */
    private boolean openSignSequence(Player player, Session session) {
        if (sign == null) {
            return false;
        }
        return sign.open(
                player,
                session.nonce,
                session.draft.targetName(),
                config.signPlayerPrompt(),
                (signedPlayer, value) -> onMain(() -> acceptSignedTarget(
                        signedPlayer, session.nonce, value)));
    }

    private void acceptSignedTarget(Player player, UUID nonce, String value) {
        requireMain();
        Session session = peek(player, nonce);
        if (session == null) {
            return;
        }
        session.draft = session.draft.withTargetName(trimmed(value, MAXIMUM_NAME_LENGTH));
        if (session.draft.targetName().isBlank()) {
            cancel(player, nonce);
            return;
        }
        UUID amountNonce = UUID.randomUUID();
        session.nonce = amountNonce;
        boolean opened = sign != null && sign.open(
                player,
                amountNonce,
                session.draft.amountText(),
                config.signAmountPrompt(),
                (signedPlayer, amount) -> onMain(() -> acceptSignedAmount(
                        signedPlayer, amountNonce, amount)));
        if (!opened) {
            // Hand the partially filled draft to the Anvil sequence rather than losing it.
            BountyAddDraft draft = session.draft;
            sessions.remove(player.getUniqueId(), session);
            cleanup(session);
            sequentialFallback.accept(player, draft);
        }
    }

    private void acceptSignedAmount(Player player, UUID nonce, String value) {
        requireMain();
        Session session = claim(player, nonce);
        if (session == null) {
            return;
        }
        BountyAddDraft draft = session.draft.withAmountText(
                trimmed(value, MAXIMUM_AMOUNT_LENGTH));
        // Legacy clients have no native dialog confirmation, so the controller shows a
        // chest confirmation before anything is charged.
        submit.accept(new AddResult(player, draft, true));
    }

    private void accept(Player player, UUID nonce, String target, String amount) {
        requireMain();
        Session session = claim(player, nonce);
        if (session == null) {
            return;
        }
        BountyAddDraft draft = session.draft
                .withTargetName(trimmed(target, MAXIMUM_NAME_LENGTH))
                .withAmountText(trimmed(amount, MAXIMUM_AMOUNT_LENGTH));
        // The dialog and the Bedrock form both carried their own Confirm, so this is final.
        submit.accept(new AddResult(player, draft, false));
    }

    private void cancel(Player player, UUID nonce) {
        requireMain();
        Session session = claim(player, nonce);
        if (session != null) {
            cancel.accept(player, session.draft.back());
        }
    }

    /** Consumes the session, making every later callback for the same nonce a no-op. */
    private Session claim(Player player, UUID nonce) {
        Session session = peek(player, nonce);
        if (session == null) {
            return null;
        }
        sessions.remove(player.getUniqueId(), session);
        cleanup(session);
        return session;
    }

    private Session peek(Player player, UUID nonce) {
        Session session = sessions.get(player.getUniqueId());
        if (closing || session == null || !session.nonce.equals(nonce)
                || session.deadlineNanos < System.nanoTime()
                || !player.isOnline()) {
            return null;
        }
        return session;
    }

    public void cancelPlayer(Player player, boolean restoreContext) {
        requireMain();
        Session session = cancelExisting(player.getUniqueId());
        if (session != null && session.mode == AuctionSearchInputMode.DIALOG) {
            player.closeDialog();
        }
        if (restoreContext && session != null && player.isOnline()) {
            cancel.accept(player, session.draft.back());
        }
    }

    public boolean isUsing(Player player, AuctionSearchInputMode mode) {
        Session session = sessions.get(player.getUniqueId());
        return session != null && session.mode == mode;
    }

    public boolean isActive(Player player) {
        return sessions.containsKey(player.getUniqueId());
    }

    private Session cancelExisting(UUID playerId) {
        Session session = sessions.remove(playerId);
        if (session != null) {
            cleanup(session);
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
            cancel.accept(player, session.draft.back());
        }
    }

    private void cleanup(Session session) {
        if (session.timeout != null) {
            session.timeout.cancel();
        }
        if (session.mode == AuctionSearchInputMode.SIGN && sign != null) {
            sign.cancel(session.playerId, session.nonce);
        }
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
            cleanup(session);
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

    static String trimmed(String value, int maximum) {
        if (value == null) {
            return "";
        }
        String stripped = value.strip();
        return stripped.length() > maximum ? stripped.substring(0, maximum) : stripped;
    }

    private static void requireMain() {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException(
                    "Bounty add input must run on the Paper main thread.");
        }
    }

    /**
     * @param requiresConfirmation true when the provider had no native confirmation, so the
     *     controller must show a chest confirmation before charging anything
     */
    public record AddResult(
            Player player,
            BountyAddDraft draft,
            boolean requiresConfirmation
    ) {
    }

    interface BedrockFormBackend {
        boolean send(
                UUID playerId,
                BountyAddInputConfig config,
                BountyAddDraft draft,
                BiConsumer<String, String> submit,
                Runnable cancel);
    }

    /** Reflective Cumulus/Floodgate/Geyser access; none of them are compile dependencies. */
    static final class ReflectiveBedrockFormBackend implements BedrockFormBackend {
        @Override
        public boolean send(
                UUID playerId,
                BountyAddInputConfig config,
                BountyAddDraft draft,
                BiConsumer<String, String> submit,
                Runnable cancel
        ) {
            try {
                Class<?> customForm = Class.forName("org.geysermc.cumulus.form.CustomForm");
                Object builder = customForm.getMethod("builder").invoke(null);
                invoke(builder, "title", config.bedrockTitle());
                if (!invokeOptional(builder, "input",
                        config.bedrockPlayerLabel(),
                        config.bedrockPlayerPlaceholder(),
                        draft.targetName())) {
                    invoke(builder, "input",
                            config.bedrockPlayerLabel(), config.bedrockPlayerPlaceholder());
                }
                if (!invokeOptional(builder, "input",
                        config.bedrockAmountLabel(),
                        config.bedrockAmountPlaceholder(),
                        draft.amountText())) {
                    invoke(builder, "input",
                            config.bedrockAmountLabel(), config.bedrockAmountPlaceholder());
                }
                invoke(builder, "validResultHandler", (Consumer<Object>) result -> {
                    try {
                        Method next = result.getClass().getMethod("next");
                        Object target = next.invoke(result);
                        Object amount = next.invoke(result);
                        submit.accept(
                                target == null ? "" : target.toString(),
                                amount == null ? "" : amount.toString());
                    } catch (ReflectiveOperationException exception) {
                        cancel.run();
                    }
                });
                invoke(builder, "closedOrInvalidResultHandler", cancel);
                Object form = builder.getClass().getMethod("build").invoke(builder);
                return sendVia("org.geysermc.floodgate.api.FloodgateApi", "getInstance",
                        playerId, form)
                        || sendVia("org.geysermc.geyser.api.GeyserApi", "api", playerId, form);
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
                // Optional Bedrock APIs are absent; the caller falls forward.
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
                            && !parameters[index].isAssignableFrom(arguments[index].getClass())) {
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

    private static final class Session {
        private final UUID playerId;
        private final AuctionSearchInputMode mode;
        private final long deadlineNanos;
        private UUID nonce;
        private BountyAddDraft draft;
        private BukkitTask timeout;

        private Session(
                UUID playerId,
                UUID nonce,
                BountyAddDraft draft,
                AuctionSearchInputMode mode,
                long deadlineNanos
        ) {
            this.playerId = playerId;
            this.nonce = nonce;
            this.draft = draft;
            this.mode = mode;
            this.deadlineNanos = deadlineNanos;
        }
    }
}
