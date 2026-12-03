package top.arcmc.amongus.task.impl;

import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import top.arcmc.amongus.task.Task;
import top.arcmc.amongus.task.TaskContext;

/**
 * 扫描（短任务）：站在任务点读条，时长沿用任务点 wait-seconds / 地图 data-transfer-seconds。
 */
public final class ScanTask implements Task {

    @Override
    public String id() {
        return "scan";
    }

    @Override
    public Component displayName() {
        return Component.text("扫描");
    }

    @Override
    public boolean holdTask() {
        return true;
    }

    @Override
    public void open(Player player, TaskContext context) {
        context.manager().startDataTransfer(player, context.task());
    }
}
