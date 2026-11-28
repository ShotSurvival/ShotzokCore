package com.shotzok.freekeys;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;

/** Retires only exact shipped group wording; custom and removed owner values survive. */
final class FreeKeysConfigMigration {
    private FreeKeysConfigMigration() { }

    static void migrate(YamlConfiguration current, YamlConfiguration defaults) {
        String path = "messages.already-claimed";
        if ("&cYou or one of your linked accounts already claimed Free Keys.".equals(current.get(path))) {
            current.set(path, "&cYou already claimed Free Keys.");
        }
        for (String key : List.copyOf(current.getKeys(true))) {
            if (!key.endsWith(".lore") || !current.isList(key)) continue;
            List<String> lore = new ArrayList<>(current.getStringList(key));
            boolean changed = lore.remove("&7Protected accounts: &f%alt_accounts%");
            for (int i = 0; i < lore.size(); i++) {
                if (lore.get(i).equals("&7Claim and alt protections still apply.")) {
                    lore.set(i, "&7Duplicate-claim protections still apply.");
                    changed = true;
                }
            }
            if (changed) current.set(key, lore);
        }
    }
}
