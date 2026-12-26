package top.arcmc.amongus.role;

import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import top.arcmc.amongus.game.GameRoom;
import top.arcmc.amongus.game.PlayerGameState;

import java.util.List;

/**
 * 职业接口。
 *
 * 新增职业：实现本接口并在 RoleRegistry 注册即可。
 * 主动与被动技能的触发入口统一使用 {@link GameRoom#roleWithActiveAbilities(PlayerGameState)}，
 * 普通人阵营的职业技能在通讯故障期间暂停。
 */
public interface Role {

    String id();

    Component displayName();

    Faction faction();

    List<Component> description();

    default boolean assignedOnDeath() {
        return false;
    }

    default boolean exposesKill() {
        return false;
    }

    default void onAssign(RoleContext context) {
    }

    default void onGameStart(RoleContext context) {
    }

    default void onKill(RoleContext context, Player target) {
    }

    default void onMeetingStart(RoleContext context) {
    }

    default void onMeetingEnd(RoleContext context) {
    }

    default void onDeath(RoleContext context) {
    }
}
