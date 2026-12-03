package top.arcmc.amongus.role;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

import java.util.List;

/**
 * 伪装者。
 */
public final class ImpostorRole implements Role {

    @Override
    public String id() {
        return "impostor";
    }

    @Override
    public Component displayName() {
        return Component.text("伪装者", NamedTextColor.RED);
    }

    @Override
    public Faction faction() {
        return Faction.IMPOSTOR;
    }

    @Override
    public List<Component> description() {
        return List.of(
                Component.text("击杀所有普通人，或让伪装者人数不少于存活普通人。", NamedTextColor.GRAY),
                Component.text("右键骨头击杀范围内最近的目标。", NamedTextColor.DARK_GRAY)
        );
    }
}
