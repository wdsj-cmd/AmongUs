package top.arcmc.amongus.scheduler;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * Folia 调度实现。
 *
 * - 全局任务：GlobalRegionScheduler
 * - 区域任务：RegionScheduler
 * - 实体任务：EntityScheduler（玩家、实体）
 * - 异步任务：AsyncScheduler（数据库、IO）
 *
 * 注意：Folia 上 Bukkit.getScheduler() 不可用。
 */
final class FoliaScheduler implements SchedulerAdapter {

    private final Plugin plugin;

    FoliaScheduler(Plugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public String name() {
        return "Folia";
    }

    @Override
    public boolean isFolia() {
        return true;
    }

    @Override
    public TaskHandle runGlobal(Runnable task) {
        if (!plugin.isEnabled()) {
            if (Bukkit.isGlobalTickThread()) {
                task.run();
            }
            return wrap(null);
        }
        return wrap(Bukkit.getGlobalRegionScheduler().run(plugin, ignored -> task.run()));
    }

    @Override
    public TaskHandle runGlobalLater(Runnable task, long delayTicks) {
        return wrap(Bukkit.getGlobalRegionScheduler().runDelayed(plugin, ignored -> task.run(), Math.max(1, delayTicks)));
    }

    @Override
    public TaskHandle runGlobalTimer(Runnable task, long initialDelayTicks, long periodTicks) {
        return wrap(Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin, ignored -> task.run(),
                Math.max(1, initialDelayTicks), Math.max(1, periodTicks)));
    }

    @Override
    public TaskHandle runAsync(Runnable task) {
        return wrap(Bukkit.getAsyncScheduler().runNow(plugin, ignored -> task.run()));
    }

    @Override
    public TaskHandle runAsyncLater(Runnable task, long delayTicks) {
        return wrap(Bukkit.getAsyncScheduler().runDelayed(plugin, ignored -> task.run(),
                Math.max(1, delayTicks) * 50L, TimeUnit.MILLISECONDS));
    }

    @Override
    public TaskHandle runAtEntity(Entity entity, Runnable task) {
        if (!plugin.isEnabled()) {
            if (isOwnedByCurrentRegion(entity)) {
                task.run();
            }
            return wrap(null);
        }
        try {
            return wrap(entity.getScheduler().run(plugin, ignored -> task.run(), () -> {
            }));
        } catch (Throwable throwable) {
            logEntityFailure(entity, throwable);
            return wrap(null);
        }
    }

    @Override
    public TaskHandle runAtEntityLater(Entity entity, Runnable task, long delayTicks) {
        try {
            return wrap(entity.getScheduler().runDelayed(plugin, ignored -> task.run(), () -> {
            }, Math.max(1, delayTicks)));
        } catch (Throwable throwable) {
            logEntityFailure(entity, throwable);
            return wrap(null);
        }
    }

    @Override
    public TaskHandle runAtEntityTimer(Entity entity, Runnable task, long initialDelayTicks, long periodTicks) {
        try {
            return wrap(entity.getScheduler().runAtFixedRate(plugin, ignored -> task.run(), () -> {
            }, Math.max(1, initialDelayTicks), Math.max(1, periodTicks)));
        } catch (Throwable throwable) {
            logEntityFailure(entity, throwable);
            return wrap(null);
        }
    }

    @Override
    public TaskHandle runAtRegion(Location location, Runnable task) {
        if (location.getWorld() == null) {
            return runGlobal(task);
        }
        try {
            return wrap(Bukkit.getRegionScheduler().run(plugin, location, ignored -> task.run()));
        } catch (Throwable throwable) {
            plugin.getLogger().log(Level.WARNING, "区域调度失败: " + location, throwable);
            return runGlobal(task);
        }
    }

    @Override
    public void teleportAsync(Player player, Location location, Consumer<Boolean> callback) {
        try {
            player.teleportAsync(location).whenComplete((result, error) -> {
                if (callback != null) {
                    callback.accept(error == null && Boolean.TRUE.equals(result));
                }
            });
        } catch (Throwable throwable) {
            plugin.getLogger().log(Level.WARNING, "传送失败: " + player.getName(), throwable);
            if (callback != null) {
                callback.accept(false);
            }
        }
    }

    @Override
    public boolean isOwnedByCurrentRegion(Entity entity) {
        return Bukkit.isOwnedByCurrentRegion(entity);
    }

    private TaskHandle wrap(ScheduledTask task) {
        if (task == null) {
            return TaskHandle.of(() -> {
            }, () -> true);
        }
        return TaskHandle.of(task::cancel, task::isCancelled);
    }

    private void logEntityFailure(Entity entity, Throwable throwable) {
        plugin.getLogger().log(Level.FINE, "实体调度失败: " + entity.getType(), throwable);
    }
}
