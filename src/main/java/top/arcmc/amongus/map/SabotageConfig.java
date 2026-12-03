package top.arcmc.amongus.map;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import top.arcmc.amongus.map.MapConfigDiagnostics.InvalidField;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

public record SabotageConfig(List<Door> doors, Station lights, TimedStations reactor,
                             TimedStations oxygen, Station communications, int facilityCooldownSeconds,
                             EmergencySound emergencySound, MapSound doorCloseSound) {
    private static final int DEFAULT_FACILITY_COOLDOWN = 30;
    private static final EmergencySound DEFAULT_EMERGENCY_SOUND =
            new EmergencySound(NamespacedKey.minecraft("entity.ender_dragon.growl"), 0.85F);
    private static final MapSound DEFAULT_DOOR_CLOSE_SOUND =
            new MapSound(NamespacedKey.minecraft("block.iron_door.close"), 1.0F);
    private static final int MAX_DOOR_BLOCKS = 128;
    private static final Pattern DOOR_POSITION = Pattern.compile("pos[0-9]+");

    public SabotageConfig {
        doors = List.copyOf(doors);
    }

    public SabotageConfig(List<Door> doors, Station lights, TimedStations reactor,
                          TimedStations oxygen, Station communications, int facilityCooldownSeconds,
                          EmergencySound emergencySound) {
        this(doors, lights, reactor, oxygen, communications, facilityCooldownSeconds,
                emergencySound, DEFAULT_DOOR_CLOSE_SOUND);
    }

    public boolean enabled() {
        return !doors.isEmpty() || lights != null || reactor != null || oxygen != null || communications != null;
    }

    public record BlockPoint(int x, int y, int z) {
        public Location blockLocation(World world) {
            return new Location(world, x, y, z);
        }

        public Location center(World world) {
            return new Location(world, x + 0.5D, y + 0.5D, z + 0.5D);
        }

        public long chunkKey() {
            return org.bukkit.Chunk.getChunkKey(x >> 4, z >> 4);
        }
    }

    public record EmergencySound(NamespacedKey id, float volume) {}
    public record MapSound(NamespacedKey id, float volume) {}

    public record Station(String name, BlockPoint point) {}
    public record Door(String id, String name, int seconds, int cooldownSeconds,
                       Material material, List<MapBounds> regions) {
        public Door {
            regions = List.copyOf(regions);
        }
    }
    public record TimedStations(int seconds, List<Station> stations) {
        public TimedStations {
            stations = List.copyOf(stations);
        }
    }

    static SabotageConfig read(ConfigurationSection root, MapBounds region) {
        if (!root.contains("sabotage")) {
            return new SabotageConfig(List.of(), null, null, null, null, DEFAULT_FACILITY_COOLDOWN,
                    DEFAULT_EMERGENCY_SOUND);
        }
        ConfigurationSection section = root.getConfigurationSection("sabotage");
        if (section == null) {
            throw new InvalidField("sabotage", "必须为配置区段");
        }

        Set<BlockPoint> used = new HashSet<>();
        List<Door> doors = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        Object entries = section.get("doors", List.of());
        if (!(entries instanceof List<?> doorList) || doorList.size() > 45) {
            throw new InvalidField("sabotage.doors", "需要 0 到 45 个关门开关");
        }
        for (Object item : doorList) {
            String path = "sabotage.doors[" + doors.size() + "]";
            if (!(item instanceof Map<?, ?> door)) {
                throw new InvalidField(path, "必须为配置区段");
            }
            String id = label(door.get("id"), null, path + ".id");
            if (!id.matches("[a-z0-9_-]+") || !ids.add(id)) {
                throw new InvalidField(path + ".id", "必须唯一且只含小写英文字母、数字、下划线或连字符，当前值: " + id);
            }
            String name = label(door.get("display-name"), id, path + ".display-name");
            String materialName = label(door.get("material"), "iron_block", path + ".material");
            Material material = Material.matchMaterial(materialName);
            if (material == null || !material.isBlock() || !material.isSolid() || material.isLegacy()) {
                throw new InvalidField(path + ".material", "必须是实心方块，当前值: " + materialName);
            }
            int seconds = seconds(door.get("duration-seconds"), 10, 1, path + ".duration-seconds");
            int cooldown = seconds(door.get("cooldown-seconds"), 15, 0, path + ".cooldown-seconds");
            doors.add(new Door(id, name, seconds, cooldown, material, doorRegions(door, region, used, path)));
        }

        Station lights = single(section, "lights", "电力室", region, used);
        TimedStations reactor = timed(section, "reactor", "反应堆终端", 30, region, used);
        TimedStations oxygen = timed(section, "oxygen", "供氧终端", 45, region, used);
        Station comms = single(section, "communications", "通信室", region, used);
        int facilityCooldown = seconds(section.get("facility-cooldown-seconds"), DEFAULT_FACILITY_COOLDOWN, 0,
                "sabotage.facility-cooldown-seconds");
        MapSound emergency = readSound(section, "emergency-sound",
                DEFAULT_EMERGENCY_SOUND.id(), DEFAULT_EMERGENCY_SOUND.volume());
        MapSound doorClose = readSound(section, "door-close-sound",
                DEFAULT_DOOR_CLOSE_SOUND.id(), DEFAULT_DOOR_CLOSE_SOUND.volume());
        return new SabotageConfig(doors, lights, reactor, oxygen, comms, facilityCooldown,
                new EmergencySound(emergency.id(), emergency.volume()), doorClose);
    }

    private static MapSound readSound(ConfigurationSection sabotage, String key, NamespacedKey defaultId,
                                      float defaultVolume) {
        String path = "sabotage." + key;
        if (!sabotage.contains(key)) {
            return new MapSound(defaultId, defaultVolume);
        }
        ConfigurationSection sound = sabotage.getConfigurationSection(key);
        if (sound == null) {
            throw new InvalidField(path, "必须为包含 id 和 volume 的配置区段");
        }

        String id = label(sound.get("id"), defaultId.toString(), path + ".id");
        NamespacedKey soundKey = NamespacedKey.fromString(id);
        if (soundKey == null) {
            throw new InvalidField(path + ".id", "需要有效的音效 ID，例如 " + defaultId);
        }

        Object rawVolume = sound.get("volume", defaultVolume);
        double volume = rawVolume instanceof Number number ? number.doubleValue() : Double.NaN;
        if (!(volume >= 0.0D && volume <= Float.MAX_VALUE)) {
            throw new InvalidField(path + ".volume", "音量必须为非负的有限数值，设为 0 可静音，当前值: " + rawVolume);
        }
        return new MapSound(soundKey, (float) volume);
    }

    private static List<MapBounds> doorRegions(Map<?, ?> door, MapBounds region, Set<BlockPoint> used, String path) {
        long positions = door.keySet().stream()
                .filter(key -> key instanceof String name && DOOR_POSITION.matcher(name).matches())
                .count();
        long required = Math.max(2, positions + positions % 2);
        for (int index = 1; index <= required; index++) {
            if (!door.containsKey("pos" + index)) {
                throw new InvalidField(path + ".pos" + index, "缺少坐标，门区坐标必须从 pos1 开始连续成对配置");
            }
        }

        List<MapBounds> regions = new ArrayList<>();
        int remaining = MAX_DOOR_BLOCKS;
        for (int index = 1; index <= positions; index += 2) {
            String firstKey = "pos" + index;
            String lastKey = "pos" + (index + 1);
            BlockPoint first = point(door.get(firstKey), region, path + "." + firstKey);
            BlockPoint last = point(door.get(lastKey), region, path + "." + lastKey);
            MapBounds bounds = MapBounds.normalized(first.x(), first.y(), first.z(), last.x(), last.y(), last.z());
            long width = (long) bounds.maxX() - bounds.minX() + 1;
            long height = (long) bounds.maxY() - bounds.minY() + 1;
            long depth = (long) bounds.maxZ() - bounds.minZ() + 1;
            if (width > remaining || height > remaining || depth > remaining || width * height * depth > remaining) {
                var volume = java.math.BigInteger.valueOf(width).multiply(java.math.BigInteger.valueOf(height))
                        .multiply(java.math.BigInteger.valueOf(depth));
                var total = volume.add(java.math.BigInteger.valueOf(MAX_DOOR_BLOCKS - remaining));
                throw new InvalidField(path + "." + lastKey, path + "." + firstKey,
                        firstKey + "/" + lastKey + " 的门区尺寸为 " + width + "×" + height + "×" + depth
                                + "，本组累计 " + total + " 格，最多允许 " + MAX_DOOR_BLOCKS + " 格");
            }
            for (int dx = 0; dx < width; dx++) {
                for (int dy = 0; dy < height; dy++) {
                    for (int dz = 0; dz < depth; dz++) {
                        reserve(used, new BlockPoint(bounds.minX() + dx, bounds.minY() + dy, bounds.minZ() + dz),
                                path + "." + lastKey, path + "." + firstKey);
                    }
                }
            }
            remaining -= (int) (width * height * depth);
            regions.add(bounds);
        }
        return regions;
    }

    private static Station single(ConfigurationSection source, String key, String fallback,
                                  MapBounds region, Set<BlockPoint> used) {
        ConfigurationSection facility = facility(source, key);
        if (facility == null) {
            return null;
        }
        return station(facility.get("location"), facility.get("display-name"), fallback, region, used,
                "sabotage." + key);
    }

    private static TimedStations timed(ConfigurationSection source, String key, String fallback, int defaultSeconds,
                                       MapBounds region, Set<BlockPoint> used) {
        ConfigurationSection facility = facility(source, key);
        if (facility == null) {
            return null;
        }
        String path = "sabotage." + key;
        List<?> stations = facility.getList("stations");
        if (stations == null || stations.size() != 2) {
            throw new InvalidField(path + ".stations", "必须有两个不同的修复点");
        }
        List<Station> result = new ArrayList<>();
        for (Object entry : stations) {
            int index = result.size();
            if (!(entry instanceof Map<?, ?> station)) {
                throw new InvalidField(path + ".stations[" + index + "]", "必须为配置区段");
            }
            result.add(station(station.get("location"), station.get("display-name"), fallback + " " + (index + 1),
                    region, used, path + ".stations[" + index + "]"));
        }
        return new TimedStations(seconds(facility.get("countdown-seconds"), defaultSeconds, 1,
                path + ".countdown-seconds"), result);
    }

    private static ConfigurationSection facility(ConfigurationSection source, String key) {
        if (!source.contains(key)) {
            return null;
        }
        ConfigurationSection section = source.getConfigurationSection(key);
        if (section == null) {
            throw new InvalidField("sabotage." + key, "必须为配置区段");
        }
        return section.getBoolean("enabled", true) ? section : null;
    }

    private static Station station(Object coordinates, Object name, String fallback, MapBounds region,
                                   Set<BlockPoint> used, String path) {
        BlockPoint point = point(coordinates, region, path + ".location");
        reserve(used, point, path + ".location", null);
        return new Station(label(name, fallback, path + ".display-name"), point);
    }

    private static void reserve(Set<BlockPoint> used, BlockPoint point, String path, String relatedPath) {
        if (!used.add(point)) {
            throw new InvalidField(path, relatedPath, "与其他破坏点或门区域在 " + point.x() + ", " + point.y()
                    + ", " + point.z() + " 重叠");
        }
    }

    private static BlockPoint point(Object raw, MapBounds region, String path) {
        if (!(raw instanceof List<?> xyz) || xyz.size() != 3
                || !(xyz.get(0) instanceof Integer x)
                || !(xyz.get(1) instanceof Integer y)
                || !(xyz.get(2) instanceof Integer z)) {
            throw new InvalidField(path, "必须提供 [x, y, z] 三个整数，当前值: " + raw);
        }
        if (!region.containsBlock(x, y, z)) {
            throw new InvalidField(path, "坐标 " + raw + " 超出地图 region");
        }
        return new BlockPoint(x, y, z);
    }

    private static int seconds(Object raw, int fallback, int minimum, String path) {
        if (raw == null) {
            return fallback;
        }
        if (raw instanceof Integer value && value >= minimum && value <= 3600) {
            return value;
        }
        throw new InvalidField(path, "必须为 " + minimum + " 到 3600 秒，当前值: " + raw);
    }

    private static String label(Object raw, String fallback, String path) {
        if (raw == null && fallback != null) {
            return fallback;
        }
        if (raw instanceof String name && !name.isBlank()) {
            return name.strip();
        }
        throw new InvalidField(path, "必须为非空文本，当前值: " + raw);
    }
}
