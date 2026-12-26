package top.arcmc.amongus.role;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

import java.util.List;

public final class ShapeshifterRole implements Role {
    public static final String ID = "shapeshifter";

    @Override public String id() { return ID; }
    @Override public Faction faction() { return Faction.IMPOSTOR; }
    @Override public Component displayName() { return Component.text("变形者", NamedTextColor.RED); }

    @Override
    public List<Component> description() {
        return List.of(
                Component.text("右键回响碎片，选择一名存活玩家复制外观。", NamedTextColor.GRAY),
                Component.text("再次右键取消读条或提前解除变形，开会时自动还原。", NamedTextColor.GRAY));
    }
}
