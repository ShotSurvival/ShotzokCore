package com.shotzok.core;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;

/** Main-thread ownership of the one Paper ticket per plugin/chunk, shared by modules. */
public final class ChunkTicketRegistry {
    private final Plugin plugin;
    private final Map<Key, Entry> entries = new HashMap<>();

    public ChunkTicketRegistry(Plugin plugin) {
        this.plugin = plugin;
    }

    public void retain(World world, int x, int z, Object owner) {
        Key key = new Key(world, x, z);
        Entry entry = entries.get(key);
        if (entry == null) {
            entry = new Entry(world.addPluginChunkTicket(x, z, plugin));
            entries.put(key, entry);
        }
        entry.owners.add(owner);
    }

    public void release(Object owner) {
        var iterator = entries.entrySet().iterator();
        while (iterator.hasNext()) {
            var item = iterator.next();
            Entry entry = item.getValue();
            if (entry.owners.remove(owner) && entry.owners.isEmpty()) {
                remove(item.getKey(), entry);
                iterator.remove();
            }
        }
    }

    public void close() {
        entries.forEach(this::remove);
        entries.clear();
    }

    private void remove(Key key, Entry entry) {
        if (entry.owned) {
            key.world.removePluginChunkTicket(key.x, key.z, plugin);
        }
    }

    private record Key(World world, int x, int z) { }

    private static final class Entry {
        private final boolean owned;
        private final Set<Object> owners = new HashSet<>();

        private Entry(boolean owned) {
            this.owned = owned;
        }
    }
}
