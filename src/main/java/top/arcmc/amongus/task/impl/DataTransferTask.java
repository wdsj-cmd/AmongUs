package top.arcmc.amongus.task.impl;

import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import top.arcmc.amongus.task.Task;
import top.arcmc.amongus.task.TaskContext;

/**
 * 下载并上传数据（长任务，两步）。
 *
 * 第一步在 A 点读条下载，第二步到 B 点读条上传；
 * 读条期间离开任务点会取消。
 */
public final class DataTransferTask implements Task {

    @Override
    public String id() {
        return "data_transfer";
    }

    @Override
    public Component displayName() {
        return Component.text("数据传输");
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
