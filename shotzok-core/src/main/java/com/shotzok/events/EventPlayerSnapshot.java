package com.shotzok.events;

import java.util.Arrays;
import java.util.List;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.potion.PotionEffect;

final class EventPlayerSnapshot {
    private static final int STORAGE_SIZE = 36;
    private static final int ARMOR_SIZE = 4;
    private static final int ENDER_CHEST_SIZE = 27;

    private final ItemStack[] storage;
    private final ItemStack[] armor;
    private final ItemStack offhand;
    private final ItemStack[] enderChest;
    private final int heldItemSlot;
    private final CombatState combatState;

    EventPlayerSnapshot(
            ItemStack[] storage,
            ItemStack[] armor,
            ItemStack offhand,
            ItemStack[] enderChest,
            int heldItemSlot
    ) {
        this(storage, armor, offhand, enderChest, heldItemSlot, null);
    }

    EventPlayerSnapshot(
            ItemStack[] storage,
            ItemStack[] armor,
            ItemStack offhand,
            ItemStack[] enderChest,
            int heldItemSlot,
            CombatState combatState
    ) {
        this.storage = normalized(storage, STORAGE_SIZE);
        this.armor = normalized(armor, ARMOR_SIZE);
        this.offhand = cloneOrNull(offhand);
        this.enderChest = normalized(enderChest, ENDER_CHEST_SIZE);
        this.heldItemSlot = Math.max(0, Math.min(8, heldItemSlot));
        this.combatState = combatState == null ? null : combatState.copy();
    }

    /**
     * Captures the player. {@code flight} is the flight state to restore later,
     * already stripped of temporary grants (Double Jump) by the caller.
     */
    static EventPlayerSnapshot capture(Player player, FlightState flight) {
        PlayerInventory inventory = player.getInventory();
        return new EventPlayerSnapshot(
                inventory.getStorageContents(),
                inventory.getArmorContents(),
                inventory.getItemInOffHand(),
                player.getEnderChest().getContents(),
                inventory.getHeldItemSlot(),
                new CombatState(
                        player.getHealth(),
                        player.getFoodLevel(),
                        player.getSaturation(),
                        player.getExhaustion(),
                        player.getExp(),
                        player.getLevel(),
                        player.getTotalExperience(),
                        player.getGameMode(),
                        flight.allowFlight(),
                        flight.flying(),
                        player.getFireTicks(),
                        List.copyOf(player.getActivePotionEffects())));
    }

    void applyEventKit(Player player, EventKit kit) {
        player.closeInventory();
        player.setItemOnCursor(new ItemStack(Material.AIR));
        PlayerInventory inventory = player.getInventory();
        inventory.clear();
        inventory.setStorageContents(kit.storage());
        inventory.setArmorContents(kit.armor());
        inventory.setItemInOffHand(airIfNull(kit.offhand()));
        inventory.setHeldItemSlot(0);
        player.getEnderChest().clear();
        prepareCombatState(player);
        player.updateInventory();
    }

    void restore(Player player) {
        player.closeInventory();
        player.setItemOnCursor(new ItemStack(Material.AIR));
        PlayerInventory inventory = player.getInventory();
        inventory.clear();
        inventory.setStorageContents(storage());
        inventory.setArmorContents(armor());
        inventory.setItemInOffHand(airIfNull(offhand()));
        inventory.setHeldItemSlot(heldItemSlot);
        player.getEnderChest().setContents(enderChest());
        restoreCombatState(player);
        player.updateInventory();
    }

    ItemStack[] storage() {
        return cloneArray(storage);
    }

    ItemStack[] armor() {
        return cloneArray(armor);
    }

    ItemStack offhand() {
        return cloneOrNull(offhand);
    }

    ItemStack[] enderChest() {
        return cloneArray(enderChest);
    }

    int heldItemSlot() {
        return heldItemSlot;
    }

    CombatState combatState() {
        return combatState == null ? null : combatState.copy();
    }

    private void prepareCombatState(Player player) {
        player.setFlying(false);
        player.setAllowFlight(false);
        player.setGameMode(GameMode.SURVIVAL);
        clearPotionEffects(player);
        player.setFireTicks(0);
        player.setFallDistance(0F);
        player.setFoodLevel(20);
        player.setSaturation(5F);
        player.setExhaustion(0F);
        player.setExp(0F);
        player.setLevel(0);
        player.setTotalExperience(0);
        player.setHealth(maxHealth(player));
    }

    private void restoreCombatState(Player player) {
        if (combatState == null) return;
        player.setGameMode(combatState.gameMode());
        player.setAllowFlight(combatState.allowFlight());
        player.setFlying(combatState.allowFlight() && combatState.flying());
        clearPotionEffects(player);
        for (PotionEffect effect : combatState.potionEffects()) {
            player.addPotionEffect(effect);
        }
        player.setFireTicks(combatState.fireTicks());
        player.setFallDistance(0F);
        player.setFoodLevel(combatState.foodLevel());
        player.setSaturation(combatState.saturation());
        player.setExhaustion(combatState.exhaustion());
        player.setExp(combatState.experience());
        player.setLevel(combatState.level());
        player.setTotalExperience(combatState.totalExperience());
        player.setHealth(Math.max(0.5D, Math.min(combatState.health(), maxHealth(player))));
    }

    private static void clearPotionEffects(Player player) {
        for (PotionEffect effect : player.getActivePotionEffects()) {
            player.removePotionEffect(effect.getType());
        }
    }

    private static double maxHealth(Player player) {
        var attribute = player.getAttribute(Attribute.MAX_HEALTH);
        return attribute == null ? 20D : Math.max(1D, attribute.getValue());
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
        return Arrays.stream(source).map(EventPlayerSnapshot::cloneOrNull).toArray(ItemStack[]::new);
    }

    private static ItemStack cloneOrNull(ItemStack item) {
        return item == null || item.getType().isAir() ? null : item.clone();
    }

    private static ItemStack airIfNull(ItemStack item) {
        return item == null ? new ItemStack(Material.AIR) : item;
    }

    /** Restorable flight state; a temporary module grant must be captured as no flight. */
    record FlightState(boolean allowFlight, boolean flying) {
        static final FlightState NONE = new FlightState(false, false);

        FlightState {
            flying = allowFlight && flying;
        }

        static FlightState of(Player player, boolean temporaryGrant) {
            return temporaryGrant ? NONE : new FlightState(player.getAllowFlight(), player.isFlying());
        }
    }

    record CombatState(
            double health,
            int foodLevel,
            float saturation,
            float exhaustion,
            float experience,
            int level,
            int totalExperience,
            GameMode gameMode,
            boolean allowFlight,
            boolean flying,
            int fireTicks,
            List<PotionEffect> potionEffects
    ) {
        CombatState {
            gameMode = gameMode == null ? GameMode.SURVIVAL : gameMode;
            potionEffects = potionEffects == null
                    ? List.of()
                    : List.copyOf(potionEffects);
        }

        CombatState copy() {
            return new CombatState(health, foodLevel, saturation, exhaustion, experience, level,
                    totalExperience, gameMode, allowFlight, flying, fireTicks, potionEffects);
        }
    }
}
