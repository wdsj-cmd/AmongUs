package top.arcmc.amongus.role;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

import java.util.List;

/**
 * 普通人。
 */
public final class CrewmateRole implements Role {

    @Override
    public String id() {
        return "crewmate";
    }

    @Override
    public Component displayName() {
        return Component.text("普通人", NamedTextColor.AQUA);
    }

    @Override
    public Faction faction() {
        return Faction.CREWMATE;
    }

    @Override
    public List<Component> description() {
        return List.of(
                Component.text("完成任务，或通过会议放逐所有伪装者。", NamedTextColor.GRAY)
        );
    }
}
