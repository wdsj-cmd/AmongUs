package top.arcmc.amongus.map;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import top.arcmc.amongus.map.MapConfigDiagnostics.InvalidField;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Map-local monitoring console and the configured order of camera views. */
public record CameraConfig(Point console, List<Camera> points) {
    public CameraConfig {
        points = List.copyOf(points);
    }

    public boolean enabled() {
        return console != null && !points.isEmpty();
    }

    public record Point(double x, double y, double z) {
        public Location toLocation(World world) {
            return new Location(world, x, y, z);
        }
    }

    public record Camera(String id, String room, Point view, float yaw, float pitch, Point model) {
        public Location viewLocation(World world) {
            return new Location(world, view.x(), view.y(), view.z(), yaw, pitch);
        }
    }

    static CameraConfig read(ConfigurationSection root, MapBounds region) {
        if (!root.contains("cameras")) {
            return new CameraConfig(null, List.of());
        }
        ConfigurationSection section = root.getConfigurationSection("cameras");
        if (section == null) {
            throw new InvalidField("cameras", "监控必须为配置区段");
        }
        if (!section.getBoolean("enabled", true)) {
            return new CameraConfig(null, List.of());
        }
        Point console = coordinates(section.get("console"), 3, "cameras.console", region);
        List<?> entries = section.getList("points");
        if (entries == null || entries.isEmpty()) {
            throw new InvalidField("cameras.points", "需要至少一个摄像头");
        }
        List<Camera> cameras = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < entries.size(); i++) {
            String path = "cameras.points[" + i + "]";
            if (!(entries.get(i) instanceof Map<?, ?> raw)) {
                throw new InvalidField(path, "每个摄像头必须为配置区段");
            }
            String id = text(raw.get("id"), path + ".id");
            if (!id.matches("[a-z0-9_-]+") || !ids.add(id)) {
                throw new InvalidField(path + ".id", "摄像头 ID 必须唯一，只能使用小写字母、数字、下划线或连字符: " + id);
            }
            String room = text(raw.get("room"), path + ".room");
            String locationPath = path + ".location";
            Point view = coordinates(raw.get("location"), 5, locationPath, region);
            List<?> location = (List<?>) raw.get("location");
            double yaw = number(location.get(3), locationPath + "[3]");
            double pitch = number(location.get(4), locationPath + "[4]");
            if (pitch < -90.0D || pitch > 90.0D) {
                throw new InvalidField(locationPath + "[4]", "摄像头 pitch 必须在 -90 到 90 度之间");
            }
            Point model = raw.containsKey("model-location")
                    ? coordinates(raw.get("model-location"), 3, path + ".model-location", region) : view;
            cameras.add(new Camera(id, room, view, (float) (yaw % 360.0D), (float) pitch, model));
        }
        return new CameraConfig(console, cameras);
    }

    private static Point coordinates(Object value, int length, String path, MapBounds region) {
        if (!(value instanceof List<?> coordinates) || coordinates.size() != length) {
            throw new InvalidField(path, length == 3 ? "需要 [x, y, z]" : "需要 [x, y, z, yaw, pitch]");
        }
        double x = number(coordinates.get(0), path + "[0]");
        double y = number(coordinates.get(1), path + "[1]");
        double z = number(coordinates.get(2), path + "[2]");
        if (x < region.minX() || x >= region.maxX() + 1.0D
                || y < region.minY() || y >= region.maxY() + 1.0D
                || z < region.minZ() || z >= region.maxZ() + 1.0D) {
            throw new InvalidField(path, "监控坐标必须在地图 region 内");
        }
        return new Point(x, y, z);
    }

    private static double number(Object raw, String path) {
        if (raw instanceof Number number && Double.isFinite(number.doubleValue())) {
            return number.doubleValue();
        }
        throw new InvalidField(path, "需要有限数值，当前值: " + raw);
    }

    private static String text(Object raw, String path) {
        if (raw instanceof String text && !text.isBlank()) {
            return text.strip();
        }
        throw new InvalidField(path, "需要非空文本");
    }
}
