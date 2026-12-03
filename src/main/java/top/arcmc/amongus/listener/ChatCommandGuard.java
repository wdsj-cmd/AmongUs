package top.arcmc.amongus.listener;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import top.arcmc.amongus.hook.ChatService;

/**
 * 对局内频道切换 / 死者命令拦截。
 */
public final class ChatCommandGuard implements Listener {

    private final ChatService chat;

    public ChatCommandGuard(ChatService chat) {
        this.chat = chat;
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        if (chat.onCommand(event.getPlayer(), event.getMessage())) {
            event.setCancelled(true);
        }
    }
}
