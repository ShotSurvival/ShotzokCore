package com.shotzok.core.sound;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Locale;
import java.util.Objects;
import org.bukkit.Sound;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.ConfigurationSection;

/** Backward-compatible, read-only decoder for sound scalars and mappings. */
public final class ConfiguredSoundAdapter {
    private ConfiguredSoundAdapter() {
    }

    public static ConfiguredSound read(ConfigurationSection config, String path)
            throws IOException {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(path, "path");
        if (config.isString(path)) {
            return create(true, config.getString(path), 1.0D, 1.0D, path);
        }
        if (!config.isConfigurationSection(path)) {
            throw new IOException(
                    "Configured sound must be a sound name or mapping: " + path);
        }
        if (config.contains(path + ".enabled")
                && !config.isBoolean(path + ".enabled")) {
            throw new IOException("Configured sound enabled must be boolean: " + path);
        }
        if (!config.isString(path + ".sound")) {
            throw new IOException("Configured sound identifier must be text: " + path);
        }
        Object volume = config.get(path + ".volume");
        Object pitch = config.get(path + ".pitch");
        if (!(volume instanceof Number volumeNumber)
                || !(pitch instanceof Number pitchNumber)) {
            throw new IOException("Configured sound volume and pitch must be numbers: " + path);
        }
        return create(
                config.getBoolean(path + ".enabled", true),
                config.getString(path + ".sound"),
                volumeNumber.doubleValue(),
                pitchNumber.doubleValue(),
                path);
    }

    private static ConfiguredSound create(
            boolean enabled,
            String identifier,
            double volume,
            double pitch,
            String path
    ) throws IOException {
        if (identifier == null || identifier.isBlank()
                || !Double.isFinite(volume) || !Double.isFinite(pitch)) {
            throw new IOException("Invalid configured sound at " + path + ".");
        }
        try {
            return new ConfiguredSound(
                    enabled,
                    sound(identifier),
                    (float) volume,
                    (float) pitch);
        } catch (ReflectiveOperationException | RuntimeException exception) {
            throw new IOException("Invalid configured sound at " + path + ".", exception);
        }
    }

    /**
     * The one way to turn a configured sound name such as
     * {@code UI_BUTTON_CLICK} into a {@link Sound}. It replaces
     * {@code Sound.valueOf}, which Paper has marked for removal, and keeps
     * the same contract: an unknown name throws {@link IllegalArgumentException}.
     */
    public static Sound byName(String identifier) {
        try {
            return sound(identifier);
        } catch (ReflectiveOperationException | IllegalStateException exception) {
            throw new IllegalArgumentException("Unknown sound: " + identifier, exception);
        }
    }

    private static Sound sound(String identifier)
            throws ReflectiveOperationException {
        String constant = identifier.trim().toUpperCase(Locale.ROOT);
        Field field = Sound.class.getField(constant);
        if (!Modifier.isStatic(field.getModifiers())
                || !Sound.class.isAssignableFrom(field.getType())) {
            throw new NoSuchFieldException(constant);
        }
        Sound sound = (Sound) field.get(null);
        if (sound == null) {
            sound = RegistryAccess.registryAccess()
                    .getRegistry(RegistryKey.SOUND_EVENT)
                    .get(NamespacedKey.minecraft(
                            constant.toLowerCase(Locale.ROOT).replace('_', '.')));
        }
        if (sound == null) {
            throw new IllegalStateException(
                    "Sound registry returned no value for " + constant);
        }
        return sound;
    }
}
