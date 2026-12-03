package top.arcmc.amongus.gui;

import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import top.arcmc.amongus.util.Text;

import java.util.List;

/**
 * 菜单物品构造器。
 */
public final class ItemBuilder {

    private final ItemStack item;
    private final ItemMeta meta;

    private ItemBuilder(Material material) {
        this.item = new ItemStack(material);
        this.meta = item.getItemMeta();
    }

    public static ItemBuilder of(Material material) {
        return new ItemBuilder(material);
    }

    public ItemBuilder name(Component name) {
        if (meta != null) {
            meta.displayName(Text.upright(name));
        }
        return this;
    }

    public ItemBuilder lore(List<Component> lore) {
        if (meta != null) {
            meta.lore(Text.uprightLines(lore));
        }
        return this;
    }

    public ItemBuilder amount(int amount) {
        item.setAmount(Math.max(1, Math.min(amount, 99)));
        return this;
    }

    public ItemBuilder maxStackSize(int size) {
        if (meta != null) {
            try {
                meta.setMaxStackSize(size);
            } catch (RuntimeException ignored) {
                // 旧版本/特殊物品不支持时忽略
            }
        }
        return this;
    }

    public ItemBuilder glow(boolean glow) {
        if (meta != null && glow) {
            meta.addEnchant(Enchantment.LUCK_OF_THE_SEA, 1, true);
        }
        return this;
    }

    public ItemBuilder hideAll() {
        if (meta != null) {
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ENCHANTS, ItemFlag.HIDE_ADDITIONAL_TOOLTIP);
        }
        return this;
    }

    public ItemStack build() {
        if (meta != null) {
            item.setItemMeta(meta);
        }
        return item;
    }
}
