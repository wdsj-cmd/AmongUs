package top.arcmc.amongus.listener;

import io.papermc.paper.event.player.AsyncChatEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import top.arcmc.amongus.hook.ChatService;

/**
 * 聊天入口。LOWEST 优先级早于 TrChat（HIGHEST）和 misidechat（MONITOR）。
 *
 * 死者消息在这一层被取消并自行投递，因此不会触发 TrChat 气泡。
 */
public final class ChatListener implements Listener {

    private final ChatService chat;

    public ChatListener(ChatService chat) {
        this.chat = chat;
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onChat(AsyncChatEvent event) {
        if (chat.onChat(event)) {
            event.setCancelled(true);
        }
    }
}
