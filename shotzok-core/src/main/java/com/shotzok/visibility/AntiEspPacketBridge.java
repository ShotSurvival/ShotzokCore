package com.shotzok.visibility;

import java.util.UUID;

/** Keeps the optional PacketEvents linkage out of the Bukkit module. */
public interface AntiEspPacketBridge extends AutoCloseable {
    void reconcile(UUID player, AntiEspViewer viewer);
    void forget(UUID player);
    @Override void close();
}
