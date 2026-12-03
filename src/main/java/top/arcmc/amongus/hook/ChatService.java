package top.arcmc.amongus.hook;

import io.papermc.paper.event.player.AsyncChatEvent;
import org.bukkit.entity.Player;
import top.arcmc.amongus.game.GameRoom;
import top.arcmc.amongus.game.PlayerGameState;

/**
 * 聊天服务抽象。
 *
 * TrChat 可用时由 TrChatHook 实现；否则 PlainChatService。
 * 死者消息始终由本插件自行投递（不经过 TrChat），这是防泄露的权威层。
 */
public interface ChatService {

    String mode();

    default void enable() {
    }

    default void disable() {
    }

    /**
     * @return true 表示本服务已处理（通常会取消事件）
     */
    default boolean onChat(AsyncChatEvent event) {
        return false;
    }

    /**
     * @return true 表示命令被拦截
     */
    default boolean onCommand(Player player, String rawMessage) {
        return false;
    }

    default void onPlayerJoin(Player player) {
    }

    default void onPlayerQuit(Player player) {
    }

    default void onGameStart(GameRoom room) {
    }

    default void onGameEnd(GameRoom room) {
    }

    default void onPlayerDeath(PlayerGameState state) {
    }

    default void onPlayerEject(PlayerGameState state) {
        onPlayerDeath(state);
    }

    default void onMeetingStart(GameRoom room) {
    }

    default void onMeetingEnd(GameRoom room) {
    }

    default void onPlayerReconnect(Player player, GameRoom room, PlayerGameState state) {
    }

    default String debugInfo(Player player) {
        return "mode=" + mode();
    }

    default void debugDeliver(Player player, String message, boolean dead) {
    }

    default boolean debugTryJoin(Player player, String channel) {
        return false;
    }
}
