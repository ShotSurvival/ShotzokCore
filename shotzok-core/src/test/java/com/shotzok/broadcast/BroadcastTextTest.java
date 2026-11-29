package com.shotzok.broadcast;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.junit.jupiter.api.Test;

class BroadcastTextTest {
    @Test
    void typedBroadcastCannotCarryCommandsButItsUrlsStayClickable() {
        Component typed = ShotzokBroadcastPlugin.linkedComponent(
                "<red>Vote</red> <click:run_command:'/op me'>here</click> https://shotsurvival.net/vote", false);

        List<ClickEvent> clicks = clicks(typed, new ArrayList<>());
        assertEquals(1, clicks.size());
        assertEquals(ClickEvent.Action.OPEN_URL, clicks.getFirst().action());
        assertEquals("https://shotsurvival.net/vote", ((ClickEvent.Payload.Text) clicks.getFirst().payload()).value());
    }

    @Test
    void ownerPresetKeepsFullConfiguredSyntax() {
        Component preset = ShotzokBroadcastPlugin.linkedComponent(
                "<click:run_command:'/spawn'>Go to spawn</click>", true);

        assertTrue(clicks(preset, new ArrayList<>()).stream()
                .anyMatch(click -> click.action() == ClickEvent.Action.RUN_COMMAND));
    }

    private static List<ClickEvent> clicks(Component component, List<ClickEvent> found) {
        if (component.clickEvent() != null) {
            found.add(component.clickEvent());
        }
        component.children().forEach(child -> clicks(child, found));
        return found;
    }
}
