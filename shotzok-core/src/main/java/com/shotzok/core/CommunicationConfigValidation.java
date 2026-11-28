package com.shotzok.core;

import com.shotzok.core.gui.GuiConfigValidation;
import com.shotzok.core.sound.ConfiguredSoundAdapter;
import com.shotzok.freekeys.FreeKeysClaimFrequency;
import com.shotzok.freekeys.FreeKeysEligibility;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/** Publication checks for the Phase C7 communication owner configs. */
public final class CommunicationConfigValidation {
    private static final long MAX_CAMPAIGN_SECONDS = 31_536_000L;

    private CommunicationConfigValidation() {
    }

    public static YamlConfiguration broadcast(YamlConfiguration candidate)
            throws IOException {
        optionalBoolean(candidate, "audit.enabled");
        scalarMessages(candidate, "messages");
        sounds(candidate, "sounds");
        int size = GuiConfigValidation.inventorySize(candidate, "menu.size");
        guiItem(candidate, "menu.custom", size, true);
        ConfigurationSection presets = mapping(candidate, "menu.presets", false);
        if (presets != null) {
            for (String id : presets.getKeys(false)) {
                String path = "menu.presets." + id;
                guiItem(candidate, path, size, true);
                requiredText(candidate, path + ".message");
            }
        }
        guiItem(candidate, "menu.close", size, true);
        guiItem(candidate, "menu.filler", size, false);
        return candidate;
    }

    public static YamlConfiguration links(YamlConfiguration candidate)
            throws IOException {
        scalarMessages(candidate, "messages");
        ConfigurationSection links = mapping(candidate, "links", false);
        if (links == null) {
            return candidate;
        }
        for (String id : links.getKeys(false)) {
            String path = "links." + id;
            mapping(candidate, path, true);
            httpUrl(requiredText(candidate, path + ".url"), path + ".url");
            textList(candidate, path + ".chat");
            optionalText(candidate, path + ".hover");
            optionalText(candidate, path + ".actionbar");
            ConfiguredSoundAdapter.read(candidate, path + ".sound");
        }
        return candidate;
    }

    public static YamlConfiguration freeKeys(YamlConfiguration candidate)
            throws IOException {
        for (String section : List.of(
                "campaign", "labels", "messages", "sounds", "menus")) {
            mapping(candidate, section, true);
        }
        requiredText(candidate, "campaign.currency");
        boundedInteger(candidate, "campaign.defaults.reward-keys", 1L, Long.MAX_VALUE);
        boundedInteger(candidate, "campaign.defaults.duration-seconds", 60L,
                MAX_CAMPAIGN_SECONDS);
        boundedEnum(candidate, "campaign.defaults.eligibility",
                FreeKeysEligibility.class);
        boundedInteger(candidate, "campaign.defaults.new-player-window-seconds",
                0L, MAX_CAMPAIGN_SECONDS);
        boundedInteger(candidate, "campaign.defaults.maximum-playtime-seconds",
                1L, MAX_CAMPAIGN_SECONDS);
        boundedInteger(candidate, "campaign.defaults.maximum-claims", 0L, 1_000_000L);
        boundedEnum(candidate, "campaign.defaults.claim-frequency",
                FreeKeysClaimFrequency.class);
        long maximumReward = boundedInteger(candidate,
                "campaign.limits.maximum-reward-keys", 1L, Long.MAX_VALUE);
        if (candidate.getLong("campaign.defaults.reward-keys") > maximumReward) {
            throw new IOException("Free Keys default reward exceeds its configured maximum.");
        }
        scalarLabels(candidate, "labels");
        scalarOrListMessages(candidate, "messages");
        sounds(candidate, "sounds");
        validateMenus(candidate);
        return candidate;
    }

    public static YamlConfiguration startupBanner(YamlConfiguration candidate)
            throws IOException {
        optionalBoolean(candidate, "enabled");
        if (!candidate.contains("lines")) {
            return candidate;
        }
        Object raw = candidate.get("lines");
        if (!(raw instanceof String) && !(raw instanceof List<?>)) {
            throw new IOException("Startup banner lines must be a block or text list.");
        }
        List<String> lines = StartupBanner.decodeLines(candidate);
        for (String line : lines) {
            for (int index = 0; index < line.length(); index++) {
                char character = line.charAt(index);
                if ((character < 0x20 && character != '\t') || character == 0x7F) {
                    throw new IOException("Startup banner contains a control character.");
                }
            }
        }
        return candidate;
    }

    static boolean isHttpUrl(String raw) {
        try {
            URI uri = new URI(raw);
            String scheme = uri.getScheme();
            return scheme != null
                    && Set.of("http", "https").contains(scheme.toLowerCase(Locale.ROOT))
                    && uri.getHost() != null
                    && !uri.getHost().isBlank()
                    && uri.getUserInfo() == null;
        } catch (URISyntaxException exception) {
            return false;
        }
    }

    private static void httpUrl(String raw, String path) throws IOException {
        if (!isHttpUrl(raw)) {
            throw new IOException("Link URL must be an absolute HTTP(S) URL: " + path);
        }
    }

    private static void validateMenus(YamlConfiguration candidate)
            throws IOException {
        ConfigurationSection menus = mapping(candidate, "menus", true);
        for (String menuId : menus.getKeys(false)) {
            String root = "menus." + menuId;
            ConfigurationSection menu = mapping(candidate, root, true);
            int size = GuiConfigValidation.inventorySize(candidate, root + ".size");
            optionalText(candidate, root + ".title");
            for (String path : menu.getKeys(true)) {
                String full = root + "." + path;
                if (path.endsWith("-slot") || path.equals("slot")
                        || path.endsWith(".slot")) {
                    GuiConfigValidation.slot(candidate, full, size);
                } else if (path.equals("material") || path.endsWith(".material")) {
                    GuiConfigValidation.material(candidate, full);
                } else if (path.equals("lore") || path.endsWith(".lore")) {
                    GuiConfigValidation.lore(candidate, full);
                } else if (path.equals("enabled") || path.endsWith(".enabled")) {
                    optionalBoolean(candidate, full);
                }
            }
        }
    }

    private static void guiItem(
            YamlConfiguration candidate,
            String path,
            int size,
            boolean slot
    ) throws IOException {
        mapping(candidate, path, true);
        optionalBoolean(candidate, path + ".enabled");
        if (slot) {
            GuiConfigValidation.slot(candidate, path + ".slot", size);
        }
        GuiConfigValidation.item(candidate, path);
    }

    private static void sounds(YamlConfiguration candidate, String root)
            throws IOException {
        ConfigurationSection sounds = mapping(candidate, root, true);
        for (String id : sounds.getKeys(false)) {
            ConfiguredSoundAdapter.read(candidate, root + "." + id);
        }
    }

    private static void scalarMessages(YamlConfiguration candidate, String root)
            throws IOException {
        ConfigurationSection messages = mapping(candidate, root, true);
        for (String key : messages.getKeys(false)) {
            if (!messages.isString(key)) {
                throw new IOException("Message must be text: " + root + "." + key);
            }
        }
    }

    private static void scalarOrListMessages(
            YamlConfiguration candidate,
            String root
    ) throws IOException {
        ConfigurationSection messages = mapping(candidate, root, true);
        for (String key : messages.getKeys(false)) {
            Object value = messages.get(key);
            if (value instanceof String) {
                continue;
            }
            if (value instanceof List<?>) {
                textList(messages, key);
                continue;
            }
            throw new IOException("Message must be text or a text list: " + root + "." + key);
        }
    }

    private static void scalarLabels(YamlConfiguration candidate, String root)
            throws IOException {
        ConfigurationSection labels = mapping(candidate, root, true);
        for (String path : labels.getKeys(true)) {
            if (!labels.isConfigurationSection(path) && !labels.isString(path)) {
                throw new IOException("Label must be text: " + root + "." + path);
            }
        }
    }

    private static <T extends Enum<T>> void boundedEnum(
            ConfigurationSection candidate,
            String path,
            Class<T> type
    ) throws IOException {
        String value = requiredText(candidate, path);
        try {
            Enum.valueOf(type, value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new IOException("Unknown enum value: " + path, exception);
        }
    }

    private static long boundedInteger(
            ConfigurationSection candidate,
            String path,
            long minimum,
            long maximum
    ) throws IOException {
        Object raw = candidate.get(path);
        if (!(raw instanceof Number number)
                || !Double.isFinite(number.doubleValue())
                || number.doubleValue() != number.longValue()
                || number.longValue() < minimum
                || number.longValue() > maximum) {
            throw new IOException("Integer value is outside its bounds: " + path);
        }
        return number.longValue();
    }

    private static ConfigurationSection mapping(
            ConfigurationSection candidate,
            String path,
            boolean required
    ) throws IOException {
        if (!candidate.contains(path)) {
            if (required) {
                throw new IOException("Missing mapping: " + path);
            }
            return null;
        }
        ConfigurationSection section = candidate.getConfigurationSection(path);
        if (section == null) {
            throw new IOException("Expected a mapping: " + path);
        }
        return section;
    }

    private static String requiredText(ConfigurationSection candidate, String path)
            throws IOException {
        if (!candidate.isString(path)) {
            throw new IOException("Expected text: " + path);
        }
        String value = candidate.getString(path, "");
        if (value.isBlank()) {
            throw new IOException("Expected non-blank text: " + path);
        }
        return value;
    }

    private static void optionalText(ConfigurationSection candidate, String path)
            throws IOException {
        if (candidate.contains(path) && !candidate.isString(path)) {
            throw new IOException("Expected text: " + path);
        }
    }

    private static void optionalBoolean(ConfigurationSection candidate, String path)
            throws IOException {
        if (candidate.contains(path) && !candidate.isBoolean(path)) {
            throw new IOException("Expected a boolean: " + path);
        }
    }

    private static void textList(ConfigurationSection candidate, String path)
            throws IOException {
        Object raw = candidate.get(path);
        if (!(raw instanceof List<?> values)
                || values.stream().anyMatch(value -> !(value instanceof String))) {
            throw new IOException("Expected a text list: " + path);
        }
    }
}
