package com.shotzok.economy.player;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.StrictYamlConfigLoader;
import com.shotzok.core.message.ConfiguredMessage;
import com.shotzok.core.message.ConfiguredMessageAdapter;
import com.shotzok.core.message.MessageDelivery;
import com.shotzok.core.sound.ConfiguredSoundAdapter;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.config.MoneyConfig;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Map;
import org.bukkit.configuration.file.YamlConfiguration;

final class PlayerMoneyConfigLoader {
    static final String RESOURCE_NAME = "money-commands.yml";

    private final ShotzokCorePlugin plugin;
    private final Path file;

    PlayerMoneyConfigLoader(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
        this.file = plugin.getDataFolder().toPath().resolve(RESOURCE_NAME);
    }

    PlayerMoneyConfig load(MoneyConfig ledgerConfig) throws IOException {
        if (Files.notExists(file)) {
            plugin.saveResource(RESOURCE_NAME, false);
        }
        if (!Files.isRegularFile(file) || Files.isSymbolicLink(file)) {
            throw new IOException(RESOURCE_NAME + " must be a regular, non-symbolic file.");
        }
        YamlConfiguration yaml = StrictYamlConfigLoader.load(file).yaml();
        MoneyAmount minimum = amount(yaml, "limits.minimum-payment");
        MoneyAmount maximum = amount(yaml, "limits.maximum-payment");
        if (maximum.compareTo(ledgerConfig.maximumTransaction()) > 0) {
            throw new IOException("money-commands.yml maximum payment exceeds economy.yml maximum transaction amount.");
        }
        if (maximum.compareTo(ledgerConfig.maximumBalance()) > 0) {
            throw new IOException("money-commands.yml maximum payment exceeds economy.yml maximum balance.");
        }
        Map<PlayerMoneyMessageKey, PlayerMoneyMessage> messages =
                new EnumMap<>(PlayerMoneyMessageKey.class);
        for (PlayerMoneyMessageKey key : PlayerMoneyMessageKey.values()) {
            messages.put(key, message(yaml, key));
        }
        try {
            return new PlayerMoneyConfig(
                    requiredBoolean(yaml, "enabled"),
                    requiredBoolean(yaml, "allow-offline-payments"),
                    requiredLong(yaml, "cooldown-millis"),
                    minimum,
                    maximum,
                    requiredString(yaml, "permissions.balance"),
                    requiredString(yaml, "permissions.balance-others"),
                    requiredString(yaml, "permissions.pay"),
                    requiredString(yaml, "permissions.paytoggle"),
                    messages,
                    ConfiguredSoundAdapter.read(yaml, "sounds.success"),
                    ConfiguredSoundAdapter.read(yaml, "sounds.failure"),
                    ConfiguredSoundAdapter.read(yaml, "sounds.toggle"));
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid money-commands.yml: " + exception.getMessage(), exception);
        }
    }

    Path file() {
        return file;
    }

    private PlayerMoneyMessage message(YamlConfiguration yaml, PlayerMoneyMessageKey key)
            throws IOException {
        String path = "messages." + key.path();
        ConfiguredMessage configured = ConfiguredMessageAdapter.read(
                yaml,
                path,
                MessageDelivery.valueOf(key.fallback().name()));
        return new PlayerMoneyMessage(
                configured.text(),
                PlayerMoneyMessageDelivery.valueOf(configured.delivery().name()));
    }

    private static MoneyAmount amount(YamlConfiguration yaml, String path) throws IOException {
        String raw = requiredString(yaml, path);
        try {
            MoneyAmount result = MoneyAmount.parse(raw);
            if (!result.isPositive()) {
                throw new IllegalArgumentException("not positive");
            }
            return result;
        } catch (IllegalArgumentException exception) {
            throw new IOException("money-commands.yml " + path + " must be a positive exact decimal.", exception);
        }
    }

    private static boolean requiredBoolean(YamlConfiguration yaml, String path) throws IOException {
        if (!yaml.isBoolean(path)) {
            throw new IOException("money-commands.yml value must be boolean: " + path);
        }
        return yaml.getBoolean(path);
    }

    private static long requiredLong(YamlConfiguration yaml, String path) throws IOException {
        if (!yaml.isLong(path) && !yaml.isInt(path)) {
            throw new IOException("money-commands.yml value must be an integer: " + path);
        }
        return yaml.getLong(path);
    }

    private static String requiredString(YamlConfiguration yaml, String path) throws IOException {
        if (!yaml.isString(path)) {
            throw new IOException("money-commands.yml value must be text: " + path);
        }
        String value = yaml.getString(path);
        if (value == null || value.isBlank()) {
            throw new IOException("money-commands.yml value cannot be blank: " + path);
        }
        return value;
    }
}
