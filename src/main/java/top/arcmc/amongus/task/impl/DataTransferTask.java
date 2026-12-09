package top.arcmc.amongus.task.impl;

import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import top.arcmc.amongus.task.Task;
import top.arcmc.amongus.task.TaskContext;

/**
 * 下载并上传数据（长任务，两步）。
 *
 * 第一步在 A 点打开进度界面下载，第二步到 B 点上传；
 * 关闭界面或离开任务点会取消当前阶段。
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
    public void open(Player player, TaskContext context) {
        context.manager().startDataTransfer(player, context.task());
    }
}
