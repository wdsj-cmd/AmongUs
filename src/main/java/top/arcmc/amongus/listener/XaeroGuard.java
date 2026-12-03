package top.arcmc.amongus.listener;

import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSystemChatMessage;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import top.arcmc.amongus.config.PluginConfig;
import top.arcmc.amongus.packet.PacketSender;
import top.arcmc.amongus.scheduler.SchedulerAdapter;

/**
 * 服务端强制 Xaero 小地图进入公平模式。
 *
 * Xaero 会解析隐藏颜色的系统聊天消息作为客户端规则：
 * - FAIR_PLAY：关闭实体雷达/洞穴模式（小地图上看不到玩家实体）；
 * - FULL_DISABLE：完全隐藏小地图；
 * - OFF：不限制。
 *
 * 只对遵守该协议的 Xaero 客户端有效，其他小地图模组不受影响。
 */
public final class XaeroGuard implements Listener {

    private static final String FAIR_PLAY = "§f§a§i§r§x§a§e§r§o";
    private static final String FULL_DISABLE = "§n§o§m§i§n§i§m§a§p";

    private final PluginConfig config;
    private final SchedulerAdapter scheduler;

    public XaeroGuard(PluginConfig config, SchedulerAdapter scheduler) {
        this.config = config;
        this.scheduler = scheduler;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        String mode = config.xaeroMode();
        String payload = switch (mode) {
            case "FAIR_PLAY" -> FAIR_PLAY;
            case "FULL_DISABLE" -> FULL_DISABLE;
            default -> null;
        };
        if (payload == null) {
            return;
        }
        Player player = event.getPlayer();
        // 等客户端 Xaero 完成初始化后再发送。
        scheduler.runAtEntityLater(player, () -> send(player, payload), 10L);
    }

    private void send(Player player, String payload) {
        if (player == null || !player.isOnline()) {
            return;
        }
        User user = PacketSender.userOf(player);
        if (user == null) {
            return;
        }
        user.sendPacketSilently(new WrapperPlayServerSystemChatMessage(false, Component.text(payload)));
    }
}
