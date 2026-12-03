package top.arcmc.amongus.map;

import org.bukkit.Location;
import org.bukkit.World;

import java.util.List;

/**
 * 地图配置中的任务点。
 *
 * type 决定用哪个小游戏实现；category 决定它属于公共/短/长任务。
 * 长任务用 nextPointId 指向第二步。
 */
public record TaskPointConfig(
        String id,
        String type,
        String category,
        String area,
        double x,
        double y,
        double z,
        String displayName,
        String nextPointId,
        int waitSeconds,
        List<ExplosionPoint> explosionPoints
) {

    public Location toLocation(World world) {
        return new Location(world, x, y, z);
    }

    public boolean isLong() {
        return "long".equalsIgnoreCase(category);
    }

    public boolean isCommon() {
        return "common".equalsIgnoreCase(category);
    }
}
