package top.arcmc.amongus.role;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

import java.util.List;

public final class GuardianAngelRole implements Role {
    public static final String ID = "guardian-angel";

    @Override public String id() { return ID; }
    @Override public Faction faction() { return Faction.CREWMATE; }
    @Override public boolean assignedOnDeath() { return true; }

    @Override
    public Component displayName() {
        return Component.text("守护天使", NamedTextColor.AQUA);
    }

    @Override
    public List<Component> description() {
        return List.of(
                Component.text("普通人被击杀或放逐时抽取，不占开局职业名额。", NamedTextColor.GRAY),
                Component.text("旁观时双击 Shift 选人，护盾可抵挡一次击杀。", NamedTextColor.GRAY),
                Component.text("会议清除护盾，通讯故障期间技能失效。", NamedTextColor.GRAY));
    }
}
