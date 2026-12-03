package top.arcmc.amongus.task;

import org.bukkit.entity.Player;
import top.arcmc.amongus.Amongus;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.game.GameRoom;
import top.arcmc.amongus.scheduler.SchedulerAdapter;

/**
 * 任务执行上下文。
 */
public record TaskContext(Amongus plugin, GameRoom room, Player player,
                          TaskManager manager, AssignedTask task) {

    public Messages messages() {
        return plugin.messages();
    }

    public SchedulerAdapter scheduler() {
        return plugin.scheduler();
    }

    public void complete() {
        manager.completeTask(this);
    }

    public void advance() {
        manager.advanceTask(this);
    }

    public void close() {
        player.closeInventory();
    }

    public void actionBar(String key, Object... placeholders) {
        player.sendActionBar(messages().chat(key, placeholders));
    }
}
