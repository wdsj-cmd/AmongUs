package top.arcmc.amongus.task;

import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.entity.Player;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.config.PluginConfig;
import top.arcmc.amongus.game.GameRoom;
import top.arcmc.amongus.game.GameState;
import top.arcmc.amongus.game.PlayerGameState;
import top.arcmc.amongus.role.Faction;
import top.arcmc.amongus.scheduler.SchedulerAdapter;
import top.arcmc.amongus.scheduler.TaskHandle;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 任务方向/距离 ActionBar 指引与可选粒子光柱。
 */
public final class TaskGuide {

    private final GameRoom room;
    private final TaskManager manager;
    private final Messages messages;
    private final PluginConfig config;
    private final SchedulerAdapter scheduler;

    private final Map<UUID, TaskHandle> tasks = new ConcurrentHashMap<>();

    public TaskGuide(GameRoom room, TaskManager manager, Messages messages,
                     PluginConfig config, SchedulerAdapter scheduler) {
        this.room = room;
        this.manager = manager;
        this.messages = messages;
        this.config = config;
        this.scheduler = scheduler;
    }

    public void start() {
        stop();
        for (PlayerGameState state : room.participantStates()) {
            if (state.role().faction() == Faction.IMPOSTOR) {
                continue;
            }
            Player player = state.player();
            if (player == null) {
                continue;
            }
            TaskHandle handle = scheduler.runAtEntityTimer(player,
                    () -> tick(player, state), 10L, 10L);
            if (handle != null) {
                tasks.put(state.playerId(), handle);
            }
        }
    }

    private void tick(Player player, PlayerGameState state) {
        if (!player.isOnline() || room.state() != GameState.PLAYING || room.sabotage().communicationsDown()) {
            return;
        }
        if (state.role().faction() == Faction.IMPOSTOR) {
            return;
        }
        if (state.isDead() && !room.activeSettings().deadTasks()) {
            return;
        }
        List<AssignedTask> assigned = manager.tasksOf(state.playerId());
        if (assigned.isEmpty()) {
            return;
        }

        TaskPoint nearest = null;
        double nearestDistance = Double.MAX_VALUE;
        for (AssignedTask task : assigned) {
            if (task.completed()) {
                continue;
            }
            TaskPoint point = task.currentPoint();
            Location location = point.location();
            if (location.getWorld() == null || !location.getWorld().equals(player.getWorld())) {
                continue;
            }
            double distance = player.getLocation().distance(location);
            if (distance < nearestDistance) {
                nearestDistance = distance;
                nearest = point;
            }
        }
        if (nearest == null) {
            return;
        }

        if (config.actionbarGuideEnabled() && nearestDistance > config.highlightDistance()
                && !room.cameraManager().isWatching(state.playerId())) {
            String arrow = arrowTo(player, nearest.location());
            player.sendActionBar(messages.component("task.guide",
                    "arrow", arrow,
                    "area", nearest.area(),
                    "name", nearest.displayName(),
                    "distance", String.format(Locale.ROOT, "%.1f", nearestDistance)));
        }

        if (config.highlightParticleBeam()
                && (config.highlightMode().equals("PARTICLE") || config.highlightMode().equals("BOTH"))) {
            for (AssignedTask task : assigned) {
                if (task.completed()) {
                    continue;
                }
                Location location = task.currentPoint().location();
                if (location.getWorld() == null || !location.getWorld().equals(player.getWorld())) {
                    continue;
                }
                player.spawnParticle(Particle.END_ROD, location.clone().add(0.0D, 1.0D, 0.0D),
                        2, 0.1D, 0.5D, 0.1D, 0.0D);
            }
        }
    }

    private static String arrowTo(Player player, Location target) {
        double dx = target.getX() - player.getLocation().getX();
        double dz = target.getZ() - player.getLocation().getZ();
        double targetYaw = Math.toDegrees(Math.atan2(-dx, dz));
        double relative = ((targetYaw - player.getLocation().getYaw()) % 360.0D + 540.0D) % 360.0D - 180.0D;
        if (relative >= -22.5D && relative < 22.5D) {
            return "↑";
        }
        if (relative >= 22.5D && relative < 67.5D) {
            return "↗";
        }
        if (relative >= 67.5D && relative < 112.5D) {
            return "→";
        }
        if (relative >= 112.5D && relative < 157.5D) {
            return "↘";
        }
        if (relative >= 157.5D || relative < -157.5D) {
            return "↓";
        }
        if (relative >= -157.5D && relative < -112.5D) {
            return "↙";
        }
        if (relative >= -112.5D && relative < -67.5D) {
            return "←";
        }
        return "↖";
    }

    public void stop() {
        for (TaskHandle handle : new ArrayList<>(tasks.values())) {
            handle.cancel();
        }
        tasks.clear();
    }

    public void onQuit(UUID playerId) {
        TaskHandle handle = tasks.remove(playerId);
        if (handle != null) {
            handle.cancel();
        }
    }

    public void onPlayerRejoin(Player player, PlayerGameState state) {
        TaskHandle old = tasks.remove(state.playerId());
        if (old != null) {
            old.cancel();
        }
        if (state.role().faction() == Faction.IMPOSTOR) {
            return;
        }
        TaskHandle handle = scheduler.runAtEntityTimer(player, () -> tick(player, state), 10L, 10L);
        if (handle != null) {
            tasks.put(state.playerId(), handle);
        }
    }
}
