package top.arcmc.amongus.map;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import top.arcmc.amongus.map.MapConfigDiagnostics.InvalidField;
import top.arcmc.amongus.util.Text;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.logging.Level;

/**
 * 读取 plugins/AmongUs/maps/*.yml。
 *
 * 文件名（去掉 .yml）就是地图 ID。
 * 地图配置与主 config.yml 完全分离。
 */
public final class MapConfigLoader {

    private static final Set<String> TASK_TYPES = Set.of(
            "password", "wires", "sequence", "data_transfer",
            "swipe", "manifold", "shields", "sample", "divert", "scan", "asteroid",
            "heading", "course", "waste", "refuel", "clean_vent");
    private static final Set<String> TASK_CATEGORIES = Set.of("common", "short", "long");

    private final JavaPlugin plugin;

    public MapConfigLoader(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public List<AmongusMap> loadAll() {
        File directory = new File(plugin.getDataFolder(), "maps");
        if (!directory.exists() && !directory.mkdirs()) {
            plugin.getLogger().warning("无法创建地图目录: " + directory.getAbsolutePath());
            return List.of();
        }

        File[] files = directory.listFiles((dir, name) -> name.toLowerCase(Locale.ROOT).endsWith(".yml"));
        if (files == null || files.length == 0) {
            // 首次启动生成示例地图
            if (!new File(directory, "example.yml").exists()) {
                try {
                    plugin.saveResource("maps/example.yml", false);
                } catch (IllegalArgumentException exception) {
                    plugin.getLogger().log(Level.WARNING, "无法写入示例地图配置", exception);
                }
            }
            files = directory.listFiles((dir, name) -> name.toLowerCase(Locale.ROOT).endsWith(".yml"));
        }

        if (files == null || files.length == 0) {
            plugin.getLogger().warning("maps/ 下没有地图配置。");
            return List.of();
        }

        Arrays.sort(files, Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
        List<AmongusMap> maps = new ArrayList<>();
        for (File file : files) {
            String id = file.getName().substring(0, file.getName().length() - ".yml".length());
            AmongusMap map = loadOne(id, file);
            if (map != null) {
                maps.add(map);
            }
        }
        maps.sort(Comparator.comparingInt(AmongusMap::index)
                .thenComparing(AmongusMap::id, String.CASE_INSENSITIVE_ORDER));
        return maps;
    }

    private AmongusMap loadOne(String id, File file) {
        String yaml;
        try {
            yaml = Files.readString(file.toPath());
        } catch (IOException exception) {
            plugin.getLogger().warning("[Maps] 地图 " + id + " 已跳过: " + file.getName()
                    + " 读取失败: " + exception.getMessage());
            return null;
        }

        var config = new YamlConfiguration();
        try {
            config.loadFromString(yaml);
        } catch (InvalidConfigurationException | RuntimeException exception) {
            plugin.getLogger().warning("[Maps] 地图 " + id + " 已跳过: "
                    + MapConfigDiagnostics.syntax(file.getName(), exception));
            return null;
        }

        var diagnostics = new MapConfigDiagnostics(file.getName(), yaml);
        try {
            return validateMap(id, config, diagnostics);
        } catch (InvalidField exception) {
            String related = exception.relatedPath == null ? "" : "（另见 " + diagnostics.where(exception.relatedPath) + "）";
            plugin.getLogger().warning("[Maps] 地图 " + id + " 已跳过: " + diagnostics.where(exception.path)
                    + " " + exception.getMessage() + related);
            return null;
        }
    }

    private AmongusMap validateMap(String id, YamlConfiguration config, MapConfigDiagnostics diagnostics) {
        if (!config.getBoolean("enabled", true)) {
            plugin.getLogger().info("[Maps] 地图 " + id + " 已禁用。");
            return null;
        }

        int index = config.getInt("index", 0);
        String nameRaw = config.getString("display-name", config.getString("name", id));
        if (nameRaw == null || nameRaw.isBlank()) {
            nameRaw = id;
        }

        Material icon = Material.matchMaterial(config.getString("icon", "grass_block"));
        if (icon == null || icon.isAir() || icon.isLegacy()) {
            warn(id, diagnostics, "icon", "图标无效，使用 grass_block。");
            icon = Material.GRASS_BLOCK;
        }

        String worldName = config.getString("world", "world");
        if (worldName == null || worldName.isBlank()) {
            throw new InvalidField("world", "世界名不能为空");
        }
        if (Bukkit.getWorld(worldName) == null) {
            warn(id, diagnostics, "world", "世界当前未加载: " + worldName + "（若世界名正确，会在使用时报错）");
        }

        MapBounds region = parseRegion(config.get("region"), "region");
        SabotageConfig sabotage = SabotageConfig.read(config, region);
        CameraConfig cameras = CameraConfig.read(config, region);
        MapBounds meetingRegion = parseRegion(config.get("meeting.trigger-region"), "meeting.trigger-region");

        Integer visionDistance = null;
        Object rawVisionDistance = config.get("vision-distance");
        if (rawVisionDistance instanceof Integer distance && distance >= 0 && distance <= 128) {
            visionDistance = distance;
        } else if (rawVisionDistance != null) {
            warn(id, diagnostics, "vision-distance", "需要填写 0 到 128 的整数，使用 config.yml 的全局值。");
        }

        int commonTaskChance = 100;
        Object rawCommonTaskChance = config.get("tasks.common-chance");
        if (rawCommonTaskChance instanceof Integer chance && chance >= 0 && chance <= 100) {
            commonTaskChance = chance;
        } else if (rawCommonTaskChance != null) {
            warn(id, diagnostics, "tasks.common-chance", "需要填写 0 到 100 的整数，使用 100%。");
        }

        // 地图级死者任务读条时间；0/缺失时使用 config.yml 的全局值。
        int deadTaskStandSeconds = Math.max(0, config.getInt("dead-task.stand-seconds", 0));
        // 地图级数据下载/上传读条时间；0/缺失时使用 config.yml 的全局值。
        int dataTransferSeconds = Math.max(0, config.getInt("tasks.data-transfer-seconds", 0));
        // 地图级扫描 / 检验样本读条时间；0/缺失时使用各自默认值。
        int scanSeconds = Math.max(0, config.getInt("tasks.scan-seconds", 0));
        int sampleSeconds = Math.max(0, config.getInt("tasks.sample-seconds", 0));

        List<SpawnPoint> spawns = parseSpawns(config.getList("spawn-points"), id, diagnostics);
        if (spawns.isEmpty()) {
            throw new InvalidField("spawn-points", "没有可用的入场点");
        }

        int minPlayers = Math.max(2, config.getInt("min-players", 3));
        int maxPlayers = config.getInt("max-players", Math.max(minPlayers, spawns.size()));
        if (maxPlayers < minPlayers) {
            throw new InvalidField("max-players", "当前值 " + maxPlayers + " 小于 min-players 的 " + minPlayers);
        }
        if (spawns.size() < maxPlayers) {
            throw new InvalidField("spawn-points", "有效入场点数量 " + spawns.size() + " 小于 max-players 的 " + maxPlayers);
        }

        List<TaskPointConfig> points = new ArrayList<>();
        Map<String, TaskPointConfig> byId = new LinkedHashMap<>();
        Map<String, String> taskPaths = new LinkedHashMap<>();
        for (TaskPointInput input : taskPointInputs(config.getList("tasks.points"))) {
            String path = input.path();
            TaskPointConfig point = parseTaskPoint(input, id, region, diagnostics);
            if (byId.putIfAbsent(point.id(), point) != null) {
                throw new InvalidField(path + ".id", taskPaths.get(point.id()) + ".id", "任务点 id 重复: " + point.id());
            }
            taskPaths.put(point.id(), path);
            points.add(point);
        }

        // 长任务：
        // - 有 next-point 的是起点，必须能解析到终点；
        // - 没有 next-point 的必须是别人指向的终点，否则这个长任务没有第二步。
        Set<String> referencedByOthers = new HashSet<>();
        for (TaskPointConfig point : points) {
            if (point.nextPointId() != null && !point.nextPointId().isBlank()) {
                referencedByOthers.add(point.nextPointId());
            }
        }
        for (TaskPointConfig point : points) {
            if (!point.isLong()) {
                continue;
            }
            if (point.nextPointId() == null || point.nextPointId().isBlank()) {
                if (!referencedByOthers.contains(point.id())) {
                    throw new InvalidField(taskPaths.get(point.id()) + ".next-point", "长任务 " + point.id() + " 缺少后续任务点，且没有被其他任务引用");
                }
            } else if (!byId.containsKey(point.nextPointId())) {
                throw new InvalidField(taskPaths.get(point.id()) + ".next-point", "长任务 " + point.id() + " 引用了不存在的任务点: " + point.nextPointId());
            }
        }

        // 长任务支持多段链 A→B→C…，但不能出现循环。
        for (TaskPointConfig point : points) {
            if (!point.isLong() || point.nextPointId() == null || point.nextPointId().isBlank()) {
                continue;
            }
            Set<String> seen = new HashSet<>();
            TaskPointConfig cursor = point;
            int steps = 0;
            while (cursor != null) {
                if (!seen.add(cursor.id())) {
                    throw new InvalidField(taskPaths.get(point.id()) + ".next-point", "长任务链存在循环: " + point.id());
                }
                if (++steps > 16) {
                    throw new InvalidField(taskPaths.get(point.id()) + ".next-point", "长任务链过长（最多 16 段）: " + point.id());
                }
                String nextId = cursor.nextPointId();
                if (nextId == null || nextId.isBlank()) {
                    break;
                }
                cursor = byId.get(nextId);
            }
        }

        // 管道：位置 + 相连管道（links 自动双向补全）。
        VentConfig.Offset defaultVentOffset = config.contains("vents.offset")
                ? parseVentOffset(config.get("vents.offset")) : VentConfig.Offset.ZERO;
        if (defaultVentOffset == null) {
            throw new InvalidField("vents.offset", "需要 3 个有限数值 [x, y, z]");
        }
        List<VentConfig> vents = new ArrayList<>();
        Map<String, VentConfig> ventById = new LinkedHashMap<>();
        Map<String, List<String>> rawLinks = new LinkedHashMap<>();
        Map<String, String> ventPaths = new LinkedHashMap<>();
        List<?> rawVents = config.getList("vents.points", List.of());
        for (int i = 0; i < rawVents.size(); i++) {
            String path = "vents.points[" + i + "]";
            if (!(rawVents.get(i) instanceof Map<?, ?> raw)) {
                throw new InvalidField(path, "管道点必须为配置区段");
            }
            String ventId = asString(raw.get("id"));
            if (ventId == null || ventId.isBlank()) {
                throw new InvalidField(path + ".id", "管道点缺少 id");
            }
            double[] location = parsePointValue(raw.get("location"));
            if (location == null) {
                throw new InvalidField(path + ".location", "管道点 " + ventId + " 的坐标格式无效");
            }
            if (!region.containsBlock((int) Math.floor(location[0]),
                    (int) Math.floor(location[1]), (int) Math.floor(location[2]))) {
                warn(id, diagnostics, path + ".location", "管道点 " + ventId + " 不在 region 范围内。");
            }
            String ventName = asString(raw.get("display-name"));
            if (ventName == null || ventName.isBlank()) {
                ventName = ventId;
            }
            VentConfig.Offset offset = raw.containsKey("offset") ? parseVentOffset(raw.get("offset")) : defaultVentOffset;
            if (offset == null) {
                throw new InvalidField(path + ".offset", "管道点 " + ventId + " 的偏移需要 3 个有限数值 [x, y, z]");
            }
            VentConfig vent = new VentConfig(ventId, ventName, location[0], location[1], location[2], offset);
            if (ventById.putIfAbsent(ventId, vent) != null) {
                throw new InvalidField(path + ".id", ventPaths.get(ventId) + ".id", "管道 id 重复: " + ventId);
            }
            List<String> links = new ArrayList<>();
            Object rawLinkList = raw.get("links");
            if (rawLinkList instanceof List<?> list) {
                for (Object value : list) {
                    String link = asString(value);
                    if (link != null && !link.isBlank() && !links.contains(link)) {
                        links.add(link);
                    }
                }
            }
            ventPaths.put(ventId, path);
            rawLinks.put(ventId, links);
            vents.add(vent);
        }
        for (Map.Entry<String, List<String>> entry : rawLinks.entrySet()) {
            for (String link : entry.getValue()) {
                if (!ventById.containsKey(link)) {
                    throw new InvalidField(ventPaths.get(entry.getKey()) + ".links", "管道 " + entry.getKey() + " 引用了不存在的管道: " + link);
                }
            }
        }
        Map<String, Set<String>> network = new LinkedHashMap<>();
        for (VentConfig vent : vents) {
            network.put(vent.id(), new java.util.LinkedHashSet<>());
        }
        for (Map.Entry<String, List<String>> entry : rawLinks.entrySet()) {
            for (String link : entry.getValue()) {
                network.get(entry.getKey()).add(link);
                network.get(link).add(entry.getKey());
            }
        }
        Map<String, List<String>> ventLinks = new LinkedHashMap<>();
        for (Map.Entry<String, Set<String>> entry : network.entrySet()) {
            ventLinks.put(entry.getKey(), List.copyOf(entry.getValue()));
        }

        plugin.getLogger().info("[Maps] 已加载地图 " + id + "（" + nameRaw + "，"
                + region.width() + "×" + region.height() + "×" + region.depth()
                + "，入场点 " + spawns.size() + "，任务点 " + points.size()
                + "，管道 " + vents.size() + "）");

        return new AmongusMap(
                id,
                index,
                nameRaw,
                Text.parse(nameRaw),
                true,
                icon,
                worldName,
                region,
                minPlayers,
                maxPlayers,
                spawns,
                meetingRegion,
                visionDistance,
                commonTaskChance,
                deadTaskStandSeconds,
                dataTransferSeconds,
                scanSeconds,
                sampleSeconds,
                points,
                byId,
                vents,
                ventById,
                ventLinks,
                sabotage,
                cameras,
                parseRoomLabels(config, id, worldName, nameRaw, diagnostics)
        );
    }

    private List<AmongusMap.RoomLabel> parseRoomLabels(ConfigurationSection config, String id, String mapWorld,
                                                     String mapName, MapConfigDiagnostics diagnostics) {
        List<AmongusMap.RoomLabel> labels = new ArrayList<>();
        float defaultScale = parseRoomLabelScale(config.get("room-label-scale"), 1.0F, id, "room-label-scale", diagnostics);
        if (config.contains("room-label")) {
            List<?> entries = config.getList("room-label");
            if (entries != null) {
                for (int index = 0; index < entries.size(); index++) {
                    addRoomLabel(labels, entries.get(index), id, "room-label[" + index + "]",
                            mapWorld, mapName, defaultScale, diagnostics);
                }
            } else {
                var legacy = config.getConfigurationSection("room-label");
                addRoomLabel(labels, legacy == null ? null : legacy.getValues(false),
                        id, "room-label", mapWorld, mapName, defaultScale, diagnostics);
            }
        }
        if (config.contains("room-labels")) {
            List<?> entries = config.getList("room-labels");
            if (entries == null) {
                warn(id, diagnostics, "room-labels", "需要填写悬浮字列表，已跳过。");
            } else {
                for (int index = 0; index < entries.size(); index++) {
                    addRoomLabel(labels, entries.get(index), id, "room-labels[" + index + "]",
                            mapWorld, mapName, defaultScale, diagnostics);
                }
            }
        }
        return labels;
    }

    private void addRoomLabel(List<AmongusMap.RoomLabel> labels, Object raw, String id, String path,
                              String mapWorld, String mapName, float defaultScale, MapConfigDiagnostics diagnostics) {
        if (!(raw instanceof Map<?, ?> fields)) {
            warn(id, diagnostics, path, "需要填写包含 location 的配置区段，已跳过悬浮字。");
            return;
        }
        double[] point = parsePointValue(fields.get("location"));
        if (point == null || point.length != 3 || !Arrays.stream(point).allMatch(Double::isFinite)) {
            warn(id, diagnostics, path + ".location", "需要填写三个有限坐标 [x, y, z]，已跳过悬浮字。");
            return;
        }
        String world = Objects.toString(fields.get("world"), mapWorld).trim();
        String text = Objects.toString(fields.get("text"), mapName);
        float scale = parseRoomLabelScale(fields.get("scale"), defaultScale, id, path + ".scale", diagnostics);
        labels.add(new AmongusMap.RoomLabel(world.isEmpty() ? mapWorld : world, point[0], point[1], point[2],
                Text.parse(text.isBlank() ? mapName : text), scale));
    }

    private float parseRoomLabelScale(Object raw, float fallback, String id, String path,
                                      MapConfigDiagnostics diagnostics) {
        if (raw == null) {
            return fallback;
        }
        if (raw instanceof Number number) {
            float scale = number.floatValue();
            if (Float.isFinite(scale) && scale > 0) {
                return scale;
            }
        }
        warn(id, diagnostics, path, "悬浮字缩放需要填写大于 0 的有限数字，已使用 " + fallback + "。");
        return fallback;
    }

    private record TaskPointInput(Map<?, ?> fields, String path, String groupType) {}

    private static List<TaskPointInput> taskPointInputs(List<?> entries) {
        if (entries == null || entries.isEmpty()) {
            throw new InvalidField("tasks.points", "需要至少一个任务点");
        }
        List<TaskPointInput> inputs = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            String path = "tasks.points[" + i + "]";
            if (!(entries.get(i) instanceof Map<?, ?> entry)) {
                throw new InvalidField(path, "任务点必须为配置区段");
            }
            if (entry.containsKey("id") || !entry.containsKey("points")) {
                inputs.add(new TaskPointInput(entry, path, null));
                continue;
            }

            String groupType = parseTaskType(entry.get("type"), path + ".type", "任务组");
            String pointsPath = path + ".points";
            if (!(entry.get("points") instanceof List<?> group) || group.isEmpty()) {
                throw new InvalidField(pointsPath, "任务组需要至少一个任务点");
            }
            for (int j = 0; j < group.size(); j++) {
                String pointPath = pointsPath + "[" + j + "]";
                if (!(group.get(j) instanceof Map<?, ?> point)) {
                    throw new InvalidField(pointPath, "任务点必须为配置区段");
                }
                inputs.add(new TaskPointInput(point, pointPath, groupType));
            }
        }
        return inputs;
    }

    private static String parseTaskType(Object value, String path, String label) {
        String text = asString(value);
        String type = text == null ? "" : text.toLowerCase(Locale.ROOT);
        if (!TASK_TYPES.contains(type)) {
            throw new InvalidField(path, label + " 的类型无效: " + type
                    + "（可选 " + TASK_TYPES.stream().sorted().collect(java.util.stream.Collectors.joining("/")) + "）");
        }
        return type;
    }

    private TaskPointConfig parseTaskPoint(TaskPointInput input, String mapId, MapBounds region,
                                          MapConfigDiagnostics diagnostics) {
        Map<?, ?> raw = input.fields();
        String path = input.path();
        String id = asString(raw.get("id"));
        if (id == null || id.isBlank()) {
            throw new InvalidField(path + ".id", "任务点缺少 id");
        }
        String type = input.groupType();
        if (type == null || raw.containsKey("type")) {
            String pointType = parseTaskType(raw.get("type"), path + ".type", "任务点 " + id);
            if (type != null && !type.equals(pointType)) {
                throw new InvalidField(path + ".type", "任务点 " + id + " 的类型必须与所属任务组 " + type + " 一致");
            }
            type = pointType;
        }
        String category = asString(raw.get("category"));
        category = category == null ? "short" : category.toLowerCase(Locale.ROOT);
        if (!TASK_CATEGORIES.contains(category)) {
            throw new InvalidField(path + ".category", "任务点 " + id + " 的分类无效: " + category
                    + "（可选 common/short/long）");
        }
        double[] location = parsePointValue(raw.get("location"));
        if (location == null) {
            throw new InvalidField(path + ".location", "任务点 " + id + " 的坐标格式无效");
        }
        if (!region.containsBlock((int) Math.floor(location[0]), (int) Math.floor(location[1]), (int) Math.floor(location[2]))) {
            warn(mapId, diagnostics, path + ".location", "任务点 " + id + " 不在 region 范围内。");
        }
        String area = asString(raw.get("area"));
        if (area == null || area.isBlank()) {
            area = "未知区域";
        }
        String displayName = asString(raw.get("display-name"));
        if (displayName == null || displayName.isBlank()) {
            displayName = id;
        }
        String next = asString(raw.get("next-point"));
        // 可选：该任务点自己的读条时间（主要给 data_transfer 的下载/上传步骤用）。
        int waitSeconds = positiveInt(raw.get("wait-seconds"));
        if (waitSeconds <= 0) {
            waitSeconds = positiveInt(raw.get("download-seconds"));
        }
        // 可选：任务特效坐标，支持多条（目前用于 asteroid 的爆炸位置）。
        List<ExplosionPoint> explosions = new ArrayList<>();
        Object rawExplosions = raw.get("explosions");
        if (rawExplosions instanceof List<?> list) {
            for (int i = 0; i < list.size(); i++) {
                String pointPath = path + ".explosions[" + i + "]";
                double[] point = parsePointValue(list.get(i));
                if (point == null) {
                    throw new InvalidField(pointPath, "任务点 " + id + " 的爆炸坐标格式无效");
                }
                if (!region.containsBlock((int) Math.floor(point[0]),
                        (int) Math.floor(point[1]), (int) Math.floor(point[2]))) {
                    warn(mapId, diagnostics, pointPath, "任务点 " + id + " 的爆炸坐标不在 region 范围内。");
                }
                explosions.add(new ExplosionPoint(point[0], point[1], point[2]));
            }
        }
        return new TaskPointConfig(id, type, category, area, location[0], location[1], location[2],
                displayName, next, waitSeconds, explosions);
    }

    private List<SpawnPoint> parseSpawns(List<?> raw, String mapId, MapConfigDiagnostics diagnostics) {
        if (raw == null) {
            return List.of();
        }
        List<SpawnPoint> result = new ArrayList<>();
        for (int i = 0; i < raw.size(); i++) {
            Object element = raw.get(i);
            double[] values = parsePointValue(element);
            if (values == null) {
                warn(mapId, diagnostics, "spawn-points[" + i + "]", "入场点格式无效: " + element);
                continue;
            }
            float yaw = values.length > 3 ? (float) values[3] : 0.0F;
            float pitch = values.length > 4 ? (float) values[4] : 0.0F;
            result.add(new SpawnPoint(values[0], values[1], values[2], yaw, pitch));
        }
        return result;
    }

    private MapBounds parseRegion(Object raw, String path) {
        if (raw instanceof String string) {
            String[] halves = string.trim().split(";");
            if (halves.length != 2) {
                throw new InvalidField(path, "区域需要两个坐标，用分号分隔");
            }
            double[] first = parsePointValue(halves[0]);
            double[] second = parsePointValue(halves[1]);
            if (first == null || second == null) {
                throw new InvalidField(path, "区域的 pos" + (first == null ? "1" : "2") + " 坐标格式无效");
            }
            return MapBounds.normalized((int) Math.floor(first[0]), (int) Math.floor(first[1]), (int) Math.floor(first[2]),
                    (int) Math.floor(second[0]), (int) Math.floor(second[1]), (int) Math.floor(second[2]));
        }
        if (!(raw instanceof ConfigurationSection section)) {
            throw new InvalidField(path, "区域格式无效，需要 pos1 和 pos2");
        }
        double[] p1 = parsePointValue(section.get("pos1"));
        double[] p2 = parsePointValue(section.get("pos2"));
        if (p1 == null || p2 == null) {
            throw new InvalidField(path + (p1 == null ? ".pos1" : ".pos2"), "区域坐标需要 [x, y, z]");
        }
        return MapBounds.normalized((int) Math.floor(p1[0]), (int) Math.floor(p1[1]), (int) Math.floor(p1[2]),
                (int) Math.floor(p2[0]), (int) Math.floor(p2[1]), (int) Math.floor(p2[2]));
    }

    /**
     * 支持 [x, y, z, ...] 与 "x,y,z,..." 两种写法。
     */
    private double[] parsePointValue(Object raw) {
        if (raw instanceof List<?> list) {
            double[] values = new double[list.size()];
            for (int i = 0; i < list.size(); i++) {
                Double value = asDouble(list.get(i));
                if (value == null) {
                    return null;
                }
                values[i] = value;
            }
            return values.length >= 3 ? values : null;
        }
        if (raw instanceof String string) {
            String[] parts = string.trim().split(",");
            if (parts.length < 3) {
                return null;
            }
            double[] values = new double[parts.length];
            try {
                for (int i = 0; i < parts.length; i++) {
                    values[i] = Double.parseDouble(parts[i].trim());
                }
            } catch (NumberFormatException ignored) {
                return null;
            }
            return values;
        }
        return null;
    }

    private VentConfig.Offset parseVentOffset(Object raw) {
        double[] values = parsePointValue(raw);
        if (values == null || values.length != 3 || !Double.isFinite(values[0])
                || !Double.isFinite(values[1]) || !Double.isFinite(values[2])) {
            return null;
        }
        return new VentConfig.Offset(values[0], values[1], values[2]);
    }

    private static Double asDouble(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof String string) {
            try {
                return Double.parseDouble(string.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static int positiveInt(Object value) {
        Double parsed = asDouble(value);
        return parsed == null ? 0 : Math.max(0, (int) Math.floor(parsed));
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private void warn(String id, MapConfigDiagnostics diagnostics, String path, String reason) {
        plugin.getLogger().warning("[Maps] 地图 " + id + ": " + diagnostics.where(path) + " " + reason);
    }
}
