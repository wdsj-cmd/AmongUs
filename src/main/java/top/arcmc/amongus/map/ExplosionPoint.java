package top.arcmc.amongus.map;

import org.bukkit.Location;
import org.bukkit.World;

/**
 * 任务点配置中的特效坐标（例如陨石任务的爆炸位置）。
 */
public record ExplosionPoint(double x, double y, double z) {

    public Location toLocation(World world) {
        return new Location(world, x, y, z);
    }
}
