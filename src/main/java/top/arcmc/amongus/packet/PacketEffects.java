package top.arcmc.amongus.packet;

import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.potion.PotionType;
import com.github.retrooper.packetevents.protocol.potion.PotionTypes;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerRemoveEntityEffect;
import org.bukkit.entity.Player;

/**
 * 只发给玩家本人的药水效果（不写入真实药水状态）。
 *
 * 用于开局的失明/黑暗过场；结束时 RemoveEntityEffect 清理。
 */
public final class PacketEffects {

    private PacketEffects() {
    }

    public static void blindness(Player player, int durationTicks) {
        send(player, PotionTypes.BLINDNESS, durationTicks);
    }

    public static void darkness(Player player, int durationTicks) {
        send(player, PotionTypes.DARKNESS, durationTicks);
    }

    public static void clear(Player player) {
        if (player == null) {
            return;
        }
        // 开局为了跨 respawn 稳定，额外写入了真实药水状态；这里一并移除。
        player.removePotionEffect(org.bukkit.potion.PotionEffectType.BLINDNESS);
        player.removePotionEffect(org.bukkit.potion.PotionEffectType.DARKNESS);
        User user = PacketSender.userOf(player);
        if (user == null) {
            return;
        }
        PacketSender.send(user, new WrapperPlayServerRemoveEntityEffect(player.getEntityId(), PotionTypes.BLINDNESS));
        PacketSender.send(user, new WrapperPlayServerRemoveEntityEffect(player.getEntityId(), PotionTypes.DARKNESS));
    }

    private static void send(Player player, PotionType type, int durationTicks) {
        User user = PacketSender.userOf(player);
        if (user == null) {
            return;
        }
        PacketSender.send(user, new WrapperPlayServerEntityEffect(
                player.getEntityId(),
                type,
                0,
                Math.max(1, durationTicks),
                (byte) 0
        ));
    }
}
