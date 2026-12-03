package top.arcmc.amongus.hook;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.config.PluginConfig;
import top.arcmc.amongus.game.GameManager;
import top.arcmc.amongus.game.GameRoom;
import top.arcmc.amongus.game.GameState;
import top.arcmc.amongus.game.PlayerGameState;
import top.arcmc.amongus.scheduler.SchedulerAdapter;
import top.arcmc.amongus.util.Text;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * 不依赖 TrChat 的聊天路由。
 *
 * - 死者：取消原消息，逐个发送给同局死者；
 * - 活人：取消原消息，逐个发送给同局活人。
 */
public class PlainChatService implements ChatService {

    private static final Set<String> PRIVATE_COMMANDS = Set.of(
            "msg", "message", "tell", "talk", "m", "whisper", "w", "reply", "r"
    );

    protected final org.bukkit.plugin.java.JavaPlugin plugin;
    protected final PluginConfig config;
    protected final Messages messages;
    protected final GameManager games;
    protected final SchedulerAdapter scheduler;

    public PlainChatService(org.bukkit.plugin.java.JavaPlugin plugin, PluginConfig config,
                            Messages messages, GameManager games, SchedulerAdapter scheduler) {
        this.plugin = plugin;
        this.config = config;
        this.messages = messages;
        this.games = games;
        this.scheduler = scheduler;
    }

    @Override
    public String mode() {
        return "PLAIN";
    }

    @Override
    public boolean onChat(AsyncChatEvent event) {
        Player player = event.getPlayer();
        GameRoom room = games.gameOf(player.getUniqueId());
        if (room == null) {
            return false;
        }
        PlayerGameState state = room.participant(player.getUniqueId());
        if (state == null) {
            return false;
        }
        String plain = PlainTextComponentSerializer.plainText().serialize(event.message());

        if (state.isDead()) {
            event.setCancelled(true);
            deliverDead(room, player, plain);
            return true;
        }
        if (config.aliveOnlyInMeeting() && room.state() != GameState.MEETING) {
            event.setCancelled(true);
            player.sendActionBar(messages.chat("chat.alive-meeting-only"));
            return true;
        }
        event.setCancelled(true);
        deliverAlive(room, player, plain);
        return true;
    }

    protected void deliverDead(GameRoom room, Player sender, String plain) {
        Component message = Text.parse(messages.text("chat.dead-format", "player", sender.getName()))
                .append(Component.text(plain, NamedTextColor.GRAY));
        List<String> recipients = new java.util.ArrayList<>();
        for (PlayerGameState state : room.participantStates()) {
            if (!state.isDead() || state.isOffline()) {
                continue;
            }
            Player player = state.player();
            if (player != null) {
                player.sendMessage(message);
                recipients.add(player.getName());
            }
        }
        plugin.getLogger().info("[Chat] 死者消息 sender=" + sender.getName() + " recipients=" + recipients);
    }

    protected void deliverAlive(GameRoom room, Player sender, String plain) {
        Component message = Text.parse(messages.text("chat.alive-format", "player", sender.getName()))
                .append(Component.text(plain, NamedTextColor.WHITE));
        List<String> recipients = new java.util.ArrayList<>();
        for (PlayerGameState state : room.participantStates()) {
            if (!canReceiveAliveChat(room, state.playerId(), true)) {
                continue;
            }
            Player player = state.player();
            if (player != null) {
                player.sendMessage(message);
                recipients.add(player.getName());
            }
        }
        plugin.getLogger().info("[Chat] 活人消息 sender=" + sender.getName() + " recipients=" + recipients);
    }

    protected boolean canReceiveAliveChat(GameRoom room, UUID playerId, boolean sameRoomOnly) {
        PlayerGameState target = room.participant(playerId);
        if (target == null && !sameRoomOnly) {
            GameRoom targetRoom = games.gameOf(playerId);
            target = targetRoom == null ? null : targetRoom.participant(playerId);
            if (target == null) {
                return true;
            }
        }
        return target != null && !target.isDead() && !target.isOffline();
    }

    @Override
    public String debugInfo(Player player) {
        GameRoom room = games.gameOf(player.getUniqueId());
        if (room == null) {
            return "mode=" + mode() + " inGame=false";
        }
        PlayerGameState state = room.participant(player.getUniqueId());
        return "mode=" + mode()
                + " map=" + room.map().id()
                + " state=" + room.state().name()
                + " dead=" + (state != null && state.isDead())
                + " offline=" + (state != null && state.isOffline());
    }

    @Override
    public void debugDeliver(Player player, String message, boolean dead) {
        GameRoom room = games.gameOf(player.getUniqueId());
        if (room == null) {
            return;
        }
        if (dead) {
            deliverDead(room, player, message);
        } else {
            deliverAlive(room, player, message);
        }
    }

    @Override
    public boolean onCommand(Player player, String rawMessage) {
        GameRoom room = games.gameOf(player.getUniqueId());
        if (room == null) {
            return false;
        }
        PlayerGameState state = room.participant(player.getUniqueId());
        if (state == null) {
            return false;
        }
        String command = commandName(rawMessage);
        if (command.equals("amongus") || command.equals("au") || command.equals("amg")) {
            return false;
        }

        List<String> channelCommands = config.blockedChannelCommands();
        if (containsIgnoreCase(channelCommands, command)) {
            player.sendMessage(messages.chat("chat.command-blocked"));
            return true;
        }

        if (state.isDead() && containsIgnoreCase(config.deadBlockedCommands(), command)) {
            if (config.allowDeadToDeadPrivate()
                    && PRIVATE_COMMANDS.contains(command)
                    && supportsDeadPrivate()
                    && deadPrivateTargetAllowed(room, rawMessage)) {
                return false;
            }
            player.sendMessage(messages.chat("chat.dead-command-blocked"));
            return true;
        }
        return false;
    }

    private boolean deadPrivateTargetAllowed(GameRoom room, String rawMessage) {
        String message = rawMessage.startsWith("/") ? rawMessage.substring(1) : rawMessage;
        String[] parts = message.trim().split("\\s+");
        if (parts.length < 2) {
            return false;
        }
        String command = parts[0].toLowerCase(Locale.ROOT);
        if (command.equals("r") || command.equals("reply")) {
            return false;
        }
        Player target = org.bukkit.Bukkit.getPlayerExact(parts[1]);
        if (target == null) {
            return false;
        }
        GameRoom targetRoom = games.gameOf(target.getUniqueId());
        if (targetRoom != room) {
            return false;
        }
        PlayerGameState targetState = room.participant(target.getUniqueId());
        return targetState != null && targetState.isDead();
    }

    /**
     * Plain 模式无法安全路由私聊，因此不允许死者发私聊。
     */
    protected boolean supportsDeadPrivate() {
        return false;
    }

    protected static String commandName(String rawMessage) {
        String message = rawMessage.startsWith("/") ? rawMessage.substring(1) : rawMessage;
        int space = message.indexOf(' ');
        String name = space >= 0 ? message.substring(0, space) : message;
        int colon = name.indexOf(':');
        if (colon >= 0) {
            name = name.substring(colon + 1);
        }
        return name.toLowerCase(Locale.ROOT);
    }

    protected static boolean containsIgnoreCase(List<String> list, String value) {
        for (String entry : list) {
            if (entry != null && entry.equalsIgnoreCase(value)) {
                return true;
            }
        }
        return false;
    }

    protected static boolean isPrivateCommand(String command) {
        return PRIVATE_COMMANDS.contains(command);
    }
}
