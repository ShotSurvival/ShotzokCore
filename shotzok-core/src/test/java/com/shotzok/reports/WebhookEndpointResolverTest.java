package com.shotzok.reports;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class WebhookEndpointResolverTest {
    @Test
    void environmentTakesPrecedenceWithoutSerializingResolvedValue() {
        YamlConfiguration config = config(
                "SAFE_REPORT_ENV",
                "https://example.invalid/fallback");
        Map<String, String> environment = Map.of(
                "SAFE_REPORT_ENV", "https://example.invalid/environment");

        assertEquals(
                "https://example.invalid/environment",
                WebhookEndpointResolver.resolve(
                        config, SubmissionType.REPORT, environment::get));
        assertEquals(
                "https://example.invalid/fallback",
                config.getString("webhooks.report.url"));
    }

    @Test
    void missingOrBlankEnvironmentUsesConfiguredFallbackSafely() {
        YamlConfiguration config = config("SAFE_REPORT_ENV", "");
        assertEquals("", WebhookEndpointResolver.resolve(
                config, SubmissionType.REPORT, ignored -> null));
        assertEquals("", WebhookEndpointResolver.resolve(
                config, SubmissionType.REPORT, ignored -> "  "));

        config.set("webhooks.report.url",
                "https://example.invalid/synthetic-fallback");
        assertEquals(
                "https://example.invalid/synthetic-fallback",
                WebhookEndpointResolver.resolve(
                        config, SubmissionType.REPORT, ignored -> null));
    }

    @Test
    void invalidEnvironmentEndpointFailsSafelyOrUsesSafeFallback() {
        YamlConfiguration config = config("SAFE_REPORT_ENV", "");
        assertEquals("", WebhookEndpointResolver.resolve(
                config, SubmissionType.REPORT,
                ignored -> "http://example.invalid/not-secure"));
        assertEquals("", WebhookEndpointResolver.resolve(
                config, SubmissionType.REPORT,
                ignored -> "file:///synthetic/private/path"));

        config.set("webhooks.report.url",
                "https://example.invalid/synthetic-fallback");
        assertEquals(
                "https://example.invalid/synthetic-fallback",
                WebhookEndpointResolver.resolve(
                        config, SubmissionType.REPORT,
                        ignored -> "not a URI"));
    }

    private static YamlConfiguration config(
            String environment,
            String fallback
    ) {
        YamlConfiguration config = new YamlConfiguration();
        config.set("webhooks.report.environment", environment);
        config.set("webhooks.report.url", fallback);
        return config;
    }
}
