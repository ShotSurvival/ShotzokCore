package com.shotzok.economy.auction;

import com.shotzok.core.ShotzokCorePlugin;

/** Creates the packet-only sign bridge, or nothing when PacketEvents is absent. */
public final class AuctionSignInputBridges {
    private AuctionSignInputBridges() {
    }

    /**
     * @return a bridge, or {@code null} when PacketEvents is unavailable. Callers must treat
     *     {@code null} as "use the Anvil fallback"; sign input is never required.
     */
    public static AuctionSignInputBridge create(ShotzokCorePlugin plugin) {
        if (!plugin.getServer().getPluginManager().isPluginEnabled("packetevents")) {
            return null;
        }
        try {
            Class<?> bridge = Class.forName(
                    "com.shotzok.economy.auction.PacketEventsAuctionSignInputBridge");
            return (AuctionSignInputBridge) bridge
                    .getConstructor(ShotzokCorePlugin.class)
                    .newInstance(plugin);
        } catch (ReflectiveOperationException | LinkageError exception) {
            plugin.getLogger().warning(
                    "Packet-only sign input is unavailable; Anvil remains available.");
            return null;
        }
    }
}
