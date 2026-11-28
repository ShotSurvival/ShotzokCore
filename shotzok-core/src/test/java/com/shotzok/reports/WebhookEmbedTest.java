package com.shotzok.reports;

import java.net.http.*;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WebhookEmbedTest {
    private static WebhookEmbed embed() { return new WebhookEmbed("Test", "Description", 0xED4245, Instant.EPOCH, "Footer", List.of(new WebhookEmbed.Field("Name", "Value", true))); }
    @Test void embedConfirmsDiscordPersistenceAndPreservesThreadRoutingWithoutDuplicateWait() {
        var client = mock(HttpClient.class); HttpResponse<Void> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(client.sendAsync(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<Void>>any()))
                .thenReturn(CompletableFuture.completedFuture(response));
        var dispatcher = new WebhookDispatcher(client);
        assertTrue(dispatcher.sendEmbed("https://discord.com/api/webhooks/test/test?wait=false&thread_id=123", embed()).join());
        var request = org.mockito.ArgumentCaptor.forClass(HttpRequest.class);
        verify(client).sendAsync(request.capture(), any());
        assertEquals("thread_id=123&wait=true", request.getValue().uri().getRawQuery());
        assertEquals("application/json", request.getValue().headers().firstValue("Content-Type").orElseThrow());
    }
    @Test void failedAndUnsafeDeliveriesNeverReportSuccess() {
        var client = mock(HttpClient.class); HttpResponse<Void> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(429);
        when(client.sendAsync(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<Void>>any()))
                .thenReturn(CompletableFuture.completedFuture(response));
        var dispatcher = new WebhookDispatcher(client);
        assertFalse(dispatcher.sendEmbed("https://discord.com/api/webhooks/test/test", embed()).join());
        assertFalse(dispatcher.sendEmbed("http://example.test/hook", embed()).join());
        assertFalse(dispatcher.sendEmbed("https://example.test/hook#fragment", embed()).join());
        verify(client, times(1)).sendAsync(any(), any());
    }
    @Test void discordCharacterAndFieldLimitsAreEnforced() {
        assertThrows(IllegalArgumentException.class, () -> new WebhookEmbed.Field("Name", "x".repeat(1025), false));
        assertThrows(IllegalArgumentException.class, () -> new WebhookEmbed("Title", "x".repeat(4096), 0, Instant.EPOCH, "x".repeat(2048), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new WebhookEmbed("Title", "", -1, Instant.EPOCH, "", List.of()));
    }
}
