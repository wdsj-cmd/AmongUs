package top.arcmc.amongus.role;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

import java.util.List;

public final class LoudmouthRole implements Role {

    @Override
    public String id() {
        return "loudmouth";
    }

    @Override
    public Component displayName() {
        return Component.text("大嗓门", NamedTextColor.GOLD);
    }

    @Override
    public Faction faction() {
        return Faction.CREWMATE;
    }

    @Override
    public List<Component> description() {
        return List.of(Component.text("被击杀时，同局玩家都会听到击杀音效，尸体会发出红色轮廓。", NamedTextColor.GRAY));
    }

    @Override
    public boolean exposesKill() {
        return true;
    }
}
