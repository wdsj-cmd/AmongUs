package top.arcmc.amongus.packet;

import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWorldBorder;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.entity.Player;
import top.arcmc.amongus.map.MapBounds;

/**
 * 个人世界边界（只发给对局内玩家）。
 *
 * 这是纯客户端视觉/警告；真正的越界拦截由 GhostGuard 强制传送。
 */
public final class PlayerWorldBorder {

    private PlayerWorldBorder() {
    }

    public static void show(Player player, MapBounds bounds, int warningBlocks) {
        if (player == null || bounds == null) {
            return;
        }
        double size = Math.max(bounds.width(), bounds.depth()) + 1.0D;
        PacketSender.send(player, new WrapperPlayServerWorldBorder(
                bounds.centerX(),
                bounds.centerZ(),
                size,
                size,
                0L,
                29_999_984,
                0,
                Math.max(0, warningBlocks)
        ));
    }

    public static void reset(Player player) {
        if (player == null) {
            return;
        }
        World world = player.getWorld();
        if (world == null) {
            return;
        }
        WorldBorder border = world.getWorldBorder();
        PacketSender.send(player, new WrapperPlayServerWorldBorder(
                border.getCenter().getX(),
                border.getCenter().getZ(),
                border.getSize(),
                border.getSize(),
                0L,
                29_999_984,
                0,
                (int) border.getWarningDistance()
        ));
    }
}
