package com.shotzok.keyshop;

import com.shotzok.keyshop.provenance.KeyShopProvenanceService;
import java.util.Arrays;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.inventory.PrepareGrindstoneEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.inventory.PrepareSmithingEvent;
import org.bukkit.inventory.CraftingInventory;
import org.bukkit.inventory.ItemStack;

/**
 * Refuses every vanilla workstation result made from Keyshop gear.
 *
 * <p>Any anvil, grindstone or smithing change to an issued item - a rename, a
 * cleared name, a repair, a book, a disenchant, a netherite upgrade or a trim -
 * changes its template fingerprint. The item then stops verifying, and an item
 * that does not verify is never destroyed <em>or</em> honoured, so the expiry
 * reaper and the block budget both stop acting on it: timed or budgeted gear
 * would become permanent. Refusing the result keeps the signed item intact.
 *
 * <p>The check is a cheap presence test of the provenance tags, not a
 * verification. A forged or already-broken tag is refused too, which costs
 * nothing: such an item is not honoured anywhere anyway. Registered whatever
 * else in Keyshop is up, because tagged items stay in circulation while the
 * shop itself is unavailable.
 *
 * <p>Only the vanilla prepare events are covered. A plugin that opens its own
 * anvil or grindstone without firing them is outside this guard.
 */
public final class KeyShopTamperGuard implements Listener {
    @EventHandler(priority = EventPriority.HIGHEST)
    public void anvil(PrepareAnvilEvent event) {
        if (anyTagged(
                event.getInventory().getFirstItem(),
                event.getInventory().getSecondItem())) {
            event.setResult(null);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void grindstone(PrepareGrindstoneEvent event) {
        if (anyTagged(
                event.getInventory().getUpperItem(),
                event.getInventory().getLowerItem())) {
            event.setResult(null);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void smithing(PrepareSmithingEvent event) {
        if (anyTagged(
                event.getInventory().getInputTemplate(),
                event.getInventory().getInputEquipment(),
                event.getInventory().getInputMineral())) {
            event.setResult(null);
        }
    }

    /**
     * Crafting is only refused when it would transform the gear rather than
     * consume it: the two-tool repair recipe, or any recipe whose result
     * carries the tags forward. Legacy signed commodities (obsidian, TNT)
     * remain ordinary crafting ingredients.
     */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void craft(PrepareItemCraftEvent event) {
        CraftingInventory inventory = event.getInventory();
        ItemStack result = inventory.getResult();
        boolean transforms = event.isRepair()
                || KeyShopProvenanceService.carriesProvenanceTags(result);
        if (transforms && anyTagged(inventory.getMatrix())) {
            inventory.setResult(null);
        }
    }

    static boolean anyTagged(ItemStack... stacks) {
        return stacks != null && Arrays.stream(stacks)
                .anyMatch(KeyShopProvenanceService::carriesProvenanceTags);
    }
}
