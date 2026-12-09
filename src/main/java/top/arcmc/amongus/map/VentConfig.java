package top.arcmc.amongus.map;

import org.bukkit.Location;
import org.bukkit.World;

/**
 * 地图配置中的一个管道出入口。
 *
 * 相连关系由 AmongusMap 的对称邻接表维护（links 会自动双向补全）。
 */
public record VentConfig(String id, String displayName, double x, double y, double z, Offset offset) {

    public record Offset(double x, double y, double z) {
        public static final Offset ZERO = new Offset(0, 0, 0);
    }

    public Location toLocation(World world) {
        return new Location(world, x, y, z);
    }

    /** 门板、点击判定和区块跟踪共用的入口坐标。 */
    public Location toEntranceLocation(World world) {
        return toLocation(world).add(offset.x(), offset.y(), offset.z());
    }

    /** Align feet horizontally with the hatch, keeping the configured safe standing height. */
    public Location toPlayerLocation(World world) {
        return toLocation(world).add(offset.x(), 0.0D, offset.z());
    }

    /**
     * 展示名称；配置缺失时回退到 id。
     */
    public String shownName() {
        return displayName == null || displayName.isBlank() ? id : displayName;
    }
}
