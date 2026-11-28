package com.shotzok.economy.operations;

import com.shotzok.core.OwnerConfigLoader;
import com.shotzok.core.OwnerConfigProfile;
import com.shotzok.core.ShotzokCorePlugin;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

final class EconomyOperationsConfigLoader {
    static final int HELP_MIGRATION_VERSION = 2;
    static final String RESOURCE_NAME = "economy-operations.yml";
    private static final List<String> HELP_MESSAGE_KEYS = List.of(
            "money-help-header",
            "money-help-unknown",
            "money-help-inspect",
            "money-help-history",
            "money-help-add",
            "money-help-remove",
            "money-help-set",
            "money-help-status",
            "money-help-reconcile",
            "money-help-confirm",
            "money-help-cancel",
            "auction-help-header",
            "auction-help-unknown",
            "auction-help-inspect",
            "auction-help-history",
            "auction-help-integrity",
            "auction-help-holds",
            "auction-help-cancel",
            "auction-help-confirm",
            "auction-help-abort");
    private static final List<String> UX_MESSAGE_KEYS = List.of(
            "confirmation-none",
            "confirmation-replaced",
            "confirmation-cancelled",
            "confirmation-confirm-button",
            "confirmation-cancel-button",
            "confirmation-confirm-hover",
            "confirmation-cancel-hover",
            "confirmation-console",
            "auction-listing-active-hover");
    static final Map<String, String> CODE_DEFAULT_MESSAGES = Map.of(
            "money-tax-reserved",
            "&c%player% has %available% available: %tax% of the %balance% balance is reserved for "
                    + "bank tax and is removed at the next tax collection. Choose a result of at least %tax%.",
            "money-applied-balance-unknown",
            "&aAdmin adjustment applied exactly once. &7Use /money admin inspect %player% for the stored balance.");
    private static final Map<String, String> VERSION_ONE_DEFAULTS = Map.ofEntries(
            Map.entry("messages.ambiguous-player",
                    "<red>That local player name is ambiguous; use the exact UUID."),
            Map.entry("messages.invalid-uuid", "<red>That listing UUID is invalid."),
            Map.entry("messages.usage-money",
                    "<yellow>Usage: /money admin <inspect|history|add|remove|set|status|reconcile|confirm> ..."),
            Map.entry("messages.usage-auction",
                    "<yellow>Usage: /ah admin <inspect|history|integrity|holds|cancel|confirm> ..."),
            Map.entry("messages.money-help-inspect",
                    "<yellow>/money admin inspect \\<player|uuid></yellow> <gray>- View balance details.</gray>"),
            Map.entry("messages.money-help-history",
                    "<yellow>/money admin history \\<player|uuid> [page]</yellow> <gray>- View ledger history.</gray>"),
            Map.entry("messages.money-help-add",
                    "<yellow>/money admin add \\<player|uuid> \\<amount> \\<reason></yellow> <gray>- Add Money after confirmation.</gray>"),
            Map.entry("messages.money-help-remove",
                    "<yellow>/money admin remove \\<player|uuid> \\<amount> \\<reason></yellow> <gray>- Remove Money after confirmation.</gray>"),
            Map.entry("messages.money-help-set",
                    "<yellow>/money admin set \\<player|uuid> \\<amount> \\<reason></yellow> <gray>- Set an exact balance after confirmation.</gray>"),
            Map.entry("messages.money-help-confirm",
                    "<yellow>/money admin confirm \\<token></yellow> <gray>- Confirm your pending adjustment.</gray>"),
            Map.entry("messages.auction-help-inspect",
                    "<yellow>/ah admin inspect \\<listing-uuid></yellow> <gray>- Inspect one listing.</gray>"),
            Map.entry("messages.auction-help-history",
                    "<yellow>/ah admin history \\<player|uuid> [page]</yellow> <gray>- View local Auction history.</gray>"),
            Map.entry("messages.auction-help-cancel",
                    "<yellow>/ah admin cancel \\<listing-uuid> \\<reason></yellow> <gray>- Prepare an ACTIVE listing cancellation.</gray>"),
            Map.entry("messages.auction-help-confirm",
                    "<yellow>/ah admin confirm \\<token></yellow> <gray>- Confirm your pending cancellation.</gray>"),
            Map.entry("messages.confirmation-invalid",
                    "<red>That confirmation token is invalid, expired, already used, or belongs to another actor."),
            Map.entry("messages.confirmation-preview",
                    "<yellow>Preview:</yellow> <white>%operation% %amount% for %player% (%uuid%); old %old%, result %result%. Reason: %reason%</white> <green>Confirm with %command%</green>"),
            Map.entry("messages.money-inspect",
                    "<gold>%player%</gold> <gray>(%uuid%)</gray>: <green>%balance%</green>, revision %revision%, blocked=%blocked%"),
            Map.entry("messages.auction-inspect",
                    "<gold>Listing</gold> %listing% rev=%revision% state=%state% seller=%seller% price=%price% item=%item% hash=%hash% created=%created% expires=%expires% terminal=%terminal% delivery=%delivery%"),
            Map.entry("messages.auction-cancel-preview",
                    "<yellow>Preview:</yellow> cancel ACTIVE listing %listing% rev %revision% for seller %seller%. Reason: %reason% <green>Confirm with %command%</green>"));

    private final OwnerConfigLoader configLoader;

    EconomyOperationsConfigLoader(ShotzokCorePlugin plugin) {
        this.configLoader = new OwnerConfigLoader(
                plugin,
                OwnerConfigProfile.ECONOMY_OPERATIONS,
                EconomyOperationsConfigLoader::migrateHelp);
    }

    EconomyOperationsConfig load() throws IOException {
        return configLoader.loadInitialValidated(
                EconomyOperationsConfigLoader::parse);
    }

    private static EconomyOperationsConfig parse(YamlConfiguration yaml)
            throws IOException {
        ConfigurationSection messages = requiredSection(yaml, "messages");
        Map<String, String> copy = new LinkedHashMap<>();
        for (String key : messages.getKeys(false)) {
            copy.put(key, requiredString(messages, key, 512));
        }
        for (String key : HELP_MESSAGE_KEYS) {
            requiredString(messages, key, 512);
        }
        for (String key : UX_MESSAGE_KEYS) {
            requiredString(messages, key, 512);
        }
        // Optional keys, not in the shipped economy-operations.yml; an owner value wins.
        CODE_DEFAULT_MESSAGES.forEach(copy::putIfAbsent);
        return new EconomyOperationsConfig(
                requiredBoolean(yaml, "enabled"),
                requiredString(yaml, "permissions.money.inspect", 96),
                requiredString(yaml, "permissions.money.adjust", 96),
                requiredString(yaml, "permissions.money.reconcile", 96),
                requiredString(yaml, "permissions.auction.inspect", 96),
                requiredString(yaml, "permissions.auction.cancel", 96),
                requiredString(yaml, "permissions.auction.integrity", 96),
                requiredInt(yaml, "confirmation.timeout-seconds"),
                requiredInt(yaml, "confirmation.maximum-pending"),
                requiredInt(yaml, "pagination.page-size"),
                requiredInt(yaml, "reason.maximum-length"),
                requiredInt(yaml, "rate-limit.read-cooldown-millis"),
                copy);
    }

    static boolean migrateHelp(
            YamlConfiguration current,
            YamlConfiguration defaults
    ) throws IOException {
        int version = helpMigrationVersion(current);
        if (version == HELP_MIGRATION_VERSION) {
            return false;
        }
        for (Map.Entry<String, String> legacy : VERSION_ONE_DEFAULTS.entrySet()) {
            if (Objects.equals(current.getString(legacy.getKey()), legacy.getValue())) {
                String replacement = defaults.getString(legacy.getKey());
                if (replacement == null || replacement.isBlank()) {
                    throw new IOException(
                            "Bundled admin UX message is missing: " + legacy.getKey());
                }
                current.set(legacy.getKey(), replacement);
            }
        }
        for (String key : java.util.stream.Stream.concat(
                HELP_MESSAGE_KEYS.stream(), UX_MESSAGE_KEYS.stream()).toList()) {
            String path = "messages." + key;
            if (!current.contains(path)) {
                String value = defaults.getString(path);
                if (value == null || value.isBlank()) {
                    throw new IOException("Bundled admin help message is missing: " + path);
                }
                current.set(path, value);
            }
        }
        current.set("config-migrations.admin-help", HELP_MIGRATION_VERSION);
        return true;
    }

    private static int helpMigrationVersion(YamlConfiguration configuration)
            throws IOException {
        String path = "config-migrations.admin-help";
        if (configuration.contains(path) && !configuration.isInt(path)) {
            throw new IOException("Invalid economy-operations.yml admin-help migration.");
        }
        int version = configuration.getInt(path, 0);
        if (version < 0 || version > HELP_MIGRATION_VERSION) {
            throw new IOException("Unsupported economy-operations.yml admin-help migration.");
        }
        return version;
    }

    private static ConfigurationSection requiredSection(
            ConfigurationSection section, String path
    ) throws IOException {
        ConfigurationSection result = section.getConfigurationSection(path);
        if (result == null) {
            throw new IOException("Missing config section: " + path);
        }
        return result;
    }

    private static String requiredString(
            ConfigurationSection section, String path, int maximum
    ) throws IOException {
        Object raw = section.get(path);
        if (!(raw instanceof String value) || value.isBlank() || value.length() > maximum
                || value.codePoints().anyMatch(Character::isISOControl)) {
            throw new IOException("Invalid config string: " + path);
        }
        return value;
    }

    private static int requiredInt(ConfigurationSection section, String path)
            throws IOException {
        Object raw = section.get(path);
        if (!(raw instanceof Integer value)) {
            throw new IOException("Invalid config integer: " + path);
        }
        return value;
    }

    private static boolean requiredBoolean(ConfigurationSection section, String path)
            throws IOException {
        Object raw = section.get(path);
        if (!(raw instanceof Boolean value)) {
            throw new IOException("Invalid config boolean: " + path);
        }
        return value;
    }
}
