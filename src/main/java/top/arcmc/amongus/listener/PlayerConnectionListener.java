package top.arcmc.amongus.listener;

import com.destroystokyo.paper.event.player.PlayerConnectionCloseEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import top.arcmc.amongus.game.GameManager;
import top.arcmc.amongus.compat.ConnectionAddresses;
import top.arcmc.amongus.game.PlayerStateResetter;
import top.arcmc.amongus.gui.MainMenuGui;
import top.arcmc.amongus.hook.ChatService;
import top.arcmc.amongus.storage.PreferenceCache;

/**
 * 进服/退服处理。
 *
 * - AsyncPlayerPreLoginEvent 在异步线程预加载房主偏好（可短暂等待）；
 * - 进服检查对局重连与残留聊天频道；
 * - 退出时保存偏好、清理聊天状态并处理对局掉线。
 */
public final class PlayerConnectionListener implements Listener {

    private final GameManager games;
    private final MainMenuGui mainMenu;
    private final PreferenceCache preferences;
    private final ChatService chat;
    private final PlayerStateResetter resetter;

    public PlayerConnectionListener(GameManager games, MainMenuGui mainMenu,
                                    PreferenceCache preferences, ChatService chat,
                                    PlayerStateResetter resetter) {
        this.games = games;
        this.mainMenu = mainMenu;
        this.preferences = preferences;
        this.chat = chat;
        this.resetter = resetter;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPreLogin(AsyncPlayerPreLoginEvent event) {
        // 异步线程；等待数据库线程最多 3 秒，不影响区域线程。
        preferences.preloadBlocking(event.getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPreLoginForInventory(AsyncPlayerPreLoginEvent event) {
        if (event.getLoginResult() == AsyncPlayerPreLoginEvent.Result.ALLOWED) {
            var profileId = event.getPlayerProfile().getId();
            var uuid = profileId == null ? event.getUniqueId() : profileId;
            if (ConnectionAddresses.supportsSocketEvents()) {
                resetter.beginConnection(uuid, ConnectionAddresses.preLogin(event));
            } else {
                var connection = event.getConnection();
                resetter.beginLegacyConnection(uuid, connection, connection == null ? null : connection::isConnected);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onConnectionClose(PlayerConnectionCloseEvent event) {
        if (ConnectionAddresses.supportsSocketEvents()) {
            resetter.endConnection(event.getPlayerUniqueId(), ConnectionAddresses.closed(event));
        } else {
            resetter.onLegacyConnectionClose(event.getPlayerUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        preferences.preloadAsync(event.getPlayer().getUniqueId(), null);
        games.onJoin(event.getPlayer());
        chat.onPlayerJoin(event.getPlayer());
        // 进服兜底：优先恢复数据库中未恢复的背包快照，没有才清理残留状态。
        resetter.restorePendingOnJoin(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        preferences.flush(event.getPlayer().getUniqueId());
        chat.onPlayerQuit(event.getPlayer());
        games.handleQuit(event.getPlayer());
        mainMenu.forget(event.getPlayer().getUniqueId());
    }
}
