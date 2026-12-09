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
public record CameraConfig(Point console, List<Camera> points, List<Camera> mapPoints, Camera ventMapPoint, List<RoomLabel> rooms) {
    public CameraConfig(Point console, List<Camera> points) {
        this(console, points, List.of(), null, List.of());
    }

    public CameraConfig(Point console, List<Camera> points, List<Camera> mapPoints, Camera ventMapPoint) {
        this(console, points, mapPoints, ventMapPoint, List.of());
    }

    public CameraConfig {
        points = List.copyOf(points);
        mapPoints = List.copyOf(mapPoints);
        rooms = List.copyOf(rooms);
        if (ventMapPoint == null && !mapPoints.isEmpty()) ventMapPoint = mapPoints.getFirst();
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

    /** Room bounds are optional; only a name and aerial label location are required. */
    public record RoomLabel(String id, String name, MapBounds bounds, Point label, float scale) {}

    static CameraConfig read(ConfigurationSection root, MapBounds region) {
        List<Camera> mapPoints = List.of();
        Camera ventPoint = null;
        List<RoomLabel> rooms = List.of();
        if (root.contains("map-view")) {
            ConfigurationSection map = root.getConfigurationSection("map-view");
            if (map == null) throw new InvalidField("map-view", "俯视地图必须为配置区段");
            if (map.getBoolean("enabled", true)) {
                List<?> entries = map.getList("points");
                if (entries == null || entries.isEmpty()) throw new InvalidField("map-view.points", "需要至少一个俯视点位");
                mapPoints = readPoints(entries, "map-view.points", region, true);
                rooms = readRooms(map, region);
                if (map.contains("vent-point")) {
                    ventPoint = readView(Map.of("id", "vent-map", "room", "管道俯视地图", "location", map.get("vent-point")),
                            "map-view.vent-point", region, true);
                } else {
                    ventPoint = mapPoints.getFirst();
                }
            }
        }
        if (!root.contains("cameras")) {
            return new CameraConfig(null, List.of(), mapPoints, ventPoint, rooms);
        }
        ConfigurationSection section = root.getConfigurationSection("cameras");
        if (section == null) {
            throw new InvalidField("cameras", "监控必须为配置区段");
        }
        if (!section.getBoolean("enabled", true)) {
            return new CameraConfig(null, List.of(), mapPoints, ventPoint, rooms);
        }
        Point console = coordinates(section.get("console"), 3, "cameras.console", region);
        List<?> entries = section.getList("points");
        if (entries == null || entries.isEmpty()) {
            throw new InvalidField("cameras.points", "需要至少一个摄像头");
        }
        return new CameraConfig(console, readPoints(entries, "cameras.points", region, false), mapPoints, ventPoint, rooms);
    }

    private static List<RoomLabel> readRooms(ConfigurationSection section, MapBounds region) {
        if (!section.contains("rooms")) return List.of();
        List<?> entries = section.getList("rooms");
        if (entries == null) throw new InvalidField("map-view.rooms", "房间标注需要列表");
        List<RoomLabel> labels = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < entries.size(); i++) {
            String path = "map-view.rooms[" + i + "]";
            if (!(entries.get(i) instanceof Map<?, ?> raw)) throw new InvalidField(path, "每个房间标注需要配置区段");
            String id = raw.containsKey("id") ? text(raw.get("id"), path + ".id") : "room-" + i;
            if (!id.matches("[a-z0-9_-]+") || !ids.add(id)) throw new InvalidField(path + ".id", "房间 ID 必须唯一且为小写字母、数字、下划线或连字符");
            String name = text(raw.get("name"), path + ".name");
            MapBounds bounds = null;
            if (raw.containsKey("pos1") || raw.containsKey("pos2")) {
                Point a = coordinates(raw.get("pos1"), 3, path + ".pos1", region);
                Point b = coordinates(raw.get("pos2"), 3, path + ".pos2", region);
                if (a.x() != Math.rint(a.x()) || a.y() != Math.rint(a.y()) || a.z() != Math.rint(a.z())
                        || b.x() != Math.rint(b.x()) || b.y() != Math.rint(b.y()) || b.z() != Math.rint(b.z())) {
                    throw new InvalidField(path, "房间范围 pos1/pos2 使用整数方块坐标");
                }
                bounds = MapBounds.normalized((int)a.x(), (int)a.y(), (int)a.z(), (int)b.x(), (int)b.y(), (int)b.z());
            }
            Point label;
            if (raw.containsKey("label-location")) label = coordinates(raw.get("label-location"), 3, path + ".label-location", region, true);
            else if (bounds != null) label = new Point(bounds.centerX(), bounds.maxY() + 3.0D, bounds.centerZ());
            else throw new InvalidField(path + ".label-location", "不填房间范围时，需要悬浮文字的 [x, y, z]");
            double scale = raw.containsKey("scale") ? number(raw.get("scale"), path + ".scale") : 8.0D;
            if (scale <= 0 || scale > 16) throw new InvalidField(path + ".scale", "文字缩放需大于 0 且不超过 16");
            labels.add(new RoomLabel(id, name, bounds, label, (float)scale));
        }
        return List.copyOf(labels);
    }

    private static List<Camera> readPoints(List<?> entries, String field, MapBounds region, boolean above) {
        List<Camera> cameras = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < entries.size(); i++) {
            String path = field + "[" + i + "]";
            if (!(entries.get(i) instanceof Map<?, ?> raw)) {
                throw new InvalidField(path, "每个摄像头必须为配置区段");
            }
            String id = text(raw.get("id"), path + ".id");
            if (!id.matches("[a-z0-9_-]+") || !ids.add(id)) {
                throw new InvalidField(path + ".id", "摄像头 ID 必须唯一，只能使用小写字母、数字、下划线或连字符: " + id);
            }
            cameras.add(readView(raw, path, region, above));
        }
        return List.copyOf(cameras);
    }

    private static Camera readView(Map<?, ?> raw, String path, MapBounds region, boolean above) {
            String id = text(raw.get("id"), path + ".id");
            String room = text(raw.get("room"), path + ".room");
            String locationPath = path + ".location";
            Point view = coordinates(raw.get("location"), 5, locationPath, region, above);
            List<?> location = (List<?>) raw.get("location");
            double yaw = number(location.get(3), locationPath + "[3]");
            double pitch = number(location.get(4), locationPath + "[4]");
            if (pitch < -90.0D || pitch > 90.0D) {
                throw new InvalidField(locationPath + "[4]", "摄像头 pitch 必须在 -90 到 90 度之间");
            }
            Point model = raw.containsKey("model-location")
                    ? coordinates(raw.get("model-location"), 3, path + ".model-location", region) : view;
            return new Camera(id, room, view, (float) (yaw % 360.0D), (float) pitch, model);
    }

    private static Point coordinates(Object value, int length, String path, MapBounds region) {
        return coordinates(value, length, path, region, false);
    }

    private static Point coordinates(Object value, int length, String path, MapBounds region, boolean above) {
        if (!(value instanceof List<?> coordinates) || coordinates.size() != length) {
            throw new InvalidField(path, length == 3 ? "需要 [x, y, z]" : "需要 [x, y, z, yaw, pitch]");
        }
        double x = number(coordinates.get(0), path + "[0]");
        double y = number(coordinates.get(1), path + "[1]");
        double z = number(coordinates.get(2), path + "[2]");
        if (x < region.minX() || x >= region.maxX() + 1.0D
                || (!above && (y < region.minY() || y >= region.maxY() + 1.0D))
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
