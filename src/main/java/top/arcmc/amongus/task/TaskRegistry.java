package top.arcmc.amongus.task;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 任务类型注册表。
 */
public final class TaskRegistry {

    private final Map<String, Task> tasks = new LinkedHashMap<>();

    public TaskRegistry() {
    }

    public void register(Task task) {
        tasks.put(task.id().toLowerCase(), task);
    }

    public Task get(String id) {
        return id == null ? null : tasks.get(id.toLowerCase());
    }

    public Collection<Task> tasks() {
        return tasks.values();
    }
}
