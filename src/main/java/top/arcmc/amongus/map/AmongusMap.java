package top.arcmc.amongus.map;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;

import java.util.List;
import java.util.Map;

/**
 * 一张已加载的地图。
 */
public final class AmongusMap {
    public record RoomLabel(String worldName, double x, double y, double z, Component text, float scale) {
        public RoomLabel(String worldName, double x, double y, double z, Component text) {
            this(worldName, x, y, z, text, 1.0F);
        }

        public Location location(World world) {
            return new Location(world, x, y, z);
        }
    }

    private final String id;
    private final int index;
    private final String displayNameRaw;
    private final Component displayName;
    private final boolean enabled;
    private final Material icon;
    private final String worldName;
    private final MapBounds region;
    private final int minPlayers;
    private final int maxPlayers;
    private final List<SpawnPoint> spawnPoints;
    private final MapBounds meetingTriggerRegion;
    private final Integer visionDistance;
    private final int commonTaskChance;
    private final int deadTaskStandSeconds;
    private final int dataTransferSeconds;
    private final int scanSeconds;
    private final int sampleSeconds;
    private final List<TaskPointConfig> taskPoints;
    private final Map<String, TaskPointConfig> taskPointById;
    private final List<VentConfig> vents;
    private final Map<String, VentConfig> ventById;
    private final Map<String, List<String>> ventLinks;
    private final SabotageConfig sabotage;
    private final CameraConfig cameras;
    private final List<RoomLabel> roomLabels;

    public AmongusMap(String id,
                      int index,
                      String displayNameRaw,
                      Component displayName,
                      boolean enabled,
                      Material icon,
                      String worldName,
                      MapBounds region,
                      int minPlayers,
                      int maxPlayers,
                      List<SpawnPoint> spawnPoints,
                      MapBounds meetingTriggerRegion,
                      Integer visionDistance,
                      int commonTaskChance,
                      int deadTaskStandSeconds,
                      int dataTransferSeconds,
                      int scanSeconds,
                      int sampleSeconds,
                      List<TaskPointConfig> taskPoints,
                      Map<String, TaskPointConfig> taskPointById,
                      List<VentConfig> vents,
                      Map<String, VentConfig> ventById,
                      Map<String, List<String>> ventLinks,
                      SabotageConfig sabotage,
                      CameraConfig cameras,
                      List<RoomLabel> roomLabels) {
        this.id = id;
        this.index = index;
        this.displayNameRaw = displayNameRaw;
        this.displayName = displayName;
        this.enabled = enabled;
        this.icon = icon;
        this.worldName = worldName;
        this.region = region;
        this.minPlayers = minPlayers;
        this.maxPlayers = maxPlayers;
        this.spawnPoints = List.copyOf(spawnPoints);
        this.meetingTriggerRegion = meetingTriggerRegion;
        this.visionDistance = visionDistance;
        this.commonTaskChance = commonTaskChance;
        this.deadTaskStandSeconds = deadTaskStandSeconds;
        this.dataTransferSeconds = dataTransferSeconds;
        this.scanSeconds = scanSeconds;
        this.sampleSeconds = sampleSeconds;
        this.taskPoints = List.copyOf(taskPoints);
        this.taskPointById = Map.copyOf(taskPointById);
        this.vents = List.copyOf(vents);
        this.ventById = Map.copyOf(ventById);
        this.ventLinks = Map.copyOf(ventLinks);
        this.sabotage = sabotage;
        this.cameras = cameras;
        this.roomLabels = List.copyOf(roomLabels);
    }

    public RoomLabel roomLabel() {
        return roomLabels.isEmpty() ? null : roomLabels.getFirst();
    }

    public List<RoomLabel> roomLabels() {
        return roomLabels;
    }

    public CameraConfig cameras() {
        return cameras;
    }

    public SabotageConfig sabotage() {
        return sabotage;
    }

    public List<VentConfig> vents() {
        return vents;
    }

    public VentConfig vent(String ventId) {
        return ventId == null ? null : ventById.get(ventId);
    }

    /**
     * 与指定管道相连的管道 id（已双向补全）。
     */
    public List<String> ventLinks(String ventId) {
        return ventLinks.getOrDefault(ventId, List.of());
    }

    public String id() {
        return id;
    }

    public int index() {
        return index;
    }

    public String displayNameRaw() {
        return displayNameRaw;
    }

    public Component displayName() {
        return displayName;
    }

    public boolean enabled() {
        return enabled;
    }

    public Material icon() {
        return icon;
    }

    public String worldName() {
        return worldName;
    }

    public World world() {
        return Bukkit.getWorld(worldName);
    }

    public boolean isWorldLoaded() {
        return world() != null;
    }

    public MapBounds region() {
        return region;
    }

    public int minPlayers() {
        return minPlayers;
    }

    public int maxPlayers() {
        return maxPlayers;
    }

    public List<SpawnPoint> spawnPoints() {
        return spawnPoints;
    }

    public int visionDistanceOr(int fallback) {
        return visionDistance == null ? fallback : visionDistance;
    }

    public int commonTaskChance() {
        return commonTaskChance;
    }

    public MapBounds meetingTriggerRegion() {
        return meetingTriggerRegion;
    }

    /**
     * 本图自定义的死者读条秒数；0 表示使用 config.yml 的全局值。
     */
    public int deadTaskStandSeconds() {
        return deadTaskStandSeconds;
    }

    /**
     * 本图的数据下载/上传每步读条秒数；0 表示使用 config.yml 的全局值。
     */
    public int dataTransferSeconds() {
        return dataTransferSeconds;
    }

    public List<TaskPointConfig> taskPoints() {
        return taskPoints;
    }

    /**
     * 可作为长任务起点分配的任务点（有 next-point 的）。
     */
    public List<TaskPointConfig> longStartPoints() {
        // 链中间的节点也会带 next-point，但它们被别的点引用，不能作为独立任务起点。
        java.util.Set<String> referenced = new java.util.HashSet<>();
        for (TaskPointConfig point : taskPoints) {
            if (point.nextPointId() != null && !point.nextPointId().isBlank()) {
                referenced.add(point.nextPointId());
            }
        }
        return taskPoints.stream()
                .filter(point -> point.isLong()
                        && point.nextPointId() != null
                        && !point.nextPointId().isBlank()
                        && !referenced.contains(point.id()))
                .toList();
    }

    /**
     * 地图级扫描读条秒数；0 表示未配置，使用全局默认。
     */
    public int scanSeconds() {
        return scanSeconds;
    }

    /**
     * 地图级检验样本读条秒数；0 表示未配置，使用默认值。
     */
    public int sampleSeconds() {
        return sampleSeconds;
    }

    public TaskPointConfig taskPoint(String pointId) {
        return taskPointById.get(pointId);
    }

    public Map<String, TaskPointConfig> taskPointById() {
        return taskPointById;
    }
}
