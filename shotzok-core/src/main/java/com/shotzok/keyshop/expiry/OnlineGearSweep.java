package com.shotzok.keyshop.expiry;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.bukkit.entity.Player;

/**
 * Runs the periodic expired-gear sweep once per tick, a slice of the online
 * players at a time.
 *
 * <p>The sweep used to visit every online player in a single tick once a
 * second, which put the whole server's inventories, ender chests and open
 * containers into one tick. A round now lasts {@value #TICKS_PER_ROUND}
 * ticks: the online players are snapshotted when it starts and each tick
 * sweeps an even share of those not yet swept, at most
 * {@code ceil(online / 20)} players. Every online player is therefore still
 * swept once per second, as before, at a stable point in the second. A player
 * who joins mid-round is picked up by the next round, so within two seconds,
 * and one who leaves is skipped.
 */
public final class OnlineGearSweep implements Runnable {
    static final int TICKS_PER_ROUND = 20;

    private final Supplier<? extends Collection<? extends Player>> online;
    private final Consumer<Player> sweep;
    private List<Player> round = List.of();
    private int next;
    private int tick;

    public OnlineGearSweep(
            Supplier<? extends Collection<? extends Player>> online,
            Consumer<Player> sweep
    ) {
        this.online = Objects.requireNonNull(online, "online");
        this.sweep = Objects.requireNonNull(sweep, "sweep");
    }

    @Override
    public void run() {
        if (tick == 0) {
            round = List.copyOf(online.get());
            next = 0;
        }
        int ticksLeft = TICKS_PER_ROUND - tick;
        int quota = Math.ceilDiv(round.size() - next, ticksLeft);
        for (int swept = 0; swept < quota; swept++) {
            Player player = round.get(next++);
            try {
                if (player.isOnline()) {
                    sweep.accept(player);
                }
            } catch (RuntimeException | LinkageError exception) {
                // One unreadable player must not cost everyone after them their sweep.
            }
        }
        tick = (tick + 1) % TICKS_PER_ROUND;
    }
}
