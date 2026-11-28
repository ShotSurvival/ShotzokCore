package com.shotzok.settings;

import org.bukkit.Material;

public record MainMenuButton(String key, String label, String command, Material material, int slot) {
}
