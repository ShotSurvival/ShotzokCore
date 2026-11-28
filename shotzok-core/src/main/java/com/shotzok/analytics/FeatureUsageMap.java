package com.shotzok.analytics;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import org.bukkit.configuration.ConfigurationSection;

/**
 * Maps a typed command to the feature it counts for, from
 * {@code feature-usage.features} in analytics.yml.
 *
 * <p>A command root belongs to at most one feature. The root is the first word
 * without the slash, lowercased, with any {@code plugin:} namespace removed, so
 * {@code /Sell all}, {@code /sell} and {@code /shotzokcore:sell} all count as
 * {@code sell}.
 */
public final class FeatureUsageMap {
    public static final int MAX_FEATURES = 64;
    public static final int MAX_COMMANDS_PER_FEATURE = 16;
    public static final int MAX_LABEL_LENGTH = 64;
    private static final Pattern KEY = Pattern.compile("[a-z0-9][a-z0-9_-]{0,31}");
    private static final Pattern COMMAND = Pattern.compile("[a-z0-9][a-z0-9_.-]{0,31}");

    public static final FeatureUsageMap EMPTY = new FeatureUsageMap(List.of());

    private final List<Feature> features;
    private final Map<String, Feature> byCommand;
    private final Map<String, Feature> byKey;

    public record Feature(String key, String label, List<String> commands) {
        public Feature {
            Objects.requireNonNull(key, "key");
            label = label == null || label.isBlank() ? key : label;
            commands = List.copyOf(commands);
        }
    }

    public FeatureUsageMap(List<Feature> features) {
        this.features = List.copyOf(features);
        Map<String, Feature> commands = new LinkedHashMap<>();
        Map<String, Feature> keys = new LinkedHashMap<>();
        for (Feature feature : this.features) {
            if (keys.put(feature.key(), feature) != null) {
                throw new IllegalArgumentException("duplicate feature " + feature.key());
            }
            for (String command : feature.commands()) {
                if (commands.put(command, feature) != null) {
                    throw new IllegalArgumentException("command /" + command
                            + " belongs to more than one feature");
                }
            }
        }
        this.byCommand = Map.copyOf(commands);
        this.byKey = Map.copyOf(keys);
    }

    public List<Feature> features() {
        return features;
    }

    /** The feature a typed command line counts for, if it is tracked. */
    public Optional<String> featureFor(String commandLine) {
        String root = root(commandLine);
        if (root.isEmpty()) {
            return Optional.empty();
        }
        Feature feature = byCommand.get(root);
        return feature == null ? Optional.empty() : Optional.of(feature.key());
    }

    /** The configured display label, or the key for a feature no longer configured. */
    public String label(String key) {
        Feature feature = byKey.get(key);
        return feature == null ? key : feature.label();
    }

    /** {@code "/Shotzokcore:Sell all"} becomes {@code "sell"}; anything else unusable becomes "". */
    static String root(String commandLine) {
        if (commandLine == null) {
            return "";
        }
        String line = commandLine.strip();
        if (line.startsWith("/")) {
            line = line.substring(1);
        }
        int space = line.indexOf(' ');
        String root = (space < 0 ? line : line.substring(0, space)).toLowerCase(Locale.ROOT);
        int namespace = root.lastIndexOf(':');
        if (namespace >= 0) {
            root = root.substring(namespace + 1);
        }
        return root.length() > 64 ? "" : root;
    }

    static FeatureUsageMap decode(ConfigurationSection candidate, String path) throws IOException {
        if (!candidate.contains(path)) {
            return EMPTY;
        }
        ConfigurationSection section = candidate.getConfigurationSection(path);
        if (section == null) {
            throw new IOException("analytics.yml " + path + " must be a mapping of features.");
        }
        List<Feature> features = new ArrayList<>();
        Map<String, String> owners = new LinkedHashMap<>();
        for (String key : section.getKeys(false)) {
            String featurePath = path + "." + key;
            if (!KEY.matcher(key).matches()) {
                throw new IOException("analytics.yml " + featurePath + ": feature names use "
                        + "1-32 lowercase letters, digits, - or _.");
            }
            if (!candidate.isConfigurationSection(featurePath)) {
                throw new IOException("analytics.yml " + featurePath
                        + " must have label and commands.");
            }
            Object label = candidate.get(featurePath + ".label", key);
            if (!(label instanceof String text) || text.length() > MAX_LABEL_LENGTH) {
                throw new IOException("analytics.yml " + featurePath + ".label must be quoted "
                        + "text of at most " + MAX_LABEL_LENGTH + " characters.");
            }
            if (!candidate.isList(featurePath + ".commands")) {
                throw new IOException("analytics.yml " + featurePath
                        + ".commands must be a list of command names.");
            }
            List<String> commands = new ArrayList<>();
            for (Object raw : candidate.getList(featurePath + ".commands", List.of())) {
                if (!(raw instanceof String command)) {
                    throw new IOException("analytics.yml " + featurePath
                            + ".commands contains a value that is not quoted text.");
                }
                String normalized = command.strip();
                if (normalized.startsWith("/")) {
                    normalized = normalized.substring(1);
                }
                if (!COMMAND.matcher(normalized).matches()) {
                    throw new IOException("analytics.yml " + featurePath + ".commands: '"
                            + command + "' is not a lowercase command name.");
                }
                String previous = owners.putIfAbsent(normalized, key);
                if (previous != null) {
                    throw new IOException("analytics.yml: /" + normalized + " is listed under both "
                            + previous + " and " + key + ".");
                }
                if (!commands.contains(normalized)) {
                    commands.add(normalized);
                }
            }
            if (commands.isEmpty() || commands.size() > MAX_COMMANDS_PER_FEATURE) {
                throw new IOException("analytics.yml " + featurePath + ".commands needs 1-"
                        + MAX_COMMANDS_PER_FEATURE + " command names.");
            }
            features.add(new Feature(key, text, commands));
        }
        if (features.size() > MAX_FEATURES) {
            throw new IOException("analytics.yml " + path + " has " + features.size()
                    + " features; the maximum is " + MAX_FEATURES + ".");
        }
        return new FeatureUsageMap(features);
    }
}
