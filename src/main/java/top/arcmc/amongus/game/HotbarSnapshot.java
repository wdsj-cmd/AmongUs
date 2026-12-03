package top.arcmc.amongus.game;

import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

/** Preserves a player's hotbar while a temporary set of controls is active. */
public final class HotbarSnapshot {
    private static final int SIZE = 9;

    private final ItemStack[] items = new ItemStack[SIZE];
    private final int heldSlot;

    public HotbarSnapshot(PlayerInventory inventory) {
        heldSlot = inventory.getHeldItemSlot();
        for (int slot = 0; slot < SIZE; slot++) {
            ItemStack item = inventory.getItem(slot);
            items[slot] = item == null ? null : item.clone();
        }
    }

    public static void clearAfter(PlayerInventory inventory, int lastSlot) {
        for (int slot = lastSlot + 1; slot < SIZE; slot++) {
            inventory.setItem(slot, null);
        }
    }

    public void restore(PlayerInventory inventory) {
        for (int slot = 0; slot < SIZE; slot++) {
            inventory.setItem(slot, items[slot]);
        }
        inventory.setHeldItemSlot(heldSlot);
    }
}
