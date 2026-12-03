package top.arcmc.amongus.gui;

import top.arcmc.amongus.task.TaskContext;

/**
 * TASK 类型 GUI 的 Holder payload。
 */
public record TaskGuiSession(TaskGui gui, TaskContext context) {
}
