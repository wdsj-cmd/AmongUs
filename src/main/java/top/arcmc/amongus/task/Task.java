package top.arcmc.amongus.task;

import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;

/**
 * 任务类型接口。
 *
 * 新增小游戏：实现本接口并在 TaskRegistry 注册。
 */
public interface Task {

    String id();

    Component displayName();

    /**
     * true 表示不使用箱子 GUI，而是“站在任务点读条”（数据下载/上传）。
     */
    default boolean holdTask() {
        return false;
    }

    void open(Player player, TaskContext context);

    default void onComplete(TaskContext context) {
    }

    default void onCancel(TaskContext context) {
    }
}
