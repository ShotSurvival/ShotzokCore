package com.shotzok.economy.sell;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.AtomicConfigWriter;
import com.shotzok.core.ConfigBackups;
import com.shotzok.core.StrictYamlConfigLoader;
import com.shotzok.core.message.ConfiguredMessage;
import com.shotzok.core.message.ConfiguredMessageAdapter;
import com.shotzok.core.message.MessageDelivery;
import com.shotzok.core.sound.ConfiguredSound;
import com.shotzok.core.sound.ConfiguredSoundAdapter;
import com.shotzok.economy.money.MoneyAmount;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;

/** Strict owner-facing sell config. Existing catalogues are never auto-filled. */
public final class SellConfigLoader {
    public static final String RESOURCE_NAME = "sell.yml";
    static final int LATEST_CONFIG_VERSION = 3;
    private static final MoneyAmount FALLBACK_UNIT_PRICE = MoneyAmount.ofCents(1L);
    private static final Pattern PRICE_LINE = Pattern.compile("^  ([A-Z0-9_]+): \"([0-9]+(?:\\.[0-9]{1,2})?)\"\\s*$");
    private static final Pattern MAPPING_LINE = Pattern.compile("^  ([^#][^:]*):.*$");

    private final ShotzokCorePlugin plugin;
    private final Path file;

    public SellConfigLoader(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
        this.file = plugin.getDataFolder().toPath().resolve(RESOURCE_NAME);
    }

    public SellConfig load() throws IOException {
        if (Files.notExists(file)) {
            createInitialCatalogue();
        }
        if (!Files.isRegularFile(file) || Files.isSymbolicLink(file)) {
            throw new IOException("sell.yml must be a regular, non-symbolic file.");
        }
        StrictYamlConfigLoader.LoadedYaml loaded = StrictYamlConfigLoader.load(file);
        int version = loaded.yaml().isInt("config-version")
                ? loaded.yaml().getInt("config-version") : 1;
        if (version < 1 || version > LATEST_CONFIG_VERSION) {
            throw new IOException("Unsupported sell.yml config-version: " + version);
        }
        // Migrate before validating prices: a pre-26.x file cannot list the
        // items 26.x added, and the migration is what adds them.
        if (version < LATEST_CONFIG_VERSION) {
            loaded = migrate(loaded);
        }
        return decode(loaded.yaml(), parsePrices(loaded.raw()));
    }

    private SellConfig decode(
            YamlConfiguration yaml,
            SellPriceSnapshot prices
    ) throws IOException {
        ConfiguredSound open = ConfiguredSoundAdapter.read(yaml, "sounds.open");
        return new SellConfig(
                requiredBoolean(yaml, "enabled"),
                requiredString(yaml, "gui.title"),
                requiredString(yaml, "currency-symbol"),
                requiredMessage(yaml, "player-only"),
                requiredMessage(yaml, "no-permission"),
                requiredMessage(yaml, "unavailable"),
                requiredMessage(yaml, "invalid-item"),
                requiredMessage(yaml, "empty"),
                requiredMessage(yaml, "preparing"),
                requiredMessage(yaml, "success"),
                requiredMessage(yaml, "retained"),
                openingSound(yaml, open),
                open,
                ConfiguredSoundAdapter.read(yaml, "sounds.success"),
                ConfiguredSoundAdapter.read(yaml, "sounds.failure"),
                history(yaml, open),
                worthProjection(yaml),
                prices);
    }

    private StrictYamlConfigLoader.LoadedYaml migrate(
            StrictYamlConfigLoader.LoadedYaml loaded
    ) throws IOException {
        String defaultsRaw;
        try (InputStream input = plugin.getResource(RESOURCE_NAME)) {
            if (input == null) {
                throw new IOException("Bundled sell.yml resource is missing.");
            }
            defaultsRaw = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        YamlConfiguration defaults = StrictYamlConfigLoader.parse(
                "bundled sell.yml", defaultsRaw).yaml();
        String migrated = loaded.raw();
        for (String event : List.of(
                "history-page-next", "history-page-previous")) {
            if (!loaded.yaml().contains("sounds." + event)) {
                migrated = appendDefaultSound(migrated, defaultsRaw, event);
            }
        }
        migrated = addMinecraft26Prices(migrated, defaultsRaw);
        migrated = setVersion(migrated, LATEST_CONFIG_VERSION);
        StrictYamlConfigLoader.LoadedYaml prepared = StrictYamlConfigLoader.parse(
                "migrated sell.yml", migrated);
        SellPriceSnapshot prices = parsePrices(migrated);
        decode(prepared.yaml(), prices);
        if (!defaults.isInt("config-version")
                || defaults.getInt("config-version") != LATEST_CONFIG_VERSION) {
            throw new IOException("Bundled sell.yml migration version is invalid.");
        }

        ConfigBackups.backupRequired(
                file,
                plugin.getDataFolder().toPath()
                        .resolve("backups").resolve("configs"));
        try {
            AtomicConfigWriter.writeUtf8(file, migrated);
            StrictYamlConfigLoader.LoadedYaml written =
                    StrictYamlConfigLoader.load(file);
            if (!written.raw().equals(migrated)) {
                throw new IOException("sell.yml migration write did not verify.");
            }
            decode(written.yaml(), parsePrices(written.raw()));
            return written;
        } catch (IOException failure) {
            try {
                AtomicConfigWriter.writeUtf8(file, loaded.raw());
            } catch (IOException rollbackFailure) {
                failure.addSuppressed(rollbackFailure);
            }
            throw failure;
        }
    }

    /**
     * Adds a price for each item Minecraft 26.x introduced that the owner's
     * file does not list yet, including items from a newer 26.x release than
     * the one this server runs (loading skips those until the server has them). These items could not be
     * in a pre-26.x file, so nothing an owner removed is restored. Prices come
     * from the bundled sell.yml; new lines go after the last existing price.
     */
    private static String addMinecraft26Prices(String ownerRaw, String defaultsRaw)
            throws IOException {
        Map<String, String> bundled = new TreeMap<>();
        boolean inDefaults = false;
        for (String line : defaultsRaw.split("\\R", -1)) {
            if (!inDefaults) {
                inDefaults = line.equals("prices:");
                continue;
            }
            Matcher matcher = PRICE_LINE.matcher(line);
            if (matcher.matches()) {
                bundled.put(matcher.group(1), matcher.group(2));
            }
        }
        String lineEnding = lineEnding(ownerRaw);
        Matcher pricesHeader = Pattern.compile("(?m)^prices:(?:\\r\\n|\\r|\\n)").matcher(ownerRaw);
        if (!pricesHeader.find()) {
            throw new IOException("Missing sell.yml prices mapping.");
        }
        Set<String> listed = new HashSet<>();
        int insertAt = pricesHeader.end();
        int position = pricesHeader.end();
        Matcher lines = Pattern.compile("(?m)^(.*)(?:\\r\\n|\\r|\\n|\\z)").matcher(ownerRaw);
        while (position < ownerRaw.length() && lines.find(position) && lines.end() > position) {
            String line = lines.group(1);
            if (!line.isBlank() && !line.stripLeading().startsWith("#")) {
                if (!line.startsWith("  ")) {
                    break;
                }
                Matcher price = PRICE_LINE.matcher(line);
                if (price.matches()) {
                    listed.add(price.group(1));
                }
                insertAt = lines.end();
            }
            position = lines.end();
        }

        StringBuilder added = new StringBuilder();
        for (String name : new java.util.TreeSet<>(Minecraft26Items.ADDED)) {
            if (listed.contains(name)) {
                continue;
            }
            String price = bundled.getOrDefault(name, FALLBACK_UNIT_PRICE.format());
            added.append("  ").append(name).append(": \"").append(price).append('"').append(lineEnding);
        }
        if (added.isEmpty()) {
            return ownerRaw;
        }
        String before = ownerRaw.substring(0, insertAt);
        if (!before.endsWith("\n") && !before.endsWith("\r")) {
            before += lineEnding;
        }
        return before + added + ownerRaw.substring(insertAt);
    }

    private static String appendDefaultSound(
            String ownerRaw,
            String defaultsRaw,
            String event
    ) throws IOException {
        String block = nestedBlock(defaultsRaw, "sounds", event);
        int insertion = topLevelSectionEnd(ownerRaw, "sounds");
        String lineEnding = lineEnding(ownerRaw);
        String normalized = block.replace("\r\n", "\n")
                .replace('\r', '\n')
                .replace("\n", lineEnding);
        String prefix = ownerRaw.substring(0, insertion);
        if (!prefix.endsWith("\n") && !prefix.endsWith("\r")) {
            normalized = lineEnding + normalized;
        }
        return prefix + normalized + ownerRaw.substring(insertion);
    }

    private static String nestedBlock(
            String raw,
            String parent,
            String child
    ) throws IOException {
        int parentStart = topLevelKeyStart(raw, parent);
        int parentEnd = topLevelSectionEnd(raw, parent);
        Pattern childPattern = Pattern.compile(
                "(?m)^  " + Pattern.quote(child) + ":(?:\\r?\\n|\\r)");
        Matcher matcher = childPattern.matcher(raw);
        matcher.region(parentStart, parentEnd);
        if (!matcher.find()) {
            throw new IOException("Bundled sell.yml sound is missing: " + child);
        }
        int start = matcher.start();
        int end = parentEnd;
        Pattern sibling = Pattern.compile("(?m)^  [A-Za-z0-9_-]+:");
        Matcher next = sibling.matcher(raw);
        next.region(matcher.end(), parentEnd);
        if (next.find()) {
            end = next.start();
        }
        return raw.substring(start, end);
    }

    private static int topLevelSectionEnd(String raw, String key)
            throws IOException {
        int start = topLevelKeyStart(raw, key);
        Pattern nextTopLevel = Pattern.compile(
                "(?m)^(?:[A-Za-z0-9_-]+:|# -{20,})");
        Matcher matcher = nextTopLevel.matcher(raw);
        matcher.region(start + key.length() + 1, raw.length());
        return matcher.find() ? matcher.start() : raw.length();
    }

    private static int topLevelKeyStart(String raw, String key)
            throws IOException {
        Pattern pattern = Pattern.compile(
                "(?m)^" + Pattern.quote(key) + ":(?:.*)$");
        Matcher matcher = pattern.matcher(raw);
        if (!matcher.find()) {
            throw new IOException("sell.yml section is missing: " + key);
        }
        int start = matcher.start();
        if (matcher.find()) {
            throw new IOException("sell.yml section is duplicated: " + key);
        }
        return start;
    }

    private static String setVersion(String raw, int version)
            throws IOException {
        Pattern existing = Pattern.compile("(?m)^config-version:.*$");
        Matcher matcher = existing.matcher(raw);
        if (matcher.find()) {
            if (matcher.find()) {
                throw new IOException("sell.yml config-version is duplicated.");
            }
            return existing.matcher(raw).replaceFirst(
                    "config-version: " + version);
        }
        Matcher enabled = Pattern.compile("(?m)^enabled:").matcher(raw);
        if (!enabled.find()) {
            throw new IOException("sell.yml enabled key is missing.");
        }
        return raw.substring(0, enabled.start())
                + "config-version: " + version + lineEnding(raw)
                + raw.substring(enabled.start());
    }

    private static String lineEnding(String raw) {
        if (raw.contains("\r\n")) {
            return "\r\n";
        }
        if (raw.contains("\r")) {
            return "\r";
        }
        return "\n";
    }

    public Path file() {
        return file;
    }

    private void createInitialCatalogue() throws IOException {
        Files.createDirectories(file.getParent());
        String template;
        try (InputStream input = plugin.getResource(RESOURCE_NAME)) {
            if (input == null) {
                throw new IOException("Packaged sell.yml resource is missing.");
            }
            template = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        String normalized = template
                .replace("\r\n", "\n")
                .replace('\r', '\n');
        InitialCatalogueTemplate initial = parseInitialCatalogueTemplate(normalized);
        StringBuilder generated = new StringBuilder(initial.prefix());
        // Every item this server has, plus the bundled prices of 26.x items a
        // newer release adds, so updating the server later needs no new prices.
        Map<String, String> entries = new TreeMap<>(initial.laterItemPrices());
        for (Material material : itemMaterials()) {
            entries.put(material.name(),
                    initial.seedPrices().getOrDefault(material, FALLBACK_UNIT_PRICE).format());
        }
        entries.forEach((name, price) -> generated.append("  ")
                .append(name)
                .append(": \"")
                .append(price)
                .append("\"\n"));
        atomicWrite(file, generated.toString().getBytes(StandardCharsets.UTF_8));
    }

    private InitialCatalogueTemplate parseInitialCatalogueTemplate(String normalized)
            throws IOException {
        String withoutTrailingNewlines = normalized.replaceFirst("\\n+\\z", "");
        List<String> lines = withoutTrailingNewlines.lines().toList();
        int pricesLine = -1;
        for (int index = 0; index < lines.size(); index++) {
            if (!lines.get(index).equals("prices:")) {
                continue;
            }
            if (pricesLine >= 0) {
                throw new IOException(
                        "Packaged sell.yml must contain exactly one top-level prices mapping.");
            }
            pricesLine = index;
        }
        if (pricesLine < 0) {
            throw new IOException("Packaged sell.yml is missing the prices mapping.");
        }

        Map<String, Material> allowed = new TreeMap<>();
        for (Material material : itemMaterials()) {
            allowed.put(material.name(), material);
        }
        EnumMap<Material, MoneyAmount> seedPrices = new EnumMap<>(Material.class);
        Map<String, String> laterItemPrices = new TreeMap<>();
        for (int index = pricesLine + 1; index < lines.size(); index++) {
            String line = lines.get(index);
            if (line.isBlank() || line.stripLeading().startsWith("#")) {
                continue;
            }
            if (!line.startsWith("  ")) {
                throw new IOException(
                        "Packaged sell.yml prices must be the final top-level mapping.");
            }
            Matcher matcher = PRICE_LINE.matcher(line);
            if (!matcher.matches()) {
                throw new IOException(
                        "Invalid packaged sell.yml default price entry: " + line.strip() + ".");
            }
            Material material = allowed.get(matcher.group(1));
            if (material == null && Minecraft26Items.ADDED.contains(matcher.group(1))) {
                // An item from a newer 26.x release: keep its price in the
                // generated file so a later server update finds it there.
                laterItemPrices.put(matcher.group(1), matcher.group(2));
                continue;
            }
            if (material == null) {
                throw new IOException(
                        "Unknown or non-item packaged sell.yml material price: "
                                + matcher.group(1));
            }
            final MoneyAmount amount;
            try {
                amount = MoneyAmount.parse(matcher.group(2));
            } catch (IllegalArgumentException exception) {
                throw new IOException(
                        "Invalid packaged sell.yml price for " + material.name() + ".",
                        exception);
            }
            if (!amount.isPositive()) {
                throw new IOException(
                        "Packaged sell.yml price must be positive for " + material.name() + ".");
            }
            if (seedPrices.putIfAbsent(material, amount) != null) {
                throw new IOException(
                        "Duplicate packaged sell.yml material price: " + material.name());
            }
        }

        String prefix = String.join("\n", lines.subList(0, pricesLine + 1)) + "\n";
        return new InitialCatalogueTemplate(prefix, Map.copyOf(seedPrices), Map.copyOf(laterItemPrices));
    }

    private SellPriceSnapshot parsePrices(String raw) throws IOException {
        long pricesMappings = raw.lines()
                .filter("prices:"::equals)
                .count();
        if (pricesMappings == 0L) {
            throw new IOException("Missing sell.yml prices mapping.");
        }
        if (pricesMappings > 1L) {
            throw new IOException(
                    "sell.yml must contain exactly one top-level prices mapping.");
        }
        Map<String, Material> required = new TreeMap<>();
        for (Material material : itemMaterials()) {
            required.put(material.name(), material);
        }
        EnumMap<Material, MoneyAmount> prices = new EnumMap<>(Material.class);
        Set<String> seen = new HashSet<>();
        boolean inPrices = false;
        for (String line : raw.split("\\R", -1)) {
            if (!inPrices) {
                if (line.equals("prices:")) {
                    inPrices = true;
                }
                continue;
            }
            if (line.isBlank() || line.stripLeading().startsWith("#")) {
                continue;
            }
            if (!line.startsWith("  ")) {
                break;
            }
            Matcher matcher = PRICE_LINE.matcher(line);
            if (!matcher.matches()) {
                Matcher mapping = MAPPING_LINE.matcher(line);
                String key = mapping.matches() ? mapping.group(1).trim() : "<malformed>";
                throw new IOException("Invalid sell.yml price entry for " + key
                        + "; use a quoted plain positive decimal with at most two places.");
            }
            String name = matcher.group(1);
            if (!seen.add(name)) {
                throw new IOException("Duplicate sell.yml material price: " + name);
            }
            Material material = required.get(name);
            if (material == null && Minecraft26Items.ADDED.contains(name)) {
                // Priced for a newer 26.x release than this server runs.
                continue;
            }
            if (material == null) {
                throw new IOException("Unknown or non-item sell.yml material price: " + name);
            }
            MoneyAmount price;
            try {
                price = MoneyAmount.parse(matcher.group(2));
            } catch (IllegalArgumentException exception) {
                throw new IOException("Invalid sell.yml price for " + name + ".", exception);
            }
            if (!price.isPositive()) {
                throw new IOException("Sell price must be positive for " + name + ".");
            }
            prices.put(material, price);
        }
        if (!inPrices) {
            throw new IOException("Missing sell.yml prices mapping.");
        }
        List<String> missing = required.keySet().stream().filter(name -> !seen.contains(name)).toList();
        if (!missing.isEmpty()) {
            throw new IOException("sell.yml is missing " + missing.size()
                    + " required material prices; first missing: " + missing.getFirst()
                    + ". Owner-removed entries are not restored automatically.");
        }
        return new SellPriceSnapshot(prices, fingerprint(prices));
    }

    static List<Material> itemMaterials() {
        List<Material> result = new ArrayList<>();
        for (Material material : Material.values()) {
            if (!material.isLegacy()
                    && material.isItem()
                    && material != Material.AIR) {
                result.add(material);
            }
        }
        return List.copyOf(result);
    }

    private static String fingerprint(Map<Material, MoneyAmount> prices) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            prices.entrySet().stream().sorted(Map.Entry.comparingByKey())
                    .forEach(entry -> {
                        digest.update(entry.getKey().name().getBytes(StandardCharsets.US_ASCII));
                        digest.update((byte) 0);
                        digest.update(ByteBuffer.allocate(Long.BYTES).putLong(entry.getValue().cents()).array());
                    });
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IOException("SHA-256 is unavailable for the sell catalogue.", exception);
        }
    }

    private static void atomicWrite(Path target, byte[] bytes) throws IOException {
        Path temporary = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".tmp");
        boolean moved = false;
        try {
            try (FileChannel channel = FileChannel.open(
                    temporary,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary, target);
            }
            moved = true;
        } finally {
            if (!moved) {
                Files.deleteIfExists(temporary);
            }
        }
    }

    private record InitialCatalogueTemplate(
            String prefix,
            Map<Material, MoneyAmount> seedPrices,
            Map<String, String> laterItemPrices
    ) {}

    private static boolean requiredBoolean(YamlConfiguration yaml, String path) throws IOException {
        if (!yaml.isBoolean(path)) {
            throw new IOException("sell.yml value must be boolean: " + path);
        }
        return yaml.getBoolean(path);
    }

    private static String requiredString(YamlConfiguration yaml, String path) throws IOException {
        if (!yaml.isString(path)) {
            throw new IOException("sell.yml value must be text: " + path);
        }
        return yaml.getString(path);
    }

    private SellMessage requiredMessage(YamlConfiguration yaml, String key) throws IOException {
        String path = "messages." + key;
        ConfiguredMessage configured = ConfiguredMessageAdapter.read(
                yaml,
                path,
                MessageDelivery.ACTION_BAR);
        return new SellMessage(
                configured.text(),
                SellMessageDelivery.valueOf(configured.delivery().name()));
    }

    /**
     * Absent keys keep the previous behaviour, so an older sell.yml renders the
     * same green compact price it always did.
     */
    /**
     * The acknowledgement cue, absent from every sell.yml written before it
     * existed. Missing means silent, which is exactly how those files behave
     * today, so nothing changes for an owner who does not add it.
     */
    private ConfiguredSound openingSound(YamlConfiguration yaml, ConfiguredSound open)
            throws IOException {
        return yaml.contains("sounds.opening")
                ? ConfiguredSoundAdapter.read(yaml, "sounds.opening")
                : open.disabled();
    }

    private SellWorthProjectionConfig worthProjection(YamlConfiguration yaml)
            throws IOException {
        String root = "worth-projection";
        String legacyDefault = "&a" + SellWorthProjectionConfig.WORTH_PLACEHOLDER;
        if (!yaml.contains(root)) {
            return new SellWorthProjectionConfig(true, legacyDefault);
        }
        try {
            return new SellWorthProjectionConfig(
                    yaml.getBoolean(root + ".enabled", true),
                    yaml.getString(root + ".format", legacyDefault));
        } catch (IllegalArgumentException invalid) {
            throw new IOException(
                    "sell.yml " + root + " is invalid: " + invalid.getMessage(),
                    invalid);
        }
    }

    private SellHistoryConfig history(
            YamlConfiguration yaml,
            ConfiguredSound sellOpen
    )
            throws IOException {
        String root = "history-gui";
        if (!yaml.contains(root)) {
            try (InputStream input = plugin.getResource(RESOURCE_NAME)) {
                if (input == null) {
                    throw new IOException("Packaged sell.yml resource is missing.");
                }
                yaml = StrictYamlConfigLoader.parse(
                        "packaged sell.yml",
                        new String(input.readAllBytes(), StandardCharsets.UTF_8)).yaml();
            }
        }
        int previousSlot = requiredSlot(yaml, root + ".previous.slot");
        int refreshSlot = requiredSlot(yaml, root + ".refresh.slot");
        int nextSlot = requiredSlot(yaml, root + ".next.slot");
        int backSlot = requiredSlot(yaml, root + ".back.slot");
        int emptySlot = requiredSlot(yaml, root + ".empty.slot");
        if (new HashSet<>(List.of(
                previousSlot, refreshSlot, nextSlot, backSlot)).size() != 4) {
            throw new IOException("sell.yml history navigation slots must be unique.");
        }
        return new SellHistoryConfig(
                requiredString(yaml, root + ".title"),
                requiredString(yaml, root + ".usage"),
                requiredString(yaml, root + ".receipt.name"),
                requiredStringList(yaml, root + ".receipt.lore"),
                requiredMaterial(yaml, root + ".receipt.multiple-items-material"),
                previousSlot, historyButton(yaml, root + ".previous"),
                refreshSlot, historyButton(yaml, root + ".refresh"),
                nextSlot, historyButton(yaml, root + ".next"),
                backSlot, historyButton(yaml, root + ".back"),
                emptySlot, historyButton(yaml, root + ".empty"),
                historySounds(yaml, sellOpen));
    }

    static SellHistorySounds historySounds(
            YamlConfiguration yaml,
            ConfiguredSound sellOpen
    ) throws IOException {
        ConfiguredSound open = optionalSound(
                yaml, "sounds.history-open", sellOpen);
        ConfiguredSound navigate = optionalSound(
                yaml, "sounds.history-navigate", sellOpen.disabled());
        return new SellHistorySounds(
                open,
                navigate,
                optionalSound(yaml, "sounds.history-page-next", navigate),
                optionalSound(yaml, "sounds.history-page-previous", navigate),
                optionalSound(yaml, "sounds.history-refresh", navigate),
                optionalSound(yaml, "sounds.history-back", navigate));
    }

    private static ConfiguredSound optionalSound(
            YamlConfiguration yaml,
            String path,
            ConfiguredSound fallback
    ) throws IOException {
        return yaml.contains(path)
                ? ConfiguredSoundAdapter.read(yaml, path)
                : fallback;
    }

    private static SellHistoryButton historyButton(
            YamlConfiguration yaml,
            String path
    ) throws IOException {
        return new SellHistoryButton(
                requiredMaterial(yaml, path + ".material"),
                requiredString(yaml, path + ".name"),
                requiredStringList(yaml, path + ".lore"));
    }

    private static int requiredSlot(YamlConfiguration yaml, String path)
            throws IOException {
        if (!yaml.isInt(path)) {
            throw new IOException("sell.yml slot must be an integer: " + path);
        }
        int slot = yaml.getInt(path);
        if (slot < 0 || slot >= 54) {
            throw new IOException("sell.yml slot is outside 0-53: " + path);
        }
        return slot;
    }

    private static Material requiredMaterial(YamlConfiguration yaml, String path)
            throws IOException {
        String raw = requiredString(yaml, path);
        Material material = Material.matchMaterial(raw);
        if (material == null || !material.isItem() || material.isAir()) {
            throw new IOException("sell.yml material is invalid: " + path);
        }
        return material;
    }

    private static List<String> requiredStringList(
            YamlConfiguration yaml,
            String path
    ) throws IOException {
        Object raw = yaml.get(path);
        if (!(raw instanceof List<?> values)
                || values.stream().anyMatch(value -> !(value instanceof String))) {
            throw new IOException("sell.yml value must be a text list: " + path);
        }
        return yaml.getStringList(path);
    }

}
