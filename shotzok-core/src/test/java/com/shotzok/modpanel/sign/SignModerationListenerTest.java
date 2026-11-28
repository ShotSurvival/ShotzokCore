package com.shotzok.modpanel.sign;

import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.kyori.adventure.text.Component;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import com.shotzok.modpanel.sign.SignModerationFilter.Action;
import com.shotzok.modpanel.sign.SignModerationFilter.Detection;
import com.shotzok.modpanel.sign.SignModerationFilter.Rule;

class SignModerationListenerTest {
    @Test
    void censorClearsTheCompleteSideAndPlacesMarkerOnFirstLine() {
        SignChangeEvent event = mock(SignChangeEvent.class);
        when(event.lines()).thenReturn(List.of(
                Component.text("first"),
                Component.text("forbidden"),
                Component.text("third"),
                Component.text("fourth")));

        SignModerationListener.censorSide(event, "[censored]");

        InOrder writes = inOrder(event);
        writes.verify(event).line(0, Component.empty());
        writes.verify(event).line(1, Component.empty());
        writes.verify(event).line(2, Component.empty());
        writes.verify(event).line(3, Component.empty());
        writes.verify(event).line(0, Component.text("[censored]"));
    }

    @Test
    void blankMarkerLeavesTheCompleteSideEmpty() {
        SignChangeEvent event = mock(SignChangeEvent.class);
        when(event.lines()).thenReturn(List.of(
                Component.text("one"), Component.text("two")));

        SignModerationListener.censorSide(event, "");

        InOrder writes = inOrder(event);
        writes.verify(event).line(0, Component.empty());
        writes.verify(event).line(1, Component.empty());
        writes.verifyNoMoreInteractions();
    }

    @Test
    void renameUsesTheHighestPriorityTriggeredRule() {
        Rule low = new Rule("low", true, 10, Detection.TERMS,
                Action.MUTE, "Low", List.of("low"));
        Rule high = new Rule("high", true, 300, Detection.TERMS,
                Action.BAN, "High", List.of("high"));

        assertEquals(high,
                SignModerationListener.highestPriority(List.of(low, high)));
    }

    @Test
    void renameIsJudgedOnlyWhenTheResultCanLeaveTheAnvil() {
        assertTrue(SignModerationListener.takesAnvilResult(2, InventoryAction.PICKUP_ALL));
        assertTrue(SignModerationListener.takesAnvilResult(2, InventoryAction.MOVE_TO_OTHER_INVENTORY));
        assertTrue(SignModerationListener.takesAnvilResult(2, InventoryAction.HOTBAR_SWAP));
        assertTrue(SignModerationListener.takesAnvilResult(5, InventoryAction.COLLECT_TO_CURSOR));
        assertFalse(SignModerationListener.takesAnvilResult(0, InventoryAction.PLACE_ALL));
        assertFalse(SignModerationListener.takesAnvilResult(1, InventoryAction.PICKUP_ALL));
    }

    @Test
    void serverWebsiteAndStoreHostsAreAllowedButSharedDiscordHostIsNot() {
        YamlConfiguration links = new YamlConfiguration();
        links.set("links.website.url", "https://www.shotsurvival.net");
        links.set("links.store.url", "https://store.shotsurvival.net");
        links.set("links.discord.url", "https://discord.gg/abc");

        List<String> hosts = SignModerationListener.serverHosts(links);
        SignModerationFilter filter = new SignModerationFilter(List.of(new Rule(
                "advertising", true, 100, Detection.ADVERTISING, Action.MUTE,
                "Advertising", List.of())), "", hosts);

        assertEquals(2, hosts.size());
        assertFalse(filter.filter("play.shotsurvival.net").matched());
        assertFalse(filter.filter("store.shotsurvival.net").matched());
        assertTrue(filter.filter("discord.gg/other").matched());
        assertEquals(List.of(), SignModerationListener.serverHosts(new YamlConfiguration()));
    }
}
