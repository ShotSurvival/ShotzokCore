package com.shotzok.advancementxp.listener;

import com.shotzok.advancementxp.config.PluginConfig;
import com.shotzok.advancementxp.data.PlayerData;
import com.shotzok.advancementxp.data.PlayerDataService;
import com.shotzok.advancementxp.data.PendingAdvancementKeyReward;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.keyshop.KeyDepositResult;
import com.shotzok.killrewards.DeathRewardPolicy;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;

public final class AdvancementListener implements Listener {
    private final PlayerDataService playerDataService;
    private final ShotzokCorePlugin plugin;
    private final Map<UUID, ArrayDeque<String>> queued = new HashMap<>();
    private final Set<UUID> active = new HashSet<>();
    private PluginConfig config;

    public AdvancementListener(PluginConfig config, PlayerDataService playerDataService,
                               ShotzokCorePlugin plugin) {
        this.config = config;
        this.playerDataService = playerDataService;
        this.plugin = plugin;
    }

    public void setConfig(PluginConfig config) {
        this.config = config;
    }

    @EventHandler(ignoreCancelled = true)
    public void onAdvancement(PlayerAdvancementDoneEvent event) {
        if (!config.keyRewardsEnabled()) {
            return;
        }
        Player player = event.getPlayer();
        String key = event.getAdvancement().getKey().toString();
        if (config.isIgnoredAdvancement(key)) {
            return;
        }
        if (earnedInEvent(player)) {
            /*
             * The vanilla advancement itself cannot be withheld (the event is
             * not cancellable), but an event kit or event arena must not pay
             * premium currency: an event kit's diamond armour would otherwise
             * pay "Cover Me with Diamonds" to every participant. The key is not
             * marked rewarded either; advancements are never rescanned, so the
             * Key reward for this one is simply forfeited.
             */
            return;
        }
        UUID playerId = player.getUniqueId();
        if (active.contains(playerId)) {
            /*
             * A reward chain is already running for this player, so the
             * pending receipt on their data is that chain's own in-flight
             * reward, not a crash leftover. Entering the Nether grants
             * story/enter_the_nether and nether/root in the same tick; the
             * second must wait its turn rather than be mistaken for a manual
             * hold and dropped forever. processNext skips anything rewarded
             * by the time it gets there.
             */
            queued.computeIfAbsent(playerId, ignored -> new ArrayDeque<>())
                    .addLast(key);
            return;
        }
        PlayerData data = playerDataService.get(player);
        if (data.rewardedAdvancements().contains(key)) {
            return;
        }
        // No chain is running, so a pending receipt was loaded from disk: an
        // earlier deposit whose outcome is unknown. That is a real manual hold.
        if (data.pendingAdvancementKeyReward().isPresent()) {
            plugin.getLogger().severe("SECURITY: Blocked Advancement Key reward for "
                    + player.getUniqueId() + " because an earlier reward is in manual hold.");
            return;
        }
        queued.computeIfAbsent(player.getUniqueId(), ignored -> new ArrayDeque<>())
                .addLast(key);
        if (active.add(player.getUniqueId())) {
            processNext(player, data);
        }
    }

    /**
     * Whether the player is inside a managed event world or still holds an
     * event inventory. The event-world half is the same rule kill rewards and
     * bounties use ({@link DeathRewardPolicy#excluded}), not a second copy.
     */
    private boolean earnedInEvent(Player player) {
        return DeathRewardPolicy.excluded(plugin, player)
                || plugin.hasEventInventory(player.getUniqueId());
    }

    private void processNext(Player player, PlayerData data) {
        ArrayDeque<String> playerQueue = queued.get(player.getUniqueId());
        String key = playerQueue == null ? null : playerQueue.pollFirst();
        if (key == null) {
            active.remove(player.getUniqueId());
            queued.remove(player.getUniqueId());
            return;
        }
        if (data.rewardedAdvancements().contains(key)) {
            processNext(player, data);
            return;
        }
        int keys = config.keysForAdvancement(key);
        if (keys <= 0) {
            data.rewardedAdvancements().add(key);
            playerDataService.save(data);
            processNext(player, data);
            return;
        }
        data.setPendingAdvancementKeyReward(
                new PendingAdvancementKeyReward(key, keys));
        playerDataService.saveDurable(data).thenAccept(staged -> {
            runMain(() -> {
                if (!staged) {
                    data.setPendingAdvancementKeyReward(null);
                    plugin.getLogger().warning("Could not stage Advancement Key reward "
                            + key + " for " + player.getUniqueId() + ".");
                    processNext(player, data);
                    return;
                }
                plugin.depositKeys(player.getUniqueId(), plugin.keyCurrency(), keys)
                        .handle((deposited, failure) -> failure != null || deposited == null
                                ? KeyDepositResult.UNKNOWN
                                : deposited)
                        .thenAccept(deposited -> runMain(() ->
                                finishDeposit(player, data, key, keys, deposited)));
            });
        });
    }

    private void finishDeposit(
            Player player,
            PlayerData data,
            String key,
            int keys,
            KeyDepositResult deposited
    ) {
        if (deposited == KeyDepositResult.UNKNOWN) {
            /*
             * The provider may have committed (timeout, error after commit).
             * Rolling the receipt back would let a later advancement or retry
             * pay again, so the durable PENDING receipt stays as a manual hold.
             */
            plugin.getLogger().severe("SECURITY: Advancement Key reward " + key + " (" + keys
                    + " Keys) for " + player.getUniqueId() + " has an unknown deposit outcome;"
                    + " the durable pending hold prevents replay. Check the Keys balance and"
                    + " resolve it manually.");
            haltChain(player);
            return;
        }
        if (deposited != KeyDepositResult.APPLIED) {
            data.setPendingAdvancementKeyReward(null);
            playerDataService.saveDurable(data).thenAccept(saved -> runMain(() -> {
                if (!saved) {
                    data.setPendingAdvancementKeyReward(
                            new PendingAdvancementKeyReward(key, keys));
                    plugin.getLogger().severe("SECURITY: Failed Key deposit rollback is in manual hold for "
                            + player.getUniqueId() + ".");
                    haltChain(player);
                    return;
                }
                processNext(player, data);
            }));
            plugin.getLogger().warning("Could not award " + keys
                    + " Keys for advancement " + key + " to "
                    + player.getUniqueId() + ".");
            return;
        }
        data.rewardedAdvancements().add(key);
        data.setPendingAdvancementKeyReward(null);
        playerDataService.saveDurable(data).thenAccept(saved -> runMain(() -> {
            if (!saved) {
                data.rewardedAdvancements().remove(key);
                data.setPendingAdvancementKeyReward(
                        new PendingAdvancementKeyReward(key, keys));
                plugin.getLogger().severe("SECURITY: Advancement Key reward was deposited but its receipt could not be finalized for "
                        + player.getUniqueId() + "; the durable pending hold prevents replay.");
                haltChain(player);
                return;
            }
            plugin.keyRewardFeedback(player,
                    config.advancementRewardMessage(),
                    Map.of("keys", Integer.toString(keys)));
            processNext(player, data);
        }));
    }

    /**
     * Ends a chain that stopped on a manual hold. Without this the player
     * would stay "active" forever and every later advancement would queue
     * silently behind a hold that never clears. Advancements still queued
     * are named in the log for manual review instead of being dropped
     * without a trace; the durable pending receipt then blocks further
     * automatic rewards exactly as a hold loaded from disk does.
     */
    private void haltChain(Player player) {
        UUID playerId = player.getUniqueId();
        active.remove(playerId);
        ArrayDeque<String> remaining = queued.remove(playerId);
        if (remaining != null && !remaining.isEmpty()) {
            plugin.getLogger().severe("SECURITY: Advancement Key rewards " + remaining
                    + " for " + playerId + " were not paid because an earlier reward is in manual hold.");
        }
    }

    private void runMain(Runnable action) {
        try {
            plugin.getServer().getScheduler().runTask(plugin, action);
        } catch (org.bukkit.plugin.IllegalPluginAccessException ignored) {
            // Shutdown leaves any durable PENDING receipt fail-closed.
        }
    }
}
