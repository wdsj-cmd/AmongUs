package top.arcmc.amongus.role;

import org.bukkit.entity.Player;
import top.arcmc.amongus.Amongus;
import top.arcmc.amongus.game.GameRoom;
import top.arcmc.amongus.game.PlayerGameState;

/**
 * 职业生命周期上下文。
 */
public record RoleContext(Amongus plugin, GameRoom room, Player player, PlayerGameState state) {
}
