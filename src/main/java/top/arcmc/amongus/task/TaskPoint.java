package top.arcmc.amongus.task;

import org.bukkit.Location;
import org.bukkit.World;
import top.arcmc.amongus.map.TaskPointConfig;

/**
 * 运行时任务点（配置 + 已解析世界）。
 */
public final class TaskPoint {

    private final TaskPointConfig config;
    private final World world;

    public TaskPoint(TaskPointConfig config, World world) {
        this.config = config;
        this.world = world;
    }

    public String id() {
        return config.id();
    }

    public String type() {
        return config.type();
    }

    public String category() {
        return config.category();
    }

    public String area() {
        return config.area();
    }

    public String displayName() {
        return config.displayName();
    }

    public TaskPointConfig config() {
        return config;
    }

    public Location location() {
        return config.toLocation(world);
    }

    public World world() {
        return world;
    }
}
