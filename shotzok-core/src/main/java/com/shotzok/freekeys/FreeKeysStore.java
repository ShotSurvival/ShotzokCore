package com.shotzok.freekeys;

import com.shotzok.core.AtomicConfigWriter;
import com.shotzok.core.ConfigBackups;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

final class FreeKeysStore implements FreeKeysRepository {
    private static final long[] RETRY_DELAYS_MILLIS = {10L, 25L, 50L, 100L};

    private final File file;
    private final Logger logger;
    /**
     * Set when the data file exists but could not be read completely. Every
     * save is then refused, so the unreadable original - and the LIFETIME
     * claim history inside it - is never replaced by the partial view this
     * process loaded. Claims fail closed (a claim's PENDING reservation cannot
     * be written, so nothing is paid) until the file is repaired and the
     * server restarted.
     */
    private boolean unreadable;

    FreeKeysStore(File file, Logger logger) {
        this.file = file;
        this.logger = logger;
    }

    /** Whether the data file failed to load and saves are being refused. */
    synchronized boolean unreadable() {
        return unreadable;
    }

    @Override
    public synchronized FreeKeysSnapshot load() {
        if (!file.isFile()) {
            return FreeKeysSnapshot.empty();
        }
        // loadConfiguration() returns an empty document on a parse error,
        // which the next save would then write over the real history.
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(file);
        } catch (IOException | InvalidConfigurationException | RuntimeException exception) {
            return refuse("it could not be parsed (" + exception.getMessage() + ")");
        }
        List<String> invalid = new ArrayList<>();
        UUID current = uuid(yaml.getString("current-campaign"));
        List<FreeKeysCampaign> campaigns = new ArrayList<>();
        ConfigurationSection campaignSection = yaml.getConfigurationSection("campaigns");
        if (campaignSection != null) {
            for (String rawId : campaignSection.getKeys(false)) {
                String path = "campaigns." + rawId;
                try {
                    UUID id = UUID.fromString(rawId);
                    campaigns.add(new FreeKeysCampaign(
                            id,
                            yaml.getString(path + ".internal-name", ""),
                            yaml.getString(path + ".created-by", "unknown"),
                            yaml.getLong(path + ".created-at"),
                            yaml.getLong(path + ".starts-at"),
                            yaml.getLong(path + ".ends-at"),
                            yaml.getLong(path + ".reward-keys"),
                            yaml.getString(path + ".currency", "keys"),
                            enumValue(
                                    FreeKeysEligibility.class,
                                    yaml.getString(path + ".eligibility"),
                                    FreeKeysEligibility.MAX_PLAYTIME),
                            yaml.getLong(path + ".new-player-window-seconds"),
                            yaml.getLong(path + ".maximum-playtime-seconds", 3_600L),
                            yaml.getInt(path + ".maximum-claims"),
                            enumValue(
                                    FreeKeysClaimFrequency.class,
                                    yaml.getString(path + ".claim-frequency"),
                                    FreeKeysClaimFrequency.LIFETIME),
                            yaml.getLong(path + ".stopped-at")));
                } catch (IllegalArgumentException exception) {
                    invalid.add("campaign '" + rawId + "': " + exception.getMessage());
                }
            }
        }

        Set<UUID> campaignIds = campaigns.stream()
                .map(FreeKeysCampaign::id)
                .collect(java.util.stream.Collectors.toSet());
        List<FreeKeysClaim> claims = new ArrayList<>();
        ConfigurationSection claimSection = yaml.getConfigurationSection("claims");
        if (claimSection != null) {
            for (String rawId : claimSection.getKeys(false)) {
                String path = "claims." + rawId;
                try {
                    UUID campaignId = requiredUuid(yaml.getString(path + ".campaign-id"), "campaign");
                    if (!campaignIds.contains(campaignId)) {
                        throw new IllegalArgumentException("unknown campaign");
                    }
                    Set<UUID> accounts = new LinkedHashSet<>();
                    for (String rawAccount : yaml.getStringList(path + ".blocked-accounts")) {
                        UUID account = uuid(rawAccount);
                        if (account != null) {
                            accounts.add(account);
                        }
                    }
                    FreeKeysClaim claim = new FreeKeysClaim(
                            UUID.fromString(rawId),
                            campaignId,
                            requiredUuid(yaml.getString(path + ".player-id"), "player"),
                            yaml.getString(path + ".player-name", ""),
                            uuid(yaml.getString(path + ".alt-group-id")),
                            accounts,
                            yaml.getLong(path + ".first-played"),
                            yaml.getLong(path + ".claimed-at"),
                            yaml.getLong(path + ".playtime-seconds"),
                            yaml.getLong(path + ".reward-keys"),
                            enumValue(
                                    FreeKeysClaim.Status.class,
                                    yaml.getString(path + ".status"),
                                    FreeKeysClaim.Status.PENDING));
                    claims.add(claim);
                    if (claim.status() == FreeKeysClaim.Status.PENDING) {
                        logger.warning("Recovered pending Free Keys claim " + claim.id()
                                + " for " + claim.playerName()
                                + ". It remains blocked to prevent a duplicate economy payout.");
                    }
                } catch (IllegalArgumentException exception) {
                    invalid.add("claim '" + rawId + "': " + exception.getMessage());
                }
            }
        }
        if (!invalid.isEmpty()) {
            // Dropping an entry and saving would lose it for good - for a
            // LIFETIME claim that is a second free payout - so a file with any
            // unreadable entry is treated exactly like an unparseable one.
            return refuse(invalid.size() + " entr" + (invalid.size() == 1 ? "y is" : "ies are")
                    + " invalid (" + String.join("; ", invalid.subList(0, Math.min(5, invalid.size())))
                    + (invalid.size() > 5 ? "; ..." : "") + ")");
        }
        if (current != null && !campaignIds.contains(current)) {
            current = null;
        }
        return new FreeKeysSnapshot(current, campaigns, claims);
    }

    /**
     * Fails closed on a data file this process cannot fully read: keeps a
     * verified copy of it, refuses every later save, and loads nothing.
     */
    private FreeKeysSnapshot refuse(String reason) {
        unreadable = true;
        String backup;
        try {
            backup = "A copy was saved as " + ConfigBackups.backupRequired(
                    file.toPath(),
                    file.toPath().toAbsolutePath().getParent().resolve("backups")) + ".";
        } catch (IOException | RuntimeException exception) {
            backup = "A backup copy could not be written (" + exception.getMessage()
                    + "); the original file is left untouched.";
        }
        logger.severe("Free Keys data " + file.getName() + " is unreadable: " + reason
                + ". Free Keys claims and campaign changes are disabled and the file "
                + "will not be overwritten. " + backup
                + " Repair the file and restart the server.");
        return FreeKeysSnapshot.empty();
    }

    @Override
    public synchronized boolean save(FreeKeysSnapshot snapshot) {
        if (unreadable) {
            logger.severe("Refusing to save Free Keys data: " + file.getName()
                    + " failed to load and would lose its claim history. "
                    + "Repair the file and restart the server.");
            return false;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        if (snapshot.currentCampaignId() != null) {
            yaml.set("current-campaign", snapshot.currentCampaignId().toString());
        }
        for (FreeKeysCampaign campaign : snapshot.campaigns()) {
            String path = "campaigns." + campaign.id();
            yaml.set(path + ".internal-name", campaign.internalName());
            yaml.set(path + ".created-by", campaign.createdBy());
            yaml.set(path + ".created-at", campaign.createdAtMillis());
            yaml.set(path + ".starts-at", campaign.startsAtMillis());
            yaml.set(path + ".ends-at", campaign.endsAtMillis());
            yaml.set(path + ".reward-keys", campaign.rewardKeys());
            yaml.set(path + ".currency", campaign.currency());
            yaml.set(path + ".eligibility", campaign.eligibility().name());
            yaml.set(path + ".new-player-window-seconds", campaign.newPlayerWindowSeconds());
            yaml.set(path + ".maximum-playtime-seconds", campaign.maximumPlaytimeSeconds());
            yaml.set(path + ".maximum-claims", campaign.maximumClaims());
            yaml.set(path + ".claim-frequency", campaign.claimFrequency().name());
            yaml.set(path + ".stopped-at", campaign.stoppedAtMillis());
        }
        for (FreeKeysClaim claim : snapshot.claims()) {
            String path = "claims." + claim.id();
            yaml.set(path + ".campaign-id", claim.campaignId().toString());
            yaml.set(path + ".player-id", claim.playerId().toString());
            yaml.set(path + ".player-name", claim.playerName());
            yaml.set(path + ".alt-group-id", claim.altGroupId() == null ? null : claim.altGroupId().toString());
            yaml.set(path + ".blocked-accounts", claim.blockedAccounts().stream().map(UUID::toString).sorted().toList());
            yaml.set(path + ".first-played", claim.firstPlayedMillis());
            yaml.set(path + ".claimed-at", claim.claimedAtMillis());
            yaml.set(path + ".playtime-seconds", claim.playtimeSeconds());
            yaml.set(path + ".reward-keys", claim.rewardKeys());
            yaml.set(path + ".status", claim.status().name());
        }
        return writeAtomically(yaml.saveToString());
    }

    /**
     * The PENDING reservation written here is what stops a crash from paying
     * the same reward twice, so "saved" has to mean on disk: the snapshot is
     * fsynced before the rename (AtomicConfigWriter) rather than left in the
     * page cache, where a power loss could lose the reservation after the
     * deposit already went out.
     */
    private boolean writeAtomically(String contents) {
        Path target = file.toPath();
        try {
            Files.createDirectories(target.toAbsolutePath().getParent());
            writeWithRetries(target, contents);
            return true;
        } catch (IOException exception) {
            logger.warning("Could not save Free Keys data (" + exception.getClass().getSimpleName()
                    + "): " + exception.getMessage());
            return false;
        }
    }

    /**
     * Each attempt is a complete durable write through its own temp file, so a
     * transient Windows rename lock (antivirus, indexer) is retried without
     * ever exposing a partial target.
     */
    private void writeWithRetries(Path target, String contents) throws IOException {
        IOException lastFailure = null;
        for (int attempt = 0; attempt <= RETRY_DELAYS_MILLIS.length; attempt++) {
            try {
                AtomicConfigWriter.writeUtf8(target, contents);
                return;
            } catch (IOException exception) {
                lastFailure = exception;
                if (attempt >= RETRY_DELAYS_MILLIS.length) {
                    break;
                }
                try {
                    Thread.sleep(RETRY_DELAYS_MILLIS[attempt]);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted while retrying Free Keys data replacement.", interrupted);
                }
            }
        }
        throw lastFailure == null ? new IOException("Could not replace Free Keys data.") : lastFailure;
    }

    private static UUID requiredUuid(String value, String field) {
        UUID parsed = uuid(value);
        if (parsed == null) {
            throw new IllegalArgumentException("invalid " + field + " UUID");
        }
        return parsed;
    }

    private static UUID uuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static <T extends Enum<T>> T enumValue(Class<T> type, String value, T fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Enum.valueOf(type, value.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return fallback;
        }
    }
}
