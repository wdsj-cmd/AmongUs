package top.arcmc.amongus.listener;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.config.PluginConfig;
import top.arcmc.amongus.game.GameManager;

public final class MatchCommandGuard implements Listener {
    private final GameManager games;
    private final PluginConfig config;
    private final Messages messages;

    public MatchCommandGuard(GameManager games, PluginConfig config, Messages messages) {
        this.games = games;
        this.config = config;
        this.messages = messages;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        var player = event.getPlayer();
        if (!games.isInMatch(player.getUniqueId())) {
            return;
        }
        String label = commandLabel(event.getMessage());
        if (!label.isEmpty() && config.matchBlockedCommands().stream()
                .anyMatch(entry -> commandLabel(entry).equalsIgnoreCase(label))) {
            event.setCancelled(true);
            player.sendMessage(messages.chat("match.command-blocked"));
        }
    }

    private static String commandLabel(String input) {
        String label = input.strip().split("\\s+", 2)[0];
        if (label.startsWith("/")) {
            label = label.substring(1);
        }
        return label.substring(label.indexOf(':') + 1);
    }
}
