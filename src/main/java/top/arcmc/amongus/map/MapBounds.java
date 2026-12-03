package top.arcmc.amongus.map;

import org.bukkit.Location;

/**
 * 地图包围盒。
 *
 * 同时用作幽灵/存活玩家越界检测范围。
 */
public record MapBounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {

    public static MapBounds normalized(int x1, int y1, int z1, int x2, int y2, int z2) {
        return new MapBounds(
                Math.min(x1, x2),
                Math.min(y1, y2),
                Math.min(z1, z2),
                Math.max(x1, x2),
                Math.max(y1, y2),
                Math.max(z1, z2)
        );
    }

    public boolean containsBlock(int x, int y, int z) {
        return x >= minX && x <= maxX
                && y >= minY && y <= maxY
                && z >= minZ && z <= maxZ;
    }

    public boolean contains(Location location) {
        if (location == null) {
            return false;
        }
        // 垂直方向留一点余量，避免站在地面边缘被判定越界。
        return location.getX() >= minX
                && location.getX() < maxX + 1.0D
                && location.getZ() >= minZ
                && location.getZ() < maxZ + 1.0D
                && location.getY() >= minY - 1.0D
                && location.getY() <= maxY + 1.0D;
    }

    public double centerX() {
        return (minX + maxX + 1) / 2.0D;
    }

    public double centerZ() {
        return (minZ + maxZ + 1) / 2.0D;
    }

    public int width() {
        return maxX - minX + 1;
    }

    public int depth() {
        return maxZ - minZ + 1;
    }

    public int height() {
        return maxY - minY + 1;
    }
}
