package com.shotzok.tpa;

import static org.mockito.Mockito.*;
import java.util.Set;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class TpaMenuDragTest {
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path directory;
    @ParameterizedTest
    @CsvSource({"true,13,true", "true,30,false", "false,13,true", "false,30,false"})
    void onlyDragsTouchingTheMenuAreCancelled(boolean composer, int rawSlot, boolean blocked) {
        InventoryDragEvent event = mock(InventoryDragEvent.class);
        InventoryView view = mock(InventoryView.class);
        Inventory top = mock(Inventory.class);
        InventoryHolder holder = composer ? mock(TpaComposerHolder.class) : mock(TpaMenuHolder.class);
        when(event.getView()).thenReturn(view);
        when(view.getTopInventory()).thenReturn(top);
        when(top.getHolder()).thenReturn(holder);
        when(top.getSize()).thenReturn(27);
        when(event.getRawSlots()).thenReturn(Set.of(rawSlot, 40));
        if (composer) new TpaComposerMenu(null).onDrag(event);
        else {
            var plugin = mock(com.shotzok.core.ShotzokCorePlugin.class);
            when(plugin.getDataFolder()).thenReturn(directory.toFile());
            when(plugin.getLogger()).thenReturn(java.util.logging.Logger.getAnonymousLogger());
            new ShotzokTpaPlugin(plugin).onInventoryDrag(event);
        }
        verify(event, times(blocked ? 1 : 0)).setCancelled(true);
    }
}
