package top.arcmc.amongus.packet;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import org.bukkit.entity.Player;

import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * PacketEvents 发包小工具。
 */
public final class PacketSender {

    private static final Logger LOGGER = Logger.getLogger("AmongUs");

    private PacketSender() {
    }

    public static User userOf(Player player) {
        try {
            if (player == null || !player.isConnected()) {
                return null;
            }
            return PacketEvents.getAPI().getPlayerManager().getUser(player);
        } catch (RuntimeException exception) {
            return null;
        }
    }

    public static void send(Player player, PacketWrapper<?> packet) {
        send(userOf(player), packet);
    }

    public static void send(User user, PacketWrapper<?> packet) {
        if (user == null || packet == null) {
            return;
        }
        try {
            user.sendPacket(packet);
        } catch (RuntimeException exception) {
            String message = exception.getMessage();
            if (message == null || (!message.contains("closed") && !message.contains("ChannelPipeline"))) {
                LOGGER.log(Level.FINE, "发包失败", exception);
            }
        }
    }
}
