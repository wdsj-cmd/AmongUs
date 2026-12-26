package top.arcmc.amongus.command;

import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import top.arcmc.amongus.Amongus;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.config.RoomSettings;
import top.arcmc.amongus.game.GameManager;
import top.arcmc.amongus.game.GameRoom;
import top.arcmc.amongus.role.Role;
import top.arcmc.amongus.util.Text;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * /amongus debug ...
 */
public final class DebugCommand {

    private static final List<String> SUBCOMMANDS = List.of(
            "status", "list", "release", "reload", "forcestart", "forceend",
            "join", "leave", "menu", "players", "setting", "settings", "gui", "playerinfo",
            "kill", "corpse", "visibility", "meeting", "report", "vote",
            "complete", "resettasks", "tasks", "opentask", "entities", "taskclick", "taskinfo",
            "chatinfo", "chatguard", "chanjoin", "chatdead", "chatalive", "deadstand",
            "resetplayer", "role"
    );

    private final Amongus plugin;
    private final GameManager games;
    private final Messages messages;

    public DebugCommand(Amongus plugin, GameManager games, Messages messages) {
        this.plugin = plugin;
        this.games = games;
        this.messages = messages;
    }

    public boolean handle(CommandSender sender, String[] args) {
        if (!sender.hasPermission("amongus.debug")) {
            sender.sendMessage(messages.chat("debug.no-permission"));
            return true;
        }
        if (args.length == 0) {
            sender.sendMessage(messages.chat("debug.usage"));
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "status" -> printStatus(sender);
            case "list" -> printMaps(sender);
            case "release" -> release(sender, args);
            case "reload" -> reload(sender);
            case "forcestart" -> forceStart(sender, args);
            case "forceend" -> forceEnd(sender);
            case "join" -> join(sender, args);
            case "leave" -> leave(sender, args);
            case "menu" -> menu(sender, args);
            case "players" -> players(sender, args);
            case "setting" -> setting(sender, args);
            case "settings" -> settings(sender, args);
            case "gui" -> gui(sender, args);
            case "playerinfo" -> playerInfo(sender, args);
            case "kill" -> kill(sender, args);
            case "corpse" -> corpse(sender, args);
            case "visibility" -> visibility(sender, args);
            case "meeting" -> meeting(sender, args);
            case "report" -> report(sender, args);
            case "vote" -> vote(sender, args);
            case "complete" -> complete(sender, args);
            case "resettasks" -> resetTasks(sender, args);
            case "tasks" -> tasks(sender, args);
            case "opentask" -> openTask(sender, args);
            case "taskclick" -> taskClick(sender, args);
            case "taskinfo" -> taskInfo(sender, args);
            case "chatinfo" -> chatInfo(sender, args);
            case "chatguard" -> chatGuard(sender, args);
            case "chanjoin" -> chanJoin(sender, args);
            case "chatdead" -> chatDeliver(sender, args, true);
            case "chatalive" -> chatDeliver(sender, args, false);
            case "deadstand" -> deadStand(sender, args);
            case "resetplayer" -> resetPlayer(sender, args);
            case "role" -> role(sender, args);
            case "entities" -> sender.sendMessage(messages.chat("debug.entities",
                    "count", String.valueOf(plugin.virtualEntities().count())));
            default -> sender.sendMessage(messages.chat("debug.usage"));
        }
        return true;
    }

    private void printStatus(CommandSender sender) {
        sender.sendMessage(messages.chat("debug.status-header"));
        for (GameRoom room : games.rooms()) {
            Player host = room.hostId() == null ? null : Bukkit.getPlayer(room.hostId());
            sender.sendMessage(messages.chat("debug.status-room",
                    "map", Text.plain(room.map().displayName()),
                    "state", room.state().name(),
                    "queued", String.valueOf(room.onlineQueuedCount()),
                    "host", host == null ? "-" : host.getName()));
        }
        printMaps(sender);
    }

    private void printMaps(CommandSender sender) {
        List<String> ids = new ArrayList<>();
        for (GameRoom room : games.rooms()) {
            ids.add(room.map().id());
        }
        sender.sendMessage(messages.chat("debug.status-maps", "maps", ids.isEmpty() ? "-" : String.join(", ", ids)));
    }

    private void release(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(messages.chat("debug.usage"));
            return;
        }
        GameRoom room = games.room(args[1]);
        if (room == null) {
            sender.sendMessage(messages.chat("debug.not-found", "map", args[1]));
            return;
        }
        room.forceRelease();
        sender.sendMessage(messages.chat("debug.released", "map", room.map().id()));
    }

    private void reload(CommandSender sender) {
        if (games.hasActiveGames()) {
            sender.sendMessage(messages.chat("debug.reload-blocked"));
            return;
        }
        int loaded = plugin.reloadAll();
        if (loaded < 0) {
            sender.sendMessage(messages.chat("debug.reload-blocked"));
            return;
        }
        sender.sendMessage(messages.chat("debug.reloaded",
                "maps", String.valueOf(loaded),
                "rooms", String.valueOf(games.rooms().size())));
    }

    /**
     * 自动化测试用：不经 GUI，直接让某玩家选中地图并排队。
     */
    private void join(CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage(messages.chat("debug.usage"));
            return;
        }
        Player player = Bukkit.getPlayerExact(args[1]);
        if (player == null) {
            sender.sendMessage(messages.chat("debug.player-not-found", "player", args[1]));
            return;
        }
        GameRoom room = games.room(args[2]);
        if (room == null) {
            sender.sendMessage(messages.chat("debug.not-found", "map", args[2]));
            return;
        }
        games.select(player, room.map().id());
        GameRoom.QueueResult result = games.enqueueSelected(player);
        sender.sendMessage(messages.chat("debug.join-result",
                "player", player.getName(),
                "map", room.map().id(),
                "result", result.name()));
    }

    private void leave(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(messages.chat("debug.usage"));
            return;
        }
        Player player = Bukkit.getPlayerExact(args[1]);
        if (player == null) {
            sender.sendMessage(messages.chat("debug.player-not-found", "player", args[1]));
            return;
        }
        boolean removed = games.cancelQueue(player);
        sender.sendMessage(messages.chat("debug.left",
                "player", player.getName(),
                "removed", String.valueOf(removed)));
    }

    private void menu(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(messages.chat("debug.usage"));
            return;
        }
        Player player = Bukkit.getPlayerExact(args[1]);
        if (player == null) {
            sender.sendMessage(messages.chat("debug.player-not-found", "player", args[1]));
            return;
        }
        plugin.mainMenu().open(player);
        sender.sendMessage(messages.chat("debug.menu-opened", "player", player.getName()));
    }

    private void players(CommandSender sender, String[] args) {
        List<GameRoom> targets = new ArrayList<>();
        if (args.length >= 2) {
            GameRoom room = games.room(args[1]);
            if (room == null) {
                sender.sendMessage(messages.chat("debug.not-found", "map", args[1]));
                return;
            }
            targets.add(room);
        } else {
            for (GameRoom room : games.rooms()) {
                if (room.state().isRunning()) {
                    targets.add(room);
                }
            }
        }
        if (targets.isEmpty()) {
            sender.sendMessage(messages.chat("game.none"));
            return;
        }
        for (GameRoom room : targets) {
            sender.sendMessage(messages.chat("debug.players-header",
                    "map", room.map().id(), "state", room.state().name()));
            for (top.arcmc.amongus.game.PlayerGameState state : room.participantStates()) {
                Player player = state.player();
                String name = player == null ? "?" : player.getName();
                String role = Text.plain(state.role().displayName());
                String gamemode = player == null ? "-" : player.getGameMode().name();
                String slot7 = player == null ? "-" : itemName(player.getInventory().getItem(7));
                String slot8 = player == null ? "-" : itemName(player.getInventory().getItem(8));
                sender.sendMessage(messages.chat("debug.player-line",
                        "player", name,
                        "role", role,
                        "dead", String.valueOf(state.isDead()),
                        "offline", String.valueOf(state.isOffline()),
                        "gamemode", gamemode,
                        "spawn", String.format(Locale.ROOT, "%.1f,%.1f,%.1f",
                                state.entrance().x(), state.entrance().y(), state.entrance().z()),
                        "slot7", slot7,
                        "slot8", slot8,
                        "frozen", String.valueOf(plugin.freezeController().isFrozen(state.playerId()))));
            }
        }
    }

    private static String itemName(org.bukkit.inventory.ItemStack item) {
        return item == null ? "empty" : item.getType().name();
    }

    private void setting(CommandSender sender, String[] args) {
        if (args.length < 4) {
            sender.sendMessage(messages.chat("debug.setting-invalid"));
            return;
        }
        Player player = Bukkit.getPlayerExact(args[1]);
        if (player == null) {
            sender.sendMessage(messages.chat("debug.player-not-found", "player", args[1]));
            return;
        }
        GameRoom room = games.roomOf(player.getUniqueId());
        if (room == null || !room.isHost(player.getUniqueId()) || room.state() != top.arcmc.amongus.game.GameState.WAITING) {
            sender.sendMessage(messages.chat("settings.only-host"));
            return;
        }
        RoomSettings current = room.settings();
        RoomSettings updated;
        try {
            updated = switch (args[2].toLowerCase(Locale.ROOT)) {
                case "move-speed" -> current.withMoveSpeed(Double.parseDouble(args[3]));
                case "kill-range" -> current.withKillRange(Double.parseDouble(args[3]));
                case "kill-cooldown" -> current.withKillCooldown(Integer.parseInt(args[3]));
                case "meeting-duration" -> current.withMeetingDuration(Integer.parseInt(args[3]));
                case "meeting-startup-cooldown" -> current.withMeetingStartupCooldown(Integer.parseInt(args[3]));
                case "emergency-meeting-limit" -> current.withEmergencyMeetingLimit(Integer.parseInt(args[3]));
                case "impostor-max" -> current.withImpostorMax(Integer.parseInt(args[3]));
                case "task-common" -> current.withTasks(Integer.parseInt(args[3]), current.taskShort(), current.taskLong());
                case "task-short" -> current.withTasks(current.taskCommon(), Integer.parseInt(args[3]), current.taskLong());
                case "task-long" -> current.withTasks(current.taskCommon(), current.taskShort(), Integer.parseInt(args[3]));
                case "progress-mode" -> current.withProgressMode(top.arcmc.amongus.config.ProgressMode.parse(args[3], current.progressMode()));
                case "dead-tasks" -> current.withDeadTasks(Boolean.parseBoolean(args[3]));
                case "dead-task-auto" -> current.withDeadTaskAuto(Boolean.parseBoolean(args[3]));
                case "task-visual" -> current.withTaskVisual(Boolean.parseBoolean(args[3]));
                default -> null;
            };
        } catch (NumberFormatException exception) {
            updated = null;
        }
        if (updated == null) {
            sender.sendMessage(messages.chat("debug.setting-invalid"));
            return;
        }
        room.setSettings(updated);
        games.preferences().set(player.getUniqueId(), updated);
        sender.sendMessage(messages.chat("debug.setting-ok", "player", player.getName(),
                "settings", updated.toJsonString()));
    }

    private void settings(CommandSender sender, String[] args) {
        List<GameRoom> targets = new ArrayList<>();
        if (args.length >= 2) {
            GameRoom room = games.room(args[1]);
            if (room == null) {
                sender.sendMessage(messages.chat("debug.not-found", "map", args[1]));
                return;
            }
            targets.add(room);
        } else {
            targets.addAll(games.rooms());
        }
        for (GameRoom room : targets) {
            sender.sendMessage(messages.chat("debug.settings-line",
                    "map", room.map().id(),
                    "state", room.state().name(),
                    "settings", room.settings().toJsonString()));
        }
    }

    private void gui(CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage(messages.chat("debug.gui-usage"));
            return;
        }
        Player player = Bukkit.getPlayerExact(args[1]);
        if (player == null) {
            sender.sendMessage(messages.chat("debug.player-not-found", "player", args[1]));
            return;
        }
        String type = args[2].toLowerCase(Locale.ROOT);
        switch (type) {
            case "settings" -> plugin.settingsGui().open(player);
            case "roles" -> plugin.roleSettingsGui().open(player);
            default -> {
                sender.sendMessage(messages.chat("debug.gui-usage"));
                return;
            }
        }
        sender.sendMessage(messages.chat("debug.gui-opened", "player", player.getName(), "type", type));
    }

    private void playerInfo(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(messages.chat("debug.gui-usage"));
            return;
        }
        Player player = Bukkit.getPlayerExact(args[1]);
        if (player == null) {
            sender.sendMessage(messages.chat("debug.player-not-found", "player", args[1]));
            return;
        }
        org.bukkit.attribute.AttributeInstance speed = player.getAttribute(org.bukkit.attribute.Attribute.MOVEMENT_SPEED);
        org.bukkit.Location location = player.getLocation();
        GameRoom room = games.gameOf(player.getUniqueId());
        sender.sendMessage(messages.chat("debug.player-info",
                "player", player.getName(),
                "gamemode", player.getGameMode().name(),
                "world", location.getWorld() == null ? "-" : location.getWorld().getName(),
                "pos", String.format(Locale.ROOT, "%.1f,%.1f,%.1f", location.getX(), location.getY(), location.getZ()),
                "speed", speed == null ? "-" : String.format(Locale.ROOT, "%.3f", speed.getBaseValue()),
                "slot7", itemName(player.getInventory().getItem(7)),
                "slot8", itemName(player.getInventory().getItem(8)),
                "match", room == null ? "-" : room.map().id()));
    }

    /**
     * /amongus debug role <玩家> <职业 ID>
     */
    private void role(CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage(messages.chat("debug.role-usage"));
            return;
        }
        Player player = Bukkit.getPlayerExact(args[1]);
        if (player == null) {
            sender.sendMessage(messages.chat("debug.player-not-found", "player", args[1]));
            return;
        }
        GameRoom room = games.gameOf(player.getUniqueId());
        if (room == null) {
            sender.sendMessage(messages.chat("debug.role-not-in-match", "player", player.getName()));
            return;
        }
        String roleId = args[2].toLowerCase(Locale.ROOT);
        Role role = plugin.roleRegistry().get(roleId);
        if (role == null || role.assignedOnDeath()) {
            sender.sendMessage(messages.chat("debug.role-usage"));
            return;
        }
        if (room.debugSetRole(player, roleId)) {
            sender.sendMessage(messages.chat("debug.role-ok",
                    "player", player.getName(), "role", roleId));
        } else {
            sender.sendMessage(messages.chat("debug.role-not-in-match", "player", player.getName()));
        }
    }

    private void resetPlayer(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(messages.chat("debug.usage"));
            return;
        }
        Player player = Bukkit.getPlayerExact(args[1]);
        if (player == null) {
            sender.sendMessage(messages.chat("debug.player-not-found", "player", args[1]));
            return;
        }
        plugin.playerStateResetter().resetForCommand(player);
        sender.sendMessage(messages.chat("debug.resetplayer.result", "player", player.getName()));
    }

    private void kill(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(messages.chat("debug.usage"));
            return;
        }
        Player player = Bukkit.getPlayerExact(args[1]);
        if (player == null) {
            sender.sendMessage(messages.chat("debug.player-not-found", "player", args[1]));
            return;
        }
        GameRoom room = games.gameOf(player.getUniqueId());
        if (room == null) {
            sender.sendMessage(messages.chat("game.none"));
            return;
        }
        Runnable kill = () -> {
            boolean result = room.tryKill(player);
            var reply = messages.chat("debug.kill-result", "player", player.getName(), "result", String.valueOf(result));
            if (sender instanceof Player recipient) {
                room.send(recipient, reply);
            } else {
                sender.sendMessage(reply);
            }
        };
        if (plugin.scheduler().isOwnedByCurrentRegion(player)) {
            kill.run();
        } else {
            plugin.scheduler().runAtEntity(player, kill);
        }
    }

    private void corpse(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(messages.chat("debug.usage"));
            return;
        }
        GameRoom room = games.room(args[1]);
        if (room == null) {
            sender.sendMessage(messages.chat("debug.not-found", "map", args[1]));
            return;
        }
        sender.sendMessage(messages.chat("debug.corpse-count",
                "map", room.map().id(),
                "count", String.valueOf(plugin.corpses().count(room))));
    }

    private void visibility(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(messages.chat("debug.usage"));
            return;
        }
        Player dead = Bukkit.getPlayerExact(args[1]);
        if (dead == null) {
            sender.sendMessage(messages.chat("debug.player-not-found", "player", args[1]));
            return;
        }
        GameRoom room = games.gameOf(dead.getUniqueId());
        if (room == null) {
            sender.sendMessage(messages.chat("game.none"));
            return;
        }
        for (top.arcmc.amongus.game.PlayerGameState state : room.participantStates()) {
            Player viewer = state.player();
            if (viewer == null) {
                continue;
            }
            sender.sendMessage(messages.chat("debug.visibility-line",
                    "viewer", viewer.getName(),
                    "dead", dead.getName(),
                    "value", String.valueOf(viewer.canSee(dead))));
        }
    }

    private void meeting(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(messages.chat("debug.usage"));
            return;
        }
        Player player = Bukkit.getPlayerExact(args[1]);
        if (player == null) {
            sender.sendMessage(messages.chat("debug.player-not-found", "player", args[1]));
            return;
        }
        GameRoom room = games.gameOf(player.getUniqueId());
        if (room == null) {
            sender.sendMessage(messages.chat("game.none"));
            return;
        }
        room.tryStartMeeting(player);
        sender.sendMessage(messages.chat("debug.meeting-result",
                "player", player.getName(),
                "result", room.state().name()));
    }

    private void report(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(messages.chat("debug.usage"));
            return;
        }
        Player player = Bukkit.getPlayerExact(args[1]);
        if (player == null) {
            sender.sendMessage(messages.chat("debug.player-not-found", "player", args[1]));
            return;
        }
        GameRoom room = games.gameOf(player.getUniqueId());
        if (room == null) {
            sender.sendMessage(messages.chat("game.none"));
            return;
        }
        room.reportCorpse(player);
        sender.sendMessage(messages.chat("debug.meeting-result",
                "player", player.getName(),
                "result", room.state().name()));
    }

    private void vote(CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage(messages.chat("debug.usage"));
            return;
        }
        Player player = Bukkit.getPlayerExact(args[1]);
        if (player == null) {
            sender.sendMessage(messages.chat("debug.player-not-found", "player", args[1]));
            return;
        }
        GameRoom room = games.gameOf(player.getUniqueId());
        if (room == null || !room.meetingManager().isActive()) {
            sender.sendMessage(messages.chat("meeting.not-now"));
            return;
        }
        boolean result;
        if (args[2].equalsIgnoreCase("skip")) {
            result = room.meetingManager().castVote(player, null, true);
        } else {
            Player target = Bukkit.getPlayerExact(args[2]);
            if (target == null) {
                sender.sendMessage(messages.chat("debug.player-not-found", "player", args[2]));
                return;
            }
            result = room.meetingManager().castVote(player, target.getUniqueId(), false);
        }
        sender.sendMessage(messages.chat("debug.vote-result",
                "player", player.getName(),
                "target", args[2],
                "result", String.valueOf(result)));
    }

    private void complete(CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage(messages.chat("debug.usage"));
            return;
        }
        Player player = Bukkit.getPlayerExact(args[1]);
        if (player == null) {
            sender.sendMessage(messages.chat("debug.player-not-found", "player", args[1]));
            return;
        }
        GameRoom room = games.gameOf(player.getUniqueId());
        if (room == null || room.taskManager() == null) {
            sender.sendMessage(messages.chat("game.none"));
            return;
        }
        room.taskManager().debugComplete(player, args[2]);
        sender.sendMessage(messages.chat("debug.task-complete",
                "player", player.getName(), "task", args[2]));
    }

    private void resetTasks(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(messages.chat("debug.usage"));
            return;
        }
        Player player = Bukkit.getPlayerExact(args[1]);
        if (player == null) {
            sender.sendMessage(messages.chat("debug.player-not-found", "player", args[1]));
            return;
        }
        GameRoom room = games.gameOf(player.getUniqueId());
        if (room == null || room.taskManager() == null) {
            sender.sendMessage(messages.chat("game.none"));
            return;
        }
        room.taskManager().debugReset(player);
        sender.sendMessage(messages.chat("debug.task-reset", "player", player.getName()));
    }

    private void tasks(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(messages.chat("debug.usage"));
            return;
        }
        Player player = Bukkit.getPlayerExact(args[1]);
        if (player == null) {
            sender.sendMessage(messages.chat("debug.player-not-found", "player", args[1]));
            return;
        }
        GameRoom room = games.gameOf(player.getUniqueId());
        if (room == null || room.taskManager() == null) {
            sender.sendMessage(messages.chat("game.none"));
            return;
        }
        sender.sendMessage(messages.chat("debug.tasks-header",
                "player", player.getName(),
                "done", String.valueOf(room.taskManager().completedRealTasks()),
                "total", String.valueOf(room.taskManager().totalRealTasks())));
        for (top.arcmc.amongus.task.AssignedTask task : room.taskManager().tasksOf(player.getUniqueId())) {
            org.bukkit.Location location = task.currentPoint().location();
            sender.sendMessage(messages.chat("debug.task-line",
                    "status", task.completed() ? "✔" : "▸",
                    "id", task.currentPoint().id(),
                    "area", task.currentPoint().area(),
                    "name", task.currentPoint().displayName(),
                    "step", task.isLong() ? task.step() + "/" + task.totalSteps() : "1/1",
                    "pos", String.format(Locale.ROOT, "%.1f,%.1f,%.1f",
                            location.getX(), location.getY(), location.getZ()),
                    "fake", String.valueOf(task.fake())));
        }
    }

    private void taskClick(CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage(messages.chat("debug.usage"));
            return;
        }
        Player player = Bukkit.getPlayerExact(args[1]);
        if (player == null) {
            sender.sendMessage(messages.chat("debug.player-not-found", "player", args[1]));
            return;
        }
        int slot;
        try {
            slot = Integer.parseInt(args[2]);
        } catch (NumberFormatException exception) {
            sender.sendMessage(messages.chat("debug.usage"));
            return;
        }
        org.bukkit.inventory.InventoryHolder holder = player.getOpenInventory().getTopInventory().getHolder();
        if (!(holder instanceof top.arcmc.amongus.gui.GuiHolder gui)
                || gui.type() != top.arcmc.amongus.gui.GuiType.TASK
                || !(gui.payload() instanceof top.arcmc.amongus.gui.TaskGuiSession session)) {
            sender.sendMessage(messages.chat("debug.task-click-none", "player", player.getName()));
            return;
        }
        session.gui().handleClick(player, slot, session.context());
        sender.sendMessage(messages.chat("debug.task-click",
                "player", player.getName(), "slot", String.valueOf(slot)));
    }

    private void openTask(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(messages.chat("debug.usage"));
            return;
        }
        Player player = Bukkit.getPlayerExact(args[1]);
        if (player == null) {
            sender.sendMessage(messages.chat("debug.player-not-found", "player", args[1]));
            return;
        }
        GameRoom room = games.gameOf(player.getUniqueId());
        if (room == null || room.taskManager() == null) {
            sender.sendMessage(messages.chat("game.none"));
            return;
        }
        String selector = args.length > 2 ? args[2] : "first";
        boolean opened = false;
        for (top.arcmc.amongus.task.AssignedTask task : room.taskManager().tasksOf(player.getUniqueId())) {
            if (task.completed()) {
                continue;
            }
            if (!selector.equalsIgnoreCase("first")
                    && !task.startPoint().id().equalsIgnoreCase(selector)
                    && !task.currentPoint().id().equalsIgnoreCase(selector)
                    && !task.startPoint().displayName().equalsIgnoreCase(selector)) {
                continue;
            }
            room.taskManager().openTask(player, task);
            opened = true;
            break;
        }
        sender.sendMessage(messages.chat("debug.task-open",
                "player", player.getName(), "result", String.valueOf(opened)));
    }

    private void taskInfo(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(messages.chat("debug.usage"));
            return;
        }
        Player player = Bukkit.getPlayerExact(args[1]);
        if (player == null) {
            sender.sendMessage(messages.chat("debug.player-not-found", "player", args[1]));
            return;
        }
        org.bukkit.inventory.InventoryHolder holder = player.getOpenInventory().getTopInventory().getHolder();
        if (!(holder instanceof top.arcmc.amongus.gui.GuiHolder gui)
                || gui.type() != top.arcmc.amongus.gui.GuiType.TASK
                || !(gui.payload() instanceof top.arcmc.amongus.gui.TaskGuiSession session)) {
            sender.sendMessage(messages.chat("debug.task-click-none", "player", player.getName()));
            return;
        }
        sender.sendMessage(messages.chat("debug.task-info",
                "player", player.getName(),
                "info", session.gui().debugInfo()));
    }

    private void chatInfo(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(messages.chat("debug.usage"));
            return;
        }
        Player player = Bukkit.getPlayerExact(args[1]);
        if (player == null) {
            sender.sendMessage(messages.chat("debug.player-not-found", "player", args[1]));
            return;
        }
        sender.sendMessage(messages.chat("debug.chat-info",
                "player", player.getName(),
                "info", plugin.chatService().debugInfo(player)));
    }

    private void chatGuard(CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage(messages.chat("debug.usage"));
            return;
        }
        Player player = Bukkit.getPlayerExact(args[1]);
        if (player == null) {
            sender.sendMessage(messages.chat("debug.player-not-found", "player", args[1]));
            return;
        }
        String command = String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length));
        boolean blocked = plugin.chatService().onCommand(player, command);
        sender.sendMessage(messages.chat("debug.chat-guard",
                "player", player.getName(), "command", command, "blocked", String.valueOf(blocked)));
    }

    private void chanJoin(CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage(messages.chat("debug.usage"));
            return;
        }
        Player player = Bukkit.getPlayerExact(args[1]);
        if (player == null) {
            sender.sendMessage(messages.chat("debug.player-not-found", "player", args[1]));
            return;
        }
        boolean joined = plugin.chatService().debugTryJoin(player, args[2]);
        sender.sendMessage(messages.chat("debug.chan-join",
                "player", player.getName(), "channel", args[2], "joined", String.valueOf(joined)));
    }

    private void chatDeliver(CommandSender sender, String[] args, boolean dead) {
        if (args.length < 3) {
            sender.sendMessage(messages.chat("debug.usage"));
            return;
        }
        Player player = Bukkit.getPlayerExact(args[1]);
        if (player == null) {
            sender.sendMessage(messages.chat("debug.player-not-found", "player", args[1]));
            return;
        }
        String message = String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length));
        plugin.chatService().debugDeliver(player, message, dead);
        sender.sendMessage(messages.chat("debug.chat-deliver",
                "player", player.getName(), "kind", dead ? "dead" : "alive"));
    }

    private void deadStand(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(messages.chat("debug.usage"));
            return;
        }
        Player player = Bukkit.getPlayerExact(args[1]);
        if (player == null) {
            sender.sendMessage(messages.chat("debug.player-not-found", "player", args[1]));
            return;
        }
        GameRoom room = games.gameOf(player.getUniqueId());
        if (room == null || room.taskManager() == null) {
            sender.sendMessage(messages.chat("game.none"));
            return;
        }
        room.taskManager().debugEnsureDeadTimer(player.getUniqueId());
        sender.sendMessage(messages.chat("debug.dead-timer", "player", player.getName()));
    }

    private void forceStart(CommandSender sender, String[] args) {
        if (args.length >= 2) {
            GameRoom room = games.room(args[1]);
            if (room == null) {
                sender.sendMessage(messages.chat("debug.not-found", "map", args[1]));
                return;
            }
            if (room.forceStart()) {
                sender.sendMessage(messages.chat("debug.force-start", "count", "1"));
            } else {
                sender.sendMessage(messages.chat("debug.force-start-none"));
            }
            return;
        }
        int started = games.forceStartAll();
        if (started == 0) {
            sender.sendMessage(messages.chat("debug.force-start-none"));
        } else {
            sender.sendMessage(messages.chat("debug.force-start", "count", String.valueOf(started)));
        }
    }

    private void forceEnd(CommandSender sender) {
        int count = games.forceEndAll();
        if (count == 0) {
            sender.sendMessage(messages.chat("debug.force-end-none"));
        } else {
            sender.sendMessage(messages.chat("debug.force-end", "count", String.valueOf(count)));
        }
    }

    public List<String> complete(String[] args) {
        if (args.length <= 1) {
            return prefix(SUBCOMMANDS, args.length == 0 ? "" : args[0]);
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if ((sub.equals("release") || sub.equals("forcestart")) && args.length == 2) {
            return prefix(mapIds(), args[1]);
        }
        if ((sub.equals("join") || sub.equals("leave") || sub.equals("menu")
                || sub.equals("resetplayer")) && args.length == 2) {
            List<String> names = new ArrayList<>();
            for (Player player : Bukkit.getOnlinePlayers()) {
                names.add(player.getName());
            }
            return prefix(names, args[1]);
        }
        if (sub.equals("join") && args.length == 3) {
            return prefix(mapIds(), args[2]);
        }
        if (sub.equals("role") && args.length == 2) {
            List<String> names = new ArrayList<>();
            for (Player player : Bukkit.getOnlinePlayers()) {
                names.add(player.getName());
            }
            return prefix(names, args[1]);
        }
        if (sub.equals("role") && args.length == 3) {
            return prefix(plugin.roleRegistry().roles().stream().filter(role -> !role.assignedOnDeath())
                    .map(Role::id).toList(), args[2]);
        }
        return List.of();
    }

    private List<String> mapIds() {
        List<String> ids = new ArrayList<>();
        for (GameRoom room : games.rooms()) {
            ids.add(room.map().id());
        }
        return ids;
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
