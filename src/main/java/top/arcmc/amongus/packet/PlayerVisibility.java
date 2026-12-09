package top.arcmc.amongus.packet;

import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import top.arcmc.amongus.scheduler.SchedulerAdapter;

import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.function.Consumer;

/**
 * 死者对活人的可见性。
 *
 * 以旁观模式为底层，再对每个存活查看者调用 hidePlayer（官方发包 API），
 * 并额外发送 DestroyEntities，避免刚死亡瞬间仍被看到。
 */
public final class PlayerVisibility {

    private final JavaPlugin plugin;
    private final SchedulerAdapter scheduler;

    public PlayerVisibility(JavaPlugin plugin, SchedulerAdapter scheduler) {
        this.plugin = plugin;
        this.scheduler = scheduler;
    }

    public void hideFrom(Player hidden, Collection<Player> viewers) {
        hideFrom(hidden, viewers, viewer -> {});
    }

    public void hideFrom(Player hidden, Collection<Player> viewers, Consumer<Player> beforeHide) {
        if (hidden == null) {
            return;
        }
        for (Player viewer : viewers) {
            if (viewer == null || viewer.equals(hidden)) {
                continue;
            }
            scheduler.runAtEntity(viewer, () -> {
                if (viewer.isOnline() && hidden.isOnline()) {
                    try {
                        beforeHide.accept(viewer);
                    } finally {
                        viewer.hidePlayer(plugin, hidden);
                        PacketSender.send(viewer, new WrapperPlayServerDestroyEntities(hidden.getEntityId()));
                        // hidePlayer 会把玩家从 tab 列表移除，补发列表项以免暴露死亡或进入管道。
                        sendTabEntry(viewer, hidden);
                        scheduler.runAtEntityLater(viewer, () -> {
                            if (viewer.isOnline() && hidden.isOnline()) {
                                sendTabEntry(viewer, hidden);
                            }
                        }, 5L);
                    }
                }
            });
        }
    }

    /**
     * 仅把玩家重新加入查看者的 tab 列表（ADD_PLAYER + UPDATE_LISTED），不恢复实体可见性。
     */
    private void sendTabEntry(Player viewer, Player hidden) {
        User viewerUser = PacketSender.userOf(viewer);
        User hiddenUser = PacketSender.userOf(hidden);
        if (viewerUser == null || hiddenUser == null) {
            return;
        }
        UserProfile profile = hiddenUser.getProfile();
        if (profile == null) {
            return;
        }
        Component listName = hidden.playerListName();
        if (listName == null) {
            listName = Component.text(hidden.getName());
        }
        GameMode gameMode = hidden.getGameMode() == org.bukkit.GameMode.SPECTATOR
                ? GameMode.SPECTATOR : GameMode.SURVIVAL;
        WrapperPlayServerPlayerInfoUpdate.PlayerInfo info =
                new WrapperPlayServerPlayerInfoUpdate.PlayerInfo(
                        profile, true, 0, gameMode, listName, null);
        PacketSender.send(viewerUser, new WrapperPlayServerPlayerInfoUpdate(
                EnumSet.of(WrapperPlayServerPlayerInfoUpdate.Action.ADD_PLAYER,
                        WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_DISPLAY_NAME,
                        WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LISTED),
                List.of(info)));
    }

    public void show(Player dead, Collection<Player> viewers) {
        if (dead == null) {
            return;
        }
        for (Player viewer : viewers) {
            if (viewer == null || viewer.equals(dead)) {
                continue;
            }
            scheduler.runAtEntity(viewer, () -> {
                if (viewer.isOnline() && dead.isOnline()) {
                    viewer.showPlayer(plugin, dead);
                }
            });
        }
    }

    public void showToAllOnline(Player player) {
        if (player == null) {
            return;
        }
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            if (viewer.equals(player)) {
                continue;
            }
            scheduler.runAtEntity(viewer, () -> {
                if (viewer.isOnline() && player.isOnline()) {
                    viewer.showPlayer(plugin, player);
                }
            });
        }
    }
}
