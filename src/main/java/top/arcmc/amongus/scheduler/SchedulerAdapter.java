package top.arcmc.amongus.scheduler;

import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import java.util.function.Consumer;

/**
 * 调度器抽象层。
 *
 * 业务代码禁止直接调用 Bukkit.getScheduler()。
 * Folia 上实体/方块/玩家操作必须在实体或区域调度器上执行；
 * Paper 上统一回落到主线程调度器。
 */
public interface SchedulerAdapter {

    String name();

    boolean isFolia();

    TaskHandle runGlobal(Runnable task);

    TaskHandle runGlobalLater(Runnable task, long delayTicks);

    TaskHandle runGlobalTimer(Runnable task, long initialDelayTicks, long periodTicks);

    TaskHandle runAsync(Runnable task);

    TaskHandle runAsyncLater(Runnable task, long delayTicks);

    TaskHandle runAtEntity(Entity entity, Runnable task);

    TaskHandle runAtEntityLater(Entity entity, Runnable task, long delayTicks);

    TaskHandle runAtEntityTimer(Entity entity, Runnable task, long initialDelayTicks, long periodTicks);

    TaskHandle runAtRegion(Location location, Runnable task);

    void teleportAsync(Player player, Location location, Consumer<Boolean> callback);

    boolean isOwnedByCurrentRegion(Entity entity);
}
