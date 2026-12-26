package top.arcmc.amongus.gui;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import top.arcmc.amongus.util.Text;

import java.util.BitSet;

/**
 * 所有插件 GUI 统一的 Holder。
 *
 * 通过 topInventory().getHolder() 识别，避免误处理其他插件的箱子。
 */
public final class GuiHolder implements InventoryHolder {

    private final GuiType type;
    private final Object payload;
    private final BitSet buttons = new BitSet();
    private Inventory inventory;

    public GuiHolder(GuiType type) {
        this(type, null);
    }

    public GuiHolder(GuiType type, Object payload) {
        this.type = type;
        this.payload = payload;
    }

    public GuiType type() {
        return type;
    }

    public Object payload() {
        return payload;
    }

    public void inventory(Inventory inventory) {
        this.inventory = inventory;
    }

    public Inventory createInventory(int size, Component title) {
        inventory = Bukkit.createInventory(this, size, Text.upright(title));
        return inventory;
    }

    /** Marks the control for click feedback. Decorative items use Inventory.setItem. */
    public static void putButton(Inventory inventory, int slot, ItemStack item) {
        inventory.setItem(slot, item);
        if (inventory.getHolder() instanceof GuiHolder holder) {
            holder.buttons.set(slot);
        }
    }

    void clearButtons() {
        buttons.clear();
    }

    public boolean hasButton(int slot) {
        return slot >= 0 && buttons.get(slot);
    }

    void copyButtonsFrom(GuiHolder source) {
        buttons.clear();
        buttons.or(source.buttons);
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}
