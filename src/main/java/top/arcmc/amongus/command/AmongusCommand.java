package top.arcmc.amongus.command;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import top.arcmc.amongus.Amongus;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.game.GameManager;
import top.arcmc.amongus.game.GameRoom;
import top.arcmc.amongus.gui.MainMenuGui;
import top.arcmc.amongus.util.Text;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * /amongus 玩家命令。
 */
public final class AmongusCommand implements CommandExecutor, TabCompleter {

    private static final List<String> ROOT = List.of(
            "menu", "leave", "status", "tasks", "help", "votehost", "vote", "reload", "debug"
    );

    private final Amongus plugin;
    private final GameManager games;
    private final MainMenuGui mainMenu;
    private final Messages messages;
    private final DebugCommand debug;

    public AmongusCommand(Amongus plugin, GameManager games, MainMenuGui mainMenu,
                          Messages messages, DebugCommand debug) {
        this.plugin = plugin;
        this.games = games;
        this.mainMenu = mainMenu;
        this.messages = messages;
        this.debug = debug;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0 || args[0].equalsIgnoreCase("menu")) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(messages.chat("command.player-only"));
                return true;
            }
            mainMenu.open(player);
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "leave" -> {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage(messages.chat("command.player-only"));
                    return true;
                }
                boolean removed = games.cancelQueue(player);
                player.sendMessage(removed ? messages.chat("queue.left") : messages.chat("queue.not-in"));
            }
            case "status" -> {
                if (args.length > 1) {
                    GameRoom room = games.room(args[1]);
                    if (room == null) {
                        sender.sendMessage(messages.chat("debug.not-found", "map", args[1]));
                    } else {
                        printRoom(sender, room);
                    }
                } else if (sender instanceof Player player && games.roomOf(player.getUniqueId()) != null) {
                    printRoom(sender, games.roomOf(player.getUniqueId()));
                } else {
                    if (games.rooms().isEmpty()) {
                        sender.sendMessage(messages.chat("game.none"));
                    } else {
                        for (GameRoom room : games.rooms()) {
                            printRoom(sender, room);
                        }
                    }
                }
            }
            case "votehost" -> {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage(messages.chat("command.player-only"));
                    return true;
                }
                if (args.length < 2) {
                    player.sendMessage(messages.chat("host.vote-usage"));
                    return true;
                }
                Player target = Bukkit.getPlayerExact(args[1]);
                if (target == null) {
                    player.sendMessage(messages.chat("debug.player-not-found", "player", args[1]));
                    return true;
                }
                GameRoom room = games.roomOf(player.getUniqueId());
                if (room == null) {
                    player.sendMessage(messages.chat("host.vote-not-queued"));
                    return true;
                }
                room.startHostVote(player, target);
            }
            case "vote" -> {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage(messages.chat("command.player-only"));
                    return true;
                }
                if (args.length < 2) {
                    player.sendMessage(messages.chat("host.vote-usage"));
                    return true;
                }
                GameRoom room = games.roomOf(player.getUniqueId());
                if (room == null) {
                    player.sendMessage(messages.chat("host.vote-not-queued"));
                    return true;
                }
                boolean yes = args[1].equalsIgnoreCase("yes") || args[1].equalsIgnoreCase("y")
                        || args[1].equalsIgnoreCase("同意");
                boolean no = args[1].equalsIgnoreCase("no") || args[1].equalsIgnoreCase("n")
                        || args[1].equalsIgnoreCase("反对");
                if (!yes && !no) {
                    player.sendMessage(messages.chat("host.vote-usage"));
                    return true;
                }
                room.castHostVote(player, yes);
            }
            case "tasks" -> {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage(messages.chat("command.player-only"));
                    return true;
                }
                GameRoom room = games.gameOf(player.getUniqueId());
                if (room == null || room.taskManager() == null) {
                    player.sendMessage(messages.chat("task.list-empty"));
                } else {
                    room.taskManager().sendTaskList(player);
                }
            }
            case "help" -> {
                for (Component line : messages.list("command.help")) {
                    sender.sendMessage(line);
                }
            }
            case "reload" -> reload(sender, args);
            case "debug" -> {
                String[] rest = args.length > 1
                        ? Arrays.copyOfRange(args, 1, args.length)
                        : new String[0];
                return debug.handle(sender, rest);
            }
            default -> sender.sendMessage(messages.chat("command.unknown", "arg", args[0]));
        }
        return true;
    }

    /**
     * /amongus reload [all|config|maps]
     *
     * config 只刷新 config.yml 与消息；all/maps 额外重载地图文件。
     * 有对局进行中时仍会刷新配置与消息，但拒绝重载地图，避免房间引用失效。
     */
    private void reload(CommandSender sender, String[] args) {
        if (!sender.hasPermission("amongus.admin")) {
            sender.sendMessage(messages.chat("command.reload-no-permission"));
            return;
        }
        String mode = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "all";
        if (!mode.equals("all") && !mode.equals("config") && !mode.equals("maps")) {
            sender.sendMessage(messages.chat("command.reload-usage"));
            return;
        }
        // messages 也存放在 config.yml 中，必须先刷新配置，后续提示才能读到新文案。
        plugin.reloadConfigAndMessages();
        if (mode.equals("config")) {
            sender.sendMessage(messages.chat("command.reloaded-config"));
            return;
        }
        int loaded = plugin.reloadMaps();
        if (loaded < 0) {
            sender.sendMessage(messages.chat("command.reload-maps-blocked"));
            return;
        }
        sender.sendMessage(messages.chat("command.reloaded-maps",
                "maps", String.valueOf(loaded),
                "rooms", String.valueOf(games.rooms().size())));
    }

    private void printRoom(CommandSender sender, GameRoom room) {
        Player host = room.hostId() == null ? null : Bukkit.getPlayer(room.hostId());
        sender.sendMessage(messages.chat("debug.status-room",
                "map", Text.plain(room.map().displayName()),
                "state", room.state().name(),
                "queued", String.valueOf(room.onlineQueuedCount()),
                "host", host == null ? "-" : host.getName()));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            List<String> root = new ArrayList<>(ROOT);
            if (!sender.hasPermission("amongus.admin")) {
                root.remove("reload");
            }
            return prefix(root, args[0]);
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("reload")
                && sender.hasPermission("amongus.admin")) {
            return prefix(List.of("all", "config", "maps"), args[1]);
        }
        if (args[0].equalsIgnoreCase("debug")) {
            String[] rest = Arrays.copyOfRange(args, 1, args.length);
            return debug.complete(rest);
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("status")) {
            List<String> ids = new ArrayList<>();
            for (GameRoom room : games.rooms()) {
                ids.add(room.map().id());
            }
            return prefix(ids, args[1]);
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("vote")) {
            return prefix(List.of("yes", "no"), args[1]);
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("votehost") && sender instanceof Player player) {
            GameRoom room = games.roomOf(player.getUniqueId());
            if (room == null) {
                return List.of();
            }
            List<String> names = new ArrayList<>();
            for (java.util.UUID id : room.queuedPlayers()) {
                Player queued = Bukkit.getPlayer(id);
                if (queued != null && queued.isOnline()) {
                    names.add(queued.getName());
                }
            }
            return prefix(names, args[1]);
        }
        return List.of();
    }

    private static List<String> prefix(List<String> source, String value) {
        String lower = value == null ? "" : value.toLowerCase(Locale.ROOT);
        List<String> result = new ArrayList<>();
        for (String candidate : source) {
            if (candidate.toLowerCase(Locale.ROOT).startsWith(lower)) {
                result.add(candidate);
            }
        }
        return result;
    }
}
