package top.arcmc.amongus.game;

import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import top.arcmc.amongus.config.PluginConfig;
import top.arcmc.amongus.map.AmongusMap;
import top.arcmc.amongus.scheduler.SchedulerAdapter;
import top.arcmc.amongus.scheduler.TaskHandle;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Sends out-of-bounds participants back to their assigned entrance. */
public final class GhostGuard {
    private final SchedulerAdapter scheduler;
    private final PluginConfig config;
    private final AmongusMap map;
    private final Map<UUID, PlayerGameState> returning = new ConcurrentHashMap<>();
    private TaskHandle checkTask;

    public GhostGuard(JavaPlugin plugin, SchedulerAdapter scheduler, PluginConfig config, AmongusMap map) {
        this.scheduler = scheduler;
        this.config = config;
        this.map = map;
    }

    public void start(GameRoom room) {
        stop();
        int interval = config.ghostIntervalTicks();
        checkTask = scheduler.runGlobalTimer(() -> {
            for (PlayerGameState state : room.participantStates()) {
                Player player = state.player();
                if (player != null) {
                    scheduler.runAtEntity(player, () -> keepInside(room, player, state, player.getLocation()));
                }
            }
        }, interval, interval);
    }

    public boolean keepInside(GameRoom room, Player player, PlayerGameState state, Location target) {
        if (state == null || target == null || !canReturn(room, player, state)
                || (state.isDead() ? !config.ghostProtectDead() : !config.ghostProtectAlive())) {
            return false;
        }
        var world = map.world();
        if (world == null || target.getWorld() == world && map.region().contains(target)) {
            return false;
        }
        UUID playerId = state.playerId();
        if (returning.putIfAbsent(playerId, state) == null) {
            // Let the movement event finish before beginning the teleport.
            var task = scheduler.runAtEntityLater(player, () -> {
                if (!canReturn(room, player, state)) {
                    returning.remove(playerId, state);
                    return;
                }
                scheduler.teleportAsync(player, state.entrance().toLocation(world),
                        ignored -> returning.remove(playerId, state));
            }, 1L);
            if (task == null || task.isCancelled()) {
                returning.remove(playerId, state);
            }
        }
        return true;
    }

    private boolean canReturn(GameRoom room, Player player, PlayerGameState state) {
        GameState phase = room.state();
        return (phase == GameState.PLAYING || phase == GameState.MEETING)
                && !room.cameraManager().isWatching(state.playerId())
                && player.isOnline() && !state.isOffline() && room.participant(state.playerId()) == state;
    }

    public void onQuit(UUID playerId) {
        returning.remove(playerId);
    }

    public void stop() {
        if (checkTask != null) {
            checkTask.cancel();
            checkTask = null;
        }
        returning.clear();
    }
}
