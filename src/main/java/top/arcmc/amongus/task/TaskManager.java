package top.arcmc.amongus.task;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.Player;
import org.bukkit.inventory.InventoryHolder;
import top.arcmc.amongus.Amongus;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.config.PluginConfig;
import top.arcmc.amongus.config.RoomSettings;
import top.arcmc.amongus.game.GameRoom;
import top.arcmc.amongus.game.GameState;
import top.arcmc.amongus.game.PlayerGameState;
import top.arcmc.amongus.map.AmongusMap;
import top.arcmc.amongus.map.TaskPointConfig;
import top.arcmc.amongus.packet.PacketBossBar;
import top.arcmc.amongus.packet.PacketSidebar;
import top.arcmc.amongus.packet.VirtualEntityManager;
import top.arcmc.amongus.role.Faction;
import top.arcmc.amongus.role.GuardianAngelRole;
import top.arcmc.amongus.scheduler.SchedulerAdapter;
import top.arcmc.amongus.scheduler.TaskHandle;
import top.arcmc.amongus.gui.GuiHolder;
import top.arcmc.amongus.gui.DataTransferGui;
import top.arcmc.amongus.gui.GuiType;
import top.arcmc.amongus.gui.TaskGui;
import top.arcmc.amongus.gui.TaskGuiSession;
import top.arcmc.amongus.util.Text;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 每局任务管理：分配、进度、侧边栏、高亮、指引、BossBar、胜负。
 */
public final class TaskManager {

    private final GameRoom room;
    private final Amongus plugin;
    private final Messages messages;
    private final SchedulerAdapter scheduler;
    private final PluginConfig config;
    private final AmongusMap map;
    private final TaskRegistry registry;
    private final TaskClickRegistry clickRegistry;
    private final VirtualEntityManager entities;

    private final Object assignmentLock = new Object();
    private final Map<UUID, List<AssignedTask>> assignments = new ConcurrentHashMap<>();
    private List<TaskPointConfig> sharedCommonPoints;
    private Map<UUID, TaskPointConfig> publicVisualPoints = Map.of();
    private final Map<UUID, Hold> holds = new ConcurrentHashMap<>();
    private final Map<UUID, DeadProgress> deadProgress = new ConcurrentHashMap<>();
    private record KillClock(long readyAt, long seconds, long shiftCooldown) {}
    private final Map<UUID, KillClock> killClocks = new ConcurrentHashMap<>();
    // 死者手动做 GUI 任务时临时切冒险，关闭界面/完成任务后恢复旁观。
    private final Set<UUID> deadManualGui = ConcurrentHashMap.newKeySet();
    private volatile TaskHandle deadSweepTask;

    // 任务计时器（目前用于检验样本）：玩家 -> 任务点 id -> 结束时间戳。
    private final Map<UUID, Map<String, Long>> taskTimers = new ConcurrentHashMap<>();
    private volatile TaskHandle taskTimerTask;

    // 已完成任务在列表里保留 10 秒，整局进度仍按原分配清单统计。
    private static final long COMPLETED_TASK_HIDE_TICKS = 200L;
    private static final int SCAN_SOUND_INTERVAL_TICKS = 60;
    private static final int SIDEBAR_TASK_LIMIT = 3;
    private static final int SIDEBAR_TASK_NAME_LIMIT = 12;
    private final Map<AssignedTask, TaskHandle> hideTimers = new ConcurrentHashMap<>();

    private final AtomicInteger totalRealTasks = new AtomicInteger();
    private final AtomicInteger completedRealTasks = new AtomicInteger();

    private final TaskPointDisplay display;
    private final TaskGuide guide;
    private final PacketSidebar sidebar;
    private final PacketBossBar bossBar;

    private volatile boolean started;

    public TaskManager(GameRoom room, Amongus plugin, Messages messages, SchedulerAdapter scheduler,
                       PluginConfig config, AmongusMap map, TaskRegistry registry,
                       TaskClickRegistry clickRegistry, VirtualEntityManager entities) {
        this.room = room;
        this.plugin = plugin;
        this.messages = messages;
        this.scheduler = scheduler;
        this.config = config;
        this.map = map;
        this.registry = registry;
        this.clickRegistry = clickRegistry;
        this.entities = entities;
        this.display = new TaskPointDisplay(room, this, entities, clickRegistry, messages, config);
        this.guide = new TaskGuide(room, this, messages, config, scheduler);
        this.sidebar = new PacketSidebar("au" + Integer.toHexString(
                ThreadLocalRandom.current().nextInt(0x100000, 0xFFFFFF)));
        this.bossBar = new PacketBossBar();
    }

    public List<AssignedTask> tasksOf(UUID playerId) {
        return assignments.getOrDefault(playerId, List.of());
    }

    public boolean isStarted() {
        return started;
    }

    public int totalRealTasks() {
        return totalRealTasks.get();
    }

    public int completedRealTasks() {
        return completedRealTasks.get();
    }

    public int totalTasks(UUID playerId) {
        return tasksOf(playerId).size();
    }

    public int completedTasks(UUID playerId) {
        int done = 0;
        for (AssignedTask task : tasksOf(playerId)) {
            if (task.completed()) {
                done++;
            }
        }
        return done;
    }

    public void startGame() {
        List<PlayerGameState> participants;
        synchronized (assignmentLock) {
            if (started) {
                return;
            }
            participants = new ArrayList<>(room.participantStates());
            assignments.clear();
            sharedCommonPoints = null;
            publicVisualPoints = selectPublicVisualPoints(participants, room.activeSettings());
            started = true;
        }
        holds.clear();
        deadProgress.clear();
        killClocks.clear();
        clearAllHideTimers();
        totalRealTasks.set(0);
        completedRealTasks.set(0);

        // 真任务先分配，避免假任务占用船员可用的未分配任务点。
        participants.sort(Comparator.comparing(state -> state.role().faction() == Faction.IMPOSTOR));
        int expectedTasks = room.activeSettings().totalTasksPerPlayer();
        boolean replacementShortage = false;
        for (PlayerGameState state : participants) {
            boolean fake = state.role().faction() == Faction.IMPOSTOR;
            List<AssignedTask> list = assignPlayerTasks(state.playerId(), fake);
            replacementShortage |= list.size() < expectedTasks;
            Player player = state.player();
            if (player != null) {
                String message = fake ? "task.impostor-fake" : "task.assigned";
                player.sendMessage(messages.chat(message, "count", String.valueOf(list.size())));
            }
        }
        if (replacementShortage) {
            room.broadcastParticipants(messages.chat("start.common-replacement-shortage"));
        }

        recomputeCounters();
        guide.start();
        deadSweepTask = scheduler.runGlobalTimer(this::sweepDeadTimers, 10L, 10L);
        for (PlayerGameState state : participants) {
            display.refresh(state);
            refreshScoreboard(state);
        }
        updateBossBar();
    }

    /**
     * 启动一个与 GUI 解耦的任务计时器（秒）。关闭 GUI 不影响计时。
     */
    public void startTaskTimer(Player player, AssignedTask task, int seconds) {
        if (player == null || task == null || notifyTaskOccupied(player, task)) {
            return;
        }
        long endsAt = System.currentTimeMillis() + Math.max(1, seconds) * 1000L;
        // 按当前阶段记录，长任务链的每一段都有独立计时。
        taskTimers.computeIfAbsent(player.getUniqueId(), ignored -> new ConcurrentHashMap<>())
                .put(task.currentPoint().id(), endsAt);
        PlayerGameState state = room.participant(player.getUniqueId());
        if (state != null) {
            refreshScoreboard(state);
        }
        ensureTaskTimerTicker();
    }

    /**
     * 返回剩余秒数：-1 表示没有计时器，0 表示已到时间。
     */
    public long taskTimerRemaining(Player player, AssignedTask task) {
        return player == null ? -1L : taskTimerRemaining(player.getUniqueId(), task);
    }

    public long taskTimerRemaining(UUID playerId, AssignedTask task) {
        if (playerId == null || task == null) {
            return -1L;
        }
        Map<String, Long> timers = taskTimers.get(playerId);
        if (timers == null) {
            return -1L;
        }
        Long endsAt = timers.get(task.currentPoint().id());
        if (endsAt == null) {
            return -1L;
        }
        long remaining = endsAt - System.currentTimeMillis();
        return remaining <= 0L ? 0L : (remaining + 999L) / 1000L;
    }

    public void clearTaskTimer(UUID playerId, AssignedTask task) {
        if (playerId == null || task == null) {
            return;
        }
        Map<String, Long> timers = taskTimers.get(playerId);
        if (timers == null) {
            return;
        }
        timers.remove(task.currentPoint().id());
        if (timers.isEmpty()) {
            taskTimers.remove(playerId);
        }
        PlayerGameState state = room.participant(playerId);
        if (state != null) {
            refreshScoreboard(state);
        }
    }

    private void clearTaskTimers(UUID playerId) {
        if (playerId != null) {
            taskTimers.remove(playerId);
        }
    }

    private void clearAllTaskTimers() {
        taskTimers.clear();
        TaskHandle handle = taskTimerTask;
        taskTimerTask = null;
        if (handle != null) {
            handle.cancel();
        }
    }

    // ==================================================================================
    // 已完成任务在列表中的保留时间
    // ==================================================================================

    private void scheduleCompletedTaskHide(UUID playerId, AssignedTask task) {
        if (!started || task.fake()) {
            return;
        }
        long completedAt = task.completedAt();
        hideTimers.put(task, scheduler.runGlobalLater(
                () -> hideCompletedTask(playerId, task, completedAt), COMPLETED_TASK_HIDE_TICKS));
    }

    private void hideCompletedTask(UUID playerId, AssignedTask task, long completedAt) {
        if (task.completedAt() != completedAt) {
            return;
        }
        hideTimers.remove(task);
        GameState phase = room.state();
        if (!started || (phase != GameState.PLAYING && phase != GameState.MEETING)
                || !tasksOf(playerId).contains(task) || !task.hideCompletion(completedAt)) {
            return;
        }
        PlayerGameState state = room.participant(playerId);
        Player player = state == null ? null : state.player();
        if (player != null) {
            scheduler.runAtEntity(player, () -> {
                if (started && room.participant(playerId) == state) {
                    refreshScoreboard(state);
                }
            });
        }
    }

    private void cancelHideTimers(UUID playerId) {
        for (AssignedTask task : tasksOf(playerId)) {
            TaskHandle handle = hideTimers.remove(task);
            if (handle != null) {
                handle.cancel();
            }
        }
    }

    private void clearAllHideTimers() {
        for (TaskHandle handle : new ArrayList<>(hideTimers.values())) {
            if (handle != null) {
                handle.cancel();
            }
        }
        hideTimers.clear();
    }

    /**
     * 玩家退出宽限超时仍未回来：移除其全部任务（含已完成），
     * 让全局任务总数和完成数只统计仍在局内的玩家。
     */
    /**
     * 身份切换为伪装者：清空该玩家任务并刷新全局进度。
     */
    public void removePlayerTasks(UUID playerId) {
        if (!started || playerId == null) {
            return;
        }
        cancelHideTimers(playerId);
        clearTaskTimers(playerId);
        synchronized (assignmentLock) {
            assignments.put(playerId, List.of());
        }
        PlayerGameState state = room.participant(playerId);
        if (state != null) {
            display.clearFor(playerId);
            refreshScoreboard(state);
        }
        recomputeCounters();
        updateBossBar();
        checkTaskWin();
    }

    /**
     * 身份切换为伪装者：清掉真任务，按房间设置生成一份假任务用于伪装。
     */
    public void assignFakeTasksFor(PlayerGameState state) {
        if (!started || state == null) {
            return;
        }
        UUID playerId = state.playerId();
        cancelHideTimers(playerId);
        clearTaskTimers(playerId);

        List<AssignedTask> list = assignPlayerTasks(playerId, true);

        Player player = state.player();
        if (player != null) {
            player.sendMessage(messages.chat("task.impostor-fake",
                    "count", String.valueOf(list.size())));
        }
        display.refresh(state);
        refreshScoreboard(state);
        recomputeCounters();
        updateBossBar();
        checkTaskWin();
    }

    /**
     * 身份切换为普通人：按当前房间设置重新分配一份任务。
     */
    public void assignTasksFor(PlayerGameState state) {
        if (!started || state == null || state.role().faction() != Faction.CREWMATE) {
            return;
        }
        UUID playerId = state.playerId();
        cancelHideTimers(playerId);
        clearTaskTimers(playerId);

        List<AssignedTask> list = assignPlayerTasks(playerId, false);

        Player player = state.player();
        if (player != null) {
            player.sendMessage(messages.chat("task.assigned", "count", String.valueOf(list.size())));
        }
        display.refresh(state);
        refreshScoreboard(state);
        recomputeCounters();
        updateBossBar();
        checkTaskWin();
    }

    public void dropPlayerTasks(UUID playerId) {
        if (!started || playerId == null) {
            return;
        }
        cancelHideTimers(playerId);
        clearTaskTimers(playerId);
        synchronized (assignmentLock) {
            if (assignments.remove(playerId) == null) {
                return;
            }
        }
        recomputeCounters();
        updateBossBar();
        PlayerGameState state = room.participant(playerId);
        if (state != null) {
            display.clearFor(playerId);
        }
        for (PlayerGameState other : room.participantStates()) {
            Player player = other.player();
            if (player != null) {
                scheduler.runAtEntity(player, () -> refreshScoreboard(other));
            }
        }
        checkTaskWin();
        plugin.getLogger().info("[Tasks] 已退出玩家任务从全局计数移除: " + playerId);
    }

    private void ensureTaskTimerTicker() {
        if (taskTimerTask != null) {
            return;
        }
        taskTimerTask = scheduler.runGlobalTimer(this::tickTaskTimers, 20L, 20L);
    }

    private void tickTaskTimers() {
        if (!started) {
            clearAllTaskTimers();
            return;
        }
        if (taskTimers.isEmpty()) {
            TaskHandle handle = taskTimerTask;
            taskTimerTask = null;
            if (handle != null) {
                handle.cancel();
            }
            return;
        }
        long now = System.currentTimeMillis();
        boolean anyActive = false;
        List<PlayerGameState> refreshing = new ArrayList<>();
        for (PlayerGameState state : room.participantStates()) {
            Map<String, Long> timers = taskTimers.get(state.playerId());
            if (timers == null || timers.isEmpty()) {
                continue;
            }
            for (Long endsAt : timers.values()) {
                if (endsAt != null && endsAt > now) {
                    anyActive = true;
                    break;
                }
            }
            if (state.player() != null) {
                refreshing.add(state);
            }
        }
        // 每秒刷新一次，让侧边栏倒计时 / “可检验”状态保持最新。
        // 回到玩家实体线程发包，避免与实体线程的侧边栏刷新并发修改。
        for (PlayerGameState state : refreshing) {
            Player player = state.player();
            if (player != null) {
                scheduler.runAtEntity(player, () -> refreshScoreboard(state));
            }
        }
        if (!anyActive) {
            TaskHandle handle = taskTimerTask;
            taskTimerTask = null;
            if (handle != null) {
                handle.cancel();
            }
        }
    }

    private Map<UUID, TaskPointConfig> selectPublicVisualPoints(List<PlayerGameState> participants, RoomSettings settings) {
        if (!settings.taskVisual()) {
            return Map.of();
        }
        List<UUID> crew = shuffled(participants.stream()
                .filter(state -> state.role().faction() == Faction.CREWMATE)
                .map(PlayerGameState::playerId)
                .toList());
        if (crew.isEmpty()) {
            return Map.of();
        }

        List<TaskPointConfig> available = new ArrayList<>();
        if (settings.taskShort() > 0) {
            available.addAll(points("short"));
        }
        if (settings.taskLong() > 0) {
            available.addAll(map.longStartPoints());
        }
        available.removeIf(point -> !hasPublicEffects(point));
        Collections.shuffle(available, ThreadLocalRandom.current());

        int limit = Math.min(available.size(), Math.max(1, crew.size() / 3));
        Map<UUID, TaskPointConfig> selected = new HashMap<>();
        for (int i = 0; i < limit; i++) {
            selected.put(crew.get(i), available.get(i));
        }
        return selected;
    }

    private List<AssignedTask> assignPlayerTasks(UUID playerId, boolean fake) {
        synchronized (assignmentLock) {
            if (!started) {
                return List.of();
            }
            RoomSettings settings = room.activeSettings();
            if (sharedCommonPoints == null) {
                sharedCommonPoints = rollCommonPoints(settings);
            }
            Map<String, Integer> usage = privateTaskUsage(playerId, fake);
            boolean preferOrdinary = !fake && settings.taskVisual();
            TaskPointConfig publicPoint = preferOrdinary ? publicVisualPoints.get(playerId) : null;
            List<TaskPointConfig> shortPoints = points("short");
            List<TaskPointConfig> longPoints = map.longStartPoints();

            List<AssignedTask> assigned = new ArrayList<>();
            addTasks(assigned, sharedCommonPoints, fake, null);
            addTasks(assigned, leastUsedTasks(shortPoints, settings.taskShort(), usage, preferOrdinary, publicPoint),
                    fake, publicPoint);
            addTasks(assigned, leastUsedTasks(longPoints, settings.taskLong(), usage, preferOrdinary, publicPoint),
                    fake, publicPoint);
            int missing = settings.taskCommon() - sharedCommonPoints.size();
            if (missing > 0) {
                Set<String> used = new HashSet<>();
                for (AssignedTask task : assigned) {
                    used.add(task.startPoint().id());
                }
                List<TaskPointConfig> spareShort = shortPoints.stream().filter(point -> !used.contains(point.id())).toList();
                List<TaskPointConfig> shortReplacements = leastUsedTasks(spareShort, missing, usage, true, null);
                addTasks(assigned, shortReplacements, fake, null);
                int remaining = missing - shortReplacements.size();
                if (remaining > 0) {
                    List<TaskPointConfig> spareLong = longPoints.stream().filter(point -> !used.contains(point.id())).toList();
                    addTasks(assigned, leastUsedTasks(spareLong, remaining, usage, true, null), fake, null);
                }
            }
            List<AssignedTask> result = List.copyOf(assigned);
            assignments.put(playerId, result);
            return result;
        }
    }

    private List<TaskPointConfig> rollCommonPoints(RoomSettings settings) {
        int chance = map.commonTaskChance();
        ThreadLocalRandom random = ThreadLocalRandom.current();
        return leastUsedTasks(points("common"), settings.taskCommon(), Map.of(), settings.taskVisual(), null)
                .stream().filter(point -> random.nextInt(100) < chance).toList();
    }

    private Map<String, Integer> privateTaskUsage(UUID playerId, boolean includeFake) {
        Map<String, Integer> usage = new HashMap<>();
        for (Map.Entry<UUID, List<AssignedTask>> entry : assignments.entrySet()) {
            if (!entry.getKey().equals(playerId)) {
                for (AssignedTask task : entry.getValue()) {
                    if (task.category() != TaskCategory.COMMON && (includeFake || !task.fake())) {
                        usage.merge(task.startPoint().id(), 1, Integer::sum);
                    }
                }
            }
        }
        return usage;
    }

    private List<TaskPointConfig> points(String category) {
        return map.taskPoints().stream()
                .filter(point -> point.category().equalsIgnoreCase(category))
                .toList();
    }

    private boolean hasPublicEffects(TaskPointConfig point) {
        String nextId = point.nextPointId();
        boolean multipleSteps = nextId != null && !nextId.equals(point.id()) && map.taskPoint(nextId) != null;
        return TaskVisuals.hasPublicEffects(point.type(), multipleSteps);
    }

    private List<TaskPointConfig> leastUsedTasks(List<TaskPointConfig> points, int count,
                                                 Map<String, Integer> usage, boolean preferOrdinary,
                                                 TaskPointConfig publicPoint) {
        List<TaskPointConfig> ordered = shuffled(points);
        Comparator<TaskPointConfig> order = Comparator.comparingInt(point -> usage.getOrDefault(point.id(), 0));
        if (preferOrdinary) {
            order = Comparator.comparing(this::hasPublicEffects).thenComparing(order);
        }
        if (publicPoint != null) {
            order = Comparator.comparing((TaskPointConfig point) -> !point.equals(publicPoint)).thenComparing(order);
        }
        ordered.sort(order);
        return take(ordered, count);
    }

    private static <T> List<T> shuffled(List<T> source) {
        List<T> copy = new ArrayList<>(source);
        Collections.shuffle(copy, ThreadLocalRandom.current());
        return copy;
    }

    private static <T> List<T> take(List<T> source, int count) {
        if (count <= 0 || source.isEmpty()) {
            return List.of();
        }
        return List.copyOf(source.subList(0, Math.min(count, source.size())));
    }

    private void addTasks(List<AssignedTask> list, List<TaskPointConfig> points,
                          boolean fake, TaskPointConfig publicPoint) {
        World world = map.world();
        if (world == null) {
            return;
        }
        for (TaskPointConfig pointConfig : points) {
            Task task = registry.get(pointConfig.type());
            if (task == null) {
                continue;
            }
            TaskCategory category = TaskCategory.parse(pointConfig.category(), TaskCategory.SHORT);
            list.add(new AssignedTask(buildChain(pointConfig, world), task, category, fake, pointConfig.equals(publicPoint)));
        }
    }

    /**
     * 沿 next-point 构建完整任务链，支持 A→B→C…；遇到缺失点/循环时停止。
     */
    private List<TaskPoint> buildChain(TaskPointConfig startConfig, World world) {
        List<TaskPoint> chain = new ArrayList<>();
        Set<String> visited = new java.util.HashSet<>();
        TaskPointConfig current = startConfig;
        // 16 段足够，同时防止异常配置导致无限循环。
        while (current != null && chain.size() < 16 && visited.add(current.id())) {
            chain.add(new TaskPoint(current, world));
            String nextId = current.nextPointId();
            if (nextId == null || nextId.isBlank()) {
                break;
            }
            current = map.taskPoint(nextId);
        }
        return chain;
    }

    public void stopGame() {
        synchronized (assignmentLock) {
            started = false;
            assignments.clear();
            sharedCommonPoints = null;
            publicVisualPoints = Map.of();
        }
        clearAllTaskTimers();
        clearAllHideTimers();
        guide.stop();
        TaskHandle sweep = deadSweepTask;
        deadSweepTask = null;
        killClocks.clear();
        if (sweep != null) {
            sweep.cancel();
        }
        for (UUID playerId : new ArrayList<>(holds.keySet())) {
            cancelHold(playerId, false);
        }
        for (UUID playerId : List.copyOf(deadProgress.keySet())) {
            cancelDeadProgress(playerId);
        }
        display.clearAll();
        clickRegistry.clearRoom(room);
        for (PlayerGameState state : room.participantStates()) {
            Player player = state.player();
            if (player != null) {
                sidebar.remove(player);
            }
        }
        sidebar.forget();
        bossBar.hideAll();
        totalRealTasks.set(0);
        completedRealTasks.set(0);
    }

    public void onMeetingStart() {
        closeTaskGuis();
        for (UUID playerId : new ArrayList<>(holds.keySet())) {
            cancelHold(playerId, false);
        }
        deadProgress.forEach((playerId, progress) -> stopScanSound(playerId, progress.task));
        display.clearAll();
        updateBossBar();
        refreshAllScoreboards();
    }

    public void onMeetingEnd() {
        display.refreshAll();
        refreshAllScoreboards();
        updateBossBar();
    }

    public void onPlayerDeath(PlayerGameState state) {
        if (updateAfterDeath(state)) {
            room.winByTasks();
        }
    }

    public boolean updateAfterDeath(PlayerGameState state) {
        UUID playerId = state.playerId();
        closeTaskGui(playerId);
        cancelHold(playerId, false);
        if (!room.activeSettings().deadTasks()) {
            clearTaskTimers(playerId);
        }
        cancelDeadProgress(playerId);

        if (room.activeSettings().deadTasks()) {
            display.refresh(state);
        } else {
            display.clearFor(playerId);
        }
        recomputeCounters();
        refreshScoreboard(state);
        updateBossBar();
        return completedAllTasks();
    }

    /**
     * 死者手动任务：临时切冒险并打开 GUI。
     */
    private void openDeadManualTask(Player player, AssignedTask task) {
        deadManualGui.add(player.getUniqueId());
        scheduler.runAtEntity(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            // 切冒险前重新对所有在线玩家隐藏，保证做任务期间仍不可见。
            room.rehideDeadFromOnline(player);
            player.setGameMode(GameMode.ADVENTURE);
            task.task().open(player, new TaskContext(plugin, room, player, this, task));
        });
    }

    /**
     * 任务 GUI 关闭时调用：如果这是死者手动任务，恢复旁观模式。
     */
    public void onTaskGuiClosed(Player player) {
        if (player == null) {
            return;
        }
        if (!deadManualGui.remove(player.getUniqueId())) {
            return;
        }
        PlayerGameState state = room.participant(player.getUniqueId());
        if (state == null || !state.isDead()) {
            return;
        }
        scheduler.runAtEntity(player, () -> {
            if (player.isOnline()) {
                player.setGameMode(GameMode.SPECTATOR);
            }
        });
    }

    public void onPlayerQuit(UUID playerId) {
        killClocks.remove(playerId);
        closeTaskGui(playerId);
        deadManualGui.remove(playerId);
        cancelHold(playerId, false);
        clearTaskTimers(playerId);
        cancelDeadProgress(playerId);
        display.clearFor(playerId);
        guide.onQuit(playerId);
        Player player = Bukkit.getPlayer(playerId);
        if (player != null) {
            sidebar.remove(player);
        }
        // 掉线后必须清掉 BossBar 的观看记录，否则重连/切服后 show() 会走 UPDATE 分支，
        // 向没有收到过 ADD 的新连接发送 UPDATE_TITLE，客户端会因未知血条 UUID 抛 NPE。
        bossBar.forget(playerId);
        recomputeCounters();
        updateBossBar();
        checkTaskWin();
    }

    public void onPlayerJoin(Player player, PlayerGameState state) {
        if (!started) {
            return;
        }
        display.refresh(state);
        refreshScoreboard(state);
        guide.onPlayerRejoin(player, state);
        // 防御：即使退出事件没来得及清理，也强制新连接重新收到 ADD。
        bossBar.forget(player.getUniqueId());
        recomputeCounters();
        updateBossBar();
    }

    public void interact(Player player, AssignedTask task, TaskPoint point) {
        if (!started || task == null || point == null || room.state() != GameState.PLAYING) {
            return;
        }
        if (task.completed()) {
            player.sendActionBar(messages.chat("task.already-complete"));
            return;
        }
        if (!task.currentPoint().id().equals(point.id())) {
            player.sendActionBar(messages.chat("task.not-here"));
            return;
        }
        PlayerGameState state = room.participant(player.getUniqueId());
        if (state == null || state.isOffline() || state.role().faction() == Faction.IMPOSTOR
                || task.fake() || !tasksOf(player.getUniqueId()).contains(task)) {
            return;
        }
        if (state.isDead() && !room.activeSettings().deadTasks()) {
            player.sendActionBar(messages.chat("task.dead-cannot"));
            return;
        }
        if (!withinTaskReach(player, task.currentPoint())) {
            player.sendActionBar(messages.chat("task.reach-failed"));
            return;
        }
        if (notifyTaskOccupied(player, task)) {
            return;
        }

        if (state.isDead()) {
            // 开启自动读秒时沿用站桩读条；关闭时改为临时冒险模式手动完成 GUI 任务。
            if (room.activeSettings().deadTaskAuto()) {
                startDeadProgress(player, task);
            } else if (task.task().holdTask()) {
                startHold(player, task, deadTaskStandSeconds(), true);
            } else {
                openDeadManualTask(player, task);
            }
            return;
        }
        if (task.task().holdTask()) {
            startHold(player, task, holdSeconds(task), false);
            return;
        }
        task.task().open(player, new TaskContext(plugin, room, player, this, task));
    }

    private static boolean withinTaskReach(Player player, TaskPoint point) {
        Location eye = player.getEyeLocation();
        if (point.world() == null || point.world() != eye.getWorld()) {
            return false;
        }
        var attribute = player.getAttribute(Attribute.ENTITY_INTERACTION_RANGE);
        double reach = attribute == null ? 3.0D : attribute.getValue();
        return Double.isFinite(reach) && reach >= 0
                && TaskPointDisplay.interactionDistanceSquared(point.location(), eye) <= reach * reach;
    }

    public void startDataTransfer(Player player, AssignedTask task) {
        PlayerGameState state = room.participant(player.getUniqueId());
        if (state == null || state.role().faction() == Faction.IMPOSTOR) {
            return;
        }
        if (task != null && "data_transfer".equalsIgnoreCase(task.task().id())) {
            if (!canRunDataTransfer(player, task) || holds.containsKey(player.getUniqueId())
                    || !withinTaskReach(player, task.currentPoint()) || notifyTaskOccupied(player, task)) return;
            int seconds = state.isDead() ? deadTaskStandSeconds() : holdSeconds(task);
            new DataTransferGui(messages, seconds).open(player, new TaskContext(plugin, room, player, this, task));
            return;
        }
        startHold(player, task, holdSeconds(task), false);
    }

    private boolean canRunDataTransfer(Player player, AssignedTask task) {
        PlayerGameState state = room.participant(player.getUniqueId());
        return started && room.state() == GameState.PLAYING && player.isOnline()
                && task != null && !task.fake() && !task.completed() && tasksOf(player.getUniqueId()).contains(task)
                && state != null && !state.isOffline() && state.role().faction() != Faction.IMPOSTOR
                && (!state.isDead() || room.activeSettings().deadTasks() && !room.activeSettings().deadTaskAuto())
                && !room.cameraManager().isWatching(player.getUniqueId()) && !room.ventManager().isVenting(player.getUniqueId());
    }

    public boolean beginDataTransferGui(Player player, AssignedTask task, DataTransferGui gui) {
        if (!canRunDataTransfer(player, task) || !gui.isOpen(player) || !withinTaskReach(player, task.currentPoint())) return false;
        PlayerGameState state = room.participant(player.getUniqueId());
        return startHold(player, task, state.isDead() ? deadTaskStandSeconds() : holdSeconds(task), false, gui);
    }

    public void cancelDataTransferGui(Player player, DataTransferGui gui) {
        Hold hold = holds.get(player.getUniqueId());
        if (hold != null && hold.gui == gui) cancelHold(player.getUniqueId(), false, false);
    }

    public void completeTask(TaskContext context) {
        completeTask(context.player(), context.task());
    }

    public void advanceTask(TaskContext context) {
        advanceOrComplete(context.player(), context.task());
    }

    public void completeTask(Player player, AssignedTask task) {
        if (task == null || !tasksOf(player.getUniqueId()).contains(task)
                || notifyTaskOccupied(player, task) || !task.complete()) {
            return;
        }
        clearTaskTimer(player.getUniqueId(), task);
        scheduleCompletedTaskHide(player.getUniqueId(), task);
        recomputeCounters();
        PlayerGameState state = room.participant(player.getUniqueId());
        if (state != null) {
            display.refresh(state);
            refreshScoreboard(state);
        }
        updateBossBar();
        if (scheduler.isOwnedByCurrentRegion(player)) {
            player.closeInventory();
        } else {
            scheduler.runAtEntity(player, player::closeInventory);
        }
        if (task.fake()) {
            player.sendMessage(messages.chat("task.fake-completed",
                    "name", task.currentPoint().displayName()));
        } else {
            player.sendMessage(messages.chat("task.completed",
                    "name", task.currentPoint().displayName(),
                    "done", String.valueOf(completedRealTasks.get()),
                    "total", String.valueOf(totalRealTasks.get())));
        }
        checkTaskWin();
    }

    private void advanceOrComplete(Player player, AssignedTask task) {
        if (task == null || task.completed() || notifyTaskOccupied(player, task)) {
            return;
        }
        // 当前阶段的计时（如检验样本）在推进/完成时清除，下一段重新计时。
        clearTaskTimer(player.getUniqueId(), task);
        TaskPoint previous = task.currentPoint();
        boolean done = task.advance();
        if (done) {
            completeTask(player, task);
            return;
        }
        PlayerGameState state = room.participant(player.getUniqueId());
        if (state != null) {
            display.refresh(state);
            refreshScoreboard(state);
        }
        updateBossBar();
        // GUI 任务完成一段后关闭界面，玩家需要走到下一个任务点继续。
        if (!task.task().holdTask()) {
            if (scheduler.isOwnedByCurrentRegion(player)) {
                player.closeInventory();
            } else {
                scheduler.runAtEntity(player, player::closeInventory);
            }
        }
        player.sendMessage(messages.chat("task.step-complete",
                "name", previous.displayName(),
                "area", task.currentPoint().area()));
    }

    private void checkTaskWin() {
        if (completedAllTasks()) {
            room.winByTasks();
        }
    }

    private boolean completedAllTasks() {
        int total = totalRealTasks.get();
        return total > 0 && completedRealTasks.get() >= total;
    }

    private void recomputeCounters() {
        int total = 0;
        int done = 0;
        boolean deadTasks = room.activeSettings().deadTasks();
        for (PlayerGameState state : room.participantStates()) {
            if (state.role().faction() == Faction.IMPOSTOR) {
                continue;
            }
            for (AssignedTask task : tasksOf(state.playerId())) {
                if (task.fake()) {
                    continue;
                }
                if (state.isDead() && (!deadTasks || state.isOffline()) && !task.completed()) {
                    continue;
                }
                total++;
                if (task.completed()) {
                    done++;
                }
            }
        }
        totalRealTasks.set(total);
        completedRealTasks.set(done);
    }

    public void refreshScoreboard(PlayerGameState state) {
        if (!config.scoreboardEnabled()) {
            return;
        }
        Player player = state.player();
        if (player == null) {
            return;
        }
        List<PacketSidebar.Line> lines = new ArrayList<>();
        int score = 100;

        Component roleLine = state.role().displayName();
        if (room.guardians().isAngel(state)) {
            roleLine = plugin.roleRegistry().get(GuardianAngelRole.ID).displayName();
        }
        if (state.isDead()) {
            roleLine = roleLine.append(Component.text(" · 死者", NamedTextColor.DARK_GRAY));
        }
        lines.add(line("role", roleLine, score--));
        for (Component guardianLine : room.guardians().sidebar(state)) {
            lines.add(line("guardian-" + score, guardianLine, score--));
        }

        boolean impostor = state.role().faction() == Faction.IMPOSTOR;
        if (impostor && !state.isDead() && room.state() == GameState.PLAYING) {
            Component shift = room.shapeshifters().sidebar(state);
            if (shift != null) lines.add(line("shift", shift, score--));
            long seconds = state.killCooldownSeconds(System.currentTimeMillis());
            lines.add(line("kill-cooldown", messages.component(seconds > 0 ? "kill.sidebar-cooldown" : "kill.sidebar-ready",
                    "seconds", seconds), score--));
        }
        if (impostor) {
            String teammates = room.impostorTeammateNames(state);
            if (!teammates.isEmpty()) {
                lines.add(line("teammates", Component.text("队友 ", NamedTextColor.RED)
                        .append(Component.text(teammates, NamedTextColor.WHITE)), score--));
            }
        }

        var status = room.sabotage().sidebarStatus();
        Component sabotage = status.line();
        if (status.communicationsDown()) {
            lines.add(line("sabotage", sabotage, score));
            sidebar.rebuild(player, Component.text("Among Us", NamedTextColor.GOLD), lines);
            return;
        }

        List<AssignedTask> tasks = tasksOf(state.playerId());
        if (impostor) {
            lines.add(line("tasks", tasks.isEmpty()
                    ? Component.text("无需做任务", NamedTextColor.GRAY)
                    : Component.text("假任务 ", NamedTextColor.GRAY)
                            .append(Component.text(tasks.size(), NamedTextColor.WHITE)), score--));
        } else if (tasks.isEmpty()) {
            lines.add(line("tasks", state.isDead()
                    ? Component.text("无剩余任务", NamedTextColor.DARK_GRAY)
                    : Component.text("任务已完成", NamedTextColor.GREEN), score--));
        } else {
            int completed = (int) tasks.stream().filter(AssignedTask::completed).count();
            lines.add(line("tasks", Component.text("任务 ", NamedTextColor.GRAY)
                    .append(Component.text(completed + "/" + tasks.size(), NamedTextColor.WHITE)), score--));
        }

        if (!tasks.isEmpty()) {
            if (impostor || !state.isDead() || room.activeSettings().deadTasks()) {
                List<AssignedTask> visible = sidebarTasks(state.playerId(), tasks, sabotage != null);
                for (int i = 0; i < visible.size(); i++) {
                    AssignedTask task = visible.get(i);
                    Component text = sidebarTaskName(task);
                    // 检验样本等任务在侧边栏保留读秒或可检验状态。
                    long timer = taskTimerRemaining(state.playerId(), task);
                    if (!task.completed() && timer > 0L) {
                        text = text.append(Component.text(" " + timer + "s", NamedTextColor.AQUA));
                    } else if (!task.completed() && timer == 0L) {
                        text = text.append(Component.text(" 可检验", NamedTextColor.GREEN));
                    }
                    lines.add(line("t" + i, text, score--));
                }
            } else {
                lines.add(line("dead", Component.text("无法继续任务", NamedTextColor.DARK_GRAY), score--));
            }
        }

        if (sabotage != null) {
            boolean replaced = false;
            for (int index = 0; index < lines.size(); index++) {
                PacketSidebar.Line existing = lines.get(index);
                if (existing.key().equals("t0")) {
                    lines.set(index, line(existing.key(), sabotage, existing.score()));
                    replaced = true;
                    break;
                }
            }
            if (!replaced) {
                lines.add(line("sabotage", sabotage, score));
            }
        }
        sidebar.rebuild(player, Component.text("Among Us", NamedTextColor.GOLD), lines);
    }

    private List<AssignedTask> sidebarTasks(UUID playerId, List<AssignedTask> tasks, boolean sabotageActive) {
        List<AssignedTask> visible = visibleTasks(tasks);
        if (visible.size() <= SIDEBAR_TASK_LIMIT) {
            return visible;
        }

        Map<String, Long> timers = taskTimers.get(playerId);
        if (timers != null && !timers.isEmpty()) {
            Set<String> timedPoints = Set.copyOf(timers.keySet());
            visible = new ArrayList<>(visible);
            // 破坏提示会覆盖第一条，优先把计时中的任务放到其余可见行。
            int firstTask = sabotageActive ? 1 : 0;
            visible.subList(firstTask, visible.size()).sort(
                    Comparator.comparing(task -> task.completed() || !timedPoints.contains(task.currentPoint().id())));
        }
        return visible.subList(0, SIDEBAR_TASK_LIMIT);
    }

    private static Component sidebarTaskName(AssignedTask task) {
        String name = Text.plain(task.currentPoint().displayName());
        if (name.codePointCount(0, name.length()) > SIDEBAR_TASK_NAME_LIMIT) {
            name = name.substring(0, name.offsetByCodePoints(0, SIDEBAR_TASK_NAME_LIMIT - 1)) + "…";
        }
        boolean completed = task.completed();
        Component text = Component.text(completed ? "✔ " : "▸ ",
                completed ? NamedTextColor.GREEN : NamedTextColor.YELLOW)
                .append(Component.text(name, NamedTextColor.GRAY));
        if (task.isLong()) {
            text = text.append(Component.text(" " + task.step() + "/" + task.totalSteps(), NamedTextColor.DARK_GRAY));
        }
        return text;
    }

    private static PacketSidebar.Line line(String key, Component text, int score) {
        return new PacketSidebar.Line(key, text, score, "", NamedTextColor.GRAY);
    }

    public void refreshAllScoreboards() {
        for (PlayerGameState state : room.participantStates()) {
            refreshScoreboard(state);
        }
    }

    public void onSabotageChanged(boolean guidesChanged) {
        for (PlayerGameState state : room.participantStates()) {
            Player player = state.player();
            if (player != null) {
                scheduler.runAtEntity(player, () -> {
                    if (!started || room.participant(state.playerId()) != state) {
                        return;
                    }
                    if (guidesChanged) {
                        display.refresh(state);
                    }
                    refreshScoreboard(state);
                });
            }
        }
    }

    public void updateBossBar() {
        if (!started) {
            return;
        }
        RoomSettings settings = room.activeSettings();
        boolean show;
        show = switch (settings.progressMode()) {
            case ALWAYS -> true;
            case MEETING -> room.state() == GameState.MEETING;
            case NEVER -> false;
        };
        int total = totalRealTasks.get();
        int done = Math.min(total, completedRealTasks.get());
        float progress = total <= 0 ? 0.0F : Math.min(1.0F, done / (float) total);
        Component title = messages.component("task.bossbar",
                "done", String.valueOf(done),
                "total", String.valueOf(total),
                "percent", String.valueOf(Math.round(progress * 100.0F)));

        for (PlayerGameState state : room.participantStates()) {
            Player player = state.player();
            if (player == null) {
                continue;
            }
            if (show) {
                bossBar.show(player, title, progress);
            } else {
                bossBar.hide(player);
            }
        }
    }

    private static List<AssignedTask> visibleTasks(List<AssignedTask> tasks) {
        return tasks.stream().filter(AssignedTask::visibleInTaskList).toList();
    }

    public void sendTaskList(Player player) {
        List<AssignedTask> tasks = visibleTasks(tasksOf(player.getUniqueId()));
        if (tasks.isEmpty()) {
            player.sendMessage(messages.chat("task.list-empty"));
            return;
        }
        player.sendMessage(messages.chat("task.list-header"));
        for (AssignedTask task : tasks) {
            String name = task.currentPoint().displayName() + (task.fake() ? "（假）" : "");
            player.sendMessage(messages.chat("task.list-line",
                    "status", task.completed() ? "✔" : "▸",
                    "area", task.currentPoint().area(),
                    "name", name,
                    "step", task.isLong() ? task.step() + "/" + task.totalSteps() : "1/1"));
        }
    }

    public void debugComplete(Player player, String selector) {
        List<AssignedTask> tasks = assignments.get(player.getUniqueId());
        if (tasks == null) {
            return;
        }
        for (AssignedTask task : tasks) {
            if (!selector.equalsIgnoreCase("all")
                    && !task.startPoint().id().equalsIgnoreCase(selector)
                    && !task.startPoint().displayName().equalsIgnoreCase(selector)) {
                continue;
            }
            if (task.complete()) {
                scheduleCompletedTaskHide(player.getUniqueId(), task);
            }
            if (!selector.equalsIgnoreCase("all")) {
                break;
            }
        }
        recomputeCounters();
        PlayerGameState state = room.participant(player.getUniqueId());
        if (state != null) {
            display.refresh(state);
            refreshScoreboard(state);
        }
        updateBossBar();
        checkTaskWin();
    }

    public boolean debugOpen(Player player, String selector) {
        List<AssignedTask> tasks = assignments.get(player.getUniqueId());
        if (tasks == null) {
            return false;
        }
        for (AssignedTask task : tasks) {
            if (task.completed()) {
                continue;
            }
            if (!selector.equalsIgnoreCase("first")
                    && !task.startPoint().id().equalsIgnoreCase(selector)
                    && !task.currentPoint().id().equalsIgnoreCase(selector)
                    && !task.startPoint().displayName().equalsIgnoreCase(selector)) {
                continue;
            }
            openTask(player, task);
            return true;
        }
        return false;
    }

    public void openTask(Player player, AssignedTask task) {
        if (task == null || player == null || task.fake()) {
            return;
        }
        PlayerGameState state = room.participant(player.getUniqueId());
        if (state == null || state.role().faction() == Faction.IMPOSTOR) {
            return;
        }
        if (task.task().holdTask()) {
            startHold(player, task, holdSeconds(task), false);
        } else {
            task.task().open(player, new TaskContext(plugin, room, player, this, task));
        }
    }

    public void debugReset(Player player) {
        List<AssignedTask> tasks = assignments.get(player.getUniqueId());
        if (tasks == null) {
            return;
        }
        clearTaskTimers(player.getUniqueId());
        cancelHideTimers(player.getUniqueId());
        for (AssignedTask task : tasks) {
            task.reset();
        }
        recomputeCounters();
        PlayerGameState state = room.participant(player.getUniqueId());
        if (state != null) {
            display.refresh(state);
            refreshScoreboard(state);
        }
        updateBossBar();
    }

    private void closeTaskGuis() {
        for (PlayerGameState state : room.participantStates()) {
            closeTaskGui(state.playerId());
        }
    }

    private void closeTaskGui(UUID playerId) {
        Player player = Bukkit.getPlayer(playerId);
        if (player == null) {
            return;
        }
        scheduler.runAtEntity(player, () -> {
            InventoryHolder holder = player.getOpenInventory().getTopInventory().getHolder();
            if (holder instanceof GuiHolder gui && gui.type() == GuiType.TASK) {
                player.closeInventory();
            }
        });
    }

    /**
     * 死者任务读条秒数：地图配置优先，其次全局 config.yml。
     */
    private int deadTaskStandSeconds() {
        int mapSeconds = map.deadTaskStandSeconds();
        return mapSeconds > 0 ? mapSeconds : Math.max(1, config.deadTaskStandSeconds());
    }

    /**
     * 站桩读条秒数：任务点 wait-seconds 优先；
     * 扫描用地图 tasks.scan-seconds，其余（数据传输）用 tasks.data-transfer-seconds；
     * 地图未配置时回退全局 config.yml。
     */
    private int holdSeconds(AssignedTask task) {
        if (task != null) {
            int pointSeconds = task.currentPoint().config().waitSeconds();
            if (pointSeconds > 0) {
                return pointSeconds;
            }
        }
        boolean scan = isScan(task);
        int mapSeconds = scan ? map.scanSeconds() : map.dataTransferSeconds();
        return mapSeconds > 0 ? mapSeconds : Math.max(1, config.dataTransferSeconds());
    }

    private void startHold(Player player, AssignedTask task, int seconds, boolean auto) {
        startHold(player, task, seconds, auto, null);
    }

    private boolean startHold(Player player, AssignedTask task, int seconds, boolean auto, DataTransferGui gui) {
        if (player == null || task == null || holds.containsKey(player.getUniqueId())) {
            return false;
        }
        if (notifyTaskOccupied(player, task)) return false;
        TaskPoint point = task.currentPoint();
        Location location = point.location();
        if (location.getWorld() == null) {
            return false;
        }
        Hold hold = new Hold(player.getUniqueId(), task, location,
                (int)Math.min(Integer.MAX_VALUE, Math.max(1L, seconds) * 20L), gui);
        if (holds.putIfAbsent(player.getUniqueId(), hold) != null) return false;
        hold.elapsed = 0;
        hold.timer = scheduler.runAtEntityTimer(player, () -> tickHold(hold), 10L, 10L);
        showScanFeedback(player, task, 0);
        return true;
    }

    private void tickHold(Hold hold) {
        if (holds.get(hold.playerId) != hold) {
            return;
        }
        if (!started || room.state() != GameState.PLAYING || room.state() == GameState.MEETING) {
            cancelHold(hold.playerId, false);
            return;
        }
        Player player = Bukkit.getPlayer(hold.playerId);
        if (player == null || !player.isOnline()) {
            cancelHold(hold.playerId, false);
            return;
        }
        if (hold.gui != null && (!hold.gui.isOpen(player) || !canRunDataTransfer(player, hold.task)
                || hold.task.currentPoint() != hold.point)) {
            cancelHold(hold.playerId, false);
            return;
        }
        if (player.getWorld() != hold.location.getWorld()
                || player.getLocation().distanceSquared(hold.location) > 6.25D) {
            cancelHold(hold.playerId, true);
            return;
        }
        if (hold.gui != null && hold.ready) {
            cancelHold(hold.playerId, false);
            advanceOrComplete(player, hold.task);
            return;
        }
        hold.elapsed = (int)Math.min(hold.requiredTicks, (long)hold.elapsed + 10L);
        int remaining = Math.max(0, (hold.requiredTicks - hold.elapsed + 19) / 20);
        if (hold.gui != null) {
            hold.gui.update(player, new TaskContext(plugin, room, player, this, hold.task), hold.elapsed, hold.requiredTicks);
            // Show the fully green frame for half a second; closing it still interrupts the stage.
            hold.ready = hold.elapsed >= hold.requiredTicks;
            return;
        }
        if (hold.elapsed >= hold.requiredTicks) {
            cancelHold(hold.playerId, false);
            advanceOrComplete(player, hold.task);
            return;
        }
        showScanFeedback(player, hold.task, hold.elapsed);
        if (!room.cameraManager().isWatching(hold.playerId)) {
            player.sendActionBar(messages.chat("task.hold-progress",
                    "name", hold.task.currentPoint().displayName(),
                    "seconds", String.valueOf(remaining)));
        }
    }

    private static boolean isScan(AssignedTask task) {
        return task != null && "scan".equalsIgnoreCase(task.task().id());
    }

    private void showScanFeedback(Player player, AssignedTask task, int elapsed) {
        PlayerGameState state = room.participant(player.getUniqueId());
        if (!isScan(task) || state == null || state.isOffline() || !player.isOnline()) {
            return;
        }
        if (elapsed % SCAN_SOUND_INTERVAL_TICKS == 0) {
            player.playSound(player.getLocation(), Sound.BLOCK_BEACON_AMBIENT, SoundCategory.PLAYERS, 0.8F, 1.0F);
        }
        if (room.activeSettings().taskVisual()) {
            TaskVisuals.aura(player, !TaskVisuals.canBroadcast(task, state));
        }
    }

    private void showAutomaticScanFeedback(Player player, DeadProgress progress) {
        UUID playerId = player.getUniqueId();
        int elapsed = progress.elapsed;
        if (!isScan(progress.task) || holds.containsKey(playerId)
                || (elapsed % SCAN_SOUND_INTERVAL_TICKS != 0 && !room.activeSettings().taskVisual())) {
            return;
        }
        scheduler.runAtEntity(player, () -> {
            PlayerGameState state = room.participant(playerId);
            if (room.state() == GameState.PLAYING && state != null && state.isDead() && !state.isOffline()
                    && deadProgress.get(playerId) == progress && !holds.containsKey(playerId)) {
                showScanFeedback(player, progress.task, elapsed);
            }
        });
    }

    private void cancelDeadProgress(UUID playerId) {
        DeadProgress progress = deadProgress.remove(playerId);
        if (progress != null) {
            stopScanSound(playerId, progress.task);
        }
    }

    private void stopScanSound(UUID playerId, AssignedTask task) {
        if (!isScan(task)) {
            return;
        }
        Player player = Bukkit.getPlayer(playerId);
        if (player == null || !player.isOnline()) {
            return;
        }
        Runnable stop = () -> {
            Hold hold = holds.get(playerId);
            DeadProgress progress = deadProgress.get(playerId);
            // A new scan may have started before the stop reaches the player's region.
            if (room.state() != GameState.PLAYING
                    || !((hold != null && isScan(hold.task)) || (progress != null && isScan(progress.task)))) {
                player.stopSound(Sound.BLOCK_BEACON_AMBIENT, SoundCategory.PLAYERS);
            }
        };
        if (scheduler.isOwnedByCurrentRegion(player)) {
            stop.run();
        } else {
            scheduler.runAtEntity(player, stop);
        }
    }

    private void cancelHold(UUID playerId, boolean notify) {
        cancelHold(playerId, notify, true);
    }

    private void cancelHold(UUID playerId, boolean notify, boolean closeGui) {
        Hold hold = holds.remove(playerId);
        if (hold == null) {
            return;
        }
        if (hold.timer != null) {
            hold.timer.cancel();
        }
        stopScanSound(playerId, hold.task);
        if (closeGui) closeHoldGui(hold);
        if (notify && !room.cameraManager().isWatching(playerId)) {
            Player player = Bukkit.getPlayer(playerId);
            if (player != null) {
                player.sendActionBar(messages.chat("task.hold-cancelled"));
            }
        }
    }

    private void closeHoldGui(Hold hold) {
        if (hold.gui == null) return;
        Player player = Bukkit.getPlayer(hold.playerId);
        if (player == null || !player.isOnline()) return;
        Runnable close = () -> hold.gui.closeIfOpen(player);
        if (scheduler.isOwnedByCurrentRegion(player)) close.run();
        else scheduler.runAtEntity(player, close);
    }

    /**
     * 全局巡检：
     * - 清理被实体调度器取消的存活玩家读条；
     * - 死者在全局线程推进读条，不依赖实体调度器（传送/实体重进可能取消实体任务）。
     *   这里只发包/发消息，不修改 Bukkit 玩家状态。
     */
    private void sweepDeadTimers() {
        if (!started) {
            return;
        }
        for (Map.Entry<UUID, Hold> entry : new ArrayList<>(holds.entrySet())) {
            Hold hold = entry.getValue();
            if (hold.timer == null || hold.timer.isCancelled()) {
                if (holds.remove(entry.getKey(), hold)) {
                    stopScanSound(entry.getKey(), hold.task);
                    closeHoldGui(hold);
                }
            }
        }

        boolean deadTasks = room.activeSettings().deadTasks();
        for (PlayerGameState state : room.participantStates()) {
            UUID playerId = state.playerId();
            if (room.guardians().needsRefresh(state, System.currentTimeMillis())) {
                Player angel = state.player();
                if (angel != null) scheduler.runAtEntity(angel, () -> {
                    if (started && room.participant(playerId) == state && state.player() == angel) {
                        refreshScoreboard(state);
                    }
                });
            }
            if (state.role().faction() == Faction.IMPOSTOR) {
                Player impostor = state.player();
                if (impostor != null) {
                    scheduler.runAtEntity(impostor, () -> tickKillClock(impostor, state));
                }
                continue;
            }
            if (!deadTasks || !room.activeSettings().deadTaskAuto() || !state.isDead() || state.isOffline()) {
                cancelDeadProgress(playerId);
                continue;
            }
            Player player = state.player();
            if (player == null || room.state() != GameState.PLAYING) {
                continue;
            }
            try {
                // Clicked dead tasks and standing detection share this single progress owner.
                if (holds.containsKey(playerId)) {
                    cancelHold(playerId, false);
                }
                DeadProgress progress = deadProgress.get(playerId);
                if (progress != null) {
                    if (progress.task.completed() || blockingTask(playerId, progress.task) != null) {
                        cancelDeadProgress(playerId);
                        continue;
                    }
                    Location point = progress.point.location();
                    if (point.getWorld() == null
                            || !point.getWorld().equals(player.getWorld())
                            || player.getLocation().distanceSquared(point) > 6.25D) {
                        cancelDeadProgress(playerId);
                        player.sendActionBar(messages.chat("task.hold-cancelled"));
                        continue;
                    }
                    progress.elapsed += 10;
                    int required = deadTaskStandSeconds() * 20;
                    if (progress.elapsed >= required) {
                        cancelDeadProgress(playerId);
                        advanceOrComplete(player, progress.task);
                    } else {
                        showAutomaticScanFeedback(player, progress);
                        int remaining = Math.max(1, (required - progress.elapsed + 19) / 20);
                        player.sendActionBar(messages.chat("task.hold-progress",
                                "name", progress.task.currentPoint().displayName(),
                                "seconds", String.valueOf(remaining)));
                    }
                    continue;
                }

                for (AssignedTask task : tasksOf(playerId)) {
                    if (task.completed() || blockingTask(playerId, task) != null) {
                        continue;
                    }
                    Location point = task.currentPoint().location();
                    if (point.getWorld() == null || !point.getWorld().equals(player.getWorld())) {
                        continue;
                    }
                    if (player.getLocation().distanceSquared(point) <= 6.25D) {
                        startDeadProgress(player, task);
                        break;
                    }
                }
            } catch (RuntimeException exception) {
                plugin.getLogger().warning("[Task] 死者任务推进异常: " + exception.getMessage());
            }
        }
    }

    public void debugEnsureDeadTimer(UUID playerId) {
        cancelDeadProgress(playerId);
    }

    private void startDeadProgress(Player player, AssignedTask task) {
        UUID id = player.getUniqueId();
        if (blockingTask(id, task) != null) return;
        DeadProgress existing = deadProgress.get(id);
        if (existing != null && existing.task == task && existing.point == task.currentPoint()) {
            return;
        }
        cancelHold(id, false);
        cancelDeadProgress(id);
        DeadProgress next = new DeadProgress(task, task.currentPoint());
        deadProgress.put(id, next);
        showAutomaticScanFeedback(player, next);
        player.sendActionBar(messages.chat("task.hold-progress", "name", task.currentPoint().displayName(),
                "seconds", deadTaskStandSeconds()));
    }

    /** Reserve shared physical points until the already-started chain is finished. */
    private AssignedTask blockingTask(UUID playerId, AssignedTask candidate) {
        Hold hold = holds.get(playerId);
        DeadProgress progress = deadProgress.get(playerId);
        Map<String, Long> timers = taskTimers.get(playerId);
        for (AssignedTask other : tasksOf(playerId)) {
            if (other == candidate || other.completed()) continue;
            boolean active = other.step() > 1 || hold != null && hold.task == other
                    || progress != null && progress.task == other
                    || timers != null && timers.containsKey(other.currentPoint().id());
            if (!active) continue;
            // Compare the whole chain up front: two chains sharing a later destination
            // must not both start and then block each other when they reach it.
            for (TaskPoint point : candidate.points()) {
                for (TaskPoint occupied : other.points()) {
                    var a = point.config();
                    var b = occupied.config();
                    if (point.world() == occupied.world() && a.x() == b.x() && a.y() == b.y() && a.z() == b.z()) return other;
                }
            }
        }
        return null;
    }

    private boolean notifyTaskOccupied(Player player, AssignedTask task) {
        AssignedTask blocker = blockingTask(player.getUniqueId(), task);
        if (blocker == null) return false;
        player.sendActionBar(messages.chat("task.point-occupied", "name", blocker.currentPoint().displayName(),
                "area", blocker.currentPoint().area()));
        return true;
    }

    private void tickKillClock(Player player, PlayerGameState state) {
        UUID id = state.playerId();
        if (!started || room.state() != GameState.PLAYING || room.participant(id) != state
                || state.isDead() || state.isOffline() || !player.isOnline() || Bukkit.getPlayer(id) != player
                || state.role().faction() != Faction.IMPOSTOR) {
            killClocks.remove(id);
            return;
        }
        long now = System.currentTimeMillis();
        KillClock current = new KillClock(state.killReadyAt(), state.killCooldownSeconds(now),
                room.shapeshifters().cooldownSeconds(state, now));
        if (state.markKillReadyNotice(now)) {
            player.sendMessage(messages.chat("kill.ready"));
        }
        if (!current.equals(killClocks.put(id, current))) {
            refreshScoreboard(state);
        }
    }

    private static final class DeadProgress {
        private final AssignedTask task;
        private final TaskPoint point;
        private int elapsed;

        private DeadProgress(AssignedTask task, TaskPoint point) {
            this.task = task;
            this.point = point;
        }
    }

    private static final class Hold {
        private final UUID playerId;
        private final AssignedTask task;
        private final Location location;
        private final int requiredTicks;
        private final TaskPoint point;
        private final DataTransferGui gui;
        private boolean ready;
        private volatile int elapsed;
        private volatile TaskHandle timer;

        private Hold(UUID playerId, AssignedTask task, Location location, int requiredTicks) {
            this(playerId, task, location, requiredTicks, null);
        }

        private Hold(UUID playerId, AssignedTask task, Location location, int requiredTicks, DataTransferGui gui) {
            this.playerId = playerId;
            this.task = task;
            this.location = location.clone();
            this.requiredTicks = requiredTicks;
            this.point = task.currentPoint();
            this.gui = gui;
        }
    }
}
