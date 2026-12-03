package top.arcmc.amongus.scheduler;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.function.Consumer;

/**
 * Paper 调度实现。
 *
 * Paper 没有区域线程，所有实体/区域任务都回到主线程；
 * 异步任务仍使用异步调度器。
 */
final class PaperScheduler implements SchedulerAdapter {

    private final Plugin plugin;

    PaperScheduler(Plugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public String name() {
        return "Paper";
    }

    @Override
    public boolean isFolia() {
        return false;
    }

    @Override
    public TaskHandle runGlobal(Runnable task) {
        if (!plugin.isEnabled()) {
            // onDisable already owns the Paper thread, and Bukkit rejects new tasks here.
            if (Bukkit.isPrimaryThread()) {
                task.run();
            }
            return wrap(null);
        }
        return wrap(Bukkit.getScheduler().runTask(plugin, task));
    }

    @Override
    public TaskHandle runGlobalLater(Runnable task, long delayTicks) {
        return wrap(Bukkit.getScheduler().runTaskLater(plugin, task, Math.max(1, delayTicks)));
    }

    @Override
    public TaskHandle runGlobalTimer(Runnable task, long initialDelayTicks, long periodTicks) {
        return wrap(Bukkit.getScheduler().runTaskTimer(plugin, task, Math.max(1, initialDelayTicks), Math.max(1, periodTicks)));
    }

    @Override
    public TaskHandle runAsync(Runnable task) {
        return wrap(Bukkit.getScheduler().runTaskAsynchronously(plugin, task));
    }

    @Override
    public TaskHandle runAsyncLater(Runnable task, long delayTicks) {
        return wrap(Bukkit.getScheduler().runTaskLaterAsynchronously(plugin, task, Math.max(1, delayTicks)));
    }

    @Override
    public TaskHandle runAtEntity(Entity entity, Runnable task) {
        return runGlobal(task);
    }

    @Override
    public TaskHandle runAtEntityLater(Entity entity, Runnable task, long delayTicks) {
        return runGlobalLater(task, delayTicks);
    }

    @Override
    public TaskHandle runAtEntityTimer(Entity entity, Runnable task, long initialDelayTicks, long periodTicks) {
        return runGlobalTimer(task, initialDelayTicks, periodTicks);
    }

    @Override
    public TaskHandle runAtRegion(Location location, Runnable task) {
        return runGlobal(task);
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
            if (callback != null) {
                callback.accept(false);
            }
        }
    }

    @Override
    public boolean isOwnedByCurrentRegion(Entity entity) {
        return Bukkit.isPrimaryThread();
    }

    private TaskHandle wrap(BukkitTask task) {
        if (task == null) {
            return TaskHandle.of(() -> {
            }, () -> true);
        }
        return TaskHandle.of(task::cancel, task::isCancelled);
    }
}
