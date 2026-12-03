package top.arcmc.amongus.game;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.config.PluginConfig;
import top.arcmc.amongus.config.RoomSettings;
import top.arcmc.amongus.map.AmongusMap;
import top.arcmc.amongus.packet.CorpseManager;
import top.arcmc.amongus.packet.PlayerVisibility;
import top.arcmc.amongus.packet.VirtualEntityManager;
import top.arcmc.amongus.role.RoleRegistry;
import top.arcmc.amongus.task.TaskClickRegistry;
import top.arcmc.amongus.task.TaskRegistry;
import top.arcmc.amongus.scheduler.SchedulerAdapter;
import top.arcmc.amongus.scheduler.TaskHandle;
import top.arcmc.amongus.storage.PreferenceCache;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 房间注册表与玩家选择状态。
 */
public final class GameManager {

    private final JavaPlugin plugin;
    private final PluginConfig config;
    private final Messages messages;
    private final SchedulerAdapter scheduler;
    private final PreferenceCache preferences;
    private final FreezeController freeze;
    private final RoleRegistry roles;
    private final CorpseManager corpses;
    private final PlayerVisibility visibility;
    private final TaskRegistry taskRegistry;
    private final TaskClickRegistry taskClickRegistry;
    private final VirtualEntityManager entities;
    private final top.arcmc.amongus.vent.VentClickRegistry ventClickRegistry;

    private final Map<String, GameRoom> rooms = new ConcurrentHashMap<>();
    private final Map<UUID, String> selections = new ConcurrentHashMap<>();
    private volatile TaskHandle waitingBossBarTask;

    public GameManager(JavaPlugin plugin, PluginConfig config, Messages messages,
                       SchedulerAdapter scheduler, PreferenceCache preferences,
                       FreezeController freeze, RoleRegistry roles,
                       CorpseManager corpses, PlayerVisibility visibility,
                       TaskRegistry taskRegistry, TaskClickRegistry taskClickRegistry,
                       VirtualEntityManager entities,
                       top.arcmc.amongus.vent.VentClickRegistry ventClickRegistry) {
        this.plugin = plugin;
        this.config = config;
        this.messages = messages;
        this.scheduler = scheduler;
        this.preferences = preferences;
        this.freeze = freeze;
        this.roles = roles;
        this.corpses = corpses;
        this.visibility = visibility;
        this.taskRegistry = taskRegistry;
        this.taskClickRegistry = taskClickRegistry;
        this.entities = entities;
        this.ventClickRegistry = ventClickRegistry;
        // 等待阶段 BossBar 由全局 1 秒任务统一刷新，避免每个房间各起一个计时器。
        this.waitingBossBarTask = scheduler.runGlobalTimer(this::tickWaitingBossBars, 20L, 20L);
    }

    private void tickWaitingBossBars() {
        for (GameRoom room : rooms.values()) {
            try {
                room.tickWaitingBossBar();
            } catch (RuntimeException exception) {
                plugin.getLogger().warning("[Queue] 刷新等待 BossBar 失败 map="
                        + room.map().id() + ": " + exception.getMessage());
            }
            try {
                room.checkMatchPlayers();
            } catch (RuntimeException exception) {
                plugin.getLogger().warning("[Game] 检测无人对局失败 map="
                        + room.map().id() + ": " + exception.getMessage());
            }
        }
    }

    public int loadMaps(List<AmongusMap> maps) {
        // 热重载地图时保留等待阶段的排队、房主与房间设置，避免把排队的玩家清空。
        Map<String, List<UUID>> queuedByMap = new java.util.HashMap<>();
        Map<String, UUID> hostByMap = new java.util.HashMap<>();
        Map<String, RoomSettings> settingsByMap = new java.util.HashMap<>();
        for (GameRoom room : rooms.values()) {
            List<UUID> queued = room.queuedPlayers();
            room.shutdownWaiting();
            if (!queued.isEmpty()) {
                queuedByMap.put(room.map().id(), queued);
                hostByMap.put(room.map().id(), room.hostId());
                settingsByMap.put(room.map().id(), room.settings());
            }
        }
        rooms.clear();
        selections.clear();
        RoomSettings defaults = config.defaultRoomSettings();
        for (AmongusMap map : maps) {
            GameRoom room = new GameRoom(plugin, map, messages, config, scheduler, defaults,
                    freeze, roles, corpses, visibility, taskRegistry, taskClickRegistry, entities,
                    ventClickRegistry);
            room.setHostChangeListener(this::applyHostPreferences);
            RoomSettings previous = settingsByMap.get(map.id());
            if (previous != null) {
                room.setSettings(previous);
            }
            rooms.put(map.id(), room);
        }
        for (Map.Entry<String, List<UUID>> entry : queuedByMap.entrySet()) {
            GameRoom room = rooms.get(entry.getKey());
            if (room != null) {
                room.restoreQueue(entry.getValue(), hostByMap.get(entry.getKey()));
            }
        }
        return rooms.size();
    }

    public List<GameRoom> rooms() {
        List<GameRoom> list = new ArrayList<>(rooms.values());
        list.sort(Comparator.comparingInt((GameRoom room) -> room.map().index())
                .thenComparing(room -> room.map().id(), String.CASE_INSENSITIVE_ORDER));
        return list;
    }

    public GameRoom room(String mapId) {
        return mapId == null ? null : rooms.get(mapId);
    }

    public GameRoom roomOf(UUID playerId) {
        if (playerId == null) {
            return null;
        }
        for (GameRoom room : rooms.values()) {
            if (room.isQueued(playerId)) {
                return room;
            }
        }
        return null;
    }

    public GameRoom gameOf(UUID playerId) {
        if (playerId == null) {
            return null;
        }
        for (GameRoom room : rooms.values()) {
            if (room.isInMatch(playerId)) {
                return room;
            }
        }
        return null;
    }

    public boolean isInMatch(UUID playerId) {
        return gameOf(playerId) != null;
    }

    public String selection(UUID playerId) {
        return playerId == null ? null : selections.get(playerId);
    }

    public boolean select(Player player, String mapId) {
        if (!rooms.containsKey(mapId)) {
            return false;
        }
        selections.put(player.getUniqueId(), mapId);
        return true;
    }

    public void clearSelection(UUID playerId) {
        if (playerId != null) {
            selections.remove(playerId);
        }
    }

    public GameRoom.QueueResult enqueueSelected(Player player) {
        UUID playerId = player.getUniqueId();
        String selectedId = selection(playerId);
        if (selectedId == null) {
            return GameRoom.QueueResult.MAP_BUSY;
        }
        GameRoom target = rooms.get(selectedId);
        if (target == null) {
            return GameRoom.QueueResult.MAP_BUSY;
        }
        GameRoom current = roomOf(playerId);
        if (current != null && current != target) {
            current.dequeue(player);
            applyHostPreferences(current);
        }
        GameRoom.QueueResult result = target.enqueue(player);
        if (result == GameRoom.QueueResult.SUCCESS) {
            applyHostPreferences(target, player);
        }
        return result;
    }

    public boolean cancelQueue(Player player) {
        UUID playerId = player.getUniqueId();
        GameRoom current = roomOf(playerId);
        boolean removed = false;
        if (current != null) {
            removed = current.dequeue(player);
            applyHostPreferences(current);
        }
        clearSelection(playerId);
        return removed;
    }

    public void handleQuit(Player player) {
        UUID playerId = player.getUniqueId();
        GameRoom current = roomOf(playerId);
        if (current != null) {
            current.dequeueQuietly(playerId);
            applyHostPreferences(current);
        }
        GameRoom active = gameOf(playerId);
        if (active == null || !active.handleQuit(player)) {
            // A leave or round end may remove the participant before its entity callback runs.
            for (GameRoom room : rooms.values()) {
                if (room.cameraManager().isWatching(playerId)) {
                    room.cameraManager().onQuit(player);
                }
            }
        }
        clearSelection(playerId);
    }

    public void onJoin(Player player) {
        GameRoom active = gameOf(player.getUniqueId());
        if (active != null && active.handleReconnect(player)) {
            return;
        }
        GameRoom current = roomOf(player.getUniqueId());
        if (current != null && current.isHost(player.getUniqueId())) {
            applyHostPreferences(current);
        }
    }

    /**
     * 房主变更/首次成为房主时，把房间设置切换为该房主的偏好。
     *
     * 偏好缓存缺失时异步读取，入房摘要等到偏好应用后发送。
     */
    public void applyHostPreferences(GameRoom room) {
        applyHostPreferences(room, null);
    }

    private void applyHostPreferences(GameRoom room, Player joining) {
        if (room == null || room.state() != GameState.WAITING) {
            return;
        }
        UUID hostId = room.hostId();
        if (hostId == null) {
            room.setSettings(config.defaultRoomSettings());
            return;
        }
        RoomSettings cached = preferences.getIfPresent(hostId);
        if (cached != null) {
            applySettings(room, hostId, cached, joining);
            return;
        }
        preferences.preloadAsync(hostId, ignored -> scheduler.runGlobal(() -> {
            if (room.state() != GameState.WAITING || rooms.get(room.map().id()) != room) {
                return;
            }
            if (hostId.equals(room.hostId())) {
                applySettings(room, hostId, preferences.getIfPresent(hostId), joining);
            } else if (joining != null && room.isQueued(joining.getUniqueId())) {
                applyHostPreferences(room, joining);
            }
        }));
    }

    private void applySettings(GameRoom room, UUID hostId, RoomSettings settings, Player joining) {
        if (room.state() != GameState.WAITING || !hostId.equals(room.hostId())) {
            return;
        }
        if (settings == null) {
            settings = config.defaultRoomSettings();
        }
        if (!room.settings().toJsonString().equals(settings.toJsonString())) {
            room.setSettings(settings);
            Player host = onlinePlayer(hostId);
            String name = host == null ? "?" : host.getName();
            room.broadcast(messages.chat("host.settings-changed", "player", name));
        }
        if (joining != null) {
            room.sendSettingsSummary(joining);
        }
    }

    public void clearPreferences(UUID playerId) {
        preferences.delete(playerId);
        GameRoom current = roomOf(playerId);
        if (current != null) {
            applyHostPreferences(current);
        }
    }

    public PreferenceCache preferences() {
        return preferences;
    }

    public FreezeController freeze() {
        return freeze;
    }

    public RoleRegistry roles() {
        return roles;
    }

    public CorpseManager corpses() {
        return corpses;
    }

    public PlayerVisibility visibility() {
        return visibility;
    }

    public TaskClickRegistry taskClicks() {
        return taskClickRegistry;
    }

    public boolean hasActiveGames() {
        for (GameRoom room : rooms.values()) {
            if (room.state().isLocked()) {
                return true;
            }
        }
        return false;
    }

    public int forceReleaseAll() {
        int count = 0;
        for (GameRoom room : rooms.values()) {
            if (room.forceRelease()) {
                count++;
            }
        }
        selections.clear();
        return count;
    }

    public int forceStartAll() {
        int started = 0;
        for (GameRoom room : rooms.values()) {
            if (room.state() == GameState.WAITING && !room.queuedPlayers().isEmpty()) {
                if (room.forceStart()) {
                    started++;
                }
            }
        }
        return started;
    }

    public boolean forceStart(String mapId) {
        GameRoom room = rooms.get(mapId);
        return room != null && room.forceStart();
    }

    public int forceEndAll() {
        int ended = 0;
        for (GameRoom room : rooms.values()) {
            if (room.forceEnd()) {
                ended++;
            }
        }
        return ended;
    }

    public void shutdown() {
        TaskHandle task = waitingBossBarTask;
        waitingBossBarTask = null;
        if (task != null) {
            task.cancel();
        }
        for (GameRoom room : rooms.values()) {
            room.shutdownWaiting();
        }
        forceReleaseAll();
        rooms.clear();
        selections.clear();
    }

    public Messages messages() {
        return messages;
    }

    public PluginConfig config() {
        return config;
    }

    public SchedulerAdapter scheduler() {
        return scheduler;
    }

    public Player onlinePlayer(UUID id) {
        Player player = Bukkit.getPlayer(id);
        return player != null && player.isOnline() ? player : null;
    }
}
