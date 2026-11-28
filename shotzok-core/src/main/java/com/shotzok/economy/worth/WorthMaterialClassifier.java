package com.shotzok.economy.worth;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import org.bukkit.Material;

/** Deterministic multi-category classification for the owner-facing price catalogue. */
final class WorthMaterialClassifier {
    private static final Set<String> TOOL_SUFFIXES = Set.of(
            "_PICKAXE", "_AXE", "_SHOVEL", "_HOE");
    private static final Set<String> COMBAT_SUFFIXES = Set.of(
            "_SWORD", "_HELMET", "_CHESTPLATE", "_LEGGINGS", "_BOOTS");
    private static final Set<String> INGREDIENT_SUFFIXES = Set.of(
            "_INGOT", "_NUGGET", "_DUST", "_SHARD", "_CRYSTAL", "_SCRAP",
            "_HIDE", "_MEMBRANE", "_SHELL", "_ROD", "_EYE", "_DYE");

    private WorthMaterialClassifier() {
    }

    static EnumSet<WorthCategory> categories(Material material) {
        EnumSet<WorthCategory> result = EnumSet.of(WorthCategory.ALL);
        String name = material.name().toUpperCase(Locale.ROOT);
        if (material.isBlock()) {
            result.add(WorthCategory.BLOCKS);
        }
        if (material.isEdible()
                || name.endsWith("_APPLE")
                || name.endsWith("_BERRIES")
                || name.endsWith("_STEW")
                || name.endsWith("_SOUP")
                || name.endsWith("_SLICE")
                || Set.of("APPLE", "BREAD", "CARROT", "POTATO", "BAKED_POTATO",
                "COOKIE", "CAKE", "MELON_SLICE", "DRIED_KELP", "PUMPKIN_PIE",
                "CHORUS_FRUIT", "ROTTEN_FLESH", "SPIDER_EYE", "HONEY_BOTTLE")
                .contains(name)) {
            result.add(WorthCategory.FOOD);
        }
        if (endsWith(name, TOOL_SUFFIXES)
                || Set.of("SHEARS", "BRUSH", "FLINT_AND_STEEL", "FISHING_ROD")
                .contains(name)) {
            result.add(WorthCategory.TOOLS);
        }
        if (endsWith(name, COMBAT_SUFFIXES)
                || name.endsWith("_AXE")
                || name.endsWith("_ARROW")
                || Set.of("BOW", "CROSSBOW", "TRIDENT", "MACE", "SHIELD",
                "TOTEM_OF_UNDYING", "END_CRYSTAL", "ARROW", "SPECTRAL_ARROW")
                .contains(name)) {
            result.add(WorthCategory.COMBAT);
        }
        if (name.equals("GOLDEN_APPLE") || name.equals("ENCHANTED_GOLDEN_APPLE")) {
            result.add(WorthCategory.COMBAT);
        }
        if (name.contains("POTION") || name.equals("TIPPED_ARROW")) {
            result.add(WorthCategory.POTIONS);
        }
        if (Set.of("BOOK", "WRITABLE_BOOK", "WRITTEN_BOOK", "ENCHANTED_BOOK",
                "KNOWLEDGE_BOOK").contains(name)) {
            result.add(WorthCategory.BOOKS);
        }
        if (endsWith(name, INGREDIENT_SUFFIXES)
                || Set.of("STICK", "STRING", "LEATHER", "FEATHER", "BONE",
                "BLAZE_POWDER", "GUNPOWDER", "PAPER", "CLAY_BALL", "SLIME_BALL",
                "MAGMA_CREAM", "NETHER_STAR", "ECHO_SHARD", "PRISMARINE_CRYSTALS",
                "PRISMARINE_SHARD", "RABBIT_FOOT", "FERMENTED_SPIDER_EYE")
                .contains(name)) {
            result.add(WorthCategory.INGREDIENTS);
        }
        if (name.endsWith("_BUCKET") || name.endsWith("_MINECART")
                || name.endsWith("_BOAT") || name.endsWith("_CHEST_BOAT")
                || name.contains("SHULKER_BOX")
                || Set.of("CHEST", "ENDER_CHEST", "HOPPER", "ANVIL", "CRAFTING_TABLE",
                "FURNACE", "BLAST_FURNACE", "SMOKER", "COMPASS", "RECOVERY_COMPASS",
                "CLOCK", "SPYGLASS", "LEAD", "NAME_TAG", "ELYTRA", "FIREWORK_ROCKET")
                .contains(name)) {
            result.add(WorthCategory.UTILITIES);
        }
        return result;
    }

    private static boolean endsWith(String value, Set<String> suffixes) {
        return suffixes.stream().anyMatch(value::endsWith);
    }
}
