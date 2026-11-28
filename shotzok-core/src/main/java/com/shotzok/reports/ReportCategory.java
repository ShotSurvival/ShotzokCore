package com.shotzok.reports;

import java.util.List;
import org.bukkit.Material;

record ReportCategory(String id, String name, Material material, int slot, List<String> lore) {
}
