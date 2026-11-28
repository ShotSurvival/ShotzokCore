package com.shotzok.core;

import java.lang.reflect.Method;
import java.util.UUID;

/**
 * The one place that asks Geyser and Floodgate whether a player is on Bedrock,
 * and ViaVersion which protocol a Java player speaks.
 *
 * <p>Every lookup is reflective and fails closed, so ShotzokCore keeps no
 * compile-time dependency on either plugin and a server without them simply
 * sees every player as Java.
 *
 * <p>This existed as three byte-identical private copies - in Settings, in
 * Homes and in the level menu. None of them was wrong, but three copies of one
 * rule is how the Bedrock name bug happened: the same rule was written out
 * three times and one of them never got the memo. Detection lives here so
 * there is nothing left to keep in sync.
 *
 * <p>Callers still decide what to do with the answer. Whether dialogs are
 * offered, and which name prefixes count as Bedrock, stay owner-configurable
 * where they already were.
 */
public final class BedrockClients {
    private BedrockClients() {
    }

    /** Whether Geyser or Floodgate claims this player as a Bedrock client. */
    public static boolean isBedrock(UUID uuid) {
        return floodgate(uuid) || geyser(uuid);
    }

    public static boolean floodgate(UUID uuid) {
        if (uuid == null) {
            return false;
        }
        try {
            Class<?> apiClass = Class.forName("org.geysermc.floodgate.api.FloodgateApi");
            Object api = apiClass.getMethod("getInstance").invoke(null);
            Method method = apiClass.getMethod("isFloodgatePlayer", UUID.class);
            Object value = method.invoke(api, uuid);
            return value instanceof Boolean bedrock && bedrock;
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return false;
        }
    }

    public static boolean geyser(UUID uuid) {
        if (uuid == null) {
            return false;
        }
        try {
            Class<?> apiClass = Class.forName("org.geysermc.geyser.api.GeyserApi");
            Object api = apiClass.getMethod("api").invoke(null);
            Method method = apiClass.getMethod("isBedrockPlayer", UUID.class);
            Object value = method.invoke(api, uuid);
            return value instanceof Boolean bedrock && bedrock;
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return false;
        }
    }

    /**
     * The ViaVersion protocol number this player speaks, or null when
     * ViaVersion is absent or does not know.
     */
    public static Integer viaProtocol(UUID uuid) {
        if (uuid == null) {
            return null;
        }
        try {
            Class<?> viaClass = Class.forName("com.viaversion.viaversion.api.Via");
            Object api = viaClass.getMethod("getAPI").invoke(null);
            Method method = api.getClass().getMethod("getPlayerVersion", UUID.class);
            Object value = method.invoke(api, uuid);
            return value instanceof Number number ? number.intValue() : null;
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return null;
        }
    }
}
