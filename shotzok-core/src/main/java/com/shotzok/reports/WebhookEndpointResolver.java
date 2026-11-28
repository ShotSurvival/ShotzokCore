package com.shotzok.reports;

import java.net.URI;
import java.util.Objects;
import java.util.function.Function;
import org.bukkit.configuration.ConfigurationSection;

/** Environment-first resolver that never logs or serializes endpoint values. */
final class WebhookEndpointResolver {
    private WebhookEndpointResolver() {
    }

    static String resolve(
            ConfigurationSection config,
            SubmissionType type,
            Function<String, String> environment
    ) {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(environment, "environment");
        String root = "webhooks." + type.configKey();
        String variable = config.getString(root + ".environment", "");
        if (variable != null && !variable.isBlank()) {
            String resolved = environment.apply(variable);
            String safe = secureEndpoint(resolved);
            if (!safe.isBlank()) {
                return safe;
            }
        }
        return secureEndpoint(config.getString(root + ".url", ""));
    }

    private static String secureEndpoint(String candidate) {
        if (candidate == null || candidate.isBlank()) {
            return "";
        }
        String endpoint = candidate.trim();
        try {
            URI uri = URI.create(endpoint);
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || uri.getHost() == null
                    || uri.getUserInfo() != null) {
                return "";
            }
            return endpoint;
        } catch (IllegalArgumentException exception) {
            return "";
        }
    }
}
