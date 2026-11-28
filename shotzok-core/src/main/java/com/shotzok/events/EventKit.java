package com.shotzok.events;

import java.util.Arrays;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

public final class EventKit {
    private String id;
    private String name;
    private ItemStack[] storage;
    private ItemStack[] armor;
    private ItemStack offhand;

    public EventKit(String id, String name, ItemStack[] storage, ItemStack[] armor, ItemStack offhand) {
        this.id = id == null ? "" : id;
        this.name = name == null ? "" : name.trim();
        this.storage = normalized(storage, 36);
        this.armor = normalized(armor, 4);
        this.offhand = cloneOrNull(offhand);
    }

    public EventKit copy() {
        return new EventKit(id, name, storage, armor, offhand);
    }

    public String id() { return id; }
    public void setId(String id) { this.id = id == null ? "" : id; }
    public String name() { return name; }
    public void setName(String name) { this.name = name == null ? "" : name.trim(); }
    public ItemStack[] storage() { return cloneArray(storage); }
    public void setStorage(ItemStack[] storage) { this.storage = normalized(storage, 36); }
    public ItemStack[] armor() { return cloneArray(armor); }
    public void setArmor(ItemStack[] armor) { this.armor = normalized(armor, 4); }
    public ItemStack offhand() { return cloneOrNull(offhand); }
    public void setOffhand(ItemStack offhand) { this.offhand = cloneOrNull(offhand); }

    public Material iconMaterial() {
        for (ItemStack item : armor) {
            if (item != null && !item.getType().isAir()) {
                return item.getType();
            }
        }
        for (ItemStack item : storage) {
            if (item != null && !item.getType().isAir()) {
                return item.getType();
            }
        }
        return Material.CHEST;
    }

    private static ItemStack[] normalized(ItemStack[] source, int size) {
        ItemStack[] result = new ItemStack[size];
        if (source != null) {
            for (int index = 0; index < Math.min(source.length, size); index++) {
                result[index] = cloneOrNull(source[index]);
            }
        }
        return result;
    }

    private static ItemStack[] cloneArray(ItemStack[] source) {
        return Arrays.stream(source).map(EventKit::cloneOrNull).toArray(ItemStack[]::new);
    }

    private static ItemStack cloneOrNull(ItemStack item) {
        return item == null || item.getType().isAir() ? null : item.clone();
    }
}
