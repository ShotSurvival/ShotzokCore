package com.shotzok.economy.money.config;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.StrictYamlConfigLoader;
import com.shotzok.economy.money.MoneyAmount;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.Locale;
import org.bukkit.configuration.file.YamlConfiguration;

public final class MoneyConfigLoader {
    public static final String RESOURCE_NAME = "economy.yml";

    private final ShotzokCorePlugin plugin;
    private final File file;

    public MoneyConfigLoader(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), RESOURCE_NAME);
    }

    public MoneyConfig load() throws IOException {
        if (!Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            plugin.saveResource(RESOURCE_NAME, false);
        }

        YamlConfiguration yaml = StrictYamlConfigLoader.load(file.toPath()).yaml();
        MoneyAmount startBalance = parseAmount(yaml, "currency.start-balance");
        MoneyAmount maximumBalance = parseAmount(yaml, "limits.maximum-balance");
        MoneyAmount maximumTransaction = parseAmount(yaml, "limits.maximum-transaction");
        MoneyIntegrityMode integrityMode;
        try {
            integrityMode = MoneyIntegrityMode.valueOf(
                    requiredString(yaml, "integrity.sqlite-check").trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid economy.yml integrity.sqlite-check; expected QUICK or FULL.", exception);
        }

        try {
            return new MoneyConfig(
                    requiredBoolean(yaml, "enabled"),
                    requiredString(yaml, "currency.display-name"),
                    requiredString(yaml, "currency.symbol"),
                    startBalance,
                    maximumBalance,
                    maximumTransaction,
                    requiredInt(yaml, "database.busy-timeout-millis"),
                    requiredBoolean(yaml, "database.require-wal"),
                    requiredInt(yaml, "executor.queue-capacity"),
                    requiredInt(yaml, "executor.shutdown-timeout-millis"),
                    integrityMode,
                    requiredBoolean(yaml, "backup.before-destructive-migrations"),
                    requiredBoolean(yaml, "backup.fail-if-unverified"),
                    requiredInt(yaml, "backup.retention-count"));
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid secure Money configuration: " + exception.getMessage(), exception);
        }
    }

    public File file() {
        return file;
    }

    private MoneyAmount parseAmount(YamlConfiguration yaml, String path) throws IOException {
        Object raw = yaml.get(path);
        if (raw == null) {
            throw new IOException("Missing required economy.yml value: " + path);
        }
        if (!(raw instanceof String text)) {
            throw new IOException(
                    "economy.yml Money value must be a quoted plain decimal: " + path);
        }
        try {
            return MoneyAmount.parse(text);
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid economy.yml Money value at " + path + ".", exception);
        }
    }

    private boolean requiredBoolean(YamlConfiguration yaml, String path) throws IOException {
        if (!yaml.isBoolean(path)) {
            throw new IOException("economy.yml value must be boolean: " + path);
        }
        return yaml.getBoolean(path);
    }

    private int requiredInt(YamlConfiguration yaml, String path) throws IOException {
        if (!yaml.isInt(path)) {
            throw new IOException("economy.yml value must be a 32-bit integer: " + path);
        }
        return yaml.getInt(path);
    }

    private String requiredString(YamlConfiguration yaml, String path) throws IOException {
        if (!yaml.isString(path)) {
            throw new IOException("economy.yml value must be text: " + path);
        }
        return yaml.getString(path);
    }

}
