package top.arcmc.amongus.packet;

import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBossBar;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;

import java.util.EnumSet;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 纯发包 BossBar，用于全服任务进度。
 */
public final class PacketBossBar {

    private final UUID id = UUID.randomUUID();
    // 记录 UUID 对应的连接对象：代理切服/重连后 User 会变化，必须重新发 ADD，
    // 否则客户端收到未知 UUID 的 UPDATE_TITLE 会在 BossHealthOverlay.updateName() 抛 NPE。
    private final Map<UUID, User> viewers = new ConcurrentHashMap<>();
    private final BossBar.Color color;

    public PacketBossBar() {
        this(BossBar.Color.GREEN);
    }

    public PacketBossBar(BossBar.Color color) {
        this.color = color == null ? BossBar.Color.GREEN : color;
    }

    public void show(Player player, Component title, float progress) {
        if (player == null || !player.isConnected()) {
            return;
        }
        User user = PacketSender.userOf(player);
        if (user == null) {
            return;
        }
        float health = Math.max(0.0F, Math.min(1.0F, progress));
        if (viewers.get(player.getUniqueId()) == user) {
            update(player, title, health);
            return;
        }
        WrapperPlayServerBossBar packet = new WrapperPlayServerBossBar(id, WrapperPlayServerBossBar.Action.ADD);
        packet.setTitle(title);
        packet.setHealth(health);
        packet.setColor(color);
        packet.setOverlay(BossBar.Overlay.PROGRESS);
        packet.setFlags(EnumSet.noneOf(BossBar.Flag.class));
        PacketSender.send(player, packet);
        viewers.put(player.getUniqueId(), user);
    }

    public void update(Player player, Component title, float progress) {
        if (player == null || !player.isConnected()) {
            return;
        }
        User user = PacketSender.userOf(player);
        if (user == null || viewers.get(player.getUniqueId()) != user) {
            return;
        }
        float health = Math.max(0.0F, Math.min(1.0F, progress));
        WrapperPlayServerBossBar titlePacket = new WrapperPlayServerBossBar(id, WrapperPlayServerBossBar.Action.UPDATE_TITLE);
        titlePacket.setTitle(title);
        PacketSender.send(player, titlePacket);

        WrapperPlayServerBossBar healthPacket = new WrapperPlayServerBossBar(id, WrapperPlayServerBossBar.Action.UPDATE_HEALTH);
        healthPacket.setHealth(health);
        PacketSender.send(player, healthPacket);
    }

    public void hide(Player player) {
        if (player == null) {
            return;
        }
        if (viewers.remove(player.getUniqueId()) != null) {
            PacketSender.send(player, new WrapperPlayServerBossBar(id, WrapperPlayServerBossBar.Action.REMOVE));
        }
    }

    public void hideAll() {
        for (UUID viewer : java.util.List.copyOf(viewers.keySet())) {
            Player player = org.bukkit.Bukkit.getPlayer(viewer);
            if (player != null) {
                hide(player);
            }
        }
        viewers.clear();
    }

    /**
     * 玩家已离线/不可发包时清掉记录，避免重连后误走 UPDATE 分支。
     */
    public void forget(UUID playerId) {
        if (playerId != null) {
            viewers.remove(playerId);
        }
    }
}
