package com.shotzok.settings;

import com.shotzok.core.BedrockClients;

import java.util.UUID;
import org.bukkit.entity.Player;

public final class ClientSupport {
    private static final int LEGACY_DIALOG_PROTOCOL_FALLBACK = 771;
    private final ShotzokSettingsPlugin plugin;
    private final ClientProbe probe;

    public ClientSupport(ShotzokSettingsPlugin plugin) {
        this(plugin, new ReflectiveClientProbe());
    }

    ClientSupport(ShotzokSettingsPlugin plugin, ClientProbe probe) {
        this.plugin = plugin;
        this.probe = probe;
    }

    public boolean shouldUseDialog(Player player) {
        if (!plugin.getConfig().getBoolean("client-support.dialogs.enabled", true)) {
            return false;
        }
        ClientCapabilities capabilities = capabilities(player);
        if (capabilities.bedrock()) {
            return false;
        }

        Integer protocol = capabilities.protocol();
        if (protocol == null) {
            return true;
        }
        int minimum = plugin.getConfig().getInt(
                "client-support.dialogs.minimum-protocol",
                defaultDialogProtocol());
        return protocol >= minimum;
    }

    static int defaultDialogProtocol() {
        try {
            Class<?> protocolVersion = Class.forName(
                    "com.viaversion.viaversion.api.protocol.version.ProtocolVersion");
            Object minecraft1216 = protocolVersion.getField("v1_21_6").get(null);
            Object value = protocolVersion.getMethod("getOriginalVersion")
                    .invoke(minecraft1216);
            return value instanceof Number number
                    ? number.intValue()
                    : LEGACY_DIALOG_PROTOCOL_FALLBACK;
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return LEGACY_DIALOG_PROTOCOL_FALLBACK;
        }
    }

    /**
     * Shared UI capability result used by Settings, the server menu, and Auction.
     * Bedrock is resolved before the downstream Java protocol on purpose.
     */
    public ClientCapabilities capabilities(Player player) {
        UUID uuid = player.getUniqueId();
        boolean bedrock = probe.isFloodgatePlayer(uuid)
                || probe.isGeyserPlayer(uuid)
                || bedrockNamePrefix(player.getName());
        return new ClientCapabilities(bedrock, probe.viaProtocol(uuid));
    }

    public boolean isBedrock(Player player) {
        return capabilities(player).bedrock();
    }

    public boolean isBedrock(UUID uuid) {
        return probe.isFloodgatePlayer(uuid) || probe.isGeyserPlayer(uuid);
    }

    private boolean bedrockNamePrefix(String name) {
        String playerName = name == null ? "" : name;
        return plugin.getConfig().getStringList("client-support.bedrock-name-prefixes").stream()
                .filter(prefix -> prefix != null && !prefix.isBlank())
                .anyMatch(playerName::startsWith);
    }

    public record ClientCapabilities(boolean bedrock, Integer protocol) {
    }

    interface ClientProbe {
        boolean isFloodgatePlayer(UUID uuid);

        boolean isGeyserPlayer(UUID uuid);

        Integer viaProtocol(UUID uuid);
    }

    private static final class ReflectiveClientProbe implements ClientProbe {
        @Override
        public boolean isFloodgatePlayer(UUID uuid) {
            return BedrockClients.floodgate(uuid);
        }

        @Override
        public boolean isGeyserPlayer(UUID uuid) {
            return BedrockClients.geyser(uuid);
        }

        @Override
        public Integer viaProtocol(UUID uuid) {
            return BedrockClients.viaProtocol(uuid);
        }
    }
}
