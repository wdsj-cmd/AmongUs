package top.arcmc.amongus.map;

import org.bukkit.Location;
import org.bukkit.World;

/**
 * 入场点。会议传送会使用玩家开局分到的这个点。
 */
public record SpawnPoint(double x, double y, double z, float yaw, float pitch) {

    public Location toLocation(World world) {
        return new Location(world, x, y, z, yaw, pitch);
    }
}
