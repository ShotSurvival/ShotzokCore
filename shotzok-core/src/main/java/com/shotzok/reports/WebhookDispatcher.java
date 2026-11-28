package com.shotzok.reports;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;

public final class WebhookDispatcher {
    private final HttpClient client;
    public WebhookDispatcher() { this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()); }
    WebhookDispatcher(HttpClient client) { this.client = client; }

    CompletableFuture<Boolean> send(String rawUrl, SubmissionRecord record) {
        return sendContent(rawUrl, WebhookPayload.content(record));
    }

    /** Shared bounded, mention-disabled delivery for locally persisted staff cases. */
    public CompletableFuture<Boolean> sendContent(String rawUrl, String content) {
        return sendJson(rawUrl, WebhookPayload.json(content.substring(0, Math.min(1800, content.length()))), false);
    }

    public CompletableFuture<Boolean> sendEmbed(String rawUrl, WebhookEmbed embed) {
        // Discord's wait=true reports whether the message was actually saved.
        return sendJson(rawUrl, embed.json(), true);
    }

    private CompletableFuture<Boolean> sendJson(String rawUrl, String json, boolean confirmed) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return CompletableFuture.completedFuture(true);
        }
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getRawUserInfo() != null || uri.getRawFragment() != null)
                return CompletableFuture.completedFuture(false);
            if (confirmed) {
                String query = java.util.Arrays.stream(java.util.Objects.requireNonNullElse(uri.getRawQuery(), "").split("&"))
                        .filter(part -> !part.isEmpty() && !part.split("=", 2)[0].equalsIgnoreCase("wait"))
                        .collect(java.util.stream.Collectors.joining("&"));
                uri = URI.create(uri.getScheme() + "://" + uri.getRawAuthority() + uri.getRawPath()
                        + "?" + (query.isEmpty() ? "" : query + "&") + "wait=true");
            }
        } catch (IllegalArgumentException exception) {
            return CompletableFuture.completedFuture(false);
        }
        try {
            HttpRequest request = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(8))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .build();
            return client.sendAsync(request, HttpResponse.BodyHandlers.discarding())
                    .thenApply(response -> response.statusCode() >= 200 && response.statusCode() < 300)
                    .exceptionally(ignored -> false);
        } catch (IllegalArgumentException exception) { return CompletableFuture.completedFuture(false); }
    }
}
